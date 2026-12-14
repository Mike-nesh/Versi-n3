package com.thapp.gamebooster.session

sealed interface SessionState {

    data object Idle : SessionState

    data class Active(
        val packageName: String,
        val gameLabel: String,
        val startedAtMillis: Long,
    ) : SessionState

    data class Ending(
        val packageName: String,
        val gameLabel: String,
        val startedAtMillis: Long,
    ) : SessionState
}
