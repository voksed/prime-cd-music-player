package dev.primecd.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.primecd.local.LocalTrack
import dev.primecd.radio.RadioStation
import dev.primecd.ytm.YtTrack
import dev.primecd.ytm.largeThumbnail

/**
 * Everything the queue can hold, encoded in the media id so the session can rebuild
 * the playable URI (controllers drop `localConfiguration` when items cross the session).
 */
object QueueEntry {
    private const val LOCAL = "local:"
    private const val YTM = "ytm:"
    private const val RADIO = "radio:"
    const val EXTRA_PATH = "path"
    const val EXTRA_ALBUM = "album"
    const val EXTRA_ALBUM_ID = "album_id"

    fun local(t: LocalTrack): MediaItem = MediaItem.Builder()
        .setMediaId(LOCAL + t.uri)
        .setUri(t.uri)
        .setMediaMetadata(MediaMetadata.Builder()
            .setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
            .setArtworkUri(t.coverUri)
            .setDurationMs(t.durationMs)
            .setExtras(Bundle().apply { putString(EXTRA_PATH, t.path); putString(EXTRA_ALBUM, t.album); putLong(EXTRA_ALBUM_ID, t.albumId) })
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build())
        .build()

    /**
     * VK streams are HLS: the address ends in `.m3u8` so the player picks the HLS source
     * even after the item crossed the session and lost its MIME type.
     */
    private fun playableUri(videoId: String) = if (videoId.startsWith("vk.")) "ytm://$videoId/index.m3u8" else "ytm://$videoId"

    fun ytm(t: YtTrack): MediaItem = MediaItem.Builder()
        .setMediaId(YTM + t.videoId)
        .setUri(playableUri(t.videoId))
        .apply { if (t.videoId.startsWith("vk.")) setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8) }
        .setMediaMetadata(MediaMetadata.Builder()
            .setTitle(t.title).setArtist(t.artist)
            .setArtworkUri(dev.primecd.App.instance.covers.find(YTM + t.videoId) ?: largeThumbnail(t.thumbnail)?.let(Uri::parse))
            .apply { t.durationMs?.let { setDurationMs(it) } }
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build())
        .build()

    fun radio(s: RadioStation): MediaItem = MediaItem.Builder()
        .setMediaId(RADIO + s.url)
        .setUri(s.url)
        .setMediaMetadata(MediaMetadata.Builder()
            .setTitle(s.name).setStation(s.name)
            .setArtworkUri(dev.primecd.App.instance.covers.find(RADIO + s.url))
            .setArtist(listOf(s.codec, if (s.bitrate > 0) "${s.bitrate}k" else "", s.country).filter { it.isNotBlank() }.joinToString(" · "))
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .build())
        .build()

    /** Restores the URI from the media id. */
    fun withPlayableUri(item: MediaItem): MediaItem {
        val id = item.mediaId
        val builder = item.buildUpon()
        when {
            id.startsWith(LOCAL) -> builder.setUri(id.removePrefix(LOCAL))
            id.startsWith(YTM) -> {
                val videoId = id.removePrefix(YTM)
                builder.setUri(playableUri(videoId))
                if (videoId.startsWith("vk.")) builder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
            }
            id.startsWith(RADIO) -> builder.setUri(id.removePrefix(RADIO))
            else -> item.requestMetadata.mediaUri?.let { builder.setUri(it) }
        }
        return builder.build()
    }

    fun isYtm(item: MediaItem?) = item?.mediaId?.startsWith(YTM) == true
    fun isRadio(item: MediaItem?) = item?.mediaId?.startsWith(RADIO) == true
    fun videoId(item: MediaItem?) = item?.mediaId?.takeIf { it.startsWith(YTM) }?.removePrefix(YTM)
}
