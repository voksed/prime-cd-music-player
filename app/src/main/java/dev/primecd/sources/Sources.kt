package dev.primecd.sources

import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.YtmItem
import dev.primecd.ytm.YtmPage
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The online catalogs the user can pick between in the «Онлайн» tab. */
enum class SourceKind(val key: String, val label: String, val short: String) {
    YOUTUBE("yt", "YouTube Music", "YouTube"),
    YANDEX("ym", "Яндекс Музыка", "Яндекс"),
    VK("vk", "VK Музыка", "VK");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: YOUTUBE
    }
}

/** The page needs the user's account of [source]. */
class NeedLogin(val source: String, message: String) : Exception(message)

/** What a foreign track plays from: a direct file or an HLS playlist. */
data class Stream(val url: String, val hls: Boolean, val preview: Boolean = false)

/** A catalog other than YouTube, read with the user's own account. */
interface MusicSource {
    val key: String
    val label: String
    /** The signed-in account's name, null when signed out. */
    val account: StateFlow<String?>

    fun page(target: BrowseTarget.Ext, continuation: String?): YtmPage
    /** [id] is the track id without the source prefix. */
    fun stream(id: String): Stream
    fun like(id: String, liked: Boolean)
    /** Title, artist and length of one track by [id] (without the prefix). */
    fun describe(id: String): YtTrack?
    /** Plain track search, for matching tracks brought over from other services. */
    fun searchTracks(query: String): List<YtTrack>
    fun logout()
}

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal fun tracksItem(t: YtTrack) = YtmItem.Track(t, null)

internal fun count(n: Int): String = when {
    n % 10 == 1 && n % 100 != 11 -> "$n трек"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "$n трека"
    else -> "$n треков"
}

internal fun md5(s: String): String =
    java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
