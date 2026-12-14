#include "core/HardwareTopologyProbe.hpp"
#include "core/NativeLogger.hpp"
#include "core/NodeSafetyValidator.hpp"
#include "core/ThreadPoolManager.hpp"
#include "ipc/CommandDispatcher.hpp"
#include "ipc/LocalSocketServer.hpp"
#include "subsystems/01_cpu_daemon/CpuSubsystem.hpp"
#include "subsystems/02_io_daemon/IoSubsystem.hpp"
#include "subsystems/03_power_daemon/PowerSubsystem.hpp"
#include "subsystems/04_mem_daemon/MemorySubsystem.hpp"
#include "subsystems/05_vmem_daemon/VirtualMemorySubsystem.hpp"
#include "subsystems/06_freezer_daemon/FreezerSubsystem.hpp"
#include "subsystems/07_input_daemon/InputSubsystem.hpp"
#include "subsystems/08_gfx_daemon/GraphicsSubsystem.hpp"
#include "subsystems/09_net_daemon/NetworkSubsystem.hpp"
#include "subsystems/10_audio_daemon/AudioSubsystem.hpp"
#include "subsystems/11_telemetry_daemon/TelemetrySubsystem.hpp"
#include "subsystems/12_adaptive_daemon/AdaptiveSubsystem.hpp"
#include "subsystems/13_isolation_daemon/IsolationSubsystem.hpp"
#include "subsystems/14_kernel_daemon/KernelSubsystem.hpp"
#include "subsystems/15_modem_daemon/ModemSubsystem.hpp"
#include "subsystems/16_tee_daemon/TeeSubsystem.hpp"
#include "subsystems/17_hypervisor_daemon/HypervisorSubsystem.hpp"
#include <atomic>
#include <array>
#include <cstddef>
#include <cerrno>
#include <csignal>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <limits.h>
#include <limits>
#include <memory>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <unordered_set>
#include <vector>

