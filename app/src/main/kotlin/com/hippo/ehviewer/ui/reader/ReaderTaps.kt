package com.hippo.ehviewer.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.EnabledZoomGestures
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.zoomable

// The first tap can change the page. Keep the pair in the viewer, above individual page slots.
internal class FastTapPair(
    val centerOnly: Boolean = false,
    private val deferClick: CoroutineScope? = null,
) {
    private var deferred: Job? = null
    private var timeoutMillis = 0L
    private var firstUp: Long? = null
    private var pendingUp: Long? = null

    fun down(time: Long, minimum: Long, timeout: Long, eligible: Boolean = true): Boolean {
        timeoutMillis = timeout
        val previous = firstUp
        firstUp = null
        pendingUp = null
        val second = eligible && previous != null && time - previous in minimum until timeout
        if (second) deferred?.cancel()
        return second
    }

    fun released(time: Long) {
        pendingUp = time
    }

    // Arm only after the page actually accepted the first tap.
    fun confirmClick(click: () -> Unit = {}) {
        firstUp = pendingUp
        if (firstUp == null || deferClick == null) {
            click()
        } else {
            deferred = deferClick.launch {
                delay(timeoutMillis)
                click()
            }
        }
    }
}

internal class ReaderTaps(
    val listener: DoubleClickToZoomListener?,
    val gallery: State<GalleryDoubleTap>,
    val pair: FastTapPair?,
)

// Recreate installed gesture nodes when their tap policy changes. Pager and strip
// positions belong to the caller and survive the change.
internal data class ReaderTapPolicy(val action: Int, val fast: Boolean)

@Composable
internal fun readerTapPolicy(): ReaderTapPolicy {
    val action by Settings.readerDoubleTapAction.collectAsState()
    val fast by Settings.readerFastTap.collectAsState()
    return ReaderTapPolicy(action, fast)
}

@Composable
internal fun rememberReaderTaps(gallery: GalleryDoubleTap, policy: ReaderTapPolicy): ReaderTaps {
    val (action, fast) = policy
    val scope = rememberCoroutineScope()
    val pair = remember(action, fast) {
        when (action) {
            Settings.DOUBLE_TAP_EXIT -> FastTapPair(centerOnly = true, deferClick = if (fast) null else scope)
            Settings.DOUBLE_TAP_GALLERY -> if (fast) FastTapPair() else null
            else -> null
        }
    }
    val listener = when (action) {
        Settings.DOUBLE_TAP_ZOOM -> DoubleTapZoom
        Settings.DOUBLE_TAP_GALLERY -> if (fast) null else gallery
        else -> null
    }
    return ReaderTaps(listener, rememberUpdatedState(gallery), pair)
}

// The outgoing page can disappear between the second down and up. Recognize that tap
// in viewport coordinates before the pager or an animated page can consume it.
internal fun Modifier.readerFastTaps(taps: ReaderTaps): Modifier {
    val pair = taps.pair ?: return this
    return pointerInput(pair) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val eligible = !pair.centerOnly || taps.gallery.value.isCenter(down.position)
            val second = pair.down(down.uptimeMillis, viewConfiguration.doubleTapMinTimeMillis, viewConfiguration.doubleTapTimeoutMillis, eligible)
            if (!eligible) return@awaitEachGesture
            val hold = viewConfiguration.longPressTimeoutMillis
            val limit = if (pressHoldZoomFactor(Settings.pressHoldZoom.value) > 0f) pressHoldZoomTimeoutMillis(hold) else hold
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                if (change.id != down.id || change.uptimeMillis - down.uptimeMillis >= limit) break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                if (!change.pressed) {
                    if (second) {
                        change.consume()
                        taps.gallery.value.navigate(down.position)
                    } else {
                        pair.released(change.uptimeMillis)
                    }
                    break
                }
            }
        }
    }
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
    return zoomable(
        state = state,
        gestures = gestures,
        onClick = {
            pair.confirmClick { onClick(it) }
        },
        onLongClick = onLongClick,
        onDoubleClick = null,
    )
}
