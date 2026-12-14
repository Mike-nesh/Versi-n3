package com.thapp.gamebooster.core.shell

object AdbShellHandoffProtocol {
    const val AUTHORITY = "com.thapp.gamebooster.shell.handoff"
    const val REGISTER = "register_v1"
    const val EXTRA_BINDER = "shell_binder"
    const val EXTRA_GENERATION = "generation"
    const val EXTRA_ACCEPTED = "accepted"
    const val EXTRA_CLIENT_LEASE = "client_lease"
    const val SHELL_PACKAGE = "com.android.shell"
    const val PROVIDER_TAG = "gamebooster-shell"

    const val MIN_APP_UID = 10_000
    const val MAX_APP_UID = 199_999

    private val tokenPattern = Regex("[A-Za-z0-9_-]{32,96}")

    fun acceptsToken(token: String): Boolean = tokenPattern.matches(token)
}
