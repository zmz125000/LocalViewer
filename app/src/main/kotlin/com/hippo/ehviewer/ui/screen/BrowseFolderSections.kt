package com.hippo.ehviewer.ui.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.thenIf
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.FolderPick
import com.hippo.ehviewer.ui.main.browseItemKeys
import com.hippo.ehviewer.ui.main.browseItems
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicFolder
import com.hippo.ehviewer.ui.music.musicAlbums
import com.hippo.ehviewer.ui.player.progressGid
import com.hippo.ehviewer.webdav.ServerMusicView

internal val BrowseEntryRemote.Directory.folderSection: BrowseFolderSection
    get() = when {
        library != null -> BrowseFolderSection.Directories
        plexKind == PlexKind.Show -> BrowseFolderSection.Series
        caption?.musicArtist == true -> BrowseFolderSection.Artists
        caption?.musicAlbum == true -> BrowseFolderSection.Albums
        else -> BrowseFolderSection.Directories
    }

internal val ServerMusicView.folderSection: BrowseFolderSection
    get() = when (this) {
        ServerMusicView.Albums -> BrowseFolderSection.Albums
        ServerMusicView.Artists -> BrowseFolderSection.Artists
        ServerMusicView.Tracks -> BrowseFolderSection.Music
        ServerMusicView.Genres, ServerMusicView.Playlists -> BrowseFolderSection.Directories
    }

internal fun <T : BrowseVisibility, F : T> LazyGridScope.browseFolderSections(
    grid: Boolean,
    music: MusicFolder<F>,
    mode: BrowseContentMode,
    openAlbum: (MusicAlbum) -> Unit,
    albumPicks: (List<F>) -> List<FolderPick>,
    directories: List<T>,
    serverFolders: Map<BrowseFolderSection, List<T>> = emptyMap(),
    serverTracks: Boolean = false,
    headerlessSection: BrowseFolderSection? = null,
    playAlbums: ((Boolean) -> Unit)? = null,
    galleries: List<T>,
    videos: List<T>,
    videoTimes: Map<T, Long>,
    discHistory: Map<Long, Long>,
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
        if (id == headerlessSection) {
            followsGrid = grid
            return true
        }
        val compact = followsGrid
        item(key = key, span = { GridItemSpan(maxLineSpan) }) {
            val player = LocalMusicPlayer.current
            val playlists = id == BrowseFolderSection.Playlists
            val play: ((Boolean) -> Unit)? = when {
                playlists || id == BrowseFolderSection.Music && music.musicFiles.isNotEmpty() ->
                    { shuffle -> player.playSection(music, playlists, shuffle) }
                id == BrowseFolderSection.Artists || id == BrowseFolderSection.Albums -> playAlbums
                else -> null
            }
            musicSectionHeader(title, id, compact, playlists || id != BrowseFolderSection.Music || music.rows.isNotEmpty(), play) { toggle(id) }
        }
        followsGrid = grid && id != BrowseFolderSection.Directories && id !in collapsed
        return id !in collapsed
    }

    fun section(id: BrowseFolderSection, headerKey: String, title: Int, rows: List<T>) {
        if (rows.isEmpty() || !header(id, headerKey, title)) return
        browseItems(rows, key = key) { entry ->
            render(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
        }
    }

    fun videosSection() {
        if (videos.isEmpty() && discs.isEmpty()) return
        if (!header(BrowseFolderSection.Videos, "hdr-vid", R.string.browse_videos)) return
        val videoKeys = browseItemKeys(videos, key)
        fun ordinaryVideos(start: Int, end: Int) {
            items(end - start, key = { videoKeys[start + it] }) {
                render(videos[start + it], grid, false, Modifier.thenIf(animateItems) { animateItem() })
            }
        }
        // Merge bundles into the sorted videos. A tie keeps the usual disc-first order.
        var next = 0
        val bundles = discs.map { it to (discHistory[it.root.progressGid()] ?: 0L) }.sortedByDescending { it.second }
        val discKeys = browseItemKeys(bundles) { "disc-${it.first.root.identity}" }
        for ((index, bundle) in bundles.withIndex()) {
            val (disc, time) = bundle
            val start = next
            while (next < videos.size && (videoTimes[videos[next]] ?: 0L) > time) next++
            if (start < next) ordinaryVideos(start, next)
            item(key = discKeys[index]) {
                DiscCell(disc, grid, openDisc, discOverflow(disc), discCover(disc.name), Modifier.thenIf(animateItems) { animateItem() })
            }
        }
        ordinaryVideos(next, videos.size)
    }

    section(BrowseFolderSection.Directories, "hdr-dirs", R.string.browse_directories, directories)
    section(BrowseFolderSection.Series, "hdr-series", R.string.plex_shows, serverFolders[BrowseFolderSection.Series].orEmpty())
    section(BrowseFolderSection.Artists, "hdr-artists", com.hippo.ehviewer.R.string.music_artists, serverFolders[BrowseFolderSection.Artists].orEmpty())
    section(BrowseFolderSection.Albums, "hdr-albums", com.hippo.ehviewer.R.string.music_view_albums, serverFolders[BrowseFolderSection.Albums].orEmpty())
    if (music.awaitingInitialSort) return followsGrid
    if (mode != BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode == BrowseContentMode.Auto) videosSection()
    val musicTitle = if (serverTracks) com.hippo.ehviewer.R.string.music_view_tracks else com.hippo.ehviewer.R.string.music_title
    if (music.musicFiles.isNotEmpty() && header(BrowseFolderSection.Music, "music-header", musicTitle)) {
        musicAlbums(music, grid, openAlbum, albumPicks, animateItems, key, render)
    }
    section(BrowseFolderSection.Playlists, "hdr-playlists", com.hippo.ehviewer.R.string.music_playlists, music.playlists)
    if (mode == BrowseContentMode.Music) section(BrowseFolderSection.Galleries, "hdr-gal", R.string.browse_galleries, galleries)
    if (mode != BrowseContentMode.Auto) videosSection()
    section(BrowseFolderSection.Documents, "hdr-docs", R.string.browse_documents, documents)
    return followsGrid
}

