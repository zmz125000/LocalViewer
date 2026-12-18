package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.fork.SwipeToDismissBox
import androidx.compose.material3.fork.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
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
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.RemovableHistory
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
import com.hippo.ehviewer.webdav.WebDavRepository
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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

private fun visibleHistoryRows(rows: List<GalleryEntity>) = combine(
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

internal data class HistoryWindow<T>(val rows: List<T>, val limit: Int, val hasMore: Boolean)

// Room re-emits pins for changes to either joined table, even when only files changed.
// Restart the offsets on those invalidations so inserts and deletions cannot shift pages.
internal fun <T> historyWindows(
    pins: Flow<List<T>>,
    limits: Flow<Int>,
    load: suspend (limit: Int, offset: Int) -> List<T>,
): Flow<HistoryWindow<T>> = pins.flatMapLatest { folders ->
    flow {
        val files = ArrayList<T>()
        limits.collect { limit ->
            if (limit <= files.size) return@collect
            val count = limit - files.size
            val page = load(count + 1, files.size)
            files.addAll(page.take(count))
            emit(HistoryWindow(folders + files, limit, page.size > count))
        }
    }
}

@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.HistoryScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val context = LocalContext.current
    val musicPlayer = com.hippo.ehviewer.ui.music.LocalMusicPlayer.current
    val title = stringResource(id = R.string.history)
    val hint = stringResource(R.string.search_bar_hint, title)
    val animateItems by Settings.animateItems.collectAsState()

    var searchFocused by rememberSaveable { mutableStateOf(false) }
    var searchBarOffsetY by remember { mutableIntStateOf(0) }
    // Live filter text from the search field (updates as the user types).
    var keyword by rememberSaveable { mutableStateOf("") }

    ExplorerGestureEnabled(!searchFocused)

    val density = LocalDensity.current
    val historySectionPref by Settings.historySection.collectAsState()
    val historyListingPref by Settings.historyListingMode.collectAsState()
    val listingMode = HistoryListingMode.fromPref(historyListingPref)
    val searching = keyword.isNotBlank()
    val omni = listingMode == HistoryListingMode.Omni
    var temporarySection by rememberSaveable(searching, omni) { mutableStateOf(HistorySection.All) }
    val historySection = if (searching || omni) temporarySection else HistorySection.fromPref(historySectionPref)
    val selectSection: (HistorySection) -> Unit = {
        if (searching || omni) temporarySection = it else Settings.historySection.value = it.prefValue
    }
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val filterQuery = keyword.trim()
    val pageSize by Settings.historyPageSize.collectAsState()
    val listMode by Settings.listMode.collectAsState()
    val limits = remember(pageSize) {
        val index = HistoryListMemory.scroll(listMode, historySection)?.index ?: 0
        MutableStateFlow((index / pageSize + 1) * pageSize)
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
        defaultMask = defaultMask,
        keyword = filterQuery,
        section = historySection,
        listingMode = if (omni) HistoryListingMode.Pdf else listingMode,
    )
    // A filter-only first layout would animate the folder pins in and clamp the saved scroll.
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

    LaunchedEffect(historySection, listingMode, listMode) { searchBarOffsetY = 0 }
    val showPages by Settings.showGalleryPages.collectAsState()
    val showProgress by Settings.showReadingProgress.collectAsState()
    val marginH = dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_list_margin_h)
    val marginV = dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_list_margin_v)
    val gridColumnCount = GalleryGridDefaults.columnCount()
    var directoriesExpanded by rememberSaveable { mutableStateOf(false) }
    val listColumnCount = GalleryGridDefaults.listColumnCount()
    val directoryCollapsedLimit = remember(listMode, gridColumnCount, listColumnCount) {
        if (listMode == 0) {
            HISTORY_DIRECTORY_LIST_LIMIT * listColumnCount
        } else {
            gridColumnCount * HISTORY_DIRECTORY_GRID_ROWS
        }
    }
    val canExpandDirectories = allDirectoryItems.size > directoryCollapsedLimit
    // Drop expanded state when there is nothing left to expand (filter / fewer pins).
    LaunchedEffect(canExpandDirectories, snapshot != null) {
        if (snapshot != null && !canExpandDirectories) directoriesExpanded = false
    }
    val directoryItems = remember(allDirectoryItems, directoriesExpanded, directoryCollapsedLimit) {
        if (directoriesExpanded) allDirectoryItems else allDirectoryItems.take(directoryCollapsedLimit)
    }
    fun collapseDirectories() {
        directoriesExpanded = false
    }
    BackHandler(enabled = directoriesExpanded, onBack = ::collapseDirectories)
    TabReselectHandler(HistoryScreenDestination, ::collapseDirectories)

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
            IconButton(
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
        },
    ) { paddingValues ->
        if (snapshot == null) return@SearchBarScreen
        val searchBarConnection = remember {
            val topPaddingPx = with(density) { paddingValues.calculateTopPadding().roundToPx() }
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    val dy = -consumed.y
                    searchBarOffsetY = (searchBarOffsetY - dy).roundToInt().coerceIn(-topPaddingPx, 0)
                    return Offset.Zero
                }
            }
        }

        val historyModifier = Modifier.fillMaxSize()
            .nestedScroll(searchBarConnection)

        val gridState = rememberHistoryGridState(listMode, historySection)
        val page = window
        if (page != null && page.hasMore && snapshot.source == page.rows && snapshot.key == historyKey) {
            // One filter row and, when present, one gap below the folder pins.
            val expectedCount = historyItems.size + 1 + if (directoryItems.isEmpty()) 0 else directoryItems.size + 1
            LaunchedEffect(gridState, page.limit, historyKey, expectedCount) {
                snapshotFlow {
                    val layout = gridState.layoutInfo
                    val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                    layout.totalItemsCount == expectedCount && last >= expectedCount - 24
                }.first { it }
                limits.value = page.limit + pageSize
            }
        }
        if (listMode == 0) {
            // Match browse folder list: no extra horizontal marginH (ListItem inset only).
            val listPadding = PaddingValues(
                top = paddingValues.calculateTopPadding() + marginV,
                bottom = paddingValues.calculateBottomPadding() + marginV,
            )
            FastScrollLazyVerticalGrid(
                columns = GalleryGridDefaults.listColumns(),
                modifier = historyModifier,
                state = gridState,
                contentPadding = listPadding,
            ) {
                if (directoryItems.isNotEmpty()) {
                    items(directoryItems, key = { "dir-${it.gid}" }) { info ->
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
                                overflow = overflowFor(info),
                            )
                        }
                    }
                    // Gap under dirs: tap toggles expand/collapse when there is overflow.
                    item(key = "dir-gap", span = { GridItemSpan(maxLineSpan) }) {
                        HistoryDirectorySectionGap(
                            modifier = Modifier.thenIf(animateItems) { animateItem() },
                            tappable = canExpandDirectories,
                            onToggle = { directoriesExpanded = !directoriesExpanded },
                        )
                    }
                }
                item(key = "history-filters", span = { GridItemSpan(maxLineSpan) }) {
                    HistoryFilters(
                        historySection,
                        selectSection,
                        Modifier.thenIf(animateItems) { animateItem() }.padding(horizontal = GalleryGridDefaults.margin()),
                    )
                }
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
                            overflow = overflowFor(info),
                        )
                    }
                }
            }
        } else {
            val gridSpacing = GalleryGridDefaults.spacedBy()
            FastScrollLazyVerticalGrid(
                columns = GalleryGridDefaults.columns(),
                modifier = historyModifier,
                state = gridState,
                contentPadding = GalleryGridDefaults.contentPadding(paddingValues),
                verticalArrangement = gridSpacing,
                horizontalArrangement = gridSpacing,
            ) {
                if (directoryItems.isNotEmpty()) {
                    items(directoryItems, key = { "dir-${it.gid}" }) { info ->
                        HistoryDirectoryGridItem(
                            info = info,
                            onClick = { openEntry(info) },
                            onLongClick = { deleteEntry(info) },
                            onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                            modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                            overflow = overflowFor(info),
                        )
                    }
                    // Gap under dirs: tap toggles expand/collapse when there is overflow.
                    item(key = "dir-gap", span = { GridItemSpan(maxLineSpan) }) {
                        HistoryDirectorySectionGap(
                            modifier = Modifier.thenIf(animateItems) { animateItem() },
                            tappable = canExpandDirectories,
                            onToggle = { directoriesExpanded = !directoriesExpanded },
                        )
                    }
                }
                item(key = "history-filters", span = { GridItemSpan(maxLineSpan) }) {
                    HistoryFilters(historySection, selectSection, Modifier.thenIf(animateItems) { animateItem() })
                }
                items(historyItems, key = { it.gid }) { info ->
                    HistoryGridItem(
                        info = info,
                        onClick = { openEntry(info) },
                        onLongClick = { deleteEntry(info) },
                        onCaptionLongClick = { openFolderFromHistory(context, info, filterQuery) },
                        showPages = showPages,
                        showProgress = showProgress,
                        modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(info.gid in hiddenIndicators, grid = true),
                        overflow = overflowFor(info),
                    )
                }
            }
        }

        if (directoryItems.isEmpty() && historyItems.isEmpty() && page?.hasMore == false) {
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

/**
 * History tab scroll across nav-tab switches. The History destination is popped
 * (not saveState'd), so [LazyGridState] cannot live on the NavBackStackEntry —
 * persist index/offset in [HistoryListMemory] like folder browse does.
 */
@Composable
private fun rememberHistoryGridState(listMode: Int, section: HistorySection): LazyGridState {
    // Keep the placement animator alive across section changes.
    val state = remember(listMode) {
        val saved = HistoryListMemory.scroll(listMode, section)
        LazyGridState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    DisposableEffect(listMode, section, state) {
        val target = HistoryListMemory.scroll(listMode, section) ?: HistoryScrollPosition(0)
        if (state.firstVisibleItemIndex != target.index || state.firstVisibleItemScrollOffset != target.offset) {
            state.requestScrollToItem(target.index, target.offset)
        }
        onDispose {
            HistoryListMemory.saveScroll(
                listMode,
                section,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
            )
        }
    }
    return state
}

/** Max browse-dir pins shown per column in History list mode (collapsed). */
private const val HISTORY_DIRECTORY_LIST_LIMIT = 3

/** Max rows of browse-dir pins shown in History grid mode (collapsed). */
private const val HISTORY_DIRECTORY_GRID_ROWS = 1

/** Extra space under the dir pin strip before main history items (also expand hit target). */
private val HISTORY_DIRECTORY_SECTION_GAP = 6.dp

/**
 * Spacer between directory pins and main history.
 * When [tappable], tap toggles expand/collapse of the dir section (**no ripple**).
 */
@Composable
private fun HistoryDirectorySectionGap(
    modifier: Modifier,
    tappable: Boolean,
    onToggle: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(HISTORY_DIRECTORY_SECTION_GAP)
            .then(
                if (tappable) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = onToggle,
                    )
                } else {
                    Modifier
                },
            ),
    )
}

@Composable
private fun HistoryFilters(selected: HistorySection, select: (HistorySection) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (section in HistorySection.entries) {
            val active = section == selected
            val colors = MaterialTheme.colorScheme
            TextButton(
                onClick = { select(section) },
                shape = ShapeDefaults.Medium,
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (active) colors.secondaryContainer else colors.surfaceContainer,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                Text(stringResource(section.label), color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}
