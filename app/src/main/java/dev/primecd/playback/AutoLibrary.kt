package dev.primecd.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import dev.primecd.App
import java.util.concurrent.Executors

/**
 * What Android Auto (and other media browsers) see: recent tracks, the playlists on the phone,
 * and search, which also serves "play … in Prime CD" by voice.
 */
@OptIn(UnstableApi::class)
class AutoLibrary(private val app: App) : MediaLibrarySession.Callback {
    private val io: ListeningExecutorService = MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2))
    /** Search results by query, so a later page or a tap finds the same list. */
    private val searches = java.util.concurrent.ConcurrentHashMap<String, List<MediaItem>>()

    private fun folder(id: String, title: String, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build())
        .build()

    private fun playable(item: MediaItem) = item.buildUpon()
        .setMediaMetadata(item.mediaMetadata.buildUpon().setIsBrowsable(false).setIsPlayable(true).build())
        .build()

    private fun children(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> listOf(
            folder(RECENT, "Недавние", MediaMetadata.MEDIA_TYPE_PLAYLIST),
            folder(PLAYLISTS, "Плейлисты на телефоне", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
        )
        parentId == RECENT -> app.history.entries.value.take(100).map { playable(QueueEntry.ytm(it.track)) }
        parentId == PLAYLISTS -> app.playlists.all.value.map { folder(PLAYLIST + it.id, it.name, MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        parentId.startsWith(PLAYLIST) -> app.playlists.get(parentId.removePrefix(PLAYLIST))?.tracks.orEmpty().map { playable(QueueEntry.ytm(it)) }
        else -> emptyList()
    }

    override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?) =
        Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Prime CD"), params))

    override fun onGetChildren(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = io.submit<LibraryResult<ImmutableList<MediaItem>>> {
        LibraryResult.ofItemList(paged(children(parentId), page, pageSize), params)
    }

    override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
        val item = listOf(ROOT, RECENT, PLAYLISTS).flatMap(::children).firstOrNull { it.mediaId == mediaId }
            ?: app.history.entries.value.firstOrNull { "ytm:" + it.track.videoId == mediaId }?.let { playable(QueueEntry.ytm(it.track)) }
        return Futures.immediateFuture(if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
    }

    override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> =
        io.submit<LibraryResult<Void>> {
            val found = search(query)
            session.notifySearchResultChanged(browser, query, found.size, params)
            LibraryResult.ofVoid()
        }

    override fun onGetSearchResult(
        session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = io.submit<LibraryResult<ImmutableList<MediaItem>>> {
        LibraryResult.ofItemList(paged(search(query), page, pageSize), params)
    }

    private fun search(query: String): List<MediaItem> = searches.getOrPut(query.trim().lowercase()) {
        runCatching { app.innerTube.searchTracks(query) }.getOrDefault(emptyList()).map { playable(QueueEntry.ytm(it)) }
    }

    /**
     * A tap on a track in a list queues the whole list from it; a voice request ("включи …")
     * arrives as a search query and plays what search finds.
     */
    override fun onSetMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = io.submit<MediaSession.MediaItemsWithStartPosition> {
        // The app's own player sends whole queues: only outside browsers (Auto) get the expansion.
        val one = mediaItems.singleOrNull()?.takeIf { controller.packageName != app.packageName }
        val query = one?.requestMetadata?.searchQuery
        val expanded: Pair<List<MediaItem>, Int>? = when {
            query != null -> search(query).takeIf { it.isNotEmpty() }?.let { it to 0 }
            one != null -> sequenceOf(RECENT, PLAYLISTS)
                .flatMap { p -> if (p == PLAYLISTS) app.playlists.all.value.map { PLAYLIST + it.id }.asSequence() else sequenceOf(p) }
                .map(::children)
                .plus(searches.values.asSequence())
                .firstNotNullOfOrNull { list -> list.indexOfFirst { it.mediaId == one.mediaId }.takeIf { it >= 0 }?.let { list to it } }
            else -> null
        }
        val (items, index) = expanded ?: (mediaItems to startIndex)
        MediaSession.MediaItemsWithStartPosition(items.map(QueueEntry::withPlayableUri), index.coerceAtLeast(0),
            if (expanded != null) 0 else startPositionMs)
    }

    override fun onAddMediaItems(
        mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> = io.submit<MutableList<MediaItem>> {
        mediaItems.flatMap { item ->
            val q = item.requestMetadata.searchQuery
            if (q != null && item.mediaId.isEmpty()) search(q).take(20) else listOf(item)
        }.map(QueueEntry::withPlayableUri).toMutableList()
    }

    private fun <T> paged(list: List<T>, page: Int, size: Int): ImmutableList<T> {
        if (size <= 0 || size == Int.MAX_VALUE) return ImmutableList.copyOf(list)
        val from = (page * size).coerceAtMost(list.size)
        return ImmutableList.copyOf(list.subList(from, (from + size).coerceAtMost(list.size)))
    }

    fun release() = io.shutdown()

    private companion object {
        const val ROOT = "root"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val PLAYLIST = "pl:"
    }
}
