package dev.primecd

import dev.primecd.lyrics.activeIndex
import dev.primecd.lyrics.parseLrc
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.InnerTube
import dev.primecd.ytm.YtmException
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmPage
import dev.primecd.ytm.YtmParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Parser tests against recorded responses. */
class ParserTest {
    private fun fixture(name: String) =
        javaClass.getResource("/ytm/$name.json")!!.readText()

    private fun parse(endpoint: String, name: String): YtmPage = YtmParser.page(endpoint, JSONObject(fixture(name)))

    private fun YtmItem.asTrack() = this as YtmItem.Track
    private fun YtmItem.asCollection() = this as YtmItem.Collection

    @Test
    fun searchKeepsValidCardsAndSkipsUnknownRenderers() {
        val search = parse("search", "search")
        assertEquals("Результаты поиска", search.title)
        assertEquals(1, search.skippedCards)
        assertEquals("Songs", search.shelves[0].title)
        assertEquals("anon_search_token", search.shelves[0].continuation)
        val t = search.shelves[0].items[0].asTrack()
        assertEquals("SampleID001", t.track.videoId)
        assertEquals("Artist A", t.track.artist)
        assertEquals(207_000L, t.track.durationMs)
        assertEquals("RDAMVMSampleID001", (t.radio as BrowseTarget.Watch).playlistId)
        assertEquals("MPREanon", ((search.shelves[1].items[0].asCollection()).target as BrowseTarget.Browse).id)
    }

    @Test
    fun topTrackUsesPlayButtonAndKeepsNestedPlaylist() {
        val search = parse("search", "search_top_result")
        val top = search.shelves[0]
        assertEquals(0, search.skippedCards)
        assertEquals("Top result", top.title)
        assertEquals("Night Drive", top.items[0].title)
        assertEquals("https://example.test/cover", top.items[0].thumbnail)
        val t = top.items[0].asTrack().track
        assertEquals("SampleID001", t.videoId)
        assertEquals("Artist A", t.artist)
        assertEquals(207_000L, t.durationMs)
        assertEquals(BrowseTarget.Playlist("PLnight"), top.items[1].asCollection().target)
        assertEquals("Night Album", search.shelves[1].items[0].title)
    }

    @Test
    fun topAlbumPrefersTitleBrowseIdAndFallsBackToPlaylistId() {
        val album = JSONObject("""{
            "title": {"runs": [{"text": "Night Album",
                "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREnight", "params": "album"}}}]},
            "subtitle": {"simpleText": "Album • Artist A"},
            "onTap": {"watchEndpoint": {"videoId": "SampleID001", "playlistId": "OLAK5uy_night"}},
            "thumbnail": {"thumbnails": [{"url": "https://example.test/album"}]}
        }""")
        for (expected in listOf(BrowseTarget.Browse("MPREnight", "album"), BrowseTarget.Playlist("OLAK5uy_night"))) {
            val root = JSONObject().put("contents", JSONObject().put("sectionListRenderer",
                JSONObject().put("contents", org.json.JSONArray().put(JSONObject().put("musicCardShelfRenderer", album)))))
            val top = YtmParser.page("search", JSONObject(root.toString())).shelves[0]
            assertEquals("Лучший результат", top.title)
            assertEquals("Night Album", top.items[0].title)
            assertEquals("https://example.test/album", top.items[0].thumbnail)
            assertEquals(expected, top.items[0].asCollection().target)
            album.getJSONObject("title").getJSONArray("runs").getJSONObject(0).remove("navigationEndpoint")
        }
    }

    @Test
    fun collectionsExploreAndChartsPreserveNavigation() {
        val album = parse("browse", "album")
        assertEquals("Album A", album.title)
        assertEquals(123_000L, album.shelves[0].items[0].asTrack().track.durationMs)

        val playlist = parse("browse", "playlist")
        assertEquals("Playlist A", playlist.title)
        assertEquals(2, playlist.shelves[0].items.size)
        playlist.shelves[0].items.forEach { assertEquals("SampleID001", it.asTrack().track.videoId) }
        assertEquals("anon_playlist_token", playlist.shelves[0].continuation)

        val explore = parse("browse", "explore")
        assertEquals(BrowseTarget.Browse("FEmusic_home", "anon_focus"), explore.moods[0].target)
        assertEquals(BrowseTarget.Browse("FEmusic_charts", "anon_charts"), explore.shelves[0].items[0].asCollection().target)
        assertEquals(BrowseTarget.Playlist("PLanon"), explore.shelves[1].items[0].asCollection().target)

        val charts = parse("browse", "charts")
        assertEquals("Charts", charts.title)
        assertEquals("Top songs", charts.shelves[0].title)
        assertEquals("Chart track", charts.shelves[0].items[0].title)
    }

