package dev.primecd.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Taps the PCM going to the AudioTrack 
 * and publishes log-spaced band levels in 0..1 at ~30 fps. No RECORD_AUDIO permission needed.
 */
@OptIn(UnstableApi::class)
object Spectrum : TeeAudioProcessor.AudioBufferSink {
    const val BANDS = 48
    private const val N = 2048
    /** Frames are published this many hops late, roughly matching the AudioTrack buffer. */
    private const val DELAY_FRAMES = 7

    private val _levels = MutableStateFlow(FloatArray(BANDS))
    val levels: StateFlow<FloatArray> = _levels
    const val WAVE = 256
    private val _wave = MutableStateFlow(FloatArray(WAVE))
    /** The last ~23 ms of the signal in -1..1, for the oscilloscope; published with [levels]. */
    val wave: StateFlow<FloatArray> = _wave

    private var sampleRate = 44100
    private var channels = 2
    private var pcm16 = true
    private val ring = FloatArray(N)
    private var ringPos = 0
    private var sinceHop = 0
    private val smooth = FloatArray(BANDS)
    private val pending = ArrayDeque<Pair<FloatArray, FloatArray>>()
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2 * PI * it / (N - 1))).toFloat() }
    private val re = FloatArray(N)
    private val im = FloatArray(N)

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) = synchronized(this) {
        sampleRate = sampleRateHz
        channels = channelCount.coerceAtLeast(1)
        pcm16 = encoding == C.ENCODING_PCM_16BIT
        pending.clear()
        sinceHop = 0
    }

    override fun handleBuffer(buffer: ByteBuffer) = synchronized(this) {
        if (!pcm16) return
        val b = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val hop = sampleRate / 30
        while (b.remaining() >= 2 * channels) {
            var sum = 0f
            for (c in 0 until channels) sum += b.short.toFloat()
            ring[ringPos] = sum / (channels * 32768f)
            ringPos = (ringPos + 1) % N
            if (++sinceHop >= hop) {
                sinceHop = 0
                pending.addLast(analyze() to snapshot())
                if (pending.size > DELAY_FRAMES) pending.removeFirst().let { (l, w) -> _wave.value = w; _levels.value = l }
            }
        }
    }

    /** Lets the UI fall back to silence when playback pauses. */
    fun reset() = synchronized(this) {
        pending.clear()
        smooth.fill(0f)
        _levels.value = FloatArray(BANDS)
        _wave.value = FloatArray(WAVE)
    }

    /** The newest [WAVE] samples, starting at a rising zero crossing so the scope holds still. */
    private fun snapshot(): FloatArray {
        val span = WAVE * 2
        var start = (ringPos - span + N) % N
        for (k in 0 until WAVE) {
            val a = ring[(start + k) % N]; val b = ring[(start + k + 1) % N]
            if (a <= 0f && b > 0f) { start = (start + k) % N; break }
        }
        return FloatArray(WAVE) { ring[(start + it) % N] }
    }

    private fun analyze(): FloatArray {
        for (i in 0 until N) {
            re[i] = ring[(ringPos + i) % N] * window[i]
            im[i] = 0f
        }
        fft(re, im)
        val out = FloatArray(BANDS)
        val minF = 40.0
        val maxF = minOf(16000.0, sampleRate / 2.0)
        val binHz = sampleRate.toDouble() / N
        for (band in 0 until BANDS) {
            val lo = minF * (maxF / minF).pow(band.toDouble() / BANDS)
            val hi = minF * (maxF / minF).pow((band + 1.0) / BANDS)
            val a = (lo / binHz).toInt().coerceIn(1, N / 2 - 1)
            val z = max(a + 1, (hi / binHz).toInt()).coerceAtMost(N / 2)
            var peak = 0f
            for (k in a until z) peak = max(peak, sqrt(re[k] * re[k] + im[k] * im[k]))
            // dB relative to a full-scale sine through the Hann window, mapped from -70..0 dB.
            val db = 20 * log10((peak / (N / 4f)).toDouble() + 1e-9)
            val v = ((db + 70) / 70).toFloat().coerceIn(0f, 1f)
            smooth[band] = if (v > smooth[band]) v else smooth[band] * 0.82f + v * 0.18f
            out[band] = smooth[band]
        }
        return out
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat()
            val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val xr = re[i + k + len / 2]; val xi = im[i + k + len / 2]
                    val vr = xr * cr - xi * ci
                    val vi = xr * ci + xi * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
