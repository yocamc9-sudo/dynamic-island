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
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pill ala Dynamic Island.
 *  - kecil (COLLAPSED), banner melebar (BANNER), popup lonjong ke bawah (FULL)
 *  - pill kecil saat ada musik / timer / rekam / telepon berjalan: tap 1x langsung buka popup kontrol
 *  - banner notifikasi: tap 1x baru buka popup (balas / tandai dibaca)
 *  - tap 2x  : buka aplikasinya
 */
class IslandView(private val ctx: Context) {

    companion object { const val MUSIC_KEY = "music" }

    private enum class State { COLLAPSED, BANNER, FULL }

    private var state = State.COLLAPSED
    private var cur: IslandItem? = null          // item yang sedang/akan ditampilkan
    private val idleMap = LinkedHashMap<String, IslandItem>()  // item yang berjalan terus (musik, timer, rekam, telepon)
    private val idleItem: IslandItem?
        get() = idleMap.values.maxByOrNull { prio(it.kind) }
    private var skipConfirm = false
    private var pendingItem: IslandItem? = null  // notifikasi yang datang saat popup terbuka
    private var added = false
    private var previewing = false
    private var animator: ValueAnimator? = null

    private var wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    private fun prio(k: IslandKind) = when (k) {
        IslandKind.CALL -> 3
        IslandKind.RECORD -> 2
        IslandKind.TIMER -> 1
        else -> 0
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics
    ).toInt()

    // Ukuran dibaca dari pengaturan (bisa diubah dari app)
    private val collapsedW get() = dp(Prefs.get(ctx, Prefs.W))
    private val collapsedH get() = dp(Prefs.get(ctx, Prefs.H))
    private val expandedW get() = dp(Prefs.get(ctx, Prefs.EW))
    private val showMillis get() = Prefs.get(ctx, Prefs.SHOW) * 1000L
    private val bannerH = dp(76)
    private val radius get() = dp(Prefs.get(ctx, Prefs.RAD)).toFloat()
    private val minPopupH get() = dp(Prefs.get(ctx, Prefs.PH))

    private val bg = GradientDrawable().apply {
        setColor(Color.BLACK)
        cornerRadius = dp(17).toFloat()
    }

