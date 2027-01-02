package com.hippo.ehviewer.ui.music

import androidx.media3.common.MediaMetadata
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.extractor.metadata.id3.Id3Decoder
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.SidecarAudioTracks
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.player.DiscPart
import com.hippo.ehviewer.ui.player.DiscStream
import com.hippo.ehviewer.ui.player.isSacdImage
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking

// Coalesce nearby headers without pulling the default 64 KiB of embedded art
// per track. Larger requests (comments or the selected picture) stay exact.
internal fun ArchiveByteSource.musicTagSource() = ReadAheadArchiveByteSource(this, randomWindow = 4096, pipeline = false)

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
    val preferEmbedded: Boolean = false,
    val multiFileCue: Boolean = false,
    val indexedTags: MusicTags? = null,
    val serverRelations: com.hippo.ehviewer.library.ServerItemRelations? = null,
) {
    val useFolderCover get() = cover != null && !preferEmbedded

    fun open(sticky: Boolean = false, readahead: Boolean = true, playback: Boolean = false): ArchiveByteSource = when (source) {
        is BrowseCover.Local -> openLocalArchiveByteSource(source.path) ?: throw IOException(name)
        is BrowseCover.Smb -> SmbArchiveByteSource(
            runBlocking { SmbRepository.load(source.sourceId) } ?: throw IOException(name),
            SmbPasswordStore.get(source.sourceId),
            source.remoteRelativeFile,
            pipeline = false,
            readahead = readahead,
            stickySession = sticky,
            readTimeoutMs = if (sticky && readahead) MUSIC_READ_TIMEOUT_MS else null,
            knownSize = size.takeIf { it > 0 } ?: -1L,
            preferSequential = sticky,
            sequentialWindow = if (sticky) 128 * 1024 else com.hippo.ehviewer.library.ReadAheadArchiveByteSource.SEQUENTIAL_WINDOW,
        )
        is BrowseCover.WebDav -> WebDavArchiveByteSource(
            com.hippo.ehviewer.webdav.MediaAccess.grant(
                runBlocking { WebDavRepository.load(source.sourceId) } ?: throw IOException(name),
            ),
            WebDavPasswordStore.get(source.sourceId),
            source.remoteRelativeFile,
            pipeline = false,
            readahead = readahead,
            stickySession = sticky,
            playback = playback,
            readTimeoutMs = if (sticky && readahead) MUSIC_READ_TIMEOUT_MS else null,
            knownSize = size.takeIf { it > 0 } ?: -1L,
            preferSequential = sticky,
            sequentialWindow = if (sticky) 128 * 1024 else com.hippo.ehviewer.library.ReadAheadArchiveByteSource.SEQUENTIAL_WINDOW,
        )
        else -> throw IOException(name)
    }

    fun playbackSource(sticky: Boolean = true, dop: Boolean = false, pcmRates: List<Int> = emptyList(), nativeDsd: Boolean = false, pcmChannels: List<Int> = emptyList()): ArchiveByteSource {
        val raw = open(sticky, playback = true)
        try {
            val ranges = entry?.dvdAudio.orEmpty()
            if (ranges.isNotEmpty()) return DiscStream(ranges.map { DiscPart(name, it) }) { raw }
            return when (name.substringAfterLast('.').lowercase()) {
                "dsf" -> DsfPcmSource(raw, dop, pcmRates = pcmRates, nativeDsd = nativeDsd, pcmChannels = pcmChannels)
                "dff" -> DsfPcmSource(raw, dop, raw.dffLayout(), pcmRates, nativeDsd, pcmChannels)
                "iso" -> DsfPcmSource(raw, dop, raw.sacdLayout(), pcmRates, nativeDsd, pcmChannels)
                "wv" -> LosslessSource(raw.wavPackPayload().losslessAudio())
                "ape", "tak" -> LosslessSource(raw.losslessAudio())
                "aif", "aiff", "aifc", "au", "snd", "w64" -> PcmWaveSource(raw)
                else -> raw
            }
        } catch (e: Exception) {
            raw.close()
            throw e
        }
    }

    suspend fun tags(): MusicTags {
        if (isDisc) {
            return open(readahead = false).use {
                if (it.isSacdImage()) requireNotNull(it.sacdLayout().album) else it.dvdAudioTags(name).also { tags -> require(!tags.cue.isNullOrEmpty()) }
            }
        }
        val reuse = Settings.musicReuseAlbumCover.value
        if (isDsd) return dsdTags(reuse)
        val extension = name.substringAfterLast('.').lowercase()
        return open(readahead = false).musicTagSource().use { file ->
            if (extension == "flac") {
                val metadata = file.flacMetadata()
                return@use albumCovers.resolve(this, metadata.tags(), reuse) {
                    metadata.picture?.invoke()?.let { cacheArt(it) }
                }
            }
            val source = if (extension == "wv") file.wavPackPayload() else file
            val container = if (reuse) source.containerPicture(extension) else null
            val id3 = if (reuse && extension in listOf("mp3", "mp2", "mp1", "aac")) file.deferredId3() else null
            val result = when (extension) {
                "amr" -> return@use file.amrTags()
                "opus", "ogg", "oga" -> file.oggTags(reuse)?.let { (tags, picture) ->
                    return@use albumCovers.resolve(this, tags, reuse) { picture()?.let { cacheArt(it) } }
                }
                else -> null
            } ?: run {
                check(FfmpegLibrary.isAvailable())
                val payload = container ?: id3?.audio() ?: source
                requireNotNull(AudioTagProbe(payload).read(extension))
            }
            albumCovers.resolve(this, result.first, reuse) {
                (result.second ?: container?.picture?.invoke() ?: id3?.picture())?.let { cacheArt(it) }
            }
        }
    }

    private suspend fun dsdTags(reuse: Boolean): MusicTags = open(readahead = false).musicTagSource().use { raw ->
        val file = DsfPcmSource(raw, layout = if (name.endsWith(".dff", true)) raw.dffLayout() else null)
        val duration = file.durationMs
        val id3 = if (reuse) file.deferredId3() else null
        val bytes = id3?.text ?: file.id3() ?: return@use MusicTags(rate = 88200, durationMs = duration)
        val frames = Id3Decoder().decode(bytes, bytes.size) ?: return@use MusicTags(rate = 88200, durationMs = duration)
        val metadata = MediaMetadata.Builder()
        for (i in 0 until frames.length()) frames[i].populateMediaMetadata(metadata)
        val tags = metadata.build()
        val text = MusicTags(
            title = tags.title?.toString(),
            artist = tags.artist?.toString(),
            album = tags.albumTitle?.toString(),
            albumArtist = tags.albumArtist?.toString(),
            number = tags.trackNumber,
            disc = tags.discNumber,
            year = tags.recordingYear?.toString(),
            rate = 88200,
            durationMs = duration,
        )
        albumCovers.resolve(this, text, reuse) { (tags.artworkData ?: id3?.picture())?.let { cacheArt(it) } }
    }
}

