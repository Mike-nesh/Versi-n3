package com.thapp.gamebooster.core.command

object PackageNames {
    private val pattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun valid(value: String): Boolean = value.length <= 255 && pattern.matches(value)
}
