package com.thapp.gamebooster.core.result

data class OperationReport(
    val action: String,
    val method: String,
    val authorizationRequirement: AuthorizationRequirement,
    val compatibility: CompatibilityAssessment,
    val execution: ExecutionOutcome,
    val verification: VerificationStatus,
    val previousState: String?,
    val newState: String,
    val reversible: Boolean,
    val restoration: RestorationOutcome?,
    val error: AppError?,
    val operationId: String? = null,
    val individuallyReversible: Boolean = false,
) {

    val wasVerified: Boolean
        get() = execution == ExecutionOutcome.APPLIED &&
                verification.isConfirmedSuccess && error == null &&
                compatibility == CompatibilityAssessment.SUPPORTED

    val isCurrentlyApplied: Boolean
        get() = execution == ExecutionOutcome.APPLIED &&
            (wasVerified || verification == VerificationStatus.ROLLBACK_PENDING) &&
            restoration?.success != true

    val needsUserAttention: Boolean
        get() = execution == ExecutionOutcome.FAILED ||
                execution == ExecutionOutcome.PARTIAL || error != null ||
                verification.isFailureOrDenied ||
                verification == VerificationStatus.ROLLBACK_PENDING ||
                verification == VerificationStatus.REQUIRES_VIP ||
                verification == VerificationStatus.REQUIRES_SHELL ||
                verification == VerificationStatus.REQUIRES_ROOT ||
                (execution == ExecutionOutcome.APPLIED && !wasVerified)

    fun withRestoration(
        restored: Boolean,
        details: String,
        reversible: Boolean,
        individuallyReversible: Boolean = reversible,
    ): OperationReport = copy(
        verification = if (restored) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.ROLLBACK_PENDING,
        newState = details,
        reversible = reversible,
        restoration = RestorationOutcome(restored, details),
        individuallyReversible = individuallyReversible,
        error = if (restored) null else error,
    )

    enum class AuthorizationRequirement {
        NORMAL,
        SHELL,
        ROOT,
        OEM,
        NONE,
    }

    enum class CompatibilityAssessment {
        SUPPORTED,
        UNVERIFIED,
        REQUIRES_PRIVILEGE,
        NOT_SUPPORTED,
    }

    enum class ExecutionOutcome {
        NOT_EXECUTED,
        APPLIED,
        PARTIAL,
        FAILED,
    }

    data class RestorationOutcome(
        val success: Boolean,
        val details: String,
    )

    companion object {

        fun notExecuted(
            action: String,
            method: String,
            reason: String,
            authorizationRequirement: AuthorizationRequirement = AuthorizationRequirement.NORMAL,
            verificationStatus: VerificationStatus = VerificationStatus.NOT_SUPPORTED,
            operationId: String? = null,
        ): OperationReport = OperationReport(
            action = action,
            method = method,
            authorizationRequirement = authorizationRequirement,
            compatibility = if (verificationStatus == VerificationStatus.NOT_SUPPORTED) {
                CompatibilityAssessment.NOT_SUPPORTED
            } else {
                CompatibilityAssessment.UNVERIFIED
            },
            execution = ExecutionOutcome.NOT_EXECUTED,
            verification = verificationStatus,
            previousState = null,
            newState = reason,
            reversible = false,
            restoration = null,
            error = null,
            operationId = operationId,
        )
    }
}
