package com.thapp.gamebooster.core.net

object PathMtuPolicy {
    const val IPV6_MIN_MTU = 1280
    const val IPV4_MIN_RELAY_MTU = 576
    const val MAX_TUN_MTU = 1500
    const val MAX_REASONABLE_UNDERLAY_MTU = 9000

    fun safeTunMtu(observedUnderlayMtu: Int?, ipv6Required: Boolean): Int? {
        val link = observedUnderlayMtu ?: return null
        if (link !in IPV4_MIN_RELAY_MTU..MAX_REASONABLE_UNDERLAY_MTU)
            return null
        if (ipv6Required && link < IPV6_MIN_MTU) return null
        return minOf(link, MAX_TUN_MTU).takeIf {
            it >= (if (ipv6Required) IPV6_MIN_MTU else IPV4_MIN_RELAY_MTU)
        }
    }
}

class UnderlayMtuEpoch(
    private val preferredTunMtu: Int,
) {
    init { require(preferredTunMtu in 1280..1500) }

    data class State(
        val generation: Long,
        val networkHandle: Long?,
        val underlayMtu: Int?,
        val validated: Boolean,
        val effectiveTunMtu: Int?,
    )

    @Volatile private var state = State(
        generation = 0L, networkHandle = null,
        underlayMtu = null, validated = false, effectiveTunMtu = null,
    )

    @Synchronized
    fun changed(
        networkHandle: Long?,
        physicalMtu: Int?,
        internetValidated: Boolean,
    ): State {

        if (state.generation == Long.MAX_VALUE) {
            state = State(Long.MAX_VALUE, null, null, false, null)
            return state
        }
        val candidate = if (internetValidated && networkHandle != null &&
            networkHandle != 0L)
            PathMtuPolicy.safeTunMtu(physicalMtu, ipv6Required = true)
        else null
        val allowedHandle = if (candidate != null) networkHandle else null
        val allowedMtu = if (candidate != null) physicalMtu else null
        val allowedEffective = candidate?.coerceAtMost(preferredTunMtu)

        if (state.networkHandle == allowedHandle &&
            state.underlayMtu == allowedMtu &&
            state.validated == (candidate != null) &&
            state.effectiveTunMtu == allowedEffective) return state
        val next = state.generation + 1L
        state = State(
            generation = next,
            networkHandle = allowedHandle,
            underlayMtu = allowedMtu,
            validated = candidate != null,
            effectiveTunMtu = allowedEffective,
        )
        return state
    }

    fun readUnderlayMtuState(): State = state

    fun acceptsMtuForGeneration(generation: Long, maxPacketSize: Int): Boolean {
        val observed = state
        val mtu = observed.effectiveTunMtu
        return observed.validated && observed.generation == generation &&
            mtu != null && maxPacketSize in 1..mtu
    }
}
