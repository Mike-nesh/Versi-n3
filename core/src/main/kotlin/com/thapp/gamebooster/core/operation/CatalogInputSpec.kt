package com.thapp.gamebooster.core.operation

object CatalogInputSpec {
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun acceptsCatalogInput(kind: String?, value: String?): Boolean = when (kind) {
        "package" -> value?.split(':', limit = 2)?.let {
            it.size == 2 && it[0] in setOf("add", "remove") && packageName.matches(it[1])
        } == true
        "mute_package" -> value == "off" || value?.split(':', limit = 2)?.let {
            it.size == 2 && it[0] in setOf("5", "15", "30", "60", "add", "remove") && packageName.matches(it[1])
        } == true
        "overlay" -> value?.split('|')?.let {
            it.size == 3 && it[0] in setOf("TOP_START", "TOP_END", "BOTTOM_START", "BOTTOM_END") &&
                it[1] in setOf("10", "14", "18") && it[2] in setOf("white", "green", "amber")
        } == true
        else -> false
    }
}
