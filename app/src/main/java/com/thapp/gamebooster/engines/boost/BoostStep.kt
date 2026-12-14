package com.thapp.gamebooster.engines.boost

data class BoostStep(
    val action: String,
    val method: String,
    val authorizationRequirement: String,
    val compatibilityStatus: String,
    val executionResult: ExecutionResult,
    val verificationResult: VerificationResult,
    val previousState: String,
    val newState: String,
    val reversible: Boolean,
    val restorationResult: String?,
) {
    enum class ExecutionResult {
        NOT_EXECUTED,
        APPLIED,
        FAILED,
    }

    enum class VerificationResult {
        NOT_APPLICABLE,
        NOT_VERIFIED,
        VERIFIED,
        FAILED,
    }
}
