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
private fun textBeforePicture(bytes: ByteArray, prefix: Int): Map<String, String>? {
    if (bytes.size < prefix + 8) return null
    val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val vendorLength = data.getInt(prefix)
    if (vendorLength !in 0..bytes.size - prefix - 8) return null
    val countOffset = prefix + 4 + vendorLength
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
    data.position(prefix)
    return vorbisComments(data)
}

internal fun ArchiveByteSource.opusMetadata(): Pair<MusicTags, ByteArray?>? = oggTags(false)?.let { it.first to it.second() }

internal fun ArchiveByteSource.oggTags(deferPicture: Boolean): Pair<MusicTags, () -> ByteArray?>? = try {
    readOggTags(deferPicture)
} catch (_: IllegalArgumentException) {
    null
} catch (_: java.nio.BufferUnderflowException) {
    null
}

private fun ArchiveByteSource.readOggTags(deferPicture: Boolean): Pair<MusicTags, () -> ByteArray?>? {
    if (size < 47 || !isRandomAccess) return null
    val head = ByteBuffer.wrap(dsdBytes(0, 47)).order(ByteOrder.LITTLE_ENDIAN)
    if (head.array().ascii(0, 4) != "OggS" || head.get(26).toInt() != 1) return null
    val opus = head.array().ascii(28, 8) == "OpusHead"
    if (!opus && (head.array().ascii(28, 7) != "\u0001vorbis" || head.array().u8(27) != 30)) return null
    val prefix = if (opus) "OpusTags" else "\u0003vorbis"
    val rate = if (opus) 48000 else head.getInt(40)
    if (rate <= 0) return null
    val serial = head.getInt(14)
    val skip = if (opus) head.getShort(38).toInt() and 65535 else 0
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
        // Vorbis may pack its setup packet after the comment on the same page.
        val last = lengths.indexOfFirst { it != (-1).toByte() }
        val length = if (last < 0) segments * 255 else last * 255 + lengths.u8(last)
        require(packet.size() + length <= MAX_TAGS)
        offset += 27 + segments
        val probe = if (deferPicture && sequence == 2) minOf(length, 4096) else length
        packet.write(dsdBytes(offset, probe))
        if (deferPicture && sequence == 2 && (probe < length || last < 0)) {
            val first = packet.toByteArray()
            if (first.size >= prefix.length && first.ascii(0, prefix.length) == prefix) {
                text = textBeforePicture(first, prefix.length)
                if (text != null) {
                    offset += length
                    break
                }
            }
        }
        if (probe < length) packet.write(dsdBytes(offset + probe, length - probe))
        offset += length
    } while (last < 0)
    val bytes = packet.toByteArray()
    if (bytes.size < prefix.length || bytes.ascii(0, prefix.length) != prefix) return null
    val fields = text ?: vorbisComments(ByteBuffer.wrap(bytes, prefix.length, bytes.size - prefix.length).order(ByteOrder.LITTLE_ENDIAN))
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
        if (granule >= skip) {
            val samples = granule - skip
            duration = samples / rate * 1000 + samples % rate * 1000 / rate
        }
        break
    }
    return fields.commentTags().copy(rate = rate, durationMs = duration) to picture
}
