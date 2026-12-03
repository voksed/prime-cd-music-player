package dev.primecd.library

import android.content.SharedPreferences
import dev.primecd.ytm.YtTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File
import java.util.Calendar

/** Every play, one line each, for "Итоги": when, what, how long, by whom. */
class PlayLog(private val file: File) {
    data class Play(val at: Long, val videoId: String, val durationMs: Long, val artist: String, val title: String)

    @Synchronized
    fun add(track: YtTrack) {
        val line = listOf(System.currentTimeMillis(), track.videoId, track.durationMs ?: 0, clean(track.artist), clean(track.title))
            .joinToString("\t")
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(line + "\n")
            // Keep it bounded: past ~20k plays drop the oldest half.
            if (file.length() > MAX_BYTES) {
                val lines = file.readLines()
                writeAtomically(file, lines.drop(lines.size / 2).joinToString("\n", postfix = "\n"))
            }
        }
    }

    @Synchronized
    fun all(): List<Play> = runCatching {
        file.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 5) return@mapNotNull null
            Play(p[0].toLongOrNull() ?: return@mapNotNull null, p[1], p[2].toLongOrNull() ?: 0, p[3], p[4])
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear() { file.delete() }

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ')

    companion object {
        private const val MAX_BYTES = 2L * 1024 * 1024

        fun dayStart(at: Long): Long = Calendar.getInstance().apply {
            timeInMillis = at
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        /** Start of the month [monthsAgo] months back, local time. */
        fun monthStart(monthsAgo: Int = 0): Long = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.MONTH, -monthsAgo)
        }.timeInMillis
    }
}

/** "Не рекомендовать": tracks and artists kept out of recommendations and "Моя волна". */
class Dislikes(private val prefs: SharedPreferences) {
    private val _tracks = MutableStateFlow(load("tracks"))
    private val _artists = MutableStateFlow(load("artists"))
    val tracks: StateFlow<Set<String>> = _tracks
    val artists: StateFlow<Set<String>> = _artists

    fun blocks(track: YtTrack): Boolean =
        track.videoId in _tracks.value || key(track.artist) in _artists.value

    fun track(videoId: String) { _tracks.value = _tracks.value + videoId; save("tracks", _tracks.value) }
    fun artist(name: String) { _artists.value = _artists.value + key(name); save("artists", _artists.value) }
    fun clear() { _tracks.value = emptySet(); _artists.value = emptySet(); save("tracks", emptySet()); save("artists", emptySet()) }

    val count get() = _tracks.value.size + _artists.value.size

    private fun key(artist: String) = artist.removeSuffix(" - Topic").lowercase().trim()
    private fun load(name: String): Set<String> = runCatching {
        val arr = JSONArray(prefs.getString(name, "[]"))
        (0 until arr.length()).map { arr.getString(it) }.toSet()
    }.getOrDefault(emptySet())
    private fun save(name: String, set: Set<String>) = prefs.edit().putString(name, JSONArray(set.toList()).toString()).apply()
}

/** What was searched, newest first. */
class SearchHistory(private val prefs: SharedPreferences) {
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<String>> = _items

    fun add(query: String) {
        val q = query.trim()
        if (q.isEmpty() || q.startsWith("http")) return
        _items.value = (listOf(q) + _items.value.filterNot { it.equals(q, ignoreCase = true) }).take(30)
        prefs.edit().putString("items", JSONArray(_items.value).toString()).apply()
    }

    fun remove(query: String) {
        _items.value = _items.value - query
        prefs.edit().putString("items", JSONArray(_items.value).toString()).apply()
    }

    fun clear() { _items.value = emptyList(); prefs.edit().remove("items").apply() }

    private fun load(): List<String> = runCatching {
        val arr = JSONArray(prefs.getString("items", "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())
}
