package com.hippo.ehviewer.ui.screen

import android.app.Activity
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.anchoredHorizontalDraggable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.FastScrollLazyVerticalGrid
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.easytier.EasyTierRuntime
import com.hippo.ehviewer.library.BrowseFavorites
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FavoriteBrowseSource
import com.hippo.ehviewer.library.LibraryPinnedTabs
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.NavTabWindows
import com.hippo.ehviewer.library.SavedExplorerPaths
import com.hippo.ehviewer.library.SavedUploads
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.UsbVolumes
import com.hippo.ehviewer.library.hideDuplicateGalleriesPreferMediaStore
import com.hippo.ehviewer.library.resolveFavoriteBrowseSources
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.library.toBaseGalleryInfo
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.destinations.BrowseScreenDestination
import com.hippo.ehviewer.ui.destinations.EasyTierScreenDestination
import com.hippo.ehviewer.ui.destinations.FolderBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.HistoryScreenDestination
import com.hippo.ehviewer.ui.destinations.LibraryScreenDestination
import com.hippo.ehviewer.ui.destinations.SmbBrowserScreenDestination
import com.hippo.ehviewer.ui.destinations.WebDavBrowserScreenDestination
import com.hippo.ehviewer.ui.easytier.EasyTierDialog
import com.hippo.ehviewer.ui.easytier.rememberEasyTierStartButtonAction
import com.hippo.ehviewer.ui.main.BrowseSectionHeader
import com.hippo.ehviewer.ui.main.FolderPlace
import com.hippo.ehviewer.ui.main.GalleryGridDefaults
import com.hippo.ehviewer.ui.main.LocalBrowseListHeaderInset
import com.hippo.ehviewer.ui.main.SquareGridMode
import com.hippo.ehviewer.ui.main.UploadTransfers
import com.hippo.ehviewer.ui.main.rememberUploadLocalDestinationPicker
import com.hippo.ehviewer.ui.main.shareToUpload
import com.hippo.ehviewer.ui.music.LocalMusicPlayer
import com.hippo.ehviewer.ui.music.LocalOpenMusicFolder
import com.hippo.ehviewer.ui.music.MiniPlayer
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.PlaylistPicker
import com.hippo.ehviewer.ui.music.folderTarget
import com.hippo.ehviewer.ui.music.isFavorites
import com.hippo.ehviewer.ui.music.rememberMusicBookmarkEditor
import com.hippo.ehviewer.ui.music.rememberMusicShelf
import com.hippo.ehviewer.ui.music.updateShelf
import com.hippo.ehviewer.ui.navToLocalFolderReader
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.openLocalBrowseDir
import com.hippo.ehviewer.ui.openLocalFolderPhotoGrid
import com.hippo.ehviewer.ui.openSmbBrowseDir
import com.hippo.ehviewer.ui.openWebDavBrowseDir
import com.hippo.ehviewer.ui.settings.PluginConsent
import com.hippo.ehviewer.ui.settings.pluginAction
import com.hippo.ehviewer.ui.theme.ThemeSelectorRequest
import com.hippo.ehviewer.util.findActivity
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isNavidrome
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath

/** Open and close the explorer panel from the main navigation bar. */
class ExplorerPanelActions {
    var open: () -> Unit = {}
    var close: () -> Unit = {}
    var toggle: () -> Unit = {}
    internal var playlistRequest by mutableStateOf<(suspend () -> List<MusicTrack>)?>(null)

    internal fun addToPlaylist(load: suspend () -> List<MusicTrack>) {
        playlistRequest = load
        open()
    }
}

val LocalExplorerPanel = compositionLocalOf { ExplorerPanelActions() }

private class PanelCloseGuard {
    var snapOnCancel: Boolean = true
}

private val ExplorerListIconSize = 20.dp
private val ExplorerListIconSizeTablet = 26.dp
private val ExplorerGridIconSize = 32.dp
private val ExplorerGridIconSizeTablet = 32.dp
private val LocalExplorerTablet = compositionLocalOf { false }
private val LocalExplorerActionColor = compositionLocalOf<Color?> { null }
private val PanelMargin = 16.dp
internal val PlayerGap = 12.dp

internal fun phonePanelWidth(screenWidth: Dp) = screenWidth * 0.85f

/**
 * Jetpack [FoldingFeature] is only in the current window while the fold is open
 * (flat or half-open). A closed cover screen has none, so it keeps the phone size.
 */
@Composable
private fun foldableUnfolded(): Boolean {
    val context = LocalContext.current
    val activity = remember(context) { with(context) { findActivity<Activity>() } }
    val layoutInfo by produceState<WindowLayoutInfo?>(null, activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { value = it }
    }
    return layoutInfo?.displayFeatures?.any { it is FoldingFeature } == true
}

/** Open fold is 2/3 × 2/3. Closed fold and phones/tablets keep the existing sizes. */
internal fun explorerSidePanelSize(
    screenWidth: Dp,
    screenHeight: Dp,
    foldOpen: Boolean,
    phonePortrait: Boolean,
    phoneLandscape: Boolean,
    listColumns: Int,
    widthCap: Dp,
    heightCap: Dp,
    playerDocked: Boolean = false,
): Pair<Dp, Dp> {
    val width = when {
        foldOpen -> screenWidth * 3f / 5f
        phonePortrait -> phonePanelWidth(screenWidth)
        phoneLandscape -> screenWidth * 0.5f
        listColumns == 3 -> screenWidth * 2f / 5f
        else -> screenWidth * 0.5f
    }.let { value ->
        if (phoneLandscape && !foldOpen) value else value.coerceIn(0.dp, widthCap)
    }
    val height = when {
        foldOpen -> screenHeight * 3f / 5f
        listColumns == 3 -> screenHeight * 2f / 3f
        !phonePortrait && !phoneLandscape -> screenHeight / 2f
        phonePortrait -> screenHeight * 3f / 5f
        else -> heightCap
    }.coerceIn(0.dp, heightCap)
    return width to if (playerDocked && phonePortrait && !foldOpen) height * 4f / 5f else height
}

