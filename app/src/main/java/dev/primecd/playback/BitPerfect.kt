package dev.primecd.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * The Android counterpart of WASAPI Exclusive: on Android 14+ a USB DAC can be opened with
 * a bit-perfect mixer, so the stream reaches it untouched at its own sample rate.
 */
object BitPerfect {
    val supported get() = Build.VERSION.SDK_INT >= 34

    /** Applies the wanted state for a track at [sampleRate] Hz and says what happened. */
    fun apply(context: Context, enabled: Boolean, sampleRate: Int?): String {
        if (!supported) return "Нужен Android 14 или новее"
        return apply34(context, enabled, sampleRate)
    }

    @RequiresApi(34)
    private fun apply34(context: Context, enabled: Boolean, sampleRate: Int?): String {
        val am = context.getSystemService(AudioManager::class.java)
        val device = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        } ?: return "USB-ЦАП не подключён"
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val name = device.productName?.toString()?.ifBlank { null } ?: "USB-ЦАП"
        if (!enabled) {
            runCatching { am.clearPreferredMixerAttributes(attributes, device) }
            return "$name · общий микшер"
        }
        val perfect = am.getSupportedMixerAttributes(device).filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        if (perfect.isEmpty()) return "$name не поддерживает bit-perfect"
        val rate = sampleRate ?: return "$name · ждёт трек"
        val match = perfect.firstOrNull { it.format.sampleRate == rate && it.format.encoding == AudioFormat.ENCODING_PCM_16BIT }
            ?: perfect.firstOrNull { it.format.sampleRate == rate }
        if (match == null) {
            runCatching { am.clearPreferredMixerAttributes(attributes, device) }
            return "$name: нет bit-perfect для ${rate / 1000.0} кГц, играет через микшер"
        }
        val ok = runCatching { am.setPreferredMixerAttributes(attributes, device, match) }.getOrDefault(false)
        val bits = when (match.format.encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> "16"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24"
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> "32"
            else -> "?"
        }
        return if (ok) "Bit-perfect · $name · $bits бит / ${rate / 1000.0} кГц" else "$name отказал в bit-perfect"
    }
}
