package com.hippo.ehviewer.ui.music

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.screen.ExplorerPathRow
import com.hippo.ehviewer.ui.screen.LocalExplorerPanel
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resolve playlist contents only after an action is chosen, including for Select all. */
class PlaylistSource internal constructor(internal val load: suspend () -> List<MusicTrack>)

internal suspend fun List<PlaylistSource>.playlistTracks(): List<MusicTrack> = flatMap { source ->
    currentCoroutineContext().ensureActive()
    source.load()
}.newPlaylistTracks(emptyList())

@Composable
internal fun PlaylistMenuItems(source: PlaylistSource, dismiss: () -> Unit) {
    val explorer = LocalExplorerPanel.current
    val player = LocalMusicPlayer.current
    DropdownMenuItem(
        text = { Text(stringResource(R.string.music_add_to_playlist)) },
        onClick = {
            dismiss()
            explorer.addToPlaylist(source.load)
        },
    )
    DropdownMenuItem(
        text = { Text(stringResource(R.string.music_create_playlist)) },
        enabled = !player.savingPlaylist,
        onClick = {
            dismiss()
            player.saveNewPlaylist(source.load)
        },
    )
}

@Composable
internal fun PlaylistPicker(load: suspend () -> List<MusicTrack>, tablet: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val playlists = rememberMusicShelf().filterNot { it.artist }
    var tracks by remember { mutableStateOf<List<MusicTrack>>(emptyList()) }
    var songs by remember { mutableStateOf<List<SavedSong>>(emptyList()) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(load) {
        val files = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() }
        currentCoroutineContext().ensureActive()
        val rows = files.orEmpty().mapNotNull(MusicTrack::savedSong)
        if (files.isNullOrEmpty() || rows.size != files.size) {
            Toast.makeText(context, if (files.isNullOrEmpty()) R.string.music_invalid_playlist else R.string.music_stream_warning, Toast.LENGTH_SHORT).show()
            close()
        } else {
            tracks = files
            songs = rows
        }
    }

    fun save(item: MusicBookmark) {
        if (saving) return
        saving = true
        scope.launch {
            val updated = runCatching {
                withContext(Dispatchers.IO) {
                    val linked = if (item.songs == null) item.loadTracks() else emptyList()
                    item.appendSongs(songs, linked)
                }
            }.getOrElse {
                currentCoroutineContext().ensureActive()
                saving = false
                Toast.makeText(context, R.string.music_load_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val message = if (updated === item) {
                R.string.music_already_in_playlist
            } else {
                updateShelf(updated)
                R.string.music_added_to_playlist
            }
            Toast.makeText(context, context.getString(message, item.name), Toast.LENGTH_SHORT).show()
            close()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.music_add_to_playlist),
                Modifier.weight(1f),
                style = if (tablet) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
            )
            IconButton({ creating = true }, enabled = songs.isNotEmpty() && !saving) {
                Icon(Icons.Default.Add, stringResource(R.string.music_create_playlist))
            }
        }
        if (songs.isEmpty() || saving) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = GalleryGridDefaults.margin())) {
                items(playlists, key = { it.key }) { item ->
                    ExplorerPathRow(
                        title = item.name,
                        subtitle = item.songs?.let { stringResource(R.string.music_tracks, it.size) } ?: item.folder?.path.orEmpty(),
                        active = false,
                        onClick = { save(item) },
                        leadingIcon = Icons.AutoMirrored.Filled.QueueMusic,
                        trailing = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.padding(8.dp)) },
                    )
                }
            }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.music_create_playlist)) },
            text = { PlaylistNameField("", tracks, name, { name = it }) },
            confirmButton = {
                TextButton({
                    creating = false
                    save(MusicBookmark(UUID.randomUUID().toString(), name.trim(), songs = emptyList()))
                }, enabled = name.isNotBlank()) { Text(stringResource(R.string.music_save)) }
            },
            dismissButton = { TextButton({ creating = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
