package com.hippo.ehviewer.ui.music

import android.util.Xml
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.IndexedMusic
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.TransferFiles
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.document.TextCharset
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.player.DiscExtent
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path.Companion.toPath
import org.xmlpull.v1.XmlPullParser

private val playlistExtensions = setOf("iso", "cue", "m3u", "m3u8", "pls", "xspf", "wpl")

internal fun isPlaylist(name: String) = name.substringAfterLast('.').lowercase() in playlistExtensions

@kotlinx.serialization.Serializable
internal data class PlaylistEntry(
    val path: String,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val startUs: Long = 0,
    val endUs: Long? = null,
    val ordinal: Int = 0,
    val trackNumber: Int? = null,
    val albumArtist: String? = null,
    val durationMs: Long? = null,
    val year: String? = null,
    val dvdAudio: List<DiscExtent> = emptyList(),
) {
    fun playingTimeMs(fileDurationMs: Long?): Long? {
        if (dvdAudio.isNotEmpty()) return durationMs?.takeIf { it > 0 }
        val end = endUs ?: fileDurationMs?.takeIf { it > 0 }?.times(1000)
        return end?.let { (it - startUs) / 1000 }?.takeIf { it > 0 } ?: durationMs?.takeIf { it > 0 }
    }
}

private fun String.secondsToMillis() = trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() }

internal fun cueTracks(text: String, embedded: Boolean = false): List<PlaylistEntry> {
    val tracks = mutableListOf<PlaylistEntry>()
    var file = if (embedded) "embedded" else ""
    var album: String? = null
    var year: String? = null
    var performer: String? = null
    var title: String? = null
    var artist: String? = null
    var trackNumber: Int? = null
    var audio = false
    var inTrack = false
    var fileStart = 0
    val command = Regex("""(\w+)\s+(.+)""")
    val index = Regex("""0?1\s+(\d+):(\d+):(\d+)""")
    for (line in text.lineSequence()) {
        val (key, raw) = command.matchEntire(line.trim())?.destructured ?: continue
        val value = raw.removeSurrounding("\"")
        when (key.uppercase()) {
            "REM" -> if (!inTrack && raw.startsWith("DATE ", true)) year = raw.substringAfter(' ').trim().trim('"')
            "FILE" -> {
                if (embedded && tracks.isNotEmpty()) return emptyList()
                if (!embedded) file = raw.substringBeforeLast(' ').trim().removeSurrounding("\"")
                // EAC can switch files between INDEX 00 and INDEX 01 of the same track.
                fileStart = tracks.size
            }
            "TRACK" -> {
                inTrack = true
                trackNumber = raw.substringBefore(' ').toIntOrNull()
                audio = raw.endsWith("AUDIO", true)
                title = null
                artist = null
            }
            "TITLE" -> if (inTrack) title = value else album = value
            "PERFORMER" -> if (inTrack) artist = value else performer = value
            "INDEX" -> {
                if (!inTrack || file.isBlank()) continue
                val (m, s, f) = index.matchEntire(value)?.destructured ?: continue
                val frames = (m.toInt() * 60L + s.toInt()) * 75 + f.toInt()
                val start = frames * 1_000_000 / 75
                if (tracks.size > fileStart) {
                    val previous = tracks.last()
                    if (start <= previous.startUs) continue
                    if (previous.endUs == null) tracks[tracks.lastIndex] = previous.copy(endUs = start)
                }
                if (audio) tracks += PlaylistEntry(file, title, artist ?: performer, album, start, trackNumber = trackNumber ?: (tracks.size + 1), albumArtist = performer, year = year)
            }
        }
    }
    return tracks
}

private fun xmlTracks(text: String): List<PlaylistEntry> = buildList {
    val parser = Xml.newPullParser()
    parser.setInput(text.reader())
    var duration: Long? = null
    var location: String? = null
    var title: String? = null
    var artist: String? = null
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.eventType == XmlPullParser.START_TAG) {
            when (parser.name.lowercase()) {
                "track" -> {
                    duration = null
                    location = null
                    artist = null
                    title = null
                }
                "location" -> location = parser.nextText().trim()
                "title" -> title = parser.nextText().trim()
                "duration" -> duration = parser.nextText().trim().toLongOrNull()
                "creator" -> artist = parser.nextText().trim()
                "media" -> parser.getAttributeValue(null, "src")?.let { add(PlaylistEntry(it)) }
            }
        } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "track") {
            location?.let { add(PlaylistEntry(it, title, artist, durationMs = duration)) }
        }
    }
}

