package dev.primecd.library

import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.isForeign
import java.util.concurrent.ConcurrentHashMap

/**
 * The same song on YouTube for a track of Яндекс or VK: what plays when the service gives
 * only a preview (Яндекс without Плюс), and what seeds YouTube mixes. Found once per track.
 */
class Twins(private val tube: InnerTube) {
    private val found = ConcurrentHashMap<String, String>()
    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** The YouTube video id for [t]; [t]'s own id when it is a YouTube track already. */
    fun find(t: YtTrack): String? {
        if (!isForeign(t.videoId)) return t.videoId
        found[t.videoId]?.let { return it }
        if (t.videoId in missing) return null
        val id = runCatching { tube.match(t.artist, t.title, t.durationMs)?.videoId }.getOrNull()
        if (id != null) found[t.videoId] = id else missing += t.videoId
        return id
    }

    fun known(foreignId: String): String? = found[foreignId]
}
