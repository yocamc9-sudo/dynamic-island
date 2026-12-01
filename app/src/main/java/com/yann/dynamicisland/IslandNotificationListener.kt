package com.yann.dynamicisland

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min

class IslandNotificationListener : NotificationListenerService() {

    companion object {
        var instance: IslandNotificationListener? = null
    }

    private var island: IslandView? = null
    private var statusBar: StatusBarOverlay? = null
    private var music: MusicWatcher? = null

    // ---------------- Siklus hidup ----------------

    fun ensureIsland() {
        if (island == null && (Settings.canDrawOverlays(this) || IslandAccessibilityService.instance != null)) {
            island = IslandView(this).also {
                it.onBounds = { l, t, r, b -> statusBar?.setIslandRect(l, t, r, b) }
                it.onBubbleBounds = { l, t, r, b -> statusBar?.setBubbleRect(l, t, r, b) }
                it.show()
            }
        }
        if (statusBar == null && (Settings.canDrawOverlays(this) || IslandAccessibilityService.instance != null)) {
            statusBar = StatusBarOverlay(this).also { it.show() }
        }
    }

    /** Dipanggil layanan aksesibilitas saat jendela berganti: baca ulang warna latar status bar. */
    fun statusBarSample() { statusBar?.requestSample(false) }

    /** Ambil timer / rekam / telepon yang sudah berjalan sebelum layanan tersambung. */
    private fun loadActive() {
        try {
            activeNotifications?.forEach { if (it.packageName != packageName) idleFrom(it) }
        } catch (e: Exception) {}
    }

    /** Dipanggil saat layanan aksesibilitas aktif / mati: gambar ulang pill di jendela yang sesuai. */
    fun rebuildIsland() {
        statusBar?.hide()
        statusBar = null
        island?.hide()
        island = null
        ensureIsland()
        loadActive()
        music?.let { it.stop(); it.start() }
    }

    /** Garis biru muda di sekeliling pill supaya posisinya kelihatan saat di tab Atur Posisi. */
    fun setOutline(on: Boolean) {
        ensureIsland()
        island?.setOutline(on)
    }

    fun applySettings() {
        ensureIsland()
        island?.applySettings()
        statusBar?.applySettings()
    }

    override fun onListenerConnected() {
        instance = this
        ensureIsland()
        loadActive()
        music = MusicWatcher(this, ComponentName(this, IslandNotificationListener::class.java)) { s, changed ->
            onMusic(s, changed)
        }.also { it.start() }
    }

    override fun onListenerDisconnected() {
        loopOn = false
        mainHandler.removeCallbacks(loopRunner)
        music?.stop()
        music = null
        statusBar?.hide()
        statusBar = null
        island?.hide()
        island = null
        instance = null
    }

    override fun onDestroy() {
        music?.stop()
        statusBar?.hide()
        statusBar = null
        island?.hide()
        island = null
        instance = null
        super.onDestroy()
    }

    // ---------------- Notifikasi ----------------

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        val extras = n.extras
        val icon = appIcon(sbn.packageName)
        // Judul & isi dengan cadangan berlapis, supaya notifikasi aplikasi apa pun tetap terbaca
        val title = titleOf(sbn)
        val text = textOf(n)

        ensureIsland()
        val isl = island ?: return

        // Telepon berlangsung, timer, rekaman -> masuk pill (tap langsung buka popup)
        if (idleFrom(sbn)) return

        // Telepon masuk
        if (n.category == Notification.CATEGORY_CALL) {
            if (callType(n) == 1) {
                isl.present(
                    IslandItem(
                        key = sbn.key, kind = IslandKind.CALL, icon = icon,
                        title = title ?: "Panggilan masuk",
                        text = if (text.isBlank()) "Panggilan masuk" else text,
                        onOpen = openAction(sbn), actions = actionsFrom(n, IslandKind.CALL)
                    )
                )
            }
            return
        }

