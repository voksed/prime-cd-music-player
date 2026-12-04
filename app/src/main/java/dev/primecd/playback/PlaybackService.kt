package dev.primecd.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.primecd.App
import dev.primecd.ui.MainActivity
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Retrying a range past YouTube's PO-token limit only repeats the same 403. */
private object NoRetryOnPoLimit : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (generateSequence<Throwable>(info.exception) { it.cause }.any { it is PoTokenLimit }) C.TIME_UNSET
        else super.getRetryDelayMsFor(info)
}

/** Things the service reports that the session API does not carry. */
object PlaybackEvents {
    /** "Artist - Title" from ICY metadata of the playing radio stream. */
    val icyTitle = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    /** What the bit-perfect USB output is doing, for the settings screen. */
    val output = MutableStateFlow<String?>(null)
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private var library: AutoLibrary? = null
    private var retriedMediaId: String? = null
    /** The track last brought back after its stream ended too early, so it happens once. */
    private var cutRetried: String? = null
    /** Tracks whose SABR stream failed: they play from a direct URL instead. */
    private val sabrFailed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val scope = kotlinx.coroutines.MainScope()
    private var outputJob: kotlinx.coroutines.Job? = null
    private var lastRate: Int? = null

    private fun applyOutput(player: ExoPlayer) {
        val rate = player.audioFormat?.sampleRate?.takeIf { it > 0 }
        lastRate = rate
        PlaybackEvents.output.value = BitPerfect.apply(this, App.get(this).settings.bitPerfect.value, rate)
    }

