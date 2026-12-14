package com.hippo.ehviewer.ui.music

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.filterRemoteByContentMode
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.withManualHidden
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath

@Serializable
internal data class MusicLocation(val kind: BrowseFolderId.Kind, val id: Long, val path: String) {
    fun source(): BrowseCover = when (kind) {
        BrowseFolderId.Kind.Local -> BrowseCover.Local(path.toPath())
        BrowseFolderId.Kind.Smb -> BrowseCover.Smb(id, path)
        BrowseFolderId.Kind.WebDav -> BrowseCover.WebDav(id, path)
    }
}

private fun BrowseCover.location() = when (this) {
    is BrowseCover.Local -> MusicLocation(BrowseFolderId.Kind.Local, 0, path.toString())
    is BrowseCover.Smb -> MusicLocation(BrowseFolderId.Kind.Smb, sourceId, remoteRelativeFile)
    is BrowseCover.WebDav -> MusicLocation(BrowseFolderId.Kind.WebDav, sourceId, remoteRelativeFile)
    else -> null
}

@Serializable
internal data class SavedSong(val file: MusicLocation, val entry: PlaylistEntry?, val cover: MusicLocation?, val playlist: MusicLocation?) {
    fun track() = MusicTrack(
        file.path.substringAfterLast('/'),
        file.source(),
        0,
        0,
        cover?.source(),
        entry,
        playlist = playlist?.let { MusicTrack(it.path.substringAfterLast('/'), it.source(), 0, 0) },
    )
}

internal fun MusicTrack.savedSong(): SavedSong? {
    if (streamUrl != null) return null
    return SavedSong(source.location() ?: return null, entry?.copy(path = name), cover?.location(), playlist?.source?.location())
}

@Serializable
internal data class MusicBookmark(
    val key: String,
    val name: String,
    val folder: MusicLocation? = null,
    val relative: String = "",
    val artist: Boolean = false,
    val songs: List<SavedSong>? = null,
)

internal fun MusicBookmark.folderTarget(): LocalHistoryTarget {
    val location = requireNotNull(folder)
    return when (location.kind) {
        BrowseFolderId.Kind.Local -> LocalHistoryTarget.LocalBrowseFolder(location.id, relative)
        BrowseFolderId.Kind.Smb -> LocalHistoryTarget.SmbBrowseFolder(location.id, relative)
        BrowseFolderId.Kind.WebDav -> LocalHistoryTarget.WebDavBrowseFolder(location.id, relative)
    }
}

private fun bookmarks(raw: String): List<MusicBookmark> = if (raw.isBlank()) emptyList() else runCatching { Json.decodeFromString<List<MusicBookmark>>(raw) }.getOrDefault(emptyList())

private fun updateShelf(item: MusicBookmark, remove: Boolean = false) {
    val rows = bookmarks(Settings.musicShelf.value).toMutableList()
    val index = rows.indexOfFirst { it.key == item.key }
    when {
        remove -> rows.removeAll { it.key == item.key }
        index >= 0 -> rows[index] = item
        else -> rows.add(item)
    }
    Settings.musicShelf.value = Json.encodeToString(rows)
}

internal fun saveMusicFolder(context: Context, parent: BrowseFolderId, child: String, localPath: String?, artist: Boolean) {
    val relative = listOf(parent.relativePath, child).filter(String::isNotEmpty).joinToString("/")
    val location = MusicLocation(parent.kind, parent.sourceId, localPath ?: relative)
    val key = "$artist:${parent.kind}:${parent.sourceId}:$relative"
    if (bookmarks(Settings.musicShelf.value).none { it.key == key }) {
        updateShelf(MusicBookmark(key, child.substringAfterLast('/'), location, relative, artist))
    }
    Toast.makeText(context, R.string.music_saved, Toast.LENGTH_SHORT).show()
}

