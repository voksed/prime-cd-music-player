package dev.primecd.lyrics

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

/** Languages offered for lyrics translation: code → name. */
val TRANSLATE_LANGUAGES = linkedMapOf(
    "ru" to "Русский", "en" to "English", "uk" to "Українська", "kk" to "Қазақша", "de" to "Deutsch",
    "es" to "Español", "fr" to "Français", "tr" to "Türkçe", "ja" to "日本語", "ko" to "한국어",
)

/**
 * Line-by-line translation through Google Translate's public endpoint. Lines go in batches
 * joined by newlines, so the result keeps one translation per line.
 */
class Translator(private val http: OkHttpClient) {
    private val cache = object : LinkedHashMap<String, List<String>?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>?>?) = size > 40
    }

    /** null if the lines are already in [lang], or the service is unreachable. */
    fun translate(key: String, lines: List<String>, lang: String): List<String>? {
        val cacheKey = "$lang\u0000$key"
        synchronized(cache) { if (cache.containsKey(cacheKey)) return cache[cacheKey] }
        val result = runCatching { translateAll(lines, lang) }.getOrNull()
        // The song is already in this language: nothing to show under the lines.
        val useful = result?.takeIf { t ->
            val same = lines.indices.count { normalize(lines[it]) == normalize(t.getOrElse(it) { "" }) }
            same < lines.count { it.isNotBlank() } * 0.6
        }
        if (result != null) synchronized(cache) { cache[cacheKey] = useful }
        return useful
    }

    private fun translateAll(lines: List<String>, lang: String): List<String> {
        val out = ArrayList<String>(lines.size)
        var batch = mutableListOf<String>()
        var size = 0
        fun flush() {
            if (batch.isEmpty()) return
            out += translateBatch(batch, lang)
            batch = mutableListOf()
            size = 0
        }
        for (line in lines) {
            if (size + line.length > 3500) flush()
            batch += line
            size += line.length + 1
        }
        flush()
        return out
    }

    private fun translateBatch(lines: List<String>, lang: String): List<String> {
        // Blank lines would merge with their neighbours: keep a marker in their place.
        val text = lines.joinToString("\n") { it.ifBlank { "♪" } }
        val body = FormBody.Builder().add("q", text).build()
        val request = Request.Builder()
            .url("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$lang&dt=t")
            .post(body)
            .build()
        val json = http.newCall(request).execute().use {
            if (!it.isSuccessful) throw IllegalStateException("HTTP ${it.code}")
            it.body?.string().orEmpty()
        }
        val segments = JSONArray(json).getJSONArray(0)
        val joined = buildString {
            for (i in 0 until segments.length()) segments.optJSONArray(i)?.optString(0)?.let { if (it != "null") append(it) }
        }
        val parts = joined.split('\n').map { it.trim() }
        // Translation that lost or gained a line can't be lined up: fall back to nothing for this batch.
        if (parts.size != lines.size) throw IllegalStateException("строки не совпали")
        return parts.mapIndexed { i, t -> if (lines[i].isBlank()) "" else t }
    }

    private fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