/**
 * Small floating explorer window (dialog / in-app picture-in-picture).
 * Swipe left to open, swipe right or tap outside to close. The page stays visible around it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExplorerSidePanelHost(
    gesturesEnabled: Boolean,
    navigator: DestinationsNavigator,
    currentDestination: Any?,
    browserSourceId: Long?,
    activeFromHistory: Boolean,
    activeFromLibrary: Boolean,
    navTab: NavTabWindows.Tab?,
    content: @Composable () -> Unit,
) {
    val panelState = rememberDrawerState2(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val closeGuard = remember { PanelCloseGuard() }
    var closeJob by remember { mutableStateOf<Job?>(null) }
    fun closePanel() {
        if (UploadTransfers.choosingDestination) UploadTransfers.cancelDestination()
        closeGuard.snapOnCancel = true
        if (closeJob?.isActive == true) return
        closeJob = scope.launch {
            try {
                panelState.close()
            } finally {
                if (!closeGuard.snapOnCancel) return@launch
                // A screen slide cancels this animation and leaves the offset mid-way.
                withContext(NonCancellable) {
                    val offset = panelState.currentOffset
                    val closedAt = panelState.anchoredDraggableState.anchors.positionOf(DrawerValue.Closed)
                    if (offset.isNaN() || closedAt.isNaN() || abs(offset - closedAt) > 0.5f) {
                        panelState.snapTo(DrawerValue.Closed)
                    }
                }
            }
        }
    }
    fun openPanel() {
        closeGuard.snapOnCancel = false
        closeJob?.cancel()
        closeJob = scope.launch { panelState.open() }
    }
    fun togglePanel() {
        val expanded = panelState.isOpen || panelState.targetValue == DrawerValue.Open
        if (expanded) {
            if (UploadTransfers.choosingDestination) UploadTransfers.cancelDestination()
            closeGuard.snapOnCancel = true
            closeJob?.cancel()
            closeJob = scope.launch {
                try {
                    panelState.close()
                } finally {
                    if (!closeGuard.snapOnCancel) return@launch
                    withContext(NonCancellable) {
                        val offset = panelState.currentOffset
                        val closedAt = panelState.anchoredDraggableState.anchors.positionOf(DrawerValue.Closed)
                        if (offset.isNaN() || closedAt.isNaN() || abs(offset - closedAt) > 0.5f) {
                            panelState.snapTo(DrawerValue.Closed)
                        }
                    }
                }
            }
        } else {
            openPanel()
        }
    }
    val panelActions = LocalExplorerPanel.current
    SideEffect {
        panelActions.open = { openPanel() }
        panelActions.close = { closePanel() }
        panelActions.toggle = { togglePanel() }
    }
    DisposableEffect(panelActions) {
        onDispose {
            panelActions.playlistRequest = null
            panelActions.open = {}
            panelActions.close = {}
            panelActions.toggle = {}
        }
    }
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val player = LocalMusicPlayer.current
    val closeFromBack = rememberUpdatedState {
        player.expanded = false
        closePanel()
    }
    val backCallback = remember {
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                closeFromBack.value()
            }
        }
    }
    val panelOpen = panelState.isOpen || panelState.targetValue == DrawerValue.Open
    var panelWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(panelOpen) {
        if (panelWasOpen && !panelOpen) {
            panelActions.playlistRequest = null
            if (UploadTransfers.choosingDestination) UploadTransfers.cancelDestination()
        }
        panelWasOpen = panelOpen
    }
    SideEffect {
        backCallback.isEnabled = panelOpen
        // Screens register their own back handlers after this host. While the panel
        // is open, keep this callback last so system back closes the panel first.
        if (panelOpen && backDispatcher != null) {
            backCallback.remove()
            backDispatcher.addCallback(backCallback)
        }
    }
    DisposableEffect(backDispatcher) {
        onDispose { backCallback.remove() }
    }
    LaunchedEffect(gesturesEnabled) {
        if (!gesturesEnabled && panelState.isOpen) {
            closePanel()
        }
    }
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    // Same phone/tablet × portrait/landscape split as list-mode column count.
    val layout = GalleryGridDefaults.listLayout()
    val phonePortrait = layout.columns == 1
    val phoneLandscape = !layout.capReaderSheet
    val tablet = !phonePortrait && !phoneLandscape
    val screenW = configuration.screenWidthDp.dp
    val screenH = configuration.screenHeightDp.dp
    val foldOpen = foldableUnfolded()
    LaunchedEffect(panelOpen, player.previewing) {
        if (panelOpen) player.hidePreview()
    }
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(player) {
                awaitEachGesture {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!player.expanded) return@awaitEachGesture
                    val down = event.changes.firstOrNull() ?: return@awaitEachGesture
                    if (down.position + origin in player.bounds) return@awaitEachGesture
                    if (event.type == PointerEventType.Scroll) {
                        player.expanded = false
                        return@awaitEachGesture
                    }
                    if (event.type != PointerEventType.Press) return@awaitEachGesture
                    do {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            ?: return@awaitEachGesture
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    } while (change.pressed)
                    player.expanded = false
                }
            },
    ) {
        val endPad = if (phonePortrait) 0.dp else 40.dp
        val topBarClearance = if (tablet || phonePortrait) TopAppBarDefaults.TopAppBarExpandedHeight else 0.dp
        val widthCap = (maxWidth - if (phonePortrait) 0.dp else endPad).coerceAtLeast(0.dp)
        val heightCap = (maxHeight - 16.dp - topBarClearance).coerceAtLeast(0.dp)
        val (windowWidth, windowHeight) = explorerSidePanelSize(
            screenWidth = screenW,
            screenHeight = screenH,
            foldOpen = foldOpen,
            phonePortrait = phonePortrait,
            phoneLandscape = phoneLandscape,
            listColumns = layout.columns,
            widthCap = widthCap,
            heightCap = heightCap,
            playerDocked = player.docked && player.visible,
        )
        val endInsetPx = WindowInsets.safeDrawing.getRight(density, LocalLayoutDirection.current)
        val slidePx = with(density) {
            if (phonePortrait) {
                (maxWidth + windowWidth).toPx() / 2f + 16.dp.toPx()
            } else {
                windowWidth.toPx() + endPad.toPx() + endInsetPx + 16.dp.toPx()
            }
        }
        val anchors = remember(slidePx) {
            DraggableAnchors {
                DrawerValue.Closed at slidePx
                DrawerValue.Open at 0f
            }
        }
        LaunchedEffect(anchors) {
            panelState.anchoredDraggableState.updateAnchors(anchors)
        }
        Box(
            Modifier
                .fillMaxSize()
                .anchoredHorizontalDraggable(
                    state = panelState.anchoredDraggableState,
                    enableDragFromStartToEnd = panelState.isOpen,
                    enableDragFromEndToStart = panelState.isClosed,
                    enabled = gesturesEnabled && slidePx > 0f,
                    startDragImmediately = false,
                    flingBehavior = AnchoredDraggableDefaults.flingBehavior(
                        state = panelState.anchoredDraggableState,
                        animationSpec = androidx.compose.animation.core.tween(256),
                    ),
                ),
        ) {
            content()
            if (panelState.isOpen) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            onClick = { closePanel() },
                        ),
                )
            }
            val rawOffset = panelState.currentOffset
            val offset = if (rawOffset.isNaN()) slidePx else rawOffset
            val docked = player.docked && player.visible
            val radiusFraction by animateFloatAsState(if (docked) 1f else 0f)
            val panelCorner = ShapeDefaults.ExtraLarge.topStart
            val playerCorner = MaterialTheme.shapes.medium.topStart
            val shape = RoundedCornerShape(object : androidx.compose.foundation.shape.CornerSize {
                override fun toPx(shapeSize: androidx.compose.ui.geometry.Size, density: androidx.compose.ui.unit.Density): Float = androidx.compose.ui.util.lerp(panelCorner.toPx(shapeSize, density), playerCorner.toPx(shapeSize, density), radiusFraction)
            })
            Column(
                modifier = Modifier
                    .align(if (phonePortrait) Alignment.TopCenter else Alignment.TopEnd)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            if (phonePortrait) {
                                WindowInsetsSides.Top
                            } else {
                                WindowInsetsSides.Top + WindowInsetsSides.End
                            },
                        ),
                    )
                    .padding(
                        top = topBarClearance + PanelMargin,
                        bottom = when {
                            phoneLandscape -> PanelMargin
                            docked -> PlayerGap
                            else -> 0.dp
                        },
                        end = if (phonePortrait) 0.dp else endPad,
                    )
                    .then(
                        if (phoneLandscape && !foldOpen) {
                            Modifier.requiredWidth(windowWidth).fillMaxHeight()
                        } else {
                            Modifier.width(windowWidth).heightIn(max = heightCap)
                        },
                    )
                    .offset { IntOffset(offset.roundToInt(), 0) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.weight(1f, fill = false),
                    shape = shape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 3.dp,
                    tonalElevation = 0.dp,
                ) {
                    // Animate inside the surface so its background and corners follow the height.
                    val panelHeight = if (phoneLandscape && !foldOpen) heightCap else windowHeight
                    Box(Modifier.animateContentSize().heightIn(max = panelHeight)) {
                        ExplorerPanel(
                            navigator = navigator,
                            currentDestination = currentDestination,
                            browserSourceId = browserSourceId,
                            activeFromHistory = activeFromHistory,
                            activeFromLibrary = activeFromLibrary,
                            navTab = navTab,
                            tablet = tablet,
                            panelOpen = panelOpen,
                            onNavigated = { closePanel() },
                        )
                    }
                }
                if (panelOpen || offset < slidePx) {
                    androidx.compose.runtime.key(player.undockSwipeId) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = docked,
                            enter = androidx.compose.animation.slideInVertically { it } + expandVertically(expandFrom = Alignment.Top, clip = false),
                            exit = androidx.compose.animation.slideOutVertically { it } + shrinkVertically(shrinkTowards = Alignment.Top, clip = false),
                        ) {
                            // Leave the explorer header and a path row accessible above the taller tablet queue.
                            val playerCap = if (tablet) (heightCap - 144.dp).coerceAtLeast(0.dp) else heightCap * 0.65f
                            MiniPlayer(player, Modifier.fillMaxWidth().padding(top = PlayerGap).heightIn(max = playerCap), docked = true)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.explorerPane(
    visible: Boolean,
    translationXPx: Float,
    alpha: Float,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    if (!visible) {
        layout(0, 0) {}
    } else {
        layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0) {
                translationX = translationXPx
                this.alpha = alpha
            }
        }
    }
}

internal data class ExplorerSources(
    val roots: List<LibraryRootEntity>,
    val smb: List<SmbSourceEntity>,
    val webDav: List<WebDavSourceEntity>,
)

private enum class ExplorerPanelMode {
    Explorer,
    History,
    QuickAccess,
}

@Composable
private fun ExplorerPanel(
    navigator: DestinationsNavigator,
    currentDestination: Any?,
    browserSourceId: Long?,
    activeFromHistory: Boolean,
    activeFromLibrary: Boolean,
    navTab: NavTabWindows.Tab?,
    tablet: Boolean,
    panelOpen: Boolean,
    onNavigated: () -> Unit,
) {
    var panelMode by rememberSaveable { mutableStateOf(ExplorerPanelMode.Explorer) }
    var secondaryMode by rememberSaveable { mutableStateOf(ExplorerPanelMode.History) }
    LaunchedEffect(panelMode) {
        if (panelMode != ExplorerPanelMode.Explorer) secondaryMode = panelMode
    }
    val showSecondary = panelMode != ExplorerPanelMode.Explorer
    val haptic = LocalHapticFeedback.current
    // Keep both panes on the same source snapshot. Empty placeholder lists would
    // hide saved paths and shift the rows below them as each database query returns.
    val sources by remember {
        combine(LocalLibrary.rootsFlow(), SmbRepository.sourcesFlow(), WebDavRepository.sourcesFlow(), ::ExplorerSources)
    }.collectAsState(initial = null)
    val request = LocalExplorerPanel.current.playlistRequest
    if (request != null) {
        CompositionLocalProvider(LocalExplorerTablet provides tablet) {
            androidx.compose.runtime.key(request) { PlaylistPicker(request, tablet, onNavigated) }
        }
        return
    }
    val choosingUpload = UploadTransfers.choosingDestination
    val togglePrimaryMode = {
        if (!choosingUpload) {
            panelMode = if (panelMode == ExplorerPanelMode.Explorer) ExplorerPanelMode.History else ExplorerPanelMode.Explorer
        }
    }
    val openQuickAccess = {
        if (!choosingUpload) {
            panelMode = if (panelMode == ExplorerPanelMode.QuickAccess) ExplorerPanelMode.Explorer else ExplorerPanelMode.QuickAccess
        }
    }
    LaunchedEffect(choosingUpload) { if (choosingUpload) panelMode = ExplorerPanelMode.Explorer }
    var gridReady by remember { mutableStateOf(showSecondary) }
    LaunchedEffect(panelOpen) {
        if (panelOpen && !gridReady) {
            withFrameNanos { }
            gridReady = true
        }
    }
    val modeProgress by animateFloatAsState(
        targetValue = if (showSecondary) 1f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "explorerMode",
    )
    val activeId = ExplorerWindows.activeId
    val windows = ExplorerWindows.windows
    val layoutDirection = LocalLayoutDirection.current
    var showEasyTierDialog by remember { mutableStateOf(false) }
    val easyTierState by EasyTierRuntime.state.collectAsState()
    val plugins by Settings.pluginsEnabled.collectAsState()
    var cloudEditor by remember { mutableStateOf<AlistEditorState?>(null) }
    val startProxy = pluginAction(PluginConsent.EasyTier, rememberEasyTierStartButtonAction())
    val configureProxy = pluginAction(PluginConsent.EasyTier) { showEasyTierDialog = true }
    Column(
        Modifier
            .fillMaxSize()
            .pointerInput(panelMode, layoutDirection, choosingUpload) {
                if (choosingUpload) return@pointerInput
                val slop = viewConfiguration.touchSlop
                val threshold = 48.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var totalX = 0f
                    var totalY = 0f
                    var switchMode = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!switchMode && change.isConsumed) break
                        val delta = change.positionChange()
                        totalX += delta.x
                        totalY += delta.y
                        if (!switchMode && (abs(totalX) > slop || abs(totalY) > slop)) {
                            val horizontal = abs(totalX) > abs(totalY) * 2f
                            val closing = if (layoutDirection == LayoutDirection.Rtl) {
                                totalX < 0f
                            } else {
                                totalX > 0f
                            }
                            if (!horizontal || closing) break
                            switchMode = true
                        }
                        if (switchMode) change.consume()
                        if (!change.pressed) {
                            if (switchMode && abs(totalX) >= threshold) {
                                togglePrimaryMode()
                            }
                            break
                        }
                    }
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = PanelMargin, end = 8.dp, top = PanelMargin, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val headerStyle = if (tablet) {
                MaterialTheme.typography.titleLarge
            } else {
                MaterialTheme.typography.titleMedium
            }
            val headerIconSize = with(LocalDensity.current) { headerStyle.fontSize.toDp() }
            AnimatedContent(
                targetState = panelMode,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    fadeIn(tween(160)) togetherWith fadeOut(tween(120))
                },
                label = "explorerTitle",
            ) { mode ->
                Text(
                    text = stringResource(
                        when {
                            choosingUpload -> R.string.transfer_upload_to
                            mode == ExplorerPanelMode.History -> R.string.history
                            mode == ExplorerPanelMode.QuickAccess -> R.string.explorer_quick_access
                            else -> R.string.explorer
                        },
                    ),
                    style = headerStyle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            onClick = togglePrimaryMode,
                            onLongClick = {
                                if (!choosingUpload) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    openQuickAccess()
                                }
                            },
                        ),
                )
            }
            val music = LocalMusicPlayer.current
            val explorer = LocalExplorerPanel.current
            Icon(
                Icons.Default.MusicNote,
                contentDescription = stringResource(com.hippo.ehviewer.R.string.music_player),
                modifier = Modifier.padding(8.dp).size(headerIconSize).clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) {
                    music.show()
                    if (!music.docked && !choosingUpload) explorer.close()
                },
                tint = if (music.visible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (choosingUpload) {
                val context = LocalContext.current
                var options by remember { mutableStateOf(false) }
                Box {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(R.string.browse_item_more),
                        modifier = Modifier.padding(8.dp).size(headerIconSize).clickable(
                            interactionSource = null,
                            indication = null,
                        ) { options = true },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                        val enabled = remember(options) { context.shareToUpload }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.transfer_share_to_upload)) },
                            trailingIcon = { if (enabled) Icon(Icons.Default.Check, null) },
                            onClick = {
                                context.shareToUpload = !enabled
                                options = false
                            },
                        )
                    }
                }
            } else {
                Icon(
                    Icons.Default.Palette,
                    contentDescription = stringResource(R.string.theme_selector),
                    modifier = Modifier
                        .padding(8.dp)
                        .size(headerIconSize)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                        ) { ThemeSelectorRequest.open = true },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val duplicateEnabled = activeId != null
                if (plugins) {
                    Icon(
                        painter = androidx.compose.ui.res.painterResource(com.hippo.ehviewer.R.drawable.ic_openlist),
                        contentDescription = stringResource(R.string.alist_add_storage),
                        modifier = Modifier.padding(8.dp).size(headerIconSize).clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            onClick = pluginAction(PluginConsent.OpenList) { cloudEditor = AlistEditorState() },
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        Icons.Default.Hub,
                        contentDescription = stringResource(R.string.settings_easytier),
                        modifier = Modifier
                            .padding(8.dp)
                            .size(headerIconSize)
                            .combinedClickable(
                                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                indication = null,
                                onClick = startProxy,
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    configureProxy()
                                },
                            ),
                        tint = if (easyTierState.connectingOrRunning) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.explorer_duplicate),
                    modifier = Modifier
                        .padding(8.dp)
                        .size(headerIconSize)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            enabled = duplicateEnabled,
                            onClick = {
                                val copy = ExplorerWindows.duplicateActive() ?: return@clickable
                                bindOpenedWindow(navTab)
                                showWindow(
                                    navigator,
                                    ExplorerWindows.active() ?: copy,
                                    currentDestination,
                                    browserSourceId,
                                    activeFromHistory,
                                    activeFromLibrary,
                                )
                                onNavigated()
                            },
                        ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                        alpha = if (duplicateEnabled) 1f else 0.38f,
                    ),
                )
            }
        }
        var paneWidth by remember { mutableIntStateOf(0) }
        val slideDirection = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onSizeChanged { paneWidth = it.width },
        ) {
            val shift = paneWidth / 5f
            Box(
                Modifier
                    .fillMaxSize()
                    .explorerPane(
                        visible = modeProgress < 1f,
                        translationXPx = -modeProgress * shift * slideDirection,
                        alpha = 1f - modeProgress,
                    ),
            ) {
                ExplorerWindowList(
                    sources = sources,
                    windows = windows,
                    activeId = activeId,
                    navigator = navigator,
                    currentDestination = currentDestination,
                    browserSourceId = browserSourceId,
                    activeFromHistory = activeFromHistory,
                    activeFromLibrary = activeFromLibrary,
                    navTab = navTab,
                    tablet = tablet,
                    onToggleMode = togglePrimaryMode,
                    onNavigated = onNavigated,
                )
            }
            if (gridReady || showSecondary) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .explorerPane(
                            visible = modeProgress > 0f,
                            translationXPx = (1f - modeProgress) * shift * slideDirection,
                            alpha = modeProgress,
                        ),
                ) {
                    if (secondaryMode == ExplorerPanelMode.QuickAccess) {
                        ExplorerFavoritesGrid(
                            sources = sources,
                            navigator = navigator,
                            navTab = navTab,
                            tablet = tablet,
                            onToggleMode = togglePrimaryMode,
                            onNavigated = onNavigated,
                        )
                    } else {
                        ExplorerHistoryGrid(
                            sources = sources,
                            navigator = navigator,
                            tablet = tablet,
                            onNavigated = onNavigated,
                        )
                    }
                }
            }
        }
    }
    cloudEditor?.let {
        AlistStorageEditDialog(state = it, onDismiss = { cloudEditor = null }, onSaved = { cloudEditor = null })
    }
    if (showEasyTierDialog) {
        EasyTierDialog(
            onDismiss = { showEasyTierDialog = false },
            onOpenFullSettings = {
                showEasyTierDialog = false
                onNavigated()
                navigator.navigate(EasyTierScreenDestination)
            },
        )
    }
}

@Composable
private fun ExplorerWindowList(
    sources: ExplorerSources?,
    windows: List<ExplorerWindows.Window>,
    activeId: Long?,
    navigator: DestinationsNavigator,
    currentDestination: Any?,
    browserSourceId: Long?,
    activeFromHistory: Boolean,
    activeFromLibrary: Boolean,
    navTab: NavTabWindows.Tab?,
    tablet: Boolean,
    onToggleMode: () -> Unit,
    onNavigated: () -> Unit,
) {
    val (roots, smb, webDav) = sources ?: return
    val context = LocalContext.current
    val savedRaw by Settings.savedExplorerPaths.collectAsState()
    val libraryPinnedRaw by Settings.libraryPinnedTabs.collectAsState()
    val musicPinnedRaw by Settings.musicPinnedTabs.collectAsState()
    val libraryPinnedKeys = remember(libraryPinnedRaw) { LibraryPinnedTabs.parseKeys(libraryPinnedRaw) }
    val musicPinnedKeys = remember(musicPinnedRaw) { LibraryPinnedTabs.parseKeys(musicPinnedRaw) }
    val musicPlayer = LocalMusicPlayer.current
    val openMusicFolder = LocalOpenMusicFolder.current
    val showPlaylists by Settings.musicShowPlaylists.collectAsState()
    val editMusic = rememberMusicBookmarkEditor(musicPlayer)
    val musicRows = if (showPlaylists) rememberMusicShelf() else emptyList()
    val uploadsRaw by Settings.savedUploads.collectAsState()
    val uploads = remember(uploadsRaw) { SavedUploads.decode(uploadsRaw) }
    val saved = remember(savedRaw, roots, smb, webDav) {
        SavedExplorerPaths.resolve(roots, smb, webDav)
    }
    val savedKeys = remember(saved) { saved.mapTo(mutableSetOf()) { it.key } }
    val viewingBrowser = isBrowserDestination(currentDestination)
    val listState = rememberLazyListState()
    val firstId = windows.firstOrNull()?.id ?: 0L
    var previousFirstId by remember { mutableLongStateOf(firstId) }
    SideEffect {
        // New windows have increasing IDs and are prepended. Override the old row anchor only on insertion.
        if (firstId > previousFirstId) listState.requestScrollToItem(0)
        previousFirstId = firstId
    }
    val choosingUpload = UploadTransfers.choosingDestination
    val selectLocal = rememberUploadLocalDestinationPicker(onNavigated)
    val pickLocal = { selectLocal(null, "", "") }
    fun chooseUpload(kind: ExplorerWindows.Kind, sourceId: Long, relative: String, label: String) {
        if (kind == ExplorerWindows.Kind.Local) {
            selectLocal(sourceId, relative, label)
        } else {
            UploadTransfers.destination(TransferLocation(kind, sourceId, relative), label)
            onNavigated()
        }
    }
    CompositionLocalProvider(
        LocalBrowseListHeaderInset provides GalleryGridDefaults.margin(),
        LocalExplorerTablet provides tablet,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                top = 8.dp,
                bottom = GalleryGridDefaults.margin(),
            ),
        ) {
            fun closeListedWindow(id: Long) {
                when (val result = ExplorerWindows.close(id)) {
                    ExplorerWindows.CloseResult.Unchanged -> NavTabWindows.release(id)
                    ExplorerWindows.CloseResult.NoneLeft -> {
                        NavTabWindows.release(id)
                        if (viewingBrowser) {
                            returnToNavTab(navigator, navTab)
                            onNavigated()
                        }
                    }
                    is ExplorerWindows.CloseResult.Switched -> {
                        NavTabWindows.release(id)
                        if (viewingBrowser) {
                            bindOpenedWindow(navTab)
                            showWindow(
                                navigator,
                                ExplorerWindows.active() ?: result.window,
                                currentDestination,
                                browserSourceId,
                                activeFromHistory,
                                activeFromLibrary,
                            )
                            onNavigated()
                        }
                    }
                }
            }
            if (choosingUpload) {
                item(key = "upload-local") {
                    ExplorerPathRow(
                        title = stringResource(R.string.transfer_local_destination),
                        subtitle = stringResource(R.string.transfer_destination),
                        active = false,
                        onClick = pickLocal,
                        trailing = {},
                    )
                }
            }
            if (windows.isNotEmpty()) {
                item(key = "win-hdr") {
                    BrowseSectionHeader(
                        text = stringResource(R.string.explorer_windows),
                        onClick = onToggleMode,
                        color = MaterialTheme.colorScheme.onSurface,
                        onLongClick = if (choosingUpload) {
                            null
                        } else {
                            {
                                ExplorerWindows.closeAll()
                                if (isBrowserDestination(currentDestination)) {
                                    returnToNavTab(navigator, navTab)
                                    onNavigated()
                                }
                            }
                        },
                    )
                }
                items(windows, key = { "w-${it.id}" }) { window ->
                    val source = windowSourceName(window, roots, smb, webDav)
                    val pathKey = SavedExplorerPaths.encode(window.kind, window.sourceId, window.relativePath)
                    val savedAlready = SavedExplorerPaths.isSaved(window.kind, window.sourceId, window.relativePath, savedKeys)
                    ExplorerPathRow(
                        title = windowRowTitle(window, source),
                        subtitle = windowSubtitle(source, window.relativePath),
                        active = window.id == activeId,
                        leadingIcon = if (choosingUpload && window.kind != ExplorerWindows.Kind.Local) Icons.Default.FileDownload else explorerSourceIcon(window.kind),
                        onLongClick = if (choosingUpload) {
                            null
                        } else {
                            { closeListedWindow(window.id) }
                        },
                        onClick = {
                            if (choosingUpload) {
                                chooseUpload(window.kind, window.sourceId, window.relativePath, windowSubtitle(source, window.relativePath))
                                return@ExplorerPathRow
                            }
                            val shown = ExplorerWindows.activate(window.id) ?: return@ExplorerPathRow
                            bindOpenedWindow(navTab)
                            val restored = ExplorerWindows.active() ?: shown
                            showWindow(
                                navigator,
                                restored,
                                currentDestination,
                                browserSourceId,
                                activeFromHistory,
                                activeFromLibrary,
                            )
                            onNavigated()
                        },
                        trailing = {
                            if (!choosingUpload) {
                                ExplorerRowAction(
                                    onClick = {
                                        if (savedAlready) {
                                            SavedExplorerPaths.forget(pathKey)
                                        } else {
                                            SavedExplorerPaths.remember(window.kind, window.sourceId, window.relativePath)
                                        }
                                    },
                                    icon = if (savedAlready) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = stringResource(if (savedAlready) R.string.explorer_delete_saved else R.string.explorer_save_path),
                                )
                                ExplorerRowAction(
                                    onClick = { closeListedWindow(window.id) },
                                    icon = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.explorer_close_window),
                                )
                            }
                        },
                    )
                }
            }
            item(key = "saved-hdr") {
                BrowseSectionHeader(
                    stringResource(R.string.explorer_saved_paths),
                    onClick = onToggleMode,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            items(saved, key = { "s-${it.key}" }) { item ->
                val source = webDav.firstOrNull { item.kind == ExplorerWindows.Kind.WebDav && it.id == item.sourceId }
                val rootLibrary by produceState<com.hippo.ehviewer.library.MediaLibrary?>(null, source, item.relativePath) {
                    if (source == null) return@produceState
                    val path = item.relativePath
                    if (path.isEmpty()) return@produceState
                    val root = path.substringBefore('/')
                    value = com.ehviewer.core.util.withIOContext {
                        com.hippo.ehviewer.webdav.remoteCatalog.cachedLibrary(source, root)
                            ?: com.hippo.ehviewer.library.NetworkFolderIndexCache.loadWebDav(
                                source.id,
                                com.hippo.ehviewer.webdav.WebDavGateway.sourceConfigKey(source),
                                "",
                            )?.filterIsInstance<com.hippo.ehviewer.library.BrowseEntryRemote.Directory>()
                                ?.firstOrNull { com.hippo.ehviewer.library.serverHistoryKey(it.relativeName) == com.hippo.ehviewer.library.serverHistoryKey(root) }?.library
                    }
                }
                val library = rootLibrary.takeUnless {
                    val path = item.relativePath
                    path.isEmpty() || '/' in path && com.hippo.ehviewer.library.serverLibraryViewParent(path) == null
                }
                val isServerMusic = (source != null && (source.isNavidrome || rootLibrary == com.hippo.ehviewer.library.MediaLibrary.Music)) ||
                    LibraryPinnedTabs.isMusicFolderMode(item.kind, item.sourceId, item.relativePath)
                val pinned = LibraryPinnedTabs.contains(
                    item.key,
                    music = isServerMusic,
                    stored = if (isServerMusic) musicPinnedKeys else libraryPinnedKeys,
                )
                ExplorerPathRow(
                    title = item.title,
                    leadingIcon = if (choosingUpload && item.kind != ExplorerWindows.Kind.Local) Icons.Default.FileDownload else library?.folderIcon() ?: explorerSourceIcon(item.kind),
                    subtitle = windowSubtitle(item.sourceName, item.relativePath),
                    active = false,
                    onClick = {
                        if (choosingUpload) {
                            chooseUpload(item.kind, item.sourceId, item.relativePath, windowSubtitle(item.sourceName, item.relativePath))
                            return@ExplorerPathRow
                        }
                        openSaved(navigator, item, roots, navTab)
                        onNavigated()
                    },
                    trailing = {
                        if (!choosingUpload) {
                            ExplorerRowAction(
                                onClick = {
                                    val added = LibraryPinnedTabs.toggle(item.key, music = isServerMusic)
                                    val message = when {
                                        added && isServerMusic -> R.string.explorer_added_to_music_tabs
                                        added -> R.string.explorer_added_to_library_tabs
                                        isServerMusic -> R.string.explorer_removed_from_music_tabs
                                        else -> R.string.explorer_removed_from_library_tabs
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                },
                                icon = if (pinned) Icons.Default.CheckCircle else Icons.Default.AddCircleOutline,
                                contentDescription = stringResource(if (pinned) R.string.explorer_remove_library_tab else R.string.explorer_add_library_tab),
                            )
                            ExplorerRowAction(
                                onClick = { SavedExplorerPaths.forget(item.key) },
                                icon = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.explorer_delete_saved),
                            )
                        }
                    },
                )
            }
            if (!choosingUpload) {
                item(key = "uploads-hdr") {
                    BrowseSectionHeader(
                        stringResource(R.string.explorer_uploads),
                        onClick = onToggleMode,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                items(uploads, key = { "upload-${it.id}" }) { upload ->
                    ExplorerPathRow(
                        title = upload.title,
                        subtitle = upload.destinationLabel,
                        leadingIcon = Icons.Default.FileUpload,
                        active = false,
                        onClick = {
                            UploadTransfers.openSavedUpload(upload)
                            onNavigated()
                        },
                        trailing = {
                            ExplorerRowAction(
                                onClick = { SavedUploads.forget(upload.id) },
                                icon = Icons.Default.Delete,
                                contentDescription = stringResource(R.string.explorer_delete_saved),
                            )
                        },
                    )
                }
                if (showPlaylists) {
                    for (artist in listOf(false, true)) {
                        item(key = "music-header-$artist") {
                            BrowseSectionHeader(
                                stringResource(if (artist) com.hippo.ehviewer.R.string.music_artists else com.hippo.ehviewer.R.string.music_playlists),
                                onClick = onToggleMode,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        items(musicRows.filter { it.artist == artist }, key = { "music-${it.key}" }) { row ->
                            ExplorerPathRow(
                                title = row.name,
                                subtitle = row.songs?.let { stringResource(com.hippo.ehviewer.R.string.music_tracks, it.size) } ?: row.folder?.path.orEmpty(),
                                leadingIcon = if (artist) Icons.Default.Person else Icons.AutoMirrored.Filled.QueueMusic,
                                active = false,
                                onClick = {
                                    if (artist) {
                                        openMusicFolder?.invoke(row.folderTarget())
                                    } else {
                                        musicPlayer.loadBookmark(row)
                                    }
                                    onNavigated()
                                },
                                onLongClick = { editMusic(row) },
                                trailing = {
                                    if (!artist) {
                                        ExplorerRowAction(
                                            onClick = { musicPlayer.loadBookmark(row, append = true) },
                                            icon = Icons.Default.Queue,
                                            contentDescription = stringResource(com.hippo.ehviewer.R.string.music_add_playlist),
                                        )
                                    }
                                    if (!row.isFavorites) {
                                        ExplorerRowAction(
                                            onClick = { updateShelf(row, remove = true) },
                                            icon = Icons.Default.Delete,
                                            contentDescription = stringResource(com.hippo.ehviewer.R.string.music_remove),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerFavoritesGrid(
    sources: ExplorerSources?,
    navigator: DestinationsNavigator,
    navTab: NavTabWindows.Tab?,
    tablet: Boolean,
    onToggleMode: () -> Unit,
    onNavigated: () -> Unit,
) {
    val (roots, smb, webDav) = sources ?: return
    val galleries = remember { LocalLibrary.galleriesFlow() }.collectAsState(initial = null).value ?: return
    val favoriteKeys by Settings.favoriteBrowseSources.collectAsState()
    val visibleGalleries = remember(galleries) { galleries.hideDuplicateGalleriesPreferMediaStore() }
    val favorites = remember(roots, smb, webDav, visibleGalleries, favoriteKeys) {
        resolveFavoriteBrowseSources(roots, smb, webDav, visibleGalleries, favoriteKeys)
    }
    val iconSize = if (tablet) ExplorerGridIconSizeTablet else ExplorerGridIconSize
    val labelStyle = MaterialTheme.typography.labelMedium
    val gridState = remember { LazyGridState() }
    val panelCell = GalleryGridDefaults.cellSize() * if (tablet) 0.6f else 0.8f
    FastScrollLazyVerticalGrid(
        columns = GridCells.Adaptive(panelCell),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = GalleryGridDefaults.margin().let { inset ->
            androidx.compose.foundation.layout.PaddingValues(
                start = inset,
                top = 8.dp,
                end = inset,
                bottom = inset,
            )
        },
        verticalArrangement = GalleryGridDefaults.spacedBy(),
        horizontalArrangement = GalleryGridDefaults.spacedBy(),
    ) {
        item(key = "fav-hdr", span = { GridItemSpan(maxLineSpan) }) {
            BrowseSectionHeader(
                stringResource(R.string.browse_favorites),
                onClick = onToggleMode,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        items(favorites, key = { "fav-${it.key}" }) { fav ->
            FavoriteSourceGridCell(
                fav = fav,
                iconSize = iconSize,
                labelStyle = labelStyle,
                aspectRatio = SquareGridMode.SQUARE_ASPECT_RATIO,
                onClick = {
                    openFavorite(navigator, fav, roots, navTab)
                    onNavigated()
                },
                onLongClick = { toggleFavorite(fav) },
            )
        }
        if (smb.isNotEmpty() || webDav.isNotEmpty()) {
            item(key = "src-net", span = { GridItemSpan(maxLineSpan) }) {
                BrowseSectionHeader(
                    stringResource(R.string.network),
                    onClick = onToggleMode,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            items(smb, key = { "smb-${it.id}" }) { source ->
                FavoriteSourceGridCell(
                    fav = FavoriteBrowseSource.Smb(source),
                    iconSize = iconSize,
                    labelStyle = labelStyle,
                    aspectRatio = SquareGridMode.SQUARE_ASPECT_RATIO,
                    onClick = {
                        openSmbRoot(navigator, source, navTab)
                        bindOpenedWindow(navTab)
                        onNavigated()
                    },
                    onLongClick = { BrowseFavorites.toggleSmb(source.id) },
                )
            }
            items(webDav, key = { "dav-${it.id}" }) { source ->
                FavoriteSourceGridCell(
                    fav = FavoriteBrowseSource.WebDav(source),
                    iconSize = iconSize,
                    labelStyle = labelStyle,
                    aspectRatio = SquareGridMode.SQUARE_ASPECT_RATIO,
                    onClick = {
                        openWebDavRoot(navigator, source, navTab)
                        bindOpenedWindow(navTab)
                        onNavigated()
                    },
                    onLongClick = { BrowseFavorites.toggleWebDav(source.id) },
                )
            }
        }
        if (roots.isNotEmpty()) {
            item(key = "src-dir", span = { GridItemSpan(maxLineSpan) }) {
                BrowseSectionHeader(
                    stringResource(R.string.folder),
                    onClick = onToggleMode,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            items(roots, key = { "root-${it.id}" }) { root ->
                FavoriteSourceGridCell(
                    fav = FavoriteBrowseSource.Local(root),
                    iconSize = iconSize,
                    labelStyle = labelStyle,
                    aspectRatio = SquareGridMode.SQUARE_ASPECT_RATIO,
                    onClick = {
                        openLocalRootWindow(navigator, root, navTab)
                        onNavigated()
                    },
                    onLongClick = { BrowseFavorites.toggleLocal(root.id) },
                )
            }
        }
    }
}

private fun explorerSourceIcon(kind: ExplorerWindows.Kind): ImageVector = when (kind) {
    ExplorerWindows.Kind.Local -> Icons.Default.Folder
    ExplorerWindows.Kind.Smb -> Icons.Default.Lan
    ExplorerWindows.Kind.WebDav -> Icons.Default.Cloud
}

@Composable
private fun ExplorerRowAction(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
) {
    val tablet = LocalExplorerTablet.current
    val tint = LocalExplorerActionColor.current ?: MaterialTheme.colorScheme.onSurfaceVariant
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(if (tablet) 40.dp else 32.dp),
        colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
    ) {
        Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(if (tablet) 22.dp else 18.dp))
    }
}

@Composable
internal fun explorerItemStyle(tablet: Boolean) = if (tablet) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium

@Composable
internal fun ExplorerPathRow(
    title: String,
    subtitle: String,
    active: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    leadingIcon: ImageVector = Icons.Default.Folder,
) {
    val tablet = LocalExplorerTablet.current
    val darkPage = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rowHorizontal = if (tablet) 12.dp else 8.dp
    val rowStart = if (tablet) PanelMargin else 8.dp
    val activeColor = if (darkPage) {
        MaterialTheme.colorScheme.outlineVariant
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val onActive = if (darkPage) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Row(
        modifier = modifier
            .padding(horizontal = rowHorizontal, vertical = 2.dp)
            .fillMaxWidth()
            .heightIn(min = if (tablet) 64.dp else 48.dp)
            .clip(ShapeDefaults.Medium)
            .background(if (active) activeColor else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = rowStart, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            leadingIcon,
            contentDescription = null,
            modifier = Modifier.size(if (tablet) ExplorerListIconSizeTablet else ExplorerListIconSize),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                title,
                style = explorerItemStyle(tablet),
                color = if (active) onActive else Color.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                subtitle,
                style = if (tablet) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                color = if (active) onActive else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CompositionLocalProvider(LocalExplorerActionColor provides if (active) onActive else null) {
                trailing()
            }
        }
    }
}

/**
 * Open [place]. A window already on that path is restored; otherwise a new window is opened.
 * Returns false when a local folder cannot be opened because its root path is missing.
 */
