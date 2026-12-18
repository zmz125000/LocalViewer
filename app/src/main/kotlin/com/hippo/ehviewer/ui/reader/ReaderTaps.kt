package com.hippo.ehviewer.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.EnabledZoomGestures
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.zoomable

// The first tap can change the page. Keep the pair in the viewer, above individual page slots.
internal class FastTapPair {
    private var firstUp: Long? = null
    private var second = false
    private var up = 0L

    fun down(time: Long, minimum: Long, timeout: Long) {
        second = firstUp?.let { time - it in minimum until timeout } == true
        firstUp = null
    }

    fun released(time: Long) {
        up = time
    }

    // Only a confirmed Telephoto click can start or complete a pair.
    fun click(): Boolean {
        val double = second
        second = false
        if (!double) firstUp = up
        return double
    }
}

internal class ReaderTaps(
    val listener: DoubleClickToZoomListener?,
    val gallery: GalleryDoubleTap,
    val pair: FastTapPair?,
)

@Composable
internal fun rememberReaderTaps(gallery: GalleryDoubleTap): ReaderTaps {
    val action by Settings.readerDoubleTapAction.collectAsState()
    val fast by Settings.readerFastTap.collectAsState()
    val pair = remember(action, fast) { if (action == Settings.DOUBLE_TAP_GALLERY && fast) FastTapPair() else null }
    val listener = when (action) {
        Settings.DOUBLE_TAP_ZOOM -> DoubleTapZoom
        Settings.DOUBLE_TAP_GALLERY -> gallery
        else -> null
    }
    return ReaderTaps(listener, gallery, pair)
}

internal fun Modifier.readerZoomable(
    state: ZoomableState,
    gestures: EnabledZoomGestures = EnabledZoomGestures.ZoomAndPan,
    onClick: (Offset) -> Unit,
    onLongClick: ((Offset) -> Unit)?,
    taps: ReaderTaps,
): Modifier {
    val pair = taps.pair
    if (pair == null) {
        return zoomable(state, gestures, onClick, onLongClick, onDoubleClick = taps.listener)
    }
    // Observe event times without consuming touch. Telephoto still handles pan, pinch and long press.
    return pointerInput(pair) {
        awaitPointerEventScope {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: continue
                if (change.pressed && !change.previousPressed) {
                    pair.down(change.uptimeMillis, viewConfiguration.doubleTapMinTimeMillis, viewConfiguration.doubleTapTimeoutMillis)
                } else if (!change.pressed && change.previousPressed) {
                    pair.released(change.uptimeMillis)
                }
            }
        }
    }.zoomable(
        state = state,
        gestures = gestures,
        onClick = { offset ->
            if (pair.click()) taps.gallery.navigate(offset) else onClick(offset)
        },
        onLongClick = onLongClick,
        onDoubleClick = null,
    )
}
