package com.thapp.gamebooster.infrastructure.system_apis

import android.view.Window
import javax.inject.Inject

class WindowDisplayModeAdapter @Inject constructor() {
    fun requestOwnedWindowMode(window: Window, modeId: Int?): Boolean {
        if (modeId != null && modeId <= 0) return false
        return runCatching {
            val attributes = window.attributes
            attributes.preferredDisplayModeId = modeId ?: 0
            window.attributes = attributes
            window.attributes.preferredDisplayModeId == (modeId ?: 0)
        }.getOrDefault(false)
    }
}
