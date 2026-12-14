package com.thapp.gamebooster.core.net

object VpnBlockScopePolicy {
    @Suppress("UNUSED_PARAMETER")
    fun isEligible(
        packageName: String,
        uid: Int,
        systemOrUpdatedSystem: Boolean,
        internetGranted: Boolean,
        packagesForUid: Set<String>?,
    ): Boolean =
        AppNetRule.isValidPackage(packageName) &&
            uid >= 0 &&
            (packagesForUid == null || packageName in packagesForUid)
}