internal val MusicTrack.isDisc get() = name.endsWith(".iso", true)
internal val MusicTrack.isDsd get() = streamUrl == null && ((isDisc && entry?.dvdAudio.isNullOrEmpty()) || name.endsWith(".dsf", true) || name.endsWith(".dff", true))
internal fun isMusic(name: String) = SidecarAudioTracks.isAudioFileName(name) || name.endsWith(".dsf", true) || name.endsWith(".dff", true) || name.endsWith(".mlp", true) || name.endsWith(".aob", true)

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
    val reusedArt: Boolean = false,
    val cue: List<PlaylistEntry>? = null,
    // Null denotes a cache entry written before duration was collected. Zero means unknown.
    val durationMs: Long? = null,
)

internal fun MusicTags.albumYear(cue: PlaylistEntry? = null): String? = sequenceOf(cue?.year, year).filterNotNull().map { it.trim().take(4) }
    .firstOrNull { it.length == 4 && it.all(Char::isDigit) && it != "0000" }

internal fun MusicTags.albumGridCaption(fallback: String, cue: PlaylistEntry? = null): Pair<String, String> {
    val performer = sequenceOf(cue?.albumArtist, albumArtist, cue?.artist, artist).firstOrNull { !it.isNullOrBlank() }.orEmpty()
    val title = cue?.album?.takeIf { it.isNotBlank() } ?: album?.takeIf { it.isNotBlank() } ?: fallback
    val name = when {
        performer.isEmpty() -> title
        title.endsWith(" · $performer", ignoreCase = true) -> title.dropLast(performer.length + 3)
        title.startsWith("$performer - ", ignoreCase = true) -> title.drop(performer.length + 3)
        else -> title
    }
    val date = albumYear(cue)
    return (if (date == null || name.endsWith("($date)")) name else "$name ($date)") to performer
}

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

