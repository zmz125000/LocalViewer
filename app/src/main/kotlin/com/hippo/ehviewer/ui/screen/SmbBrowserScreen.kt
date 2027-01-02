package com.hippo.ehviewer.ui.screen

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.launchUI
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.image.hdr.StillExportTarget
import com.hippo.ehviewer.image.hdr.isStillExportFileName
import com.hippo.ehviewer.library.ARCHIVE_DOWNLOAD_WARN_BYTES
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.ArchiveTooLargeException
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.BrowseFilteredEntries
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenFilesPersist
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.BrowseVirtualGalleryPersist
import com.hippo.ehviewer.library.BrowseVirtualKind
import com.hippo.ehviewer.library.EmptyArchiveRegistry
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FolderBackHistory
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.RemoteArchiveOpen
import com.hippo.ehviewer.library.SMB_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.SMB_FOLDER_TOKEN
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.browseScrollLayoutKey
import com.hippo.ehviewer.library.browseUseGrid
import com.hippo.ehviewer.library.filterRemoteByContentMode
import com.hippo.ehviewer.library.filterRemoteByContentModeWithFolderFallback
import com.hippo.ehviewer.library.filterRemoteSmallGalleries
import com.hippo.ehviewer.library.isArchiveFileName
import com.hippo.ehviewer.library.isDocumentFileName
import com.hippo.ehviewer.library.isEbookFileName
import com.hippo.ehviewer.library.isHtmlFileName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.isPdfOrEbookFileName
import com.hippo.ehviewer.library.isShallowIncompleteListing
import com.hippo.ehviewer.library.isSolidArchiveFileName
import com.hippo.ehviewer.library.isStreamableArchiveFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.isZipMemberTooLarge
import com.hippo.ehviewer.library.isZipPlainFolderListing
import com.hippo.ehviewer.library.joinRemoteArchivePath
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.selectCachedFolderListing
import com.hippo.ehviewer.library.smbBrowseVirtual
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.library.toRemoteBrowseSections
import com.hippo.ehviewer.library.withManualHidden
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.shortcuts.FolderShortcutTarget
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.smb.smbReconnectProbeDelayMs
import com.hippo.ehviewer.ui.DrawerHandle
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
import com.hippo.ehviewer.ui.destinations.ReaderScreenDestination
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
import com.hippo.ehviewer.ui.main.browseItems
import com.hippo.ehviewer.ui.main.browseItemsIndexed
import com.hippo.ehviewer.ui.main.browseRecentPreviewLimit
import com.hippo.ehviewer.ui.main.browseZipAsDirTypeLabel
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.main.manualHideable
import com.hippo.ehviewer.ui.main.onRecentHeaderGesture
import com.hippo.ehviewer.ui.main.rememberBrowseSectionCollapse
import com.hippo.ehviewer.ui.main.rememberPhotoGridProgressIndex
import com.hippo.ehviewer.ui.main.rememberRecentStripExpanded
import com.hippo.ehviewer.ui.main.selectable
import com.hippo.ehviewer.ui.main.toPick
import com.hippo.ehviewer.ui.music.BindMusicScroll
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicAlbumList
import com.hippo.ehviewer.ui.music.MusicCell
import com.hippo.ehviewer.ui.music.rememberMusicFolder
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.navToSmbFolderReader
import com.hippo.ehviewer.ui.player.DiscBrowser
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.reader.convertSmbStill
import com.hippo.ehviewer.ui.reader.exportStillToDirectory
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import moe.tarsin.snackbar
import moe.tarsin.string

