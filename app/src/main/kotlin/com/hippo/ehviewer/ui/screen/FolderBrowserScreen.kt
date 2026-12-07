package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.util.LocalSnackBarFabPadding
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.image.hdr.isStillExportFileName
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.BrowseFilteredEntries
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.BrowseVirtualKind
import com.hippo.ehviewer.library.DirPresence
import com.hippo.ehviewer.library.EmptyArchiveRegistry
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FolderBackHistory
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LOCAL_FOLDER_TOKEN
import com.hippo.ehviewer.library.LOCAL_GALLERY_TOKEN
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.LocalListingJobs
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.browseScrollLayoutKey
import com.hippo.ehviewer.library.browseUseGrid
import com.hippo.ehviewer.library.displayRelative
import com.hippo.ehviewer.library.filterByContentMode
import com.hippo.ehviewer.library.filterByContentModeWithFolderFallback
import com.hippo.ehviewer.library.filterSmallGalleries
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isHtmlFileName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.isPdfOrEbookFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.isZipPlainFolderListingLocal
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.localBrowseVirtual
import com.hippo.ehviewer.library.materializeLocalEntries
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.resolveBrowsePath
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.library.toBrowseSections
import com.hippo.ehviewer.library.withLocalZipCentralDirectory
import com.hippo.ehviewer.library.withManualHidden
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.shortcuts.FolderShortcutTarget
import com.hippo.ehviewer.ui.ExplorerGestureEnabled
import com.hippo.ehviewer.ui.LocalShowNavShortcutFab
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.OpenPdfBySettings
import com.hippo.ehviewer.ui.OpenPdfExternally
import com.hippo.ehviewer.ui.PdfReaderMode
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.destinations.BrowseScreenDestination
import com.hippo.ehviewer.ui.destinations.HistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.LibraryScreenDestination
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
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseListLine
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.main.BrowseOverflowKind
import com.hippo.ehviewer.ui.main.BrowsePhotoGridImageItem
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.ui.main.BrowseSearchSectionHeader
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.BrowseVideoGridItem
import com.hippo.ehviewer.ui.main.BrowseVideoRow
import com.hippo.ehviewer.ui.main.FolderPick
import com.hippo.ehviewer.ui.main.FolderPlace
import com.hippo.ehviewer.ui.main.FolderSelectHost
import com.hippo.ehviewer.ui.main.FolderSelectState
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.HttpSelectionListing
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.ui.main.HttpShareItem
import com.hippo.ehviewer.ui.main.LocalBrowseListHeaderInset
import com.hippo.ehviewer.ui.main.LocalSquareGridModeOverride
import com.hippo.ehviewer.ui.main.awaitHttpShareQr
import com.hippo.ehviewer.ui.main.browseFileExtensionLabel
import com.hippo.ehviewer.ui.main.browseRecentPreviewLimit
import com.hippo.ehviewer.ui.main.browseZipAsDirTypeLabel
import com.hippo.ehviewer.ui.main.directoryBrowseCover
import com.hippo.ehviewer.ui.main.manualHideable
import com.hippo.ehviewer.ui.main.onRecentHeaderGesture
import com.hippo.ehviewer.ui.main.rememberBrowseSectionCollapse
import com.hippo.ehviewer.ui.main.rememberPhotoGridProgressIndex
import com.hippo.ehviewer.ui.main.rememberRecentStripExpanded
import com.hippo.ehviewer.ui.main.selectable
import com.hippo.ehviewer.ui.main.toPick
import com.hippo.ehviewer.ui.navToLocalFolderReader
import com.hippo.ehviewer.ui.navToLocalZipFolderReader
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.reader.convertLocalStill
import com.hippo.ehviewer.ui.reader.exportStillToDirectory
import com.hippo.ehviewer.util.addTextToClipboard
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import moe.tarsin.snackbar
import okio.Path
import okio.Path.Companion.toPath

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.FolderBrowserScreen(
    navigator: DestinationsNavigator,
    /** When opened from History, show a FAB to jump straight back (skip path climb). */
    fromHistory: Boolean = false,
    /** When opened from Library favourites, show a FAB to jump back to Library. */
    fromLibrary: Boolean = false,
    /** Non-zero when opened from a home-screen shortcut; resets the path stack. */
    shortcutEpoch: Long = 0L,
) = Screen(navigator) {
    val context = LocalContext.current
    val folderExitHistory = LocalFolderExitHistory.current
    val roots by LocalLibrary.rootsFlow().collectAsState(initial = emptyList())
    // Session-scoped stack survives reader navigation (unlike remember {}).
    // When opened from Browse with a pre-set stack, start inside that root (no root picker).
    val explorerWindowId = ExplorerWindows.activeId
    val fromHistory = ExplorerWindows.active()?.fromHistory ?: fromHistory
    val fromLibrary = ExplorerWindows.active()?.fromLibrary ?: fromLibrary
    val fromSidePanel = ExplorerWindows.active()?.fromSidePanel == true
    var stack by remember(shortcutEpoch, explorerWindowId) {
        mutableStateOf(BrowseSession.localStack)
    }
    // Deepest folder of the current descent. Each enter, including a sibling, replaces it.
    var deepestDepth by remember(shortcutEpoch, explorerWindowId) {
        mutableIntStateOf(stack.size)
    }
    val folderSelect = remember { FolderSelectState() }
    DisposableEffect(folderSelect) {
        FolderSelectHost.attach(folderSelect)
        onDispose { FolderSelectHost.detach(folderSelect) }
    }
    val selectFolderKey = stack.lastOrNull()?.let {
        "${it.rootId}|${it.path}|${it.relativePath}|${it.zipInnerRel}"
    }.orEmpty()
    // Path checks alone cannot distinguish an old refresh after leave -> return.
    var activeListingRequest by remember { mutableStateOf<Any?>(null) }

    fun updateStack(newStack: List<BrowseSession.LocalFrame>) {
        if (newStack != stack) activeListingRequest = null
        deepestDepth = FolderBackHistory.afterNavigate(stack.size, newStack.size, deepestDepth)
        stack = newStack
        BrowseSession.localStack = newStack
    }
    LaunchedEffect(explorerWindowId, stack) {
        val id = explorerWindowId ?: return@LaunchedEffect
        ExplorerWindows.syncLocal(id, stack)
    }

    /**
     * Stack size of the listing that owned the Search section when a dir was opened
     * from that section. Next goUp jumps there. Overflow Open folder leaves this -1.
     */
    var searchReturnStackSize by remember(explorerWindowId) { mutableIntStateOf(-1) }

    var entries by remember(explorerWindowId) { mutableStateOf<List<BrowseEntry>>(emptyList()) }
    // Lazy-drop non-image archives when cover open reports 0 pages (EmptyArchiveRegistry).
    val emptyArchiveRev by EmptyArchiveRegistry.revision.collectAsState()
    val displayEntries = remember(entries, emptyArchiveRev) {
        EmptyArchiveRegistry.filterLocalEntries(entries)
    }
    val search = rememberBrowseFolderSearchState()
    ExplorerGestureEnabled(true)
    val searchFolderKey = stack.lastOrNull()?.path?.let { BrowseSession.localFolderSearchKey(it) }.orEmpty()
    var searchHits by remember(searchFolderKey) {
        mutableStateOf(BrowseSession.peekFolderSearchHits<BrowseEntry>(searchFolderKey))
    }
    var searching by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // Scroll down hides the top bar; scroll up brings it back (enterAlways).
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val scrollToTop = remember(scrollBehavior.state) { BrowseScrollToTop(scrollBehavior.state) }
    // FAB tracks the same enterAlways state (hide when bar collapses, show when it reappears).
    val showScrollFab by remember {
        derivedStateOf { scrollBehavior.state.collapsedFraction < 0.5f }
    }
    // Restore before filteredEntries / list so Search-section items exist when scroll applies.
    BindBrowseFolderSearch(
        folderKey = searchFolderKey.ifEmpty { null },
        search = search,
        onPathChange = { scrollBehavior.state.heightOffset = 0f },
    )
    val folderId = stack.lastOrNull()?.let { BrowseFolderId.local(it.rootId, it.relativePath) }
    val contentMode = rememberEffectiveBrowseContentMode(folderId)
    val showSmallGalleries by Settings.browseShowSmallGalleries.collectAsState()
    val smallGalleryMinPages by Settings.browseSmallGalleryMinPages.collectAsState()
    val showHiddenFiles by Settings.browseShowHiddenFiles.collectAsState()
    val manualHiddenKeys by Settings.browseManualHiddenItems.collectAsState()
    val showVirtualGalleries = rememberEffectiveVirtualGalleries(folderId)
    val effectiveSquareGridMode = rememberEffectiveSquareGridMode(folderId)
    val squareGridLockedOff = rememberSquareGridLockedOff(folderId)
    val maxVirtualGallerySubfolders by Settings.browseVirtualGalleryMaxSubfolders.collectAsState()
    // Same virtual-layer rules as SMB RPC root / photo grid (not regular folder-view mode).
    val relativeDirForMode = stack.lastOrNull()?.relativePath.orEmpty()
    val virtual = localBrowseVirtual(
        photoGrid = stack.lastOrNull()?.photoGrid == true,
        videoFolder = stack.lastOrNull()?.videoFolder == true,
        zipPlainFolder = isZipPlainFolderListingLocal(relativeDirForMode, displayEntries),
    )
    val photoGrid = virtual == BrowseVirtualKind.PhotoGrid
    val videoFolder = virtual == BrowseVirtualKind.VideoFolder
    val photoGridMode by Settings.photoGridMode.collectAsState()
    val browseZipAsDir by Settings.browseZipAsDir.collectAsState()
    val filteredResult = remember(
        displayEntries,
        search.keyword,
        contentMode,
        showSmallGalleries,
        smallGalleryMinPages,
        showHiddenFiles,
        manualHiddenKeys,
        folderId,
        showVirtualGalleries,
        maxVirtualGallerySubfolders,
        virtual,
    ) {
        val liveSearch = search.keyword.trim().isNotEmpty()
        val taggedEntries = displayEntries.withManualHidden(folderId, manualHiddenKeys)
        val result = when (virtual) {
            BrowseVirtualKind.PhotoGrid ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterIsInstance<BrowseEntry.RegularFile>()
                        .filter { (showHiddenFiles || !it.isHidden) && isImageFileName(it.name) }
                        .sortedWith { a, b -> naturalCompare(a.name, b.name) },
                    contentMode,
                )
            BrowseVirtualKind.VideoFolder ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterByContentMode(
                            BrowseContentMode.Video,
                            showHiddenFiles,
                            showVirtualGalleries,
                            maxVirtualGallerySubfolders,
                            allTypes = liveSearch,
                        )
                        .filterSmallGalleries(showSmallGalleries, smallGalleryMinPages),
                    BrowseContentMode.Video,
                )
            BrowseVirtualKind.ZipPlainFolder ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterByContentMode(
                            BrowseContentMode.Folder,
                            showHiddenFiles,
                            showVirtualGalleries,
                            maxVirtualGallerySubfolders,
                            allTypes = liveSearch,
                        )
                        .filterSmallGalleries(showSmallGalleries, smallGalleryMinPages),
                    BrowseContentMode.Folder,
                )
            BrowseVirtualKind.RpcShareRoot,
            BrowseVirtualKind.None,
            ->
                taggedEntries.filterByContentModeWithFolderFallback(
                    mode = contentMode,
                    showHidden = showHiddenFiles,
                    showVirtualGalleries = showVirtualGalleries,
                    maxVirtualGallerySubfolders = maxVirtualGallerySubfolders,
                    allTypes = liveSearch,
                    showSmallGalleries = showSmallGalleries,
                    smallGalleryMinPages = smallGalleryMinPages,
                )
        }
        BrowseFilteredEntries(
            result.entries.filterByBrowseSearch(search.keyword) { it.name },
            result.effectiveMode,
        )
    }
    val filteredEntries = filteredResult.entries
    val effectiveContentMode = filteredResult.effectiveMode

    /**
     * Image RegularFiles in name order. Folder Name/Date does not change this.
     * The photo grid applies its own visit-only Date override on top.
     */
    val folderImages = remember(filteredEntries) {
        filteredEntries
            .filterIsInstance<BrowseEntry.RegularFile>()
            .filter { isImageFileName(it.name) }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
    }
    val photoGridKey = if (photoGrid) {
        stack.lastOrNull()?.let { "${it.rootId}|${it.path}|${it.relativePath}|${it.zipInnerRel}" }
    } else {
        null
    }
    val gridSort = rememberPhotoGridSort(
        photoGridKey,
        startWithDateSort = photoGrid && stack.lastOrNull()?.photoGridStartsWithDateSort == true,
    )
    val photoGridImages = remember(folderImages, photoGrid, gridSort.mode, gridSort.ascending) {
        if (!photoGrid) {
            folderImages
        } else {
            folderImages.sortedPhotoGridPages(
                gridSort.mode,
                gridSort.ascending,
                nameOf = { it.name },
                dateOf = { it.lastModifiedMs },
                sizeOf = { it.size },
            )
        }
    }

    /** Path the current [entries] belong to — avoids showing the wrong dir during reload. */
    var listedPath by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val listMode by Settings.listMode.collectAsState()
    val useGrid = browseUseGrid(listMode, effectiveContentMode, virtual, squareGridLockedOff)
    val showGalleryPages by Settings.showGalleryPages.collectAsState()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()

    val scrollLayoutKey = browseScrollLayoutKey(listMode, effectiveContentMode, virtual, squareGridLockedOff)
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val addedToFavourites = stringResource(id = R.string.add_to_favourites)
    val removedFromFavourites = stringResource(id = R.string.remove_from_favourites)

    val current = stack.lastOrNull()
    val currentPath = current?.path
    val title = current?.title?.safFolderLabel() ?: stringResource(R.string.folder)
    val selectPlace = current?.let { frame ->
        val rootEntity = roots.find { it.id == frame.rootId }
        FolderPlace(
            kind = ExplorerWindows.Kind.Local,
            sourceId = frame.rootId,
            relativePath = displayRelative(frame),
            rootPath = rootEntity?.let { LocalLibrary.rootPath(it) }?.toString(),
            rootDisplayName = rootEntity?.displayName?.safFolderLabel().orEmpty(),
            preferMediaStore = frame.preferMediaStore,
        )
    }
    folderSelect.bindFolder(selectFolderKey, title, selectPlace)
    val searchHint = stringResource(R.string.search_bar_hint, title)

    fun toggleDirFavorite(dir: BrowseEntry.Directory) {
        val frame = stack.lastOrNull() ?: return
        val rel = if (frame.relativePath.isEmpty()) dir.name else "${frame.relativePath}/${dir.name}"
        // Same cache-key idea as History: absolute cover path for Library fav cell.
        val rawCover = dir.coverPath?.toString()
        val thumbKey = when {
            rawCover.isNullOrBlank() -> null
            ZipPaths.memberLeafName(rawCover)?.let(::isVideoFileName) == true -> null
            else -> HistoryThumbKey.coerceVideoCoverKey(rawCover)
        }
        BrowseFavorites.toggleLocalFolder(frame.rootId, rel, thumbKey = thumbKey)
    }

    fun isDirFavorite(dir: BrowseEntry.Directory): Boolean {
        val frame = stack.lastOrNull() ?: return false
        val rel = if (frame.relativePath.isEmpty()) dir.name else "${frame.relativePath}/${dir.name}"
        return BrowseFavorites.localFolderKey(frame.rootId, rel) in favoriteKeys
    }

    LaunchedEffect(
        searchFolderKey,
        search.submittedKeyword,
        search.submitGeneration,
        showHiddenFiles,
    ) {
        val q = search.submittedKeyword
        val frame = stack.lastOrNull()
        if (q.isEmpty() || frame == null || searchFolderKey.isEmpty()) {
            searchHits = emptyList()
            searching = false
            if (searchFolderKey.isNotEmpty()) BrowseSession.clearFolderSearchHits(searchFolderKey)
            return@LaunchedEffect
        }
        val cached = BrowseSession.cachedFolderSearchHits<BrowseEntry>(
            searchFolderKey,
            q,
            search.submitGeneration,
            showHiddenFiles,
        )
        if (cached != null) {
            searchHits = cached
            searching = false
            return@LaunchedEffect
        }
        searching = true
        searchHits = emptyList()
        try {
            searchHits = LocalFolderListing.searchDirectory(
                listedPath = frame.path.toPath(),
                relativeDir = frame.relativePath,
                query = q,
                includeHidden = showHiddenFiles,
                preferMediaStore = frame.preferMediaStore,
                zipInnerRel = frame.zipInnerRel,
            ) { searchHits = it }
            BrowseSession.putFolderSearchHits(
                searchFolderKey,
                BrowseSession.FolderSearchHits(
                    submittedKeyword = q,
                    submitGeneration = search.submitGeneration,
                    includeHidden = showHiddenFiles,
                    hits = searchHits,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            BrowseSession.putFolderSearchHits(
                searchFolderKey,
                BrowseSession.FolderSearchHits(
                    submittedKeyword = q,
                    submitGeneration = search.submitGeneration,
                    includeHidden = showHiddenFiles,
                    hits = searchHits,
                ),
            )
        } finally {
            searching = false
        }
    }

    fun frameListKey(frame: BrowseSession.LocalFrame): String = if (frame.zipInnerRel != null) "${frame.path}|${frame.zipInnerRel}" else frame.path

    /** Skip the next [reload] when photo-grid already has the reader file list. */
    var skipNextListing by remember { mutableStateOf(false) }

    fun localPhotoGridNames(parent: BrowseSession.LocalFrame, galleryDir: String): List<String>? = FolderGalleryIndex.namesFromLocalParent(
        rootId = parent.rootId,
        parentPath = parent.path,
        parentRelative = parent.relativePath,
        galleryDir = galleryDir,
        zipInnerRel = parent.zipInnerRel,
    )

    suspend fun metadataForLibraryOpen(
        frame: BrowseSession.LocalFrame,
        names: List<String>,
    ): Map<String, FolderGalleryIndex.FileMetadata> {
        val folder = if (frame.isZipBrowse) {
            ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
        } else {
            frame.relativePath
        }
        val db = libraryDirectFileMtimes(LocalLibrary.galleriesForRoot(frame.rootId), frame.rootId, folder)
        val root = LocalLibrary.loadRoot(frame.rootId)
        val rootPath = root?.let { LocalLibrary.rootPath(it) }
        val indexed = if (rootPath == null) {
            emptyMap()
        } else {
            FolderGalleryIndex.loadLocalDirectFileMetadata(
                frame.rootId,
                LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                folder,
                rootAbs = rootPath,
            )
        }
        val merged = indexed.toMutableMap()
        for ((name, mtime) in db) {
            if (mtime > 0L) {
                val previous = merged[name] ?: FolderGalleryIndex.FileMetadata()
                merged[name] = previous.copy(lastModifiedMs = mtime)
            }
        }
        val missingMetadata = names.any { name ->
            val info = merged[name]
            info == null || info.size <= 0L || info.lastModifiedMs <= 0L
        }
        if (missingMetadata && !frame.isZipBrowse) {
            // One bulk listing supplies size AND mtime for filesystem, SAF, and
            // MediaStore folders. MediaStore-only queries miss normal directories.
            val path = resolveBrowsePath(frame.path.toPath())
            val wanted = names.toHashSet()
            val children = runCatching { path.listBrowseChildrenRaw() }.getOrDefault(emptyList())
            for (child in children) {
                if (child.isDirectory || child.name !in wanted) continue
                val previous = merged[child.name] ?: FolderGalleryIndex.FileMetadata()
                merged[child.name] = FolderGalleryIndex.FileMetadata(
                    size = previous.size.takeIf { it > 0L } ?: child.size,
                    lastModifiedMs = previous.lastModifiedMs.takeIf { it > 0L } ?: child.lastModifiedMs,
                )
            }
        }
        return merged
    }

    LaunchedEffect(photoGridKey, entries) {
        if (photoGridKey == null) return@LaunchedEffect
        val frame = stack.lastOrNull() ?: return@LaunchedEffect
        val missing = entries.any { entry ->
            entry is BrowseEntry.RegularFile &&
                isImageFileName(entry.name) &&
                (entry.size <= 0L || entry.lastModifiedMs <= 0L)
        }
        if (!missing) return@LaunchedEffect
        val names = entries.map { it.name }
        val metadata = withIOContext { metadataForLibraryOpen(frame, names) }
        if (metadata.isEmpty()) return@LaunchedEffect
        entries = FolderGalleryIndex.stampLocalFileMetadata(entries, metadata)
    }

    /** Fill size/date even when the grid is sorted by name. */
    fun stampLibraryOpenMetadata(frame: BrowseSession.LocalFrame) {
        val names = entries.map { it.name }
        launchIO {
            val metadata = metadataForLibraryOpen(frame, names)
            if (metadata.isEmpty()) return@launchIO
            withUIContext {
                val current = stack.lastOrNull() ?: return@withUIContext
                if (frameListKey(current) != frameListKey(frame)) return@withUIContext
                entries = FolderGalleryIndex.stampLocalFileMetadata(entries, metadata)
            }
        }
    }

    fun applyLocalPhotoGridFiles(
        frame: BrowseSession.LocalFrame,
        names: List<String>,
        metadata: Map<String, FolderGalleryIndex.FileMetadata> = emptyMap(),
    ) {
        entries = FolderGalleryIndex.stampLocalFileMetadata(
            FolderGalleryIndex.photoGridLocalFiles(frame.path, frame.zipInnerRel, names),
            metadata,
        )
        listedPath = frameListKey(frame)
        loading = false
        refreshing = false
        error = null
        if (metadata.isEmpty()) stampLibraryOpenMetadata(frame)
    }

    fun applyLocalVideoFolderFiles(frame: BrowseSession.LocalFrame, names: List<String>) {
        val effective = resolveBrowsePath(
            frame.path.toPath(),
            preferMediaStore = frame.preferMediaStore,
        )
        val previous = BrowseSession.getLocalFolderCachedListing(
            frame.rootId,
            frame.relativePath,
        )?.entries
        BrowseSession.putLocalFolderListing(
            frame.rootId,
            frame.relativePath,
            FolderGalleryIndex.mergeLibraryFolderVideos(previous, names),
            sessionCurrent = false,
            pathAlias = effective,
        )
        entries = FolderGalleryIndex.videoFolderLocalFiles(frame.path, names)
        stampLibraryOpenMetadata(frame)
        listedPath = frameListKey(frame)
        loading = false
        refreshing = false
        error = null
    }

    /** Paint RAM listing immediately (return-from-reader / remount) like SMB. */
    fun applyCachedLocalListing(frame: BrowseSession.LocalFrame): Boolean {
        if (frame.photoGrid || frame.videoFolder) return false
        if (frame.isZipBrowse) {
            val virtualDir = ZipAsDirListing.virtualRelativeDir(
                frame.relativePath,
                frame.zipInnerRel.orEmpty(),
            )
            val cached = BrowseSession.getLocalCachedListing(
                BrowseSession.localZipListingKey(frame.rootId, virtualDir),
            ) ?: return false
            entries = ZipAsDirListing.materializeLocal(
                frame.path,
                frame.zipInnerRel.orEmpty(),
                ZipAsDirListing.presentCachedListing(cached.entries),
            )
            listedPath = frameListKey(frame)
            loading = false
            refreshing = !cached.sessionCurrent
            error = null
            return true
        }
        val effective = resolveBrowsePath(
            frame.path.toPath(),
            preferMediaStore = frame.preferMediaStore,
        )
        val cached = BrowseSession.getLocalFolderCachedListing(
            frame.rootId,
            frame.relativePath,
        ) ?: return false
        entries = materializeLocalEntries(
            effective,
            ZipAsDirListing.presentCachedListing(cached.entries),
        )
        listedPath = frameListKey(frame)
        loading = false
        refreshing = !cached.sessionCurrent
        error = null
        return true
    }

    fun isLocalListingSessionCurrent(frame: BrowseSession.LocalFrame): Boolean {
        if (frame.isZipBrowse) {
            val virtualDir = ZipAsDirListing.virtualRelativeDir(
                frame.relativePath,
                frame.zipInnerRel.orEmpty(),
            )
            return BrowseSession.isLocalListingSessionCurrent(
                BrowseSession.localZipListingKey(frame.rootId, virtualDir),
            )
        }
        return BrowseSession.isLocalFolderListingSessionCurrent(frame.rootId, frame.relativePath)
    }

    var publishedThumbKey by remember { mutableStateOf("") }
    fun notifyLocalThumbFolder(frame: BrowseSession.LocalFrame?) {
        if (frame == null) {
            val key = publishedThumbKey
            if (key.isNotEmpty()) {
                VideoThumbnail.onBrowseFolderLeftIfCurrent(key)
                ArchiveCoverCache.onBrowseFolderLeftIfCurrent(key)
            }
            publishedThumbKey = ""
            return
        }
        val key = "local:${frame.rootId}:${frame.relativePath}:${frame.zipInnerRel.orEmpty()}"
        publishedThumbKey = key
        VideoThumbnail.onBrowseFolderChanged(key)
        ArchiveCoverCache.onBrowseFolderChanged(key)
    }

    suspend fun reload(force: Boolean = false, refreshPhotoGrid: Boolean = false) {
        val request = Any()
        activeListingRequest = request
        val frame = stack.lastOrNull()
        if (frame == null) {
            notifyLocalThumbFolder(null)
            entries = emptyList()
            listedPath = null
            error = null
            return
        }
        val mutationRefresh = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.Local, 0, frame.path)).pending
        // Leave→enter folder must not wait on previous path’s stuck MMR workers.
        notifyLocalThumbFolder(frame)
        val targetPath = frameListKey(frame)
        fun ownsListing(): Boolean = activeListingRequest === request && stack.lastOrNull() == frame
        // Photo-grid open: same complete index the reader uses — no directory scan.
        if (!force && !mutationRefresh && frame.photoGrid) {
            val shownImages = entries.filter { it is BrowseEntry.RegularFile && isImageFileName(it.name) }
            val alreadyShown = listedPath == targetPath && shownImages.isNotEmpty()
            val missingMetadata = shownImages.any { it.size <= 0L || it.lastModifiedMs <= 0L }
            if (alreadyShown && !missingMetadata && !refreshPhotoGrid) {
                loading = false
                refreshing = false
                return
            }
            if (alreadyShown && missingMetadata && !refreshPhotoGrid) {
                stampLibraryOpenMetadata(frame)
                loading = false
                refreshing = false
                return
            }
            val galleryDir = if (frame.isZipBrowse) {
                ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
            } else {
                frame.relativePath
            }
            val root = LocalLibrary.loadRoot(frame.rootId)
            val rootPath = root?.let { LocalLibrary.rootPath(it) }
            val names = if (rootPath != null) {
                FolderGalleryIndex.loadLocal(
                    frame.rootId,
                    LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                    galleryDir,
                    rootAbs = rootPath,
                )
            } else {
                null
            } ?: MediaStoreFs.imageFileNames(frame.path.toPath())
            if (!ownsListing()) return
            if (names != null) {
                val metadata = metadataForLibraryOpen(frame, names)
                if (!ownsListing()) return
                applyLocalPhotoGridFiles(frame, names, metadata)
                return
            }
        }
        // Video-folder overlay: library index / DB file list — no browse classify scan.
        if (!force && !mutationRefresh && frame.videoFolder && !frame.isZipBrowse) {
            val shownVideos = entries.filterIsInstance<BrowseEntry.VideoFile>()
            val alreadyShown = listedPath == targetPath && shownVideos.isNotEmpty()
            if (alreadyShown) {
                loading = false
                refreshing = false
                return
            }
            val root = LocalLibrary.loadRoot(frame.rootId)
            val rootPath = root?.let { LocalLibrary.rootPath(it) }
            val names = if (rootPath != null) {
                FolderGalleryIndex.loadLocalVideos(
                    frame.rootId,
                    LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                    frame.relativePath,
                    rootAbs = rootPath,
                )
            } else {
                null
            } ?: LocalLibrary.videoFileNamesInFolder(frame.rootId, frame.relativePath)
                ?: MediaStoreFs.videoFileNames(frame.path.toPath())
            if (!ownsListing()) return
            if (!names.isNullOrEmpty()) {
                applyLocalVideoFolderFiles(frame, names)
                return
            }
        }
        if (!force && !mutationRefresh && applyCachedLocalListing(frame) && isLocalListingSessionCurrent(frame)) {
            loading = false
            refreshing = false
            return
        }
        val haveListing = listedPath == targetPath && entries.isNotEmpty()
        loading = force || !haveListing
        error = null
        // Drop stale rows so we never paint child content under a parent path (or vice versa).
        // Also removes the Lazy list from composition so its DisposableEffect can save scroll
        // for the *leaving* path (not the destination).
        if (listedPath != targetPath) {
            entries = emptyList()
        }
        try {
            if (frame.isZipBrowse) {
                val root = LocalLibrary.loadRoot(frame.rootId)
                val rootPath = root?.let { LocalLibrary.rootPath(it) }
                val result = LocalFolderListing.listZipVirtualDirectory(
                    rootId = frame.rootId,
                    rootPath = rootPath,
                    zipPath = frame.path.toPath(),
                    zipRel = frame.relativePath,
                    inner = frame.zipInnerRel.orEmpty(),
                    currentDirName = frame.title,
                    preferMediaStore = frame.preferMediaStore,
                    useCache = !force,
                    photoGrid = frame.photoGrid,
                    onCached = { cached ->
                        if (ownsListing()) {
                            entries = cached
                            listedPath = targetPath
                            error = null
                            loading = false
                        }
                    },
                ) ?: error("Cannot read ZIP central directory")
                if (!ownsListing()) return
                entries = result
                listedPath = targetPath
                error = null
                loading = false
                refreshing = false
                return
            }
            val root = LocalLibrary.loadRoot(frame.rootId)
            if (!ownsListing()) return
            if (root == null) {
                error = "Missing library root"
                entries = emptyList()
                listedPath = targetPath
                loading = false
                refreshing = false
                return
            }
            val rootPath = LocalLibrary.rootPath(root)
            if (rootPath == null) {
                error = "Missing library root"
                entries = emptyList()
                listedPath = targetPath
                loading = false
                refreshing = false
                return
            }
            val result = LocalFolderListing.listDirectory(
                rootId = frame.rootId,
                rootPath = rootPath,
                relativeDir = frame.relativePath,
                listedPath = frame.path.toPath(),
                preferMediaStore = frame.preferMediaStore,
                useCache = !force,
                onCached = { cached ->
                    if (ownsListing()) {
                        entries = cached
                        listedPath = targetPath
                        error = null
                        loading = false
                        refreshing = true
                    }
                },
                onRefreshDone = {
                    if (ownsListing()) {
                        refreshing = false
                    }
                },
            )
            // Path changed mid-load — replacement reload owns spinner state.
            if (!ownsListing()) return
            entries = result
            listedPath = targetPath
            error = null
            loading = false
            val jobKey = BrowseSession.localFolderListingKey(frame.rootId, frame.relativePath)
            refreshing = LocalListingJobs.isActive(jobKey)
            if (refreshing) {
                // The process job may still have callbacks from an older reload.
                LocalListingJobs.joinExisting(jobKey)
                if (!ownsListing()) return
                applyCachedLocalListing(frame)
                refreshing = false
            }
            if ((force || mutationRefresh) && frame.photoGrid) {
                val refreshed = withIOContext {
                    val effective = resolveBrowsePath(frame.path.toPath(), preferMediaStore = frame.preferMediaStore)
                    BrowseSession.peekLocalRawChildren(BrowseSession.pathKey(effective))?.let { children ->
                        val stored = FolderGalleryIndex.persistPhotoGridRefresh(
                            ExplorerWindows.Kind.Local,
                            frame.rootId,
                            LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                            frame.relativePath,
                            children,
                            effective,
                        )
                        materializeLocalEntries(effective, stored)
                    }
                }
                if (!ownsListing()) return
                if (refreshed != null) entries = refreshed
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Path change / new reload owns loading — do not clear here (same as SMB).
            throw e
        } catch (e: Throwable) {
            if (!ownsListing()) return
            error = e.message
            entries = emptyList()
            listedPath = targetPath
            loading = false
            refreshing = false
        }
    }

    LaunchedEffect(explorerWindowId) {
        BrowseSession.localMutations.collectLatest {
            val frame = stack.lastOrNull() ?: return@collectLatest
            if (BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.Local, 0, frame.path)).pending) {
                reload(refreshPhotoGrid = true)
            }
        }
    }

    // Gallery grids opened from Library are part of its live-update surface too.
    val liveLibraryGrid = fromLibrary && photoGrid && stack.lastOrNull()?.isZipBrowse == false
    if (liveLibraryGrid) {
        LifecycleResumeEffect(photoGridKey) {
            MediaStoreWatch.onLibraryVisible()
            onPauseOrDispose { MediaStoreWatch.onLibraryHidden() }
        }
    }
    val localIndexRevision by FolderGalleryIndex.localRevision.collectAsState()
    LaunchedEffect(liveLibraryGrid, photoGridKey, localIndexRevision) {
        if (liveLibraryGrid && localIndexRevision > 0) reload(refreshPhotoGrid = true)
    }

    /** Force the next stack-driven [reload] (zip-as-dir toggle leaving a zip frame). */
    var forceNextLoad by remember { mutableStateOf(false) }
    var listingWindowId by remember { mutableStateOf(explorerWindowId) }

    LaunchedEffect(explorerWindowId, stack) {
        val switchedWindow = listingWindowId != explorerWindowId
        listingWindowId = explorerWindowId
        if (skipNextListing && !forceNextLoad && !switchedWindow) {
            skipNextListing = false
            loading = false
            refreshing = false
            notifyLocalThumbFolder(stack.lastOrNull())
            return@LaunchedEffect
        }
        skipNextListing = false
        val force = forceNextLoad
        forceNextLoad = false
        reload(force = force, refreshPhotoGrid = stack.lastOrNull()?.photoGrid == true)
    }

    DisposableEffect(Unit) {
        onDispose {
            activeListingRequest = null
            notifyLocalThumbFolder(null)
        }
    }

    // Zip-as-dir toggle: force re-list in both directions so ArchiveGallery ↔ Folder/Directory
    // updates (toggle-on must parse zip CDs; cache cannot invent those rows). Same as SMB/WebDAV:
    // only on an actual setting change — first composition / return-from-reader remount must
    // not force-scan (that used to re-list every reader exit when the toggle was off).
    var prevZipAsDir by remember { mutableStateOf(browseZipAsDir) }
    LaunchedEffect(browseZipAsDir) {
        if (!ZipAsDirListing.zipAsDirToggleRequiresForceReload(prevZipAsDir, browseZipAsDir)) {
            return@LaunchedEffect
        }
        prevZipAsDir = browseZipAsDir
        if (stack.isEmpty()) return@LaunchedEffect
        if (!browseZipAsDir && stack.last().isZipBrowse) {
            forceNextLoad = true
            updateStack(stack.dropLastWhile { it.isZipBrowse })
            return@LaunchedEffect
        }
        reload(force = true)
    }

    // Turning Hidden files on: mark listing non-current so slim quick-scan deep-scans
    // shallow-tagged `.nomedia` / dot directories.
    var prevShowHidden by remember { mutableStateOf(showHiddenFiles) }
    LaunchedEffect(showHiddenFiles, stack) {
        if (showHiddenFiles && !prevShowHidden) {
            val frame = stack.lastOrNull()
            if (frame != null) {
                BrowseSession.getLocalFolderCachedListing(frame.rootId, frame.relativePath)
                    ?.let { cached ->
                        BrowseSession.putLocalFolderListing(
                            frame.rootId,
                            frame.relativePath,
                            cached.entries,
                            sessionCurrent = false,
                            pathAlias = resolveBrowsePath(
                                frame.path.toPath(),
                                preferMediaStore = frame.preferMediaStore,
                            ),
                        )
                    }
                reload(force = false)
            }
        }
        prevShowHidden = showHiddenFiles
    }

    fun enterRoot(root: LibraryRootEntity) {
        val path = LocalLibrary.rootPath(root) ?: return
        updateStack(
            listOf(
                BrowseSession.LocalFrame(
                    rootId = root.id,
                    path = path.toString(),
                    title = root.displayName,
                    relativePath = "",
                    preferMediaStore = root.prefersMediaStore,
                ),
            ),
        )
    }

    fun childStack(
        name: String,
        path: okio.Path,
        relativeName: String,
        keepVideoOverlay: Boolean = true,
    ): List<BrowseSession.LocalFrame>? {
        val frame = stack.lastOrNull() ?: return null
        val videoOverlay = keepVideoOverlay && frame.videoFolder
        val next = if (frame.isZipBrowse) {
            val childInner = ZipAsDirListing.joinPrefix(
                frame.zipInnerRel.orEmpty(),
                relativeName.ifEmpty { name },
            )
            BrowseSession.LocalFrame(
                rootId = frame.rootId,
                path = frame.path,
                title = name,
                relativePath = frame.relativePath,
                preferMediaStore = frame.preferMediaStore,
                videoFolder = videoOverlay,
                zipInnerRel = childInner,
            )
        } else {
            // Zip-as-dir: fake-folder Directory — path is the .zip/.cbz file.
            // Promoted Open folder targets (`pack.zip/S`) are not real directories.
            val zipSplit = if (browseZipAsDir) {
                ZipAsDirListing.splitZipBrowsePath(relativeName.ifEmpty { name })
            } else {
                null
            }
            if (zipSplit != null) {
                val (zipRel, inner) = zipSplit
                val parent = frame.relativePath.replace('\\', '/').trim('/')
                val fullZipRel = if (parent.isEmpty()) zipRel else "$parent/$zipRel"
                val zipPath = ZipAsDirListing.zipBrowseFilePath(
                    frame.path.toPath(),
                    zipRel,
                    path,
                )
                BrowseSession.LocalFrame(
                    rootId = frame.rootId,
                    path = zipPath.toString(),
                    title = name,
                    relativePath = fullZipRel,
                    preferMediaStore = frame.preferMediaStore,
                    videoFolder = videoOverlay,
                    zipInnerRel = inner,
                )
            } else {
                // Real path segments (not virtual @display name) — same join as folderGalleryRelative.
                val child = relativeName.replace('\\', '/').trim('/')
                val parent = frame.relativePath.replace('\\', '/').trim('/')
                val rel = when {
                    child.isEmpty() -> parent
                    parent.isEmpty() -> child
                    else -> "$parent/$child"
                }
                BrowseSession.LocalFrame(
                    rootId = frame.rootId,
                    path = path.toString(),
                    title = name,
                    relativePath = rel,
                    preferMediaStore = frame.preferMediaStore,
                    videoFolder = videoOverlay,
                )
            }
        }
        return stack + next
    }

    fun enterDir(
        entry: BrowseEntry.Directory,
        fromSearch: Boolean = false,
        keepVideoOverlay: Boolean = true,
    ) {
        search.recordOpenedResult()
        if (stack.lastOrNull() == null) return
        if (fromSearch) {
            if (searchReturnStackSize < 0) searchReturnStackSize = stack.size
        } else {
            searchReturnStackSize = -1
        }
        val next = childStack(entry.name, entry.path, entry.relativeName, keepVideoOverlay) ?: return
        updateStack(next)
    }

    fun openLocalFolderInNewTab(name: String, path: okio.Path, relativeName: String, switchTo: Boolean = false) {
        val next = childStack(name, path, relativeName) ?: return
        ExplorerWindows.openLocalInBackground(
            next,
            next.first().title,
        )
        if (switchTo) {
            val frame = next.last()
            ExplorerWindows.windowOnPath(ExplorerWindows.Kind.Local, frame.rootId, displayRelative(frame))
                ?.let { ExplorerWindows.activateFolderTab(it) }
        }
    }

    fun saveLocalFolderToPaths(name: String, path: okio.Path, relativeName: String) {
        val frame = childStack(name, path, relativeName)?.lastOrNull() ?: return
        SavedExplorerPaths.remember(
            ExplorerWindows.Kind.Local,
            frame.rootId,
            displayRelative(frame),
        )
    }

    /** Path of [path] relative to the current listing, for overflow Open folder. */
    fun localOpenFolderRelative(path: okio.Path): String {
        val frame = stack.lastOrNull() ?: return path.name
        return ZipAsDirListing.listingRelativeForOpenFolder(
            framePath = frame.path,
            zipInnerRel = frame.zipInnerRel,
            entryPath = path.toString(),
            fallbackName = path.name,
        )
    }

    /**
     * Gallery [BrowseEntry.FolderGallery.relativeName] inside a zip is stored from
     * the zip root. Open folder needs it relative to the current inner prefix.
     */
    fun folderGalleryOpenRelative(entry: BrowseEntry.FolderGallery): String {
        val frame = stack.lastOrNull()
        if (frame?.isZipBrowse != true) return entry.relativeName
        return ZipAsDirListing.relativeToListedPrefix(frame.zipInnerRel.orEmpty(), entry.relativeName)
    }

    /** Overflow "Open folder". No-op when the target is already this listing. */
    fun openBrowseFolder(targetRel: String) {
        if (targetRel.isEmpty()) return
        searchReturnStackSize = -1
        search.close()
        if (searchFolderKey.isNotEmpty()) {
            BrowseSession.putFolderSearch(searchFolderKey, search.snapshot())
        }
        val frame = stack.lastOrNull() ?: return
        val path = if (frame.isZipBrowse) {
            frame.path.toPath()
        } else {
            frame.path.toPath().resolveRelative(targetRel)
        }
        enterDir(
            BrowseEntry.Directory(
                name = FolderSearch.baseName(targetRel),
                path = path,
                relativeName = targetRel,
                hasVideo = false,
                hasGallery = false,
                presence = DirPresence.Navigable,
            ),
            keepVideoOverlay = false,
        )
    }

    fun folderArchiveRelative(entry: BrowseEntry.ArchiveGallery, frame: BrowseSession.LocalFrame): String = when {
        frame.relativePath.isEmpty() -> entry.name
        else -> "${frame.relativePath.trimEnd('/')}/${entry.name}"
    }

    /** Push a ZIP/CBZ browse frame at archive root ([zipInnerRel] = ""). */
    fun enterZip(entry: BrowseEntry.ArchiveGallery) {
        val frame = stack.lastOrNull() ?: return
        val zipRel = folderArchiveRelative(entry, frame)
        updateStack(
            stack + BrowseSession.LocalFrame(
                rootId = frame.rootId,
                path = entry.path.toString(),
                title = entry.name,
                relativePath = zipRel,
                preferMediaStore = frame.preferMediaStore,
                zipInnerRel = "",
            ),
        )
    }

    /** Browse-dir history for the deepest folder just left. */
    suspend fun recordLeftFolderHistory(frame: BrowseSession.LocalFrame, parentPath: String?) {
        val cached = if (listedPath == frameListKey(frame)) {
            entries
        } else {
            BrowseSession.getLocalListing(frame.path)
                ?: BrowseSession.getLocalListing(
                    BrowseSession.localFolderListingKey(frame.rootId, frame.relativePath),
                )
                ?: emptyList()
        }
        val folderThumb = LocalHistory.localBrowseFolderThumbKey(
            rootId = frame.rootId,
            relativePath = frame.relativePath,
            currentPath = frame.path,
            entries = cached,
            parentPath = parentPath,
        )
        val histRel = if (frame.isZipBrowse) {
            ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
        } else {
            frame.relativePath
        }
        LocalHistory.recordLocalBrowseFolder(
            rootId = frame.rootId,
            relativePath = histRel,
            title = frame.title,
            thumbKey = folderThumb,
        )
    }

    fun goUp() {
        val originSize = searchReturnStackSize
        if (originSize >= 0 && stack.size > originSize) {
            val depthBefore = stack.size
            // One-frame return is the parent. A jump that skips folders is not.
            val oneStep = originSize == depthBefore - 1 && originSize > 0
            val leaving = if (oneStep) stack.last() else null
            val parentPath = if (oneStep) stack[originSize - 1].path else null
            searchReturnStackSize = -1
            if (originSize <= 0) {
                updateStack(emptyList())
                navigator.popBackStack()
            } else {
                updateStack(stack.take(originSize))
            }
            if (leaving != null && FolderBackHistory.shouldWriteDeepest(
                    depthBefore,
                    deepestDepth,
                    landsOnFolder = true,
                )
            ) {
                launchIO { recordLeftFolderHistory(leaving, parentPath) }
            }
            return
        }
        searchReturnStackSize = -1
        if (stack.size > 1) {
            val depthBefore = stack.size
            val leaving = stack.last()
            val parentPath = stack[stack.lastIndex - 1].path
            val writeDeepest = FolderBackHistory.shouldWriteDeepest(
                depthBefore,
                deepestDepth,
                landsOnFolder = true,
            )
            updateStack(stack.dropLast(1))
            if (writeDeepest) {
                launchIO { recordLeftFolderHistory(leaving, parentPath) }
            }
        } else {
            // Leave folder browser back to Browse hub
            updateStack(emptyList())
            navigator.popBackStack()
        }
    }

    /** Same jump as the Back-to Browse/History/Library FAB. */
    fun jumpBackToOrigin() {
        folderExitHistory.record()
        when {
            fromHistory -> {
                if (!navigator.popBackStack(HistoryScreenDestination, inclusive = false)) {
                    navigator.navigate(HistoryScreenDestination) { launchSingleTop = true }
                }
            }
            fromLibrary || fromSidePanel -> {
                if (!navigator.popBackStack(LibraryScreenDestination, inclusive = false)) {
                    navigator.navigate(LibraryScreenDestination) { launchSingleTop = true }
                }
            }
            else -> {
                if (!navigator.popBackStack(BrowseScreenDestination, inclusive = false)) {
                    navigator.navigate(BrowseScreenDestination) { launchSingleTop = true }
                }
            }
        }
    }

    val hideBackToFab by Settings.hideBackToFab.collectAsState()
    fun onTopBarBack() {
        if (folderSelect.selecting) {
            folderSelect.exitSelectMode()
            return
        }
        if (hideBackToFab) jumpBackToOrigin() else goUp()
    }

    BackHandler {
        if (folderSelect.selecting) {
            folderSelect.exitSelectMode()
            return@BackHandler
        }
        // Search-section dir enter: first back returns to search, not close-search-in-child.
        if (searchReturnStackSize < 0 && search.handleBack { focusManager.clearFocus() }) {
            return@BackHandler
        }
        goUp()
    }

    /** Browse-dir history for the folder on screen. Select mode uses this directly. */
    suspend fun recordListedFolderHistory() {
        val frame = stack.lastOrNull() ?: return
        val parentPath = stack.getOrNull(stack.lastIndex - 1)?.path
        val folderThumb = LocalHistory.localBrowseFolderThumbKey(
            rootId = frame.rootId,
            relativePath = frame.relativePath,
            currentPath = frame.path,
            entries = entries,
            parentPath = parentPath,
        )
        val histRel = if (frame.isZipBrowse) {
            ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
        } else {
            frame.relativePath
        }
        LocalHistory.recordLocalBrowseFolder(
            rootId = frame.rootId,
            relativePath = histRel,
            title = frame.title,
            thumbKey = folderThumb,
        )
    }

    BindFolderExitHistory { recordListedFolderHistory() }

    /**
     * History path link for the folder currently listed (parent of the opened item).
     * Skipped when that item's file / ebook / gallery history toggle is off.
     */
    suspend fun recordCurrentBrowseFolderHistory(openedName: String, asGallery: Boolean = false) {
        if (!LocalHistory.parentBrowseHistoryAllowed(openedName, asGallery)) return
        recordListedFolderHistory()
    }

    LaunchedEffect(folderSelect.selectionEpoch) {
        if (folderSelect.selectionEpoch == 0) return@LaunchedEffect
        withIOContext { recordListedFolderHistory() }
    }

    /**
     * History / reader relative path under the library root.
     * Uses [BrowseEntry.FolderGallery.relativeName] (real segments), never virtual `@…` [name]
     * — same join as SMB [SmbGateway.joinRelativePath] / WebDAV.
     */
    fun folderGalleryRelative(entry: BrowseEntry.FolderGallery, frame: BrowseSession.LocalFrame): String {
        if (frame.isZipBrowse) {
            // materializeLocal already stored gallery prefix under the zip in relativeName.
            return entry.relativeName.replace('\\', '/').trim('/')
        }
        val child = entry.relativeName.replace('\\', '/').trim('/')
        val parent = frame.relativePath.replace('\\', '/').trim('/')
        return when {
            child.isEmpty() -> parent
            parent.isEmpty() -> child
            else -> "$parent/$child"
        }
    }

    suspend fun localZipGalleryNames(
        frame: BrowseSession.LocalFrame,
        zipRel: String,
        inner: String,
        zipPath: Path,
    ): List<String> {
        val galleryDir = ZipAsDirListing.virtualRelativeDir(zipRel, inner)
        val root = LocalLibrary.loadRoot(frame.rootId)
        val rootPath = root?.let { LocalLibrary.rootPath(it) }
        if (rootPath != null) {
            FolderGalleryIndex.loadLocal(
                frame.rootId,
                LocalFolderListing.rootConfigKey(rootPath, frame.preferMediaStore),
                galleryDir,
            )?.let { return it }
        }
        return runCatching {
            withLocalZipCentralDirectory(zipPath) { cd ->
                ZipAsDirListing.directImageNames(cd, inner)
            }.orEmpty()
        }.getOrDefault(emptyList())
    }

    /**
     * Zip-as-dir FolderGallery on a parent FS listing: [relativeName] is `file.zip` or
     * `file.zip/Album` (promoted inner). Never join `parent/Album` as a real SAF folder.
     */
    fun isZipAsDirFolderGallery(entry: BrowseEntry.FolderGallery): Boolean {
        if (ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name) != null) return true
        if (ZipPaths.isZipPath(entry.path.toString())) return true
        val cover = entry.coverPath?.toString()
        return !cover.isNullOrEmpty() && ZipPaths.isZipPath(cover)
    }

    /** Open a zip/cbz FolderGallery from the parent FS listing (flat root or promoted inner). */
    fun openZipFileAsRootGallery(
        entry: BrowseEntry.FolderGallery,
        frame: BrowseSession.LocalFrame,
        page: Int = -1,
    ) {
        val zipSeg = ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name)
            ?: ZipPaths.parse(entry.path.toString())?.first?.toPath()?.name
            ?: ZipPaths.parse(entry.coverPath?.toString().orEmpty())?.first?.toPath()?.name
            ?: entry.path.name
        val inner = ZipAsDirListing.zipInnerPrefix(entry.relativeName)
        val zipRel = when {
            frame.relativePath.isEmpty() -> zipSeg
            else -> "${frame.relativePath.trimEnd('/')}/$zipSeg"
        }
        val zipPath = when {
            ZipPaths.parse(entry.path.toString()) != null ->
                ZipPaths.parse(entry.path.toString())!!.first
            isZipArchiveFileName(entry.path.name) -> entry.path.toString()
            else -> (frame.path.toPath() / zipSeg).toString()
        }
        val coverKey = entry.coverPath?.toString()
        val histRel = ZipAsDirListing.historyGalleryRelative(zipRel, inner)
        val gid = stableGalleryId(frame.rootId, "zip:$histRel")
        launchIO {
            val names = localZipGalleryNames(frame, zipRel, inner, zipPath.toPath())
            if (names.isEmpty()) {
                snackbar(context.getString(R.string.browse_open_failed))
                return@launchIO
            }
            val info = BaseGalleryInfo(
                gid = gid,
                token = LOCAL_FOLDER_TOKEN,
                title = entry.name,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
            LocalHistory.recordLocalFolderGallery(
                rootId = frame.rootId,
                relativePath = histRel,
                title = entry.name,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
            withUIContext {
                ReaderGalleryPlaylist.setFromLocalBrowse(
                    rootId = frame.rootId,
                    parentPath = frame.path,
                    parentRelative = frame.relativePath,
                    entries = entries,
                )
                navToLocalZipFolderReader(
                    zipPath = zipPath,
                    innerRel = inner,
                    imageNames = names,
                    info = info,
                    page = page,
                )
            }
        }
    }

    fun openZipFolderGallery(
        entry: BrowseEntry.FolderGallery,
        frame: BrowseSession.LocalFrame,
        page: Int = -1,
    ) {
        val inner = entry.relativeName.replace('\\', '/').trim('/')
        val coverKey = entry.coverPath?.toString()
        val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
        val gid = stableGalleryId(frame.rootId, "zip:$histRel")
        launchIO {
            val names = localZipGalleryNames(frame, frame.relativePath, inner, frame.path.toPath())
            if (names.isEmpty()) {
                snackbar(context.getString(R.string.browse_open_failed))
                return@launchIO
            }
            val info = BaseGalleryInfo(
                gid = gid,
                token = LOCAL_FOLDER_TOKEN,
                title = entry.name,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
            LocalHistory.recordLocalFolderGallery(
                rootId = frame.rootId,
                relativePath = histRel,
                title = entry.name,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
            withUIContext {
                navToLocalZipFolderReader(
                    zipPath = frame.path,
                    innerRel = inner,
                    imageNames = names,
                    info = info,
                    page = page,
                )
            }
        }
    }

    fun folderEntryProgressGid(entry: BrowseEntry.FolderGallery): Long {
        val frame = stack.lastOrNull() ?: return 0L
        if (frame.isZipBrowse) {
            val inner = entry.relativeName.replace('\\', '/').trim('/')
            val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
            return stableGalleryId(frame.rootId, "zip:$histRel")
        }
        if (browseZipAsDir && isZipAsDirFolderGallery(entry)) {
            val zipSeg = ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name)
                ?: ZipPaths.parse(entry.path.toString())?.first?.toPath()?.name
                ?: ZipPaths.parse(entry.coverPath?.toString().orEmpty())?.first?.toPath()?.name
                ?: entry.path.name
            val inner = ZipAsDirListing.zipInnerPrefix(entry.relativeName)
            val zipRel = when {
                frame.relativePath.isEmpty() -> zipSeg
                else -> "${frame.relativePath.trimEnd('/')}/$zipSeg"
            }
            val histRel = ZipAsDirListing.historyGalleryRelative(zipRel, inner)
            return stableGalleryId(frame.rootId, "zip:$histRel")
        }
        val rel = folderGalleryRelative(entry, frame)
        return stableGalleryId(frame.rootId, rel.ifEmpty { "." })
    }

    fun openFolderGallery(entry: BrowseEntry.FolderGallery, page: Int = -1) {
        val frame = stack.lastOrNull() ?: return
        if (frame.isZipBrowse) {
            openZipFolderGallery(entry, frame, page)
            return
        }
        // Zip-as-dir FolderGallery in the parent listing (flat zip or promoted inner).
        // Detect via relativeName / zipfile cover, not only path basename — promoted
        // `@Album` rows must not save `parent/Album` as a real SAF folder.
        if (browseZipAsDir && isZipAsDirFolderGallery(entry)) {
            openZipFileAsRootGallery(entry, frame, page)
            return
        }
        // Playlist = gallery/archive rows in this browse list (lazy galleries), not only
        // path-parent siblings. When already inside a photo-grid overlay, siblings are
        // parent-list galleries if we came from a leaf enter; playlist still uses current
        // entries which is fine for single-gallery open.
        ReaderGalleryPlaylist.setFromLocalBrowse(
            rootId = frame.rootId,
            parentPath = frame.path,
            parentRelative = frame.relativePath,
            entries = entries,
        )
        val rel = folderGalleryRelative(entry, frame)
        val coverKey = entry.coverPath?.toString()
        val gid = stableGalleryId(frame.rootId, rel.ifEmpty { "." })
        val info = BaseGalleryInfo(
            gid = gid,
            token = LOCAL_FOLDER_TOKEN,
            title = entry.name,
            pages = if (entry.pageCountCapped) 0 else entry.pageCount,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${frame.rootId}\u0000${rel.trim('/')}",
            category = 0,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
            LocalHistory.recordLocalFolderGallery(
                rootId = frame.rootId,
                relativePath = rel,
                title = entry.name,
                thumbKey = coverKey,
                pages = if (entry.pageCountCapped) 0 else entry.pageCount,
                info = info,
            )
        }
        val names = if (entry.pageCountCapped) {
            emptyList()
        } else {
            localPhotoGridNames(frame, rel).orEmpty()
        }
        navToLocalFolderReader(entry.path.toString(), info, page, names)
    }

    /**
     * Photo-grid virtual folder for a gallery. Pushes a photo-grid frame so back returns
     * to the parent listing (does not change global list/content mode).
     */
    fun openFolderGalleryPhotoGrid(entry: BrowseEntry.FolderGallery) {
        val frame = stack.lastOrNull() ?: return
        val newFrame = if (frame.isZipBrowse) {
            val inner = entry.relativeName.replace('\\', '/').trim('/')
            BrowseSession.LocalFrame(
                rootId = frame.rootId,
                path = frame.path,
                title = entry.name,
                relativePath = frame.relativePath,
                preferMediaStore = frame.preferMediaStore,
                photoGrid = true,
                zipInnerRel = inner,
            )
        } else if (browseZipAsDir && isZipAsDirFolderGallery(entry)) {
            val zipSeg = ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name)
                ?: ZipPaths.parse(entry.path.toString())?.first?.toPath()?.name
                ?: ZipPaths.parse(entry.coverPath?.toString().orEmpty())?.first?.toPath()?.name
                ?: entry.path.name
            val zipRel = when {
                frame.relativePath.isEmpty() -> zipSeg
                else -> "${frame.relativePath.trimEnd('/')}/$zipSeg"
            }
            val zipPath = when {
                ZipPaths.parse(entry.path.toString()) != null ->
                    ZipPaths.parse(entry.path.toString())!!.first
                isZipArchiveFileName(entry.path.name) -> entry.path.toString()
                else -> (frame.path.toPath() / zipSeg).toString()
            }
            val inner = ZipAsDirListing.zipInnerPrefix(entry.relativeName)
            BrowseSession.LocalFrame(
                rootId = frame.rootId,
                path = zipPath,
                title = entry.name,
                relativePath = zipRel,
                preferMediaStore = frame.preferMediaStore,
                photoGrid = true,
                zipInnerRel = inner,
            )
        } else {
            val rel = folderGalleryRelative(entry, frame)
            BrowseSession.LocalFrame(
                rootId = frame.rootId,
                path = entry.path.toString(),
                title = entry.name,
                relativePath = rel,
                preferMediaStore = frame.preferMediaStore,
                photoGrid = true,
            )
        }
        val sameListing = frameListKey(newFrame) == listedPath &&
            entries.any { it is BrowseEntry.RegularFile && isImageFileName(it.name) }
        val galleryDir = if (newFrame.isZipBrowse) {
            ZipAsDirListing.virtualRelativeDir(newFrame.relativePath, newFrame.zipInnerRel.orEmpty())
        } else {
            newFrame.relativePath
        }
        val names = if (sameListing) null else localPhotoGridNames(frame, galleryDir)
        if (sameListing) {
            skipNextListing = true
        }
        updateStack(stack + newFrame)
        if (names != null) {
            applyLocalPhotoGridFiles(newFrame, names)
        } else {
            stampLibraryOpenMetadata(newFrame)
        }
    }

    /** Primary / secondary open for folder galleries based on [Settings.photoGridMode]. */
    fun openFolderGalleryPrimary(entry: BrowseEntry.FolderGallery) {
        search.recordOpenedResult()
        if (photoGridMode) openFolderGalleryPhotoGrid(entry) else openFolderGallery(entry)
    }

    fun openFolderGallerySecondary(entry: BrowseEntry.FolderGallery) {
        search.recordOpenedResult()
        if (photoGridMode) openFolderGallery(entry) else openFolderGalleryPhotoGrid(entry)
    }

    fun openNestedFolderImage(
        frame: BrowseSession.LocalFrame,
        parentRel: String,
        fileName: String,
        file: BrowseEntry.RegularFile,
    ) {
        launchIO {
            if (frame.isZipBrowse) {
                val inner = ZipAsDirListing.joinPrefix(frame.zipInnerRel.orEmpty(), parentRel)
                val names = localZipGalleryNames(
                    frame,
                    frame.relativePath,
                    inner,
                    frame.path.toPath(),
                ).ifEmpty {
                    withLocalZipCentralDirectory(frame.path.toPath()) { cd ->
                        ZipAsDirListing.directImageNames(cd, inner)
                    }.orEmpty()
                }
                if (names.isEmpty()) return@launchIO
                val page = names.indexOfFirst { it.equals(fileName, ignoreCase = true) }
                    .coerceAtLeast(0)
                val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
                val coverKey = ZipPaths.encodePath(
                    frame.path,
                    ZipAsDirListing.joinPrefix(inner, names.first()),
                ).toString()
                val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { frame.title }
                val gid = stableGalleryId(frame.rootId, "zip:$histRel")
                val info = BaseGalleryInfo(
                    gid = gid,
                    token = LOCAL_FOLDER_TOKEN,
                    title = galleryTitle,
                    pages = names.size,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = coverKey,
                    uploader = "${frame.rootId}\u0000$histRel",
                    category = 0,
                )
                recordCurrentBrowseFolderHistory(galleryTitle, asGallery = true)
                LocalHistory.recordLocalFolderGallery(
                    rootId = frame.rootId,
                    relativePath = histRel,
                    title = galleryTitle,
                    thumbKey = coverKey,
                    pages = names.size,
                    info = info,
                )
                withUIContext {
                    navToLocalZipFolderReader(
                        zipPath = frame.path,
                        innerRel = inner,
                        imageNames = names,
                        info = info,
                        page = page,
                    )
                }
                return@launchIO
            }
            val galleryRel = when {
                parentRel.isEmpty() -> frame.relativePath
                frame.relativePath.isEmpty() -> parentRel
                else -> "${frame.relativePath.trimEnd('/')}/$parentRel"
            }
            val parentPath = file.path.parent ?: frame.path.toPath().resolveRelative(parentRel)
            val names = localPhotoGridNames(frame, galleryRel)
                ?: parentPath.listBrowseChildrenRaw()
                    .filter { !it.isDirectory && isImageFileName(it.name) }
                    .map { it.name }
                    .sortedWith { a, b -> naturalCompare(a, b) }
            if (names.isEmpty()) return@launchIO
            val page = names.indexOfFirst { it.equals(fileName, ignoreCase = true) }
                .coerceAtLeast(0)
            val coverKey = (parentPath / names.first()).toString()
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { frame.title }
            val gid = stableGalleryId(frame.rootId, galleryRel.ifEmpty { "." })
            val info = BaseGalleryInfo(
                gid = gid,
                token = LOCAL_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000${galleryRel.trim('/')}",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(galleryTitle, asGallery = true)
            LocalHistory.recordLocalFolderGallery(
                rootId = frame.rootId,
                relativePath = galleryRel,
                title = galleryTitle,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
            withUIContext {
                navToLocalFolderReader(parentPath.toString(), info, page, names)
            }
        }
    }

    /**
     * Tap an image (photo-grid virtual folder **or** Folder-mode file row) → reader at that page.
     * Same page list / cover keys as the photo-grid path.
     */
    fun openFolderImage(file: BrowseEntry.RegularFile) {
        search.recordOpenedResult()
        val frame = stack.lastOrNull() ?: return
        val rel = file.name.replace('\\', '/').trim('/')
        val fileName = FolderSearch.baseName(rel).ifEmpty { file.path.name }
        if (!isImageFileName(fileName)) return
        val parentRel = FolderSearch.parentRelative(rel)
        val inListing = parentRel.isEmpty() && folderImages.any { it.path == file.path }
        if (!inListing) {
            openNestedFolderImage(frame, parentRel, fileName, file)
            return
        }
        val images = if (photoGrid) photoGridImages else folderImages
        val page = images.indexOfFirst { it.path == file.path }.coerceAtLeast(0)
        if (frame.isZipBrowse) {
            val inner = frame.zipInnerRel.orEmpty()
            val names = images.map { it.name }
            val coverKey = images.firstOrNull()?.path?.toString()
            val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
            val gid = stableGalleryId(frame.rootId, "zip:$histRel")
            val info = BaseGalleryInfo(
                gid = gid,
                token = LOCAL_FOLDER_TOKEN,
                title = frame.title,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            launchIO {
                recordCurrentBrowseFolderHistory(frame.title, asGallery = true)
                LocalHistory.recordLocalFolderGallery(
                    rootId = frame.rootId,
                    relativePath = histRel,
                    title = frame.title,
                    thumbKey = coverKey,
                    pages = names.size,
                    info = info,
                )
                withUIContext {
                    navToLocalZipFolderReader(
                        zipPath = frame.path,
                        innerRel = inner,
                        imageNames = names,
                        info = info,
                        page = page,
                    )
                }
            }
            return
        }
        val coverKey = images.firstOrNull()?.path?.toString()
        val gid = stableGalleryId(frame.rootId, frame.relativePath.ifEmpty { "." })
        val info = BaseGalleryInfo(
            gid = gid,
            token = LOCAL_FOLDER_TOKEN,
            title = frame.title,
            pages = images.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${frame.rootId}\u0000${frame.relativePath.trim('/')}",
            category = 0,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(frame.title, asGallery = true)
            LocalHistory.recordLocalFolderGallery(
                rootId = frame.rootId,
                relativePath = frame.relativePath,
                title = frame.title,
                thumbKey = coverKey,
                pages = images.size,
                info = info,
            )
        }
        // Parent playlist: use gallery path as single-item context (images are pages).
        ReaderGalleryPlaylist.setFromLocalBrowse(
            rootId = frame.rootId,
            parentPath = frame.path,
            parentRelative = frame.relativePath,
            entries = entries,
        )
        navToLocalFolderReader(frame.path, info, page, images.map { it.name })
    }

    fun openArchiveReader(entry: BrowseEntry.ArchiveGallery, skipPdfPrimary: Boolean = false) {
        val frame = stack.lastOrNull()
        if (frame != null && !frame.isZipBrowse) {
            ReaderGalleryPlaylist.setFromLocalBrowse(
                rootId = frame.rootId,
                parentPath = frame.path,
                parentRelative = frame.relativePath,
                entries = entries,
            )
        }
        val path = entry.path.toString()
        launchIO {
            // Parent browse dir (not gated by file/gallery prefs) + file row.
            recordCurrentBrowseFolderHistory(entry.name)
            LocalHistory.recordLocalArchive(path, title = entry.name)
        }
        navToReader(path, skipPdfPrimary = skipPdfPrimary)
    }

    /** Regular-file MOBI/AZW/AZW3 image reader. Same gallery route as a PDF overflow. */
    fun openMobiImageReader(path: okio.Path, title: String) {
        val frame = stack.lastOrNull()
        if (frame != null && !frame.isZipBrowse) {
            ReaderGalleryPlaylist.setFromLocalBrowse(
                rootId = frame.rootId,
                parentPath = frame.path,
                parentRelative = frame.relativePath,
                entries = entries,
            )
        }
        val pathStr = path.toString()
        launchIO {
            recordCurrentBrowseFolderHistory(title)
            LocalHistory.recordLocalArchive(pathStr, title = title)
        }
        navToReader(pathStr, skipPdfPrimary = true)
    }

    fun openPdfInOtherApp(entry: BrowseEntry.ArchiveGallery, usePreferredReader: Boolean = true) {
        if (!isPdfFileName(entry.name)) return
        val path = entry.path.toString()
        launchIO {
            // Parent dir + file row (non-dir open).
            recordCurrentBrowseFolderHistory(entry.name)
            LocalHistory.recordLocalFile(path, title = entry.name)
            try {
                OpenPdfExternally.openLocal(
                    context,
                    path,
                    displayName = entry.name,
                    usePreferredReader = usePreferredReader,
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(
                        R.string.open_pdf_external_failed,
                        e.message ?: e.toString(),
                    ),
                )
            }
        }
    }

    fun openPdfReader(entry: BrowseEntry.ArchiveGallery) {
        if (!isPdfOrEbookFileName(entry.name)) return
        val frame = stack.lastOrNull()
        if (frame != null) {
            ReaderGalleryPlaylist.setFromLocalBrowse(
                rootId = frame.rootId,
                parentPath = frame.path,
                parentRelative = if (frame.isZipBrowse) {
                    ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
                } else {
                    frame.relativePath
                },
                entries = entries,
            )
        }
        val path = entry.path.toString()
        launchIO {
            recordCurrentBrowseFolderHistory(entry.name)
            val info = LocalHistory.galleryInfoForLocalArchive(path, title = entry.name)
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordLocalArchive(path, title = entry.name)
            val page = runCatching { EhDB.getReadProgress(info.gid) }.getOrDefault(0)
            try {
                OpenPdfExternally.openInternalLocal(
                    context,
                    path,
                    displayName = entry.name,
                    progressGid = info.gid,
                    startPage = page,
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(
                        R.string.pdf_reader_open_failed,
                        e.message ?: e.toString(),
                    ),
                )
            }
        }
    }

    fun openLocalHtml(path: okio.Path, incognito: Boolean) {
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            recordCurrentBrowseFolderHistory(actualName)
            LocalHistory.recordLocalFile(pathStr, title = actualName)
            try {
                OpenFileExternally.openLocalHtml(
                    context = context,
                    pathStr = pathStr,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    incognito = incognito,
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openPdfPrimary(entry: BrowseEntry.ArchiveGallery) {
        if (OpenFileExternally.shouldOpenHtmlInBrowser(entry.name)) {
            openLocalHtml(entry.path, incognito = Settings.openHtmlInIncognito.value)
            return
        }
        if (isEbookFileName(entry.name)) {
            openPdfReader(entry)
            return
        }
        when (Settings.pdfReaderMode.value) {
            PdfReaderMode.PDF -> openPdfReader(entry)
            PdfReaderMode.EXTERNAL -> openPdfInOtherApp(entry)
            else -> openArchiveReader(entry)
        }
    }

    fun openPdfSecondary(entry: BrowseEntry.ArchiveGallery) {
        when (Settings.pdfReaderMode.value) {
            PdfReaderMode.AUTO -> OpenPdfBySettings.launchOtherBuiltin(
                context,
                ReaderScreenArgs.Archive(entry.path.toString()),
            )
            PdfReaderMode.PDF, PdfReaderMode.EXTERNAL -> openArchiveReader(entry, skipPdfPrimary = true)
            else -> openPdfReader(entry)
        }
    }

    /**
     * Long-press archive (zip/rar/7z/…) → system "Open with" picker.
     * Tap still opens the in-app reader. PDF uses [openPdfInOtherApp].
     */
    fun openArchiveInOtherApp(entry: BrowseEntry.ArchiveGallery) {
        if (isPdfFileName(entry.name)) {
            openPdfInOtherApp(entry)
            return
        }
        val path = entry.path.toString()
        val name = entry.name
        launchIO {
            recordCurrentBrowseFolderHistory(name)
            LocalHistory.recordLocalFile(path, title = name)
            try {
                OpenFileExternally.openLocal(
                    context,
                    path,
                    displayName = name,
                    mimeType = mimeTypeForFileName(name),
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_open_failed) +
                        " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openArchiveSecondary(entry: BrowseEntry.ArchiveGallery) {
        search.recordOpenedResult()
        if (isPdfOrEbookFileName(entry.name)) {
            openPdfSecondary(entry)
        } else {
            openArchiveInOtherApp(entry)
        }
    }

    fun openArchive(entry: BrowseEntry.ArchiveGallery) {
        search.recordOpenedResult()
        if (isPdfOrEbookFileName(entry.name)) {
            openPdfPrimary(entry)
            return
        }
        val frame = stack.lastOrNull()
        // Nested archive inside a ZIP — stub in v1.
        if (frame?.isZipBrowse == true || ZipPaths.isZipPath(entry.path.toString())) {
            launchIO {
                snackbar(context.getString(R.string.zip_nested_archive_stub))
            }
            return
        }
        // Zip-as-dir: always enter as a virtual folder (classify via DirectoryListing).
        // Flat CBZ roots show as FolderGallery like a normal image folder.
        if (browseZipAsDir && isZipArchiveFileName(entry.name)) {
            enterZip(entry)
            return
        }
        openArchiveReader(entry)
    }

    fun openInternalDocument(path: okio.Path) {
        val frame = stack.lastOrNull()
        if (frame != null) {
            ReaderGalleryPlaylist.setFromLocalBrowse(
                rootId = frame.rootId,
                parentPath = frame.path,
                parentRelative = if (frame.isZipBrowse) {
                    ZipAsDirListing.virtualRelativeDir(frame.relativePath, frame.zipInnerRel.orEmpty())
                } else {
                    frame.relativePath
                },
                entries = entries,
            )
        }
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            recordCurrentBrowseFolderHistory(actualName)
            LocalHistory.recordLocalFile(pathStr, title = actualName)
            try {
                OpenFileExternally.playDocumentLocal(context, pathStr, actualName)
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.pdf_reader_open_failed, e.message ?: e.toString()),
                )
            }
        }
    }

    fun openExternalFile(path: okio.Path, asFile: Boolean = false, usePreferredPlayer: Boolean = true) {
        search.recordOpenedResult()
        // Always launch with the real path basename — promoted VideoFile rows use a
        // virtual `@dir` display name without extension (wrong MIME / player title).
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            // Parent dir + file/video row (non-dir open).
            recordCurrentBrowseFolderHistory(actualName)
            LocalHistory.recordLocalFile(pathStr, title = actualName)
            try {
                OpenFileExternally.openLocal(
                    context,
                    pathStr,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    asFile = asFile,
                    usePreferredPlayer = usePreferredPlayer,
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(
                        R.string.browse_open_failed,
                    ) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openListedFile(path: okio.Path) {
        search.recordOpenedResult()
        val name = ZipPaths.memberLeafName(path.toString()) ?: path.name
        if (OpenFileExternally.shouldOpenHtmlInBrowser(name)) {
            openLocalHtml(path, incognito = Settings.openHtmlInIncognito.value)
        } else if (isPdfOrEbookFileName(name)) {
            openInternalDocument(path)
        } else {
            openExternalFile(path)
        }
    }

    fun copyLocalHtmlUrl(path: okio.Path) {
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            try {
                val uri = OpenFileExternally.ensureLocalHtmlHttpUri(
                    pathStr = pathStr,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                )
                withUIContext {
                    with(context) { addTextToClipboard(uri.toString()) }
                }
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    /** In-app Media3 player. */
    fun playVideo(path: okio.Path) {
        search.recordOpenedResult()
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            recordCurrentBrowseFolderHistory(actualName)
            LocalHistory.recordLocalFile(pathStr, title = actualName)
            try {
                OpenFileExternally.playLocal(
                    context,
                    pathStr,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    playlistPaths = entries
                        .filterIsInstance<BrowseEntry.VideoFile>()
                        .map { it.path.toString() },
                )
            } catch (e: Throwable) {
                snackbar(
                    context.getString(
                        R.string.browse_open_failed,
                    ) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    /**
     * Library video folder → library Media3 toggle. Other local folders → local-files
     * toggle. Main Media3 switch covers both. Long-press uses the other player.
     */
    fun videoOpensInApp(fileName: String, longPress: Boolean): Boolean {
        val skipUnsupported = shouldSkipMedia3UnsupportedVideo(fileName)
        return if (videoFolder) {
            libraryVideoFileUsesMedia3(
                media3 = Settings.useMedia3Player.value,
                media3ForLibrary = Settings.useMedia3PlayerForLibrary.value,
                videoMode = LibraryVideoMode.Folders,
                libraryVideoFolder = true,
                longPress = longPress,
                skipUnsupported = skipUnsupported,
            )
        } else {
            localFolderVideoUsesMedia3(
                media3 = Settings.useMedia3Player.value,
                media3ForLocalFiles = Settings.useMedia3PlayerForLocalFiles.value,
                longPress = longPress,
                skipUnsupported = skipUnsupported,
            )
        }
    }

    /** Primary action: in-app when [videoOpensInApp] is on, else external. */
    fun openVideoPrimary(path: okio.Path) {
        if (videoOpensInApp(path.name, longPress = false)) playVideo(path) else openExternalFile(path)
    }

    /** Long-press: opposite of [openVideoPrimary]. */
    fun openVideoSecondary(path: okio.Path) {
        if (videoOpensInApp(path.name, longPress = true)) playVideo(path) else openExternalFile(path)
    }

    fun notSupportedAction() {
        launch { snackbar(context.getString(R.string.browse_action_not_supported)) }
    }

    fun toggleFolderGalleryFavorite(entry: BrowseEntry.FolderGallery) {
        val frame = stack.lastOrNull() ?: return
        val rel = folderGalleryRelative(entry, frame)
        BrowseFavorites.toggleLocalFolder(frame.rootId, rel, thumbKey = entry.coverPath?.toString())
    }

    fun isFolderGalleryFavorite(entry: BrowseEntry.FolderGallery): Boolean {
        val frame = stack.lastOrNull() ?: return false
        val rel = folderGalleryRelative(entry, frame)
        return BrowseFavorites.localFolderKey(frame.rootId, rel) in favoriteKeys
    }

    fun copyLocalVideoUrl(path: okio.Path) {
        val pathStr = path.toString()
        val actualName = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            try {
                val uri = OpenFileExternally.ensureLocalVideoHttpUri(
                    pathStr = pathStr,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                )
                withUIContext {
                    with(context) { addTextToClipboard(uri.toString()) }
                }
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun saveLocalFile(path: okio.Path) {
        val name = ZipPaths.memberLeafName(path.toString()) ?: path.name
        launchIO { with(context) { BrowseSaveAs.saveLocalFile(path, name) } }
    }

    fun shareLocalFile(path: okio.Path) {
        val name = ZipPaths.memberLeafName(path.toString()) ?: path.name
        launchIO { with(context) { BrowseSaveAs.shareLocalFile(path, name) } }
    }

    fun shareLocalViaHttp(block: suspend () -> HttpShareItem) {
        launchIO {
            try {
                val item = block()
                withUIContext { awaitHttpShareQr(item) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_http_share_failed) + " " +
                        (e.message ?: e.toString()),
                )
            }
        }
    }

    fun localHttpShareFile(path: okio.Path): () -> Unit {
        val pathStr = path.toString()
        val name = ZipPaths.memberLeafName(pathStr) ?: path.name
        return {
            shareLocalViaHttp {
                HttpShare.startLocalFile(context, pathStr, name, mimeTypeForFileName(name))
            }
        }
    }

    fun localHttpShareFolder(dir: okio.Path, displayName: String, relativeName: String, gallery: Boolean = false): () -> Unit {
        val leaf = relativeName.substringAfterLast('/').ifEmpty { displayName }
        // Zip-as-dir rows are not real directories; share the zip file like Open / Share.
        if (stack.lastOrNull()?.isZipBrowse == true ||
            isZipArchiveFileName(leaf) ||
            isZipArchiveFileName(dir.name)
        ) {
            return localHttpShareFile(dir)
        }
        return {
            shareLocalViaHttp {
                HttpShare.startLocalFolder(context, dir.toString(), displayName, gallery = gallery)
            }
        }
    }

    fun saveLocalFolder(dir: okio.Path, displayName: String, relativeName: String) {
        val name = relativeName.substringAfterLast('/').ifEmpty { displayName }
        launchIO { with(context) { BrowseSaveAs.saveLocalFolder(dir, name, relativeName) } }
    }

    fun localShortcut(childRelative: String, isDirectory: Boolean, label: String): FolderShortcutTarget? {
        val frame = stack.lastOrNull() ?: return null
        return FolderShortcutTarget(
            kind = FolderHomeShortcut.KIND_LOCAL,
            ownerId = frame.rootId,
            path = FolderHomeShortcut.localPath(frame, childRelative, isDirectory),
            label = label,
        )
    }

    fun localSelectKey(id: String): String {
        val frame = stack.lastOrNull()
        return "local:${frame?.rootId}:${frame?.relativePath}:${frame?.zipInnerRel}|$id"
    }

    fun localEntrySelectKey(entry: BrowseEntry): String = when (entry) {
        is BrowseEntry.Directory -> localSelectKey("d:${entry.relativeName}")
        is BrowseEntry.FolderGallery -> localSelectKey("g:${entry.relativeName}")
        is BrowseEntry.ArchiveGallery -> localSelectKey("a:${entry.path}")
        is BrowseEntry.VideoFile -> localSelectKey("v:${entry.path}")
        is BrowseEntry.RegularFile -> localSelectKey("f:${entry.path}")
    }

    fun localShareFileStart(path: okio.Path): suspend (HttpSelectionListing) -> Unit {
        val pathStr = path.toString()
        val name = ZipPaths.memberLeafName(pathStr) ?: path.name
        return { listing ->
            listing.addFile(name, network = false) { unique ->
                OpenFileExternally.localFileEntry(pathStr, unique, mimeTypeForFileName(name))
            }
        }
    }

    fun localShareFolderStart(
        dir: okio.Path,
        displayName: String,
        relativeName: String,
        gallery: Boolean = false,
    ): suspend (HttpSelectionListing) -> Unit {
        val leaf = relativeName.substringAfterLast('/').ifEmpty { displayName }
        if (stack.lastOrNull()?.isZipBrowse == true ||
            isZipArchiveFileName(leaf) ||
            isZipArchiveFileName(dir.name)
        ) {
            return localShareFileStart(dir)
        }
        return { listing ->
            val base = OpenFileExternally.localShareDirSource(dir.toString())
            val source = if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base
            listing.addFolder(displayName, source, network = false)
        }
    }

    fun localConvertStill(path: okio.Path, leaf: String): (suspend (okio.Path, com.hippo.ehviewer.image.hdr.StillExportTarget) -> Boolean)? {
        if (!isStillExportFileName(leaf)) return null
        return { dir, target ->
            exportStillToDirectory(leaf, target, dir, localSource = path) { BrowseSaveAs.stageLocalForConvert(path) }
        }
    }

    fun localSaveFileInto(path: okio.Path): suspend (okio.Path) -> Boolean {
        val name = ZipPaths.memberLeafName(path.toString()) ?: path.name
        return { dir -> BrowseSaveAs.saveLocalFileInto(dir, path, name) }
    }

    fun localSaveFolderInto(dirPath: okio.Path, displayName: String, relativeName: String): suspend (okio.Path) -> Boolean = { dest -> BrowseSaveAs.saveLocalFolderInto(dest, dirPath, displayName, relativeName) }

    /** Same history rows as tapping this gallery open. */
    suspend fun rememberOpenedFolderGallery(entry: BrowseEntry.FolderGallery) {
        val frame = stack.lastOrNull() ?: return
        if (frame.isZipBrowse) {
            val inner = entry.relativeName.replace('\\', '/').trim('/')
            val names = localZipGalleryNames(frame, frame.relativePath, inner, frame.path.toPath())
            if (names.isEmpty()) return
            val coverKey = entry.coverPath?.toString()
            val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
            val info = BaseGalleryInfo(
                gid = stableGalleryId(frame.rootId, "zip:$histRel"),
                token = LOCAL_FOLDER_TOKEN,
                title = entry.name,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
            LocalHistory.recordLocalFolderGallery(frame.rootId, histRel, entry.name, coverKey, names.size, info)
            return
        }
        if (browseZipAsDir && isZipAsDirFolderGallery(entry)) {
            val zipSeg = ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name)
                ?: ZipPaths.parse(entry.path.toString())?.first?.toPath()?.name
                ?: ZipPaths.parse(entry.coverPath?.toString().orEmpty())?.first?.toPath()?.name
                ?: entry.path.name
            val inner = ZipAsDirListing.zipInnerPrefix(entry.relativeName)
            val zipRel = when {
                frame.relativePath.isEmpty() -> zipSeg
                else -> "${frame.relativePath.trimEnd('/')}/$zipSeg"
            }
            val zipPath = when {
                ZipPaths.parse(entry.path.toString()) != null -> ZipPaths.parse(entry.path.toString())!!.first
                isZipArchiveFileName(entry.path.name) -> entry.path.toString()
                else -> (frame.path.toPath() / zipSeg).toString()
            }
            val names = localZipGalleryNames(frame, zipRel, inner, zipPath.toPath())
            if (names.isEmpty()) return
            val coverKey = entry.coverPath?.toString()
            val histRel = ZipAsDirListing.historyGalleryRelative(zipRel, inner)
            val info = BaseGalleryInfo(
                gid = stableGalleryId(frame.rootId, "zip:$histRel"),
                token = LOCAL_FOLDER_TOKEN,
                title = entry.name,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
            LocalHistory.recordLocalFolderGallery(frame.rootId, histRel, entry.name, coverKey, names.size, info)
            return
        }
        val rel = folderGalleryRelative(entry, frame)
        val coverKey = entry.coverPath?.toString()
        val info = BaseGalleryInfo(
            gid = stableGalleryId(frame.rootId, rel.ifEmpty { "." }),
            token = LOCAL_FOLDER_TOKEN,
            title = entry.name,
            pages = if (entry.pageCountCapped) 0 else entry.pageCount,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${frame.rootId}\u0000${rel.trim('/')}",
            category = 0,
        )
        recordCurrentBrowseFolderHistory(entry.name, asGallery = true)
        LocalHistory.recordLocalFolderGallery(
            frame.rootId,
            rel,
            entry.name,
            coverKey,
            if (entry.pageCountCapped) 0 else entry.pageCount,
            info,
        )
    }

    suspend fun rememberOpenedLocalImage(file: BrowseEntry.RegularFile) {
        val frame = stack.lastOrNull() ?: return
        val rel = file.name.replace('\\', '/').trim('/')
        val fileName = FolderSearch.baseName(rel).ifEmpty { file.path.name }
        if (!isImageFileName(fileName)) return
        val parentRel = FolderSearch.parentRelative(rel)
        val inListing = parentRel.isEmpty() && folderImages.any { it.path == file.path }
        if (!inListing) {
            if (frame.isZipBrowse) {
                val inner = ZipAsDirListing.joinPrefix(frame.zipInnerRel.orEmpty(), parentRel)
                val names = localZipGalleryNames(frame, frame.relativePath, inner, frame.path.toPath()).ifEmpty {
                    withLocalZipCentralDirectory(frame.path.toPath()) { cd ->
                        ZipAsDirListing.directImageNames(cd, inner)
                    }.orEmpty()
                }
                if (names.isEmpty()) return
                val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
                val coverKey = ZipPaths.encodePath(frame.path, ZipAsDirListing.joinPrefix(inner, names.first())).toString()
                val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { frame.title }
                val info = BaseGalleryInfo(
                    gid = stableGalleryId(frame.rootId, "zip:$histRel"),
                    token = LOCAL_FOLDER_TOKEN,
                    title = galleryTitle,
                    pages = names.size,
                    favoriteSlot = NOT_FAVORITED,
                    rating = -1f,
                    thumbKey = coverKey,
                    uploader = "${frame.rootId}\u0000$histRel",
                    category = 0,
                )
                recordCurrentBrowseFolderHistory(galleryTitle, asGallery = true)
                LocalHistory.recordLocalFolderGallery(frame.rootId, histRel, galleryTitle, coverKey, names.size, info)
                return
            }
            val galleryRel = when {
                parentRel.isEmpty() -> frame.relativePath
                frame.relativePath.isEmpty() -> parentRel
                else -> "${frame.relativePath.trimEnd('/')}/$parentRel"
            }
            val parentPath = file.path.parent ?: frame.path.toPath().resolveRelative(parentRel)
            val names = localPhotoGridNames(frame, galleryRel)
                ?: parentPath.listBrowseChildrenRaw()
                    .filter { !it.isDirectory && isImageFileName(it.name) }
                    .map { it.name }
                    .sortedWith { a, b -> naturalCompare(a, b) }
            if (names.isEmpty()) return
            val coverKey = (parentPath / names.first()).toString()
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { frame.title }
            val info = BaseGalleryInfo(
                gid = stableGalleryId(frame.rootId, galleryRel.ifEmpty { "." }),
                token = LOCAL_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000${galleryRel.trim('/')}",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(galleryTitle, asGallery = true)
            LocalHistory.recordLocalFolderGallery(frame.rootId, galleryRel, galleryTitle, coverKey, names.size, info)
            return
        }
        val images = if (photoGrid) photoGridImages else folderImages
        if (frame.isZipBrowse) {
            val inner = frame.zipInnerRel.orEmpty()
            val names = images.map { it.name }
            val coverKey = images.firstOrNull()?.path?.toString()
            val histRel = ZipAsDirListing.historyGalleryRelative(frame.relativePath, inner)
            val info = BaseGalleryInfo(
                gid = stableGalleryId(frame.rootId, "zip:$histRel"),
                token = LOCAL_FOLDER_TOKEN,
                title = frame.title,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${frame.rootId}\u0000$histRel",
                category = 0,
            )
            recordCurrentBrowseFolderHistory(frame.title, asGallery = true)
            LocalHistory.recordLocalFolderGallery(frame.rootId, histRel, frame.title, coverKey, names.size, info)
            return
        }
        val coverKey = images.firstOrNull()?.path?.toString()
        val info = BaseGalleryInfo(
            gid = stableGalleryId(frame.rootId, frame.relativePath.ifEmpty { "." }),
            token = LOCAL_FOLDER_TOKEN,
            title = frame.title,
            pages = images.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${frame.rootId}\u0000${frame.relativePath.trim('/')}",
            category = 0,
        )
        recordCurrentBrowseFolderHistory(frame.title, asGallery = true)
        LocalHistory.recordLocalFolderGallery(frame.rootId, frame.relativePath, frame.title, coverKey, images.size, info)
    }

    fun recordDirectoryOpened(dir: BrowseEntry.Directory) {
        val next = childStack(dir.name, dir.path, dir.relativeName)?.lastOrNull() ?: return
        launchIO {
            val histRel = if (next.isZipBrowse) {
                ZipAsDirListing.virtualRelativeDir(next.relativePath, next.zipInnerRel.orEmpty())
            } else {
                next.relativePath
            }
            LocalHistory.recordLocalBrowseFolder(next.rootId, histRel, next.title, dir.coverPath?.toString())
        }
    }

    fun recordFileOpened(path: okio.Path) {
        val pathStr = path.toString()
        val name = ZipPaths.memberLeafName(pathStr) ?: path.name
        launchIO {
            val image = entries.filterIsInstance<BrowseEntry.RegularFile>().firstOrNull { it.path == path }
            if (image != null && isImageFileName(name)) {
                rememberOpenedLocalImage(image)
            } else {
                recordCurrentBrowseFolderHistory(name)
                LocalHistory.recordLocalFile(pathStr, title = name)
            }
        }
    }

    fun recordArchiveOpened(entry: BrowseEntry.ArchiveGallery) {
        val path = entry.path.toString()
        val name = entry.name
        launchIO {
            val frame = stack.lastOrNull()
            if (isPdfOrEbookFileName(name)) {
                val externalPdf = isPdfFileName(name) &&
                    !isEbookFileName(name) &&
                    Settings.pdfReaderMode.value == PdfReaderMode.EXTERNAL
                if (OpenFileExternally.shouldOpenHtmlInBrowser(name) || externalPdf) {
                    recordCurrentBrowseFolderHistory(name)
                    LocalHistory.recordLocalFile(path, title = name)
                } else {
                    recordCurrentBrowseFolderHistory(name)
                    if (isEbookFileName(name) ||
                        (isPdfFileName(name) && Settings.pdfReaderMode.value == PdfReaderMode.PDF)
                    ) {
                        val info = LocalHistory.galleryInfoForLocalArchive(path, title = name)
                        LocalHistory.ensureGalleryForProgress(info)
                    }
                    LocalHistory.recordLocalArchive(path, title = name)
                }
                return@launchIO
            }
            if (frame?.isZipBrowse == true || ZipPaths.isZipPath(path)) return@launchIO
            if (browseZipAsDir && isZipArchiveFileName(name)) {
                val zipRel = frame?.let { folderArchiveRelative(entry, it) } ?: name
                LocalHistory.recordLocalBrowseFolder(
                    rootId = frame?.rootId ?: return@launchIO,
                    relativePath = zipRel,
                    title = name,
                )
                return@launchIO
            }
            recordCurrentBrowseFolderHistory(name)
            LocalHistory.recordLocalArchive(path, title = name)
        }
    }

    fun localRemovalSource(path: okio.Path, relative: String, gallery: Boolean): TransferLocation = TransferLocation(
        ExplorerWindows.Kind.Local,
        0L,
        com.hippo.ehviewer.library.localFolderRemovalPath(path.toString(), relative, stack.lastOrNull()?.zipInnerRel, gallery, browseZipAsDir),
    )

    fun dirOverflow(dir: BrowseEntry.Directory) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Common,
        favorited = isDirFavorite(dir),
        onFavorite = { toggleDirFavorite(dir) },
        onSaveAs = { saveLocalFolder(dir.path, dir.name, dir.relativeName) },
        onShareViaHttp = localHttpShareFolder(dir.path, dir.name, dir.relativeName),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(
                    dir.relativeName,
                    isDirectory = true,
                    virtual = dir.virtual,
                ),
            )
        },
        onOpenInNewTab = { openLocalFolderInNewTab(dir.name, dir.path, dir.relativeName) },
        onSaveToPaths = { saveLocalFolderToPaths(dir.name, dir.path, dir.relativeName) },
        shortcut = localShortcut(dir.relativeName, true, dir.name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordDirectoryOpened(dir) },
    ).selectable(
        localSelectKey("d:${dir.relativeName}"),
        dir.name,
        isFolder = true,
        shareHttp = localShareFolderStart(dir.path, dir.name, dir.relativeName),
        saveInto = localSaveFolderInto(dir.path, dir.name, dir.relativeName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Local, 0L, dir.path.toString()),
        removalSource = localRemovalSource(dir.path, dir.relativeName, gallery = false),
        listLine = BrowseListLine(
            typeLabel = browseZipAsDirTypeLabel(dir.relativeName, dir.name) ?: "Dir",
            sizeBytes = dir.size,
            lastModifiedMs = dir.lastModifiedMs,
        ),
    ).manualHideable(folderId, dir.relativeName, manualHiddenKeys)

    fun folderGalleryOverflow(entry: BrowseEntry.FolderGallery) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Gallery,
        galleryImageNames = entry.imageFileNames.takeIf { it.isNotEmpty() },
        favorited = isFolderGalleryFavorite(entry),
        onFavorite = { toggleFolderGalleryFavorite(entry) },
        onRead = { openFolderGallery(entry) },
        onPhotoGrid = { openFolderGalleryPhotoGrid(entry) },
        onSaveAs = { saveLocalFolder(entry.path, entry.name, entry.relativeName) },
        onShareViaHttp = localHttpShareFolder(entry.path, entry.name, entry.relativeName, gallery = true),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(
                    folderGalleryOpenRelative(entry),
                    isDirectory = true,
                    virtual = entry.virtual,
                ),
            )
        },
        onOpenInNewTab = { openLocalFolderInNewTab(entry.name, entry.path, entry.relativeName) },
        onSaveToPaths = { saveLocalFolderToPaths(entry.name, entry.path, entry.relativeName) },
        shortcut = localShortcut(entry.relativeName, true, entry.name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { launchIO { rememberOpenedFolderGallery(entry) } },
    ).selectable(
        localSelectKey("g:${entry.relativeName}"),
        entry.name,
        isFolder = true,
        shareHttp = localShareFolderStart(entry.path, entry.name, entry.relativeName, gallery = true),
        saveInto = localSaveFolderInto(entry.path, entry.name, entry.relativeName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Local, 0L, entry.path.toString()),
        removalSource = localRemovalSource(entry.path, entry.relativeName, gallery = true),
        listLine = BrowseListLine(
            typeLabel = browseZipAsDirTypeLabel(entry.relativeName, entry.name) ?: "Folder",
            sizeBytes = entry.size,
            pageCount = if (showGalleryPages) entry.pageCount else 0,
            pageCountCapped = showGalleryPages && entry.pageCountCapped,
            lastModifiedMs = entry.lastModifiedMs,
            progressGid = folderEntryProgressGid(entry),
        ),
    ).manualHideable(folderId, entry.relativeName, manualHiddenKeys)

    fun archiveOverflow(entry: BrowseEntry.ArchiveGallery) = (
        if (isPdfOrEbookFileName(entry.name)) {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Pdf,
                onRead = { openArchiveReader(entry, skipPdfPrimary = true) },
                onPlay = { openPdfReader(entry) },
                onExternalPlayer = {
                    if (isPdfFileName(entry.name)) {
                        openPdfInOtherApp(entry)
                    } else {
                        openArchiveInOtherApp(entry)
                    }
                },
                onOpenWith = {
                    if (isPdfFileName(entry.name)) {
                        openPdfInOtherApp(entry, usePreferredReader = false)
                    } else {
                        openArchiveInOtherApp(entry)
                    }
                },
                onSaveAs = { saveLocalFile(entry.path) },
                onShare = { shareLocalFile(entry.path) },
                onShareViaHttp = localHttpShareFile(entry.path),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(entry.name, isDirectory = false))
                },
                shortcut = localShortcut(entry.name, false, entry.name),
                onUnsupported = { notSupportedAction() },
            )
        } else {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Gallery,
                onRead = { openArchive(entry) },
                onOpenWith = { openArchiveInOtherApp(entry) },
                onSaveAs = { saveLocalFile(entry.path) },
                onShare = { shareLocalFile(entry.path) },
                onShareViaHttp = localHttpShareFile(entry.path),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(entry.name, isDirectory = false))
                },
                shortcut = localShortcut(entry.name, false, entry.name),
                onUnsupported = { notSupportedAction() },
            )
        }
        ).selectable(
        localSelectKey("a:${entry.path}"),
        entry.name,
        shareHttp = localShareFileStart(entry.path),
        saveInto = localSaveFileInto(entry.path),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Local, 0L, entry.path.toString()),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(entry.name),
            sizeBytes = entry.size,
            pageCount = if (showGalleryPages) entry.pageCount else 0,
            lastModifiedMs = entry.lastModifiedMs,
        ),
    ).copy(recordOpen = { recordArchiveOpened(entry) }).manualHideable(folderId, entry.name, manualHiddenKeys)

    fun videoOverflow(
        path: okio.Path,
        relativeName: String = localOpenFolderRelative(path),
        virtual: Boolean = false,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Video,
        onPlay = { playVideo(path) },
        onExternalPlayer = { openExternalFile(path) },
        onCopyUrl = { copyLocalVideoUrl(path) },
        onOpenWith = { openExternalFile(path, usePreferredPlayer = false) },
        onSaveAs = { saveLocalFile(path) },
        onShare = { shareLocalFile(path) },
        onShareViaHttp = localHttpShareFile(path),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(
                    relativeName,
                    isDirectory = false,
                    virtual = virtual,
                ),
            )
        },
        shortcut = localShortcut(relativeName, false, path.name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordFileOpened(path) },
    ).selectable(
        localSelectKey("v:$path"),
        path.name,
        shareHttp = localShareFileStart(path),
        saveInto = localSaveFileInto(path),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Local, 0L, path.toString()),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(path.name),
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, relativeName, manualHiddenKeys)

    fun fileOverflow(
        path: okio.Path,
        relativeName: String = path.name,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ): BrowseOverflowActions {
        val leaf = ZipPaths.memberLeafName(path.toString()) ?: path.name
        return (
            if (isHtmlFileName(leaf)) {
                BrowseOverflowActions(
                    kind = BrowseOverflowKind.Webpage,
                    onOpenInBrowser = { openLocalHtml(path, incognito = false) },
                    onOpenIncognito = { openLocalHtml(path, incognito = true) },
                    onPlay = { openInternalDocument(path) },
                    onCopyUrl = { copyLocalHtmlUrl(path) },
                    onOpenWith = { openExternalFile(path, asFile = true) },
                    onSaveAs = { saveLocalFile(path) },
                    onShare = { shareLocalFile(path) },
                    onShareViaHttp = localHttpShareFile(path),
                    onOpenFolder = {
                        openBrowseFolder(FolderSearch.openFolderTarget(relativeName, isDirectory = false))
                    },
                    shortcut = localShortcut(relativeName, false, leaf),
                    onUnsupported = { notSupportedAction() },
                )
            } else if (isPdfOrEbookFileName(leaf)) {
                BrowseOverflowActions(
                    kind = BrowseOverflowKind.Pdf,
                    onRead = if (isMobiContainerFileName(leaf)) {
                        { openMobiImageReader(path, leaf) }
                    } else {
                        null
                    },
                    onPlay = { openInternalDocument(path) },
                    onExternalPlayer = {
                        if (isPdfFileName(leaf)) {
                            launchIO {
                                recordCurrentBrowseFolderHistory(leaf)
                                LocalHistory.recordLocalFile(path.toString(), title = leaf)
                                try {
                                    OpenPdfExternally.openLocal(
                                        context,
                                        path.toString(),
                                        displayName = leaf,
                                    )
                                } catch (e: Throwable) {
                                    snackbar(
                                        context.getString(
                                            R.string.open_pdf_external_failed,
                                            e.message ?: e.toString(),
                                        ),
                                    )
                                }
                            }
                        } else {
                            openExternalFile(path)
                        }
                    },
                    onOpenWith = { openExternalFile(path, asFile = true) },
                    onSaveAs = { saveLocalFile(path) },
                    onShare = { shareLocalFile(path) },
                    onShareViaHttp = localHttpShareFile(path),
                    onOpenFolder = {
                        openBrowseFolder(FolderSearch.openFolderTarget(relativeName, isDirectory = false))
                    },
                    shortcut = localShortcut(relativeName, false, leaf),
                    onUnsupported = { notSupportedAction() },
                )
            } else {
                BrowseOverflowActions(
                    kind = BrowseOverflowKind.Common,
                    onOpenWith = { openExternalFile(path, asFile = true) },
                    onSaveAs = { saveLocalFile(path) },
                    onShare = { shareLocalFile(path) },
                    onShareViaHttp = localHttpShareFile(path),
                    onConvert = if (isStillExportFileName(leaf)) {
                        { target -> with(context) { convertLocalStill(path, leaf, target) } }
                    } else {
                        null
                    },
                    onOpenFolder = {
                        openBrowseFolder(FolderSearch.openFolderTarget(relativeName, isDirectory = false))
                    },
                    shortcut = localShortcut(relativeName, false, leaf),
                    onUnsupported = { notSupportedAction() },
                )
            }
            ).selectable(
            localSelectKey("f:$path"),
            leaf,
            shareHttp = localShareFileStart(path),
            convertStill = localConvertStill(path, leaf),
            saveInto = localSaveFileInto(path),
            uploadSource = TransferLocation(ExplorerWindows.Kind.Local, 0L, path.toString()),
            listLine = BrowseListLine(
                typeLabel = browseFileExtensionLabel(leaf),
                sizeBytes = sizeBytes,
                lastModifiedMs = lastModifiedMs,
            ),
        ).copy(recordOpen = { recordFileOpened(path) }).manualHideable(folderId, relativeName, manualHiddenKeys)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth()) {
                TopAppBar(
                    title = {
                        if (search.active) {
                            BrowseTopBarSearchField(state = search, hint = searchHint)
                        } else {
                            BrowseTopBarFolderTitle(title, onClick = scrollToTop::scroll)
                        }
                    },
                    windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top),
                    colors = adaptiveTopAppBarColors(),
                    navigationIcon = {
                        IconButton(onClick = { onTopBarBack() }, shapes = IconButtonDefaults.shapes()) {
                            FolderSelectNavIcon(folderSelect.selecting)
                        }
                    },
                    actions = {
                        BrowseTopBarSearchAction(
                            state = search,
                            onBeforeClose = { focusManager.clearFocus() },
                        )
                        BrowseViewModeMenu(
                            folder = if (virtual.isVirtual) null else folderId,
                            virtualGalleriesFolder = folderId,
                            hideContentModes = virtual.hideContentModes,
                            tempContentMode = effectiveContentMode.takeIf { !virtual.isVirtual && it != contentMode },
                            ephemeralSort = if (photoGrid) gridSort.mode else null,
                            ephemeralAscending = gridSort.ascending,
                            onEphemeralSort = if (photoGrid) gridSort.onSelect else null,
                            ephemeralUseList = if (photoGrid) gridSort.useList else null,
                            onEphemeralLayout = if (photoGrid) gridSort.onUseList else null,
                        )
                        IconButton(
                            onClick = {
                                launch {
                                    refreshing = true
                                    try {
                                        reload(force = true)
                                    } finally {
                                        MediaStoreWatch.resumeAfterManualRefresh()
                                        refreshing = false
                                    }
                                }
                            },
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.library_rescan))
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
                BrowseFolderSearchHistory(search)
            }
        },
        floatingActionButton = {
            // Compact phones without persistent main nav: shortcut FAB.
            // Tablets (rail) and Settings → Keep main navigation: re-tap tab instead.
            // Settings → Hide Back-to FAB: hide and map top-bar back to the same jump.
            // Visibility follows enterAlways top-bar scroll (same collapsedFraction).
            if (LocalShowNavShortcutFab.current && !hideBackToFab) {
                AnimatedVisibility(
                    modifier = Modifier.padding(bottom = LocalSnackBarFabPadding.current.value),
                    visible = showScrollFab,
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut(),
                ) {
                    when {
                        fromHistory -> ExtendedFloatingActionButton(
                            onClick = { jumpBackToOrigin() },
                            icon = {
                                Icon(Icons.Default.History, contentDescription = null)
                            },
                            text = { Text(stringResource(R.string.back_to_history)) },
                        )
                        fromLibrary || fromSidePanel -> ExtendedFloatingActionButton(
                            onClick = { jumpBackToOrigin() },
                            icon = {
                                Icon(Icons.AutoMirrored.Filled.LibraryBooks, contentDescription = null)
                            },
                            text = { Text(stringResource(R.string.back_to_library)) },
                        )
                        else -> ExtendedFloatingActionButton(
                            onClick = { jumpBackToOrigin() },
                            icon = {
                                Icon(Icons.Default.Explore, contentDescription = null)
                            },
                            text = { Text(stringResource(R.string.back_to_browse)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        CompositionLocalProvider(LocalSquareGridModeOverride provides effectiveSquareGridMode) {
            PullToRefreshBox(
                isRefreshing = refreshing || loading,
                onRefresh = {
                    launch {
                        refreshing = true
                        try {
                            reload(force = true)
                        } finally {
                            MediaStoreWatch.resumeAfterManualRefresh()
                            refreshing = false
                        }
                    }
                },
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .browseSearchClearFocusOnInteract(search)
                    .then(scrollToTop.fadeModifier()),
            ) {
                when {
                    stack.isEmpty() -> {
                        // Should open from Browse with a pre-selected root; show fallback if not
                        if (roots.isEmpty()) {
                            BrowseEmptyHint(stringResource(R.string.folder_no_roots))
                        } else {
                            val rootGridState = rememberLazyGridState()
                            scrollToTop.Attach(rootGridState)
                            FastScrollLazyVerticalGrid(
                                columns = GalleryGridDefaults.listColumns(),
                                state = rootGridState,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(roots, key = { it.id }) { root ->
                                    BrowseDirectoryRow(
                                        name = root.displayName,
                                        onClick = { enterRoot(root) },
                                    )
                                }
                            }
                        }
                    }
                    loading && (displayEntries.isEmpty() || listedPath != currentPath) -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularWavyProgressIndicator()
                        }
                    }
                    error != null && displayEntries.isEmpty() -> {
                        BrowseEmptyHint(error!!)
                    }
                    displayEntries.isEmpty() && searchHits.isEmpty() && !searching -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    filteredEntries.isEmpty() && searchHits.isEmpty() && !searching &&
                        search.submittedKeyword.isEmpty() -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    else -> {
                        // List only composes when this path's entries are ready. State is keyed by
                        // path+layout so parent/child never share one LazyList scroll index.
                        val pathKey = (listedPath ?: currentPath!!) + when {
                            photoGrid -> "#pg"
                            videoFolder -> "#vf"
                            else -> ""
                        }
                        val favoritesOnTop by Settings.browseFavoritesOnTop.collectAsState()
                        val virtualGalleryOnTop by Settings.browseVirtualGalleryOnTop.collectAsState()
                        val browseSortModePref by Settings.browseSortMode.collectAsState()
                        val browseSortMode = BrowseSortMode.fromPref(browseSortModePref)
                        val browseSortAscending by Settings.browseSortAscending.collectAsState()
                        val sections = filteredEntries.toBrowseSections(effectiveContentMode)
                        // Folder listing follows the folder-view Name/Date/Size setting.
                        val dirsRaw = sections.directories
                            .filterIsInstance<BrowseEntry.Directory>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                                virtualOnTop = virtualGalleryOnTop,
                                isVirtual = { it.virtual },
                            )
                        val dirs = if (favoritesOnTop) {
                            val (fav, rest) = dirsRaw.partition { isDirFavorite(it) }
                            fav + rest
                        } else {
                            dirsRaw
                        }
                        val currentGalleryRel = stack.lastOrNull()?.zipInnerRel
                            ?.let(ZipAsDirListing::normalizePrefix)
                            .orEmpty()
                        val galleries = sections.galleries.sortedForBrowseFolderUi(
                            browseSortMode,
                            browseSortAscending,
                            nameOf = { it.name },
                            dateOf = { it.lastModifiedMs },
                            sizeOf = { it.size },
                            virtualOnTop = virtualGalleryOnTop,
                            isVirtual = { it.virtual },
                            pinToFront = { it is BrowseEntry.FolderGallery && it.relativeName == currentGalleryRel },
                        )
                        val videos = sections.videos
                            .filterIsInstance<BrowseEntry.VideoFile>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                                virtualOnTop = virtualGalleryOnTop,
                                isVirtual = { it.virtual },
                            )
                        val documents = sections.documents.sortedForBrowseFolderUi(
                            browseSortMode,
                            browseSortAscending,
                            nameOf = { it.name },
                            dateOf = { it.lastModifiedMs },
                            sizeOf = { it.size },
                        )
                        val files = sections.files
                            .filterIsInstance<BrowseEntry.RegularFile>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                            )
                        // In-memory only; resets when path/layout key changes. No prefs.
                        val animateItems by Settings.animateItems.collectAsState()
                        val browseRecentOpen by Settings.browseRecentOpen.collectAsState()
                        val browseRecentExpanded by Settings.browseRecentExpanded.collectAsState()
                        val (recentPreviewExpanded, setRecentPreviewExpanded) = rememberRecentStripExpanded(
                            pathKey,
                            browseRecentExpanded,
                        )
                        val recentGridColumns = GalleryGridDefaults.columnCount()
                        val recentListColumns = GalleryGridDefaults.listColumnCount()
                        val historyTimeByGid = rememberHistoryTimeByGid()
                        val recentFrame = stack.lastOrNull()
                        val recentEntries = remember(
                            dirs,
                            galleries,
                            documents,
                            videos,
                            files,
                            historyTimeByGid,
                            recentFrame?.rootId,
                            recentFrame?.relativePath,
                            recentFrame?.zipInnerRel,
                            browseZipAsDir,
                        ) {
                            val frame = recentFrame ?: return@remember emptyList()
                            val ctx = LocalBrowseRecentContext(
                                rootId = frame.rootId,
                                relativePath = frame.relativePath,
                                zipInnerRel = frame.zipInnerRel,
                                zipAsDir = browseZipAsDir,
                            )
                            recentBrowseEntries(
                                buildList {
                                    addAll(dirs)
                                    addAll(galleries)
                                    addAll(documents)
                                    addAll(videos)
                                    addAll(files)
                                },
                                historyTimeByGid.orEmpty(),
                                gidsOf = { localBrowseHistoryGids(it, ctx) },
                                nameOf = { it.name },
                            )
                        }
                        fun picksFor(entries: List<BrowseEntry>): List<FolderPick> = entries.mapNotNull { entry ->
                            when (entry) {
                                is BrowseEntry.Directory -> dirOverflow(entry).toPick()
                                is BrowseEntry.FolderGallery -> folderGalleryOverflow(entry).toPick()
                                is BrowseEntry.ArchiveGallery -> archiveOverflow(entry).toPick()
                                is BrowseEntry.VideoFile -> videoOverflow(
                                    entry.path,
                                    virtual = entry.virtual,
                                    sizeBytes = entry.size,
                                    lastModifiedMs = entry.lastModifiedMs,
                                ).toPick()
                                is BrowseEntry.RegularFile -> fileOverflow(
                                    entry.path,
                                    entry.name,
                                    sizeBytes = entry.size,
                                    lastModifiedMs = entry.lastModifiedMs,
                                ).toPick()
                            }
                        }
                        SideEffect {
                            folderSelect.sectionKeys = mapOf(
                                BrowseFolderSection.Directories to dirs.map { localSelectKey("d:${it.relativeName}") },
                                BrowseFolderSection.Galleries to galleries.map { localEntrySelectKey(it) },
                                BrowseFolderSection.Documents to documents.map { localEntrySelectKey(it) },
                                BrowseFolderSection.Videos to videos.map { localSelectKey("v:${it.path}") },
                                BrowseFolderSection.Files to files.map { localSelectKey("f:${it.path}") },
                                BrowseFolderSection.Recent to recentEntries.map { localEntrySelectKey(it) },
                                BrowseFolderSection.Search to searchHits.map { localEntrySelectKey(it) },
                            )
                            folderSelect.sectionSelect = mapOf(
                                BrowseFolderSection.Directories to { picksFor(dirs) },
                                BrowseFolderSection.Galleries to { picksFor(galleries) },
                                BrowseFolderSection.Documents to { picksFor(documents) },
                                BrowseFolderSection.Videos to { picksFor(videos) },
                                BrowseFolderSection.Files to { picksFor(files) },
                                BrowseFolderSection.Search to { picksFor(searchHits) },
                            )
                        }
                        val (collapsedSections, toggleSection, setSectionCollapsed) = rememberBrowseSectionCollapse(pathKey)
                        val recentCollapsedNow = rememberUpdatedState(BrowseFolderSection.Recent in collapsedSections)
                        val setRecentCollapsedNow = rememberUpdatedState(setSectionCollapsed)
                        val recentExpandedNow = rememberUpdatedState(recentPreviewExpanded)
                        val setRecentExpandedNow = rememberUpdatedState(setRecentPreviewExpanded)
                        fun searchHitKey(entry: BrowseEntry): String = when (entry) {
                            is BrowseEntry.Directory -> "d-${entry.path}|${entry.relativeName}"
                            is BrowseEntry.FolderGallery -> "g-${entry.path}|${entry.relativeName}"
                            is BrowseEntry.ArchiveGallery -> "a-${entry.path}"
                            is BrowseEntry.VideoFile -> "v-${entry.path}"
                            is BrowseEntry.RegularFile -> "f-${entry.path}"
                        }
                        val renderBrowseRow: @Composable (BrowseEntry, Boolean, Boolean, Modifier) -> Unit = { entry, grid, fromSearch, itemMod ->
                            when (entry) {
                                is BrowseEntry.Directory -> if (grid) {
                                    BrowseDirectoryGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        onClick = { enterDir(entry, fromSearch = fromSearch) },
                                        onLongClick = { openLocalFolderInNewTab(entry.name, entry.path, entry.relativeName, switchTo = true) },
                                        showFavoriteStar = isDirFavorite(entry),
                                        cover = entry.coverPath?.let { directoryBrowseCover(it) },
                                        showFolderThumb = browseFolderThumbs,
                                        overflow = dirOverflow(entry),
                                    )
                                } else {
                                    BrowseDirectoryRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        onClick = { enterDir(entry, fromSearch = fromSearch) },
                                        onLongClick = { openLocalFolderInNewTab(entry.name, entry.path, entry.relativeName, switchTo = true) },
                                        cover = entry.coverPath?.let { directoryBrowseCover(it) },
                                        showFolderThumb = browseFolderThumbs,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        sizeBytes = entry.size,
                                        typeLabel = browseZipAsDirTypeLabel(
                                            entry.relativeName,
                                            entry.name,
                                        ) ?: "Dir",
                                        overflow = dirOverflow(entry),
                                        showFavoriteStar = isDirFavorite(entry),
                                    )
                                }
                                is BrowseEntry.FolderGallery -> if (grid) {
                                    BrowseFolderGalleryGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        pageCount = entry.pageCount,
                                        pageCountCapped = entry.pageCountCapped,
                                        cover = entry.coverPath?.let { BrowseCover.Local(it) },
                                        progressGid = folderEntryProgressGid(entry),
                                        showPages = showGalleryPages,
                                        onClick = { openFolderGalleryPrimary(entry) },
                                        onLongClick = { openFolderGallerySecondary(entry) },
                                        overflow = folderGalleryOverflow(entry),
                                    )
                                } else {
                                    BrowseFolderGalleryRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        pageCount = entry.pageCount,
                                        pageCountCapped = entry.pageCountCapped,
                                        cover = entry.coverPath?.let { BrowseCover.Local(it) },
                                        progressGid = folderEntryProgressGid(entry),
                                        showPages = showGalleryPages,
                                        onClick = { openFolderGalleryPrimary(entry) },
                                        onLongClick = { openFolderGallerySecondary(entry) },
                                        lastModifiedMs = entry.lastModifiedMs,
                                        sizeBytes = entry.size,
                                        typeLabel = browseZipAsDirTypeLabel(
                                            entry.relativeName,
                                            entry.name,
                                        ) ?: "Folder",
                                        overflow = folderGalleryOverflow(entry),
                                    )
                                }
                                is BrowseEntry.ArchiveGallery -> if (grid) {
                                    BrowseArchiveGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        cover = BrowseCover.LocalArchive(entry.path),
                                        onClick = { openArchive(entry) },
                                        onLongClick = { openArchiveSecondary(entry) },
                                        pageCount = entry.pageCount,
                                        showPages = showGalleryPages,
                                        overflow = archiveOverflow(entry),
                                    )
                                } else {
                                    BrowseArchiveGalleryRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        cover = BrowseCover.LocalArchive(entry.path),
                                        onClick = { openArchive(entry) },
                                        onLongClick = { openArchiveSecondary(entry) },
                                        fileName = entry.name,
                                        sizeBytes = entry.size,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        pageCount = entry.pageCount,
                                        showPages = showGalleryPages,
                                        overflow = archiveOverflow(entry),
                                    )
                                }
                                is BrowseEntry.VideoFile -> if (grid) {
                                    BrowseVideoGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        thumbnailSource = VideoThumbnailSource.Local(
                                            path = entry.path.toString(),
                                            knownSizeBytes = entry.size,
                                        ),
                                        onClick = { openVideoPrimary(entry.path) },
                                        onLongClick = { openVideoSecondary(entry.path) },
                                        overflow = videoOverflow(
                                            entry.path,
                                            virtual = entry.virtual,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                        ),
                                    )
                                } else {
                                    BrowseVideoRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        thumbnailSource = VideoThumbnailSource.Local(
                                            path = entry.path.toString(),
                                            knownSizeBytes = entry.size,
                                        ),
                                        onClick = { openVideoPrimary(entry.path) },
                                        onLongClick = { openVideoSecondary(entry.path) },
                                        fileName = entry.name,
                                        sizeBytes = entry.size,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        overflow = videoOverflow(
                                            entry.path,
                                            virtual = entry.virtual,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                        ),
                                    )
                                }
                                is BrowseEntry.RegularFile -> {
                                    val isImage = isImageFileName(entry.name.substringAfterLast('/'))
                                    if (grid) {
                                        if (isImage) {
                                            BrowsePhotoGridImageItem(
                                                modifier = itemMod,
                                                name = entry.name,
                                                cover = BrowseCover.Local(entry.path),
                                                showPhotoThumb = true,
                                                onClick = { openFolderImage(entry) },
                                                onLongClick = { openExternalFile(entry.path) },
                                                overflow = fileOverflow(
                                                    entry.path,
                                                    entry.name,
                                                    sizeBytes = entry.size,
                                                    lastModifiedMs = entry.lastModifiedMs,
                                                ),
                                            )
                                        } else {
                                            BrowseFileGridItem(
                                                modifier = itemMod,
                                                name = entry.name,
                                                onClick = { openListedFile(entry.path) },
                                                onLongClick = { openExternalFile(entry.path) },
                                                overflow = fileOverflow(
                                                    entry.path,
                                                    entry.name,
                                                    sizeBytes = entry.size,
                                                    lastModifiedMs = entry.lastModifiedMs,
                                                ),
                                            )
                                        }
                                    } else {
                                        BrowseFileRow(
                                            modifier = itemMod,
                                            name = entry.name,
                                            cover = if (isImage) BrowseCover.Local(entry.path) else null,
                                            showPhotoThumb = isImage,
                                            onClick = {
                                                if (isImage) {
                                                    openFolderImage(entry)
                                                } else {
                                                    openListedFile(entry.path)
                                                }
                                            },
                                            onLongClick = { openExternalFile(entry.path) },
                                            fileName = entry.name,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                            overflow = fileOverflow(
                                                entry.path,
                                                entry.name,
                                                sizeBytes = entry.size,
                                                lastModifiedMs = entry.lastModifiedMs,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                        fun LazyGridScope.searchSection(grid: Boolean) {
                            if (search.submittedKeyword.isEmpty() && !searching) return
                            item(key = "hdr-search", span = { GridItemSpan(maxLineSpan) }) {
                                BrowseSearchSectionHeader(
                                    searching = searching,
                                    onClick = { toggleSection(BrowseFolderSection.Search) },
                                )
                            }
                            if (BrowseFolderSection.Search in collapsedSections) return
                            if (searchHits.isEmpty()) {
                                item(key = "search-status", span = { GridItemSpan(maxLineSpan) }) {
                                    if (searching) {
                                        Box(
                                            Modifier.fillMaxWidth().padding(24.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CircularWavyProgressIndicator()
                                        }
                                    } else {
                                        BrowseEmptyHint(stringResource(R.string.browse_search_empty))
                                    }
                                }
                                return
                            }
                            items(searchHits, key = { "s-${searchHitKey(it)}" }) { entry ->
                                renderBrowseRow(entry, grid, true, Modifier.thenIf(animateItems) { animateItem() })
                            }
                        }

                        fun LazyGridScope.recentSection(grid: Boolean) {
                            if (!browseRecentOpen || recentEntries.isEmpty()) return
                            val sectionCollapsed = BrowseFolderSection.Recent in collapsedSections
                            val previewLimit = browseRecentPreviewLimit(grid, recentGridColumns, recentListColumns)
                            item(key = "hdr-recent", span = { GridItemSpan(maxLineSpan) }) {
                                BrowseSectionHeader(
                                    stringResource(R.string.browse_recent),
                                    section = BrowseFolderSection.Recent,
                                    onClick = {
                                        onRecentHeaderGesture(
                                            collapsed = recentCollapsedNow.value,
                                            longPress = false,
                                            setCollapsed = { setRecentCollapsedNow.value(BrowseFolderSection.Recent, it) },
                                            expanded = recentExpandedNow.value,
                                            setExpanded = setRecentExpandedNow.value,
                                            entryCount = recentEntries.size,
                                            previewLimit = previewLimit,
                                        )
                                    },
                                    onLongClick = {
                                        onRecentHeaderGesture(
                                            collapsed = recentCollapsedNow.value,
                                            longPress = true,
                                            setCollapsed = { setRecentCollapsedNow.value(BrowseFolderSection.Recent, it) },
                                            expanded = recentExpandedNow.value,
                                            setExpanded = setRecentExpandedNow.value,
                                            entryCount = recentEntries.size,
                                            previewLimit = previewLimit,
                                        )
                                    },
                                )
                            }
                            if (sectionCollapsed) return
                            val shown = if (recentPreviewExpanded) {
                                recentEntries
                            } else {
                                recentEntries.take(previewLimit)
                            }
                            items(shown, key = { "r-${searchHitKey(it)}" }) { entry ->
                                renderBrowseRow(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
                            }
                        }

                        fun LazyGridScope.documentSection(grid: Boolean) {
                            if (documents.isEmpty()) return
                            item(key = "hdr-docs", span = { GridItemSpan(maxLineSpan) }) {
                                BrowseSectionHeader(
                                    stringResource(R.string.browse_documents),
                                    section = BrowseFolderSection.Documents,
                                    compactTop = grid && !Settings.gridCards.collectAsState().value &&
                                        galleries.isNotEmpty() && BrowseFolderSection.Galleries !in collapsedSections,
                                    onClick = { toggleSection(BrowseFolderSection.Documents) },
                                )
                            }
                            if (BrowseFolderSection.Documents in collapsedSections) return
                            items(
                                documents,
                                key = { entry ->
                                    when (entry) {
                                        is BrowseEntry.ArchiveGallery -> "a-${entry.path}"
                                        is BrowseEntry.RegularFile -> "f-${entry.path}"
                                        else -> "x-${entry.name}"
                                    }
                                },
                            ) { entry ->
                                val itemMod = Modifier.thenIf(animateItems) { animateItem() }
                                when (entry) {
                                    is BrowseEntry.ArchiveGallery -> if (grid) {
                                        BrowseArchiveGridItem(
                                            modifier = itemMod,
                                            name = entry.name,
                                            cover = BrowseCover.LocalArchive(entry.path),
                                            onClick = { openArchive(entry) },
                                            onLongClick = { openArchiveSecondary(entry) },
                                            pageCount = entry.pageCount,
                                            showPages = showGalleryPages,
                                            overflow = archiveOverflow(entry),
                                        )
                                    } else {
                                        BrowseArchiveGalleryRow(
                                            modifier = itemMod,
                                            name = entry.name,
                                            cover = BrowseCover.LocalArchive(entry.path),
                                            onClick = { openArchive(entry) },
                                            onLongClick = { openArchiveSecondary(entry) },
                                            fileName = entry.name,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                            pageCount = entry.pageCount,
                                            showPages = showGalleryPages,
                                            overflow = archiveOverflow(entry),
                                        )
                                    }
                                    is BrowseEntry.RegularFile -> if (grid) {
                                        BrowseFileGridItem(
                                            modifier = itemMod,
                                            name = entry.name,
                                            onClick = { openListedFile(entry.path) },
                                            onLongClick = { openExternalFile(entry.path) },
                                            overflow = fileOverflow(
                                                entry.path,
                                                entry.name,
                                                sizeBytes = entry.size,
                                                lastModifiedMs = entry.lastModifiedMs,
                                            ),
                                        )
                                    } else {
                                        BrowseFileRow(
                                            modifier = itemMod,
                                            name = entry.name,
                                            onClick = { openListedFile(entry.path) },
                                            onLongClick = { openExternalFile(entry.path) },
                                            fileName = entry.name,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                            overflow = fileOverflow(
                                                entry.path,
                                                entry.name,
                                                sizeBytes = entry.size,
                                                lastModifiedMs = entry.lastModifiedMs,
                                            ),
                                        )
                                    }
                                    else -> Unit
                                }
                            }
                        }
                        if (browseRecentOpen && historyTimeByGid == null && !photoGrid) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularWavyProgressIndicator()
                            }
                        } else if (photoGrid && gridSort.useList) {
                            val frame = stack.lastOrNull()
                            val progressGid = frame?.let {
                                if (it.isZipBrowse) {
                                    val histRel = ZipAsDirListing.historyGalleryRelative(
                                        it.relativePath,
                                        it.zipInnerRel.orEmpty(),
                                    )
                                    stableGalleryId(it.rootId, "zip:$histRel")
                                } else {
                                    stableGalleryId(it.rootId, it.relativePath.ifEmpty { "." })
                                }
                            } ?: 0L
                            val listState = rememberLocalPhotoGridState(
                                pathKey = pathKey,
                                listMode = 0,
                                progressGid = progressGid,
                                imageCount = photoGridImages.size,
                                orderKey = photoGridProgressOrderKey(
                                    gridSort.mode,
                                    gridSort.ascending,
                                    photoGridImages.map { it.name },
                                ),
                            )
                            scrollToTop.Attach(listState)
                            CompositionLocalProvider(LocalBrowseListHeaderInset provides GalleryGridDefaults.margin()) {
                                FastScrollLazyVerticalGrid(
                                    columns = GalleryGridDefaults.listColumns(),
                                    state = listState,
                                    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).fillMaxSize(),
                                    contentPadding = GalleryGridDefaults.listVerticalContentPadding(),
                                ) {
                                    searchSection(grid = false)
                                    items(photoGridImages, key = { "pg-${it.path}" }) { file ->
                                        BrowseFileRow(
                                            modifier = Modifier.thenIf(animateItems) { animateItem() },
                                            name = file.name,
                                            cover = BrowseCover.Local(file.path),
                                            showPhotoThumb = true,
                                            onClick = { openFolderImage(file) },
                                            onLongClick = { openExternalFile(file.path) },
                                            fileName = file.path.name,
                                            sizeBytes = file.size,
                                            lastModifiedMs = file.lastModifiedMs,
                                            overflow = fileOverflow(
                                                file.path,
                                                sizeBytes = file.size,
                                                lastModifiedMs = file.lastModifiedMs,
                                            ),
                                        )
                                    }
                                }
                            }
                        } else if (photoGrid) {
                            // Virtual image-only grid for a folder gallery (long-press).
                            val frame = stack.lastOrNull()
                            val progressGid = frame?.let {
                                if (it.isZipBrowse) {
                                    val histRel = ZipAsDirListing.historyGalleryRelative(
                                        it.relativePath,
                                        it.zipInnerRel.orEmpty(),
                                    )
                                    stableGalleryId(it.rootId, "zip:$histRel")
                                } else {
                                    stableGalleryId(it.rootId, it.relativePath.ifEmpty { "." })
                                }
                            } ?: 0L
                            val progressIndex = rememberPhotoGridProgressIndex(progressGid)
                            val gridState = rememberLocalPhotoGridState(
                                pathKey = pathKey,
                                listMode = scrollLayoutKey,
                                progressGid = progressGid,
                                imageCount = photoGridImages.size,
                                orderKey = photoGridProgressOrderKey(
                                    gridSort.mode,
                                    gridSort.ascending,
                                    photoGridImages.map { it.name },
                                ),
                            )
                            scrollToTop.Attach(gridState)
                            val gridSpacing = GalleryGridDefaults.spacedBy()
                            FastScrollLazyVerticalGrid(
                                columns = GalleryGridDefaults.columns(),
                                state = gridState,
                                modifier = Modifier
                                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                                    .fillMaxSize(),
                                contentPadding = GalleryGridDefaults.contentPadding(),
                                horizontalArrangement = gridSpacing,
                                verticalArrangement = gridSpacing,
                            ) {
                                searchSection(grid = true)
                                itemsIndexed(photoGridImages, key = { _, file -> "pg-${file.path}" }) { index, file ->
                                    BrowsePhotoGridImageItem(
                                        modifier = Modifier.thenIf(animateItems) { animateItem() },
                                        name = file.name,
                                        cover = BrowseCover.Local(file.path),
                                        highlighted = index == progressIndex,
                                        showPhotoThumb = true,
                                        onClick = { openFolderImage(file) },
                                        onLongClick = { openExternalFile(file.path) },
                                        overflow = fileOverflow(
                                            file.path,
                                            sizeBytes = file.size,
                                            lastModifiedMs = file.lastModifiedMs,
                                        ),
                                    )
                                }
                            }
                        } else if (useGrid) {
                            val gridState = rememberBrowseGridState(pathKey, scrollLayoutKey)
                            scrollToTop.Attach(gridState)
                            val gridSpacing = GalleryGridDefaults.spacedBy()
                            FastScrollLazyVerticalGrid(
                                columns = GalleryGridDefaults.columns(),
                                state = gridState,
                                modifier = Modifier
                                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                                    .fillMaxSize(),
                                contentPadding = GalleryGridDefaults.contentPadding(),
                                horizontalArrangement = gridSpacing,
                                verticalArrangement = gridSpacing,
                            ) {
                                searchSection(grid = true)
                                recentSection(grid = true)
                                if (dirs.isNotEmpty()) {
                                    item(
                                        key = "hdr-dirs",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        BrowseSectionHeader(
                                            stringResource(R.string.browse_directories),
                                            section = BrowseFolderSection.Directories,
                                            onClick = { toggleSection(BrowseFolderSection.Directories) },
                                        )
                                    }
                                    if (BrowseFolderSection.Directories !in collapsedSections) {
                                        items(dirs, key = { "d-${it.path}|${it.relativeName}" }) { dir ->
                                            BrowseDirectoryGridItem(
                                                modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                name = dir.name,
                                                onClick = { enterDir(dir) },
                                                onLongClick = { openLocalFolderInNewTab(dir.name, dir.path, dir.relativeName, switchTo = true) },
                                                showFavoriteStar = isDirFavorite(dir),
                                                cover = dir.coverPath?.let { directoryBrowseCover(it) },
                                                showFolderThumb = browseFolderThumbs,
                                                overflow = dirOverflow(dir),
                                            )
                                        }
                                    }
                                }
                                if (galleries.isNotEmpty()) {
                                    item(
                                        key = "hdr-gal",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        BrowseSectionHeader(
                                            stringResource(R.string.browse_galleries),
                                            section = BrowseFolderSection.Galleries,
                                            onClick = { toggleSection(BrowseFolderSection.Galleries) },
                                        )
                                    }
                                    if (BrowseFolderSection.Galleries !in collapsedSections) {
                                        items(
                                            galleries,
                                            key = { entry ->
                                                when (entry) {
                                                    is BrowseEntry.FolderGallery -> "g-${entry.path}|${entry.relativeName}"
                                                    is BrowseEntry.ArchiveGallery -> "a-${entry.path}"
                                                    else -> "x-${entry.name}"
                                                }
                                            },
                                        ) { entry ->
                                            when (entry) {
                                                is BrowseEntry.FolderGallery -> BrowseFolderGalleryGridItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = entry.name,
                                                    pageCount = entry.pageCount,
                                                    pageCountCapped = entry.pageCountCapped,
                                                    cover = entry.coverPath?.let { BrowseCover.Local(it) },
                                                    progressGid = folderEntryProgressGid(entry),
                                                    showPages = showGalleryPages,
                                                    onClick = { openFolderGalleryPrimary(entry) },
                                                    onLongClick = { openFolderGallerySecondary(entry) },
                                                    overflow = folderGalleryOverflow(entry),
                                                )
                                                is BrowseEntry.ArchiveGallery -> BrowseArchiveGridItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = entry.name,
                                                    cover = BrowseCover.LocalArchive(entry.path),
                                                    onClick = { openArchive(entry) },
                                                    onLongClick = { openArchiveSecondary(entry) },
                                                    pageCount = entry.pageCount,
                                                    showPages = showGalleryPages,
                                                    overflow = archiveOverflow(entry),
                                                )
                                                else -> Unit
                                            }
                                        }
                                    }
                                }
                                documentSection(grid = true)
                                if (videos.isNotEmpty()) {
                                    item(
                                        key = "hdr-vid",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        BrowseSectionHeader(
                                            stringResource(R.string.browse_videos),
                                            section = BrowseFolderSection.Videos,
                                            compactTop = !Settings.gridCards.collectAsState().value && (
                                                (documents.isNotEmpty() && BrowseFolderSection.Documents !in collapsedSections) ||
                                                    (galleries.isNotEmpty() && BrowseFolderSection.Galleries !in collapsedSections)
                                                ),
                                            onClick = { toggleSection(BrowseFolderSection.Videos) },
                                        )
                                    }
                                    if (BrowseFolderSection.Videos !in collapsedSections) {
                                        items(videos, key = { "v-${it.path}" }) { video ->
                                            BrowseVideoGridItem(
                                                modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                name = video.name,
                                                thumbnailSource = VideoThumbnailSource.Local(
                                                    path = video.path.toString(),
                                                    knownSizeBytes = video.size,
                                                ),
                                                onClick = { openVideoPrimary(video.path) },
                                                onLongClick = { openVideoSecondary(video.path) },
                                                overflow = videoOverflow(
                                                    video.path,
                                                    virtual = video.virtual,
                                                    sizeBytes = video.size,
                                                    lastModifiedMs = video.lastModifiedMs,
                                                ),
                                            )
                                        }
                                    }
                                }
                                if (files.isNotEmpty()) {
                                    item(
                                        key = "hdr-files",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        BrowseSectionHeader(
                                            stringResource(R.string.browse_files),
                                            section = BrowseFolderSection.Files,
                                            compactTop = !Settings.gridCards.collectAsState().value && (
                                                (videos.isNotEmpty() && BrowseFolderSection.Videos !in collapsedSections) ||
                                                    (documents.isNotEmpty() && BrowseFolderSection.Documents !in collapsedSections) ||
                                                    (galleries.isNotEmpty() && BrowseFolderSection.Galleries !in collapsedSections)
                                                ),
                                            onClick = { toggleSection(BrowseFolderSection.Files) },
                                        )
                                    }
                                    if (BrowseFolderSection.Files !in collapsedSections) {
                                        items(files, key = { "f-${it.path}" }) { file ->
                                            val isImage = isImageFileName(file.name)
                                            if (isImage) {
                                                BrowsePhotoGridImageItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = file.name,
                                                    cover = BrowseCover.Local(file.path),
                                                    showPhotoThumb = true,
                                                    onClick = { openFolderImage(file) },
                                                    onLongClick = { openExternalFile(file.path) },
                                                    overflow = fileOverflow(
                                                        file.path,
                                                        sizeBytes = file.size,
                                                        lastModifiedMs = file.lastModifiedMs,
                                                    ),
                                                )
                                            } else {
                                                BrowseFileGridItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = file.name,
                                                    onClick = { openExternalFile(file.path) },
                                                    onLongClick = { openExternalFile(file.path) },
                                                    overflow = fileOverflow(
                                                        file.path,
                                                        sizeBytes = file.size,
                                                        lastModifiedMs = file.lastModifiedMs,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val listState = rememberBrowseGridState(pathKey, scrollLayoutKey)
                            scrollToTop.Attach(listState)
                            CompositionLocalProvider(LocalBrowseListHeaderInset provides GalleryGridDefaults.margin()) {
                                FastScrollLazyVerticalGrid(
                                    columns = GalleryGridDefaults.listColumns(),
                                    state = listState,
                                    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).fillMaxSize(),
                                    contentPadding = GalleryGridDefaults.listVerticalContentPadding(),
                                ) {
                                    searchSection(grid = false)
                                    recentSection(grid = false)
                                    if (dirs.isNotEmpty()) {
                                        item(
                                            key = "hdr-dirs",
                                            span = { GridItemSpan(maxLineSpan) },
                                        ) {
                                            BrowseSectionHeader(
                                                stringResource(R.string.browse_directories),
                                                section = BrowseFolderSection.Directories,
                                                onClick = { toggleSection(BrowseFolderSection.Directories) },
                                            )
                                        }
                                        if (BrowseFolderSection.Directories !in collapsedSections) {
                                            items(dirs, key = { "d-${it.path}|${it.relativeName}" }) { dir ->
                                                BrowseDirectoryRow(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = dir.name,
                                                    onClick = { enterDir(dir) },
                                                    onLongClick = { openLocalFolderInNewTab(dir.name, dir.path, dir.relativeName, switchTo = true) },
                                                    cover = dir.coverPath?.let { directoryBrowseCover(it) },
                                                    showFolderThumb = browseFolderThumbs,
                                                    lastModifiedMs = dir.lastModifiedMs,
                                                    sizeBytes = dir.size,
                                                    typeLabel = browseZipAsDirTypeLabel(dir.relativeName, dir.name) ?: "Dir",
                                                    overflow = dirOverflow(dir),
                                                    showFavoriteStar = isDirFavorite(dir),
                                                )
                                            }
                                        }
                                    }
                                    if (galleries.isNotEmpty()) {
                                        item(
                                            key = "hdr-gal",
                                            span = { GridItemSpan(maxLineSpan) },
                                        ) {
                                            BrowseSectionHeader(
                                                stringResource(R.string.browse_galleries),
                                                section = BrowseFolderSection.Galleries,
                                                onClick = { toggleSection(BrowseFolderSection.Galleries) },
                                            )
                                        }
                                        if (BrowseFolderSection.Galleries !in collapsedSections) {
                                            items(
                                                galleries,
                                                key = { entry ->
                                                    when (entry) {
                                                        is BrowseEntry.FolderGallery -> "g-${entry.path}|${entry.relativeName}"
                                                        is BrowseEntry.ArchiveGallery -> "a-${entry.path}"
                                                        else -> "x-${entry.name}"
                                                    }
                                                },
                                            ) { entry ->
                                                when (entry) {
                                                    is BrowseEntry.FolderGallery -> BrowseFolderGalleryRow(
                                                        modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                        name = entry.name,
                                                        pageCount = entry.pageCount,
                                                        pageCountCapped = entry.pageCountCapped,
                                                        cover = entry.coverPath?.let { BrowseCover.Local(it) },
                                                        progressGid = folderEntryProgressGid(entry),
                                                        showPages = showGalleryPages,
                                                        onClick = { openFolderGalleryPrimary(entry) },
                                                        onLongClick = { openFolderGallerySecondary(entry) },
                                                        lastModifiedMs = entry.lastModifiedMs,
                                                        sizeBytes = entry.size,
                                                        typeLabel = browseZipAsDirTypeLabel(entry.relativeName, entry.name) ?: "Folder",
                                                        overflow = folderGalleryOverflow(entry),
                                                    )
                                                    is BrowseEntry.ArchiveGallery -> BrowseArchiveGalleryRow(
                                                        modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                        name = entry.name,
                                                        cover = BrowseCover.LocalArchive(entry.path),
                                                        onClick = { openArchive(entry) },
                                                        onLongClick = { openArchiveSecondary(entry) },
                                                        fileName = entry.path.name,
                                                        sizeBytes = entry.size,
                                                        lastModifiedMs = entry.lastModifiedMs,
                                                        pageCount = entry.pageCount,
                                                        showPages = showGalleryPages,
                                                        overflow = archiveOverflow(entry),
                                                    )
                                                    else -> Unit
                                                }
                                            }
                                        }
                                    }
                                    documentSection(grid = false)
                                    if (videos.isNotEmpty()) {
                                        item(
                                            key = "hdr-vid",
                                            span = { GridItemSpan(maxLineSpan) },
                                        ) {
                                            BrowseSectionHeader(
                                                stringResource(R.string.browse_videos),
                                                section = BrowseFolderSection.Videos,
                                                onClick = { toggleSection(BrowseFolderSection.Videos) },
                                            )
                                        }
                                        if (BrowseFolderSection.Videos !in collapsedSections) {
                                            items(videos, key = { "v-${it.path}" }) { video ->
                                                BrowseVideoRow(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = video.name,
                                                    thumbnailSource = VideoThumbnailSource.Local(
                                                        path = video.path.toString(),
                                                        knownSizeBytes = video.size,
                                                    ),
                                                    onClick = { openVideoPrimary(video.path) },
                                                    onLongClick = { openVideoSecondary(video.path) },
                                                    fileName = video.path.name,
                                                    sizeBytes = video.size,
                                                    lastModifiedMs = video.lastModifiedMs,
                                                    overflow = videoOverflow(
                                                        video.path,
                                                        virtual = video.virtual,
                                                        sizeBytes = video.size,
                                                        lastModifiedMs = video.lastModifiedMs,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                    if (files.isNotEmpty()) {
                                        item(
                                            key = "hdr-files",
                                            span = { GridItemSpan(maxLineSpan) },
                                        ) {
                                            BrowseSectionHeader(
                                                stringResource(R.string.browse_files),
                                                section = BrowseFolderSection.Files,
                                                onClick = { toggleSection(BrowseFolderSection.Files) },
                                            )
                                        }
                                        if (BrowseFolderSection.Files !in collapsedSections) {
                                            items(files, key = { "f-${it.path}" }) { file ->
                                                val isImage = isImageFileName(file.name)
                                                BrowseFileRow(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() },
                                                    name = file.name,
                                                    cover = if (isImage) BrowseCover.Local(file.path) else null,
                                                    showPhotoThumb = isImage,
                                                    onClick = {
                                                        if (isImage) {
                                                            openFolderImage(file)
                                                        } else {
                                                            openExternalFile(file.path)
                                                        }
                                                    },
                                                    onLongClick = { openExternalFile(file.path) },
                                                    fileName = file.path.name,
                                                    sizeBytes = file.size,
                                                    lastModifiedMs = file.lastModifiedMs,
                                                    overflow = fileOverflow(
                                                        file.path,
                                                        sizeBytes = file.size,
                                                        lastModifiedMs = file.lastModifiedMs,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Per-directory list scroll. Keyed by [pathKey]+[listMode] so parent/child never share one
 * LazyListState. Saved on dispose (path change unmounts the list while loading the next dir).
 * Reader stays under the back stack so this state is kept without re-save/restore.
 */
@Composable
internal fun rememberBrowseListState(pathKey: String, listMode: Int): LazyListState {
    val state = remember(pathKey, listMode) {
        val saved = BrowseSession.localScroll(pathKey, listMode)
        LazyListState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveLocalScroll(
                pathKey,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    // Re-apply after first layout — constructor index can be clamped when items are not ready yet.
    LaunchedEffect(pathKey, listMode, state) {
        val saved = BrowseSession.localScroll(pathKey, listMode) ?: return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        val max = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(saved.index.coerceIn(0, max), saved.offset)
    }
    return state
}

@Composable
internal fun rememberBrowseGridState(pathKey: String, listMode: Int): LazyGridState {
    val state = remember(pathKey, listMode) {
        val saved = BrowseSession.localScroll(pathKey, listMode)
        LazyGridState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveLocalScroll(
                pathKey,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    LaunchedEffect(pathKey, listMode, state) {
        val saved = BrowseSession.localScroll(pathKey, listMode) ?: return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        val max = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(saved.index.coerceIn(0, max), saved.offset)
    }
    return state
}

/**
 * Photo-grid scroll: jump to reader reading progress (same [progressGid] as the folder reader)
 * when the grid opens / resumes. Falls back to saved scroll only when progress is 0.
 */
@Composable
internal fun rememberLocalPhotoGridState(
    pathKey: String,
    listMode: Int,
    progressGid: Long,
    imageCount: Int,
    orderKey: Any = Unit,
): LazyGridState {
    val state = remember(pathKey, listMode) { LazyGridState(0, 0) }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveLocalScroll(
                pathKey,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    PhotoGridScrollToProgressEffect(
        gridState = state,
        imageCount = imageCount,
        progressGid = progressGid,
        layoutKey = Triple(pathKey, listMode, orderKey),
        loadSaved = { BrowseSession.localScroll(pathKey, listMode) },
    )
    return state
}

/**
 * Apply [EhDB] page progress to a photo-grid after items layout when
 * [Settings.photoGridScrollToProgress] is on. [layoutKey] includes the page
 * order, so a date-sorted reader page is applied again once that order is ready.
 * Re-runs on [Lifecycle.Event.ON_RESUME] so return-from-reader lands on the latest page.
 * When the setting is off (or progress is 0), restores saved grid scroll on first open.
 */
@Composable
internal fun PhotoGridScrollToProgressEffect(
    gridState: LazyGridState,
    imageCount: Int,
    progressGid: Long,
    layoutKey: Any,
    loadSaved: () -> BrowseSession.ListScrollPosition? = { null },
) {
    val scrollToProgress by Settings.photoGridScrollToProgress.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeEpoch by remember(layoutKey) { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner, layoutKey) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeEpoch++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(layoutKey, imageCount, progressGid, resumeEpoch, scrollToProgress) {
        if (imageCount <= 0) return@LaunchedEffect
        snapshotFlow { gridState.layoutInfo.totalItemsCount }.first { it > 0 }
        if (scrollToProgress && progressGid != 0L) {
            val page = withIOContext { EhDB.getReadProgress(progressGid) }
            if (page > 0) {
                gridState.scrollToItem(page.coerceIn(0, imageCount - 1))
                return@LaunchedEffect
            }
        }
        if (resumeEpoch == 0) {
            val saved = loadSaved() ?: return@LaunchedEffect
            val max = (gridState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
            gridState.scrollToItem(saved.index.coerceIn(0, max), saved.offset)
        }
    }
}

/** SMB variant — same mechanics, separate session map. */
@Composable
internal fun rememberSmbBrowseListState(
    sourceId: Long,
    relativeDir: String,
    listMode: Int,
): LazyListState {
    val pathKey = "$sourceId|$relativeDir"
    val state = remember(pathKey, listMode) {
        val saved = BrowseSession.smbScroll(sourceId, relativeDir, listMode)
        LazyListState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveSmbScroll(
                sourceId,
                relativeDir,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    LaunchedEffect(pathKey, listMode, state) {
        val saved = BrowseSession.smbScroll(sourceId, relativeDir, listMode) ?: return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        val max = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(saved.index.coerceIn(0, max), saved.offset)
    }
    return state
}

@Composable
internal fun rememberSmbBrowseGridState(
    sourceId: Long,
    relativeDir: String,
    listMode: Int,
): LazyGridState {
    val pathKey = "$sourceId|$relativeDir"
    val state = remember(pathKey, listMode) {
        val saved = BrowseSession.smbScroll(sourceId, relativeDir, listMode)
        LazyGridState(saved?.index ?: 0, saved?.offset ?: 0)
    }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveSmbScroll(
                sourceId,
                relativeDir,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    LaunchedEffect(pathKey, listMode, state) {
        val saved = BrowseSession.smbScroll(sourceId, relativeDir, listMode) ?: return@LaunchedEffect
        snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
        val max = (state.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        state.scrollToItem(saved.index.coerceIn(0, max), saved.offset)
    }
    return state
}

/** SMB/WebDAV photo-grid: same progress-first scroll as [rememberLocalPhotoGridState]. */
@Composable
internal fun rememberSmbPhotoGridState(
    sourceId: Long,
    relativeDir: String,
    listMode: Int,
    progressGid: Long,
    imageCount: Int,
    orderKey: Any = Unit,
): LazyGridState {
    val pathKey = "$sourceId|$relativeDir"
    val state = remember(pathKey, listMode) { LazyGridState(0, 0) }
    DisposableEffect(pathKey, listMode, state) {
        onDispose {
            BrowseSession.saveSmbScroll(
                sourceId,
                relativeDir,
                state.firstVisibleItemIndex,
                state.firstVisibleItemScrollOffset,
                listMode,
            )
        }
    }
    PhotoGridScrollToProgressEffect(
        gridState = state,
        imageCount = imageCount,
        progressGid = progressGid,
        layoutKey = Triple(pathKey, listMode, orderKey),
        loadSaved = { BrowseSession.smbScroll(sourceId, relativeDir, listMode) },
    )
    return state
}