internal fun parsePlaylist(extension: String, text: String): List<PlaylistEntry> = when (extension) {
    "cue" -> cueTracks(text)
    "xspf", "wpl" -> xmlTracks(text)
    "pls" -> {
        val fields = text.lineSequence().filter { '=' in it }.associate {
            it.substringBefore('=').trim().lowercase() to it.substringAfter('=').trim()
        }
        fields.keys.filter { it.startsWith("file") }.mapNotNull { it.drop(4).toIntOrNull() }.sorted().map {
            PlaylistEntry(fields.getValue("file$it"), fields["title$it"], durationMs = fields["length$it"]?.secondsToMillis())
        }
    }
    else -> buildList {
        var title: String? = null
        var duration: Long? = null
        for (line in text.lineSequence().map(String::trim)) {
            if (line.startsWith("#EXTINF:", true)) {
                title = line.substringAfter(',', "").ifBlank { null }
                duration = line.substringAfter(':').substringBefore(',').substringBefore(' ').secondsToMillis()
            }
            if (line.isBlank() || line.startsWith('#')) continue
            add(PlaylistEntry(line, title, durationMs = duration))
            duration = null
            title = null
        }
    }
}

internal suspend fun MusicTrack.loadPlaylist(siblings: List<MusicTrack>): MusicAlbum {
    if (isDisc) return requireNotNull(embeddedAlbum(readTags(ProbePriority.Playback)))
    val sheet = withMusicProbe(ProbePriority.Playback) {
        requireNotNull(checkedAlbum(siblings, playlistEntries(Settings.ebookCharset.value)))
    }
    val tracks = sheet.tracks.flatMap { track ->
        if (track.isDisc && track.streamUrl == null) {
            runCatching { track.copy(entry = null, playlist = null).loadPlaylist(emptyList()).tracks }
                .onFailure { currentCoroutineContext().ensureActive() }.getOrDefault(emptyList())
        } else {
            listOf(track)
        }
    }
    require(tracks.isNotEmpty())
    return sheet.copy(tracks = tracks)
}

internal fun singleFileCue(entries: List<PlaylistEntry>): Boolean {
    val path = entries.firstOrNull()?.path ?: return false
    return path.isNotBlank() && entries.all { it.path == path }
}

internal suspend fun MusicTrack.playlistEntries(charset: Int): List<PlaylistEntry> {
    if (name.endsWith(".cue", true)) indexedTags?.cue?.let { return it }
    val key = folderKey
    if (key != null) {
        NetworkFolderIndexCache.musicTags(key, name)
            ?.takeIf { it.size == size && it.modified == modified && it.charset == charset }
            ?.entries?.let { return it }
    }
    val entries = readPlaylistEntries(if (name.endsWith(".cue", true)) charset else TextCharset.PREF_AUTO)
    currentCoroutineContext().ensureActive()
    if (key != null) NetworkFolderIndexCache.musicTags(key, name, IndexedMusic(size, modified, MusicTags(), entries, charset))
    return entries
}

// A multi-file CUE stays visible as a playlist without opening its referenced files.
internal data class CuePreview(val album: MusicAlbum?)

internal suspend fun previewCue(entries: List<PlaylistEntry>, resolve: suspend () -> MusicAlbum?): CuePreview? = when {
    entries.isEmpty() -> null
    !singleFileCue(entries) -> CuePreview(null)
    else -> resolve()?.let(::CuePreview)
}

internal suspend fun MusicTrack.scanCue(siblings: List<MusicTrack>, charset: Int = Settings.ebookCharset.value): CuePreview? = withMusicProbe(ProbePriority.Grouping) {
    runCatching {
        val entries = playlistEntries(charset)
        previewCue(entries) { checkedAlbum(siblings, entries) }
    }.onFailure { currentCoroutineContext().ensureActive() }.getOrNull()
}

private suspend fun MusicTrack.checkedAlbum(siblings: List<MusicTrack>, entries: List<PlaylistEntry>): MusicAlbum? = resolveCheckedPlaylist(siblings, entries) { source ->
    val location = when (source) {
        is BrowseCover.Local -> TransferLocation(ExplorerWindows.Kind.Local, 0, source.path.toString())
        is BrowseCover.Smb -> TransferLocation(ExplorerWindows.Kind.Smb, source.sourceId, source.remoteRelativeFile)
        is BrowseCover.WebDav -> TransferLocation(ExplorerWindows.Kind.WebDav, source.sourceId, source.remoteRelativeFile)
        else -> return@resolveCheckedPlaylist false
    }
    if (folderKey == null) {
        TransferFiles.exists(location)
    } else {
        NetworkFolderIndexCache.playlistTargetExists(folderKey, location.path) {
            TransferFiles.exists(location)
        }
    }
}

