package com.hippo.ehviewer.ui.screen

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.launch
import com.ehviewer.core.util.launchIO
import com.ehviewer.core.util.launchUI
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withUIContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.alist.usesPlainCloudListing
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
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.BrowseVirtualGalleryPersist
import com.hippo.ehviewer.library.BrowseVirtualKind
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.EmptyArchiveRegistry
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FolderBackHistory
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.MediaLibrary
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.RemoteArchiveOpen
import com.hippo.ehviewer.library.ServerItemRelations
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.WEBDAV_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.browseScrollLayoutKey
import com.hippo.ehviewer.library.browseUseGrid
import com.hippo.ehviewer.library.classifyPlainCloudListing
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
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.library.serverLibraryIdentity
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.library.toRemoteBrowseSections
import com.hippo.ehviewer.library.withManualHidden
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.shortcuts.FolderShortcutTarget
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
import com.hippo.ehviewer.ui.main.BrowseCoverThumb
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
import com.hippo.ehviewer.ui.main.GridCountBadge
import com.hippo.ehviewer.ui.main.HistoryListItem
import com.hippo.ehviewer.ui.main.HistorySquareGridItem
import com.hippo.ehviewer.ui.main.HttpSelectionListing
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.ui.main.HttpShareItem
import com.hippo.ehviewer.ui.main.LocalBrowseCoverAspectRatio
import com.hippo.ehviewer.ui.main.LocalBrowseListHeaderInset
import com.hippo.ehviewer.ui.main.LocalSquareGridModeOverride
import com.hippo.ehviewer.ui.main.awaitHttpShareQr
import com.hippo.ehviewer.ui.main.browseFileExtensionLabel
import com.hippo.ehviewer.ui.main.browseFileIcon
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
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.MusicAlbum
import com.hippo.ehviewer.ui.music.MusicAlbumList
import com.hippo.ehviewer.ui.music.MusicCell
import com.hippo.ehviewer.ui.music.MusicCoverBadge
import com.hippo.ehviewer.ui.music.MusicOpenMode
import com.hippo.ehviewer.ui.music.MusicTags
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.PlaylistSource
import com.hippo.ehviewer.ui.music.caption
import com.hippo.ehviewer.ui.music.loadServerAlbum
import com.hippo.ehviewer.ui.music.musicTags
import com.hippo.ehviewer.ui.music.rememberMusicFolder
import com.hippo.ehviewer.ui.music.rememberServerAlbum
import com.hippo.ehviewer.ui.music.rememberServerArtistCounts
import com.hippo.ehviewer.ui.music.rememberTags
import com.hippo.ehviewer.ui.music.serverArtistQueue
import com.hippo.ehviewer.ui.music.serverGenreQueue
import com.hippo.ehviewer.ui.music.serverMusicQueue
import com.hippo.ehviewer.ui.music.serverPlaylistQueue
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.navToWebDavFolderReader
import com.hippo.ehviewer.ui.player.DiscBrowser
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.ui.player.plexSeason
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.reader.convertWebDavStill
import com.hippo.ehviewer.ui.reader.exportStillToDirectory
import com.hippo.ehviewer.ui.tools.awaitConfirmationOrCancel
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.addTextToClipboard
import com.hippo.ehviewer.util.ensureLocalNetworkPermission
import com.hippo.ehviewer.webdav.NAVIDROME_ALBUMS_BY_ID
import com.hippo.ehviewer.webdav.NavidromeAlbumFeed
import com.hippo.ehviewer.webdav.OPDS_COVER
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING
import com.hippo.ehviewer.webdav.POSTER
import com.hippo.ehviewer.webdav.SERVER_HISTORY_LIMIT
import com.hippo.ehviewer.webdav.SERVER_REFRESH_INTERVAL_MS
import com.hippo.ehviewer.webdav.SERVER_REFRESH_WINDOW_MS
import com.hippo.ehviewer.webdav.SeriesCollection
import com.hippo.ehviewer.webdav.ServerMusicView
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.allowMediaSync
import com.hippo.ehviewer.webdav.isCatalog
import com.hippo.ehviewer.webdav.isFolderLibrary
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.isNavidrome
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.isVideoServer
import com.hippo.ehviewer.webdav.musicViews
import com.hippo.ehviewer.webdav.refreshNavidromeHistory
import com.hippo.ehviewer.webdav.refreshServerHistory
import com.hippo.ehviewer.webdav.remoteCatalog
import com.hippo.ehviewer.webdav.videoLibraries
import com.hippo.ehviewer.webdav.withServerFeedMetadata
import com.ramcosta.composedestinations.annotation.Destination
import com.ramcosta.composedestinations.annotation.RootGraph
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import moe.tarsin.snackbar
import moe.tarsin.string

