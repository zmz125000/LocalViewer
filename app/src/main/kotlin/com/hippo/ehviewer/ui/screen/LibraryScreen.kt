package com.hippo.ehviewer.ui.screen

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_FOLDER
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_IMAGE_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FOLDER
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.database.model.isLibraryGalleryKind
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.ui.component.ElevatedCard
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.util.rememberInVM
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.CoverThumb
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenRegistry
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.ExternalStorageKind
import com.hippo.ehviewer.library.FavoriteBrowseSource
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LibraryPinnedTabs
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.ReaderImageList
import com.hippo.ehviewer.library.RemovableHistory
import com.hippo.ehviewer.library.TransferFile
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.UsbVolumes
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.libraryBrowseRelative
import com.hippo.ehviewer.library.libraryFavoritesWithUsb
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.parentRelativeOfFile
import com.hippo.ehviewer.library.resolveFavoriteBrowseSources
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.library.toBaseGalleryInfo
import com.hippo.ehviewer.library.withLocalZipCentralDirectory
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.ExplorerGestureEnabled
import com.hippo.ehviewer.ui.LocalSnackBarHostState
import com.hippo.ehviewer.ui.OpenFileExternally
import com.hippo.ehviewer.ui.Screen
import com.hippo.ehviewer.ui.TabReselectHandler
import com.hippo.ehviewer.ui.destinations.LibraryScreenDestination
import com.hippo.ehviewer.ui.main.BrowseFolderListItem
import com.hippo.ehviewer.ui.main.BrowseFolderSection
import com.hippo.ehviewer.ui.main.BrowseGridPlaceholderIconSize
import com.hippo.ehviewer.ui.main.BrowseListLeadingIconSize
import com.hippo.ehviewer.ui.main.BrowseListSupportingContent
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.CoverImage
import com.hippo.ehviewer.ui.main.GalleryFileAction
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.HistoryListItem
import com.hippo.ehviewer.ui.main.HistorySquareGridItem
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.ui.main.LocalBrowseListHeaderInset
import com.hippo.ehviewer.ui.main.LocalGalleryCaptionMenu
import com.hippo.ehviewer.ui.main.LocalGalleryGridItem
import com.hippo.ehviewer.ui.main.LocalGalleryListItem
import com.hippo.ehviewer.ui.main.LocalLibraryCaptionTap
import com.hippo.ehviewer.ui.main.LocalSquareGridModeOverride
import com.hippo.ehviewer.ui.main.UploadTransfers
import com.hippo.ehviewer.ui.main.awaitHttpShareQr
import com.hippo.ehviewer.ui.main.browseFileExtensionLabel
import com.hippo.ehviewer.ui.main.browseListSupportingLine
import com.hippo.ehviewer.ui.main.browseRecentPreviewLimit
import com.hippo.ehviewer.ui.main.collectTransferFilesForAction
import com.hippo.ehviewer.ui.main.coverCaptionScrim
import com.hippo.ehviewer.ui.main.hiddenBadge
import com.hippo.ehviewer.ui.main.historyIcon
import com.hippo.ehviewer.ui.main.libraryCaptionMaxLines
import com.hippo.ehviewer.ui.main.onRecentHeaderGesture
import com.hippo.ehviewer.ui.main.rememberBrowseSectionCollapse
import com.hippo.ehviewer.ui.main.rememberRecentStripExpanded
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicAlbumList
import com.hippo.ehviewer.ui.navToLocalFolderReader
import com.hippo.ehviewer.ui.navToLocalImageListReader
import com.hippo.ehviewer.ui.navToLocalZipFolderReader
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.openLocalBrowseDir
import com.hippo.ehviewer.ui.openLocalFolderPhotoGrid
import com.hippo.ehviewer.ui.openLocalVideoFolder
import com.hippo.ehviewer.ui.openSmbBrowseDir
import com.hippo.ehviewer.ui.openWebDavBrowseDir
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING
import com.hippo.ehviewer.webdav.ServerMusicView
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isOpds
import com.hippo.ehviewer.webdav.mediaServer
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.tarsin.navigate
import moe.tarsin.snackbar
import moe.tarsin.string
import okio.Path.Companion.toPath

