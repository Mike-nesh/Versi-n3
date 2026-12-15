package com.thapp.gamebooster.core.net

sealed interface FlowQosClass {
    data object Denied : FlowQosClass

    data object Blocked : FlowQosClass
    data object Unmetered : FlowQosClass

    data class Limited(val uid: Int) : FlowQosClass {
        init {
            require(uid >= VpnFlowAdmission.FIRST_APPLICATION_UID)
        }
    }
}
