package com.hippo.ehviewer.ui.reader

import android.graphics.drawable.Animatable
import android.view.Choreographer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.util.thenIf
import com.ehviewer.core.util.unreachable
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageStatus
import com.hippo.ehviewer.gallery.ReaderSession
import com.hippo.ehviewer.gallery.progressObserved
import com.hippo.ehviewer.gallery.statusObserved
import com.hippo.ehviewer.image.HiResTier
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.ui.tools.DrawablePainter
import com.hippo.ehviewer.util.AdsPlaceholderFile
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

@Composable
fun PagerItem(
    page: Page,
    pageLoader: ReaderSession,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    viewportSize: Size = Size.Zero,
    /** Landscape dual webtoon: height-driven width in a LazyRow. */
    horizontalStrip: Boolean = false,
    /** PDF and ebook pages stay on the platform blit. */
    allowDisplayScaler: Boolean = true,
    allowGrayscaleDithering: Boolean = true,
) {
    // Scheduling is driven by one ReaderNavigation from the viewport. This item only renders
    // status and owns a display pin; Compose retention no longer determines decode-ahead.
    val defaultError = stringResource(id = R.string.decode_image_error)
    val autoRotateMode = slideshowAutoRotateMode()
    val rawAspect = page.layoutAspect.takeIf { it > 0f } ?: DEFAULT_ASPECT
    val aspect = if (
        page.layoutWidth > 0 &&
        page.layoutHeight > 0 &&
        shouldAutoRotate(IntSize(page.layoutWidth, page.layoutHeight), viewportSize, autoRotateMode)
    ) {
        (1f / rawAspect).coerceAtLeast(0.01f)
    } else {
        rawAspect
    }
    val placeholderMod = if (horizontalStrip) {
        modifier.fillMaxHeight().aspectRatio(aspect, matchHeightConstraintsFirst = true)
    } else {
        modifier.fillMaxWidth().aspectRatio(aspect)
    }
    when (val state = page.statusObserved) {
        // Cache-window / pager-neighbour items stay composed after a scroll. They are
        // Queued (no work) — an indeterminate wavy indicator is an InfiniteTransition
        // that keeps running off-screen (~17% CPU at 60fps). Keep the aspect box only.
        is PageStatus.Queued -> Spacer(modifier = placeholderMod)
        is PageStatus.Loading -> {
            var spinnerVisible by remember { mutableStateOf(true) }
            Box(
                modifier = placeholderMod.onVisibilityChanged(
                    minDurationMs = 0,
                    minFractionVisible = MIN_ONSCREEN_FRACTION,
                ) { spinnerVisible = it },
                contentAlignment = Alignment.Center,
            ) {
                if (spinnerVisible) {
                    val animatedProgress by animateFloatAsState(
                        targetValue = state.progressObserved,
                        animationSpec = WavyProgressIndicatorDefaults.ProgressAnimationSpec,
                        label = "progress",
                    )
                    if (animatedProgress > 0f) {
                        CircularWavyProgressIndicator(progress = { animatedProgress })
                    } else {
                        CircularWavyProgressIndicator()
                    }
                }
            }
        }
        is PageStatus.Ready -> {
            val image = state.image
            val optimize by Settings.readerHiResOptimize.collectAsState()
            val drawScale = LocalReaderDrawScale.current
            val zoomSettled = LocalReaderZoomSettled.current
            val scrollSettled = LocalReaderScrollSettled.current
            val viewportBounds = LocalReaderViewportBounds.current
            val viewportSettledTick = LocalReaderViewportSettledTick.current
            var pageCoordinates by remember(page.index) { mutableStateOf<LayoutCoordinates?>(null) }
            // Kernel cache scale. Updated when the pinch and settle animation stop,
            // not on each zoom frame, so the shader does not run during the gesture.
            // Off-screen pages stay at 1x so zoomed upscale only bakes pages in the viewport.
            val settledZoom = remember { mutableFloatStateOf(1f) }
            var inViewport by remember(page.index) { mutableStateOf(true) }
            var painter by remember { mutableStateOf<Painter?>(null) }
            LaunchedEffect(drawScale, zoomSettled, viewportBounds, viewportSettledTick) {
                // Pinch changes scale every frame and does not set the animation flag.
                // collectLatest drops that stream. A fling or double-tap keeps the flag
                // set until the final scale, then one bake runs.
                snapshotFlow {
                    val settled = zoomSettled()
                    val scale = drawScale()
                    val tick = viewportSettledTick()
                    val bounds = viewportBounds()
                    val visible = if (bounds.isEmpty) {
                        inViewport
                    } else {
                        val coords = pageCoordinates
                        coords != null && coords.isAttached && coords.boundsInRoot().overlaps(bounds)
                    }
                    Triple(settled, scale, visible to tick)
                }.collectLatest { (settled, scale, visTick) ->
                    if (!settled) return@collectLatest
                    val (visible, _) = visTick
                    delay(ZOOM_CACHE_SETTLE_MS)
                    val rawZoom = scale?.takeIf { it.isFinite() && it > 0f } ?: 1f
                    val zoom = if (rawZoom > ZOOM_UPSCALE_THRESHOLD) {
                        if (visible) rawZoom else 1f
                    } else {
                        1f
                    }
                    if (settledZoom.floatValue > ZOOM_UPSCALE_THRESHOLD && zoom <= ZOOM_UPSCALE_THRESHOLD && !visible) {
                        (painter as? BitmapPainter)?.releaseCache()
                    }
                    if (settledZoom.floatValue != zoom) settledZoom.floatValue = zoom
                }
            }
            // Defer new GPU scaler bakes while the webtoon strip is actively scrolling/flinging.
            val scalerBakeAllowed = remember { mutableStateOf(scrollSettled()) }
            LaunchedEffect(scrollSettled) {
                snapshotFlow { scrollSettled() }.collectLatest { settled ->
                    if (!settled) {
                        scalerBakeAllowed.value = false
                    } else {
                        delay(SCROLL_CACHE_SETTLE_MS)
                        scalerBakeAllowed.value = true
                    }
                }
            }
            val fullFlow = remember(page.index, pageLoader) { pageLoader.hiResFullFlow(page.index) }
            val full by fullFlow.collectAsState()
            var zoomPast by remember(page.index) { mutableStateOf(false) }
            // File resolution stays beside the 4096 preview. Pinch switches painters.
            val display = if (zoomPast && full != null) full!! else image
            // Keep the previous painter until the replacement is ready. Clearing it
            // removes zoomable for a frame, and the pager turns the page.
            val shown = remember { ShownImage() }
            val upscale by Settings.readerUpscaleFilter.collectAsState()
            val downscale by Settings.readerDownscaleFilter.collectAsState()
            val upscaleLimit by Settings.readerUpscaleLimit.collectAsState()
            val upMode = remember { mutableIntStateOf(upscale) }
            val downMode = remember { mutableIntStateOf(downscale) }
            val limitUpscale = remember { mutableStateOf(upscaleLimit) }
            upMode.intValue = upscale
            downMode.intValue = downscale
            limitUpscale.value = upscaleLimit
            // The 4096 page stays pinned while this item is composed. Showing the
            // original used to drop that pin, the cache recycled it, and the next
            // scroll decoded the preview again.
            DisposableEffect(image) {
                val held = image.pin()
                onDispose {
                    if (held) image.releaseAfterFrames()
                }
            }
            DisposableEffect(shown) {
                onDispose {
                    val current = shown.image
                    val retiring = shown.retiring
                    shown.image = null
                    shown.retiring = null
                    // The display list can sample this bitmap for a frame after the page leaves.
                    current.releaseAfterFrames()
                    retiring.releaseAfterFrames()
                }
            }
            DisposableEffect(painter) {
                val held = painter as? BitmapPainter
                onDispose {
                    // The outgoing frame can still draw this painter. Drop the kernel
                    // layer on the frame after that, once the blit is gone.
                    if (held == null) return@onDispose
                    val choreographer = Choreographer.getInstance()
                    choreographer.postFrameCallback {
                        choreographer.postFrameCallback { held.releaseCache() }
                    }
                }
            }
            LaunchedEffect(display) {
                if (!display.pin()) {
                    // Recycled / dead image still marked Ready — force a clean reload.
                    if (painter == null) pageLoader.retryPage(page.index)
                    return@LaunchedEffect
                }
                val previous = shown.image
                shown.image = display
                painter = display.toPainter(
                    upMode,
                    downMode,
                    limitUpscale,
                    allowDisplayScaler,
                    settledZoom,
                    scalerBakeAllowed,
                )
                if (previous != null && previous !== display) {
                    // The display list can sample the old bitmap for a frame after the swap.
                    shown.retiring = previous
                    try {
                        withFrameNanos { }
                        withFrameNanos { }
                    } finally {
                        if (shown.retiring === previous) {
                            shown.retiring = null
                            previous.unpin()
                        }
                    }
                }
                awaitCancellation()
            }
            if (optimize && image.hiResTier == HiResTier.Preview) {
                LaunchedEffect(image, viewportSize, contentScale, horizontalStrip) {
                    snapshotFlow {
                        val scale = drawScale() ?: return@snapshotFlow null
                        val src = image.intrinsicSize
                        if (src.width <= 0 || src.height <= 0 || viewportSize == Size.Zero) {
                            return@snapshotFlow null
                        }
                        val factor = contentScale.computeScaleFactor(
                            Size(src.width.toFloat(), src.height.toFloat()),
                            viewportSize,
                        )
                        val destLong = max(
                            src.width * factor.scaleX,
                            src.height * factor.scaleY,
                        )
                        // Allow for rounding when the screen-sized preview fits at zoom 1.
                        zoomPastHiResPreview(destLong, scale, image.hiResPreviewEdge + 2)
                    }.filterNotNull().distinctUntilChanged().collect { zoomPast = it }
                }
                LaunchedEffect(zoomPast, inViewport) {
                    if (zoomPast && inViewport) pageLoader.retainHiResFull(page.index)
                }
                LaunchedEffect(page.index) {
                    var seen = false
                    snapshotFlow { inViewport }
                        .debounce(200)
                        .collect { visible ->
                            if (visible) {
                                seen = true
                            } else if (seen) {
                                pageLoader.releaseHiResFull(page.index)
                            }
                        }
                }
                DisposableEffect(page.index) {
                    onDispose { pageLoader.releaseHiResFull(page.index) }
                }
            }
            DisposableEffect(page, painter) {
                page.displayReadyFlow.value = painter != null
                onDispose { page.displayReadyFlow.value = false }
            }
            LaunchedEffect(painter, inViewport) {
                if (!inViewport) (painter as? BitmapPainter)?.onHidden()
            }
            painter?.let { painter ->
                val drawable = (painter as? DrawablePainter)?.drawable
                val imgSize = image.intrinsicSize
                val rotate = shouldAutoRotate(imgSize, viewportSize, autoRotateMode)
                val clockwise = isAutoRotateClockwise(autoRotateMode)
                val displayedImage = shown.image ?: image
                val filterEnabled = !displayedImage.isHdrContent && !displayedImage.isWideGamutContent
                val ditherGrayscale = if (allowGrayscaleDithering && filterEnabled && displayedImage.innerImage is BitmapImage) {
                    val enabled by Settings.readerGrayscaleDithering.collectAsState()
                    enabled
                } else {
                    false
                }
                // Draw the same grayscale transform while the worker prepares the dithered pixels.
                val colorFilter = rememberComicColorFilter(filterEnabled, ditherGrayscale)
                val ditheredPainter = if (ditherGrayscale && colorFilter != null && inViewport) {
                    rememberGrayscaleDitheredPainter(displayedImage, colorFilter)
                } else {
                    null
                }
                FitPageImage(
                    painter = ditheredPainter ?: painter,
                    rotate = rotate,
                    clockwise = clockwise,
                    contentScale = contentScale,
                    colorFilter = colorFilter.takeIf { ditheredPainter == null },
                    horizontalStrip = horizontalStrip,
                    modifier = Modifier
                        .onGloballyPositioned { pageCoordinates = it }
                        .onVisibilityChanged(
                            minDurationMs = 0,
                            minFractionVisible = MIN_ONSCREEN_FRACTION,
                        ) { inViewport = it }
                        .thenIf(drawable is Animatable) {
                            // Any on-screen pixel is enough. minFractionVisible = 0 treats a
                            // fully off-screen cache-window item as visible and keeps GIF/WebP
                            // decoding. Off-screen pager/webtoon neighbours stay composed.
                            onVisibilityChanged(
                                minDurationMs = 0,
                                minFractionVisible = MIN_ONSCREEN_FRACTION,
                            ) { visible ->
                                drawable!!.setVisible(visible, false)
                                val anim = drawable as Animatable
                                if (visible) {
                                    if (displayedImage.animationStartedAt == 0L || !anim.isRunning) {
                                        displayedImage.animationStartedAt = android.os.SystemClock.uptimeMillis()
                                    }
                                    anim.start()
                                } else {
                                    anim.stop()
                                }
                            }
                        }.then(modifier),
                    contentModifier = contentModifier,
                )
            } ?: Spacer(modifier = placeholderMod)
        }
        is PageStatus.Blocked -> {
            AdsPlaceholder(
                modifier = if (horizontalStrip) {
                    modifier.fillMaxHeight().aspectRatio(DEFAULT_ASPECT, matchHeightConstraintsFirst = true)
                } else {
                    modifier.fillMaxSize()
                },
                contentScale = if (contentScale == ContentScale.Inside) ContentScale.Fit else contentScale,
            )
        }
        is PageStatus.Error -> {
            Box(modifier = placeholderMod) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = state.message ?: defaultError,
                        modifier = Modifier.padding(8.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(
                        onClick = { pageLoader.retryPage(page.index) },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.padding(8.dp),
                    ) {
                        Text(text = stringResource(id = R.string.action_retry))
                    }
                }
            }
        }
    }
}