    @Test
    fun watchQueueAndContinuationUsePlaylistPanelRenderers() {
        val next = parse("next", "next")
        assertEquals(listOf("Track A", "Track B"), next.shelves[0].items.map { it.title })
        assertEquals("anon_radio_token", next.shelves[0].continuation)
        val more = YtmParser.page("next", JSONObject("""{
            "continuationContents": {"playlistPanelContinuation": {
                "contents": [{"playlistPanelVideoRenderer": {"title": {"simpleText": "Track C"}, "videoId": "SampleID003"}}],
                "continuations": [{"nextRadioContinuationData": {"continuation": "anon_more"}}]
            }}}"""))
        assertEquals("Track C", more.shelves[0].items[0].title)
        assertEquals("anon_more", more.shelves[0].continuation)
    }

    @Test
    fun emptyDeniedAndChangedSchemaAreDistinct() {
        val status = JSONObject(fixture("status"))
        for ((name, message) in listOf(
            "empty" to YtmException.empty().message,
            "denied" to YtmException.denied().message,
            "changed" to YtmException.schema().message,
        )) {
            try {
                YtmParser.page("search", status.getJSONObject(name))
                fail("$name should fail")
            } catch (e: YtmException) {
                assertEquals(message, e.message)
            }
        }
    }

    @Test
    fun playerPicksBestPlayableDirectAudio() {
        fun audio(mime: String, bitrate: Int, url: String?) = JSONObject()
            .put("mimeType", mime).put("bitrate", bitrate).apply { url?.let { put("url", it) } }
            .put("contentLength", "4321000").put("approxDurationMs", "123456")
        val opus = "audio/webm; codecs=\"opus\""
        val aac = "audio/mp4; codecs=\"mp4a.40.2\""
        val formats = org.json.JSONArray()
            .put(audio(opus, 500, null).put("signatureCipher", "s=cipher&url=https%3A..."))
            .put(audio(opus, 400, "https://example.com/no-length").put("contentLength", "0"))
            .put(audio("video/mp4", 900, "https://example.com/video"))
            .put(audio(aac, 160, "https://example.com/aac"))
            .put(audio(opus, 160, "https://example.com/opus"))
            .put(audio(opus, 120, "https://example.com/low"))
        val root = JSONObject()
            .put("playabilityStatus", JSONObject().put("status", "OK"))
            .put("streamingData", JSONObject().put("adaptiveFormats", formats))
        val selected = InnerTube.directAudio(root)!!
        assertEquals("https://example.com/opus", selected.url)
        assertEquals("audio/webm", selected.mime)
        assertEquals(123456L, selected.durationMs)
        formats.getJSONObject(3).put("bitrate", 192)
        assertEquals("audio/mp4", InnerTube.directAudio(root)!!.mime)
        root.getJSONObject("playabilityStatus").put("status", "LOGIN_REQUIRED")
        assertNull(InnerTube.directAudio(root))
    }

    @Test
    fun parsesLrcWithBomOffsetAndMultiTimestamps() {
        val lines = parseLrc("﻿[offset:500]\n[00:10.00][00:25.50]Припев\n[00:05.250]Первая строка\n")
        assertEquals(3, lines.size)
        assertEquals(4_750L, lines[0].timeMs)
        assertEquals("Первая строка", lines[0].text)
        assertEquals(9_500L, lines[1].timeMs)
        assertEquals("Припев", lines[1].text)
        assertEquals(25_000L, lines[2].timeMs)
        assertNull(activeIndex(lines, 4_000))
        assertEquals(0, activeIndex(lines, 5_000))
        assertEquals(1, activeIndex(lines, 12_000))
        assertEquals(2, activeIndex(lines, 30_000))
        assertTrue(parseLrc("plain text").isEmpty())
    }
}
