package com.hippo.ehviewer.library.videothumb

import androidx.annotation.Keep
import java.util.concurrent.Executors
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** A synchronous AVIO callback bridges to the same cancellable range reader as the fast indexes. */
@Keep
internal class FfmpegThumbnail(private val cache: BlockCache) : AutoCloseable {
    private var handle = 0L
    private lateinit var job: Job
    private var remaining = 6 * 1024 * 1024
    private var readsLeft = 96

    private fun readAt(position: Long, data: ByteArray): Int {
        if (readsLeft-- <= 0 || remaining <= 0) return -1
        val bytes = runBlocking(job) { cache.exact(position, minOf(data.size, remaining)) }
        bytes.copyInto(data)
        cache.release(bytes)
        remaining -= bytes.size
        return bytes.size
    }

    suspend fun fetch(lease: ByteBudget.Lease): Boolean = withContext(probes) {
        job = coroutineContext.job
        if (handle == 0L) {
            val header = cache.bytes(0, AVI_HEADER_BYTES)
            val sequential = deferAviIndex(header)
            cache.release(header)
            handle = open(if (sequential) -1L else cache.size)
        }
        if (handle == 0L) return@withContext false
        val size = nextPacket(handle)
        if (size > 0) lease.reserve(size.toLong())
        size > 0
    }

    fun decode(edge: Int): IntArray? = decodePacket(handle, edge)

    fun decode(frame: EncodedKeyframe, edge: Int): IntArray? {
        val track = frame.track
        val codec = when (track.mime) {
            VideoMime.AVC -> "h264"
            VideoMime.MPEG2 -> "mpeg2video"
            VideoMime.MPEG4 -> "mpeg4"
            VideoMime.H263 -> "h263"
            else -> return null
        }
        val extra = when (track.csd.size) {
            0 -> byteArrayOf()
            1 -> track.csd.first()
            else -> java.io.ByteArrayOutputStream().apply { track.csd.forEach { write(it) } }.toByteArray()
        }
        return decodeIndexed(codec, track.width, track.height, extra, frame.accessUnits.toTypedArray(), edge, track.pixelAspect)
    }

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0L
    }

    private external fun open(size: Long): Long
    private external fun nextPacket(handle: Long): Int
    private external fun decodePacket(handle: Long, edge: Int): IntArray?
    private external fun decodeIndexed(name: String, width: Int, height: Int, extra: ByteArray, units: Array<ByteArray>, edge: Int, aspect: Float): IntArray?
    private external fun close(handle: Long)

    private companion object {
        // Keep the blocking JNI bridge off the IO pool that services its reads.
        val probes = Executors.newFixedThreadPool(2) { Thread(it, "VideoThumbFFmpeg").apply { isDaemon = true } }.asCoroutineDispatcher()
    }
}
