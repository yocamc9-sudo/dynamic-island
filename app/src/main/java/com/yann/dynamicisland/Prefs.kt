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

    // Status bar ala iPhone (1 = ya, 0 = tidak). X/Y dalam dp.
    const val SB_ON = "sb_on"
    const val SB_LAND = "sb_land"     // tampil di lanskap
    const val SB_PCT = "sb_pct"       // persen baterai
    const val SB_AUTO = "sb_auto"     // warna otomatis putih/hitam
    const val SB_SCALE = "sb_scale"   // ukuran jam (%)
    const val SB_SSCALE = "sb_sscale" // ukuran sinyal (%)
    const val SB_BSCALE = "sb_bscale" // ukuran baterai (%)
    const val SB_PCTSIZE = "sb_pctsize" // ukuran angka persen baterai (%)
    const val SB_CX = "sb_cx"; const val SB_CY = "sb_cy"   // jam: dari kiri, dari atas
    const val SB_SX = "sb_sx"; const val SB_SY = "sb_sy"   // sinyal: dari kanan, dari atas
    const val SB_BX = "sb_bx"; const val SB_BY = "sb_by"   // baterai: dari kanan, dari atas

    private val defaults = mapOf(
        TOP to 8, W to 120, H to 34, EW to 340, PH to 100, RAD to 28, SHOW to 4,
        SB_ON to 1, SB_LAND to 0, SB_PCT to 1, SB_AUTO to 1, SB_SCALE to 100, SB_SSCALE to 100, SB_BSCALE to 100, SB_PCTSIZE to 100,
        SB_CX to 26, SB_CY to 13, SB_SX to 58, SB_SY to 13, SB_BX to 16, SB_BY to 13
    )

    private fun sp(c: Context) = c.getSharedPreferences("island", Context.MODE_PRIVATE)

    fun get(c: Context, key: String): Int = sp(c).getInt(key, defaults.getValue(key))
    fun set(c: Context, key: String, value: Int) = sp(c).edit().putInt(key, value).apply()
    fun reset(c: Context) = sp(c).edit().clear().apply()
}
