@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.theme

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween

/**
 * Tokens de movimiento: duraciones (ms) y curvas. Quien anime debe respetar
 * `LocalReduceAnimations` / `DeviceProfile.reduceMotion` y usar `snap()` o `EnterTransition.None`.
 */
object Motion {
    const val DurationFast = 120
    const val DurationStandard = 180
    const val DurationSlow = 300
    const val DurationCount = 600
    const val DurationPulse = 2_400

    val EasingStandard: Easing = FastOutSlowInEasing
    val EasingLinear: Easing = LinearEasing

    /** Fundidos y cambios de ruta. */
    fun <T> standard(): TweenSpec<T> = tween(DurationStandard, easing = EasingStandard)

    /** Contadores que suben de valor. */
    fun <T> count(): TweenSpec<T> = tween(DurationCount, easing = EasingStandard)

    /** Pulso continuo (escudo activo). */
    fun pulse(): InfiniteRepeatableSpec<Float> =
        infiniteRepeatable(tween(DurationPulse, easing = EasingLinear), RepeatMode.Restart)
}
