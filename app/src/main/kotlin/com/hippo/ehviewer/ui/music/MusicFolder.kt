package com.hippo.ehviewer.ui.music

import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.IndexedMusic
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseCoverThumb
import com.hippo.ehviewer.ui.main.BrowseFileGridItem
import com.hippo.ehviewer.ui.main.BrowseFileRow
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.CoverImage
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cache = LruCache<MusicTrack, MusicTags>(2048)
internal fun cachedMusicArt(source: BrowseCover): String? = cache.snapshot().entries
    .lastOrNull { it.key.source == source }?.value?.art?.takeIf { File(it).isFile }

private val probes = MusicProbeQueue<BrowseCover>()

internal suspend fun MusicTrack.readTags(priority: ProbePriority = ProbePriority.Visible): MusicTags = withContext(Dispatchers.IO) {
    cachedTags() ?: probes.run(source, priority) {
        cachedTags() ?: probeTags()
    }
}

private suspend fun MusicTrack.cachedTags(): MusicTags? {
    val cached = cache.get(this) ?: folderKey?.let { NetworkFolderIndexCache.musicTags(it, name) }
        ?.takeIf { it.size == size && it.modified == modified }?.tags ?: return null
    if (cached.durationMs == null) return null
    if (cached.cue == null && name.endsWith(".flac", true)) return null
    if (cached.art != null && !File(cached.art).isFile) return null
    cache.put(this, cached)
    return cached
}

private suspend fun MusicTrack.probeTags(): MusicTags {
    val result = runCatching { tags() }.getOrNull()
    currentCoroutineContext().ensureActive()
    if (result != null) {
        cache.put(this, result)
        if (folderKey != null) {
            NetworkFolderIndexCache.musicTags(folderKey, name, IndexedMusic(size, modified, result))
        }
    }
    return result ?: MusicTags()
}

internal suspend fun MusicTrack.displayTags(priority: ProbePriority = ProbePriority.Playback): MusicTags {
    val track = this
    val tags = if (track.streamUrl == null && !isPlaylist(track.name)) {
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
    )
}

