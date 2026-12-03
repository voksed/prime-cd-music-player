package dev.primecd.library

import dev.primecd.ytm.YtTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal fun YtTrack.toJson(): JSONObject = JSONObject()
    .put("id", videoId).put("title", title).put("artist", artist)
    .apply { durationMs?.let { put("ms", it) }; thumbnail?.let { put("thumb", it) } }

internal fun ytTrack(o: JSONObject): YtTrack? {
    val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return null
    return YtTrack(id, o.optString("title"), o.optString("artist"),
        o.optLong("ms", -1).takeIf { it > 0 }, o.optString("thumb").takeIf { it.isNotEmpty() })
}

/** Writes through a temp file so a crash mid-write never leaves half a library. */
internal fun writeAtomically(file: File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.path + ".tmp")
    tmp.writeText(text)
    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
}

/** What has been played from YouTube, newest first: the seeds of the recommendations. */
class History(private val file: File) {
    data class Entry(val track: YtTrack, val plays: Int, val lastPlayed: Long)

    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<Entry>> = _entries

    private fun load(): List<Entry> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ytTrack(o)?.let { Entry(it, o.optInt("plays", 1), o.optLong("last")) }
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun record(track: YtTrack) {
        val old = _entries.value
        val prev = old.firstOrNull { it.track.videoId == track.videoId }
        // Keep the richer metadata: a later play may come with a worse title or no length.
        val merged = if (prev == null) track else track.copy(durationMs = track.durationMs ?: prev.track.durationMs)
        val next = listOf(Entry(merged, (prev?.plays ?: 0) + 1, System.currentTimeMillis())) +
            old.filter { it.track.videoId != track.videoId }
        _entries.value = next.take(MAX)
        save()
    }

    @Synchronized
    fun clear() { _entries.value = emptyList(); save() }

    private fun save() {
        val arr = JSONArray()
        _entries.value.forEach { arr.put(it.track.toJson().put("plays", it.plays).put("last", it.lastPlayed)) }
        runCatching { writeAtomically(file, arr.toString()) }
    }

    companion object { private const val MAX = 300 }
}

/** A playlist kept on the phone: made here or imported from another service. */
data class LocalPlaylist(
    val id: String,
    val name: String,
    val tracks: List<YtTrack>,
    /** Where it came from ("Spotify", "Яндекс Музыка"…), null if made here. */
    val source: String? = null,
    /** Source tracks that had no match on YouTube, as "Artist — Title". */
    val missing: List<String> = emptyList(),
    val created: Long = System.currentTimeMillis(),
)

class PlaylistStore(private val file: File) {
    private val _all = MutableStateFlow(load())
    val all: StateFlow<List<LocalPlaylist>> = _all

    fun get(id: String) = _all.value.firstOrNull { it.id == id }

    @Synchronized
    fun create(name: String, tracks: List<YtTrack> = emptyList(), source: String? = null, missing: List<String> = emptyList()): LocalPlaylist {
        val pl = LocalPlaylist(UUID.randomUUID().toString().take(12), uniqueName(name.trim().ifEmpty { "Плейлист" }),
            tracks.distinctBy { it.videoId }, source, missing)
        _all.value = listOf(pl) + _all.value
        save()
        return pl
    }

    /**
     * The phone's copy of a playlist from a service: the one kept before under this name and
     * source gets the new tracks, otherwise a new one is made. Downloading a playlist keeps it
     * this way, so its tracks stay together and play from the phone.
     */
    @Synchronized
    fun keep(name: String, tracks: List<YtTrack>, source: String?): LocalPlaylist {
        val old = _all.value.firstOrNull { it.name == name.trim() && it.source == source } ?: return create(name, tracks, source)
        val known = old.tracks.map { it.videoId }.toSet()
        val updated = old.copy(tracks = old.tracks + tracks.distinctBy { it.videoId }.filter { it.videoId !in known })
        replace(updated)
        return updated
    }

    /** Adds a track unless it is already there; false if it was. */
    @Synchronized
    fun add(id: String, track: YtTrack): Boolean {
        val pl = get(id) ?: return false
        if (pl.tracks.any { it.videoId == track.videoId }) return false
        replace(pl.copy(tracks = pl.tracks + track))
        return true
    }

    @Synchronized
    fun remove(id: String, videoId: String) {
        val pl = get(id) ?: return
        replace(pl.copy(tracks = pl.tracks.filter { it.videoId != videoId }))
    }

    @Synchronized
    fun rename(id: String, name: String) {
        val pl = get(id) ?: return
        replace(pl.copy(name = name.trim().ifEmpty { pl.name }))
    }

    @Synchronized
    fun delete(id: String) {
        _all.value = _all.value.filter { it.id != id }
        save()
    }

    private fun replace(pl: LocalPlaylist) {
        _all.value = _all.value.map { if (it.id == pl.id) pl else it }
        save()
    }

    private fun uniqueName(name: String): String {
        val taken = _all.value.map { it.name }.toSet()
        if (name !in taken) return name
        return generateSequence(2) { it + 1 }.map { "$name ($it)" }.first { it !in taken }
    }

    private fun load(): List<LocalPlaylist> = runCatching {
        val arr = JSONArray(file.readText())
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val tracks = o.optJSONArray("tracks") ?: JSONArray()
            val missing = o.optJSONArray("missing") ?: JSONArray()
            LocalPlaylist(
                id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null,
                name = o.optString("name"),
                tracks = (0 until tracks.length()).mapNotNull { j -> tracks.optJSONObject(j)?.let(::ytTrack) },
                source = o.optString("source").takeIf { it.isNotEmpty() },
                missing = (0 until missing.length()).map { j -> missing.optString(j) },
                created = o.optLong("created"),
            )
        }
    }.getOrDefault(emptyList())

    private fun save() {
        val arr = JSONArray()
        for (pl in _all.value) {
            arr.put(JSONObject().put("id", pl.id).put("name", pl.name).put("created", pl.created)
                .put("tracks", JSONArray().apply { pl.tracks.forEach { put(it.toJson()) } })
                .put("missing", JSONArray(pl.missing))
                .apply { pl.source?.let { put("source", it) } })
        }
        runCatching { writeAtomically(file, arr.toString()) }
    }
}
