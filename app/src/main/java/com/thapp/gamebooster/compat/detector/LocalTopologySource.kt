package com.thapp.gamebooster.compat.detector

import com.thapp.gamebooster.domain.models.compat.NodePresence
import java.io.File
import javax.inject.Inject

class LocalTopologySource @Inject constructor() : TopologySource {

    private companion object {
        const val MAX_NODE_TEXT_BYTES = 16_384
        const val MAX_CHILD_ENTRIES = 512
    }
    override fun read(path: String): String? = try {
        File(path).inputStream().use { stream -> readBoundedUtf8(stream) }
    } catch (_: Exception) {
        null
    }

    private fun readBoundedUtf8(stream: java.io.InputStream): String? {
        val data = ByteArray(MAX_NODE_TEXT_BYTES + 1)
        var size = 0
        while (size < data.size) {
            val count = stream.read(data, size, data.size - size)
            if (count < 0) break
            size += count
        }
        return if (size > MAX_NODE_TEXT_BYTES) null else String(data, 0, size, Charsets.UTF_8).trim()
    }

    override fun children(path: String): List<String>? = try {
        File(path).list()?.takeIf { it.size <= MAX_CHILD_ENTRIES }?.toList()
    } catch (_: Exception) {
        null
    }

    override fun presence(path: String): NodePresence = try {
        val node = File(path)
        when {
            node.exists() -> NodePresence.PRESENT
            node.parentFile?.canRead() == true -> NodePresence.ABSENT
            else -> NodePresence.UNKNOWN
        }
    } catch (_: Exception) {
        NodePresence.UNKNOWN
    }
}
