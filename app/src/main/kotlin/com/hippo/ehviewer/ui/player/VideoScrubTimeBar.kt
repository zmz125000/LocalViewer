package com.hippo.ehviewer.ui.player

import android.content.Context
import android.util.AttributeSet
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar

@UnstableApi
class VideoScrubTimeBar(context: Context, attrs: AttributeSet?) : DefaultTimeBar(context, attrs) {
    private var dragPositionMs: Long? = null
    private var playerPositionMs = 0L

    internal var onPreviewStart: ((Long) -> Unit)? = null
    internal var onPreviewMove: ((Long) -> Unit)? = null
    internal var onPreviewStop: (() -> Unit)? = null

    init {
        // Register before PlayerControlView so its final seek uses normal seek parameters.
        addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                onPreviewStart?.invoke(position)
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                onPreviewMove?.invoke(position)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                onPreviewStop?.invoke()
            }
        })
    }

    override fun setPosition(position: Long) {
        playerPositionMs = position
        super.setPosition(dragPositionMs ?: position)
    }

    internal fun cancelScrub() {
        // DefaultTimeBar cancels its pending scrub when disabled.
        if (!isEnabled) return
        isEnabled = false
        isEnabled = true
    }

    internal fun showDragPosition(positionMs: Long) {
        dragPositionMs = positionMs
        super.setPosition(positionMs)
    }

    internal fun finishDrag(positionMs: Long?) {
        dragPositionMs = null
        setPosition(positionMs ?: playerPositionMs)
    }
}
