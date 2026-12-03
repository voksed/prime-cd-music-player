package dev.primecd.ytm

import android.net.Uri

/** YouTube Music data model. */
sealed class BrowseTarget {
    data object Home : BrowseTarget()
    data object Explore : BrowseTarget()
    data class Search(val query: String) : BrowseTarget()
    data class Browse(val id: String, val params: String?) : BrowseTarget()
    data class Playlist(val id: String) : BrowseTarget()
    data class Video(val id: String) : BrowseTarget()
    data class Watch(val videoId: String, val playlistId: String?, val params: String?) : BrowseTarget()
    /** Signed in: the account's playlists. */
    data object Library : BrowseTarget()
    /** Signed in: liked music. */
    data object Likes : BrowseTarget()
    /** Signed in with cookies: the personal "Моя волна" mix. */
    data object Wave : BrowseTarget()
    /** A playlist read through the YouTube Data API (OAuth sign-in). */
    data class DataPlaylist(val id: String) : BrowseTarget()
    /** Playlists kept on the phone: made here or imported from other services. */
    data object Mine : BrowseTarget()
    data class LocalList(val id: String) : BrowseTarget()
    /** What was played from YouTube, newest first. */
    data object History : BrowseTarget()
    /** Listening summary of a month ([monthsAgo] = 0 is this one). */
    data class Stats(val monthsAgo: Int) : BrowseTarget()
    /**
     * A page of another service: [source] is "ym" (Яндекс Музыка) or "vk"; [kind] is home,
     * search, likes, playlists, playlist, album, artist or wave; [arg] is the query or id.
     */
    data class Ext(val source: String, val kind: String, val arg: String = "") : BrowseTarget()

    val needsAccount get() = this is Library || this is Likes || this is Wave || this is DataPlaylist

    companion object {
        private const val INVALID = "Нужна прямая ссылка YouTube на видео, альбом или плейлист"

        /** Text becomes a search, a YouTube / YouTube Music link opens the item directly. */
        fun fromInput(raw: String): Result<BrowseTarget> {
            val input = raw.trim()
            if (input.isEmpty()) return Result.failure(IllegalArgumentException("Введи название или ссылку YouTube"))
            if (!input.contains("://") && !input.startsWith("//")) return Result.success(Search(input))
            val fail = Result.failure<BrowseTarget>(IllegalArgumentException(INVALID))
            val url = runCatching { Uri.parse(input) }.getOrNull() ?: return fail
            if (url.scheme !in setOf("http", "https") || url.userInfo != null || url.port != -1) return fail
            val path = url.path ?: ""
            val target = when (url.host) {
                "youtu.be" -> Video(path.trimStart('/'))
                "music.youtube.com", "www.youtube.com", "youtube.com", "m.youtube.com" -> when {
                    path == "/watch" -> Video(url.getQueryParameter("v") ?: return fail)
                    path == "/playlist" -> Playlist(url.getQueryParameter("list") ?: return fail)
                    path.startsWith("/browse/") -> {
                        val id = path.substring(8)
                        when {
                            id.startsWith("VL") -> Playlist(id.substring(2))
                            id.startsWith("MPRE") -> Browse(id, null)
                            else -> return fail
                        }
                    }
                    path.startsWith("/shorts/") -> Video(path.substring(8))
                    else -> return fail
                }
                else -> return fail
            }
            val ok = when (target) {
                is Video -> validVideoId(target.id)
                is Browse -> validId(target.id)
                is Playlist -> validId(target.id)
                else -> false
            }
            return if (ok) Result.success(target) else fail
        }
    }
}

fun validId(id: String): Boolean =
    id.isNotEmpty() && id.length <= 160 && id.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' }

/** Tracks of other services ride on the same ids, prefixed: `ym.<id>`, `vk.<owner>.<id>.<key>`. */
fun isForeign(videoId: String?): Boolean = videoId != null && (videoId.startsWith("ym.") || videoId.startsWith("vk."))

