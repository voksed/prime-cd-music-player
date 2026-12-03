package dev.primecd.playback

import android.media.audiofx.Equalizer
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import dev.primecd.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/** What the device equalizer offers: band centres, the level range and its presets. */
data class EqInfo(
    val centersHz: List<Int>,
    val minMb: Int,
    val maxMb: Int,
    /** Preset name → band levels in millibels. */
    val presets: Map<String, List<Int>>,
)

/**
 * Everything between the decoder and the speaker that the settings control: the equalizer,
 * loudness normalisation, fades between tracks, speed and silence skipping.
 * The player's volume is owned here: normalisation × crossfade × the sleep timer's fade.
 */
object Sound {
    /** YouTube's loudness figure per videoId, dB above its reference; from the player responses. */
    private val loudness = ConcurrentHashMap<String, Float>()
    private val _eq = MutableStateFlow<EqInfo?>(null)
    val eq: StateFlow<EqInfo?> = _eq
    /** The sleep timer's fade-out, 0..1. */
    val sleepGain = MutableStateFlow(1f)

    fun noteLoudness(videoId: String, root: JSONObject) {
        val db = (root.optJSONObject("playerConfig")?.optJSONObject("audioConfig")?.opt("loudnessDb") as? Number)?.toFloat()
            ?: (root.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats")?.let { formats ->
                (0 until formats.length()).mapNotNull { formats.optJSONObject(it) }
                    .firstOrNull { it.optString("mimeType").startsWith("audio/") && it.has("loudnessDb") }
                    ?.optDouble("loudnessDb")?.toFloat()
            })
        if (db != null && !db.isNaN()) loudness[videoId] = db
    }

    /** Only turns loud tracks down: the volume can't go above 1, and boosting would clip. */
    fun normGain(videoId: String?): Float {
        val db = videoId?.let { loudness[it] } ?: return 1f
        return if (db <= 0f) 1f else 10f.pow(-db / 20f).coerceIn(0.2f, 1f)
    }

    private var equalizer: Equalizer? = null
    private var eqSession = 0

    /** Attaches the controls to [player] for as long as [scope] lives. */
    @OptIn(UnstableApi::class)
    fun attach(player: ExoPlayer, settings: Settings, scope: CoroutineScope) {
        scope.launch {
            combine(settings.speed.flow, settings.skipSilence.flow) { s, k -> s to k }.collect { (speed, skip) ->
                player.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2f))
                player.skipSilenceEnabled = skip
            }
        }
        scope.launch {
            combine(settings.eqOn.flow, settings.eqBands.flow, settings.bitPerfect) { on, bands, bp -> Triple(on, bands, bp) }
                .collect { (on, bands, bitPerfect) -> applyEq(player.audioSessionId, on && !bitPerfect, bands) }
        }
        var fadeIn = false
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                fadeIn = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                applyEq(audioSessionId, settings.eqOn.value && !settings.bitPerfect.value, settings.eqBands.value)
            }
        })
        scope.volumeLoop(player, settings) { fadeIn }
    }

    private fun CoroutineScope.volumeLoop(player: ExoPlayer, settings: Settings, fadeIn: () -> Boolean): Job = launch {
        var last = -1f
        while (isActive) {
            val id = QueueEntry.videoId(player.currentMediaItem)
            var gain = if (settings.normalize.value) normGain(id) else 1f
            val cf = (settings.crossfade.value * 1000).toLong()
            if (cf > 0 && player.isPlaying) {
                val pos = player.currentPosition
                val dur = player.duration
                val next = player.hasNextMediaItem() || player.repeatMode == Player.REPEAT_MODE_ONE
                if (fadeIn() && pos < cf) gain *= (pos.toFloat() / cf).coerceIn(0.05f, 1f)
                if (next && dur > cf * 2 && dur - pos < cf) gain *= ((dur - pos).toFloat() / cf).coerceIn(0f, 1f)
            }
            gain *= sleepGain.value
            if (kotlin.math.abs(gain - last) > 0.004f) { player.volume = gain; last = gain }
            delay(if (player.isPlaying) 80 else 400)
        }
    }

    private fun applyEq(session: Int, on: Boolean, bands: String) {
        if (session == 0) return
        runCatching {
            if (equalizer == null || eqSession != session) {
                equalizer?.release()
                equalizer = Equalizer(0, session)
                eqSession = session
                _eq.value = describe(equalizer!!)
            }
            val e = equalizer!!
            val levels = parseBands(bands)
            for (b in 0 until e.numberOfBands) e.setBandLevel(b.toShort(), (levels.getOrNull(b) ?: 0).toShort())
            e.enabled = on
        }.onFailure { android.util.Log.w("Sound", "equalizer", it) }
    }

    private fun describe(e: Equalizer): EqInfo {
        val n = e.numberOfBands.toInt()
        val range = e.bandLevelRange
        val presets = linkedMapOf("Ровно" to List(n) { 0 })
        for (p in 0 until e.numberOfPresets) {
            runCatching {
                e.usePreset(p.toShort())
                presets[e.getPresetName(p.toShort())] = (0 until n).map { e.getBandLevel(it.toShort()).toInt() }
            }
        }
        return EqInfo((0 until n).map { e.getCenterFreq(it.toShort()) / 1000 }, range[0].toInt(), range[1].toInt(), presets)
    }

    fun parseBands(s: String): List<Int> = s.split(',').mapNotNull { it.trim().toIntOrNull() }

    fun release() {
        equalizer?.release()
        equalizer = null
        eqSession = 0
    }
}
