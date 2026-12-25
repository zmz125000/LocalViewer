package com.hippo.ehviewer.ui.music

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.filterRemoteByContentMode
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.library.withManualHidden
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.screen.explorerItemStyle
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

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
internal data class SavedSong(val file: MusicLocation, val entry: PlaylistEntry?, val cover: MusicLocation?, val playlist: MusicLocation?, val preferEmbedded: Boolean = false) {
    fun track() = MusicTrack(
        file.path.substringAfterLast('/').serverLabel(),
        file.source(),
        0,
        0,
        cover?.source(),
        entry,
        preferEmbedded = preferEmbedded,
        playlist = playlist?.let { MusicTrack(it.path.substringAfterLast('/'), it.source(), 0, 0) },
    )
}

internal fun MusicTrack.savedSong(): SavedSong? {
    if (streamUrl != null) return null
    return SavedSong(source.location() ?: return null, entry?.copy(path = name), cover?.location(), playlist?.source?.location(), preferEmbedded)
}

@Serializable
internal data class MusicBookmark(
    val key: String,
    val name: String,
    val folder: MusicLocation? = null,
    val relative: String = "",
    val artist: Boolean = false,
    val songs: List<SavedSong>? = null,
    val extras: List<SavedSong> = emptyList(),
    val lastTrackCount: Int? = null,
)

internal fun MusicBookmark.folderTarget(): LocalHistoryTarget {
    val location = requireNotNull(folder)
    return when (location.kind) {
        BrowseFolderId.Kind.Local -> LocalHistoryTarget.LocalBrowseFolder(location.id, relative)
        BrowseFolderId.Kind.Smb -> LocalHistoryTarget.SmbBrowseFolder(location.id, relative)
        BrowseFolderId.Kind.WebDav -> LocalHistoryTarget.WebDavBrowseFolder(location.id, relative)
    }
}

internal fun bookmarks(raw: String): List<MusicBookmark> = if (raw.isBlank()) emptyList() else runCatching { Json.decodeFromString<List<MusicBookmark>>(raw) }.getOrDefault(emptyList())

private const val FAVORITES_KEY = "music-favorites"
internal val MusicBookmark.isFavorites get() = key == FAVORITES_KEY

internal fun List<MusicBookmark>.withFavorites(label: String): List<MusicBookmark> {
    val favorite = firstOrNull { it.isFavorites } ?: MusicBookmark(FAVORITES_KEY, label, songs = emptyList())
    return listOf(favorite.copy(name = label)) + filterNot { it.isFavorites }
}

@Composable
internal fun rememberMusicShelf(): List<MusicBookmark> {
    val raw by Settings.musicShelf.collectAsState()
    val label = stringResource(com.ehviewer.core.i18n.R.string.browse_favorites)
    return remember(raw, label) { bookmarks(raw).withFavorites(label) }
}

internal fun updateShelf(item: MusicBookmark, remove: Boolean = false) {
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
    val key = "$artist:${parent.kind}:${parent.sourceId}:${if (parent.kind == BrowseFolderId.Kind.WebDav) serverHistoryKey(relative) else relative}"
    if (bookmarks(Settings.musicShelf.value).none { it.key == key }) {
        updateShelf(MusicBookmark(key, child.substringAfterLast('/').serverLabel(), location, relative, artist))
    }
    Toast.makeText(context, R.string.music_saved, Toast.LENGTH_SHORT).show()
}

// The same file can contain several cue or SACD tracks. Metadata and playlist order are not part of identity.
private fun MusicLocation.identity() = if (kind == BrowseFolderId.Kind.WebDav) copy(path = serverHistoryKey(path)) else this

internal val SavedSong.pathKey get() = file.identity() to (entry?.startUs ?: 0L)
private val MusicTrack.pathKey get() = source.location()?.identity() to (entry?.startUs ?: 0L)

internal fun toggleFavorite(song: SavedSong, label: String) {
    val favorites = bookmarks(Settings.musicShelf.value).withFavorites(label).first()
    val songs = favorites.songs.orEmpty()
    val remaining = songs.filterNot { it.pathKey == song.pathKey }
    updateShelf(favorites.copy(songs = if (remaining.size == songs.size) songs + song else remaining))
}

