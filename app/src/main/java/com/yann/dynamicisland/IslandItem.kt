package com.yann.dynamicisland

import android.graphics.drawable.Drawable

enum class IslandKind { NOTIF, MUSIC, CALL }

class IslandAction(val label: String, val color: Int, val onClick: () -> Unit)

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
    val playing: Boolean = false
)
