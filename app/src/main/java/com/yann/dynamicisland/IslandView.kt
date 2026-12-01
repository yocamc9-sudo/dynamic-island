package com.yann.dynamicisland

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pill ala Dynamic Island.
 *  - kecil (COLLAPSED), banner melebar (BANNER), popup lonjong ke bawah (FULL)
 *  - pill kecil saat ada musik / timer / rekam / telepon berjalan: tap 1x langsung buka popup kontrol
 *  - banner notifikasi: tap 1x baru buka popup (balas / tandai dibaca)
 *  - tap 2x  : screenshot tanpa pill (banner notifikasi: buka aplikasinya)
 */
class IslandView(private val ctx: Context) {

    companion object { const val MUSIC_KEY = "music" }

    private enum class State { COLLAPSED, BANNER, FULL }

    private var state = State.COLLAPSED
    private var cur: IslandItem? = null          // item yang sedang/akan ditampilkan
    private val idleMap = LinkedHashMap<String, IslandItem>()  // item yang berjalan terus (musik, timer, rekam, telepon)
    private val idleItem: IslandItem?
        get() = idleOrdered().firstOrNull()
    private var bubbleAdded = false
    private var seeking = false
    private var skipConfirm = false
    private var pendingItem: IslandItem? = null  // notifikasi yang datang saat popup terbuka
    private var added = false
    private var previewing = false
    private var animator: ValueAnimator? = null

    /** Dipanggil tiap ukuran/posisi pill berubah (kiri, atas, kanan, bawah dalam px). Dipakai status bar untuk blur. */
    var onBounds: ((Int, Int, Int, Int) -> Unit)? = null

    /** Posisi bulatan item kedua (px). Dipakai status bar supaya sinyal ikut blur. */
    var onBubbleBounds: ((Int, Int, Int, Int) -> Unit)? = null

    // Lanskap: 0 = potret, 1 = kamera di kiri, 2 = kamera di kanan.
    // Pill kecil tetap di kamera; saat ditekan / ada notifikasi pindah ke atas.
    private var sideRot = 0
    private var lifted = false

    private fun sideMode() = sideRot != 0 && state == State.COLLAPSED && !lifted

    private fun notifyBounds() {
        val dm = android.content.res.Resources.getSystem().displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels
        if (sideMode()) {
            val t = (sh - params.height) / 2
            val l = if (sideRot == 1) params.x else sw - params.x - params.width
            onBounds?.invoke(l, t, l + params.width, t + params.height)
        } else {
            val l = (sw - params.width) / 2
            onBounds?.invoke(l, params.y, l + params.width, params.y + params.height)
        }
    }

    @Suppress("DEPRECATION")
    private fun curRot(): Int {
        val r = try { wm.defaultDisplay.rotation } catch (e: Exception) { Surface.ROTATION_0 }
        return when (r) {
            Surface.ROTATION_90 -> 1
            Surface.ROTATION_270 -> 2
            else -> 0
        }
    }

    private fun placeNow() {
        if (sideMode()) {
            params.gravity = (if (sideRot == 1) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
            params.x = dp(Prefs.get(ctx, Prefs.TOP))
            params.y = 0
        } else {
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = 0
            params.y = dp(Prefs.get(ctx, Prefs.TOP))
        }
        pushWindow()
        notifyBounds()
    }

    /** Pill kecil menempel di kamera (lanskap) atau di atas (potret / sedang terangkat). */
    private fun settleSide() {
        if (!added || state != State.COLLAPSED) return
        animator?.cancel()
        if (sideMode()) {
            params.width = collapsedH
            params.height = baseW
            mini.alpha = 0f
        } else {
            params.width = collapsedW
            params.height = collapsedH
            mini.alpha = if (idleMap.isNotEmpty()) 1f else 0f
        }
        bg.cornerRadius = min(min(params.width, params.height) / 2f, radius)
        placeNow()
        updateBubble(true)
    }

    /** Keluar dari posisi kamera: pill kembali ke atas sebelum melebar. */
    private fun leaveSide() {
        params.width = collapsedW
        params.height = collapsedH
        mini.alpha = if (idleMap.isNotEmpty()) 1f else 0f
        bg.cornerRadius = min(min(params.width, params.height) / 2f, radius)
        placeNow()
    }

    private val dropRunnable = Runnable {
        if (lifted) { lifted = false; settleSide() }
    }

    /** Tekan pill kosong di lanskap: pindah ke atas sebentar. */
    private fun lift() {
        lifted = true
        handler.removeCallbacks(dropRunnable)
        settleSide()
        handler.postDelayed(dropRunnable, 4000L)
    }

    private val rotPoll = object : Runnable {
        override fun run() {
            if (!added) return
            val r = curRot()
            if (r != sideRot) {
                sideRot = r
                lifted = false
                if (state == State.COLLAPSED) settleSide() else placeNow()
            }
            handler.postDelayed(this, 600L)
        }
    }

    /** Garis biru muda di sekeliling pill (tab Atur Posisi) supaya posisinya kelihatan. */
    fun setOutline(on: Boolean) {
        handler.post {
            bg.setStroke(if (on) dp(2) else 0, Color.parseColor("#5AC8FA"))
            root.invalidate()
        }
    }

    private var wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())