internal fun MusicBookmark.appendSongs(added: List<SavedSong>, folderTracks: List<MusicTrack> = emptyList()): MusicBookmark {
    val seen = (songs ?: extras).mapTo(mutableSetOf()) { it.pathKey }
    folderTracks.mapNotNullTo(seen) { it.savedSong()?.pathKey }
    val fresh = added.filter { seen.add(it.pathKey) }
    if (fresh.isEmpty()) return this
    return if (songs != null) copy(songs = songs + fresh) else copy(extras = extras + fresh, lastTrackCount = folderTracks.size + fresh.size)
}

internal fun List<MusicTrack>.newPlaylistTracks(existing: List<MusicTrack>): List<MusicTrack> {
    val seen = existing.mapTo(mutableSetOf()) { it.pathKey }
    return filter { it.streamUrl != null || seen.add(it.pathKey) }
}

private fun numberedPlaylistName(base: String, names: Set<String>): String = generateSequence(1) { it + 1 }.map { "$base-${it.toString().padStart(2, '0')}" }.first { it.lowercase() !in names }

internal fun List<MusicBookmark>.archiveFavorites(songs: List<SavedSong>): List<MusicBookmark> {
    if (songs.isEmpty()) return this
    val name = numberedPlaylistName("favorite", mapTo(mutableSetOf()) { it.name.lowercase() })
    val archived = MusicBookmark(java.util.UUID.randomUUID().toString(), name, songs = songs)
    // An absent Favorites record renders as the empty pinned playlist.
    return filterNot { it.isFavorites } + archived
}

internal fun suggestPlaylistName(tags: List<MusicTags>, existing: List<MusicBookmark>): String {
    val names = existing.filterNot { it.artist }.mapTo(mutableSetOf()) { it.name.lowercase() }
    val album = tags.map { it.album?.trim() }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }
    val albumArtist = tags.mapNotNull { it.albumArtist?.trim()?.takeIf(String::isNotEmpty) }.distinctBy { it.lowercase() }.singleOrNull()
    val artists = tags.mapNotNull { tag ->
        listOf(tag.artist, tag.albumArtist).firstOrNull { !it.isNullOrBlank() }?.trim()
    }.distinctBy { it.lowercase() }.joinToString(", ")
    val title = if (album == null) artists else listOfNotNull(albumArtist ?: artists.ifEmpty { null }, album).joinToString(" - ")
    if (title.isNotEmpty() && title.lowercase() !in names) return title
    return numberedPlaylistName(title.ifEmpty { "Playlist" }, names)
}

internal suspend fun playlistTags(tracks: List<MusicTrack>) = withContext(Dispatchers.IO) {
    scanMusicTags(tracks.size) { tracks[it].displayTags(ProbePriority.Grouping) }
}

