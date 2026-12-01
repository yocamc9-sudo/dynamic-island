package com.yann.dynamicisland

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState

class MusicState(
    val controller: MediaController,
    val pkg: String,
    val title: String,
    val artist: String,
    val cover: Bitmap?,
    val playing: Boolean,
    val duration: Long
)

/** Memantau pemutar musik aktif (butuh akses notifikasi). */
class MusicWatcher(
    ctx: Context,
    private val cn: ComponentName,
    private val onUpdate: (MusicState?, Boolean) -> Unit
) {
    private val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private var controller: MediaController? = null
    private var lastKey: String? = null
    private var silent = false

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }

    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() =
            pick(try { msm.getActiveSessions(cn) } catch (e: Exception) { null })
    }

    fun start() {
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, cn)
            silent = true
            pick(msm.getActiveSessions(cn))
            silent = false
        } catch (e: SecurityException) {
            silent = false
        }
    }

    fun stop() {
        try { msm.removeOnActiveSessionsChangedListener(sessionsListener) } catch (e: Exception) {}
        controller?.unregisterCallback(cb)
        controller = null
    }

    private fun pick(list: List<MediaController>?) {
        val c = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()
        if (c?.sessionToken == controller?.sessionToken) {
            if (c != null) publish()
            return
        }
        controller?.unregisterCallback(cb)
        controller = c
        c?.registerCallback(cb)
        publish()
    }

    private fun publish() {
        val c = controller
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (c == null || md == null || title.isNullOrBlank()) {
            lastKey = null
            onUpdate(null, false)
            return
        }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val cover = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        val duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
        val key = "${c.packageName}|$title|$artist"
        val changed = !silent && key != lastKey
        lastKey = key
        onUpdate(MusicState(c, c.packageName, title, artist, cover, playing, duration), changed)
    }
}
