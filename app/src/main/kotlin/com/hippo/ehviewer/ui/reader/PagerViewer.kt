package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.zIndex
import arrow.core.partially1
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageStatus
import com.hippo.ehviewer.gallery.ReaderSession
import com.hippo.ehviewer.gallery.statusObserved
import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import eu.kanade.tachiyomi.ui.reader.viewer.NavigationRegions
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import kotlin.contracts.contract
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.Viewport
import me.saket.telephoto.zoomable.ZoomLimit
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.spatial.CoordinateSpace
import me.saket.telephoto.zoomable.zoomable

@Composable
fun PagerViewer(
    pagerState: PagerState,
    isRtl: Boolean,
    isVertical: Boolean,
    pageLoader: ReaderSession,
    navigator: () -> NavigationRegions,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    onPrevFolder: () -> Unit = {},
    onNextFolder: () -> Unit = {},
    onBack: () -> Unit = {},
    /**
     * Landscape dual: each pager slot is a two-page spread.
     * Used for LTR, RTL, and Vertical (same pairing; Vertical scrolls up/down between spreads).
     */
    dualPage: Boolean = false,
    /** Persisted landscape first page: slot 0 is that page alone. */
    landscapeCover: Boolean = false,
    modifier: Modifier = Modifier,
    slideshowAutoScroll: SlideshowAutoScrollState? = null,
) {
    val scope = rememberCoroutineScope()
    // Real page count for content; pager pageCount (spread or page) comes from [pagerState].
    val realPageCount = pageLoader.size
    val items = pageLoader.pages
    val readingMode by Settings.readingMode.collectAsState()
    val slideshow = readingMode == ReadingModeType.SLIDESHOW.prefValue
    val scaleType = slideshowScaleType()
    val dualPageGap by Settings.dualPageGap.collectAsState()
    val landscapeZoom by Settings.landscapeZoom.collectAsState()
    val autoRotateMode = slideshowAutoRotateMode()
    val zoomStart by Settings.zoomStart.collectAsState()
    val alignment = if (slideshowAutoScroll != null) AbsoluteAlignment.Left else Alignment.fromPreferences(zoomStart, isRtl, isVertical)
    val layoutSize by remember(pagerState) {
        derivedStateOf {
            pagerState.layoutInfo.viewportSize.toSize()
        }
    }
    val doubleTap = remember(isRtl, navigator, onPrevFolder, onNextFolder, onBack) {
        doubleTapAction(
            isRtl = isRtl,
            getViewportSize = {
                // Prefer live pager viewport; fall back to last known layoutSize
                val live = pagerState.layoutInfo.viewportSize.toSize()
                if (live != Size.Zero) live else layoutSize
            },
            getNavigator = navigator,
            onPrevFolder = onPrevFolder,
            onNextFolder = onNextFolder,
            onBack = onBack,
        )
    }
    // Vertical is never RTL; dual spreads still use LTR left/right order.
    val dualRtl = isRtl && !isVertical
    val canScroll = realPageCount > 0

    @Composable
    fun RenderSlot(index: Int) {
        if (dualPage) {
            val (leftIdx, rightIdx) = dualLeftRight(index, realPageCount, dualRtl, landscapeCover)
            val left = leftIdx?.let { items.getOrNull(it) }
            val right = rightIdx?.let { items.getOrNull(it) }
            if (left == null && right == null) return
            DualPageContainer(
                leftPage = left,
                rightPage = right,
                pageLoader = pageLoader,
                isRtl = dualRtl,
                // Pan the full spread; separate cropped cells cannot share a scroll path.
                gap = dualPageGap && slideshowAutoScroll == null,
                scaleType = scaleType,
                landscapeZoom = landscapeZoom,
                autoRotateMode = autoRotateMode,
                alignment = alignment,
                layoutSize = layoutSize,
                navigator = navigator,
                pagerState = pagerState,
                slot = index,
                slideshowAutoScroll = slideshowAutoScroll,
                onSelectPage = onSelectPage,
                onMenuRegionClick = onMenuRegionClick,
                onDoubleClick = doubleTap,
                scope = scope,
            )
        } else {
            val page = items.getOrNull(index) ?: return
            PageContainer(
                page = page,
                pageLoader = pageLoader,
                isRtl = if (isVertical) false else isRtl,
                scaleType = scaleType,
                landscapeZoom = landscapeZoom,
                autoRotateMode = autoRotateMode,
                alignment = alignment,
                layoutSize = layoutSize,
                navigator = navigator,
                pagerState = pagerState,
                slot = index,
                slideshowAutoScroll = slideshowAutoScroll,
                onSelectPage = onSelectPage,
                onMenuRegionClick = onMenuRegionClick,
                onDoubleClick = doubleTap,
                scope = scope,
            )
        }
    }

    val transitionModifier = pagerTransitionModifier(pagerState, pageLoader, dualPage, landscapeCover)
    val background by collectBackgroundColorAsState()
    val card = transitionModifier.type == PageTransitionType.CARD
    val liveDrag = card || (!slideshow && transitionModifier.type == PageTransitionType.DEFAULT)
    val pivot = remember(pagerState, isVertical) { mutableStateOf(TransformOrigin.Center) }
    // A drag and its fling can be separate scrolls. Only change the origin at a
    // page boundary, never when the pager switches currentPage midway through.
    var origin by remember(pagerState, card) { mutableStateOf(pagerState.currentPage) }
    LaunchedEffect(pagerState, card) {
        if (!card) return@LaunchedEffect
        snapshotFlow {
            pagerState.currentPage.takeIf { pagerState.currentPageOffsetFraction == 0f }
        }.collect { page -> if (page != null) origin = page }
    }
    val front by remember(pagerState, card) {
        derivedStateOf {
            cardFrontPage(origin, pagerState.currentPage, pagerState.currentPageOffsetFraction)
        }
    }
    val slotContents = remember(pagerState, pageLoader) { mutableMapOf<Int, @Composable () -> Unit>() }
    val currentRenderSlot by rememberUpdatedState<@Composable (Int) -> Unit>({ RenderSlot(it) })

    @Composable
    fun SpreadOrPage(index: Int) {
        val content = slotContents.getOrPut(index) { movableContentOf { currentRenderSlot(index) } }
        if (!card) {
            content()
            return
        }
        val outgoing = index == front
        Box(
            Modifier.fillMaxSize().zIndex(if (outgoing) 1f else 0f).graphicsLayer {
                val distance = (pagerState.currentPage - index) + pagerState.currentPageOffsetFraction
                val direction = if (dualRtl) 1f else -1f
                if (outgoing) {
                    // The pager supplies translation. Tilt around the touch point so the top leads.
                    transformOrigin = pivot.value
                    val along = if (isVertical) size.height else size.width
                    val across = if (isVertical) size.width else size.height
                    rotationZ = cardTilt(distance * direction, along, across)
                    clip = true
                } else if (abs(distance) >= 1f) {
                    alpha = 0f
                } else {
                    // Reveal the image behind transparent letterboxing without a flash at rest.
                    alpha = ((1f - abs(distance)) * 8f).coerceIn(0f, 1f)
                    // Cancel the adjacent page's placement so it stays still beneath the card.
                    if (isVertical) {
                        translationY = distance * size.height
                    } else {
                        translationX = -direction * distance * size.width
                    }
                }
            },
        ) {
            content()
        }
    }
    val cardTouch = if (card) {
        Modifier.pointerInput(pagerState, isVertical) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!pagerState.isScrollInProgress && size.width > 0 && size.height > 0) {
                    pivot.value = TransformOrigin(
                        (down.position.x / size.width).coerceIn(0.2f, 0.8f),
                        (down.position.y / size.height).coerceIn(0.2f, 0.8f),
                    )
                }
            }
        }
    } else {
        Modifier
    }
    Box(
        modifier = modifier.then(cardTouch).readerDiscretePageSwipes(
            enabled = canScroll && !liveDrag,
            vertical = isVertical,
            rtl = isRtl,
            pager = pagerState,
            scope = scope,
        ),
    ) {
        if (isVertical) {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().then(transitionModifier.modifier),
                beyondViewportPageCount = 1,
                userScrollEnabled = canScroll && liveDrag,
                key = { if (dualPage) dualFirstPageIndex(it, landscapeCover) else it },
            ) { index ->
                if (transitionModifier.outgoingPage != index) SpreadOrPage(index)
            }
        } else {
            val isRtlLayout = LocalLayoutDirection.current == LayoutDirection.Rtl
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().then(transitionModifier.modifier),
                beyondViewportPageCount = 1,
                reverseLayout = isRtl xor isRtlLayout,
                userScrollEnabled = canScroll && liveDrag,
                key = { if (dualPage) dualFirstPageIndex(it, landscapeCover) else it },
            ) { index ->
                if (transitionModifier.outgoingPage != index) SpreadOrPage(index)
            }
        }
        transitionModifier.outgoingPage?.let { outgoing ->
            Box(
                modifier = Modifier.matchParentSize().then(transitionModifier.outgoingModifier).background(background),
            ) {
                SpreadOrPage(outgoing)
            }
        }
    }
}