/**
 * Draws [painter] optionally rotated ±90° so the image long side matches the screen.
 *
 * Telephoto uses [ZoomableContentLocation.scaledInsideAndCenterAligned] (ContentScale.**Inside**)
 * for unscaled bounds, then [ZoomableState.contentScale] (e.g. Fit) as base zoom. Non-rotated
 * pages draw with ContentScale.Inside so the bitmap matches that model.
 *
 * **Pager:** draw the rotated image at **Inside** size of the swapped aspect (never pre-upscale).
 * Pre-fitting with Fit upscaled small pages (1220×889 → scale > 1), then telephoto Fit
 * upscaled again → crop. Large pages only downscaled once so they looked fine.
 *
 * **Webtoon (vertical):** no per-page telephoto fit — width-driven post-rotation row height.
 * **Webtoon (horizontal strip):** height-driven post-rotation item width.
 *
 * Whether to rotate must match [shouldAutoRotate] used in [PagerViewer] for contentLocation.
 */
@Composable
private fun FitPageImage(
    painter: Painter,
    rotate: Boolean,
    clockwise: Boolean,
    contentScale: ContentScale,
    colorFilter: ColorFilter?,
    horizontalStrip: Boolean,
    modifier: Modifier,
    contentModifier: Modifier,
) {
    if (!rotate) {
        if (horizontalStrip) {
            val src = painter.intrinsicSize
            val aspect = (src.width / src.height.coerceAtLeast(1f)).coerceAtLeast(0.01f)
            Image(
                painter = painter,
                contentDescription = null,
                modifier = modifier
                    .then(contentModifier)
                    .fillMaxHeight()
                    .aspectRatio(aspect, matchHeightConstraintsFirst = true),
                contentScale = ContentScale.FillBounds,
                colorFilter = colorFilter,
            )
        } else {
            Image(
                painter = painter,
                contentDescription = null,
                modifier = modifier.then(contentModifier).fillMaxSize(),
                contentScale = contentScale,
                colorFilter = colorFilter,
            )
        }
        return
    }

    val src = painter.intrinsicSize
    val srcW = src.width.roundToInt().coerceAtLeast(1)
    val srcH = src.height.roundToInt().coerceAtLeast(1)
    val degrees = if (clockwise) 90f else -90f

    Image(
        painter = painter,
        contentDescription = null,
        modifier = modifier
            .then(contentModifier)
            .then(if (horizontalStrip) Modifier.fillMaxHeight() else Modifier.fillMaxWidth())
            .rotate90FitLayout(bitmapW = srcW, bitmapH = srcH, horizontalStrip = horizontalStrip)
            .graphicsLayer {
                rotationZ = degrees
                clip = false
            },
        // Pre-rotation box matches drawn aspect → FillBounds is uniform 1:1 in that box.
        // (contentScale param is for the non-rotate path; telephoto owns Fit/Crop/Original.)
        contentScale = ContentScale.FillBounds,
        colorFilter = colorFilter,
    )
}

