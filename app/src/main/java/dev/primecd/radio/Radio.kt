package dev.primecd.radio

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

data class RadioStation(
    val uuid: String,
    val name: String,
    val url: String,
    val country: String,
    val codec: String,
    val bitrate: Int,
    val tags: String,
)

/** Radio: curated stations plus radio-browser.info search. */
class RadioCatalog(baseClient: OkHttpClient) {
    private val client = baseClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build()

    fun search(query: String): List<RadioStation> {
        val q = query.trim()
        if (q.isEmpty()) return CURATED
        if (q.startsWith("http://") || q.startsWith("https://")) {
            return listOf(RadioStation("direct:$q", q, q, "URL", "STREAM", 0, "прямой поток"))
        }
        val lower = q.lowercase()
        val results = CURATED.filter { lower in it.name.lowercase() || lower in it.tags.lowercase() }.toMutableList()
        var lastError = "Нет ответа от radio-browser.info"
        for (base in SERVERS) {
            val url = Uri.parse("$base/json/stations/search").buildUpon()
                .appendQueryParameter("name", q)
                .appendQueryParameter("limit", "40")
                .appendQueryParameter("order", "clickcount")
                .appendQueryParameter("reverse", "true")
                .appendQueryParameter("hidebroken", "true")
                .build().toString()
            try {
                val body = client.newCall(Request.Builder().url(url).header("User-Agent", dev.primecd.App.USER_AGENT).build())
                    .execute().use { it.body?.string().orEmpty() }
                val arr = JSONArray(body)
                val seen = results.map { it.url }.toMutableSet()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optInt("hls") == 1) continue
                    val streamUrl = o.optString("url_resolved").ifBlank { o.optString("url") }
                    if (!streamUrl.startsWith("http") || !seen.add(streamUrl)) continue
                    results += RadioStation(
                        uuid = o.optString("stationuuid"),
                        name = o.optString("name").trim().ifEmpty { streamUrl },
                        url = streamUrl,
                        country = o.optString("countrycode"),
                        codec = o.optString("codec"),
                        bitrate = o.optInt("bitrate"),
                        tags = o.optString("tags"),
                    )
                }
                return results
            } catch (e: Exception) {
                lastError = e.message ?: lastError
            }
        }
        if (results.isNotEmpty()) return results
        throw RuntimeException(lastError)
    }

    companion object {
        private val SERVERS = listOf(
            "https://de1.api.radio-browser.info",
            "https://nl1.api.radio-browser.info",
            "https://at1.api.radio-browser.info",
        )

        val CURATED: List<RadioStation> = listOf(
            arrayOf("Radio Paradise — Main Mix (FLAC)", "https://stream.radioparadise.com/flac", "US", "FLAC", 900, "eclectic, rock, indie, lossless"),
            arrayOf("Radio Paradise — Rock Mix (FLAC)", "https://stream.radioparadise.com/rock-flac", "US", "FLAC", 900, "rock, alt, indie, lossless"),
            arrayOf("Radio Paradise — Mellow Mix (FLAC)", "https://stream.radioparadise.com/mellow-flac", "US", "FLAC", 900, "chill, mellow, acoustic, lossless"),
            arrayOf("SomaFM — Groove Salad", "https://ice2.somafm.com/groovesalad-256-mp3", "US", "MP3", 256, "ambient, downtempo, chill"),
            arrayOf("SomaFM — DEF CON Radio", "https://ice2.somafm.com/defcon-256-mp3", "US", "MP3", 256, "electronic, hacker, cyberpunk"),
            arrayOf("SomaFM — Vaporwaves", "https://ice2.somafm.com/vaporwaves-128-mp3", "US", "MP3", 128, "vaporwave, synth, retro"),
            arrayOf("SomaFM — Space Station Soma", "https://ice2.somafm.com/spacestation-128-mp3", "US", "MP3", 128, "ambient, space, electronic"),
            arrayOf("SomaFM — Indie Pop Rocks!", "https://ice2.somafm.com/indiepop-128-mp3", "US", "MP3", 128, "indie, pop, rock"),
            arrayOf("Nightride FM — Synthwave", "https://stream.nightride.fm/nightride.mp3", "US", "MP3", 320, "synthwave, retrowave, outrun"),
            arrayOf("Nightride FM — Chillsynth", "https://stream.nightride.fm/chillsynth.mp3", "US", "MP3", 320, "chillsynth, ambient, synthwave"),
            arrayOf("Nightwave Plaza — Vaporwave", "https://radio.plaza.one/mp3", "US", "MP3", 128, "vaporwave, future funk"),
            arrayOf("Radio Record — Main", "https://radiorecord.hostingradio.ru/rr_main96.aacp", "RU", "AAC", 96, "dance, edm, electronic"),
            arrayOf("Radio Record — Phonk", "https://radiorecord.hostingradio.ru/phonk96.aacp", "RU", "AAC", 96, "phonk, drift, bass"),
            arrayOf("Radio Record — Chill-Out", "https://radiorecord.hostingradio.ru/chil96.aacp", "RU", "AAC", 96, "chillout, lounge, ambient"),
            arrayOf("Radio Record — Rock", "https://radiorecord.hostingradio.ru/rock96.aacp", "RU", "AAC", 96, "rock, alternative"),
            arrayOf("Radio Record — Synthwave", "https://radiorecord.hostingradio.ru/synth96.aacp", "RU", "AAC", 96, "synthwave, retro"),
            arrayOf("Europa Plus", "https://ep256.hostingradio.ru:8052/europaplus256.mp3", "RU", "MP3", 256, "pop, hits, top 40"),
            arrayOf("Radio Maximum", "https://maximum.hostingradio.ru/maximum96.aacp", "RU", "AAC", 96, "rock, alternative, indie"),
            arrayOf("Наше Радио", "https://nashe1.hostingradio.ru/nashe-256", "RU", "MP3", 256, "russian rock"),
            arrayOf("Jazz24", "https://live.wostreaming.net/direct/ppm-jazz24mp3-ibc1", "US", "MP3", 128, "jazz, smooth, classic"),
            arrayOf("Dance Wave!", "https://dancewave.online/dance.mp3", "HU", "MP3", 128, "dance, club, electronic"),
        ).mapIndexed { i, e ->
            RadioStation("curated-%02d".format(i), e[0] as String, e[1] as String, e[2] as String, e[3] as String, e[4] as Int, e[5] as String)
        }
    }
}
