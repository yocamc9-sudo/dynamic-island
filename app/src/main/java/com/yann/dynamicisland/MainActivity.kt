package com.yann.dynamicisland

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private var startTab = 0
    }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private val cCard = Color.parseColor("#1C1C1E")
    private val cCard2 = Color.parseColor("#3A3A3C")
    private val cNav = Color.parseColor("#111113")
    private val cLine = Color.parseColor("#2C2C2E")
    private val cAccent = Color.parseColor("#0A84FF")
    private val cOrange = Color.parseColor("#FF9F0A")
    private val cGreen = Color.parseColor("#30D158")
    private val cRed = Color.parseColor("#FF453A")
    private val cGray = Color.parseColor("#8E8E93")

    private class Nav(val holder: FrameLayout, val icon: ImageView, val label: TextView)

    private val navs = ArrayList<Nav>()
    private val pages = ArrayList<View>()
    private val badges = ArrayList<Pair<TextView, () -> Boolean>>()
    private var tab = -1

    // ====================== Siklus hidup ======================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        // Izin baca tipe jaringan supaya status bar bisa menampilkan 5G / 4G dengan tepat
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.READ_PHONE_STATE), 77)
        }

        pages.add(buildHome())
        pages.add(buildPosition())
        pages.add(buildStatus())
        pages.add(buildAbout())

        val content = FrameLayout(this)
        pages.forEach {
            it.visibility = View.GONE
            content.addView(it, FrameLayout.LayoutParams(MATCH, MATCH))
        }

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(cNav)
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        val titles = listOf("Utama", "Atur Posisi", "Status Bar", "Tentang")
        val icons = listOf(
            R.drawable.ic_nav_home, R.drawable.ic_nav_tune,
            R.drawable.ic_nav_status, R.drawable.ic_nav_info
        )
        titles.forEachIndexed { i, t ->
            val item = navItem(i, t, icons[i])
            navs.add(item.second)
            nav.addView(item.first, LinearLayout.LayoutParams(0, WRAP, 1f))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(View(this@MainActivity).apply { setBackgroundColor(cLine) },
                LinearLayout.LayoutParams(MATCH, dp(1)))
            addView(nav, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        setContentView(root)

        select(startTab)
        startTab = 0
    }

    override fun onResume() {
        super.onResume()
        refreshBadges()
        IslandNotificationListener.instance?.ensureIsland()
        IslandNotificationListener.instance?.setOutline(tab == 1)
    }

    override fun onPause() {
        IslandNotificationListener.instance?.setOutline(false)
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    // ====================== Helper ======================

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(t: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun roundBg(color: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun alphaOf(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    private fun btn(label: String, color: Int, onClick: () -> Unit) = tv(label, 14f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), roundBg(color, 14), null
        )
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun LinearLayout.card(build: LinearLayout.() -> Unit) {
        val c = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = roundBg(cCard, 20)
            build()
        }
        addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
    }

    private fun page(center: Boolean = false, build: LinearLayout.() -> Unit): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(24))
            if (center) gravity = Gravity.CENTER
            build()
        }
        return ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(col)
        }
    }

    private fun LinearLayout.header(title: String, sub: String) {
        addView(tv(title, 30f, Color.WHITE, true))
        addView(tv(sub, 14f, cGray).apply {
            setPadding(0, dp(4), 0, dp(18))
            setLineSpacing(0f, 1.15f)
        })
    }

    private fun LinearLayout.section(t: String) {
        addView(tv(t, 17f, Color.WHITE, true).apply { setPadding(0, 0, 0, dp(2)) })
    }

    private fun LinearLayout.tip(head: String, desc: String) {
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(7), 0, dp(7))
            addView(tv(head, 14f, cOrange, true))
            addView(tv(desc, 13f, cGray).apply { setLineSpacing(0f, 1.15f) })
        })
    }

    private fun LinearLayout.row2(a: View, b: View) {
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(a, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = dp(5) })
            addView(b, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(5) })
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
    }

    private fun LinearLayout.infoRow(label: String, value: String) {
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
            addView(tv(label, 14f, cGray), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(tv(value, 14f, Color.WHITE, true).apply { gravity = Gravity.END },
                LinearLayout.LayoutParams(0, WRAP, 1.4f))
        })
    }

    // ====================== Navigasi bawah ======================

    private fun navItem(i: Int, title: String, iconRes: Int): Pair<View, Nav> {
        val icon = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(cGray)
        }
        val holder = FrameLayout(this).apply {
            addView(icon, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        val label = tv(title, 11f, cGray)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(holder, LinearLayout.LayoutParams(dp(60), dp(32)))
            addView(label, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(2) })
            isClickable = true
            setOnClickListener { select(i) }
        }
        return Pair(box, Nav(holder, icon, label))
    }

    private fun select(i: Int) {
        if (i == tab) return
        tab = i
        IslandNotificationListener.instance?.setOutline(i == 1)
        pages.forEachIndexed { idx, p ->
            p.animate().cancel()
            if (idx == i) {
                p.visibility = View.VISIBLE
                p.alpha = 0f
                p.translationY = dp(14).toFloat()
                p.animate().alpha(1f).translationY(0f).setDuration(240L).start()
            } else {
                p.visibility = View.GONE
            }
        }
        navs.forEachIndexed { idx, n ->
            val on = idx == i
            n.icon.setColorFilter(if (on) cAccent else cGray)
            n.label.setTextColor(if (on) cAccent else cGray)
            n.label.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            n.holder.background = if (on) roundBg(alphaOf(cAccent, 0x33), 16) else null
        }
    }

    // ====================== Tab 1: Utama (cara pemakaian) ======================

    private fun overlayOk() = Settings.canDrawOverlays(this)

    private fun notifOk() = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        ?.contains(packageName) == true

    private fun accOk() = Settings.Secure.getString(contentResolver, "enabled_accessibility_services")
        ?.contains(packageName) == true

    private fun refreshBadges() {
        badges.forEach { (tv, ok) ->
            val on = ok()
            tv.text = if (on) "Aktif" else "Belum"
            tv.setTextColor(if (on) cGreen else cOrange)
            tv.background = roundBg(alphaOf(if (on) cGreen else cOrange, 0x2E), 12)
        }
    }

    private fun LinearLayout.step(
        n: Int, title: String, desc: String, ok: () -> Boolean, action: String, onClick: () -> Unit
    ) {
        card {
            val top = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val num = tv(n.toString(), 14f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(cAccent)
                }
            }
            top.addView(num, LinearLayout.LayoutParams(dp(28), dp(28)))
            top.addView(tv(title, 16f, Color.WHITE, true),
                LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(12) })
            val badge = tv("", 12f, cGray, true).apply { setPadding(dp(10), dp(4), dp(10), dp(4)) }
            top.addView(badge)
            badges.add(Pair(badge, ok))
            addView(top)
            addView(tv(desc, 13f, cGray).apply {
                setPadding(0, dp(10), 0, dp(12))
                setLineSpacing(0f, 1.15f)
            })
            addView(btn(action, cAccent, onClick))
        }
    }

    private fun buildHome(): View = page {
        header("Cara Pemakaian", "Ikuti langkah-langkah ini supaya Dynamic Island aktif di HP kamu.")

        step(1, "Izinkan Overlay", "Supaya pill bisa tampil di atas aplikasi lain.",
            { overlayOk() }, "Buka pengaturan overlay") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        step(2, "Izinkan Akses Notifikasi", "Supaya notifikasi, musik, timer, rekam, dan telepon bisa muncul di pill.",
            { notifOk() }, "Buka akses notifikasi") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        step(3, "Aktifkan Aksesibilitas", "Supaya pill bisa diketuk di area status bar. Tidak membaca isi layar.",
            { accOk() }, "Buka aksesibilitas") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        card {
            section("Cara pakai pill")
            tip("Ketuk 1x", "Buka popup kontrol (musik, timer, rekam, telepon). Di banner notifikasi, buka kotak balas.")
            tip("Ketuk 2x", "Buka aplikasinya langsung.")
            tip("Tahan", "Buka popup kontrol.")
            tip("Geser ke atas", "Kecilkan popup jadi pill lagi.")
            tip("Ketuk bulatan di samping pill", "Tukar item yang berjalan (mis. musik dan timer).")
        }

        card {
            section("Ubah ukuran & posisi")
            addView(tv("Atur lebar, tinggi, dan jarak pill dari atas di tab Atur Posisi.", 13f, cGray).apply {
                setPadding(0, dp(4), 0, dp(12))
            })
            addView(btn("Buka Atur Posisi", cCard2) { this@MainActivity.select(1) })
        }
    }

    // ====================== Tab 2: Atur posisi ======================

    private fun island(block: IslandNotificationListener.() -> Unit) {
        val l = IslandNotificationListener.instance
        if (l == null) {
            Toast.makeText(this, "Izinkan akses notifikasi dulu (lihat tab Utama)", Toast.LENGTH_SHORT).show()
        } else {
            l.block()
        }
    }

    private fun LinearLayout.slider(
        label: String, key: String, minV: Int, maxV: Int, unit: String, preview: Boolean
    ) {
        val value = tv("", 13f, cGray).apply { setPadding(0, dp(12), 0, 0) }
        val sb = SeekBar(this@MainActivity).apply {
            min = minV
            max = maxV
            progress = Prefs.get(this@MainActivity, key)
            progressTintList = ColorStateList.valueOf(cAccent)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(cCard2)
        }
        fun refresh() { value.text = "$label: ${sb.progress} $unit" }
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
        addView(value)
        addView(sb)
    }

    private fun buildPosition(): View = page {
        header("Atur Posisi", "Geser slider, hasilnya langsung terlihat di pill atas layar.")

        card {
            section("Pill kecil")
            slider("Lebar pill", Prefs.W, 60, 200, "dp", false)
            slider("Tinggi pill", Prefs.H, 20, 60, "dp", false)
            slider("Jarak dari atas", Prefs.TOP, 0, 60, "dp", false)
        }

        card {
            section("Popup")
            addView(tv("Geser slider untuk lihat contoh popup. Ketuk popup untuk menutup.", 12f, cGray).apply {
                setPadding(0, dp(2), 0, 0)
            })
            slider("Lebar popup", Prefs.EW, 260, 400, "dp", true)
            slider("Tinggi popup minimal", Prefs.PH, 80, 300, "dp", true)
            slider("Kebulatan sudut", Prefs.RAD, 8, 50, "dp", true)
        }

        card {
            section("Lainnya")
            slider("Lama tampil banner", Prefs.SHOW, 2, 10, "detik", false)
        }

        card {
            section("Tes tampilan")
            row2(
                btn("Notifikasi", cCard2) { island { showDemo() } },
                btn("Telepon", cCard2) { island { showDemoCall() } }
            )
            row2(
                btn("Timer", cCard2) { island { showDemoTimer() } },
                btn("Rekam", cCard2) { island { showDemoRecord() } }
            )
        }

        addView(btn("Reset pengaturan", alphaOf(cRed, 0xCC)) {
            Prefs.reset(this@MainActivity)
            IslandNotificationListener.instance?.applySettings()
            startTab = 1
            recreate()
        })
    }

    // ====================== Tab 3: Status bar ======================

    private fun LinearLayout.toggle(label: String, key: String) {
        val sw = Switch(this@MainActivity).apply {
            isChecked = Prefs.get(this@MainActivity, key) == 1
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(cGreen, cCard2)
            )
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, on ->
                Prefs.set(this@MainActivity, key, if (on) 1 else 0)
                IslandNotificationListener.instance?.applySettings()
            }
        }
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            addView(tv(label, 15f, Color.WHITE), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(sw)
        })
    }

    private fun buildStatus(): View = page {
        header("Status Bar", "Jam, sinyal, baterai, dan mode jangan ganggu ala iPhone. Posisi tiap bagian bisa diatur sendiri.")

        card {
            section("Tampilan")
            toggle("Tampilkan status bar", Prefs.SB_ON)
            toggle("Selalu tampil di mode lanskap (mati = muncul sebentar saat ditarik dari atas)", Prefs.SB_LAND)
            toggle("Persen baterai", Prefs.SB_PCT)
            toggle("Warna otomatis (putih / hitam)", Prefs.SB_AUTO)
            slider("Ukuran jam", Prefs.SB_SCALE, 60, 180, "%", false)
        }
        card {
            section("Jam")
            slider("Jarak dari kiri", Prefs.SB_CX, 0, 250, "dp", false)
            slider("Jarak dari atas", Prefs.SB_CY, 0, 80, "dp", false)
        }
        card {
            section("Sinyal")
            slider("Ukuran sinyal", Prefs.SB_SSCALE, 60, 180, "%", false)
            slider("Jarak dari kanan", Prefs.SB_SX, 0, 250, "dp", false)
            slider("Jarak dari atas", Prefs.SB_SY, 0, 80, "dp", false)
        }
        card {
            section("Baterai")
            slider("Ukuran baterai", Prefs.SB_BSCALE, 60, 180, "%", false)
            slider("Ukuran angka persen", Prefs.SB_PCTSIZE, 50, 200, "%", false)
            slider("Jarak dari kanan", Prefs.SB_BX, 0, 250, "dp", false)
            slider("Jarak dari atas", Prefs.SB_BY, 0, 80, "dp", false)
        }
        card {
            section("Catatan")
            addView(tv(
                "Status bar ini digambar di atas status bar asli, jadi aktifkan Aksesibilitas (tab Utama) supaya tampil di atasnya. " +
                    "Warna otomatis butuh Android 11+ dan aksesibilitas yang dimatikan lalu dinyalakan lagi setelah update. " +
                    "Kalau pill menyentuh jam, sinyal, atau baterai, bagian itu otomatis blur supaya tidak bertumpuk. " +
                    "Hijau = sedang dicas, merah = 20% ke bawah.",
                13f, cGray
            ).apply {
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(0f, 1.2f)
            })
        }
    }

    // ====================== Tab 4: Tentang ======================

    private fun buildAbout(): View = page {
        val ver = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) { "1.0" }

        val avatar = FrameLayout(this@MainActivity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(cOrange, cAccent)).apply {
                shape = GradientDrawable.OVAL
            }
            addView(tv("Y", 44f, Color.WHITE, true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
        addView(avatar, LinearLayout.LayoutParams(dp(96), dp(96)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(8)
        })
        addView(tv("Dynamic Island", 26f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, 0)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(tv("By YannDep", 15f, cOrange, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(4))
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(tv("Versi $ver", 12f, cGray).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(18))
        }, LinearLayout.LayoutParams(MATCH, WRAP))

        card {
            section("Tentang aplikasi")
            addView(tv(
                "Dynamic Island membawa pill ala iPhone ke layar Android kamu: notifikasi, kontrol musik dengan lirik, " +
                    "timer, perekam, dan panggilan telepon, semua di satu pill yang bisa diatur sesukamu.",
                13f, cGray
            ).apply {
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(0f, 1.2f)
            })
        }

        card {
            section("Pembuat")
            infoRow("Dibuat oleh", "YannDep")
            infoRow("Aplikasi", "Dynamic Island")
            infoRow("Versi", ver)
            infoRow("Package", packageName)
        }

        card {
            section("Fitur")
            infoRow("Notifikasi", "Banner + balas cepat")
            infoRow("Musik", "Kontrol + lirik")
            infoRow("Timer & rekam", "Tampil di pill")
            infoRow("Telepon", "Terima / tolak")
        }
    }
}
