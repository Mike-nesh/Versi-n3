#include "subsystems/09_net_daemon/drivers/EbpfTcLoader.hpp"
#include "core/SafeStringOps.hpp"
#include <array>
#include <cerrno>
#include <cstdint>
#include <arpa/inet.h>
#include <cstddef>
#include <cstring>
#include <fcntl.h>
#include <linux/bpf.h>
#include <linux/if_ether.h>
#include <linux/netlink.h>
#include <linux/pkt_cls.h>
#include <linux/pkt_sched.h>
#include <linux/rtnetlink.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <net/if.h>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>

namespace gamebooster::native {
namespace {

constexpr std::uint16_t kElfMachineBpf = 247;

std::optional<std::string> readText(
    std::string_view path) {
    const int fd = ::open(std::string(path).c_str(),
                          O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return std::nullopt;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)) {
        ::close(fd);
        return std::nullopt;
    }
    std::array<char, 256> buffer{};
    const auto count = ::read(fd, buffer.data(), buffer.size());
    ::close(fd);
    if (count <= 0 || count >= static_cast<ssize_t>(buffer.size()))
        return std::nullopt;
    return std::string(gb::core::SafeStringOps::trim(
        std::string_view(buffer.data(), static_cast<std::size_t>(count))));
}

bool bpfMounted() {
    struct stat info {};
    return ::stat("/sys/fs/bpf", &info) == 0 && S_ISDIR(info.st_mode);
}

}

bool EbpfTcLoader::validInterface(
    std::string_view name) noexcept {
    if (name.empty() || name.size() >= IFNAMSIZ ||
        name == "." || name == "..") return false;
    for (const unsigned char character : name) {
        if (!((character >= 'a' && character <= 'z') ||
              (character >= 'A' && character <= 'Z') ||
              (character >= '0' && character <= '9') ||
              character == '_' || character == '-' ||
              character == '.' || character == ':')) return false;
    }
    return true;
}

std::optional<TcInterfaceInfo> EbpfTcLoader::inspectInterface(
    std::string_view networkInterface) const {
    if (!validInterface(networkInterface)) return std::nullopt;
    const std::string name(networkInterface);
    const auto index = ::if_nametoindex(name.c_str());
    if (index == 0) return std::nullopt;
    TcInterfaceInfo result;
    result.name = name;
    result.interfaceIndex = index;
    result.bpfFilesystemAvailable = bpfMounted();

    const auto root = "/sys/class/net/" + name + "/";
    const auto mtu = readText(root + "mtu");
    if (mtu) {
        std::uint64_t value{};
        if (gb::core::SafeStringOps::parseUnsigned(*mtu, value) &&
            value >= 68 && value <= 65535)
            result.mtu = static_cast<std::uint32_t>(value);
    }
    const auto state = readText(root + "operstate");
    result.operational = state && (*state == "up" || *state == "unknown");
    return result;
}

std::optional<BpfObjectInfo> EbpfTcLoader::inspectObject(
    std::string_view objectFile) const {
    constexpr std::string_view prefix{
        "/data/local/tmp/gamebooster/bpf/"};
    if (!objectFile.starts_with(prefix) ||
        objectFile.size() > 220 ||
        objectFile.find("..") != std::string_view::npos ||
        objectFile.find("//") != std::string_view::npos ||
        !objectFile.ends_with(".o")) return std::nullopt;
    const int fd = ::open(std::string(objectFile).c_str(),
                          O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_size < 64 || info.st_size > 1048576) {
        ::close(fd);
        return std::nullopt;
    }
    std::array<unsigned char, 64> magic{};
    const auto count = ::read(fd, magic.data(), magic.size());
    ::close(fd);
    if (count != static_cast<ssize_t>(magic.size()))
        return std::nullopt;
    BpfObjectInfo result;
    result.path = std::string(objectFile);
    result.sizeBytes = static_cast<std::uint64_t>(info.st_size);
    result.regularRootOwned = info.st_uid == 0 &&
        (info.st_mode & 0022) == 0;
    result.elfObject = magic[0] == 0x7F &&
        magic[1] == 'E' && magic[2] == 'L' &&
        magic[3] == 'F' && magic[4] == 2 &&
        magic[5] == 1;
    result.machine = static_cast<std::uint16_t>(
        static_cast<std::uint16_t>(magic[18]) |
        static_cast<std::uint16_t>(magic[19]) << 8);
    return result;
}

