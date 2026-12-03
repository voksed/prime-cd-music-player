package dev.primecd.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * googlevideo stalls open-ended `Range: bytes=N-` requests, so stream audio from it in
 * bounded pieces (256 KiB pages over HTTP Range).
 * Other hosts pass straight through.
 */
@OptIn(UnstableApi::class)
class ChunkedDataSource(private val upstream: DataSource) : DataSource {

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ChunkedDataSource(upstream.createDataSource())
    }

    private var spec: DataSpec? = null
    private var chunked = false
    private var position = 0L
    /** Absolute end offset (exclusive) of what the caller asked for, once known. */
    private var limit = C.LENGTH_UNSET.toLong()
    private var chunkEnd = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        chunked = dataSpec.uri.host?.endsWith(".googlevideo.com") == true
        if (!chunked) return upstream.open(dataSpec)
        position = dataSpec.position
        limit = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.position + dataSpec.length else C.LENGTH_UNSET.toLong()
        openChunk()
        return if (limit != C.LENGTH_UNSET.toLong()) limit - dataSpec.position else C.LENGTH_UNSET.toLong()
    }

    private fun openChunk() {
        val s = spec!!
        var length = CHUNK
        if (limit != C.LENGTH_UNSET.toLong()) length = minOf(length, limit - position)
        val opened = try {
            upstream.open(s.buildUpon().setPosition(position).setLength(length).build())
        } catch (e: androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 && position >= PoTokenLimit.BYTES) throw PoTokenLimit(e)
            throw e
        }
        chunkEnd = position + if (opened != C.LENGTH_UNSET.toLong()) opened else length
        if (limit == C.LENGTH_UNSET.toLong()) totalFromHeaders()?.let { limit = it }
    }

    /** Total size from `Content-Range: bytes a-b/total`. */
    private fun totalFromHeaders(): Long? {
        val header = upstream.responseHeaders.entries
            .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }?.value?.firstOrNull() ?: return null
        return header.substringAfterLast('/', "").toLongOrNull()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!chunked) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        while (true) {
            val n = upstream.read(buffer, offset, length)
            if (n != C.RESULT_END_OF_INPUT) {
                position += n
                return n
            }
            upstream.close()
            val done = (limit != C.LENGTH_UNSET.toLong() && position >= limit) || position < chunkEnd
            if (done) return C.RESULT_END_OF_INPUT
            openChunk()
        }
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        spec = null
        upstream.close()
    }

    companion object {
        private const val CHUNK = 512L * 1024
    }
}

/**
 * googlevideo serves only the first MiB of a file to requests without a PO token on networks
 * where YouTube enforces it; every later range is refused with 403, whatever the URL's age.
 */
class PoTokenLimit(cause: Throwable? = null) : java.io.IOException(MESSAGE, cause) {
    companion object {
        const val BYTES = 1L shl 20
        const val MESSAGE = "YouTube с этой сети отдаёт без PO-токена только первую минуту трека"
    }
}
