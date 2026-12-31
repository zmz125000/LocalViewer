package com.hippo.ehviewer.ui.screen

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.fork.SwipeToDismissBox
import androidx.compose.material3.fork.rememberSwipeToDismissBoxState
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.icons.EhIcons
import com.ehviewer.core.ui.icons.big.History
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryListingMode
import com.hippo.ehviewer.library.HistoryPage
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.RemovableHistory
import com.hippo.ehviewer.library.historyPages
import com.hippo.ehviewer.library.libraryBrowseRelative
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.ExplorerGestureEnabled
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.TabReselectHandler
import com.hippo.ehviewer.ui.destinations.HistoryScreenDestination
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.HistoryDirectoryGridItem
import com.hippo.ehviewer.ui.main.HistoryGridItem
import com.hippo.ehviewer.ui.main.HistoryListItem
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.navToSmbStreamArchiveReader
import com.hippo.ehviewer.ui.navToWebDavStreamArchiveReader
import com.hippo.ehviewer.ui.openLocalFolderPhotoGrid
import com.hippo.ehviewer.ui.openSmbFolderPhotoGrid
import com.hippo.ehviewer.ui.openWebDavFolderPhotoGrid
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.SERVER_REFRESH_INTERVAL_MS
import com.hippo.ehviewer.webdav.SERVER_REFRESH_WINDOW_MS
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.isOpds
import com.hippo.ehviewer.webdav.isVideoServer
import com.hippo.ehviewer.webdav.mediaSyncEnabled
import com.hippo.ehviewer.webdav.musicSyncEnabled
import com.hippo.ehviewer.webdav.refreshNavidromeHistory
import com.hippo.ehviewer.webdav.refreshServerHistory
import com.hippo.ehviewer.webdav.refreshServerRootFeeds
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.tarsin.snackbar
import moe.tarsin.string

@Composable
internal fun rememberHiddenHistoryIndicators(rows: List<GalleryEntity>): Set<Long> {
    val mode by Settings.hiddenIndicator.collectAsState()
    val historyMode by Settings.hiddenFileHistoryMode.collectAsState()
    if (mode != Settings.HIDDEN_INDICATOR_ALL || historyMode != Settings.HIDDEN_FILE_HISTORY_SHOW || rows.isEmpty()) return emptySet()
    val marks by Settings.browseManualHiddenItems.collectAsState()
    val hidden by androidx.compose.runtime.produceState(emptySet<Long>(), rows, marks) {
        val manual = HistoryHidePersist.rowsHiddenByManualMarks(rows, marks).mapTo(mutableSetOf()) { it.gid }
        EhDB.hiddenHistoryGidsFlow.collect { value = it + manual }
    }
    return hidden
}

internal fun visibleHistoryRows(rows: List<GalleryEntity>) = combine(
    RemovableHistory.connectedRowsFlow(flowOf(rows)),
    Settings.historyHideFolders.valueFlow(),
    Settings.hiddenFileHistoryMode.valueFlow(),
    EhDB.hiddenHistoryGidsFlow,
    Settings.browseManualHiddenItems.valueFlow(),
) { rows, stored, mode, hiddenGids, manualHidden ->
    val filterHidden = mode != Settings.HIDDEN_FILE_HISTORY_SHOW
    val afterHiddenFlag = if (filterHidden && hiddenGids.isNotEmpty()) rows.filterNot { it.gid in hiddenGids } else rows
    HistoryHidePersist.withoutHiddenFolders(afterHiddenFlag, stored, if (filterHidden) manualHidden else emptySet())
}

