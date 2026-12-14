#include "subsystems/06_freezer_daemon/domain/FreezeTargetList.hpp"
#include <algorithm>
#include <array>

namespace gamebooster::native {

bool FreezeTargetList::validPackageName(
    std::string_view packageName) noexcept {
    if (packageName.empty() || packageName.size() > 160 ||
        packageName.front() == '.' ||
        packageName.back() == '.' ||
        packageName.find("..") != std::string_view::npos ||
        packageName.find('.') == std::string_view::npos) return false;
    return std::all_of(
        packageName.begin(), packageName.end(), [](unsigned char value) {
            return (value >= 'a' && value <= 'z') ||
                   (value >= 'A' && value <= 'Z') ||
                   (value >= '0' && value <= '9') ||
                   value == '_' || value == '.';
        });
}

bool FreezeTargetList::mayFreeze(
    std::string_view packageName,
    const std::vector<std::string>& excludedPackages) const {
    if (!validPackageName(packageName)) return false;
    constexpr std::array<std::string_view, 12> excludedPrefixes{
        "android.", "com.android.", "com.google.android.",
        "com.thapp.gamebooster", "com.topjohnwu.magisk",
        "moe.shizuku.", "com.miui.", "org.lineageos.",
        "com.qualcomm.", "com.mediatek.", "com.samsung.android.",
        "com.termux"};
    for (const auto prefix : excludedPrefixes) {
        if (packageName == prefix ||
            packageName.starts_with(prefix)) return false;
    }
    constexpr std::array<std::string_view, 5> forbiddenExact{
        "android", "system", "shell", "root", "com.google.android.gms"};
    if (std::find(forbiddenExact.begin(), forbiddenExact.end(),
                  packageName) != forbiddenExact.end()) return false;
    for (const auto& excluded : excludedPackages) {
        if (excluded == packageName) return false;
    }
    return true;
}

bool FreezeTargetList::mayFreezeIdentity(
    const FreezeTargetIdentity& target,
    const std::vector<std::string>& excludedPackages) const {
    return target.userSelected && target.backgroundConfirmed &&
           target.processId > 1 && target.processUid >= 10000 &&
           mayFreeze(target.packageName, excludedPackages);
}

}
