package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.compat.detector.TopologySource
import com.thapp.gamebooster.domain.models.compat.NodePresence
import org.json.JSONObject

internal class CapturedTopologySource(raw: String) : TopologySource {
    private val root = JSONObject(raw)
    val uid: Int get() = root.getInt("uid")
    override fun read(path: String): String? = root.getJSONObject("reads").let {
        if (it.isNull(path)) null else it.getString(path)
    }
    override fun children(path: String): List<String>? = root.getJSONObject("children").optJSONArray(path)
        ?.let { values -> (0 until values.length()).map(values::getString) }
    override fun presence(path: String): NodePresence = root.getJSONObject("presence").optString(path)
        .let { rawValue -> NodePresence.entries.firstOrNull { it.name == rawValue } ?: NodePresence.UNKNOWN }
    fun writable(path: String): Boolean? = root.getJSONObject("writable").let {
        if (it.isNull(path)) null else it.getBoolean(path)
    }
}