private suspend fun MusicBookmark.loadAlbums(): List<MusicAlbum> = withContext(Dispatchers.IO) {
    songs?.let { return@withContext listOf(MusicAlbum(name, it.map(SavedSong::track))) }
    val root = requireNotNull(folder)
    val id = BrowseFolderId(root.kind, root.id, relative)
    val listing = when (root.kind) {
        BrowseFolderId.Kind.Local -> LocalFolderListing.listDirectoryUncachedRemote(root.path.toPath(), preferMediaStore = true)
        BrowseFolderId.Kind.Smb -> SmbGateway.listDirectory(requireNotNull(SmbRepository.load(root.id)), SmbPasswordStore.get(root.id), relative)
        BrowseFolderId.Kind.WebDav -> WebDavGateway.listDirectory(requireNotNull(WebDavRepository.load(root.id)), WebDavPasswordStore.get(root.id), relative)
    }
    val hidden = Settings.browseManualHiddenItems.value
    val showHidden = Settings.browseShowHiddenFiles.value
    val rows = listing.withManualHidden(id, hidden)
    val cover = musicCover(rows.filterIsInstance<BrowseEntryRemote.RegularFile>().filter { showHidden || !it.isHidden }.associateBy { it.name })?.fileName
    fun source(file: String) = if (root.kind == BrowseFolderId.Kind.Local) BrowseCover.Local(root.path.toPath().resolveRelative(file)) else root.copy(path = listOf(relative, file).filter(String::isNotEmpty).joinToString("/")).source()
    val files = rows.filterRemoteByContentMode(BrowseContentMode.Music, showHidden)
        .filterIsInstance<BrowseEntryRemote.RegularFile>()
        .filter { showHidden || !BrowseManualHidePersist.isHiddenUnderFolder(id, it.fileName, hidden) }
    buildList {
        for ((dir, children) in files.groupBy { it.promotedMusic?.folder.orEmpty() }) {
            val key = MusicFolderKey(root.kind.name.lowercase(), root.id, listOf(relative, dir).filter(String::isNotEmpty).joinToString("/"))
            val artwork = if (dir.isEmpty()) cover else children.first().promotedMusic?.cover?.let { "$dir/$it" }
            val tracks = children.map { MusicTrack(it.name, source(it.fileName), it.size, it.lastModifiedMs, artwork?.let(::source), folderKey = key) }
            val (lists, audio) = tracks.partition { isPlaylist(it.name) }
            val cueSheets = lists.filter { it.name.endsWith(".cue", true) }.mapNotNull { it.readFolderPlaylist(audio) }
            val cueAlbums = cueSheets.filter { it.isSingleFileCue }
            addAll(if (audio.isEmpty()) cueSheets else cueAlbums)
            val ripSources = cueAlbums.mapTo(mutableSetOf()) { it.tracks.first().source }
            val tags = audio.filterNot { it.source in ripSources }.associateWith { it.readTags(ProbePriority.Grouping) }
            for (album in groupMusicTags(tags)) {
                val first = album.first()
                val tag = tags.getValue(first)
                add(first.embeddedAlbum(tag) ?: MusicAlbum(tag.albumTitle(dir.ifEmpty { name }), album))
            }
            for (list in lists) {
                if (list.name.endsWith(".cue", true) || (audio.isNotEmpty() && !list.isDisc)) continue
                runCatching { list.loadPlaylist(audio) }.onSuccess { add(it) }
                currentCoroutineContext().ensureActive()
            }
        }
    }
}

