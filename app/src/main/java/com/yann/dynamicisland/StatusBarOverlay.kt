package com.yann.dynamicisland

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.SubscriptionManager
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Status bar ala iPhone: jam (+ mode jangan ganggu), sinyal (+ wifi), baterai.
 * Tiga jendela terpisah supaya posisi masing-masing bisa diatur sendiri.
 * Kalau pill menyentuh salah satunya, elemen itu di-blur dan diredupkan.
 * Warna otomatis putih/hitam mengikuti latar (butuh layanan aksesibilitas, Android 11+).
 */
class StatusBarOverlay(private val ctx: Context) {

    private class Item(val view: SbBase, val end: Boolean) {
        lateinit var p: WindowManager.LayoutParams
        var dark = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val clock = SbClockView(ctx)
    private val signal = SbSignalView(ctx)
    private val battery = SbBatteryView(ctx)
    private val items = listOf(Item(clock, false), Item(signal, true), Item(battery, true))

    private var added = false
    private var receiverOn = false
    private var sampling = false
    private var lastSample = 0L
    private var count = 0
    private val island = Rect()
    private val bubble = Rect()
    private val detector = View(ctx)
    private var detectorAdded = false
    private var sysBarVisible = false
    private var revealUntil = 0L
    private var lastRotate = 0L
    private var wmType = 0
    private var wmFlags = 0
    private var stripAdded = false

