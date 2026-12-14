package com.thapp.gamebooster.ui.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.core.content.edit

data class AppearancePrefsState(
    val fontScalePercent: Int = DEFAULT_FONT_SCALE_PERCENT,
    val reduceAnimations: Boolean = false,
    val immersiveMode: Boolean = false,
    val onboardingCompleted: Boolean = false,
) {
    companion object {
        const val MIN_FONT_SCALE_PERCENT = 85
        const val DEFAULT_FONT_SCALE_PERCENT = 100
        const val MAX_FONT_SCALE_PERCENT = 150
        val FONT_SCALE_OPTIONS = listOf(85, 100, 115, 130, 150)
    }
}

@Singleton
class AppearancePreferences @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(readState())
    val state: StateFlow<AppearancePrefsState> = mutableState.asStateFlow()

    fun setFontScalePercent(percent: Int) {
        val clamped = percent.coerceIn(
            AppearancePrefsState.MIN_FONT_SCALE_PERCENT,
            AppearancePrefsState.MAX_FONT_SCALE_PERCENT,
        )
        prefs.edit { putInt(KEY_FONT_SCALE_PERCENT, clamped) }
        mutableState.value = readState()
    }

    fun setReduceAnimations(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_REDUCE_ANIMATIONS, enabled) }
        mutableState.value = readState()
    }

    fun setImmersiveMode(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_IMMERSIVE_MODE, enabled) }
        mutableState.value = readState()
    }

    fun completeOnboarding() {
        if (mutableState.value.onboardingCompleted) return
        prefs.edit { putBoolean(KEY_ONBOARDING_COMPLETED, true) }
        mutableState.value = readState()
    }

    private fun readState(): AppearancePrefsState = AppearancePrefsState(
        fontScalePercent = prefs.getInt(
            KEY_FONT_SCALE_PERCENT,
            AppearancePrefsState.DEFAULT_FONT_SCALE_PERCENT,
        ).coerceIn(
            AppearancePrefsState.MIN_FONT_SCALE_PERCENT,
            AppearancePrefsState.MAX_FONT_SCALE_PERCENT,
        ),
        reduceAnimations = prefs.getBoolean(KEY_REDUCE_ANIMATIONS, false),
        immersiveMode = prefs.getBoolean(KEY_IMMERSIVE_MODE, false),
        onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false),
    )

    private companion object {
        const val PREFS_NAME = "gb_appearance_prefs"
        const val KEY_FONT_SCALE_PERCENT = "font_scale_percent"
        const val KEY_REDUCE_ANIMATIONS = "reduce_animations"
        const val KEY_IMMERSIVE_MODE = "immersive_mode"
        const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    }
}
