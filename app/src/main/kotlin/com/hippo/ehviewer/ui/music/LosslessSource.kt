package com.hippo.ehviewer.ui.music

import androidx.annotation.Keep
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.IOException

/** Decode on demand, retaining Media3's WAV seeking and the original network source. */
@Keep
internal class LosslessSource(private val raw: ArchiveByteSource) : ArchiveByteSource {
    private external fun openNative(size: Long, info: LongArray): Long
    private external fun readNative(handle: Long, offset: Long, dst: ByteArray, start: Int, len: Int): Int
    private external fun metadataNative(handle: Long, key: String?): ByteArray?
    private external fun closeNative(handle: Long)

    // Called synchronously by the FFmpeg AVIO callbacks.
    private fun readRaw(offset: Long, dst: ByteArray) = raw.readAt(offset, dst, 0, dst.size)

    private var handle: Long
    private val header: ByteArray
    val durationMs: Long
    val rate: Int
    override val size: Long

    init {
        if (!FfmpegLibrary.isAvailable()) throw IOException("FFmpeg unavailable")
        val info = LongArray(4)
        handle = openNative(raw.size, info)
        if (handle == 0L) throw IOException("Invalid or unsupported lossless audio")
        rate = info[1].toInt()
        durationMs = info[0] / (info[2] * (info[3] / 8)) * 1000 / rate
        header = waveHeader(info[0], info[2].toInt(), rate, info[3].toInt())
        size = header.size + info[0]
    }

    @Synchronized
    fun tag(key: String) = metadataNative(handle, key)?.decodeToString()?.trim()?.takeIf(String::isNotEmpty)

    @Synchronized
    fun cover() = metadataNative(handle, null)

    @Synchronized
    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        require(offset >= 0 && off >= 0 && len >= 0 && off <= buf.size - len)
        if (handle == 0L) throw IOException("Audio source closed")
        if (offset >= size || len == 0) return 0
        if (offset < header.size) {
            val count = minOf(len, header.size - offset.toInt())
            header.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
        val n = readNative(handle, offset - header.size, buf, off, minOf(size - offset, len.toLong()).toInt())
        if (n <= 0) throw IOException("Lossless audio decode failed at byte $offset")
        return n
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        closeNative(handle)
        handle = 0
        raw.close()
    }
}