    /** Telepon selalu paling depan; sisanya sesuai urutan mulai. Item pertama = pill, kedua = bulatan. */
    private fun idleOrdered(): List<IslandItem> =
        idleMap.values.sortedBy { if (it.kind == IslandKind.CALL) 0 else 1 }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics
    ).toInt()

    // Ukuran dibaca dari pengaturan (bisa diubah dari app)
    private val baseW get() = dp(Prefs.get(ctx, Prefs.W))
    // Pill melebar saat musik / timer berjalan (isi pill lebih lega)
    private val collapsedW get() = baseW + when (idleItem?.kind) {
        IslandKind.MUSIC -> dp(16)
        IslandKind.TIMER -> dp(22)
        else -> 0
    }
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
    // ---------- Lirik 2 baris (musik) ----------
    private val lyric1 = TextView(ctx).apply {
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val lyric2 = TextView(ctx).apply {
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val lyricBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(10), 0, 0)
        visibility = View.GONE
        addView(lyric1)
        addView(lyric2)
    }

    // ---------- Bar geser lagu (musik) ----------
    private val seekPos = TextView(ctx).apply {
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        text = "00:00"
    }
    private val seekDur = TextView(ctx).apply {
        setTextColor(Color.parseColor("#8E8E93"))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        gravity = Gravity.END
        text = "00:00"
    }
    private val seek = SeekBar(ctx).apply {
        progressTintList = ColorStateList.valueOf(Color.WHITE)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#48484A"))
        setPadding(dp(12), 0, dp(12), 0)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) seekPos.text = fmtMs(p * 1000L)
            }
            override fun onStartTrackingTouch(sb: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                cur?.seekTo?.invoke(sb.progress * 1000L)
            }
        })
    }
    private val seekRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(8), 0, 0)
        visibility = View.GONE
        addView(seekPos, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(seekDur, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val extra = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(replyRow)
        addView(lyricBox)
        addView(seekRow)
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
    private val miniRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), 0, dp(12), 0)
        addView(miniCover)
        addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        addView(miniTime)
        addView(miniWave)
    }
    // Bulatan merah + titik merah di tengah pill saat timer berjalan
    private val recDot = RecDotView(ctx).apply { visibility = View.GONE }
    private val mini = FrameLayout(ctx).apply {
        alpha = 0f
        addView(miniRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(recDot, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))
    }

    /** Timer pakai logo jam, rekam pakai bulat merah + titik merah (bukan logo aplikasi). */
    private fun iconOf(item: IslandItem?): Drawable? = when (item?.kind) {
        IslandKind.TIMER -> ctx.getDrawable(R.drawable.ic_clock)
        IslandKind.RECORD -> ctx.getDrawable(R.drawable.ic_rec)
        else -> item?.icon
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
            } else if (cur == null && sideMode()) {
                lift()
            } else {
                cur?.let { bind(it); openFull() }
            }
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val acc = IslandAccessibilityService.instance
            // Banner notifikasi atau layanan aksesibilitas mati: tetap buka aplikasinya
            if (acc == null || state == State.BANNER) {
                cur?.onOpen?.invoke()
                collapse()
            } else {
                shootWithoutIsland(acc)
            }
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

    // `params` = ukuran & posisi pill (logika). Jendela sebenarnya (`winParams`) hanya diubah di awal dan akhir
    // animasi; selama animasi pill diubah ukurannya di dalam jendela (tanpa relayout jendela tiap frame) -> mulus.
    private val winParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    )
    private var animWinW = 0
    private var animWinH = 0

    private val holder = FrameLayout(ctx).apply {
        addView(root, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        setOnTouchListener { _, ev ->
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                if (state == State.FULL && !previewing) collapse()
                true
            } else false
        }
    }

    private fun applyRootLayout() {
        val lp = (root.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(params.width, params.height)
        lp.width = params.width
        lp.height = params.height
        lp.gravity = params.gravity
        root.layoutParams = lp
    }

    private fun syncWin() {
        winParams.type = params.type
        winParams.flags = params.flags
        winParams.gravity = params.gravity
        winParams.x = params.x
        winParams.y = params.y
        winParams.width = if (animWinW > 0) max(animWinW, params.width) else params.width
        winParams.height = if (animWinH > 0) max(animWinH, params.height) else params.height
    }

    /** Terapkan ukuran/posisi pill ke jendela (satu kali relayout jendela). */
    private fun pushWindow() {
        applyRootLayout()
        if (!added) return
        syncWin()
        try { wm.updateViewLayout(holder, winParams) } catch (_: Exception) {}
    }

    // ---------- Bulatan: item kedua yang berjalan (mis. rekam saat musik diputar) ----------
    private val bubbleBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.BLACK)
    }
    private val bubbleIcon = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.DKGRAY) }
        clipToOutline = true
    }
    private val bubbleRoot = FrameLayout(ctx).apply {
        background = bubbleBg
        setPadding(dp(5), dp(5), dp(5), dp(5))
        addView(bubbleIcon, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setOnClickListener { rotateIdle() }
    }
    private val bubbleParams = WindowManager.LayoutParams(
        dp(34), dp(34),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL }

    private fun ringColor(k: IslandKind): Int = when (k) {
        IslandKind.RECORD -> Color.parseColor("#FF453A")
        IslandKind.CALL -> Color.parseColor("#30D158")
        IslandKind.MUSIC, IslandKind.TIMER -> Color.parseColor("#FF9F0A")
        else -> Color.DKGRAY
    }

    private fun removeBubble() {
        onBubbleBounds?.invoke(0, 0, 0, 0)
        if (bubbleAdded) {
            try { wm.removeView(bubbleRoot) } catch (_: Exception) {}
            bubbleAdded = false
        }
    }

    /** Tampilkan bulatan di samping pill kalau ada item kedua dan pill sedang kecil. */
    private fun updateBubble(ignoreAnim: Boolean = false) {
        if (!added || state != State.COLLAPSED || sideMode()) { removeBubble(); return }
        val sec = idleOrdered().getOrNull(1)
        if (sec == null) { removeBubble(); return }
        if (!ignoreAnim && animator?.isRunning == true) return
        val d = collapsedH
        bubbleIcon.setImageDrawable(iconOf(sec))
        bubbleBg.setStroke(dp(2), ringColor(sec.kind))
        bubbleParams.type = params.type
        bubbleParams.width = d
        bubbleParams.height = d
        bubbleParams.x = collapsedW / 2 + dp(6) + d / 2
        bubbleParams.y = dp(Prefs.get(ctx, Prefs.TOP))
        run {
            val sw = android.content.res.Resources.getSystem().displayMetrics.widthPixels
            val bl = sw / 2 + bubbleParams.x - d / 2
            onBubbleBounds?.invoke(bl, bubbleParams.y, bl + d, bubbleParams.y + d)
        }
        if (bubbleAdded) {
            wm.updateViewLayout(bubbleRoot, bubbleParams)
        } else {
            wm.addView(bubbleRoot, bubbleParams)
            bubbleAdded = true
            bubbleRoot.scaleX = 0f
            bubbleRoot.scaleY = 0f
            bubbleRoot.animate().scaleX(1f).scaleY(1f).setDuration(250L)
                .setInterpolator(OvershootInterpolator(1.2f)).start()
        }
    }

    /** Ketuk bulatan: item kedua pindah ke pill, item di pill bergeser ke belakang. */
    private fun rotateIdle() {
        val keys = idleOrdered().map { it.key }.toMutableList()
        val firstKey = keys.firstOrNull()
        val head = if (firstKey != null && idleMap[firstKey]?.kind == IslandKind.CALL) 1 else 0
        if (keys.size - head < 2) return
        keys.add(keys.removeAt(head))
        val snap = keys.map { it to idleMap.getValue(it) }
        idleMap.clear()
        snap.forEach { idleMap[it.first] = it.second }
        cur = idleItem
        updateMini()
        updateBubble(true)
        ensureTicker()
        root.animate().scaleX(1.08f).scaleY(1.08f).setDuration(120L).withEndAction {
            root.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        }.start()
    }

    private val collapseRunnable = Runnable { collapse() }

    // Pembaruan popup musik (bar geser + lirik) selama popup terbuka
    private val uiTicker = object : Runnable {
        override fun run() {
            updateMusicUi()
            if (state == State.FULL && cur?.kind == IslandKind.MUSIC) handler.postDelayed(this, 400L)
        }
    }

    private fun startUiTicker() {
        handler.removeCallbacks(uiTicker)
        if (state == State.FULL && cur?.kind == IslandKind.MUSIC) handler.post(uiTicker)
    }

    private fun fmtMs(ms: Long): String {
        val s = max(0L, ms) / 1000L
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    private fun updateMusicUi() {
        val item = cur ?: return
        if (item.kind != IslandKind.MUSIC) return
        val pos = max(0L, item.position?.invoke() ?: 0L)
        if (seekRow.visibility == View.VISIBLE && !seeking) {
            seek.progress = min(seek.max.toLong(), pos / 1000L).toInt()
            seekPos.text = fmtMs(pos)
        }
        val ly = item.lyrics ?: return
        val gray = Color.parseColor("#8E8E93")
        when (ly.status) {
            Lyrics.FOUND -> {
                val lines = ly.lines
                val t = pos + 250L
                var idx = -1
                for (i in lines.indices) {
                    if (lines[i].timeMs <= t) idx = i else break
                }
                val now = if (idx >= 0) lines[idx].text else ""
                lyric1.setTextColor(Color.WHITE)
                lyric1.text = if (now.isBlank()) "..." else now
                lyric2.text = lines.getOrNull(idx + 1)?.text ?: ""
            }
            Lyrics.LOADING -> {
                lyric1.setTextColor(gray)
                lyric1.text = "Mencari lirik..."
                lyric2.text = ""
            }
            else -> {
                lyric1.setTextColor(gray)
                lyric1.text = "Lirik tidak ditemukan"
                lyric2.text = ""
            }
        }
    }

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
        applyRootLayout()
        syncWin()
        wm.addView(holder, winParams)
        added = true
        sideRot = curRot()
        handler.removeCallbacks(rotPoll)
        handler.postDelayed(rotPoll, 600L)
        if (sideRot != 0 && state == State.COLLAPSED) settleSide() else notifyBounds()
    }

    fun hide() {
        handler.removeCallbacks(collapseRunnable)
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(uiTicker)
        handler.removeCallbacks(rotPoll)
        handler.removeCallbacks(dropRunnable)
        lifted = false
        animator?.cancel()
        removeBubble()
        if (added) {
            try { wm.removeView(holder) } catch (_: Exception) {}
            added = false
        }
        onBounds?.invoke(0, 0, 0, 0)
        state = State.COLLAPSED
        cur = null; idleMap.clear(); pendingItem = null
        previewing = false
    }

    /** Terapkan ulang ukuran/posisi dari pengaturan (live preview). */
    fun applySettings() {
        handler.post {
            if (!added) return@post
            applyMiniSizes()
            when (state) {
                State.COLLAPSED -> {
                    if (sideMode()) { params.width = collapsedH; params.height = baseW }
                    else { params.width = collapsedW; params.height = collapsedH }
                }
                State.BANNER -> params.width = expandedW
                State.FULL -> { params.width = expandedW; params.height = fullHeight() }
            }
            bg.cornerRadius = min(min(params.width, params.height) / 2f, radius)
            placeNow()
            updateBubble(true)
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
                pushWindow()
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
     * dan kalau pill diketuk popup kontrolnya langsung terbuka. Item pertama jadi pill, item kedua jadi bulatan (ketuk untuk menukar).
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
        miniCover.setImageDrawable(iconOf(m))
        val isTimer = m?.kind == IslandKind.TIMER
        recDot.visibility = if (isTimer) View.VISIBLE else View.GONE
        recDot.active = isTimer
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
            mini.alpha = if (m != null && state == State.COLLAPSED && !sideMode()) 1f else 0f
        }
        // Ukuran pill menyesuaikan isi (musik / timer lebih lebar)
        if (added && state == State.COLLAPSED && !sideMode() && animator?.isRunning != true &&
            (params.width != collapsedW || params.height != collapsedH)
        ) {
            animateTo(collapsedW, collapsedH) { updateBubble(true) }
        }
        updateBubble()
    }

    private fun bind(item: IslandItem) {
        cur = item
        icon.setImageDrawable(iconOf(item))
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

        val isMusic = item.kind == IslandKind.MUSIC
        val canSeek = isMusic && item.duration > 0L && item.seekTo != null
        seekRow.visibility = if (canSeek) View.VISIBLE else View.GONE
        if (canSeek) {
            seek.max = (item.duration / 1000L).toInt()
            seekDur.text = fmtMs(item.duration)
        }
        lyricBox.visibility = if (isMusic && item.lyrics != null) View.VISIBLE else View.GONE
        if (isMusic) updateMusicUi()
        startUiTicker()
        ensureTicker()
    }

    /** Sembunyikan pill + bulatan, ambil screenshot sistem, lalu tampilkan lagi. */
    private fun shootWithoutIsland(acc: IslandAccessibilityService) {
        handler.removeCallbacks(collapseRunnable)
        root.alpha = 0f
        bubbleRoot.alpha = 0f
        if (state != State.COLLAPSED) collapse()
        handler.postDelayed({
            try {
                acc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            } catch (_: Exception) {}
            handler.postDelayed({
                root.alpha = 1f
                bubbleRoot.alpha = 1f
            }, 1300L)
        }, 450L)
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
        val wasSide = sideMode()
        lifted = false
        handler.removeCallbacks(dropRunnable)
        state = State.BANNER
        if (wasSide) leaveSide()
        updateBubble(true)
        setFocusable(false)
        hideKeyboard()
        body.maxLines = 1
        extra.visibility = View.GONE
        animateTo(expandedW, bannerH)
    }

    private fun openFull() {
        handler.removeCallbacks(collapseRunnable)
        val wasSide = sideMode()
        lifted = false
        handler.removeCallbacks(dropRunnable)
        state = State.FULL
        if (wasSide) leaveSide()
        updateBubble(true)
        body.maxLines = 3
        extra.visibility = View.VISIBLE
        setFocusable(cur?.onReply != null && !previewing)
        startUiTicker()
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
            settleSide()
        }
    }

    private fun animateTo(toW: Int, toH: Int, end: (() -> Unit)? = null) {
        animator?.cancel()
        val fromW = params.width
        val fromH = params.height
        val startAlpha = content.alpha
        val showContent = state != State.COLLAPSED
        val grow = toW + toH > fromW + fromH

        // Jendela dibuat sebesar ukuran terbesar (+ sedikit untuk efek membal) sekali di awal
        val pad = if (grow) 1.1f else 1f
        animWinW = (max(fromW, toW) * pad).toInt()
        animWinH = (max(fromH, toH) * pad).toInt()
        pushWindow()
        var frame = 0

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (grow) 420L else 280L
            interpolator = if (grow) OvershootInterpolator(0.7f) else PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
            addUpdateListener {
                val f = it.animatedValue as Float
                params.width = (fromW + (toW - fromW) * f).toInt()
                params.height = (fromH + (toH - fromH) * f).toInt()
                content.alpha = if (showContent) startAlpha + (1f - startAlpha) * min(1f, f * 1.5f)
                else startAlpha * max(0f, 1f - f * 2.5f)
                mini.alpha = if (idleMap.isNotEmpty()) 1f - content.alpha else 0f
                bg.cornerRadius = min(min(params.width, params.height) / 2f, radius)
                if (added) {
                    applyRootLayout()
                    frame++
                    if (frame % 3 == 0) notifyBounds()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                var cancelled = false
                override fun onAnimationCancel(a: Animator) {
                    cancelled = true
                    animWinW = 0
                    animWinH = 0
                }
                override fun onAnimationEnd(a: Animator) {
                    if (cancelled) return
                    animWinW = 0
                    animWinH = 0
                    if (added) { pushWindow(); notifyBounds() }
                    end?.invoke()
                }
            })
            start()
        }
    }
}
