package com.yann.dynamicisland

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.min
import kotlin.math.sin

/** Bulatan merah (cincin) dengan titik merah berdenyut di tengah. Dipakai di pill saat timer berjalan. */
class RecDotView(ctx: Context) : View(ctx) {

    private val red = Color.parseColor("#FF453A")
    private val stroke = 1.8f * ctx.resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = red
        strokeWidth = stroke
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }

    var active = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val r = min(w, h) / 2f - stroke
        canvas.drawCircle(cx, cy, r, ring)
        val t = (SystemClock.uptimeMillis() % 1200L) / 1200f
        val beat = if (active) 0.5f + 0.5f * sin(t * 2f * Math.PI.toFloat()) else 1f
        dot.alpha = (150 + 105 * beat).toInt()
        canvas.drawCircle(cx, cy, r * (0.38f + 0.12f * beat), dot)
        if (active) postInvalidateDelayed(40)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && active) invalidate()
    }
}
