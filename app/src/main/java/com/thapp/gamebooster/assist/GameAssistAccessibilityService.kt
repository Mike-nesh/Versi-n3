package com.thapp.gamebooster.assist

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.thapp.gamebooster.R
import androidx.core.content.edit

private const val ASSIST_BUTTON_TEXT_SP = 15f
private const val ASSIST_BUTTON_MIN_WIDTH_DP = 54
private const val ASSIST_BUTTON_MIN_HEIGHT_DP = 48
private const val ASSIST_BUTTON_PADDING_DP = 4
private const val ASSIST_CORNER_RADIUS_DP = 12
private const val ASSIST_OUTLINE_WIDTH_DP = 1
private const val ASSIST_BACKGROUND_RED = 29
private const val ASSIST_BACKGROUND_GREEN = 39
private const val ASSIST_BACKGROUND_BLUE = 55
private const val ASSIST_OUTLINE_RED = 77
private const val ASSIST_OUTLINE_GREEN = 188
private const val ASSIST_OUTLINE_BLUE = 218

class GameAssistAccessibilityService : AccessibilityService() {
    private var overlayView: View? = null
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private val preferencesListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_CONSENT || key == KEY_OVERLAY) main.post { refreshOverlay() }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs.registerOnSharedPreferenceChangeListener(preferencesListener)
        refreshOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun makeButton(label: String, onTap: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = ASSIST_BUTTON_TEXT_SP
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        minWidth = dp(ASSIST_BUTTON_MIN_WIDTH_DP)
        minHeight = dp(ASSIST_BUTTON_MIN_HEIGHT_DP)
        contentDescription = label
        isClickable = true
        isFocusable = true
        setOnClickListener { onTap() }
    }

    private fun refreshOverlay() {
        val allowed = prefs.getBoolean(KEY_CONSENT, false) && prefs.getBoolean(KEY_OVERLAY, false)
        if (!allowed) {
            removeOverlay()
            return
        }
        if (overlayView != null) return

        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ASSIST_BUTTON_PADDING_DP), dp(ASSIST_BUTTON_PADDING_DP),
                dp(ASSIST_BUTTON_PADDING_DP), dp(ASSIST_BUTTON_PADDING_DP))
            background = GradientDrawable().apply {
                setColor(Color.rgb(ASSIST_BACKGROUND_RED, ASSIST_BACKGROUND_GREEN, ASSIST_BACKGROUND_BLUE))
                cornerRadius = dp(ASSIST_CORNER_RADIUS_DP).toFloat()
                setStroke(dp(ASSIST_OUTLINE_WIDTH_DP), Color.rgb(ASSIST_OUTLINE_RED,
                    ASSIST_OUTLINE_GREEN, ASSIST_OUTLINE_BLUE))
            }
            addView(makeButton(getString(R.string.common_back)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
            })
            addView(makeButton(getString(R.string.gb2_assist_home)) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            })
            addView(makeButton(getString(R.string.gb2_assist_notifications)) {
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            })
            addView(makeButton(getString(R.string.common_hide)) {
                prefs.edit { putBoolean(KEY_OVERLAY, false) }
            })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            x = 0
        }
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (runCatching { wm.addView(view, params) }.isSuccess) overlayView = view
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        overlayView = null
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(view) }
    }

    override fun onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferencesListener)
        removeOverlay()
        super.onDestroy()
    }

    companion object {
        const val PREFS = "gb2_assist_settings"
        const val KEY_CONSENT = "assist_explicit_consent"
        const val KEY_OVERLAY = "assist_overlay_visible"
    }
}
