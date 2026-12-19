package com.hippo.ehviewer.ui.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.PlaybackFocus
import com.hippo.ehviewer.ui.ScreenOffPlaybackService
import com.hippo.ehviewer.ui.main.BrowseCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MusicPlaybackService : Service() {
    private val music get() = (application as EhApplication).musicPlayer
    private val scope = MainScope()
    private lateinit var session: MediaSession
    private var idle: kotlinx.coroutines.Job? = null
    private val playingMusic = mutableStateOf(false)
    private var tags = MusicTags()
    private var artwork: android.graphics.Bitmap? = null
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player === music.engine && events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_PLAYER_ERROR,
                )
            ) {
                publish()
            }
        }
    }

    private val controls = object : MediaSession.Callback() {
        override fun onPlay() = music.resume()
        override fun onPause() {
            music.pause()
        }
        override fun onSeekTo(pos: Long) {
            music.engine?.seekTo(pos)
        }
        override fun onSkipToNext() = music.select(music.index + 1)
        override fun onSkipToPrevious() = music.select(music.index - 1)
        override fun onStop() = music.close()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.music_title), NotificationManager.IMPORTANCE_LOW),
        )
        session = MediaSession(this, "Music").apply {
            setCallback(controls)
            setSessionActivity(PendingIntent.getActivity(this@MusicPlaybackService, 0, Intent(this@MusicPlaybackService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            isActive = !ScreenOffPlaybackService.controlsActive.value
        }
        scope.launch {
            ScreenOffPlaybackService.controlsActive.collect { videoControls ->
                session.isActive = !videoControls
            }
        }
        scope.launch {
            // A USB Host stream bypasses Android's mixer. Only claim volume keys
            // while this session can actually apply them to a running DAC.
            snapshotFlow { if (playingMusic.value) music.usbStatus.volume else null }.collectLatest { volume ->
                if (volume == null || volume.maxLevel == 0) {
                    session.setPlaybackToLocal(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    return@collectLatest
                }
                val provider = object : VolumeProvider(VOLUME_CONTROL_RELATIVE, volume.maxLevel, volume.level) {
                    override fun onAdjustVolume(direction: Int) {
                        if (!playingMusic.value || volume !== music.usbStatus.volume) return
                        when (direction) {
                            AudioManager.ADJUST_RAISE -> volume.adjust(true)
                            AudioManager.ADJUST_LOWER -> volume.adjust(false)
                        }
                    }
                }
                session.setPlaybackToRemote(provider)
                snapshotFlow { volume.level }.collect { provider.setCurrentVolume(it) }
            }
        }
        scope.launch {
            // Appending to the last track enables Next without replacing the engine.
            snapshotFlow { music.index < music.queue.lastIndex }.collect { publish() }
        }
        scope.launch {
            snapshotFlow { music.queue.getOrNull(music.index) to music.engine }.collectLatest { (track, engine) ->
                if (track == null) return@collectLatest
                tags = MusicTags()
                artwork = null
                engine?.addListener(listener)
                try {
                    publish()
                    if (engine != null) {
                        tags = track.displayTags()
                        publish()
                        artwork = track.systemArtwork(tags)
                        publish()
                    }
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    engine?.removeListener(listener)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (music.queue.isEmpty()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            "previous" -> controls.onSkipToPrevious()
            "next" -> controls.onSkipToNext()
            "play" -> controls.onPlay()
            "pause" -> controls.onPause()
            "stop" -> controls.onStop()
            else -> publish()
        }
        return START_NOT_STICKY
    }

    private fun action(name: String) = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction(name), PendingIntent.FLAG_IMMUTABLE)

    private fun publish() {
        val engine = music.engine
        playingMusic.value = engine?.isPlaying == true && music.failure == null
        val track = music.queue.getOrNull(music.index) ?: return
        val playing = engine?.playWhenReady == true && engine.playbackState != Player.STATE_ENDED && music.failure == null
        networkPlayback = playing && (track.source is BrowseCover.Smb || track.source is BrowseCover.WebDav)
        val previous = music.index > 0
        val next = music.index < music.queue.lastIndex
        val title = track.untitledCueNumber()?.let { getString(R.string.music_track_number, it) } ?: tags.title ?: track.name
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, tags.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, tags.album)
        artwork?.let {
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, it)
            metadata.putBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON, it)
        }
        if (engine != null && engine.duration > 0) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, engine.duration)
        session.setMetadata(metadata.build())
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (engine?.isCurrentMediaItemSeekable == true) actions = actions or PlaybackState.ACTION_SEEK_TO
        if (previous) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (next) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val state = when {
            music.failure != null -> PlaybackState.STATE_ERROR
            playing && engine.isPlaying -> PlaybackState.STATE_PLAYING
            playing -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(
            PlaybackState.Builder().setActions(actions)
                .setState(state, engine?.currentPosition ?: 0, if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build(),
        )
        val builder = Notification.Builder(this, CHANNEL)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(session.controller.sessionActivity)
            .setContentTitle(title).setContentText(tags.artist)
            .setLargeIcon(artwork)
            .setOnlyAlertOnce(true).setOngoing(playing)
            .setDeleteIntent(action("stop"))
        var count = 0
        fun button(icon: Int, label: Int, command: String) {
            count++
            builder.addAction(
                Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), getString(label), action(command))
                    .setAuthenticationRequired(false)
                    .build(),
            )
        }
        if (previous) button(android.R.drawable.ic_media_previous, R.string.music_previous, "previous")
        if (playing) button(android.R.drawable.ic_media_pause, R.string.music_toggle, "pause") else button(android.R.drawable.ic_media_play, R.string.music_toggle, "play")
        if (next) button(android.R.drawable.ic_media_next, R.string.music_next, "next")
        builder.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*IntArray(count) { it }))
        startForeground(FOREGROUND_ID, builder.build())
        idle?.cancel()
        if (!playing) {
            idle = scope.launch {
                do {
                    kotlinx.coroutines.delay(10 * 60_000L)
                } while (PlaybackFocus.waitingFor(engine))
                stopForeground(STOP_FOREGROUND_DETACH)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) = music.close(dismiss = false)

    override fun onDestroy() {
        scope.cancel()
        session.release()
        getSystemService(NotificationManager::class.java).cancel(FOREGROUND_ID)
        networkPlayback = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "music"
        private const val FOREGROUND_ID = 49421

        @Volatile var networkPlayback = false
            private set
        fun start(context: Context) {
            context.startForegroundService(Intent(context, MusicPlaybackService::class.java))
        }
    }
}
