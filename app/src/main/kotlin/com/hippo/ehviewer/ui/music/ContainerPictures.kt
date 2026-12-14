package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Replace one metadata region for FFmpeg without shifting any audio offsets. */
internal class ContainerPicture(
    private val raw: ArchiveByteSource,
    private val start: Long,
    private val end: Long,
    private val replacement: ByteArray,
    override val size: Long = raw.size,
    val picture: () -> ByteArray?,
) : ArchiveByteSource by raw {
    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (offset >= size) return 0
        if (offset >= end) return raw.readAt(offset, buf, off, len)
        if (offset < start) return raw.readAt(offset, buf, off, minOf(len.toLong(), start - offset).toInt())
        val count = minOf(len.toLong(), end - offset).toInt()
        val index = (offset - start).toInt()
        val copied = (replacement.size - index).coerceIn(0, count)
        if (copied > 0) replacement.copyInto(buf, off, index, index + copied)
        buf.fill(0, off + copied, off + count)
        return count
    }
}

internal fun ArchiveByteSource.containerPicture(extension: String): ContainerPicture? {
    if (!isRandomAccess) return null
    return when (extension) {
        "mka", "weba" -> matroskaPicture()
        "wma" -> asfPicture()
        "wv", "tak", "ape" -> apePicture()
        "m4a", "m4b" -> mp4Picture()
        "wav", "aif", "aiff", "aifc" -> chunkPicture()
        else -> null
    }
}

private fun ArchiveByteSource.mp4Picture(): ContainerPicture? {
    var pos = 0L
    var end = size
    var budget = 512
    for (target in listOf("moov", "udta", "meta", "ilst", "covr")) {
        while (true) {
            if (--budget < 0 || end - pos < 8) return null
            val header = dsdBytes(pos, 8)
            val length = ByteBuffer.wrap(header).int.toLong() and 0xffffffffL
            val headerSize = if (length == 1L) 16 else 8
            val n = when (length) {
                0L -> end - pos
                1L -> if (end - pos >= 16) ByteBuffer.wrap(dsdBytes(pos + 8, 8)).long else return null
                else -> length
            }
            if (n < headerSize || n > end - pos) return null
            if (header.ascii(4, 4) != target) {
                pos += n
                continue
            }
            end = pos + n
            if (target == "covr") {
                if (headerSize != 8 || n > 16 * 1024 * 1024 + 32) return null
                val start = pos
                val limit = end
                val data = pos + headerSize
                if (limit - data <= 16) return null
                val info = dsdBytes(data, 16)
                val lengthBytes = ByteBuffer.wrap(info).int
                if (info.ascii(4, 4) != "data" || lengthBytes <= 16 || lengthBytes > limit - data) return null
                // An unknown iTunes item is skipped by the MOV demuxer.
                return ContainerPicture(this, start + 4, limit, "free".encodeToByteArray()) {
                    dsdBytes(data + 16, lengthBytes - 16)
                }
            }
            pos += headerSize + if (target == "meta") 4 else 0
            break
        }
    }
    return null
}

private fun ArchiveByteSource.chunkPicture(): ContainerPicture? {
    if (size < 12) return null
    val header = dsdBytes(0, 12)
    val order = when (header.ascii(0, 4)) {
        "RIFF" -> ByteOrder.LITTLE_ENDIAN
        "FORM" -> ByteOrder.BIG_ENDIAN
        else -> return null
    }
    var pos = 12L
    repeat(256) {
        if (size - pos < 8) return null
        val chunk = dsdBytes(pos, 8)
        val n = ByteBuffer.wrap(chunk).order(order).getInt(4).toLong() and 0xffffffffL
        pos += 8
        if (n > size - pos) return null
        if (chunk.ascii(0, 4).equals("ID3 ", ignoreCase = true)) {
            val id3 = deferredId3(pos, n) ?: return null
            return ContainerPicture(this, pos, pos + n, id3.text, picture = id3::picture)
        }
        pos += n + (n and 1L)
    }
    return null
}
