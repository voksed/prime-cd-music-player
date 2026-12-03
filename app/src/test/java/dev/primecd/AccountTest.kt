package dev.primecd

import dev.primecd.playback.cleanVideoTitle
import dev.primecd.ytm.CookieJar
import dev.primecd.ytm.InnerTube
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountTest {
    /** Same rows and expectations as `filters_netscape_rows_and_signs_the_selected_account`. */
    @Test
    fun filtersNetscapeRowsAndSignsTheSelectedAccount() {
        val text = listOf(
            "# Netscape HTTP Cookie File",
            "#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tfixture",
            "music.youtube.com\tFALSE\t/youtubei\tTRUE\t101\tPATH_OK\tyes",
            "music.youtube.com\tFALSE\t/youtubeix\tTRUE\t0\tWRONG_PATH\tno",
            ".youtube.com\tTRUE\t/\tTRUE\t90\tEXPIRED\tno",
            ".youtube.com\tTRUE\t/\tFALSE\t0\tINSECURE\tno",
            ".other.com\tTRUE\t/\tTRUE\t0\tOTHER\tno",
            ".google.com\tTRUE\t/\tTRUE\t0\tGOOGLE\tgood",
        ).joinToString("\n")
        val jar = CookieJar.fromNetscape(text, authUser = 2, nowSecs = 100)
        val h = jar.headers(100)!!
        assertEquals("PATH_OK=yes; SAPISID=fixture", h["Cookie"])
        assertEquals("2", h["X-Goog-AuthUser"])
        assertEquals("SAPISIDHASH 100_d256043018d12b1155cce95a310f1d4f191f2d31", h["Authorization"])
    }

    @Test
    fun webViewCookieHeaderNeedsSapisid() {
        assertTrue(CookieJar.fromHeader("SID=a; __Secure-3PAPISID=b; HSID=c").usable)
        assertFalse(CookieJar.fromHeader("PREF=f6=40000000; YSC=x").usable)
    }

    @Test
    fun downloadsPreferM4a() {
        fun f(mime: String, bitrate: Int, url: String) = JSONObject().put("mimeType", mime).put("bitrate", bitrate)
            .put("url", url).put("contentLength", "1").put("approxDurationMs", "1000")
        val root = JSONObject().put("playabilityStatus", JSONObject().put("status", "OK"))
            .put("streamingData", JSONObject().put("adaptiveFormats", JSONArray()
                .put(f("audio/webm; codecs=\"opus\"", 160, "https://x/opus"))
                .put(f("audio/mp4; codecs=\"mp4a.40.2\"", 130, "https://x/aac"))))
        assertEquals("https://x/opus", InnerTube.directAudio(root)!!.url)
        assertEquals("https://x/aac", InnerTube.directAudio(root, preferM4a = true)!!.url)
    }

    @Test
    fun videoTitlesAreCleanedForLyrics() {
        assertEquals("Instant Crush" to "Daft Punk",
            cleanVideoTitle("Daft Punk - Instant Crush (Official Video) ft. Julian Casablancas", "Daft Punk"))
        assertEquals("Get Lucky" to "Daft Punk",
            cleanVideoTitle("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams, Nile Rodgers", "DaftPunkVEVO"))
        assertEquals("No Surprises" to "Radiohead", cleanVideoTitle("No Surprises", "Radiohead - Topic"))
    }
}
