package com.thapp.gamebooster.monitor.overlay

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import com.thapp.gamebooster.monitor.MonitorSnapshot

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val renderer = OverlayRenderer(context)

    @Volatile
    private var config: OverlayConfig = OverlayConfig.Default

    @Volatile
    private var snapshot: MonitorSnapshot? = null

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    fun applyConfig(newConfig: OverlayConfig) {
        val sanitized = newConfig.sanitized()
        val changed = config != sanitized
        config = sanitized
        if (changed) {
            post {
                requestLayout()
                invalidate()
            }
        } else {
            postInvalidate()
        }
    }

    fun submitSnapshot(newSnapshot: MonitorSnapshot) {
        val alertChanged = snapshot?.thermalAlert != newSnapshot.thermalAlert
        snapshot = newSnapshot
        if (alertChanged) post { requestLayout() }
        postInvalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val currentConfig = config
        if (!currentConfig.hasAnyVisibleField) {
            setMeasuredDimension(0, 0)
            return
        }

        val (boxWidth, boxHeight) = renderer.measureBox(
            config = currentConfig,
            density = resources.displayMetrics.density,
            textSizePx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                currentConfig.textSizeSp, resources.displayMetrics),
            alert = snapshot?.thermalAlert,
        )
        setMeasuredDimension(
            resolveSize(boxWidth, widthMeasureSpec),
            resolveSize(boxHeight, heightMeasureSpec),
        )
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        requestLayout()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val currentConfig = config
        if (!currentConfig.hasAnyVisibleField) return

        val currentSnapshot = snapshot ?: return

        renderer.render(
            canvas = canvas,
            config = currentConfig,
            snapshot = currentSnapshot,
            density = resources.displayMetrics.density,
            textSizePx = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                currentConfig.textSizeSp, resources.displayMetrics),
        )
    }
}
