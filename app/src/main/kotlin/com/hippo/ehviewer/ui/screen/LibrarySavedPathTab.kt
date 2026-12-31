package com.hippo.ehviewer.ui.screen

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.filterByContentModeWithFolderFallback
import com.hippo.ehviewer.library.filterRemoteByContentModeWithFolderFallback
import com.hippo.ehviewer.library.isArchiveFileName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.ui.main.BrowseArchiveGalleryRow
import com.hippo.ehviewer.ui.main.BrowseArchiveGridItem
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseDirectoryGridItem
import com.hippo.ehviewer.ui.main.BrowseDirectoryRow
import com.hippo.ehviewer.ui.main.BrowseEmptyHint
import com.hippo.ehviewer.ui.main.BrowseFileGridItem
import com.hippo.ehviewer.ui.main.BrowseFileRow
import com.hippo.ehviewer.ui.main.BrowseFolderGalleryGridItem
import com.hippo.ehviewer.ui.main.BrowseFolderGalleryRow
import com.hippo.ehviewer.ui.main.BrowsePhotoGridImageItem
import com.hippo.ehviewer.ui.main.BrowseVideoGridItem
import com.hippo.ehviewer.ui.main.BrowseVideoRow
import com.hippo.ehviewer.ui.main.HistoryGridItem
import com.hippo.ehviewer.ui.main.HistoryListItem
import com.hippo.ehviewer.ui.music.MusicCoverBadge
import com.hippo.ehviewer.ui.music.MusicOpenMode
import com.hippo.ehviewer.ui.music.MusicPlayer
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.isMusic
import com.hippo.ehviewer.ui.music.loadServerAlbum
import com.hippo.ehviewer.ui.openLocalBrowseDir
import com.hippo.ehviewer.ui.openSmbBrowseDir
import com.hippo.ehviewer.ui.openWebDavBrowseDir
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.webdav.NAVIDROME_ALBUMS_BY_ID
import com.hippo.ehviewer.webdav.NavidromeAlbumFeed
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING
import com.hippo.ehviewer.webdav.POSTER
import com.hippo.ehviewer.webdav.SERVER_HISTORY_LIMIT
import com.hippo.ehviewer.webdav.SERVER_REFRESH_INTERVAL_MS
import com.hippo.ehviewer.webdav.SERVER_REFRESH_WINDOW_MS
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.isCatalog
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.isVideoServer
import com.hippo.ehviewer.webdav.refreshServerRootFeeds
import com.hippo.ehviewer.webdav.remoteCatalog
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Stable
internal data class PinnedPathListing(
    val target: SavedExplorerPaths.Resolved,
    val loading: Boolean = true,
    val error: String? = null,
    val localEntries: List<BrowseEntry> = emptyList(),
    val remoteEntries: List<BrowseEntryRemote> = emptyList(),
    val historyEntries: List<GalleryInfo>? = null,
    val localRoot: LibraryRootEntity? = null,
    val webDavSource: WebDavSourceEntity? = null,
    val isPlexPhotoDir: Boolean = false,
)

