package dev.primecd.playback

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import dev.primecd.App
import dev.primecd.lyrics.LyricsRequest
import dev.primecd.lyrics.LyricsState
import dev.primecd.ytm.BrowseTarget
import dev.primecd.ytm.YtmItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NowPlaying(
    val mediaId: String,
    val title: String,
    val artist: String,
    val album: String,
    val artwork: String?,
    val durationMs: Long,
    val isRadio: Boolean,
    /** Played through the `ytm:` pipeline: YouTube, Яндекс or VK. */
    val isYtm: Boolean,
    val path: String?,
    /** Local album id, for album-wide custom covers. */
    val albumId: Long? = null,
)

/** A YouTube track proper, not one of Яндекс or VK. */
val NowPlaying.isYouTube get() = isYtm && !dev.primecd.ytm.isForeign(mediaId.removePrefix("ytm:"))

data class Progress(val positionMs: Long = 0, val durationMs: Long = 0, val bufferedMs: Long = 0)

/** Where the endless queue continues from. */
private sealed class WaveSource {
    data class Music(val target: BrowseTarget, val token: String) : WaveSource()
    /** A YouTube mix playlist, extended by asking for it from the queue's last track. */
    data class Mix(val playlistId: String) : WaveSource()
}

const val SLEEP_END_OF_TRACK = -1L
private const val FADE_MS = 8_000L

/** Fewer tracks than this from the YouTube Music radio means it is not offered here. */
private const val MIN_WAVE = 3

/**
 * App-wide face of the playback service: a MediaController plus the state the screens need.
 * Lives in the Application so the queue logic survives the activity being recreated.
 */
