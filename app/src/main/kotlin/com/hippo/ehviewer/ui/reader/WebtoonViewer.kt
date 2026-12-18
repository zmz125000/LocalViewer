package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.ReaderSession
import eu.kanade.tachiyomi.ui.reader.viewer.NavigationRegions
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import kotlin.math.roundToInt
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.EnabledZoomGestures
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.ZoomLimit
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.rememberZoomableState

@Composable
internal fun WebtoonViewer(
    tapPolicy: ReaderTapPolicy,
    stripState: WebtoonStripState,
    withGaps: Boolean,
    pageLoader: ReaderSession,
    navigator: () -> NavigationRegions,
    onSelectPage: (Page) -> Unit,
    onMenuRegionClick: () -> Unit,
    onPrevFolder: () -> Unit = {},
    onNextFolder: () -> Unit = {},
    onBack: () -> Unit = {},
    /**
     * Continuous horizontal strip (no page pairing): Strip mode or landscape webtoon horizontal.
     * Laid out right-to-left when [horizontalRtl] is true, left-to-right when false.
     */
    horizontal: Boolean = false,
    /** Horizontal strip scroll direction: true = RTL (page 0 on right), false = LTR (page 0 on left). */
    horizontalRtl: Boolean = true,
    /** Landscape dual-page vertical webtoon: paired spreads stacked vertically with no dual-page gap. */
    dualPage: Boolean = false,
    /** First page is a solo landscape cover when [dualPage] is true. */
    landscapeCover: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    @Suppress("NAME_SHADOWING")
    val onMenuRegionClick by rememberUpdatedState(onMenuRegionClick)
    // Snapshot size drives item count; do not capture a stale pages list length.
    val pageCount = pageLoader.size
    val items = pageLoader.pages
    val zoomableState = rememberZoomableState(zoomSpec = WebtoonZoomSpec)
    val density = LocalDensity.current
    val isRtl = horizontal && horizontalRtl
    val paddingPercent by Settings.webtoonSidePadding.collectAsState()
    // Viewport from onSizeChanged only (not layoutInfo). Reading layoutInfo inside strip
    // items recomposes every scroll frame; landscape dual shows many narrow pages so that
    // thrash is much worse than portrait webtoon (1–2 tall items).
    var viewportPx by remember { mutableStateOf(IntSize.Zero) }
    val viewportSize = remember(viewportPx) {
        Size(viewportPx.width.toFloat(), viewportPx.height.toFloat())
    }
    val sidePadding = with(density) {
        val edge = if (horizontal) viewportPx.height else viewportPx.width
        (edge * paddingPercent / 100f).toDp()
    }
    val doubleTapListener = remember(navigator, onPrevFolder, onNextFolder, onBack, isRtl, viewportSize) {
        GalleryDoubleTap(
            isRtl = isRtl,
            getViewportSize = {
                viewportSize.takeIf { it != Size.Zero } ?: Size.Zero
            },
            getNavigator = navigator,
            onPrevFolder = onPrevFolder,
            onNextFolder = onNextFolder,
            onBack = onBack,
        )
    }
    val taps = rememberReaderTaps(doubleTapListener, tapPolicy)

    // At 1×: pinch only — one-finger drag belongs to WebtoonStrip.
    // When zoomed: pan + pinch so content can be moved; edge pass-through via Telephoto canPan.
    val zoomFraction = zoomableState.zoomFraction ?: 0f
    val zoomedIn = zoomFraction > 0.01f
    val gestures = if (zoomedIn) {
        EnabledZoomGestures.ZoomAndPan
    } else {
        EnabledZoomGestures(zoom = true, pan = false)
    }

    // While 2+ fingers are down, stop strip scroll so pinch can own the pointer stream.
    var multiTouch by remember { mutableStateOf(false) }
    val pressHoldZoom = rememberPressHoldZoom(
        zoomableState = zoomableState,
        onFallbackLongClick = { ofs ->
            val coord = if (horizontal) ofs.x else ofs.y
            val info = stripState.layoutInfo.visibleItemsInfo.find { item ->
                coord >= item.screenStart && coord < item.screenEnd
            }
            if (info != null) {
                if (dualPage) {
                    val (leftIdx, rightIdx) = dualLeftRight(info.index, pageCount, isRtl = false, cover = landscapeCover)
                    val left = leftIdx?.let { items.getOrNull(it) }
                    val right = rightIdx?.let { items.getOrNull(it) }
                    val w = viewportPx.width.takeIf { it > 0 } ?: stripState.layoutInfo.viewportSize.width
                    val picked = when {
                        left != null && right != null -> if (ofs.x < w / 2f) left else right
                        else -> left ?: right
                    }
                    picked?.let(onSelectPage)
                } else {
                    items.getOrNull(info.index)?.let(onSelectPage)
                }
            }
        },
    )

    var viewportBoundsInRoot by remember { mutableStateOf(Rect.Zero) }
    var settledViewportTick by remember { mutableIntStateOf(0) }
    @OptIn(FlowPreview::class)
    LaunchedEffect(zoomableState, stripState) {
        snapshotFlow {
            val t = zoomableState.contentTransformation
            val scale = if (!t.isSpecified) 1f else t.scale.scaleX.coerceAtLeast(1f)
            if (scale <= ZOOM_UPSCALE_THRESHOLD) {
                0L
            } else {
                val offset = if (!t.isSpecified) Offset.Zero else t.offset
                val qx = (offset.x / 8f).roundToInt().toLong()
                val qy = (offset.y / 8f).roundToInt().toLong()
                val qScale = (scale * 100f).roundToInt().toLong()
                val scroll = stripState.firstVisibleItemIndex.toLong() * 100_000L +
                    (stripState.firstVisibleItemScrollOffset / 8).toLong()
                (qScale shl 48) xor (qx shl 32) xor (qy shl 16) xor scroll
            }
        }
            .distinctUntilChanged()
            .debounce(120)
            .collect {
                settledViewportTick++
            }
    }

    val listModifier = modifier
        .readerFastTaps(taps, onMenuRegionClick)
        .onGloballyPositioned { viewportBoundsInRoot = it.boundsInRoot() }
        .onSizeChanged { size ->
            if (size != viewportPx) viewportPx = size
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    multiTouch = event.changes.count { it.pressed } >= 2
                }
            }
        }
        .then(pressHoldZoom.releaseModifier)
        .readerZoomable(
            state = zoomableState,
            gestures = gestures,
            onClick = { offset ->
                scope.launch {
                    with(stripState) {
                        // Prefer stable size; fall back to layoutInfo only for the tap gesture.
                        val w = viewportPx.width.takeIf { it > 0 }
                            ?: layoutInfo.viewportSize.width
                        val h = viewportPx.height.takeIf { it > 0 }
                            ?: layoutInfo.viewportSize.height
                        if (w <= 0 || h <= 0) return@with
                        val (x, y) = offset
                        // Index++ = next page. With physical RTL horizontal, that is still scrollRight().
                        // LEFT/RIGHT zones flip in RTL so the left side advances (manga).
                        when (navigator().getAction(Offset(x / w, y / h))) {
                            NavigationRegion.MENU -> if (taps.listener == null) onMenuRegionClick()
                            NavigationRegion.NEXT -> {
                                if (horizontal) scrollRight() else scrollDown()
                            }
                            NavigationRegion.PREV -> {
                                if (horizontal) scrollLeft() else scrollUp()
                            }
                            NavigationRegion.RIGHT -> {
                                when {
                                    !horizontal -> scrollDown()
                                    isRtl -> scrollLeft()
                                    else -> scrollRight()
                                }
                            }
                            NavigationRegion.LEFT -> {
                                when {
                                    !horizontal -> scrollUp()
                                    isRtl -> scrollRight()
                                    else -> scrollLeft()
                                }
                            }
                        }
                    }
                }
            },
            onLongClick = pressHoldZoom.onLongClick,
            taps = taps,
        )

    val gap = if (withGaps) 15.dp else 0.dp
    val contentScale = if (horizontal) ContentScale.FillHeight else ContentScale.FillWidth
    val cacheFraction = if (horizontal) WEBTOON_HORIZONTAL_CACHE_FRACTION else SCROLL_FRACTION
    val itemCount = if (dualPage) dualSpreadCount(pageCount, landscapeCover) else pageCount
    val stripWidthPx = if (dualPage) {
        (viewportPx.width - with(density) { (sidePadding * 2).toPx() }).coerceAtLeast(0f)
    } else {
        0f
    }

    // key axis/layout so vertical ↔ horizontal ↔ dual ↔ RTL swaps do not reuse incompatible item measure.
    val scrollSettled = remember(stripState) { { !stripState.isScrollInProgress } }
    readerDrawScaleProvider(
        state = zoomableState,
        scrollSettled = scrollSettled,
        viewportBounds = { viewportBoundsInRoot },
        viewportSettledTick = { settledViewportTick },
    ) {
        key(horizontal, isRtl, dualPage, landscapeCover) {
            WebtoonStrip(
                state = stripState,
                itemCount = itemCount,
                horizontal = horizontal,
                userScrollEnabled = !multiTouch,
                reverseLayout = horizontalRtl,
                sidePadding = sidePadding,
                gap = gap,
                cacheFraction = cacheFraction,
                key = { index ->
                    if (dualPage) {
                        dualFirstPageIndex(index, landscapeCover)
                    } else {
                        items.getOrNull(index)?.index ?: index
                    }
                },
                isSizeStable = { index ->
                    if (dualPage) {
                        val (leftIdx, rightIdx) = dualLeftRight(index, pageCount, isRtl = false, cover = landscapeCover)
                        val leftOk = leftIdx == null || items.getOrNull(leftIdx)?.let { it.layoutWidth > 0 && it.layoutHeight > 0 } == true
                        val rightOk = rightIdx == null || items.getOrNull(rightIdx)?.let { it.layoutWidth > 0 && it.layoutHeight > 0 } == true
                        (leftIdx != null || rightIdx != null) && leftOk && rightOk
                    } else {
                        val page = items.getOrNull(index)
                        page != null && page.layoutWidth > 0 && page.layoutHeight > 0
                    }
                },
                modifier = listModifier,
            ) { index ->
                if (dualPage) {
                    val (leftIdx, rightIdx) = dualLeftRight(index, pageCount, isRtl = false, cover = landscapeCover)
                    val leftPage = leftIdx?.let { items.getOrNull(it) }
                    val rightPage = rightIdx?.let { items.getOrNull(it) }
                    if (leftPage != null && rightPage != null) {
                        val leftAspect = spreadAspect(leftPage)
                        val rightAspect = spreadAspect(rightPage)
                        val combinedAspect = (leftAspect + rightAspect).coerceAtLeast(0.01f)
                        val rowHeightPx = if (stripWidthPx > 0f) stripWidthPx / combinedAspect else 0f
                        val leftCell = if (stripWidthPx > 0f) {
                            Size((stripWidthPx * leftAspect / combinedAspect).coerceAtLeast(1f), rowHeightPx.coerceAtLeast(1f))
                        } else {
                            Size.Zero
                        }
                        val rightCell = if (stripWidthPx > 0f) {
                            Size((stripWidthPx * rightAspect / combinedAspect).coerceAtLeast(1f), rowHeightPx.coerceAtLeast(1f))
                        } else {
                            Size.Zero
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().aspectRatio(combinedAspect),
                        ) {
                            PagerItem(
                                page = leftPage,
                                pageLoader = pageLoader,
                                contentScale = ContentScale.Fit,
                                viewportSize = leftCell,
                                modifier = Modifier.weight(leftAspect).fillMaxHeight(),
                            )
                            PagerItem(
                                page = rightPage,
                                pageLoader = pageLoader,
                                contentScale = ContentScale.Fit,
                                viewportSize = rightCell,
                                modifier = Modifier.weight(rightAspect).fillMaxHeight(),
                            )
                        }
                    } else {
                        val page = leftPage ?: rightPage ?: return@WebtoonStrip
                        PagerItem(
                            page = page,
                            pageLoader = pageLoader,
                            contentScale = ContentScale.FillWidth,
                            viewportSize = viewportSize,
                        )
                    }
                } else {
                    val page = items.getOrNull(index) ?: return@WebtoonStrip
                    PagerItem(
                        page = page,
                        pageLoader = pageLoader,
                        contentScale = contentScale,
                        viewportSize = viewportSize,
                        horizontalStrip = horizontal,
                        modifier = if (horizontal) Modifier.fillMaxHeight() else Modifier,
                    )
                }
            }
        }
    }
}

private val WebtoonZoomSpec = ZoomSpec(
    maximum = ZoomLimit(factor = 3f),
    minimum = ZoomLimit(factor = 1f, overzoomEffect = OverzoomEffect.Disabled),
)
