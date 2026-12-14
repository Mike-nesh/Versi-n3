package com.thapp.gamebooster.core.net

class DnsDomainRules(
    enabled: Boolean = false,
    blockedDomains: Collection<String> = emptyList(),
) {
    val active: Boolean = enabled
    val blocked: Set<String> = blockedDomains.map { normalize(it) }
        .toSet().also { require(it.size <= MAX_DOMAINS) }

    fun denies(hostname: String): Boolean {
        if (!active) return false
        val normalized = hostname.trimEnd('.').lowercase()
        return blocked.any {
            normalized == it || normalized.endsWith(".$it")
        }
    }

    companion object {
        const val MAX_DOMAINS = 256

        fun normalize(input: String): String {
            val domain = input.trim().trimEnd('.').lowercase()
            require(domain.length in 3..253 && domain.contains('.'))
            require(domain.all { ch -> ch.code in 33..126 })
            val labels = domain.split('.')
            require(labels.all { label ->
                label.length in 1..63 &&
                    label.first() != '-' && label.last() != '-' &&
                    label.all { ch ->
                        ch in 'a'..'z' || ch in '0'..'9' || ch == '-' ||
                            ch == '_'
                    }
            }) { "Invalid DNS hostname" }
            return domain
        }
    }
}
