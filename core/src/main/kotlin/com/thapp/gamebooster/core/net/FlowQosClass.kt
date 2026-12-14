package com.thapp.gamebooster.core.net

sealed interface FlowQosClass {
    data object Denied : FlowQosClass

    data object Blocked : FlowQosClass
    data object Unmetered : FlowQosClass

    data class Limited(val uid: Int) : FlowQosClass {
        init {
            require(uid >= UidBandwidthLimiter.FIRST_APP_UID)
        }
    }
}
