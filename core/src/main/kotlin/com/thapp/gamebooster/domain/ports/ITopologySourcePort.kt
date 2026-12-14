package com.thapp.gamebooster.domain.ports

import com.thapp.gamebooster.domain.models.compat.NodePresence

interface ITopologySourcePort {
    fun read(path: String): String?
    fun children(path: String): List<String>?
    fun presence(path: String): NodePresence
}
