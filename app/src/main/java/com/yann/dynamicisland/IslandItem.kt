package com.yann.dynamicisland

import android.graphics.drawable.Drawable

enum class IslandKind { NOTIF, MUSIC, CALL, TIMER, RECORD }

/**
 * Tombol di popup. Kalau [icon] diisi (resource drawable vector) tombol tampil sebagai ikon,
 * kalau tidak tampil sebagai teks. [badge] = teks kecil di tengah ikon (mis. "10" untuk mundur/maju 10 detik).
 */
class IslandAction(
    val label: String,
    val color: Int,
    val icon: Int = 0,
    val badge: String? = null,
    val onClick: () -> Unit
)

class IslandItem(
    val key: String,
    val kind: IslandKind,
    val icon: Drawable?,
    val title: String,
    val text: String,
    val onOpen: () -> Unit,
    val onReply: ((String) -> Unit)? = null,
    val onMarkRead: (() -> Unit)? = null,
    val actions: List<IslandAction> = emptyList(),
    val playing: Boolean = false,
    /** Waktu acuan stopwatch/timer (ms epoch, sama seperti Notification.when). 0 = tanpa hitungan waktu. */
    val clockWhen: Long = 0L,
    /** true = hitung mundur (timer), false = hitung maju (rekam / durasi telepon). */
    val countDown: Boolean = false
)
