package dev.primecd

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Covers the user picks by hand, for a single track (any source) or a whole local album.
 * Kept in the app's private storage as JPEGs; a track's own cover wins over its album's.
 */
class CoverStore(context: Context) {
    private val resolver = context.contentResolver
    private val dir = File(context.filesDir, "covers").apply { mkdirs() }

    /** Bumps on every change so screens and the player refresh. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    fun trackKey(mediaId: String) = "t-" + hash(mediaId)
    fun albumKey(albumId: Long) = "a-$albumId"

    /** The custom cover for a track, else for its local album, else null. */
    fun find(mediaId: String?, albumId: Long? = null): Uri? {
        mediaId?.let { file(trackKey(it))?.let { f -> return Uri.fromFile(f) } }
        albumId?.let { file(albumKey(it))?.let { f -> return Uri.fromFile(f) } }
        return null
    }

    fun has(key: String) = file(key) != null

    /** Saves [image] (a picked picture) as the cover for [key], scaled to at most 1000 px. */
    suspend fun set(key: String, image: Uri) = withContext(Dispatchers.IO) {
        val bitmap = decode(image) ?: throw IllegalArgumentException("Не удалось открыть картинку")
        clear(key, bump = false)
        // A new name each time, so image caches keyed by path load the new picture.
        val out = File(dir, "$key-${System.currentTimeMillis()}.jpg")
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        _version.value++
    }

    fun clear(key: String, bump: Boolean = true) {
        dir.listFiles { f -> f.name.startsWith("$key-") }?.forEach { it.delete() }
        if (bump) _version.value++
    }

    private fun file(key: String): File? =
        dir.listFiles { f -> f.name.startsWith("$key-") }?.maxByOrNull { it.name }

    private fun decode(uri: Uri): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > MAX_SIDE) {
                    val k = MAX_SIDE.toFloat() / longest
                    decoder.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
    }.getOrNull()

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }.take(20)

    companion object {
        private const val MAX_SIDE = 1000
    }
}
