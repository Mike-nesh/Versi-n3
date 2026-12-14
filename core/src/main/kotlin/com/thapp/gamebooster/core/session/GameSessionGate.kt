package com.thapp.gamebooster.core.session

fun interface GameSessionGate {
    fun isSessionIdle(): Boolean
}
