package com.yann.dynamicisland

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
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

    private fun dp(v: Int) = (v * Resources.getSystem().displayMetrics.density).toInt()
    private fun screenW() = Resources.getSystem().displayMetrics.widthPixels
    private fun isLandscape(): Boolean {
        val m = Resources.getSystem().displayMetrics
        return m.widthPixels > m.heightPixels
    }

    private fun visibleNow() =
        Prefs.get(ctx, Prefs.SB_ON) == 1 && (!isLandscape() || Prefs.get(ctx, Prefs.SB_LAND) == 1)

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
        try {
            items.forEach { wm.addView(it.view, it.p) }
            added = true
        } catch (e: Exception) {
            items.forEach { try { wm.removeView(it.view) } catch (_: Exception) {} }
            added = false
            return
        }
        registerReceiver()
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
        if (added) {
            items.forEach { try { wm.removeView(it.view) } catch (_: Exception) {} }
            added = false
        }
        sampling = false
    }

    fun applySettings() {
        if (!added) return
        val sc = Prefs.get(ctx, Prefs.SB_SCALE) / 100f
        items.forEach { it.view.scaleF = sc }
        battery.showPct = Prefs.get(ctx, Prefs.SB_PCT) == 1
        applyPositions()
        updateVisibility()
        items.forEach { updateLayout(it) }
        updateBlur()
        requestSample(true)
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

    private fun updateBlur() {
        if (!added) return
        val zone = Rect(island).apply { inset(-dp(8), -dp(4)) }
        items.forEach {
            val hit = !island.isEmpty && Rect.intersects(rectOf(it), zone)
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
            if (count % 3 == 0) { refreshSignal(); refreshDnd(); refreshBattery() }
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

    @Suppress("DEPRECATION")
    private fun refreshSignal() {
        var level = 4
        try {
            val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            if (tm.simState != TelephonyManager.SIM_STATE_READY) {
                level = 0
            } else if (Build.VERSION.SDK_INT >= 28) {
                tm.signalStrength?.let { level = it.level }
            }
        } catch (_: Exception) {}
        var wifi = -1
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val w = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                wifi = WifiManager.calculateSignalLevel(w.connectionInfo.rssi, 4)
            }
        } catch (_: Exception) {}
        signal.level = level.coerceIn(0, 4)
        signal.wifi = wifi
    }
}
