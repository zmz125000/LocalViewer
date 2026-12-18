package com.hippo.ehviewer.ui.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import com.hippo.ehviewer.R

@UnstableApi
class VideoScrubTimeBar(context: Context, attrs: AttributeSet?) : DefaultTimeBar(context, attrs) {
    private val density = resources.displayMetrics.density
    private val barHeight = resources.getDimensionPixelSize(R.dimen.video_seekbar_height)
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        strokeWidth = 3 * density
    }
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var durationMs = 0L
    private var pending: VideoChapter? = null
    private var downX = 0f
    private var downY = 0f
    internal var onChapterChange: (() -> Unit)? = null
    internal var onChapterTap: ((Long) -> Unit)? = null
    internal var chapters: List<VideoChapter> = emptyList()
        set(value) {
            field = value
            pending = null
            invalidate()
        }

    override fun setDuration(duration: Long) {
        durationMs = duration
        super.setDuration(duration)
    }

    private fun markerX(chapter: VideoChapter): Float {
        // DefaultTimeBar reserves half the largest scrubber (20dp in video_player_controls).
        val inset = kotlin.math.round(10 * density)
        return paddingLeft + inset + (width - paddingLeft - paddingRight - 2 * inset) * chapter.startMs / durationMs
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (durationMs <= 0) return
        val top = (height / 2 - barHeight / 2).toFloat()
        for (chapter in chapters) {
            if (chapter.startMs >= durationMs) break
            val x = markerX(chapter)
            canvas.drawLine(x, top, x, top + barHeight, markerPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isEnabled && durationMs > 0) {
            downX = event.x
            downY = event.y
            pending = chapters.minByOrNull { kotlin.math.abs(markerX(it) - downX) }
                ?.takeIf { it.startMs < durationMs && kotlin.math.abs(markerX(it) - downX) <= 8 * density }
            if (pending != null) return true
        }
        val target = pending ?: return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE && kotlin.math.abs(event.x - downX) <= slop && kotlin.math.abs(event.y - downY) <= slop) return true
        pending = null
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> onChapterTap?.invoke(target.startMs)
            MotionEvent.ACTION_MOVE -> {
                val down = MotionEvent.obtain(event)
                down.action = MotionEvent.ACTION_DOWN
                super.onTouchEvent(down)
                down.recycle()
            }
        }
        return true
    }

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
        if (chapters.isNotEmpty() && chapters.chapterIndex(position) != chapters.chapterIndex(playerPositionMs)) onChapterChange?.invoke()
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
