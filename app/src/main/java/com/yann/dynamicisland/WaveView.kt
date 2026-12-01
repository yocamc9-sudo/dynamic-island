package com.yann.dynamicisland

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** Batang-batang gelombang yang bergerak saat musik diputar. */
class WaveView(ctx: Context) : View(ctx) {

    private val bars = 5
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FF9F0A") }

    var playing = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bw = w / (bars * 2 - 1)
        val t = SystemClock.uptimeMillis() / 1000f
        for (i in 0 until bars) {
            val f = if (playing) 0.3f + 0.7f * abs(sin(t * (3f + i * 1.4f) + i)) else 0.2f
            val bh = h * f
            val x = i * bw * 2
            canvas.drawRoundRect(x, (h - bh) / 2, x + bw, (h + bh) / 2, bw / 2, bw / 2, paint)
        }
        if (playing) postInvalidateDelayed(50)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible && playing) invalidate()
    }
}
