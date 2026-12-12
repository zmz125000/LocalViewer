package com.hippo.ehviewer.ui.music

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseFileGridItem
import com.hippo.ehviewer.ui.main.BrowseFileRow
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val cache = object : LruCache<MusicTrack, MusicTags>(16 * 1024 * 1024) {
    override fun sizeOf(key: MusicTrack, value: MusicTags) = 1024 + (value.art?.allocationByteCount ?: 0)
}
private val probes = Dispatchers.IO.limitedParallelism(2)

private suspend fun MusicTrack.readTags(): MusicTags = cache.get(this) ?: withContext(probes) {
    val result = runCatching { tags() }.getOrNull()
    currentCoroutineContext().ensureActive()
    if (result != null) cache.put(this@readTags, result)
    result ?: MusicTags()
}

@Composable
internal fun rememberTags(track: MusicTrack, enabled: Boolean = true): MusicTags {
    val tags by androidx.compose.runtime.key(track, enabled) {
        produceState(MusicTags()) {
            value = if (enabled) track.readTags() else MusicTags()
        }
    }
    return tags
}

@Composable
internal fun MusicArt(art: Bitmap?, modifier: Modifier) {
    if (art != null) {
        Image(art.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Default.MusicNote, null, Modifier.size(32.dp))
        }
    }
}

internal class MusicFolder<T>(
    val tracks: Map<T, MusicTrack>,
    val albums: List<List<T>>,
    val enabled: Boolean,
) {
    val queue = tracks.values.toList()
}

@Composable
internal fun <T> rememberMusicFolder(
    files: List<T>,
    group: Boolean,
    enabled: Boolean,
    name: (T) -> String,
    source: (T) -> BrowseCover,
    size: (T) -> Long,
    modified: (T) -> Long,
): MusicFolder<T> {
    val tracks = remember(files, source) {
        files.filter { isMusic(name(it)) }.mapNotNull {
            val cover = source(it)
            if (cover is BrowseCover.Local || cover is BrowseCover.Smb || cover is BrowseCover.WebDav) {
                it to MusicTrack(name(it), cover, size(it), modified(it))
            } else {
                null
            }
        }.toMap()
    }
    return androidx.compose.runtime.key(tracks, files, group, enabled) {
        val albums by produceState<List<List<T>>>(emptyList()) {
            if (group && enabled && tracks.isNotEmpty()) {
                val tags = tracks.mapValues { it.value.readTags().copy(art = null) }
                value = tracks.keys.groupBy { tags[it]?.album to tags[it]?.albumArtist }.values.map { album ->
                    album.sortedWith(compareBy({ tags[it]?.disc ?: 1 }, { tags[it]?.number ?: Int.MAX_VALUE }))
                }
            }
        }
        remember(albums) { MusicFolder(tracks, albums, enabled) }
    }
}

internal fun <T> LazyGridScope.musicAlbums(folder: MusicFolder<T>, grid: Boolean) {
    if (folder.albums.isEmpty()) return
    item(key = "music-header", span = { GridItemSpan(maxLineSpan) }) {
        BrowseSectionHeader(stringResource(R.string.music_title))
    }
    items(folder.albums) { entries ->
        val tracks = entries.map { folder.tracks.getValue(it) }
        MusicCell(tracks.first(), tracks, grid, album = true)
    }
}

@Composable
internal fun MusicCell(
    track: MusicTrack,
    queue: List<MusicTrack>,
    grid: Boolean,
    modifier: Modifier = Modifier,
    album: Boolean = false,
    enabled: Boolean = true,
    overflow: BrowseOverflowActions? = null,
    external: (() -> Unit)? = null,
    dismiss: (() -> Unit)? = null,
) {
    val player = LocalMusicPlayer.current
    val tags = rememberTags(track, enabled)
    var showGrid by remember(queue) { mutableStateOf(false) }
    val title = if (album && queue.size > 1) tags.album ?: stringResource(R.string.music_title) else tags.title ?: track.name
    val details = if (album && queue.size > 1) {
        listOfNotNull(tags.albumArtist ?: tags.artist, stringResource(R.string.music_tracks, queue.size))
    } else {
        listOfNotNull(tags.artist, tags.album, track.name.substringAfterLast('.').uppercase())
    }.joinToString(" · ")
    val play: () -> Unit = {
        player.play(queue, queue.indexOf(track).coerceAtLeast(0))
        dismiss?.invoke()
    }
    val longClick = external ?: { showGrid = true }
    if (grid) {
        BrowseFileGridItem(
            name = "$title\n$details",
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = overflow,
            artwork = { MusicArt(tags.art, Modifier.fillMaxSize()) },
        )
    } else {
        BrowseFileRow(
            name = title,
            modifier = modifier,
            onClick = play,
            onLongClick = longClick,
            overflow = overflow,
            fileName = track.name,
            sizeBytes = track.size,
            lastModifiedMs = track.modified,
            musicDetails = details,
            artwork = { MusicArt(tags.art, it) },
        )
    }
    if (showGrid) {
        Dialog(onDismissRequest = { showGrid = false }) {
            Surface(shape = androidx.compose.material3.MaterialTheme.shapes.large) {
                LazyVerticalGrid(GridCells.Adaptive(124.dp), Modifier.fillMaxWidth().heightIn(max = 500.dp)) {
                    items(queue) { song ->
                        MusicCell(song, queue, true, external = { showGrid = false }, dismiss = { showGrid = false })
                    }
                }
            }
        }
    }
}
