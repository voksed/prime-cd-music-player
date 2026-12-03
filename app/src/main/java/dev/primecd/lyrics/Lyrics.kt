package dev.primecd.lyrics

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class LyricLine(val timeMs: Long, val text: String)

sealed class LyricsState {
    data object Loading : LyricsState()
    data class Synced(val lines: List<LyricLine>, val source: String) : LyricsState()
    data class Plain(val lines: List<String>, val source: String) : LyricsState()
    data object Instrumental : LyricsState()
    data object Unavailable : LyricsState()
}

data class LyricsRequest(
    val key: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long?,
    /** Absolute path of a local file, used to look for a sidecar `.lrc`. */
    val path: String?,
)

/** Lyrics: sidecar .lrc → disk cache → lrclib.net (exact, then search). */
class LyricsRepository(baseClient: OkHttpClient, private val cacheDir: File) {
    private val client = baseClient.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()

    fun load(req: LyricsRequest): LyricsState {
        req.path?.let { sidecar(it) }?.let { return it }
        val cache = File(cacheDir, "lyrics/" + req.key.hashCode().toUInt().toString(16) + ".json")
        readCache(cache)?.let { return it }
        val state = runCatching { fetchLrclib(req) }.getOrNull() ?: return LyricsState.Unavailable
        writeCache(cache, state)
        return state
    }

    private fun sidecar(path: String): LyricsState? = runCatching {
        val audio = File(path)
        val lrc = File(audio.parentFile, audio.nameWithoutExtension + ".lrc")
        if (!lrc.canRead()) return null
        val raw = lrc.readText()
        val lines = parseLrc(raw)
        if (lines.isNotEmpty()) LyricsState.Synced(lines, "lrc") else splitPlain(raw).takeIf { it.isNotEmpty() }?.let { LyricsState.Plain(it, "lrc") }
    }.getOrNull()

    private fun fetchLrclib(req: LyricsRequest): LyricsState? {
        if (req.title.isBlank()) return null
        val artistKnown = req.artist.isNotBlank() && req.artist != UNKNOWN_ARTIST
        val exact = Uri.parse("https://lrclib.net/api/get").buildUpon()
            .appendQueryParameter("track_name", req.title.trim())
            .apply {
                if (artistKnown) appendQueryParameter("artist_name", req.artist.trim())
                if (req.album.isNotBlank()) appendQueryParameter("album_name", req.album.trim())
                req.durationMs?.let { appendQueryParameter("duration", (it / 1000).toString()) }
            }.build().toString()
        get(exact)?.let { runCatching { convert(JSONObject(it)) }.getOrNull() }?.let { return it }

        val q = if (artistKnown) "${req.artist.trim()} ${req.title.trim()}" else req.title.trim()
        val body = get(Uri.parse("https://lrclib.net/api/search").buildUpon().appendQueryParameter("q", q).build().toString()) ?: return null
        val items = JSONArray(body)
        val target = req.durationMs?.div(1000.0)
        var best: JSONObject? = null
        var bestScore = -1
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val d = it.optDouble("duration", Double.NaN)
            if (target != null && !d.isNaN() && abs(target - d) > 5.0) continue
            val score = (if (it.optString("syncedLyrics").isNotBlank() && !it.isNull("syncedLyrics")) 2 else 0) +
                (if (it.optString("plainLyrics").isNotBlank() && !it.isNull("plainLyrics")) 1 else 0)
            if (score > bestScore) { best = it; bestScore = score }
        }
        return best?.let(::convert) ?: LyricsState.Unavailable
    }

    private fun get(url: String): String? = runCatching {
        client.newCall(Request.Builder().url(url).header("User-Agent", dev.primecd.App.USER_AGENT).build()).execute().use {
            if (it.isSuccessful) it.body?.string() else null
        }
    }.getOrNull()

    private fun convert(item: JSONObject): LyricsState? {
        if (item.optBoolean("instrumental")) return LyricsState.Instrumental
        if (!item.isNull("syncedLyrics")) parseLrc(item.optString("syncedLyrics")).takeIf { it.isNotEmpty() }?.let { return LyricsState.Synced(it, "lrclib") }
        if (!item.isNull("plainLyrics")) splitPlain(item.optString("plainLyrics")).takeIf { it.isNotEmpty() }?.let { return LyricsState.Plain(it, "lrclib") }
        return null
    }

    private fun readCache(file: File): LyricsState? = runCatching {
        if (!file.exists()) return null
        val o = JSONObject(file.readText())
        val source = o.optString("source")
        when (o.getString("kind")) {
            "synced" -> o.getJSONArray("lines").let { a ->
                LyricsState.Synced((0 until a.length()).map { val l = a.getJSONObject(it); LyricLine(l.getLong("t"), l.getString("s")) }, source)
            }
            "plain" -> o.getJSONArray("lines").let { a -> LyricsState.Plain((0 until a.length()).map { a.getString(it) }, source) }
            "instrumental" -> LyricsState.Instrumental
            else -> LyricsState.Unavailable
        }
    }.getOrNull()

    private fun writeCache(file: File, state: LyricsState) {
        val o = JSONObject()
        when (state) {
            is LyricsState.Synced -> o.put("kind", "synced").put("source", state.source)
                .put("lines", JSONArray(state.lines.map { JSONObject().put("t", it.timeMs).put("s", it.text) }))
            is LyricsState.Plain -> o.put("kind", "plain").put("source", state.source).put("lines", JSONArray(state.lines))
            LyricsState.Instrumental -> o.put("kind", "instrumental")
            else -> return // a miss may be a network hiccup: try again next time
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(file)
        }
    }

    companion object {
        const val UNKNOWN_ARTIST = "Неизвестный артист"
    }
}

