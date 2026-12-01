package com.yann.dynamicisland

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Pill ala Dynamic Island.
 *  - kecil (COLLAPSED), banner melebar (BANNER), popup lonjong ke bawah (FULL)
 *  - tap 1x  : buka popup (balas / tandai dibaca / kontrol musik / terima-tolak telepon)
 *  - tap 2x  : buka aplikasinya
 */
class IslandView(private val ctx: Context) {

    companion object { const val MUSIC_KEY = "music" }

    private enum class State { COLLAPSED, BANNER, FULL }

    private var state = State.COLLAPSED
    private var cur: IslandItem? = null          // item yang sedang/akan ditampilkan
    private var idleItem: IslandItem? = null     // item cadangan (musik)
    private var pendingItem: IslandItem? = null  // notifikasi yang datang saat popup terbuka
    private var added = false
    private var animator: ValueAnimator? = null

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics
    ).toInt()

    // Ukuran dibaca dari pengaturan (bisa diubah dari app)
    private val collapsedW get() = dp(Prefs.get(ctx, Prefs.W))
    private val collapsedH get() = dp(Prefs.get(ctx, Prefs.H))
    private val expandedW get() = dp(Prefs.get(ctx, Prefs.EW))
    private val showMillis get() = Prefs.get(ctx, Prefs.SHOW) * 1000L
    private val bannerH = dp(76)

    private val bg = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = dp(17).toFloat()
    }

    private fun chip(label: String, color: Int, onClick: () -> Unit) = TextView(ctx).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat() }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { setMargins(dp(3), 0, dp(3), 0) }
        setOnClickListener { onClick() }
    }

    // ---------- Header (ikon + judul + teks) ----------
    private val icon = ImageView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) }
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { setColor(Color.DKGRAY); cornerRadius = dp(10).toFloat() }
        clipToOutline = true
    }
    private val title = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val body = TextView(ctx).apply {
        setTextColor(Color.parseColor("#B3FFFFFF"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val texts = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        addView(title)
        addView(body)
    }
    private val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(icon)
        addView(texts)
    }

    // ---------- Bagian popup (balas + tombol) ----------
    private val replyBox = EditText(ctx).apply {
        hint = "Balas…"
        setHintTextColor(Color.GRAY)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_SEND
        background = GradientDrawable().apply { setColor(Color.parseColor("#2C2C2E")); cornerRadius = dp(20).toFloat() }
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEND) { sendReply(); true } else false
        }
    }
    private val sendBtn = chip("Kirim", Color.parseColor("#0A84FF")) { sendReply() }.apply {
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(6) }
    }
    private val replyRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, 0)
        addView(replyBox)
        addView(sendBtn)
    }
    private val actionRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(10), 0, 0)
    }
    private val extra = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(replyRow)
        addView(actionRow)
    }
    private val content = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(12), dp(18), dp(14))
        alpha = 0f
        addView(header)
        addView(extra)
    }

    // ---------- Gestur ----------
    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (state == State.FULL) {
                collapse()
            } else {
                cur?.let { bind(it); openFull() }
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            cur?.onOpen?.invoke()
            collapse()
            return true
        }
    })

    private val root = FrameLayout(ctx).apply {
        background = bg
        addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                if (state == State.FULL) collapse()
                true
            } else gestures.onTouchEvent(ev)
        }
        setOnKeyListener { _, keyCode, ev ->
            if (keyCode == KeyEvent.KEYCODE_BACK && ev.action == KeyEvent.ACTION_UP) {
                collapse(); true
            } else false
        }
    }

    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

    private val params = WindowManager.LayoutParams(
        collapsedW, collapsedH,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        y = dp(Prefs.get(ctx, Prefs.TOP))
    }

    private val collapseRunnable = Runnable { collapse() }

    // ====================== API publik ======================

    fun show() {
        if (added) return
        wm.addView(root, params)
        added = true
    }

    fun hide() {
        handler.removeCallbacks(collapseRunnable)
        animator?.cancel()
        if (added) {
            try { wm.removeView(root) } catch (_: Exception) {}
            added = false
        }
        state = State.COLLAPSED
        cur = null; idleItem = null; pendingItem = null
    }

    /** Terapkan ulang ukuran/posisi dari pengaturan (live preview). */
    fun applySettings() {
        handler.post {
            if (!added) return@post
            params.y = dp(Prefs.get(ctx, Prefs.TOP))
            if (state == State.COLLAPSED) {
                params.width = collapsedW
                params.height = collapsedH
                bg.cornerRadius = min(params.height / 2f, dp(34).toFloat())
            } else if (state == State.BANNER) {
                params.width = expandedW
            }
            wm.updateViewLayout(root, params)
        }
    }

    /** Tampilkan notifikasi/musik (banner) atau telepon (popup penuh). */
    fun present(item: IslandItem) {
        handler.post {
            if (state == State.FULL && item.kind != IslandKind.CALL) {
                pendingItem = item
                return@post
            }
            show()
            bind(item)
            if (item.kind == IslandKind.CALL) {
                openFull()
            } else {
                openBanner()
                handler.removeCallbacks(collapseRunnable)
                handler.postDelayed(collapseRunnable, showMillis)
            }
        }
    }

    /** Set / hapus item musik (item cadangan saat pill diketuk). */
    fun setMusic(item: IslandItem?) {
        handler.post {
            idleItem = item
            if (item == null) {
                if (cur?.key == MUSIC_KEY) {
                    cur = pendingItem
                    if (state != State.COLLAPSED) collapse()
                }
                return@post
            }
            if (cur == null || cur?.key == MUSIC_KEY) {
                if (state != State.COLLAPSED) {
                    bind(item)
                    if (state == State.FULL) animateTo(expandedW, fullHeight())
                } else {
                    cur = item
                }
            }
        }
    }

    /** Hapus item (mis. notifikasi sudah dihapus / telepon selesai). */
    fun remove(key: String) {
        handler.post {
            if (pendingItem?.key == key) pendingItem = null
            if (idleItem?.key == key) idleItem = null
            if (cur?.key == key) {
                cur = idleItem ?: pendingItem
                if (state != State.COLLAPSED) collapse()
            }
        }
    }

    // ====================== Internal ======================

    private fun bind(item: IslandItem) {
        cur = item
        icon.setImageDrawable(item.icon)
        title.text = item.title
        body.text = item.text
        body.visibility = if (item.text.isBlank()) View.GONE else View.VISIBLE
        replyBox.setText("")
        replyRow.visibility = if (item.onReply != null) View.VISIBLE else View.GONE
        actionRow.removeAllViews()
        for (a in item.actions) {
            actionRow.addView(chip(a.label, a.color) {
                a.onClick()
                if (item.kind != IslandKind.MUSIC) collapse()
            })
        }
        item.onMarkRead?.let { mark ->
            actionRow.addView(chip("Tandai dibaca", Color.parseColor("#3A3A3C")) {
                mark()
                collapse()
            })
        }
        actionRow.visibility = if (actionRow.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun sendReply() {
        val t = replyBox.text.toString().trim()
        if (t.isEmpty()) return
        cur?.onReply?.invoke(t)
        collapse()
    }

    private fun setFocusable(on: Boolean) {
        params.flags = if (on) baseFlags
        else baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    }

    private fun hideKeyboard() {
        if (!added) return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun openBanner() {
        state = State.BANNER
        setFocusable(false)
        hideKeyboard()
        body.maxLines = 1
        extra.visibility = View.GONE
        animateTo(expandedW, bannerH)
    }

    private fun openFull() {
        handler.removeCallbacks(collapseRunnable)
        state = State.FULL
        body.maxLines = 3
        extra.visibility = View.VISIBLE
        setFocusable(cur?.onReply != null)
        animateTo(expandedW, fullHeight())
    }

    private fun fullHeight(): Int {
        content.measure(
            View.MeasureSpec.makeMeasureSpec(expandedW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return max(bannerH, content.measuredHeight)
    }

    private fun collapse() {
        handler.removeCallbacks(collapseRunnable)
        if (state == State.COLLAPSED) return
        hideKeyboard()
        state = State.COLLAPSED
        setFocusable(false)
        animateTo(collapsedW, collapsedH) {
            extra.visibility = View.GONE
            cur = pendingItem ?: idleItem ?: cur
            pendingItem = null
        }
    }

    private fun animateTo(toW: Int, toH: Int, end: (() -> Unit)? = null) {
        animator?.cancel()
        val fromW = params.width
        val fromH = params.height
        val startAlpha = content.alpha
        val showContent = state != State.COLLAPSED
        val grow = toW + toH > fromW + fromH

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (grow) 450L else 300L
            interpolator = if (grow) OvershootInterpolator(0.9f) else DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                params.width = (fromW + (toW - fromW) * f).toInt()
                params.height = (fromH + (toH - fromH) * f).toInt()
                content.alpha = if (showContent) startAlpha + (1f - startAlpha) * min(1f, f * 1.5f)
                else startAlpha * max(0f, 1f - f * 2.5f)
                bg.cornerRadius = min(params.height / 2f, dp(34).toFloat())
                if (added) wm.updateViewLayout(root, params)
            }
            addListener(object : AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: Animator) { cancelled = true }
                override fun onAnimationEnd(a: Animator) { if (!cancelled) end?.invoke() }
            })
            start()
        }
    }
}
