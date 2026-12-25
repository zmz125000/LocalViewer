package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.thenIf
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.FolderPick
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicFolder
import com.hippo.ehviewer.ui.music.musicAlbums

internal fun <T : BrowseVisibility, F : T> LazyGridScope.browseFolderSections(
    grid: Boolean,
    music: MusicFolder<F>,
    mode: BrowseContentMode,
    openAlbum: (MusicAlbum) -> Unit,
    albumPicks: (List<F>) -> List<FolderPick>,
    directories: List<T>,
    serverAlbums: List<T> = emptyList(),
    galleries: List<T>,
    videos: List<T>,
    discs: List<com.hippo.ehviewer.ui.player.VideoDisc>,
    discCover: (String) -> DiscCover?,
    discOverflow: (com.hippo.ehviewer.ui.player.VideoDisc) -> com.hippo.ehviewer.ui.main.BrowseOverflowActions,
    openDisc: (com.hippo.ehviewer.ui.player.VideoDisc) -> Unit,
    documents: List<T>,
    collapsed: Set<BrowseFolderSection>,
    toggle: (BrowseFolderSection) -> Unit,
    animateItems: Boolean,
    key: (T) -> String,
    render: @Composable (T, Boolean, Boolean, Modifier) -> Unit,
): Boolean {
    var followsGrid = false
    fun header(id: BrowseFolderSection, key: String, title: Int): Boolean {
        val compact = followsGrid
        item(key = key, span = { GridItemSpan(maxLineSpan) }) {
            val audio = id == BrowseFolderSection.Music || id == BrowseFolderSection.Playlists
            val buttons = audio && (id != BrowseFolderSection.Music || music.musicFiles.isNotEmpty()) && Settings.browseQuickButtons.collectAsState().value
            Box {
                BrowseSectionHeader(
                    stringResource(title),
                    modifier = Modifier.thenIf(buttons) { padding(end = 80.dp) },
                    section = id,
                    compactTop = compact && !Settings.gridCards.collectAsState().value,
                    onClick = { toggle(id) },
                )
                if (buttons) {
                    val player = LocalMusicPlayer.current
                    val playlists = id == BrowseFolderSection.Playlists
                    Row(Modifier.matchParentSize().padding(end = 8.dp), horizontalArrangement = Arrangement.End) {
                        MusicPlaybackButtons(Modifier.width(36.dp).fillMaxHeight(), playlists || music.rows.isNotEmpty()) { shuffle ->
                            player.playSection(music, playlists, shuffle)
                        }
                    }
                }
            }
        }
        followsGrid = grid && id != BrowseFolderSection.Directories && id !in collapsed
        return id !in collapsed
    }

    fun section(id: BrowseFolderSection, headerKey: String, title: Int, rows: List<T>) {
        if (rows.isEmpty() || !header(id, headerKey, title)) return
        items(rows, key = key) { entry ->
            render(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
        }
    }

    fun videosSection() {
        if (videos.isEmpty() && discs.isEmpty()) return
        if (!header(BrowseFolderSection.Videos, "hdr-vid", R.string.browse_videos)) return
        items(discs, key = { "disc-${it.root.identity}" }) {
            DiscCell(it, grid, openDisc, discOverflow(it), discCover(it.name), Modifier.thenIf(animateItems) { animateItem() })
        }
        items(videos, key = key) { render(it, grid, false, Modifier.thenIf(animateItems) { animateItem() }) }
    }

    section(BrowseFolderSection.Directories, "hdr-dirs", R.string.browse_directories, directories)
    if (music.awaitingInitialSort) return followsGrid
    if (mode != BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode == BrowseContentMode.Auto) videosSection()
    if ((serverAlbums.isNotEmpty() || music.musicFiles.isNotEmpty()) && header(BrowseFolderSection.Music, "music-header", com.hippo.ehviewer.R.string.music_title)) {
        items(serverAlbums, key = key) { render(it, grid, false, Modifier.thenIf(animateItems) { animateItem() }) }
        musicAlbums(music, grid, openAlbum, albumPicks, animateItems, key, render)
    }
    section(BrowseFolderSection.Playlists, "hdr-playlists", com.hippo.ehviewer.R.string.music_playlists, music.playlists)
    if (mode == BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode != BrowseContentMode.Auto) videosSection()
    section(BrowseFolderSection.Documents, "hdr-docs", R.string.browse_documents, documents)
    return followsGrid
}
