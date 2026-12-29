package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.ui.player.DiscExtent
import com.hippo.ehviewer.ui.player.DiscImage
import com.hippo.ehviewer.ui.player.DiscPart
import com.hippo.ehviewer.ui.player.DiscStream
import com.hippo.ehviewer.ui.player.discBytes
import com.hippo.ehviewer.ui.player.sliceDisc
import java.nio.ByteBuffer

private const val SECTOR = 2048L
private val titleSet = Regex("AUDIO_TS/ATS_[0-9]{2}_0\\.IFO")

internal fun Map<String, List<DiscExtent>>.hasDvdAudio() = keys.any { path ->
    titleSet.matches(path) && "${path.removeSuffix("0.IFO")}1.AOB" in this
}

internal fun ArchiveByteSource.dvdAudioFiles() = DiscImage(this, audioOnly = true).index()

internal fun ArchiveByteSource.dvdAudioTags(name: String): MusicTags {
    val files = dvdAudioFiles()
    val album = name.substringBeforeLast('.')
    val tracks = buildList {
        for (ifo in files.keys.filter(titleSet::matches).sorted()) {
            val prefix = ifo.removeSuffix("0.IFO")
            val audio = (1..9).asSequence().map { files["$prefix$it.AOB"] }.takeWhile { it != null }.filterNotNull().flatten().toList()
            if (audio.isEmpty()) continue
            val parts = files.getValue(ifo)
            val ifoSize = parts.sumOf { it.length }
            if (ifoSize !in 4096..1_048_576) continue
            // Read only title metadata. Audio sectors remain on the original source.
            val reader = DiscStream(parts.map { DiscPart(ifo, it) }) { this@dvdAudioTags }
            for ((duration, ranges) in dvdAudioTracks(reader.discBytes(0, ifoSize.toInt()), audio)) {
                add(PlaylistEntry(name, album = album, ordinal = this.size, trackNumber = this.size + 1, durationMs = duration, dvdAudio = ranges))
            }
        }
    }
    return MusicTags(album = album, cue = tracks, durationMs = tracks.sumOf { it.durationMs ?: 0L })
}

// ATS_PGCI_UT title records and relative AOB sector ranges.
internal fun dvdAudioTracks(bytes: ByteArray, audio: List<DiscExtent>): List<Pair<Long, List<DiscExtent>>> = buildList {
    if (bytes.size < 4096 || bytes.decodeToString(0, 12) != "DVDAUDIO-ATS") return@buildList
    val data = ByteBuffer.wrap(bytes)
    fun u32(at: Int) = data.getInt(at).toUInt().toLong()
    fun u16(at: Int) = data.getShort(at).toInt() and 0xffff
    val table = (u32(204) * SECTOR).takeIf { it in SECTOR..(bytes.size - 8L) }?.toInt() ?: return@buildList
    val end = (table + u32(table + 4) + 1).takeIf { it in (table + 8L)..bytes.size.toLong() } ?: return@buildList
    val count = u16(table)
    if (table + 8L + 8L * count > end) return@buildList
    val audioSize = audio.sumOf { it.length }
    repeat(count) { title ->
        val offset = table + u32(table + 12 + title * 8)
        if (offset + 16 > end || offset < table + 8L + 8L * count) return@repeat
        val record = offset.toInt()
        val tracks = bytes[record + 2].toInt() and 0xff
        // The sector table immediately follows the 20-byte track timing records.
        val pointers = record + 16 + tracks * 20
        if (pointers + tracks * 12L > end) return@repeat
        for (track in 0 until tracks) {
            val duration = u32(record + 16 + track * 20 + 10) / 90
            val pointer = pointers + track * 12
            val start = u32(pointer + 4) * SECTOR
            val endByte = (u32(pointer + 8) + 1) * SECTOR
            if (start < endByte && endByte <= audioSize) {
                add(duration to audio.sliceDisc(start, endByte - start))
            }
        }
    }
}
