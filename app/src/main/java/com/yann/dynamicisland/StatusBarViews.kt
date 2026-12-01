package com.yann.dynamicisland

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.view.View
import kotlin.math.ceil
import kotlin.math.max

/** Dasar view status bar: warna (putih/hitam, animasi), ukuran, dan efek blur saat tertimpa pill. */
abstract class SbBase(ctx: Context) : View(ctx) {

    private val density = ctx.resources.displayMetrics.density

    var scaleF = 1f
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    var tint = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    private var tintTarget = Color.WHITE
    private var tintAnim: ValueAnimator? = null
    private var blurOn = false
    private var blurT = 0f
    private var blurAnim: ValueAnimator? = null

    protected fun u(v: Float) = v * density * scaleF
    protected fun barH() = ceil(24f * density * scaleF).toInt()

    protected fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    /** Putih di latar gelap, hitam di latar terang. */
    fun setDark(dark: Boolean) {
        val to = if (dark) Color.BLACK else Color.WHITE
        if (to == tintTarget) return
        tintTarget = to
        tintAnim?.cancel()
        tintAnim = ValueAnimator.ofObject(ArgbEvaluator(), tint, to).apply {
            duration = 220L
            addUpdateListener { tint = it.animatedValue as Int }
            start()
        }
    }

    /** Blur + redup saat pill menyentuh elemen ini supaya tidak bertumpuk. */
    fun setBlurred(on: Boolean) {
        if (on == blurOn) return
        blurOn = on
        blurAnim?.cancel()
        blurAnim = ValueAnimator.ofFloat(blurT, if (on) 1f else 0f).apply {
            duration = 220L
            addUpdateListener { applyBlur(it.animatedValue as Float) }
            start()
        }
    }

    private fun applyBlur(t: Float) {
        blurT = t
        alpha = 1f - 0.85f * t
        if (Build.VERSION.SDK_INT >= 31) {
            if (t > 0.02f) {
                val r = 9f * density * t
                setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            } else {
                setRenderEffect(null)
            }
        }
    }

    override fun onDetachedFromWindow() {
        tintAnim?.cancel()
        blurAnim?.cancel()
        super.onDetachedFromWindow()
    }
}

/** Jam gaya iPhone + ikon bulan kalau mode jangan ganggu aktif. */
class SbClockView(ctx: Context) : SbBase(ctx) {

    var time = "9:41"
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    var dnd = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val moon = Path()
    private val cut = Path()

    override fun onMeasure(w: Int, h: Int) {
        paint.textSize = u(16.5f)
        val extra = if (dnd) u(19f) else 0f
        setMeasuredDimension(ceil(paint.measureText(time) + extra + u(2f)).toInt(), barH())
    }

    override fun onDraw(canvas: Canvas) {
        paint.textSize = u(16.5f)
        paint.color = tint
        val fm = paint.fontMetrics
        val cy = height / 2f
        canvas.drawText(time, 0f, cy - (fm.ascent + fm.descent) / 2f, paint)
        if (dnd) {
            val tw = paint.measureText(time)
            val cx = tw + u(11f)
            val r = u(5.6f)
            moon.reset()
            moon.addCircle(cx, cy, r, Path.Direction.CW)
            cut.reset()
            cut.addCircle(cx + u(2.6f), cy - u(1.8f), r * 0.85f, Path.Direction.CW)
            moon.op(cut, Path.Op.DIFFERENCE)
            fill.color = tint
            canvas.drawPath(moon, fill)
        }
    }
}

/** Batang sinyal + wifi. */
class SbSignalView(ctx: Context) : SbBase(ctx) {

    /** 0..4 */
    var level = 4
        set(value) {
            if (field != value) { field = value; invalidate() }
        }

    /** -1 = tidak pakai wifi, 0..3 = kuat sinyal wifi */
    var wifi = -1
        set(value) {
            if (field != value) {
                val relayout = (field < 0) != (value < 0)
                field = value
                if (relayout) requestLayout()
                invalidate()
            }
        }

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    private fun barsWidth() = u(4 * 3.2f + 3 * 1.6f)
    private fun wifiWidth() = u(17f)

    override fun onMeasure(w: Int, h: Int) {
        val extra = if (wifi >= 0) u(5f) + wifiWidth() else 0f
        setMeasuredDimension(ceil(barsWidth() + extra + u(1f)).toInt(), barH())
    }