    /**
     * Garis sentuh tipis di tepi atas, hanya aktif di lanskap saat status bar disembunyikan.
     * Geser pendek ke bawah = status bar muncul sebentar; geser panjang = buka panel notifikasi.
     */
    private val strip = object : View(ctx) {
        private var y0 = 0f
        private var shown = false
        private var opened = false
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { y0 = e.rawY; shown = false; opened = false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - y0
                    if (!opened && dy > dp(110)) {
                        opened = true
                        try {
                            IslandAccessibilityService.instance
                                ?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                        } catch (_: Exception) {}
                    } else if (!shown && !opened && dy > dp(10)) {
                        shown = true
                        revealNow()
                    }
                }
            }
            return true
        }
    }

    private fun revealNow() {
        val now = SystemClock.uptimeMillis()
        revealUntil = now + 4000L
        updateVisibility()
        handler.postDelayed({ updateVisibility(); requestSample(true) }, 4100L)
    }

    private fun updateStrip() {
        val want = added && Prefs.get(ctx, Prefs.SB_ON) == 1 && isLandscape() &&
            Prefs.get(ctx, Prefs.SB_LAND) == 0 && IslandAccessibilityService.instance != null
        if (want && !stripAdded) {
            val h = dp(Prefs.get(ctx, Prefs.TOP)).coerceIn(dp(4), dp(10))
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, h, wmType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START }
            try { wm.addView(strip, lp); stripAdded = true } catch (_: Exception) { stripAdded = false }
        } else if (!want && stripAdded) {
            try { wm.removeView(strip) } catch (_: Exception) {}
            stripAdded = false
        }
    }

    private fun dp(v: Int) = (v * Resources.getSystem().displayMetrics.density).toInt()
    private fun screenW() = Resources.getSystem().displayMetrics.widthPixels
    private fun isLandscape(): Boolean {
        val m = Resources.getSystem().displayMetrics
        return m.widthPixels > m.heightPixels
    }

    private fun visibleNow() =
        Prefs.get(ctx, Prefs.SB_ON) == 1 && (!isLandscape() || Prefs.get(ctx, Prefs.SB_LAND) == 1 ||
            SystemClock.uptimeMillis() < revealUntil)

    // ====================== Siklus hidup ======================

    fun show() {
        if (added) return
        val acc = IslandAccessibilityService.instance
        val type: Int
        if (acc != null) {
            wm = acc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            if (!Settings.canDrawOverlays(ctx)) return
            wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        items.forEach {
            it.p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, flags, PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or (if (it.end) Gravity.END else Gravity.START) }
        }
        applyPositions()
        applyScales()
        lastRotate = SystemClock.uptimeMillis()
        try {
            items.forEach { wm.addView(it.view, it.p) }
            added = true
        } catch (e: Exception) {
            items.forEach { try { wm.removeView(it.view) } catch (_: Exception) {} }
            added = false
            return
        }
        addDetector(type, flags)
        registerReceiver()
        registerTelephony()
        refreshAll()
        updateVisibility()
        handler.post(tick)
        requestSample(true)
    }

    fun hide() {
        handler.removeCallbacksAndMessages(null)
        if (receiverOn) {
            try { ctx.unregisterReceiver(receiver) } catch (_: Exception) {}
            receiverOn = false
        }
        unregisterTelephony()
        if (stripAdded) {
            try { wm.removeView(strip) } catch (_: Exception) {}
            stripAdded = false
        }
        if (detectorAdded) {
            try { wm.removeView(detector) } catch (_: Exception) {}
            detectorAdded = false
        }
        if (added) {
            items.forEach { try { wm.removeView(it.view) } catch (_: Exception) {} }
            added = false
        }
        sampling = false
    }

    fun applySettings() {
        if (!added) return
        applyScales()
        battery.showPct = Prefs.get(ctx, Prefs.SB_PCT) == 1
        applyPositions()
        updateVisibility()
        items.forEach { updateLayout(it) }
        updateBlur()
        requestSample(true)
    }

    private fun applyScales() {
        clock.scaleF = Prefs.get(ctx, Prefs.SB_SCALE) / 100f
        signal.scaleF = Prefs.get(ctx, Prefs.SB_SSCALE) / 100f
        battery.scaleF = Prefs.get(ctx, Prefs.SB_BSCALE) / 100f
        battery.pctScale = Prefs.get(ctx, Prefs.SB_PCTSIZE)
    }

    /**
     * Jendela tipis 2dp di tepi atas (tidak bisa disentuh) yang hanya mendengar kapan status bar asli
     * muncul. Di lanskap, status bar kita tersembunyi dan muncul sebentar saat status bar asli ditarik turun.
     */
    private fun addDetector(type: Int, flags: Int) {
        wmType = type
        wmFlags = flags
        detector.setOnApplyWindowInsetsListener { v, ins ->
            handleInsets(ins)
            v.onApplyWindowInsets(ins)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, dp(2), type, flags, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        try {
            wm.addView(detector, lp)
            detectorAdded = true
        } catch (_: Exception) { detectorAdded = false }
    }

    @Suppress("DEPRECATION")
    private fun handleInsets(ins: WindowInsets) {
        val vis = if (Build.VERSION.SDK_INT >= 30) ins.isVisible(WindowInsets.Type.statusBars())
        else ins.systemWindowInsetTop > 0
        val rising = vis && !sysBarVisible
        sysBarVisible = vis
        val now = SystemClock.uptimeMillis()
        if (rising && isLandscape() && now - lastRotate > 1500L) revealNow()
    }

    private fun applyPositions() {
        items[0].p.x = dp(Prefs.get(ctx, Prefs.SB_CX)); items[0].p.y = dp(Prefs.get(ctx, Prefs.SB_CY))
        items[1].p.x = dp(Prefs.get(ctx, Prefs.SB_SX)); items[1].p.y = dp(Prefs.get(ctx, Prefs.SB_SY))
        items[2].p.x = dp(Prefs.get(ctx, Prefs.SB_BX)); items[2].p.y = dp(Prefs.get(ctx, Prefs.SB_BY))
    }

    private fun updateLayout(it: Item) {
        try { if (it.view.isAttachedToWindow) wm.updateViewLayout(it.view, it.p) } catch (_: Exception) {}
    }

    private fun updateVisibility() {
        val v = if (visibleNow()) View.VISIBLE else View.GONE
        items.forEach { if (it.view.visibility != v) it.view.visibility = v }
        updateStrip()
    }

    // ====================== Pill menyentuh status bar ======================

    fun setIslandRect(l: Int, t: Int, r: Int, b: Int) {
        island.set(l, t, r, b)
        updateBlur()
    }

    private fun rectOf(it: Item): Rect {
        it.view.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val w = it.view.measuredWidth
        val h = it.view.measuredHeight
        return if (it.end) {
            val sw = screenW()
            Rect(sw - it.p.x - w, it.p.y, sw - it.p.x, it.p.y + h)
        } else {
            Rect(it.p.x, it.p.y, it.p.x + w, it.p.y + h)
        }
    }

    /** Bulatan item kedua di samping pill: kalau menyentuh sinyal / baterai, bagian itu ikut blur. */
    fun setBubbleRect(l: Int, t: Int, r: Int, b: Int) {
        bubble.set(l, t, r, b)
        updateBlur()
    }

    private fun updateBlur() {
        if (!added) return
        val zone = Rect(island).apply { inset(-dp(8), -dp(4)) }
        val bzone = Rect(bubble).apply { inset(-dp(6), -dp(4)) }
        items.forEach {
            val r = rectOf(it)
            val hit = (!island.isEmpty && Rect.intersects(r, zone)) ||
                (!bubble.isEmpty && Rect.intersects(r, bzone))
            it.view.setBlurred(hit)
        }
    }

    // ====================== Warna otomatis ======================

    fun requestSample(force: Boolean = false) {
        if (!added || sampling || Build.VERSION.SDK_INT < 30) return
        if (!visibleNow()) return
        if (Prefs.get(ctx, Prefs.SB_AUTO) != 1) {
            items.forEach { it.dark = false; it.view.setDark(false) }
            return
        }
        val acc = IslandAccessibilityService.instance ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastSample < (if (force) 400L else 800L)) return
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isInteractive) return
        lastSample = now
        sampling = true
        val rects = items.map { rectOf(it).apply { inset(-dp(3), -dp(3)) } }
        acc.sampleLuma(rects) { lumas ->
            handler.post {
                sampling = false
                if (added && lumas != null) {
                    items.forEachIndexed { i, item ->
                        val l = lumas.getOrNull(i) ?: return@forEachIndexed
                        if (l > 0.62f) item.dark = true else if (l < 0.45f) item.dark = false
                        item.view.setDark(item.dark)
                    }
                }
            }
        }
    }

    // ====================== Data ======================

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_CONFIGURATION_CHANGED -> {
                    lastRotate = SystemClock.uptimeMillis()
                    revealUntil = 0L
                    applySettings()
                }
                Intent.ACTION_SCREEN_ON -> requestSample(true)
                else -> refreshAll()
            }
        }
    }

    private fun registerReceiver() {
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
            else ctx.registerReceiver(receiver, f)
            receiverOn = true
        } catch (_: Exception) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!added) return
            refreshTime()
            if (count % 3 == 0) {
                if (Build.VERSION.SDK_INT >= 31 && !displayOk && hasPhonePerm()) registerTelephony()
                refreshSignal(); refreshDnd(); refreshBattery()
            }
            if (count % 2 == 0) { updateVisibility(); requestSample(false) }
            count++
            handler.postDelayed(this, 1000L)
        }
    }

    private fun refreshAll() {
        refreshTime(); refreshBattery(); refreshDnd(); refreshSignal()
    }

    private fun refreshTime() {
        val pattern = if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm"
        clock.time = SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
    }

    private fun refreshBattery() {
        try {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val charging = plugged != 0 &&
                (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
            if (level >= 0 && scale > 0) battery.set(level * 100 / scale, charging)
        } catch (_: Exception) {}
    }

    private fun refreshDnd() {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val f = nm.currentInterruptionFilter
            clock.dnd = f != NotificationManager.INTERRUPTION_FILTER_ALL &&
                f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        } catch (_: Exception) {}
    }

    // ====================== Sinyal asli, paket data, wifi, mode pesawat ======================

    private var sigLevel = -1            // level sinyal asli 0..4 dari HP (-1 = belum diketahui)
    private var overrideType = 0         // TelephonyDisplayInfo.overrideNetworkType (3/4 = 5G NSA)
    private var displayOk = false        // callback tipe jaringan berhasil didaftarkan
    private var teleCb: Any? = null
    private var legacy: PhoneStateListener? = null

    private fun hasPhonePerm() =
        ctx.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun registerTelephony() {
        unregisterTelephony()
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        try {
            if (Build.VERSION.SDK_INT >= 28) tm.signalStrength?.let { sigLevel = it.level }
        } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                registerCallback31(tm)
            } else {
                val l = object : PhoneStateListener() {
                    override fun onSignalStrengthsChanged(s: SignalStrength) {
                        sigLevel = s.level
                        handler.post { refreshSignal() }
                    }
                }
                tm.listen(l, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS)
                legacy = l
            }
        } catch (_: Exception) {}
    }

    @android.annotation.TargetApi(31)
    private fun registerCallback31(tm: TelephonyManager) {
        // Dengan izin READ_PHONE_STATE kita juga tahu tipe jaringan (5G NSA); tanpa izin hanya sinyal
        try {
            val c = object : TelephonyCallback(),
                TelephonyCallback.SignalStrengthsListener,
                TelephonyCallback.DisplayInfoListener {
                override fun onSignalStrengthsChanged(s: SignalStrength) {
                    sigLevel = s.level
                    handler.post { refreshSignal() }
                }
                override fun onDisplayInfoChanged(t: TelephonyDisplayInfo) {
                    overrideType = t.overrideNetworkType
                    handler.post { refreshSignal() }
                }
            }
            tm.registerTelephonyCallback(ctx.mainExecutor, c)
            teleCb = c
            displayOk = true
        } catch (e: SecurityException) {
            displayOk = false
            val c = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(s: SignalStrength) {
                    sigLevel = s.level
                    handler.post { refreshSignal() }
                }
            }
            tm.registerTelephonyCallback(ctx.mainExecutor, c)
            teleCb = c
        }
    }

    @Suppress("DEPRECATION")
    private fun unregisterTelephony() {
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                (teleCb as? TelephonyCallback)?.let { tm.unregisterTelephonyCallback(it) }
            } else {
                legacy?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
            }
        } catch (_: Exception) {}
        teleCb = null
        legacy = null
        displayOk = false
    }

    private fun netLabel(tm: TelephonyManager, caps: NetworkCapabilities): String {
        var t = TelephonyManager.NETWORK_TYPE_UNKNOWN
        var known = false
        try {
            t = tm.dataNetworkType
            known = true
        } catch (_: SecurityException) {}
        if (!known || t == TelephonyManager.NETWORK_TYPE_UNKNOWN) {
            // Tanpa izin: tebak dari kecepatan unduh jaringan
            return if (caps.linkDownstreamBandwidthKbps >= 150_000) "5G" else "4G"
        }
        // overrideNetworkType 3 = NR_NSA, 4 = NR_ADVANCED (5G di atas jaringan LTE)
        if (overrideType == 3 || overrideType == 4) return "5G"
        return when (t) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_TD_SCDMA,
            TelephonyManager.NETWORK_TYPE_EVDO_0, TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_EVDO_B, TelephonyManager.NETWORK_TYPE_EHRPD -> "3G"
            TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_CDMA, TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_GSM -> "E"
            else -> "4G"
        }
    }

    @Suppress("DEPRECATION")
    private fun refreshSignal() {
        val airplane = try {
            Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (_: Exception) { false }

        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        var level = 0
        try {
            if (!airplane && tm.simState == TelephonyManager.SIM_STATE_READY) {
                if (sigLevel < 0 && Build.VERSION.SDK_INT >= 28) tm.signalStrength?.let { sigLevel = it.level }
                level = if (sigLevel >= 0) sigLevel else 0
            }
        } catch (_: Exception) {}

        // Dua SIM: baca sinyal tiap SIM (butuh izin Phone State)
        var level2 = -1
        if (!airplane && hasPhonePerm() && Build.VERSION.SDK_INT >= 28) {
            try {
                val sm = ctx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
                val subs = sm.activeSubscriptionInfoList?.sortedBy { it.simSlotIndex }
                if (subs != null && subs.size >= 2) {
                    val lv = subs.take(2).map { info ->
                        try {
                            tm.createForSubscriptionId(info.subscriptionId).signalStrength?.level ?: 0
                        } catch (_: Exception) { 0 }
                    }
                    level = lv[0]
                    level2 = lv[1]
                }
            } catch (_: Exception) {}
        }

        var wifi = -1
        var net: String? = null
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    val w = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    wifi = WifiManager.calculateSignalLevel(w.connectionInfo.rssi, 4)
                } else if (!airplane && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    net = netLabel(tm, caps)
                }
            }
        } catch (_: Exception) {}

        signal.airplane = airplane
        signal.level = level.coerceIn(0, 4)
        signal.level2 = if (level2 < 0) -1 else level2.coerceIn(0, 4)
        signal.wifi = wifi
        signal.net = net
    }
}
