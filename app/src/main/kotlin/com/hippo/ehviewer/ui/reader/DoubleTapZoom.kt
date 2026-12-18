package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import eu.kanade.tachiyomi.ui.reader.viewer.NavigationRegions
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomableState

fun doubleTapAction(
    isRtl: Boolean,
    getViewportSize: () -> Size,
    getNavigator: () -> NavigationRegions,
    onPrevFolder: () -> Unit,
    onNextFolder: () -> Unit,
    onBack: () -> Unit = {},
): GalleryDoubleTap = GalleryDoubleTap { centroid ->
    val size = getViewportSize()
    if (size.width <= 0f || size.height <= 0f) return@GalleryDoubleTap
    val region = getNavigator().getAction(Offset(centroid.x / size.width, centroid.y / size.height))
    when (region) {
        NavigationRegion.NEXT -> onNextFolder()
        NavigationRegion.PREV -> onPrevFolder()
        NavigationRegion.RIGHT -> if (isRtl) onPrevFolder() else onNextFolder()
        NavigationRegion.LEFT -> if (isRtl) onNextFolder() else onPrevFolder()
        // Same center zone as single-tap menu / seekbar chrome.
        NavigationRegion.MENU -> onBack()
    }
}

fun interface GalleryDoubleTap : DoubleClickToZoomListener {
    fun navigate(centroid: Offset)

    override suspend fun onDoubleClick(state: ZoomableState, centroid: Offset) = navigate(centroid)
}

internal object DoubleTapZoom : DoubleClickToZoomListener {
    override suspend fun onDoubleClick(state: ZoomableState, centroid: Offset) {
        val zoomFraction = state.zoomFraction ?: return
        if (zoomFraction > 0.05f) {
            state.resetZoom()
        } else {
            // Workaround for https://github.com/saket/telephoto/issues/45
            state.zoomTo(
                zoomFactor = state.contentTransformation.scaleMetadata.initialScale.scaleX * 2f,
                centroid = centroid,
            )
        }
    }
}