@OptIn(ExperimentalMaterial3Api::class)
@Destination<RootGraph>
@Composable
fun AnimatedVisibilityScope.WebDavBrowserScreen(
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
    val access = remember(sourceId) { com.hippo.ehviewer.webdav.MediaAccess.consume(sourceId) }
    DisposableEffect(access) { onDispose { access?.close() } }
    var source by remember(sourceId) {
        mutableStateOf(WebDavRepository.peek(sourceId)?.also { access?.attach(it) })
    }
    suspend fun loadBrowserSource() = WebDavRepository.load(sourceId)?.also { access?.attach(it) }

    // Session-scoped path. Empty list = share root and is *not* "unset":
    // do not fall back to initialRelativePath when session is empty, or returning from
    // the reader after climbing to root re-opens the History deep folder.
    val explorerWindowId = ExplorerWindows.activeId
    val fromHistory = ExplorerWindows.active()?.fromHistory ?: fromHistory
    val fromLibrary = ExplorerWindows.active()?.fromLibrary ?: fromLibrary
    val fromSidePanel = ExplorerWindows.active()?.fromSidePanel == true
    var segments by remember(sourceId, shortcutEpoch, explorerWindowId) {
        val stored = BrowseSession.webDavSegmentsOrNull(sourceId)
        val initial = stored ?: initialRelativePath.split('/').filter { it.isNotEmpty() }.also {
            BrowseSession.setWebDavSegments(sourceId, it)
        }
        mutableStateOf(initial)
    }
    // Deepest folder of the current descent. Each enter, including a sibling, replaces it.
    var deepestDepth by remember(sourceId, shortcutEpoch, explorerWindowId) {
        mutableIntStateOf(segments.size)
    }

    var collectionTrail by remember(sourceId, shortcutEpoch, explorerWindowId) {
        mutableStateOf(emptyList<Pair<List<String>, List<String>>>())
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
     * leaves this null. Independent of [BrowseSession.webDavExitToOrigin].
     */
    var searchReturnRel by remember(explorerWindowId) { mutableStateOf<String?>(null) }

    // Gateway jobs outlive a path-keyed effect. Only its current request may paint.
    var activeListingRequest by remember { mutableStateOf<Any?>(null) }

    fun updateSegments(new: List<String>) {
        if (new != segments) activeListingRequest = null
        deepestDepth = FolderBackHistory.afterNavigate(segments.size, new.size, deepestDepth)
        segments = new
        BrowseSession.setWebDavSegments(sourceId, new)
        if (new.isEmpty()) enterHopStack = emptyList()
    }

    var photoGridOverlay by remember(explorerWindowId, sourceId) {
        mutableStateOf(BrowseSession.webDavPhotoGrid(sourceId))
    }
    val initialRamDir = remember(explorerWindowId, sourceId) { segments.joinToString("/") }
    val initialRamListing = remember(explorerWindowId, sourceId) {
        if (photoGridOverlay != null) null else BrowseSession.getWebDavCachedListing(sourceId, initialRamDir)
    }
    var entries by remember(explorerWindowId) {
        mutableStateOf(initialRamListing?.entries.orEmpty())
    }

    /** Relative dir the current [entries] belong to. */
    var listedDir by remember(explorerWindowId) {
        mutableStateOf(initialRamDir.takeIf { initialRamListing != null })
    }
    var loading by remember(explorerWindowId) {
        mutableStateOf(initialRamListing == null)
    }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(explorerWindowId, sourceId, segments, photoGridOverlay) {
        val id = explorerWindowId ?: return@LaunchedEffect
        ExplorerWindows.syncWebDav(id, sourceId)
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
        BrowseSession.setWebDavPhotoGrid(sourceId, dir, enteredFromParent, exitToOrigin)
    }
    val photoGridDir = photoGridOverlay?.dir
    val showGalleryPages by Settings.showGalleryPages.collectAsState()
    val browseFolderThumbs by Settings.browseFolderThumbs.collectAsState()
    val browseZipAsDir by Settings.browseZipAsDir.collectAsState()
    val photoGridMode by Settings.photoGridMode.collectAsState()
    val connectedWebDavSources by WebDavClient.connectedSources.collectAsState()
    val sourceConnectionKey = source?.let(WebDavGateway::sourceConfigKey)
    // Like SMB, the toolbar icon indicates reachability; pull-to-refresh remains the retry.
    val refreshEnabled = sourceConnectionKey in connectedWebDavSources
    val relativeDirForMode = segments.joinToString("/")
    val zipPlainFolder = isZipPlainFolderListing(
        relativeDirForMode,
        hasFolderGallery = entries.any { it is BrowseEntryRemote.FolderGallery },
        listingReady = listedDir == relativeDirForMode && entries.isNotEmpty(),
    )
    val virtual = when {
        photoGridDir == relativeDirForMode -> BrowseVirtualKind.PhotoGrid
        zipPlainFolder -> BrowseVirtualKind.ZipPlainFolder
        else -> BrowseVirtualKind.None
    }
    val photoGrid = virtual == BrowseVirtualKind.PhotoGrid
    val folderId = BrowseFolderId.webDav(sourceId, relativeDirForMode)
    val filterPreview = remember(folderId) { BrowseFilterPreview() }
    val savedContentMode = rememberEffectiveBrowseContentMode(folderId)
    val scanningMounts by Settings.cloudMediaScanning.collectAsState()
    val cloudStorageId = source?.alistStorageId
    val cloudMediaScanning = cloudStorageId?.let { it.toString() in scanningMounts }
    fun isPlainCloudFolder(src: WebDavSourceEntity?, dir: String): Boolean = src?.usesPlainCloudListing == true && (!browseZipAsDir || ZipAsDirListing.splitZipBrowsePath(dir) == null)

    val plainCloudListing = cloudMediaScanning == false && isPlainCloudFolder(source, relativeDirForMode)
    val plexSource = source?.isMediaServer == true
    val plexRoot = relativeDirForMode.isEmpty()
    val serverRoot = plexRoot && source?.isVideoServer == true
    val libraryType = remember(source, segments.firstOrNull(), entries, listedDir, loading) {
        val server = source
        val root = segments.firstOrNull()
        if (server == null || root == null || !server.isMediaServer) {
            null
        } else if (server.isNavidrome) {
            MediaLibrary.Music.takeIf { ServerLocation.parse(root)?.service == "nl" }
        } else {
            remoteCatalog.cachedLibrary(server, root) ?: BrowseSession.getWebDavListing(sourceId, "").orEmpty()
                .filterIsInstance<BrowseEntryRemote.Directory>().firstOrNull {
                    it.relativeName == root || serverLibraryIdentity(root)?.let { id -> serverLibraryIdentity(it.relativeName) == id } == true
                }?.library
        }
    }
    val photoLibrary = libraryType?.isFolderLibrary == true
    val contentMode = if (plainCloudListing) {
        BrowseContentMode.Auto
    } else {
        filterPreview.mode ?: if (source?.isCatalog == true && !photoLibrary) BrowseContentMode.Auto else savedContentMode
    }
    val musicView = if (libraryType == MediaLibrary.Music) ServerMusicView.forPath(segments) else null
    val videoLibrary = libraryType?.takeIf { segments.size == 1 && it in setOf(MediaLibrary.TV, MediaLibrary.Movie) }
    val mainVideoFilter = if (videoLibrary == MediaLibrary.TV) ServerVideoFilter.Series else ServerVideoFilter.Movies
    var videoFilter by rememberSaveable(sourceId, segments.firstOrNull()) { mutableStateOf(mainVideoFilter) }
    val activeVideoFilter = videoFilter.takeUnless { it == ServerVideoFilter.Movies || it == ServerVideoFilter.Series } ?: mainVideoFilter
    val (librarySort, setLibrarySort) = rememberServerLibrarySort(sourceId, segments.firstOrNull())
    val (episodeSort, setEpisodeSort) = rememberServerLibrarySort(sourceId, segments.firstOrNull(), episodes = true)
    val sortLibrary = segments.firstOrNull().takeIf { libraryType != null && it?.let(::serverLibraryIdentity) != null }
    val (libraryFolderOrder, setLibraryFolderOrder) = rememberServerLibraryFolderSort(sourceId, sortLibrary)
    var expandedGenre by rememberSaveable(sourceId, segments.firstOrNull()) { mutableStateOf<String?>(null) }
    val musicFilterFade = remember(sourceId, segments.firstOrNull()) { Animatable(1f) }
    var lastMusicView by remember(sourceId, segments.firstOrNull()) { mutableStateOf<ServerMusicView?>(null) }
    LaunchedEffect(musicView, listedDir) {
        if (musicView != null && listedDir != relativeDirForMode) return@LaunchedEffect
        val previous = lastMusicView
        lastMusicView = musicView
        if (previous != null && musicView != null && Settings.animateItems.value) {
            musicFilterFade.snapTo(0f)
            musicFilterFade.animateTo(1f, tween(220))
        } else {
            musicFilterFade.snapTo(1f)
        }
    }
    val squareCover = remember(folderId.key) { Settings.serverSquareCover(folderId.key) }
    val useSquareCover by squareCover.collectAsState()
    val musicListing = remember(entries, plexSource) {
        plexSource && entries.any { it.caption?.music != null || it is BrowseEntryRemote.Directory && it.caption != null }
    }
    val showMovieCover = plexSource && !plexRoot && (
        videoLibrary != null || !musicListing && libraryType != MediaLibrary.Music && !photoLibrary
        )
    val usePlexMovieCovers = showMovieCover && !useSquareCover
    val plexCoverRatio = when {
        usePlexMovieCovers -> 2f / 3f
        plexSource && !photoLibrary -> 1f
        else -> null
    }
    val squareGridLockedOff = rememberSquareGridLockedOff(folderId) && (!plexSource || photoLibrary)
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
    val recentAlbumDir = segments.firstOrNull()?.takeIf { musicView != null }?.let {
        ServerMusicView.Albums.path(it).joinToString("/")
    }
    var recentAlbums by remember(sourceConnectionKey, recentAlbumDir) {
        mutableStateOf(recentAlbumDir?.let { BrowseSession.getWebDavListing(sourceId, it) }.orEmpty())
    }
    LaunchedEffect(sourceConnectionKey, recentAlbumDir, musicView, listedDir, entries) {
        val src = source ?: return@LaunchedEffect
        val dir = recentAlbumDir ?: return@LaunchedEffect
        if (listedDir == dir) {
            recentAlbums = entries
        } else if (musicView != ServerMusicView.Albums && recentAlbums.isEmpty()) {
            recentAlbums = withIOContext {
                NetworkFolderIndexCache.loadWebDav(sourceId, WebDavGateway.sourceConfigKey(src), dir).orEmpty()
            }
            if (recentAlbums.isEmpty()) {
                try {
                    recentAlbums = WebDavGateway.listDirectory(src, WebDavPasswordStore.get(sourceId), dir)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logcat(error)
                }
            }
        }
    }
    val folderSelect = remember { FolderSelectState() }
    DisposableEffect(folderSelect) {
        FolderSelectHost.attach(folderSelect)
        onDispose { FolderSelectHost.detach(folderSelect) }
    }
    val continueWatching = stringResource(R.string.plex_continue_watching)
    val title = if (plexSource && relativeDir == PLEX_CONTINUE_WATCHING) {
        continueWatching
    } else if (musicView != null) {
        segments.first().serverLabel()
    } else {
        segments.lastOrNull()?.serverLabel() ?: source?.displayName ?: stringResource(R.string.network)
    }
    folderSelect.bindFolder(
        "dav:$sourceId:$relativeDir",
        title,
        FolderPlace(
            kind = ExplorerWindows.Kind.WebDav,
            sourceId = sourceId,
            relativePath = relativeDir,
        ),
    )

    fun browserWebDavCover(remote: String) = BrowseCover.WebDav(
        sourceId,
        remote,
        browserSource = source?.takeIf { it.isMediaServer },
    )

    fun dirRelative(name: String): String = if (relativeDir.isEmpty()) name else WebDavGateway.joinRelative(relativeDir, name)

    fun openRemoteFolderInNewTab(name: String) {
        val segments = dirRelative(name).split('/').filter { it.isNotEmpty() }
        ExplorerWindows.openRemoteInBackground(
            ExplorerWindows.Kind.WebDav,
            sourceId,
            source?.displayName.orEmpty(),
            segments,
        )
    }

    fun webDavLibraryTabKey(name: String): String = com.hippo.ehviewer.library.SavedExplorerPaths.encode(ExplorerWindows.Kind.WebDav, sourceId, dirRelative(name))

    fun isWebDavMusicTab(name: String): Boolean {
        if (source?.isNavidrome == true || libraryType == com.hippo.ehviewer.library.MediaLibrary.Music) return true
        if (com.hippo.ehviewer.library.LibraryPinnedTabs.isMusicFolderMode(ExplorerWindows.Kind.WebDav, sourceId, dirRelative(name))) return true
        if (relativeDir.isNotEmpty()) return false
        return entries.filterIsInstance<BrowseEntryRemote.Directory>()
            .firstOrNull { it.relativeName == name }?.library == com.hippo.ehviewer.library.MediaLibrary.Music
    }

    fun toggleWebDavLibraryTab(name: String) {
        val music = isWebDavMusicTab(name)
        val added = com.hippo.ehviewer.library.LibraryPinnedTabs.toggle(webDavLibraryTabKey(name), music = music)
        val msg = when {
            added && music -> R.string.explorer_added_to_music_tabs
            added -> R.string.explorer_added_to_library_tabs
            music -> R.string.explorer_removed_from_music_tabs
            else -> R.string.explorer_removed_from_library_tabs
        }
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun saveRemoteFolderToPaths(name: String, pressedFolder: BrowseEntryRemote.Directory? = null) {
        launchUI { context.saveExplorerPath(ExplorerWindows.Kind.WebDav, sourceId, dirRelative(name), name, pressedFolder) }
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
                WebDavGateway.joinRelative(rel, fileName)
            }
            HistoryThumbKey.looseRemoteCoverKey(smb = false, sourceId, coverRemote)
        }
        BrowseFavorites.toggleWebDavFolder(sourceId, rel, thumbKey = coverKey)
    }

    fun isDirFavorite(name: String): Boolean = BrowseFavorites.savedWebDavKey(sourceId, dirRelative(name), favoriteKeys) != null

    val emptyArchiveRev by EmptyArchiveRegistry.revision.collectAsState()
    val displayEntries = remember(entries, emptyArchiveRev, relativeDir, sourceId, plainCloudListing) {
        if (plainCloudListing) {
            entries
        } else {
            EmptyArchiveRegistry.filterRemoteEntries(entries) { arch ->
                "webdav:$sourceId:${joinRemoteArchivePath(relativeDir, arch.parentRelativeName, arch.fileName)}"
            }
        }
    }
    val search = rememberBrowseFolderSearchState()
    ExplorerGestureEnabled(true)
    val searchFolderKey = BrowseSession.webDavFolderSearchKey(sourceId, relativeDir)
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
    val savedHiddenFiles = BrowseHiddenFilesPersist.rememberEffective(folderId)
    val showHiddenFiles = filterPreview.hiddenFiles ?: savedHiddenFiles
    val manualHiddenKeys by Settings.browseManualHiddenItems.collectAsState()
    val savedVirtualGalleries = BrowseVirtualGalleryPersist.rememberEffective(folderId)
    val showVirtualGalleries = filterPreview.virtualGalleries ?: savedVirtualGalleries
    val effectiveSquareGridMode = rememberEffectiveSquareGridMode(folderId)
    val maxVirtualGallerySubfolders by Settings.browseVirtualGalleryMaxSubfolders.collectAsState()

    /**
     * True after a successful full/slim list of the currently shown directory in this process.
     * Disk-hydrated (old) listings stay false so UI withholds network thumbs.
     */
    var listingSessionCurrent by remember(explorerWindowId) {
        mutableStateOf(initialRamListing?.sessionCurrent == true)
    }
    var refreshToken by remember { mutableStateOf(0) }
    var albumRevision by remember { mutableStateOf(0) }
    val plexSeries = plexSource && displayEntries.any { it.plexKind == PlexKind.Season }
    var seriesCollections by remember(folderId) { mutableStateOf(emptyList<SeriesCollection>()) }
    LaunchedEffect(source, folderId, listedDir, loading, refreshing, plexSeries, refreshToken) {
        val src = source ?: return@LaunchedEffect
        if (!plexSeries || listedDir != relativeDir || loading || refreshing) return@LaunchedEffect
        seriesCollections = try {
            withIOContext { remoteCatalog.seriesCollections(src, WebDavPasswordStore.get(src.id), relativeDir) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(error)
            emptyList()
        }
    }
    val showLibraryEpisodes = videoLibrary == MediaLibrary.TV && activeVideoFilter == ServerVideoFilter.Episodes
    val showLibraryCategories = videoLibrary != null && activeVideoFilter == ServerVideoFilter.Categories
    var libraryEpisodes by remember(sourceConnectionKey, relativeDir) {
        mutableStateOf(if (videoLibrary == MediaLibrary.TV) WebDavGateway.cachedLibraryEpisodes(sourceId, relativeDir) else null)
    }
    var libraryEpisodeError by remember(sourceConnectionKey, relativeDir) { mutableStateOf<String?>(null) }
    var refreshingEpisodes by remember(sourceConnectionKey, relativeDir) { mutableStateOf(false) }
    var manualEpisodeRefresh by remember(sourceConnectionKey, relativeDir) { mutableIntStateOf(0) }
    var completedEpisodeRefresh by remember(sourceConnectionKey, relativeDir) { mutableIntStateOf(0) }
    var episodeTabRefresh by remember(sourceConnectionKey, relativeDir) { mutableIntStateOf(0) }
    LaunchedEffect(sourceConnectionKey, relativeDir, showLibraryEpisodes, manualEpisodeRefresh, episodeTabRefresh) {
        val src = source ?: return@LaunchedEffect
        if (!showLibraryEpisodes) return@LaunchedEffect
        libraryEpisodeError = null
        refreshingEpisodes = true
        try {
            if (libraryEpisodes == null) {
                libraryEpisodes = withIOContext { WebDavGateway.loadCachedLibraryEpisodes(src, relativeDir) }
            }
            if (ensureLocalNetworkPermission()) {
                val dir = relativeDir
                val cached = libraryEpisodes
                val request = manualEpisodeRefresh
                libraryEpisodes = withIOContext {
                    WebDavGateway.refreshLibraryEpisodes(
                        src,
                        WebDavPasswordStore.get(sourceId),
                        dir,
                        complete = request != completedEpisodeRefresh,
                        cached = cached,
                    )
                }
                completedEpisodeRefresh = request
            } else {
                libraryEpisodeError = LocalNetworkPermission.deniedMessage(context)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(error)
            libraryEpisodeError = error.message ?: error.toString()
        } finally {
            refreshingEpisodes = false
        }
    }
    val visibleEntries = remember(displayEntries, folderId, manualHiddenKeys, showLibraryEpisodes, libraryEpisodes) {
        val rows = if (showLibraryEpisodes) libraryEpisodes.orEmpty() else displayEntries
        rows.withManualHidden(folderId, manualHiddenKeys)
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
        com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey("webdav", sourceId, relativeDir),
        contentMode,
        !plainCloudListing && virtual == BrowseVirtualKind.None && listedDir == relativeDir && (listingSessionCurrent || contentMode == BrowseContentMode.Video || contentMode == BrowseContentMode.Auto),
        showHiddenFiles,
        cacheOnly = !listingSessionCurrent,
        onScanning = { scanningDiscs = it },
    ) { entry ->
        com.hippo.ehviewer.ui.player.InternalVideoSource.WebDav(sourceId, joinRemoteArchivePath(relativeDir, "", requireNotNull(entry.pathInFolder())))
    }
    val comics = rememberComicSeries(
        visibleEntries,
        folderId,
        contentMode,
        !plainCloudListing && virtual == BrowseVirtualKind.None && listedDir == relativeDir && listingSessionCurrent,
        showHiddenFiles,
        manualHiddenKeys,
    ).filter { (path, series) ->
        path.contains(search.keyword.trim(), true) || series.name.contains(search.keyword.trim(), true)
    }
    val discs = scannedDiscs.videos.filter { it.name.contains(search.keyword.trim(), ignoreCase = true) }
    val discNames = discs.mapTo(mutableSetOf()) { it.name }
    val allowFolderFallback = filterPreview.explicitMode != contentMode && discs.isEmpty() && comics.isEmpty() && scannedDiscs.ready
    val filteredResult = remember(
        plainCloudListing,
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
        photoLibrary,
    ) {
        val liveSearch = search.keyword.trim().isNotEmpty()
        val taggedEntries = visibleEntries.map { entry ->
            if (!plainCloudListing && entry is BrowseEntryRemote.VideoFile && scannedDiscs.asFile(entry.fileName, contentMode, discNames)) {
                BrowseEntryRemote.RegularFile(entry.name, entry.fileName, entry.size, entry.lastModifiedMs, entry.hidden, entry.manualHidden, entry.virtual)
            } else {
                entry
            }
        }
        val result = if (plainCloudListing && !photoGrid) {
            BrowseFilteredEntries(
                taggedEntries.filter { showHiddenFiles || !it.isHidden },
                BrowseContentMode.Auto,
            )
        } else {
            when (virtual) {
                BrowseVirtualKind.PhotoGrid ->
                    BrowseFilteredEntries(
                        taggedEntries
                            .filterIsInstance<BrowseEntryRemote.RegularFile>()
                            .filter { (showHiddenFiles || !it.isHidden) && isImageFileName(it.fileName.substringAfterLast('/')) }
                            .sortedWith { a, b -> naturalCompare(a.name, b.name) },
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
                BrowseVirtualKind.RpcShareRoot,
                BrowseVirtualKind.None,
                ->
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
        }
        BrowseFilteredEntries(
            result.entries.filterByBrowseSearch(search.keyword) {
                val path = (it as? BrowseEntryRemote.VideoFile)?.plexMetadata?.serverPath
                if (path.isNullOrEmpty()) it.name else "${it.name}\n$path"
            }.mapNotNull { entry ->
                if (result.effectiveMode == BrowseContentMode.Music && entry is BrowseEntryRemote.RegularFile && !scannedDiscs.allowMusic(entry)) return@mapNotNull null
                val origin = (entry as? BrowseEntryRemote.RegularFile)?.promotedMusic ?: return@mapNotNull entry
                if (!BrowseManualHidePersist.isHiddenUnderFolder(folderId, "${origin.folder}/${entry.name}", manualHiddenKeys)) {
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
    val filteredEntriesWithoutFeeds = filteredResult.entries
    val albumScope = rememberCoroutineScope()
    var musicAlbum by remember(folderId, virtual, contentMode) { mutableStateOf<MusicAlbum?>(null) }
    val effectiveContentMode = filteredResult.effectiveMode
    val listMode = rememberEffectiveBrowseLayout(folder = folderId.takeUnless { virtual.isVirtual })
    val useGrid = browseUseGrid(listMode, effectiveContentMode, virtual, squareGridLockedOff)
    val scrollLayoutKey = browseScrollLayoutKey(listMode, effectiveContentMode, virtual, squareGridLockedOff)

    val folderImages = remember(filteredEntriesWithoutFeeds) {
        filteredEntriesWithoutFeeds
            .filterIsInstance<BrowseEntryRemote.RegularFile>()
            .filter { isImageFileName(it.fileName.substringAfterLast('/')) }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
    }
    val photoGridKey = if (photoGrid) "$sourceId|${photoGridDir.orEmpty()}" else null
    val folderOrder = rememberFolderOrder(
        folderId,
        photoGrid,
        effectiveContentMode == BrowseContentMode.Music,
        emptySet(),
        filterPreview.sort,
        server = source?.isVideoServer == true,
        serverLibraryOrder = libraryFolderOrder,
    )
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
    LaunchedEffect(photoGridKey, source?.id, entries, plainCloudListing) {
        if (photoGridKey == null || plainCloudListing) return@LaunchedEffect
        val src = source ?: return@LaunchedEffect
        val metadata = withIOContext {
            val cached = FolderGalleryIndex.loadWebDavDirectFileMetadata(
                src.id,
                WebDavGateway.sourceConfigKey(src),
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
                    FolderGalleryIndex.mergeFileMetadata(cached, WebDavGateway.imageFileMetadata(src, WebDavPasswordStore.get(src.id), photoGridDir.orEmpty()))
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
            val src = source ?: withIOContext { loadBrowserSource() }?.also { source = it }
                ?: return@LaunchedEffect
            val password = withIOContext { WebDavPasswordStore.get(src.id) }
            if (!ensureLocalNetworkPermission()) return@LaunchedEffect
            searchHits = WebDavGateway.searchDirectory(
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
    var forceNextLoad by remember { mutableStateOf(false) }

    /**
     * Paint session-cache listing immediately when changing path (go up / enter).
     * History → deep folder often has parent listings cached from the original browse;
     * applying them here avoids empty+spinner while the path-keyed effect starts.
     */
    fun applyCachedListing(dir: String): Boolean {
        val plain = isPlainCloudFolder(source, dir)
        val cached = if (plain) BrowseSession.getWebDavPlainListing(sourceId, dir) else BrowseSession.getWebDavCachedListing(sourceId, dir)
        cached ?: return false
        entries = if (plain) cached.entries else ZipAsDirListing.presentCachedListing(cached.entries)
        listingSessionCurrent = cached.sessionCurrent
        listedDir = dir
        loading = false
        error = null
        return true
    }

    /** RAM miss/stub → disk index hydrate so go-up / relaunch paints before network. */
    suspend fun hydrateDiskListing(dir: String): Boolean {
        val src = source ?: withIOContext { loadBrowserSource() }?.also { source = it }
            ?: return false
        val config = WebDavGateway.sourceConfigKey(src)
        val plain = isPlainCloudFolder(src, dir)
        if (plain) {
            if (applyCachedListing(dir)) return true
            val disk = NetworkFolderIndexCache.loadCloudPlain(sourceId, config, dir) ?: return false
            if (applyCachedListing(dir)) return true
            entries = disk
            listingSessionCurrent = false
            listedDir = dir
            loading = false
            error = null
            return true
        }
        val ram = BrowseSession.getWebDavCachedListing(sourceId, dir)
        if (ram?.sessionCurrent == true && !isShallowIncompleteListing(ram.entries)) {
            return applyCachedListing(dir)
        }
        val disk = NetworkFolderIndexCache.loadWebDav(sourceId, config, dir)
        // A process job may have completed while the disk listing was read.
        val latest = BrowseSession.getWebDavCachedListing(sourceId, dir) ?: ram
        val selected = selectCachedFolderListing(latest?.entries, latest?.sessionCurrent == true, disk)
            ?: run {
                if (!AlistWebDavBridge.isAlistSource(src)) return false
                val fallback = BrowseSession.getWebDavPlainListing(sourceId, dir)?.entries
                    ?: NetworkFolderIndexCache.loadCloudPlain(sourceId, config, dir)
                    ?: return false
                // Paint the plain index while the first media scan runs, without
                // hydrating it into the scan cache or skipping the initial scan.
                entries = fallback
                listingSessionCurrent = false
                listedDir = dir
                loading = false
                error = null
                return true
            }
        val (chosen, sessionCurrent) = selected
        val presented = ZipAsDirListing.presentCachedListing(chosen)
        BrowseSession.putWebDavListing(sourceId, dir, presented, sessionCurrent = sessionCurrent)
        entries = presented
        listingSessionCurrent = sessionCurrent
        listedDir = dir
        loading = false
        error = null
        return true
    }

    var libraryProgressRefresh by remember(sourceConnectionKey) { mutableIntStateOf(0) }
    var rootFeedManualRefresh by remember(sourceConnectionKey) { mutableIntStateOf(0) }

    fun requestForceReload(manual: Boolean = false) {
        if (manual && (serverRoot || (plexRoot && source?.isNavidrome == true))) rootFeedManualRefresh++
        if (manual && (source?.isNavidrome == true || musicView != null || videoLibrary == MediaLibrary.TV)) libraryProgressRefresh++
        if (manual && videoLibrary == MediaLibrary.TV) manualEpisodeRefresh++
        forceNextLoad = true
        activeListingRequest = null
        refreshToken++
    }

    LaunchedEffect(sourceId, relativeDir) {
        BrowseSession.webDavMutations.collect { (changedSource, parent) ->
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

    // Turning Hidden files on: mark listing non-current so slim quick-scan deep-scans
    // shallow-tagged `.nomedia` / dot directories (parity with FolderBrowserScreen).
    var prevShowHidden by remember { mutableStateOf(savedHiddenFiles) }
    LaunchedEffect(savedHiddenFiles, sourceId, relativeDir) {
        if (savedHiddenFiles && !prevShowHidden && !plainCloudListing) {
            BrowseSession.getWebDavCachedListing(sourceId, relativeDir)?.let { cached ->
                BrowseSession.putWebDavListing(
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
    val thumbFolderKey = "dav:$sourceId:$relativeDir"
    val thumbFolderKeyNow = rememberUpdatedState(thumbFolderKey)
    LaunchedEffect(explorerWindowId, sourceId, relativeDir, photoGrid, refreshToken, plainCloudListing) {
        val request = Any()
        activeListingRequest = request
        VideoThumbnail.onBrowseFolderChanged(thumbFolderKey)
        ArchiveCoverCache.onBrowseFolderChanged(thumbFolderKey)
        val targetDir = relativeDir
        val force = forceNextLoad
        forceNextLoad = false

        val src = withIOContext { loadBrowserSource() }?.also { source = it } ?: run {
            error = "Source missing"
            entries = emptyList()
            listedDir = targetDir
            loading = false
            return@LaunchedEffect
        }
        val configKey = WebDavGateway.sourceConfigKey(src)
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
        val loadPlain = isPlainCloudFolder(src, loadDir)
        fun isListingCurrent() = if (loadPlain) {
            BrowseSession.getWebDavPlainListing(sourceId, loadDir)?.sessionCurrent == true
        } else {
            BrowseSession.isWebDavListingSessionCurrent(sourceId, loadDir)
        }
        val mutationRefresh = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, loadDir)).pending
        // Photo-grid open: same complete index the reader uses — no directory scan.
        // Name-only rows drop size/date; stamp them here so this write cannot wipe
        // a fill that already ran (grid entry never had a file list to keep).
        if (!loadPlain && !force && !mutationRefresh && !configChanged && photoGrid) {
            val names = FolderGalleryIndex.loadWebDav(src.id, configKey, loadDir)
            if (names != null) {
                val preserved = if (listedDir == loadDir) FolderGalleryIndex.directChildMetadata(entries) else emptyMap()
                val metadata = withIOContext {
                    val cached = FolderGalleryIndex.mergeFileMetadata(
                        preserved,
                        FolderGalleryIndex.loadWebDavDirectFileMetadata(src.id, configKey, loadDir),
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
                                WebDavGateway.imageFileMetadata(src, WebDavPasswordStore.get(src.id), loadDir),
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
        val password = withIOContext { WebDavPasswordStore.get(src.id) }
        if (!ensureLocalNetworkPermission()) {
            val denied = LocalNetworkPermission.deniedMessage(context)
            if (entries.isEmpty()) {
                error = denied
                listedDir = loadDir
                listingSessionCurrent = false
                WebDavRepository.markError(src.id, denied)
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
            val result = if (videoLibrary == MediaLibrary.TV && !force && !configChanged && !mutationRefresh) {
                val cached = BrowseSession.getWebDavListing(sourceId, loadDir)
                WebDavGateway.refreshColdLibrarySeries(src, password, loadDir, cached)
            } else {
                WebDavGateway.listDirectory(
                    src,
                    password,
                    loadDir,
                    useCache = !force && !configChanged,
                    onCached = { cached ->
                        if (activeListingRequest === request) {
                            entries = cached
                            listedDir = loadDir
                            listingSessionCurrent = isListingCurrent()
                            error = null
                            loading = false
                            refreshing = true
                        }
                    },
                    onRefreshDone = {
                        if (activeListingRequest === request && listedDir == loadDir) refreshing = false
                    },
                )
            }
            // A navigation event can invalidate callbacks before Compose cancels this effect.
            if (activeListingRequest !== request) return@LaunchedEffect
            entries = result
            if (force || configChanged) albumRevision++
            listedDir = loadDir
            listingSessionCurrent = isListingCurrent()
            WebDavRepository.markOk(src.id)
            error = null
            loading = false
            refreshing = !loadPlain && WebDavGateway.isListing(sourceId, loadDir)
            if (refreshing) {
                // Re-entering a folder can join a process job whose original
                // callbacks belong to the old screen. Paint its completed cache.
                WebDavGateway.awaitListing(sourceId, loadDir)
                if (activeListingRequest !== request) return@LaunchedEffect
                applyCachedListing(loadDir)
                refreshing = false
            }
            if (!loadPlain && (force || mutationRefresh) && photoGrid && ZipAsDirListing.splitZipBrowsePath(loadDir) == null) {
                val refreshed = withIOContext {
                    BrowseSession.peekWebDavRawChildren(sourceId, loadDir)?.let { children ->
                        FolderGalleryIndex.persistPhotoGridRefresh(ExplorerWindows.Kind.WebDav, sourceId, configKey, loadDir, children)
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
            if (entries.isEmpty()) {
                error = e.message
                listedDir = loadDir
                listingSessionCurrent = false
                WebDavRepository.markError(src.id, e.message ?: "error")
            } else {
                error = null
                listingSessionCurrent = isListingCurrent()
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

    // Resume after Manage-sources edit or app background: soft refresh current path only.
    // Must not call a free-floating reload that races path changes (see LaunchedEffect above).
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val syncWatching = allowMediaSync(
        Settings.syncPlexMediaHistory.collectAsState().value,
        Settings.saveHistory.collectAsState().value,
        Settings.saveVideoHistory.collectAsState().value,
    )
    val syncMusicPlayback = allowMediaSync(
        Settings.syncPlexMusicHistory.collectAsState().value,
        Settings.saveHistory.collectAsState().value,
        Settings.saveFileHistory.collectAsState().value,
    )
    val progressLibrary = segments.firstOrNull()?.takeIf {
        source?.isPlex == true && (libraryType == MediaLibrary.TV && syncWatching || libraryType == MediaLibrary.Music && syncMusicPlayback)
    }
    LaunchedEffect(sourceConnectionKey, progressLibrary, libraryProgressRefresh) {
        val src = source ?: return@LaunchedEffect
        val library = progressLibrary ?: return@LaunchedEffect
        val key = (sourceConnectionKey ?: return@LaunchedEffect) to library
        val now = SystemClock.elapsedRealtime()
        if (libraryProgressRefresh == 0 && now - (recentProgressFetchedAt[key] ?: 0L) < 60_000L) {
            return@LaunchedEffect
        }
        if (!ensureLocalNetworkPermission()) return@LaunchedEffect
        try {
            withIOContext { remoteCatalog.recentLibraryProgress(src, WebDavPasswordStore.get(sourceId), library) }
            recentProgressFetchedAt[key] = SystemClock.elapsedRealtime()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(error)
        }
    }
    LaunchedEffect(sourceConnectionKey, syncMusicPlayback, libraryProgressRefresh) {
        val src = source?.takeIf { it.isNavidrome } ?: return@LaunchedEffect
        if (!syncMusicPlayback || !ensureLocalNetworkPermission()) return@LaunchedEffect
        try {
            withIOContext { refreshNavidromeHistory(src, WebDavPasswordStore.get(sourceId), automatic = libraryProgressRefresh == 0) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            logcat(error)
        }
    }
    var serverLibraries by remember(sourceConnectionKey) {
        mutableStateOf(BrowseSession.getWebDavListing(sourceId, ""))
    }
    LaunchedEffect(sourceConnectionKey, serverRoot, listedDir, entries.takeIf { serverRoot }) {
        val src = source?.takeIf { it.isVideoServer } ?: return@LaunchedEffect
        if (serverRoot) {
            if (listedDir == "") serverLibraries = entries
        } else if (serverLibraries == null) {
            try {
                serverLibraries = withIOContext {
                    NetworkFolderIndexCache.loadWebDav(src.id, WebDavGateway.sourceConfigKey(src), "")
                }
                if (serverLibraries == null && ensureLocalNetworkPermission()) {
                    val password = withIOContext { WebDavPasswordStore.get(src.id) }
                    serverLibraries = WebDavGateway.listDirectory(src, password, "")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logcat(error)
            }
        }
    }
    val rootLibraries = remember(serverLibraries, sourceId, manualHiddenKeys, showHiddenFiles) {
        serverLibraries.orEmpty().withManualHidden(BrowseFolderId.webDav(sourceId, ""), manualHiddenKeys)
            .filterIsInstance<BrowseEntryRemote.Directory>()
            .filter { it.library in videoLibraries && (showHiddenFiles || !it.isHidden) }
    }
    val navidromeSource = source?.isNavidrome == true
    val rootFeeds = remember(sourceConnectionKey, serverLibraries != null, rootLibraries, syncWatching, syncMusicPlayback) {
        when {
            navidromeSource ->
                NavidromeAlbumFeed.entries
                    .filter { it != NavidromeAlbumFeed.Recent || syncMusicPlayback }
                    .map { it.type }
            source?.isVideoServer == true && serverLibraries != null ->
                (if (syncWatching) listOf(null) else emptyList()) + rootLibraries.map { it.relativeName }
            else -> emptyList()
        }
    }
    val rootTvLibraries = remember(rootLibraries) {
        rootLibraries.filter { it.library == MediaLibrary.TV }.map { it.relativeName }
    }
    LaunchedEffect(sourceConnectionKey, rootTvLibraries) {
        val src = source ?: return@LaunchedEffect
        if (rootTvLibraries.isEmpty() || !ensureLocalNetworkPermission()) return@LaunchedEffect
        withIOContext {
            val config = WebDavGateway.sourceConfigKey(src)
            val password = WebDavPasswordStore.get(src.id)
            for (library in rootTvLibraries) {
                val cached = BrowseSession.getWebDavListing(src.id, library)
                    ?: NetworkFolderIndexCache.loadWebDav(src.id, config, library)
                    ?: continue
                try {
                    WebDavGateway.refreshColdLibrarySeries(src, password, library, cached)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logcat(error)
                }
            }
        }
    }
    var rootRows by remember(sourceConnectionKey, rootFeeds) {
        mutableStateOf(source?.let { remoteCatalog.cachedRootEntries(it, rootFeeds) }.orEmpty())
    }
    var rootCacheReady by remember(sourceConnectionKey, rootFeeds) {
        mutableStateOf(rootFeeds.isEmpty() || rootFeeds.all { it in rootRows })
    }
    LaunchedEffect(sourceConnectionKey, rootFeeds) {
        val src = source ?: return@LaunchedEffect
        if (rootCacheReady || rootFeeds.isEmpty()) return@LaunchedEffect
        val cached = withIOContext { remoteCatalog.loadCachedRootEntries(src, rootFeeds) }
        if (cached.isNotEmpty()) rootRows = cached + rootRows
        rootCacheReady = true
    }
    val sourceVideoHistory = if (serverRoot) {
        remember(sourceId, showHiddenFiles) {
            EhDB.sourceVideoHistory(sourceId, SERVER_HISTORY_LIMIT, includeHidden = showHiddenFiles)
        }.collectAsState(initial = null).value
    } else {
        null
    }
    val serverRootReady = when {
        serverRoot -> rootCacheReady && sourceVideoHistory != null
        plexRoot && navidromeSource -> rootCacheReady
        else -> true
    }
    val navigationAt = remember(sourceConnectionKey) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(navigationAt, relativeDir) {
        navigationAt.longValue = SystemClock.elapsedRealtime()
    }
    LaunchedEffect(lifecycleOwner, sourceConnectionKey, rootFeeds, rootCacheReady, rootFeedManualRefresh) {
        val src = source ?: return@LaunchedEffect
        if (rootFeeds.isEmpty() || !rootCacheReady) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            navigationAt.longValue = SystemClock.elapsedRealtime()
            if (!ensureLocalNetworkPermission()) return@repeatOnLifecycle
            val password = withIOContext { WebDavPasswordStore.get(src.id) }
            val requests = Semaphore(3)
            while (isActive) {
                snapshotFlow { navigationAt.longValue }.first { SystemClock.elapsedRealtime() - it < SERVER_REFRESH_WINDOW_MS }
                val started = SystemClock.elapsedRealtime()
                coroutineScope {
                    for (library in rootFeeds) {
                        launch {
                            try {
                                val rows = requests.withPermit {
                                    withIOContext {
                                        when {
                                            navidromeSource -> remoteCatalog.rootAlbums(
                                                src,
                                                password,
                                                NavidromeAlbumFeed.entries.first { it.type == library },
                                            )
                                            library == null -> refreshServerHistory(src, password)
                                            else -> remoteCatalog.rootVideos(src, password, library)
                                        }
                                    }
                                }
                                if (rootRows[library] != rows) rootRows = rootRows + (library to rows)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                logcat(error)
                            }
                        }
                    }
                }
                delay((started + SERVER_REFRESH_INTERVAL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            }
        }
    }
    val filteredEntries = remember(filteredEntriesWithoutFeeds, rootRows, source?.isVideoServer) {
        if (source?.isVideoServer == true) {
            filteredEntriesWithoutFeeds.withServerFeedMetadata(rootRows.values)
        } else {
            filteredEntriesWithoutFeeds
        }
    }
    val (watchingRows, addedRows) = remember(rootRows, rootFeeds, folderId, manualHiddenKeys, showHiddenFiles, sourceVideoHistory) {
        fun visible(rows: List<BrowseEntryRemote.VideoFile>) = rows.withManualHidden(folderId, manualHiddenKeys)
            .filterIsInstance<BrowseEntryRemote.VideoFile>().distinctBy { serverHistoryKey(it.fileName) }
            .filter { showHiddenFiles || !it.isHidden }
        val latest = rootFeeds.filterNotNull().flatMap { rootRows[it].orEmpty() }
            .filterIsInstance<BrowseEntryRemote.VideoFile>()
            .sortedByDescending { it.plexMetadata?.addedAtMs ?: 0L }
        val hubMetadata = (latest + rootRows[null].orEmpty().filterIsInstance<BrowseEntryRemote.VideoFile>()).associateBy { serverHistoryKey(it.fileName) }
        val watching = sourceVideoHistory.orEmpty().mapNotNull { history ->
            val path = LocalHistory.webDavHistoryPath(sourceId, history.uploader)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val name = history.title?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/').serverLabel()
            val cached = hubMetadata[serverHistoryKey(path)]
            cached?.copy(name = name, fileName = path, hidden = history.hidden) ?: BrowseEntryRemote.VideoFile(
                name = name,
                fileName = path,
                hidden = history.hidden,
                plexKind = PlexKind.Season.takeIf { PLEX_SEASON_TAG in history.simpleTags.orEmpty() },
                caption = CatalogCaption(name, "", movie = true, poster = ServerLocation.parse(path) != null),
            )
        }
        visible(watching) to visible(latest)
    }
    val navidromeRootAlbums = remember(navidromeSource, rootRows, rootFeeds, sourceId, manualHiddenKeys, showHiddenFiles) {
        if (!navidromeSource) {
            emptyMap()
        } else {
            val albumFolder = BrowseFolderId.webDav(sourceId, NAVIDROME_ALBUMS_BY_ID)
            NavidromeAlbumFeed.entries.associateWith { feed ->
                rootRows[feed.type].takeIf { feed.type in rootFeeds }.orEmpty()
                    .withManualHidden(albumFolder, manualHiddenKeys)
                    .filterIsInstance<BrowseEntryRemote.Directory>()
                    .filter { showHiddenFiles || !it.isHidden }
            }
        }
    }
    LaunchedEffect(lifecycleOwner, sourceConnectionKey, if (plexSource) navigationAt.longValue else null) {
        val src = source ?: return@LaunchedEffect
        if (src.isCatalog && !src.isMediaServer) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!ensureLocalNetworkPermission()) return@repeatOnLifecycle
            // Cached listings and healthy-looking connections still need a live check.
            val interval = if (src.isMediaServer) SERVER_REFRESH_INTERVAL_MS else 15_000L
            var first = true
            while (isActive) {
                val started = SystemClock.elapsedRealtime()
                if (first || src.isMediaServer || sourceConnectionKey !in WebDavClient.connectedSources.value) {
                    first = false
                    val password = withIOContext { WebDavPasswordStore.get(src.id) }
                    WebDavClient.refreshConnectionSignal(src, password)
                }
                delay((started + interval - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                if (src.isMediaServer && SystemClock.elapsedRealtime() - navigationAt.longValue >= SERVER_REFRESH_WINDOW_MS) break
            }
        }
    }
    DisposableEffect(lifecycleOwner, sourceId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Soft: keep rows if listed; token bump re-runs effect for current relativeDir.
                activeListingRequest = null
                refreshToken++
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
    fun recordServerFolder(path: String, label: String) {
        if (!plexSource) return
        launchIO {
            val thumb = LocalHistory.webDavBrowseFolderThumbKey(sourceId, path, BrowseSession.getWebDavListing(sourceId, path).orEmpty())
            LocalHistory.recordWebDavBrowseFolder(sourceId, path, label, thumb)
        }
    }

    val openedServerLibrary = libraryType != null && (segments.size == 1 || musicView != null)
    LaunchedEffect(sourceConnectionKey, relativeDir, openedServerLibrary) {
        if (openedServerLibrary) {
            val path = recentAlbumDir ?: relativeDir
            val label = segments.first().serverLabel()
            withIOContext {
                val thumb = LocalHistory.webDavBrowseFolderThumbKey(sourceId, path, BrowseSession.getWebDavListing(sourceId, path).orEmpty())
                LocalHistory.recordWebDavBrowseFolder(sourceId, path, label, thumb)
            }
        }
    }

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
            BrowseSession.setWebDavExitToOrigin(sourceId, false)
        }
        val targetLibrary = if (plexRoot && parts.size == 1 && plexSource) {
            entries.filterIsInstance<BrowseEntryRemote.Directory>().firstOrNull { it.relativeName == relativeName }?.library
        } else {
            null
        }
        val openAlbums = targetLibrary == MediaLibrary.Music
        val next = if (openAlbums) ServerMusicView.Albums.path(relativeName) else segments + parts
        val nextDir = next.joinToString("/")
        val label = when {
            openAlbums -> relativeName.serverLabel()
            nextDir == PLEX_CONTINUE_WATCHING -> continueWatching
            else -> parts.last().serverLabel()
        }
        if (targetLibrary == null) {
            recordServerFolder(nextDir, label)
        }
        enterHopStack = enterHopStack + (next.size - segments.size)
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

    fun switchSeries(target: List<String>) {
        updateSegments(target)
        if (!applyCachedListing(target.joinToString("/"))) {
            entries = emptyList()
            listedDir = null
            loading = true
        }
    }

    fun selectMusicView(view: ServerMusicView) {
        if (view == musicView) {
            navigationAt.longValue = SystemClock.elapsedRealtime()
            return
        }
        val library = segments.firstOrNull() ?: return
        val target = view.path(library)
        enterHopStack = listOf(target.size)
        search.close()
        switchSeries(target)
    }

    fun goUp() {
        if (showLibraryCategories && expandedGenre != null) {
            expandedGenre = null
            scrollToTop.scroll()
            return
        }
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
        val previousSeries = collectionTrail.lastOrNull()
        if (previousSeries != null && previousSeries.second == segments) {
            folderExitHistory.record()
            collectionTrail = collectionTrail.dropLast(1)
            switchSeries(previousSeries.first)
            return
        }
        // Dir pin from History/Library/Fav with alwaysExitToDir off: leave immediately.
        if (BrowseSession.webDavExitToOrigin(sourceId) && searchReturnRel == null) {
            BrowseSession.setWebDavExitToOrigin(sourceId, false)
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
                if (writeDeepest) folderExitHistory.record()
                enterHopStack = emptyList()
                updateSegments(originSegs)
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
            val hop = if (musicView != null || segments.first() == NAVIDROME_ALBUMS_BY_ID) {
                segments.size
            } else {
                (enterHopStack.lastOrNull() ?: 1).coerceIn(1, segments.size)
            }
            enterHopStack = if (enterHopStack.isNotEmpty()) enterHopStack.dropLast(1) else enterHopStack
            val next = segments.dropLast(hop)
            val nextDir = next.joinToString("/")
            val writeDeepest = FolderBackHistory.shouldWriteDeepest(
                depthBefore,
                deepestDepth,
                landsOnFolder = true,
            )
            if (writeDeepest) folderExitHistory.record()
            updateSegments(next)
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
        if (hideBackToFab && collectionTrail.isEmpty() && !(showLibraryCategories && expandedGenre != null)) jumpBackToOrigin() else goUp()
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
        val folderThumb = LocalHistory.webDavBrowseFolderThumbKey(
            sourceId = sourceId,
            relativeDir = relativeDir,
            entries = entries,
        )
        LocalHistory.recordWebDavBrowseFolder(
            sourceId = sourceId,
            relativePath = relativeDir,
            title = title,
            thumbKey = folderThumb,
        )
    }

    BindFolderExitHistory {
        if (source != null && !(plexSource && plexRoot)) {
            val path = recentAlbumDir ?: relativeDir
            val cached = entries.takeIf { listedDir == path }
            withIOContext {
                val listing = cached ?: BrowseSession.getWebDavListing(sourceId, path).orEmpty()
                val thumb = LocalHistory.webDavBrowseFolderThumbKey(sourceId, path, listing)
                LocalHistory.recordWebDavBrowseFolder(sourceId, path, title, thumb)
            }
        }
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
            WebDavGateway.joinRelative(relativeDir, entry.relativeName)
        }
        return stableGalleryId(src.id, "webdav:$remote")
    }

    fun openFolderGallery(entry: BrowseEntryRemote.FolderGallery) {
        val src = source ?: return
        ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            WebDavGateway.joinRelative(relativeDir, entry.relativeName)
        }
        // Same remote cover path as browse [coverFor] → HistoryThumbKey → webdav_thumb_cache.
        val coverKey = LocalHistory.zipOrRemoteThumbKey(
            sourceId = src.id,
            listedDir = relativeDir,
            relativeName = entry.relativeName,
            coverFileName = entry.coverFileName,
            smb = false,
        )
        val gid = stableGalleryId(src.id, "webdav:$remote")
        val info = BaseGalleryInfo(
            gid = gid,
            // Keep History identity on the reader info so progress FK inserts cannot
            // orphan network galleries (token=local + empty uploader).
            token = WEBDAV_FOLDER_TOKEN,
            title = entry.name,
            pages = if (entry.pageCountCapped) 0 else entry.pageCount,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${remote.trim('/')}",
            category = 3,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, entry.name, asGallery = true)
            LocalHistory.recordWebDavFolderGallery(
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
        navToWebDavFolderReader(src.id, remote, names, info)
    }

    fun openFolderGalleryPhotoGrid(entry: BrowseEntryRemote.FolderGallery) {
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            WebDavGateway.joinRelative(relativeDir, entry.relativeName)
        }
        val entered = entry.relativeName.isNotEmpty()
        val names = FolderGalleryIndex.completeNames(entry)
        val parentCurrent = listingSessionCurrent
        if (entered) {
            enterDir(entry.relativeName)
        }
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
            WebDavGateway.joinRelative(relativeDir, parentRel)
        }
        launchIO {
            val password = WebDavPasswordStore.get(src.id)
            val names = runCatching {
                WebDavGateway.listImageFileNames(src, password, remote)
            }.getOrDefault(emptyList())
            if (names.isEmpty()) return@launchIO
            val page = names.indexOfFirst { it.equals(fileName, ignoreCase = true) }.coerceAtLeast(0)
            val coverKey = names.firstOrNull()?.let { coverName ->
                LocalHistory.zipOrRemoteThumbKey(
                    sourceId = src.id,
                    listedDir = remote,
                    relativeName = "",
                    coverFileName = coverName,
                    smb = false,
                )
            }
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { title }
            val gid = stableGalleryId(src.id, "webdav:$remote")
            val info = BaseGalleryInfo(
                gid = gid,
                token = WEBDAV_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${src.id}\u0000${remote.trim('/')}",
                category = 3,
            )
            recordCurrentBrowseFolderHistory(src.id, galleryTitle, asGallery = true)
            LocalHistory.recordWebDavFolderGallery(
                sourceId = src.id,
                remoteDir = remote,
                title = galleryTitle,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
            withUIContext {
                navToWebDavFolderReader(src.id, remote, names, info, page)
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
                smb = false,
            )
        }
        val gid = stableGalleryId(src.id, "webdav:$relativeDir")
        val info = BaseGalleryInfo(
            gid = gid,
            token = WEBDAV_FOLDER_TOKEN,
            title = title,
            pages = names.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${relativeDir.trim('/')}",
            category = 3,
        )
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, title, asGallery = true)
            LocalHistory.recordWebDavFolderGallery(
                sourceId = src.id,
                remoteDir = relativeDir,
                title = title,
                thumbKey = coverKey,
                pages = names.size,
                info = info,
            )
        }
        ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
        navToWebDavFolderReader(src.id, relativeDir, names, info, page)
    }

    fun imageCoverFor(file: BrowseEntryRemote.RegularFile): BrowseCover {
        ZipAsDirListing.zipAsDirCoverParts(relativeDir, "", file.fileName)?.let { (zipRel, member) ->
            return BrowseCover.WebDavZipMember(sourceId, zipRel, member)
        }
        val remote = if (relativeDir.isEmpty()) {
            file.fileName
        } else {
            WebDavGateway.joinRelative(relativeDir, file.fileName)
        }
        val thumbRemote = if (source?.isVideoServer == true) "$remote/$POSTER" else remote
        return browserWebDavCover(thumbRemote)
    }

    fun openPdfInOtherApp(entry: BrowseEntryRemote.ArchiveGallery, usePreferredReader: Boolean = true) {
        if (!isPdfFileName(entry.fileName)) return
        val src = source ?: return
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            // Parent dir + file row (non-dir open).
            recordCurrentBrowseFolderHistory(src.id, entry.fileName)
            LocalHistory.recordWebDavFile(src.id, remote, title = entry.name)
            try {
                OpenPdfExternally.openWebDav(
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
        ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
        val remote = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, entry.name)
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "dava:$remoteNorm"),
                token = WEBDAV_ARCHIVE_TOKEN,
                title = entry.name,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.webdavArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordWebDavStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
            val page = runCatching { EhDB.getReadProgress(info.gid) }.getOrDefault(0)
            try {
                OpenPdfExternally.openInternalWebDav(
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
            LocalHistory.recordWebDavFile(src.id, remote, title = entry.name)
            try {
                OpenFileExternally.openWebDav(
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
        ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordWebDavFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.playDocumentWebDav(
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
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            // Parent dir + file/video row (non-dir open).
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordWebDavFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.openWebDav(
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

    fun openWebDavHtml(fileName: String, incognito: Boolean) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordWebDavFile(src.id, remote, title = actualName)
            try {
                OpenFileExternally.openWebDavHtml(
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
            openWebDavHtml(fileName, incognito = Settings.openHtmlInIncognito.value)
        } else if (isPdfOrEbookFileName(leaf)) {
            openInternalDocument(fileName)
        } else {
            openExternalFile(fileName)
        }
    }

    fun copyWebDavHtmlUrl(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            try {
                val uri = OpenFileExternally.ensureWebDavHtmlHttpUri(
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

    fun playPlexSeason(relativeName: String) {
        search.recordOpenedResult()
        val season = InternalVideoSource.WebDav(sourceId, WebDavGateway.joinRelative(relativeDir, relativeName))
        launchIO {
            try {
                OpenFileExternally.launchPlexSeason(context, season.plexSeason())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                snackbar(context.getString(R.string.browse_open_failed))
            }
        }
    }

    val libraryVideoQueue = remember(filteredEntries, showLibraryEpisodes, episodeSort) {
        if (showLibraryEpisodes) {
            episodeSort.order(filteredEntries.filterIsInstance<BrowseEntryRemote.VideoFile>())
        } else {
            emptyList()
        }
    }

    /** In-app Media3 player. */
    fun playVideo(fileName: String) {
        search.recordOpenedResult()
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            LocalHistory.recordWebDavFile(src.id, remote, title = actualName)
        }
        val candidates = if (showLibraryEpisodes) libraryVideoQueue else entries.filterIsInstance<BrowseEntryRemote.VideoFile>()
        val opening = candidates.firstOrNull { it.fileName == fileName }
            ?: watchingRows.firstOrNull { it.fileName == fileName }
            ?: addedRows.firstOrNull { it.fileName == fileName }
        val queue = if (opening?.plexKind == PlexKind.Episode) {
            val season = fileName.substringBeforeLast('/', "")
            candidates.filter { it.plexKind == PlexKind.Episode && it.fileName.substringBeforeLast('/', "") == season }
        } else {
            candidates
        }
        launchIO {
            try {
                OpenFileExternally.playWebDav(
                    context = context,
                    sourceId = src.id,
                    remoteRelativeFile = remote,
                    displayName = actualName,
                    mimeType = mimeTypeForFileName(actualName),
                    playlistRemoteFiles = queue.map { WebDavGateway.joinRelative(relativeDir, it.fileName) },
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
            openWebDavHtml(entry.fileName, incognito = Settings.openHtmlInIncognito.value)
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
                ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
                if (isStreamableArchiveFileName(entry.fileName) ||
                    isSolidArchiveFileName(entry.fileName) ||
                    isDocumentFileName(entry.fileName)
                ) {
                    val remoteNorm = remote.trim('/')
                    val coverKey = HistoryThumbKey.webdavArchive(src.id, remoteNorm)
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(src.id, "dava:$remoteNorm"),
                        token = WEBDAV_ARCHIVE_TOKEN,
                        title = entry.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = coverKey,
                        uploader = "${src.id}\u0000$remoteNorm",
                        category = 1,
                    )
                    LocalHistory.ensureGalleryForProgress(info)
                    LocalHistory.recordWebDavStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
                    withUIContext {
                        navigator.navigate(
                            ReaderScreenDestination(
                                ReaderScreenArgs.WebDavStreamArchive(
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
                val password = WebDavPasswordStore.get(src.id)
                var allowLarge = false
                while (true) {
                    try {
                        val result = RemoteArchiveOpen.ensureWebDavArchive(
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
                    ReaderScreenArgs.WebDavStreamArchive(sourceId = src.id, remotePath = remote.trim('/')),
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

    fun copyWebDavVideoUrl(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            try {
                val uri = OpenFileExternally.ensureWebDavVideoHttpUri(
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

    fun webDavConvertAction(fileName: String): (suspend (StillExportTarget) -> Unit)? {
        if (!isStillExportFileName(fileName)) return null
        val src = source ?: return null
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        return { target -> with(context) { convertWebDavStill(src.id, remote, leaf, target) } }
    }

    fun saveWebDavFile(fileName: String, displayName: String = fileName.substringAfterLast('/').serverLabel()) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            with(context) { BrowseSaveAs.saveWebDavFile(src.id, remote, displayName) }
        }
    }

    fun shareWebDavFile(fileName: String, displayName: String = fileName.substringAfterLast('/').serverLabel()) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            with(context) { BrowseSaveAs.shareWebDavFile(src.id, remote, displayName) }
        }
    }

    fun saveWebDavFolder(relativeName: String, displayName: String = relativeName.substringAfterLast('/').serverLabel()) {
        val src = source ?: return
        val remote = if (relativeDir.isEmpty()) relativeName else WebDavGateway.joinRelative(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        launchIO {
            with(context) { BrowseSaveAs.saveWebDavFolder(src.id, remote, name) }
        }
    }

    fun shareWebDavViaHttp(block: suspend () -> HttpShareItem) {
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

    fun webDavHttpShareFile(fileName: String): (() -> Unit)? {
        val src = source ?: return null
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        return {
            shareWebDavViaHttp {
                HttpShare.startWebDavFile(
                    context,
                    src.id,
                    remote,
                    actualName,
                    mimeTypeForFileName(actualName),
                )
            }
        }
    }

    fun webDavHttpShareFolder(
        relativeName: String,
        displayName: String = relativeName.substringAfterLast('/').serverLabel(),
        gallery: Boolean = false,
    ): (() -> Unit)? {
        val src = source ?: return null
        val remote = if (relativeDir.isEmpty()) relativeName else WebDavGateway.joinRelative(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        HttpShare.zipFileRelativeForFolderShare(remote)?.let { zipRel ->
            val zipName = zipRel.substringAfterLast('/').ifEmpty { name }
            return {
                shareWebDavViaHttp {
                    HttpShare.startWebDavFile(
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
            shareWebDavViaHttp { HttpShare.startWebDavFolder(context, src.id, remote, name, gallery = gallery) }
        }
    }

    fun webDavShortcut(child: String, isDirectory: Boolean, label: String): FolderShortcutTarget? {
        val id = source?.id ?: return null
        return FolderShortcutTarget(
            kind = FolderHomeShortcut.KIND_WEBDAV,
            ownerId = id,
            path = FolderHomeShortcut.folderPath(relativeDir, child, isDirectory),
            label = label.substringAfterLast('/').serverLabel().ifBlank { label },
        )
    }

    fun webDavKey(id: String): String = "dav:$sourceId:$relativeDir|$id"

    fun remoteSelectId(entry: BrowseEntryRemote): String = when (entry) {
        is BrowseEntryRemote.Directory -> webDavKey("d:${entry.relativeName}")
        is BrowseEntryRemote.FolderGallery -> webDavKey("g:${entry.relativeName}")
        is BrowseEntryRemote.ArchiveGallery -> webDavKey(
            "a:${joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName)}",
        )
        is BrowseEntryRemote.VideoFile -> webDavKey("v:${entry.fileName}")
        is BrowseEntryRemote.RegularFile -> webDavKey("f:${entry.fileName}")
    }

    fun webDavShareFileStart(fileName: String): (suspend (HttpSelectionListing) -> Unit)? {
        val src = source ?: return null
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        return listing@{ listing ->
            val source = WebDavRepository.load(src.id) ?: return@listing
            listing.addFile(actualName, network = true) { unique ->
                OpenFileExternally.webDavFileEntry(
                    source,
                    WebDavPasswordStore.get(src.id),
                    remote,
                    unique,
                    mimeTypeForFileName(actualName),
                    sizeBytes = -1L,
                )
            }
        }
    }

    fun webDavShareFolderStart(
        relativeName: String,
        displayName: String = relativeName.substringAfterLast('/').serverLabel(),
        gallery: Boolean = false,
    ): (suspend (HttpSelectionListing) -> Unit)? {
        val src = source ?: return null
        val remote = if (relativeDir.isEmpty()) relativeName else WebDavGateway.joinRelative(relativeDir, relativeName)
        val name = displayName.ifEmpty { relativeName.substringAfterLast('/') }
        HttpShare.zipFileRelativeForFolderShare(remote)?.let { zipRel ->
            val zipName = zipRel.substringAfterLast('/').ifEmpty { name }
            return listing@{ listing ->
                val source = WebDavRepository.load(src.id) ?: return@listing
                listing.addFile(zipName, network = true) { unique ->
                    OpenFileExternally.webDavFileEntry(
                        source,
                        WebDavPasswordStore.get(src.id),
                        zipRel,
                        unique,
                        mimeTypeForFileName(zipName),
                        sizeBytes = -1L,
                    )
                }
            }
        }
        return listing@{ listing ->
            val source = WebDavRepository.load(src.id) ?: return@listing
            val base = OpenFileExternally.webDavHtmlDirSource(source, WebDavPasswordStore.get(src.id), remote)
            listing.addFolder(
                name,
                if (gallery) OpenFileExternally.galleryOnlyDirSource(base) else base,
                network = true,
            )
        }
    }

    fun webDavConvertStill(fileName: String): (suspend (okio.Path, com.hippo.ehviewer.image.hdr.StillExportTarget) -> Boolean)? {
        if (!isStillExportFileName(fileName)) return null
        val src = source ?: return null
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        return { dir, target ->
            exportStillToDirectory(leaf, target, dir) { BrowseSaveAs.stageWebDavForConvert(src.id, remote) }
        }
    }

    suspend fun rememberWebDavFolderGallery(entry: BrowseEntryRemote.FolderGallery) {
        val src = source ?: return
        val remote = if (entry.relativeName.isEmpty()) {
            relativeDir
        } else {
            WebDavGateway.joinRelative(relativeDir, entry.relativeName)
        }
        val coverKey = LocalHistory.zipOrRemoteThumbKey(
            sourceId = src.id,
            listedDir = relativeDir,
            relativeName = entry.relativeName,
            coverFileName = entry.coverFileName,
            smb = false,
        )
        val pages = if (entry.pageCountCapped) 0 else entry.pageCount
        val info = BaseGalleryInfo(
            gid = stableGalleryId(src.id, "webdav:$remote"),
            token = WEBDAV_FOLDER_TOKEN,
            title = entry.name,
            pages = pages,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${remote.trim('/')}",
            category = 3,
        )
        recordCurrentBrowseFolderHistory(src.id, entry.name, asGallery = true)
        LocalHistory.recordWebDavFolderGallery(src.id, remote, entry.name, coverKey, pages, info)
    }

    suspend fun rememberWebDavImage(file: BrowseEntryRemote.RegularFile) {
        val src = source ?: return
        val rel = file.fileName.replace('\\', '/').trim('/')
        val fileName = FolderSearch.baseName(rel)
        if (!isImageFileName(fileName)) return
        val parentRel = FolderSearch.parentRelative(rel)
        val inListing = parentRel.isEmpty() && folderImages.any { it.fileName == file.fileName }
        if (!inListing) {
            val remote = if (relativeDir.isEmpty()) parentRel else WebDavGateway.joinRelative(relativeDir, parentRel)
            val password = WebDavPasswordStore.get(src.id)
            val names = runCatching { WebDavGateway.listImageFileNames(src, password, remote) }.getOrDefault(emptyList())
            if (names.isEmpty()) return
            val coverKey = names.firstOrNull()?.let { coverName ->
                LocalHistory.zipOrRemoteThumbKey(src.id, remote, "", coverName, smb = false)
            }
            val galleryTitle = FolderSearch.baseName(parentRel).ifEmpty { title }
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "webdav:$remote"),
                token = WEBDAV_FOLDER_TOKEN,
                title = galleryTitle,
                pages = names.size,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = coverKey,
                uploader = "${src.id}\u0000${remote.trim('/')}",
                category = 3,
            )
            recordCurrentBrowseFolderHistory(src.id, galleryTitle, asGallery = true)
            LocalHistory.recordWebDavFolderGallery(src.id, remote, galleryTitle, coverKey, names.size, info)
            return
        }
        val images = if (photoGrid) photoGridImages else folderImages
        val names = images.map { it.fileName }
        val coverKey = names.firstOrNull()?.let { coverName ->
            LocalHistory.zipOrRemoteThumbKey(src.id, relativeDir, "", coverName, smb = false)
        }
        val info = BaseGalleryInfo(
            gid = stableGalleryId(src.id, "webdav:$relativeDir"),
            token = WEBDAV_FOLDER_TOKEN,
            title = title,
            pages = names.size,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = coverKey,
            uploader = "${src.id}\u0000${relativeDir.trim('/')}",
            category = 3,
        )
        recordCurrentBrowseFolderHistory(src.id, title, asGallery = true)
        LocalHistory.recordWebDavFolderGallery(src.id, relativeDir, title, coverKey, names.size, info)
    }

    suspend fun rememberWebDavFile(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        recordCurrentBrowseFolderHistory(src.id, actualName)
        LocalHistory.recordWebDavFile(src.id, remote, title = actualName)
    }

    fun recordDirectoryOpened(name: String, coverFileName: String?) {
        val src = source ?: return
        launchIO {
            LocalHistory.recordWebDavBrowseFolder(
                sourceId = src.id,
                relativePath = dirRelative(name),
                title = name.substringAfterLast('/'),
                thumbKey = LocalHistory.zipOrRemoteThumbKey(src.id, relativeDir, name, coverFileName, smb = false),
            )
        }
    }

    fun recordFileOpened(fileName: String) {
        launchIO {
            val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
            val image = entries.filterIsInstance<BrowseEntryRemote.RegularFile>().firstOrNull { it.fileName == fileName }
            if (image != null && isImageFileName(leaf)) rememberWebDavImage(image) else rememberWebDavFile(fileName)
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
                rememberWebDavFile(entry.fileName)
                return@launchIO
            }
            if (externalPdf) {
                recordCurrentBrowseFolderHistory(src.id, entry.fileName)
                LocalHistory.recordWebDavFile(src.id, remote, title = entry.name)
                return@launchIO
            }
            if (browseZipAsDir && isZipArchiveFileName(entry.fileName) && !isPdfOrEbookFileName(entry.fileName)) {
                LocalHistory.recordWebDavBrowseFolder(src.id, dirRelative(entry.fileName), entry.name)
                return@launchIO
            }
            recordCurrentBrowseFolderHistory(src.id, entry.name)
            if (!isPdfOrEbookFileName(entry.fileName) &&
                !isStreamableArchiveFileName(entry.fileName) &&
                !isSolidArchiveFileName(entry.fileName) &&
                !isDocumentFileName(entry.fileName)
            ) {
                LocalHistory.recordWebDavFile(src.id, remote, title = entry.name)
                return@launchIO
            }
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "dava:$remoteNorm"),
                token = WEBDAV_ARCHIVE_TOKEN,
                title = entry.name,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.webdavArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordWebDavStreamArchive(src.id, remoteNorm, title = entry.name, info = info)
        }
    }

    fun BrowseOverflowActions.forServerItem(path: String, relations: ServerItemRelations?): BrowseOverflowActions {
        if (!plexSource) return this
        val location = ServerLocation.parse(path)
        fun String.linkLabel() = replace('/', ' ').replace('\\', ' ').filterNot(Char::isISOControl).trim()
        val related = buildMap {
            fun link(label: Int, id: String, name: String, parent: String? = null) {
                val ref = ServerLocation.create(location?.service.orEmpty(), id) ?: return
                val library = segments.firstOrNull().takeIf { libraryType != null }
                    ?: path.substringBefore('/').takeIf { serverLibraryIdentity(it) != null && '/' in path }
                val target = listOfNotNull(library, parent, ref.segment(name.linkLabel().ifBlank { context.getString(label) }))
                if (ServerLocation.parse(relativeDir)?.id == id) return
                put(label) {
                    searchReturnRel = null
                    search.close()
                    musicAlbum = null
                    collectionTrail = collectionTrail + (segments to target)
                    recordServerFolder(target.joinToString("/"), target.last().serverLabel())
                    switchSeries(target)
                }
            }
            if (relations != null) {
                val show = ServerLocation.create(location?.service.orEmpty(), relations.showId)
                    ?.segment(relations.showName.linkLabel())
                val artistId = relations.artistIds.firstOrNull().orEmpty()
                val artist = ServerLocation.create(location?.service.orEmpty(), artistId)
                    ?.segment(relations.artistName.linkLabel())
                link(R.string.plex_go_to_show, relations.showId, relations.showName)
                link(R.string.plex_go_to_season, relations.seasonId, relations.seasonName, show)
                val albumParent = if (source?.isNavidrome == true) {
                    if (libraryType == MediaLibrary.Music) ServerMusicView.Albums.segment else NAVIDROME_ALBUMS_BY_ID
                } else {
                    artist
                }
                link(R.string.plex_go_to_album, relations.albumId, relations.albumName, albumParent)
                link(R.string.plex_go_to_artist, artistId, relations.artistName)
            }
        }
        return copy(
            serverItem = true,
            relatedFolders = related,
            onShare = null,
            onShareViaHttp = null,
            shareHttp = null,
            shortcut = null,
            onOpenWith = null,
            onExternalPlayer = onExternalPlayer.takeIf { kind == BrowseOverflowKind.Video },
        )
    }

    fun dirOverflow(
        name: String,
        coverFileName: String? = null,
        virtual: Boolean = false,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
        relations: ServerItemRelations? = null,
    ) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Common,
        folderModeTarget = BrowseFolderId.webDav(sourceId, dirRelative(name)).takeUnless { virtual || plainCloudListing || source?.isCatalog == true },
        historyFolderTarget = BrowseFolderId.webDav(sourceId, dirRelative(name)).takeUnless { virtual },
        favorited = isDirFavorite(name),
        onFavorite = { toggleDirFavorite(name, coverFileName) },
        pinnedAsLibraryTab = com.hippo.ehviewer.library.LibraryPinnedTabs.contains(
            webDavLibraryTabKey(name),
            music = isWebDavMusicTab(name),
        ),
        onToggleLibraryTab = { toggleWebDavLibraryTab(name) },
        onSaveAs = { saveWebDavFolder(name) },
        onShareViaHttp = webDavHttpShareFolder(name),
        onOpenFolder = {
            openBrowseFolder(FolderSearch.openFolderTarget(name, isDirectory = true, virtual = virtual))
        },
        onOpenInNewTab = { openRemoteFolderInNewTab(name) },
        onSaveMusicFolder = if (virtual || com.hippo.ehviewer.library.ZipAsDirListing.splitZipBrowsePath(relativeDirForMode) != null) null else { artist -> com.hippo.ehviewer.ui.music.saveMusicFolder(context, folderId, name, null, artist) },
        onSaveToPaths = { saveRemoteFolderToPaths(name) },
        shortcut = webDavShortcut(name, true, name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordDirectoryOpened(name, coverFileName) },
    ).selectable(
        webDavKey("d:$name"),
        name.substringAfterLast('/').serverLabel(),
        isFolder = true,
        shareHttp = webDavShareFolderStart(name),
        uploadSource = TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, WebDavGateway.joinRelative(relativeDir, name)),
        listLine = BrowseListLine(
            typeLabel = browseZipAsDirTypeLabel(name, name.substringAfterLast('/')) ?: "Dir",
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, name, manualHiddenKeys).forServerItem(name, relations)

    fun folderGalleryOverflow(entry: BrowseEntryRemote.FolderGallery) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Gallery,
        folderModeTarget = BrowseFolderId.webDav(sourceId, dirRelative(entry.relativeName)).takeUnless { entry.virtual || plainCloudListing || source?.isCatalog == true },
        historyFolderTarget = BrowseFolderId.webDav(sourceId, dirRelative(entry.relativeName)).takeUnless { entry.virtual },
        galleryImageNames = entry.imageFileNames.takeIf { it.isNotEmpty() },
        favorited = isDirFavorite(entry.relativeName),
        onFavorite = { toggleDirFavorite(entry.relativeName, entry.coverFileName) },
        pinnedAsLibraryTab = com.hippo.ehviewer.library.LibraryPinnedTabs.contains(
            webDavLibraryTabKey(entry.relativeName),
            music = isWebDavMusicTab(entry.relativeName),
        ),
        onToggleLibraryTab = { toggleWebDavLibraryTab(entry.relativeName) },
        onRead = { openFolderGallery(entry) },
        onPhotoGrid = { openFolderGalleryPhotoGrid(entry) },
        onSaveAs = { saveWebDavFolder(entry.relativeName, entry.name) },
        onShareViaHttp = webDavHttpShareFolder(entry.relativeName, entry.name, gallery = true),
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
        shortcut = webDavShortcut(entry.relativeName, true, entry.name),
        onUnsupported = { notSupportedAction() },
        recordOpen = { launchIO { rememberWebDavFolderGallery(entry) } },
    ).selectable(
        webDavKey("g:${entry.relativeName}"),
        entry.name,
        isFolder = true,
        shareHttp = webDavShareFolderStart(entry.relativeName, entry.name, gallery = true),
        uploadSource = TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, WebDavGateway.joinRelative(relativeDir, entry.relativeName)),
        removalSource = if (browseZipAsDir && entry.relativeName.isEmpty() && isZipArchiveFileName(relativeDir.substringAfterLast('/'))) {
            TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, "$relativeDir/.")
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
                        saveWebDavFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShare = {
                        shareWebDavFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShareViaHttp = webDavHttpShareFile(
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
                    shortcut = webDavShortcut(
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
                        saveWebDavFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShare = {
                        shareWebDavFile(
                            joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                            entry.fileName.substringAfterLast('/'),
                        )
                    },
                    onShareViaHttp = webDavHttpShareFile(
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
                    shortcut = webDavShortcut(
                        joinRemoteArchivePath("", entry.parentRelativeName, entry.fileName),
                        false,
                        entry.fileName,
                    ),
                    onUnsupported = { notSupportedAction() },
                )
            }
            ).selectable(
            webDavKey("a:$remote"),
            entry.name,
            shareHttp = webDavShareFileStart(remote),
            uploadSource = TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, WebDavGateway.joinRelative(relativeDir, remote)),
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
        relations: ServerItemRelations? = null,
    ) = BrowseOverflowActions(
        kind = BrowseOverflowKind.Video,
        onPlay = { playVideo(fileName) },
        onExternalPlayer = { openExternalFile(fileName) },
        onCopyUrl = { copyWebDavVideoUrl(fileName) },
        onOpenWith = { openExternalFile(fileName, usePreferredPlayer = false) },
        onSaveAs = { saveWebDavFile(fileName) },
        onShare = { shareWebDavFile(fileName) },
        onShareViaHttp = webDavHttpShareFile(fileName),
        onOpenFolder = {
            openBrowseFolder(
                FolderSearch.openFolderTarget(fileName, isDirectory = false, virtual = virtual),
            )
        },
        shortcut = webDavShortcut(fileName, false, fileName),
        onUnsupported = { notSupportedAction() },
        recordOpen = { recordFileOpened(fileName) },
    ).selectable(
        webDavKey("v:$fileName"),
        fileName.substringAfterLast('/'),
        shareHttp = webDavShareFileStart(fileName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, WebDavGateway.joinRelative(relativeDir, fileName)),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(fileName),
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, fileName, manualHiddenKeys).forServerItem(fileName, relations)

    /** Regular-file MOBI/AZW/AZW3 image reader. Gallery extract, not the text ebook. */
    fun openMobiImageReader(fileName: String) {
        val src = source ?: return
        val actualName = fileName.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        val remote = if (relativeDir.isEmpty()) fileName else WebDavGateway.joinRelative(relativeDir, fileName)
        launchIO {
            recordCurrentBrowseFolderHistory(src.id, actualName)
            ReaderGalleryPlaylist.setFromWebDavBrowse(src.id, relativeDir, entries)
            val remoteNorm = remote.trim('/')
            val info = BaseGalleryInfo(
                gid = stableGalleryId(src.id, "dava:$remoteNorm"),
                token = WEBDAV_ARCHIVE_TOKEN,
                title = actualName,
                pages = 0,
                favoriteSlot = NOT_FAVORITED,
                rating = -1f,
                thumbKey = HistoryThumbKey.webdavArchive(src.id, remoteNorm),
                uploader = "${src.id}\u0000$remoteNorm",
                category = 1,
            )
            LocalHistory.ensureGalleryForProgress(info)
            LocalHistory.recordWebDavStreamArchive(src.id, remoteNorm, title = actualName, info = info)
            withUIContext {
                navigator.navigate(
                    ReaderScreenDestination(
                        ReaderScreenArgs.WebDavStreamArchive(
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
        relations: ServerItemRelations? = null,
    ) = (
        if (isHtmlFileName(fileName)) {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Webpage,
                onOpenInBrowser = { openWebDavHtml(fileName, incognito = false) },
                onOpenIncognito = { openWebDavHtml(fileName, incognito = true) },
                onPlay = { openInternalDocument(fileName) },
                onCopyUrl = { copyWebDavHtmlUrl(fileName) },
                onOpenWith = { openExternalFile(fileName, asFile = true) },
                onSaveAs = { saveWebDavFile(fileName) },
                onShare = { shareWebDavFile(fileName) },
                onShareViaHttp = webDavHttpShareFile(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = webDavShortcut(fileName, false, fileName),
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
                            WebDavGateway.joinRelative(relativeDir, fileName)
                        }
                        launchIO {
                            recordCurrentBrowseFolderHistory(src.id, fileName)
                            LocalHistory.recordWebDavFile(
                                src.id,
                                remote,
                                title = fileName.substringAfterLast('/'),
                            )
                            try {
                                OpenPdfExternally.openWebDav(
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
                onSaveAs = { saveWebDavFile(fileName) },
                onShare = { shareWebDavFile(fileName) },
                onShareViaHttp = webDavHttpShareFile(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = webDavShortcut(fileName, false, fileName),
                onUnsupported = { notSupportedAction() },
            )
        } else {
            BrowseOverflowActions(
                kind = BrowseOverflowKind.Common,
                onOpenWith = { openExternalFile(fileName, asFile = true) },
                onSaveAs = { saveWebDavFile(fileName) },
                onShare = { shareWebDavFile(fileName) },
                onShareViaHttp = webDavHttpShareFile(fileName),
                onConvert = webDavConvertAction(fileName),
                onOpenFolder = {
                    openBrowseFolder(FolderSearch.openFolderTarget(fileName, isDirectory = false))
                },
                shortcut = webDavShortcut(fileName, false, fileName),
                onUnsupported = { notSupportedAction() },
            )
        }
        ).selectable(
        webDavKey("f:$fileName"),
        fileName.substringAfterLast('/'),
        shareHttp = webDavShareFileStart(fileName),
        convertStill = webDavConvertStill(fileName),
        uploadSource = TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, WebDavGateway.joinRelative(relativeDir, fileName)),
        listLine = BrowseListLine(
            typeLabel = browseFileExtensionLabel(fileName),
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
        ),
    ).manualHideable(folderId, fileName, manualHiddenKeys).copy(recordOpen = { recordFileOpened(fileName) }).forServerItem(fileName, relations)

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(Modifier.fillMaxWidth()) {
                TopAppBar(
                    title = {
                        if (search.active) {
                            BrowseTopBarSearchField(state = search, hint = searchHint)
                        } else {
                            BrowseTopBarFolderTitle(disc?.name ?: musicAlbum?.title ?: title, onClick = scrollToTop::titleTap)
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
                            folder = if (virtual.isVirtual) null else folderId,
                            virtualGalleriesFolder = folderId,
                            hideContentModes = virtual.hideContentModes || cloudMediaScanning == false,
                            cloudMediaScanning = cloudMediaScanning,
                            onToggleCloudMediaScanning = cloudStorageId?.let { storageId ->
                                {
                                    activeListingRequest = null
                                    val enable = cloudMediaScanning != true
                                    AlistWebDavBridge.setMediaScanning(storageId, enable)
                                    if (!enable) {
                                        WebDavGateway.stopCloudMediaScans(sourceId)
                                        if (isPlainCloudFolder(source, relativeDir) && !applyCachedListing(relativeDir)) {
                                            val direct = BrowseSession.peekWebDavRawChildren(sourceId, relativeDir)
                                            entries = direct?.let { classifyPlainCloudListing(title, it) }.orEmpty()
                                            listingSessionCurrent = false
                                            listedDir = relativeDir.takeIf { direct != null }
                                        }
                                    }
                                    refreshToken++
                                }
                            },
                            mediaServer = plexSource,
                            movieCover = usePlexMovieCovers,
                            onToggleMovieCover = if (showMovieCover) ({ squareCover.value = !useSquareCover }) else null,
                            serverSort = source?.isVideoServer == true,
                            serverMusicFolder = libraryType == MediaLibrary.Music,
                            serverPhotoFolder = photoLibrary,
                            tempContentMode = effectiveContentMode.takeIf { !virtual.isVirtual && it != contentMode },
                            sortOrder = folderOrder,
                            onServerLibrarySort = setLibraryFolderOrder.takeIf { sortLibrary != null },
                            ephemeralUseList = if (photoGrid) photoList else null,
                            onEphemeralLayout = if (photoGrid) ({ photoList = it }) else null,
                        )
                        IconButton(
                            enabled = refreshEnabled,
                            onClick = {
                                refreshing = true
                                requestForceReload(manual = true)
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
        CompositionLocalProvider(
            LocalSquareGridModeOverride provides effectiveSquareGridMode,
            LocalBrowseCoverAspectRatio provides plexCoverRatio,
        ) {
            var scanningMusic by remember(folderId) { mutableStateOf(false) }
            PullToRefreshBox(
                isRefreshing = if (showLibraryEpisodes) refreshingEpisodes else refreshing || loading || scanningMusic || scanningDiscs,
                onRefresh = {
                    refreshing = true
                    requestForceReload(manual = true)
                },
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .browseSearchClearFocusOnInteract(search)
                    .then(scrollToTop.fadeModifier()),
            ) {
                when {
                    musicView == null && (!scannedDiscs.ready || loading && (entries.isEmpty() || listedDir != relativeDir)) -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularWavyProgressIndicator()
                        }
                    }
                    musicView == null && videoLibrary == null && error != null && displayEntries.isEmpty() -> {
                        BrowseEmptyHint(string(R.string.webdav_listing_error, error!!))
                    }
                    musicView == null && videoLibrary == null && displayEntries.isEmpty() && searchHits.isEmpty() && !searching -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    musicView == null && videoLibrary == null && discs.isEmpty() && comics.isEmpty() && filteredEntries.isEmpty() && searchHits.isEmpty() && !searching &&
                        search.submittedKeyword.isEmpty() -> {
                        BrowseEmptyHint(stringResource(R.string.folder_empty))
                    }
                    else -> {
                        val dirKey = listedDir ?: relativeDir
                        val scrollDir = recentAlbumDir ?: dirKey
                        val allowRemoteThumbs = listingSessionCurrent
                        val allowPlexPosters = source?.isVideoServer == true && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
                            LocalNetworkPermission.isGranted(context)

                        // Server posters resolve by server ID even when the listing came from disk.
                        fun canFetchCover(cover: BrowseCover?): Boolean = if (source?.isVideoServer == true && cover is BrowseCover.WebDav &&
                            cover.remoteRelativeFile.endsWith("/$POSTER")
                        ) {
                            allowPlexPosters
                        } else {
                            allowRemoteThumbs
                        }

                        val favoritesOnTop by Settings.browseFavoritesOnTop.collectAsState()
                        val virtualGalleryOnTop by Settings.browseVirtualGalleryOnTop.collectAsState()
                        val sectionSort = when {
                            showLibraryEpisodes -> episodeSort
                            videoLibrary != null -> librarySort
                            else -> null
                        }
                        val browseSortMode = sectionSort?.mode ?: folderOrder.mode
                        val browseSortAscending = sectionSort?.ascending ?: folderOrder.ascending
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
                        val gallerySort = rememberFolderOrder(
                            folderId,
                            gallery = true,
                            preview = filterPreview.sort,
                            server = source?.isVideoServer == true,
                            serverLibraryOrder = libraryFolderOrder,
                        )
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
                        val baseVideos = if (showLibraryEpisodes) {
                            libraryVideoQueue
                        } else {
                            sections.videos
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
                        }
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
                        val mediaServerRoot = serverRoot || (plexRoot && navidromeSource)
                        val lastOpened = rememberLastOpened(server = plexSource).let {
                            if (mediaServerRoot && it == LastOpenedMode.Top) LastOpenedMode.Off else it
                        }
                        val browseRecentOpen = lastOpened == LastOpenedMode.Recents
                        val browseRecentExpanded by Settings.browseRecentExpanded.collectAsState()
                        val browseRecentStrip by Settings.browseRecentStrip.collectAsState()
                        val (recentPreviewExpanded, setRecentPreviewExpanded) = rememberRecentStripExpanded(
                            BrowseSession.webDavListingKey(sourceId, dirKey),
                            browseRecentExpanded,
                        )
                        val recentGridColumns = GalleryGridDefaults.columnCount()
                        val recentListColumns = GalleryGridDefaults.listColumnCount()
                        val baseHistoryTimes = if (lastOpened == LastOpenedMode.Off) {
                            null
                        } else {
                            rememberHistoryTimeByGid(
                                includeMusic = (musicView != null || lastOpened == LastOpenedMode.Top) &&
                                    baseFiles.any { com.hippo.ehviewer.ui.music.isMusic(it.name) },
                            )
                        }
                        val libraryPath = segments.firstOrNull()
                        val trackLibraryVideoTimes = lastOpened != LastOpenedMode.Off && libraryType == MediaLibrary.TV && libraryPath?.let(::serverLibraryIdentity) != null
                        val libraryVideoTimesKey = remember(sourceId, libraryPath, showHiddenFiles, trackLibraryVideoTimes) {
                            if (trackLibraryVideoTimes) "$sourceId|$libraryPath|$showHiddenFiles" else null
                        }
                        val libraryVideoTimes = if (libraryVideoTimesKey != null) {
                            remember(libraryVideoTimesKey) {
                                val prefix = requireNotNull(ServerLocation.parse(requireNotNull(libraryPath))).segment("")
                                EhDB.sourceVideoHistory(sourceId, 500, includeHidden = showHiddenFiles, libraryPrefix = prefix)
                                    .map { rows ->
                                        buildMap {
                                            for (row in rows) {
                                                var parent = LocalHistory.webDavHistoryPath(sourceId, row.uploader).orEmpty().substringBeforeLast('/', "")
                                                while (parent.isNotEmpty()) {
                                                    val gid = stableGalleryId(sourceId, "webdav-browse:$parent")
                                                    if (row.time > (get(gid) ?: 0L)) put(gid, row.time)
                                                    parent = parent.substringBeforeLast('/', "")
                                                }
                                            }
                                        }.also { tvLibraryVideoTimesCache[libraryVideoTimesKey] = it }
                                    }
                                    .flowOn(kotlinx.coroutines.Dispatchers.IO)
                            }.collectAsState(initial = tvLibraryVideoTimesCache[libraryVideoTimesKey]).value
                        } else {
                            null
                        }
                        val historyTimeByGid = remember(baseHistoryTimes, libraryVideoTimes) {
                            baseHistoryTimes?.let { times ->
                                if (libraryVideoTimes.isNullOrEmpty()) {
                                    times
                                } else {
                                    buildMap(times.size + libraryVideoTimes.size) {
                                        putAll(times)
                                        for ((gid, time) in libraryVideoTimes) {
                                            if (time > (get(gid) ?: 0L)) put(gid, time)
                                        }
                                    }
                                }
                            }
                        }
                        val sharedRecentDir = recentAlbumDir ?: dirKey
                        val sharedRecentCandidates = when {
                            recentAlbumDir != null -> remember(recentAlbums, sharedRecentDir, manualHiddenKeys, showHiddenFiles) {
                                recentAlbums.withManualHidden(BrowseFolderId.webDav(sourceId, sharedRecentDir), manualHiddenKeys)
                                    .filter { showHiddenFiles || !it.isHidden }
                            }
                            videoLibrary != null -> remember(displayEntries, folderId, manualHiddenKeys, showHiddenFiles, videoLibrary) {
                                val kind = if (videoLibrary == MediaLibrary.TV) PlexKind.Show else PlexKind.Movie
                                displayEntries.withManualHidden(folderId, manualHiddenKeys)
                                    .filter { it.plexKind == kind && (showHiddenFiles || !it.isHidden) }
                            }
                            else -> null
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
                            plexSource,
                            mediaServerRoot,
                        ) {
                            val tvSectionSize = if (plexSource) {
                                val seasons = baseDirs.count { it.plexKind == PlexKind.Season }
                                val series = baseDirs.count { it.plexKind == PlexKind.Show }
                                seasons.takeIf { it > 0 } ?: series.takeIf { it > 0 }
                            } else {
                                null
                            }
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
                                    remoteBrowseHistoryGids(it, sourceId, dirKey, smb = false)
                                },
                                nameOf = { it.name },
                                createdAt = ::remoteCreationTime,
                                minRecentEntries = when {
                                    mediaServerRoot -> SERVER_ROOT_RECENT_MIN_SIZE
                                    plexSource -> SERVER_RECENT_MIN_SIZE
                                    else -> 0
                                },
                                recentSectionSize = when {
                                    mediaServerRoot -> baseDirs.size
                                    tvSectionSize != null -> tvSectionSize
                                    plexSource -> baseDirs.size + baseVideos.size + baseFiles.size + baseGalleries.size + baseDocuments.size
                                    else -> null
                                },
                            )
                        }
                        val recentEntries = if (sharedRecentCandidates == null) {
                            recency.recent
                        } else {
                            remember(lastOpened, sharedRecentCandidates, historyTimeByGid, sharedRecentDir) {
                                browseRecency(
                                    lastOpened,
                                    sharedRecentCandidates,
                                    historyTimeByGid.orEmpty(),
                                    gidsOf = { remoteBrowseHistoryGids(it, sourceId, sharedRecentDir, smb = false) },
                                    nameOf = { it.name },
                                    minRecentEntries = SERVER_RECENT_MIN_SIZE,
                                    recentSectionSize = sharedRecentCandidates.size,
                                ).recent
                            }
                        }
                        val sortByServerPlayback = browseSortMode == BrowseSortMode.LastPlayed
                        val dirs = if (serverRoot) {
                            baseDirs.sortedBy { entry ->
                                when (entry.library) {
                                    MediaLibrary.TV -> 0
                                    MediaLibrary.Movie -> 1
                                    MediaLibrary.Music -> 2
                                    MediaLibrary.Video -> 3
                                    MediaLibrary.Photo -> 4
                                    MediaLibrary.Book -> 5
                                    null -> 6
                                }
                            }
                        } else if (sortByServerPlayback) {
                            baseDirs
                        } else {
                            val sorted = baseDirs.groupBy { it.folderSection }.mapValues { (_, rows) -> recency.order(rows).iterator() }
                            baseDirs.map { sorted.getValue(it.folderSection).next() }
                        }
                        val galleries = recency.order(baseGalleries)
                        val videos = if (showLibraryEpisodes || sortByServerPlayback) baseVideos else recency.order(baseVideos, baseVideos.size + discs.size)
                        val documents = recency.order(baseDocuments)
                        val folderSections = dirs.groupBy { it.folderSection }
                        val music = rememberMusicFolder(
                            lastOpened = recency.times,
                            tagSort = folderOrder.tag,
                            onScanning = { scanningMusic = it },
                            folderKey = com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey("webdav", sourceId, relativeDir),
                            files = baseFiles.filter { scannedDiscs.allowMusic(it) },
                            fileListing = plainCloudListing || effectiveContentMode == BrowseContentMode.Folder,
                            musicMode = effectiveContentMode == BrowseContentMode.Music,
                            group = !plainCloudListing && musicView != ServerMusicView.Tracks && (autoMode || effectiveContentMode == BrowseContentMode.Music) && !folderSelect.selecting,
                            promotion = { it.promotedMusic },
                            covers = (if (autoMode || effectiveContentMode == BrowseContentMode.Music) displayEntries.withManualHidden(folderId, manualHiddenKeys).filter { !it.isHidden } else filteredEntries).filterIsInstance<BrowseEntryRemote.RegularFile>(),
                            enabled = allowRemoteThumbs,
                            name = { it.name },
                            source = { imageCoverFor(it) },
                            size = { it.size },
                            indexedTags = { it.caption?.musicTags() },
                            trackCover = { file ->
                                if (file.caption?.music != null && file.caption.poster) {
                                    browserWebDavCover(file.caption.artworkPath ?: HistoryThumbKey.plexPosterPath(dirRelative(file.fileName)))
                                } else {
                                    null
                                }
                            },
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
                            folderSelect.sectionKeys = folderSections.mapValues { (_, rows) -> rows.map { webDavKey("d:${it.relativeName}") } } + mapOf(
                                BrowseFolderSection.Galleries to galleries.map { remoteSelectId(it) },
                                BrowseFolderSection.Music to musicFiles.map { webDavKey("f:${it.fileName}") },
                                BrowseFolderSection.Playlists to music.playlists.map { webDavKey("f:${it.fileName}") },
                                BrowseFolderSection.Videos to videos.map { webDavKey("v:${it.fileName}") },
                                BrowseFolderSection.Documents to documents.map { remoteSelectId(it) },
                                BrowseFolderSection.Files to visibleFiles.map { webDavKey("f:${it.fileName}") },
                                BrowseFolderSection.Recent to recentEntries.map { remoteSelectId(it) },
                                BrowseFolderSection.Search to searchHits.map { remoteSelectId(it) },
                            )
                            folderSelect.sectionSelect = folderSections.mapValues { (_, rows) -> { picksFor(rows) } } + mapOf(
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
                            BrowseSession.webDavListingKey(sourceId, dirKey),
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
                            return BrowseCover.WebDavZipMember(sourceId, parts.first, parts.second)
                        }
                        fun coverFor(entry: BrowseEntryRemote.FolderGallery): BrowseCover? {
                            zipMemberCover(entry.relativeName, entry.coverFileName)?.let { return it }
                            val fileName = entry.coverFileName ?: return null
                            val remote = if (entry.relativeName.isEmpty()) {
                                WebDavGateway.joinRelative(relativeDir, fileName)
                            } else {
                                WebDavGateway.joinRelative(
                                    WebDavGateway.joinRelative(relativeDir, entry.relativeName),
                                    fileName,
                                )
                            }
                            val thumbRemote = if (source?.isVideoServer == true && !remote.endsWith("/$POSTER") && isImageFileName(fileName.substringAfterLast('/'))) {
                                "$remote/$POSTER"
                            } else {
                                remote
                            }
                            return browserWebDavCover(thumbRemote)
                        }
                        fun dirCoverFor(dir: BrowseEntryRemote.Directory): BrowseCover? {
                            dir.caption?.artworkPath?.let { return browserWebDavCover(it) }
                            val fileName = dir.coverFileName ?: return null
                            val leaf = fileName.substringAfterLast('/')
                            val remote = WebDavGateway.joinRelative(
                                WebDavGateway.joinRelative(relativeDir, dir.relativeName),
                                fileName,
                            )
                            if (isArchiveFileName(leaf) || isMobiContainerFileName(leaf)) {
                                return BrowseCover.WebDavArchive(sourceId, remote, source)
                            }
                            if (isVideoFileName(leaf)) {
                                if (zipMemberCover(dir.relativeName, fileName) != null) return null
                                return browserWebDavCover(remote)
                            }
                            zipMemberCover(dir.relativeName, fileName)?.let { return it }
                            val thumbRemote = if (source?.isVideoServer == true && !remote.endsWith("/$POSTER") && isImageFileName(leaf)) {
                                "$remote/$POSTER"
                            } else {
                                remote
                            }
                            return browserWebDavCover(thumbRemote)
                        }
                        fun catalogCoverFor(relativeFile: String): BrowseCover = browserWebDavCover(
                            if (source?.isMediaServer == true) {
                                HistoryThumbKey.plexPosterPath(relativeFile)
                            } else {
                                WebDavGateway.joinRelative(relativeFile, OPDS_COVER)
                            },
                        )

                        fun archiveCoverFor(entry: BrowseEntryRemote.ArchiveGallery): BrowseCover? {
                            // ZIP/TAR/EPUB stream + solid RAR/7z + documents.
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
                            return if (entry.caption?.poster == true) catalogCoverFor(remote) else BrowseCover.WebDavArchive(sourceId, remote, source)
                        }
                        fun browseEntryKey(entry: BrowseEntryRemote): String = when (entry) {
                            is BrowseEntryRemote.Directory -> "d-${entry.relativeName}"
                            is BrowseEntryRemote.FolderGallery -> "g-${entry.relativeName}"
                            is BrowseEntryRemote.ArchiveGallery ->
                                "a-${entry.parentRelativeName}/${entry.fileName}"
                            is BrowseEntryRemote.VideoFile -> "v-${entry.fileName}"
                            is BrowseEntryRemote.RegularFile -> "f-${entry.fileName}"
                        }
                        val musicPlayer = LocalMusicPlayer.current
                        val artistActions by Settings.libraryArtistOpenActions.collectAsState { ArtistOpenActions.fromPref(it) }
                        fun openDirectory(entry: BrowseEntryRemote.Directory, fromSearch: Boolean, hold: Boolean = false) {
                            val server = source
                            if (entry.relativeName.startsWith("@playlist-") && server?.isMediaServer == true) {
                                if (hold) {
                                    enterDir(entry.relativeName, fromSearch = fromSearch)
                                } else {
                                    val path = dirRelative(entry.relativeName)
                                    musicPlayer.playServerSection(shuffle = false) { serverPlaylistQueue(server, listOf(path)) }
                                }
                            } else if (entry.caption?.musicArtist == true && server?.isMediaServer == true) {
                                val action = if (hold) artistActions.hold else artistActions.tap
                                when (action) {
                                    ArtistAction.Artist -> enterDir(entry.relativeName, fromSearch = fromSearch)
                                    ArtistAction.Play, ArtistAction.Shuffle -> musicPlayer.playServerSection(action == ArtistAction.Shuffle) {
                                        serverArtistQueue(server, dirRelative(entry.relativeName))
                                    }
                                }
                            } else if (hold) {
                                saveRemoteFolderToPaths(entry.relativeName, pressedFolder = entry)
                            } else {
                                enterDir(entry.relativeName, fromSearch = fromSearch)
                            }
                        }

                        @Composable
                        fun albumPreviewTracks(entry: BrowseEntryRemote.Directory, path: String, cover: BrowseCover?): List<MusicTrack> = if (entry.caption?.trackCount == null && allowRemoteThumbs) {
                            rememberServerAlbum(source, path, cover, albumRevision)
                        } else {
                            emptyList()
                        }

                        fun albumActions(
                            entry: BrowseEntryRemote.Directory,
                            path: String,
                            cover: BrowseCover?,
                            previewTracks: List<MusicTrack>,
                            base: BrowseOverflowActions,
                        ): BrowseOverflowActions {
                            val load: suspend () -> List<MusicTrack> = {
                                previewTracks.ifEmpty { source?.let { loadServerAlbum(it, path, cover) }.orEmpty() }
                            }
                            fun open(mode: MusicOpenMode?) {
                                albumScope.launch {
                                    val tracks = try {
                                        load()
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        Toast.makeText(context, com.hippo.ehviewer.R.string.music_load_failed, Toast.LENGTH_SHORT).show()
                                        return@launch
                                    }
                                    if (tracks.isEmpty()) {
                                        Toast.makeText(context, com.hippo.ehviewer.R.string.music_empty_folder, Toast.LENGTH_SHORT).show()
                                    } else {
                                        when (mode) {
                                            null -> musicAlbum = MusicAlbum(entry.name, tracks)
                                            MusicOpenMode.PlayAlbum -> musicPlayer.playFromBrowser(tracks, 0, resumeAlbum = true, browser = music)
                                            else -> musicPlayer.appendTracks(tracks, browser = music)
                                        }
                                    }
                                }
                            }
                            return base.copy(
                                onPlay = { open(MusicOpenMode.PlayAlbum) },
                                playlistSource = PlaylistSource(load),
                                onPreviewTracks = { open(null) },
                                onFavorite = { musicPlayer.addFavorite(load) },
                                onAddAlbum = { open(MusicOpenMode.AddAlbum) },
                            )
                        }

                        @Composable
                        fun ServerAlbumCell(
                            entry: BrowseEntryRemote.Directory,
                            cover: BrowseCover?,
                            tracks: List<MusicTrack>,
                            actions: BrowseOverflowActions,
                            grid: Boolean,
                            modifier: Modifier,
                        ) {
                            val firstTrack = tracks.firstOrNull()
                            val tags = firstTrack?.indexedTags
                            val artworkCover = cover ?: firstTrack?.cover
                            val artist = entry.caption?.relations?.artistName.orEmpty().ifBlank {
                                tags?.albumArtist.orEmpty().ifBlank { tags?.artist.orEmpty() }
                            }
                            val count = entry.caption?.trackCount ?: tracks.size.takeIf { it > 0 }
                            val tap = {
                                (if (musicPlayer.openMode == MusicOpenMode.PlayAlbum) actions.onPlay else actions.onAddAlbum)?.invoke()
                                Unit
                            }
                            val artwork: @Composable (Modifier) -> Unit = {
                                BrowseCoverThumb(
                                    artworkCover,
                                    it,
                                    decodeSizePx = if (grid) GalleryGridDefaults.gridDecodePx() else null,
                                    retryKey = refreshToken,
                                    allowRemoteFetch = canFetchCover(artworkCover),
                                    placeholderIcon = Icons.Default.MusicNote,
                                )
                            }
                            if (grid) {
                                BrowseFileGridItem(
                                    entry.name,
                                    tap,
                                    modifier,
                                    onLongClick = actions.onPreviewTracks,
                                    overflow = actions,
                                    onCaptionLongClick = actions.selectKey?.let { { FolderSelectHost.current?.enter(actions.toPick()) } },
                                    musicDetails = artist,
                                    artwork = {
                                        Box(Modifier.fillMaxSize()) {
                                            artwork(Modifier.fillMaxSize())
                                            if (count != null) GridCountBadge(count.toString(), Modifier.align(Alignment.TopEnd))
                                        }
                                    },
                                )
                            } else {
                                BrowseFileRow(
                                    entry.name, tap, modifier,
                                    onLongClick = actions.onPreviewTracks,
                                    overflow = actions,
                                    typeLabel = stringResource(com.hippo.ehviewer.R.string.music_sort_album),
                                    showFileName = false,
                                    musicDetails = listOfNotNull(
                                        artist.takeIf { it.isNotBlank() },
                                        count?.let { stringResource(com.hippo.ehviewer.R.string.music_tracks, it) },
                                    ).joinToString(" · "),
                                    artwork = artwork,
                                )
                            }
                        }

                        val renderEntry: @Composable (BrowseEntryRemote, Boolean, Boolean, Modifier) -> Unit = { entry, grid, fromSearch, baseModifier ->
                            val itemMod = baseModifier.hiddenBadge(entry.isHidden, grid)
                            val cover = when (entry) {
                                is BrowseEntryRemote.Directory -> dirCoverFor(entry)
                                is BrowseEntryRemote.VideoFile -> entry.caption?.takeIf { it.poster }?.let {
                                    browserWebDavCover(HistoryThumbKey.plexPosterPath(dirRelative(entry.fileName)))
                                }
                                else -> null
                            }
                            val artist = (entry as? BrowseEntryRemote.Directory)?.takeIf { it.caption?.musicArtist == true }
                            val artistCounts = artist?.let {
                                rememberServerArtistCounts(source, dirRelative(it.relativeName), it.caption, allowRemoteThumbs, albumRevision)
                            }
                            when (entry) {
                                is BrowseEntryRemote.Directory -> if (entry.caption?.musicAlbum == true && !folderSelect.selecting) {
                                    val path = dirRelative(entry.relativeName)
                                    val tracks = albumPreviewTracks(entry, path, cover)
                                    val actions = albumActions(
                                        entry,
                                        path,
                                        cover,
                                        tracks,
                                        dirOverflow(entry.relativeName, entry.coverFileName, entry.virtual, entry.size, entry.lastModifiedMs, entry.caption.relations),
                                    )
                                    ServerAlbumCell(entry, cover, tracks, actions, grid, itemMod)
                                } else if (entry.plexKind == PlexKind.Season) {
                                    val play = { playPlexSeason(entry.relativeName) }
                                    val browse = { enterDir(entry.relativeName, fromSearch = fromSearch) }
                                    val actions = dirOverflow(entry.relativeName, entry.coverFileName).copy(
                                        kind = BrowseOverflowKind.Video,
                                        onPlay = play,
                                        onOpenFolder = browse,
                                    )
                                    if (grid) {
                                        BrowseVideoGridItem(
                                            entry.name,
                                            play,
                                            itemMod,
                                            onLongClick = browse,
                                            onCaptionClick = browse,
                                            overflow = actions,
                                            folderCover = cover,
                                            allowRemoteFetch = canFetchCover(cover),
                                            thumbRetryKey = refreshToken,
                                        ) { MusicCoverBadge(disc = false) }
                                    } else {
                                        BrowseVideoRow(
                                            entry.name,
                                            play,
                                            itemMod,
                                            onLongClick = browse,
                                            onCaptionClick = browse,
                                            overflow = actions,
                                            folderCover = cover,
                                            allowRemoteFetch = canFetchCover(cover),
                                            thumbRetryKey = refreshToken,
                                            plexMetadata = entry.plexMetadata,
                                            typeLabel = stringResource(R.string.plex_seasons),
                                            lastModifiedMs = entry.lastModifiedMs,
                                        )
                                    }
                                } else if (entry.relativeName in comics) {
                                    ComicCell(
                                        comics.getValue(entry.relativeName),
                                        grid,
                                        itemMod,
                                        cover,
                                        entry.lastModifiedMs,
                                        dirOverflow(entry.relativeName, entry.coverFileName, entry.virtual, entry.size, entry.lastModifiedMs, entry.caption?.relations),
                                    ) { enterDir(entry.relativeName, fromSearch = fromSearch) }
                                } else if (grid) {
                                    BrowseDirectoryGridItem(
                                        modifier = itemMod,
                                        captionBelow = entry.folderSection != BrowseFolderSection.Directories || entry.relativeName.startsWith("@playlist-"),
                                        musicDetails = entry.caption?.details,
                                        itemCount = artistCounts?.albums ?: artistCounts?.tracks,
                                        folderIcon = when {
                                            entry.relativeName.startsWith("@playlist-") -> Icons.Default.MusicNote
                                            source?.isCatalog == true || plainCloudListing -> entry.library.folderIcon()
                                            else -> lockedFolderIcon(BrowseFolderId.webDav(sourceId, dirRelative(entry.relativeName)))
                                        },
                                        name = entry.name,
                                        onClick = { openDirectory(entry, fromSearch) },
                                        onLongClick = { openDirectory(entry, fromSearch, hold = true) },
                                        showFavoriteStar = isDirFavorite(entry.relativeName),
                                        cover = cover,
                                        showFolderThumb = artist != null || browseFolderThumbs || entry.relativeName.startsWith("@playlist-"),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = canFetchCover(cover),
                                        overflow = dirOverflow(
                                            entry.relativeName,
                                            entry.coverFileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                            entry.caption?.relations,
                                        ),
                                    )
                                } else {
                                    BrowseDirectoryRow(
                                        modifier = itemMod,
                                        folderIcon = when {
                                            entry.relativeName.startsWith("@playlist-") -> Icons.Default.MusicNote
                                            source?.isCatalog == true || plainCloudListing -> entry.library.folderIcon()
                                            else -> lockedFolderIcon(BrowseFolderId.webDav(sourceId, dirRelative(entry.relativeName)))
                                        },
                                        name = entry.name,
                                        onClick = { openDirectory(entry, fromSearch) },
                                        onLongClick = { openDirectory(entry, fromSearch, hold = true) },
                                        cover = cover,
                                        showFolderThumb = artist != null || browseFolderThumbs || entry.relativeName.startsWith("@playlist-"),
                                        thumbRetryKey = refreshToken,
                                        allowRemoteFetch = canFetchCover(cover),
                                        musicDetails = artistCounts?.albums?.let { stringResource(com.hippo.ehviewer.R.string.music_album_count, it) },
                                        plexMetadata = entry.plexMetadata,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        sizeBytes = entry.size,
                                        typeLabel = when (entry.folderSection) {
                                            BrowseFolderSection.Series -> stringResource(R.string.plex_shows)
                                            BrowseFolderSection.Artists -> stringResource(ServerMusicView.Artists.label)
                                            BrowseFolderSection.Albums -> stringResource(ServerMusicView.Albums.label)
                                            else -> browseZipAsDirTypeLabel(entry.relativeName, entry.name) ?: "Dir"
                                        },
                                        overflow = dirOverflow(
                                            entry.relativeName,
                                            entry.coverFileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                            entry.caption?.relations,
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
                                    val dateLabel = if (browseSortMode == BrowseSortMode.Date) {
                                        com.hippo.ehviewer.ui.main.browseListDateLabel(entry.lastModifiedMs).ifBlank { null }
                                    } else {
                                        null
                                    }
                                    BrowseVideoGridItem(
                                        modifier = itemMod,
                                        name = entry.name,
                                        folderCover = cover,
                                        thumbnailSource = VideoThumbnailSource.WebDav(
                                            sourceId = sourceId,
                                            remoteRelativeFile = joinRemoteArchivePath(
                                                relativeDir,
                                                "",
                                                entry.fileName,
                                            ),
                                            knownSizeBytes = entry.size,
                                        ),
                                        allowRemoteFetch = canFetchCover(cover),
                                        thumbRetryKey = refreshToken,
                                        dateLabel = dateLabel,
                                        onClick = { openVideoPrimary(entry.fileName) },
                                        onLongClick = if (source?.isVideoServer == true) {
                                            null
                                        } else {
                                            { openVideoSecondary(entry.fileName) }
                                        },
                                        overflow = videoOverflow(
                                            entry.fileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                            entry.caption?.relations,
                                        ),
                                    )
                                } else {
                                    BrowseVideoRow(
                                        modifier = itemMod,
                                        name = entry.name,
                                        folderCover = cover,
                                        thumbnailSource = VideoThumbnailSource.WebDav(
                                            sourceId = sourceId,
                                            remoteRelativeFile = joinRemoteArchivePath(
                                                relativeDir,
                                                "",
                                                entry.fileName,
                                            ),
                                            knownSizeBytes = entry.size,
                                        ),
                                        allowRemoteFetch = canFetchCover(cover),
                                        thumbRetryKey = refreshToken,
                                        onClick = { openVideoPrimary(entry.fileName) },
                                        onLongClick = if (source?.isVideoServer == true) {
                                            null
                                        } else {
                                            { openVideoSecondary(entry.fileName) }
                                        },
                                        fileName = if (plexRoot && plexSource) entry.name else entry.fileName.serverDisplayPath(),
                                        sizeBytes = entry.size,
                                        plexMetadata = entry.plexMetadata,
                                        lastModifiedMs = entry.lastModifiedMs,
                                        overflow = videoOverflow(
                                            entry.fileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                            entry.caption?.relations,
                                        ),
                                    )
                                }
                                is BrowseEntryRemote.RegularFile -> {
                                    val browseIso: (() -> Unit)? = if (entry.name.endsWith(".iso", true)) {
                                        { openedDisc = DiscBrowser(InternalVideoSource.WebDav(sourceId, joinRemoteArchivePath(relativeDir, "", entry.fileName))) }
                                    } else {
                                        null
                                    }
                                    val isImage = isImageFileName(
                                        entry.fileName.substringAfterLast('/'),
                                    )
                                    val catalogCover = if (entry.caption?.poster == true) catalogCoverFor(dirRelative(entry.fileName)) else null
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
                                            overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations),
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
                                                onLongClick = if (source?.isVideoServer == true) {
                                                    { openFolderImage(entry) }
                                                } else {
                                                    browseIso ?: { openExternalFile(entry.fileName) }
                                                },
                                                overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations),
                                            )
                                        } else {
                                            BrowseFileGridItem(
                                                modifier = itemMod,
                                                name = entry.name,
                                                artwork = catalogCover?.let { cover ->
                                                    {
                                                        BrowseCoverThumb(
                                                            cover,
                                                            modifier = Modifier.fillMaxSize(),
                                                            retryKey = refreshToken,
                                                            allowRemoteFetch = allowRemoteThumbs,
                                                        )
                                                    }
                                                },
                                                onClick = { openListedFile(entry.fileName) },
                                                onLongClick = browseIso ?: { openExternalFile(entry.fileName) },
                                                overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations),
                                            )
                                        }
                                    } else {
                                        BrowseFileRow(
                                            modifier = itemMod,
                                            name = entry.name,
                                            cover = if (isImage) imageCoverFor(entry) else catalogCover,
                                            showPhotoThumb = isImage || catalogCover != null,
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
                                            fileName = entry.fileName.serverDisplayPath(),
                                            sizeBytes = entry.size,
                                            lastModifiedMs = entry.lastModifiedMs,
                                            overflow = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations),
                                        )
                                    }
                                }
                            }
                        }
                        val renderBrowseRow = withMetadataCaptions<BrowseEntryRemote>(folderId) { entry, grid, fromSearch, modifier ->
                            if (entry.plexKind == PlexKind.Episode) {
                                CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                    renderEntry(entry, grid, fromSearch, modifier)
                                }
                            } else {
                                renderEntry(entry, grid, fromSearch, modifier)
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
                            browseItems(searchHits, key = { "s-${browseEntryKey(it)}" }) { entry ->
                                renderBrowseRow(entry, grid, true, Modifier.thenIf(animateItems) { animateItem() })
                            }
                        }

                        val serverLimit = browseRecentPreviewLimit(useGrid, recentGridColumns, recentListColumns)
                        val serverRecent = if (plexSource && !photoLibrary && browseRecentOpen) {
                            rememberLibraryStrip("dav-recent-$sourceId-$sharedRecentDir", browseRecentExpanded, recentEntries.size, serverLimit)
                        } else {
                            null
                        }
                        val playedAlbums = navidromeRootAlbums[NavidromeAlbumFeed.Recent].orEmpty()
                        val newAlbums = navidromeRootAlbums[NavidromeAlbumFeed.Newest].orEmpty()
                        val watchingCount = if (navidromeSource) playedAlbums.size else watchingRows.size
                        val addedCount = if (navidromeSource) newAlbums.size else addedRows.size
                        val watching = if (!plexRoot || watchingCount == 0) null else rememberLibraryStrip("watching-$sourceId", browseRecentExpanded, watchingCount, serverLimit)
                        val newlyAdded = if (!plexRoot || addedCount == 0) null else rememberLibraryStrip("added-$sourceId", browseRecentExpanded, addedCount, serverLimit)
                        val previewsEnabled = !search.active && !folderSelect.selecting && !photoGrid && album == null && disc == null
                        val titleRecents = serverRecent?.takeUnless { it.empty }
                        scrollToTop.BindTitleTap(if (previewsEnabled && titleRecents != null) titleRecents::toggle else null)
                        val recentsToggle = if (previewsEnabled && titleRecents != null) {
                            Modifier.clickable(interactionSource = null, indication = null, role = Role.Button, onClick = titleRecents::toggle)
                                .padding(top = if (titleRecents.visibleCount > 0) 6.dp else 0.dp)
                        } else {
                            Modifier
                        }
                        previewBack.Bind(
                            enabled = previewsEnabled,
                            recentExpanded = serverRecent?.canCollapse ?: (
                                browseRecentOpen && recentPreviewExpanded && BrowseFolderSection.Recent !in collapsedSections &&
                                    recentEntries.size > browseRecentPreviewLimit(useGrid, recentGridColumns, recentListColumns)
                                ),
                            setRecentExpanded = { if (serverRecent != null) serverRecent.collapse() else setRecentPreviewExpanded(it) },
                            watching = watching,
                            added = newlyAdded,
                        )
                        val musicSource = source?.takeIf { it.isMediaServer && libraryType == MediaLibrary.Music }
                        val albumRows = folderSections[BrowseFolderSection.Albums]
                        fun playServerMusic(view: ServerMusicView, shuffle: Boolean) {
                            val server = musicSource ?: return
                            val library = segments.firstOrNull() ?: return
                            val byAlbum = view != ServerMusicView.Tracks
                            val albums = if (byAlbum) albumRows?.map { dirRelative(it.relativeName) } else null
                            val paths = folderSections[BrowseFolderSection.Directories].orEmpty().map { dirRelative(it.relativeName) }
                            musicPlayer.playServerSection(shuffle) {
                                when (view) {
                                    ServerMusicView.Genres -> serverGenreQueue(server, library, paths)
                                    ServerMusicView.Playlists -> serverPlaylistQueue(server, paths)
                                    else -> serverMusicQueue(server, library, albums, byAlbum)
                                }
                            }
                        }
                        fun LazyGridScope.videoFilters(grid: Boolean) {
                            if (videoLibrary == null || folderSelect.selecting || search.keyword.isNotBlank() || searchHits.isNotEmpty()) return
                            val choices = if (videoLibrary == MediaLibrary.TV) {
                                listOf(ServerVideoFilter.Series, ServerVideoFilter.Episodes, ServerVideoFilter.Categories)
                            } else {
                                listOf(ServerVideoFilter.Movies, ServerVideoFilter.Categories)
                            }
                            item(key = "library-video-filters", span = { GridItemSpan(maxLineSpan) }) {
                                BrowseFilterButtons(
                                    choices = choices,
                                    active = activeVideoFilter,
                                    label = ServerVideoFilter::label,
                                    select = {
                                        navigationAt.longValue = SystemClock.elapsedRealtime()
                                        if (it == ServerVideoFilter.Episodes && showLibraryEpisodes) episodeTabRefresh++
                                        if (it == ServerVideoFilter.Categories && showLibraryCategories && expandedGenre != null) {
                                            expandedGenre = null
                                            scrollToTop.scroll()
                                        }
                                        videoFilter = it
                                    },
                                    modifier = recentsToggle.then(if (grid) Modifier else Modifier.padding(horizontal = GalleryGridDefaults.margin())),
                                ) {
                                    ServerLibrarySortButton(
                                        sort = if (showLibraryEpisodes) episodeSort else librarySort,
                                        onSort = if (showLibraryEpisodes) setEpisodeSort else setLibrarySort,
                                    )
                                }
                            }
                            if (showLibraryEpisodes && libraryEpisodes == null && libraryEpisodeError == null) {
                                item(key = "library-episodes-loading", span = { GridItemSpan(maxLineSpan) }) {
                                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                        CircularWavyProgressIndicator()
                                    }
                                }
                            } else if (filteredEntries.isEmpty()) {
                                item(key = "library-video-empty", span = { GridItemSpan(maxLineSpan) }) {
                                    val failure = if (showLibraryEpisodes) libraryEpisodeError else error
                                    BrowseEmptyHint(failure?.let { string(R.string.webdav_listing_error, it) } ?: stringResource(R.string.folder_empty))
                                }
                            }
                        }

                        fun LazyGridScope.musicFilters(grid: Boolean) {
                            val view = musicView ?: return
                            if (folderSelect.selecting || search.keyword.isNotBlank() || searchHits.isNotEmpty()) return
                            item(key = "music-filters", span = { GridItemSpan(maxLineSpan) }) {
                                BrowseFilterButtons(
                                    choices = musicSource?.musicViews().orEmpty(),
                                    active = view,
                                    label = ServerMusicView::label,
                                    select = ::selectMusicView,
                                    modifier = recentsToggle.then(if (grid) Modifier else Modifier.padding(horizontal = GalleryGridDefaults.margin())),
                                ) {
                                    MusicPlaybackButtons(Modifier.size(40.dp), filteredEntries.isNotEmpty() && listedDir == relativeDir) { shuffle ->
                                        playServerMusic(view, shuffle)
                                    }
                                }
                            }
                            if (filteredEntries.isEmpty()) {
                                item(key = "music-empty", span = { GridItemSpan(maxLineSpan) }) {
                                    if (loading) {
                                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                            CircularWavyProgressIndicator()
                                        }
                                    } else {
                                        BrowseEmptyHint(error?.let { string(R.string.webdav_listing_error, it) } ?: stringResource(R.string.folder_empty))
                                    }
                                }
                            }
                        }

                        @Composable
                        fun ServerPreviewCard(
                            info: BaseGalleryInfo,
                            cover: BrowseCover?,
                            placeholderIcon: ImageVector,
                            actions: BrowseOverflowActions,
                            onClick: () -> Unit,
                            grid: Boolean,
                            modifier: Modifier,
                            photoGridThumb: Boolean = false,
                            onOpenBundle: (() -> Unit)? = null,
                            itemCount: Int? = null,
                        ) {
                            val menu = remember { mutableStateOf(false) }
                            val openMenu = { menu.value = true }
                            val hold = onOpenBundle ?: openMenu
                            if (grid) {
                                HistorySquareGridItem(
                                    info, onClick, hold, showPages = false, showProgress = false, modifier = modifier,
                                    previewCover = { loaded ->
                                        BrowseCoverThumb(
                                            cover,
                                            Modifier.fillMaxSize(),
                                            decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                                            retryKey = refreshToken,
                                            allowRemoteFetch = canFetchCover(cover),
                                            photoGridThumb = photoGridThumb,
                                            placeholderIcon = placeholderIcon,
                                            loaded = loaded,
                                        )
                                    },
                                    overflow = actions,
                                    overflowExpanded = menu,
                                    placeholderIcon = placeholderIcon,
                                    onCaptionClick = onOpenBundle,
                                    itemCount = itemCount,
                                )
                            } else {
                                HistoryListItem(
                                    info, onClick, hold, showPages = false, showProgress = false, modifier = modifier,
                                    overflow = actions,
                                    catalogIcon = placeholderIcon,
                                    previewCover = {
                                        BrowseCoverThumb(
                                            cover,
                                            it,
                                            retryKey = refreshToken,
                                            allowRemoteFetch = canFetchCover(cover),
                                            photoGridThumb = photoGridThumb,
                                            placeholderIcon = placeholderIcon,
                                        )
                                    },
                                    overflowExpanded = menu,
                                    onCaptionClick = onOpenBundle,
                                    onCaptionLongClick = openMenu.takeIf { onOpenBundle != null },
                                )
                            }
                        }

                        @Composable
                        fun ServerVideoPreview(entry: BrowseEntryRemote.VideoFile, grid: Boolean, modifier: Modifier) {
                            val path = dirRelative(entry.fileName)
                            val season = entry.plexKind == PlexKind.Season
                            val open = { if (season) playPlexSeason(entry.fileName) else openVideoPrimary(entry.fileName) }
                            val info = remember(sourceId, path, entry.name, season) {
                                LocalHistory.webDavFileInfo(sourceId, path, entry.name, null, isVideo = true, plexSeason = season)
                            }
                            val cover = if (entry.caption?.poster == true) browserWebDavCover(HistoryThumbKey.plexPosterPath(path)) else null
                            val actions = videoOverflow(entry.fileName, entry.virtual, entry.size, entry.lastModifiedMs, entry.caption?.relations).let {
                                if (season) it.copy(onPlay = open, onOpenFolder = { enterDir(entry.fileName) }) else it
                            }
                            ServerPreviewCard(
                                info = info,
                                cover = cover,
                                placeholderIcon = Icons.Default.Movie,
                                actions = actions,
                                onClick = open,
                                grid = grid,
                                modifier = modifier,
                                onOpenBundle = actions.onOpenFolder.takeIf { season },
                            )
                        }

                        @Composable
                        fun ServerRecentPreview(entry: BrowseEntryRemote, grid: Boolean, modifier: Modifier, albumParent: String? = null) {
                            when (entry) {
                                is BrowseEntryRemote.VideoFile -> ServerVideoPreview(entry, grid, modifier)
                                is BrowseEntryRemote.Directory -> {
                                    val fromAlbumTab = albumParent != null || (recentAlbumDir != null && recentAlbumDir != relativeDir)
                                    val path = WebDavGateway.joinRelative(albumParent ?: sharedRecentDir, entry.relativeName)
                                    val openAlbumFolder = {
                                        val target = path.split('/')
                                        collectionTrail = collectionTrail + (segments to target)
                                        recordServerFolder(path, entry.name)
                                        switchSeries(target)
                                    }
                                    val albumCover = if (entry.caption?.artworkPath != null) {
                                        browserWebDavCover(entry.caption.artworkPath)
                                    } else if (fromAlbumTab) {
                                        entry.coverFileName?.let { browserWebDavCover(WebDavGateway.joinRelative(path, it)) }
                                    } else {
                                        dirCoverFor(entry)
                                    }
                                    val musicAlbumEntry = entry.caption?.musicAlbum == true
                                    val musicEntry = musicAlbumEntry || entry.caption?.musicArtist == true
                                    val albumTracks = if (musicAlbumEntry) albumPreviewTracks(entry, path, albumCover) else emptyList()
                                    val info = remember(sourceId, path, entry.name, musicEntry) {
                                        LocalHistory.webDavBrowseFolderInfo(
                                            sourceId,
                                            path,
                                            entry.name,
                                            category = if (musicEntry) HISTORY_FILE_CATEGORY_MUSIC else 3,
                                        )
                                    }
                                    val season = entry.plexKind == PlexKind.Season
                                    val cover = if (musicAlbumEntry || season || entry.relativeName in comics || browseFolderThumbs) {
                                        albumCover
                                    } else {
                                        null
                                    }
                                    val icon = when {
                                        musicEntry -> Icons.Default.MusicNote
                                        entry.plexKind == PlexKind.Show || season -> Icons.Default.Tv
                                        else -> entry.library.folderIcon()
                                    }
                                    val baseActions = if (fromAlbumTab) {
                                        BrowseOverflowActions(
                                            kind = BrowseOverflowKind.Common,
                                            onOpenFolder = openAlbumFolder,
                                            onUnsupported = ::notSupportedAction,
                                        )
                                            .forServerItem(path, entry.caption?.relations)
                                    } else {
                                        dirOverflow(
                                            entry.relativeName,
                                            entry.coverFileName,
                                            entry.virtual,
                                            entry.size,
                                            entry.lastModifiedMs,
                                            entry.caption?.relations,
                                        )
                                    }
                                    val (open, actions) = when {
                                        musicAlbumEntry -> {
                                            val actions = albumActions(entry, path, albumCover, albumTracks, baseActions)
                                            val play: () -> Unit = {
                                                if (musicPlayer.openMode == MusicOpenMode.PlayAlbum) actions.onPlay?.invoke() else actions.onAddAlbum?.invoke()
                                            }
                                            play to actions
                                        }
                                        season -> {
                                            val play = { playPlexSeason(entry.relativeName) }
                                            val browse = { enterDir(entry.relativeName, fromSearch = false) }
                                            play to baseActions.copy(
                                                kind = BrowseOverflowKind.Video,
                                                onPlay = play,
                                                onOpenFolder = browse,
                                            )
                                        }
                                        fromAlbumTab -> openAlbumFolder to baseActions
                                        else -> ({ openDirectory(entry, false) }) to baseActions
                                    }
                                    ServerPreviewCard(
                                        info, cover, icon, actions, open, grid, modifier,
                                        onOpenBundle = actions.onOpenFolder.takeIf { season },
                                        itemCount = if (musicAlbumEntry) {
                                            entry.caption.trackCount ?: albumTracks.size.takeIf { it > 0 }
                                        } else {
                                            entry.caption?.takeIf { it.musicArtist }?.albumCount
                                        },
                                    )
                                }
                                is BrowseEntryRemote.RegularFile -> {
                                    val path = dirRelative(entry.fileName)
                                    val song = music.tracks[entry]
                                    if (song != null) {
                                        val queue = music.queueFor(song)
                                        val tags = if (music.fileListing) MusicTags() else rememberTags(song, music.enabled)
                                        val title = if (music.fileListing) song.name else tags.caption(song.name, true)
                                        val info = remember(sourceId, path, title) {
                                            LocalHistory.webDavFileInfo(
                                                sourceId,
                                                path,
                                                title,
                                                null,
                                                isVideo = false,
                                                category = HISTORY_FILE_CATEGORY_MUSIC,
                                            )
                                        }
                                        val openMusic: (MusicOpenMode) -> Unit = { mode ->
                                            launch {
                                                when (mode) {
                                                    MusicOpenMode.AddTrack -> musicPlayer.appendTrack(song, music)
                                                    MusicOpenMode.AddAlbum -> musicPlayer.appendTracks(queue, music)
                                                    MusicOpenMode.PlayAlbum -> musicPlayer.playFromBrowser(
                                                        queue,
                                                        queue.indexOf(song).coerceAtLeast(0),
                                                        browser = music,
                                                    )
                                                }
                                            }
                                        }
                                        val actions = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations).copy(
                                            onPlay = { openMusic(MusicOpenMode.PlayAlbum) },
                                            playlistSource = PlaylistSource { listOf(song) },
                                            onFavorite = { musicPlayer.addFavorite { listOf(song) } },
                                            onAddAlbum = { openMusic(MusicOpenMode.AddAlbum) },
                                            onAddTrack = { openMusic(MusicOpenMode.AddTrack) },
                                        )
                                        ServerPreviewCard(info, song.cover, Icons.Default.MusicNote, actions, { openMusic(musicPlayer.openMode) }, grid, modifier)
                                    } else {
                                        val isImage = isImageFileName(entry.fileName.substringAfterLast('/'))
                                        val info = remember(sourceId, path, entry.name) {
                                            LocalHistory.webDavFileInfo(sourceId, path, entry.name, null, isVideo = false)
                                        }
                                        val cover = if (isImage) {
                                            imageCoverFor(entry)
                                        } else if (entry.caption?.poster == true) {
                                            catalogCoverFor(path)
                                        } else {
                                            null
                                        }
                                        val icon = if (isImage) Icons.Default.Photo else browseFileIcon(entry.fileName)
                                        val actions = fileOverflow(entry.fileName, entry.size, entry.lastModifiedMs, entry.caption?.relations)
                                        val open = if (isImage) ({ openFolderImage(entry) }) else ({ openListedFile(entry.fileName) })
                                        ServerPreviewCard(info, cover, icon, actions, open, grid, modifier, photoGridThumb = isImage)
                                    }
                                }
                                is BrowseEntryRemote.FolderGallery -> {
                                    val path = dirRelative(entry.relativeName)
                                    val info = remember(sourceId, path, entry.name) {
                                        LocalHistory.webDavBrowseFolderInfo(sourceId, path, entry.name)
                                    }
                                    ServerPreviewCard(
                                        info,
                                        coverFor(entry),
                                        Icons.Default.PhotoLibrary,
                                        folderGalleryOverflow(entry),
                                        { openFolderGalleryPrimary(entry) },
                                        grid,
                                        modifier,
                                    )
                                }
                                is BrowseEntryRemote.ArchiveGallery -> {
                                    val path = joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName)
                                    val info = remember(sourceId, path, entry.name) {
                                        LocalHistory.webDavFileInfo(sourceId, path, entry.name, null, isVideo = false)
                                    }
                                    ServerPreviewCard(
                                        info,
                                        archiveCoverFor(entry),
                                        Icons.Default.Inventory2,
                                        archiveOverflow(entry),
                                        { openArchive(entry) },
                                        grid,
                                        modifier,
                                    )
                                }
                            }
                        }

                        fun LazyGridScope.serverSections(grid: Boolean) {
                            if (!plexRoot || folderSelect.selecting || search.keyword.isNotBlank() || searchHits.isNotEmpty()) return
                            fun section(strip: LibraryStrip?, label: Int, rows: List<BrowseEntryRemote>, albumParent: String? = null, pinAction: Boolean = false) {
                                if (strip == null) return
                                if (pinAction) {
                                    strip.header(this) { tap, hold ->
                                        val pinnedRaw by (if (navidromeSource) Settings.musicPinnedTabs else Settings.libraryPinnedTabs).collectAsState()
                                        val pinKey = com.hippo.ehviewer.library.SavedExplorerPaths.encode(
                                            ExplorerWindows.Kind.WebDav,
                                            sourceId,
                                            PLEX_CONTINUE_WATCHING,
                                        )
                                        val pinned = com.hippo.ehviewer.library.LibraryPinnedTabs.contains(
                                            pinKey,
                                            music = navidromeSource,
                                            stored = com.hippo.ehviewer.library.LibraryPinnedTabs.parseKeys(pinnedRaw),
                                        )
                                        Box {
                                            BrowseSectionHeader(
                                                stringResource(label),
                                                modifier = Modifier.padding(end = 44.dp),
                                                onClick = tap,
                                                onLongClick = hold,
                                            )
                                            IconButton(
                                                onClick = {
                                                    val added = com.hippo.ehviewer.library.LibraryPinnedTabs.toggle(pinKey, music = navidromeSource)
                                                    val msg = when {
                                                        added && navidromeSource -> R.string.explorer_added_to_music_tabs
                                                        added -> R.string.explorer_added_to_library_tabs
                                                        navidromeSource -> R.string.explorer_removed_from_music_tabs
                                                        else -> R.string.explorer_removed_from_library_tabs
                                                    }
                                                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                                },
                                                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(36.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (pinned) Icons.Default.CheckCircle else Icons.Default.AddCircleOutline,
                                                    contentDescription = stringResource(if (pinned) R.string.explorer_remove_library_tab else R.string.explorer_add_library_tab),
                                                    modifier = Modifier.size(20.dp),
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    strip.header(this, label)
                                }
                                if (browseRecentStrip && !strip.canCollapse && strip.visibleCount > 0) {
                                    browseHorizontalStrip(
                                        items = rows,
                                        key = { "$label-${if (it is BrowseEntryRemote.VideoFile) serverHistoryKey(it.fileName) else browseEntryKey(it)}" },
                                        grid = grid,
                                        animateItems = animateItems,
                                        stripKey = "recent-strip-$label",
                                        hasHeader = true,
                                    ) { entry, mod ->
                                        ServerRecentPreview(entry, true, mod.hiddenBadge(entry.isHidden, true), albumParent)
                                    }
                                } else {
                                    browseItems(rows.take(strip.visibleCount), key = { "$label-${if (it is BrowseEntryRemote.VideoFile) serverHistoryKey(it.fileName) else browseEntryKey(it)}" }) { entry ->
                                        ServerRecentPreview(entry, grid, Modifier.thenIf(animateItems) { animateItem() }.hiddenBadge(entry.isHidden, grid), albumParent)
                                    }
                                }
                            }
                            if (navidromeSource) {
                                section(watching, R.string.music_recently_played, playedAlbums, NAVIDROME_ALBUMS_BY_ID, pinAction = true)
                                section(newlyAdded, R.string.music_recently_added, newAlbums, NAVIDROME_ALBUMS_BY_ID)
                            } else {
                                section(watching, R.string.plex_continue_watching, watchingRows, pinAction = true)
                                section(newlyAdded, R.string.plex_newly_added, addedRows)
                            }
                        }

                        fun LazyGridScope.recentSection(grid: Boolean) {
                            if (!browseRecentOpen || recentEntries.isEmpty()) return
                            if (recentAlbumDir != null && recentAlbumDir != relativeDir && folderSelect.selecting) return
                            if (serverRecent != null) {
                                if (browseRecentStrip && !serverRecent.canCollapse && serverRecent.visibleCount > 0) {
                                    browseHorizontalStrip(
                                        items = recentEntries,
                                        key = { "r-${browseEntryKey(it)}" },
                                        grid = grid,
                                        animateItems = animateItems,
                                    ) { entry, mod ->
                                        if (!folderSelect.selecting) {
                                            ServerRecentPreview(entry, true, mod.hiddenBadge(entry.isHidden, true))
                                        } else {
                                            CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                                renderBrowseRow(entry, true, false, mod)
                                            }
                                        }
                                    }
                                } else {
                                    browseItems(recentEntries.take(serverRecent.visibleCount), key = { "r-${browseEntryKey(it)}" }) { entry ->
                                        val modifier = Modifier.thenIf(animateItems) { animateItem() }
                                        if (!folderSelect.selecting) {
                                            ServerRecentPreview(entry, grid, modifier.hiddenBadge(entry.isHidden, grid))
                                        } else {
                                            CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                                renderBrowseRow(entry, grid, false, modifier)
                                            }
                                        }
                                    }
                                }
                                return
                            }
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
                                    if (usePlexMovieCovers) {
                                        CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                            renderBrowseRow(entry, true, false, mod)
                                        }
                                    } else {
                                        renderBrowseRow(entry, true, false, mod)
                                    }
                                }
                                return
                            }
                            val shown = if (recentPreviewExpanded) {
                                recentEntries
                            } else {
                                recentEntries.take(previewLimit)
                            }
                            browseItems(shown, key = { "r-${browseEntryKey(it)}" }) { entry ->
                                val modifier = Modifier.thenIf(animateItems) { animateItem() }
                                if (grid && usePlexMovieCovers) {
                                    CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                        renderBrowseRow(entry, grid, false, modifier)
                                    }
                                } else {
                                    renderBrowseRow(entry, grid, false, modifier)
                                }
                            }
                        }

                        val discDirs = remember(visibleEntries, discs.isEmpty()) {
                            if (discs.isEmpty()) emptyMap() else visibleEntries.filterIsInstance<BrowseEntryRemote.Directory>().associateBy { it.relativeName }
                        }
                        fun LazyGridScope.collectionSections(grid: Boolean) {
                            if (!plexSeries || folderSelect.selecting || seriesCollections.isEmpty()) return
                            seriesCollections.forEachIndexed { index, group ->
                                val shows = group.shows.filterNot {
                                    BrowseManualHidePersist.isHiddenUnderFolder(
                                        BrowseFolderId.webDav(sourceId, ""),
                                        it.path,
                                        manualHiddenKeys,
                                    ) || (!showHiddenFiles && BrowseManualHidePersist.hasDotHiddenSegment(it.path))
                                }
                                if (shows.isEmpty()) return@forEachIndexed
                                item(key = "collection-header-$index", span = { GridItemSpan(maxLineSpan) }) {
                                    BrowseSectionHeader("${stringResource(R.string.plex_collections)} · ${group.name}")
                                }
                                browseItems(shows, key = { "collection-$index-${it.path}" }) { link ->
                                    val show = link.entry
                                    val path = link.path
                                    val cover = show.coverFileName?.let { browserWebDavCover(WebDavGateway.joinRelative(path, it)) }
                                    val open = {
                                        val target = path.split('/')
                                        collectionTrail = collectionTrail + (segments to target)
                                        recordServerFolder(path, show.name)
                                        switchSeries(target)
                                    }
                                    if (grid) {
                                        BrowseDirectoryGridItem(
                                            show.name,
                                            open,
                                            captionBelow = true,
                                            cover = cover,
                                            showFolderThumb = browseFolderThumbs,
                                            allowRemoteFetch = allowRemoteThumbs,
                                            thumbRetryKey = refreshToken,
                                        )
                                    } else {
                                        BrowseDirectoryRow(
                                            show.name, open, cover = cover, showFolderThumb = browseFolderThumbs,
                                            allowRemoteFetch = allowRemoteThumbs, thumbRetryKey = refreshToken,
                                            typeLabel = stringResource(R.string.plex_shows), plexMetadata = show.plexMetadata,
                                            lastModifiedMs = show.lastModifiedMs,
                                        )
                                    }
                                }
                            }
                        }
                        val genreRows = if (showLibraryCategories) {
                            val rows = if (videoLibrary == MediaLibrary.TV) folderSections[BrowseFolderSection.Series].orEmpty() else videos
                            remember(rows) {
                                rows.flatMap { entry -> entry.serverGenres.map { it to entry } }
                                    .groupBy({ it.first }, { it.second })
                                    .toSortedMap(compareBy<String> { it.lowercase() }.thenBy { it })
                            }
                        } else {
                            emptyMap()
                        }

                        fun LazyGridScope.contentSections(grid: Boolean): Boolean {
                            if (videoLibrary != null && !folderSelect.selecting && search.keyword.isBlank() && searchHits.isEmpty()) {
                                val rows = if (videoLibrary == MediaLibrary.TV && !showLibraryEpisodes) {
                                    folderSections[BrowseFolderSection.Series].orEmpty()
                                } else {
                                    videos
                                }
                                val genre = expandedGenre?.takeIf { it in genreRows }
                                if (showLibraryCategories && genre == null) {
                                    if (genreRows.isEmpty() && rows.isNotEmpty()) {
                                        item(key = "library-categories-empty", span = { GridItemSpan(maxLineSpan) }) {
                                            BrowseEmptyHint(stringResource(R.string.folder_empty))
                                        }
                                    }
                                    items(genreRows.keys.toList(), key = { "genre-$it" }) { name ->
                                        val modifier = Modifier.thenIf(animateItems) { animateItem() }
                                        val open = {
                                            navigationAt.longValue = SystemClock.elapsedRealtime()
                                            expandedGenre = name
                                            scrollToTop.scroll()
                                        }
                                        if (grid) {
                                            CompositionLocalProvider(LocalBrowseCoverAspectRatio provides 1f) {
                                                BrowseDirectoryGridItem(name, open, modifier, captionBelow = true)
                                            }
                                        } else {
                                            BrowseDirectoryRow(name, open, modifier, typeLabel = stringResource(R.string.plex_categories))
                                        }
                                    }
                                } else {
                                    val shown = if (showLibraryCategories && genre != null) genreRows[genre].orEmpty() else rows
                                    browseItems(shown, key = ::browseEntryKey) { entry ->
                                        renderBrowseRow(entry, grid, false, Modifier.thenIf(animateItems) { animateItem() })
                                    }
                                }
                                return grid && rows.isNotEmpty()
                            }
                            return browseFolderSections(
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
                                directories = folderSections[BrowseFolderSection.Directories].orEmpty(),
                                serverFolders = folderSections,
                                playAlbums = if (musicSource == null) null else { shuffle -> playServerMusic(ServerMusicView.Albums, shuffle) },
                                serverTracks = plexSource && musicFiles.any { it.caption?.music != null },
                                headerlessSection = musicView?.folderSection,
                                galleries = galleries,
                                videos = videos,
                                documents = documents,
                                collapsed = collapsedSections,
                                toggle = toggleSection,
                                animateItems = animateItems,
                                key = ::browseEntryKey,
                                render = { entry, isGrid, fromSearch, modifier ->
                                    renderBrowseRow(
                                        entry,
                                        isGrid,
                                        fromSearch,
                                        modifier.thenIf(musicView != null) { graphicsLayer { alpha = musicFilterFade.value } },
                                    )
                                },
                            )
                        }
                        if (!photoGrid && (
                                !serverRootReady || (lastOpened != LastOpenedMode.Off && historyTimeByGid == null) ||
                                    (trackLibraryVideoTimes && libraryVideoTimes == null)
                                )
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularWavyProgressIndicator()
                            }
                        } else if (photoGrid && photoList) {
                            val progressGid = stableGalleryId(sourceId, "webdav:$relativeDir")
                            val listState = rememberSmbPhotoGridState(
                                sourceId = sourceId,
                                relativeDir = "dav|$dirKey#pg",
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
                            val progressGid = stableGalleryId(sourceId, "webdav:$relativeDir")
                            val progressIndex = rememberPhotoGridProgressIndex(progressGid)
                            val gridState = rememberSmbPhotoGridState(
                                sourceId = sourceId,
                                relativeDir = "dav|$dirKey#pg",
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
                                browseItemsIndexed(photoGridImages, key = { file -> "pg-${file.fileName}" }) { index, file ->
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
                            val gridState = rememberSmbBrowseGridState(sourceId, "dav|$scrollDir", scrollLayoutKey)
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
                                serverSections(grid = true)
                                recentSection(grid = true)
                                musicFilters(grid = true)
                                videoFilters(grid = true)
                                val followsGrid = contentSections(grid = true)
                                collectionSections(grid = true)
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
                            val listState = rememberSmbBrowseGridState(sourceId, "dav|$scrollDir", scrollLayoutKey)
                            scrollToTop.Attach(listState)
                            CompositionLocalProvider(LocalBrowseListHeaderInset provides GalleryGridDefaults.margin()) {
                                FastScrollLazyVerticalGrid(
                                    columns = GalleryGridDefaults.listColumns(),
                                    state = listState,
                                    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection).fillMaxSize(),
                                    contentPadding = GalleryGridDefaults.listVerticalContentPadding(),
                                ) {
                                    searchSection(grid = false)
                                    serverSections(grid = false)
                                    recentSection(grid = false)
                                    musicFilters(grid = false)
                                    videoFilters(grid = false)
                                    contentSections(grid = false)
                                    collectionSections(grid = false)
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

private val recentProgressFetchedAt = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Long>()
private val tvLibraryVideoTimesCache = java.util.concurrent.ConcurrentHashMap<String, Map<Long, Long>>()

internal fun MediaLibrary?.folderIcon() = when (this) {
    MediaLibrary.Movie -> Icons.Default.Movie
    MediaLibrary.TV -> Icons.Default.Tv
    MediaLibrary.Music -> Icons.Default.MusicNote
    MediaLibrary.Video -> Icons.Default.Videocam
    MediaLibrary.Photo -> Icons.Default.PhotoLibrary
    MediaLibrary.Book -> Icons.AutoMirrored.Filled.LibraryBooks
    null -> Icons.Default.Folder
}