internal fun openSelectionPlace(
    navigator: DestinationsNavigator,
    place: FolderPlace,
    currentDestination: Any?,
    browserSourceId: Long?,
    activeFromHistory: Boolean,
    activeFromLibrary: Boolean,
): Boolean {
    val existing = ExplorerWindows.windowOnPath(place.kind, place.sourceId, place.relativePath)
    if (existing != null) {
        val shown = ExplorerWindows.activate(existing.id) ?: return false
        showWindow(
            navigator,
            ExplorerWindows.active() ?: shown,
            currentDestination,
            browserSourceId,
            activeFromHistory,
            activeFromLibrary,
        )
        return true
    }
    with(navigator) {
        when (place.kind) {
            ExplorerWindows.Kind.Local -> {
                val root = place.rootPath ?: return false
                openLocalBrowseDir(
                    rootId = place.sourceId,
                    rootDisplayName = place.rootDisplayName,
                    rootPath = root.toPath(),
                    relativePath = place.relativePath,
                    preferMediaStore = place.preferMediaStore,
                )
            }
            ExplorerWindows.Kind.Smb -> openSmbBrowseDir(place.sourceId, place.relativePath)
            ExplorerWindows.Kind.WebDav -> openWebDavBrowseDir(place.sourceId, place.relativePath)
        }
    }
    return true
}