@Composable
private fun musicSectionHeader(
    title: Int,
    section: BrowseFolderSection?,
    compact: Boolean,
    enabled: Boolean,
    play: ((Boolean) -> Unit)?,
    click: () -> Unit,
) {
    val buttons = play != null && Settings.browseQuickButtons.collectAsState().value
    Box {
        BrowseSectionHeader(
            stringResource(title),
            modifier = Modifier.thenIf(buttons) { padding(end = 80.dp) },
            section = section,
            compactTop = compact && !Settings.gridCards,
            onClick = click,
        )
        if (buttons) {
            Row(Modifier.matchParentSize().padding(end = 8.dp), horizontalArrangement = Arrangement.End) {
                MusicPlaybackButtons(Modifier.width(36.dp).fillMaxHeight(), enabled, play)
            }
        }
    }
}

@Composable
internal fun <T> BrowseFilterButtons(
    choices: Iterable<T>,
    active: T,
    label: (T) -> Int,
    select: (T) -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    trailing: (@Composable () -> Unit)? = null,
) {
    BrowseFilterButtons(
        choices = choices,
        active = active,
        text = { stringResource(label(it)) },
        select = select,
        modifier = modifier,
        scroll = scroll,
        trailing = trailing,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T> BrowseFilterButtons(
    choices: Iterable<T>,
    active: T,
    text: @Composable (T) -> String,
    select: (T) -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    icon: ((T) -> ImageVector?)? = null,
    maxTextWidth: ((T) -> Dp?)? = null,
    onLongClick: ((T) -> Unit)? = null,
    onBackgroundClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val backgroundClick = if (onBackgroundClick != null) {
        Modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onBackgroundClick)
    } else {
        Modifier
    }
    Row(
        modifier.then(backgroundClick).fillMaxWidth().padding(
            start = 8.dp,
            end = if (trailing != null) 0.dp else 8.dp,
            top = 4.dp,
            bottom = 4.dp,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).then(backgroundClick).horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val colors = MaterialTheme.colorScheme
            for (choice in choices) {
                val selected = choice == active
                val container = if (selected) colors.secondaryContainer else colors.surfaceContainer
                val content = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant
                val choiceIcon = icon?.invoke(choice)
                val maxW = maxTextWidth?.invoke(choice)

                @Composable
                fun ButtonLabel() {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (choiceIcon != null) {
                            Icon(
                                imageVector = choiceIcon,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = content,
                            )
                        }
                        Text(
                            text = text(choice),
                            modifier = if (maxW != null) Modifier.widthIn(max = maxW) else Modifier,
                            style = MaterialTheme.typography.labelLarge,
                            color = content,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onLongClick == null) {
                    TextButton(
                        onClick = { select(choice) },
                        modifier = Modifier.semantics { this.selected = selected },
                        shape = ShapeDefaults.Medium,
                        colors = ButtonDefaults.textButtonColors(containerColor = container),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        ButtonLabel()
                    }
                } else {
                    Surface(
                        modifier = Modifier
                            .clip(ShapeDefaults.Medium)
                            .combinedClickable(
                                role = Role.Button,
                                onClick = { select(choice) },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLongClick(choice)
                                },
                            )
                            .semantics { this.selected = selected },
                        shape = ShapeDefaults.Medium,
                        color = container,
                        contentColor = content,
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = ButtonDefaults.MinWidth, minHeight = ButtonDefaults.MinHeight)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            ButtonLabel()
                        }
                    }
                }
            }
        }
        trailing?.invoke()
    }
}
