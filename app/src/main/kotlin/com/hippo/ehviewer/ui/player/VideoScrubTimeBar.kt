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

    internal var beforeRelease: (() -> Unit)? = null

    init {
        // Registered during inflation, before PlayerControlView adds its own listener.
        addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) = Unit
            override fun onScrubMove(timeBar: TimeBar, position: Long) = Unit
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                beforeRelease?.invoke()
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
