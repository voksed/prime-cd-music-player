package dev.primecd.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import dev.primecd.ytm.SabrStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.TreeMap
import java.util.concurrent.Executors

/**
 * A YouTube track being fetched over SABR into a cache file. Segments land at their byte
 * offsets, so the file grows into the original WebM/MP4; readers wait for the bytes they need.
 */
class SabrFile(val videoId: String, val file: File, val length: Long, val mime: String) {
    private val lock = Object()
    /** Received byte ranges, start → end (exclusive), merged. */
    private val ranges = TreeMap<Long, Long>()
    @Volatile var error: IOException? = null
        private set
    @Volatile var complete = false
        private set
    @Volatile var cancelled = false

    internal fun received(offset: Long, count: Int) = synchronized(lock) {
        var start = offset
        var end = offset + count
        ranges.floorEntry(start)?.let { if (it.value >= start) { start = it.key; end = maxOf(end, it.value) } }
        while (true) {
            val next = ranges.ceilingEntry(start + 1) ?: break
            if (next.key > end) break
            end = maxOf(end, next.value)
            ranges.remove(next.key)
        }
        ranges[start] = end
        lock.notifyAll()
    }

    /** Bytes [0, n) are all on disk. */
    private fun coveredFromStart(): Long = ranges.firstEntry()?.takeIf { it.key == 0L }?.value ?: 0L

    internal fun finish(failure: IOException?) = synchronized(lock) {
        val missing = failure == null && length > 0 && coveredFromStart() < length
        when {
            failure != null -> error = failure
            missing -> error = SabrStream.SabrException("SABR: файл пришёл не целиком (${coveredFromStart()} из $length)")
            else -> complete = true
        }
        lock.notifyAll()
    }

    /** Waits until the byte at [position] is on disk; returns how many bytes are readable from there. */
    fun awaitAvailable(position: Long, timeoutMs: Long = 45_000): Long {
        synchronized(lock) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            ranges.floorEntry(position)?.let { if (it.value > position) return it.value - position }
            if (complete) return if (position >= length) 0 else throw SabrStream.SabrException("SABR: нет байтов на позиции $position")
            error?.let { throw it }
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw SabrStream.SabrException("SABR: поток не успевает")
            lock.wait(left)
        }
        }
    }
}

/** Keeps the last few tracks fetched over SABR; one download per track at a time. */
class SabrCache(private val dir: File, private val stream: SabrStream) {
    private val files = LinkedHashMap<String, SabrFile>()
    private val pool = Executors.newFixedThreadPool(2)

    /** Starts (or reuses) the fetch of [videoId]; blocks only for the player request. */
    fun get(videoId: String): SabrFile {
        synchronized(files) {
            files[videoId]?.takeIf { it.error == null && !it.cancelled }?.let {
                files.remove(videoId); files[videoId] = it
                return it
            }
        }
        val info = stream.open(videoId)
        dir.mkdirs()
        val target = File(dir, "$videoId.${if (info.format.mime.endsWith("webm")) "webm" else "m4a"}")
        target.delete()
        val sabrFile = SabrFile(videoId, target, info.format.contentLength, info.format.mime)
        synchronized(files) {
            files[videoId] = sabrFile
            while (files.size > KEEP) {
                val eldest = files.entries.first()
                eldest.value.cancelled = true
                eldest.value.file.delete()
                files.remove(eldest.key)
            }
        }
        pool.execute {
            val failure = try {
                RandomAccessFile(target, "rw").use { raf ->
                    if (sabrFile.length > 0) raf.setLength(sabrFile.length)
                    stream.fetch(info, { sabrFile.cancelled }) { offset, bytes, count ->
                        synchronized(raf) {
                            raf.seek(offset)
                            raf.write(bytes, 0, count)
                        }
                        sabrFile.received(offset, count)
                    }
                }
                null
            } catch (e: IOException) {
                e
            } catch (e: Exception) {
                IOException(e.message ?: "SABR: ошибка", e)
            }
            sabrFile.finish(failure)
        }
        return sabrFile
    }

    /** Forgets [videoId]'s file, so the next play fetches it anew. */
    fun drop(videoId: String) = synchronized(files) {
        files.remove(videoId)?.let { it.cancelled = true; it.file.delete() }
    }

    companion object {
        private const val KEEP = 4
    }
}

/** Thrown when SABR cannot start for a track, so the player can fall back. */
class SabrUnavailable(cause: Throwable) : IOException("SABR недоступен: ${cause.message}", cause)

/** Plays `sabr://<videoId>` from the [SabrCache] file while it downloads. */
@OptIn(UnstableApi::class)
class SabrDataSource(private val cache: SabrCache) : BaseDataSource(true) {
    private var file: SabrFile? = null
    private var raf: RandomAccessFile? = null
    private var position = 0L
    private var remaining = 0L
    private var uri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val f = try {
            cache.get(dataSpec.uri.host ?: throw IOException("нет id"))
        } catch (e: IOException) {
            throw SabrUnavailable(e)
        } catch (e: Exception) {
            throw SabrUnavailable(e)
        }
        file = f
        // Wait for the first byte so a failed start surfaces here, before playback.
        f.awaitAvailable(dataSpec.position, 60_000)
        raf = RandomAccessFile(f.file, "r")
        position = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length
        else if (f.length > 0) f.length - position else C.LENGTH_UNSET.toLong()
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val f = file ?: return C.RESULT_END_OF_INPUT
        val available = f.awaitAvailable(position)
        if (available == 0L) return C.RESULT_END_OF_INPUT
        var want = minOf(length.toLong(), available)
        if (remaining != C.LENGTH_UNSET.toLong()) want = minOf(want, remaining)
        val r = raf ?: return C.RESULT_END_OF_INPUT
        r.seek(position)
        val n = r.read(buffer, offset, want.toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        position += n
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        raf?.close()
        raf = null
        if (file != null) {
            file = null
            transferEnded()
        }
    }

    class Factory(private val cache: SabrCache) : DataSource.Factory {
        override fun createDataSource(): DataSource = SabrDataSource(cache)
    }
}

/** Sends `sabr://` to [sabr] and everything else to [other]. */
@OptIn(UnstableApi::class)
class SchemeRoutingDataSource(private val sabr: DataSource, private val other: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        sabr.addTransferListener(transferListener)
        other.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val target = if (dataSpec.uri.scheme == "sabr") sabr else other
        current = target
        return target.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = current!!.read(buffer, offset, length)
    override fun getUri(): Uri? = current?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
    override fun close() { current?.close(); current = null }

    class Factory(private val sabr: DataSource.Factory, private val other: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = SchemeRoutingDataSource(sabr.createDataSource(), other.createDataSource())
    }
}
