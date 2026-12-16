package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.thenIf
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.FolderPick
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
    galleries: List<T>,
    videos: List<T>,
    documents: List<T>,
    collapsed: Set<BrowseFolderSection>,
    toggle: (BrowseFolderSection) -> Unit,
    animateItems: Boolean,
    key: (T) -> String,
    render: @Composable (T, Boolean, Boolean, Modifier) -> Unit,
): Boolean {
    var followsGrid = false
    fun section(id: BrowseFolderSection, header: String, title: Int, rows: List<T>) {
        if (rows.isEmpty()) return
        val compact = followsGrid
        item(key = header, span = { GridItemSpan(maxLineSpan) }) {
            BrowseSectionHeader(
                stringResource(title),
                section = id,
                compactTop = compact && !Settings.gridCards.collectAsState().value,
                onClick = { toggle(id) },
            )
        }
        followsGrid = grid && id != BrowseFolderSection.Directories && id !in collapsed
        if (id in collapsed) return
        items(rows, key = key) { entry ->
            render(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
        }
    }

    fun videosSection() = section(BrowseFolderSection.Videos, "hdr-vid", R.string.browse_videos, videos)

    section(BrowseFolderSection.Directories, "hdr-dirs", R.string.browse_directories, directories)
    if (music.awaitingInitialSort) return followsGrid
    if (mode != BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode == BrowseContentMode.Auto) videosSection()
    if (music.musicFiles.isNotEmpty()) {
        musicAlbums(music, grid, followsGrid, collapsed, toggle, openAlbum, albumPicks, animateItems, key, render)
        followsGrid = grid && BrowseFolderSection.Music !in collapsed
    }
    section(BrowseFolderSection.Playlists, "hdr-playlists", com.hippo.ehviewer.R.string.music_playlists, music.playlists)
    if (mode == BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode != BrowseContentMode.Auto) videosSection()
    section(BrowseFolderSection.Documents, "hdr-docs", R.string.browse_documents, documents)
    return followsGrid
}
