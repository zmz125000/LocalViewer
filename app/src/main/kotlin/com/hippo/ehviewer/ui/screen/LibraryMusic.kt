package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.R
import com.hippo.ehviewer.library.BrowseChild
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.DEVICE_MUSIC_PATH
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.MediaStoreVolumePath
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.PromotedMusic
import com.hippo.ehviewer.library.externalStorageVolumeId
import com.hippo.ehviewer.library.isMediaStoreRootUri
import com.hippo.ehviewer.library.isPrimaryExternalDocument
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.safTreeDocumentId
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicAlbumList
import com.hippo.ehviewer.ui.music.MusicCell
import com.hippo.ehviewer.ui.music.isMusic
import com.hippo.ehviewer.ui.music.isPlaylist
import com.hippo.ehviewer.ui.music.musicCover
import com.hippo.ehviewer.ui.music.rememberMusicFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path

private data class LibrarySong(val file: BrowseChild, val folder: MusicFolderKey, val label: String, val cover: String?)

// Match physical tracks across overlapping grants. Prefer SAF for sidecar artwork and CUEs.
internal fun musicRootPrefix(tree: String): String? {
    if (tree == DEVICE_MUSIC_URI) return ""
    if (!tree.startsWith("content://com.android.externalstorage.documents/tree/")) return null
    val id = safTreeDocumentId(tree) ?: return null
    val volume = externalStorageVolumeId(id)
    if (volume == null && !isPrimaryExternalDocument(id)) return null
    return MediaStoreVolumePath.parent(volume, id.substringAfter(':'))
}

