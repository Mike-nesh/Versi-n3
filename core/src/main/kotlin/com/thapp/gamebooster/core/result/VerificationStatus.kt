package com.thapp.gamebooster.core.result

enum class VerificationStatus {
    APPLIED_VERIFIED,
    APPLIED_NOT_VERIFIED,
    FAILED,
    NOT_SUPPORTED,
    REQUIRES_VIP,
    REQUIRES_SHELL,
    REQUIRES_ROOT,
    AUTHORIZATION_DENIED,
    ROLLBACK_PENDING,
    ROLLBACK_FAILED,

    VERIFIED,
    NOT_VERIFIED,
    NOT_APPLICABLE;

    val isConfirmedSuccess: Boolean
        get() = this == APPLIED_VERIFIED || this == VERIFIED

    val isFailureOrDenied: Boolean
        get() = this == FAILED ||
                this == AUTHORIZATION_DENIED ||
                this == ROLLBACK_FAILED

}
