package com.hippo.ehviewer.ui.reader

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import eu.kanade.tachiyomi.ui.reader.viewer.NavigationRegions
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import eu.kanade.tachiyomi.ui.reader.viewer.getAction
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomableState

internal class GalleryDoubleTap(
    private val isRtl: Boolean,
    private val getViewportSize: () -> Size,
    private val getNavigator: () -> NavigationRegions,
    private val onPrevFolder: () -> Unit,
    private val onNextFolder: () -> Unit,
    private val onBack: () -> Unit,
) : DoubleClickToZoomListener {
    private fun region(centroid: Offset): NavigationRegion? {
        val size = getViewportSize()
        if (size.width <= 0f || size.height <= 0f) return null
        return getNavigator().getAction(Offset(centroid.x / size.width, centroid.y / size.height))
    }

    fun isCenter(position: Offset) = region(position) == NavigationRegion.MENU

    fun navigate(centroid: Offset) {
        when (region(centroid)) {
            NavigationRegion.NEXT -> onNextFolder()
            NavigationRegion.PREV -> onPrevFolder()
            NavigationRegion.RIGHT -> if (isRtl) onPrevFolder() else onNextFolder()
            NavigationRegion.LEFT -> if (isRtl) onNextFolder() else onPrevFolder()
            NavigationRegion.MENU -> onBack()
            null -> Unit
        }
    }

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