        if (isHidden(sbn)) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0 && hasChildren(sbn)) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 && isNoisyOngoing(n)) return
        if (title.isBlank() && text.isBlank()) return

        // Notifikasi yang sama persis (judul + isi) tidak ditampilkan lagi
        val sig = "$title|$text"
        if (shownSig[sbn.key] == sig) return
        shownSig[sbn.key] = sig
        if (shownSig.size > 200) shownSig.remove(shownSig.keys.first())

        // Notifikasi biasa (WhatsApp dll): banner dulu, kotak balas baru muncul setelah diketuk
        isl.present(
            IslandItem(
                key = sbn.key, kind = IslandKind.NOTIF, icon = senderIcon(n) ?: icon,
                title = title, text = text,
                onOpen = openAction(sbn),
                onReply = replyHandler(n),
                onMarkRead = markReadHandler(sbn)
            )
        )
    }

    private val shownSig = LinkedHashMap<String, String>()

    /** Judul: EXTRA_TITLE -> judul besar -> judul percakapan -> nama aplikasi. */
    private fun titleOf(sbn: StatusBarNotification): String {
        val e = sbn.notification.extras
        fun cs(k: String) = e.getCharSequence(k)?.toString()?.takeIf { it.isNotBlank() }
        return cs(Notification.EXTRA_TITLE) ?: cs(Notification.EXTRA_TITLE_BIG)
            ?: cs(Notification.EXTRA_CONVERSATION_TITLE) ?: appLabel(sbn.packageName)
    }

    /** Isi: EXTRA_TEXT -> teks besar -> pesan terakhir -> baris terakhir -> teks kecil / ringkasan. */
    private fun textOf(n: Notification): String {
        val e = n.extras
        fun cs(k: String) = e.getCharSequence(k)?.toString()?.takeIf { it.isNotBlank() }
        cs(Notification.EXTRA_TEXT)?.let { return it }
        cs(Notification.EXTRA_BIG_TEXT)?.let { return it }
        try {
            val msgs = e.getParcelableArray(Notification.EXTRA_MESSAGES)
            val last = msgs?.lastOrNull() as? Bundle
            last?.getCharSequence("text")?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
        } catch (_: Exception) {}
        try {
            e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()?.toString()
                ?.takeIf { it.isNotBlank() }?.let { return it }
        } catch (_: Exception) {}
        return cs(Notification.EXTRA_SUB_TEXT) ?: cs(Notification.EXTRA_SUMMARY_TEXT) ?: ""
    }

    /** Notifikasi senyap tingkat terendah (mis. "aplikasi berjalan di latar") tidak ditampilkan. */
    private fun isHidden(sbn: StatusBarNotification): Boolean {
        return try {
            val r = NotificationListenerService.Ranking()
            getCurrentRanking().getRanking(sbn.key, r) && r.importance <= NotificationManager.IMPORTANCE_MIN
        } catch (_: Exception) { false }
    }

    /** Ringkasan grup hanya dilewati kalau notifikasi anaknya ada (yang anak sudah tampil sendiri). */
    private fun hasChildren(sbn: StatusBarNotification): Boolean {
        return try {
            val g = sbn.groupKey
            activeNotifications.any {
                it.key != sbn.key && it.groupKey == g && it.packageName == sbn.packageName &&
                    it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0
            }
        } catch (_: Exception) { true }
    }

    /** Ongoing yang bukan untuk dibaca: progres unduhan, layanan latar, musik. */
    private fun isNoisyOngoing(n: Notification): Boolean {
        val e = n.extras
        if (e.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0 || e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return true
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return true
        return when (n.category) {
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_STATUS, Notification.CATEGORY_SYSTEM -> true
            else -> false
        }
    }

    /** Foto profil pengirim (large icon notifikasi, mis. WhatsApp). null kalau tidak ada. */
    private fun senderIcon(n: Notification): Drawable? = try {
        n.getLargeIcon()?.loadDrawable(this)
    } catch (e: Exception) { null }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        shownSig.remove(sbn.key)
        island?.remove(sbn.key)
    }

    /** 1 = masuk, 2 = sedang berlangsung, 0 = tidak diketahui. */
    private fun callType(n: Notification): Int {
        if (Build.VERSION.SDK_INT >= 31) {
            val t = n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
            if (t == 1 || t == 2) return t
        }
        if (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) return 2
        if (n.fullScreenIntent != null) return 1
        return if ((n.actions?.size ?: 0) >= 2) 1 else 0
    }

    private fun chronoWhen(n: Notification): Long =
        if (n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)) n.`when` else 0L

    private val recordRegex = Regex("record|rekam|merekam|perekam|voice ?memo|recorder|screen ?cap|capture|tangkap layar|sound ?rec|voice ?rec", RegexOption.IGNORE_CASE)
    private val clockPkgRegex = Regex("clock|timer|stopwatch|alarm", RegexOption.IGNORE_CASE)

    /** Timer = hitung mundur / aplikasi jam; rekam = perekam suara / layar. Deteksi berdasarkan notifikasi. */
    private fun ongoingKind(sbn: StatusBarNotification, title: String?, text: String): IslandKind? {
        val e = sbn.notification.extras
        val chrono = e.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val down = e.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        if (chrono && down) return IslandKind.TIMER
        if (recordRegex.containsMatchIn("${sbn.packageName} ${title ?: ""} $text")) return IslandKind.RECORD
        if (chrono && clockPkgRegex.containsMatchIn(sbn.packageName)) return IslandKind.TIMER
        return null
    }

    /** Pasang item yang berjalan terus ke pill. true = notifikasi ini sudah ditangani. */
    private fun idleFrom(sbn: StatusBarNotification): Boolean {
        val isl = island ?: return false
        val n = sbn.notification
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val icon = appIcon(sbn.packageName)

        if (n.category == Notification.CATEGORY_CALL) {
            if (callType(n) != 2) return false
            isl.setIdle(
                IslandItem(
                    key = sbn.key, kind = IslandKind.CALL, icon = icon,
                    title = title ?: appLabel(sbn.packageName),
                    text = if (text.isBlank()) "Sedang berbicara" else text,
                    onOpen = openAction(sbn), actions = actionsFrom(n, IslandKind.CALL),
                    clockWhen = chronoWhen(n)
                )
            )
            return true
        }

        if (n.flags and Notification.FLAG_ONGOING_EVENT == 0) return false
        if (n.category == Notification.CATEGORY_TRANSPORT) return false
        val kind = ongoingKind(sbn, title, text) ?: return false
        isl.setIdle(
            IslandItem(
                key = sbn.key, kind = kind, icon = icon,
                title = title ?: appLabel(sbn.packageName), text = text,
                onOpen = openAction(sbn), actions = actionsFrom(n, kind),
                clockWhen = chronoWhen(n),
                countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
            )
        )
        return true
    }

    // ---------------- Tombol dari aksi notifikasi (ikon, bukan emoji) ----------------

    private val dangerRe = Regex(
        "\\b(stop|end|hang ?up|decline|reject|delete|reset|cancel|disconnect)\\b|hentikan|berhenti|selesai|akhiri|tutup|putus|tolak|hapus|batal",
        RegexOption.IGNORE_CASE
    )
    private val stopRe = Regex("\\b(stop|end|finish)\\b|hentikan|berhenti|selesai|akhiri", RegexOption.IGNORE_CASE)
    private val answerRe = Regex("answer|accept|terima|angkat|jawab", RegexOption.IGNORE_CASE)
    private val pauseRe = Regex("\\bpause\\b|jeda", RegexOption.IGNORE_CASE)
    private val playRe = Regex("\\b(resume|start|play)\\b|lanjut|mulai", RegexOption.IGNORE_CASE)

    private fun actionColor(label: String): Int = when {
        answerRe.containsMatchIn(label) -> Color.parseColor("#30D158")
        dangerRe.containsMatchIn(label) -> Color.parseColor("#FF453A")
        else -> Color.parseColor("#2C2C2E")
    }

    private fun iconFor(label: String, kind: IslandKind): Int = when {
        kind == IslandKind.CALL -> when {
            answerRe.containsMatchIn(label) -> R.drawable.ic_call
            dangerRe.containsMatchIn(label) -> R.drawable.ic_call_end
            else -> 0
        }
        stopRe.containsMatchIn(label) -> R.drawable.ic_stop
        pauseRe.containsMatchIn(label) -> R.drawable.ic_pause
        playRe.containsMatchIn(label) -> R.drawable.ic_play
        else -> 0
    }

    private fun actionsFrom(n: Notification, kind: IslandKind): List<IslandAction> =
        n.actions?.mapNotNull { a ->
            val label = a.title?.toString().orEmpty()
            if (label.isBlank()) return@mapNotNull null
            IslandAction(label, actionColor(label), iconFor(label, kind)) {
                try { a.actionIntent?.send() } catch (e: Exception) {}
            }
        } ?: emptyList()

    private fun appLabel(pkg: String): String =
        try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) { pkg }

    // ---------------- Aksi: balas, tandai dibaca, buka ----------------

    private fun replyHandler(n: Notification): ((String) -> Unit)? {
        val a = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() } ?: return null
        val inputs = a.remoteInputs
        return { msg ->
            try {
                val intent = Intent()
                val b = Bundle()
                for (ri in inputs) b.putCharSequence(ri.resultKey, msg)
                RemoteInput.addResultsToIntent(inputs, intent, b)
                a.actionIntent.send(this@IslandNotificationListener, 0, intent)
            } catch (e: Exception) {
                Toast.makeText(this@IslandNotificationListener, "Gagal membalas", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun markReadHandler(sbn: StatusBarNotification): () -> Unit {
        val regex = Regex("\\bread\\b|dibaca", RegexOption.IGNORE_CASE)
        val a = sbn.notification.actions?.firstOrNull {
            (Build.VERSION.SDK_INT >= 28 &&
                it.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ) ||
                regex.containsMatchIn(it.title ?: "")
        }
        return {
            try {
                if (a != null) a.actionIntent.send() else cancelNotification(sbn.key)
            } catch (e: Exception) {
                cancelNotification(sbn.key)
            }
        }
    }

    private fun openAction(sbn: StatusBarNotification): () -> Unit = {
        try {
            sbn.notification.contentIntent?.send() ?: launchApp(sbn.packageName)
        } catch (e: Exception) {
            launchApp(sbn.packageName)
        }
    }

    private fun launchApp(pkg: String) {
        packageManager.getLaunchIntentForPackage(pkg)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(it)
        }
    }

    private fun appIcon(pkg: String): Drawable? =
        try { packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }

    // ---------------- Musik ----------------

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastMusic: MusicState? = null
    private var trackKey: String? = null
    private var lyrics: Lyrics? = null
    private var loopOn = false
    private var lastLoopAt = 0L

    private fun onMusic(s: MusicState?, changed: Boolean) {
        lastMusic = s
        val isl = island ?: return
        if (s == null) {
            trackKey = null
            lyrics = null
            loopOn = false
            isl.setMusic(null)
            return
        }
        val key = "${s.pkg}|${s.title}|${s.artist}"
        if (key != trackKey) {
            // Lagu baru: cari lirik, dan matikan ulang lagu dari lagu sebelumnya
            trackKey = key
            loopOn = false
            lyrics = Lyrics().also { LyricsFetcher.fetch(s.title, s.artist, s.duration, it) }
        }
        val item = musicItem(s)
        isl.setMusic(item)
    }

    /** Posisi putar sekarang (ms), diperkirakan dari status terakhir pemutar. */
    private fun currentPosition(c: MediaController): Long {
        val st = c.playbackState ?: return 0L
        var pos = st.position
        if (pos < 0L) pos = 0L
        if (st.state == PlaybackState.STATE_PLAYING) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        return pos
    }

    private fun seekBy(c: MediaController, deltaMs: Long) {
        var target = max(0L, currentPosition(c) + deltaMs)
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (dur > 0L) target = min(target, dur)
        c.transportControls.seekTo(target)
    }

    // Ulang lagu: pemutar umumnya tidak bisa diatur ulang dari luar, jadi saat lagu hampir habis
    // posisi dikembalikan ke awal.
    private val loopRunner = object : Runnable {
        override fun run() {
            val s = lastMusic
            if (loopOn && s != null) {
                val c = s.controller
                val st = c.playbackState
                val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                if (st != null && st.state == PlaybackState.STATE_PLAYING && dur > 3000L) {
                    val now = SystemClock.elapsedRealtime()
                    if (currentPosition(c) >= dur - 1200L && now - lastLoopAt > 4000L) {
                        lastLoopAt = now
                        c.transportControls.seekTo(0L)
                    }
                }
            }
            if (loopOn) mainHandler.postDelayed(this, 300L)
        }
    }

    private fun toggleLoop() {
        loopOn = !loopOn
        mainHandler.removeCallbacks(loopRunner)
        if (loopOn) mainHandler.post(loopRunner)
        lastMusic?.let { onMusic(it, false) }
    }

    private fun musicItem(s: MusicState): IslandItem {
        val c = s.controller
        val icon: Drawable? = s.cover?.let { BitmapDrawable(resources, it) } ?: appIcon(s.pkg)
        val gray = Color.parseColor("#2C2C2E")
        val accent = Color.parseColor("#0A84FF")
        val orange = Color.parseColor("#FF9F0A")
        val canSeek = ((c.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L
        val seeker: (Long) -> Unit = { ms -> c.transportControls.seekTo(ms) }
        return IslandItem(
            key = IslandView.MUSIC_KEY, kind = IslandKind.MUSIC, icon = icon,
            title = s.title, text = s.artist,
            onOpen = { launchApp(s.pkg) },
            playing = s.playing,
            actions = listOf(
                IslandAction("Ulang lagu", if (loopOn) orange else gray, R.drawable.ic_repeat_one) { toggleLoop() },
                IslandAction("Sebelumnya", gray, R.drawable.ic_prev) { c.transportControls.skipToPrevious() },
                IslandAction("Mundur 10 detik", gray, R.drawable.ic_replay, "10") { seekBy(c, -10_000L) },
                IslandAction(
                    if (s.playing) "Jeda" else "Putar", accent,
                    if (s.playing) R.drawable.ic_pause else R.drawable.ic_play
                ) {
                    if (s.playing) c.transportControls.pause() else c.transportControls.play()
                },
                IslandAction("Maju 10 detik", gray, R.drawable.ic_forward, "10") { seekBy(c, 10_000L) },
                IslandAction("Berikutnya", gray, R.drawable.ic_next) { c.transportControls.skipToNext() }
            ),
            position = { currentPosition(c) },
            duration = s.duration,
            seekTo = seeker.takeIf { canSeek },
            lyrics = lyrics
        )
    }

    // ---------------- Demo (tombol tes di app) ----------------

    private fun demoItem() = IslandItem(
        key = "demo", kind = IslandKind.NOTIF, icon = appIcon(packageName),
        title = "Yann", text = "Halo! Ini tes pill Dynamic Island",
        onOpen = { toast("Buka aplikasi (tap 2x)") },
        onReply = { toast("Terkirim: $it") },
        onMarkRead = { toast("Ditandai dibaca") }
    )

    fun showDemo() {
        ensureIsland()
        island?.present(demoItem())
    }

    /** Buka popup contoh (dipakai slider ukuran di app). */
    fun previewPopup() {
        ensureIsland()
        island?.previewFull(demoItem())
    }

    fun showDemoCall() {
        ensureIsland()
        island?.present(
            IslandItem(
                key = "demo_call", kind = IslandKind.CALL, icon = appIcon(packageName),
                title = "Yann", text = "Panggilan masuk",
                onOpen = { toast("Buka aplikasi telepon") },
                actions = listOf(
                    IslandAction("Tolak", Color.parseColor("#FF453A"), R.drawable.ic_call_end) { toast("Ditolak") },
                    IslandAction("Terima", Color.parseColor("#30D158"), R.drawable.ic_call) { toast("Diterima") }
                )
            )
        )
    }

    /** Timer contoh 5 menit (hitung mundur). */
    fun showDemoTimer() {
        ensureIsland()
        island?.setIdle(
            IslandItem(
                key = "demo_timer", kind = IslandKind.TIMER, icon = appIcon(packageName),
                title = "Timer", text = "",
                onOpen = { toast("Buka aplikasi jam") },
                actions = listOf(
                    IslandAction("Stop", Color.parseColor("#FF453A"), R.drawable.ic_stop) {
                        island?.remove("demo_timer")
                    }
                ),
                clockWhen = System.currentTimeMillis() + 5 * 60_000L, countDown = true
            )
        )
    }

    /** Rekaman contoh (hitung maju). */
    fun showDemoRecord() {
        ensureIsland()
        island?.setIdle(
            IslandItem(
                key = "demo_record", kind = IslandKind.RECORD, icon = appIcon(packageName),
                title = "Merekam suara", text = "",
                onOpen = { toast("Buka aplikasi perekam") },
                actions = listOf(
                    IslandAction("Stop", Color.parseColor("#FF453A"), R.drawable.ic_stop) {
                        island?.remove("demo_record")
                    }
                ),
                clockWhen = System.currentTimeMillis()
            )
        )
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