/**
 * - **Pager (bounded H):** measure at ContentScale.**Inside** of post-rotation size (no upscale),
 *   report full viewport so telephoto can Fit-upscale / zoom.
 * - **Webtoon vertical (unbounded H):** width-driven post-rotation row height from bitmap aspect.
 * - **Webtoon horizontal (unbounded W):** height-driven post-rotation item width.
 */
private fun Modifier.rotate90FitLayout(
    bitmapW: Int,
    bitmapH: Int,
    horizontalStrip: Boolean = false,
): Modifier = layout { measurable, constraints ->
    val maxW = constraints.maxWidth
    val maxH = constraints.maxHeight
    val hasBoundedH = maxH != Constraints.Infinity
    val hasBoundedW = maxW != Constraints.Infinity
    // Post-rotation aspect (width/height) = origH/origW
    val displayAspect = bitmapH.toFloat().coerceAtLeast(1f) / bitmapW.toFloat().coerceAtLeast(1f)

    if (horizontalStrip && hasBoundedH && !hasBoundedW) {
        // Horizontal continuous: height-driven strip; fit rotated image to max height.
        val displayH = maxH.coerceAtLeast(1)
        val displayW = (displayH * displayAspect).roundToInt().coerceAtLeast(1)
        val preW = displayH
        val preH = displayW
        val placeable = measurable.measure(Constraints.fixed(preW, preH))
        layout(displayW, displayH) {
            placeable.place(
                x = (displayW - preW) / 2,
                y = (displayH - preH) / 2,
            )
        }
    } else if (!hasBoundedH) {
        // Vertical webtoon: width-driven strip; fit rotated image to max width.
        val displayW = maxW.coerceAtLeast(1)
        val displayH = (displayW / displayAspect).roundToInt().coerceAtLeast(1)
        val preW = displayH
        val preH = displayW
        val placeable = measurable.measure(Constraints.fixed(preW, preH))
        layout(displayW, displayH) {
            placeable.place(
                x = (displayW - preW) / 2,
                y = (displayH - preH) / 2,
            )
        }
    } else {
        // Post-rotation logical size = swap of bitmap (matches fitDisplaySize / contentLocation).
        val logicalW = bitmapH.toFloat().coerceAtLeast(1f)
        val logicalH = bitmapW.toFloat().coerceAtLeast(1f)
        val viewport = Size(
            maxW.coerceAtLeast(1).toFloat(),
            maxH.coerceAtLeast(1).toFloat(),
        )
        // Same as telephoto scaledInsideAndCenterAligned: Inside never upscales.
        val inside = ContentScale.Inside.computeScaleFactor(
            srcSize = Size(logicalW, logicalH),
            dstSize = viewport,
        )
        val displayW = (logicalW * inside.scaleX).roundToInt().coerceAtLeast(1)
        val displayH = (logicalH * inside.scaleY).roundToInt().coerceAtLeast(1)
        // Pre-rotation child = swap of display box.
        // May place with negative x when bitmap width > viewport (no clip; graphicsLayer clip=false).
        val preW = displayH
        val preH = displayW
        val placeable = measurable.measure(Constraints.fixed(preW, preH))
        val layoutW = maxW
        val layoutH = maxH.coerceAtLeast(1)
        layout(layoutW, layoutH) {
            placeable.place(
                x = (layoutW - preW) / 2,
                y = (layoutH - preH) / 2,
            )
        }
    }
}