@Destination<RootGraph>(start = true)
@Composable
fun AnimatedVisibilityScope.LibraryScreen(navigator: DestinationsNavigator) = Screen(navigator) {
    val context = LocalContext.current
    val snackbarHostState = LocalSnackBarHostState.current
    val explorer = LocalExplorerPanel.current
    var showMusic by rememberSaveable {
        val startup = LibraryStartupMode.fromPref(Settings.libraryStartupMode.value)
        mutableStateOf(startup.opensMusic(Settings.libraryLastMusic.value))
    }
    var previewArtist by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(showMusic) {
        Settings.libraryLastMusic.value = showMusic
        if (showMusic) previewArtist = null
    }
    val title = stringResource(if (showMusic) com.hippo.ehviewer.R.string.music_title else R.string.library)
    val allPhotosTitle = stringResource(R.string.library_photo_all)
    val hint = stringResource(R.string.search_bar_hint, title)
    val addedToFavourites = stringResource(id = R.string.add_to_favourites)
    val removedFromFavourites = stringResource(id = R.string.remove_from_favourites)

    // Live MediaStore updates only while this screen is resumed; leaving the
    // library (other tab/reader/background) drops the observer and catch-up
    // runs on the next resume — same idea as app background/foreground.
    LifecycleResumeEffect(Unit) {
        MediaStoreWatch.onLibraryVisible()
        onPauseOrDispose { MediaStoreWatch.onLibraryHidden() }
    }

    var keyword by rememberSaveable { mutableStateOf("") }
    var searchFocused by rememberSaveable { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var showAddMediaSource by rememberSaveable { mutableStateOf(false) }
    LibraryAddMediaSourceFlow(
        showDialog = showAddMediaSource,
        onDismiss = { showAddMediaSource = false },
        onMusicAdded = { showMusic = true },
    )

    // Survive NavHost dispose/restore (e.g. open favourite folder → back).
    // collectAsState(initial=empty) remounted an empty list for one frame and
    // coerced LazyList scroll to top; VM-held state keeps last data + scroll position.
    val listState = rememberInVM { LazyGridState() }
    val gridState = rememberInVM { LazyGridState() }
    var searchBarOffsetY by rememberInVM { mutableIntStateOf(0) }
    // The stream keeps running in the nav ViewModel. The tab reads the RAM snapshot
    // first and rebuilds off the main thread only when that snapshot is stale.
    var galleriesLoaded by rememberInVM { mutableStateOf(false) }
    val rawGalleries by rememberInVM {
        mutableStateOf(emptyList<LocalGalleryEntity>()).also { state ->
            viewModelScope.launch {
                LocalLibrary.galleriesFlow().collect { rows ->
                    LibraryListMemory.storeRaw(rows)
                    state.value = rows
                    galleriesLoaded = true
                }
            }
        }
    }
    val allGalleries = rawGalleries
    var rootsLoaded by rememberInVM { mutableStateOf(false) }
    val roots by rememberInVM {
        mutableStateOf(emptyList<LibraryRootEntity>()).also { state ->
            viewModelScope.launch {
                LocalLibrary.rootsFlow().collect {
                    state.value = it
                    rootsLoaded = true
                }
            }
        }
    }
    var smbLoaded by rememberInVM { mutableStateOf(false) }
    val smbSources by rememberInVM {
        mutableStateOf(emptyList<SmbSourceEntity>()).also { state ->
            viewModelScope.launch {
                SmbRepository.sourcesFlow().collect {
                    state.value = it
                    smbLoaded = true
                }
            }
        }
    }
    var webDavLoaded by rememberInVM { mutableStateOf(false) }
    val webDavSources by rememberInVM {
        mutableStateOf(emptyList<WebDavSourceEntity>()).also { state ->
            viewModelScope.launch {
                WebDavRepository.sourcesFlow().collect {
                    state.value = it
                    webDavLoaded = true
                }
            }
        }
    }

    ExplorerGestureEnabled(!searchFocused)

    val density = LocalDensity.current
    val scanning by LocalLibrary.scanning.collectAsState()
    // Folder-only browse roots do not count — spinner/empty wait on scan-enabled sources.
    val hasLibrarySources = roots.any { it.isLibraryRole }
    val libraryRecentOpen by Settings.libraryRecentOpen.collectAsState()
    val librarySortModePref by Settings.librarySortMode.collectAsState()
    val librarySortMode = LibrarySortMode.fromPref(librarySortModePref)
    val librarySectionPref by Settings.librarySection.collectAsState()
    // Switch the listing and tab together while the DataStore write is in flight.
    var pendingSection by remember { mutableStateOf<LibrarySection?>(null) }
    val librarySection = pendingSection ?: LibrarySection.fromPref(librarySectionPref)
    LaunchedEffect(librarySectionPref, pendingSection) {
        if (pendingSection?.prefValue == librarySectionPref) pendingSection = null
    }
    fun selectMediaSection(section: LibrarySection) {
        pendingSection = section
        Settings.librarySection.value = section.prefValue
    }
    val libraryVideoModePref by Settings.libraryVideoMode.collectAsState()
    val libraryVideoMode = LibraryVideoMode.fromPref(libraryVideoModePref)
    val libraryPhotoModePref by Settings.libraryPhotoMode.collectAsState()
    val libraryPhotoMode = LibraryPhotoMode.fromPref(libraryPhotoModePref)
    val libraryThumbKey =
        "library:${librarySection.name}:${libraryVideoMode.name}:${libraryPhotoMode.name}"
    val libraryThumbKeyNow = rememberUpdatedState(libraryThumbKey)
    LaunchedEffect(libraryThumbKey) {
        VideoThumbnail.onBrowseFolderChanged(libraryThumbKey)
        ArchiveCoverCache.onBrowseFolderChanged(libraryThumbKey)
    }
    DisposableEffect(Unit) {
        onDispose {
            VideoThumbnail.onBrowseFolderLeftIfCurrent(libraryThumbKeyNow.value)
            ArchiveCoverCache.onBrowseFolderLeftIfCurrent(libraryThumbKeyNow.value)
        }
    }
    // HISTORY.TIME by gallery gid — Last open pin floats recently opened above Name/Date.
    var historyEpoch by rememberInVM { mutableIntStateOf(0) }
    var historyTimesLoaded by rememberInVM { mutableStateOf(false) }
    val historyTimeByGid by rememberInVM {
        mutableStateOf(emptyMap<Long, Long>()).also { state ->
            viewModelScope.launch {
                EhDB.historyTimeListFlow.collect { rows ->
                    val next = rows.associate { it.gid to it.time }
                    historyTimesLoaded = true
                    if (next != state.value) {
                        state.value = next
                        historyEpoch++
                    }
                }
            }
        }
    }
    // Full history rows for the Recent strip. Directory pins are excluded below.
    var historyLoaded by rememberInVM { mutableStateOf(false) }
    val historyRows by rememberInVM {
        mutableStateOf(emptyList<GalleryEntity>()).also { state ->
            viewModelScope.launch {
                combine(
                    RemovableHistory.visibleRowsFlow(),
                    Settings.hiddenFileHistoryMode.valueFlow(),
                    EhDB.hiddenHistoryGidsFlow,
                ) { rows, hiddenMode, hiddenGids ->
                    if (hiddenMode != Settings.HIDDEN_FILE_HISTORY_SHOW && hiddenGids.isNotEmpty()) {
                        rows.filterNot { it.gid in hiddenGids }
                    } else {
                        rows
                    }
                }.collect {
                    state.value = it
                    historyLoaded = true
                }
            }
        }
    }
    val historyHideFolders by Settings.historyHideFolders.collectAsState()
    val hiddenFileHistoryMode by Settings.hiddenFileHistoryMode.collectAsState()
    val scanHiddenFiles by Settings.scanHiddenFiles.collectAsState()
    val libraryOverflowMenu by Settings.libraryOverflowMenu.collectAsState()
    val manualHiddenItems by Settings.browseManualHiddenItems.collectAsState()
    val libraryTabs by Settings.libraryTabs.collectAsState()
    val musicTabs by Settings.musicTabs.collectAsState()
    val showMediaStrip by Settings.libraryShowMedia.collectAsState()
    val mediaLocked by Settings.libraryMediaExpanded.collectAsState()
    val showVideoStrip by Settings.libraryShowVideo.collectAsState()
    val videoLocked by Settings.libraryVideoExpanded.collectAsState()
    val showPhotoStrip by Settings.libraryShowPhoto.collectAsState()
    val photoLocked by Settings.libraryPhotoExpanded.collectAsState()
    val showMusicStrip by Settings.libraryShowMusic.collectAsState()
    val showArtistStrip by Settings.libraryShowArtists.collectAsState()
    val groupByAlbum by Settings.libraryGroupByAlbum.collectAsState()
    val previews = (showMusicStrip || showArtistStrip) && keyword.isBlank()
    val musicCatalog = rememberMusicCatalog(showMusic || previews, roots, rootsLoaded, scanHiddenFiles, manualHiddenItems)
    val libraryTransition = updateTransition(targetState = showMusic, label = "Library music")
    // Keep the outgoing grid intact through the fade, including a reversed pull.
    val visualVisible = !showMusic || !libraryTransition.currentState || libraryTransition.isRunning
    val previewIndex = if (previews && visualVisible) rememberLibraryMusicIndex(musicCatalog, groupByAlbum) else null
    var previewAlbum by remember(musicCatalog, groupByAlbum, previews) { mutableStateOf<MusicAlbum?>(null) }
    val activeManualHidden = if (hiddenFileHistoryMode != Settings.HIDDEN_FILE_HISTORY_SHOW) {
        manualHiddenItems
    } else {
        emptySet()
    }
    val quickRecent = remember(historyRows, keyword) {
        libraryRecentHistory(historyRows, keyword)
    }
    // Survive tab dispose; seed from process RAM so the strip does not insert after photos.
    var filteredRecent by rememberInVM {
        mutableStateOf<List<GalleryEntity>?>(null)
    }
    val historyReady = historyLoaded || historyRows.isNotEmpty()
    // Share the loaded history across Music and artist views so the first grid already has its pins.
    val musicRows = remember(historyRows, historyReady) {
        if (historyReady) historyRows.filter { it.category == HISTORY_FILE_CATEGORY_MUSIC } else null
    }
    val musicHistory = if (historyHideFolders.isEmpty() && activeManualHidden.isEmpty()) {
        musicRows
    } else {
        var filtered by remember(historyHideFolders, activeManualHidden) { mutableStateOf<List<GalleryEntity>?>(null) }
        LaunchedEffect(musicRows, historyHideFolders, activeManualHidden) {
            if (musicRows != null) filtered = HistoryHidePersist.withoutHiddenFolders(musicRows, historyHideFolders, activeManualHidden)
        }
        filtered
    }
    LaunchedEffect(historyRows, keyword, historyHideFolders, activeManualHidden, historyReady) {
        if (historyHideFolders.isEmpty() && activeManualHidden.isEmpty()) {
            filteredRecent = null
            if (historyReady && keyword.isBlank()) LibraryStripMemory.storeRecents(quickRecent)
            return@LaunchedEffect
        }
        // Keep the painted strip while HISTORY has not emitted yet.
        if (!historyReady) return@LaunchedEffect
        val rows = historyRows
        val query = keyword
        val stored = historyHideFolders
        val manual = activeManualHidden
        val next = withContext(Dispatchers.IO) {
            visibleLibraryRecents(rows, query, stored, manual)
        }
        filteredRecent = next
        if (query.isBlank()) LibraryStripMemory.storeRecents(next)
    }
    val cachedRecent = LibraryStripMemory.recents().takeIf { keyword.isBlank() }
    val resolvedRecent = when {
        historyHideFolders.isEmpty() && activeManualHidden.isEmpty() ->
            if (historyReady) quickRecent else cachedRecent
        else -> filteredRecent ?: cachedRecent
    }
    val recentHistory = resolvedRecent.orEmpty()
    val hiddenRecents = rememberHiddenHistoryIndicators(recentHistory)
    val indicatorMode by Settings.hiddenIndicator.collectAsState()
    fun hiddenPath(folder: BrowseFolderId) = BrowseManualHidePersist.hasDotHiddenSegment(folder.relativePath) ||
        BrowseManualHidePersist.isPathHidden(folder, manualHiddenItems) || BrowseHiddenRegistry.isPathHidden(folder)

    fun hiddenGallery(gallery: LocalGalleryEntity) = indicatorMode == Settings.HIDDEN_INDICATOR_ALL &&
        (
            BrowseManualHidePersist.isLocalGalleryHidden(gallery, manualHiddenItems) ||
                hiddenPath(BrowseFolderId.local(gallery.rootId, gallery.relativePath))
            )

    fun hiddenFavorite(fav: FavoriteBrowseSource) = indicatorMode == Settings.HIDDEN_INDICATOR_ALL && when (fav) {
        is FavoriteBrowseSource.Gallery -> hiddenGallery(fav.gallery)
        is FavoriteBrowseSource.LocalFolder -> hiddenPath(BrowseFolderId.local(fav.root.id, fav.relativePath))
        is FavoriteBrowseSource.SmbFolder -> hiddenPath(BrowseFolderId.smb(fav.source.id, fav.relativePath))
        is FavoriteBrowseSource.WebDavFolder -> hiddenPath(BrowseFolderId.webDav(fav.source.id, fav.relativePath))
        else -> false
    }

    val rawForList = if (galleriesLoaded || rawGalleries.isNotEmpty()) {
        rawGalleries
    } else {
        LibraryListMemory.raw()
    }
    val listKey = LibraryListKey(
        keyword = keyword.trim(),
        recentOpen = libraryRecentOpen,
        sortMode = librarySortMode,
        section = librarySection,
        videoMode = libraryVideoMode,
        photoMode = libraryPhotoMode,
        historyEpoch = if (libraryRecentOpen) historyEpoch else 0,
        includeBoth = keyword.isBlank() && when {
            !showMusic -> showMediaStrip
            librarySection == LibrarySection.Videos -> showPhotoStrip
            else -> showVideoStrip
        },
    )
    var listing by remember { mutableStateOf(LibraryListMemory.display(rawForList, listKey)) }
    val galleries = listing?.items.orEmpty()
    val visibleGalleries = listing?.visible.orEmpty()
    val hasGalleries = listing?.hasGalleries == true
    val hasVideos = listing?.hasVideos == true
    var preparingList by remember { mutableStateOf(listing == null) }
    LaunchedEffect(rawForList, listKey, historyTimeByGid, rootsLoaded, hasLibrarySources) {
        if (rootsLoaded && !hasLibrarySources) {
            listing = null
            preparingList = false
            return@LaunchedEffect
        }
        if (rawForList.isEmpty() && !galleriesLoaded && !LibraryListMemory.loaded) return@LaunchedEffect
        val history = historyTimeByGid
        listing = LibraryListMemory.peek(rawForList, listKey) ?: withContext(Dispatchers.Default) {
            LibraryListMemory.prepare(rawForList, listKey, history)
        }
        preparingList = false
    }

    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val usbVolumes by UsbVolumes.mounted.collectAsState()
    // Survive tab dispose; seed from process RAM so Favourites do not insert after photos.
    var favorites by rememberInVM {
        mutableStateOf(LibraryStripMemory.favorites())
    }
    LaunchedEffect(
        roots,
        smbSources,
        webDavSources,
        allGalleries,
        favoriteKeys,
        usbVolumes,
        galleriesLoaded,
        rootsLoaded,
        smbLoaded,
        webDavLoaded,
    ) {
        val keysNow = favoriteKeys
        if (keysNow.isEmpty()) {
            favorites = emptyList()
            LibraryStripMemory.storeFavorites(emptyList())
            return@LaunchedEffect
        }
        // Ready once every catalog flow has emitted, or rememberInVM already restored rows.
        val catalogReady = (rootsLoaded && smbLoaded && webDavLoaded) ||
            roots.isNotEmpty() ||
            smbSources.isNotEmpty() ||
            webDavSources.isNotEmpty()
        // Source flows start empty. Keep the painted strip until catalog inputs are real.
        if (!catalogReady && favorites.isNotEmpty()) return@LaunchedEffect
        val rootsNow = roots
        val smbNow = smbSources
        val webNow = webDavSources
        val galleriesNow = if (galleriesLoaded || allGalleries.isNotEmpty()) {
            allGalleries
        } else {
            LibraryListMemory.raw()
        }
        val usbNow = usbVolumes
        val next = withContext(Dispatchers.Default) {
            libraryFavoritesWithUsb(
                resolveFavoriteBrowseSources(rootsNow, smbNow, webNow, galleriesNow, keysNow),
                rootsNow,
                usbNow,
            )
        }
        // Galleries can emit before roots. Ignore an empty resolve that still looks cold.
        if (next.isEmpty() && favorites.isNotEmpty() && !catalogReady) return@LaunchedEffect
        favorites = next
        LibraryStripMemory.storeFavorites(next)
    }
    val libraryShowFavorites by Settings.libraryShowFavorites.collectAsState()
    // Hide favourites section while filtering, or when the menu toggle is off.
    val showFavorites = libraryShowFavorites && keyword.isBlank() && favorites.isNotEmpty()
    val showSectionHeader = hasGalleries || hasVideos
    val listMode by Settings.listMode.collectAsState()
    val musicByArtist by Settings.libraryMusicByArtist.collectAsState()
    LaunchedEffect(showMusic, listMode, librarySection, libraryPhotoMode, libraryVideoMode, groupByAlbum, musicByArtist, previewArtist, previewAlbum) {
        searchBarOffsetY = 0
    }
    val showPages by Settings.showGalleryPages.collectAsState()
    val showProgress by Settings.showReadingProgress.collectAsState()
    val marginH = dimensionResource(id = com.hippo.ehviewer.R.dimen.gallery_list_margin_h)
    val gridMargin = GalleryGridDefaults.margin()

    fun notifyFavoriteToggle(nowFavorite: Boolean) {
        // launch {
        //     snackbar(if (nowFavorite) addedToFavourites else removedFromFavourites)
        // }
    }

    fun openGalleryPhotoGrid(gallery: LocalGalleryEntity, info: BaseGalleryInfo) {
        val root = roots.firstOrNull { it.id == gallery.rootId }
        val rootPath = root?.let { LocalLibrary.rootPath(it) }
        if (root == null || rootPath == null) {
            navToLocalFolderReader(gallery.contentPath, info, dateOrdered = false)
        } else {
            openLocalFolderPhotoGrid(
                rootId = root.id,
                rootDisplayName = root.displayName,
                rootPath = rootPath,
                relativePath = gallery.relativePath,
                preferMediaStore = root.prefersMediaStore,
                title = gallery.title,
                fromLibrary = true,
            )
        }
    }

    /**
     * Folder galleries: [photoGrid] follows [Settings.libraryPhotoGridMode] on tap and the
     * opposite on long-press (independent of [Settings.photoGridMode]). Archives always open
     * the reader — they have no photo-grid listing.
     */
    fun openGallery(gallery: LocalGalleryEntity, photoGrid: Boolean = Settings.libraryPhotoGridMode.value) {
        // Navigation must run on the main thread — Compose crashes if navigate() is
        // called from Dispatchers.IO ("Cannot start a writer when a reader is pending").
        // Playlist = visible library list so double-tap prev/next walks that order,
        // not filesystem parent siblings (often only one folder under a path).
        if (keyword.isNotBlank()) launchIO { recordDeviceSearchHistory(keyword) }
        ReaderGalleryPlaylist.setFromLibrary(
            sortLibraryItems(
                visibleGalleries.filter { isLibraryGalleryKind(it.kind) },
                librarySortMode,
                libraryRecentOpen,
                historyTimeByGid,
            ),
        )
        val info = gallery.toBaseGalleryInfo()
        launchIO { LocalHistory.recordLibraryGallery(gallery) }
        if (gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
            // Pass info so read progress uses library id (same as progress chip).
            navToReader(gallery.contentPath, info)
            return
        }
        if (photoGrid) {
            openGalleryPhotoGrid(gallery, info)
            return
        }
        val zip = ZipPaths.parse(gallery.contentPath)
        if (zip != null) {
            val (zipAbs, member) = zip
            val inner = if (member == "." || member.isEmpty()) "" else member
            launchIO {
                val galleryDir = ZipAsDirListing.parseZipGalleryRelative(gallery.relativePath)
                    ?.let { ZipAsDirListing.virtualRelativeDir(it.first, it.second) }
                val root = roots.firstOrNull { it.id == gallery.rootId }
                val names = runCatching {
                    if (galleryDir != null && root != null) {
                        val rp = LocalLibrary.rootPath(root)
                        if (rp != null) {
                            FolderGalleryIndex.loadLocal(
                                gallery.rootId,
                                LocalFolderListing.rootConfigKey(
                                    rp,
                                    root.prefersMediaStore,
                                ),
                                galleryDir,
                            )
                        } else {
                            null
                        }
                    } else {
                        null
                    } ?: withLocalZipCentralDirectory(zipAbs.toPath()) { cd ->
                        ZipAsDirListing.directImageNames(cd, inner)
                    }.orEmpty()
                }.getOrDefault(emptyList())
                if (names.isEmpty()) {
                    snackbar(string(R.string.browse_open_failed))
                    return@launchIO
                }
                withUIContext {
                    navToLocalZipFolderReader(
                        zipPath = zipAbs,
                        innerRel = inner,
                        imageNames = names,
                        info = info,
                    )
                }
            }
        } else {
            val dated = if (libraryOpenUsesDateSort(Settings.libraryPhotoSortByDate.value)) {
                libraryFolderImageNames(
                    visibleGalleries,
                    gallery.rootId,
                    gallery.relativePath,
                    dateSort = true,
                ).orEmpty()
            } else {
                emptyList()
            }
            navToLocalFolderReader(
                gallery.contentPath,
                info,
                imageNames = dated,
                dateOrdered = dated.isNotEmpty(),
            )
        }
    }

    fun openGalleryPrimary(gallery: LocalGalleryEntity) {
        openGallery(gallery, photoGrid = Settings.libraryPhotoGridMode.value)
    }

    fun openGallerySecondary(gallery: LocalGalleryEntity) {
        if (gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
            openGallery(gallery, photoGrid = false)
            return
        }
        openGallery(gallery, photoGrid = !Settings.libraryPhotoGridMode.value)
    }

    fun openVideoFolder(item: LocalGalleryEntity) {
        val root = roots.firstOrNull { it.id == item.rootId } ?: return
        val rootPath = LocalLibrary.rootPath(root) ?: return
        val rel = libraryBrowseRelative(item.relativePath)
        if (keyword.isNotBlank()) launchIO { recordDeviceSearchHistory(keyword) }
        launchIO {
            LocalHistory.recordLocalBrowseFolder(
                rootId = root.id,
                relativePath = rel,
                title = item.title,
                thumbKey = item.coverPath?.let(HistoryThumbKey::coerceVideoCoverKey),
                pages = item.pageCount,
            )
        }
        openLocalVideoFolder(
            rootId = root.id,
            rootDisplayName = root.displayName,
            rootPath = rootPath,
            relativePath = rel,
            preferMediaStore = root.prefersMediaStore,
            title = item.title,
            fromLibrary = true,
        )
    }

    fun openVideoFile(item: LocalGalleryEntity, inApp: Boolean) {
        val path = item.contentPath
        val name = item.title
        val mime = mimeTypeForFileName(name)
        val playlist = listing?.videos.orEmpty()
            .filter { it.kind == LOCAL_GALLERY_KIND_VIDEO_FILE }
            .map { it.contentPath }
            .ifEmpty { listOf(path) }
        if (keyword.isNotBlank()) launchIO { recordDeviceSearchHistory(keyword) }
        launchIO { LocalHistory.recordLocalFile(path, title = name) }
        launchIO {
            try {
                if (inApp) {
                    OpenFileExternally.playLocal(
                        context,
                        path,
                        displayName = name,
                        mimeType = mime,
                        playlistPaths = playlist,
                    )
                } else {
                    OpenFileExternally.openLocal(
                        context,
                        path,
                        displayName = name,
                        mimeType = mime,
                    )
                }
            } catch (e: Throwable) {
                snackbar(
                    context.getString(R.string.browse_open_failed) +
                        " " + (e.message ?: e.toString()),
                )
            }
        }
    }

    fun openAllPhotosReader(item: LocalGalleryEntity) {
        val (paths, page) = allPhotosReaderStart(listing?.photos.orEmpty(), item)
        if (keyword.isNotBlank()) launchIO { recordDeviceSearchHistory(keyword) }
        ReaderGalleryPlaylist.clear()
        ReaderImageList.set(paths)
        navToLocalImageListReader(page = page, title = allPhotosTitle)
    }

    fun openImageFile(item: LocalGalleryEntity, photoGrid: Boolean) {
        val parentRel = libraryBrowseRelative(parentRelativeOfFile(item.relativePath))
        val folderKey = parentRel.ifEmpty { "." }
        val parent = visibleGalleries.firstOrNull {
            it.rootId == item.rootId &&
                it.kind == LOCAL_GALLERY_KIND_FOLDER &&
                it.relativePath == folderKey
        }
        val dateOrdered = libraryOpenUsesDateSort(Settings.libraryPhotoSortByDate.value)
        val datedNames = libraryFolderImageNames(
            visibleGalleries,
            item.rootId,
            parentRel,
            dateSort = dateOrdered,
        )
        val names = datedNames ?: visibleGalleries
            .asSequence()
            .filter {
                it.rootId == item.rootId &&
                    it.kind == LOCAL_GALLERY_KIND_IMAGE_FILE &&
                    libraryBrowseRelative(parentRelativeOfFile(it.relativePath)) == parentRel
            }
            .map { it.title }
            .sortedWith { a, b -> naturalCompare(a, b) }
            .toList()
            .ifEmpty { listOf(item.title) }
        val page = names.indexOf(item.title).coerceAtLeast(0)
        if (keyword.isNotBlank()) launchIO { recordDeviceSearchHistory(keyword) }
        if (parent != null) {
            if (photoGrid) {
                launchIO { LocalHistory.recordLibraryGallery(parent) }
                openGalleryPhotoGrid(parent, parent.toBaseGalleryInfo())
            } else {
                ReaderGalleryPlaylist.setFromLibrary(
                    sortLibraryItems(
                        visibleGalleries.filter { isLibraryGalleryKind(it.kind) },
                        librarySortMode,
                        libraryRecentOpen,
                        historyTimeByGid,
                    ),
                )
                launchIO { LocalHistory.recordLibraryGallery(parent) }
                navToLocalFolderReader(
                    parent.contentPath,
                    parent.toBaseGalleryInfo(),
                    page,
                    names,
                    dateOrdered = datedNames != null,
                )
            }
            return
        }
        val dir = item.contentPath.toPath().parent?.toString() ?: return
        launchIO { LocalHistory.recordLocalFile(item.contentPath, title = item.title) }
        navToLocalFolderReader(dir, item.toBaseGalleryInfo(), page, names, dateOrdered = datedNames != null)
    }

    /** All-videos list only. Long-press is the other player. A video folder keeps the main switch. */
    fun libraryVideoFileInApp(fileName: String, longPress: Boolean): Boolean = libraryVideoFileUsesMedia3(
        media3 = Settings.useMedia3Player.value,
        media3ForLibrary = Settings.useMedia3PlayerForLibrary.value,
        videoMode = LibraryVideoMode.fromPref(Settings.libraryVideoMode.value),
        longPress = longPress,
        skipUnsupported = shouldSkipMedia3UnsupportedVideo(fileName),
    )

    fun openLibraryItemPrimary(item: LocalGalleryEntity) {
        when (item.kind) {
            LOCAL_GALLERY_KIND_VIDEO_FILE -> openVideoFile(item, inApp = libraryVideoFileInApp(item.title, longPress = false))
            LOCAL_GALLERY_KIND_VIDEO_FOLDER -> openVideoFolder(item)
            LOCAL_GALLERY_KIND_IMAGE_FILE -> openAllPhotosReader(item)
            else -> openGalleryPrimary(item)
        }
    }

    fun openLibraryItemSecondary(item: LocalGalleryEntity) {
        when (item.kind) {
            LOCAL_GALLERY_KIND_VIDEO_FILE -> openVideoFile(item, inApp = libraryVideoFileInApp(item.title, longPress = true))
            LOCAL_GALLERY_KIND_VIDEO_FOLDER -> openVideoFolder(item)
            LOCAL_GALLERY_KIND_IMAGE_FILE -> openImageFile(item, photoGrid = !Settings.libraryPhotoGridMode.value)
            else -> openGallerySecondary(item)
        }
    }

    fun openLibraryItemFolder(item: LocalGalleryEntity) {
        launch {
            val root = roots.firstOrNull { it.id == item.rootId }
                ?: withIOContext { LocalLibrary.loadRoot(item.rootId) }
            val rootPath = root?.let { LocalLibrary.rootPath(it) }
            if (root == null || rootPath == null) {
                snackbar(string(R.string.history_unavailable))
                return@launch
            }
            val targetRel = when (item.kind) {
                LOCAL_GALLERY_KIND_FOLDER,
                LOCAL_GALLERY_KIND_VIDEO_FOLDER,
                -> BrowseFavorites.normalizeRel(item.relativePath)
                LOCAL_GALLERY_KIND_ARCHIVE -> {
                    val zipRel = ZipAsDirListing.parseZipGalleryRelative(item.relativePath)?.first
                        ?: item.relativePath
                    BrowseFavorites.normalizeRel(zipRel).substringBeforeLast('/', "")
                }
                else -> BrowseFavorites.normalizeRel(item.relativePath).substringBeforeLast('/', "")
            }
            openLocalBrowseDir(
                rootId = root.id,
                rootDisplayName = root.displayName,
                rootPath = rootPath,
                relativePath = targetRel,
                preferMediaStore = root.prefersMediaStore,
                fromLibrary = true,
            )
        }
    }

    fun shareLibraryItem(item: LocalGalleryEntity) {
        val path = item.contentPath.toPath()
        val name = ZipPaths.memberLeafName(item.contentPath) ?: path.name
        launchIO { with(context) { BrowseSaveAs.shareLocalFile(path, name) } }
    }

    fun shareLibraryItemViaHttp(item: LocalGalleryEntity) {
        launchIO {
            try {
                val isFile = item.kind == LOCAL_GALLERY_KIND_ARCHIVE ||
                    item.kind == LOCAL_GALLERY_KIND_VIDEO_FILE ||
                    item.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
                val httpItem = if (isFile) {
                    val path = item.contentPath.toPath()
                    val name = ZipPaths.memberLeafName(item.contentPath) ?: path.name
                    HttpShare.startLocalFile(context, item.contentPath, name, mimeTypeForFileName(name))
                } else {
                    HttpShare.startLocalFolder(context, item.contentPath, item.title.safFolderLabel(), gallery = true)
                }
                withUIContext { awaitHttpShareQr(httpItem) }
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

    fun uploadLibraryItem(item: LocalGalleryEntity) {
        val isFile = item.kind == LOCAL_GALLERY_KIND_ARCHIVE ||
            item.kind == LOCAL_GALLERY_KIND_VIDEO_FILE ||
            item.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
        val isFolderGallery = item.kind == LOCAL_GALLERY_KIND_FOLDER
        val name = if (isFile) {
            ZipPaths.memberLeafName(item.contentPath) ?: item.contentPath.toPath().name
        } else {
            item.title.safFolderLabel()
        }
        val file = TransferFile(
            source = TransferLocation(ExplorerWindows.Kind.Local, 0, item.contentPath),
            relative = name,
            directory = !isFile,
            size = item.size.takeIf { it > 0L } ?: -1L,
            mtime = item.mtime,
        )
        launch {
            val files = collectTransferFilesForAction(
                listOf(file to isFolderGallery),
                snackbarHostState,
                context,
                GalleryFileAction.Upload,
            ) ?: return@launch
            val job = UploadTransfers.prepare(files) ?: return@launch
            UploadTransfers.recordUploadHistory(file)
            UploadTransfers.chooseDestination(job)
            explorer.open()
        }
    }

    fun libraryItemCaptionMenu(item: LocalGalleryEntity): LocalGalleryCaptionMenu {
        val isFile = item.kind == LOCAL_GALLERY_KIND_ARCHIVE ||
            item.kind == LOCAL_GALLERY_KIND_VIDEO_FILE ||
            item.kind == LOCAL_GALLERY_KIND_IMAGE_FILE
        return LocalGalleryCaptionMenu(
            isHidden = BrowseManualHidePersist.isLocalGalleryHidden(item, manualHiddenItems),
            tapToOpen = libraryOverflowMenu,
            onToggleHide = { BrowseManualHidePersist.toggleLocalGallery(item) },
            onUpload = { uploadLibraryItem(item) },
            onShare = if (isFile) ({ shareLibraryItem(item) }) else null,
            onShareViaHttp = { shareLibraryItemViaHttp(item) },
            onOpenFolder = { openLibraryItemFolder(item) },
        )
    }

    /** Favourites strip: long-press always unfavourites (toggle on a pin removes it). */
    fun toggleFavorite(fav: FavoriteBrowseSource) {
        if (fav is FavoriteBrowseSource.Usb) return
        notifyFavoriteToggle(
            when (fav) {
                is FavoriteBrowseSource.Local -> BrowseFavorites.toggleLocal(fav.root.id)
                is FavoriteBrowseSource.Smb -> BrowseFavorites.toggleSmb(fav.source.id)
                is FavoriteBrowseSource.WebDav -> BrowseFavorites.toggleWebDav(fav.source.id)
                is FavoriteBrowseSource.Gallery -> BrowseFavorites.toggleGallery(fav.gallery.id)
                is FavoriteBrowseSource.LocalFolder ->
                    BrowseFavorites.toggleLocalFolder(fav.root.id, fav.relativePath)
                is FavoriteBrowseSource.SmbFolder ->
                    BrowseFavorites.toggleSmbFolder(fav.source.id, fav.relativePath)
                is FavoriteBrowseSource.WebDavFolder ->
                    BrowseFavorites.toggleWebDavFolder(fav.source.id, fav.relativePath)
            },
        )
    }

    fun openFavorite(fav: FavoriteBrowseSource) {
        when (fav) {
            is FavoriteBrowseSource.Local -> {
                val path = LocalLibrary.rootPath(fav.root) ?: return
                openLocalBrowseDir(
                    rootId = fav.root.id,
                    rootDisplayName = fav.root.displayName,
                    rootPath = path,
                    relativePath = "",
                    preferMediaStore = fav.root.prefersMediaStore,
                    fromLibrary = true,
                )
            }
            is FavoriteBrowseSource.Smb -> {
                openSmbBrowseDir(
                    sourceId = fav.source.id,
                    remoteDir = "",
                    fromLibrary = true,
                )
            }
            is FavoriteBrowseSource.WebDav -> {
                com.hippo.ehviewer.webdav.MediaAccess.open(fav.source)
                openWebDavBrowseDir(
                    sourceId = fav.source.id,
                    remoteDir = "",
                    fromLibrary = true,
                )
            }
            is FavoriteBrowseSource.Gallery -> openGalleryPrimary(fav.gallery)
            is FavoriteBrowseSource.LocalFolder -> {
                val rootPath = LocalLibrary.rootPath(fav.root) ?: return
                openLocalBrowseDir(
                    rootId = fav.root.id,
                    rootDisplayName = fav.root.displayName,
                    rootPath = rootPath,
                    relativePath = fav.relativePath,
                    preferMediaStore = fav.root.prefersMediaStore,
                    fromLibrary = true,
                )
            }
            is FavoriteBrowseSource.SmbFolder -> {
                openSmbBrowseDir(
                    sourceId = fav.source.id,
                    remoteDir = fav.relativePath,
                    fromLibrary = true,
                )
            }
            is FavoriteBrowseSource.Usb -> UsbVolumes.requestOpen(fav.volume)
            is FavoriteBrowseSource.WebDavFolder -> {
                openWebDavBrowseDir(
                    sourceId = fav.source.id,
                    remoteDir = fav.relativePath,
                    fromLibrary = true,
                )
            }
        }
    }

    fun refresh() {
        launch {
            refreshing = true
            runCatching { LocalLibrary.rescanAll() }
            MediaStoreWatch.resumeAfterManualRefresh()
            refreshing = false
        }
    }

    val libraryShowRecent by Settings.libraryShowRecent.collectAsState()
    val libraryRecentStrip by Settings.libraryRecentStrip.collectAsState()
    val waitingForInitialRecent = libraryShowRecent && keyword.isBlank() && resolvedRecent == null
    val libraryRecentExpanded by Settings.libraryRecentExpanded.collectAsState()
    val libraryFavoritesExpanded by Settings.libraryFavoritesExpanded.collectAsState()
    val recentQuery = keyword.trim()
    val showRecent = libraryShowRecent && recentHistory.isNotEmpty()
    val stripPreviewLimit = browseRecentPreviewLimit(
        grid = listMode != 0,
        gridColumnCount = GalleryGridDefaults.columnCount(),
        listColumnCount = GalleryGridDefaults.listColumnCount(),
    )
    val musicLocked by Settings.libraryMusicExpanded.collectAsState()
    val artistsLocked by Settings.libraryArtistsExpanded.collectAsState()
    val recentStrip = rememberLibraryStrip("recent", libraryRecentExpanded, if (showRecent) recentHistory.size else 0, stripPreviewLimit)
    val favoritesStrip = rememberLibraryStrip("favorites", libraryFavoritesExpanded, if (showFavorites) favorites.size else 0, stripPreviewLimit)
    val musicShowFavorites by Settings.libraryMusicShowFavorites.collectAsState()
    val musicFavoritesExpanded by Settings.libraryMusicFavoritesExpanded.collectAsState()
    val musicFavorites = rememberLibraryStrip(
        "music-favorites",
        musicFavoritesExpanded,
        if (musicShowFavorites && keyword.isBlank()) favorites.size else 0,
        stripPreviewLimit,
    )
    val musicStrip = rememberLibraryStrip("music", musicLocked, if (showMusicStrip) previewIndex?.entries?.size ?: 0 else 0, stripPreviewLimit)
    val artistsStrip = rememberLibraryStrip("artists", artistsLocked, if (showArtistStrip) previewIndex?.artists?.size ?: 0 else 0, stripPreviewLimit)
    val strips = listOf(favoritesStrip, recentStrip, artistsStrip, musicStrip)
    BackHandler(enabled = strips.any { it.canCollapse }) {
        strips.firstOrNull { it.canCollapse }?.collapse()
    }
    val switchToMusic by Settings.librarySwitchToMusic.collectAsState()

    BackHandler(enabled = showMusic) { showMusic = false }
    SearchBarScreen(
        onFilterChange = { keyword = it },
        onFocusChange = { searchFocused = it },
        title = title,
        searchFieldHint = hint,
        searchBarOffsetY = { searchBarOffsetY },
        leadingIcon = {
            // Standalone library menu: sort / layout / display + startup scan + live update.
            LibraryViewModeMenu(showMusic = showMusic, onAddMediaSource = { showAddMediaSource = true })
        },
        trailingIcon = {
            IconButton(
                onClick = {
                    MusicLibrarySession.invalidate()
                    if (showMusic) MediaStoreWatch.resumeAfterManualRefresh() else refresh()
                },
                enabled = !scanning && !refreshing,
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(imageVector = Icons.Default.Refresh, contentDescription = stringResource(R.string.library_rescan))
            }
        },
    ) { paddingValues ->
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

        val animateItems by Settings.animateItems.collectAsState()
        val effectiveSquareGridMode = rememberLibrarySquareGridMode()

        fun LazyGridScope.musicSections(grid: Boolean, albums: Int? = null, artists: Int? = null) {
            val index = previewIndex ?: return
            fun musicHeader(strip: LibraryStrip, title: Int, artists: Boolean) {
                strip.header(this) { tap, hold ->
                    val player = LocalMusicPlayer.current
                    LibraryHeader(
                        stringResource(title),
                        tap,
                        onGrouping = { Settings.libraryGroupByAlbum.value = !groupByAlbum },
                        onLongClick = hold,
                        grouped = groupByAlbum,
                        playable = !index.scanning,
                        play = { shuffle ->
                            val rows = if (artists && !shuffle) {
                                val byArtist = index.entries.groupBy { it.key.artistId }
                                index.artists.flatMap { byArtist.getValue(it.first) }
                            } else {
                                index.entries
                            }
                            index.play(player, shuffle, rows)
                        },
                    )
                }
            }
            if (albums == null) musicHeader(musicStrip, com.hippo.ehviewer.R.string.music_title, artists = false)
            items(albums ?: musicStrip.visibleCount, key = { "music:${index.entries[it].id}" }) { position ->
                Box(Modifier.thenIf(animateItems) { animateItem() }) {
                    CompositionLocalProvider(LocalLibraryCaptionTap provides libraryOverflowMenu) {
                        LibraryMusicCell(index.music, index.entries[position], grid, groupByAlbum) { previewAlbum = it }
                    }
                }
            }
            if (artists == null && musicStrip.empty) {
                musicHeader(artistsStrip, com.hippo.ehviewer.R.string.music_artists, artists = true)
            } else if (artists == null) {
                artistsStrip.header(this, com.hippo.ehviewer.R.string.music_artists)
            }
            items(artists ?: artistsStrip.visibleCount, key = { "artist:${index.artists[it].first}" }) { position ->
                val (id, name) = index.artists[position]
                Box(Modifier.thenIf(animateItems) { animateItem() }) {
                    LibraryArtistCell(index, id, name, grid) { previewArtist = id }
                }
            }
        }

        @Composable
        fun MediaHeader(
            modifier: Modifier = Modifier,
            videos: Boolean = librarySection == LibrarySection.Videos,
            preview: Boolean = false,
            tap: (() -> Unit)? = null,
            hold: (() -> Unit)? = null,
        ) {
            val toggleAll = if (videos) ::toggleLibraryVideoMode else ::toggleLibraryPhotoMode
            LibraryHeader(
                stringResource(if (videos) R.string.browse_videos else R.string.browse_photos),
                onClick = tap ?: ::toggleLibrarySection,
                onLongClick = hold ?: toggleAll,
                modifier = modifier.thenIf(preview && listMode == 0) { padding(horizontal = gridMargin) },
                onGrouping = toggleAll,
                grouped = if (videos) libraryVideoMode == LibraryVideoMode.Files else libraryPhotoMode == LibraryPhotoMode.Files,
                videos = videos,
            )
        }

        fun LazyGridScope.recentSection(grid: Boolean) {
            if (!libraryTabs) recentStrip.header(this, R.string.browse_recent)
            val swipeExpand = Modifier.recentSwipeDownToExpand(libraryTabs && recentStrip.canToggle && !recentStrip.canCollapse, recentStrip::toggle)
            if (libraryRecentStrip && !recentStrip.canCollapse && recentStrip.visibleCount > 0) {
                libraryRecentHorizontalStrip(
                    items = recentHistory,
                    grid = grid,
                    animateItems = animateItems,
                    hidden = hiddenRecents,
                    showPages = showPages,
                    showProgress = showProgress,
                    swipeExpand = swipeExpand,
                    hasHeader = !libraryTabs,
                    open = { info -> openHistoryRecord(context, info, recentQuery) },
                    folder = { info -> openFolderFromHistory(context, info, recentQuery, fromLibrary = true) },
                )
                return
            }
            val shown = recentHistory.take(recentStrip.visibleCount)
            items(shown, key = { "recent-${it.gid}" }) { info ->
                val itemMod = Modifier.thenIf(animateItems) { animateItem() }.then(swipeExpand).hiddenBadge(info.gid in hiddenRecents, grid)
                LibraryRecentItem(
                    info,
                    grid,
                    itemMod,
                    showPages,
                    showProgress,
                    open = { openHistoryRecord(context, info, recentQuery) },
                    folder = { openFolderFromHistory(context, info, recentQuery, fromLibrary = true) },
                )
            }
        }

        fun LazyGridScope.favoritesSection(grid: Boolean, strip: LibraryStrip = favoritesStrip, modifier: Modifier = Modifier, count: Int? = null) {
            if (count == null) strip.header(this, R.string.browse_favorites, modifier)
            val shown = favorites.take(count ?: strip.visibleCount)
            items(shown, key = { "fav-${it.key}" }) { fav ->
                val itemMod = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(hiddenFavorite(fav), grid)
                if (grid) {
                    FavoriteSourceGridCell(
                        fav = fav,
                        onClick = { openFavorite(fav) },
                        onLongClick = { toggleFavorite(fav) },
                        modifier = itemMod,
                    )
                } else {
                    when (fav) {
                        is FavoriteBrowseSource.Gallery -> LocalGalleryListItem(
                            gallery = fav.gallery,
                            onClick = { openGalleryPrimary(fav.gallery) },
                            onLongClick = { toggleFavorite(fav) },
                            showPages = showPages,
                            showProgress = showProgress,
                            modifier = itemMod.fillMaxWidth(),
                        )
                        else -> FavoriteSourceListRow(
                            fav = fav,
                            onClick = { openFavorite(fav) },
                            onLongClick = { toggleFavorite(fav) },
                            modifier = itemMod,
                        )
                    }
                }
            }
        }

        fun visibleMedia(items: List<LocalGalleryEntity>) = if (scanHiddenFiles || manualHiddenItems.isEmpty()) {
            items
        } else {
            items.filterNot { BrowseManualHidePersist.isLocalGalleryHidden(it, manualHiddenItems) }
        }
        val photos = remember(listing?.photos, manualHiddenItems, scanHiddenFiles) { visibleMedia(listing?.photos.orEmpty()) }
        val videos = remember(listing?.videos, manualHiddenItems, scanHiddenFiles) { visibleMedia(listing?.videos.orEmpty()) }
        val displayedGalleries = if (listing?.key?.section == LibrarySection.Videos) videos else photos
        fun LazyGridScope.mediaItems(grid: Boolean, rows: List<LocalGalleryEntity> = displayedGalleries, count: Int = rows.size) {
            items(count, key = { rows[it].id }) { position ->
                val gallery = rows[position]
                val itemMod = Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(hiddenGallery(gallery), grid)
                val menu = libraryItemCaptionMenu(gallery)
                val open = { openLibraryItemPrimary(gallery) }
                val secondary = { openLibraryItemSecondary(gallery) }
                if (grid) {
                    LocalGalleryGridItem(gallery, open, secondary, showPages, showProgress, itemMod, menu)
                } else {
                    LocalGalleryListItem(gallery, open, secondary, showPages, showProgress, itemMod.fillMaxWidth(), menu)
                }
            }
        }

        val photoStrip = rememberLibraryStrip(if (showMusic) "photo" else "media-photo", if (showMusic) photoLocked else mediaLocked, photos.size, stripPreviewLimit)
        val videoStrip = rememberLibraryStrip(if (showMusic) "video" else "media-video", if (showMusic) videoLocked else mediaLocked, videos.size, stripPreviewLimit)
        val showPhotos = keyword.isBlank() && showPhotoStrip && !photoStrip.empty
        val showVideos = keyword.isBlank() && showVideoStrip && !videoStrip.empty
        fun LazyGridScope.mediaSection(strip: LibraryStrip, rows: List<LocalGalleryEntity>, video: Boolean) {
            strip.header(this) { expand, _ ->
                MediaHeader(
                    videos = video,
                    preview = true,
                    tap = {
                        if (showMusic) {
                            expand()
                        } else {
                            Settings.librarySection.value = if (video) LibrarySection.Videos.prefValue else LibrarySection.Galleries.prefValue
                            previewArtist = null
                        }
                    },
                    hold = expand,
                )
            }
            mediaItems(listMode != 0, rows, strip.visibleCount)
        }

        // The selected section already has a full listing below the previews.
        val previewVideos = listing?.key?.section != LibrarySection.Videos
        val otherMedia = if (previewVideos) videoStrip else photoStrip
        val showOtherMedia = showMediaStrip && keyword.isBlank() && !otherMedia.empty
        val mediaPreview: (LazyGridScope.() -> Unit)? = if (showPhotos || showVideos) {
            {
                if (showPhotos) mediaSection(photoStrip, photos, video = false)
                if (showVideos) mediaSection(videoStrip, videos, video = true)
            }
        } else {
            null
        }
        val favoritesPreview: (LazyGridScope.() -> Unit)? = if (musicFavorites.empty) {
            null
        } else {
            { favoritesSection(listMode != 0, musicFavorites, Modifier.thenIf(listMode == 0) { padding(horizontal = gridMargin) }) }
        }
        val collapsePreview = when {
            musicFavorites.canCollapse -> musicFavorites::collapse
            showVideos && videoStrip.canCollapse -> videoStrip::collapse
            showPhotos && photoStrip.canCollapse -> photoStrip::collapse
            else -> null
        }
        val libraryPinnedRaw by Settings.libraryPinnedTabs.collectAsState()
        val musicPinnedRaw by Settings.musicPinnedTabs.collectAsState()
        val pinnedLibraryTabs = remember(libraryPinnedRaw, roots, smbSources, webDavSources) {
            LibraryPinnedTabs.resolve(libraryPinnedRaw, roots, smbSources, webDavSources)
        }
        val pinnedMusicTabs = remember(musicPinnedRaw, roots, smbSources, webDavSources) {
            LibraryPinnedTabs.resolve(musicPinnedRaw, roots, smbSources, webDavSources)
        }
        var selectedExtra by rememberSaveable {
            val restore = LibraryStartupTab.fromPref(Settings.libraryStartupTab.value) == LibraryStartupTab.LastUsed
            mutableStateOf(if (restore) Settings.libraryLastExtraTab.value.takeIf(String::isNotEmpty) else null)
        }
        var selectedMusicExtra by rememberSaveable {
            val restore = LibraryStartupTab.fromPref(Settings.libraryStartupTab.value) == LibraryStartupTab.LastUsed
            mutableStateOf(if (restore) Settings.libraryMusicLastExtraTab.value.takeIf(String::isNotEmpty) else null)
        }
        LaunchedEffect(selectedExtra) {
            Settings.libraryLastExtraTab.value = selectedExtra.orEmpty()
        }
        LaunchedEffect(selectedMusicExtra) {
            Settings.libraryMusicLastExtraTab.value = selectedMusicExtra.orEmpty()
        }
        val hideLocalMediaTabs = !hasLibrarySources && pinnedLibraryTabs.isNotEmpty()
        val effectiveLibraryExtra = selectedExtra ?: if (hideLocalMediaTabs && libraryTabs) {
            pinnedLibraryTabs.firstOrNull()?.let { "pin:${it.key}" }
        } else {
            null
        }
        val activePinnedLibrary = remember(effectiveLibraryExtra, pinnedLibraryTabs, libraryTabs, showMusic) {
            if (!libraryTabs || showMusic) null else pinnedLibraryTabs.firstOrNull { "pin:${it.key}" == effectiveLibraryExtra }
        }
        val activePinnedLibraryListing = rememberPinnedPathListing(activePinnedLibrary, roots, smbSources, webDavSources)
        val activeLibraryIsServerFolder = activePinnedLibrary != null &&
            activePinnedLibrary.kind == com.hippo.ehviewer.library.ExplorerWindows.Kind.WebDav &&
            activePinnedLibrary.relativePath.isNotEmpty() &&
            activePinnedLibrary.relativePath != PLEX_CONTINUE_WATCHING &&
            webDavSources.firstOrNull { it.id == activePinnedLibrary.sourceId }?.isMediaServer == true
        val (activeLibraryServerSort, _) = rememberServerLibrarySort(
            activePinnedLibrary?.sourceId ?: 0L,
            activePinnedLibrary?.relativePath?.takeIf { activeLibraryIsServerFolder },
        )
        val hasLocalMusicSources = musicCatalog.key.sources.isNotEmpty()
        val effectiveMusicExtra = selectedMusicExtra ?: if (!hasLocalMusicSources && musicTabs) {
            pinnedMusicTabs.firstOrNull()?.let { "pin:${it.key}" }
        } else {
            null
        }
        val activePinnedMusic = remember(effectiveMusicExtra, pinnedMusicTabs, musicTabs, showMusic) {
            if (!musicTabs || !showMusic) null else pinnedMusicTabs.firstOrNull { "pin:${it.key}" == effectiveMusicExtra }
        }
        val activeMusicIsServerFolder = activePinnedMusic != null &&
            activePinnedMusic.kind == com.hippo.ehviewer.library.ExplorerWindows.Kind.WebDav &&
            activePinnedMusic.relativePath.isNotEmpty() &&
            activePinnedMusic.relativePath != PLEX_CONTINUE_WATCHING &&
            webDavSources.firstOrNull { it.id == activePinnedMusic.sourceId }?.isMediaServer == true
        val activePinnedMusicTarget = remember(activePinnedMusic, activeMusicIsServerFolder) {
            val item = activePinnedMusic ?: return@remember null
            if (!activeMusicIsServerFolder) return@remember item
            val baseLib = item.relativePath.substringBefore('/')
            val rel = ServerMusicView.Albums.path(baseLib).joinToString("/")
            if (rel == item.relativePath) item else item.copy(key = "${item.key}:$rel", relativePath = rel)
        }
        val activePinnedMusicListing = rememberPinnedPathListing(activePinnedMusicTarget, roots, smbSources, webDavSources)
        val tabScope = rememberCoroutineScope()
        val tabMusicPlayer = LocalMusicPlayer.current
        fun openPinnedInFolderView(item: com.hippo.ehviewer.library.SavedExplorerPaths.Resolved, musicServerFolder: Boolean = false) {
            with(navigator) {
                when (item.kind) {
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.Local -> {
                        val root = roots.firstOrNull { it.id == item.sourceId } ?: return
                        val rootPath = LocalLibrary.rootPath(root) ?: return
                        openLocalBrowseDir(
                            rootId = root.id,
                            rootDisplayName = root.displayName,
                            rootPath = rootPath,
                            relativePath = item.relativePath,
                            preferMediaStore = root.prefersMediaStore,
                            fromLibrary = true,
                        )
                    }
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.Smb ->
                        openSmbBrowseDir(item.sourceId, item.relativePath, fromLibrary = true)
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.WebDav -> {
                        val targetDir = when {
                            item.relativePath == PLEX_CONTINUE_WATCHING -> ""
                            musicServerFolder -> ServerMusicView.Albums.path(item.relativePath.substringBefore('/')).joinToString("/")
                            else -> item.relativePath
                        }
                        openWebDavBrowseDir(item.sourceId, targetDir, fromLibrary = true)
                    }
                }
            }
        }
        fun extraTabs(grid: Boolean, music: Boolean) = buildList {
            val favoritesTab = if (music) musicFavorites else favoritesStrip
            if (!favoritesTab.empty) {
                add(
                    LibraryTab(R.string.browse_favorites, favoritesTab) { count ->
                        favoritesSection(grid, favoritesTab, count = count)
                    },
                )
            }
            if (music) {
                if (showPhotos) add(LibraryTab(R.string.browse_photos, photoStrip) { mediaItems(grid, photos, it) })
                if (showVideos) add(LibraryTab(R.string.browse_videos, videoStrip) { mediaItems(grid, videos, it) })
            } else {
                if (!musicStrip.empty) add(LibraryTab(com.hippo.ehviewer.R.string.music_title, musicStrip) { musicSections(grid, it, 0) })
                if (!artistsStrip.empty) add(LibraryTab(com.hippo.ehviewer.R.string.music_artists, artistsStrip) { musicSections(grid, 0, it) })
            }
            val pinned = if (music) pinnedMusicTabs else pinnedLibraryTabs
            val listing = if (music) activePinnedMusicListing else activePinnedLibraryListing
            for (item in pinned) {
                val webDavSrc = if (item.kind == com.hippo.ehviewer.library.ExplorerWindows.Kind.WebDav) {
                    webDavSources.firstOrNull { it.id == item.sourceId }
                } else {
                    null
                }
                val isServerFolder = webDavSrc?.isMediaServer == true &&
                    item.relativePath.isNotEmpty() &&
                    item.relativePath != PLEX_CONTINUE_WATCHING
                val tabIcon = when (item.kind) {
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.Local -> Icons.Default.Folder
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.Smb -> Icons.Default.Lan
                    com.hippo.ehviewer.library.ExplorerWindows.Kind.WebDav ->
                        webDavSrc?.sourceIcon() ?: Icons.Default.Cloud
                }
                add(
                    LibraryTab(
                        id = "pin:${item.key}",
                        labelText = item.title,
                        icon = tabIcon,
                        pinnedKey = item.key,
                        onReselect = { openPinnedInFolderView(item, musicServerFolder = music && isServerFolder) },
                    ) {
                        pinnedPathItems(
                            listing = listing,
                            grid = grid,
                            animateItems = animateItems,
                            query = keyword,
                            context = context,
                            scope = tabScope,
                            navigator = navigator,
                            musicPlayer = tabMusicPlayer,
                            onOpenHistory = { info -> openHistoryRecord(context, info, keyword) },
                            serverSort = if (isServerFolder && !music) activeLibraryServerSort else null,
                            musicMode = music,
                        )
                    },
                )
            }
        }
        TabReselectHandler(LibraryScreenDestination) {
            if (showMusic) {
                showMusic = false
            } else {
                previewAlbum = null
                previewArtist = null
                strips.forEach { it.collapse() }
                if (switchToMusic) {
                    showMusic = true
                } else {
                    val onExtraTab = libraryTabs && !hideLocalMediaTabs && selectedExtra != null && run {
                        val extras = extraTabs(listMode != 0, false)
                        val preview = if (recentStrip.empty) extras.firstOrNull { it.strip != null } else null
                        extras.any { it != preview && it.id == selectedExtra }
                    }
                    selectedExtra = null
                    if (!onExtraTab) toggleLibrarySection()
                }
            }
        }
        val mediaTabs = listOf(R.string.browse_photos, R.string.browse_videos)
        val showAddSource = rootsLoaded && !hasLibrarySources && keyword.isBlank()
        val isEmpty = displayedGalleries.isEmpty() && strips.all { it.empty } && !showSectionHeader && !(libraryTabs && pinnedLibraryTabs.isNotEmpty())
        fun LazyGridScope.mediaListing(grid: Boolean) {
            if (!libraryTabs && showOtherMedia) mediaSection(otherMedia, if (previewVideos) videos else photos, video = previewVideos)
            if (!libraryTabs && showSectionHeader) {
                item(key = "gal-hdr", span = { GridItemSpan(maxLineSpan) }) {
                    MediaHeader(Modifier.thenIf(animateItems) { animateItem() })
                }
            } else if (!isEmpty && showAddSource) {
                item(key = "add-source", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        LibraryAddSourceButton { showAddMediaSource = true }
                    }
                }
            }
            mediaItems(grid)
        }
        fun LazyGridScope.visualSections(grid: Boolean) {
            recentSection(grid)
            if (!libraryTabs) {
                favoritesSection(grid)
                musicSections(grid)
                mediaListing(grid)
                return
            }
            val extras = extraTabs(grid, false)
            val preview = if (recentStrip.empty) extras.firstOrNull { it.strip != null } else null
            preview?.let { it.content(this, it.strip?.visibleCount ?: 0) }
            val tabs = extras.filter { it != preview }
            val selected = tabs.firstOrNull { it.id == effectiveLibraryExtra }
                ?: if (hideLocalMediaTabs) tabs.firstOrNull { it.pinnedKey != null } ?: tabs.firstOrNull() else null
            val mediaChoices = if (hideLocalMediaTabs) emptyList() else mediaTabs.map { LibraryFilterChoice.builtin(it) }
            val tabChoices = tabs.map { it.toFilterChoice() }
            val allChoices = mediaChoices + tabChoices
            if (allChoices.isNotEmpty()) {
                val active = selected?.toFilterChoice()
                    ?: mediaChoices.firstOrNull {
                        it.labelRes == if (librarySection == LibrarySection.Videos) R.string.browse_videos else R.string.browse_photos
                    }
                    ?: allChoices.first()
                libraryFilterRow(
                    choices = allChoices,
                    active = active,
                    preview = preview?.strip ?: recentStrip,
                    grid = grid,
                    select = { choice ->
                        val res = choice.labelRes
                        if (res != null && res in mediaTabs) {
                            selectedExtra = null
                            when (res) {
                                R.string.browse_videos -> if (active == choice) toggleLibraryVideoMode() else selectMediaSection(LibrarySection.Videos)
                                R.string.browse_photos -> if (active == choice) toggleLibraryPhotoMode() else selectMediaSection(LibrarySection.Galleries)
                            }
                        } else if (active == choice) {
                            selected?.onReselect?.invoke()
                        } else {
                            selectedExtra = choice.id
                        }
                    },
                    onLongClick = { choice ->
                        choice.pinnedKey?.let { key ->
                            if (selectedExtra == choice.id) selectedExtra = null
                            if (LibraryPinnedTabs.remove(key, music = false)) {
                                Toast.makeText(context, R.string.explorer_removed_from_library_tabs, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    trailing = if (tabs.isEmpty()) {
                        {
                            val videos = librarySection == LibrarySection.Videos
                            val grouped = if (videos) libraryVideoMode == LibraryVideoMode.Files else libraryPhotoMode == LibraryPhotoMode.Files
                            TabRowIconButton(
                                onClick = if (videos) ::toggleLibraryVideoMode else ::toggleLibraryPhotoMode,
                            ) {
                                Icon(
                                    Icons.Default.Loop,
                                    stringResource(if (videos) R.string.library_video_all else R.string.library_photo_all),
                                    Modifier.size(20.dp),
                                    tint = if (grouped) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            if (selected != null) selected.content(this, selected.strip?.count ?: 0) else mediaListing(grid)
        }
        val listPadding = PaddingValues(
            top = paddingValues.calculateTopPadding() + gridMargin,
            bottom = paddingValues.calculateBottomPadding() + gridMargin,
        )

        @Composable
        fun VisualLibrary() {
            // Recents sit above the media grid. Resolve the initial strip before laying out
            // photos so the grid's first visible item stays in the same place.
            if (waitingForInitialRecent) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularWavyProgressIndicator()
                }
                return
            }
            val album = previewAlbum
            if (album != null && previewIndex != null) {
                BackHandler { previewAlbum = null }
                MusicAlbumList(album, rememberLazyGridState(), Modifier.padding(listPadding), previewIndex.music, { false }, { null })
                return
            }
            BackHandler(enabled = !showMusic && showOtherMedia && otherMedia.canCollapse) { otherMedia.collapse() }
            Box(Modifier.fillMaxSize()) {
                // Always keep the Lazy list/grid mounted so scroll state is not recreated when
                // empty ↔ non-empty briefly flips (e.g. re-subscribe after pop back).
                if (listMode == 0) {
                    // Rows stay full width. Section titles pick up the grid margin via
                    // LocalBrowseListHeaderInset, and the block starts at the same top inset as the grid.
                    CompositionLocalProvider(LocalBrowseListHeaderInset provides gridMargin) {
                        FastScrollLazyVerticalGrid(
                            columns = GalleryGridDefaults.listColumns(),
                            modifier = Modifier.nestedScroll(searchBarConnection).fillMaxSize(),
                            state = listState,
                            contentPadding = listPadding,
                        ) {
                            visualSections(grid = false)
                        }
                    }
                } else {
                    val gridSpacing = GalleryGridDefaults.spacedBy()
                    FastScrollLazyVerticalGrid(
                        columns = GalleryGridDefaults.columns(),
                        modifier = Modifier.nestedScroll(searchBarConnection).fillMaxSize(),
                        state = gridState,
                        contentPadding = GalleryGridDefaults.contentPadding(paddingValues),
                        verticalArrangement = gridSpacing,
                        horizontalArrangement = gridSpacing,
                    ) {
                        visualSections(grid = true)
                    }
                }

                // With no library sources, never wait on scan/prepare — show empty immediately.
                val awaitingLibrary = hasLibrarySources || !rootsLoaded
                if (isEmpty && !(awaitingLibrary && (scanning || preparingList)) && !refreshing) {
                    Column(
                        modifier = Modifier
                            .padding(paddingValues)
                            .padding(horizontal = marginH)
                            .fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (keyword.isNotBlank()) {
                            Text(
                                text = stringResource(
                                    if (librarySection == LibrarySection.Videos) {
                                        R.string.library_empty_videos
                                    } else {
                                        R.string.library_empty
                                    },
                                ),
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (showAddSource) {
                            LibraryAddSourceButton { showAddMediaSource = true }
                        }
                    }
                }

                if (awaitingLibrary && (scanning || preparingList) && galleries.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularWavyProgressIndicator()
                    }
                }
            }
        }

        val pullState = rememberPullToRefreshState()
        val recentIcons = remember(webDavSources) {
            webDavSources.filter { it.isMediaServer || it.isOpds }.associate { it.id to it.sourceIcon() }
        }
        CompositionLocalProvider(
            LocalSquareGridModeOverride provides effectiveSquareGridMode,
            LocalRecentIcons provides recentIcons,
        ) {
            PullToRefreshBox(
                state = pullState,
                isRefreshing = false,
                onRefresh = {
                    showMusic = !showMusic
                },
                modifier = Modifier.fillMaxSize(),
                indicator = {
                    Box(
                        Modifier.matchParentSize().padding(top = paddingValues.calculateTopPadding()).clipToBounds(),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        PullToRefreshDefaults.IndicatorBox(
                            state = pullState,
                            isRefreshing = false,
                            containerColor = PullToRefreshDefaults.indicatorContainerColor.copy(alpha = 1f),
                            elevation = 3.dp,
                            modifier = Modifier.graphicsLayer {
                                alpha = (pullState.distanceFraction * 2f).coerceIn(0f, 1f)
                            },
                        ) {
                            val pullingToLibrary = remember(pullState.distanceFraction > 0f) { showMusic }
                            Icon(
                                if (pullingToLibrary) Icons.Default.Photo else Icons.Default.MusicNote,
                                contentDescription = stringResource(if (pullingToLibrary) R.string.library else com.hippo.ehviewer.R.string.music_title),
                                modifier = Modifier.graphicsLayer { rotationZ = pullState.distanceFraction * 150f },
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                },
            ) {
                libraryTransition.Crossfade { music ->
                    var musicArtist by rememberSaveable { mutableStateOf<String?>(null) }
                    val artist = if (music) musicArtist else previewArtist
                    val libraryState = rememberLazyGridState()
                    fun setArtist(id: String?) {
                        searchBarOffsetY = 0
                        if (music) musicArtist = id else previewArtist = id
                    }
                    BackHandler(enabled = artist != null) { setArtist(null) }
                    Crossfade(targetState = artist, label = "Library artist folder") { id ->
                        if (!music && id == null) {
                            VisualLibrary()
                        } else {
                            CompositionLocalProvider(LocalLibraryCaptionTap provides libraryOverflowMenu) {
                                LibraryMusic(
                                    musicCatalog, listMode != 0, if (listMode == 0) listPadding else paddingValues, keyword,
                                    Modifier.nestedScroll(searchBarConnection),
                                    onAdd = if (rootsLoaded && musicCatalog.key.sources.isEmpty()) ({ showAddMediaSource = true }) else null,
                                    artistId = id,
                                    setArtist = ::setArtist,
                                    libraryState = libraryState,
                                    onAlbumChange = { searchBarOffsetY = 0 },
                                    tabs = if (musicTabs && id == null) extraTabs(listMode != 0, true) else null,
                                    selectedExtra = selectedMusicExtra,
                                    onSelectExtra = { selectedMusicExtra = it },
                                    onRemovePinnedTab = { key ->
                                        if (LibraryPinnedTabs.remove(key, music = true)) {
                                            Toast.makeText(context, R.string.explorer_removed_from_music_tabs, Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    mediaPreview = mediaPreview,
                                    favoritesPreview = favoritesPreview,
                                    collapsePreview = collapsePreview,
                                    musicHistory = musicHistory,
                                    historyTimeByGid = historyTimeByGid.takeIf { historyTimesLoaded },
                                    openRecentFolder = { openFolderFromHistory(context, it, keyword.trim(), fromLibrary = true) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryAddSourceButton(onClick: () -> Unit) {
    Button(onClick = onClick) {
        Icon(Icons.Default.Add, contentDescription = null)
        Text(stringResource(R.string.add_media_source), modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun FavoriteSourceListRow(
    fav: FavoriteBrowseSource,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val videoFolderCover by Settings.videoFolderCover.collectAsState()
    val folderThumbKey = folderFavoriteDisplayThumbKey(fav, videoFolderCover)
    var resolvedThumb by remember(folderThumbKey, browseFolderThumbs) { mutableStateOf<String?>(null) }
    if (browseFolderThumbs && folderThumbKey != null) {
        LaunchedEffect(folderThumbKey) {
            resolvedThumb = withIOContext { HistoryThumbKey.resolveReadablePath(folderThumbKey) }
        }
    }
    val isGallery = fav is FavoriteBrowseSource.Gallery && isLibraryGalleryKind(fav.gallery.kind)
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = isGallery)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = isGallery)
    val listDecodePx = CoverThumb.listDecodePx()
    BrowseFolderListItem(
        headlineContent = {
            Text(
                fav.displayName,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            // Same type icon idea as favourite grid caption (Lan/Cloud badge / source glyph).
            BrowseListSupportingContent(
                text = favoriteMetaLine(fav),
                typeIcon = favoriteListTypeIcon(fav),
            )
        },
        leadingContent = {
            when {
                fav is FavoriteBrowseSource.Gallery -> CoverImage(
                    coverPath = fav.gallery.coverPath,
                    sizePx = listDecodePx,
                    archiveContentPath = fav.gallery.contentPath.takeIf {
                        fav.gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE
                    },
                    placeholder = if (fav.gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                        Icons.Default.Inventory2
                    } else {
                        Icons.Default.Folder
                    },
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                )
                browseFolderThumbs && resolvedThumb != null -> CoverImage(
                    coverPath = folderThumbKey,
                    sizePx = listDecodePx,
                    placeholder = Icons.Default.Folder,
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                )
                else -> Box(
                    modifier = leadMod,
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        favoriteIcon(fav),
                        contentDescription = null,
                        modifier = Modifier.size(BrowseListLeadingIconSize),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            ),
    )
}

/**
 * Square favourite grid cell (column width from [GalleryGridDefaults]).
 * Sources: 42.dp icon above caption.
 * Galleries, and folder favourites with a **cache-hit** thumb while
 * [Settings.browseFolderThumbs] is on: full-bleed cover + bottom label scrim.
 * Folder thumbs off, or a miss / no key: classic folder icon layout. The thumb
 * resolve effect does not run when folder thumbs are off.
 */
@Composable
internal fun FavoriteSourceGridCell(
    fav: FavoriteBrowseSource,
    onClick: () -> Unit,
    onLongClick: () -> Unit = onClick,
    iconSize: Dp = BrowseGridPlaceholderIconSize,
    labelStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelMedium,
    modifier: Modifier = Modifier,
    aspectRatio: Float? = null,
) {
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val videoFolderCover by Settings.videoFolderCover.collectAsState()
    val folderThumbKey = folderFavoriteDisplayThumbKey(fav, videoFolderCover)
    var resolvedFolderThumb by remember(folderThumbKey, browseFolderThumbs) { mutableStateOf<String?>(null) }
    if (browseFolderThumbs && folderThumbKey != null) {
        LaunchedEffect(folderThumbKey) {
            resolvedFolderThumb = withIOContext { HistoryThumbKey.resolveReadablePath(folderThumbKey) }
        }
    }
    val useGalleryThumbStyle = fav is FavoriteBrowseSource.Gallery ||
        (browseFolderThumbs && resolvedFolderThumb != null)
    val isGallery = fav is FavoriteBrowseSource.Gallery && isLibraryGalleryKind(fav.gallery.kind)
    val cellAspectRatio = aspectRatio ?: GalleryGridDefaults.cellAspectRatio(isGallery)
    val captionLines = if (aspectRatio == null) libraryCaptionMaxLines(fav.displayName, isGallery, cellAspectRatio) else 2
    ElevatedCard(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier.fillMaxWidth().aspectRatio(cellAspectRatio),
        colors = GalleryGridDefaults.cardColors(),
    ) {
        if (useGalleryThumbStyle) {
            // Full-bleed thumb; name on a highly transparent bottom bar.
            Box(Modifier.fillMaxSize().clip(ShapeDefaults.Medium)) {
                val gridDecodePx = GalleryGridDefaults.gridDecodePx()
                when (fav) {
                    is FavoriteBrowseSource.Gallery -> {
                        val gallery = fav.gallery
                        CoverImage(
                            coverPath = gallery.coverPath,
                            sizePx = gridDecodePx,
                            archiveContentPath = gallery.contentPath.takeIf {
                                gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE
                            },
                            placeholder = if (gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                                Icons.Default.Inventory2
                            } else {
                                Icons.Default.Folder
                            },
                            placeholderSize = iconSize,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    else -> CoverImage(
                        coverPath = folderThumbKey,
                        sizePx = gridDecodePx,
                        placeholder = Icons.Default.Folder,
                        placeholderSize = iconSize,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Text(
                    text = fav.displayName,
                    style = labelStyle,
                    color = Color.White,
                    maxLines = captionLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .coverCaptionScrim()
                        .padding(horizontal = namePadH)
                        .padding(top = 4.dp, bottom = namePadBottom),
                )
            }
        } else {
            // Network folders: main Folder icon + small Lan/Cloud badge left of caption
            // (same size as labelMedium).
            val networkBadge = when (fav) {
                is FavoriteBrowseSource.SmbFolder -> Icons.Default.Lan
                is FavoriteBrowseSource.WebDavFolder -> fav.source.sourceIcon()
                else -> null
            }
            val labelIconSize = with(LocalDensity.current) {
                labelStyle.fontSize.toDp()
            }
            // ElevatedCard content is already a fillMaxSize Column.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(ShapeDefaults.Medium),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    favoriteIcon(fav),
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = namePadH)
                    .padding(bottom = namePadBottom),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (networkBadge != null) {
                    Icon(
                        networkBadge,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(labelIconSize),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = fav.displayName,
                    style = labelStyle,
                    maxLines = captionLines,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Stored cover key for folder favourites only (null for whole sources / galleries). */
internal fun folderFavoriteThumbKey(fav: FavoriteBrowseSource): String? = when (fav) {
    is FavoriteBrowseSource.LocalFolder -> fav.thumbKey
    is FavoriteBrowseSource.SmbFolder -> fav.thumbKey
    is FavoriteBrowseSource.WebDavFolder -> fav.thumbKey
    else -> null
}

/**
 * Folder-favourite thumb for paint. Stored video keys remain on the favourite;
 * [videoFolderCoverEnabled] off skips resolve / display.
 */
internal fun folderFavoriteDisplayThumbKey(
    fav: FavoriteBrowseSource,
    videoFolderCoverEnabled: Boolean,
): String? {
    val key = folderFavoriteThumbKey(fav) ?: return null
    if (!videoFolderCoverEnabled && HistoryThumbKey.isVideoThumbKey(key)) return null
    return key
}

/** Same meta tokens as library / folder list (`Dir` / `SMB` / `WebDAV` / `Folder` / `ZIP` · …). */
@Composable
private fun favoriteMetaLine(fav: FavoriteBrowseSource): String {
    val typeLabel = when (fav) {
        is FavoriteBrowseSource.Local -> "Dir"
        is FavoriteBrowseSource.Smb -> "SMB"
        is FavoriteBrowseSource.WebDav -> if (fav.source.baseUrl.mediaServer != null) webDavSubtitle(fav.source) else "WebDAV"
        is FavoriteBrowseSource.LocalFolder,
        is FavoriteBrowseSource.SmbFolder,
        is FavoriteBrowseSource.WebDavFolder,
        -> "Dir"
        is FavoriteBrowseSource.Gallery -> {
            val g = fav.gallery
            if (g.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                browseFileExtensionLabel(g.contentPath)
            } else {
                "Folder"
            }
        }
        is FavoriteBrowseSource.Usb ->
            if (fav.volume.kind == ExternalStorageKind.SdCard) "SD" else "USB"
    }
    return when (fav) {
        is FavoriteBrowseSource.Gallery -> {
            val g = fav.gallery
            val archiveSize = remember(g.contentPath, g.kind) {
                if (g.kind != LOCAL_GALLERY_KIND_ARCHIVE) {
                    0L
                } else {
                    runCatching {
                        java.io.File(g.contentPath).takeIf { it.isFile }?.length() ?: 0L
                    }.getOrDefault(0L)
                }
            }
            browseListSupportingLine(
                typeLabel = typeLabel,
                sizeBytes = archiveSize,
                pageCount = g.pageCount,
                lastModifiedMs = g.mtime,
            )
        }
        else -> browseListSupportingLine(typeLabel = typeLabel)
    }
}

/** Leading / center glyph for favourite grid icon layout (Folder for network folder pins). */
internal fun favoriteIcon(fav: FavoriteBrowseSource): ImageVector = when (fav) {
    is FavoriteBrowseSource.Local ->
        if (fav.root.isLibraryRole) Icons.AutoMirrored.Filled.LibraryBooks else Icons.Default.Folder
    is FavoriteBrowseSource.Smb -> Icons.Default.Lan
    is FavoriteBrowseSource.WebDav -> fav.source.sourceIcon()
    is FavoriteBrowseSource.Gallery -> Icons.Default.Folder
    is FavoriteBrowseSource.LocalFolder -> Icons.Default.Folder
    // Network folders: Folder main glyph; grid cell adds Lan/Cloud badge.
    is FavoriteBrowseSource.SmbFolder -> Icons.Default.Folder
    is FavoriteBrowseSource.WebDavFolder -> Icons.Default.Folder
    is FavoriteBrowseSource.Usb -> storageKindIcon(fav.volume)
}

/**
 * Distinctive type icon for favourite list meta row (matches grid caption badge /
 * source glyph: Lan/Cloud for network, Inventory2 for archives, Folder otherwise).
 */
private fun favoriteListTypeIcon(fav: FavoriteBrowseSource): ImageVector = when (fav) {
    is FavoriteBrowseSource.Local ->
        if (fav.root.isLibraryRole) Icons.AutoMirrored.Filled.LibraryBooks else Icons.Default.Folder
    is FavoriteBrowseSource.Smb, is FavoriteBrowseSource.SmbFolder -> Icons.Default.Lan
    is FavoriteBrowseSource.WebDav -> fav.source.sourceIcon()
    is FavoriteBrowseSource.WebDavFolder -> fav.source.sourceIcon()
    is FavoriteBrowseSource.LocalFolder -> Icons.Default.Folder
    is FavoriteBrowseSource.Usb -> storageKindIcon(fav.volume)
    is FavoriteBrowseSource.Gallery ->
        if (fav.gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
            Icons.Default.Inventory2
        } else {
            Icons.Default.Folder
        }
}

private val LocalRecentIcons = compositionLocalOf<Map<Long, ImageVector>> { emptyMap() }

@Composable
internal fun LibraryRecentItem(
    info: GalleryEntity,
    grid: Boolean,
    modifier: Modifier,
    showPages: Boolean,
    showProgress: Boolean,
    open: () -> Unit,
    folder: () -> Unit,
) {
    val icon = LocalRecentIcons.current[info.historyWebDavSourceId()] ?: historyIcon(info)
    if (grid) {
        HistorySquareGridItem(info, open, folder, showPages, showProgress, modifier, placeholderIcon = icon, showCaptionIcon = true)
    } else {
        HistoryListItem(info, open, folder, catalogIcon = icon, showPages = showPages, showProgress = showProgress, modifier = modifier.fillMaxWidth())
    }
}

internal fun <T> LazyGridScope.browseHorizontalStrip(
    items: List<T>,
    key: (T) -> Any,
    grid: Boolean,
    animateItems: Boolean,
    stripKey: String = "recent-strip",
    hasHeader: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable (T, Modifier) -> Unit,
) {
    if (items.isEmpty()) return
    item(key = stripKey, span = { GridItemSpan(maxLineSpan) }) {
        val margin = if (grid) 0.dp else GalleryGridDefaults.margin()
        val gutter = GalleryGridDefaults.gutter()
        val topGap = if (!grid && hasHeader) gutter else 0.dp
        val bottomGap = if (!grid) gutter else 0.dp
        val itemWidth = GalleryGridDefaults.cellWidth()
        val rowState = rememberLazyListState()
        val firstKey = items.firstOrNull()?.let(key)
        var lastFirstKey by remember { mutableStateOf(firstKey) }
        val keyChanged = firstKey != null && lastFirstKey != null && firstKey != lastFirstKey
        if (keyChanged && rowState.firstVisibleItemIndex == 0 && rowState.firstVisibleItemScrollOffset == 0) {
            // Pin anchor at index 0 before LazyRow shifts to follow the old first key.
            rowState.requestScrollToItem(0)
        }
        LaunchedEffect(firstKey) {
            if (firstKey != null && lastFirstKey != null && firstKey != lastFirstKey) {
                if (rowState.firstVisibleItemIndex > 0 || rowState.firstVisibleItemScrollOffset > 0) {
                    rowState.animateScrollToItem(0)
                }
            }
            lastFirstKey = firstKey
        }
        LazyRow(
            state = rowState,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topGap, bottom = bottomGap)
                .thenIf(animateItems) { animateItem() }
                .then(modifier),
            contentPadding = PaddingValues(horizontal = margin),
            horizontalArrangement = Arrangement.spacedBy(gutter),
        ) {
            lazyRowItems(items, key = key) { entry ->
                content(entry, Modifier.width(itemWidth).thenIf(animateItems) { animateItem() })
            }
        }
    }
}

internal fun LazyGridScope.libraryRecentHorizontalStrip(
    items: List<GalleryEntity>,
    grid: Boolean,
    animateItems: Boolean,
    hidden: Set<Long>,
    showPages: Boolean,
    showProgress: Boolean,
    swipeExpand: Modifier,
    hasHeader: Boolean = false,
    open: (GalleryEntity) -> Unit,
    folder: (GalleryEntity) -> Unit,
) {
    browseHorizontalStrip(
        items = items,
        key = { "recent-${it.gid}" },
        grid = grid,
        animateItems = animateItems,
        hasHeader = hasHeader,
        modifier = swipeExpand,
    ) { info, mod ->
        LibraryRecentItem(
            info,
            grid = true,
            mod.hiddenBadge(info.gid in hidden, grid = true),
            showPages,
            showProgress,
            open = { open(info) },
            folder = { folder(info) },
        )
    }
}

internal fun Modifier.recentSwipeDownToExpand(
    enabled: Boolean,
    onExpand: () -> Unit,
): Modifier = if (!enabled) {
    this
} else {
    pointerInput(onExpand) {
        val thresholdPx = 36.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var totalDy = 0f
            var totalDx = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val delta = change.position - change.previousPosition
                totalDy += delta.y
                totalDx += delta.x
                if (totalDy > thresholdPx && totalDy > abs(totalDx) * 1.5f) {
                    change.consume()
                    onExpand()
                    while (true) {
                        val next = awaitPointerEvent(PointerEventPass.Initial)
                        val c = next.changes.firstOrNull { it.id == down.id } ?: break
                        c.consume()
                        if (!c.pressed) break
                    }
                    break
                }
                if (totalDy < -thresholdPx || abs(totalDx) > thresholdPx) break
            }
        }
    }
}

internal class LibraryStrip(
    private val key: String,
    val count: Int,
    private val limit: Int,
    private val collapsed: Boolean,
    private val setCollapsed: (Boolean) -> Unit,
    private val expanded: Boolean,
    private val setExpanded: (Boolean) -> Unit,
) {
    val empty = count == 0
    val canCollapse = !collapsed && expanded && count > limit
    val canToggle = !empty && (count > limit || canCollapse)
    val visibleCount = when {
        collapsed -> 0
        expanded -> count
        else -> minOf(count, limit)
    }

    fun collapse() {
        if (canCollapse) setExpanded(false)
    }

    fun toggle() = onRecentHeaderGesture(collapsed, false, setCollapsed, expanded, setExpanded, count, limit)

    fun header(scope: LazyGridScope, title: Int, modifier: Modifier = Modifier) {
        header(scope) { tap, hold -> BrowseSectionHeader(stringResource(title), modifier, onClick = tap, onLongClick = hold) }
    }

    fun header(scope: LazyGridScope, content: @Composable (() -> Unit, () -> Unit) -> Unit) {
        if (empty) return
        scope.item(key = "hdr-$key", span = { GridItemSpan(maxLineSpan) }) {
            fun gesture(long: Boolean) = onRecentHeaderGesture(collapsed, long, setCollapsed, expanded, setExpanded, count, limit)
            val animateItems by Settings.animateItems.collectAsState()
            Box(Modifier.thenIf(animateItems) { animateItem() }) {
                content(::toggle, { gesture(true) })
            }
        }
    }
}

@Composable
internal fun rememberLibraryStrip(name: String, locked: Boolean, count: Int, limit: Int): LibraryStrip {
    val key = if (name == "recent") "library-screen" else "library-screen-$name"
    val (expanded, setExpanded) = rememberRecentStripExpanded(key, locked)
    val (collapsed, _, setCollapsed) = rememberBrowseSectionCollapse(key)
    val section = BrowseFolderSection.Recent
    var lastLocked by remember(key) { mutableStateOf(locked) }
    LaunchedEffect(key, locked) {
        if (lastLocked != locked) {
            lastLocked = locked
            if (locked) setCollapsed(section, false)
        }
    }
    return LibraryStrip(key, count, limit, section in collapsed, { setCollapsed(section, it) }, expanded, setExpanded)
}