// Room re-emits pins for changes to either joined table, even when only files changed.
// Restart the offsets on those invalidations so inserts and deletions cannot shift pages.
internal fun <T> historyWindows(
    pins: Flow<List<T>>,
    limits: Flow<Int>,
    load: suspend (limit: Int, offset: Int) -> List<T>,
): Flow<HistoryPage<T>> = pins.flatMapLatest { folders ->
    historyPages(limits, load).map { page -> page.copy(rows = folders + page.rows) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HistoryScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val context = LocalContext.current
    val musicPlayer = com.hippo.ehviewer.ui.music.LocalMusicPlayer.current
    val title = stringResource(id = R.string.history)
    val hint = stringResource(R.string.search_bar_hint, title)
    val animateItems by Settings.animateItems.collectAsState()

    var searchFocused by rememberSaveable { mutableStateOf(false) }
    var folderHeight by remember { mutableIntStateOf(0) }
    // Live filter text from the search field (updates as the user types).
    var keyword by rememberSaveable { mutableStateOf("") }

    ExplorerGestureEnabled(!searchFocused)

    val density = LocalDensity.current
    val historySectionPref by Settings.historySection.collectAsState()
    val historyListingPref by Settings.historyListingMode.collectAsState()
    val listingMode = HistoryListingMode.fromPref(historyListingPref)
    val searching = keyword.isNotBlank()
    val omni = listingMode == HistoryListingMode.Omni
    val listMode by Settings.listMode.collectAsState()
    val header = remember(listMode, listingMode, searching) {
        if (searching) HistoryHeaderPosition() else HistoryListMemory.header(listMode, listingMode)
    }
    var searchBarOffsetY by remember(listMode, listingMode, searching) { mutableIntStateOf(header.searchOffset) }
    var folderOffset by remember(listMode, listingMode, searching) { mutableIntStateOf(header.folderOffset) }
    var directoriesExpanded by remember(listMode, listingMode, searching) { mutableStateOf(header.expanded) }
    val folderState = remember(listMode, listingMode, searching) {
        LazyGridState(header.folderIndex, header.folderScroll)
    }
    val filterScroll = remember(listMode, listingMode, searching) { ScrollState(header.filterScroll) }
    var temporarySection by rememberSaveable(searching, omni) { mutableStateOf(header.section) }
    DisposableEffect(folderState) {
        onDispose {
            if (!searching) {
                HistoryListMemory.saveHeader(
                    listMode,
                    listingMode,
                    HistoryHeaderPosition(
                        searchOffset = searchBarOffsetY,
                        folderOffset = folderOffset,
                        expanded = directoriesExpanded,
                        folderIndex = folderState.firstVisibleItemIndex,
                        folderScroll = folderState.firstVisibleItemScrollOffset,
                        filterScroll = filterScroll.value,
                        section = temporarySection,
                    ),
                )
            }
        }
    }
    val catalogSources by remember {
        com.hippo.ehviewer.webdav.WebDavRepository.sourcesFlow().map { sources ->
            sources.filter { it.isOpds || it.isMediaServer }.associateBy { it.id }
        }
    }.collectAsState(initial = emptyMap())
    val catalogs = remember(catalogSources) {
        catalogSources.mapValues { (_, source) ->
            when {
                source.isOpds -> HistorySection.Opds
                source.isNavidrome -> HistorySection.Music
                else -> HistorySection.Plex
            }
        }
    }
    val requestedSection = if (searching || omni) temporarySection else HistorySection.fromPref(historySectionPref)
    val historySection = if (requestedSection in listOf(HistorySection.Opds, HistorySection.Plex) && requestedSection !in catalogs.values) HistorySection.Media else requestedSection
    val selectSection: (HistorySection) -> Unit = {
        if (searching || omni) temporarySection = it else Settings.historySection.value = it.prefValue
    }
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val filterQuery = keyword.trim()
    val pageSize by Settings.historyPageSize.collectAsState()
    val saved = remember(listMode, historySection, searching) {
        if (searching) null else HistoryListMemory.scroll(listMode, historySection)
    }
    val limits = remember(pageSize) { MutableStateFlow(maxOf(pageSize, saved?.limit ?: 0)) }
    LaunchedEffect(saved) {
        if (saved != null && saved.limit > limits.value) limits.value = saved.limit
    }
    val window by remember(limits) {
        historyWindows(EhDB.historyFolderPins, limits, EhDB::historyFiles)
            .flatMapLatest { page ->
                visibleHistoryRows(page.rows).map { page.copy(rows = it) }
            }
            .flowOn(Dispatchers.Default)
    }.collectAsState(initial = null)
    val historySource = window?.rows ?: HistoryListMemory.source<GalleryEntity>()
    LaunchedEffect(window) {
        window?.let { HistoryListMemory.store(it.rows) }
    }
    val hiddenIndicators = rememberHiddenHistoryIndicators(historySource)
    val defaultMask by Settings.historyDefaultFilter.collectAsState()
    val historyKey = HistoryListKey(
        catalogs = catalogs,
        defaultMask = defaultMask,
        keyword = filterQuery,
        section = historySection,
        listingMode = if (omni) HistoryListingMode.Pdf else listingMode,
    )
    // Wait for the first snapshot so folder pins appear with the filters.
    val sourceReady = window != null || historySource.isNotEmpty()
    var lastSnapshot by remember {
        mutableStateOf(if (sourceReady) HistoryListMemory.display(historySource, historyKey) else null)
    }
    val cached = if (sourceReady) HistoryListMemory.peek(historySource, historyKey) else null
    val snapshot = cached ?: lastSnapshot
    LaunchedEffect(historySource, historyKey, sourceReady) {
        if (!sourceReady) return@LaunchedEffect
        lastSnapshot = cached ?: withContext(Dispatchers.Default) {
            HistoryListMemory.prepare(historySource, historyKey)
        }
    }
    val allDirectoryItems = snapshot?.directories.orEmpty()
    val historyItems = snapshot?.shownFiles.orEmpty()

    val showPages by Settings.showGalleryPages.collectAsState()
    val showProgress by Settings.showReadingProgress.collectAsState()
    val marginH = dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_list_margin_h)
    val marginV = dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_list_margin_v)
    val gridColumnCount = GalleryGridDefaults.columnCount()
    val listColumnCount = GalleryGridDefaults.listColumnCount()
    val directoryCollapsedLimit = remember(listMode, gridColumnCount, listColumnCount) {
        if (listMode == 0) {
            HISTORY_DIRECTORY_LIST_LIMIT * listColumnCount
        } else {
            gridColumnCount * HISTORY_DIRECTORY_GRID_ROWS
        }
    }
    val canExpandDirectories = allDirectoryItems.size > directoryCollapsedLimit
    fun collapseDirectories() {
        if (directoriesExpanded) {
            folderState.requestScrollToItem(0)
            folderOffset = 0
        }
        directoriesExpanded = false
    }
    val folderToggle = Modifier.thenIf(canExpandDirectories) {
        clickable(interactionSource = null, indication = null, role = Role.Button) {
            if (directoriesExpanded) {
                collapseDirectories()
            } else {
                folderOffset = 0
                directoriesExpanded = true
            }
        }
    }
    // Drop expanded state when there is nothing left to expand (filter / fewer pins).
    LaunchedEffect(canExpandDirectories, snapshot != null) {
        if (snapshot != null && !canExpandDirectories) collapseDirectories()
    }
    val directoryItems = remember(allDirectoryItems, directoriesExpanded, directoryCollapsedLimit) {
        if (directoriesExpanded) allDirectoryItems else allDirectoryItems.take(directoryCollapsedLimit)
    }
    BackHandler(enabled = directoriesExpanded, onBack = ::collapseDirectories)
    // Restore before the first measure, including when returning to the tab from RAM.
    val gridState = remember(listMode, historySection, searching) {
        LazyGridState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    var previousSection by remember { mutableStateOf(historySection) }
    val fileAlpha = remember(historySection) {
        Animatable(if (animateItems && previousSection != historySection) 0f else 1f)
    }
    SideEffect { previousSection = historySection }
    val scrollScope = rememberCoroutineScope()
    TabReselectHandler(HistoryScreenDestination) {
        collapseDirectories()
        scrollScope.launch {
            val searchStart = searchBarOffsetY
            val folderStart = folderOffset
            launch {
                animate(1f, 0f) { fraction, _ ->
                    searchBarOffsetY = (searchStart * fraction).roundToInt()
                    folderOffset = (folderStart * fraction).roundToInt()
                }
            }
            gridState.animateScrollToItem(0)
        }
    }

    fun openEntry(info: GalleryEntity) {
        openHistoryRecord(context, info, filterQuery)
    }

    fun deleteEntry(info: GalleryEntity) {
        launch {
            EhDB.deleteHistoryInfo(info)
        }
    }

    fun openPhotoGridFromHistory(info: GalleryEntity) {
        launch {
            when (val target = LocalHistory.parse(info)) {
                is LocalHistoryTarget.LocalFolderGallery -> {
                    val root = withIOContext { LocalLibrary.loadRoot(target.rootId) }
                    val rootPath = root?.let { LocalLibrary.rootPath(it) }
                    if (root == null || rootPath == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    withIOContext { EhDB.putHistoryInfo(info) }
                    openLocalFolderPhotoGrid(
                        rootId = root.id,
                        rootDisplayName = root.displayName,
                        rootPath = rootPath,
                        relativePath = target.relativePath,
                        preferMediaStore = root.prefersMediaStore,
                        title = info.title ?: target.relativePath.substringAfterLast('/'),
                        fromHistory = true,
                    )
                }
                is LocalHistoryTarget.SmbFolderGallery -> {
                    val source = withIOContext { SmbRepository.load(target.sourceId) }
                    if (source == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    openSmbFolderPhotoGrid(
                        sourceId = source.id,
                        remoteDir = target.remoteDir.trim('/'),
                        fromHistory = true,
                    )
                }
                is LocalHistoryTarget.WebDavFolderGallery -> {
                    val source = withIOContext { WebDavRepository.load(target.sourceId) }
                    if (source == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    openWebDavFolderPhotoGrid(
                        sourceId = source.id,
                        remoteDir = target.remoteDir.trim('/'),
                        fromHistory = true,
                    )
                }
                is LocalHistoryTarget.LibraryGallery -> {
                    val local = withIOContext { LocalLibrary.loadGallery(target.galleryId) }
                    if (local == null || local.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                        snackbar(string(R.string.browse_action_not_supported))
                        return@launch
                    }
                    val root = withIOContext { LocalLibrary.loadRoot(local.rootId) }
                    val rootPath = root?.let { LocalLibrary.rootPath(it) }
                    if (root == null || rootPath == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    withIOContext { EhDB.putHistoryInfo(info) }
                    openLocalFolderPhotoGrid(
                        rootId = root.id,
                        rootDisplayName = root.displayName,
                        rootPath = rootPath,
                        relativePath = local.relativePath,
                        preferMediaStore = root.prefersMediaStore,
                        title = local.title,
                        fromHistory = true,
                    )
                }
                else -> snackbar(string(R.string.browse_action_not_supported))
            }
        }
    }

    fun imageReaderFromHistory(info: GalleryEntity) {
        launch {
            when (val target = LocalHistory.parse(info)) {
                is LocalHistoryTarget.LocalArchive -> navToReader(target.path, skipPdfPrimary = true)
                is LocalHistoryTarget.SmbStreamArchive -> {
                    val source = withIOContext { SmbRepository.load(target.sourceId) }
                    if (source == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    navToSmbStreamArchiveReader(
                        source.id,
                        target.remotePath.trim('/'),
                        skipPdfPrimary = true,
                    )
                }
                is LocalHistoryTarget.WebDavStreamArchive -> {
                    val source = withIOContext { WebDavRepository.load(target.sourceId) }
                    if (source == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    navToWebDavStreamArchiveReader(
                        source.id,
                        target.remotePath.trim('/'),
                        skipPdfPrimary = true,
                    )
                }
                is LocalHistoryTarget.LibraryGallery -> {
                    val local = withIOContext { LocalLibrary.loadGallery(target.galleryId) }
                    if (local == null) {
                        snackbar(string(R.string.history_unavailable))
                        return@launch
                    }
                    navToReader(local.contentPath, skipPdfPrimary = true)
                }
                else -> openEntry(info)
            }
        }
    }

    fun overflowFor(info: GalleryEntity) = historyOverflowActions(
        context = context,
        info = info,
        favoriteKeys = favoriteKeys,
        openEntry = { openEntry(info) },
        openPhotoGrid = { openPhotoGridFromHistory(info) },
        openFolder = { openFolderFromHistory(context, info, filterQuery) },
        imageReader = { imageReaderFromHistory(info) },
    ).let { actions ->
        if (info.category != com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC) return@let actions
        actions.copy(
            onPlay = { openEntry(info) },
            onAddAlbum = { openHistoryRecord(context, info, filterQuery, appendMusic = true) },
            onFavorite = { musicPlayer.addFavorite { com.hippo.ehviewer.ui.music.MusicHistory.reopen(info) } },
            playlistSource = com.hippo.ehviewer.ui.music.PlaylistSource { com.hippo.ehviewer.ui.music.MusicHistory.reopen(info) },
        )
    }

    val saveHistory by Settings.saveHistory.collectAsState()
    val saveVideoHistory by Settings.saveVideoHistory.collectAsState()
    val saveFileHistory by Settings.saveFileHistory.collectAsState()
    val syncMusicHistory by Settings.syncPlexMusicHistory.collectAsState()
    val syncVideoHistory by Settings.syncPlexMediaHistory.collectAsState()
    val fetchPlexHistoryRecents by Settings.fetchPlexHistoryRecents.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    val servers = remember(catalogSources, saveVideoHistory, saveFileHistory, syncVideoHistory, syncMusicHistory) {
        catalogSources.values.filter { it.isVideoServer && saveVideoHistory && syncVideoHistory || it.isNavidrome && saveFileHistory && syncMusicHistory }
    }
    val refreshEnabled = saveHistory && servers.isNotEmpty()
    LaunchedEffect(lifecycleOwner, fetchPlexHistoryRecents, saveHistory, servers, historySection) {
        if (!fetchPlexHistoryRecents || !saveHistory || servers.isEmpty()) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!LocalNetworkPermission.isGranted()) return@repeatOnLifecycle
            val windowStart = SystemClock.elapsedRealtime()
            while (isActive && SystemClock.elapsedRealtime() - windowStart < SERVER_REFRESH_WINDOW_MS) {
                val started = SystemClock.elapsedRealtime()
                for (server in servers) {
                    if (!Settings.saveHistory.value) break
                    if (server.isNavidrome && !musicSyncEnabled || server.isVideoServer && !mediaSyncEnabled) continue
                    try {
                        withIOContext {
                            val password = WebDavPasswordStore.get(server.id)
                            if (server.isNavidrome) {
                                refreshNavidromeHistory(server, password)
                            } else {
                                refreshServerRootFeeds(server, password)
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Local history stays visible when a server is unreachable or blocked by implicit HTTP policy.
                    }
                }
                delay((started + SERVER_REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            }
        }
    }
    val pullState = rememberPullToRefreshState()
    var refreshing by remember { mutableStateOf(false) }
    fun refreshHistory() {
        if (!refreshEnabled || refreshing) return
        refreshing = true
        scrollScope.launch {
            try {
                if (!with(context) { ensureLocalNetworkPermission() }) return@launch
                for (server in servers) {
                    if (!Settings.saveHistory.value) break
                    if (server.isNavidrome && !musicSyncEnabled || server.isVideoServer && !mediaSyncEnabled) continue
                    try {
                        withIOContext {
                            val password = WebDavPasswordStore.get(server.id)
                            if (server.isNavidrome) refreshNavidromeHistory(server, password) else refreshServerHistory(server, password)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Continue refreshing the remaining servers.
                    }
                }
            } finally {
                refreshing = false
            }
        }
    }

    SearchBarScreen(
        onFilterChange = { keyword = it },
        onFocusChange = { searchFocused = it },
        title = title,
        searchFieldHint = hint,
        searchBarOffsetY = { searchBarOffsetY },
        leadingIcon = {
            // Simple list ↔ grid toggle (Library has its own sort/view menu).
            IconButton(
                onClick = { Settings.listMode.value = if (listMode == 0) 1 else 0 },
                shapes = IconButtonDefaults.shapes(),
            ) {
                val icon = if (listMode == 0) Icons.AutoMirrored.Default.ViewList else Icons.Default.GridView
                val desc = if (listMode == 0) {
                    stringResource(R.string.settings_eh_list_mode_thumb)
                } else {
                    stringResource(R.string.settings_eh_list_mode_detail)
                }
                Icon(imageVector = icon, contentDescription = desc)
            }
        },
        trailingIcon = {
            Row {
                if (refreshEnabled) {
                    IconButton(onClick = ::refreshHistory, enabled = !refreshing, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.history_server_refresh))
                    }
                }
                IconButton(
                    enabled = !refreshing,
                    onClick = {
                        launch {
                            awaitConfirmationOrCancel(
                                confirmText = R.string.clear_all,
                                text = { Text(text = stringResource(id = R.string.clear_all_history)) },
                            )
                            EhDB.clearHistoryInfo()
                        }
                    },
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(imageVector = Icons.Default.ClearAll, contentDescription = null)
                }
            }
        },
    ) { paddingValues ->
        if (snapshot == null) return@SearchBarScreen
        val statusBar = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
        val topPaddingPx = with(density) { paddingValues.calculateTopPadding().roundToPx() }
        val headerConnection = remember(gridState, folderState, topPaddingPx, statusBar, directoriesExpanded, directoryItems.isEmpty()) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y < 0 && !gridState.canScrollForward && !directoriesExpanded) return Offset.Zero
                    // Scroll through expanded pins before moving their last viewport offscreen.
                    if (available.y < 0 && directoriesExpanded && folderState.canScrollForward && folderOffset == 0) {
                        return scrollHeader(available, 0)
                    }
                    return scrollHeader(available, if (directoryItems.isEmpty()) 0 else folderHeight)
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (!directoriesExpanded || available.y >= 0 || folderState.canScrollForward) return Offset.Zero
                    return scrollHeader(available, folderHeight)
                }

                private fun scrollHeader(available: Offset, folderTravel: Int): Offset {
                    val searchTravel = (topPaddingPx - statusBar).coerceAtLeast(0)
                    val old = searchBarOffsetY + folderOffset
                    val next = (old + available.y).roundToInt().coerceIn(-searchTravel - folderTravel, 0)
                    searchBarOffsetY = next.coerceAtLeast(-searchTravel)
                    folderOffset = next - searchBarOffsetY
                    return Offset(0f, (next - old).toFloat())
                }
            }
        }
        val topInset = with(density) { maxOf(statusBar, topPaddingPx + searchBarOffsetY).toDp() }
        val page = window
        val currentPage = page?.takeIf { snapshot.source == it.rows && snapshot.key == historyKey }
        // Never measure the new grid against the previous filter or a truncated page.
        val waitingForPage = saved != null && saved.index >= historyItems.size &&
            (currentPage == null || (currentPage.hasMore && currentPage.limit < saved.limit))
        val filesReady = snapshot.key.section == historySection && !waitingForPage
        if (currentPage != null && currentPage.hasMore) {
            val expectedCount = historyItems.size
            LaunchedEffect(gridState, currentPage.limit, historyKey, expectedCount) {
                snapshotFlow {
                    val layout = gridState.layoutInfo
                    val last = layout.visibleItemsInfo.maxOfOrNull { it.index } ?: -1
                    layout.totalItemsCount == expectedCount && last >= expectedCount - 24
                }.first { it }
                limits.value = maxOf(limits.value, currentPage.limit + pageSize)
            }
        }
        val list = listMode == 0
        val libraryRecentStrip by Settings.libraryRecentStrip.collectAsState()
        val folderAsStrip = libraryRecentStrip && !directoriesExpanded
        val folderList = list && !folderAsStrip
        val columns = if (list) GalleryGridDefaults.listColumns() else GalleryGridDefaults.columns()
        val spacing = if (list) Arrangement.spacedBy(0.dp) else GalleryGridDefaults.spacedBy()
        val horizontal = if (list) 0.dp else GalleryGridDefaults.margin()
        val vertical = if (list) marginV else horizontal
        val folderColumns = if (folderList) GalleryGridDefaults.listColumns() else GalleryGridDefaults.columns()
        val folderSpacing = if (folderList) Arrangement.spacedBy(0.dp) else GalleryGridDefaults.spacedBy()
        val folderHorizontal = if (folderList) 0.dp else GalleryGridDefaults.margin()
        val folderTop = if (folderList) marginV else GalleryGridDefaults.margin()
        val headerDrag = rememberScrollableState { delta ->
            // Let the header consume any upward drag left over at the final folder row.
            if (directoriesExpanded && delta < 0 && folderOffset > -folderHeight) 0f else -gridState.dispatchRawDelta(-delta)
        }
        LaunchedEffect(directoryItems.isEmpty()) {
            if (directoryItems.isEmpty()) folderOffset = 0
        }
        Column(
            Modifier.fillMaxSize().padding(top = topInset)
                .pullToRefresh(isRefreshing = refreshing, state = pullState, enabled = refreshEnabled, onRefresh = ::refreshHistory)
                .nestedScroll(headerConnection),
        ) {
            Column(Modifier.scrollable(headerDrag, Orientation.Vertical)) {
                if (directoryItems.isNotEmpty()) {
                    // Measure at most one viewport while keeping filters below the last folder.
                    LazyVerticalGrid(
                        columns = folderColumns,
                        state = folderState,
                        modifier = Modifier.fillMaxWidth().clipToBounds().layout { measurable, constraints ->
                            val child = measurable.measure(constraints.copy(minHeight = 0))
                            val y = folderOffset.coerceIn(-child.height, 0)
                            layout(child.width, child.height + y) { child.place(0, y) }
                        }.onSizeChanged { folderHeight = it.height }.thenIf(animateItems) { animateContentSize(tween(180)) },
                        userScrollEnabled = directoriesExpanded,
                        contentPadding = PaddingValues(start = folderHorizontal, end = folderHorizontal, top = folderTop),
                        verticalArrangement = folderSpacing,
                        horizontalArrangement = folderSpacing,
                    ) {
                        val folderSwipeExpand = Modifier.recentSwipeDownToExpand(canExpandDirectories && !directoriesExpanded) {
                            folderOffset = 0
                            directoriesExpanded = true
                        }
                        if (folderAsStrip) {
                            browseHorizontalStrip(
                                items = allDirectoryItems,
                                key = { "dir-${it.gid}" },
                                grid = true,
                                animateItems = animateItems,
                                stripKey = "dir-strip",
                                modifier = folderSwipeExpand,
                            ) { info, mod ->
                                HistoryDirectoryGridItem(
                                    info = info,
                                    onClick = { openEntry(info) },
                                    onLongClick = { deleteEntry(info) },
                                    onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                                    modifier = mod.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                                    catalog = catalogs[info.historyWebDavSourceId()],
                                    catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                                    overflow = overflowFor(info),
                                )
                            }
                        } else if (list) {
                            items(directoryItems, key = { "dir-${it.gid}" }) { info ->
                                val dismissState = rememberSwipeToDismissBoxState()
                                SwipeToDismissBox(
                                    state = dismissState,
                                    backgroundContent = {},
                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.then(folderSwipeExpand),
                                    enableDismissFromStartToEnd = false,
                                    onDismiss = { deleteEntry(info) },
                                ) {
                                    HistoryListItem(
                                        onClick = { openEntry(info) },
                                        onLongClick = { deleteEntry(info) },
                                        onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                                        info = info,
                                        showPages = showPages,
                                        showProgress = showProgress,
                                        modifier = Modifier.fillMaxWidth().hiddenBadge(info.gid in hiddenIndicators, grid = false),
                                        catalog = catalogs[info.historyWebDavSourceId()],
                                        catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                                        overflow = overflowFor(info),
                                    )
                                }
                            }
                        } else {
                            items(directoryItems, key = { "dir-${it.gid}" }) { info ->
                                HistoryDirectoryGridItem(
                                    info = info,
                                    onClick = { openEntry(info) },
                                    onLongClick = { deleteEntry(info) },
                                    onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.then(folderSwipeExpand).hiddenBadge(info.gid in hiddenIndicators, grid = true),
                                    catalog = catalogs[info.historyWebDavSourceId()],
                                    catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                                    overflow = overflowFor(info),
                                )
                            }
                        }
                        item(key = "dir-gap", span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                Modifier.thenIf(animateItems) { animateItem() }
                                    .fillMaxWidth()
                                    .height(HISTORY_DIRECTORY_SECTION_GAP)
                                    .then(folderToggle),
                            )
                        }
                    }
                }
                HistoryFilters(historySection, catalogs.values, selectSection, filterScroll, folderToggle.padding(horizontal = GalleryGridDefaults.margin()))
            }
            if (filesReady) {
                // Dispose outgoing item animations even when the new filter is empty.
                key(gridState) {
                    LaunchedEffect(fileAlpha) {
                        if (fileAlpha.value < 1f) fileAlpha.animateTo(1f, tween(180))
                    }
                    DisposableEffect(gridState) {
                        onDispose {
                            if (!searching && gridState.layoutInfo.totalItemsCount > 0) {
                                val index = gridState.firstVisibleItemIndex
                                val offset = gridState.firstVisibleItemScrollOffset
                                // Sparse filters can need several pages even at the first visible row.
                                val position = if (index == 0 && offset == 0 && limits.value == pageSize) {
                                    null
                                } else {
                                    HistoryScrollPosition(index, offset, limits.value)
                                }
                                HistoryListMemory.saveScroll(listMode, historySection, position)
                            }
                        }
                    }
                    FastScrollLazyVerticalGrid(
                        columns = columns,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fileAlpha.value },
                        state = gridState,
                        contentPadding = PaddingValues(start = horizontal, end = horizontal, top = vertical, bottom = paddingValues.calculateBottomPadding() + vertical),
                        verticalArrangement = spacing,
                        horizontalArrangement = spacing,
                    ) {
                        if (list) {
                            items(historyItems, key = { it.gid }) { info ->
                                val dismissState = rememberSwipeToDismissBoxState()
                                SwipeToDismissBox(
                                    state = dismissState,
                                    backgroundContent = {},
                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                    enableDismissFromStartToEnd = false,
                                    onDismiss = { deleteEntry(info) },
                                ) {
                                    HistoryListItem(
                                        onClick = { openEntry(info) },
                                        onLongClick = { deleteEntry(info) },
                                        onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                                        info = info,
                                        showPages = showPages,
                                        showProgress = showProgress,
                                        modifier = Modifier.fillMaxWidth().hiddenBadge(info.gid in hiddenIndicators, grid = false),
                                        catalog = catalogs[info.historyWebDavSourceId()],
                                        catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                                        overflow = overflowFor(info),
                                    )
                                }
                            }
                        } else {
                            items(historyItems, key = { it.gid }) { info ->
                                HistoryGridItem(
                                    info = info,
                                    onClick = { openEntry(info) },
                                    onLongClick = { deleteEntry(info) },
                                    onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                                    showPages = showPages,
                                    showProgress = showProgress,
                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                                    catalog = catalogs[info.historyWebDavSourceId()],
                                    catalogIcon = catalogSources[info.historyWebDavSourceId()]?.sourceIcon(),
                                    overflow = overflowFor(info),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (refreshEnabled || refreshing) {
            Box(Modifier.fillMaxSize().padding(top = topInset), contentAlignment = Alignment.TopCenter) {
                PullToRefreshDefaults.Indicator(state = pullState, isRefreshing = refreshing)
            }
        }
        if (directoryItems.isEmpty() && historyItems.isEmpty() && currentPage?.hasMore == false) {
            Column(
                modifier = Modifier.padding(paddingValues).padding(horizontal = marginH).fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = EhIcons.Big.Default.History,
                    contentDescription = null,
                    modifier = Modifier.padding(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** Max browse-dir pins shown per column in History list mode (collapsed). */
private const val HISTORY_DIRECTORY_LIST_LIMIT = 2

/** Max rows of browse-dir pins shown in History grid mode (collapsed). */
private const val HISTORY_DIRECTORY_GRID_ROWS = 1

/** Extra space under the dir pin strip before main history items (also expand hit target). */
private val HISTORY_DIRECTORY_SECTION_GAP = 6.dp

@Composable
private fun HistoryFilters(selected: HistorySection, catalogs: Collection<HistorySection>, select: (HistorySection) -> Unit, scroll: ScrollState, modifier: Modifier = Modifier) {
    val sections = HistorySection.entries.filter { section ->
        (section != HistorySection.Opds && section != HistorySection.Plex) || section in catalogs
    }
    BrowseFilterButtons(sections, selected, HistorySection::label, select, modifier, scroll)
}