internal suspend fun MusicTrack.resolveCheckedPlaylist(
    siblings: List<MusicTrack>,
    entries: List<PlaylistEntry>,
    exists: suspend (BrowseCover) -> Boolean,
): MusicAlbum? {
    if (entries.isEmpty()) return null
    val sheet = resolvePlaylist(siblings, entries)
    val singleRip = name.endsWith(".cue", true) && singleFileCue(entries)
    if (singleRip && sheet.tracks.size != entries.size) return null
    // Resolve converted rips first. Only paths outside the sibling listing need extra I/O.
    val available = siblings.associate { it.source to true }.toMutableMap()
    val playable = sheet.tracks.filter { track ->
        currentCoroutineContext().ensureActive()
        if (track.streamUrl != null) return@filter true
        available.getOrPut(track.source) {
            val path = requireNotNull(track.entry).path.replace('\\', '/').removePrefix("./")
            '/' in path && exists(track.source)
        }
    }
    if (playable.isEmpty() || (singleRip && playable.size != sheet.tracks.size)) return null
    return sheet.copy(tracks = playable)
}

private fun MusicTrack.readPlaylistEntries(pref: Int): List<PlaylistEntry> {
    val bytes = open().use { file ->
        require(file.size in 1..4_194_304L)
        val data = ByteArray(file.size.toInt())
        var offset = 0
        while (offset < data.size) {
            val count = file.readAt(offset.toLong(), data, offset, data.size - offset)
            require(count > 0)
            offset += count
        }
        data
    }
    val extension = name.substringAfterLast('.').lowercase()
    return parsePlaylist(extension, TextCharset.decode(bytes, forced = TextCharset.forcedCharset(pref), pref = pref))
}

internal fun MusicTrack.resolvePlaylist(siblings: List<MusicTrack>, entries: List<PlaylistEntry>): MusicAlbum {
    val extension = name.substringAfterLast('.').lowercase()
    val byName = siblings.associateBy { it.name.lowercase() }
    val tracks = entries.mapIndexedNotNull { i, entry ->
        val ref = entry.path.replace('\\', '/')
        val url = ref.startsWith("https://", true) || ref.startsWith("http://", true)
        val path = when {
            url -> ref
            ref.startsWith("file:") || extension == "xspf" -> runCatching { URI(ref).path }.getOrNull() ?: ref
            else -> ref
        }.removePrefix("./")
        val leaf = path.substringAfterLast('/')
        if (url) {
            return@mapIndexedNotNull copy(
                name = leaf.substringBefore('?').substringBefore('#').ifBlank { ref },
                entry = entry.copy(ordinal = i),
                streamUrl = ref,
                size = 0,
                modified = 0,
                folderKey = null,
            )
        }
        if (!isMusic(leaf) && (extension == "cue" || !leaf.endsWith(".iso", true))) return@mapIndexedNotNull null
        val sibling = if ('/' in path) null else byName[leaf.lowercase()]
        // CD rips may still reference the original WAV after conversion to FLAC.
        val converted = if (extension == "cue" && sibling == null && '/' !in path) {
            siblings.singleOrNull { it.name.substringBeforeLast('.').equals(leaf.substringBeforeLast('.'), true) }
        } else {
            null
        }
        val base = sibling ?: converted ?: copy(indexedTags = null, name = leaf, source = resolveSong(path) ?: return@mapIndexedNotNull null, folderKey = null, size = 0, modified = 0)
        base.copy(entry = entry.copy(ordinal = i))
    }
    require(tracks.isNotEmpty())
    val fallback = name.substringBeforeLast('.')
    val title = if (extension == "cue") MusicTags().albumTitle(fallback, tracks.first().entry) else fallback
    val playlist = if (extension == "cue" && !singleFileCue(entries)) copy(multiFileCue = true) else this
    return MusicAlbum(title, tracks.map { it.copy(playlist = playlist) })
}

internal fun MusicTrack.resolveSong(path: String): BrowseCover? {
    fun remote(current: String): String? {
        val parent = current.substringBeforeLast('/', "")
        val joined = if (path.startsWith('/') || parent.isEmpty()) path else "$parent/$path"
        val normalized = joined.toPath(normalize = true).toString().trimStart('/')
        return normalized.takeUnless { it.startsWith("../") }
    }
    return when (source) {
        is BrowseCover.Local -> BrowseCover.Local(source.path.parent?.resolve(path, normalize = true) ?: return null)
        is BrowseCover.Smb -> source.copy(remoteRelativeFile = remote(source.remoteRelativeFile) ?: return null)
        is BrowseCover.WebDav -> source.copy(remoteRelativeFile = remote(source.remoteRelativeFile) ?: return null)
        else -> null
    }
}

internal fun MusicTrack.embeddedAlbum(tags: MusicTags): MusicAlbum? {
    if (entry != null || tags.cue.isNullOrEmpty()) return null
    val tracks = tags.cue.mapIndexed { index, part ->
        copy(entry = part.copy(path = name, ordinal = index))
    }
    return MusicAlbum(tags.albumTitle(name, tags.cue.first()), tracks)
}
