package com.thapp.gamebooster.ui.permissions

enum class PermissionId {
    OVERLAY,
    USAGE_ACCESS,
    DO_NOT_DISTURB,
    NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    ACCESSIBILITY,
}

enum class PermissionStatus {
    GRANTED,
    NOT_GRANTED,
    NOT_AVAILABLE,
    REQUIRES_USER_ACTION,
}

data class PermissionUiModel(
    val id: PermissionId,
    val titleRes: Int,
    val descriptionRes: Int,
    val status: PermissionStatus,
    val canOpenSystemSettings: Boolean,
)
