package com.thapp.gamebooster.core.legal

/**
 * Represents an immutable installed application version identifier.
 * Keeps in-app Privacy Policy & Terms synchronized with Gradle versionName / versionCode.
 */
data class AppVersionStamp(
    val versionName: String,
    val versionCode: Long,
) {
    init {
        require(versionName.isNotBlank()) { "versionName must not be blank" }
        require(versionCode > 0L) { "versionCode must be positive" }
    }
}

/**
 * Recorded user acceptance bound to an exact application versionName and versionCode.
 */
data class LegalAcceptanceRecord(
    val versionCode: Long,
    val versionName: String,
    val acceptedAtMillis: Long,
)

/**
 * Evaluated legal/privacy acceptance state for the currently installed build.
 */
data class LegalPolicyState(
    val currentVersion: AppVersionStamp,
    val acceptedRecord: LegalAcceptanceRecord? = null,
    val isCurrentVersionAccepted: Boolean = false,
    val needsUpdateReconfirmation: Boolean = false,
)

object LegalPolicyEvaluator {
    fun evaluate(
        current: AppVersionStamp,
        record: LegalAcceptanceRecord?,
    ): LegalPolicyState {
        val acceptedForCurrent = record != null &&
            record.versionCode == current.versionCode &&
            record.versionName == current.versionName
        val updatedSinceAcceptance = record != null && !acceptedForCurrent
        return LegalPolicyState(
            currentVersion = current,
            acceptedRecord = record,
            isCurrentVersionAccepted = acceptedForCurrent,
            needsUpdateReconfirmation = updatedSinceAcceptance,
        )
    }
}
