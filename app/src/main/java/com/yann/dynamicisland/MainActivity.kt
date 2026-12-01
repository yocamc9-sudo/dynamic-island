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
        layout.addView(button("3. Aktifkan Aksesibilitas (supaya pill bisa diketuk)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        layout.addView(button("Tes Notifikasi") { IslandNotificationListener.instance?.showDemo() })
        layout.addView(button("Tes Telepon") { IslandNotificationListener.instance?.showDemoCall() })
        layout.addView(button("Tes Timer") { IslandNotificationListener.instance?.showDemoTimer() })
        layout.addView(button("Tes Rekam") { IslandNotificationListener.instance?.showDemoRecord() })

        layout.addView(header("\nPill kecil"))
        slider(layout, "Lebar pill", Prefs.W, 60, 200, "dp", false)
        slider(layout, "Tinggi pill", Prefs.H, 20, 60, "dp", false)
        slider(layout, "Jarak dari atas", Prefs.TOP, 0, 60, "dp", false)

        layout.addView(header("\nPopup persegi panjang (balas / kontrol musik)"))
        layout.addView(TextView(this).apply { text = "Geser slider di bawah untuk lihat contoh popup. Tap popup untuk menutup. Pill dengan musik, timer, rekam, atau telepon berjalan: sekali tap langsung membuka popup." })
        slider(layout, "Lebar popup", Prefs.EW, 260, 400, "dp", true)
        slider(layout, "Tinggi popup minimal", Prefs.PH, 80, 300, "dp", true)
        slider(layout, "Kebulatan sudut", Prefs.RAD, 8, 50, "dp", true)

        layout.addView(header("\nLainnya"))
        slider(layout, "Lama tampil banner", Prefs.SHOW, 2, 10, "detik", false)
        layout.addView(button("Reset pengaturan") {
            Prefs.reset(this)
            IslandNotificationListener.instance?.applySettings()
            recreate()
        })

        setContentView(ScrollView(this).apply { addView(layout) })
    }

    private fun header(t: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun slider(
        parent: LinearLayout, label: String, key: String,
        minV: Int, maxV: Int, unit: String, preview: Boolean
    ) {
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
                    val l = IslandNotificationListener.instance
                    if (preview) l?.previewPopup() else l?.applySettings()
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
        val accOk = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
            ?.contains(packageName) == true
        status.text = "Overlay: ${if (overlayOk) "aktif" else "belum diizinkan"}\n" +
            "Akses notifikasi: ${if (notifOk) "aktif" else "belum diizinkan"}\n" +
            "Aksesibilitas (pill bisa diketuk): ${if (accOk) "aktif" else "belum aktif"}"
        IslandNotificationListener.instance?.ensureIsland()
    }
}
