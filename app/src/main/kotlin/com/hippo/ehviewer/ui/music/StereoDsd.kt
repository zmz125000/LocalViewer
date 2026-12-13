package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.EOFException
import java.nio.ByteBuffer

internal fun ArchiveByteSource.dsdBytes(offset: Long, length: Int): ByteArray {
    require(offset >= 0 && length >= 0 && offset <= size - length)
    val result = ByteArray(length)
    var done = 0
    while (done < length) {
        val n = readAt(offset + done, result, done, length - done)
        if (n <= 0) throw EOFException()
        done += n
    }
    return result
}

private fun ByteArray.u8(i: Int) = this[i].toInt() and 255
private fun ByteArray.u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
private fun ByteArray.u32(i: Int) = (u16(i).toLong() shl 16) or u16(i + 2).toLong()
private fun ByteArray.ascii(i: Int, length: Int) = String(this, i, length, Charsets.US_ASCII)

/** MSB-first, interleaved stereo DSD. A SACD sector contains framing as well as audio. */
internal class StereoDsd(
    val rate: Int,
    val length: Long,
    val start: Long,
    val id3: Long = 0,
    val id3Size: Int = 0,
    val album: MusicTags? = null,
) {
    private var cachedSector = -1L
    private var sectors = ByteArray(0)

    fun read(raw: ArchiveByteSource, offset: Long, count: Int): ByteArray {
        require(offset >= 0 && offset <= length - count)
        if (album == null) return raw.dsdBytes(start + offset, count)
        val out = ByteArray(count)
        var pos = 0
        while (pos < count) {
            val sector = (offset + pos) / 2016
            if (sector < cachedSector || sector >= cachedSector + sectors.size / 2048) {
                val address = start + sector * 2048
                sectors = raw.dsdBytes(address, minOf(64L, (length - sector * 2016 + 2015) / 2016).toInt() * 2048)
                cachedSector = sector
            }
            val base = (sector - cachedSector).toInt() * 2048
            val header = sectors.u8(base)
            require(header and 1 == 0) { "DST-compressed SACD" }
            val packets = header shr 5
            var payload = base + 1 + packets * 2 + (header shr 2 and 7) * 3
            var skip = ((offset + pos) % 2016).toInt()
            val before = pos
            for (p in 0 until packets) {
                val desc = sectors.u16(base + 1 + p * 2)
                val bytes = desc and 2047
                require(payload + bytes <= base + 2048)
                if (desc shr 11 and 7 == 2) {
                    val from = minOf(skip, bytes)
                    val n = minOf(count - pos, bytes - from)
                    sectors.copyInto(out, pos, payload + from, payload + from + n)
                    pos += n
                    skip -= from
                }
                payload += bytes
            }
            require(pos > before && (pos == count || (offset + pos) % 2016 == 0L))
        }
        return out
    }
}

internal fun ArchiveByteSource.dffLayout(): StereoDsd {
    val header = dsdBytes(0, 16)
    require(header.ascii(0, 4) == "FRM8" && header.ascii(12, 4) == "DSD ")
    val form = ByteBuffer.wrap(header).getLong(4)
    require(form in 4..size - 12)
    var channels = 0
    var rate = 0
    var start = 0L
    var length = 0L
    var id3 = 0L
    var id3Size = 0
    var uncompressed = false
    fun chunks(first: Long, end: Long, property: Boolean) {
        var offset = first
        var remaining = 4096
        while (offset <= end - 12) {
            require(remaining-- > 0)
            val chunk = dsdBytes(offset, 12)
            val n = ByteBuffer.wrap(chunk).getLong(4)
            offset += 12
            require(n in 0..end - offset)
            val tag = chunk.ascii(0, 4)
            if (property) {
                when {
                    tag == "FS  " && n == 4L -> rate = dsdBytes(offset, 4).u32(0).toInt()
                    tag == "CHNL" && n >= 2 -> channels = dsdBytes(offset, 2).u16(0)
                    tag == "CMPR" && n >= 4 -> uncompressed = dsdBytes(offset, 4).ascii(0, 4) == "DSD "
                }
            } else {
                when {
                    tag == "PROP" && n >= 4 && dsdBytes(offset, 4).ascii(0, 4) == "SND " -> chunks(offset + 4, offset + n, true)
                    tag == "DSD " -> {
                        start = offset
                        length = n
                    }
                    tag == "ID3 " && n in 10..16777216 -> {
                        id3 = offset
                        id3Size = n.toInt()
                    }
                }
            }
            offset += n + (n and 1)
        }
    }
    chunks(16, form + 12, false)
    require(channels == 2 && uncompressed && length > 0) { "Expected uncompressed stereo DSDIFF" }
    return StereoDsd(rate, length, start, id3, id3Size)
}

