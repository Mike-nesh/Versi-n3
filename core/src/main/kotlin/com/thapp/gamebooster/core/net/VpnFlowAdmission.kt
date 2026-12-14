package com.thapp.gamebooster.core.net

enum class VpnAdmissionReason {
    ACCEPT_ALLOW,

    ACCEPT_THROTTLE,

    BLOCK_BY_POLICY,
    TRANSPORT_NOT_READY,
    POLICY_REVISION_CHANGED,
    UNRESOLVED_UID,
    SYSTEM_UID,
    OWNERSHIP_NOT_VERIFIED,
    PACKAGE_SET_CHANGED,
    PACKAGE_NOT_CAPTURED,
    PROTECTED_PACKAGE,
    POLICY_NOT_ALLOW,
}

class VpnFlowAdmission(
    val revision: Long,
    capturedPackages: Set<String>,
    policies: Map<String, AppNetPolicy>,
    protectedPackages: Set<String>,
    packagesByUid: Map<Int, Set<String>>,
    verifiedThrottleUids: Set<Int> = emptySet(),
) {
    private val throttleUids = verifiedThrottleUids.toSet()
    private val captured = capturedPackages.toSet()
    private val policyByPackage = policies.toMap()
    private val excludedPackages = protectedPackages.toSet()
    private val ownerGroups = packagesByUid.mapValues { (_, names) -> names.toSet() }

    init {
        require(revision >= 0)
        require(captured.isNotEmpty())
        require(captured.all { AppNetRule.isValidPackage(it) })
        require(policyByPackage.keys.all { AppNetRule.isValidPackage(it) })
        require(excludedPackages.all { AppNetRule.isValidPackage(it) })
        require(ownerGroups.keys.all { it >= 0 })
        require(throttleUids.all { it in ownerGroups && it >= 0 })
        require(
            ownerGroups.values.all {
                it.isNotEmpty() && it.all { pkg -> AppNetRule.isValidPackage(pkg) }
            },
        )
    }

    fun decide(
        ownerUid: Int?,
        currentPackagesForUid: Set<String>?,
        expectedRevision: Long,
        transportReady: Boolean,
    ): VpnAdmissionReason {
        if (!transportReady) return VpnAdmissionReason.TRANSPORT_NOT_READY
        if (expectedRevision != revision)
            return VpnAdmissionReason.POLICY_REVISION_CHANGED
        if (ownerUid == null || ownerUid < 0)
            return VpnAdmissionReason.UNRESOLVED_UID
        val pinned = ownerGroups[ownerUid]
            ?: return VpnAdmissionReason.OWNERSHIP_NOT_VERIFIED
        if (currentPackagesForUid.isNullOrEmpty() ||
            currentPackagesForUid != pinned)
            return VpnAdmissionReason.PACKAGE_SET_CHANGED
        if (pinned.any { it in excludedPackages })
            return VpnAdmissionReason.PROTECTED_PACKAGE
        val capturedInUid = pinned.filter { it in captured }
        if (capturedInUid.isEmpty())
            return VpnAdmissionReason.PACKAGE_NOT_CAPTURED
        if (capturedInUid.any { policyByPackage[it] == AppNetPolicy.BLOCK })
            return VpnAdmissionReason.BLOCK_BY_POLICY
        if (ownerUid in throttleUids &&
            capturedInUid.any { policyByPackage[it] == AppNetPolicy.THROTTLE })
            return VpnAdmissionReason.ACCEPT_THROTTLE
        if (capturedInUid.any { policyByPackage[it] == AppNetPolicy.ALLOW })
            return VpnAdmissionReason.ACCEPT_ALLOW
        return VpnAdmissionReason.POLICY_NOT_ALLOW
    }

    fun singletonCapturedUid(): Int? {
        if (ownerGroups.size != 1) return null
        val entry = ownerGroups.entries.single()
        return entry.key.takeIf { entry.value.any { pkg -> pkg in captured } }
    }

    fun allCapturedAreAllow(): Boolean =
        captured.all { pkg -> policyByPackage[pkg] == AppNetPolicy.ALLOW }

    fun singleUniformThrottleUid(): Int? {
        val candidateUid = throttleUids.singleOrNull() ?: return null
        val allThrottled = captured.all { pkg -> policyByPackage[pkg] == AppNetPolicy.THROTTLE }
        return candidateUid.takeIf { allThrottled }
    }

    companion object {

        const val FIRST_APPLICATION_UID = 10_000
    }
}