@Composable
internal fun rememberTags(track: MusicTrack, enabled: Boolean = true, priority: ProbePriority = ProbePriority.Visible): MusicTags {
    val tags by androidx.compose.runtime.key(track, enabled, priority) {
        produceState(track.withEntryTags(MusicTags())) {
            value = if (enabled) track.displayTags(priority) else MusicTags()
        }
    }
    val untitled = track.untitledCueNumber() ?: return tags
    return tags.copy(title = stringResource(R.string.music_track_number, untitled), number = null)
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

internal fun <T> musicCover(files: Map<String, T>): T? {
    val byName = files.mapKeys { it.key.lowercase() }
    return listOf("cover", "folder", "front", "album", "albumart", "artwork").firstNotNullOfOrNull { base ->
        listOf("jpg", "jpeg", "png", "webp").firstNotNullOfOrNull { ext -> byName["$base.$ext"] }
    }
}

internal class MusicFolder<T>(
    val tracks: Map<T, MusicTrack>,
    val albums: List<List<T>>,
    val enabled: Boolean,
    val grouped: Boolean,
    val scanOnPlay: Boolean,
) {
    val playlists = tracks.filterValues { it.isDisc || isPlaylist(it.name) }.keys.toList()
    val queue = (albums.singleOrNull() ?: albums.flatten()).map { tracks.getValue(it) }

    // When grouped, only single-song albums and playlist files use the file renderer.
    fun queueFor(track: MusicTrack) = if (grouped && !isPlaylist(track.name)) listOf(track) else queue

    private val entriesBySource by lazy { tracks.entries.associate { it.value.source to it.key } }

    fun fileFor(track: MusicTrack): T? = if (track.streamUrl == null) entriesBySource[track.source] else null
}

@Composable
internal fun <T> rememberMusicFolder(
    folderKey: MusicFolderKey?,
    files: List<T>,
    group: Boolean,
    covers: List<T>,
    enabled: Boolean,
    name: (T) -> String,
    source: (T) -> BrowseCover,
    size: (T) -> Long,
    modified: (T) -> Long,
): MusicFolder<T> {
    val candidates = remember(files, source, covers, folderKey) {
        val cover = musicCover(covers.associateBy(name))?.let(source)
        files.filter { isMusic(name(it)) || isPlaylist(name(it)) || name(it).endsWith(".iso", true) }.mapNotNull {
            val location = source(it)
            if (location is BrowseCover.Local || location is BrowseCover.Smb || location is BrowseCover.WebDav) {
                it to MusicTrack(name(it), location, size(it), modified(it), cover, folderKey = folderKey)
            } else {
                null
            }
        }.toMap()
    }
    // Ordinary ISO images remain files. Only promote discs with a readable stereo TOC.
    val tracks by androidx.compose.runtime.key(candidates) {
        val ordinary = remember { candidates.filterValues { !it.isDisc } }
        produceState(ordinary) {
            if (ordinary.size != candidates.size) {
                value = candidates.filterValues { !it.isDisc || !it.readTags(ProbePriority.Grouping).cue.isNullOrEmpty() }
            }
        }
    }
    return androidx.compose.runtime.key(tracks, files, group, enabled) {
        val songs = remember { tracks.filterValues { !it.isDisc && !isPlaylist(it.name) } }
        val initial = remember { songs.keys.map { listOf(it) } }
        val result by produceState<List<List<T>>?>(null) {
            if (group && enabled && songs.size > 1) {
                val tags = songs.mapValues { it.value.readTags(ProbePriority.Grouping) }
                value = songs.keys.groupBy {
                    val tag = tags.getValue(it)
                    Triple(tag.album, tag.albumArtist, it.takeUnless { tag.cue.isNullOrEmpty() })
                }.values.map { album ->
                    album.sortedWith(compareBy({ tags[it]?.disc ?: 1 }, { tags[it]?.number ?: Int.MAX_VALUE }))
                }
            }
        }
        remember(result) { MusicFolder(tracks, result ?: initial, enabled, (result?.size ?: 0) > 1, result == null && songs.size > 1) }
    }
}

internal data class MusicAlbum(val title: String, val tracks: List<MusicTrack>, val folderTracks: List<MusicTrack> = tracks)

internal fun <T> LazyGridScope.musicAlbums(
    folder: MusicFolder<T>,
    grid: Boolean,
    compact: Boolean,
    collapsed: Set<BrowseFolderSection>,
    toggle: (BrowseFolderSection) -> Unit,
    open: (MusicAlbum) -> Unit,
    render: @Composable (T, Boolean, Boolean, Modifier) -> Unit,
) {
    val section = BrowseFolderSection.Music
    item(key = "music-header", span = { GridItemSpan(maxLineSpan) }) {
        BrowseSectionHeader(
            stringResource(R.string.music_title),
            section = section,
            compactTop = compact && !Settings.gridCards.collectAsState().value,
            onClick = { toggle(section) },
        )
    }
    if (section in collapsed) return
    items(folder.playlists) { render(it, grid, false, Modifier) }
    if (!folder.grouped) {
        items(folder.albums.flatten()) { render(it, grid, false, Modifier) }
    } else {
        items(folder.albums) { entries ->
            if (entries.size == 1) {
                render(entries.single(), grid, false, Modifier)
            } else {
                val tracks = entries.map { folder.tracks.getValue(it) }
                MusicCell(tracks.first(), tracks, grid, open = open, folderTracks = folder.queue)
            }
        }
    }
}

@Composable
internal fun MusicCell(
    track: MusicTrack,
    queue: List<MusicTrack>,
    grid: Boolean,
    modifier: Modifier = Modifier,
    open: ((MusicAlbum) -> Unit)? = null,
    enabled: Boolean = true,
    overflow: BrowseOverflowActions? = null,
    external: (() -> Unit)? = null,
    openPlaylist: ((MusicAlbum) -> Unit)? = null,
    scanOnPlay: Boolean = false,
    folderTracks: List<MusicTrack> = queue,
) {
    val player = LocalMusicPlayer.current
    val tags = rememberTags(track, enabled || track.isDisc)

    val embedded = remember(track, tags) { track.embeddedAlbum(tags) }
    val title = when {
        embedded != null -> embedded.title
        open != null -> tags.albumTitle(stringResource(R.string.music_title))
        else -> tags.caption(track.name)
    }
    val details = if (open != null || embedded != null) {
        stringResource(R.string.music_tracks, embedded?.tracks?.size ?: queue.size)
    } else {
        listOfNotNull(tags.artist, tags.album).joinToString(" · ")
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun load(mode: MusicOpenMode?) {
        scope.launch {
            val album = withContext(Dispatchers.IO) { runCatching { track.loadPlaylist(queue) }.getOrNull() }
            if (album == null) {
                Toast.makeText(context, R.string.music_invalid_playlist, Toast.LENGTH_SHORT).show()
            } else if (mode == null) {
                openPlaylist?.invoke(album)
            } else if (mode == MusicOpenMode.PlayAlbum) {
                player.play(album.tracks, 0, resumeAlbum = true)
            } else {
                player.appendTracks(album.tracks)
            }
        }
    }
    val playlist = track.entry == null && isPlaylist(track.name)
    val singleTrack = open == null && !playlist && embedded == null && (!track.isDisc || track.entry != null)
    fun openMusic(mode: MusicOpenMode) {
        if (mode == MusicOpenMode.AddTrack && singleTrack) {
            player.appendTrack(track)
        } else if (playlist) {
            load(mode)
        } else {
            scope.launch {
                // A tap can precede the first metadata probe, especially over SMB.
                val album = embedded ?: if (track.entry == null && (track.isDisc || track.name.endsWith(".flac", true))) {
                    track.embeddedAlbum(track.readTags(ProbePriority.Playback))
                } else {
                    null
                }
                if (mode != MusicOpenMode.PlayAlbum) {
                    val tracks = when {
                        album != null -> album.tracks
                        scanOnPlay -> withContext(Dispatchers.IO) { adjacentAlbum(queue, track) }
                        else -> queue
                    }
                    player.appendTracks(tracks)
                } else if (album != null) {
                    player.play(album.tracks, 0, resumeAlbum = true)
                } else if (player.playFolder && open == null && track.entry == null) {
                    player.playFolderTracks(folderTracks, track)
                } else if (scanOnPlay) {
                    player.play(listOf(track), 0, folder = queue)
                } else {
                    player.play(queue, queue.indexOf(track).coerceAtLeast(0), resumeAlbum = open != null)
                }
            }
        }
    }
    val play = { openMusic(player.openMode) }
    val actions = (overflow ?: BrowseOverflowActions(onUnsupported = {}, musicOnly = true)).copy(
        onPlay = { openMusic(MusicOpenMode.PlayAlbum) },
        onAddAlbum = { openMusic(MusicOpenMode.AddAlbum) },
        onAddTrack = if (singleTrack) ({ openMusic(MusicOpenMode.AddTrack) }) else null,
    )
    val longClick: () -> Unit = {
        when {
            embedded != null -> (openPlaylist ?: open)?.invoke(embedded)
            playlist -> load(null)
            external != null -> external()
            else -> open?.invoke(MusicAlbum(title, queue, folderTracks))
        }
    }
    if (grid) {
        BrowseFileGridItem(
            name = title,
            musicDetails = details,
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = actions,
            artwork = {
                Box(Modifier.fillMaxSize()) {
                    MusicArt(tags.art, Modifier.fillMaxSize(), track.cover.takeIf { enabled })
                    if (playlist || embedded != null) {
                        Icon(
                            Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp),
                        )
                    }
                }
            },
        )
    } else {
        BrowseFileRow(
            name = title,
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = actions,
            fileName = track.name,
            showFileName = track.entry == null || (track.playlist != null && !track.playlist.name.endsWith(".cue", true)),
            durationMs = tags.durationMs,
            showFileMetadata = open == null,
            sizeBytes = track.size,
            lastModifiedMs = track.modified,
            musicDetails = details,
            artwork = { MusicArt(tags.art, it, track.cover.takeIf { enabled }) },
        )
    }
}

@Composable
internal fun MusicAlbumList(album: MusicAlbum, state: LazyGridState, modifier: Modifier, fileOverflow: (MusicTrack) -> BrowseOverflowActions?, onBack: () -> Unit) {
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
                overflow = fileOverflow(song),
                external = onBack,
                folderTracks = album.folderTracks,
            )
        }
    }
}
