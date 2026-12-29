package com.hippo.ehviewer.ui.music

import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.library.IndexedMusic
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseCoverThumb
import com.hippo.ehviewer.ui.main.BrowseFileGridItem
import com.hippo.ehviewer.ui.main.BrowseFileRow
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.main.CoverImage
import com.hippo.ehviewer.ui.main.FolderPick
import com.hippo.ehviewer.ui.main.FolderSelectHost
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.GridCoverCaptionColor
import com.hippo.ehviewer.ui.main.browseFileExtensionLabel
import com.hippo.ehviewer.ui.main.browseItems
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.main.toPick
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.screen.RECENT_TOP_MIN_SIZE
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cache = LruCache<MusicTrack, MusicTags>(2048)
internal fun cachedMusicArt(source: BrowseCover): String? = cache.snapshot().entries
    .lastOrNull { it.key.source == source }?.value?.art?.takeIf { File(it).isFile }

internal suspend fun MusicTrack.readTags(priority: ProbePriority = ProbePriority.Visible): MusicTags = withContext(Dispatchers.IO) {
    cachedTags(priority) ?: withMusicProbe(priority) {
        cachedTags(priority) ?: probeTags()
    }
}

private suspend fun MusicTrack.cachedTags(priority: ProbePriority): MusicTags? {
    val memory = cache.get(this) ?: if (preferEmbedded) cache.get(copy(preferEmbedded = false)) else null
    val cached = memory ?: indexedTags ?: folderKey?.let { NetworkFolderIndexCache.musicTags(it, name) }
        ?.takeIf { it.size == size && it.modified == modified }?.tags ?: return null
    if (priority == ProbePriority.Grouping) return cached
    val reuse = Settings.musicReuseAlbumCover.value
    if (reuse && useFolderCover) return cached.copy(art = null)
    if (reuse && cached.reusedArt && cached.art == null) {
        val path = albumCovers.cachedArt(this, cached) ?: return null
        return cached.copy(art = path).also { cache.put(this, it) }
    }
    if (cached.reusedArt && !reuse) return null
    if (cached.art != null && !File(cached.art).isFile) return null
    if (reuse && cached.art != null && !cached.reusedArt) albumCovers.remember(this, cached)
    cache.put(this, cached)
    return cached
}

private suspend fun MusicTrack.probeTags(): MusicTags {
    val result = runCatching { tags() }.getOrNull()
    currentCoroutineContext().ensureActive()
    if (result != null) {
        cache.put(this, result)
        if (folderKey != null) {
            NetworkFolderIndexCache.musicTags(
                folderKey,
                name,
                IndexedMusic(size, modified, result, dvdAudioRangesVerified = result.cue.orEmpty().any { it.dvdAudio.isNotEmpty() }),
            )
        }
    }
    return result ?: MusicTags()
}

internal suspend fun MusicTrack.displayTags(priority: ProbePriority = ProbePriority.Playback): MusicTags {
    val track = this
    val tags = if (track.streamUrl == null && (!isPlaylist(track.name) || track.isDisc)) {
        track.copy(entry = null, playlist = null).readTags(priority)
    } else {
        MusicTags()
    }
    return track.withEntryTags(tags)
}

private fun MusicTrack.withEntryTags(tags: MusicTags): MusicTags {
    val entry = entry ?: return tags
    return tags.copy(
        title = entry.title ?: tags.title,
        number = entry.trackNumber ?: (entry.ordinal + 1),
        durationMs = entry.playingTimeMs(tags.durationMs),
        artist = entry.artist ?: tags.artist,
        album = entry.album ?: tags.album,
        albumArtist = entry.albumArtist ?: tags.albumArtist,
    )
}

@Composable
internal fun rememberTags(track: MusicTrack, enabled: Boolean = true, priority: ProbePriority = ProbePriority.Visible): MusicTags {
    val reuse by Settings.musicReuseAlbumCover.collectAsState()
    val tags by androidx.compose.runtime.key(track, enabled, priority, reuse) {
        val initial = if (enabled && !track.name.endsWith(".cue", true)) cache.get(track) ?: track.indexedTags else null
        produceState(track.withEntryTags(initial ?: MusicTags())) {
            value = if (enabled) track.displayTags(priority) else MusicTags()
        }
    }
    val untitled = track.untitledCueNumber() ?: return tags
    return tags.copy(title = stringResource(R.string.music_track_number, untitled), number = null)
}

