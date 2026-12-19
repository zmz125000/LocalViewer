package com.hippo.ehviewer.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.util.Log
import androidx.media3.common.Player
import com.hippo.ehviewer.R
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class VideoMediaControl(val label: Int) {
    OFF(com.ehviewer.core.i18n.R.string.pref_keep_screen_on_off),
    CONTROLS(R.string.video_playback_controls),
    AUTO(R.string.video_cover_auto),
    ALWAYS(R.string.video_cover_always),
}

/** The activity owns playback. Binding keeps the process foreground while the display sleeps. */
class ScreenOffPlaybackService : Service() {
    companion object {
        private val active = MutableStateFlow(false)
        internal val controlsActive = active.asStateFlow()
    }

    internal inner class Connection : Binder() {
        val service get() = this@ScreenOffPlaybackService
    }

    private val scope = MainScope()
    private var lookup: Job? = null
    private var session: MediaSession? = null
    private var player: Player? = null
    private var mode = VideoMediaControl.OFF
    private var title: String? = null
    private var cover: Bitmap? = null
    private var skip: ((Int) -> Unit)? = null
    private var previous = false
    private var next = false
    private val channel = "video_screen_off"

    private val controls = object : MediaSession.Callback() {
        override fun onPlay() {
            player?.let {
                if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
                it.play()
            }
        }

        override fun onPause() {
            player?.pause()
        }

        override fun onSeekTo(pos: Long) {
            player?.seekTo(pos)
        }

        override fun onSkipToPrevious() {
            skip?.invoke(-1)
        }

        override fun onSkipToNext() {
            skip?.invoke(1)
        }
    }

    override fun onBind(intent: Intent): Binder {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, getString(R.string.video_media_control), NotificationManager.IMPORTANCE_LOW),
        )
        return Connection()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (session != null) {
            when (intent?.action) {
                "previous" -> controls.onSkipToPrevious()
                "next" -> controls.onSkipToNext()
                "play" -> controls.onPlay()
                "pause" -> controls.onPause()
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    internal fun clear() {
        lookup?.cancel()
        player = null
        skip = null
        title = null
        cover = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        releaseSession()
    }

    private fun releaseSession() {
        val current = session ?: return
        session = null
        current.release()
        active.value = false
    }

    override fun onDestroy() {
        clear()
        scope.cancel()
        super.onDestroy()
    }

    internal fun update(exo: Player, control: VideoMediaControl, source: InternalVideoSource?, hasPrevious: Boolean, hasNext: Boolean, move: (Int) -> Unit) {
        previous = hasPrevious
        next = hasNext
        skip = move
        if (player !== exo || mode != control) {
            lookup?.cancel()
            player = exo
            mode = control
            title = null
            cover = null
            if (mode == VideoMediaControl.OFF) {
                releaseSession()
            } else if (session == null) {
                session = MediaSession(this, "Video").apply {
                    setCallback(controls)
                    isActive = true
                }
                active.value = true
            }
            if (control == VideoMediaControl.AUTO || control == VideoMediaControl.ALWAYS) {
                val item = exo.currentMediaItem
                val name = source?.displayName ?: item?.mediaMetadata?.title?.toString()
                lookup = scope.launch {
                    // Never publish identifying metadata before the privacy check completes.
                    if (control == VideoMediaControl.AUTO && !withContext(Dispatchers.IO) {
                            try {
                                source != null && !source.isHiddenForFrameGrab()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        }
                    ) {
                        return@launch
                    }
                    title = name
                    publish()
                    if (source == null) return@launch
                    cover = withContext(Dispatchers.IO) {
                        try {
                            val thumb = when (source) {
                                is InternalVideoSource.Local -> VideoThumbnailSource.Local(source.path)
                                is InternalVideoSource.Smb -> VideoThumbnailSource.Smb(source.sourceId, source.remotePath)
                                is InternalVideoSource.WebDav -> VideoThumbnailSource.WebDav(source.sourceId, source.remotePath)
                            }
                            VideoThumbnail.getOrCreate(applicationContext, thumb)?.let { BitmapFactory.decodeFile(it.path) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                    publish()
                }
            }
        }
        publish()
    }

    private fun publish() {
        val exo = player ?: return
        val name = title ?: applicationInfo.loadLabel(packageManager).toString()
        val builder = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(name)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        val active = session
        if (active == null) {
            builder.setContentText(getString(R.string.video_screen_off))
        } else {
            val metadata = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, name)
            if (exo.duration > 0) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, exo.duration)
            cover?.let {
                metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
                builder.setLargeIcon(it)
            }
            active.setMetadata(metadata.build())
            var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
            if (exo.isCurrentMediaItemSeekable) actions = actions or PlaybackState.ACTION_SEEK_TO
            if (previous) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
            if (next) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
            val playing = exo.playWhenReady && exo.playbackState != Player.STATE_ENDED
            val state = when {
                exo.isPlaying -> PlaybackState.STATE_PLAYING
                playing -> PlaybackState.STATE_BUFFERING
                else -> PlaybackState.STATE_PAUSED
            }
            active.setPlaybackState(
                PlaybackState.Builder().setActions(actions)
                    .setState(state, exo.currentPosition, if (exo.isPlaying) exo.playbackParameters.speed else 0f).build(),
            )
            var count = 0
            fun button(icon: Int, label: Int, command: String) {
                val action = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(command), PendingIntent.FLAG_IMMUTABLE)
                builder.addAction(Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), action).setAuthenticationRequired(false).build())
                count++
            }
            if (previous) button(android.R.drawable.ic_media_previous, R.string.music_previous, "previous")
            if (playing) button(android.R.drawable.ic_media_pause, R.string.music_toggle, "pause") else button(android.R.drawable.ic_media_play, R.string.music_toggle, "play")
            if (next) button(android.R.drawable.ic_media_next, R.string.music_next, "next")
            builder.setVisibility(Notification.VISIBILITY_PUBLIC)
                .setStyle(Notification.MediaStyle().setMediaSession(active.sessionToken).setShowActionsInCompactView(*IntArray(count) { it }))
        }
        try {
            startForeground(4731, builder.build())
        } catch (e: IllegalStateException) {
            Log.w("VideoPlayer", "Screen-off playback service unavailable", e)
        }
    }
}
