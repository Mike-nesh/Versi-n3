#include "subsystems/13_isolation_daemon/drivers/NamespaceIsolator.hpp"
#include <algorithm>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <fcntl.h>
#include <memory>
#include <new>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <sys/mount.h>
#include <sys/wait.h>
#include <unistd.h>

namespace gamebooster::native {

int NamespaceIsolator::isolatedChild(
    void* argument) noexcept {
    auto* args = static_cast<ChildArgs*>(argument);
    if (args == nullptr || args->writeDescriptor < 0)
        return 1;

    ChildMessage message;
    message.namespaceEntered = 1;
    if (::mount(nullptr, "/", nullptr,
                MS_REC | MS_PRIVATE, nullptr) == 0)
        message.mountPrivate = 1;
    else
        message.systemError = errno;

    const auto written = ::write(
        args->writeDescriptor, &message, sizeof(message));
    ::close(args->writeDescriptor);
    return written == static_cast<ssize_t>(sizeof(message)) ? 0 : 2;
}

NamespaceProbeResult NamespaceIsolator::probeMountIsolation(
    std::uint32_t timeoutMilliseconds) const noexcept {
    NamespaceProbeResult result;
    const std::uint32_t boundedTimeout = std::clamp(
        timeoutMilliseconds, 100U, 5000U);

    int descriptors[2]{-1, -1};
    if (::pipe2(descriptors, O_CLOEXEC | O_NONBLOCK) != 0) {
        result.systemError = errno;
        return result;
    }

    constexpr std::size_t stackBytes = 1024 * 1024;
    std::unique_ptr<std::byte[]> stack(
        new (std::nothrow) std::byte[stackBytes]);
    if (!stack) {
        result.systemError = ENOMEM;
        ::close(descriptors[0]);
        ::close(descriptors[1]);
        return result;
    }

    ChildArgs arguments;
    arguments.writeDescriptor = descriptors[1];
    void* stackTop = stack.get() + stackBytes;
    const pid_t child = ::clone(
        &NamespaceIsolator::isolatedChild, stackTop,
        CLONE_NEWNS | SIGCHLD, &arguments);

    if (child < 0) {
        result.systemError = errno;
        ::close(descriptors[0]);
        ::close(descriptors[1]);
        return result;
    }

    ::close(descriptors[1]);
    pollfd watched{descriptors[0], POLLIN, 0};
    int ready = -1;
    do {
        ready = ::poll(
            &watched, 1, static_cast<int>(boundedTimeout));
    } while (ready < 0 && errno == EINTR);

    ChildMessage message;
    const ssize_t count = ready > 0 && (watched.revents & POLLIN)
        ? ::read(descriptors[0], &message, sizeof(message)) : -1;
    ::close(descriptors[0]);

    if (count == static_cast<ssize_t>(sizeof(message))) {
        result.separateMountNamespace = message.namespaceEntered == 1;
        result.privateMountPropagation = message.mountPrivate == 1;
        result.systemError = message.systemError;
    } else {
        result.systemError = ready < 0 ? errno : ETIMEDOUT;
        ::kill(child, SIGKILL);
    }

    int status = 0;
    pid_t waited = -1;
    do {
        waited = ::waitpid(child, &status, 0);
    } while (waited < 0 && errno == EINTR);
    result.childExitedNormally = waited == child && WIFEXITED(status);
    if (result.childExitedNormally)
        result.childExitCode = WEXITSTATUS(status);
    return result;
}

bool NamespaceIsolator::kernelSupportsMountNamespaces() const noexcept {
    const auto result = probeMountIsolation(500);
    return result.separateMountNamespace &&
        result.privateMountPropagation &&
        result.childExitedNormally &&
        result.childExitCode == 0;
}

}
