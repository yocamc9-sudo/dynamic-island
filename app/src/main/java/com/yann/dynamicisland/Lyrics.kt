package com.yann.dynamicisland

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

class LyricLine(val timeMs: Long, val text: String)

/** Hasil pencarian lirik untuk satu lagu. Diisi di thread lain, dibaca oleh popup. */
class Lyrics {
    @Volatile var status: Int = LOADING
    @Volatile var lines: List<LyricLine> = emptyList()

    companion object {
        const val LOADING = 0
        const val FOUND = 1
        const val NONE = 2
    }
}

/** Mengambil lirik tersinkron (format LRC) dari lrclib.net, gratis tanpa kunci. */
object LyricsFetcher {

    private val noise = Regex(
        "\\(.*?\\)|\\[.*?\\]|\\s-\\s*topic$|\\bofficial\\b.*|\\blyrics?\\b.*|\\bvideo\\b.*",
        RegexOption.IGNORE_CASE
    )
    private val stamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")

    private fun clean(s: String): String =
        s.replace(noise, " ").replace(Regex("\\s+"), " ").trim()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun fetch(title: String, artist: String, durationMs: Long, out: Lyrics) {
        Thread {
            try {
                val t = clean(title)
                val a = clean(artist)
                var arr = get(
                    "https://lrclib.net/api/search?track_name=${enc(t)}" +
                        (if (a.isNotBlank()) "&artist_name=${enc(a)}" else "")
                )
                var best = pick(arr, durationMs)
                if (best == null) {
                    arr = get("https://lrclib.net/api/search?q=${enc("$t $a".trim())}")
                    best = pick(arr, durationMs)
                }
                val lines = if (best != null) parse(best) else emptyList()
                if (lines.isEmpty()) {
                    out.status = Lyrics.NONE
                } else {
                    out.lines = lines
                    out.status = Lyrics.FOUND
                }
            } catch (e: Exception) {
                out.status = Lyrics.NONE
            }
        }.start()
    }

    private fun get(url: String): JSONArray? {
        val con = URL(url).openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 8000
            con.readTimeout = 8000
            con.setRequestProperty("User-Agent", "DynamicIsland/1.0")
            if (con.responseCode != 200) return null
            val body = con.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return JSONArray(body)
        } finally {
            con.disconnect()
        }
    }

    /** Pilih lirik tersinkron dengan durasi paling mendekati lagu yang diputar. */
    private fun pick(arr: JSONArray?, durationMs: Long): String? {
        if (arr == null) return null
        var best: String? = null
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.isNull("syncedLyrics")) continue
            val lrc = o.optString("syncedLyrics", "")
            if (lrc.isBlank()) continue
            val diff = if (durationMs > 0L)
                abs((o.optDouble("duration", 0.0) * 1000.0).toLong() - durationMs) else 0L
            if (diff < bestDiff) {
                bestDiff = diff
                best = lrc
            }
        }
        if (durationMs > 0L && bestDiff > 15_000L) return null
        return best
    }

    private fun parse(lrc: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in lrc.lines()) {
            val ms = stamp.findAll(raw).toList()
            if (ms.isEmpty()) continue
            val text = raw.substring(ms.last().range.last + 1).trim()
            for (m in ms) {
                val minutes = m.groupValues[1].toLong()
                val seconds = m.groupValues[2].toLong()
                val f = m.groupValues[3]
                val frac = when (f.length) {
                    0 -> 0L
                    1 -> f.toLong() * 100L
                    2 -> f.toLong() * 10L
                    else -> f.substring(0, 3).toLong()
                }
                out.add(LyricLine(minutes * 60_000L + seconds * 1000L + frac, text))
            }
        }
        out.sortBy { it.timeMs }
        return out
    }
}