private suspend fun librarySongs(roots: List<LibraryRootEntity>, hidden: Boolean, manual: Set<String>): List<LibrarySong> {
    val songs = linkedMapOf<String, LibrarySong>()
    for (root in roots.filter { it.isLibraryRole }.sortedBy { it.treeUri == DEVICE_MUSIC_URI }) {
        val prefix = musicRootPrefix(root.treeUri)
        fun visible(relative: String) = hidden || !BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(root.id, relative), manual)
        fun add(dir: String, files: List<BrowseChild>) {
            val cover = musicCover(files.associateBy { it.name })?.name
            val folder = MusicFolderKey("local", root.id, dir)
            val label = dir.substringAfterLast('/').ifEmpty { root.displayName }
            for (file in files) {
                if (isMusic(file.name) || isPlaylist(file.name)) {
                    val key = if (prefix == null) file.path.toString() else listOf(prefix, dir, file.name).filter(String::isNotEmpty).joinToString("/")
                    songs.putIfAbsent(key, LibrarySong(file, folder, label, cover))
                }
            }
        }
        try {
            if (root.treeUri == DEVICE_MUSIC_URI) {
                val files = MediaStoreFs.deviceMusic().groupBy { it.path.parent.toString().removePrefix(DEVICE_MUSIC_PATH).trim('/') }
                for ((dir, entries) in files) {
                    currentCoroutineContext().ensureActive()
                    add(dir, entries.mapNotNull {
                        val relative = "$dir/${it.name}".trimStart('/')
                        if (!visible(relative) || (!hidden && BrowseManualHidePersist.hasDotHiddenSegment(relative))) return@mapNotNull null
                        BrowseChild(it.name, false, it.path, it.size, it.lastModifiedMs)
                    })
                }
            } else if (!isMediaStoreRootUri(root.treeUri)) {
                // Read the granted tree even when its image/video listing uses MediaStore.
                val start = LocalLibrary.rootPath(root.copy(accessMode = LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE)) ?: continue
                val pending = ArrayDeque<Pair<Path, String>>()
                val visited = hashSetOf<Path>()
                pending.add(start to "")
                while (pending.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val (path, dir) = pending.removeFirst()
                    if (!visited.add(path)) continue
                    val children = try {
                        path.listBrowseChildrenRaw(overlayMediaStore = false, lightSafMeta = true)
                    } catch (e: SecurityException) {
                        logcat("LibraryMusic", e)
                        continue
                    }
                    if (!hidden && children.any { it.name.equals(".nomedia", true) }) continue
                    add(dir, children.filter {
                        val relative = "$dir/${it.name}".trimStart('/')
                        if ((!hidden && it.hidden) || !visible(relative)) return@filter false
                        if (it.isDirectory) pending.add(it.path to relative)
                        !it.isDirectory
                    })
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat("LibraryMusic", e)
        }
    }
    return songs.values.sortedWith { a, b ->
        naturalCompare(a.label, b.label).takeIf { it != 0 } ?: naturalCompare(a.file.name, b.file.name)
    }
}

@Composable
internal fun LibraryMusic(
    roots: List<LibraryRootEntity>,
    grid: Boolean,
    padding: PaddingValues,
    query: String,
    refresh: Int,
    hidden: Boolean,
    manual: Set<String>,
    modifier: Modifier,
    onClose: () -> Unit,
    onAdd: () -> Unit,
) {
    val files by produceState<List<LibrarySong>?>(null, roots, refresh, hidden, manual) {
        value = null
        value = withContext(Dispatchers.IO) { librarySongs(roots, hidden, manual) }
    }
    var scanning by remember { mutableStateOf(false) }
    val music = rememberMusicFolder(
        onScanning = { scanning = it },
        folderKey = null,
        files = files.orEmpty(),
        group = true,
        fileListing = false,
        musicMode = true,
        promotion = { PromotedMusic("${it.folder.sourceId}/${it.folder.dir}", it.cover) },
        covers = emptyList(),
        enabled = true,
        name = { it.file.name },
        source = { BrowseCover.Local(it.file.path) },
        size = { it.file.size },
        modified = { it.file.lastModifiedMs },
        fileFolder = { it.folder },
    )
    var album by remember(files) { mutableStateOf<MusicAlbum?>(null) }
    val state = rememberLazyGridState()
    album?.let {
        BackHandler { album = null }
        MusicAlbumList(it, rememberLazyGridState(), modifier.padding(padding), music, { false }, { null })
        return
    }
    val rows = remember(music, query) {
        (music.rows + music.playlists.map { listOf(it) }).filter { row ->
            query.isBlank() || row.any { it.label.contains(query, true) || it.file.name.contains(query, true) }
        }
    }
    val spacing = if (grid) GalleryGridDefaults.spacedBy() else Arrangement.spacedBy(0.dp)
    FastScrollLazyVerticalGrid(
        columns = if (grid) GalleryGridDefaults.columns() else GalleryGridDefaults.listColumns(),
        modifier = modifier.fillMaxSize(),
        state = state,
        contentPadding = if (grid) GalleryGridDefaults.contentPadding(padding) else padding,
        verticalArrangement = spacing,
        horizontalArrangement = spacing,
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            BrowseSectionHeader(stringResource(R.string.music_title), onClick = onClose)
        }
        if (files == null || scanning) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
        } else if (rows.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.music_empty_folder), Modifier.padding(16.dp))
            }
            if (query.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                Button(onClick = onAdd) { Text(stringResource(com.ehviewer.core.i18n.R.string.add_media_source)) }
            }
        }
        items(rows, key = { it.first().file.path.toString() }) { row ->
            val file = row.first()
            val track = music.tracks.getValue(file)
            val grouped = file !in music.discAlbums && !isPlaylist(track.name)
            MusicCell(
                track, if (grouped) row.map(music.tracks::getValue) else music.queueFor(track), grid,
                browser = music,
                open = if (grouped) ({ album = it }) else null,
                openPlaylist = { album = it },
                scanOnPlay = music.scanOnPlay,
                folderTracks = music.siblings(track),
                albumFallback = file.label,
                cue = music.cueAlbums[file],
                playlistTitle = music.playlistTitle(file),
            )
        }
    }
}
