package com.hippo.ehviewer.ui.screen

import android.content.Context
import android.os.SystemClock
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
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.isArchiveFileName
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.ui.OpenFileExternally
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
import com.hippo.ehviewer.ui.main.BrowseVideoGridItem
import com.hippo.ehviewer.ui.main.BrowseVideoRow
import com.hippo.ehviewer.ui.main.HistoryGridItem
import com.hippo.ehviewer.ui.main.HistoryListItem
import com.hippo.ehviewer.ui.openLocalBrowseDir
import com.hippo.ehviewer.ui.openSmbBrowseDir
import com.hippo.ehviewer.ui.openWebDavBrowseDir
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.webdav.NAVIDROME_ALBUMS_BY_ID
import com.hippo.ehviewer.webdav.NavidromeAlbumFeed
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING
import com.hippo.ehviewer.webdav.SERVER_HISTORY_LIMIT
import com.hippo.ehviewer.webdav.SERVER_REFRESH_INTERVAL_MS
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.isCatalog
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.isVideoServer
import com.hippo.ehviewer.webdav.refreshServerHistory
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
    var state by remember(target.key, webDavSource) {
        val ramCached = if (isNavidromeRecent) {
            remoteCatalog.cachedRootEntries(webDavSource!!, listOf(NavidromeAlbumFeed.Recent.type))[NavidromeAlbumFeed.Recent.type]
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
            ),
        )
    }
    LaunchedEffect(lifecycleOwner, target.key, localRoot, smbSource, webDavSource) {
        if (isPlexContinueWatching) {
            val source = requireNotNull(webDavSource)
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (!LocalNetworkPermission.isGranted()) return@repeatOnLifecycle
                val password = withIOContext { WebDavPasswordStore.get(source.id) }
                while (isActive) {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        withIOContext { refreshServerHistory(source, password) }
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
                while (isActive) {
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
                    val cached = withIOContext {
                        BrowseSession.getWebDavCachedListing(source.id, target.relativePath)?.entries
                            ?: NetworkFolderIndexCache.loadWebDav(
                                source.id,
                                WebDavGateway.sourceConfigKey(source),
                                target.relativePath,
                            )
                    }
                    if (!cached.isNullOrEmpty()) {
                        state = state.copy(remoteEntries = cached, loading = true)
                    }
                    val entries = WebDavGateway.listDirectory(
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
            }
        }.onFailure { err ->
            state = state.copy(loading = false, error = err.message ?: err.javaClass.simpleName)
        }
    }
    return if (isPlexContinueWatching) {
        state.copy(
            loading = plexHistory == null,
            historyEntries = plexHistory,
        )
    } else {
        state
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
            BrowseCover.WebDav(sourceId, rel, webDavSource)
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
    query: String,
    context: Context,
    scope: CoroutineScope,
    navigator: DestinationsNavigator,
) {
    if (listing == null) return
    val target = listing.target
    val showVirtual = Settings.browseShowVirtualGalleries.value
    val showThumbs = Settings.browseFolderThumbs.value
    val q = query.trim()

    if (target.kind == ExplorerWindows.Kind.Local) {
        val visible = listing.localEntries.filter { entry ->
            !entry.hidden &&
                (showVirtual || !entry.virtual) &&
                (q.isEmpty() || entry.name.contains(q, ignoreCase = true))
        }
        if (visible.isEmpty()) {
            pinnedPathStatusItem(listing.loading, listing.error, q.isNotEmpty())
            return
        }
        val root = listing.localRoot ?: return
        val rootPath = LocalLibrary.rootPath(root) ?: return
        items(visible.size, key = { "pin-local-${target.key}-${visible[it].javaClass.simpleName}-${visible[it].name}-$it" }) { idx ->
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
                            cover = cover,
                            showFolderThumb = showThumbs,
                        )
                    } else {
                        BrowseDirectoryRow(
                            name = entry.name,
                            onClick = open,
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
                        BrowseFolderGalleryGridItem(
                            name = entry.name,
                            pageCount = entry.pageCount,
                            onClick = open,
                            cover = cover,
                        )
                    } else {
                        BrowseFolderGalleryRow(
                            name = entry.name,
                            pageCount = entry.pageCount,
                            onClick = open,
                            cover = cover,
                        )
                    }
                }
                is BrowseEntry.ArchiveGallery -> {
                    val cover = BrowseCover.LocalArchive(entry.path)
                    val open = {
                        scope.launch { OpenFileExternally.openLocal(context, entry.path.toString(), entry.name) }
                        Unit
                    }
                    if (grid) {
                        BrowseArchiveGridItem(name = entry.name, onClick = open, cover = cover, pageCount = entry.pageCount)
                    } else {
                        BrowseArchiveGalleryRow(
                            name = entry.name,
                            onClick = open,
                            cover = cover,
                            fileName = entry.name,
                            sizeBytes = entry.size,
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                }
                is BrowseEntry.VideoFile -> {
                    val open = {
                        scope.launch { OpenFileExternally.openLocal(context, entry.path.toString(), entry.name) }
                        Unit
                    }
                    if (grid) {
                        BrowseVideoGridItem(name = entry.name, onClick = open)
                    } else {
                        BrowseVideoRow(
                            name = entry.name,
                            onClick = open,
                            fileName = entry.name,
                            sizeBytes = entry.size,
                            lastModifiedMs = entry.lastModifiedMs,
                        )
                    }
                }
                is BrowseEntry.RegularFile -> {
                    val open = {
                        scope.launch { OpenFileExternally.openLocal(context, entry.path.toString(), entry.name) }
                        Unit
                    }
                    if (grid) {
                        BrowseFileGridItem(name = entry.name, onClick = open)
                    } else {
                        BrowseFileRow(
                            name = entry.name,
                            onClick = open,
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
            val open = {
                if (path.isNotEmpty()) {
                    if (season) {
                        with(navigator) { openWebDavBrowseDir(target.sourceId, path, fromLibrary = true) }
                    } else {
                        scope.launch { OpenFileExternally.openWebDav(context, target.sourceId, path, info.title.orEmpty()) }
                        Unit
                    }
                }
            }
            val openFolder = {
                if (path.isNotEmpty()) {
                    with(navigator) { openWebDavBrowseDir(target.sourceId, path.substringBeforeLast('/', ""), fromLibrary = true) }
                }
            }
            if (grid) {
                HistoryGridItem(
                    info = info,
                    onClick = open,
                    onCaptionLongClick = openFolder,
                    showPages = showPages,
                    showProgress = showProgress,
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
                    catalog = HistorySection.Plex,
                    catalogIcon = serverSource.sourceIcon(),
                )
            }
        }
        return
    }

    val visible = listing.remoteEntries.filter { entry ->
        !entry.hidden &&
            (showVirtual || !entry.virtual) &&
            (entry !is BrowseEntryRemote.Directory || !entry.unreachable) &&
            (q.isEmpty() || entry.name.contains(q, ignoreCase = true))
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
    items(visible.size, key = { "pin-remote-${target.key}-${visible[it].javaClass.simpleName}-${visible[it].name}-$it" }) { idx ->
        when (val entry = visible[idx]) {
            is BrowseEntryRemote.Directory -> {
                val childRel = joinRel(entryBasePath, entry.relativeName)
                val coverRel = entry.coverFileName?.let { joinRel(childRel, it) }
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, coverRel)
                val open = {
                    with(navigator) {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            openWebDavBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        } else {
                            openSmbBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        }
                    }
                }
                val icon = when {
                    entry.relativeName.startsWith("@playlist-") -> Icons.Default.MusicNote
                    webDavSource?.isCatalog == true -> entry.library.folderIcon()
                    else -> Icons.Default.Folder
                }
                if (grid) {
                    BrowseDirectoryGridItem(
                        name = entry.name,
                        onClick = open,
                        cover = cover,
                        showFolderThumb = showThumbs || webDavSource?.isMediaServer == true,
                        folderIcon = icon,
                        captionBelow = webDavSource?.isMediaServer == true,
                        musicDetails = entry.caption?.details,
                    )
                } else {
                    BrowseDirectoryRow(
                        name = entry.name,
                        onClick = open,
                        cover = cover,
                        showFolderThumb = showThumbs || webDavSource?.isMediaServer == true,
                        folderIcon = icon,
                        lastModifiedMs = entry.lastModifiedMs,
                        sizeBytes = entry.size,
                    )
                }
            }
            is BrowseEntryRemote.FolderGallery -> {
                val childRel = joinRel(target.relativePath, entry.relativeName)
                val coverRel = entry.coverFileName?.let { joinRel(childRel, it) }
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, coverRel)
                val open = {
                    with(navigator) {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            openWebDavBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        } else {
                            openSmbBrowseDir(target.sourceId, childRel, fromLibrary = true)
                        }
                    }
                }
                if (grid) {
                    BrowseFolderGalleryGridItem(
                        name = entry.name,
                        pageCount = entry.pageCount,
                        onClick = open,
                        cover = cover,
                    )
                } else {
                    BrowseFolderGalleryRow(
                        name = entry.name,
                        pageCount = entry.pageCount,
                        onClick = open,
                        cover = cover,
                    )
                }
            }
            is BrowseEntryRemote.ArchiveGallery -> {
                val archiveRel = joinRel(entry.parentRelativeName, entry.fileName)
                val fileRel = joinRel(target.relativePath, archiveRel)
                val cover = remoteCover(target.kind, target.sourceId, webDavSource, fileRel)
                val open = {
                    scope.launch {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            OpenFileExternally.openWebDav(context, target.sourceId, fileRel, entry.name)
                        } else {
                            OpenFileExternally.openSmb(context, target.sourceId, fileRel, entry.name)
                        }
                    }
                    Unit
                }
                if (grid) {
                    BrowseArchiveGridItem(name = entry.name, onClick = open, cover = cover, pageCount = entry.pageCount)
                } else {
                    BrowseArchiveGalleryRow(
                        name = entry.name,
                        onClick = open,
                        cover = cover,
                        fileName = entry.fileName,
                        sizeBytes = entry.size,
                        lastModifiedMs = entry.lastModifiedMs,
                    )
                }
            }
            is BrowseEntryRemote.VideoFile -> {
                val fileRel = joinRel(target.relativePath, entry.fileName)
                val cover = if (webDavSource?.isMediaServer == true && entry.caption?.poster == true) {
                    BrowseCover.WebDav(target.sourceId, HistoryThumbKey.plexPosterPath(fileRel), webDavSource)
                } else {
                    null
                }
                val open = {
                    scope.launch {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            OpenFileExternally.openWebDav(context, target.sourceId, fileRel, entry.name)
                        } else {
                            OpenFileExternally.openSmb(context, target.sourceId, fileRel, entry.name)
                        }
                    }
                    Unit
                }
                if (grid) {
                    BrowseVideoGridItem(
                        name = entry.name,
                        onClick = open,
                        folderCover = cover,
                    )
                } else {
                    BrowseVideoRow(
                        name = entry.name,
                        onClick = open,
                        folderCover = cover,
                        fileName = entry.fileName,
                        sizeBytes = entry.size,
                        lastModifiedMs = entry.lastModifiedMs,
                        plexMetadata = entry.plexMetadata,
                    )
                }
            }
            is BrowseEntryRemote.RegularFile -> {
                val fileRel = joinRel(target.relativePath, entry.fileName)
                val open = {
                    scope.launch {
                        if (target.kind == ExplorerWindows.Kind.WebDav) {
                            OpenFileExternally.openWebDav(context, target.sourceId, fileRel, entry.name)
                        } else {
                            OpenFileExternally.openSmb(context, target.sourceId, fileRel, entry.name)
                        }
                    }
                    Unit
                }
                if (grid) {
                    BrowseFileGridItem(
                        name = entry.name,
                        onClick = open,
                        musicDetails = entry.caption?.details,
                    )
                } else {
                    BrowseFileRow(
                        name = entry.name,
                        onClick = open,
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
