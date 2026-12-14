package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

private const val MAX_PAGE = 27 + 255 + 255 * 255
private const val MAX_TAGS = 12 * 1024 * 1024

// When the last comment is a large picture, all text is already on the first page.
// Avoid walking the continuation pages unless this track supplies the album cover.
private fun textBeforePicture(bytes: ByteArray): Map<String, String>? {
    if (bytes.size < 16 || bytes.ascii(0, 8) != "OpusTags") return null
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val vendorLength = data.getInt(8)
    if (vendorLength !in 0..bytes.size - 16) return null
    val countOffset = 12 + vendorLength
    data.position(countOffset)
    val count = data.int
    if (count !in 1..4096) return null
    repeat(count - 1) {
        if (data.remaining() < 4) return null
        val n = data.int
        if (n !in 0..data.remaining()) return null
        data.position(data.position() + n)
    }
    if (data.remaining() < 4) return null
    val n = data.int
    if (n <= data.remaining() || n > MAX_TAGS) return null
    val key = bytes.ascii(data.position(), minOf(data.remaining(), 23)).uppercase()
    if (!key.startsWith("METADATA_BLOCK_PICTURE=") && !key.startsWith("COVERART=")) return null
    data.putInt(countOffset, count - 1)
    data.position(8)
    return vorbisComments(data)
}

internal fun ArchiveByteSource.opusMetadata(): Pair<MusicTags, ByteArray?>? = opusTags(false)?.let { it.first to it.second() }

internal fun ArchiveByteSource.opusTags(deferPicture: Boolean): Pair<MusicTags, () -> ByteArray?>? {
    if (size < 47 || !isRandomAccess) return null
    val head = ByteBuffer.wrap(dsdBytes(0, 47)).order(ByteOrder.LITTLE_ENDIAN)
    if (head.array().ascii(0, 4) != "OggS" || head.get(26).toInt() != 1 || head.array().ascii(28, 8) != "OpusHead") return null
    val serial = head.getInt(14)
    val skip = head.getShort(38).toInt() and 65535
    var offset = 28L + head.array().u8(27)
    val packet = ByteArrayOutputStream()
    var sequence = 1
    var text: Map<String, String>? = null
    do {
        val header = dsdBytes(offset, 27)
        val page = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        require(header.ascii(0, 4) == "OggS" && page.getInt(14) == serial && page.getInt(18) == sequence++)
        val segments = header.u8(26)
        require(segments > 0)
        val lengths = dsdBytes(offset + 27, segments)
        val length = lengths.sumOf { it.toInt() and 255 }
        require(packet.size() + length <= MAX_TAGS)
        offset += 27 + segments
        packet.write(dsdBytes(offset, length))
        offset += length
        if (deferPicture && sequence == 2 && lengths.last() == (-1).toByte()) {
            text = textBeforePicture(packet.toByteArray())
            if (text != null) break
        }
    } while (lengths.last() == (-1).toByte())
    val bytes = packet.toByteArray()
    require(bytes.ascii(0, 8) == "OpusTags")
    val fields = text ?: vorbisComments(ByteBuffer.wrap(bytes, 8, bytes.size - 8).order(ByteOrder.LITTLE_ENDIAN))
    val picture = {
        runCatching {
            if (text != null) {
                opusMetadata()?.second
            } else {
                fields["METADATA_BLOCK_PICTURE"]?.let {
                    flacPicture(Base64.getDecoder().decode(it))
                } ?: fields["COVERART"]?.let { Base64.getDecoder().decode(it) }
            }
        }.getOrNull()
    }
    val tail = dsdBytes(maxOf(offset, size - MAX_PAGE), minOf(size - offset, MAX_PAGE.toLong()).toInt())
    val page = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
    var duration = 0L
    for (i in tail.size - 27 downTo 0) {
        if (tail[i] != 79.toByte() || tail.ascii(i, 4) != "OggS" || tail.u8(i + 5) and 4 == 0 || page.getInt(i + 14) != serial) continue
        val segments = tail.u8(i + 26)
        if (i + 27 + segments > tail.size) continue
        val end = i + 27 + segments + (0 until segments).sumOf { tail.u8(i + 27 + it) }
        if (end != tail.size) continue
        val granule = page.getLong(i + 6)
        if (granule >= skip) duration = (granule - skip) / 48
        break
    }
    return fields.commentTags().copy(rate = 48000, durationMs = duration) to picture
}