internal fun MusicTags.caption(fileName: String, showTrackNumber: Boolean = true): String {
    val label = title ?: fileName
    if (!showTrackNumber) return label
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

internal fun <T> musicCover(files: Map<String, T>): T? {
    val byName = files.mapKeys { it.key.lowercase() }
    return listOf("cover", "folder", "front", "album", "albumart", "artwork").firstNotNullOfOrNull { base ->
        listOf("jpg", "jpeg", "png", "webp").firstNotNullOfOrNull { ext -> byName["$base.$ext"] }
    }
}

internal fun <T> groupMusicTags(tags: Map<T, MusicTags>, folders: Map<T, String> = emptyMap()): List<List<T>> = tags.keys.groupBy {
    val tag = tags.getValue(it)
    val album = tag.album?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    val artist = tag.albumArtist?.trim()?.lowercase()?.takeIf { album != null && it.isNotEmpty() }
    folders[it] to Triple(album, artist, it.takeUnless { tag.cue.isNullOrEmpty() })
}.values.map { album ->
    album.sortedWith(compareBy({ tags[it]?.disc ?: 1 }, { tags[it]?.number ?: Int.MAX_VALUE }))
}

private suspend fun MusicTrack.queueAlbumKey(): Any {
    val disc = playlist ?: this
    val remote = source as? BrowseCover.WebDav
    if (remote != null) {
        val ref = ServerLocation.parse(remote.remoteRelativeFile)
        if (ref != null && ref.album.isNotEmpty()) return Triple(remote.sourceId, ref.service, ref.album)
    }
    if (disc.isDisc || disc.name.endsWith(".cue", true)) return disc.source
    val tags = if (entry == null && indexedTags != null) indexedTags else displayTags(ProbePriority.Grouping)
    if (!tags.cue.isNullOrEmpty() && playlist == null) return source
    if (!tags.album.isNullOrBlank()) return tags.album.trim().lowercase() to tags.albumArtist.orEmpty().trim().lowercase()
    if (streamUrl != null) return disc.source
    return folderKey ?: when (val location = source) {
        is BrowseCover.Local -> location.path.parent ?: location
        is BrowseCover.Smb -> location.copy(remoteRelativeFile = location.remoteRelativeFile.substringBeforeLast('/', ""))
        is BrowseCover.WebDav -> location.copy(remoteRelativeFile = location.remoteRelativeFile.substringBeforeLast('/', ""))
        else -> location
    }
}

internal suspend fun List<MusicTrack>.adjacentAlbumStart(start: Int, forward: Boolean): Int? {
    val current = getOrNull(start)?.queueAlbumKey() ?: return null
    val step = if (forward) 1 else -1
    var next = start + step
    while (next in indices) {
        val album = get(next).queueAlbumKey()
        if (album != current) {
            if (!forward) {
                while (next > 0 && get(next - 1).queueAlbumKey() == album) next--
            }
            return next
        }
        next += step
    }
    return null
}

private const val MUSIC_READ_TIMEOUT_MS = 20_000L