    override fun onCreate() {
        super.onCreate()
        val app = App.get(this)
        val http = OkHttpDataSource.Factory(app.http).setUserAgent(dev.primecd.App.USER_AGENT)
        val upstream = SchemeRoutingDataSource.Factory(
            SabrDataSource.Factory(app.sabrCache),
            ChunkedDataSource.Factory(DefaultDataSource.Factory(this, http)),
        )
        // `ytm://<videoId>` streams over SABR like youtube.com does; if that fails for a track,
        // it falls back to a direct URL (which YouTube may cut after the first MiB).
        val resolving = ResolvingDataSource.Factory(upstream) { spec: DataSpec ->
            if (spec.uri.scheme != "ytm") return@Factory spec
            val id = spec.uri.host ?: ""
            val foreign = app.source(dev.primecd.ytm.sourceOf(id))
            if (foreign != null) return@Factory resolveForeign(app, foreign, id, spec)
            // A downloaded track plays from the phone: no network, no waiting.
            app.downloads.localUri(id)?.let { return@Factory spec.withUri(it) }
            if (id !in sabrFailed) return@Factory spec.withUri(android.net.Uri.parse("sabr://$id"))
            val audio = app.innerTube.resolve(id)
            spec.withUri(android.net.Uri.parse(audio.url))
                .withAdditionalHeaders(mapOf("User-Agent" to dev.primecd.ytm.InnerTube.PLAYER_USER_AGENT))
        }

        // Audio is small: keep up to five minutes ahead, so a whole song is in memory early
        // and the next one starts loading while this one still plays.
        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(60_000, 300_000, 1_500, 3_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val player = ExoPlayer.Builder(this, renderers(this))
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving).setLoadErrorHandlingPolicy(NoRetryOnPoLimit))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(Listener(player))
        if (dev.primecd.BuildConfig.DEBUG) player.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger("Exo"))
        val settings = app.settings
        outputJob = scope.launch {
            settings.bitPerfect.collect { applyOutput(player) }
        }
        Sound.attach(player, settings, scope)

        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // Android Auto and other media browsers see the library through the same session.
        val callback = AutoLibrary(app).also { library = it }
        session = MediaLibrarySession.Builder(this, player, callback)
            .setSessionActivity(open)
            .build()
    }

    /** Playlist addresses of the VK tracks playing, for segments addressed relative to them. */
    private val hlsBase = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** A Яндекс or VK track: a fresh link every time, since theirs expire. */
    private fun resolveForeign(app: App, source: dev.primecd.sources.MusicSource, id: String, spec: DataSpec): DataSpec {
        app.downloads.localUri(id)?.let { return spec.withUri(it) }
        val path = spec.uri.encodedPath.orEmpty().trimStart('/')
        if (path.isNotEmpty() && path != "index.m3u8") {
            // A segment or key named relative to the playlist.
            val base = hlsBase[id] ?: throw java.io.IOException("Не удалось открыть поток: плейлист трека не загружен")
            val query = spec.uri.encodedQuery?.let { "?$it" }.orEmpty()
            return spec.withUri(android.net.Uri.parse(base.substringBefore('?').substringBeforeLast('/') + "/" + path + query))
        }
        val stream = try {
            source.stream(id.substringAfter('.'))
        } catch (e: dev.primecd.sources.NeedLogin) {
            throw java.io.IOException("Не удалось открыть трек: ${e.message}", e)
        } catch (e: dev.primecd.ytm.YtmException) {
            throw java.io.IOException("Не удалось открыть трек: ${e.message}", e)
        }
        // Яндекс without Плюс hands out 30 seconds: the whole song plays from YouTube instead.
        if (stream.preview && !stream.hls) twinOf(app, source, id)?.let { yt -> return youtubeSpec(app, yt, spec) }
        if (stream.hls) hlsBase[id] = stream.url
        val headers = if (source.key == "vk") mapOf("User-Agent" to dev.primecd.sources.VkMusic.UA) else emptyMap()
        return spec.withUri(android.net.Uri.parse(stream.url)).withAdditionalHeaders(headers)
    }

    /** The YouTube copy of a foreign track, looked up once. */
    private fun twinOf(app: App, source: dev.primecd.sources.MusicSource, id: String): String? =
        app.twins.known(id) ?: runCatching { source.describe(id.substringAfter('.')) }.getOrNull()?.let { app.twins.find(it) }

    /** How a YouTube video plays: from the phone if downloaded, else SABR, else a direct URL. */
    private fun youtubeSpec(app: App, videoId: String, spec: DataSpec): DataSpec {
        app.downloads.localUri(videoId)?.let { return spec.withUri(it) }
        if (videoId !in sabrFailed) return spec.withUri(android.net.Uri.parse("sabr://$videoId"))
        val audio = app.innerTube.resolve(videoId)
        return spec.withUri(android.net.Uri.parse(audio.url))
            .withAdditionalHeaders(mapOf("User-Agent" to dev.primecd.ytm.InnerTube.PLAYER_USER_AGENT))
    }

    /** Starts fetching the next track while this one plays, so it starts at once. */
    private val prefetcher = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun prefetchNext(player: ExoPlayer) {
        val index = player.nextMediaItemIndex
        if (index == C.INDEX_UNSET) return
        val next = QueueEntry.videoId(player.getMediaItemAt(index)) ?: return
        val app = App.get(this)
        prefetcher.execute {
            runCatching {
                if (app.downloads.localUri(next) != null) return@runCatching
                val source = app.source(dev.primecd.ytm.sourceOf(next))
                val yt = when {
                    source == null -> next
                    source.key == "ym" && !app.yandex.hasPlus -> twinOf(app, source, next)
                    else -> null
                } ?: return@runCatching
                if (yt !in sabrFailed && app.downloads.localUri(yt) == null) app.sabrCache.get(yt)
            }.onFailure { android.util.Log.w("Playback", "prefetch $next", it) }
        }
    }

    private inner class Listener(private val player: ExoPlayer) : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) {
                val entry = metadata[i]
                if (entry is IcyInfo) entry.title?.takeIf { it.isNotBlank() }?.let { PlaybackEvents.icyTitle.value = it }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            PlaybackEvents.icyTitle.value = null
            PlaybackEvents.error.value = null
            retriedMediaId = null
            Spectrum.reset()
            prefetchNext(player)
        }

        /**
         * A track that "ended" well before its known length had its stream cut short: fetch it
         * again and carry on from where it stopped instead of moving on to the next one.
         */
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
            val item = old.mediaItem ?: return
            val expected = item.mediaMetadata.durationMs ?: return
            val stoppedAt = old.positionMs
            if (expected <= 0 || stoppedAt <= 0 || stoppedAt > expected - 15_000) return
            if (!QueueEntry.isYtm(item) || cutRetried == item.mediaId) return
            cutRetried = item.mediaId
            val app = App.get(this@PlaybackService)
            val id = QueueEntry.videoId(item) ?: return
            if (id.startsWith("ym.") && !app.yandex.hasPlus && app.twins.known(id) == null) return
            android.util.Log.w("Playback", "$id ended at $stoppedAt of $expected ms, fetching again")
            app.sabrCache.drop(app.twins.known(id) ?: id)
            player.seekTo(old.mediaItemIndex, stoppedAt)
            player.prepare()
            player.play()
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val rate = player.audioFormat?.sampleRate?.takeIf { it > 0 }
            if (rate != lastRate) applyOutput(player)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) Handler(mainLooper).postDelayed({ if (!player.isPlaying) Spectrum.reset() }, 300)
        }

        override fun onPlayerError(error: PlaybackException) {
            val item = player.currentMediaItem
            val httpCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            val chain = generateSequence<Throwable>(error) { it.cause }.toList()
            val sabrError = chain.firstOrNull { it is SabrUnavailable || it is dev.primecd.ytm.SabrStream.SabrException }
            val ownId = QueueEntry.videoId(item)
            // A Яндекс track playing as its YouTube twin fails over SABR under the twin's id.
            val videoId = ownId?.let { App.get(this@PlaybackService).twins.known(it) ?: it }
            if (sabrError != null && videoId != null && sabrFailed.add(videoId)) {
                android.util.Log.w("Playback", "SABR failed for $videoId, using direct URL", sabrError)
                PlaybackEvents.error.value = "SABR: ${sabrError.message?.removePrefix("SABR недоступен: ")}"
                val position = player.currentPosition
                player.prepare()
                player.seekTo(position)
                player.play()
                return
            }
            val poLimit = chain.any { it is PoTokenLimit }
            // A googlevideo URL that expired mid-track: drop it and resolve once more from the same spot.
            // A stream that broke mid-track (an expired link, a network hiccup) is opened once more
            // from the same spot before giving up on the track.
            val network = error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
            if (!poLimit && QueueEntry.isYtm(item) && (httpCode in setOf(403, 410) || network) && retriedMediaId != item?.mediaId) {
                retriedMediaId = item?.mediaId
                QueueEntry.videoId(item)?.let { App.get(this@PlaybackService).innerTube.invalidate(it) }
                val position = player.currentPosition
                player.prepare()
                player.seekTo(position)
                player.play()
                return
            }
            PlaybackEvents.error.value = describe(error)
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }
    }

    private fun describe(error: PlaybackException): String {
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is PoTokenLimit) return PoTokenLimit.MESSAGE
            if (cause is HttpDataSource.InvalidResponseCodeException) return "Сервер ответил ${cause.responseCode}"
            if (cause is java.io.IOException && cause.message?.startsWith("YouTube") == true) return cause.message!!
            if (cause is java.io.IOException && cause.message?.startsWith("Не удалось") == true) return cause.message!!
            cause = cause.cause
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Нет сети"
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "Формат не поддерживается устройством"
            else -> "Ошибка воспроизведения: ${error.errorCodeName}"
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        Sound.release()
        library?.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private fun renderers(context: Context) = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(Spectrum)))
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        }.setEnableDecoderFallback(true)
    }
}
