package com.thapp.gamebooster.ui.shell

import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.core.legal.AppVersionStamp
import com.thapp.gamebooster.core.legal.LegalPolicyState
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState

object ShellContract {
    enum class Mode { NORMAL, ADB, ROOT }

    data class State(
        val mode: Mode = Mode.NORMAL,
        val vipActive: Boolean = false,
        val legalState: LegalPolicyState = LegalPolicyState(
            currentVersion = AppVersionStamp(
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
            ),
        ),
    ) : UiState

    sealed interface Intent : UiIntent {
        data object RefreshVip : Intent
        data object AcceptLegalTerms : Intent
    }

    sealed interface Effect : UiEffect
}
