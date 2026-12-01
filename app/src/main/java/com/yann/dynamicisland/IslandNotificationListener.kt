package com.yann.dynamicisland

import android.app.Notification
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
    private var music: MusicWatcher? = null

    // ---------------- Siklus hidup ----------------

    fun ensureIsland() {
        if (island == null && Settings.canDrawOverlays(this)) {
            island = IslandView(this).also { it.show() }
        }
    }

    fun applySettings() {
        ensureIsland()
        island?.applySettings()
    }

    override fun onListenerConnected() {
        instance = this
        ensureIsland()
        music = MusicWatcher(this, ComponentName(this, IslandNotificationListener::class.java)) { s, changed ->
            onMusic(s, changed)
        }.also { it.start() }
    }

    override fun onListenerDisconnected() {
        music?.stop()
        music = null
        island?.hide()
        island = null
        instance = null
    }

    override fun onDestroy() {
        music?.stop()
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
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val icon = appIcon(sbn.packageName)

        ensureIsland()
        val isl = island ?: return

        // Telepon masuk
        if (n.category == Notification.CATEGORY_CALL) {
            if (isIncomingCall(n)) {
                val actions = n.actions?.map { a ->
                    IslandAction(a.title?.toString() ?: "", callColor(a.title)) {
                        try { a.actionIntent?.send() } catch (e: Exception) {}
                    }
                } ?: emptyList()
                isl.present(
                    IslandItem(
                        key = sbn.key, kind = IslandKind.CALL, icon = icon,
                        title = title ?: "Panggilan masuk",
                        text = if (text.isBlank()) "Panggilan masuk" else text,
                        onOpen = openAction(sbn), actions = actions
                    )
                )
            }
            return
        }

        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (title == null) return

        isl.present(
            IslandItem(
                key = sbn.key, kind = IslandKind.NOTIF, icon = icon,
                title = title, text = text,
                onOpen = openAction(sbn),
                onReply = replyHandler(n),
                onMarkRead = markReadHandler(sbn)
            )
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        island?.remove(sbn.key)
    }

    private fun isIncomingCall(n: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= 31 && n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0) == 1) return true
        return (n.actions?.size ?: 0) >= 2
    }

    private fun callColor(title: CharSequence?): Int {
        val answer = Regex("answer|accept|terima|angkat|jawab", RegexOption.IGNORE_CASE)
        return if (answer.containsMatchIn(title ?: "")) Color.parseColor("#30D158")
        else Color.parseColor("#FF453A")
    }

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

    private fun onMusic(s: MusicState?, changed: Boolean) {
        val isl = island ?: return
        if (s == null) {
            isl.setMusic(null)
            return
        }
        val item = musicItem(s)
        isl.setMusic(item)
        if (changed && s.playing) isl.present(item)
    }

    private fun seekBy(c: MediaController, deltaMs: Long) {
        val st = c.playbackState ?: return
        var pos = st.position
        if (st.state == PlaybackState.STATE_PLAYING) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        var target = max(0L, pos + deltaMs)
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (dur > 0L) target = min(target, dur)
        c.transportControls.seekTo(target)
    }

    private fun musicItem(s: MusicState): IslandItem {
        val c = s.controller
        val icon: Drawable? = s.cover?.let { BitmapDrawable(resources, it) } ?: appIcon(s.pkg)
        val gray = Color.parseColor("#2C2C2E")
        val accent = Color.parseColor("#0A84FF")
        return IslandItem(
            key = IslandView.MUSIC_KEY, kind = IslandKind.MUSIC, icon = icon,
            title = s.title, text = s.artist,
            onOpen = { launchApp(s.pkg) },
            playing = s.playing,
            actions = listOf(
                IslandAction("⏮", gray) { c.transportControls.skipToPrevious() },
                IslandAction("−10s", gray) { seekBy(c, -10_000L) },
                IslandAction(if (s.playing) "⏸" else "▶", accent) {
                    if (s.playing) c.transportControls.pause() else c.transportControls.play()
                },
                IslandAction("+10s", gray) { seekBy(c, 10_000L) },
                IslandAction("⏭", gray) { c.transportControls.skipToNext() }
            )
        )
    }

    // ---------------- Demo (tombol tes di app) ----------------

    private fun demoItem() = IslandItem(
        key = "demo", kind = IslandKind.NOTIF, icon = appIcon(packageName),
        title = "Yann", text = "Halo! Ini tes pill Dynamic Island 🏝️",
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
                    IslandAction("Tolak", Color.parseColor("#FF453A")) { toast("Ditolak") },
                    IslandAction("Terima", Color.parseColor("#30D158")) { toast("Diterima") }
                )
            )
        )
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
