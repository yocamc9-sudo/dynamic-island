package com.yann.dynamicisland

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.annotation.TargetApi
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.Display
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

    // Dipakai hanya sebagai pemicu untuk membaca ulang warna latar di belakang status bar
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        IslandNotificationListener.instance?.statusBarSample()
    }

    /**
     * Ambil tangkapan layar sesaat (Android 11+) dan hitung terang rata-rata (median) tiap area.
     * Hasilnya hanya angka 0..1, gambar langsung dibuang.
     */
    @TargetApi(30)
    fun sampleLuma(rects: List<Rect>, cb: (List<Float>?) -> Unit) {
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    var out: List<Float>? = null
                    try {
                        val hb = result.hardwareBuffer
                        val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                        val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        hb.close()
                        if (bmp != null) {
                            out = rects.map { medianLuma(bmp, it) }
                            bmp.recycle()
                        }
                    } catch (e: Exception) {
                        out = null
                    }
                    cb(out)
                }

                override fun onFailure(errorCode: Int) { cb(null) }
            })
        } catch (e: Exception) {
            cb(null)
        }
    }

    private fun medianLuma(b: Bitmap, r: Rect): Float {
        val l = r.left.coerceIn(0, b.width - 1)
        val t = r.top.coerceIn(0, b.height - 1)
        val rr = r.right.coerceIn(l + 1, b.width)
        val bb = r.bottom.coerceIn(t + 1, b.height)
        val vals = ArrayList<Float>()
        for (iy in 0 until 4) {
            for (ix in 0 until 10) {
                val x = (l + (rr - l) * ix / 10).coerceIn(0, b.width - 1)
                val y = (t + (bb - t) * iy / 4).coerceIn(0, b.height - 1)
                val c = b.getPixel(x, y)
                vals.add((0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f)
            }
        }
        vals.sort()
        return vals[vals.size / 2]
    }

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