@Composable
internal fun BoxScope.MusicCoverBadge(disc: Boolean) {
    Icon(
        if (disc) painterResource(R.drawable.ic_music_cd) else rememberVectorPainter(Icons.AutoMirrored.Filled.QueueMusic),
        tint = GridCoverCaptionColor,
        contentDescription = null,
        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp),
    )
}

@Composable
internal fun MusicArt(art: String?, modifier: Modifier, cover: BrowseCover?) {
    if (art != null) {
        CoverImage(art, 512, Icons.Default.MusicNote, modifier)
    } else if (cover != null) {
        BrowseCoverThumb(cover, modifier)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, Modifier.size(32.dp))
        }
    }
}

private fun BrowseCover.sibling(name: String): BrowseCover? = when (this) {
    is BrowseCover.Local -> path.parent?.let { BrowseCover.Local(it / name) }
    is BrowseCover.Smb -> copy(remoteRelativeFile = remoteRelativeFile.substringBeforeLast('/') + "/" + name)
    is BrowseCover.WebDav -> copy(remoteRelativeFile = remoteRelativeFile.substringBeforeLast('/') + "/" + name)
    else -> null
}

internal data class MusicSortTags(
    val artist: String,
    val year: String?,
    val album: String? = null,
    val title: String? = null,
    val embedded: MusicAlbum? = null,
    val disc: Int? = null,
    val number: Int? = null,
) {
    fun compare(other: MusicSortTags, order: Int): Int {
        fun field(left: String, right: String, descending: Boolean = false): Int = when {
            left.isBlank() != right.isBlank() -> left.isBlank().compareTo(right.isBlank())
            descending -> naturalCompare(right, left)
            else -> naturalCompare(left, right)
        }
        val byYear = kotlin.math.abs(order) == 2
        if (byYear) {
            val years = field(year.orEmpty(), other.year.orEmpty(), order < 0)
            if (years != 0) return years
        }
        val artists = field(artist, other.artist, !byYear && order < 0)
        if (artists != 0) return artists
        val albums = field(album.orEmpty(), other.album.orEmpty())
        if (albums != 0) return albums
        val discs = (disc ?: 1).compareTo(other.disc ?: 1)
        return if (discs != 0) discs else (number ?: Int.MAX_VALUE).compareTo(other.number ?: Int.MAX_VALUE)
    }
}