private class ShownImage {
    var image: Image? = null
    var retiring: Image? = null
}

private fun Image?.releaseAfterFrames() {
    val image = this ?: return
    val choreographer = Choreographer.getInstance()
    choreographer.postFrameCallback {
        choreographer.postFrameCallback {
            image.unpin()
        }
    }
}

private fun Image.toPainter(
    upMode: IntState,
    downMode: IntState,
    limitUpscale: State<Boolean>,
    allowScaler: Boolean,
    settledZoom: FloatState,
    allowBake: State<Boolean>,
) = when (val image = innerImage) {
    is BitmapImage -> BitmapPainter(
        image.bitmap,
        intrinsicSize.toSize(),
        upMode,
        downMode,
        limitUpscale,
        displayScaler && allowScaler,
        settledZoom,
        allowBake,
        gpuToneMapping,
    )
    is DrawableImage -> DrawablePainter(image.drawable)
    else -> unreachable()
}

private const val DEFAULT_ASPECT = 1 / 1.4125f

/** > 0 so fully off-screen composed items are not treated as visible. */
private const val MIN_ONSCREEN_FRACTION = 0.01f

/** Scale must sit still this long before the kernel cache rebuilds. */
private const val ZOOM_CACHE_SETTLE_MS = 120L

/** Strip scroll must settle this long before unbaked GPU scaler layers bake. */
private const val SCROLL_CACHE_SETTLE_MS = 80L

@Composable
fun AdsPlaceholder(
    modifier: Modifier = Modifier,
    contentScale: ContentScale,
) = SubcomposeAsyncImage(
    model = AdsPlaceholderFile,
    contentDescription = null,
    modifier = modifier,
    contentScale = contentScale,
) {
    val placeholderState by painter.state.collectAsState()
    if (placeholderState is AsyncImagePainter.State.Success) {
        SubcomposeAsyncImageContent()
    } else {
        Box(
            modifier = Modifier.fillMaxWidth().aspectRatio(DEFAULT_ASPECT),
            contentAlignment = Alignment.Center,
        ) {
            if (placeholderState is AsyncImagePainter.State.Error) {
                Text(text = stringResource(id = R.string.blocked_image))
            }
        }
    }
}
