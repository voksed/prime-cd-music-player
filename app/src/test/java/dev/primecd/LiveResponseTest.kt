package dev.primecd

import dev.primecd.ytm.YtmException
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Responses captured from music.youtube.com on 2026-12-03 (guest, UZ region). */
class LiveResponseTest {
    private fun live(name: String) = JSONObject(javaClass.getResource("/live/$name.json")!!.readText())

    @Test
    fun liveSearchInBlockedRegionHasNoSongs() {
        val page = YtmParser.page("search", live("search"))
        val tracks = page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Track>()
        // Where YouTube Music is not offered, guest search has channels and playlists but no
        // songs: InnerTube.search then adds plain YouTube results.
        assertTrue(tracks.isEmpty())
        assertTrue(page.shelves.flatMap { it.items }.size >= 10)
    }

    @Test
    fun liveWaveGivesSeedAndContinuation() {
        val page = YtmParser.page("next", live("next"))
        val tracks = page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Track>()
        // Guests there get only the seed plus a continuation that comes back empty,
        // which is why "Моя волна" falls back to the YouTube mix.
        assertEquals(1, tracks.size)
        assertTrue(page.shelves.any { it.continuation != null })
    }

    @Test
    fun youtubeMixParsesAsTracks() {
        val contents = live("youtube_mix").getJSONArray("contents")
        val tracks = YtmParser.cards(contents).filterIsInstance<YtmItem.Track>()
        assertEquals(25, tracks.size)
        assertEquals("The Weeknd", tracks[1].track.artist)
        assertEquals(204_000L, tracks[1].track.durationMs)
        assertTrue(tracks.all { it.track.thumbnail != null })
    }

    @Test
    fun regionBlockedHomeExplainsItself() {
        try {
            YtmParser.page("browse", live("home_unavailable"))
            throw AssertionError("should fail")
        } catch (e: YtmException) {
            assertEquals(YtmException.region().message, e.message)
        }
    }
}
