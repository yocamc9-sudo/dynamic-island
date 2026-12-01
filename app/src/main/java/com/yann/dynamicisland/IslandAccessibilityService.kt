package com.yann.dynamicisland

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Layanan kosong, hanya dipakai agar pill bisa digambar di jendela TYPE_ACCESSIBILITY_OVERLAY.
 * Jendela overlay biasa berada di bawah status bar sehingga ketukan di area status bar
 * diambil sistem; jendela aksesibilitas berada di atasnya sehingga pill bisa diketuk.
 * Tidak membaca isi layar dan tidak memakai event apa pun.
 */
class IslandAccessibilityService : AccessibilityService() {

    companion object {
        var instance: IslandAccessibilityService? = null
    }

    override fun onServiceConnected() {
        instance = this
        IslandNotificationListener.instance?.rebuildIsland()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        IslandNotificationListener.instance?.rebuildIsland()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}
