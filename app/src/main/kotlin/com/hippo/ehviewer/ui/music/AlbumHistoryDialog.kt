package com.hippo.ehviewer.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.R
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.ui.screen.visibleHistoryRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AlbumHistoryDialog(player: MusicPlayer) {
    val albums by remember {
        visibleHistoryRows().map { rows -> rows.filter { it.category == HISTORY_FILE_CATEGORY_MUSIC } }
    }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { player.showAlbums = false },
        title = { Text(stringResource(R.string.music_albums)) },
        text = {
            val rows = albums
            when {
                rows == null || loading -> CircularProgressIndicator()
                rows.isEmpty() -> Text(stringResource(R.string.music_no_albums))
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    if (failed) item { Text(stringResource(com.ehviewer.core.i18n.R.string.history_unavailable)) }
                    items(rows, key = { it.gid }) { album ->
                        Text(
                            album.title ?: LocalHistory.fileNameOfHistory(album),
                            modifier = Modifier.fillMaxWidth().clickable {
                                if (loading) return@clickable
                                loading = true
                                scope.launch {
                                    val tracks = withContext(Dispatchers.IO) {
                                        runCatching { MusicHistory.reopen(album) }.getOrNull()
                                    }
                                    loading = false
                                    if (tracks.isNullOrEmpty()) {
                                        failed = true
                                    } else {
                                        player.showAlbums = false
                                        player.play(tracks, 0, resumeAlbum = true)
                                    }
                                }
                            }.padding(vertical = 14.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { player.showAlbums = false }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