private fun showWindow(
    navigator: DestinationsNavigator,
    window: ExplorerWindows.Window,
    currentDestination: Any?,
    browserSourceId: Long?,
    activeFromHistory: Boolean,
    activeFromLibrary: Boolean,
) {
    val same = when (window.kind) {
        ExplorerWindows.Kind.Local -> currentDestination == FolderBrowserScreenDestination
        ExplorerWindows.Kind.Smb ->
            currentDestination == SmbBrowserScreenDestination && browserSourceId == window.sourceId
        ExplorerWindows.Kind.WebDav ->
            currentDestination == WebDavBrowserScreenDestination && browserSourceId == window.sourceId
    }
    val sameOrigin = window.fromHistory == activeFromHistory &&
        window.fromLibrary == activeFromLibrary
    if (same && sameOrigin) return
    val replace = same && !sameOrigin
    with(navigator) {
        val options: com.ramcosta.composedestinations.navigation.DestinationsNavOptionsBuilder.() -> Unit = {
            when {
                replace && window.kind == ExplorerWindows.Kind.Local ->
                    popUpTo(FolderBrowserScreenDestination) { inclusive = true }
                replace && window.kind == ExplorerWindows.Kind.Smb ->
                    popUpTo(SmbBrowserScreenDestination) { inclusive = true }
                replace && window.kind == ExplorerWindows.Kind.WebDav ->
                    popUpTo(WebDavBrowserScreenDestination) { inclusive = true }
                else -> popUpTo(LibraryScreenDestination) { saveState = false }
            }
            launchSingleTop = true
        }
        when (window.kind) {
            ExplorerWindows.Kind.Local -> navigate(
                FolderBrowserScreenDestination(
                    fromHistory = window.fromHistory,
                    fromLibrary = window.fromLibrary,
                ),
                builder = options,
            )
            ExplorerWindows.Kind.Smb -> navigate(
                SmbBrowserScreenDestination(
                    sourceId = window.sourceId,
                    initialRelativePath = window.relativePath,
                    fromHistory = window.fromHistory,
                    fromLibrary = window.fromLibrary,
                ),
                builder = options,
            )
            ExplorerWindows.Kind.WebDav -> navigate(
                WebDavBrowserScreenDestination(
                    sourceId = window.sourceId,
                    initialRelativePath = window.relativePath,
                    fromHistory = window.fromHistory,
                    fromLibrary = window.fromLibrary,
                ),
                builder = options,
            )
        }
    }
}

