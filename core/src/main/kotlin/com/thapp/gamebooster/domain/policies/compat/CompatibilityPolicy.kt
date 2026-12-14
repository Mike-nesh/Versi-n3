package com.thapp.gamebooster.domain.policies.compat

import com.thapp.gamebooster.core.operation.OperationMode
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode

object CompatibilityPolicy {
    fun channelReady(
        mode: AuthorizationMode,
        uid: Int?,
        running: Boolean,
        granted: Boolean,
    ): Boolean = when (mode) {
        AuthorizationMode.NORMAL -> true
        AuthorizationMode.SHELL_LEGACY,
        AuthorizationMode.SHELL_TLS -> running && granted && uid == 2000
        AuthorizationMode.ROOT_DIRECT -> running && granted && uid == 0
        AuthorizationMode.UNAVAILABLE -> false
    }

    fun acceptsAuthorizationMode(required: OperationMode, selected: AuthorizationMode): Boolean = when (required) {
        OperationMode.NORMAL -> true
        OperationMode.ROOT -> selected == AuthorizationMode.ROOT_DIRECT
        OperationMode.SHELL -> selected == AuthorizationMode.SHELL_LEGACY ||
            selected == AuthorizationMode.SHELL_TLS ||
            selected == AuthorizationMode.ROOT_DIRECT
    }
}
