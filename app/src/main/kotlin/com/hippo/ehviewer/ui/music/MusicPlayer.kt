package com.hippo.ehviewer.ui.music

import android.app.Application
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.player.StreamDocDataSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalOpenMusicFolder = androidx.compose.runtime.compositionLocalOf<(com.hippo.ehviewer.library.LocalHistoryTarget) -> Unit> { error("Missing folder navigation") }
internal val LocalMusicPlayer = staticCompositionLocalOf<MusicPlayer> { error("Missing music player") }

internal enum class MusicOutput(val label: Int) {
    System(R.string.music_system),
    FloatPcm(R.string.music_float),
    Usb(R.string.music_usb),
    UsbDirect(R.string.music_direct),
}

@UnstableApi
internal class MusicPlayer(private val context: Application) {
    private val scope = kotlinx.coroutines.MainScope()
    var bounds = androidx.compose.ui.geometry.Rect.Zero
    private var mainScreen by mutableStateOf(false)
    var forceDock: Boolean
        get() = mainScreen
        set(value) {
            val previous = docked
            if (mainScreen != value) undockedHere = false
            mainScreen = value
            if (previous != docked) expanded = false
        }
    private var undockedHere by mutableStateOf(false)
    val docked get() = preferDock || (autoDock && forceDock && !undockedHere)
    var visible by mutableStateOf(false)
        private set
    var showAlbums by mutableStateOf(false)
    fun restoreIfOpen() {
        if (visible || !preferences.getBoolean("visible", false)) return
        visible = true
        showAlbums = false
        if (!preferences.getBoolean("queueCleared", false)) loadAlbum(null)
    }

    fun show() {
        visible = true
        preferences.edit().putBoolean("visible", true).apply()
        hiddenByScroll = false
        expanded = true
        showAlbums = queue.isEmpty()
        if (queue.isEmpty() && !loadingAlbum && !preferences.getBoolean("queueCleared", false)) loadAlbum(null)
    }

    private var albumJob: Job? = null
    var loadingAlbum by mutableStateOf(false)
        private set
    var albumUnavailable by mutableStateOf(false)
        private set

