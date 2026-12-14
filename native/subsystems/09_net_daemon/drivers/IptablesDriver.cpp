#include "subsystems/09_net_daemon/drivers/IptablesDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <fcntl.h>
#include <limits>
#include <signal.h>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <utility>

#include "core/FsUtil.hpp"

using gb::core::fsutil::writeAll;
using gb::core::fsutil::syncParent;

namespace gamebooster::native {
namespace {

constexpr std::string_view kIpv4{"/system/bin/iptables"};
constexpr std::string_view kIpv6{"/system/bin/ip6tables"};

}

IptablesDriver::~IptablesDriver() {
    static_cast<void>(disableQos());
}

bool IptablesDriver::validJournal(
    std::string_view path) noexcept {
    constexpr std::string_view prefix{
        "/data/local/tmp/gamebooster/qos-"};
    if (!path.starts_with(prefix) ||
        !path.ends_with(".journal") || path.size() > 130) return false;
    const auto name = path.substr(
        prefix.size(), path.size() - prefix.size() - 8);
    if (name.empty() || name.size() > 24) return false;
    for (const unsigned char character : name) {
        if (!((character >= '0' && character <= '9') ||
              (character >= 'a' && character <= 'z') ||
              (character >= 'A' && character <= 'Z') ||
              character == '_')) return false;
    }
    return true;
}

bool IptablesDriver::trustedParent(
    const std::string& path) noexcept {
    const auto slash = path.rfind('/');
    if (slash == std::string::npos) return false;
    const int fd = ::open(path.substr(0, slash).c_str(),
                          O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    const bool valid = ::fstat(fd, &info) == 0 &&
        S_ISDIR(info.st_mode) && info.st_uid == ::geteuid() &&
        (info.st_mode & 0022) == 0;
    ::close(fd);
    return valid;
}

bool IptablesDriver::validBinary(
    std::string_view path) noexcept {
    if (path != kIpv4 && path != kIpv6) return false;
    struct stat info {};
    const std::string binary(path);
    return ::stat(binary.c_str(), &info) == 0 &&
        S_ISREG(info.st_mode) &&
        info.st_uid == 0 &&
        (info.st_mode & 0022) == 0 &&
        ::access(binary.c_str(), X_OK) == 0;
}

std::optional<int> IptablesDriver::execute(
    std::string_view executable,
    const std::vector<std::string>& arguments) noexcept {
    if (::geteuid() != 0 || !validBinary(executable) ||
        arguments.empty() || arguments.size() > 32) return std::nullopt;
    const std::string binary(executable);
    std::vector<char*> command;
    command.reserve(arguments.size() + 2);
    command.push_back(const_cast<char*>(binary.c_str()));
    for (const auto& value : arguments)
        command.push_back(const_cast<char*>(value.c_str()));
    command.push_back(nullptr);

    const pid_t child = ::fork();
    if (child < 0) return std::nullopt;
    if (child == 0) {
        ::execv(binary.c_str(), command.data());
        ::_exit(127);
    }

    int status = 0;
    const auto limit = std::chrono::steady_clock::now() +
                       std::chrono::seconds(3);
    for (;;) {
        const auto result = ::waitpid(child, &status, WNOHANG);
        if (result == child) {
            if (WIFEXITED(status)) return WEXITSTATUS(status);
            return std::nullopt;
        }
        if (result < 0 && errno != EINTR) return std::nullopt;
        if (std::chrono::steady_clock::now() >= limit) {
            ::kill(child, SIGKILL);
            while (::waitpid(child, &status, 0) < 0 && errno == EINTR) {}
            return std::nullopt;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(25));
    }
}

std::optional<int> IptablesDriver::runRule(
    std::string_view executable, const QosFirewallSession& session,
    std::string_view operation) noexcept {
    if (operation != "-C" && operation != "-A" &&
        operation != "-D") return std::nullopt;
    if (!QosPacketRules::validApplicationUid(session.uid) ||
        !QosPacketRules::validDscp(session.dscp) ||
        session.dscp == 0) return std::nullopt;
    return execute(executable, {
        "-w", "2", "-t", "mangle", std::string(operation), "OUTPUT",
        "-m", "owner", "--uid-owner", std::to_string(session.uid),
        "-m", "comment", "--comment", session.ruleTag,
        "-j", "DSCP", "--set-dscp", std::to_string(session.dscp)
    });
}

bool IptablesDriver::persist(
    const QosFirewallSession& session) {
    if (!validJournal(session.journalPath) ||
        !trustedParent(session.journalPath)) return false;
    const std::string data = "GBQOS1\n" +
        std::to_string(session.uid) + "\n" +
        std::to_string(session.dscp) + "\n";
    const auto temporary = session.journalPath +
        ".tmp." + std::to_string(::getpid());
    const int fd = ::open(temporary.c_str(),
                          O_WRONLY | O_CREAT | O_EXCL |
                          O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    const bool written = writeAll(fd, data) && ::fsync(fd) == 0;
    ::close(fd);
    if (!written) {
        ::unlink(temporary.c_str());
        return false;
    }
    if (::rename(temporary.c_str(), session.journalPath.c_str()) != 0) {
        ::unlink(temporary.c_str());
        return false;
    }
    return syncParent(session.journalPath);
}

std::optional<QosFirewallSession> IptablesDriver::load(
    const std::string& path) {
    if (!validJournal(path) || !trustedParent(path)) return std::nullopt;
    struct stat info {};
    if (::lstat(path.c_str(), &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != ::geteuid() ||
        (info.st_mode & 0077) != 0 ||
        info.st_size < 10 || info.st_size > 80) return std::nullopt;
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    std::array<char, 80> bytes{};
    const auto count = ::read(fd, bytes.data(), bytes.size());
    ::close(fd);
    if (count <= 0 || count >= static_cast<ssize_t>(bytes.size()))
        return std::nullopt;
    const std::string_view data(bytes.data(), static_cast<std::size_t>(count));
    const auto fields = gb::core::SafeStringOps::split(data, '\n');
    if (fields.size() != 3 || fields[0] != "GBQOS1") return std::nullopt;
    std::uint64_t uid{};
    std::uint64_t dscp{};
    if (!gb::core::SafeStringOps::parseUnsigned(fields[1], uid) ||
        !gb::core::SafeStringOps::parseUnsigned(fields[2], dscp) ||
        uid > std::numeric_limits<std::uint32_t>::max() ||
        dscp > std::numeric_limits<std::uint8_t>::max() ||
        !QosPacketRules::validApplicationUid(
            static_cast<std::uint32_t>(uid)) ||
        !QosPacketRules::validDscp(static_cast<std::uint8_t>(dscp)) ||
        dscp == 0) return std::nullopt;
    QosFirewallSession session;
    session.uid = static_cast<std::uint32_t>(uid);
    session.dscp = static_cast<std::uint8_t>(dscp);
    session.journalPath = path;
    session.ruleTag = "gbqos_uid_" + std::to_string(uid);
    session.journalCommitted = true;
    return session;
}

bool IptablesDriver::eraseJournal(
    const std::string& path) noexcept {
    if (!validJournal(path) || !trustedParent(path)) return false;
    if (::unlink(path.c_str()) != 0 && errno != ENOENT) return false;
    return syncParent(path);
}

bool IptablesDriver::prepareQosSession(
    std::uint32_t uid, std::uint8_t dscp,
    const std::vector<std::uint32_t>& approvedGameUids,
    std::string journalPath) {
    if (::geteuid() != 0 ||
        !QosPacketRules::validApplicationUid(uid) ||
        !QosPacketRules::validDscp(dscp) ||
        dscp == 0 ||
        !rules_.isLatencySensitive(uid, approvedGameUids) ||
        !validJournal(journalPath) ||
        !trustedParent(journalPath) ||
        !validBinary(kIpv4) || !validBinary(kIpv6) ||
        ::access(journalPath.c_str(), F_OK) == 0)
        return false;
    std::lock_guard guard(mutex_);
    if (session_) return false;
    QosFirewallSession prepared;
    prepared.uid = uid;
    prepared.dscp = dscp;
    prepared.journalPath = std::move(journalPath);
    prepared.ruleTag = "gbqos_uid_" + std::to_string(uid);
    session_ = std::move(prepared);
    return true;
}

bool IptablesDriver::enableQos() {
    std::lock_guard guard(mutex_);
    if (!session_ || session_->journalCommitted) return false;
    const auto before4 = runRule(kIpv4, *session_, "-C");
    const auto before6 = runRule(kIpv6, *session_, "-C");
    if (!before4 || !before6 || *before4 != 1 || *before6 != 1)
        return false;
    if (!persist(*session_)) return false;
    session_->journalCommitted = true;
    const auto add4 = runRule(kIpv4, *session_, "-A");
    const auto add6 = add4 && *add4 == 0
        ? runRule(kIpv6, *session_, "-A") : std::nullopt;
    const auto check4 = runRule(kIpv4, *session_, "-C");
    const auto check6 = runRule(kIpv6, *session_, "-C");
    if (add4 && *add4 == 0 && add6 && *add6 == 0 &&
        check4 && *check4 == 0 && check6 && *check6 == 0)
        return true;
    static_cast<void>(restoreLocked());
    return false;
}

bool IptablesDriver::restoreLocked() noexcept {
    if (!session_) return true;
    if (!session_->journalCommitted) {
        session_.reset();
        return true;
    }
    for (const auto binary : {kIpv4, kIpv6}) {
        const auto found = runRule(binary, *session_, "-C");
        if (!found || (*found != 0 && *found != 1)) return false;
        if (*found == 0) {
            const auto removed = runRule(binary, *session_, "-D");
            if (!removed || *removed != 0) return false;
            const auto verified = runRule(binary, *session_, "-C");
            if (!verified || *verified != 1) return false;
        }
    }
    if (!eraseJournal(session_->journalPath)) return false;
    session_.reset();
    return true;
}

bool IptablesDriver::disableQos() noexcept {
    std::lock_guard guard(mutex_);
    return restoreLocked();
}

bool IptablesDriver::recoverPending(
    std::string journalPath) {
    std::lock_guard guard(mutex_);
    if (session_) return false;
    auto stored = load(journalPath);
    if (!stored) return false;
    session_ = std::move(*stored);
    return restoreLocked();
}

}
