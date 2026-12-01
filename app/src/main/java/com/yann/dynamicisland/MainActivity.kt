package com.yann.dynamicisland

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
        }

        layout.addView(TextView(this).apply {
            text = "Dynamic Island"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        })
        status = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        layout.addView(status)

        layout.addView(button("1. Izinkan Overlay") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        layout.addView(button("2. Izinkan Akses Notifikasi") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        layout.addView(button("Tes Notifikasi") { IslandNotificationListener.instance?.showDemo() })
        layout.addView(button("Tes Telepon") { IslandNotificationListener.instance?.showDemoCall() })

        layout.addView(TextView(this).apply {
            text = "\nPengaturan Ukuran"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        })
        slider(layout, "Lebar pill", Prefs.W, 60, 200, "dp")
        slider(layout, "Tinggi pill", Prefs.H, 20, 60, "dp")
        slider(layout, "Jarak dari atas", Prefs.TOP, 0, 60, "dp")
        slider(layout, "Lebar popup", Prefs.EW, 260, 400, "dp")
        slider(layout, "Lama tampil banner", Prefs.SHOW, 2, 10, "detik")
        layout.addView(button("Reset pengaturan") {
            Prefs.reset(this)
            IslandNotificationListener.instance?.applySettings()
            recreate()
        })

        setContentView(ScrollView(this).apply { addView(layout) })
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun slider(parent: LinearLayout, label: String, key: String, minV: Int, maxV: Int, unit: String) {
        val tv = TextView(this).apply { setPadding(0, 24, 0, 0) }
        val sb = SeekBar(this).apply {
            min = minV
            max = maxV
            progress = Prefs.get(this@MainActivity, key)
        }
        fun refresh() { tv.text = "$label: ${sb.progress} $unit" }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                refresh()
                if (fromUser) {
                    Prefs.set(this@MainActivity, key, p)
                    IslandNotificationListener.instance?.applySettings()
                }
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        refresh()
        parent.addView(tv)
        parent.addView(sb)
    }

    override fun onResume() {
        super.onResume()
        val overlayOk = Settings.canDrawOverlays(this)
        val notifOk = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        status.text = "Overlay: ${if (overlayOk) "✅" else "❌"}\nAkses notifikasi: ${if (notifOk) "✅" else "❌"}"
        IslandNotificationListener.instance?.ensureIsland()
    }
}