// Scarlet Book, stereo area, uncompressed three frames per fourteen sectors.
internal fun ArchiveByteSource.sacdLayout(): StereoDsd {
    val master = dsdBytes(510L * 2048, 4096)
    require(master.ascii(0, 8) == "SACDMTOC")
    val area = sequenceOf(64, 72).map { master.u32(it) }.filter { it > 0 && it < size / 2048 }
        .first { dsdBytes(it * 2048, 8).ascii(0, 8) == "TWOCHTOC" } * 2048
    val blocks = dsdBytes(area, 12).u16(10)
    require(blocks in 2..128)
    val toc = dsdBytes(area, blocks * 2048)
    require(toc.u8(21) and 15 == 2 && toc.u8(32) == 2) { "Expected stereo SACD 3-in-14 DSD" }
    val count = toc.u8(69)
    val start = toc.u32(72) * 2048
    val end = (toc.u32(76) + 1) * 2048
    fun frames(i: Int) = (toc.u8(i) * 60L + toc.u8(i + 1)) * 75 + toc.u8(i + 2)
    val total = frames(64)
    val length = total * 9408
    require(count > 0 && total > 0 && start >= area + toc.size && end <= size && (length + 2015) / 2016 * 2048 == end - start)
    val tables = (1 until blocks).map { it * 2048 }
    val times = tables.first { toc.ascii(it, 8) == "SACDTRL2" }
    val text = tables.firstOrNull { toc.ascii(it, 8) == "SACDTTxt" }
    fun ByteArray.label(i: Int): String? {
        if (i !in indices) return null
        var j = i
        while (j < size && j < i + 1024 && this[j] != 0.toByte()) ++j
        return String(this, i, j - i, Charsets.UTF_8).trim().ifEmpty { null }
    }
    fun discText(field: Int) = master.u16(2048 + field).takeIf { it in 64..2047 }?.let { master.label(2048 + it) }
    val title = discText(16)
    val artist = discText(18)
    val tracks = List(count) { index ->
        val first = frames(times + 8 + index * 4)
        val last = first + frames(times + 1028 + index * 4)
        require(first < last && last <= total)
        var song: String? = null
        var performer: String? = null
        if (text != null) {
            val relative = toc.u16(text + 8 + index * 2)
            if (relative > 0 && text + relative < toc.size - 4) {
                val info = text + relative
                var pos = info + 4
                for (field in 0 until toc.u8(info)) {
                    while (pos < toc.size && toc[pos] == 0.toByte()) pos++
                    if (pos >= toc.size - 2) break
                    when (toc.u8(pos)) {
                        1 -> song = toc.label(pos + 2)
                        2 -> performer = toc.label(pos + 2)
                    }
                    pos += 2
                    while (pos < toc.size && toc[pos] != 0.toByte()) pos++
                }
            }
        }
        PlaylistEntry("sacd", song, performer ?: artist, title, first * 1000000 / 75, last * 1000000 / 75, index, index + 1, artist)
    }
    val tags = MusicTags(album = title, artist = artist, albumArtist = artist, rate = 2822400, cue = tracks, durationMs = total * 1000 / 75)
    return StereoDsd(2822400, length, start, album = tags)
}