@Composable
internal fun rememberPinnedPathListing(
    target: SavedExplorerPaths.Resolved?,
    roots: List<LibraryRootEntity>,
    smbSources: List<SmbSourceEntity>,
    webDavSources: List<WebDavSourceEntity>,
): PinnedPathListing? {
    if (target == null) return null
    val localRoot = remember(target, roots) {
        if (target.kind == ExplorerWindows.Kind.Local) roots.firstOrNull { it.id == target.sourceId } else null
    }
    val smbSource = remember(target, smbSources) {
        if (target.kind == ExplorerWindows.Kind.Smb) smbSources.firstOrNull { it.id == target.sourceId } else null
    }
    val webDavSource = remember(target, webDavSources) {
        if (target.kind == ExplorerWindows.Kind.WebDav) webDavSources.firstOrNull { it.id == target.sourceId } else null
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val isPlexContinueWatching = target.kind == ExplorerWindows.Kind.WebDav &&
        target.relativePath == PLEX_CONTINUE_WATCHING &&
        webDavSource?.isVideoServer == true
    val isNavidromeRecent = target.kind == ExplorerWindows.Kind.WebDav &&
        target.relativePath == PLEX_CONTINUE_WATCHING &&
        webDavSource?.isNavidrome == true
    val plexHistory = if (isPlexContinueWatching) {
        remember(target.sourceId) {
            EhDB.sourceVideoHistory(target.sourceId, SERVER_HISTORY_LIMIT, includeHidden = false)
        }.collectAsState(initial = null).value?.mapNotNull { row ->
            val path = LocalHistory.webDavHistoryPath(target.sourceId, row.uploader)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val name = row.title?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/').serverLabel()
            val season = PLEX_SEASON_TAG in row.simpleTags.orEmpty()
            LocalHistory.webDavFileInfo(target.sourceId, path, name, null, isVideo = true, plexSeason = season)
        }
    } else {
        null
    }
    val cachedPlexPhoto = target.kind == ExplorerWindows.Kind.WebDav &&
        webDavSource?.isPlex == true &&
        target.relativePath.isNotEmpty() &&
        target.relativePath != PLEX_CONTINUE_WATCHING &&
        remoteCatalog.cachedLibrary(webDavSource, target.relativePath.substringBefore('/')) == MediaLibrary.Photo
    var state by remember(target.key, webDavSource) {
        val ramCached = if (isNavidromeRecent) {
            remoteCatalog.cachedRootEntries(webDavSource, listOf(NavidromeAlbumFeed.Recent.type))[NavidromeAlbumFeed.Recent.type]
        } else {
            null
        }
        mutableStateOf(
            PinnedPathListing(
                target = target,
                loading = if (isPlexContinueWatching) false else ramCached == null,
                remoteEntries = ramCached.orEmpty(),
                localRoot = localRoot,
                webDavSource = webDavSource,
                isPlexPhotoDir = cachedPlexPhoto,
            ),
        )
    }
    LaunchedEffect(lifecycleOwner, target.key, localRoot, smbSource, webDavSource) {
        if (isPlexContinueWatching) {
            val source = requireNotNull(webDavSource)
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!LocalNetworkPermission.isGranted()) return@repeatOnLifecycle
                val password = withIOContext { WebDavPasswordStore.get(source.id) }
                val windowStart = SystemClock.elapsedRealtime()
                while (isActive && SystemClock.elapsedRealtime() - windowStart < SERVER_REFRESH_WINDOW_MS) {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        withIOContext { refreshServerRootFeeds(source, password) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Cached EhDB rows stay visible when server is unreachable.
                    }
                    delay((started + SERVER_REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }
            return@LaunchedEffect
        }
        if (isNavidromeRecent) {
            val source = requireNotNull(webDavSource)
            if (state.remoteEntries.isEmpty()) {
                val diskCached = withIOContext {
                    remoteCatalog.loadCachedRootEntries(source, listOf(NavidromeAlbumFeed.Recent.type))[NavidromeAlbumFeed.Recent.type]
                }
                if (diskCached != null) {
                    state = state.copy(remoteEntries = diskCached, loading = false, error = null)
                }
            }
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!LocalNetworkPermission.isGranted()) {
                    state = state.copy(loading = false)
                    return@repeatOnLifecycle
                }
                val password = withIOContext { WebDavPasswordStore.get(source.id) }
                val windowStart = SystemClock.elapsedRealtime()
                while (isActive && SystemClock.elapsedRealtime() - windowStart < SERVER_REFRESH_WINDOW_MS) {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        val rows: List<BrowseEntryRemote> = withIOContext {
                            remoteCatalog.rootAlbums(source, password, NavidromeAlbumFeed.Recent)
                        }
                        if (state.remoteEntries != rows || state.loading || state.error != null) {
                            state = state.copy(remoteEntries = rows, loading = false, error = null)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (err: Exception) {
                        state = state.copy(
                            loading = false,
                            error = if (state.remoteEntries.isEmpty()) err.message ?: err.javaClass.simpleName else null,
                        )
                    }
                    delay((started + SERVER_REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                }
            }
            return@LaunchedEffect
        }
        state = state.copy(
            loading = true,
            error = null,
            localRoot = localRoot,
            webDavSource = webDavSource,
        )
        runCatching {
            when (target.kind) {
                ExplorerWindows.Kind.Local -> {
                    val root = localRoot ?: return@runCatching
                    val rootPath = LocalLibrary.rootPath(root) ?: return@runCatching
                    val listedPath = if (target.relativePath.isEmpty()) rootPath else rootPath.resolveRelative(target.relativePath)
                    val entries = LocalFolderListing.listDirectory(
                        rootId = root.id,
                        rootPath = rootPath,
                        relativeDir = target.relativePath,
                        listedPath = listedPath,
                        preferMediaStore = root.prefersMediaStore,
                        useCache = true,
                        onCached = { cached ->
                            state = state.copy(localEntries = cached, loading = true)
                        },
                    )
                    state = state.copy(localEntries = entries, loading = false, error = null)
                }
                ExplorerWindows.Kind.Smb -> {
                    val source = smbSource ?: return@runCatching
                    val cached = withIOContext {
                        BrowseSession.getSmbCachedListing(source.id, target.relativePath)?.entries
                            ?: NetworkFolderIndexCache.loadSmb(
                                source.id,
                                SmbGateway.sourceConfigKey(source),
                                target.relativePath,
                            )
                    }
                    if (!cached.isNullOrEmpty()) {
                        state = state.copy(remoteEntries = cached, loading = true)
                    }
                    val password = withIOContext { SmbPasswordStore.get(source.id) }
                    val entries = SmbGateway.listDirectory(
                        source = source,
                        password = password,
                        relativeDir = target.relativePath,
                        useCache = true,
                        onCached = { rows ->
                            state = state.copy(remoteEntries = rows, loading = true)
                        },
                    )
                    state = state.copy(remoteEntries = entries, loading = false, error = null)
                }
                ExplorerWindows.Kind.WebDav -> {
                    val source = webDavSource ?: return@runCatching
                    val password = withIOContext { WebDavPasswordStore.get(source.id) }
                    val plexPhoto = withIOContext {
                        source.isPlex && target.relativePath.isNotEmpty() &&
                            remoteCatalog.isPhotoLibraryDir(source, password, target.relativePath)
                    }
                    if (plexPhoto && !state.isPlexPhotoDir) {
                        state = state.copy(isPlexPhotoDir = true)
                    }
                    val cached = withIOContext {
                        BrowseSession.getWebDavCachedListing(source.id, target.relativePath)?.entries
                            ?: NetworkFolderIndexCache.loadWebDav(
                                source.id,
                                WebDavGateway.sourceConfigKey(source),
                                target.relativePath,
                            )
                    }
                    if (!cached.isNullOrEmpty()) {
                        state = state.copy(remoteEntries = cached, loading = true, isPlexPhotoDir = plexPhoto)
                    }
                    val entries = WebDavGateway.listDirectory(
                        source = source,
                        password = password,
                        relativeDir = target.relativePath,
                        useCache = true,
                        onCached = { rows ->
                            state = state.copy(remoteEntries = rows, loading = true, isPlexPhotoDir = plexPhoto)
                        },
                    )
                    state = state.copy(remoteEntries = entries, loading = false, error = null, isPlexPhotoDir = plexPhoto)
                }
            }
        }.onFailure { err ->
            state = state.copy(loading = false, error = err.message ?: err.javaClass.simpleName)
        }
    }
    val effectiveState = state.copy(isPlexPhotoDir = state.isPlexPhotoDir || cachedPlexPhoto)
    return if (isPlexContinueWatching) {
        effectiveState.copy(
            loading = plexHistory == null,
            historyEntries = plexHistory,
        )
    } else {
        effectiveState
    }
}

private fun joinRel(parent: String, child: String): String {
    val cleanParent = parent.trim('/')
    val cleanChild = child.trim('/')
    return when {
        cleanParent.isEmpty() -> cleanChild
        cleanChild.isEmpty() -> cleanParent
        else -> "$cleanParent/$cleanChild"
    }
}

private fun remoteCover(
    kind: ExplorerWindows.Kind,
    sourceId: Long,
    webDavSource: WebDavSourceEntity?,
    relFile: String?,
): BrowseCover? {
    val rel = relFile?.takeIf { it.isNotBlank() } ?: return null
    val isArchive = isArchiveFileName(rel)
    return when (kind) {
        ExplorerWindows.Kind.WebDav -> if (isArchive && webDavSource?.isMediaServer != true) {
            BrowseCover.WebDavArchive(sourceId, rel)
        } else {
            val coverRel = if (webDavSource?.isPlex == true && !rel.endsWith("/$POSTER") && isImageFileName(rel.substringAfterLast('/'))) {
                HistoryThumbKey.plexPosterPath(rel)
            } else {
                rel
            }
            BrowseCover.WebDav(sourceId, coverRel, webDavSource)
        }
        ExplorerWindows.Kind.Smb -> if (isArchive) {
            BrowseCover.SmbArchive(sourceId, rel)
        } else {
            BrowseCover.Smb(sourceId, rel)
        }
        ExplorerWindows.Kind.Local -> null
    }
}

internal fun LazyGridScope.pinnedPathItems(
    listing: PinnedPathListing?,
    grid: Boolean,
    animateItems: Boolean,
    query: String,
    context: Context,
    scope: CoroutineScope,
    navigator: DestinationsNavigator,
    musicPlayer: MusicPlayer,
    onOpenHistory: (GalleryEntity) -> Unit,
    serverSort: ServerLibrarySort? = null,
    musicMode: Boolean = false,
) {
    if (listing == null) return
    val target = listing.target
    val showVirtual = Settings.browseShowVirtualGalleries.value
    val showThumbs = Settings.browseFolderThumbs.value
    val q = query.trim()
    val folderMode = if (musicMode) BrowseContentMode.Music else BrowseContentMode.Auto

    if (target.kind == ExplorerWindows.Kind.Local) {
        val autoFiltered = listing.localEntries.filterByContentModeWithFolderFallback(
            mode = folderMode,
            showHidden = false,
            showVirtualGalleries = showVirtual,
            allTypes = q.isNotEmpty(),
        )
        val groupedImages = if (autoFiltered.effectiveMode == BrowseContentMode.Auto) {
            autoFiltered.entries.firstNotNullOfOrNull { entry ->
                (entry as? BrowseEntry.FolderGallery)?.takeIf { it.relativeName.isEmpty() }?.imageFileNames
            }?.toHashSet()
        } else {
            null
        }
        val visible = autoFiltered.entries.filter { entry ->
            (entry !is BrowseEntry.RegularFile || groupedImages?.contains(entry.name) != true) &&
                (q.isEmpty() || entry.name.contains(q, ignoreCase = true))
        }
        if (visible.isEmpty()) {
            pinnedPathStatusItem(listing.loading, listing.error, q.isNotEmpty())
            return
        }
        val root = listing.localRoot ?: return
        val rootPath = LocalLibrary.rootPath(root) ?: return
        val localMusicQueue = visible.filterIsInstance<BrowseEntry.RegularFile>()
            .filter { isMusic(it.name) }
            .map { file ->
                MusicTrack(
                    name = file.name,
                    source = BrowseCover.Local(file.path),
                    size = file.size,
                    modified = file.lastModifiedMs,
                )
            }
        items(visible.size, key = { "pin-local-${target.key}-${visible[it].javaClass.simpleName}-${visible[it].name}-$it" }) { idx ->
            val itemMod = Modifier.thenIf(animateItems) { animateItem() }
            when (val entry = visible[idx]) {
                is BrowseEntry.Directory -> {
                    val childRel = joinRel(target.relativePath, entry.relativeName)
                    val cover = entry.coverPath?.let { path ->
                        if (isArchiveFileName(path.name)) BrowseCover.LocalArchive(path) else BrowseCover.Local(path)
                    }
                    val open = {
                        with(navigator) {
                            openLocalBrowseDir(
                                rootId = root.id,
                                rootDisplayName = root.displayName,
                                rootPath = rootPath,
                                relativePath = childRel,
                                preferMediaStore = root.prefersMediaStore,
                                fromLibrary = true,
                            )
                        }
                    }
                    if (grid) {
                        BrowseDirectoryGridItem(
                            name = entry.name,
                            onClick = open,
                            modifier = itemMod,
                            cover = cover,
                            showFolderThumb = showThumbs,
                        )
                    } else {
                        BrowseDirectoryRow(
                            name = entry.name,
                            onClick = open,
                            modifier = itemMod,
                            cover = cover,
                            showFolderThumb = showThumbs,
                            lastModifiedMs = entry.lastModifiedMs,
                            sizeBytes = entry.size,
                        )
                    }
                }
                is BrowseEntry.FolderGallery -> {
                    val childRel = joinRel(target.relativePath, entry.relativeName)
                    val cover = entry.coverPath?.let { BrowseCover.Local(it) }
                    val open = {
                        onOpenHistory(
                            LocalHistory.localFolderGalleryInfo(
                                rootId = root.id,
                                relativePath = childRel,
                                title = entry.name,
                                thumbKey = entry.coverPath?.toString(),
                                pages = entry.pageCount,
                            ).asEntity(),
                        )
                    }
                    if (grid) {
                        BrowseFolderGalleryGridItem(
                            name = entry.name,
                            pageCount = entry.pageCount,
                            onClick = open,
                            modifier = itemMod,
                            cover = cover,
                        )
                    } else {
                        BrowseFolderGalleryRow(
                            name = entry.name,
                            pageCount = entry.pageCount,
                            onClick = open,
                            modifier = itemMod,
                            cover = cover,
                        )
                    }
                }
                is BrowseEntry.ArchiveGallery -> {
                    val cover = BrowseCover.LocalArchive(entry.path)
                    val open = {
                        onOpenHistory(
                            LocalHistory.localArchiveInfo(
                                path = entry.path.toString(),
                                title = entry.name,
                                pages = entry.pageCount,
                            ).asEntity(),
                        )
                    }
                    if (grid) {
                        BrowseArchiveGridItem(name = entry.name, onClick = open, modifier = itemMod, cover = cover, pageCount = entry.pageCount)
                    } else {
                        BrowseArchiveGalleryRow(
                            name = entry.name,
                            onClick = open,
                            modifier = itemMod,
                            cover = cover,
                            fileName = entry.name,
                            sizeBytes = entry.size,
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                }
                is BrowseEntry.VideoFile -> {
                    val thumb = VideoThumbnailSource.Local(entry.path.toString())
                    val open = {
                        onOpenHistory(
                            LocalHistory.localFileInfo(
                                path = entry.path.toString(),
                                title = entry.name,
                                isVideo = true,
                            ).asEntity(),
                        )
                    }
                    if (grid) {
                        BrowseVideoGridItem(name = entry.name, onClick = open, modifier = itemMod, thumbnailSource = thumb)
                    } else {
                        BrowseVideoRow(
                            name = entry.name,
                            onClick = open,
                            modifier = itemMod,
                            thumbnailSource = thumb,
                            fileName = entry.name,
                            sizeBytes = entry.size,
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                }
                is BrowseEntry.RegularFile -> {
                    val open = {
                        if (isMusic(entry.name) && localMusicQueue.isNotEmpty()) {
                            val trackIdx = localMusicQueue.indexOfFirst { (it.source as? BrowseCover.Local)?.path == entry.path }.coerceAtLeast(0)
                            val song = localMusicQueue[trackIdx]
                            scope.launch {
                                when (musicPlayer.openMode) {
                                    MusicOpenMode.AddTrack -> musicPlayer.appendTrack(song)
                                    MusicOpenMode.AddAlbum -> musicPlayer.appendTracks(localMusicQueue)
                                    MusicOpenMode.PlayAlbum -> musicPlayer.playFromBrowser(localMusicQueue, trackIdx)
                                }
                            }
                            Unit
                        } else {
                            onOpenHistory(
                                LocalHistory.localFileInfo(
                                    path = entry.path.toString(),
                                    title = entry.name,
                                    isVideo = false,
                                ).asEntity(),
                            )
                        }
                    }
                    val isImage = isImageFileName(entry.name)
                    if (grid && isImage) {
                        BrowsePhotoGridImageItem(
                            name = entry.name,
                            onClick = open,
                            onLongClick = open,
                            modifier = itemMod,
                            cover = BrowseCover.Local(entry.path),
                            showPhotoThumb = true,
                        )
                    } else if (grid) {
                        BrowseFileGridItem(name = entry.name, onClick = open, modifier = itemMod)
                    } else {
                        BrowseFileRow(
                            name = entry.name,
                            onClick = open,
                            modifier = itemMod,
                            cover = if (isImage) BrowseCover.Local(entry.path) else null,
                            showPhotoThumb = isImage,
                            fileName = entry.name,
                            sizeBytes = entry.size,
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                }
            }
        }
        return
    }

    val webDavSource = listing.webDavSource
    val isPlexContinueWatching = target.kind == ExplorerWindows.Kind.WebDav &&
        target.relativePath == PLEX_CONTINUE_WATCHING &&
        webDavSource?.isVideoServer == true
    val showPages = Settings.showGalleryPages.value
    val showProgress = Settings.showReadingProgress.value
    if (isPlexContinueWatching) {
        val serverSource = requireNotNull(webDavSource)
        val rows = listing.historyEntries.orEmpty().filter { info ->
            q.isEmpty() || info.title.orEmpty().contains(q, ignoreCase = true)
        }
        if (rows.isEmpty()) {
            pinnedPathStatusItem(listing.loading, listing.error, q.isNotEmpty())
            return
        }
        items(rows.size, key = { "pin-plex-${target.key}-${rows[it].gid}" }) { idx ->
            val info = rows[idx]
            val path = LocalHistory.webDavHistoryPath(target.sourceId, info.uploader).orEmpty()
            val season = PLEX_SEASON_TAG in info.simpleTags.orEmpty()
            val open = { onOpenHistory(info.asEntity()) }
            val openFolder = {
                if (path.isNotEmpty()) {
                    val folderPath = if (season) path else path.substringBeforeLast('/', "")
                    with(navigator) { openWebDavBrowseDir(target.sourceId, folderPath, fromLibrary = true) }
                }
            }
            val itemMod = Modifier.thenIf(animateItems) { animateItem() }
            if (grid) {
                HistoryGridItem(
                    info = info,
                    onClick = open,
                    onCaptionLongClick = openFolder,
                    showPages = showPages,
                    showProgress = showProgress,
                    modifier = itemMod,
                    catalog = HistorySection.Plex,
                    catalogIcon = serverSource.sourceIcon(),
                )
            } else {
                HistoryListItem(
                    onClick = open,
                    onLongClick = open,
                    onCaptionLongClick = openFolder,
                    info = info,
                    showPages = showPages,
                    showProgress = showProgress,
                    modifier = itemMod,
                    catalog = HistorySection.Plex,
                    catalogIcon = serverSource.sourceIcon(),
                )
            }
        }
        return
    }

    val useFolderMode = target.kind == ExplorerWindows.Kind.Smb ||
        webDavSource?.isCatalog != true ||
        listing.isPlexPhotoDir
    val visible = if (useFolderMode) {
        val autoFiltered = listing.remoteEntries.filterRemoteByContentModeWithFolderFallback(
            allowFolderFallback = true,
            mode = if (listing.isPlexPhotoDir) BrowseContentMode.Auto else folderMode,
            showHidden = false,
            showVirtualGalleries = showVirtual,
            allTypes = q.isNotEmpty(),
        )
        val groupedImages = if (autoFiltered.effectiveMode == BrowseContentMode.Auto) {
            autoFiltered.entries.firstNotNullOfOrNull { entry ->
                (entry as? BrowseEntryRemote.FolderGallery)?.takeIf { it.relativeName.isEmpty() }?.imageFileNames
            }?.toHashSet()
        } else {
            null
        }
        autoFiltered.entries.filter { entry ->
            (entry !is BrowseEntryRemote.Directory || !entry.unreachable) &&
                (entry !is BrowseEntryRemote.RegularFile || (groupedImages?.contains(entry.fileName) != true && groupedImages?.contains(entry.name) != true)) &&
                (q.isEmpty() || entry.name.contains(q, ignoreCase = true))
        }.let { rows -> serverSort?.order(rows) ?: rows }
    } else {
        listing.remoteEntries.filter { entry ->
            !entry.hidden &&
                (showVirtual || !entry.virtual) &&
                (entry !is BrowseEntryRemote.Directory || !entry.unreachable) &&
                (q.isEmpty() || entry.name.contains(q, ignoreCase = true))
        }.let { rows -> serverSort?.order(rows) ?: rows }
    }
    if (visible.isEmpty()) {
        pinnedPathStatusItem(listing.loading, listing.error, q.isNotEmpty())
        return
    }
    val entryBasePath = if (target.kind == ExplorerWindows.Kind.WebDav && target.relativePath == PLEX_CONTINUE_WATCHING && webDavSource?.isNavidrome == true) {
        NAVIDROME_ALBUMS_BY_ID
    } else {
        target.relativePath
    }
    val remoteMusicQueue = visible.filterIsInstance<BrowseEntryRemote.RegularFile>()
        .filter { isMusic(it.fileName) }
        .mapNotNull { file ->
            val fileRel = joinRel(entryBasePath, file.fileName)
            val src = when (target.kind) {
                ExplorerWindows.Kind.WebDav -> BrowseCover.WebDav(target.sourceId, fileRel, webDavSource)
                ExplorerWindows.Kind.Smb -> BrowseCover.Smb(target.sourceId, fileRel)
                ExplorerWindows.Kind.Local -> null
            } ?: return@mapNotNull null
            MusicTrack(
                name = file.fileName.substringAfterLast('/'),
                source = src,
                size = file.size,
                modified = file.lastModifiedMs,
                serverRelations = file.caption?.relations,
            )
        }
    items(visible.size, key = { "pin-remote-${target.key}-${visible[it].javaClass.simpleName}-${visible[it].name}-$it" }) { idx ->
        val itemMod = Modifier.thenIf(animateItems) { animateItem() }
        when (val entry = visible[idx]) {
            is BrowseEntryRemote.Directory -> {
                val childRel = joinRel(entryBasePath, entry.relativeName)
                val coverRel = entry.caption?.artworkPath ?: entry.coverFileName?.let { joinRel(childRel, it) }
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, coverRel)
                val browse = {
                    with(navigator) {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            openWebDavBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        } else {
                            openSmbBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        }
                    }
                }
                if (target.kind == ExplorerWindows.Kind.WebDav && entry.plexKind == PlexKind.Season) {
                    val play = {
                        onOpenHistory(
                            LocalHistory.webDavFileInfo(
                                sourceId = target.sourceId,
                                rel = childRel,
                                name = entry.name,
                                cover = null,
                                isVideo = true,
                                plexSeason = true,
                            ).asEntity(),
                        )
                    }
                    if (grid) {
                        BrowseVideoGridItem(
                            name = entry.name,
                            onClick = play,
                            modifier = itemMod,
                            onLongClick = browse,
                            onCaptionClick = browse,
                            folderCover = cover,
                        ) { MusicCoverBadge(disc = false) }
                    } else {
                        BrowseVideoRow(
                            name = entry.name,
                            onClick = play,
                            modifier = itemMod,
                            onLongClick = browse,
                            onCaptionClick = browse,
                            folderCover = cover,
                            plexMetadata = entry.plexMetadata,
                            typeLabel = stringResource(R.string.plex_seasons),
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                } else if (target.kind == ExplorerWindows.Kind.WebDav && entry.caption?.musicAlbum == true && webDavSource != null) {
                    val playAlbum = {
                        scope.launch {
                            val tracks = try {
                                loadServerAlbum(webDavSource, childRel, cover)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                Toast.makeText(context, com.hippo.ehviewer.R.string.music_load_failed, Toast.LENGTH_SHORT).show()
                                return@launch
                            }
                            if (tracks.isEmpty()) {
                                Toast.makeText(context, com.hippo.ehviewer.R.string.music_empty_folder, Toast.LENGTH_SHORT).show()
                            } else if (musicPlayer.openMode == MusicOpenMode.PlayAlbum) {
                                musicPlayer.playFromBrowser(tracks, 0, resumeAlbum = true)
                            } else {
                                musicPlayer.appendTracks(tracks)
                            }
                        }
                        Unit
                    }
                    if (grid) {
                        BrowseDirectoryGridItem(
                            name = entry.name,
                            onClick = playAlbum,
                            modifier = itemMod,
                            onLongClick = browse,
                            cover = cover,
                            showFolderThumb = true,
                            folderIcon = Icons.Default.MusicNote,
                            captionBelow = true,
                            musicDetails = entry.caption.details,
                        )
                    } else {
                        BrowseDirectoryRow(
                            name = entry.name,
                            onClick = playAlbum,
                            modifier = itemMod,
                            onLongClick = browse,
                            cover = cover,
                            showFolderThumb = true,
                            folderIcon = Icons.Default.MusicNote,
                            lastModifiedMs = entry.lastModifiedMs,
                            sizeBytes = entry.size,
                        )
                    }
                } else {
                    val icon = when {
                        entry.relativeName.startsWith("@playlist-") -> Icons.Default.MusicNote
                        webDavSource?.isCatalog == true -> entry.library.folderIcon()
                        else -> Icons.Default.Folder
                    }
                    if (grid) {
                        BrowseDirectoryGridItem(
                            name = entry.name,
                            onClick = browse,
                            modifier = itemMod,
                            cover = cover,
                            showFolderThumb = showThumbs || webDavSource?.isMediaServer == true,
                            folderIcon = icon,
                            captionBelow = webDavSource?.isMediaServer == true,
                            musicDetails = entry.caption?.details,
                        )
                    } else {
                        BrowseDirectoryRow(
                            name = entry.name,
                            onClick = browse,
                            modifier = itemMod,
                            cover = cover,
                            showFolderThumb = showThumbs || webDavSource?.isMediaServer == true,
                            folderIcon = icon,
                            lastModifiedMs = entry.lastModifiedMs,
                            sizeBytes = entry.size,
                        )
                    }
                }
            }
            is BrowseEntryRemote.FolderGallery -> {
                val childRel = joinRel(target.relativePath, entry.relativeName)
                val coverRel = entry.coverFileName?.let { joinRel(childRel, it) }
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, coverRel)
                val open = {
                    val info = if (target.kind == ExplorerWindows.Kind.WebDav) {
                        LocalHistory.webDavFolderGalleryInfo(
                            sourceId = target.sourceId,
                            remoteDir = childRel,
                            title = entry.name,
                            thumbKey = coverRel?.let { HistoryThumbKey.looseRemoteCoverKey(false, target.sourceId, it) },
                            pages = entry.pageCount,
                        )
                    } else {
                        LocalHistory.smbFolderGalleryInfo(
                            sourceId = target.sourceId,
                            remoteDir = childRel,
                            title = entry.name,
                            thumbKey = coverRel?.let { HistoryThumbKey.smb(target.sourceId, it) },
                            pages = entry.pageCount,
                        )
                    }
                    onOpenHistory(info.asEntity())
                }
                if (grid) {
                    BrowseFolderGalleryGridItem(
                        name = entry.name,
                        pageCount = entry.pageCount,
                        onClick = open,
                        modifier = itemMod,
                        cover = cover,
                    )
                } else {
                    BrowseFolderGalleryRow(
                        name = entry.name,
                        pageCount = entry.pageCount,
                        onClick = open,
                        modifier = itemMod,
                        cover = cover,
                    )
                }
            }
            is BrowseEntryRemote.ArchiveGallery -> {
                val archiveRel = joinRel(entry.parentRelativeName, entry.fileName)
                val fileRel = joinRel(target.relativePath, archiveRel)
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, fileRel)
                val open = {
                    val info = if (target.kind == ExplorerWindows.Kind.WebDav) {
                        LocalHistory.webDavArchiveInfo(target.sourceId, fileRel, entry.name, pages = entry.pageCount)
                    } else {
                        LocalHistory.smbArchiveInfo(target.sourceId, fileRel, entry.name, pages = entry.pageCount)
                    }
                    onOpenHistory(info.asEntity())
                }
                if (grid) {
                    BrowseArchiveGridItem(name = entry.name, onClick = open, modifier = itemMod, cover = cover, pageCount = entry.pageCount)
                } else {
                    BrowseArchiveGalleryRow(
                        name = entry.name,
                        onClick = open,
                        modifier = itemMod,
                        cover = cover,
                        fileName = entry.fileName,
                        sizeBytes = entry.size,
                        lastModifiedMs = entry.lastModifiedMs,
                    )
                }
            }
            is BrowseEntryRemote.VideoFile -> {
                val fileRel = joinRel(target.relativePath, entry.fileName)
                val season = target.kind == ExplorerWindows.Kind.WebDav && entry.plexKind == PlexKind.Season
                val cover = if (webDavSource?.isMediaServer == true && entry.caption?.poster == true) {
                    BrowseCover.WebDav(target.sourceId, HistoryThumbKey.plexPosterPath(fileRel), webDavSource)
                } else {
                    null
                }
                val thumb = if (cover == null) {
                    when (target.kind) {
                        ExplorerWindows.Kind.WebDav -> VideoThumbnailSource.WebDav(target.sourceId, fileRel)
                        ExplorerWindows.Kind.Smb -> VideoThumbnailSource.Smb(target.sourceId, fileRel)
                        ExplorerWindows.Kind.Local -> null
                    }
                } else {
                    null
                }
                val open = {
                    val info = if (target.kind == ExplorerWindows.Kind.WebDav) {
                        LocalHistory.webDavFileInfo(
                            sourceId = target.sourceId,
                            rel = fileRel,
                            name = entry.name,
                            cover = null,
                            isVideo = true,
                            plexSeason = season,
                        )
                    } else {
                        LocalHistory.smbFileInfo(
                            sourceId = target.sourceId,
                            remotePath = fileRel,
                            title = entry.name,
                            isVideo = true,
                        )
                    }
                    onOpenHistory(info.asEntity())
                }
                val openSeasonFolder = if (season) {
                    { with(navigator) { openWebDavBrowseDir(target.sourceId, fileRel, fromLibrary = true) } }
                } else {
                    null
                }
                if (grid) {
                    BrowseVideoGridItem(
                        name = entry.name,
                        onClick = open,
                        modifier = itemMod,
                        thumbnailSource = thumb,
                        onLongClick = openSeasonFolder,
                        onCaptionClick = openSeasonFolder,
                        folderCover = cover,
                        badge = if (season) {
                            { MusicCoverBadge(disc = false) }
                        } else {
                            null
                        },
                    )
                } else {
                    BrowseVideoRow(
                        name = entry.name,
                        onClick = open,
                        modifier = itemMod,
                        thumbnailSource = thumb,
                        onLongClick = openSeasonFolder,
                        onCaptionClick = openSeasonFolder,
                        folderCover = cover,
                        fileName = entry.fileName,
                        sizeBytes = entry.size,
                        lastModifiedMs = entry.lastModifiedMs,
                        plexMetadata = entry.plexMetadata,
                    )
                }
            }
            is BrowseEntryRemote.RegularFile -> {
                val fileRel = joinRel(entryBasePath, entry.fileName)
                val isImage = isImageFileName(entry.fileName.substringAfterLast('/'))
                val open = {
                    if (isMusic(entry.fileName) && remoteMusicQueue.isNotEmpty()) {
                        val trackIdx = remoteMusicQueue.indexOfFirst { track ->
                            when (val src = track.source) {
                                is BrowseCover.WebDav -> src.remoteRelativeFile == fileRel
                                is BrowseCover.Smb -> src.remoteRelativeFile == fileRel
                                else -> false
                            }
                        }.coerceAtLeast(0)
                        val song = remoteMusicQueue[trackIdx]
                        scope.launch {
                            when (musicPlayer.openMode) {
                                MusicOpenMode.AddTrack -> musicPlayer.appendTrack(song)
                                MusicOpenMode.AddAlbum -> musicPlayer.appendTracks(remoteMusicQueue)
                                MusicOpenMode.PlayAlbum -> musicPlayer.playFromBrowser(remoteMusicQueue, trackIdx)
                            }
                        }
                        Unit
                    } else {
                        val info = if (target.kind == ExplorerWindows.Kind.WebDav) {
                            LocalHistory.webDavFileInfo(
                                target.sourceId,
                                fileRel,
                                entry.name,
                                cover = if (isImage) HistoryThumbKey.looseRemoteCoverKey(false, target.sourceId, fileRel) else null,
                                isVideo = false,
                            )
                        } else {
                            LocalHistory.smbFileInfo(target.sourceId, fileRel, entry.name, isVideo = false)
                        }
                        onOpenHistory(info.asEntity())
                    }
                }
                if (grid && isImage) {
                    BrowsePhotoGridImageItem(
                        name = entry.name,
                        onClick = open,
                        onLongClick = open,
                        modifier = itemMod,
                        cover = remoteCover(target.kind, target.sourceId, webDavSource, fileRel),
                        showPhotoThumb = true,
                    )
                } else if (grid) {
                    BrowseFileGridItem(
                        name = entry.name,
                        onClick = open,
                        modifier = itemMod,
                        musicDetails = entry.caption?.details,
                    )
                } else {
                    BrowseFileRow(
                        name = entry.name,
                        onClick = open,
                        modifier = itemMod,
                        cover = if (isImage) remoteCover(target.kind, target.sourceId, webDavSource, fileRel) else null,
                        showPhotoThumb = isImage,
                        fileName = entry.fileName,
                        sizeBytes = entry.size,
                        lastModifiedMs = entry.lastModifiedMs,
                    )
                }
            }
        }
    }
}

private fun LazyGridScope.pinnedPathStatusItem(loading: Boolean, error: String?, searching: Boolean) {
    item(key = "pin-status", span = { GridItemSpan(maxLineSpan) }) {
        if (loading) {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val text = error ?: stringResource(if (searching) R.string.browse_search_empty else R.string.folder_empty)
            BrowseEmptyHint(text, Modifier.padding(vertical = 24.dp))
        }
    }
}
