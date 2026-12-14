package com.thapp.gamebooster.core.shell

sealed class LocalQuery {
    data object Selinux : LocalQuery()
    class Property(val key: String) : LocalQuery() {
        init { require(key in allowedProperties) }
    }
    val arguments: List<String> get() = when (this) {
        Selinux -> listOf("/system/bin/getenforce")
        is Property -> listOf("/system/bin/getprop", key)
    }
    companion object {
        private val allowedProperties = setOf("ro.mi.os.version.incremental", "ro.mi.os.version.name",
            "ro.miui.ui.version.name", "ro.miui.ui.version.code", "ro.build.version.incremental",
            "ro.build.version.oneui", "ro.lineage.version", "ro.modversion", "ro.build.version.oplusrom",
            "ro.mot.build.customerid")
    }
}