/** Last window closed: leave every folder route and show the nav tab that opened them. */
private fun returnToNavTab(navigator: DestinationsNavigator, tab: NavTabWindows.Tab?) {
    val direction = when (tab) {
        NavTabWindows.Tab.Browse -> BrowseScreenDestination
        NavTabWindows.Tab.History -> HistoryScreenDestination
        NavTabWindows.Tab.Library, null -> LibraryScreenDestination
    }
    if (navigator.popBackStack(direction, inclusive = false)) return
    navigator.navigate(direction) {
        popUpTo(LibraryScreenDestination) { saveState = false }
        launchSingleTop = true
        restoreState = false
    }
}

private fun bindOpenedWindow(tab: NavTabWindows.Tab?) {
    val id = ExplorerWindows.activeId ?: return
    if (tab == null) {
        ExplorerWindows.overrideFromSidePanel(id)
        return
    }
    ExplorerWindows.setOrigin(
        id,
        fromHistory = tab == NavTabWindows.Tab.History,
        fromLibrary = tab == NavTabWindows.Tab.Library,
    )
    NavTabWindows.claim(tab, id)
}

private fun NavTabWindows.Tab?.fromHistoryFlag(): Boolean = this == NavTabWindows.Tab.History

private fun NavTabWindows.Tab?.fromLibraryFlag(): Boolean = this == NavTabWindows.Tab.Library

