package com.thapp.gamebooster.compat.report

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.PlatformCapabilities

class PlatformCapabilityFormatter(private val context: Context) {
    fun format(capabilities: PlatformCapabilities): String = buildString {
        appendLine(context.getString(R.string.platform_scope, capabilities.channel.name))
        appendLine(context.getString(R.string.platform_game, orUnknown(context, capabilities.ownGameMode)))
        appendLine(context.getString(R.string.platform_adpf, orUnknown(context, capabilities.preferredHintRateNanos)))
        appendLine(context.getString(R.string.platform_thermal, orUnknown(context, capabilities.thermalHeadroom),
            orUnknown(context,
            capabilities.thermalStatus)))
        appendLine(context.getString(R.string.platform_dns_freezer, orUnknown(context, capabilities.privateDnsMode),
            orUnknown(context,
            capabilities.freezerConfigured)))
        appendLine(context.getString(R.string.platform_candidates))
        capabilities.nodes.forEach { node ->
            appendLine(context.getString(R.string.platform_node, node.path, node.presence.name,
                orUnknown(context, node.value), orUnknown(context, node.writable)))
        }
    }.trim()
}

internal fun orUnknown(context: Context, value: Any?): String =
    value?.toString() ?: context.getString(R.string.topology_unknown)
