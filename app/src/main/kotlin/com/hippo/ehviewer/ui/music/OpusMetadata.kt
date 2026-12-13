package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

private const val MAX_PAGE = 27 + 255 + 255 * 255
private const val MAX_TAGS = 12 * 1024 * 1024

/** Read only the two header packets and the EOS page. Other Ogg codecs use the platform retriever. */
internal fun ArchiveByteSource.opusMetadata(): Pair<MusicTags, ByteArray?>? {
    if (size < 47 || !isRandomAccess) return null
    val head = ByteBuffer.wrap(dsdBytes(0, 47)).order(ByteOrder.LITTLE_ENDIAN)
    if (head.array().ascii(0, 4) != "OggS" || head.get(26).toInt() != 1 || head.array().ascii(28, 8) != "OpusHead") return null
    val serial = head.getInt(14)
    val skip = head.getShort(38).toInt() and 65535
    var offset = 28L + head.array().u8(27)
    val packet = ByteArrayOutputStream()
    var sequence = 1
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
    } while (lengths.last() == (-1).toByte())
    val bytes = packet.toByteArray()
    require(bytes.ascii(0, 8) == "OpusTags")
    val fields = vorbisComments(ByteBuffer.wrap(bytes, 8, bytes.size - 8).order(ByteOrder.LITTLE_ENDIAN))
    val picture = runCatching {
        fields["METADATA_BLOCK_PICTURE"]?.let {
            val block = ByteBuffer.wrap(Base64.getDecoder().decode(it))
            block.position(4) // Skip picture type
            repeat(2) {
                val n = block.int
                require(n in 0..block.remaining())
                block.position(block.position() + n)
            }
            block.position(block.position() + 16)
            val length = block.int
            require(length in 1..block.remaining())
            ByteArray(length).also { block.get(it) }
        } ?: fields["COVERART"]?.let { Base64.getDecoder().decode(it) }
    }.getOrNull()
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
    return MusicTags(
        title = fields["TITLE"],
        artist = fields["ARTIST"] ?: fields["PERFORMER"],
        album = fields["ALBUM"],
        albumArtist = fields["ALBUMARTIST"] ?: fields["ALBUM ARTIST"],
        number = fields["TRACKNUMBER"]?.substringBefore('/')?.toIntOrNull(),
        disc = fields["DISCNUMBER"]?.substringBefore('/')?.toIntOrNull(),
        year = fields["DATE"]?.substringBefore('-') ?: fields["YEAR"],
        rate = 48000,
        durationMs = duration,
    ) to picture
}
