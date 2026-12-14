package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

private const val MAX_PAGE = 27 + 255 + 255 * 255
private const val MAX_TAGS = 12 * 1024 * 1024

// Cursor within one Ogg packet. Skipping a comment reads only the lacing
// tables of intervening pages, even when more text follows the artwork.
private data class CommentPacket(
    val raw: ArchiveByteSource,
    val serial: Int,
    var at: Long,
    var available: Int = 0,
    var continued: Boolean = true,
    var sequence: Int = 1,
    var consumed: Int = 0,
) {
    private fun nextPage() {
        require(continued && sequence <= 1024)
        val header = raw.dsdBytes(at, 27)
        val page = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        require(header.ascii(0, 4) == "OggS" && page.getInt(14) == serial && page.getInt(18) == sequence)
        sequence++
        val segments = header.u8(26)
        require(segments > 0)
        val lengths = raw.dsdBytes(at + 27, segments)
        val last = lengths.indexOfFirst { it != (-1).toByte() }
        continued = last < 0
        available = if (continued) segments * 255 else last * 255 + lengths.u8(last)
        at += 27 + segments
        require(available <= raw.size - at)
    }

    fun advance(length: Int, dst: ByteArray? = null) {
        require(length in 0..MAX_TAGS - consumed)
        consumed += length
        var done = 0
        while (done < length) {
            if (available == 0) nextPage()
            val n = minOf(available, length - done)
            if (dst != null) {
                var copied = 0
                while (copied < n) {
                    val read = raw.readAt(at + copied, dst, done + copied, n - copied)
                    require(read > 0)
                    copied += read
                }
            }
            at += n
            available -= n
            done += n
        }
    }

    fun read(length: Int): ByteArray {
        require(length in 0..MAX_TAGS - consumed)
        return ByteArray(length).also { advance(length, it) }
    }

    fun int() = ByteBuffer.wrap(read(4)).order(ByteOrder.LITTLE_ENDIAN).int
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
    val packet = CommentPacket(this, serial, 28L + head.array().u8(27))
    if (packet.read(prefix.length).ascii(0, prefix.length) != prefix) return null
    packet.advance(packet.int())
    val fields = mutableMapOf<String, String>()
    val count = packet.int()
    require(count in 0..4096)
    var art: (() -> ByteArray?)? = null
    var skippedTail = 0
    repeat(count) { index ->
        val length = packet.int()
        require(length in 0..MAX_TAGS - packet.consumed)
        val start = packet.copy()
        val probe = packet.read(minOf(23, length))
        val key = probe.ascii(0, probe.size).uppercase()
        val block = key.startsWith("METADATA_BLOCK_PICTURE=")
        if (block || key.startsWith("COVERART=")) {
            if (art == null || block) {
                art = {
                    val entry = start.copy().read(length).decodeToString()
                    val bytes = Base64.getDecoder().decode(entry.substringAfter('=').trim())
                    if (block) flacPicture(bytes) else bytes
                }
            }
            if (index == count - 1) {
                skippedTail = length - probe.size
            } else {
                packet.advance(length - probe.size)
            }
        } else {
            val entry = (probe + packet.read(length - probe.size)).decodeToString()
            val value = entry.substringAfter('=', "").trim()
            if (value.isNotEmpty()) fields.putIfAbsent(entry.substringBefore('=').uppercase(), value)
        }
    }
    val offset = packet.at + skippedTail
    require(offset <= size)
    val picture = { runCatching { art?.invoke() }.getOrNull() }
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
    val tags = fields.commentTags().copy(rate = rate, durationMs = duration)
    if (deferPicture) return tags to picture
    val bytes = picture()
    return tags to { bytes }
}