@Composable
internal fun MusicShelf(player: MusicPlayer, modifier: Modifier) {
    val openFolder = LocalOpenMusicFolder.current
    val raw by Settings.musicShelf.collectAsState()
    val rows = remember(raw) { bookmarks(raw) }
    var selected by remember { mutableStateOf<MusicBookmark?>(null) }
    val scope = rememberCoroutineScope()
    LazyColumn(modifier) {
        for (artist in listOf(false, true)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (artist) R.string.music_artists else R.string.music_playlists), Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.titleSmall)
                    if (!artist) {
                        IconButton(onClick = { selected = MusicBookmark(UUID.randomUUID().toString(), "") }) {
                            Icon(Icons.Default.Add, stringResource(R.string.music_new_playlist))
                        }
                    }
                }
            }
            val section = rows.filter { it.artist == artist }
            if (section.isEmpty()) item { Text(stringResource(R.string.music_folder_hint), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall) }
            itemsIndexed(section, key = { _, row -> row.key }) { _, row ->
                Text(
                    row.name,
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = {
                            if (row.artist && openFolder != null) openFolder(row.folderTarget()) else selected = row
                        },
                        onLongClick = if (row.artist) ({ selected = row }) else null,
                    ).padding(10.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    selected?.let { bookmark ->
        MusicBookmarkDialog(bookmark, player.queue, close = { selected = null }, play = { tracks, index ->
            selected = null
            player.play(tracks, index)
        }, append = { tracks ->
            selected = null
            scope.launch { player.appendTracks(tracks) }
        })
    }
}

@Composable
private fun MusicBookmarkDialog(item: MusicBookmark, queue: List<MusicTrack>, close: () -> Unit, play: (List<MusicTrack>, Int) -> Unit, append: (List<MusicTrack>) -> Unit) {
    val creating = item.folder == null && item.songs == null
    var name by remember { mutableStateOf(item.name) }
    var albums by remember { mutableStateOf<List<MusicAlbum>?>(null) }
    var tracks by remember { mutableStateOf(if (creating) queue else emptyList()) }
    var edited by remember { mutableStateOf(creating) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(item) {
        if (!creating && !item.artist) {
            runCatching { item.loadAlbums() }.onSuccess { result ->
                albums = result
                tracks = result.flatMap { it.tracks }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                failed = true
            }
        }
    }
    val canSave = !edited || tracks.all { it.streamUrl == null && it.source.location() != null }
    AlertDialog(onDismissRequest = close, title = {
        OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(if (item.artist) R.string.music_artists else R.string.music_playlists)) })
    }, text = {
        if (!item.artist) {
            Column {
                if (tracks.isNotEmpty() || ((creating || albums != null) && queue.isNotEmpty())) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tracks.isNotEmpty()) IconButton({ play(tracks, 0) }) { Icon(Icons.Default.PlayArrow, stringResource(R.string.music_play_album)) }
                        if (tracks.isNotEmpty()) IconButton({ append(tracks) }) { Icon(Icons.Default.Add, stringResource(R.string.music_add_playlist)) }
                        if (queue.isNotEmpty() && (!creating || tracks.isEmpty())) {
                            TextButton({
                                tracks = tracks + queue
                                edited = true
                            }) { Text(stringResource(R.string.music_append_queue)) }
                        }
                    }
                }
                when {
                    failed -> Text(stringResource(R.string.music_load_failed))
                    !creating && albums == null -> LinearProgressIndicator()
                    tracks.isEmpty() -> Text(stringResource(R.string.music_empty_folder))
                    !canSave -> Text(stringResource(R.string.music_stream_warning))
                }
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    itemsIndexed(tracks) { i, track ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val tags = rememberTags(track)
                            Text(tags.title ?: track.name, Modifier.weight(1f).clickable { play(tracks, i) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            IconButton({
                                tracks = tracks.toMutableList().apply { add(i - 1, removeAt(i)) }
                                edited = true
                            }, enabled = i > 0) { Icon(Icons.Default.ArrowUpward, stringResource(R.string.music_move_up)) }
                            IconButton({
                                tracks = tracks.toMutableList().apply { removeAt(i) }
                                edited = true
                            }) { Icon(Icons.Default.Close, stringResource(R.string.music_remove)) }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton({
            updateShelf(item.copy(name = name.trim(), songs = if (edited) tracks.map { requireNotNull(it.savedSong()) } else item.songs))
            close()
        }, enabled = name.isNotBlank() && canSave) { Text(stringResource(R.string.music_save)) }
    }, dismissButton = {
        Row {
            if (!creating) {
                TextButton({
                    updateShelf(item, remove = true)
                    close()
                }) { Text(stringResource(R.string.music_remove)) }
            }
            TextButton(close) { Text(stringResource(android.R.string.cancel)) }
        }
    })
}