namespace {
std::atomic<bool> shutdownRequested{false};

extern "C" void handleShutdownSignal(int) {
    shutdownRequested.store(true, std::memory_order_relaxed);
}

bool ensureRootDirectory(const char* path) noexcept {
    if (::mkdir(path, 0700) != 0 && errno != EEXIST) return false;
    struct stat st {};
    if (::lstat(path, &st) != 0 || !S_ISDIR(st.st_mode)) return false;
    if (::chown(path, 0, 0) != 0) return false;
    if (::chmod(path, 0700) != 0) return false;
    return true;
}

std::string prepareRootJournalFile() {
    if (::geteuid() != 0) return {};
    static_cast<void>(ensureRootDirectory("/data/local/tmp/gamebooster"));
    if (ensureRootDirectory("/data/adb") &&
        ensureRootDirectory("/data/adb/gamebooster")) {
        return "/data/adb/gamebooster/node_backups.journal";
    }
    if (ensureRootDirectory("/data/local/tmp/gamebooster")) {
        return "/data/local/tmp/gamebooster/node_backups.journal";
    }
    return {};
}

bool candidateWritableNode(std::string_view path) {
    if (path.empty() || path.size() > 240) return false;
    const std::string raw(path);
    std::array<char, PATH_MAX> resolved{};
    if (::realpath(raw.c_str(), resolved.data()) == nullptr) return false;
    const std::string canonical(resolved.data());
    if (!canonical.starts_with("/sys/") && !canonical.starts_with("/proc/sys/")) {
        return false;
    }
    const int rfd = ::open(canonical.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (rfd < 0) return false;
    ::close(rfd);
    const int wfd = ::open(canonical.c_str(), O_WRONLY | O_NONBLOCK | O_CLOEXEC | O_NOFOLLOW);
    if (wfd < 0) return false;
    ::close(wfd);
    return true;
}

void configureRootWrites(
    const gb::core::HardwareTopologySnapshot& topology,
    gb::core::NodeSafetyValidator& validator) {
    const std::string journalFile = prepareRootJournalFile();
    if (journalFile.empty()) return;

    std::vector<std::string> candidates;
    candidates.reserve(128);
    for (const auto& cluster : topology.cpuClusters) {
        const std::string base = "/sys/devices/system/cpu/cpufreq/policy" +
            std::to_string(cluster.policyIndex);
        candidates.push_back(base + "/scaling_governor");
        candidates.push_back(base + "/scaling_min_freq");
        candidates.push_back(base + "/scaling_max_freq");
    }
    for (const auto& blk : topology.blockDevices) {
        const std::string base = "/sys/block/" + blk + "/queue";
        candidates.push_back(base + "/read_ahead_kb");
        candidates.push_back(base + "/nr_requests");
        candidates.push_back(base + "/iostats");
    }
    for (const auto& sup : topology.powerSupplies) {
        const std::string base = "/sys/class/power_supply/" + sup;
        candidates.push_back(base + "/current_max");
        candidates.push_back(base + "/constant_charge_current");
        candidates.push_back(base + "/battery_charging_enabled");
        candidates.push_back(base + "/charging_enabled");
    }
    const std::array<const char*, 21> staticNodes = {
        "/proc/sys/kernel/sched_autogroup_enabled",
        "/proc/sys/kernel/sched_child_runs_first",
        "/proc/sys/kernel/printk",
        "/proc/sys/kernel/panic",
        "/proc/sys/vm/swappiness",
        "/proc/sys/vm/page-cluster",
        "/proc/sys/vm/vfs_cache_pressure",
        "/proc/sys/vm/dirty_ratio",
        "/proc/sys/vm/dirty_background_ratio",
        "/proc/sys/net/ipv4/tcp_congestion_control",
        "/proc/sys/net/ipv4/tcp_low_latency",
        "/proc/sys/net/ipv4/tcp_fastopen",
        "/proc/sys/net/ipv4/tcp_timestamps",
        "/proc/sys/net/ipv4/tcp_sack",
        "/proc/sys/net/ipv4/tcp_dsack",
        "/proc/sys/net/ipv4/tcp_notsent_lowat",
        "/sys/class/kgsl/kgsl-3d0/force_rail_on",
        "/sys/class/kgsl/kgsl-3d0/force_no_nap",
        "/sys/class/kgsl/kgsl-3d0/bus_split",
        "/sys/module/simple_gpu_algorithm/parameters/simple_gpu_activate",
        "/sys/class/misc/mali0/device/power_policy"
    };
    for (const char* node : staticNodes) {
        candidates.emplace_back(node);
    }

    std::unordered_set<std::string> seen;
    std::vector<std::string> allowlist;
    allowlist.reserve(candidates.size());
    for (const auto& path : candidates) {
        if (allowlist.size() >= 256) break;
        if (seen.insert(path).second && candidateWritableNode(path)) {
            allowlist.push_back(path);
        }
    }
    if (!allowlist.empty()) {
        static_cast<void>(validator.configureWrites(journalFile, allowlist));
    }
}
}

int main(int argc, char** argv) {
    static_assert(std::atomic<bool>::is_always_lock_free);
    if (argc != 3 || std::strcmp(argv[1], "--client-uid") != 0) return 2;
    if (::geteuid() != 0 && ::geteuid() != 2000) return 3;

    errno = 0;
    char* end = nullptr;
    const unsigned long long input = std::strtoull(argv[2], &end, 10);
    if (errno != 0 || end == argv[2] || *end != '\0' ||
        input < 10000ULL || input > std::numeric_limits<std::uint32_t>::max())
        return 4;

    struct sigaction action {};
    action.sa_handler = handleShutdownSignal;
    ::sigemptyset(&action.sa_mask);
    if (::sigaction(SIGTERM, &action, nullptr) != 0 ||
        ::sigaction(SIGINT, &action, nullptr) != 0) return 5;

    gb::core::HardwareTopologyProbe probe;
    const gb::core::HardwareTopologySnapshot topology = probe.probe();
    gb::core::NodeSafetyValidator nodeValidator;
    if (::geteuid() == 0) {
        configureRootWrites(topology, nodeValidator);
    }
    gb::ipc::CommandDispatcher dispatcher;

    if (!dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::CpuSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::IoSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::PowerSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::MemorySubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::VirtualMemorySubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::FreezerSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::InputSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::GraphicsSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::NetworkSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::AudioSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::TelemetrySubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::AdaptiveSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::IsolationSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::KernelSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::ModemSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::TeeSubsystem>()) ||
        !dispatcher.registerSubsystem(
            std::make_unique<gb::subsystems::HypervisorSubsystem>())) {
        return 7;
    }
    if (dispatcher.registeredCount() != 17) return 7;
    if (::isatty(STDERR_FILENO) == 1) {
        gb::core::NativeLogger::instance().setStderrEnabled(true);
        gb::core::NativeLogger::instance().setMinimumLevel(gb::core::LogLevel::Debug);
    }
    static_cast<void>(dispatcher.initializeAll(topology, nodeValidator));
    static_cast<void>(dispatcher.startAll());

    const unsigned int available = std::thread::hardware_concurrency();
    const std::size_t workers = available == 0 ? 2 :
        static_cast<std::size_t>(available > 4 ? 4 : available);
    gb::core::ThreadPoolManager workerPool(workers);

    gb::core::NativeLogger::instance().write(
        gb::core::LogLevel::Info, "gb.master",
        "native daemon starting with authorized local IPC");

    gb::ipc::LocalSocketServer server(
        static_cast<std::uint32_t>(input), workerPool, dispatcher);
    const bool cleanExit = server.run(shutdownRequested);
    dispatcher.stopAll();
    static_cast<void>(nodeValidator.restoreAllBackups());
    gb::core::NativeLogger::instance().write(
        gb::core::LogLevel::Info, "gb.master", "native daemon stopped");
    return cleanExit ? 0 : 6;
}