    /** Tombol bulat: ikon vector (opsional + teks kecil di tengah) atau teks biasa. */
    private fun chip(
        label: String, color: Int, icon: Int = 0, badge: String? = null,
        withLabel: Boolean = false, onClick: () -> Unit
    ): View {
        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        if (icon != 0) {
            val holder = FrameLayout(ctx)
            holder.addView(ImageView(ctx).apply {
                setImageDrawable(ctx.getDrawable(icon))
                setColorFilter(Color.WHITE)
            }, FrameLayout.LayoutParams(dp(24), dp(24)))
            if (badge != null) {
                holder.addView(TextView(ctx).apply {
                    text = badge
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 7f)
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(2), 0, 0)
                }, FrameLayout.LayoutParams(dp(24), dp(24)))
            }
            inner.addView(holder, LinearLayout.LayoutParams(dp(24), dp(24)))
        }
        if (icon == 0 || withLabel) {
            inner.addView(TextView(ctx).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (icon != 0) leftMargin = dp(6) })
        }
        return FrameLayout(ctx).apply {
            contentDescription = label
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(dp(3), 0, dp(3), 0) }
            addView(inner, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnClickListener { onClick() }
        }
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
    private val waveHead = WaveView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(24), dp(20)).apply { leftMargin = dp(8) }
        visibility = View.GONE
    }
    private val header = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(icon)
        addView(texts)
        addView(waveHead)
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
    private val sendBtn = chip("Kirim", Color.parseColor("#0A84FF"), R.drawable.ic_send) { sendReply() }.apply {
        layoutParams = LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { leftMargin = dp(6) }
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
    // ---------- Isi pill kecil saat musik aktif: foto lagu (kiri) + gelombang (kanan) ----------
    private val miniCover = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { setColor(Color.DKGRAY); cornerRadius = dp(6).toFloat() }
        clipToOutline = true
    }
    private val miniWave = WaveView(ctx)
    private val miniTime = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        visibility = View.GONE
    }
    private val mini = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), 0, dp(12), 0)
        alpha = 0f
        addView(miniCover)
        addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        addView(miniTime)
        addView(miniWave)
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
        override fun onDown(e: MotionEvent): Boolean {
            skipConfirm = false
            return true
        }

        // Pill dengan musik / timer / rekam / telepon: popup langsung muncul tanpa menunggu tap kedua
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (state == State.COLLAPSED) {
                val item = cur
                if (item != null && idleMap.containsKey(item.key)) {
                    skipConfirm = true
                    bind(item)
                    openFull()
                    return true
                }
            }
            return false
        }

        override fun onLongPress(e: MotionEvent) {
            if (state == State.COLLAPSED) {
                (idleItem ?: cur)?.let { bind(it); openFull() }
            }
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (skipConfirm) {
                skipConfirm = false
                return true
            }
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

        // Geser ke atas = kembali jadi pill biasa
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val dy = if (e1 != null) e1.y - e2.y else dp(100).toFloat()
            if (state != State.COLLAPSED && vy < -700f && dy > dp(24)) {
                collapse()
                return true
            }
            return false
        }
    })

    private val root = FrameLayout(ctx).apply {
        background = bg
        addView(mini, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                if (state == State.FULL && !previewing) collapse()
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

    // Penghitung waktu (timer / rekam / durasi telepon), jalan tiap detik hanya kalau ada yang perlu
    private val ticker = object : Runnable {
        override fun run() {
            tick()
            if (hasClock()) handler.postDelayed(this, 1000L)
        }
    }

    private fun hasClock() = (cur?.clockWhen ?: 0L) > 0L || idleMap.values.any { it.clockWhen > 0L }

    private fun ensureTicker() {
        handler.removeCallbacks(ticker)
        if (hasClock()) handler.post(ticker)
    }

    private fun fmt(it: IslandItem): String {
        val now = System.currentTimeMillis()
        var s = (if (it.countDown) it.clockWhen - now else now - it.clockWhen) / 1000L
        if (s < 0L) s = 0L
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    private fun tick() {
        cur?.takeIf { it.clockWhen > 0L && state != State.COLLAPSED }?.let { body.text = fmt(it) }
        idleItem?.takeIf { it.clockWhen > 0L }?.let { miniTime.text = fmt(it) }
    }

    init { applyMiniSizes() }

    // ====================== API publik ======================

    fun show() {
        if (added) return
        // Pakai jendela aksesibilitas (di atas status bar) kalau layanannya aktif, supaya pill bisa diketuk
        val acc = IslandAccessibilityService.instance
        if (acc != null) {
            wm = acc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            params.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        wm.addView(root, params)
        added = true
    }

    fun hide() {
        handler.removeCallbacks(collapseRunnable)
        handler.removeCallbacks(ticker)
        animator?.cancel()
        if (added) {
            try { wm.removeView(root) } catch (_: Exception) {}
            added = false
        }
        state = State.COLLAPSED
        cur = null; idleMap.clear(); pendingItem = null
        previewing = false
    }

    /** Terapkan ulang ukuran/posisi dari pengaturan (live preview). */
    fun applySettings() {
        handler.post {
            if (!added) return@post
            params.y = dp(Prefs.get(ctx, Prefs.TOP))
            applyMiniSizes()
            when (state) {
                State.COLLAPSED -> { params.width = collapsedW; params.height = collapsedH }
                State.BANNER -> params.width = expandedW
                State.FULL -> { params.width = expandedW; params.height = fullHeight() }
            }
            bg.cornerRadius = min(params.height / 2f, radius)
            wm.updateViewLayout(root, params)
        }
    }

    /** Buka popup contoh untuk melihat hasil pengaturan ukuran (tap popup buat menutup). */
    fun previewFull(item: IslandItem) {
        handler.post {
            show()
            previewing = true
            if (cur?.key != item.key || state == State.COLLAPSED) bind(item)
            if (state == State.FULL) {
                animator?.cancel()
                params.width = expandedW
                params.height = fullHeight()
                bg.cornerRadius = min(params.height / 2f, radius)
                content.alpha = 1f
                mini.alpha = 0f
                wm.updateViewLayout(root, params)
            } else {
                openFull()
            }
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
        if (item != null) setIdle(item) else remove(MUSIC_KEY)
    }

    /**
     * Item yang berjalan terus (musik, timer, rekam, telepon berlangsung). Isinya muncul di pill kecil,
     * dan kalau pill diketuk popup kontrolnya langsung terbuka. Prioritas: telepon > rekam > timer > musik.
     */
    fun setIdle(item: IslandItem) {
        handler.post {
            idleMap[item.key] = item
            updateMini()
            val c = cur
            if (c == null || idleMap.containsKey(c.key)) {
                if (state == State.COLLAPSED) {
                    cur = idleItem
                } else if (c == null || c.key == item.key) {
                    bind(item)
                    if (state == State.FULL) animateTo(expandedW, fullHeight())
                }
            }
            ensureTicker()
        }
    }

    /** Hapus item (mis. notifikasi sudah dihapus / telepon selesai). */
    fun remove(key: String) {
        handler.post {
            if (pendingItem?.key == key) pendingItem = null
            idleMap.remove(key)
            updateMini()
            if (cur?.key == key) {
                cur = idleItem ?: pendingItem
                if (state != State.COLLAPSED) collapse()
            }
            ensureTicker()
        }
    }

    // ====================== Internal ======================

    private fun applyMiniSizes() {
        val c = max(dp(16), collapsedH - dp(12))
        miniCover.layoutParams = LinearLayout.LayoutParams(c, c)
        miniWave.layoutParams = LinearLayout.LayoutParams(dp(22), max(dp(10), collapsedH - dp(16)))
    }

    private fun updateMini() {
        val m = idleItem
        miniCover.setImageDrawable(m?.icon)
        miniWave.visibility = if (m?.kind == IslandKind.MUSIC) View.VISIBLE else View.GONE
        miniWave.playing = m?.playing == true
        val timed = m?.takeIf { it.clockWhen > 0L }
        miniTime.visibility = if (timed != null) View.VISIBLE else View.GONE
        if (timed != null) {
            miniTime.text = fmt(timed)
            miniTime.setTextColor(
                if (timed.kind == IslandKind.RECORD) Color.parseColor("#FF453A") else Color.WHITE
            )
        }
        if (animator?.isRunning != true) {
            mini.alpha = if (m != null && state == State.COLLAPSED) 1f else 0f
        }
    }

    private fun bind(item: IslandItem) {
        cur = item
        icon.setImageDrawable(item.icon)
        title.text = item.title
        waveHead.visibility = if (item.kind == IslandKind.MUSIC) View.VISIBLE else View.GONE
        waveHead.playing = item.playing
        body.text = if (item.clockWhen > 0L) fmt(item) else item.text
        body.visibility =
            if (item.text.isBlank() && item.clockWhen <= 0L) View.GONE else View.VISIBLE
        replyBox.setText("")
        replyRow.visibility = if (item.onReply != null) View.VISIBLE else View.GONE
        actionRow.removeAllViews()
        // Musik, timer, rekam, dan telepon berjalan: popup tetap terbuka setelah tombol ditekan
        val keepOpen = idleMap.containsKey(item.key)
        for (a in item.actions) {
            actionRow.addView(chip(a.label, a.color, a.icon, a.badge) {
                a.onClick()
                if (!keepOpen) collapse()
            })
        }
        item.onMarkRead?.let { mark ->
            actionRow.addView(chip(
                "Tandai dibaca", Color.parseColor("#3A3A3C"), R.drawable.ic_check, withLabel = true
            ) {
                mark()
                collapse()
            })
        }
        actionRow.visibility = if (actionRow.childCount == 0) View.GONE else View.VISIBLE
        ensureTicker()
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
        setFocusable(cur?.onReply != null && !previewing)
        animateTo(expandedW, fullHeight())
    }

    private fun fullHeight(): Int {
        content.measure(
            View.MeasureSpec.makeMeasureSpec(expandedW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return max(max(bannerH, content.measuredHeight), minPopupH)
    }

    private fun collapse() {
        handler.removeCallbacks(collapseRunnable)
        previewing = false
        if (state == State.COLLAPSED) return
        hideKeyboard()
        state = State.COLLAPSED
        setFocusable(false)
        animateTo(collapsedW, collapsedH) {
            extra.visibility = View.GONE
            cur = pendingItem ?: idleItem ?: cur
            pendingItem = null
            updateMini()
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
                mini.alpha = if (idleMap.isNotEmpty()) 1f - content.alpha else 0f
                bg.cornerRadius = min(params.height / 2f, radius)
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