    // A menu open restores the latest visible album without starting playback.
    fun loadAlbum(album: com.ehviewer.core.model.GalleryInfo?, append: Boolean = false) {
        cancelAlbumLoad()
        loadingAlbum = true
        albumJob = scope.launch {
            try {
                val row = album ?: MusicHistory.albums().first().firstOrNull() ?: return@launch
                val tracks = withContext(Dispatchers.IO) {
                    runCatching { MusicHistory.reopen(row) }.getOrNull()
                }
                when {
                    tracks.isNullOrEmpty() -> albumUnavailable = true
                    append && queue.isNotEmpty() -> {
                        queue = queue + tracks
                        showAlbums = false
                    }
                    else -> {
                        albumJob = null
                        val keepHistory = album == null && showAlbums
                        play(tracks, 0, resumeAlbum = !append, autoplay = album != null && !append)
                        showAlbums = keepHistory
                    }
                }
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext().isActive) loadingAlbum = false
            }
        }
    }

    private fun cancelAlbumLoad() {
        albumJob?.cancel()
        albumJob = null
        albumUnavailable = false
        loadingAlbum = false
    }

    var hiddenByScroll by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var height by mutableStateOf(0.dp)
    val pinnedHeight get() = if (docked) 0.dp else height
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private val preferences = context.getSharedPreferences("music", 0)
    private var preferDock by mutableStateOf(preferences.getBoolean("dock", false))

    var autoDock by mutableStateOf(preferences.getBoolean("autoDock", true))
        private set
    var background by mutableStateOf(preferences.getBoolean("background", true))
        private set
    var pauseForVideo by mutableStateOf(preferences.getBoolean("pauseForVideo", true))
        private set

    fun toggleDock() {
        expanded = false
        preferDock = !docked
        undockedHere = !preferDock && forceDock
        preferences.edit().putBoolean("dock", preferDock).apply()
        hiddenByScroll = false
    }

    fun toggleAutoDock() {
        val previous = docked
        autoDock = !autoDock
        undockedHere = false
        if (autoDock) preferDock = false
        if (previous != docked) expanded = false
        preferences.edit().putBoolean("autoDock", autoDock).putBoolean("dock", preferDock).apply()
    }

    fun toggleBackground() {
        background = !background
        preferences.edit().putBoolean("background", background).apply()
        updateInterruption()
    }

    fun toggleVideo() {
        pauseForVideo = !pauseForVideo
        preferences.edit().putBoolean("pauseForVideo", pauseForVideo).apply()
        updateInterruption()
    }

    private var inBackground = false
    private val videos = mutableSetOf<Any>()
    private val interruption = MusicInterruption()
    fun backgroundChanged(value: Boolean) {
        inBackground = value
        updateInterruption()
    }

    fun videoChanged(owner: Any, active: Boolean) {
        if (active) videos.add(owner) else videos.remove(owner)
        updateInterruption()
    }

    private fun updateInterruption() {
        val player = engine ?: return
        val action = interruption.update(
            wantsPlayback = !pausing && player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            videoBlocks = pauseForVideo && videos.isNotEmpty(),
            backgroundBlocks = inBackground && !background,
        )
        when (action) {
            MusicInterruption.Action.Pause -> fadePlayback(player, false)
            MusicInterruption.Action.Resume -> if (failure == null) fadePlayback(player, true)
            MusicInterruption.Action.None -> Unit
        }
    }

    private var fade: Job? = null
    var pausing by mutableStateOf(false)
        private set

    private fun fadePlayback(player: ExoPlayer, play: Boolean) {
        fade?.cancel()
        pausing = !play
        if (output == MusicOutput.UsbDirect || (!play && !player.isPlaying)) {
            pausing = false
            player.playWhenReady = play
            return
        }
        if (play && !player.playWhenReady) {
            // Start the ramp only when audio actually starts after buffering.
            player.volume = 0f
            player.play()
            return
        }
        val start = player.volume
        val target = if (play) 1f else 0f
        fade = scope.launch {
            repeat(8) {
                delay(15)
                player.volume = start + (target - start) * (it + 1) / 8f
            }
            if (!play) {
                player.pause()
                pausing = false
            }
        }
    }

    fun pause() {
        interruption.reset()
        engine?.let { fadePlayback(it, false) }
    }

    fun clearHistory() {
        cancelAlbumLoad()
        progressJob?.cancel()
        progressJob = null
        currentAlbum = null
        scope.launch { MusicHistory.clear() }
    }

    private var usbCallback: AudioDeviceCallback? = null
    var configuring by mutableStateOf(false)
        private set
    private var clearMixer: (() -> Unit)? = null
    var output by mutableStateOf(MusicOutput.entries.firstOrNull { it.name == preferences.getString("output", null) } ?: MusicOutput.System)
        private set
    var queue by mutableStateOf(emptyList<MusicTrack>())
        private set
    var index by mutableStateOf(0)
        private set
    var engine by mutableStateOf<ExoPlayer?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    private var remoteSource: MusicPlaybackSource? = null
    private var opening: Job? = null
    private var progressJob: Job? = null
    private var currentAlbum: BaseGalleryInfo? = null

    fun play(tracks: List<MusicTrack>, start: Int, resumeAlbum: Boolean = false, autoplay: Boolean = true) {
        val track = tracks.getOrNull(start) ?: return
        cancelAlbumLoad()
        showAlbums = false
        opening?.cancel()
        release()
        hiddenByScroll = false
        visible = true
        preferences.edit().putBoolean("visible", true).remove("queueCleared").apply()
        queue = tracks
        index = start
        if (autoplay) ensureService()
        failure = null
        opening = scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { MusicHistory.load(track.albumInfo().gid) }.getOrNull()
            }
            val previous = tracks.indexOfFirst { it.progressKey == saved?.audioTrack }
            val next = if (resumeAlbum && previous >= 0) previous else start
            val position = if (previous == next) saved?.page?.toLong() ?: 0L else 0L
            startPlayer(next, position, autoplay)
        }
    }

    private fun saveProgress() {
        val album = currentAlbum ?: return
        val player = engine ?: return
        val key = queue[index].progressKey
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                runCatching { MusicHistory.save(album, key, position) }
            }
        }
    }

    private fun recordPlayback(player: ExoPlayer, track: MusicTrack) {
        progressJob = scope.launch {
            val info = withContext(Dispatchers.IO) { track.albumInfo() }
            if (!runCatching { MusicHistory.record(info) }.getOrDefault(false) || engine !== player) return@launch
            currentAlbum = info
            saveProgress()
            while (true) {
                delay(5000)
                if (player.isPlaying) saveProgress()
            }
        }
    }

    fun changeOutput(value: MusicOutput) {
        val position = engine?.currentPosition ?: 0L
        val play = failure != null || configuring || (!pausing && engine?.playWhenReady != false)
        output = value
        preferences.edit().putString("output", value.name).apply()
        select(index, position, play)
    }

    private var serviceStarted = false
    private fun ensureService() {
        if (serviceStarted) return
        MusicPlaybackService.start(context)
        serviceStarted = true
    }

    fun resume() {
        if (configuring || (inBackground && !background) || (pauseForVideo && videos.isNotEmpty())) return
        interruption.reset()
        val player = engine
        if (player == null || failure != null) {
            select(index)
        } else {
            ensureService()
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            fadePlayback(player, true)
        }
    }

    fun select(next: Int, position: Long = 0L, play: Boolean = true) {
        if (next !in queue.indices) return
        opening?.cancel()
        startPlayer(next, position, play)
    }

    private fun startPlayer(next: Int, position: Long, play: Boolean) {
        val track = queue.getOrNull(next) ?: return
        if (play) ensureService()
        release()
        index = next
        failure = null
        val usb = if (output == MusicOutput.Usb || output == MusicOutput.UsbDirect) {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } ?: run {
                failure = context.getString(R.string.music_no_usb)
                return
            }
        } else {
            null
        }
        val factory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableAudioFloatOutput(output == MusicOutput.FloatPcm || output == MusicOutput.Usb)
        val local = track.streamUrl == null && track.source is com.hippo.ehviewer.ui.main.BrowseCover.Local
        val player = ExoPlayer.Builder(context, factory)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 45_000, 350, 1_500)
                    .setBackBuffer(15_000, true)
                    .build(),
            )
            .setWakeMode(if (local) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            .build()
        engine = player
        player.setAudioAttributes(attributes, true)
        player.setHandleAudioBecomingNoisy(true)
        if (usb != null) {
            player.setPreferredAudioDevice(usb)
            val callback = object : AudioDeviceCallback() {
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    if (engine === player && removedDevices.any { it.id == usb.id }) {
                        release()
                        failure = context.getString(R.string.music_no_usb)
                    }
                }
            }
            usbCallback = callback
            manager.registerAudioDeviceCallback(callback, null)
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        // isPlaying can turn true before a playlist entry produces any audio.
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                if (engine === player && player.playerError == null && progressJob == null) recordPlayback(player, track)
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (engine === player) remoteSource?.holder?.touch()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (engine !== player) return
                if (isPlaying && !pausing && player.volume == 0f) fadePlayback(player, true)
                if (!isPlaying) saveProgress()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && index < queue.lastIndex) {
                    android.os.Handler(player.applicationLooper).post {
                        if (engine === player && !pausing && player.playWhenReady && player.playbackState == Player.STATE_ENDED) select(index + 1)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                configuring = false
                failure = error.errorCodeName
            }
        })
        if (track.streamUrl != null) {
            player.setMediaItem(MediaItem.fromUri(track.streamUrl), position)
        } else {
            val remote = if (local) null else MusicPlaybackSource { track.playbackSource() }
            remoteSource = remote
            val defaults = DefaultExtractorsFactory()
            val extractors = when (track.name.substringAfterLast('.').lowercase()) {
                "dts", "dtshd" -> ExtractorsFactory { arrayOf(RawDtsExtractor(), *defaults.createExtractors()) }
                else -> defaults
            }
            val data = StreamDocDataSource.Factory("music") { remote?.acquire() ?: track.playbackSource() }
            val source = ProgressiveMediaSource.Factory(data, extractors)
                .createMediaSource(MediaItem.fromUri(StreamDocDataSource.uriFor(track.name)))
            val entry = track.entry
            if (entry != null && (entry.startUs > 0 || entry.endUs != null)) {
                val clip = ClippingMediaSource.Builder(source).setStartPositionUs(entry.startUs)
                entry.endUs?.let { clip.setEndPositionUs(it) }
                player.setMediaSource(clip.build(), position)
            } else {
                player.setMediaSource(source, position)
            }
        }
        if (output == MusicOutput.UsbDirect && usb != null) {
            configuring = true
            player.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return
                    player.removeListener(this)
                    val format = group.getTrackFormat((0 until group.length).first { group.isTrackSelected(it) })
                    configuring = false
                    val accepted = Build.VERSION.SDK_INT >= 34 && runCatching {
                        configureDirect(usb, format.sampleRate, format.channelCount)
                    }.getOrDefault(false)
                    if (accepted) {
                        player.playWhenReady = play
                        updateInterruption()
                    } else {
                        failure = context.getString(R.string.music_no_direct)
                        player.stop()
                    }
                }
            })
        }
        player.playWhenReady = play && !configuring
        player.prepare()
        updateInterruption()
    }

    @androidx.annotation.RequiresApi(34)
    private fun configureDirect(device: AudioDeviceInfo, rate: Int, channels: Int): Boolean {
        val platform = attributes.platformAudioAttributes
        val mixer = manager.getSupportedMixerAttributes(device).firstOrNull {
            it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                it.format.sampleRate == rate && it.format.channelCount == channels &&
                it.format.encoding == AudioFormat.ENCODING_PCM_16BIT
        } ?: return false
        if (!manager.setPreferredMixerAttributes(platform, device, mixer)) return false
        clearMixer = { manager.clearPreferredMixerAttributes(platform, device) }
        return true
    }

    private fun release() {
        saveProgress()
        progressJob?.cancel()
        progressJob = null
        currentAlbum = null
        usbCallback?.let(manager::unregisterAudioDeviceCallback)
        usbCallback = null
        configuring = false
        interruption.reset()
        fade?.cancel()
        fade = null
        pausing = false
        engine?.release()
        remoteSource?.close()
        remoteSource = null
        engine = null
        runCatching { clearMixer?.invoke() }
        clearMixer = null
    }

    fun clearPlaylist() {
        preferences.edit().putBoolean("queueCleared", true).apply()
        stopQueue()
        showAlbums = true
    }

    private fun stopQueue() {
        cancelAlbumLoad()
        serviceStarted = false
        opening?.cancel()
        release()
        queue = emptyList()
        index = 0
        failure = null
        context.stopService(android.content.Intent(context, MusicPlaybackService::class.java))
    }

    fun close(dismiss: Boolean = true) {
        if (dismiss) preferences.edit().putBoolean("visible", false).remove("queueCleared").apply()
        stopQueue()
        expanded = false
        height = 0.dp
        visible = false
        undockedHere = false
        showAlbums = false
    }
}