/** "ym" or "vk" for a foreign track, null for YouTube. */
fun sourceOf(videoId: String?): String? = if (isForeign(videoId)) videoId!!.substringBefore('.') else null

fun validVideoId(id: String): Boolean = id.length == 11 && validId(id)

data class YtTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val thumbnail: String?,
)

sealed class YtmItem {
    abstract val title: String
    abstract val subtitle: String
    abstract val thumbnail: String?

    data class Track(
        val track: YtTrack,
        val radio: BrowseTarget?,
        /** Where this entry sits in its playlist, needed to remove exactly this copy. */
        val occurrence: Occurrence? = null,
        /** Shown instead of the length, e.g. "12 раз" in the summary. */
        val note: String? = null,
    ) : YtmItem() {
        override val title get() = track.title
        override val subtitle get() = track.artist
        override val thumbnail get() = track.thumbnail
    }

    data class Collection(
        override val title: String,
        override val subtitle: String,
        override val thumbnail: String?,
        val target: BrowseTarget,
        /** The signed-in account may add to and remove from this playlist. */
        val editable: Boolean = false,
    ) : YtmItem()
}

sealed class Occurrence {
    abstract val key: String
    /** `setVideoId` of a YouTube Music playlist entry. */
    data class Music(override val key: String) : Occurrence()
    /** `playlistItems` id from the Data API. */
    data class Data(override val key: String) : Occurrence()
    /** A track in a playlist on the phone. */
    data class Local(override val key: String) : Occurrence()
}

sealed class Mutation {
    data class Create(val title: String) : Mutation()
    /** [track] is needed for playlists on the phone, which keep the track's details. */
    data class Add(val playlist: BrowseTarget, val videoId: String, val track: YtTrack? = null) : Mutation()
    data class Remove(val playlist: BrowseTarget, val videoId: String, val occurrence: Occurrence) : Mutation()
    data class Rate(val videoId: String, val liked: Boolean) : Mutation()
}

data class YtmShelf(
    val title: String,
    val items: List<YtmItem>,
    val continuation: String?,
    /** Shown as a row of cards rather than a list (recommendations). */
    val cards: Boolean = false,
)

data class MoodChip(val label: String, val target: BrowseTarget)

data class YtmPage(
    var title: String = "",
    val shelves: MutableList<YtmShelf> = mutableListOf(),
    val moods: MutableList<MoodChip> = mutableListOf(),
    var skippedCards: Int = 0,
    var regionBlocked: Boolean = false,
)

class YtmException(message: String) : Exception(message) {
    companion object {
        fun empty() = YtmException("В этом разделе пока ничего нет")
        fun denied() = YtmException("Раздел недоступен в гостевом режиме или в твоём регионе")
        fun schema() = YtmException("YouTube Music изменил структуру ответа")
        fun region() = YtmException("YouTube Music недоступен в твоём регионе")
    }
}

fun track(
    videoId: String,
    title: String,
    artist: String,
    durationMs: Long? = null,
    thumbnail: String? = null,
    radio: BrowseTarget? = null,
) = YtmItem.Track(YtTrack(videoId, title, artist, durationMs, thumbnail), radio)

/** Guest "Моя волна": the endless YouTube Music radio seeded by a track. */
fun waveTarget(videoId: String, radio: BrowseTarget?): BrowseTarget =
    sourceOf(videoId)?.let { BrowseTarget.Ext(it, "wave", videoId.substringAfter('.')) }
        ?: radio ?: BrowseTarget.Watch(videoId, "RDAMVM$videoId", null)

/** YouTube image URLs carry their size; ask for a larger square for the player cover. */
fun largeThumbnail(url: String?, side: Int = 544): String? {
    if (url == null) return null
    val sized = Regex("=w\\d+-h\\d+").find(url)
    if (sized != null) return url.replaceRange(sized.range, "=w$side-h$side")
    return url
}
