package com.hippo.ehviewer.ui.music

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import androidx.media3.common.MediaMetadata
import androidx.media3.extractor.metadata.id3.Id3Decoder
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.SidecarAudioTracks
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

internal data class MusicTrack(
    val name: String,
    val source: BrowseCover,
    val size: Long,
    val modified: Long,
    val cover: BrowseCover? = null,
    val entry: PlaylistEntry? = null,
    val streamUrl: String? = null,
    val playlist: MusicTrack? = null,
    val folderKey: com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey? = null,
) {

    fun open(sticky: Boolean = false): ArchiveByteSource = when (source) {
        is BrowseCover.Local -> openLocalArchiveByteSource(source.path) ?: throw IOException(name)
        is BrowseCover.Smb -> SmbArchiveByteSource(
            runBlocking { SmbRepository.load(source.sourceId) } ?: throw IOException(name),
            SmbPasswordStore.get(source.sourceId),
            source.remoteRelativeFile,
            pipeline = false,
            stickySession = sticky,
            knownSize = size.takeIf { it > 0 } ?: -1L,
            preferSequential = sticky,
            sequentialWindow = if (sticky) 128 * 1024 else com.hippo.ehviewer.library.ReadAheadArchiveByteSource.SEQUENTIAL_WINDOW,
        )
        is BrowseCover.WebDav -> WebDavArchiveByteSource(
            runBlocking { WebDavRepository.load(source.sourceId) } ?: throw IOException(name),
            WebDavPasswordStore.get(source.sourceId),
            source.remoteRelativeFile,
            pipeline = false,
            stickySession = sticky,
            knownSize = size.takeIf { it > 0 } ?: -1L,
            preferSequential = sticky,
            sequentialWindow = if (sticky) 128 * 1024 else com.hippo.ehviewer.library.ReadAheadArchiveByteSource.SEQUENTIAL_WINDOW,
        )
        else -> throw IOException(name)
    }

    fun playbackSource(sticky: Boolean = true, dop: Boolean = false, pcmRates: List<Int> = emptyList(), nativeDsd: Boolean = false, pcmChannels: List<Int> = emptyList()): ArchiveByteSource {
        val raw = open(sticky)
        try {
            return when (name.substringAfterLast('.').lowercase()) {
                "dsf" -> DsfPcmSource(raw, dop, pcmRates = pcmRates, nativeDsd = nativeDsd, pcmChannels = pcmChannels)
                "dff" -> DsfPcmSource(raw, dop, raw.dffLayout(), pcmRates, nativeDsd, pcmChannels)
                "iso" -> DsfPcmSource(raw, dop, raw.sacdLayout(), pcmRates, nativeDsd, pcmChannels)
                "ape", "wv", "tak" -> LosslessSource(raw)
                "aif", "aiff", "aifc", "au", "snd", "w64" -> PcmWaveSource(raw)
                else -> raw
            }
        } catch (e: Exception) {
            raw.close()
            throw e
        }
    }

    suspend fun tags(): MusicTags {
        if (isDisc) return open().use { requireNotNull(it.sacdLayout().album) }
        return audioTags()
    }

    private suspend fun audioTags(): MusicTags = playbackSource(sticky = false).use { file ->
        if (name.substringAfterLast('.').lowercase() in setOf("opus", "ogg", "oga")) {
            file.opusMetadata()?.let { (tags, picture) ->
                return@use tags.copy(art = picture?.let { cacheArt(it) })
            }
        }
        if (file is LosslessSource) {
            return@use MusicTags(
                title = file.tag("title"),
                artist = file.tag("artist"),
                album = file.tag("album"),
                albumArtist = file.tag("album artist") ?: file.tag("albumartist"),
                number = file.tag("track")?.substringBefore('/')?.toIntOrNull(),
                disc = file.tag("disc")?.substringBefore('/')?.toIntOrNull(),
                year = file.tag("year") ?: file.tag("date"),
                rate = file.rate,
                durationMs = file.durationMs,
                art = file.cover()?.let { cacheArt(it) },
            )
        }
        if (file is DsfPcmSource) {
            val duration = file.durationMs
            val bytes = file.id3() ?: return@use MusicTags(rate = 88200, durationMs = duration)
            val frames = Id3Decoder().decode(bytes, bytes.size) ?: return@use MusicTags(rate = 88200, durationMs = duration)
            val metadata = MediaMetadata.Builder()
            for (i in 0 until frames.length()) frames[i].populateMediaMetadata(metadata)
            val tags = metadata.build()
            return@use MusicTags(
                title = tags.title?.toString(),
                artist = tags.artist?.toString(),
                album = tags.albumTitle?.toString(),
                albumArtist = tags.albumArtist?.toString(),
                number = tags.trackNumber,
                disc = tags.discNumber,
                year = tags.recordingYear?.toString(),
                rate = 88200,
                durationMs = duration,
                art = tags.artworkData?.let { cacheArt(it) },
            )
        }
        val flac = if (name.endsWith(".flac", true)) {
            runCatching { file.flacMetadata() }.getOrDefault(FlacMetadata())
        } else {
            null
        }
        val comments = flac?.comments.orEmpty()
        val data = object : MediaDataSource() {
            override fun getSize() = file.size
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position >= file.size) return -1
                return file.readAt(position, buffer, offset, size)
            }
        }
        MediaMetadataRetriever().use { reader ->
            reader.setDataSource(data)
            fun field(key: Int) = reader.extractMetadata(key)?.trim()?.takeIf(String::isNotEmpty)
            MusicTags(
                title = comments["TITLE"] ?: field(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = comments["ARTIST"] ?: field(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                album = comments["ALBUM"] ?: field(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                albumArtist = comments["ALBUMARTIST"] ?: field(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                number = (comments["TRACKNUMBER"] ?: field(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER))?.substringBefore('/')?.toIntOrNull(),
                disc = field(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.substringBefore('/')?.toIntOrNull(),
                year = field(MediaMetadataRetriever.METADATA_KEY_YEAR),
                rate = field(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull(),
                durationMs = field(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                cue = flac?.cue,
                art = reader.embeddedPicture?.let { cacheArt(it) },
            )
        }
    }
}

internal val MusicTrack.isDisc get() = name.endsWith(".iso", true)
internal val MusicTrack.isDsd get() = streamUrl == null && (isDisc || name.endsWith(".dsf", true) || name.endsWith(".dff", true))
internal fun isMusic(name: String) = SidecarAudioTracks.isAudioFileName(name) || name.endsWith(".dsf", true) || name.endsWith(".dff", true)

@kotlinx.serialization.Serializable
internal data class MusicTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val number: Int? = null,
    val disc: Int? = null,
    val year: String? = null,
    val rate: Int? = null,
    val art: String? = null,
    val cue: List<PlaylistEntry>? = null,
    // Null denotes a cache entry written before duration was collected. Zero means unknown.
    val durationMs: Long? = null,
)

internal fun MusicTags.albumTitle(fallback: String, cue: PlaylistEntry? = null): String {
    val performer = sequenceOf(cue?.albumArtist, albumArtist, cue?.artist, artist).firstOrNull { !it.isNullOrBlank() }
    val title = cue?.album?.takeIf { it.isNotBlank() } ?: album?.takeIf { it.isNotBlank() } ?: fallback
    if (performer == null || title.endsWith(" · $performer", ignoreCase = true)) return title
    val albumName = if (title.startsWith("$performer - ", ignoreCase = true)) title.drop(performer.length + 3) else title
    return "$albumName · $performer"
}

// Resolve generated CUE labels at display time, including older cached English fallbacks.
internal fun MusicTrack.untitledCueNumber(): Int? {
    val part = entry ?: return null
    if (playlist != null && !playlist.name.endsWith(".cue", true)) return null
    val number = part.trackNumber ?: (part.ordinal + 1)
    return number.takeIf { part.title.isNullOrBlank() || part.title == "Track $number" }
}

internal fun MusicTags.caption(fileName: String): String {
    val label = title ?: fileName
    val track = number?.takeIf { it > 0 } ?: return label
    if (label.takeWhile(Char::isDigit).toIntOrNull() == track) return label
    return "$track. $label"
}

// Identical embedded pictures across an album share a single managed thumbnail.
private suspend fun cacheArt(bytes: ByteArray): String? {
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
    val extension = if (bytes.firstOrNull() == 0x89.toByte()) "png" else "jpg"
    return ArchiveCoverCache.writeCoverFromPageBytes("music-art:$hash", bytes, extension)?.toString()
}
