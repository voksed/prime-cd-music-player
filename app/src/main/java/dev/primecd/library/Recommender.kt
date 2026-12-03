package dev.primecd.library

import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmShelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

/**
 * "Для тебя" on the home page, built from the history: the YouTube mixes around the
 * last tracks of different artists (and the most played one), minus what was heard already.
 * Works for guests and where YouTube Music itself is not offered.
 */
class Recommender(private val tube: InnerTube, private val history: History, private val dislikes: Dislikes) {

    private var cache: Triple<List<String>, Long, List<YtmShelf>>? = null

    fun shelves(): List<YtmShelf> {
        val entries = history.entries.value
        if (entries.isEmpty()) return emptyList()
        val seeds = seeds(entries)
        val ids = seeds.map { it.videoId }
        cache?.let { (k, at, shelves) -> if (k == ids + dislikes.count.toString() && System.currentTimeMillis() - at < TTL_MS) return shelves }

        val mixes = runBlocking(Dispatchers.IO) {
            seeds.map { seed ->
                async {
                    // Mixes come from YouTube: a track of Яндекс or VK seeds them through its YouTube twin.
                    val id = youtubeId(seed) ?: return@async emptyList()
                    runCatching { tube.youtubeMix(id, "RD$id") }.getOrDefault(emptyList())
                        .map { it.track }.filter { it.videoId != id && it.videoId != seed.videoId && !dislikes.blocks(it) }
                }
            }.awaitAll()
        }
        val heard = entries.take(80).map { it.track.videoId }.toSet()
        val key = ids + dislikes.count.toString()

        // Round-robin over the mixes so no single seed takes over the shelf.
        val fresh = mixes.map { m -> m.filter { it.videoId !in heard } }
        val forYou = mutableListOf<YtTrack>()
        val seen = mutableSetOf<String>()
        for (i in 0 until (fresh.maxOfOrNull { it.size } ?: 0)) {
            for (m in fresh) m.getOrNull(i)?.takeIf { seen.add(it.videoId) }?.let(forYou::add)
        }

        val shelves = mutableListOf<YtmShelf>()
        if (forYou.isNotEmpty()) shelves += YtmShelf("Для тебя", forYou.take(30).map(::item), null, cards = true)
        seeds.zip(mixes).forEach { (seed, mix) ->
            val name = seed.title.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").trim().ifEmpty { seed.title }
                .let { if (it.length > 42) it.take(40).trimEnd() + "…" else it }
            if (mix.size >= 5) shelves += YtmShelf("Похоже на «$name»", mix.take(20).map(::item), null, cards = true)
        }
        shelves += YtmShelf("Ты недавно слушал", entries.take(20).map { item(it.track) }, null, cards = true)
        cache = Triple(key, System.currentTimeMillis(), shelves)
        return shelves
    }

    /** The latest tracks of up to three different artists, plus the favourite if it is not among them. */
    private fun seeds(entries: List<History.Entry>): List<YtTrack> {
        val out = mutableListOf<YtTrack>()
        val artists = mutableSetOf<String>()
        for (e in entries.take(40).filterNot { dislikes.blocks(it.track) }) {
            if (artists.add(e.track.artist.lowercase().trim())) out += e.track
            if (out.size == 3) break
        }
        entries.take(150).filter { it.plays >= 3 }.maxByOrNull { it.plays }?.track
            ?.takeIf { fav -> out.none { it.videoId == fav.videoId } }?.let(out::add)
        return out
    }

    private fun item(t: YtTrack) = YtmItem.Track(t, null)

    private val twins = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun youtubeId(t: YtTrack): String? {
        if (!dev.primecd.ytm.isForeign(t.videoId)) return t.videoId
        twins[t.videoId]?.let { return it }
        return runCatching { tube.match(t.artist, t.title, t.durationMs)?.videoId }.getOrNull()?.also { twins[t.videoId] = it }
    }

    fun invalidate() { cache = null }

    companion object { private const val TTL_MS = 20 * 60 * 1000L }
}
