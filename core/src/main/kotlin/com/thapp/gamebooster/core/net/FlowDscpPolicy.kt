package com.thapp.gamebooster.core.net

object FlowDscpPolicy {
    const val BACKGROUND_CS1_TOS = 0x20

    fun socketHint(
        classification: FlowQosClass,
        userOptedIn: Boolean,
    ): Int? = when {
        !userOptedIn -> null
        classification is FlowQosClass.Limited -> BACKGROUND_CS1_TOS
        else -> null
    }
}
