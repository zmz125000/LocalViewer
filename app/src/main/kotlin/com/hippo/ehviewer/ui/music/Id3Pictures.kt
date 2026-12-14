package com.hippo.ehviewer.ui.music

import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.media3.extractor.metadata.id3.Id3Decoder
import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

private fun ByteArray.id3Length(offset: Int): Int {
    var result = 0
    for (i in offset until offset + 4) {
        if (u8(i) >= 128) return -1
        result = (result shl 7) or u8(i)
    }
    return result
}

private fun ByteArray.setId3Length() {
    for (i in 6..9) this[i] = (((size - 10) ushr ((9 - i) * 7)) and 127).toByte()
}

/** Metadata-only view. Keep the original handle alive until the optional APIC read finishes. */
internal class Id3Pictures(
    private val raw: ArchiveByteSource,
    val text: ByteArray,
    private val audioOffset: Long,
    private val pictureOffset: Long,
    private val pictureLength: Int,
) {
    fun picture(): ByteArray? {
        val bytes = text.copyOf(10) + raw.dsdBytes(pictureOffset, pictureLength)
        bytes.setId3Length()
        val frames = Id3Decoder().decode(bytes, bytes.size) ?: return null
        return if (frames.length() == 0) null else (frames.get(0) as? ApicFrame)?.pictureData
    }

    // Present the compact ID3 header immediately followed by the original audio to FFmpeg.
    fun audio(): ArchiveByteSource = object : ArchiveByteSource by raw {
        override val size = text.size + (raw.size - audioOffset)
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (offset >= text.size) return raw.readAt(audioOffset + offset - text.size, buf, off, len)
            val count = minOf(len, text.size - offset.toInt())
            text.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
            return count
        }
    }
}

// Restrict the fast path to plain ID3v2.3/2.4. Leave unsynchronization, flags and unusual sizes to the decoder.
internal fun ArchiveByteSource.deferredId3(start: Long = 0, available: Long = size): Id3Pictures? {
    if (!isRandomAccess || available < 10 || start < 0 || start > size - available) return null
    val header = dsdBytes(start, 10)
    val version = header.u8(3)
    if (header.ascii(0, 3) != "ID3" || version !in 3..4 || header.u8(5) != 0) return null
    val length = header.id3Length(6)
    if (length !in 32..16 * 1024 * 1024 || length + 10 > available) return null
    val text = ByteArrayOutputStream()
    text.write(header)
    var offset = start + 10
    val end = offset + length
    var picture = 0L
    var pictureSize = 0
    var count = 0
    while (offset + 10 <= end) {
        if (++count > 1024) return null
        val frame = dsdBytes(offset, 10)
        if (frame[0] == 0.toByte()) break
        val n = if (version == 4) frame.id3Length(4) else ByteBuffer.wrap(frame).getInt(4)
        if (n <= 0 || n > end - offset - 10) return null
        if (frame.ascii(0, 4) == "APIC") {
            if (frame.u8(9) != 0) return null
            if (pictureSize == 0) {
                picture = offset
                pictureSize = n + 10
            }
        } else {
            if (text.size() + n > 1024 * 1024) return null
            text.write(frame)
            text.write(dsdBytes(offset + 10, n))
        }
        offset += 10 + n
    }
    if (pictureSize == 0) return null
    return Id3Pictures(this, text.toByteArray().apply { setId3Length() }, end, picture, pictureSize)
}