class PlayerHub(private val app: App) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing
    private val _buffering = MutableStateFlow(false)
    val buffering: StateFlow<Boolean> = _buffering
    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress
    private val _shuffle = MutableStateFlow(false)
    val shuffle: StateFlow<Boolean> = _shuffle
    private val _repeat = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeat: StateFlow<Int> = _repeat
    private val _queue = MutableStateFlow<List<MediaItem>>(emptyList())
    val queue: StateFlow<List<MediaItem>> = _queue
    private val _index = MutableStateFlow(0)
    val index: StateFlow<Int> = _index
    private val _lyrics = MutableStateFlow<LyricsState>(LyricsState.Unavailable)
    val lyrics: StateFlow<LyricsState> = _lyrics
    /** Per-track shift of synced lyrics, for versions whose timing differs (a video intro). */
    private val _lyricsOffset = MutableStateFlow(0L)
    val lyricsOffset: StateFlow<Long> = _lyricsOffset

    /** The lyrics line by line in the chosen language, or null. */
    private val _translation = MutableStateFlow<List<String>?>(null)
    val translation: StateFlow<List<String>?> = _translation
    private val translator by lazy { dev.primecd.lyrics.Translator(app.http) }

    fun shiftLyrics(deltaMs: Long) { _lyricsOffset.value = (_lyricsOffset.value + deltaMs).coerceIn(-30_000, 30_000) }

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    private var wave: WaveSource? = null
    /** The "звук с YouTube" note for Яндекс without Плюс is said once per launch. */
    private var ymNoted = false
    private var waveLoading = false
    private val waveTokens = mutableSetOf<String>()
    private var lyricsJob: Job? = null
    private var ticker: Job? = null

    init {
        // A cover picked by hand shows at once: in the player, and in the notification.
        scope.launch {
            var first = true
            app.covers.version.collect {
                if (first) { first = false; return@collect }
                controller?.let { c -> sync(c); refreshArtwork(c) }
            }
        }
        // Playback errors also go to the snackbar: the player's own line is cleared on the next track.
        scope.launch { PlaybackEvents.error.collect { message -> if (message != null) _status.value = message } }
        scope.launch {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            kotlinx.coroutines.flow.combine(lyrics, app.settings.translateTo.flow) { l, lang -> l to lang }.collectLatest { (l, lang) ->
                _translation.value = null
                val lines = when (l) {
                    is LyricsState.Synced -> l.lines.map { it.text }
                    is LyricsState.Plain -> l.lines
                    else -> return@collectLatest
                }
                if (lang.isEmpty() || lines.isEmpty()) return@collectLatest
                val key = _now.value?.mediaId ?: return@collectLatest
                _translation.value = withContext(Dispatchers.IO) { translator.translate(key, lines, lang) }
            }
        }
        // The home-screen widget follows the player.
        scope.launch {
            kotlinx.coroutines.flow.combine(now, playing) { n, p -> n to p }.collect { (n, p) ->
                runCatching { dev.primecd.ui.NowWidget.update(app, n, p) }
            }
        }
        app.lastFm.follow(scope, now, playing) { n -> if (n.isYouTube) cleanVideoTitle(n.title, n.artist) else n.title to n.artist }
    }

    fun connect() {
        if (controller != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(listener)
            sync(c)
            pending.forEach { it(c) }
            pending.clear()
        }, MoreExecutors.directExecutor())
    }

    private fun withController(block: (MediaController) -> Unit) {
        val c = controller
        if (c != null) block(c) else { pending += block; connect() }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            sync(player)
        }
    }

    private fun sync(p: Player) {
        _playing.value = p.isPlaying
        _buffering.value = p.playbackState == Player.STATE_BUFFERING
        _shuffle.value = p.shuffleModeEnabled
        _repeat.value = p.repeatMode
        _index.value = p.currentMediaItemIndex
        _queue.value = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) }
        val item = p.currentMediaItem
        val prev = _now.value
        _now.value = item?.let { describe(it, p.mediaMetadata) }
        if (item != null && prev?.mediaId != item.mediaId) onTrackChanged(p)
        updateProgress(p)
        if (p.isPlaying && ticker?.isActive != true) {
            ticker = scope.launch {
                while (isActive) {
                    controller?.let(::updateProgress)
                    delay(100)
                }
            }
        } else if (!p.isPlaying) ticker?.cancel()
    }

    private fun updateProgress(p: Player) {
        val duration = p.duration.takeIf { it > 0 } ?: _now.value?.durationMs ?: 0
        _progress.value = Progress(p.currentPosition.coerceAtLeast(0), duration, p.bufferedPosition)
    }

    private fun describe(item: MediaItem, live: MediaMetadata): NowPlaying {
        val m = item.mediaMetadata
        return NowPlaying(
            mediaId = item.mediaId,
            title = (m.title ?: live.title)?.toString() ?: "",
            artist = (m.artist ?: live.artist)?.toString() ?: "",
            album = m.albumTitle?.toString() ?: "",
            artwork = (app.covers.find(item.mediaId, m.extras?.getLong(QueueEntry.EXTRA_ALBUM_ID)?.takeIf { it != 0L }) ?: m.artworkUri)?.toString(),
            durationMs = m.durationMs ?: 0,
            isRadio = QueueEntry.isRadio(item),
            isYtm = QueueEntry.isYtm(item),
            path = m.extras?.getString(QueueEntry.EXTRA_PATH),
            albumId = m.extras?.getLong(QueueEntry.EXTRA_ALBUM_ID)?.takeIf { it != 0L },
        )
    }

    private fun onTrackChanged(p: Player) {
        val now = _now.value ?: return
        if (sleepAfterTrack && sleepArmed) {
            sleepAfterTrack = false
            _sleep.value = null
            p.pause()
            p.seekTo(0)
            _status.value = "Таймер сна: музыка остановлена"
        }
        sleepArmed = true
        lyricsJob?.cancel()
        _lyricsOffset.value = 0
        if (now.isRadio) {
            _lyrics.value = LyricsState.Unavailable
        } else {
            _lyrics.value = LyricsState.Loading
            val (title, artist) = if (now.isYouTube) cleanVideoTitle(now.title, now.artist) else now.title to now.artist
            val req = LyricsRequest(now.mediaId, title, artist, now.album, now.durationMs.takeIf { it > 0 }, now.path)
            lyricsJob = scope.launch {
                _lyrics.value = withContext(Dispatchers.IO) { app.lyrics.load(req) }
            }
        }
        if (now.isYtm) {
            val id = now.mediaId.removePrefix("ytm:")
            if (now.isYouTube) seedPrefs.edit().putString("last", id).apply()
            else if (id.startsWith("ym.") && !app.yandex.hasPlus && !ymNoted) {
                ymNoted = true
                _status.value = "Без Яндекс Плюса звук треков берётся с YouTube — играют целиком"
            }
            val thumb = now.artwork?.takeIf { it.startsWith("https://") } ?: if (now.isYouTube) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else null
            val track = dev.primecd.ytm.YtTrack(id, now.title, now.artist, now.durationMs.takeIf { it > 0 }, thumb)
            // A link opened without the network has no real title yet: it would name a whole shelf of recommendations.
            if (!track.title.startsWith(dev.primecd.ytm.InnerTube.UNTITLED))
                scope.launch(Dispatchers.IO) { app.history.record(track); app.playLog.add(track) }
        }
        maybeContinueWave(p)
    }

    // --- Commands -------------------------------------------------------------------------

    fun play(items: List<MediaItem>, start: Int = 0) {
        wave = null
        waveTokens.clear()
        startQueue(items, start)
    }

    private fun startQueue(items: List<MediaItem>, start: Int) {
        if (items.isEmpty()) return
        _status.value = null
        withController { c ->
            c.setMediaItems(items, start.coerceIn(0, items.size - 1), 0)
            c.prepare()
            c.play()
        }
    }

    fun playYtm(items: List<YtmItem>, start: Int) {
        val tracks = items.filterIsInstance<YtmItem.Track>()
        val picked = items.getOrNull(start) as? YtmItem.Track ?: return
        play(tracks.map { QueueEntry.ytm(it.track) }, tracks.indexOf(picked))
    }

    /**
     * Starts "Моя волна" from a track: the YouTube Music radio for it, continued endlessly
     * from the `next` endpoint as the queue runs out. Where that radio is empty for guests
     * (regions without YouTube Music) the YouTube mix of the track takes its place.
     * A seed that is already playing keeps playing; only what follows it is replaced.
     */
    fun startWave(target: BrowseTarget) {
        _status.value = "Загружаю «Мою волну»…"
        val seed = (target as? BrowseTarget.Watch)?.videoId
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val page = runCatching { app.catalog.page(target) }
                    val tracks = page.getOrNull()?.shelves.orEmpty().flatMap { it.items }.filterIsInstance<YtmItem.Track>()
                    val token = page.getOrNull()?.shelves?.firstNotNullOfOrNull { it.continuation }
                    if (tracks.size >= MIN_WAVE || seed == null) {
                        tracks to token?.let { WaveSource.Music(target, it) }
                    } else {
                        val mix = "RD$seed"
                        (tracks + app.innerTube.youtubeMix(seed, mix)) to WaveSource.Mix(mix)
                    }
                }
            }
            result.onSuccess { (found, source) ->
                val tracks = found.distinctBy { it.track.videoId }
                    .filter { it.track.videoId == seed || !app.dislikes.blocks(it.track) }
                    .map { QueueEntry.ytm(it.track) }
                if (tracks.isEmpty()) {
                    _status.value = "«Моя волна» не вернула треки"
                    return@onSuccess
                }
                waveTokens.clear()
                wave = source
                val next = tracks.getOrNull(1)?.mediaMetadata?.title
                _status.value = "«Моя волна»: ${tracks.size} треков" + (next?.let { " · дальше «$it»" } ?: "")
                withController { c ->
                    val current = c.currentMediaItem
                    if (current != null && current.mediaId == tracks.first().mediaId) {
                        val index = c.currentMediaItemIndex
                        c.removeMediaItems(index + 1, c.mediaItemCount)
                        c.removeMediaItems(0, index)
                        c.addMediaItems(tracks.drop(1))
                        if (!c.isPlaying) c.play()
                    } else {
                        c.setMediaItems(tracks, 0, 0)
                        c.prepare()
                        c.play()
                    }
                    maybeContinueWave(c)
                }
            }.onFailure { _status.value = it.message ?: "«Моя волна» недоступна" }
        }
    }

    private fun maybeContinueWave(p: Player) {
        val source = wave ?: return
        if (waveLoading || p.mediaItemCount - p.currentMediaItemIndex > 3) return
        val lastVideo = QueueEntry.videoId(p.getMediaItemAt(p.mediaItemCount - 1)) ?: return
        waveLoading = true
        if (source is WaveSource.Music) waveTokens += source.token
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    when (source) {
                        is WaveSource.Music -> {
                            val page = app.catalog.page(source.target, source.token)
                            val next = page.shelves.firstNotNullOfOrNull { it.continuation }
                                ?.takeIf { it !in waveTokens }?.let { WaveSource.Music(source.target, it) }
                            val tracks = page.shelves.flatMap { it.items }.filterIsInstance<YtmItem.Track>()
                            if (tracks.isEmpty() && source.target is BrowseTarget.Watch) {
                                // The radio ran dry: carry on with the YouTube mix of the last track.
                                val mix = "RD$lastVideo"
                                app.innerTube.youtubeMix(lastVideo, mix) to WaveSource.Mix(mix)
                            } else tracks to next
                        }
                        is WaveSource.Mix -> app.innerTube.youtubeMix(lastVideo, source.playlistId) to source
                    }
                }
            }
            waveLoading = false
            result.onSuccess { (tracks, next) ->
                val c = controller ?: return@onSuccess
                val known = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toSet()
                val fresh = tracks.filterNot { app.dislikes.blocks(it.track) }
                    .map { QueueEntry.ytm(it.track) }.filter { it.mediaId !in known }.distinctBy { it.mediaId }
                c.addMediaItems(fresh)
                wave = if (fresh.isEmpty() && next is WaveSource.Mix) null else next
                if (fresh.isEmpty() && wave == null) _status.value = "Новых треков в продолжении «Моей волны» нет"
            }.onFailure { _status.value = "Продолжение «Моей волны» недоступно" }
        }
    }

    /** The last YouTube track played, kept across launches as a seed for "Моя волна". */
    private val seedPrefs = app.getSharedPreferences("wave", android.content.Context.MODE_PRIVATE)

    /**
     * "Моя волна" from whatever there is: the playing YouTube track, else the last one
     * played, else [fallbackSeed] (e.g. the first track on screen), else today's first hit.
     */
    fun startWaveAnywhere(fallbackSeed: String?) {
        val playing = _now.value?.takeIf { it.isYouTube }?.mediaId?.removePrefix("ytm:")
        val seed = playing ?: seedPrefs.getString("last", null) ?: fallbackSeed
        if (seed != null) { startWave(dev.primecd.ytm.waveTarget(seed, null)); return }
        _status.value = "Загружаю «Мою волну»…"
        scope.launch {
            val hit = withContext(Dispatchers.IO) { app.innerTube.anyHitVideoId() }
            if (hit != null) startWave(dev.primecd.ytm.waveTarget(hit, null))
            else _status.value = "Найди и включи трек: «Моя волна» продолжит его похожими"
        }
    }

    fun toggle() = withController { if (it.isPlaying) it.pause() else { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    fun next() = withController { it.seekToNextMediaItem() }
    fun previous() = withController { it.seekToPrevious() }
    fun seekTo(ms: Long) = withController { it.seekTo(ms) }
    fun seekBy(ms: Long) = withController { it.seekTo((it.currentPosition + ms).coerceAtLeast(0)) }
    fun skipTo(index: Int) = withController { it.seekToDefaultPosition(index); it.play() }
    fun toggleShuffle() = withController { it.shuffleModeEnabled = !it.shuffleModeEnabled }
    fun cycleRepeat() = withController {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Pushes a changed cover into the queue's metadata, so the notification picks it up. */
    private fun refreshArtwork(c: MediaController) {
        for (i in 0 until c.mediaItemCount) {
            val item = c.getMediaItemAt(i)
            val meta = item.mediaMetadata
            val albumId = meta.extras?.getLong(QueueEntry.EXTRA_ALBUM_ID)?.takeIf { it != 0L }
            val custom = app.covers.find(item.mediaId, albumId) ?: continue
            if (meta.artworkUri == custom) continue
            c.replaceMediaItem(i, item.buildUpon().setMediaMetadata(meta.buildUpon().setArtworkUri(custom).build()).build())
        }
    }

    // --- Sleep timer ----------------------------------------------------------------------

    /** When the music stops: a time, or [SLEEP_END_OF_TRACK]; null when off. */
    private val _sleep = MutableStateFlow<Long?>(null)
    val sleep: StateFlow<Long?> = _sleep
    private var sleepJob: Job? = null
    private var sleepAfterTrack = false
    /** Set once the current track has started, so the timer stops at the next change, not this one. */
    private var sleepArmed = false

    fun sleepIn(minutes: Int) {
        cancelSleep()
        val at = System.currentTimeMillis() + minutes * 60_000L
        _sleep.value = at
        sleepJob = scope.launch {
            delay((at - System.currentTimeMillis() - FADE_MS).coerceAtLeast(0))
            // Fade out over the last seconds rather than cutting off.
            val steps = 40
            for (i in 1..steps) {
                Sound.sleepGain.value = 1f - i.toFloat() / steps
                delay(FADE_MS / steps)
            }
            controller?.pause()
            Sound.sleepGain.value = 1f
            _sleep.value = null
            _status.value = "Таймер сна: музыка остановлена"
        }
        _status.value = "Музыка остановится через $minutes мин"
    }

    fun sleepAtEndOfTrack() {
        cancelSleep()
        sleepAfterTrack = true
        sleepArmed = false
        _sleep.value = SLEEP_END_OF_TRACK
        // The current track is already playing: arm at once so the next change stops.
        sleepArmed = true
        _status.value = "Музыка остановится после этого трека"
    }

    fun cancelSleep() {
        sleepJob?.cancel()
        sleepJob = null
        sleepAfterTrack = false
        Sound.sleepGain.value = 1f
        _sleep.value = null
    }

    fun say(message: String) { _status.value = message }

    fun clearStatus() { _status.value = null }
}

/**
 * YouTube video titles carry noise that lrclib does not: "Artist - Song (Official Video) ft. X".
 * Returns the bare song title and the artist (taken from the title when the channel is not one).
 */
internal fun cleanVideoTitle(title: String, channel: String): Pair<String, String> {
    var t = title
    var artist = channel.removeSuffix(" - Topic").removeSuffix("VEVO")
    val dash = Regex("""\s[-–—]\s""").find(t)
    if (dash != null) {
        val left = t.substring(0, dash.range.first).trim()
        val right = t.substring(dash.range.last + 1).trim()
        if (right.isNotEmpty()) {
            if (left.filterNot { it == 32.toChar() }.contains(artist.filterNot { it == 32.toChar() }, ignoreCase = true) || artist.isBlank() || artist.contains("YouTube")) artist = left
            t = right
        }
    }
    t = t.replace(Regex("""\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|remaster|hd|4k|mv|clip|live)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
    t = t.replace(Regex("""\s+(ft\.?|feat\.?|featuring)\s.*$""", RegexOption.IGNORE_CASE), "")
    return t.trim().ifEmpty { title } to artist.trim()
}