private fun String.containsLabel(label: String): Boolean = Regex(
    """(?<![\p{L}\p{N}])${Regex.escape(label)}(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
).containsMatchIn(this)

internal class MusicFolder<T>(
    val tracks: Map<T, MusicTrack>,
    albums: List<List<T>>,
    val enabled: Boolean,
    val grouped: Boolean,
    val scanOnPlay: Boolean,
    val promoted: Map<T, String> = emptyMap(),
    cuePreviews: Map<T, CuePreview> = emptyMap(),
    val fileListing: Boolean = false,
    val sortTags: Map<T, MusicSortTags> = emptyMap(),
    tagOrder: Int = 0,
    val awaitingInitialSort: Boolean = false,
    lastOpened: Map<in T, Long> = emptyMap<T, Long>(),
) {
    val cueAlbums = if (fileListing) emptyMap() else cuePreviews.mapNotNull { (file, preview) -> preview.album?.let { file to it } }.toMap()

    // Keep the actual file for playlist resolution and per-track file actions.
    private val ripSources = cueAlbums.values.mapTo(mutableSetOf()) { it.tracks.first().source }
    val albums = if (ripSources.isEmpty()) {
        albums
    } else {
        albums.mapNotNull { group ->
            group.filterNot { tracks.getValue(it).source in ripSources }.ifEmpty { null }
        }
    }
    val discAlbums = tracks.filter { (file, track) -> track.isDisc || file in cueAlbums }.keys
    val playlists = tracks.filter { (file, track) -> isPlaylist(track.name) && file !in discAlbums && (fileListing || !track.name.endsWith(".cue", true) || file in cuePreviews) }.keys.toList().let { files ->
        if (files.size <= RECENT_TOP_MIN_SIZE || lastOpened.isEmpty()) files else files.sortedByDescending { lastOpened[it] ?: 0L }
    }
    val musicFiles = tracks.filter { (file, track) -> file in discAlbums || (!isPlaylist(track.name) && track.source !in ripSources) }.keys.toList()
    fun playlistSource(file: T): PlaylistSource? {
        val track = tracks[file] ?: return null
        val album = cueAlbums[file] ?: sortTags[file]?.embedded
        if (album != null) return PlaylistSource { album.tracks }
        if (isPlaylist(track.name)) return PlaylistSource { track.loadPlaylist(queueFor(track)).tracks }
        return PlaylistSource {
            val embedded = if (track.name.endsWith(".flac", true)) track.embeddedAlbum(track.readTags()) else null
            embedded?.tracks ?: listOf(track)
        }
    }

    fun playlistTitle(file: T): String? {
        val folder = promoted[file] ?: return null
        val track = tracks.getValue(file)
        if (!isPlaylist(track.name) || file in discAlbums) return null
        val parent = folder.substringAfterLast('/').trim()
        val stem = track.name.substringBeforeLast('.').trim()
        if (parent.isEmpty() || stem.isEmpty() || stem.containsLabel(parent)) return track.name
        if (parent.containsLabel(stem)) return "$parent.${track.name.substringAfterLast('.')}"
        return "$parent - ${track.name}"
    }

    // The player follows the same rows the browser displays. Keep track order inside each album.
    val rows = (discAlbums.map { listOf(it) } + if (grouped) this.albums else this.albums.flatten().map { listOf(it) }).let { rows ->
        if (tagOrder == 0 || sortTags.isEmpty()) {
            rows
        } else {
            val missing = MusicSortTags("", null)
            rows.sortedWith { a, b ->
                val left = sortTags[a.first()] ?: missing
                val right = sortTags[b.first()] ?: missing
                left.compare(right, tagOrder)
            }
        }
    }.let { rows ->
        if (rows.size <= RECENT_TOP_MIN_SIZE || lastOpened.isEmpty()) rows else rows.sortedByDescending { group -> group.maxOfOrNull { lastOpened[it] ?: 0L } ?: 0L }
    }

    val queue = rows.flatten().filterNot { it in discAlbums }.map { tracks.getValue(it) }

    suspend fun sectionTracks(playlistsOnly: Boolean): List<MusicTrack> {
        val files = if (playlistsOnly) playlists else rows.flatten()
        return buildList {
            for (file in files) {
                currentCoroutineContext().ensureActive()
                val source = playlistSource(file) ?: continue
                val songs = runCatching { source.load() }.getOrElse {
                    currentCoroutineContext().ensureActive()
                    continue
                }
                addAll(songs)
            }
        }.newPlaylistTracks(emptyList())
    }

    suspend fun nextTracks(played: List<MusicTrack>): List<MusicTrack> {
        val last = played.lastOrNull() ?: return emptyList()
        val file = fileFor(last.playlist ?: last) ?: return emptyList()
        val section = if (file in playlists) playlists.map { listOf(it) } else rows
        val current = section.indexOfFirst { file in it }
        if (current < 0) return emptyList()
        val seen = played.mapTo(mutableSetOf()) { (it.playlist ?: it).source }
        for (i in current + 1 until section.size) {
            val files = section[i].filterNot { tracks.getValue(it).source in seen }
            if (files.isEmpty()) continue
            val first = files.first()
            val track = tracks.getValue(first)
            cueAlbums[first]?.let { return it.tracks }
            if (isPlaylist(track.name)) {
                val album = runCatching { track.loadPlaylist(queueFor(track)) }.getOrNull()
                currentCoroutineContext().ensureActive()
                if (album != null) return album.tracks
                continue
            }
            if (files.size == 1 && track.name.endsWith(".flac", true)) {
                track.embeddedAlbum(track.readTags(ProbePriority.Playback))?.let { return it.tracks }
            }
            return files.map(tracks::getValue)
        }
        return emptyList()
    }

    private val byFolder by lazy { queue.groupBy { promoted[fileFor(it)] } }

    // Keep playlist resolution and folder playback inside the original directory.
    private fun siblings(track: MusicTrack): List<MusicTrack> {
        if (promoted.isEmpty()) return queue
        return byFolder[promoted[fileFor(track)]].orEmpty()
    }

    fun queueFor(track: MusicTrack): List<MusicTrack> {
        if (isPlaylist(track.name) && ripSources.isNotEmpty()) {
            val folder = promoted[fileFor(track)]
            return tracks.filter { (file, song) -> promoted[file] == folder && !isPlaylist(song.name) }.values.toList()
        }
        return if (grouped && !scanOnPlay && !isPlaylist(track.name)) listOf(track) else siblings(track)
    }

    private val entriesBySource by lazy { tracks.entries.associate { it.value.source to it.key } }

    fun fileFor(track: MusicTrack): T? = if (track.streamUrl == null) entriesBySource[track.source] else null
}

// Count actual tag groups per physical folder, even when the view lists individual files.
internal fun <T> Map<T, MusicTrack>.withAlbumCovers(groups: List<List<T>>): Map<T, MusicTrack> {
    val covers = mutableSetOf<BrowseCover>()
    val mixed = mutableSetOf<BrowseCover>()
    for (group in groups) {
        val cover = get(group.firstOrNull())?.cover ?: continue
        if (!covers.add(cover)) mixed.add(cover)
    }
    if (mixed.isEmpty()) return this
    return mapValues { (_, track) ->
        if (track.cover in mixed) track.copy(preferEmbedded = true) else track
    }
}

private suspend fun <T> scanGroups(
    songs: Map<T, MusicTrack>,
    promoted: Map<T, String>,
    progress: MusicScanProgress,
    publish: (List<List<T>>) -> Unit,
): List<List<T>> = buildList {
    var lastBatch = System.nanoTime()
    // The same physical album can appear in its own directory or promoted into its parent.
    for (entries in songs.entries.groupBy { promoted[it.key] }.values) {
        currentCoroutineContext().ensureActive()
        if (entries.all { it.value.indexedTags != null }) {
            addAll(groupMusicTags(entries.associate { it.key to requireNotNull(it.value.indexedTags) }))
            progress.advance(entries.size)
        } else {
            fun rows(groups: List<List<Int>>) = groups.map { group -> group.map { entries[it].key } }
            val groups = albumGroups(entries.map { it.value }, progress, publish = { partial ->
                publish(this + rows(partial))
                lastBatch = System.nanoTime()
            })
            addAll(rows(groups))
            if (System.nanoTime() - lastBatch >= MUSIC_BATCH_MS * 1_000_000) {
                publish(toList())
                lastBatch = System.nanoTime()
            }
        }
    }
}

private data class FolderScan<T>(
    val groups: List<List<T>>?,
    val reading: Boolean,
    val previews: Map<T, CuePreview>?,
    val progress: MusicScanProgress,
)

@Composable
private fun <T> rememberFolderScan(
    entries: List<Pair<T, MusicTrack>>,
    promoted: Map<T, String>,
    charset: Int,
): FolderScan<T> = androidx.compose.runtime.key(entries, charset) {
    val tracks = remember { entries.toMap() }
    val songs = remember { tracks.filterValues { !isPlaylist(it.name) } }
    val cues = remember { tracks.filterValues { it.name.endsWith(".cue", true) } }
    val hasCues = cues.isNotEmpty()
    val progress = remember { MusicScanProgress(songs.size + cues.size) }
    val cuePreviews by produceState<Map<T, CuePreview>?>(null, charset) {
        if (!hasCues) return@produceState
        value = withContext(Dispatchers.IO) {
            val siblings = songs.entries.groupBy({ promoted[it.key] }, { it.value })
            buildMap {
                for ((file, track) in cues) {
                    currentCoroutineContext().ensureActive()
                    val preview = track.scanCue(siblings[promoted[file]].orEmpty(), charset = charset)
                    if (preview != null) put(file, preview)
                    progress.advance()
                }
            }
        }
    }
    val scanAlbums = songs.isNotEmpty()
    var batch by remember { mutableStateOf<List<List<T>>?>(null) }
    val result by produceState<List<List<T>>?>(null) {
        if (!scanAlbums) return@produceState
        value = withContext(Dispatchers.IO) {
            scanGroups(songs, promoted, progress) { batch = it }
        }
        batch = null
    }
    FolderScan(
        if (scanAlbums) result ?: batch else emptyList(),
        scanAlbums && result == null,
        if (hasCues) cuePreviews else emptyMap(),
        progress,
    )
}

@Composable
internal fun <T> rememberMusicFolder(
    onScanning: (Boolean) -> Unit,
    folderKey: MusicFolderKey?,
    files: List<T>,
    group: Boolean,
    fileListing: Boolean,
    musicMode: Boolean,
    tagSort: Int = 0,
    promotion: (T) -> com.hippo.ehviewer.library.PromotedMusic?,
    covers: List<T>,
    enabled: Boolean,
    name: (T) -> String,
    source: (T) -> BrowseCover,
    size: (T) -> Long,
    modified: (T) -> Long,
    fileFolder: ((T) -> MusicFolderKey)? = null,
    collectAlbumTags: Boolean = false,
    indexedTags: ((T) -> MusicTags?)? = null,
    trackCover: ((T) -> BrowseCover?)? = null,
    lastOpened: Map<in T, Long> = emptyMap<T, Long>(),
): MusicFolder<T> {
    val promoted = remember(files) { files.mapNotNull { file -> promotion(file)?.let { file to it.folder } }.toMap() }
    val tracks = remember(files, source, covers, folderKey, fileFolder, indexedTags, trackCover) {
        val cover = musicCover(covers.associateBy(name))?.let(source)
        files.filter { isMusic(name(it)) || isPlaylist(name(it)) }.mapNotNull {
            val location = source(it)
            if (location is BrowseCover.Local || location is BrowseCover.Smb || location is BrowseCover.WebDav) {
                val origin = promotion(it)
                val key = fileFolder?.invoke(it) ?: if (origin == null) folderKey else folderKey?.copy(dir = listOf(folderKey.dir, origin.folder).filter(String::isNotEmpty).joinToString("/"))
                val artwork = if (origin == null) trackCover?.invoke(it) ?: cover else origin.cover?.let { location.sibling(it) }
                it to MusicTrack(name(it), location, size(it), modified(it), artwork, folderKey = key, indexedTags = indexedTags?.invoke(it))
            } else {
                null
            }
        }.toMap()
    }
    // Auto and Music share the current directory. Changing which subfolders are
    // promoted must not cancel its in-flight reads or discard completed groups.
    val charset by Settings.ebookCharset.collectAsState()
    val scan = enabled && !fileListing
    val entries = remember(files, tracks) { tracks.toList() }
    val local = if (scan) {
        rememberFolderScan(
            remember(entries) { entries.filterNot { it.first in promoted } },
            emptyMap(),
            charset,
        )
    } else {
        null
    }
    val children = if (scan && promoted.isNotEmpty()) {
        rememberFolderScan(
            remember(entries) { entries.filter { it.first in promoted } },
            promoted,
            charset,
        )
    } else {
        null
    }
    return androidx.compose.runtime.key(folderKey, entries, enabled, fileListing, collectAlbumTags && group) {
        val songs = remember { tracks.filterValues { !isPlaylist(it.name) } }
        val scans = listOfNotNull(local, children)
        val readingCues = scans.any { it.previews == null }
        val grouping = readingCues || scans.any { it.reading }
        val progress = remember(local?.progress, children?.progress) { scans.map { it.progress } }
        val result = remember(local?.groups, children?.groups) {
            if (!scan || (scans.all { it.groups.isNullOrEmpty() } && scans.any { it.reading })) {
                null
            } else {
                val byFolder = scans.flatMap { it.groups.orEmpty() }.groupBy { promoted[it.first()] }
                songs.keys.map { promoted[it] }.distinct().flatMap { byFolder[it].orEmpty() }
            }
        }
        val cuePreviews = remember(local?.previews, children?.previews) {
            local?.previews.orEmpty() + children?.previews.orEmpty()
        }
        val order = if (musicMode) tagSort else 0
        // A saved tag sort needs metadata before the first frame of music rows.
        // A manual sort can keep the existing rows visible and animate into place.
        val needTags = scan && (collectAlbumTags || order != 0)
        val enteredWithTagSort = remember { needTags }
        val sorted by produceState<Pair<List<List<T>>, Map<T, MusicSortTags>>?>(
            null,
            result,
            needTags,
            group,
            cuePreviews,
            readingCues,
        ) {
            if (!needTags || result == null || readingCues) return@produceState
            value = result to withContext(Dispatchers.IO) {
                val grouped = group && (promoted.isNotEmpty() || result.size > 1)
                val previews = cuePreviews
                val backing = previews.values.mapNotNullTo(mutableSetOf()) { it.album?.tracks?.firstOrNull()?.source }
                val keys = buildList {
                    for (files in result) {
                        for (file in files) {
                            if (tracks.getValue(file).source in backing) continue
                            add(file)
                            if (grouped) break
                        }
                    }
                    tracks.filterValues { it.isDisc }.keys.forEach(::add)
                    previews.filterValues { it.album != null }.keys.forEach(::add)
                }
                val values = scanMusicTags(keys.size) { i ->
                    val key = keys[i]
                    val track = tracks.getValue(key)
                    val cue = previews[key]?.album?.tracks?.firstOrNull()
                    val tags = cue?.displayTags(ProbePriority.Grouping) ?: track.indexedTags ?: track.readTags(ProbePriority.Grouping)
                    val entry = cue?.entry ?: tags.cue?.firstOrNull()
                    val artist = sequenceOf(entry?.albumArtist, tags.albumArtist, entry?.artist, tags.artist).firstOrNull { !it.isNullOrBlank() }
                    MusicSortTags(
                        artist.orEmpty().trim(),
                        tags.albumYear(entry),
                        entry?.album ?: tags.album,
                        tags.title,
                        if (collectAlbumTags && cue == null) track.embeddedAlbum(tags) else null,
                        disc = tags.disc,
                        number = tags.number,
                    )
                }
                keys.indices.associate { keys[it] to values[it] }
            }
        }
        // Commit a batch and its sort keys together, keeping the previous rows during tag lookup.
        val sortTags = sorted?.second
        val displayed = if (needTags) sorted?.first else result
        val scanning = grouping || (needTags && displayed != result)
        if (scanning) {
            LaunchedEffect(folderKey, progress) {
                // Avoid flashing the refresh indicator when restoring a cached album.
                delay(120)
                onScanning(true)
                try {
                    delay(380)
                    MusicScanProgress.current = progress
                    awaitCancellation()
                } finally {
                    if (MusicScanProgress.current === progress) MusicScanProgress.current = null
                    onScanning(false)
                }
            }
        }
        val preview = group && enabled && promoted.isNotEmpty()
        val initial = remember(preview) {
            if (preview) {
                songs.keys.groupBy { promoted[it] to it.takeUnless(promoted::containsKey) }.values.toList()
            } else {
                songs.keys.map { listOf(it) }
            }
        }
        val resolved = remember(displayed) { displayed?.let { tracks.withAlbumCovers(it) } ?: tracks }
        remember(group, displayed, cuePreviews, sortTags, order, grouping, lastOpened) {
            val groups = when {
                !group -> initial
                displayed != null -> displayed
                scan && grouping -> emptyList()
                else -> initial
            }
            val ready = (group && displayed != null) || songs.size <= 1
            val grouped = preview || (group && ready && groups.size > 1)
            val previews = cuePreviews.mapValues { (file, preview) ->
                val album = preview.album
                if (album == null || resolved[file]?.preferEmbedded != true) return@mapValues preview
                CuePreview(album.preferEmbeddedArt())
            }
            MusicFolder(
                resolved, groups, enabled, grouped, !ready || grouping, promoted, previews, fileListing, sortTags.orEmpty(), order,
                lastOpened = lastOpened,
                awaitingInitialSort = enteredWithTagSort && needTags && sortTags == null,
            )
        }
    }
}

internal data class MusicAlbum(val title: String, val tracks: List<MusicTrack>) {
    fun preferEmbeddedArt(): MusicAlbum = copy(tracks = tracks.map { it.copy(preferEmbedded = true) })
}

internal fun <T : BrowseVisibility> LazyGridScope.musicAlbums(
    folder: MusicFolder<T>,
    grid: Boolean,
    open: (MusicAlbum) -> Unit,
    albumPicks: (List<T>) -> List<FolderPick>,
    animateItems: Boolean,
    key: (T) -> String,
    render: @Composable (T, Boolean, Boolean, Modifier) -> Unit,
) {
    browseItems(folder.rows, key = { key(it.first()) }) { entries ->
        val modifier = if (animateItems) Modifier.animateItem() else Modifier
        val first = entries.first()
        if (!folder.grouped || first in folder.discAlbums || (entries.size == 1 && first !in folder.promoted)) {
            render(first, grid, false, modifier)
        } else {
            val tracks = entries.map(folder.tracks::getValue)
            MusicCell(
                tracks.first(),
                tracks,
                grid,
                modifier = modifier.hiddenBadge(entries.all { it.isHidden }, grid),
                browser = folder,
                open = open,
                scanOnPlay = folder.scanOnPlay,
                albumFallback = folder.promoted[first],
                selectAlbum = {
                    FolderSelectHost.current?.apply {
                        val items = albumPicks(entries)
                        enter()
                        selectThese(items)
                    }
                },
            )
        }
    }
}

@Composable
internal fun MusicCell(
    track: MusicTrack,
    queue: List<MusicTrack>,
    grid: Boolean,
    modifier: Modifier = Modifier,
    browser: MusicFolder<*>,
    open: ((MusicAlbum) -> Unit)? = null,
    enabled: Boolean = true,
    overflow: BrowseOverflowActions? = null,
    openPlaylist: ((MusicAlbum) -> Unit)? = null,
    scanOnPlay: Boolean = false,
    albumFallback: String? = null,
    cue: MusicAlbum? = null,
    useFileName: Boolean = false,
    showTrackNumber: Boolean = true,
    playlistTitle: String? = null,
    selectAlbum: (() -> Unit)? = null,
) {
    val player = LocalMusicPlayer.current
    val tags = if (useFileName) MusicTags() else rememberTags(track, enabled || track.isDisc && track.entry != null)
    val embedded = cue ?: remember(track, tags) { track.embeddedAlbum(tags) }
    val cueTags = cue?.let { rememberTags(it.tracks.first(), enabled) }
    val artwork: @Composable (Modifier) -> Unit = { mod ->
        if (track.preferEmbedded && cueTags?.art != null) {
            MusicArt(cueTags.art, mod, track.cover)
        } else if (cue == null || !enabled) {
            MusicArt(tags.art, mod, track.cover.takeIf { enabled })
        } else {
            val first = cue.tracks.first()
            val cover = track.cover ?: first.cover
            val loaded = remember(cover) { mutableStateOf(false) }
            Box(mod) {
                if (!loaded.value) MusicArt(cueTags?.art, Modifier.fillMaxSize(), null)
                if (cover != null) BrowseCoverThumb(cover, Modifier.fillMaxSize(), loaded = loaded)
            }
        }
    }
    val title = when {
        useFileName -> track.name
        playlistTitle != null -> playlistTitle
        embedded != null -> embedded.title
        open != null -> tags.albumTitle(albumFallback ?: stringResource(R.string.music_title))
        else -> tags.caption(track.name, showTrackNumber)
    }
    val trackDetails = listOfNotNull(tags.artist, tags.album).joinToString(" · ")
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun load(mode: MusicOpenMode?) {
        scope.launch {
            val album = cue ?: withContext(Dispatchers.IO) { runCatching { track.loadPlaylist(queue) }.getOrNull() }
            if (album == null) {
                if (track.isDisc && mode != null) {
                    val video = when (val location = track.source) {
                        is BrowseCover.Local -> InternalVideoSource.Local(location.path.toString())
                        is BrowseCover.Smb -> InternalVideoSource.Smb(location.sourceId, location.remoteRelativeFile)
                        is BrowseCover.WebDav -> InternalVideoSource.WebDav(location.sourceId, location.remoteRelativeFile)
                        else -> null
                    }
                    if (video != null && runCatching {
                            OpenFileExternally.launchInternalVideo(context, video, emptyList(), track.name, video.mimeType)
                            OpenFileExternally.scheduleRecordVideoPlaybackHistory(video)
                        }.isSuccess
                    ) {
                        return@launch
                    }
                }
                Toast.makeText(context, if (track.isDisc) R.string.video_disc_error else R.string.music_invalid_playlist, Toast.LENGTH_SHORT).show()
            } else if (mode == null) {
                openPlaylist?.invoke(album)
            } else if (mode == MusicOpenMode.PlayAlbum) {
                player.playFromBrowser(album.tracks, 0, resumeAlbum = true, browser = browser)
            } else {
                player.appendTracks(album.tracks, browser)
            }
        }
    }
    val playlist = embedded == null && track.entry == null && isPlaylist(track.name)
    val singleTrack = open == null && !playlist && embedded == null
    fun openMusic(mode: MusicOpenMode) {
        if (mode == MusicOpenMode.AddTrack && singleTrack) {
            player.appendTrack(track, browser)
        } else if (playlist) {
            load(mode)
        } else {
            scope.launch {
                // A tap can precede the first metadata probe, especially over SMB.
                val album = embedded ?: if (track.entry == null && track.name.endsWith(".flac", true)) {
                    track.embeddedAlbum(track.readTags(ProbePriority.Playback))
                } else {
                    null
                }
                if (mode != MusicOpenMode.PlayAlbum) {
                    val tracks = when {
                        album != null -> album.tracks
                        scanOnPlay -> withContext(Dispatchers.IO) { folderAlbum(queue, track) }
                        else -> queue
                    }
                    player.appendTracks(tracks, browser)
                } else if (album != null) {
                    player.playFromBrowser(album.tracks, 0, resumeAlbum = true, browser = browser)
                } else if (scanOnPlay) {
                    player.playFromBrowser(listOf(track), 0, folder = queue, browser = browser)
                } else {
                    player.playFromBrowser(queue, queue.indexOf(track).coerceAtLeast(0), resumeAlbum = open != null, browser = browser)
                }
            }
        }
    }
    val play = { openMusic(player.openMode) }
    val playlistTracks: suspend () -> List<MusicTrack> = {
        when {
            embedded != null -> embedded.tracks
            playlist -> track.loadPlaylist(queue).tracks
            open != null -> queue
            else -> listOf(track)
        }
    }
    val openFolder = LocalOpenMusicFolder.current
    val actions = (overflow ?: BrowseOverflowActions(onUnsupported = {}, musicOnly = true)).copy(
        onPlay = { openMusic(MusicOpenMode.PlayAlbum) },
        onOpenFolder = openFolder?.let { navigate -> { navigate(track.folderTarget()) } } ?: overflow?.onOpenFolder,
        playlistSource = PlaylistSource(playlistTracks),
        onFavorite = { player.addFavorite(playlistTracks) },
        onAddAlbum = { openMusic(MusicOpenMode.AddAlbum) },
        onAddTrack = if (singleTrack) ({ openMusic(MusicOpenMode.AddTrack) }) else null,
    )
    val longClick: () -> Unit = {
        when {
            embedded != null -> (openPlaylist ?: open)?.invoke(embedded)
            playlist -> load(null)
            open != null -> open(MusicAlbum(title, queue))
            player.openMode == MusicOpenMode.PlayAlbum -> openMusic(MusicOpenMode.AddTrack)
            else -> openMusic(MusicOpenMode.PlayAlbum)
        }
    }
    if (grid) {
        val caption = if (!useFileName && (embedded != null || open != null)) {
            val fallback = albumFallback ?: if (embedded != null) track.name.substringBeforeLast('.') else stringResource(R.string.music_title)
            (cueTags ?: tags).albumGridCaption(fallback, embedded?.tracks?.firstOrNull()?.entry)
        } else {
            null
        }
        BrowseFileGridItem(
            name = caption?.first ?: title,
            onCaptionLongClick = selectAlbum ?: actions.selectKey?.let {
                { FolderSelectHost.current?.enter(actions.toPick()) }
            },
            musicDetails = caption?.second ?: trackDetails,
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = actions,
            artwork = {
                Box(Modifier.fillMaxSize()) {
                    artwork(Modifier.fillMaxSize())
                    if (embedded == null && open != null && queue.isNotEmpty()) {
                        com.hippo.ehviewer.ui.main.GridCountBadge(queue.size.toString(), Modifier.align(Alignment.TopEnd))
                    } else if (playlist || embedded != null) {
                        MusicCoverBadge(embedded != null || track.isDisc)
                    }
                }
            },
        )
    } else {
        val groupedAlbum = open != null
        val sourceName = if (groupedAlbum) {
            albumFallback?.takeIf { it.isNotBlank() } ?: when (val source = track.source) {
                is BrowseCover.Local -> source.path.parent?.name.orEmpty()
                is BrowseCover.Smb -> source.remoteRelativeFile.substringBeforeLast('/', "").substringAfterLast('/')
                is BrowseCover.WebDav -> source.remoteRelativeFile.substringBeforeLast('/', "").substringAfterLast('/')
                else -> ""
            }
        } else {
            track.name
        }
        BrowseFileRow(
            name = title,
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = actions,
            fileName = sourceName,
            showFileName = sourceName.isNotBlank() && (track.entry == null || (track.playlist != null && !track.playlist.name.endsWith(".cue", true))),
            typeLabel = if (groupedAlbum) stringResource(R.string.music_sort_album) else browseFileExtensionLabel(track.name),
            durationMs = if (groupedAlbum) null else tags.durationMs,
            sizeBytes = if (groupedAlbum) queue.sumOf { it.size.coerceAtLeast(0L) } else track.size,
            lastModifiedMs = if (groupedAlbum) queue.maxOfOrNull { it.modified } ?: 0L else track.modified,
            musicDetails = if (open != null || embedded != null) {
                stringResource(R.string.music_tracks, embedded?.tracks?.size ?: queue.size)
            } else {
                trackDetails
            },
            artwork = artwork,
        )
    }
}

@Composable
internal fun MusicAlbumList(album: MusicAlbum, state: LazyGridState, modifier: Modifier, browser: MusicFolder<*>, hidden: (MusicTrack) -> Boolean, fileOverflow: (MusicTrack) -> BrowseOverflowActions?) {
    FastScrollLazyVerticalGrid(
        columns = GalleryGridDefaults.listColumns(),
        state = state,
        modifier = modifier,
        contentPadding = GalleryGridDefaults.listVerticalContentPadding(),
    ) {
        items(album.tracks) { song ->
            MusicCell(
                song,
                album.tracks,
                false,
                modifier = Modifier.hiddenBadge(hidden(song), grid = false),
                browser = browser,
                overflow = fileOverflow(song),
            )
        }
    }
}
