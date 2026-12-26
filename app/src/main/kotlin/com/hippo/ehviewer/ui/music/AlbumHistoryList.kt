package com.hippo.ehviewer.ui.music

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ehviewer.core.database.model.GalleryEntity
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.MusicCaptionMode
import com.hippo.ehviewer.ui.main.MusicGridCaption
import com.hippo.ehviewer.ui.main.captionBelowNameHeight
import com.hippo.ehviewer.ui.main.rememberHistoryCoverKey
import com.hippo.ehviewer.ui.screen.HistorySection
import com.hippo.ehviewer.ui.screen.historyWebDavSourceId

@Composable
internal fun AlbumHistoryList(
    player: MusicPlayer,
    rows: List<GalleryEntity>,
    modifier: Modifier,
    listState: LazyListState,
    gridState: LazyGridState,
    plexSourceIds: Set<Long>,
) {
    val openFolder = LocalOpenMusicFolder.current

    @Composable
    fun albumClick(album: GalleryEntity, grid: Boolean = false) = Modifier.combinedClickable(
        interactionSource = null,
        indication = if (grid) null else LocalIndication.current,
        onClick = { player.loadAlbum(album) },
        onLongClickLabel = stringResource(com.ehviewer.core.i18n.R.string.browse_open_folder),
        onLongClick = openFolder?.let { opener -> { opener.open(LocalHistory.parse(album), backToUpper = true) } },
    )

    Column(modifier) {
        if (Settings.musicHistoryGrid.collectAsState().value) {
            val gap = GalleryGridDefaults.gutter()
            LazyVerticalGrid(
                columns = GridCells.Adaptive(80.dp),
                state = gridState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                items(rows, key = { it.gid }) { album ->
                    val title = album.title ?: LocalHistory.fileNameOfHistory(album)
                    Column {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .then(albumClick(album, grid = true)),
                        ) {
                            val catalog = if (album.historyWebDavSourceId() in plexSourceIds) HistorySection.Plex else null
                            MusicArt(rememberHistoryCoverKey(album, catalog), Modifier.matchParentSize(), cover = null)
                            album.musicDiscBadge()?.let { MusicCoverBadge(it) }
                        }
                        MusicGridCaption(
                            title.substringBeforeLast(" · "),
                            title.substringAfterLast(" · ", ""),
                            TextAlign.Center,
                            Modifier.fillMaxWidth()
                                .combinedClickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClick = { player.loadAlbum(album) },
                                    onLongClickLabel = stringResource(R.string.music_append_album),
                                    onLongClick = { player.loadAlbum(album, append = true) },
                                )
                                .padding(top = 4.dp).heightIn(min = captionBelowNameHeight()),
                            mode = MusicCaptionMode.TwoLines,
                        )
                    }
                }
            }
            return@Column
        }
        LazyColumn(Modifier.fillMaxWidth(), state = listState) {
            items(rows, key = { it.gid }) { album ->
                Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        album.title ?: LocalHistory.fileNameOfHistory(album),
                        modifier = Modifier.weight(1f).then(albumClick(album)).padding(vertical = 8.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    AlbumActions(player, album)
                }
            }
        }
    }
}

@Composable
private fun AlbumActions(player: MusicPlayer, album: GalleryEntity) {
    Icon(
        Icons.Default.Queue,
        stringResource(R.string.music_append_album),
        MusicListActionSize.clip(androidx.compose.foundation.shape.CircleShape).combinedClickable(
            role = androidx.compose.ui.semantics.Role.Button,
            onClick = { player.loadAlbum(album, append = true) },
            onLongClickLabel = stringResource(R.string.music_remove_history),
            onLongClick = { player.removeHistory(album) },
        ).padding(horizontal = 7.dp, vertical = 11.dp),
    )
    IconButton({ player.saveNewPlaylist { MusicHistory.reopen(album) } }, MusicListActionSize, enabled = !player.savingPlaylist) {
        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(R.string.music_create_playlist), Modifier.size(20.dp))
    }
}