namespace {

constexpr std::uint16_t kFilterPriority = 0x6762;  // solo tocamos nuestro filtro

struct Request {
    nlmsghdr header;
    tcmsg tc;
    char attributes[256];
};

rtattr* add(Request& request, std::uint16_t type, const void* data, std::size_t size) {
    auto* attribute = reinterpret_cast<rtattr*>(
        reinterpret_cast<char*>(&request) + NLMSG_ALIGN(request.header.nlmsg_len));
    attribute->rta_type = type;
    attribute->rta_len = static_cast<std::uint16_t>(RTA_LENGTH(size));
    if (size) std::memcpy(RTA_DATA(attribute), data, size);
    request.header.nlmsg_len = NLMSG_ALIGN(request.header.nlmsg_len) + RTA_ALIGN(attribute->rta_len);
    return attribute;
}

Request make(std::uint16_t type, std::uint16_t flags, unsigned index, std::uint32_t parent) {
    Request request {};
    request.header.nlmsg_len = NLMSG_LENGTH(sizeof(tcmsg));
    request.header.nlmsg_type = type;
    request.header.nlmsg_flags = static_cast<std::uint16_t>(NLM_F_REQUEST | NLM_F_ACK | flags);
    request.tc.tcm_ifindex = static_cast<int>(index);
    request.tc.tcm_parent = parent;
    return request;
}

int send(const Request& request) {
    const int fd = ::socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
    if (fd < 0) return -errno;
    const timeval limit{2, 0};
    ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &limit, sizeof(limit));
    std::array<char, 1024> answer{};
    int result = -EIO;
    if (::send(fd, &request, request.header.nlmsg_len, 0) >= 0 &&
        ::recv(fd, answer.data(), answer.size(), 0) >= static_cast<ssize_t>(NLMSG_LENGTH(sizeof(nlmsgerr)))) {
        const auto* header = reinterpret_cast<const nlmsghdr*>(answer.data());
        if (header->nlmsg_type == NLMSG_ERROR)
            result = static_cast<const nlmsgerr*>(NLMSG_DATA(header))->error;
    }
    ::close(fd);
    return result;
}

// Programa integrado: skb->priority = 6 (cola de voz en Wi-Fi) y seguir.
int loadPriorityProgram() {
    const bpf_insn code[] = {
        {BPF_ALU64 | BPF_MOV | BPF_K, 2, 0, 0, 6},
        {BPF_STX | BPF_MEM | BPF_W, 1, 2, offsetof(__sk_buff, priority), 0},
        {BPF_ALU64 | BPF_MOV | BPF_K, 0, 0, 0, -1},  // TC_ACT_UNSPEC
        {BPF_JMP | BPF_EXIT, 0, 0, 0, 0},
    };
    static const char license[] = "GPL";
    bpf_attr attribute {};
    attribute.prog_type = BPF_PROG_TYPE_SCHED_CLS;
    attribute.insns = reinterpret_cast<std::uintptr_t>(code);
    attribute.insn_cnt = sizeof(code) / sizeof(code[0]);
    attribute.license = reinterpret_cast<std::uintptr_t>(license);
    return static_cast<int>(::syscall(__NR_bpf, BPF_PROG_LOAD, &attribute, sizeof(attribute)));
}

}

bool EbpfTcLoader::attach(
    std::string_view networkInterface,
    std::string_view objectFile) const {
    const auto network = inspectInterface(networkInterface);
    if (::geteuid() != 0 || !network || objectFile != "builtin") return false;
    const int program = loadPriorityProgram();
    if (program < 0) return false;
    auto qdisc = make(RTM_NEWQDISC, NLM_F_CREATE | NLM_F_EXCL, network->interfaceIndex, TC_H_CLSACT);
    qdisc.tc.tcm_handle = TC_H_MAKE(TC_H_CLSACT, 0);
    add(qdisc, TCA_KIND, "clsact", 7);
    const int created = send(qdisc);
    bool ok = created == 0 || created == -EEXIST;  // Android suele traer clsact
    if (ok) {
        auto filter = make(RTM_NEWTFILTER, NLM_F_CREATE | NLM_F_EXCL, network->interfaceIndex,
                           TC_H_MAKE(TC_H_CLSACT, TC_H_MIN_EGRESS));
        filter.tc.tcm_info = TC_H_MAKE(static_cast<std::uint32_t>(kFilterPriority) << 16, htons(ETH_P_ALL));
        add(filter, TCA_KIND, "bpf", 4);
        auto* options = add(filter, TCA_OPTIONS, nullptr, 0);
        const std::uint32_t fd = static_cast<std::uint32_t>(program);
        const std::uint32_t flags = TCA_BPF_FLAG_ACT_DIRECT;
        add(filter, TCA_BPF_FD, &fd, sizeof(fd));
        add(filter, TCA_BPF_NAME, "gb_priority", 12);
        add(filter, TCA_BPF_FLAGS, &flags, sizeof(flags));
        options->rta_len = static_cast<std::uint16_t>(
            reinterpret_cast<char*>(&filter) + filter.header.nlmsg_len - reinterpret_cast<char*>(options));
        ok = send(filter) == 0;
    }
    ::close(program);
    return ok;
}

bool EbpfTcLoader::detach(
    std::string_view networkInterface) const {
    const auto network = inspectInterface(networkInterface);
    if (::geteuid() != 0 || !network) return false;
    auto filter = make(RTM_DELTFILTER, 0, network->interfaceIndex,
                       TC_H_MAKE(TC_H_CLSACT, TC_H_MIN_EGRESS));
    filter.tc.tcm_info = TC_H_MAKE(static_cast<std::uint32_t>(kFilterPriority) << 16, htons(ETH_P_ALL));
    return send(filter) == 0;
}

}