private const val SMB_RECONNECT_RETRY_DELAY_MS = 3_000L

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.SmbBrowserScreen(
    sourceId: Long,
    initialRelativePath: String = "",
    fromHistory: Boolean = false,
    fromLibrary: Boolean = false,
    shortcutEpoch: Long = 0L,
    navigator: DestinationsNavigator,
) = Screen(navigator) {
    val folderExitHistory = LocalFolderExitHistory.current
    DrawerHandle(false)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var screenResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var source by remember { mutableStateOf<SmbSourceEntity?>(null) }

    // Session-scoped path. Empty list = share root and is *not* "unset":
    // do not fall back to initialRelativePath when session is empty, or returning from
    // the reader after climbing to root re-opens the History deep folder.
    val explorerWindowId = ExplorerWindows.activeId
    val fromHistory = ExplorerWindows.active()?.fromHistory ?: fromHistory
    val fromLibrary = ExplorerWindows.active()?.fromLibrary ?: fromLibrary
    val fromSidePanel = ExplorerWindows.active()?.fromSidePanel == true
    var segments by remember(sourceId, shortcutEpoch, explorerWindowId) {
        val stored = BrowseSession.smbSegmentsOrNull(sourceId)
        val initial = stored ?: initialRelativePath.split('/').filter { it.isNotEmpty() }.also {
            BrowseSession.setSmbSegments(sourceId, it)
        }
        mutableStateOf(initial)
    }
    // Deepest folder of the current descent. Each enter, including a sibling, replaces it.
    var deepestDepth by remember(sourceId, shortcutEpoch, explorerWindowId) {
        mutableIntStateOf(segments.size)
    }

    /**
     * How many path segments each [enterDir] appended. Promoted video leaves append
     * `S/leaf` (2); goUp pops that many so one back action returns to the listing
     * that showed the `@` row. Deep-links leave this empty → goUp drops 1.
     */
    var enterHopStack by remember(explorerWindowId) { mutableStateOf(emptyList<Int>()) }

    /**
     * Listing that owned the Search section when a dir was opened from that section.
     * Next goUp jumps here in one hop (does not walk Album → …). Overflow Open folder
     * leaves this null. Independent of [BrowseSession.smbExitToOrigin].
     */
    var searchReturnRel by remember(explorerWindowId) { mutableStateOf<String?>(null) }

    // Gateway jobs outlive a path-keyed effect. Only its current request may paint.
    var activeListingRequest by remember { mutableStateOf<Any?>(null) }

    fun updateSegments(new: List<String>) {
        if (new != segments) activeListingRequest = null
        deepestDepth = FolderBackHistory.afterNavigate(segments.size, new.size, deepestDepth)
        segments = new
        BrowseSession.setSmbSegments(sourceId, new)
        if (new.isEmpty()) enterHopStack = emptyList()
    }

    var entries by remember(explorerWindowId) { mutableStateOf<List<BrowseEntryRemote>>(emptyList()) }

    /** Relative dir the current [entries] belong to. */
    var listedDir by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    /** Photo-grid overlay; session-backed so reader navigation restores it. */
    var photoGridOverlay by remember(explorerWindowId, sourceId) {
        mutableStateOf(BrowseSession.smbPhotoGrid(sourceId))
    }
    LaunchedEffect(explorerWindowId, sourceId, segments, photoGridOverlay) {
        val id = explorerWindowId ?: return@LaunchedEffect
        ExplorerWindows.syncSmb(id, sourceId)
    }
    fun setPhotoGrid(
        dir: String?,
        enteredFromParent: Boolean = false,
        exitToOrigin: Boolean = false,
    ) {
        val next = if (dir == null) {
            null
        } else {
            BrowseSession.PhotoGridOverlay(dir, enteredFromParent, exitToOrigin)
        }
        if (next != photoGridOverlay) activeListingRequest = null
        photoGridOverlay = next
        BrowseSession.setSmbPhotoGrid(sourceId, dir, enteredFromParent, exitToOrigin)
    }
    val photoGridDir = photoGridOverlay?.dir
    val showGalleryPages by Settings.showGalleryPages.collectAsState()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val browseZipAsDir by Settings.browseZipAsDir.collectAsState()
    val photoGridMode by Settings.photoGridMode.collectAsState()
    val networkFolderIndexCacheEnabled by Settings.networkFolderIndexCache.collectAsState()
    val networkFolderIndexQuickScanEnabled by Settings.networkFolderIndexQuickScan.collectAsState()
    val smbConnectionRevision by SmbGateway.connectionRevision.collectAsState()
    // Disabled while the cached folder has no live SMB session: the icon is the connection indicator.
    // Pull-to-refresh is the retry.
    val refreshEnabled = remember(source, networkFolderIndexCacheEnabled, smbConnectionRevision) {
        !networkFolderIndexCacheEnabled || source?.let { SmbGateway.isSourceConnected(it) } == true
    }
    var connectionProbeToken by remember { mutableStateOf(0) }
    val sourceConnectionKey = source?.let { SmbGateway.sourceConfigKey(it) }
    val relativeDirForMode = segments.joinToString("/")
    // Virtual layers (RPC share list / photo grid / mixed zip): not regular folder-view modes.
    val zipPlainFolder = isZipPlainFolderListing(
        relativeDirForMode,
        hasFolderGallery = entries.any { it is BrowseEntryRemote.FolderGallery },
        listingReady = listedDir == relativeDirForMode && entries.isNotEmpty(),
    )
    val virtual = smbBrowseVirtual(
        isServerRootSource = source?.let { SmbGateway.isServerRootSource(it) } == true,
        relativeDir = relativeDirForMode,
        photoGridDir = photoGridDir,
        zipPlainFolder = zipPlainFolder,
    )
    val photoGrid = virtual == BrowseVirtualKind.PhotoGrid
    // Virtual share-list key must not govern mode under real share paths.
    val smbModeSkipAncestors = remember(sourceId, source) {
        if (source?.let { SmbGateway.isServerRootSource(it) } == true) {
            setOf(BrowseFavorites.smbFolderKey(sourceId, ""))
        } else {
            emptySet()
        }
    }
    val folderId = BrowseFolderId.smb(sourceId, relativeDirForMode)
    val filterPreview = remember(folderId) { BrowseFilterPreview() }
    val savedContentMode = rememberEffectiveBrowseContentMode(
        folder = folderId,
        skipAncestorKeys = smbModeSkipAncestors,
    )
    val contentMode = filterPreview.mode ?: savedContentMode
    val squareGridLockedOff = rememberSquareGridLockedOff(
        folder = folderId,
        skipAncestorKeys = smbModeSkipAncestors,
    )
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val addedToFavourites = stringResource(id = R.string.add_to_favourites)
    val removedFromFavourites = stringResource(id = R.string.remove_from_favourites)
    // Scroll down hides the top bar; scroll up brings it back (enterAlways).
    val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val scrollToTop = remember(scrollBehavior.state) { BrowseScrollToTop(scrollBehavior.state) }
    // FAB tracks the same enterAlways state (hide when bar collapses, show when it reappears).
    val showScrollFab by remember {
        derivedStateOf { scrollBehavior.state.collapsedFraction < 0.5f }
    }
    BindMusicScroll(showScrollFab)

    val relativeDir = relativeDirForMode
    val folderSelect = remember { FolderSelectState() }
    DisposableEffect(folderSelect) {
        FolderSelectHost.attach(folderSelect)
        onDispose { FolderSelectHost.detach(folderSelect) }
    }
    val title = segments.lastOrNull() ?: source?.displayName ?: stringResource(R.string.network)
    folderSelect.bindFolder(
        "smb:$sourceId:$relativeDir",
        title,
        FolderPlace(
            kind = ExplorerWindows.Kind.Smb,
            sourceId = sourceId,
            relativePath = relativeDir,
        ),
    )

    fun dirRelative(name: String): String = if (relativeDir.isEmpty()) name else SmbGateway.joinRelativePath(relativeDir, name)

    fun openRemoteFolderInNewTab(name: String) {
        val segments = dirRelative(name).split('/').filter { it.isNotEmpty() }
        ExplorerWindows.openRemoteInBackground(
            ExplorerWindows.Kind.Smb,
            sourceId,
            source?.displayName.orEmpty(),
            segments,
        )
    }

    fun smbLibraryTabKey(name: String): String = com.hippo.ehviewer.library.SavedExplorerPaths.encode(ExplorerWindows.Kind.Smb, sourceId, dirRelative(name))

    fun isSmbMusicTab(name: String): Boolean = com.hippo.ehviewer.library.LibraryPinnedTabs.isMusicFolderMode(ExplorerWindows.Kind.Smb, sourceId, dirRelative(name))

    fun toggleSmbLibraryTab(name: String) {
        val music = isSmbMusicTab(name)
        val added = com.hippo.ehviewer.library.LibraryPinnedTabs.toggle(smbLibraryTabKey(name), music = music)
        val msg = when {
            added && music -> R.string.explorer_added_to_music_tabs
            added -> R.string.explorer_added_to_library_tabs
            music -> R.string.explorer_removed_from_music_tabs
            else -> R.string.explorer_removed_from_library_tabs
        }
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun saveRemoteFolderToPaths(name: String, pressedFolder: BrowseEntryRemote.Directory? = null) {
        launchUI { context.saveExplorerPath(ExplorerWindows.Kind.Smb, sourceId, dirRelative(name), name, pressedFolder) }
    }

    fun toggleDirFavorite(name: String, coverFileName: String? = null) {
        val rel = dirRelative(name)
        val coverKey = coverFileName?.let { fileName ->
            val leaf = fileName.substringAfterLast('/')
            if (ZipAsDirListing.zipAsDirCoverParts(relativeDir, name, fileName) != null &&
                isVideoFileName(leaf)
            ) {
                return@let null
            }
            val coverRemote = if (rel.isEmpty()) {
                fileName
            } else {
                SmbGateway.joinRelativePath(rel, fileName)
            }
            HistoryThumbKey.looseRemoteCoverKey(smb = true, sourceId, coverRemote)
        }
        BrowseFavorites.toggleSmbFolder(sourceId, rel, thumbKey = coverKey)
    }

    fun isDirFavorite(name: String): Boolean = BrowseFavorites.smbFolderKey(sourceId, dirRelative(name)) in favoriteKeys
    val emptyArchiveRev by EmptyArchiveRegistry.revision.collectAsState()
    val displayEntries = remember(entries, emptyArchiveRev, relativeDir, sourceId) {
        EmptyArchiveRegistry.filterRemoteEntries(entries) { arch ->
            "smb:$sourceId:${joinRemoteArchivePath(relativeDir, arch.parentRelativeName, arch.fileName)}"
        }
    }
    val search = rememberBrowseFolderSearchState()
    ExplorerGestureEnabled(true)
    val searchFolderKey = BrowseSession.smbFolderSearchKey(sourceId, relativeDir)
    var searchHits by remember(searchFolderKey) {
        mutableStateOf(BrowseSession.peekFolderSearchHits<BrowseEntryRemote>(searchFolderKey))
    }
    var searching by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // Restore before filteredEntries / list so Search-section items exist when scroll applies.
    BindBrowseFolderSearch(
        folderKey = searchFolderKey,
        search = search,
        onPathChange = { scrollBehavior.state.heightOffset = 0f },
    )
    val showSmallGalleries by Settings.browseShowSmallGalleries.collectAsState()
    val smallGalleryMinPages by Settings.browseSmallGalleryMinPages.collectAsState()
    val savedHiddenFiles = BrowseHiddenFilesPersist.rememberEffective(folderId, smbModeSkipAncestors)
    val showHiddenFiles = filterPreview.hiddenFiles ?: savedHiddenFiles
    val manualHiddenKeys by Settings.browseManualHiddenItems.collectAsState()
    val savedVirtualGalleries = BrowseVirtualGalleryPersist.rememberEffective(folderId, smbModeSkipAncestors)
    val showVirtualGalleries = filterPreview.virtualGalleries ?: savedVirtualGalleries
    val effectiveSquareGridMode = rememberEffectiveSquareGridMode(
        if (virtual == BrowseVirtualKind.RpcShareRoot) null else folderId,
        smbModeSkipAncestors,
    )
    val maxVirtualGallerySubfolders by Settings.browseVirtualGalleryMaxSubfolders.collectAsState()

    /**
     * True after a successful full/slim list of the **currently shown** directory in this
     * process. Disk-hydrated (old) listings stay false so UI withholds network thumbs.
     */
    var listingSessionCurrent by remember { mutableStateOf(false) }
    val visibleEntries = remember(displayEntries, folderId, manualHiddenKeys) {
        displayEntries.withManualHidden(folderId, manualHiddenKeys)
    }
    var scanningDiscs by remember(folderId) { mutableStateOf(false) }
    val discEntries = remember(visibleEntries, contentMode, showHiddenFiles, showVirtualGalleries) {
        if (contentMode == BrowseContentMode.Music && showVirtualGalleries) {
            visibleEntries + visibleEntries.filterRemoteByContentMode(contentMode, showHiddenFiles)
                .filterIsInstance<BrowseEntryRemote.RegularFile>().filter { it.promotedMusic != null && it.name.endsWith(".iso", true) }
        } else {
            visibleEntries
        }
    }
    val scannedDiscs = rememberVideoDiscs(
        discEntries,
        com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey("smb", sourceId, relativeDir),
        contentMode,
        virtual == BrowseVirtualKind.None && listedDir == relativeDir && (listingSessionCurrent || contentMode == BrowseContentMode.Video || contentMode == BrowseContentMode.Auto),
        showHiddenFiles,
        cacheOnly = !listingSessionCurrent,
        onScanning = { scanningDiscs = it },
    ) { entry ->
        com.hippo.ehviewer.ui.player.InternalVideoSource.Smb(sourceId, joinRemoteArchivePath(relativeDir, "", requireNotNull(entry.pathInFolder())))
    }
    val comics = rememberComicSeries(
        visibleEntries,
        folderId,
        contentMode,
        virtual == BrowseVirtualKind.None && listedDir == relativeDir && listingSessionCurrent,
        showHiddenFiles,
        manualHiddenKeys,
    ).filter { (path, series) ->
        path.contains(search.keyword.trim(), true) || series.name.contains(search.keyword.trim(), true)
    }
    val discs = scannedDiscs.videos.filter { it.name.contains(search.keyword.trim(), ignoreCase = true) }
    val discNames = discs.mapTo(mutableSetOf()) { it.name }
    val allowFolderFallback = filterPreview.explicitMode != contentMode && discs.isEmpty() && comics.isEmpty() && scannedDiscs.ready
    val filteredResult = remember(
        visibleEntries,
        discNames,
        scannedDiscs.audioIsos,
        scannedDiscs.pendingIsos,
        allowFolderFallback,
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
        val taggedEntries = visibleEntries.map { entry ->
            if (entry is BrowseEntryRemote.VideoFile && scannedDiscs.asFile(entry.fileName, contentMode, discNames)) {
                BrowseEntryRemote.RegularFile(entry.name, entry.fileName, entry.size, entry.lastModifiedMs, entry.hidden, entry.manualHidden, entry.virtual)
            } else {
                entry
            }
        }
        val result = when (virtual) {
            // Image-only virtual folder.
            BrowseVirtualKind.PhotoGrid ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterIsInstance<BrowseEntryRemote.RegularFile>()
                        .filter { (showHiddenFiles || !it.isHidden) && isImageFileName(it.fileName.substringAfterLast('/')) }
                        .sortedWith { a, b -> naturalCompare(a.name, b.name) },
                    contentMode,
                )
            // Share names only — no content-mode filter.
            BrowseVirtualKind.RpcShareRoot ->
                BrowseFilteredEntries(
                    if (showHiddenFiles) taggedEntries else taggedEntries.filterNot { it.isHidden },
                    contentMode,
                )
            BrowseVirtualKind.ZipPlainFolder ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterRemoteByContentMode(
                            BrowseContentMode.Folder,
                            showHiddenFiles,
                            showVirtualGalleries,
                            maxVirtualGallerySubfolders,
                            allTypes = liveSearch,
                        )
                        .filterRemoteSmallGalleries(showSmallGalleries, smallGalleryMinPages),
                    BrowseContentMode.Folder,
                )
            BrowseVirtualKind.VideoFolder ->
                BrowseFilteredEntries(
                    taggedEntries
                        .filterRemoteByContentMode(
                            BrowseContentMode.Video,
                            showHiddenFiles,
                            showVirtualGalleries,
                            maxVirtualGallerySubfolders,
                            allTypes = liveSearch,
                        )
                        .filterRemoteSmallGalleries(showSmallGalleries, smallGalleryMinPages),
                    BrowseContentMode.Video,
                )
            BrowseVirtualKind.None ->
                taggedEntries.filterRemoteByContentModeWithFolderFallback(
                    allowFolderFallback = allowFolderFallback,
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
            result.entries.filterByBrowseSearch(search.keyword) { it.name }.mapNotNull { entry ->
                if (result.effectiveMode == BrowseContentMode.Music && entry is BrowseEntryRemote.RegularFile && !scannedDiscs.allowMusic(entry)) return@mapNotNull null
                val origin = (entry as? BrowseEntryRemote.RegularFile)?.promotedMusic ?: return@mapNotNull entry
                if (!com.hippo.ehviewer.library.BrowseManualHidePersist.isHiddenUnderFolder(folderId, "${origin.folder}/${entry.name}", manualHiddenKeys)) {
                    entry
                } else if (showHiddenFiles) {
                    entry.copy(manualHidden = true)
                } else {
                    null
                }
            },
            result.effectiveMode,
        )
    }
    val filteredEntries = filteredResult.entries
    var musicAlbum by remember(folderId, virtual, contentMode) { mutableStateOf<MusicAlbum?>(null) }
    val effectiveContentMode = filteredResult.effectiveMode
    val listMode = rememberEffectiveBrowseLayout(folder = folderId.takeUnless { virtual.isVirtual }, skipAncestorKeys = smbModeSkipAncestors)
    val useGrid = browseUseGrid(listMode, effectiveContentMode, virtual, squareGridLockedOff)
    val scrollLayoutKey = browseScrollLayoutKey(listMode, effectiveContentMode, virtual, squareGridLockedOff)

    val folderImages = remember(filteredEntries) {
        filteredEntries
            .filterIsInstance<BrowseEntryRemote.RegularFile>()
            .filter { isImageFileName(it.fileName.substringAfterLast('/')) }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
    }
    val photoGridKey = if (photoGrid) "$sourceId|${photoGridDir.orEmpty()}" else null
    val folderOrder = rememberFolderOrder(folderId, photoGrid, effectiveContentMode == BrowseContentMode.Music, smbModeSkipAncestors, filterPreview.sort)
    var photoList by remember(photoGridKey) { mutableStateOf(false) }
    val photoGridImages = remember(folderImages, photoGrid, folderOrder.mode, folderOrder.ascending) {
        if (!photoGrid) {
            folderImages
        } else {
            folderImages.sortedPhotoGridPages(
                folderOrder.mode,
                folderOrder.ascending,
                nameOf = { it.name },
                dateOf = { it.lastModifiedMs },
                sizeOf = { it.size },
            )
        }
    }
    LaunchedEffect(photoGridKey, source?.id, entries) {
        if (photoGridKey == null) return@LaunchedEffect
        val src = source ?: return@LaunchedEffect
        val metadata = withIOContext {
            val cached = FolderGalleryIndex.loadSmbDirectFileMetadata(
                src.id,
                SmbGateway.sourceConfigKey(src),
                photoGridDir.orEmpty(),
            )
            val missing = entries.filterIsInstance<BrowseEntryRemote.RegularFile>().any {
                val info = cached[it.fileName]
                (it.size <= 0 && (info?.size ?: 0) <= 0) ||
                    (it.lastModifiedMs <= 0 && (info?.lastModifiedMs ?: 0) <= 0)
            }
            if (!missing) {
                cached
            } else {
                try {
                    FolderGalleryIndex.mergeFileMetadata(cached, SmbGateway.imageFileMetadata(src, SmbPasswordStore.get(src.id), photoGridDir.orEmpty()))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    cached
                }
            }
        }
        if (metadata.isEmpty()) return@LaunchedEffect
        entries = FolderGalleryIndex.stampRemoteFileMetadata(entries, metadata)
    }
    val searchHint = stringResource(R.string.search_bar_hint, title)

    LaunchedEffect(
        searchFolderKey,
        search.submittedKeyword,
        search.submitGeneration,
        showHiddenFiles,
    ) {
        val q = search.submittedKeyword
        if (q.isEmpty()) {
            searchHits = emptyList()
            searching = false
            BrowseSession.clearFolderSearchHits(searchFolderKey)
            return@LaunchedEffect
        }
        val cached = BrowseSession.cachedFolderSearchHits<BrowseEntryRemote>(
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
            val src = source ?: withIOContext { SmbRepository.load(sourceId) }?.also { source = it }
                ?: return@LaunchedEffect
            val password = withIOContext { SmbPasswordStore.get(src.id) }
            if (!ensureLocalNetworkPermission()) return@LaunchedEffect
            searchHits = SmbGateway.searchDirectory(
                src,
                password,
                relativeDir,
                q,
                includeHidden = showHiddenFiles,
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

    /** Detect share/pathPrefix/host edits while this screen stays on the back stack. */
    var lastConfigKey by remember { mutableStateOf<String?>(null) }

    /**
     * Bumped for pull-to-refresh / toolbar refresh / ON_RESUME soft refresh.
     * Path changes are driven solely by [relativeDir] in [LaunchedEffect] — no parallel
     * `launch { reload() }` that can race and leave [loading] stuck true.
     */
    var refreshToken by remember { mutableStateOf(0) }
    var forceNextLoad by remember { mutableStateOf(false) }

    /**
     * Paint session-cache listing immediately when changing path (go up / enter).
     * History → deep folder often has parent listings cached from the original browse;
     * applying them here avoids empty+spinner while the path-keyed effect starts.
     */
    fun applyCachedListing(dir: String): Boolean {
        val cached = BrowseSession.getSmbCachedListing(sourceId, dir) ?: return false
        entries = ZipAsDirListing.presentCachedListing(cached.entries)
        listingSessionCurrent = cached.sessionCurrent
        listedDir = dir
        loading = false
        error = null
        return true
    }

    /**
     * RAM miss/stub → try disk [NetworkFolderIndexCache] so go-up / relaunch paints before
     * network (avoids empty infinite spinner when host I/O is already idle).
     */
    suspend fun hydrateDiskListing(dir: String): Boolean {
        val ram = BrowseSession.getSmbCachedListing(sourceId, dir)
        if (ram?.sessionCurrent == true && !isShallowIncompleteListing(ram.entries)) {
            return applyCachedListing(dir)
        }
        val src = source ?: withIOContext { SmbRepository.load(sourceId) }?.also { source = it }
            ?: return false
        val disk = NetworkFolderIndexCache.loadSmb(
            sourceId,
            SmbGateway.sourceConfigKey(src),
            dir,
        )
        // A process job may have completed while the disk listing was read.
        val latest = BrowseSession.getSmbCachedListing(sourceId, dir) ?: ram
        val selected = selectCachedFolderListing(latest?.entries, latest?.sessionCurrent == true, disk)
            ?: return false
        val (chosen, sessionCurrent) = selected
        val presented = ZipAsDirListing.presentCachedListing(chosen)
        BrowseSession.putSmbListing(sourceId, dir, presented, sessionCurrent = sessionCurrent)
        entries = presented
        listingSessionCurrent = sessionCurrent
        listedDir = dir
        loading = false
        error = null
        return true
    }

    fun requestForceReload() {
        forceNextLoad = true
        activeListingRequest = null
        refreshToken++
    }

    LaunchedEffect(sourceId, relativeDir) {
        BrowseSession.smbMutations.collect { (changedSource, parent) ->
            val current = relativeDir.trim('/')
            if (changedSource == sourceId && (current.isEmpty() || parent == current || parent.startsWith("$current/"))) {
                activeListingRequest = null
                refreshToken++
            }
        }
    }

    var prevZipAsDir by remember { mutableStateOf(browseZipAsDir) }
    LaunchedEffect(browseZipAsDir) {
        if (browseZipAsDir != prevZipAsDir) {
            prevZipAsDir = browseZipAsDir
            if (!browseZipAsDir) {
                ZipAsDirListing.parentSegmentsOfZipBrowsePath(relativeDir)?.let { parent ->
                    updateSegments(parent)
                }
            }
            requestForceReload()
        }
    }

    /*
     * A failed foreground SMB connection used to get only one passive probe. The circuit
     * cooldown was at most 3s, but nothing scheduled the next attempt, so cached folders
     * could remain disconnected until the screen resumed. Retry sequentially (never overlap).
     * The gap is 3s, or longer while the connect guard is backing off, so a down host
     * does not open a TCP or send another mDNS query on every pass. Leaving or pausing
     * the screen cancels the loop.
     */
    LaunchedEffect(
        screenResumed,
        sourceConnectionKey,
        smbConnectionRevision,
        connectionProbeToken,
        loading,
    ) {
        if (!screenResumed || loading) return@LaunchedEffect
        val src = source ?: return@LaunchedEffect
        if (SmbGateway.isSourceConnected(src)) return@LaunchedEffect
        if (!ensureLocalNetworkPermission()) return@LaunchedEffect
        val password = withIOContext { SmbPasswordStore.get(src.id) }
        var attempt = 0
        while (!SmbGateway.isSourceConnected(src)) {
            val cooldown = SmbGateway.connectBackoffRemainingMs(src, password)
            delay(smbReconnectProbeDelayMs(attempt, SMB_RECONNECT_RETRY_DELAY_MS, cooldown))
            if (SmbGateway.isSourceConnected(src)) return@LaunchedEffect
            attempt++
            SmbGateway.refreshConnectionSignal(src, password)
        }
    }

    /*
     * Consume each disconnected -> connected edge once. If this exact folder is still an
     * old disk-hydrated listing, re-enter the normal cache-hit loader so it performs its
     * quick scan and marks the folder session-current. Other connectionRevision changes
     * cannot retrigger it because sourceWasConnected stays true.
     */
    var sourceWasConnected by remember(sourceConnectionKey) {
        mutableStateOf(source?.let { SmbGateway.isSourceConnected(it) } == true)
    }
    LaunchedEffect(
        screenResumed,
        sourceConnectionKey,
        relativeDir,
        smbConnectionRevision,
        networkFolderIndexQuickScanEnabled,
        loading,
    ) {
        val src = source ?: return@LaunchedEffect
        val connected = SmbGateway.isSourceConnected(src)
        val reconnected = connected && !sourceWasConnected
        sourceWasConnected = connected
        if (!screenResumed || loading || !reconnected) return@LaunchedEffect

        val cached = BrowseSession.getSmbCachedListing(sourceId, relativeDir)
        if (networkFolderIndexQuickScanEnabled &&
            cached != null &&
            !cached.sessionCurrent
        ) {
            activeListingRequest = null
            refreshToken++
        } else if (cached == null && entries.isEmpty() && error != null) {
            requestForceReload()
        }
    }

    // Turning Hidden files on: mark listing non-current so slim quick-scan deep-scans
    // shallow-tagged `.nomedia` / dot directories (parity with FolderBrowserScreen).
    var prevShowHidden by remember { mutableStateOf(savedHiddenFiles) }
    LaunchedEffect(savedHiddenFiles, sourceId, relativeDir) {
        if (savedHiddenFiles && !prevShowHidden) {
            BrowseSession.getSmbCachedListing(sourceId, relativeDir)?.let { cached ->
                BrowseSession.putSmbListing(
                    sourceId,
                    relativeDir,
                    cached.entries,
                    sessionCurrent = false,
                )
            }
            activeListingRequest = null
            refreshToken++
        }
        prevShowHidden = savedHiddenFiles
    }

    // Path and photo-grid mode both own a listing: the grid can contain only images,
    // so leaving it at the same path must restore the full folder listing.
    // Previous epoch/ON_RESUME races could ++epoch, early-return without clearing loading,
    // and leave History→up→up stuck on an empty infinite spinner (manual refresh worked).
    val thumbFolderKey = "smb:$sourceId:$relativeDir"
    val thumbFolderKeyNow = rememberUpdatedState(thumbFolderKey)
    LaunchedEffect(explorerWindowId, sourceId, relativeDir, photoGrid, refreshToken) {
        val request = Any()
        activeListingRequest = request
        // New folder, including a side-panel window switch, drops the previous
        // folder's SMB thumb borrows and MMR workers.
        VideoThumbnail.onBrowseFolderChanged(thumbFolderKey)
        ArchiveCoverCache.onBrowseFolderChanged(thumbFolderKey)
        val targetDir = relativeDir
        val force = forceNextLoad
        forceNextLoad = false

        val src = withIOContext { SmbRepository.load(sourceId) }?.also { source = it } ?: run {
            error = "Source missing"
            entries = emptyList()
            listedDir = targetDir
            loading = false
            return@LaunchedEffect
        }
        val configKey = SmbGateway.sourceConfigKey(src)
        val configChanged = lastConfigKey != null && lastConfigKey != configKey
        lastConfigKey = configKey
        if (configChanged) {
            // Path/share changed: drop stack (session already cleared by disconnect).
            if (segments.isNotEmpty()) {
                updateSegments(emptyList())
            }
            entries = emptyList()
            listedDir = null
            // relativeDir will change → this effect is cancelled and restarted at root.
            if (targetDir.isNotEmpty()) {
                loading = false
                refreshing = false
                return@LaunchedEffect
            }
        }

        val loadDir = if (configChanged) "" else targetDir
        val mutationRefresh = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.Smb, sourceId, loadDir)).pending
        // Photo-grid open: same complete index the reader uses — no directory scan.
        // Name-only rows drop size/date; stamp them here so this write cannot wipe
        // a fill that already ran (grid entry never had a file list to keep).
        if (!force && !mutationRefresh && !configChanged && photoGrid) {
            val names = FolderGalleryIndex.loadSmb(src.id, configKey, loadDir)
            if (names != null) {
                val preserved = if (listedDir == loadDir) FolderGalleryIndex.directChildMetadata(entries) else emptyMap()
                val metadata = withIOContext {
                    val cached = FolderGalleryIndex.mergeFileMetadata(
                        preserved,
                        FolderGalleryIndex.loadSmbDirectFileMetadata(src.id, configKey, loadDir),
                    )
                    val missing = names.any { name ->
                        val info = cached[name]
                        info == null || info.size <= 0L || info.lastModifiedMs <= 0L
                    }
                    if (!missing) {
                        cached
                    } else {
                        try {
                            FolderGalleryIndex.mergeFileMetadata(
                                cached,
                                SmbGateway.imageFileMetadata(src, SmbPasswordStore.get(src.id), loadDir),
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            cached
                        }
                    }
                }
                if (activeListingRequest !== request) return@LaunchedEffect
                entries = FolderGalleryIndex.photoGridRemoteFiles(names, metadata)
                listedDir = loadDir
                listingSessionCurrent = true
                loading = false
                refreshing = false
                error = null
                return@LaunchedEffect
            }
        }
        val haveListing = listedDir == loadDir && entries.isNotEmpty()
        // Soft resume (same path, already shown): no full-screen spinner.
        val needSpinner = force || configChanged || !haveListing
        if (needSpinner) loading = true
        if (!force && !configChanged) {
            // Empty/restored entries and shallow RAM must not suppress a disk hit.
            if (!hydrateDiskListing(loadDir) && listedDir != loadDir) entries = emptyList()
        } else if (listedDir != loadDir) {
            entries = emptyList()
        }
        error = null

        // Password decrypt uses Android Keystore — keep it off Main (StrictMode).
        val password = withIOContext { SmbPasswordStore.get(src.id) }
        if (!ensureLocalNetworkPermission()) {
            val denied = LocalNetworkPermission.deniedMessage(context)
            if (entries.isEmpty()) {
                error = denied
                listedDir = loadDir
                listingSessionCurrent = false
                SmbRepository.markError(src.id, denied)
            }
            loading = false
            refreshing = false
            return@LaunchedEffect
        }
        // On cancel (path change / new refreshToken), do NOT clear loading — goUp/enterDir or
        // the replacement effect already owns that flag. Clearing here caused empty+spinner
        // races and could leave a superseded load stuck spinning forever.
        try {
            // Process-scoped list job inside gateway; effect cancel only drops this await.
            val result = SmbGateway.listDirectory(
                src,
                password,
                loadDir,
                useCache = !force && !configChanged,
                onCached = { cached ->
                    if (activeListingRequest === request) {
                        entries = cached
                        listedDir = loadDir
                        listingSessionCurrent =
                            BrowseSession.isSmbListingSessionCurrent(sourceId, loadDir)
                        error = null
                        loading = false
                        refreshing = true
                    }
                },
                onRefreshDone = {
                    if (activeListingRequest === request && listedDir == loadDir) refreshing = false
                },
            )
            // A navigation event can invalidate callbacks before Compose cancels this effect.
            if (activeListingRequest !== request) return@LaunchedEffect
            entries = result
            listedDir = loadDir
            listingSessionCurrent =
                BrowseSession.isSmbListingSessionCurrent(sourceId, loadDir)
            SmbRepository.markOk(src.id)
            error = null
            loading = false
            refreshing = SmbGateway.isListing(sourceId, loadDir)
            if (refreshing) {
                // Re-entering a folder can join a process job whose original
                // callbacks belong to the old screen. Paint its completed cache.
                SmbGateway.awaitListing(sourceId, loadDir)
                if (activeListingRequest !== request) return@LaunchedEffect
                applyCachedListing(loadDir)
                refreshing = false
            }
            if ((force || mutationRefresh) && photoGrid && ZipAsDirListing.splitZipBrowsePath(loadDir) == null) {
                val refreshed = withIOContext {
                    BrowseSession.peekSmbRawChildren(sourceId, loadDir)?.let { children ->
                        FolderGalleryIndex.persistPhotoGridRefresh(ExplorerWindows.Kind.Smb, sourceId, configKey, loadDir, children)
                    }
                }
                if (activeListingRequest !== request) return@LaunchedEffect
                if (refreshed != null) entries = refreshed
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Path changed or refreshToken bumped — new effect owns loading state.
            throw e
        } catch (e: Throwable) {
            if (activeListingRequest !== request) return@LaunchedEffect
            // Keep painted cache on failure; only show error when there is nothing to list.
            if (entries.isEmpty()) {
                error = e.message
                listedDir = loadDir
                listingSessionCurrent = false
                SmbRepository.markError(src.id, e.message ?: "error")
            } else {
                error = null
                listingSessionCurrent =
                    BrowseSession.isSmbListingSessionCurrent(sourceId, loadDir)
            }
            loading = false
            refreshing = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeListingRequest = null
            VideoThumbnail.onBrowseFolderLeftIfCurrent(thumbFolderKeyNow.value)
            ArchiveCoverCache.onBrowseFolderLeftIfCurrent(thumbFolderKeyNow.value)
        }
    }

    // Resume after Manage-sources edit or a real pool drop: soft refresh current path only.
    // Returning from the in-app reader / external player with a live pool keeps the listing.
    // Must not call a free-floating reload that races path changes (see LaunchedEffect above).
    val currentSource = rememberUpdatedState(source)
    DisposableEffect(lifecycleOwner, sourceId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    screenResumed = true
                    val src = currentSource.value
                    if (src == null || !SmbGateway.isSourceConnected(src)) {
                        activeListingRequest = null
                        refreshToken++
                    }
                    connectionProbeToken++
                }
                Lifecycle.Event.ON_PAUSE -> {
                    screenResumed = false
                    connectionProbeToken++
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /**
     * Enter a directory by real relative path under the current listing.
     * [relativeName] may be multi-segment for promoted video leaves (`S/leaf`) —
     * never use display names like `@S-leaf` as path segments.
     */
    fun enterDir(relativeName: String, fromSearch: Boolean = false) {
        search.recordOpenedResult()
        val parts = relativeName.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        setPhotoGrid(null)
        if (fromSearch) {
            if (searchReturnRel == null) searchReturnRel = relativeDir
        } else {
            searchReturnRel = null
            // Deeper navigation owns the stack; do not jump back to History/Library on goUp.
            BrowseSession.setSmbExitToOrigin(sourceId, false)
        }
        val next = segments + parts
        val nextDir = next.joinToString("/")
        enterHopStack = enterHopStack + parts.size
        updateSegments(next)
        if (!applyCachedListing(nextDir)) {
            // Show spinner for uncached child; effect will load.
            entries = emptyList()
            listedDir = null
            loading = true
        }
    }

    /** Overflow "Open folder". No-op when the target is already this listing. */
    fun openBrowseFolder(targetRel: String) {
        if (targetRel.isEmpty()) return
        searchReturnRel = null
        search.close()
        BrowseSession.putFolderSearch(searchFolderKey, search.snapshot())
        enterDir(targetRel)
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

    fun goUp() {
        // Exit photo-grid: parent listing, leave browser (alwaysExitToDir off from
        // History/Library), or clear virtual layer only.
        if (photoGrid) {
            val leaveChild = photoGridOverlay?.enteredFromParent == true
            val exitToOrigin = photoGridOverlay?.exitToOrigin == true
            setPhotoGrid(null)
            when {
                leaveChild -> Unit // Fall through to pop the gallery directory.
                exitToOrigin -> {
                    navigator.popBackStack()
                    return
                }
                else -> {
                    if (!applyCachedListing(relativeDir)) {
                        entries = emptyList()
                        listedDir = null
                        loading = true
                    }
                    return
                }
            }
        }
        // Dir pin from History/Library/Fav with alwaysExitToDir off: leave immediately.
        if (BrowseSession.smbExitToOrigin(sourceId) && searchReturnRel == null) {
            BrowseSession.setSmbExitToOrigin(sourceId, false)
            jumpBackToOrigin()
            return
        }
        val searchOrigin = searchReturnRel
        if (searchOrigin != null) {
            searchReturnRel = null
            val target = FolderSearch.searchReturnDir(searchOrigin, relativeDir)
            if (target != null) {
                val originSegs = target.split('/').filter { it.isNotEmpty() }
                val depthBefore = segments.size
                val hop = if (segments.isEmpty()) {
                    0
                } else {
                    (enterHopStack.lastOrNull() ?: 1).coerceIn(1, segments.size)
                }
                val immediateParent = if (hop == 0) null else segments.dropLast(hop).joinToString("/")
                val writeDeepest = immediateParent != null && target == immediateParent &&
                    FolderBackHistory.shouldWriteDeepest(
                        depthBefore,
                        deepestDepth,
                        landsOnFolder = true,
                    )
                val leavingRel = relativeDir
                val leavingTitle = segments.lastOrNull() ?: source?.displayName ?: "Share"
                val cached = if (listedDir == leavingRel) {
                    entries
                } else {
                    BrowseSession.getSmbListing(sourceId, leavingRel).orEmpty()
                }
                enterHopStack = emptyList()
                updateSegments(originSegs)
                if (writeDeepest) {
                    launchIO {
                        LocalHistory.recordSmbBrowseFolder(
                            sourceId = sourceId,
                            relativePath = leavingRel,
                            title = leavingTitle,
                            thumbKey = LocalHistory.smbBrowseFolderThumbKey(sourceId, leavingRel, cached),
                        )
                    }
                }
                if (!applyCachedListing(target)) {
                    entries = emptyList()
                    listedDir = null
                    loading = true
                }
                return
            }
        }
        if (segments.isNotEmpty()) {
            val depthBefore = segments.size
            val hop = (enterHopStack.lastOrNull() ?: 1).coerceIn(1, segments.size)
            enterHopStack = if (enterHopStack.isNotEmpty()) enterHopStack.dropLast(1) else enterHopStack
            val next = segments.dropLast(hop)
            val nextDir = next.joinToString("/")
            val writeDeepest = FolderBackHistory.shouldWriteDeepest(
                depthBefore,
                deepestDepth,
                landsOnFolder = true,
            )
            val leavingRel = relativeDir
            val leavingTitle = segments.lastOrNull() ?: source?.displayName ?: "Share"
            val cached = if (listedDir == leavingRel) {
                entries
            } else {
                BrowseSession.getSmbListing(sourceId, leavingRel).orEmpty()
            }
            updateSegments(next)
            if (writeDeepest) {
                launchIO {
                    LocalHistory.recordSmbBrowseFolder(
                        sourceId = sourceId,
                        relativePath = leavingRel,
                        title = leavingTitle,
                        thumbKey = LocalHistory.smbBrowseFolderThumbKey(sourceId, leavingRel, cached),
                    )
                }
            }
            // History deep-link parents are often already in session cache — paint now so
            // the second/third go-up never flashes empty+infinite refresh while effect starts.
            if (!applyCachedListing(nextDir)) {
                entries = emptyList()
                listedDir = null
                loading = true
            }
        } else {
            navigator.popBackStack()
        }
    }

    val hideBackToFab by Settings.hideBackToFab.collectAsState()
    var openedDisc by remember(folderId, virtual, contentMode) { mutableStateOf<DiscBrowser?>(null) }
    val disc = openedDisc
    val previewBack = remember(folderId) { FolderPreviewBack() }
    fun onTopBarBack() {
        if (disc != null) {
            openedDisc = disc.parent
            return
        }
        if (musicAlbum != null) {
            musicAlbum = null
            return
        }
        if (folderSelect.selecting) {
            folderSelect.exitSelectMode()
            return
        }
        if (previewBack.handle()) return
        if (hideBackToFab) jumpBackToOrigin() else goUp()
    }

    BackHandler(enabled = searchReturnRel != null || search.active || segments.isNotEmpty() || photoGrid) {
        // Search-section dir enter: first back returns to search, not close-search-in-child.
        if (searchReturnRel == null && search.handleBack { focusManager.clearFocus() }) {
            return@BackHandler
        }
        goUp()
    }
    BackHandler(enabled = folderSelect.selecting) {
        folderSelect.exitSelectMode()
    }

    /** Browse-dir history for the folder on screen. Select mode uses this directly. */
    suspend fun recordListedFolderHistory(sourceId: Long) {
        val folderThumb = LocalHistory.smbBrowseFolderThumbKey(
            sourceId = sourceId,
            relativeDir = relativeDir,
            entries = entries,
        )
        LocalHistory.recordSmbBrowseFolder(
            sourceId = sourceId,
            relativePath = relativeDir,
            title = title,
            thumbKey = folderThumb,
        )
    }

    BindFolderExitHistory {
        source?.id?.let { recordListedFolderHistory(it) }
    }

    /**
     * History path link for the folder currently listed (parent of the opened item).
     * Skipped when that item's file / ebook / gallery history toggle is off.
     */
    suspend fun recordCurrentBrowseFolderHistory(
        sourceId: Long,
        openedName: String,
        asGallery: Boolean = false,
    ) {
        if (!LocalHistory.parentBrowseHistoryAllowed(openedName, asGallery)) return
        recordListedFolderHistory(sourceId)
    }

    LaunchedEffect(folderSelect.selectionEpoch) {
        val sourceId = source?.id ?: return@LaunchedEffect
        if (folderSelect.selectionEpoch == 0) return@LaunchedEffect
        withIOContext { recordListedFolderHistory(sourceId) }
    }

    fun folderEntryProgressGid(entry: BrowseEntryRemote.FolderGallery): Long {
        val src = source ?: return 0L
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            SmbGateway.joinRelativePath(relativeDir, entry.relativeName)
        }
        return stableGalleryId(src.id, "smb:$remote")
    }

    fun openFolderGallery(entry: BrowseEntryRemote.FolderGallery) {
        val src = source ?: return
        ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            SmbGateway.joinRelativePath(relativeDir, entry.relativeName)
        }
        // Same remote cover path as browse [coverFor] → HistoryThumbKey → smb_thumb_cache.
        val coverKey = LocalHistory.zipOrRemoteThumbKey(
            sourceId = src.id,
            listedDir = relativeDir,
            relativeName = entry.relativeName,
            coverFileName = entry.coverFileName,
            smb = true,
        )
        val gid = stableGalleryId(src.id, "smb:$remote")
        val info = BaseGalleryInfo(
            gid = gid,
            // Keep History identity on the reader info so progress FK inserts cannot
            // orphan network galleries (token=local + empty uploader).
            token = SMB_FOLDER_TOKEN,
            title = entry.name,
            pages = if (entry.pageCountCapped) 0 else entry.pageCount,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${remote.trim('/')}",
            category = 2,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, entry.name, asGallery = true)
            LocalHistory.recordSmbFolderGallery(
                sourceId = src.id,
                remoteDir = remote,
                title = entry.name,
                thumbKey = coverKey,
                pages = if (entry.pageCountCapped) 0 else entry.pageCount,
                info = info,
            )
        }
        // When capped or partial, pass empty names so reader re-lists full set
        val names = if (entry.pageCountCapped) emptyList() else entry.imageFileNames
        navToSmbFolderReader(src.id, remote, names, info)
    }

    /**
     * Photo-grid virtual folder for a gallery. Does not change global list/content mode.
     * Back returns to the parent listing (leaves the gallery dir when open entered it).
     */
    fun openFolderGalleryPhotoGrid(entry: BrowseEntryRemote.FolderGallery) {
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            SmbGateway.joinRelativePath(relativeDir, entry.relativeName)
        }
        val entered = entry.relativeName.isNotEmpty()
        val names = FolderGalleryIndex.completeNames(entry)
        val parentCurrent = listingSessionCurrent
        if (entered) {
            enterDir(entry.relativeName)
        }
        // enterDir clears photo grid; re-enable for the target path.
        setPhotoGrid(remote, enteredFromParent = entered)
        // Child gallery: paint the reader file list now so enterDir does not scan.
        // Current-dir overlay keeps the existing listing (leave photo-grid stays here).
        if (entered && names != null) {
            entries = FolderGalleryIndex.photoGridRemoteFiles(names)
            listedDir = remote
            listingSessionCurrent = parentCurrent
            loading = false
            refreshing = false
            error = null
        }
    }

    /** Primary / secondary open for folder galleries based on [Settings.photoGridMode]. */
    fun openFolderGalleryPrimary(entry: BrowseEntryRemote.FolderGallery) {
        search.recordOpenedResult()
        if (photoGridMode) openFolderGalleryPhotoGrid(entry) else openFolderGallery(entry)
    }

    fun openFolderGallerySecondary(entry: BrowseEntryRemote.FolderGallery) {
        search.recordOpenedResult()
        if (photoGridMode) openFolderGallery(entry) else openFolderGalleryPhotoGrid(entry)
    }

    fun openNestedFolderImage(parentRel: String, fileName: String) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) {
            parentRel
        } else {
            SmbGateway.joinRelativePath(relativeDir, parentRel)
        }
        launchIO {
            val password = SmbPasswordStore.get(src.id)
            val names = runCatching {
                SmbGateway.listImageFileNames(src, password, remote)
            }.getOrDefault(emptyList())
            if (names.isEmpty()) return@launchIO
            val page = names.indexOfFirst { it.equals(fileName, ignoreCase = true) }.coerceAtLeast(0)
            val coverKey = names.firstOrNull()?.let { coverName ->
                LocalHistory.zipOrRemoteThumbKey(
                    sourceId = src.id,
                    listedDir = remote,
                    relativeName = "",
                    coverFileName = coverName,
                    smb = true,
                )
            }
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { title }
            val gid = stableGalleryId(src.id, "smb:$remote")
            val info = BaseGalleryInfo(
                gid = gid,
                token = SMB_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${src.id}\u0000${remote.trim('/')}",
                category = 2,
            )
            recordCurrentBrowseFolderHistory(src.id, galleryTitle, asGallery = true)
            LocalHistory.recordSmbFolderGallery(
                sourceId = src.id,
                remoteDir = remote,
                title = galleryTitle,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
            withUIContext {
                navToSmbFolderReader(src.id, remote, names, info, page)
            }
        }
    }

    /**
     * Tap an image (photo-grid virtual folder **or** Folder-mode file row) → reader at that page.
     * Same page list / [HistoryThumbKey] cover path as the photo-grid path.
     */
    fun openFolderImage(file: BrowseEntryRemote.RegularFile) {
        search.recordOpenedResult()
        val src = source ?: return
        val rel = file.fileName.replace('\\', '/').trim('/')
        val fileName = FolderSearch.baseName(rel)
        if (!isImageFileName(fileName)) return
        val parentRel = FolderSearch.parentRelative(rel)
        val inListing = parentRel.isEmpty() &&
            folderImages.any { it.fileName == file.fileName }
        if (!inListing) {
            openNestedFolderImage(parentRel, fileName)
            return
        }
        val images = if (photoGrid) photoGridImages else folderImages
        val page = images.indexOfFirst { it.fileName == file.fileName }.coerceAtLeast(0)
        val names = images.map { it.fileName }
        val coverKey = names.firstOrNull()?.let { coverName ->
            LocalHistory.zipOrRemoteThumbKey(
                sourceId = src.id,
                listedDir = relativeDir,
                relativeName = "",
                coverFileName = coverName,
                smb = true,
            )
        }
        val gid = stableGalleryId(src.id, "smb:$relativeDir")
        val info = BaseGalleryInfo(
            gid = gid,
            token = SMB_FOLDER_TOKEN,
            title = title,
            pages = names.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${relativeDir.trim('/')}",
            category = 2,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, title, asGallery = true)
            LocalHistory.recordSmbFolderGallery(
                sourceId = src.id,
                remoteDir = relativeDir,
                title = title,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
        }
        ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
        navToSmbFolderReader(src.id, relativeDir, names, info, page)
    }

    fun imageCoverFor(file: BrowseEntryRemote.RegularFile): BrowseCover {
        ZipAsDirListing.zipAsDirCoverParts(relativeDir, "", file.fileName)?.let { (zipRel, member) ->
            return BrowseCover.SmbZipMember(sourceId, zipRel, member)
        }
        val remote = if (relativeDir.isEmpty()) {
            file.fileName
        } else {
            SmbGateway.joinRelativePath(relativeDir, file.fileName)
        }
        return BrowseCover.Smb(sourceId, remote)
    }

    fun openPdfInOtherApp(entry: BrowseEntryRemote.ArchiveGallery, usePreferredReader: Boolean = true) {
        if (!isPdfFileName(entry.fileName)) return
        val src = source ?: return
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            // Parent dir + file row (non-dir open).
            recordCurrentBrowseFolderHistory(src.id, entry.fileName)
            LocalHistory.recordSmbFile(src.id, remote, title = entry.name)
            try {
                OpenPdfExternally.openSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = entry.name,
                    usePreferredReader = usePreferredReader,
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(
                        R.string.open_pdf_external_failed,
                        e.message ?: e.toString(),
                    ),
                )
            }
        }
    }

    fun openPdfReader(entry: BrowseEntryRemote.ArchiveGallery) {
        if (!isPdfOrEbookFileName(entry.fileName)) return
        val src = source ?: return
        ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, entry.name)
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "smba:$remoteNorm"),
                token = SMB_ARCHIVE_TOKEN,
                title = entry.name,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.smbArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordSmbStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
            val page = runCatching { EhDB.getReadProgress(info.gid) }.getOrDefault(0)
            try {
                OpenPdfExternally.openInternalSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = entry.name,
                    progressGid = info.gid,
                    startPage = page,
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(
                        R.string.pdf_reader_open_failed,
                        e.message ?: e.toString(),
                    ),
                )
            }
        }
    }

    /**
     * Long-press archive → system "Open with". Tap still opens in-app reader.
     * PDF uses [openPdfInOtherApp].
     */
    fun openArchiveInOtherApp(entry: BrowseEntryRemote.ArchiveGallery) {
        if (isPdfFileName(entry.fileName)) {
            openPdfInOtherApp(entry)
            return
        }
        val src = source ?: return
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, entry.name)
            LocalHistory.recordSmbFile(src.id, remote, title = entry.name)
            try {
                OpenFileExternally.openSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = entry.name,
                    mimeType = mimeTypeForFileName(entry.name),
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) +
                        " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openInternalDocument(fileName: String) {
        val src = source ?: return
        ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordSmbFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.playDocumentSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.pdf_reader_open_failed, e.message ?: e.toString()),
                )
            }
        }
    }

    fun openExternalFile(fileName: String, asFile: Boolean = false, usePreferredPlayer: Boolean = true) {
        search.recordOpenedResult()
        val src = source ?: return
        // fileName may be multi-segment for promoted single-video rows (`S/leaf/movie.mp4`).
        // Launch with the real basename so MIME and player title stay correct.
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            // Parent dir + file/video row (non-dir open).
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordSmbFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.openSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    asFile = asFile,
                    usePreferredPlayer = usePreferredPlayer,
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openSmbHtml(fileName: String, incognito: Boolean) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordSmbFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.openSmbHtml(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    incognito = incognito,
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openListedFile(fileName: String) {
        search.recordOpenedResult()
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        if (OpenFileExternally.shouldOpenHtmlInBrowser(leaf)) {
            openSmbHtml(fileName, incognito = Settings.openHtmlInIncognito.value)
        } else if (isPdfOrEbookFileName(leaf)) {
            openInternalDocument(fileName)
        } else {
            openExternalFile(fileName)
        }
    }

    fun copySmbHtmlUrl(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            try {
                val uri = OpenFileExternally.ensureSmbHtmlHttpUri(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                )
                withUIContext {
                    with(context) { addTextToClipboard(uri.toString()) }
                }
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    /** In-app Media3 player. */
    fun playVideo(fileName: String) {
        search.recordOpenedResult()
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordSmbFile(src.id, remote, title = actualName)
        }
        launchIO {
            try {
                OpenFileExternally.playSmb(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    playlistRemoteFiles = entries
                        .filterIsInstance<BrowseEntryRemote.VideoFile>()
                        .map { SmbGateway.joinRelativePath(relativeDir, it.fileName) },
                )
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    /** Primary action: Media3 when [Settings.useMedia3Player] is on (unless skipped as unsupported), else external. */
    fun openVideoPrimary(fileName: String) {
        val inApp = remoteFolderVideoUsesMedia3(
            media3 = Settings.useMedia3Player.value,
            longPress = false,
            skipUnsupported = shouldSkipMedia3UnsupportedVideo(fileName),
        )
        if (inApp) playVideo(fileName) else openExternalFile(fileName)
    }

    /** Long-press: opposite of [openVideoPrimary]. */
    fun openVideoSecondary(fileName: String) {
        val inApp = remoteFolderVideoUsesMedia3(
            media3 = Settings.useMedia3Player.value,
            longPress = true,
            skipUnsupported = shouldSkipMedia3UnsupportedVideo(fileName),
        )
        if (inApp) playVideo(fileName) else openExternalFile(fileName)
    }

    fun openArchive(entry: BrowseEntryRemote.ArchiveGallery, skipPdfPrimary: Boolean = false) {
        search.recordOpenedResult()
        val src = source ?: return
        if (!skipPdfPrimary && OpenFileExternally.shouldOpenHtmlInBrowser(entry.fileName)) {
            openSmbHtml(entry.fileName, incognito = Settings.openHtmlInIncognito.value)
            return
        }
        if (!skipPdfPrimary && isEbookFileName(entry.fileName)) {
            openPdfReader(entry)
            return
        }
        if (!skipPdfPrimary && isPdfFileName(entry.fileName)) {
            when (Settings.pdfReaderMode.value) {
                PdfReaderMode.PDF -> {
                    openPdfReader(entry)
                    return
                }
                PdfReaderMode.EXTERNAL -> {
                    openPdfInOtherApp(entry)
                    return
                }
                else -> Unit
            }
        }
        if (browseZipAsDir && isZipArchiveFileName(entry.fileName)) {
            enterDir(entry.fileName)
            return
        }
        // fileName is only the basename from the current listing — join with the folder we are in.
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            try {
                // Parent browse dir (not gated by file/gallery prefs) + file row.
                recordCurrentBrowseFolderHistory(src.id, entry.name)
                ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
                // Stream ZIP/CBZ/TAR/CBT/EPUB, solid RAR/CBR/7z, or document extract.
                if (isStreamableArchiveFileName(entry.fileName) ||
                    isSolidArchiveFileName(entry.fileName) ||
                    isDocumentFileName(entry.fileName)
                ) {
                    val remoteNorm = remote.trim('/')
                    val coverKey = HistoryThumbKey.smbArchive(src.id, remoteNorm)
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(src.id, "smba:$remoteNorm"),
                        token = SMB_ARCHIVE_TOKEN,
                        title = entry.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = coverKey,
                        uploader = "${src.id}\u0000$remoteNorm",
                        category = 1,
                    )
                    LocalHistory.ensureGalleryForProgress(info)
                    LocalHistory.recordSmbStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
                    withUIContext {
                        navigator.navigate(
                            ReaderScreenDestination(
                                ReaderScreenArgs.SmbStreamArchive(
                                    sourceId = src.id,
                                    remotePath = remoteNorm,
                                    info = info,
                                    skipPdfPrimary = skipPdfPrimary,
                                ),
                            ),
                        ) { launchSingleTop = true }
                    }
                    return@launchIO
                }
                // Other archive types: download whole archive then open as local.
                val password = SmbPasswordStore.get(src.id)
                var allowLarge = false
                while (true) {
                    try {
                        val result = RemoteArchiveOpen.ensureSmbArchive(
                            source = src,
                            password = password,
                            remoteRelativeFile = remote,
                            allowLarge = allowLarge,
                            onWillDownload = {
                                snackbar(string(R.string.archive_downloading))
                            },
                        )
                        LocalHistory.recordLocalArchive(
                            result.path.toString(),
                            title = entry.name,
                        )
                        withUIContext {
                            navToReader(result.path.toString())
                        }
                        return@launchIO
                    } catch (e: ArchiveTooLargeException) {
                        val miB = (e.sizeBytes / (1024 * 1024)).toInt()
                        val limit = (ARCHIVE_DOWNLOAD_WARN_BYTES / (1024 * 1024)).toInt()
                        awaitConfirmationOrCancel(title = R.string.archive_large_title) {
                            Text(string(R.string.archive_large_message, miB, limit))
                        }
                        allowLarge = true
                    }
                }
            } catch (_: CancellationException) {
                // User cancelled large-archive confirm or left the screen.
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(string(R.string.archive_download_failed, e.message ?: e.toString()))
            }
        }
    }

    fun openPdfSecondary(entry: BrowseEntryRemote.ArchiveGallery) {
        when (Settings.pdfReaderMode.value) {
            PdfReaderMode.AUTO -> {
                val src = source ?: return
                val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
                OpenPdfBySettings.launchOtherBuiltin(
                    context,
                    ReaderScreenArgs.SmbStreamArchive(sourceId = src.id, remotePath = remote.trim('/')),
                )
            }
            PdfReaderMode.PDF, PdfReaderMode.EXTERNAL -> openArchive(entry, skipPdfPrimary = true)
            else -> openPdfReader(entry)
        }
    }

    fun openArchiveSecondary(entry: BrowseEntryRemote.ArchiveGallery) {
        search.recordOpenedResult()
        if (isPdfOrEbookFileName(entry.fileName)) {
            openPdfSecondary(entry)
        } else {
            openArchiveInOtherApp(entry)
        }
    }

    fun notSupportedAction() {
        launch { snackbar(context.getString(R.string.browse_action_not_supported)) }
    }

    fun copySmbVideoUrl(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            try {
                val uri = OpenFileExternally.ensureSmbVideoHttpUri(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                )
                withUIContext {
                    with(context) { addTextToClipboard(uri.toString()) }
                }
            } catch (e: Throwable) {
                if (e.isZipMemberTooLarge()) return@launchIO
                snackbar(
                    context.getString(R.string.browse_open_failed) + " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun smbConvertAction(fileName: String): (suspend (StillExportTarget) -> Unit)? {
        if (!isStillExportFileName(fileName)) return null
        val src = source ?: return null
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        return { target -> with(context) { convertSmbStill(src.id, remote, leaf, target) } }
    }

    fun saveSmbFile(fileName: String, displayName: String = fileName.substringAfterLast('/')) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            with(context) { BrowseSaveAs.saveSmbFile(src.id, remote, displayName) }
        }
    }

    fun shareSmbFile(fileName: String, displayName: String = fileName.substringAfterLast('/')) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            with(context) { BrowseSaveAs.shareSmbFile(src.id, remote, displayName) }
        }
    }

    fun saveSmbFolder(relativeName: String, displayName: String = relativeName.substringAfterLast('/')) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) relativeName else SmbGateway.joinRelativePath(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        launchIO {
            with(context) { BrowseSaveAs.saveSmbFolder(src.id, remote, name) }
        }
    }

    fun shareSmbViaHttp(block: suspend () -> HttpShareItem) {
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

    fun smbHttpShareFile(fileName: String): (() -> Unit)? {
        val src = source ?: return null
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        return {
            shareSmbViaHttp {
                HttpShare.startSmbFile(
                    context,
                    src.id,
                    remote,
                    actualName,
                    mimeTypeForFileName(actualName),
                )
            }
        }
    }

    fun smbHttpShareFolder(
        relativeName: String,
        displayName: String = relativeName.substringAfterLast('/'),
        gallery: Boolean = false,
    ): (() -> Unit)? {
        val src = source ?: return null
        val remote = if (relativeDir.isEmpty()) relativeName else SmbGateway.joinRelativePath(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        HttpShare.zipFileRelativeForFolderShare(remote)?.let { zipRel ->
            val zipName = zipRel.substringAfterLast('/').ifEmpty { name }
            return {
                shareSmbViaHttp {
                    HttpShare.startSmbFile(
                        context,
                        src.id,
                        zipRel,
                        zipName,
                        mimeTypeForFileName(zipName),
                    )
                }
            }
        }
        return {
            shareSmbViaHttp { HttpShare.startSmbFolder(context, src.id, remote, name, gallery = gallery) }
        }
    }

    fun smbShortcut(child: String, isDirectory: Boolean, label: String): FolderShortcutTarget? {
        val id = source?.id ?: return null
        return FolderShortcutTarget(
            kind = FolderHomeShortcut.KIND_SMB,
            ownerId = id,
            path = FolderHomeShortcut.folderPath(relativeDir, child, isDirectory),
            label = label.substringAfterLast('/').ifBlank { label },
        )
    }

    fun smbKey(id: String): String = "smb:$sourceId:$relativeDir|$id"

    fun remoteSelectId(entry: BrowseEntryRemote): String = when (entry) {
        is BrowseEntryRemote.Directory -> smbKey("d:${entry.relativeName}")
        is BrowseEntryRemote.FolderGallery -> smbKey("g:${entry.relativeName}")
        is BrowseEntryRemote.ArchiveGallery -> smbKey(
            "a:${joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName)}",
        )
        is BrowseEntryRemote.VideoFile -> smbKey("v:${entry.fileName}")
        is BrowseEntryRemote.RegularFile -> smbKey("f:${entry.fileName}")
    }

    fun smbShareFileStart(fileName: String): (suspend (HttpSelectionListing) -> Unit)? {
        val src = source ?: return null
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        return listing@{ listing ->
            val source = SmbRepository.load(src.id) ?: return@listing
            listing.addFile(actualName, network = true) { unique ->
                OpenFileExternally.smbFileEntry(
                    source,
                    SmbPasswordStore.get(src.id),
                    remote,
                    unique,
                    mimeTypeForFileName(actualName),
                    sizeBytes = -1L,
                )
            }
        }
    }

    fun smbShareFolderStart(
        relativeName: String,
        displayName: String = relativeName.substringAfterLast('/'),
        gallery: Boolean = false,
    ): (suspend (HttpSelectionListing) -> Unit)? {
        val src = source ?: return null
        val remote = if (relativeDir.isEmpty()) relativeName else SmbGateway.joinRelativePath(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        HttpShare.zipFileRelativeForFolderShare(remote)?.let { zipRel ->
            val zipName = zipRel.substringAfterLast('/').ifEmpty { name }
            return listing@{ listing ->
                val source = SmbRepository.load(src.id) ?: return@listing
                listing.addFile(zipName, network = true) { unique ->
                    OpenFileExternally.smbFileEntry(
                        source,
                        SmbPasswordStore.get(src.id),
                        zipRel,
                        unique,
                        mimeTypeForFileName(zipName),
                        sizeBytes = -1L,
                    )
                }
            }
        }
        return listing@{ listing ->
            val source = SmbRepository.load(src.id) ?: return@listing
            val base = OpenFileExternally.smbHtmlDirSource(source, SmbPasswordStore.get(src.id), remote)
            listing.addFolder(
                name,
                if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base,
                network = true,
            )
        }
    }

    fun smbConvertStill(fileName: String): (suspend (okio.Path, com.hippo.ehviewer.image.hdr.StillExportTarget) -> Boolean)? {
        if (!isStillExportFileName(fileName)) return null
        val src = source ?: return null
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        return { dir, target ->
            exportStillToDirectory(leaf, target, dir) { BrowseSaveAs.stageSmbForConvert(src.id, remote) }
        }
    }

    suspend fun rememberSmbFolderGallery(entry: BrowseEntryRemote.FolderGallery) {
        val src = source ?: return
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            SmbGateway.joinRelativePath(relativeDir, entry.relativeName)
        }
        val coverKey = LocalHistory.zipOrRemoteThumbKey(
            sourceId = src.id,
            listedDir = relativeDir,
            relativeName = entry.relativeName,
            coverFileName = entry.coverFileName,
            smb = true,
        )
        val pages = if (entry.pageCountCapped) 0 else entry.pageCount
        val info = BaseGalleryInfo(
            gid = stableGalleryId(src.id, "smb:$remote"),
            token = SMB_FOLDER_TOKEN,
            title = entry.name,
            pages = pages,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${remote.trim('/')}",
            category = 2,
        )
        recordCurrentBrowseFolderHistory(src.id, entry.name, asGallery = true)
        LocalHistory.recordSmbFolderGallery(src.id, remote, entry.name, coverKey, pages, info)
    }

    suspend fun rememberSmbImage(file: BrowseEntryRemote.RegularFile) {
        val src = source ?: return
        val rel = file.fileName.replace('\\', '/').trim('/')
        val fileName = FolderSearch.baseName(rel)
        if (!isImageFileName(fileName)) return
        val parentRel = FolderSearch.parentRelative(rel)
        val inListing = parentRel.isEmpty() && folderImages.any { it.fileName == file.fileName }
        if (!inListing) {
            val remote = if (relativeDir.isEmpty()) parentRel else SmbGateway.joinRelativePath(relativeDir, parentRel)
            val password = SmbPasswordStore.get(src.id)
            val names = runCatching { SmbGateway.listImageFileNames(src, password, remote) }.getOrDefault(emptyList())
            if (names.isEmpty()) return
            val coverKey = names.firstOrNull()?.let { coverName ->
                LocalHistory.zipOrRemoteThumbKey(src.id, remote, "", coverName, smb = true)
            }
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { title }
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "smb:$remote"),
                token = SMB_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${src.id}\u0000${remote.trim('/')}",
                category = 2,
            )
            recordCurrentBrowseFolderHistory(src.id, galleryTitle, asGallery = true)
            LocalHistory.recordSmbFolderGallery(src.id, remote, galleryTitle, coverKey, names.size, info)
            return
        }
        val images = if (photoGrid) photoGridImages else folderImages
        val names = images.map { it.fileName }
        val coverKey = names.firstOrNull()?.let { coverName ->
            LocalHistory.zipOrRemoteThumbKey(src.id, relativeDir, "", coverName, smb = true)
        }
        val info = BaseGalleryInfo(
            gid = stableGalleryId(src.id, "smb:$relativeDir"),
            token = SMB_FOLDER_TOKEN,
            title = title,
            pages = names.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${relativeDir.trim('/')}",
            category = 2,
        )
        recordCurrentBrowseFolderHistory(src.id, title, asGallery = true)
        LocalHistory.recordSmbFolderGallery(src.id, relativeDir, title, coverKey, names.size, info)
    }

    suspend fun rememberSmbFile(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        recordCurrentBrowseFolderHistory(src.id, actualName)
        LocalHistory.recordSmbFile(src.id, remote, title = actualName)
    }

    fun recordDirectoryOpened(name: String, coverFileName: String?) {
        val src = source ?: return
        launchIO {
            LocalHistory.recordSmbBrowseFolder(
                sourceId = src.id,
                relativePath = dirRelative(name),
                title = name.substringAfterLast('/'),
                thumbKey = LocalHistory.zipOrRemoteThumbKey(src.id, relativeDir, name, coverFileName, smb = true),
            )
        }
    }

    fun recordFileOpened(fileName: String) {
        launchIO {
            val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
            val image = entries.filterIsInstance<BrowseEntryRemote.RegularFile>().firstOrNull { it.fileName == fileName }
            if (image != null && isImageFileName(leaf)) rememberSmbImage(image) else rememberSmbFile(fileName)
        }
    }

    fun recordArchiveOpened(entry: BrowseEntryRemote.ArchiveGallery) {
        val src = source ?: return
        launchIO {
            val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
            val externalPdf = isPdfFileName(entry.fileName) &&
                !isEbookFileName(entry.fileName) &&
                Settings.pdfReaderMode.value == PdfReaderMode.EXTERNAL
            if (OpenFileExternally.shouldOpenHtmlInBrowser(entry.fileName)) {
                rememberSmbFile(entry.fileName)
                return@launchIO
            }
            if (externalPdf) {
                recordCurrentBrowseFolderHistory(src.id, entry.fileName)
                LocalHistory.recordSmbFile(src.id, remote, title = entry.name)
                return@launchIO
            }
            if (browseZipAsDir && isZipArchiveFileName(entry.fileName) && !isPdfOrEbookFileName(entry.fileName)) {
                LocalHistory.recordSmbBrowseFolder(src.id, dirRelative(entry.fileName), entry.name)
                return@launchIO
            }
            recordCurrentBrowseFolderHistory(src.id, entry.name)
            if (!isPdfOrEbookFileName(entry.fileName) &&
                !isStreamableArchiveFileName(entry.fileName) &&
                !isSolidArchiveFileName(entry.fileName) &&
                !isDocumentFileName(entry.fileName)
            ) {
                LocalHistory.recordSmbFile(src.id, remote, title = entry.name)
                return@launchIO
            }
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "smba:$remoteNorm"),
                token = SMB_ARCHIVE_TOKEN,
                title = entry.name,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.smbArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordSmbStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
        }
    }

    fun dirOverflow(
        name: String,
        coverFileName: String? = null,
        virtual: Boolean = false,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Common,
        folderModeTarget = BrowseFolderId.smb(sourceId, dirRelative(name)).takeUnless { virtual },
        favorited = isDirFavorite(name),
        onFavorite = { toggleDirFavorite(name, coverFileName) },
        pinnedAsLibraryTab = com.hippo.ehviewer.library.LibraryPinnedTabs.contains(smbLibraryTabKey(name), music = isSmbMusicTab(name)),
        onToggleLibraryTab = { toggleSmbLibraryTab(name) },
        onSaveAs = { saveSmbFolder(name) },
        onShareViaHttp = smbHttpShareFolder(name),
        onOpenFolder = {
            openBrowseFolder(FolderSearch.openFolderTarget(name, isDirectory = true, virtual = virtual))
        },
        onOpenInNewTab = { openRemoteFolderInNewTab(name) },
        onSaveMusicFolder = if (virtual || com.hippo.ehviewer.library.ZipAsDirListing.splitZipBrowsePath(relativeDirForMode) != null) null else { artist -> com.hippo.ehviewer.ui.music.saveMusicFolder(context, folderId, name, null, artist) },
        onSaveToPaths = { saveRemoteFolderToPaths(name) },
        shortcut = smbShortcut(name, true, name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordDirectoryOpened(name, coverFileName) },
    ).selectable(
        smbKey("d:$name"),
        name.substringAfterLast('/'),
        isFolder = true,
        shareHttp = smbShareFolderStart(name),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Smb, sourceId, SmbGateway.joinRelativePath(relativeDir, name)),
        listLine = BrowseListLine(
            typeLabel = browseZipAsDirTypeLabel(name, name.substringAfterLast('/')) ?: "Dir",
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, name, manualHiddenKeys)

    fun folderGalleryOverflow(entry: BrowseEntryRemote.FolderGallery) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Gallery,
        folderModeTarget = BrowseFolderId.smb(sourceId, dirRelative(entry.relativeName)).takeUnless { entry.virtual },
        galleryImageNames = entry.imageFileNames.takeIf { it.isNotEmpty() },
        favorited = isDirFavorite(entry.relativeName),
        onFavorite = { toggleDirFavorite(entry.relativeName, entry.coverFileName) },
        pinnedAsLibraryTab = com.hippo.ehviewer.library.LibraryPinnedTabs.contains(smbLibraryTabKey(entry.relativeName), music = isSmbMusicTab(entry.relativeName)),
        onToggleLibraryTab = { toggleSmbLibraryTab(entry.relativeName) },
        onRead = { openFolderGallery(entry) },
        onPhotoGrid = { openFolderGalleryPhotoGrid(entry) },
        onSaveAs = { saveSmbFolder(entry.relativeName, entry.name) },
        onShareViaHttp = smbHttpShareFolder(entry.relativeName, entry.name, gallery = true),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(
                    entry.relativeName,
                    isDirectory = true,
                    virtual = entry.virtual,
                ),
            )
        },
        onOpenInNewTab = { openRemoteFolderInNewTab(entry.relativeName) },
        onSaveToPaths = { saveRemoteFolderToPaths(entry.relativeName) },
        shortcut = smbShortcut(entry.relativeName, true, entry.name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { launchIO { rememberSmbFolderGallery(entry) } },
    ).selectable(
        smbKey("g:${entry.relativeName}"),
        entry.name,
        isFolder = true,
        shareHttp = smbShareFolderStart(entry.relativeName, entry.name, gallery = true),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Smb, sourceId, SmbGateway.joinRelativePath(relativeDir, entry.relativeName)),
        removalSource = if (browseZipAsDir && entry.relativeName.isEmpty() && isZipArchiveFileName(relativeDir.substringAfterLast('/'))) {
            TransferLocation(ExplorerWindows.Kind.Smb, sourceId, "$relativeDir/.")
        } else {
            null
        },
        listLine = BrowseListLine(
            typeLabel = browseZipAsDirTypeLabel(entry.relativeName, entry.name) ?: "Folder",
            sizeBytes = entry.size,
            pageCount = if (showGalleryPages) entry.pageCount else 0,
            pageCountCapped = showGalleryPages && entry.pageCountCapped,
            lastModifiedMs = entry.lastModifiedMs,
            progressGid = folderEntryProgressGid(entry),
        ),
    ).manualHideable(folderId, entry.relativeName, manualHiddenKeys)

    fun archiveOverflow(entry: BrowseEntryRemote.ArchiveGallery): BrowseOverflowActions {
        val remote = joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName)
        return (
            if (isPdfOrEbookFileName(entry.fileName)) {
                BrowseOverflowActions(
                    kind = BrowseOverflowKind.Pdf,
                    onRead = { openArchive(entry, skipPdfPrimary = true) },
                    onPlay = { openPdfReader(entry) },
                    onExternalPlayer = {
                        if (isPdfFileName(entry.fileName)) {
                            openPdfInOtherApp(entry)
                        } else {
                            openArchiveInOtherApp(entry)
                        }
                    },
                    onOpenWith = {
                        if (isPdfFileName(entry.fileName)) {
                            openPdfInOtherApp(entry, usePreferredReader = false)
                        } else {
                            openArchiveInOtherApp(entry)
                        }
                    },
                    onSaveAs = {
                        saveSmbFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShare = {
                        shareSmbFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShareViaHttp = smbHttpShareFile(
                        joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                    ),
                    onOpenFolder = {
                        openBrowseFolder(
                            FolderSearch.openFolderTarget(
                                joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                                isDirectory = false,
                            ),
                        )
                    },
                    shortcut = smbShortcut(
                        joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                        false,
                        entry.fileName,
                    ),
                    onUnsupported = { notSupportedAction() },
                )
            } else {
                BrowseOverflowActions(
                    kind = BrowseOverflowKind.Gallery,
                    onRead = { openArchive(entry) },
                    onOpenWith = { openArchiveInOtherApp(entry) },
                    onSaveAs = {
                        saveSmbFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShare = {
                        shareSmbFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShareViaHttp = smbHttpShareFile(
                        joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                    ),
                    onOpenFolder = {
                        openBrowseFolder(
                            FolderSearch.openFolderTarget(
                                joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                                isDirectory = false,
                            ),
                        )
                    },
                    shortcut = smbShortcut(
                        joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                        false,
                        entry.fileName,
                    ),
                    onUnsupported = { notSupportedAction() },
                )
            }
            ).selectable(
            smbKey("a:$remote"),
            entry.name,
            shareHttp = smbShareFileStart(remote),
            uploadSource = TransferLocation(ExplorerWindows.Kind.Smb, sourceId, SmbGateway.joinRelativePath(relativeDir, remote)),
            listLine = BrowseListLine(
                typeLabel = browseFileExtensionLabel(entry.fileName),
                sizeBytes = entry.size,
                pageCount = if (showGalleryPages) entry.pageCount else 0,
                lastModifiedMs = entry.lastModifiedMs,
            ),
        ).copy(recordOpen = { recordArchiveOpened(entry) }).manualHideable(folderId, remote, manualHiddenKeys)
    }

    fun videoOverflow(
        fileName: String,
        virtual: Boolean = false,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Video,
        onPlay = { playVideo(fileName) },
        onExternalPlayer = { openExternalFile(fileName) },
        onCopyUrl = { copySmbVideoUrl(fileName) },
        onOpenWith = { openExternalFile(fileName, usePreferredPlayer = false) },
        onSaveAs = { saveSmbFile(fileName) },
        onShare = { shareSmbFile(fileName) },
        onShareViaHttp = smbHttpShareFile(fileName),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(fileName, isDirectory = false, virtual = virtual),
            )
        },
        shortcut = smbShortcut(fileName, false, fileName),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordFileOpened(fileName) },
    ).selectable(
        smbKey("v:$fileName"),
        fileName.substringAfterLast('/'),
        shareHttp = smbShareFileStart(fileName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Smb, sourceId, SmbGateway.joinRelativePath(relativeDir, fileName)),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(fileName),
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, fileName, manualHiddenKeys)

    /** Regular-file MOBI/AZW/AZW3 image reader. Gallery extract, not the text ebook. */
    fun openMobiImageReader(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else SmbGateway.joinRelativePath(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            ReaderGalleryPlaylist.setFromSmbBrowse(src.id, relativeDir, entries)
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "smba:$remoteNorm"),
                token = SMB_ARCHIVE_TOKEN,
                title = actualName,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.smbArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordSmbStreamArchive(src.id, remoteNorm, title = actualName, info = info)
            withUIContext {
                navigator.navigate(
                    ReaderScreenDestination(
                        ReaderScreenArgs.SmbStreamArchive(
                            sourceId = src.id,
                            remotePath = remoteNorm,
                            info = info,
                            skipPdfPrimary = true,
                        ),
                    ),
                ) { launchSingleTop = true }
            }
        }
    }

    fun fileOverflow(
        fileName: String,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ) = (
        if (isHtmlFileName(fileName)) {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Webpage,
                onOpenInBrowser = { openSmbHtml(fileName, incognito = false) },
                onOpenIncognito = { openSmbHtml(fileName, incognito = true) },
                onPlay = { openInternalDocument(fileName) },
                onCopyUrl = { copySmbHtmlUrl(fileName) },
                onOpenWith = { openExternalFile(fileName, asFile = true) },
                onSaveAs = { saveSmbFile(fileName) },
                onShare = { shareSmbFile(fileName) },
                onShareViaHttp = smbHttpShareFile(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = smbShortcut(fileName, false, fileName),
                onUnsupported = { notSupportedAction() },
            )
        } else if (isPdfOrEbookFileName(fileName)) {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Pdf,
                onRead = if (isMobiContainerFileName(fileName)) {
                    { openMobiImageReader(fileName) }
                } else {
                    null
                },
                onPlay = { openInternalDocument(fileName) },
                onExternalPlayer = {
                    val src = source
                    if (src != null && isPdfFileName(fileName)) {
                        val remote = if (relativeDir.isEmpty()) {
                            fileName
                        } else {
                            SmbGateway.joinRelativePath(relativeDir, fileName)
                        }
                        launchIO {
                            recordCurrentBrowseFolderHistory(src.id, fileName)
                            LocalHistory.recordSmbFile(src.id, remote, title = fileName.substringAfterLast('/'))
                            try {
                                OpenPdfExternally.openSmb(
                                    context = context,
                                    sourceId = src.id,
                                    remoteRelativeFile = remote,
                                    displayName = fileName.substringAfterLast('/').substringAfterLast('\\'),
                                )
                            } catch (e: Throwable) {
                                if (e.isZipMemberTooLarge()) return@launchIO
                                snackbar(
                                    context.getString(
                                        R.string.open_pdf_external_failed,
                                        e.message ?: e.toString(),
                                    ),
                                )
                            }
                        }
                    } else if (!isPdfFileName(fileName)) {
                        openExternalFile(fileName)
                    }
                },
                onOpenWith = { openExternalFile(fileName, asFile = true) },
                onSaveAs = { saveSmbFile(fileName) },
                onShare = { shareSmbFile(fileName) },
                onShareViaHttp = smbHttpShareFile(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = smbShortcut(fileName, false, fileName),
                onUnsupported = { notSupportedAction() },
            )
        } else {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Common,
                onOpenWith = { openExternalFile(fileName, asFile = true) },
                onSaveAs = { saveSmbFile(fileName) },
                onShare = { shareSmbFile(fileName) },
                onShareViaHttp = smbHttpShareFile(fileName),
                onConvert = smbConvertAction(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = smbShortcut(fileName, false, fileName),
                onUnsupported = { notSupportedAction() },
            )
        }
        ).selectable(
        smbKey("f:$fileName"),
        fileName.substringAfterLast('/'),
        shareHttp = smbShareFileStart(fileName),
        convertStill = smbConvertStill(fileName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.Smb, sourceId, SmbGateway.joinRelativePath(relativeDir, fileName)),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(fileName),
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, fileName, manualHiddenKeys).copy(recordOpen = { recordFileOpened(fileName) })

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth()) {
                TopAppBar(
                    title = {
                        if (search.active) {
                            BrowseTopBarSearchField(state = search, hint = searchHint)
                        } else {
                            BrowseTopBarFolderTitle(disc?.name ?: musicAlbum?.title ?: title, onClick = scrollToTop::scroll)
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
                            filterPreview = filterPreview,
                            // Virtual layers: list/grid + toggles only (no content-mode persist).
                            folder = if (virtual.isVirtual) null else folderId,
                            virtualGalleriesFolder = if (virtual == BrowseVirtualKind.RpcShareRoot) null else folderId,
                            skipAncestorKeys = smbModeSkipAncestors,
                            hideContentModes = virtual.hideContentModes,
                            tempContentMode = effectiveContentMode.takeIf { !virtual.isVirtual && it != contentMode },
                            sortOrder = folderOrder,
                            ephemeralUseList = if (photoGrid) photoList else null,
                            onEphemeralLayout = if (photoGrid) ({ photoList = it }) else null,
                        )
                        IconButton(
                            enabled = refreshEnabled,
                            onClick = {
                                refreshing = true
                                source?.let { SmbGateway.refreshNameLookup(it) }
                                requestForceReload()
                            },
                            shapes = IconButtonDefaults.shapes(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
                BrowseFolderSearchHistory(search)
            }
        },
        floatingActionButton = {
            // Compact phones without persistent main nav: shortcut FAB.
            // Settings → Hide Back-to FAB: hide and map top-bar back to the same jump.
            // Visibility follows enterAlways top-bar scroll (same collapsedFraction).
            if (LocalShowNavShortcutFab.current && !hideBackToFab) {
                FolderBackFab(showScrollFab) {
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
            var scanningMusic by remember(folderId) { mutableStateOf(false) }
            PullToRefreshBox(
                isRefreshing = refreshing || loading || scanningMusic || scanningDiscs,
                onRefresh = {
                    refreshing = true
                    source?.let { SmbGateway.prepareUserRefresh(it) }
                    requestForceReload()
                },
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .browseSearchClearFocusOnInteract(search)
                    .then(scrollToTop.fadeModifier()),
            ) {
                when {
                    !scannedDiscs.ready || (loading && (entries.isEmpty() || listedDir != relativeDir)) -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularWavyProgressIndicator()
                        }
                    }
                    error != null && displayEntries.isEmpty() -> {
                        BrowseEmptyHint(string(R.string.smb_listing_error, error!!))
                    }
                    displayEntries.isEmpty() && searchHits.isEmpty() && !searching -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    discs.isEmpty() && comics.isEmpty() && filteredEntries.isEmpty() && searchHits.isEmpty() && !searching &&
                        search.submittedKeyword.isEmpty() -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    else -> {
                        val dirKey = listedDir ?: relativeDir
                        // Old (disk-hydrated / unrefreshed) listings: disk thumbs OK, no network jobs.
                        val allowRemoteThumbs = listingSessionCurrent
                        val favoritesOnTop by Settings.browseFavoritesOnTop.collectAsState()
                        val virtualGalleryOnTop by Settings.browseVirtualGalleryOnTop.collectAsState()
                        val browseSortMode = folderOrder.mode
                        val browseSortAscending = folderOrder.ascending
                        val autoMode = effectiveContentMode == BrowseContentMode.Auto
                        val sections = remember(filteredEntries, effectiveContentMode, discNames, comics, visibleEntries) {
                            val rows = if (discNames.isEmpty()) filteredEntries else filteredEntries.filterNot { it.inDisc(discNames) }
                            rows.toRemoteBrowseSections(effectiveContentMode).withComics(visibleEntries, comics)
                        }
                        // Folder listing follows the folder-view Name/Date/Size setting.
                        val dirsRaw = sections.directories
                            .filterIsInstance<BrowseEntryRemote.Directory>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                                virtualOnTop = virtualGalleryOnTop,
                                isVirtual = { it.virtual },
                            )
                        val baseDirs = if (favoritesOnTop) {
                            val (fav, rest) = dirsRaw.partition { isDirFavorite(it.relativeName) }
                            fav + rest
                        } else {
                            dirsRaw
                        }
                        val gallerySort = rememberFolderOrder(folderId, gallery = true, skip = smbModeSkipAncestors, preview = filterPreview.sort)
                        val baseGalleries = sections.galleries.sortedForBrowseFolderUi(
                            gallerySort.mode,
                            gallerySort.ascending,
                            nameOf = { it.name },
                            dateOf = { it.lastModifiedMs },
                            sizeOf = { it.size },
                            virtualOnTop = virtualGalleryOnTop,
                            isVirtual = { it.virtual },
                            pinToFront = { it is BrowseEntryRemote.FolderGallery && it.relativeName.isEmpty() },
                        )
                        val baseVideos = sections.videos
                            .filterIsInstance<BrowseEntryRemote.VideoFile>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                                virtualOnTop = virtualGalleryOnTop,
                                isVirtual = { it.virtual },
                            )
                        val baseDocuments = sections.documents.sortedForBrowseFolderUi(
                            browseSortMode,
                            browseSortAscending,
                            nameOf = { it.name },
                            dateOf = { it.lastModifiedMs },
                            sizeOf = { it.size },
                        )
                        val baseFiles = sections.files
                            .filterIsInstance<BrowseEntryRemote.RegularFile>()
                            .sortedForBrowseFolderUi(
                                browseSortMode,
                                browseSortAscending,
                                nameOf = { it.name },
                                dateOf = { it.lastModifiedMs },
                                sizeOf = { it.size },
                            )
                        // In-memory only; resets when dirKey changes. No prefs / no ripple on header.
                        val animateItems by Settings.animateItems.collectAsState()
                        val lastOpened = rememberLastOpened()
                        val browseRecentOpen = lastOpened == LastOpenedMode.Recents
                        val browseRecentExpanded by Settings.browseRecentExpanded.collectAsState()
                        val browseRecentStrip by Settings.browseRecentStrip.collectAsState()
                        val (recentPreviewExpanded, setRecentPreviewExpanded) = rememberRecentStripExpanded(
                            BrowseSession.smbListingKey(sourceId, dirKey),
                            browseRecentExpanded,
                        )
                        val recentGridColumns = GalleryGridDefaults.columnCount()
                        val recentListColumns = GalleryGridDefaults.listColumnCount()
                        val historyTimeByGid = if (lastOpened == LastOpenedMode.Off) {
                            null
                        } else {
                            rememberHistoryTimeByGid(
                                includeMusic = lastOpened == LastOpenedMode.Top && baseFiles.any { com.hippo.ehviewer.ui.music.isMusic(it.name) },
                            )
                        }
                        val recency = remember(
                            lastOpened,
                            baseDirs,
                            baseGalleries,
                            baseDocuments,
                            baseVideos,
                            baseFiles,
                            historyTimeByGid,
                            sourceId,
                            dirKey,
                        ) {
                            browseRecency(
                                lastOpened,
                                buildList {
                                    addAll(baseDirs)
                                    addAll(baseGalleries)
                                    addAll(baseDocuments)
                                    addAll(baseVideos)
                                    addAll(baseFiles)
                                },
                                historyTimeByGid.orEmpty(),
                                gidsOf = {
                                    remoteBrowseHistoryGids(it, sourceId, dirKey, smb = true)
                                },
                                nameOf = { it.name },
                                createdAt = ::remoteCreationTime,
                            )
                        }
                        val recentEntries = recency.recent
                        val dirs = recency.order(baseDirs)
                        val galleries = recency.order(baseGalleries)
                        val videos = recency.order(baseVideos, baseVideos.size + discs.size)
                        val documents = recency.order(baseDocuments)
                        val music = rememberMusicFolder(
                            lastOpened = recency.times,
                            tagSort = folderOrder.tag,
                            onScanning = { scanningMusic = it },
                            folderKey = com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey("smb", sourceId, relativeDir),
                            files = baseFiles.filter { scannedDiscs.allowMusic(it) },
                            fileListing = effectiveContentMode == BrowseContentMode.Folder,
                            musicMode = effectiveContentMode == BrowseContentMode.Music,
                            group = (autoMode || effectiveContentMode == BrowseContentMode.Music) && !folderSelect.selecting,
                            promotion = { it.promotedMusic },
                            covers = (if (autoMode || effectiveContentMode == BrowseContentMode.Music) displayEntries.withManualHidden(folderId, manualHiddenKeys).filter { !it.isHidden } else filteredEntries).filterIsInstance<BrowseEntryRemote.RegularFile>(),
                            enabled = allowRemoteThumbs,
                            name = { it.name },
                            source = { imageCoverFor(it) },
                            size = { it.size },
                            modified = { it.lastModifiedMs },
                        )
                        fun picksFor(entries: List<BrowseEntryRemote>): List<FolderPick> = entries.mapNotNull { entry ->
                            when (entry) {
                                is BrowseEntryRemote.Directory -> dirOverflow(
                                    entry.relativeName,
                                    entry.coverFileName,
                                    entry.virtual,
                                    entry.size,
                                    entry.lastModifiedMs,
                                ).toPick()
                                is BrowseEntryRemote.FolderGallery -> folderGalleryOverflow(entry).toPick()
                                is BrowseEntryRemote.ArchiveGallery -> archiveOverflow(entry).toPick()
                                is BrowseEntryRemote.VideoFile -> videoOverflow(
                                    entry.fileName,
                                    entry.virtual,
                                    entry.size,
                                    entry.lastModifiedMs,
                                ).toPick()
                                is BrowseEntryRemote.RegularFile -> fileOverflow(
                                    entry.fileName,
                                    entry.size,
                                    entry.lastModifiedMs,
                                ).toPick(music.playlistSource(entry))
                            }
                        }
                        val album = musicAlbum
                        BackHandler(enabled = disc != null) { openedDisc = disc?.parent }
                        BackHandler(enabled = album != null) { musicAlbum = null }
                        val visibleFiles = recency.order(baseFiles.filterNot { it in music.tracks })
                        val musicFiles = music.musicFiles
                        SideEffect {
                            folderSelect.sectionKeys = mapOf(
                                BrowseFolderSection.Directories to dirs.map { smbKey("d:${it.relativeName}") },
                                BrowseFolderSection.Galleries to galleries.map { remoteSelectId(it) },
                                BrowseFolderSection.Music to musicFiles.map { smbKey("f:${it.fileName}") },
                                BrowseFolderSection.Playlists to music.playlists.map { smbKey("f:${it.fileName}") },
                                BrowseFolderSection.Videos to videos.map { smbKey("v:${it.fileName}") },
                                BrowseFolderSection.Documents to documents.map { remoteSelectId(it) },
                                BrowseFolderSection.Files to visibleFiles.map { smbKey("f:${it.fileName}") },
                                BrowseFolderSection.Recent to recentEntries.map { remoteSelectId(it) },
                                BrowseFolderSection.Search to searchHits.map { remoteSelectId(it) },
                            )
                            folderSelect.sectionSelect = mapOf(
                                BrowseFolderSection.Directories to { picksFor(dirs) },
                                BrowseFolderSection.Galleries to { picksFor(galleries) },
                                BrowseFolderSection.Music to { picksFor(musicFiles) },
                                BrowseFolderSection.Playlists to { picksFor(music.playlists) },
                                BrowseFolderSection.Videos to { picksFor(videos) },
                                BrowseFolderSection.Documents to { picksFor(documents) },
                                BrowseFolderSection.Files to { picksFor(visibleFiles) },
                                BrowseFolderSection.Search to { picksFor(searchHits) },
                            )
                        }
                        val (collapsedSections, toggleSection, setSectionCollapsed) = rememberBrowseSectionCollapse(
                            BrowseSession.smbListingKey(sourceId, dirKey),
                        )
                        previewBack.Bind(
                            enabled = !search.active && !folderSelect.selecting && !photoGrid && album == null && disc == null,
                            recentExpanded = browseRecentOpen && recentPreviewExpanded && BrowseFolderSection.Recent !in collapsedSections &&
                                recentEntries.size > browseRecentPreviewLimit(useGrid, recentGridColumns, recentListColumns),
                            setRecentExpanded = setRecentPreviewExpanded,
                        )
                        val recentCollapsedNow = rememberUpdatedState(BrowseFolderSection.Recent in collapsedSections)
                        val setRecentCollapsedNow = rememberUpdatedState(setSectionCollapsed)
                        val recentExpandedNow = rememberUpdatedState(recentPreviewExpanded)
                        val setRecentExpandedNow = rememberUpdatedState(setRecentPreviewExpanded)

                        fun zipMemberCover(relativeName: String, coverFileName: String?): BrowseCover? {
                            if (!browseZipAsDir) return null
                            val parts = ZipAsDirListing.zipAsDirCoverParts(
                                relativeDir,
                                relativeName,
                                coverFileName,
                            ) ?: return null
                            return BrowseCover.SmbZipMember(sourceId, parts.first, parts.second)
                        }
                        fun coverFor(entry: BrowseEntryRemote.FolderGallery): BrowseCover? {
                            zipMemberCover(entry.relativeName, entry.coverFileName)?.let { return it }
                            val fileName = entry.coverFileName ?: return null
                            val remote = if (entry.relativeName.isEmpty()) {
                                SmbGateway.joinRelativePath(relativeDir, fileName)
                            } else {
                                SmbGateway.joinRelativePath(
                                    SmbGateway.joinRelativePath(relativeDir, entry.relativeName),
                                    fileName,
                                )
                            }
                            return BrowseCover.Smb(sourceId, remote)
                        }
                        fun dirCoverFor(dir: BrowseEntryRemote.Directory): BrowseCover? {
                            val fileName = dir.coverFileName ?: return null
                            val leaf = fileName.substringAfterLast('/')
                            val remote = SmbGateway.joinRelativePath(
                                SmbGateway.joinRelativePath(relativeDir, dir.relativeName),
                                fileName,
                            )
                            if (isArchiveFileName(leaf) || isMobiContainerFileName(leaf)) {
                                return BrowseCover.SmbArchive(sourceId, remote)
                            }
                            if (isVideoFileName(leaf)) {
                                if (zipMemberCover(dir.relativeName, fileName) != null) return null
                                return BrowseCover.Smb(sourceId, remote)
                            }
                            zipMemberCover(dir.relativeName, fileName)?.let { return it }
                            return BrowseCover.Smb(sourceId, remote)
                        }
                        fun archiveCoverFor(entry: BrowseEntryRemote.ArchiveGallery): BrowseCover? {
                            // ZIP/TAR/EPUB stream + solid RAR/7z + documents (lazy first-page extract).
                            if (!isStreamableArchiveFileName(entry.fileName) &&
                                !isSolidArchiveFileName(entry.fileName) &&
                                !isDocumentFileName(entry.fileName) &&
                                !isMobiContainerFileName(entry.fileName)
                            ) {
                                return null
                            }
                            // Same path identity as openArchive / reader cacheKey.
                            val remote = joinRemoteArchivePath(
                                relativeDir,
                                entry.parentRelativeName,
                                entry.fileName,
                            )
                            return BrowseCover.SmbArchive(sourceId, remote)
                        }
                        fun browseEntryKey(entry: BrowseEntryRemote): String = when (entry) {
                            is BrowseEntryRemote.Directory -> "d-${entry.relativeName}"
                            is BrowseEntryRemote.FolderGallery -> "g-${entry.relativeName}"
                            is BrowseEntryRemote.ArchiveGallery ->
                                "a-${entry.parentRelativeName}/${entry.fileName}"
                            is BrowseEntryRemote.VideoFile -> "v-${entry.fileName}"
                            is BrowseEntryRemote.RegularFile -> "f-${entry.fileName}"
                        }
                        val renderEntry: @Composable (BrowseEntryRemote, Boolean, Boolean, Modifier) -> Unit = { entry, grid, fromSearch, baseModifier ->
                            val itemMod = baseModifier.hiddenBadge(entry.isHidden, grid)
                            when (entry) {
                                is BrowseEntryRemote.Directory -> if (entry.relativeName in comics) {
                                    ComicCell(
                                        comics.getValue(entry.relativeName),
                                        grid,
                                        itemMod,
                                        dirCoverFor(entry),
                                        entry.lastModifiedMs,
                                        dirOverflow(entry.relativeName, entry.coverFileName, entry.virtual, entry.size, entry.lastModifiedMs),
                                    ) { enterDir(entry.relativeName, fromSearch = fromSearch) }
                                } else if (grid) {
                                    BrowseDirectoryGridItem(
                                        folderIcon = lockedFolderIcon(BrowseFolderId.smb(sourceId, dirRelative(entry.relativeName))),
                                        modifier = itemMod,
                                        name = entry.name,
                                        onClick = { enterDir(entry.relativeName, fromSearch = fromSearch) },
                                        onLongClick = { saveRemoteFolderToPaths(entry.relativeName, pressedFolder = entry) },
                                        showFavoriteStar = isDirFavorite(entry.relativeName),
                                        cover = dirCoverFor(entry),
                                        showFolderThumb = browseFolderThumbs,
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
                                        overflow = dirOverflow(
                                            entry.relativeName,
                                            entry.coverFileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                        ),
                                    )
                                } else {
                                    BrowseDirectoryRow(
                                        folderIcon = lockedFolderIcon(BrowseFolderId.smb(sourceId, dirRelative(entry.relativeName))),
                                        modifier = itemMod,
                                        name = entry.name,
                                        onClick = { enterDir(entry.relativeName, fromSearch = fromSearch) },
                                        onLongClick = { saveRemoteFolderToPaths(entry.relativeName, pressedFolder = entry) },
                                        cover = dirCoverFor(entry),
                                        showFolderThumb = browseFolderThumbs,
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        sizeBytes = entry.size,
                                        typeLabel = browseZipAsDirTypeLabel(
                                            entry.relativeName,
                                            entry.name,
                                        ) ?: "Dir",
                                        overflow = dirOverflow(
                                            entry.relativeName,
                                            entry.coverFileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                        ),
                                        showFavoriteStar = isDirFavorite(entry.relativeName),
                                    )
                                }
                                is BrowseEntryRemote.FolderGallery -> if (grid) {
                                    BrowseFolderGalleryGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        pageCount = entry.pageCount,
                                        pageCountCapped = entry.pageCountCapped,
                                        cover = coverFor(entry),
                                        progressGid = folderEntryProgressGid(entry),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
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
                                        cover = coverFor(entry),
                                        progressGid = folderEntryProgressGid(entry),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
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
                                is BrowseEntryRemote.ArchiveGallery -> if (grid) {
                                    BrowseArchiveGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        cover = archiveCoverFor(entry),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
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
                                        cover = archiveCoverFor(entry),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
                                        onClick = { openArchive(entry) },
                                        onLongClick = { openArchiveSecondary(entry) },
                                        fileName = entry.fileName,
                                        sizeBytes = entry.size,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        pageCount = entry.pageCount,
                                        showPages = showGalleryPages,
                                        overflow = archiveOverflow(entry),
                                    )
                                }
                                is BrowseEntryRemote.VideoFile -> if (grid) {
                                    val dateLabel = if (folderOrder.mode == BrowseSortMode.Date) {
                                        com.hippo.ehviewer.ui.main.browseListDateLabel(entry.lastModifiedMs).ifBlank { null }
                                    } else {
                                        null
                                    }
                                    BrowseVideoGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        thumbnailSource = VideoThumbnailSource.Smb(
                                            sourceId = sourceId,
                                            remoteRelativeFile = joinRemoteArchivePath(
                                                relativeDir,
                                                "",
                                                entry.fileName,
                                            ),
                                            knownSizeBytes = entry.size,
                                        ),
                                        allowRemoteFetch = allowRemoteThumbs,
                                        dateLabel = dateLabel,
                                        onClick = { openVideoPrimary(entry.fileName) },
                                        onLongClick = { openVideoSecondary(entry.fileName) },
                                        overflow = videoOverflow(
                                            entry.fileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                        ),
                                    )
                                } else {
                                    BrowseVideoRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        thumbnailSource = VideoThumbnailSource.Smb(
                                            sourceId = sourceId,
                                            remoteRelativeFile = joinRemoteArchivePath(
                                                relativeDir,
                                                "",
                                                entry.fileName,
                                            ),
                                            knownSizeBytes = entry.size,
                                        ),
                                        allowRemoteFetch = allowRemoteThumbs,
                                        onClick = { openVideoPrimary(entry.fileName) },
                                        onLongClick = { openVideoSecondary(entry.fileName) },
                                        fileName = entry.fileName,
                                        sizeBytes = entry.size,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        overflow = videoOverflow(
                                            entry.fileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                        ),
                                    )
                                }
                                is BrowseEntryRemote.RegularFile -> {
                                    val browseIso: (() -> Unit)? = if (entry.name.endsWith(".iso", true)) {
                                        { openedDisc = DiscBrowser(InternalVideoSource.Smb(sourceId, joinRemoteArchivePath(relativeDir, "", entry.fileName))) }
                                    } else {
                                        null
                                    }
                                    val isImage = isImageFileName(
                                        entry.fileName.substringAfterLast('/'),
                                    )
                                    val song = music.tracks[entry]
                                    if (song != null) {
                                        MusicCell(
                                            song,
                                            music.queueFor(song),
                                            grid,
                                            itemMod,
                                            browser = music,
                                            enabled = music.enabled,
                                            scanOnPlay = music.scanOnPlay,
                                            cue = music.cueAlbums[entry],
                                            useFileName = music.fileListing,
                                            playlistTitle = music.playlistTitle(entry),
                                            openPlaylist = { musicAlbum = it },
                                            overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs),
                                        )
                                    } else if (grid) {
                                        if (isImage) {
                                            BrowsePhotoGridImageItem(
                                                modifier = itemMod,
                                                name = entry.name,
                                                cover = imageCoverFor(entry),
                                                showPhotoThumb = true,
                                                thumbRetryKey = refreshToken,
                                                allowRemoteFetch = allowRemoteThumbs,
                                                onClick = { openFolderImage(entry) },
                                                onLongClick = browseIso ?: { openExternalFile(entry.fileName) },
                                                overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs),
                                            )
                                        } else {
                                            BrowseFileGridItem(
                                                modifier = itemMod,
                                                name = entry.name,
                                                onClick = { openListedFile(entry.fileName) },
                                                onLongClick = browseIso ?: { openExternalFile(entry.fileName) },
                                                overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs),
                                            )
                                        }
                                    } else {
                                        BrowseFileRow(
                                            modifier = itemMod,
                                            name = entry.name,
                                            cover = if (isImage) imageCoverFor(entry) else null,
                                            showPhotoThumb = isImage,
                                            thumbRetryKey = refreshToken,
                                            allowRemoteFetch = allowRemoteThumbs,
                                            onClick = {
                                                if (isImage) {
                                                    openFolderImage(entry)
                                                } else {
                                                    openListedFile(entry.fileName)
                                                }
                                            },
                                            onLongClick = browseIso ?: { openExternalFile(entry.fileName) },
                                            fileName = entry.fileName,
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                            overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs),
                                        )
                                    }
                                }
                            }
                        }
                        val renderBrowseRow = withMetadataCaptions(folderId, renderEntry)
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
                            browseItems(searchHits, key = { "s-${browseEntryKey(it)}" }) { entry ->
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
                            if (browseRecentStrip && !recentPreviewExpanded) {
                                browseHorizontalStrip(
                                    items = recentEntries,
                                    key = { "r-${browseEntryKey(it)}" },
                                    grid = grid,
                                    animateItems = animateItems,
                                    hasHeader = true,
                                ) { entry, mod ->
                                    renderBrowseRow(entry, true, false, mod)
                                }
                                return
                            }
                            val shown = if (recentPreviewExpanded) {
                                recentEntries
                            } else {
                                recentEntries.take(previewLimit)
                            }
                            browseItems(shown, key = { "r-${browseEntryKey(it)}" }) { entry ->
                                renderBrowseRow(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
                            }
                        }

                        val discDirs = remember(visibleEntries, discs.isEmpty()) {
                            if (discs.isEmpty()) emptyMap() else visibleEntries.filterIsInstance<BrowseEntryRemote.Directory>().associateBy { it.relativeName }
                        }
                        fun LazyGridScope.contentSections(grid: Boolean): Boolean = browseFolderSections(
                            grid = grid,
                            music = music,
                            mode = effectiveContentMode,
                            openAlbum = { musicAlbum = it },
                            discs = discs,
                            videoTimes = if (videos.size + discs.size > RECENT_TOP_MIN_SIZE) recency.times else emptyMap(),
                            discHistory = if (lastOpened == LastOpenedMode.Top && videos.size + discs.size > RECENT_TOP_MIN_SIZE) historyTimeByGid.orEmpty() else emptyMap(),
                            discCover = { name ->
                                if (browseFolderThumbs) discDirs[name]?.let { dir -> DiscCover(dirCoverFor(dir), allowRemoteThumbs, refreshToken) } else null
                            },
                            discOverflow = { item ->
                                if (item.name.endsWith(".iso", true)) {
                                    fileOverflow(item.name, item.lookup?.size ?: 0L, item.lookup?.modified ?: 0L)
                                } else {
                                    dirOverflow(item.name, lastModifiedMs = item.lookup?.modified ?: 0L)
                                }
                            },
                            openDisc = { openedDisc = DiscBrowser(it) },
                            albumPicks = ::picksFor,
                            directories = dirs,
                            galleries = galleries,
                            videos = videos,
                            documents = documents,
                            collapsed = collapsedSections,
                            toggle = toggleSection,
                            animateItems = animateItems,
                            key = ::browseEntryKey,
                            render = renderBrowseRow,
                        )
                        if (lastOpened != LastOpenedMode.Off && historyTimeByGid == null && !photoGrid) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularWavyProgressIndicator()
                            }
                        } else if (photoGrid && photoList) {
                            val progressGid = stableGalleryId(sourceId, "smb:$relativeDir")
                            val listState = rememberSmbPhotoGridState(
                                sourceId = sourceId,
                                relativeDir = "$dirKey#pg",
                                listMode = 0,
                                progressGid = progressGid,
                                imageCount = photoGridImages.size,
                                orderKey = photoGridProgressOrderKey(
                                    folderOrder.mode,
                                    folderOrder.ascending,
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
                                    browseItems(photoGridImages, key = { "pg-${it.fileName}" }) { file ->
                                        BrowseFileRow(
                                            modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(file.isHidden, grid = false),
                                            name = file.name,
                                            cover = imageCoverFor(file),
                                            showPhotoThumb = true,
                                            thumbRetryKey = refreshToken,
                                            allowRemoteFetch = allowRemoteThumbs,
                                            onClick = { openFolderImage(file) },
                                            onLongClick = { openExternalFile(file.fileName) },
                                            fileName = file.fileName,
                                            sizeBytes = file.size,
                                            lastModifiedMs = file.lastModifiedMs,
                                            overflow = fileOverflow(file.fileName, file.size, file.lastModifiedMs),
                                        )
                                    }
                                }
                            }
                        } else if (photoGrid) {
                            val progressGid = stableGalleryId(sourceId, "smb:$relativeDir")
                            val progressIndex = rememberPhotoGridProgressIndex(progressGid)
                            val gridState = rememberSmbPhotoGridState(
                                sourceId = sourceId,
                                relativeDir = "$dirKey#pg",
                                listMode = scrollLayoutKey,
                                progressGid = progressGid,
                                imageCount = photoGridImages.size,
                                orderKey = photoGridProgressOrderKey(
                                    folderOrder.mode,
                                    folderOrder.ascending,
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
                                browseItemsIndexed(photoGridImages, key = { "pg-${it.fileName}" }) { index, file ->
                                    val dateLabel = if (folderOrder.mode == BrowseSortMode.Date) {
                                        com.hippo.ehviewer.ui.main.browseListDateLabel(file.lastModifiedMs).ifBlank { null }
                                    } else {
                                        null
                                    }
                                    BrowsePhotoGridImageItem(
                                        modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(file.isHidden, grid = true),
                                        name = file.name,
                                        cover = imageCoverFor(file),
                                        highlighted = index == progressIndex,
                                        showPhotoThumb = true,
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = allowRemoteThumbs,
                                        dateLabel = dateLabel,
                                        onClick = { openFolderImage(file) },
                                        onLongClick = { openExternalFile(file.fileName) },
                                        overflow = fileOverflow(file.fileName, file.size, file.lastModifiedMs),
                                    )
                                }
                            }
                        } else if (disc != null) {
                            DiscFileList(disc, Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).fillMaxSize(), { openedDisc = it }) {
                                openedDisc = null
                                musicAlbum = it
                            }
                        } else if (album != null) {
                            val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
                            scrollToTop.Attach(gridState)
                            MusicAlbumList(
                                album,
                                gridState,
                                Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).fillMaxSize(),
                                browser = music,
                                hidden = { song -> music.fileFor(song)?.isHidden == true },
                                fileOverflow = { song -> music.fileFor(song)?.let { fileOverflow(it.fileName, it.size, it.lastModifiedMs) } },
                            )
                        } else if (useGrid) {
                            val gridState = rememberSmbBrowseGridState(sourceId, dirKey, scrollLayoutKey)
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
                                val followsGrid = contentSections(grid = true)
                                if (visibleFiles.isNotEmpty()) {
                                    item(
                                        key = "hdr-files",
                                        span = { GridItemSpan(maxLineSpan) },
                                    ) {
                                        BrowseSectionHeader(
                                            stringResource(R.string.browse_files),
                                            section = BrowseFolderSection.Files,
                                            compactTop = followsGrid && !Settings.gridCards,
                                            onClick = { toggleSection(BrowseFolderSection.Files) },
                                        )
                                    }
                                    if (BrowseFolderSection.Files !in collapsedSections) {
                                        browseItems(visibleFiles, key = { "f-${it.fileName}" }) { file ->
                                            val isImage = isImageFileName(file.fileName.substringAfterLast('/'))
                                            if (isImage) {
                                                BrowsePhotoGridImageItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(file.isHidden, grid = true),
                                                    name = file.name,
                                                    cover = imageCoverFor(file),
                                                    showPhotoThumb = true,
                                                    thumbRetryKey = refreshToken,
                                                    allowRemoteFetch = allowRemoteThumbs,
                                                    onClick = { openFolderImage(file) },
                                                    onLongClick = { openExternalFile(file.fileName) },
                                                    overflow = fileOverflow(file.fileName, file.size, file.lastModifiedMs),
                                                )
                                            } else {
                                                BrowseFileGridItem(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(file.isHidden, grid = true),
                                                    name = file.name,
                                                    onClick = { openExternalFile(file.fileName) },
                                                    onLongClick = { openExternalFile(file.fileName) },
                                                    overflow = fileOverflow(file.fileName, file.size, file.lastModifiedMs),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val listState = rememberSmbBrowseGridState(sourceId, dirKey, scrollLayoutKey)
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
                                    contentSections(grid = false)
                                    if (visibleFiles.isNotEmpty()) {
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
                                            browseItems(visibleFiles, key = { "f-${it.fileName}" }) { file ->
                                                val isImage = isImageFileName(file.fileName.substringAfterLast('/'))
                                                BrowseFileRow(
                                                    modifier = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(file.isHidden, grid = false),
                                                    name = file.name,
                                                    cover = if (isImage) imageCoverFor(file) else null,
                                                    showPhotoThumb = isImage,
                                                    thumbRetryKey = refreshToken,
                                                    allowRemoteFetch = allowRemoteThumbs,
                                                    onClick = {
                                                        if (isImage) {
                                                            openFolderImage(file)
                                                        } else {
                                                            openExternalFile(file.fileName)
                                                        }
                                                    },
                                                    onLongClick = { openExternalFile(file.fileName) },
                                                    fileName = file.fileName,
                                                    sizeBytes = file.size,
                                                    lastModifiedMs = file.lastModifiedMs,
                                                    overflow = fileOverflow(file.fileName, file.size, file.lastModifiedMs),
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