    override fun onDraw(canvas: Canvas) {
        val base = height / 2f + u(6f)
        val heights = floatArrayOf(4.5f, 7f, 9.5f, 12f)
        val bw = u(3.2f)
        for (i in 0 until 4) {
            val x = i * (bw + u(1.6f))
            val hh = u(heights[i])
            bar.color = withAlpha(tint, if (i < level) 255 else 90)
            rect.set(x, base - hh, x + bw, base)
            canvas.drawRoundRect(rect, u(1f), u(1f), bar)
        }
        if (wifi >= 0) {
            val cx = barsWidth() + u(5f) + wifiWidth() / 2f
            val by = base
            arc.strokeWidth = u(2.1f)
            val radii = floatArrayOf(5.5f, 9f, 12.5f)
            for (i in 0 until 3) {
                arc.color = withAlpha(tint, if (i < max(1, wifi)) 255 else 90)
                val r = u(radii[i])
                rect.set(cx - r, by - r, cx + r, by + r)
                canvas.drawArc(rect, 228f, 84f, false, arc)
            }
            bar.color = tint
            canvas.drawCircle(cx, by - u(0.8f), u(1.8f), bar)
        }
    }
}

/** Baterai ala iOS: persen di dalam, hijau saat dicas, merah saat hampir habis. */
class SbBatteryView(ctx: Context) : SbBase(ctx) {

    var pct = 100
    var charging = false
    var showPct = true
        set(value) {
            if (field != value) { field = value; requestLayout(); invalidate() }
        }

    fun set(p: Int, c: Boolean) {
        val relayout = c != charging
        pct = p.coerceIn(0, 100)
        charging = c
        if (relayout) requestLayout()
        invalidate()
    }

    private val green = Color.parseColor("#30D158")
    private val red = Color.parseColor("#FF453A")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val bolt = Path()

    private fun boltExtra() = if (charging && showPct) u(9f) else 0f
    private fun bodyW() = u(26f)
    private fun bodyH() = u(12.5f)

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(
            ceil(boltExtra() + bodyW() + u(1f) + u(1.8f) + u(1f)).toInt(), barH()
        )
    }

    private fun boltPath(l: Float, t: Float, w: Float, h: Float) {
        bolt.reset()
        bolt.moveTo(l + w * 0.62f, t)
        bolt.lineTo(l + w * 0.08f, t + h * 0.56f)
        bolt.lineTo(l + w * 0.46f, t + h * 0.56f)
        bolt.lineTo(l + w * 0.34f, t + h)
        bolt.lineTo(l + w * 0.92f, t + h * 0.4f)
        bolt.lineTo(l + w * 0.54f, t + h * 0.4f)
        bolt.close()
    }

    override fun onDraw(canvas: Canvas) {
        val left = boltExtra()
        val bh = bodyH()
        val bw = bodyW()
        val top = height / 2f - bh / 2f
        val fillColor = when {
            charging -> green
            pct <= 20 -> red
            else -> tint
        }

        // bingkai
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = u(1f)
        paint.color = withAlpha(tint, 110)
        rect.set(left + u(0.5f), top + u(0.5f), left + bw - u(0.5f), top + bh - u(0.5f))
        canvas.drawRoundRect(rect, u(3.8f), u(3.8f), paint)

        // kepala baterai
        paint.style = Paint.Style.FILL
        paint.color = withAlpha(tint, 110)
        rect.set(left + bw + u(1f), height / 2f - u(2.1f), left + bw + u(2.8f), height / 2f + u(2.1f))
        canvas.drawRoundRect(rect, u(0.9f), u(0.9f), paint)

        // isi
        val pad = u(1.6f)
        val maxW = bw - pad * 2
        val fw = max(u(3f), maxW * pct / 100f)
        val fl = left + pad
        val fr = fl + fw
        paint.color = fillColor
        rect.set(fl, top + pad, fr, top + bh - pad)
        canvas.drawRoundRect(rect, u(2.4f), u(2.4f), paint)

        val onFill = if (fillColor == tint) (if (tint == Color.WHITE) Color.BLACK else Color.WHITE)
        else if (fillColor == green) Color.BLACK else Color.WHITE

        if (showPct) {
            text.textSize = u(9.5f)
            val s = pct.toString()
            val fm = text.fontMetrics
            val cx = left + bw / 2f
            val cy = height / 2f - (fm.ascent + fm.descent) / 2f
            canvas.save()
            canvas.clipRect(fl, 0f, fr, height.toFloat())
            text.color = onFill
            canvas.drawText(s, cx, cy, text)
            canvas.restore()
            canvas.save()
            canvas.clipRect(fr, 0f, left + bw, height.toFloat())
            text.color = tint
            canvas.drawText(s, cx, cy, text)
            canvas.restore()
            if (charging) {
                paint.color = green
                boltPath(0f, height / 2f - u(5.5f), u(7.5f), u(11f))
                canvas.drawPath(bolt, paint)
            }
        } else if (charging) {
            paint.color = onFill
            boltPath(left + bw / 2f - u(3.2f), height / 2f - u(4.2f), u(6.4f), u(8.4f))
            canvas.drawPath(bolt, paint)
        }
    }
}