private fun isBrowserDestination(currentDestination: Any?): Boolean = when (currentDestination) {
    FolderBrowserScreenDestination,
    SmbBrowserScreenDestination,
    WebDavBrowserScreenDestination,
    -> true
    else -> false
}

private fun openSaved(
    navigator: DestinationsNavigator,
    item: SavedExplorerPaths.Resolved,
    roots: List<LibraryRootEntity>,
    navTab: NavTabWindows.Tab?,
) {
    val fromHistory = navTab.fromHistoryFlag()
    val fromLibrary = navTab.fromLibraryFlag()
    val fromSidePanel = navTab == null
    with(navigator) {
        when (item.kind) {
            ExplorerWindows.Kind.Local -> {
                val root = roots.find { it.id == item.sourceId } ?: return
                val path = LocalLibrary.rootPath(root) ?: return
                openLocalBrowseDir(
                    rootId = root.id,
                    rootDisplayName = root.displayName,
                    rootPath = path,
                    relativePath = item.relativePath,
                    preferMediaStore = root.prefersMediaStore,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            ExplorerWindows.Kind.Smb -> {
                openSmbBrowseDir(
                    item.sourceId,
                    item.relativePath,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            ExplorerWindows.Kind.WebDav -> {
                openWebDavBrowseDir(
                    item.sourceId,
                    item.relativePath,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
        }
    }
}

private fun openFavorite(
    navigator: DestinationsNavigator,
    fav: FavoriteBrowseSource,
    roots: List<LibraryRootEntity>,
    navTab: NavTabWindows.Tab?,
) {
    val fromHistory = navTab.fromHistoryFlag()
    val fromLibrary = navTab.fromLibraryFlag()
    val fromSidePanel = navTab == null
    with(navigator) {
        when (fav) {
            is FavoriteBrowseSource.Local -> {
                val path = LocalLibrary.rootPath(fav.root) ?: return
                openLocalBrowseDir(
                    rootId = fav.root.id,
                    rootDisplayName = fav.root.displayName,
                    rootPath = path,
                    relativePath = "",
                    preferMediaStore = fav.root.prefersMediaStore,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.Smb -> {
                openSmbBrowseDir(
                    fav.source.id,
                    "",
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.WebDav -> {
                openWebDavBrowseDir(
                    fav.source.id,
                    "",
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.LocalFolder -> {
                val rootPath = LocalLibrary.rootPath(fav.root) ?: return
                openLocalBrowseDir(
                    rootId = fav.root.id,
                    rootDisplayName = fav.root.displayName,
                    rootPath = rootPath,
                    relativePath = fav.relativePath,
                    preferMediaStore = fav.root.prefersMediaStore,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.SmbFolder -> {
                openSmbBrowseDir(
                    fav.source.id,
                    fav.relativePath,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.WebDavFolder -> {
                openWebDavBrowseDir(
                    fav.source.id,
                    fav.relativePath,
                    fromHistory = fromHistory,
                    fromLibrary = fromLibrary,
                    fromSidePanel = fromSidePanel,
                    sidePanelOpen = true,
                )
                bindOpenedWindow(navTab)
            }
            is FavoriteBrowseSource.Gallery -> openGalleryFavorite(fav, roots, navTab)
            is FavoriteBrowseSource.Usb -> UsbVolumes.requestOpen(fav.volume)
        }
    }
}

private fun DestinationsNavigator.openGalleryFavorite(
    fav: FavoriteBrowseSource.Gallery,
    roots: List<LibraryRootEntity>,
    navTab: NavTabWindows.Tab?,
) {
    val gallery = fav.gallery
    if (gallery.kind != LOCAL_GALLERY_KIND_ARCHIVE && Settings.photoGridMode.value) {
        val root = roots.find { it.id == gallery.rootId } ?: return
        val rootPath = LocalLibrary.rootPath(root) ?: return
        openLocalFolderPhotoGrid(
            rootId = root.id,
            rootDisplayName = root.displayName,
            rootPath = rootPath,
            relativePath = gallery.relativePath,
            preferMediaStore = root.prefersMediaStore,
            title = gallery.title,
            fromHistory = navTab.fromHistoryFlag(),
            fromLibrary = navTab.fromLibraryFlag(),
            fromSidePanel = navTab == null,
        )
        bindOpenedWindow(navTab)
        return
    }
    val info = gallery.toBaseGalleryInfo()
    if (gallery.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
        navToReader(gallery.contentPath, info)
    } else {
        navToLocalFolderReader(gallery.contentPath, info)
    }
}

private fun openLocalRootWindow(
    navigator: DestinationsNavigator,
    root: LibraryRootEntity,
    navTab: NavTabWindows.Tab?,
) {
    val path = LocalLibrary.rootPath(root) ?: return
    val fromHistory = navTab.fromHistoryFlag()
    val fromLibrary = navTab.fromLibraryFlag()
    ExplorerWindows.prepareSpawn()
    BrowseSession.localStack = listOf(
        BrowseSession.LocalFrame(
            rootId = root.id,
            path = path.toString(),
            title = root.displayName.safFolderLabel(),
            relativePath = "",
            preferMediaStore = root.prefersMediaStore,
        ),
    )
    ExplorerWindows.finishLocalSpawn(
        root.displayName.safFolderLabel(),
        fromHistory = fromHistory,
        fromLibrary = fromLibrary,
        fromSidePanel = navTab == null,
    )
    navigator.navigate(
        FolderBrowserScreenDestination(fromHistory = fromHistory, fromLibrary = fromLibrary),
    ) { launchSingleTop = true }
    bindOpenedWindow(navTab)
}

private fun openSmbRoot(
    navigator: DestinationsNavigator,
    source: SmbSourceEntity,
    navTab: NavTabWindows.Tab?,
) {
    val fromHistory = navTab.fromHistoryFlag()
    val fromLibrary = navTab.fromLibraryFlag()
    ExplorerWindows.prepareSpawn()
    BrowseSession.setSmbSegments(source.id, emptyList())
    BrowseSession.setSmbPhotoGrid(source.id, null)
    BrowseSession.setSmbExitToOrigin(source.id, false)
    ExplorerWindows.finishSmbSpawn(
        source.id,
        source.displayName,
        fromHistory = fromHistory,
        fromLibrary = fromLibrary,
        fromSidePanel = navTab == null,
    )
    navigator.navigate(
        SmbBrowserScreenDestination(
            sourceId = source.id,
            initialRelativePath = "",
            fromHistory = fromHistory,
            fromLibrary = fromLibrary,
        ),
    ) { launchSingleTop = true }
}

private fun openWebDavRoot(
    navigator: DestinationsNavigator,
    source: WebDavSourceEntity,
    navTab: NavTabWindows.Tab?,
) {
    val fromHistory = navTab.fromHistoryFlag()
    val fromLibrary = navTab.fromLibraryFlag()
    com.hippo.ehviewer.webdav.MediaAccess.open(source)
    ExplorerWindows.prepareSpawn()
    BrowseSession.setWebDavSegments(source.id, emptyList())
    BrowseSession.setWebDavPhotoGrid(source.id, null)
    BrowseSession.setWebDavExitToOrigin(source.id, false)
    ExplorerWindows.finishWebDavSpawn(
        source.id,
        source.displayName,
        fromHistory = fromHistory,
        fromLibrary = fromLibrary,
        fromSidePanel = navTab == null,
    )
    navigator.navigate(
        WebDavBrowserScreenDestination(
            sourceId = source.id,
            initialRelativePath = "",
            fromHistory = fromHistory,
            fromLibrary = fromLibrary,
        ),
    ) { launchSingleTop = true }
}

private fun toggleFavorite(fav: FavoriteBrowseSource) {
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
        is FavoriteBrowseSource.Usb -> Unit
    }
}

private fun windowSourceName(
    window: ExplorerWindows.Window,
    roots: List<LibraryRootEntity>,
    smb: List<SmbSourceEntity>,
    webDav: List<WebDavSourceEntity>,
): String {
    val live = when (window.kind) {
        ExplorerWindows.Kind.Local ->
            roots.find { it.id == window.sourceId }?.displayName?.safFolderLabel()
        ExplorerWindows.Kind.Smb -> smb.find { it.id == window.sourceId }?.displayName
        ExplorerWindows.Kind.WebDav -> webDav.find { it.id == window.sourceId }?.displayName
    }
    return live?.takeIf { it.isNotBlank() } ?: window.sourceName
}

private fun windowRowTitle(window: ExplorerWindows.Window, source: String): String {
    if (window.relativePath.isBlank()) return source.ifBlank { window.title }
    return window.title.ifBlank { window.relativePath.substringAfterLast('/') }.serverDisplayPath()
}

private fun windowSubtitle(source: String, relativePath: String): String {
    if (relativePath.isBlank()) return source
    if (source.isBlank()) return relativePath.serverDisplayPath()
    return source + ExplorerWindows.SUBTITLE_SEP + relativePath.serverDisplayPath()
}