/**
 * Two pages side-by-side (or one centered when the spread has a single page).
 * One zoom state for the whole spread; long-press picks left/right by x.
 */
@Composable
private fun DualPageContainer(
    leftPage: Page?,
    rightPage: Page?,
    pageLoader: ReaderSession,
    isRtl: Boolean,
    gap: Boolean,
    scaleType: Int,
    landscapeZoom: Boolean,
    autoRotateMode: Int,
    alignment: Alignment.Horizontal,
    layoutSize: Size,
    navigator: () -> NavigationRegions,
    pagerState: PagerState,
    slot: Int,
    slideshowAutoScroll: SlideshowAutoScrollState?,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    onDoubleClick: DoubleClickToZoomListener,
    scope: CoroutineScope,
) {
    @Suppress("NAME_SHADOWING")
    val isRtl by rememberUpdatedState(isRtl)

    @Suppress("NAME_SHADOWING")
    val onMenuRegionClick by rememberUpdatedState(onMenuRegionClick)
    val zoomableState = rememberZoomableState(zoomSpec = PagerZoomSpec)
    var zoomConfigured by remember { mutableStateOf(false) }
    val solo = leftPage != null && rightPage == null || leftPage == null && rightPage != null
    val halfSize = if (layoutSize == Size.Zero) {
        Size.Zero
    } else {
        Size(layoutSize.width / 2f, layoutSize.height)
    }
    val leftAspect = spreadAspect(leftPage)
    val rightAspect = spreadAspect(rightPage)
    val combinedAspect = (leftAspect + rightAspect).coerceAtLeast(0.01f)
    val fittedSpread = if (layoutSize == Size.Zero) {
        Size.Zero
    } else {
        fitSpreadSize(combinedAspect, layoutSize)
    }
    val leftDecoded = spreadDecodedSize(leftPage)
    val rightDecoded = spreadDecodedSize(rightPage)
    // Glued pair at decoded pixels. Visual row must match this or small pages
    // letterbox in fitted cells and sit on the left/right instead of together.
    val unscaledSpread = if (solo) {
        val raw = leftDecoded ?: rightDecoded
        if (raw != null && layoutSize != Size.Zero) {
            fitDisplaySize(raw, shouldAutoRotate(raw, layoutSize, autoRotateMode))
        } else {
            fittedSpread
        }
    } else {
        unscaledSpreadSize(leftDecoded, rightDecoded, leftAspect, rightAspect)
            .takeIf { it != Size.Zero } ?: fittedSpread
    }
    // 4096 ↔ file resolution keeps this size. A new content location cancels the pinch
    // and the pager turns the page.
    val zoomSpread = rememberStableZoomSize(unscaledSpread)

    if (layoutSize != Size.Zero) {
        if (gap) {
            zoomableState.contentScale = ContentScale.Fit
            LaunchedEffect(layoutSize, alignment) {
                zoomConfigured = false
                zoomableState.configurePagerZoom(layoutSize, layoutSize, ContentScale.Fit, alignment, autoLandscapeZoom = false)
                zoomConfigured = true
            }
        } else {
            val rotate = solo && run {
                val raw = leftDecoded ?: rightDecoded
                raw != null && shouldAutoRotate(raw, layoutSize, autoRotateMode)
            }
            val contentScale = ContentScale.fromPreferences(scaleType, zoomSpread, layoutSize)
            zoomableState.contentScale = contentScale
            LaunchedEffect(zoomSpread, contentScale, alignment, layoutSize, landscapeZoom, rotate, slideshowAutoScroll) {
                zoomConfigured = false
                zoomableState.configurePagerZoom(
                    size = zoomSpread,
                    viewport = layoutSize,
                    scale = contentScale,
                    alignment = alignment,
                    autoLandscapeZoom = slideshowAutoScroll == null && landscapeZoom && !rotate && contentScale == ContentScale.Fit && zoomSpread.width > zoomSpread.height,
                )
                zoomConfigured = true
            }
        }
    }

    SlideshowAutoScroll(slideshowAutoScroll, slot, pagerState, listOfNotNull(leftPage, rightPage), zoomableState, layoutSize, zoomConfigured)

    val onLongClick: (Offset) -> Unit = { offset ->
        val page = when {
            solo -> leftPage ?: rightPage
            !gap && layoutSize.width > 0f -> {
                if (offset.x < spreadGutterX(leftAspect, rightAspect, layoutSize)) leftPage else rightPage
            }
            offset.x < layoutSize.width / 2f -> leftPage
            else -> rightPage
        }
        if (page != null) onSelectPage(page)
    }
    val onTap: ZoomableState?.(Offset) -> Unit = { offset ->
        scope.launch {
            with(pagerState) {
                val size = layoutInfo.viewportSize.toSize()
                val (w, h) = size
                val (x, y) = offset
                val distance = size.width
                val bounds = size.toRect()
                when (navigator().getAction(Offset(x / w, y / h))) {
                    NavigationRegion.MENU -> onMenuRegionClick()
                    NavigationRegion.NEXT -> {
                        val canPan = if (isRtl) panRight(distance, bounds) else panLeft(distance, bounds)
                        if (!canPan) moveToNext()
                    }
                    NavigationRegion.PREV -> {
                        val canPan = if (isRtl) panLeft(distance, bounds) else panRight(distance, bounds)
                        if (!canPan) moveToPrevious()
                    }
                    NavigationRegion.RIGHT -> {
                        if (!panLeft(distance, bounds)) {
                            if (isRtl) moveToPrevious() else moveToNext()
                        }
                    }
                    NavigationRegion.LEFT -> {
                        if (!panRight(distance, bounds)) {
                            if (isRtl) moveToNext() else moveToPrevious()
                        }
                    }
                }
            }
        }
    }

    val currentOnTap by rememberUpdatedState(onTap)
    val pressHoldZoom = rememberPressHoldZoom(zoomableState, onFallbackLongClick = onLongClick)
    val hasLongClick = pressHoldZoom.onLongClick != null
    val currentFallbackLongClick by rememberUpdatedState(pressHoldZoom.onLongClick)
    readerDrawScaleProvider(zoomableState) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(hasLongClick) {
                    detectTapGestures(
                        onLongPress = if (hasLongClick) ({ currentFallbackLongClick?.invoke(it) }) else null,
                        onTap = { currentOnTap(null, it) },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val zoomMod = pressHoldZoom.releaseModifier.zoomable(
                state = zoomableState,
                onClick = onTap.partially1(zoomableState),
                onLongClick = pressHoldZoom.onLongClick,
                onDoubleClick = onDoubleClick,
            )
            if (solo) {
                val page = leftPage ?: rightPage!!
                // Odd last page: full-viewport single page (same as pre-gap). Zoom viewport
                // must be the pager slot, matching paired pages after the pinch-zoom fix.
                Box(
                    modifier = Modifier.fillMaxSize().then(zoomMod),
                    contentAlignment = Alignment.Center,
                ) {
                    PagerItem(
                        page = page,
                        pageLoader = pageLoader,
                        contentScale = if (gap && scaleType == 7) ContentScale.Crop else ContentScale.Inside,
                        modifier = Modifier.fillMaxSize(),
                        viewportSize = layoutSize,
                    )
                }
            } else if (gap) {
                Row(
                    modifier = Modifier.fillMaxSize().then(zoomMod),
                ) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (leftPage != null) {
                            PagerItem(
                                page = leftPage,
                                pageLoader = pageLoader,
                                contentScale = if (scaleType == 7) ContentScale.Crop else ContentScale.Fit,
                                viewportSize = halfSize,
                            )
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (rightPage != null) {
                            PagerItem(
                                page = rightPage,
                                pageLoader = pageLoader,
                                contentScale = if (scaleType == 7) ContentScale.Crop else ContentScale.Fit,
                                viewportSize = halfSize,
                            )
                        }
                    }
                }
            } else {
                val spreadPx = insideSpreadSize(zoomSpread, layoutSize).takeIf { it != Size.Zero }
                    ?: fittedSpread
                val leftCell = Size(
                    (spreadPx.width * leftAspect / combinedAspect).coerceAtLeast(1f),
                    spreadPx.height.coerceAtLeast(1f),
                )
                val rightCell = Size(
                    (spreadPx.width * rightAspect / combinedAspect).coerceAtLeast(1f),
                    spreadPx.height.coerceAtLeast(1f),
                )
                // Zoom viewport must be the full pager slot. Putting zoomable on the image
                // box made pinch-zoom scale inside the pair instead of the screen.
                Box(
                    modifier = Modifier.fillMaxSize().then(zoomMod),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        modifier = if (spreadPx != Size.Zero) {
                            Modifier.fixedPxSize(spreadPx)
                        } else {
                            Modifier.aspectRatio(combinedAspect, matchHeightConstraintsFirst = true)
                        },
                    ) {
                        if (leftPage != null) {
                            PagerItem(
                                page = leftPage,
                                pageLoader = pageLoader,
                                // Fill the unscaled cell (height-matched). Telephoto Fits the pair.
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.weight(leftAspect).fillMaxHeight(),
                                viewportSize = leftCell,
                            )
                        }
                        if (rightPage != null) {
                            PagerItem(
                                page = rightPage,
                                pageLoader = pageLoader,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.weight(rightAspect).fillMaxHeight(),
                                viewportSize = rightCell,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageContainer(
    page: Page,
    pageLoader: ReaderSession,
    isRtl: Boolean,
    scaleType: Int,
    landscapeZoom: Boolean,
    autoRotateMode: Int,
    alignment: Alignment.Horizontal,
    layoutSize: Size,
    navigator: () -> NavigationRegions,
    pagerState: PagerState,
    slot: Int,
    slideshowAutoScroll: SlideshowAutoScrollState?,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    onDoubleClick: DoubleClickToZoomListener,
    scope: CoroutineScope,
) {
    @Suppress("NAME_SHADOWING")
    val isRtl by rememberUpdatedState(isRtl)

    @Suppress("NAME_SHADOWING")
    val onMenuRegionClick by rememberUpdatedState(onMenuRegionClick)
    val zoomableState = rememberZoomableState(zoomSpec = PagerZoomSpec)
    var zoomConfigured by remember { mutableStateOf(false) }
    val status = page.statusObserved
    if (status is PageStatus.Ready && layoutSize != Size.Zero) {
        val raw = status.image.intrinsicSize.toSize()
        // Must match PagerItem / FitPageImage (shouldAutoRotate) so draw + contentLocation lockstep.
        val rotate = shouldAutoRotate(raw, layoutSize, autoRotateMode)
        val size = rememberStableZoomSize(fitDisplaySize(raw, rotate))
        val contentScale = ContentScale.fromPreferences(scaleType, size, layoutSize)
        zoomableState.contentScale = contentScale
        LaunchedEffect(size, contentScale, alignment, layoutSize, landscapeZoom, rotate, slideshowAutoScroll) {
            zoomConfigured = false
            zoomableState.configurePagerZoom(
                size = size,
                viewport = layoutSize,
                scale = contentScale,
                alignment = alignment,
                autoLandscapeZoom = slideshowAutoScroll == null && landscapeZoom && !rotate && contentScale == ContentScale.Fit && raw.width > raw.height,
            )
            zoomConfigured = true
        }
    }
    SlideshowAutoScroll(slideshowAutoScroll, slot, pagerState, listOf(page), zoomableState, layoutSize, zoomConfigured)

    val onLongClick = { _: Offset -> onSelectPage(page) }
    val onTap: ZoomableState?.(Offset) -> Unit = { offset ->
        scope.launch {
            with(pagerState) {
                // Don't use `layoutSize` as it may capture outdated value
                val size = layoutInfo.viewportSize.toSize()
                val (w, h) = size
                val (x, y) = offset
                val distance = size.width
                val bounds = size.toRect()
                when (navigator().getAction(Offset(x / w, y / h))) {
                    NavigationRegion.MENU -> onMenuRegionClick()
                    NavigationRegion.NEXT -> {
                        val canPan = if (isRtl) panRight(distance, bounds) else panLeft(distance, bounds)
                        if (!canPan) {
                            moveToNext()
                        }
                    }
                    NavigationRegion.PREV -> {
                        val canPan = if (isRtl) panLeft(distance, bounds) else panRight(distance, bounds)
                        if (!canPan) {
                            moveToPrevious()
                        }
                    }
                    NavigationRegion.RIGHT -> {
                        if (!panLeft(distance, bounds)) {
                            if (isRtl) moveToPrevious() else moveToNext()
                        }
                    }
                    NavigationRegion.LEFT -> {
                        if (!panRight(distance, bounds)) {
                            if (isRtl) moveToNext() else moveToPrevious()
                        }
                    }
                }
            }
        }
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val pressHoldZoom = rememberPressHoldZoom(zoomableState, onFallbackLongClick = onLongClick)
    val hasLongClick = pressHoldZoom.onLongClick != null
    val currentFallbackLongClick by rememberUpdatedState(pressHoldZoom.onLongClick)
    readerDrawScaleProvider(zoomableState) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PagerItem(
                page = page,
                pageLoader = pageLoader,
                contentScale = ContentScale.Inside,
                viewportSize = layoutSize,
                modifier = Modifier.pointerInput(hasLongClick) {
                    detectTapGestures(
                        onLongPress = if (hasLongClick) ({ currentFallbackLongClick?.invoke(it) }) else null,
                        onTap = { currentOnTap(null, it) },
                    )
                },
                contentModifier = pressHoldZoom.releaseModifier.zoomable(
                    state = zoomableState,
                    onClick = onTap.partially1(zoomableState),
                    onLongClick = pressHoldZoom.onLongClick,
                    onDoubleClick = onDoubleClick,
                ),
            )
        }
    }
}

private suspend fun ZoomableState?.panLeft(distance: Float, bounds: Rect): Boolean = if (canPan { it.right - bounds.right }) {
    panBy(Offset(-distance, 0f))
    true
} else {
    false
}

private suspend fun ZoomableState?.panRight(distance: Float, bounds: Rect): Boolean = if (canPan { bounds.left - it.left }) {
    panBy(Offset(distance, 0f))
    true
} else {
    false
}

private inline fun ZoomableState?.canPan(getRemaining: (Rect) -> Float): Boolean {
    // Contract so the nullable receiver smart-casts when this returns true.
    contract {
        returns(true) implies (this@canPan != null)
    }
    return this != null && Settings.navigateToPan.value &&
        getRemaining(with(coordinateSystem) { contentBounds(false).rectIn(CoordinateSpace.Viewport) }) > 1f
}

private val PagerZoomSpec = ZoomSpec(
    maximum = ZoomLimit(factor = 5f),
    minimum = ZoomLimit(factor = 1f, overzoomEffect = OverzoomEffect.Disabled),
)

/**
 * First decoded size wins while the aspect stays put. A 4096 px preview and the
 * file-resolution decode are the same photo, so telephoto must not rebuild zoom.
 */
@Composable
private fun rememberStableZoomSize(size: Size): Size {
    var locked by remember { mutableStateOf(Size.Zero) }
    if (size.width > 0f && size.height > 0f && !size.keepsZoomContent(locked)) {
        locked = size
    }
    return if (locked.width > 0f && locked.height > 0f) locked else size
}

/** Lay out [size] in pixels so the no-gap pair matches telephoto's unscaled content. */
private fun Modifier.fixedPxSize(size: Size) = layout { measurable, _ ->
    val w = size.width.roundToInt().coerceAtLeast(1)
    val h = size.height.roundToInt().coerceAtLeast(1)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) { placeable.place(0, 0) }
}

/** Placeholder / unknown page aspect (A4-ish), same as [PagerItem] default. */
private const val DUAL_PAGE_DEFAULT_ASPECT = 1 / 1.4125f

@Composable
private fun spreadDecodedSize(page: Page?): Size? {
    val decoded = (page?.statusObserved as? PageStatus.Ready)?.image?.intrinsicSize
    if (decoded != null && decoded.width > 0 && decoded.height > 0) {
        return Size(decoded.width.toFloat(), decoded.height.toFloat())
    }
    return null
}

@Composable
internal fun spreadAspect(page: Page?): Float {
    val decoded = spreadDecodedSize(page)
    if (decoded != null) {
        return decoded.width / decoded.height
    }
    if (page == null) return 0f
    return page.layoutAspect.takeIf { it > 0f } ?: DUAL_PAGE_DEFAULT_ASPECT
}

/** Own a discrete swipe once it crosses touch slop, cancelling child tap recognition. */
private fun Modifier.readerDiscretePageSwipes(
    enabled: Boolean,
    vertical: Boolean,
    rtl: Boolean,
    pager: PagerState,
    scope: CoroutineScope,
): Modifier = if (!enabled) {
    this
} else {
    pointerInput(vertical, rtl, pager) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var distance = 0f
            var crossDistance = 0f
            var cancelled = false
            var claimed = false
            do {
                // Children get first refusal for zoom/pan. Once we claim a page swipe,
                // consume its movement before their Final pass can recognize a tap.
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id }
                if (event.changes.size > 1) cancelled = true
                if (change != null) {
                    val delta = change.positionChangeIgnoreConsumed()
                    if (!claimed && delta != Offset.Zero && change.isConsumed) cancelled = true
                    distance += if (vertical) delta.y else delta.x
                    crossDistance += if (vertical) delta.x else delta.y
                    if (!cancelled && !claimed && abs(distance) > viewConfiguration.touchSlop) {
                        if (abs(distance) > abs(crossDistance)) claimed = true else cancelled = true
                    }
                    if (claimed && !cancelled) change.consume()
                }
            } while (event.changes.any { it.pressed })
            val threshold = maxOf(viewConfiguration.touchSlop * 2, (if (vertical) size.height else size.width) * 0.12f)
            if (claimed && !cancelled && abs(distance) >= threshold) {
                val forward = if (!vertical && rtl) distance > 0 else distance < 0
                scope.launch { if (forward) pager.moveToNext() else pager.moveToPrevious() }
            }
        }
    }
}
