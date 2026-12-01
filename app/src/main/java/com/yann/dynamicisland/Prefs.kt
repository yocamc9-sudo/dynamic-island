package com.yann.dynamicisland

import android.content.Context

object Prefs {
    const val TOP = "top"    // jarak dari atas (dp)
    const val W = "w"        // lebar pill kecil (dp)
    const val H = "h"        // tinggi pill kecil (dp)
    const val EW = "ew"      // lebar popup (dp)
    const val PH = "ph"      // tinggi popup minimal (dp)
    const val RAD = "rad"    // kebulatan sudut popup (dp)
    const val SHOW = "show"  // lama tampil banner (detik)

    private val defaults = mapOf(
        TOP to 8, W to 120, H to 34, EW to 340, PH to 100, RAD to 28, SHOW to 4
    )

    private fun sp(c: Context) = c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun get(c: Context, key: String): Int = sp(c).getInt(key, defaults.getValue(key))
    fun set(c: Context, key: String, value: Int) = sp(c).edit().putInt(key, value).apply()
    fun reset(c: Context) = sp(c).edit().clear().apply()
}