@Composable
internal fun PlaylistNameField(initial: String, tracks: List<MusicTrack>, name: String, change: (String) -> Unit, artist: Boolean = false) {
    val favoritesLabel = stringResource(com.ehviewer.core.i18n.R.string.browse_favorites)
    var touched by remember { mutableStateOf(false) }
    LaunchedEffect(touched) {
        if (initial.isNotEmpty() || touched) return@LaunchedEffect
        val existing = bookmarks(Settings.musicShelf.value).withFavorites(favoritesLabel)
        change(suggestPlaylistName(emptyList(), existing))
        val tags = playlistTags(tracks)
        if (!touched) change(suggestPlaylistName(tags, existing))
    }
    OutlinedTextField(
        value = name,
        onValueChange = {
            touched = true
            change(it)
        },
        label = { Text(stringResource(if (artist) R.string.music_artists else R.string.music_playlists)) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

internal suspend fun MusicBookmark.loadTracks(): List<MusicTrack> {
    val tracks = loadAlbums().flatMap { it.tracks }
    val result = if (extras.isEmpty()) tracks else tracks + extras.map(SavedSong::track).newPlaylistTracks(tracks)
    if (songs == null && !artist && result.size != lastTrackCount) {
        withContext(Dispatchers.Main.immediate) {
            if (this@loadTracks in bookmarks(Settings.musicShelf.value)) {
                updateShelf(copy(lastTrackCount = result.size))
            }
        }
    }
    return result
}

private suspend fun MusicBookmark.loadAlbums(): List<MusicAlbum> = withContext(Dispatchers.IO) {
    songs?.let { return@withContext listOf(MusicAlbum(name, it.map(SavedSong::track))) }
    val root = requireNotNull(folder)
    val id = BrowseFolderId(root.kind, root.id, relative)
    val showHidden = com.hippo.ehviewer.library.BrowseHiddenFilesPersist.effective(id)
    val listing = when (root.kind) {
        BrowseFolderId.Kind.Local -> LocalFolderListing.listDirectoryUncachedRemote(root.path.toPath(), preferMediaStore = true, showHidden = showHidden)
        BrowseFolderId.Kind.Smb -> SmbGateway.listDirectory(requireNotNull(SmbRepository.load(root.id)), SmbPasswordStore.get(root.id), relative)
        BrowseFolderId.Kind.WebDav -> WebDavGateway.listDirectory(requireNotNull(WebDavRepository.load(root.id)), WebDavPasswordStore.get(root.id), relative)
    }
    val hidden = Settings.browseManualHiddenItems.value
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
            val tracks = children.map { file ->
                val tags = file.caption?.musicTags()
                val poster = if (tags != null && file.caption.poster) {
                    BrowseCover.WebDav(root.id, HistoryThumbKey.plexPosterPath(WebDavGateway.joinRelative(relative, file.fileName)))
                } else {
                    artwork?.let(::source)
                }
                MusicTrack(file.name, source(file.fileName), file.size, file.lastModifiedMs, poster, folderKey = key, indexedTags = tags)
            }
            val (lists, audio) = tracks.partition { isPlaylist(it.name) }
            val cueAlbums = if (audio.isEmpty()) emptyList() else lists.filter { it.name.endsWith(".cue", true) }.mapNotNull { it.scanCue(audio)?.album }
            val ripSources = cueAlbums.mapTo(mutableSetOf()) { it.tracks.first().source }
            val tags = audio.filterNot { it.source in ripSources }.associateWith { it.readTags(ProbePriority.Grouping) }
            val albums = groupMusicTags(tags)
            val mixed = artwork != null && albums.size + cueAlbums.size > 1
            fun addAlbum(album: MusicAlbum) {
                add(if (mixed) album.preferEmbeddedArt() else album)
            }
            cueAlbums.forEach(::addAlbum)
            for (album in albums) {
                val first = album.first()
                val tag = tags.getValue(first)
                addAlbum(first.embeddedAlbum(tag) ?: MusicAlbum(tag.albumTitle(dir.ifEmpty { name }), album))
            }
            for (list in lists) {
                if (audio.isNotEmpty() && !list.isDisc) continue
                runCatching { list.loadPlaylist(audio) }.onSuccess { add(it) }
                currentCoroutineContext().ensureActive()
            }
        }
    }
}

internal val MusicListActionSize = Modifier.size(width = 32.dp, height = 40.dp)

@Composable
internal fun MusicShelf(player: MusicPlayer, modifier: Modifier) {
    val openFolder = LocalOpenMusicFolder.current
    val rows = rememberMusicShelf()
    val playlists = rows.filterNot { it.artist }
    val playable = playlists.any { it.songs?.isEmpty() != true }
    val edit = rememberMusicBookmarkEditor(player)
    val layout = GalleryGridDefaults.listLayout()
    val tablet = layout.capReaderSheet && layout.columns > 1
    val itemStyle = explorerItemStyle(tablet)
    val itemIconSize = with(LocalDensity.current) { itemStyle.fontSize.toDp() }
    LazyColumn(modifier) {
        for (artist in listOf(false, true)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (artist) R.string.music_artists else R.string.music_playlists), Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, end = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                    if (!artist) {
                        val icon = Modifier.size(20.dp)
                        IconButton({ player.playPlaylists(playlists, shuffle = false) }, MusicListActionSize, enabled = playable) {
                            Icon(Icons.Rounded.PlayArrow, stringResource(R.string.music_play_all), icon)
                        }
                        IconButton({ player.playPlaylists(playlists, shuffle = true) }, MusicListActionSize, enabled = playable) {
                            Icon(Icons.Default.Shuffle, stringResource(R.string.music_shuffle_all), icon)
                        }
                        IconButton(player::saveQueueAsPlaylist, MusicListActionSize, enabled = player.queue.isNotEmpty() && !player.savingPlaylist) {
                            Icon(Icons.Default.Add, stringResource(R.string.music_new_playlist), icon)
                        }
                    }
                }
            }
            val section = rows.filter { it.artist == artist }
            if (section.isEmpty()) item { Text(stringResource(R.string.music_folder_hint), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall) }
            itemsIndexed(section, key = { _, row -> row.key }) { _, row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f).combinedClickable(
                            onClick = {
                                if (!row.artist) {
                                    player.loadBookmark(row)
                                } else if (openFolder != null) {
                                    openFolder(row.folderTarget())
                                } else {
                                    edit(row)
                                }
                            },
                            onLongClick = if (row.artist) ({ edit(row) }) else null,
                        ).padding(horizontal = 8.dp, vertical = if (artist) 10.dp else 4.dp),
                    ) {
                        Text(row.name, style = itemStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!artist) {
                            val count = row.songs?.size ?: row.lastTrackCount
                            Text(
                                count?.let { stringResource(R.string.music_tracks, it) } ?: row.folder?.path.orEmpty().serverDisplayPath(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (!artist) {
                        IconButton({ player.loadBookmark(row, append = true) }, MusicListActionSize) {
                            Icon(Icons.Default.Queue, stringResource(R.string.music_add_playlist), Modifier.size(itemIconSize * 1.15f))
                        }
                        IconButton({ edit(row) }, MusicListActionSize) {
                            Icon(Icons.Default.Edit, stringResource(R.string.music_edit_playlist), Modifier.size(itemIconSize))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun rememberMusicBookmarkEditor(player: MusicPlayer): (MusicBookmark) -> Unit {
    var selected by remember { mutableStateOf<MusicBookmark?>(null) }
    val scope = rememberCoroutineScope()
    selected?.let { bookmark ->
        MusicBookmarkDialog(bookmark, player.queue, close = { selected = null }, play = { tracks, index ->
            selected = null
            player.play(tracks, index)
        }, append = { tracks ->
            selected = null
            scope.launch { player.appendTracks(tracks) }
        })
    }
    return { selected = it }
}

@Composable
private fun MusicBookmarkDialog(item: MusicBookmark, queue: List<MusicTrack>, close: () -> Unit, play: (List<MusicTrack>, Int) -> Unit, append: (List<MusicTrack>) -> Unit) {
    var name by remember { mutableStateOf(item.name) }
    var loaded by remember { mutableStateOf(false) }
    // Stable row IDs keep repeated copies of the same track independently draggable.
    var rows by remember { mutableStateOf(emptyList<IndexedValue<MusicTrack>>()) }
    val tracks = remember(rows) { rows.map { it.value } }
    val additions = remember(queue, tracks) { queue.newPlaylistTracks(tracks) }
    var edited by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(item) {
        if (!item.artist) {
            runCatching { item.loadTracks() }.onSuccess { result ->
                loaded = true
                rows = result.withIndex().toList()
            }.onFailure {
                currentCoroutineContext().ensureActive()
                failed = true
            }
        }
    }
    val context = LocalContext.current
    val canSave = !edited || tracks.all { it.streamUrl == null && it.source.location() != null }
    AlertDialog(onDismissRequest = close, text = {
        Column {
            if (item.isFavorites) {
                Text(item.name, style = MaterialTheme.typography.titleMedium)
            } else {
                PlaylistNameField(item.name, tracks, name, { name = it }, item.artist)
            }
            if (!item.artist) {
                FlowRow(Modifier.fillMaxWidth()) {
                    val padding = PaddingValues(horizontal = 6.dp)
                    TextButton({ play(tracks, 0) }, enabled = tracks.isNotEmpty(), contentPadding = padding) {
                        Text(stringResource(com.ehviewer.core.i18n.R.string.browse_play))
                    }
                    TextButton({ play(tracks.shuffled(), 0) }, enabled = tracks.isNotEmpty(), contentPadding = padding) {
                        Text(stringResource(R.string.music_shuffle))
                    }
                    TextButton({ append(tracks) }, enabled = tracks.isNotEmpty(), contentPadding = padding) {
                        Text(stringResource(R.string.music_queue_action))
                    }
                    TextButton({
                        val count = additions.size
                        val nextId = (rows.maxOfOrNull { it.index } ?: -1) + 1
                        rows = rows + additions.mapIndexed { i, track -> IndexedValue(nextId + i, track) }
                        edited = true
                        val message = context.resources.getQuantityString(R.plurals.music_added_from_queue, count, count)
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }, enabled = loaded && additions.isNotEmpty(), contentPadding = padding) {
                        Text(stringResource(R.string.music_append_queue))
                    }
                }
                when {
                    failed -> Text(stringResource(R.string.music_load_failed))
                    !loaded -> LinearProgressIndicator()
                    tracks.isEmpty() -> Text(stringResource(R.string.music_empty_folder))
                    !canSave -> Text(stringResource(R.string.music_stream_warning))
                }
                val listState = rememberLazyListState()
                val rowAction = MusicListActionSize.offset(x = 7.dp)
                val reorder = rememberReorderableLazyListState(listState) { from, to ->
                    rows = rows.toMutableList().apply { add(to.index, removeAt(from.index)) }
                    edited = true
                }
                LazyColumn(Modifier.heightIn(max = 300.dp), state = listState) {
                    itemsIndexed(rows, key = { _, row -> row.index }) { i, row ->
                        ReorderableItem(reorder, key = row.index) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val track = row.value
                                val tags = rememberTags(track)
                                Column(Modifier.weight(1f).clickable { play(tracks, i) }.padding(vertical = 4.dp)) {
                                    Text(tags.caption(track.name), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val details = listOfNotNull(tags.artist ?: tags.albumArtist, tags.album).joinToString(" · ")
                                    if (details.isNotBlank()) {
                                        Text(
                                            details,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Icon(
                                    Icons.Default.DragHandle,
                                    stringResource(R.string.music_drag_track),
                                    rowAction.draggableHandle().padding(horizontal = 7.dp, vertical = 11.dp),
                                )
                                IconButton({
                                    rows = rows.toMutableList().apply { removeAt(i) }
                                    edited = true
                                }, rowAction) { Icon(Icons.Default.Close, stringResource(R.string.music_remove), Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        TextButton({
            val renamed = item.copy(name = name.trim(), lastTrackCount = if (loaded && !edited && item.songs == null) tracks.size else item.lastTrackCount)
            updateShelf(
                if (edited) {
                    renamed.copy(songs = tracks.map { requireNotNull(it.savedSong()) }, extras = emptyList())
                } else {
                    renamed
                },
            )
            close()
        }, enabled = name.isNotBlank() && canSave) { Text(stringResource(R.string.music_save)) }
    }, dismissButton = {
        Row {
            if (item.isFavorites) {
                TextButton({
                    val songs = tracks.map { requireNotNull(it.savedSong()) }
                    val shelf = bookmarks(Settings.musicShelf.value).archiveFavorites(songs)
                    Settings.musicShelf.value = Json.encodeToString(shelf)
                    close()
                }, enabled = loaded && tracks.isNotEmpty() && canSave) { Text(stringResource(R.string.music_new)) }
            } else {
                TextButton({
                    updateShelf(item, remove = true)
                    close()
                }) { Text(stringResource(R.string.music_remove)) }
            }
            TextButton(close) { Text(stringResource(android.R.string.cancel)) }
        }
    })
}
