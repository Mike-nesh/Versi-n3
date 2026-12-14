package com.thapp.gamebooster.ui.design.components

import androidx.annotation.StringRes
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.core.result.VerificationStatus.APPLIED_NOT_VERIFIED
import com.thapp.gamebooster.core.result.VerificationStatus.APPLIED_VERIFIED
import com.thapp.gamebooster.core.result.VerificationStatus.AUTHORIZATION_DENIED
import com.thapp.gamebooster.core.result.VerificationStatus.FAILED
import com.thapp.gamebooster.core.result.VerificationStatus.NOT_APPLICABLE
import com.thapp.gamebooster.core.result.VerificationStatus.NOT_SUPPORTED
import com.thapp.gamebooster.core.result.VerificationStatus.NOT_VERIFIED
import com.thapp.gamebooster.core.result.VerificationStatus.REQUIRES_ROOT
import com.thapp.gamebooster.core.result.VerificationStatus.REQUIRES_SHELL
import com.thapp.gamebooster.core.result.VerificationStatus.REQUIRES_VIP
import com.thapp.gamebooster.core.result.VerificationStatus.ROLLBACK_FAILED
import com.thapp.gamebooster.core.result.VerificationStatus.ROLLBACK_PENDING
import com.thapp.gamebooster.core.result.VerificationStatus.VERIFIED

@StringRes
fun VerificationStatus.labelResource(): Int = when (this) {
    APPLIED_VERIFIED, VERIFIED -> R.string.verification_verified
    APPLIED_NOT_VERIFIED -> R.string.verification_unconfirmed
    FAILED -> R.string.verification_failed
    NOT_SUPPORTED -> R.string.verification_unsupported
    REQUIRES_VIP -> R.string.verification_vip
    REQUIRES_SHELL -> R.string.verification_shell
    REQUIRES_ROOT -> R.string.verification_root
    AUTHORIZATION_DENIED -> R.string.verification_denied
    ROLLBACK_PENDING -> R.string.verification_rollback_pending
    ROLLBACK_FAILED -> R.string.verification_rollback_failed
    NOT_VERIFIED -> R.string.verification_unverified
    NOT_APPLICABLE -> R.string.verification_not_applicable
}