/** Standard and extended LRC: UTF-8 BOM, `[offset:±ms]`, several timestamps per line, unsorted tags. */
fun parseLrc(raw: String): List<LyricLine> {
    val content = raw.removePrefix("﻿")
    var offset = 0L
    val out = mutableListOf<LyricLine>()
    for (line in content.lines()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        if (trimmed.startsWith("[offset:") && trimmed.endsWith("]")) {
            trimmed.substring(8, trimmed.length - 1).trim().toLongOrNull()?.let { offset = it }
            continue
        }
        val stamps = mutableListOf<Long>()
        var cursor = trimmed
        while (cursor.startsWith("[")) {
            val close = cursor.indexOf(']')
            if (close < 0) break
            val ms = parseTimestamp(cursor.substring(1, close)) ?: break
            stamps += ms
            cursor = cursor.substring(close + 1)
        }
        if (stamps.isEmpty()) continue
        val text = cursor.trim()
        for (ts in stamps) out += LyricLine((ts - offset).coerceAtLeast(0), text)
    }
    return out.sortedBy { it.timeMs }
}

private fun parseTimestamp(tag: String): Long? {
    val colon = tag.indexOf(':').takeIf { it >= 0 } ?: return null
    val mins = tag.substring(0, colon).trim().toLongOrNull() ?: return null
    val secPart = tag.substring(colon + 1)
    val sep = secPart.indexOf('.').takeIf { it >= 0 } ?: secPart.indexOf(':').takeIf { it >= 0 }
    val secStr = if (sep != null) secPart.substring(0, sep) else secPart
    val secs = secStr.trim().toLongOrNull() ?: return null
    val millis = if (sep != null) {
        val digits = secPart.substring(sep + 1).take(3)
        val v = digits.toLongOrNull() ?: return null
        when (digits.length) { 1 -> v * 100; 2 -> v * 10; 3 -> v; else -> 0 }
    } else 0
    return mins * 60_000 + secs * 1000 + millis
}

private fun splitPlain(raw: String): List<String> = raw.removePrefix("﻿").lines().map { it.trim() }

/** Index of the line being sung at [posMs], like `LyricsState::active_synced_index`. */
fun activeIndex(lines: List<LyricLine>, posMs: Long): Int? {
    if (lines.isEmpty() || posMs < lines[0].timeMs) return null
    var lo = 0
    var hi = lines.size - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) / 2
        if (lines[mid].timeMs <= posMs) lo = mid else hi = mid - 1
    }
    return lo
}
