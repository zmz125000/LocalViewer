package com.hippo.ehviewer.ui.music

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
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
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.preferences.Snapshot
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.ui.PlaybackFocus
import com.hippo.ehviewer.ui.player.LegacyVideoExtractor
import com.hippo.ehviewer.ui.player.NetworkPlaybackRetry
import com.hippo.ehviewer.ui.player.StreamDocDataSource
import com.hippo.ehviewer.ui.reader.KeepScreenOnMode
import com.hippo.ehviewer.webdav.MediaSync
import com.hippo.ehviewer.webdav.musicSyncEnabled
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

internal fun interface MusicFolderOpener {
    fun open(target: LocalHistoryTarget, backToUpper: Boolean)

    operator fun invoke(target: LocalHistoryTarget) = open(target, backToUpper = false)
}

internal val LocalOpenMusicFolder = androidx.compose.runtime.compositionLocalOf<MusicFolderOpener?> { null }
internal val LocalMusicPlayer = staticCompositionLocalOf<MusicPlayer> { error("Missing music player") }

internal enum class AfterPlayback(val label: Int, val next: Boolean = false, val history: Boolean = false) {
    Stop(R.string.music_after_stop),
    Repeat(R.string.music_after_repeat),
    Next(R.string.music_after_next, next = true),
    History(R.string.music_after_history, history = true),
    NextAndHistory(R.string.music_after_next_history, next = true, history = true),
}

internal enum class MusicOpenMode(val label: Int) {
    PlayAlbum(R.string.music_play_album),
    AddAlbum(R.string.music_add_album),
    AddTrack(R.string.music_add_track),
}

internal enum class MusicOutput(val label: Int) {
    System(R.string.music_system),
    FloatPcm(R.string.music_float),
    Usb(R.string.music_usb),
    UsbDirect(R.string.music_direct),
    UsbDirectDop(R.string.music_direct_dop),
    UsbHostPcm(R.string.music_usb_host_pcm),
    UsbHost(R.string.music_usb_host),
    UsbNative(R.string.music_usb_native),
    ;

    val usesHost get() = this == UsbHost || this == UsbHostPcm || this == UsbNative
    val usesDirect get() = this == UsbDirect || this == UsbDirectDop
    val usesUsb get() = this == Usb || usesDirect || usesHost

    fun usesNative(track: MusicTrack) = this == UsbNative && track.isDsd
    fun usesDop(track: MusicTrack) = (this == UsbHost || this == UsbDirectDop) && track.isDsd

    fun usbWarning(track: MusicTrack, dopVolume: Boolean): Int = when {
        this == UsbDirectDop && usesDop(track) -> R.string.music_direct_dop_warning
        usesNative(track) -> R.string.music_usb_native_warning
        !usesDop(track) -> R.string.music_usb_pcm_warning
        dopVolume -> R.string.music_usb_host_warning
        else -> R.string.music_usb_unity_warning
    }

    fun rateLabel(track: MusicTrack, sampleRate: Int?, tagRate: Int?): String? {
        // Media3 sees packed words on the exclusive DSD paths. Tags may contain a PCM preview rate.
        val native = usesNative(track)
        if (native || usesDop(track)) {
            val bits = if (native) 32 else 16
            val rate = sampleRate?.times(bits)?.takeIf { it in dsdRates } ?: return null
            return "DSD${rate / 44100} · ${if (native) "Native" else "DoP"}"
        }
        val rate = sampleRate?.takeIf { it > 0 } ?: tagRate?.takeIf { it > 0 } ?: return null
        val khz = (rate / 1000.0).toString().removeSuffix(".0")
        return "$khz kHz"
    }
}

internal data class MusicOutputs(val preferred: MusicOutput, val fallback: MusicOutput) {
    fun active(connected: Boolean) = if (connected || !preferred.usesUsb) preferred else fallback

    fun choose(value: MusicOutput, connected: Boolean) = when {
        value.usesUsb -> copy(preferred = value)
        !connected && preferred.usesUsb -> copy(fallback = value)
        else -> MusicOutputs(value, value)
    }

    companion object {
        fun restore(preferred: String, fallback: String): MusicOutputs {
            val output = MusicOutput.entries.firstOrNull { it.name == preferred } ?: MusicOutput.System
            val normal = MusicOutput.entries.firstOrNull { !it.usesUsb && it.name == fallback } ?: MusicOutput.System
            return MusicOutputs(output, if (output.usesUsb) normal else output)
        }
    }
}

@UnstableApi
internal class MusicPlayer(
    private val context: Application,
    initial: Snapshot = runBlocking { Settings.snapshot() },
    val externalOpen: Boolean = false,
) {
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
    private var restoreVisible = initial[Settings.musicPlayerVisible]
    private var queueCleared = initial[Settings.musicQueueCleared]

    private fun saveSession(show: Boolean, cleared: Boolean) {
        restoreVisible = show
        queueCleared = cleared
        if (!externalOpen) Settings.saveMusicSession(show, cleared)
    }

    fun restoreIfOpen() {
        if (visible || !restoreVisible) return
        visible = true
        showAlbums = false
        if (!queueCleared) loadAlbum(null)
    }

    fun show() {
        visible = true
        saveSession(show = true, cleared = queueCleared)
        hiddenByScroll = false
        expanded = true
        showAlbums = queue.isEmpty()
        if (queue.isEmpty() && !loadingAlbum && !queueCleared) loadAlbum(null)
    }

    private var albumJob: Job? = null
    var loadingAlbum by mutableStateOf(false)
        private set

    // A menu open restores the latest visible album without starting playback.
    fun loadAlbum(album: com.ehviewer.core.model.GalleryInfo?, append: Boolean = false, preview: Boolean = false) {
        loadTracks(append, restore = album == null, history = true, preview = preview) {
            val row = album ?: MusicHistory.latestAlbum() ?: return@loadTracks emptyList()
            if (album != null || LocalHistory.parse(row) is LocalHistoryTarget.LocalFile) {
                return@loadTracks MusicHistory.reopen(row)
            }
            coroutineScope {
                // Blocking SMB calls can outlive coroutine cancellation. Stop the UI wait
                // on Main and discard late results without changing shared socket timeouts.
                val deadline = launch(Dispatchers.Main) {
                    delay(5_000)
                    cancelAlbumLoad()
                }
                try {
                    MusicHistory.reopen(row)
                } finally {
                    deadline.cancel()
                }
            }
        }
    }

    fun loadBookmark(bookmark: MusicBookmark, append: Boolean = false) {
        loadTracks(append, restore = false, history = false) { bookmark.loadTracks() }
    }

    fun playServerSection(shuffle: Boolean, load: suspend () -> List<MusicTrack>) {
        loadTracks(append = false, restore = false, history = false) {
            val tracks = load()
            if (shuffle) tracks.shuffled() else tracks
        }
    }

    fun playSection(folder: MusicFolder<*>, playlists: Boolean, shuffle: Boolean) {
        loadTracks(append = false, restore = false, history = false, browser = folder) {
            val songs = folder.sectionTracks(playlists)
            if (shuffle) songs.shuffled() else songs
        }
    }

    fun playPlaylists(playlists: List<MusicBookmark>, shuffle: Boolean) {
        loadTracks(append = false, restore = false, history = false) {
            val tracks = buildList {
                for (playlist in playlists) {
                    val songs = runCatching { playlist.loadTracks() }.getOrElse {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        continue
                    }
                    addAll(songs)
                }
            }.newPlaylistTracks(emptyList())
            if (shuffle) tracks.shuffled() else tracks
        }
    }

    private val favoritesLabel get() = context.getString(com.ehviewer.core.i18n.R.string.browse_favorites)

    fun addToQueue(load: suspend () -> List<MusicTrack>) {
        loadTracks(append = true, restore = false, history = false, load = load)
    }

    fun addFavorite(load: suspend () -> List<MusicTrack>) {
        scope.launch {
            val tracks = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() }
            val songs = tracks.orEmpty().mapNotNull(MusicTrack::savedSong)
            val message = when {
                tracks.isNullOrEmpty() -> context.getString(R.string.music_load_failed)
                songs.size != tracks.size -> context.getString(R.string.music_stream_warning)
                else -> {
                    val favorites = bookmarks(Settings.musicShelf.value).withFavorites(favoritesLabel).first()
                    val updated = favorites.appendSongs(songs)
                    val id = if (updated === favorites) R.string.music_already_in_playlist else R.string.music_added_to_playlist
                    if (updated !== favorites) updateShelf(updated)
                    context.getString(id, favorites.name)
                }
            }
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadTracks(
        append: Boolean,
        restore: Boolean,
        history: Boolean,
        browser: MusicFolder<*>? = null,
        preview: Boolean = false,
        load: suspend () -> List<MusicTrack>,
    ) {
        cancelAlbumLoad()
        loadingAlbum = true
        albumJob = scope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                when {
                    tracks.isNullOrEmpty() -> if (!restore) {
                        val message = when {
                            history -> com.ehviewer.core.i18n.R.string.history_unavailable
                            tracks == null -> R.string.music_load_failed
                            else -> R.string.music_empty_folder
                        }
                        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    append && queue.isNotEmpty() -> appendTracks(tracks)
                    else -> {
                        albumJob = null
                        val keepHistory = restore && showAlbums
                        if (browser != null) {
                            playFromBrowser(tracks, 0, browser = browser)
                        } else {
                            val autoplay = !restore && !append
                            play(tracks, 0, resumeAlbum = history && !append, autoplay = autoplay)
                            if (preview && autoplay) showDockedPreview()
                        }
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
        loadingAlbum = false
    }

    var hiddenByScroll by mutableStateOf(false)
    var settingsOpen by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var height by mutableStateOf(0.dp)
    private var previewJob by mutableStateOf<Job?>(null)
    val previewing get() = previewJob != null
    val pinnedHeight get() = if (docked && !previewing) 0.dp else height

    fun hidePreview() {
        previewJob?.cancel()
        previewJob = null
    }

    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    private var preferDock by mutableStateOf(initial[Settings.musicDock])

    var autoDock by mutableStateOf(initial[Settings.musicAutoDock])
        private set
    var background by mutableStateOf(initial[Settings.musicBackground])
        private set
    var pauseForVideo by mutableStateOf(initial[Settings.musicPauseForVideo])
        private set

    var seamless by mutableStateOf(initial[Settings.musicSeamless])
        private set

    var resumeProgress by mutableStateOf(initial[Settings.musicResumeProgress])
        private set

    fun toggleResumeProgress() {
        resumeProgress = !resumeProgress
        Settings.musicResumeProgress.value = resumeProgress
    }

    var stopAfter by mutableStateOf(KeepScreenOnMode.OFF)
        private set
    private var sleepTimer: Job? = null

    // One timer for the whole session, independent of track changes and the player UI.
    fun changeStopAfter(mode: KeepScreenOnMode) {
        sleepTimer?.cancel()
        sleepTimer = null
        val timeout = mode.timeoutMs
        stopAfter = if (timeout == null) KeepScreenOnMode.OFF else mode
        if (timeout == null) return
        sleepTimer = scope.launch {
            delay(timeout)
            stopAfter = KeepScreenOnMode.OFF
            sleepTimer = null
            continuation?.cancel()
            albumSkip?.cancel()
            cancelAlbumLoad()
            if (engine == null) opening?.cancel()
            pause()
        }
    }

    var afterPlayback by mutableStateOf(AfterPlayback.entries.firstOrNull { it.name == initial[Settings.musicAfterPlayback] } ?: AfterPlayback.Stop)
        private set
    private var continuation: Job? = null
    private var remainingHistory: Set<Long>? = null
    private var browserFolder: MusicFolder<*>? = null

    fun changeAfterPlayback(mode: AfterPlayback) {
        if (afterPlayback == mode) return
        continuation?.cancel()
        remainingHistory = null
        afterPlayback = mode
        Settings.musicAfterPlayback.value = mode.name
    }

    var openMode by mutableStateOf(MusicOpenMode.entries.firstOrNull { it.name == initial[Settings.musicOpenMode] } ?: MusicOpenMode.PlayAlbum)
        private set

    fun changeOpenMode(mode: MusicOpenMode) {
        openMode = mode
        Settings.musicOpenMode.value = mode.name
    }

    fun toggleSeamless() {
        seamless = !seamless
        Settings.musicSeamless.value = seamless
        engine?.let(::updateNextTrack)
    }

    // Reset only the outgoing host after a swipe so the incoming host still slides in.
    var dockSwipeId by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    var undockSwipeId by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    fun swipeDock() {
        if (docked) undockSwipeId++ else dockSwipeId++
        toggleDock()
    }

    fun toggleDock() {
        hidePreview()
        expanded = false
        preferDock = !docked
        undockedHere = !preferDock && forceDock
        Settings.musicDock.value = preferDock
        hiddenByScroll = false
    }

    fun toggleAutoDock() {
        val previous = docked
        autoDock = !autoDock
        undockedHere = false
        if (autoDock) preferDock = false
        if (previous != docked) expanded = false
        Settings.saveMusicDock(autoDock, preferDock)
    }

    fun toggleBackground() {
        background = !background
        Settings.musicBackground.value = background
        updateInterruption()
    }

    fun toggleVideo() {
        pauseForVideo = !pauseForVideo
        Settings.musicPauseForVideo.value = pauseForVideo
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
        // A manual fade may already be in progress when video takes over the media stream.
        if (active && pauseForVideo && pausing) engine?.let { fadePlayback(it, false, immediate = true) }
        updateInterruption()
    }

    private fun updateInterruption() {
        if ((pauseForVideo && videos.isNotEmpty()) || (inBackground && !background)) finishOutgoing()
        val player = engine ?: return
        val action = interruption.update(
            wantsPlayback = !pausing && player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            videoBlocks = pauseForVideo && videos.isNotEmpty(),
            backgroundBlocks = inBackground && !background,
        )
        when (action) {
            MusicInterruption.Action.Pause -> fadePlayback(player, false, immediate = pauseForVideo && videos.isNotEmpty())
            MusicInterruption.Action.Resume -> if (failure == null) fadePlayback(player, true)
            MusicInterruption.Action.None -> Unit
        }
    }

    private class OutgoingTrack(val player: ExoPlayer, val sources: List<MusicPlaybackSource>) {
        fun release() {
            player.release()
            sources.forEach { it.close() }
        }
    }

    private var outgoing: OutgoingTrack? = null

    private fun finishOutgoing() {
        val previous = outgoing ?: return
        outgoing = null
        previous.release()
    }

    private var manuallyPaused = false
    private var fade: Job? = null
    var pausing by mutableStateOf(false)
        private set

    private suspend fun rampVolume(durationMs: Float, step: (Float) -> Unit) {
        val began = android.os.SystemClock.elapsedRealtime()
        do {
            delay(10)
            val fraction = ((android.os.SystemClock.elapsedRealtime() - began) / durationMs).coerceAtMost(1f)
            step(fraction)
        } while (fraction < 1f)
    }

    // A resumed sink may reuse its clock without a new audio-position event.
    // On first play give the sink priority over Media3's estimated position.
    private fun awaitFadeIn(player: ExoPlayer, firstStart: Boolean) {
        fade?.cancel()
        fade = scope.launch {
            val initial = player.currentPosition
            if (firstStart) delay(250)
            while (engine === player && player.isPlaying && !pausing) {
                if (player.currentPosition > initial) {
                    fadePlayback(player, true)
                    return@launch
                }
                delay(8)
            }
        }
    }

    private fun fadePlayback(player: ExoPlayer, play: Boolean, immediate: Boolean = false) {
        if (play && manuallyPaused) return
        fade?.cancel()
        if (!play) finishOutgoing()
        pausing = !play
        if (immediate || activeOutput.usesDirect || activeOutput.usesHost || (!play && !player.isPlaying)) {
            pausing = false
            player.playWhenReady = play
            return
        }
        if (play && !player.isPlaying) {
            // Start the ramp only when audio actually starts after buffering.
            player.volume = 0f
            player.play()
            return
        }
        val start = player.volume
        val target = if (play) 1f else 0f
        val previous = outgoing
        val previousVolume = previous?.player?.volume ?: 0f
        fade = scope.launch {
            rampVolume(if (previous != null) 140f else 70f) { fraction ->
                player.volume = start + (target - start) * fraction
                if (previous != null && outgoing === previous) previous.player.volume = previousVolume * (1f - fraction)
            }
            finishOutgoing()
            if (!play) {
                player.pause()
                pausing = false
            }
        }
    }

    fun pause() {
        manuallyPaused = true
        if (engine == null && outgoing != null) {
            opening?.cancel()
            finishOutgoing()
        }
        PlaybackFocus.cancel(engine)
        interruption.reset()
        engine?.let { fadePlayback(it, false) }
    }

    fun removeHistory(album: com.ehviewer.core.database.model.GalleryEntity) {
        scope.launch { MusicHistory.remove(album) }
    }

    fun clearHistory() {
        continuation?.cancel()
        remainingHistory = null
        cancelAlbumLoad()
        progressJob?.cancel()
        progressJob = null
        currentAlbum = null
        scope.launch { MusicHistory.clear() }
    }

    private var usbCallback: AudioDeviceCallback? = null
    private var directProcessor: UsbDirectProcessor? = null
    private var outputs by mutableStateOf(MusicOutputs.restore(initial[Settings.musicOutput], initial[Settings.musicFallbackOutput]))
    var usbStatus by mutableStateOf(UsbOutputStatus())
        private set
    private var usbDirectRequested = false
    private var activeOutput by mutableStateOf(outputs.preferred)
    val output get() = if (engine == null) outputs.preferred else activeOutput
    var queue by mutableStateOf(emptyList<MusicTrack>())
        private set
    var index by mutableStateOf(0)
        private set
    var engine by mutableStateOf<ExoPlayer?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set

    private val remoteSources = mutableMapOf<Int, MusicPlaybackSource>()
    private var opening: Job? = null
    private var progressJob: Job? = null
    private var currentAlbum: BaseGalleryInfo? = null

    var savingPlaylist by mutableStateOf(false)
        private set

    fun saveQueueAsPlaylist() {
        if (savingPlaylist || queue.isEmpty()) return
        val snapshot = queue
        saveNewPlaylist { snapshot }
    }

    fun saveNewPlaylist(load: suspend () -> List<MusicTrack>) {
        if (savingPlaylist) return
        savingPlaylist = true
        scope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { runCatching { load() }.getOrNull() }.orEmpty().newPlaylistTracks(emptyList())
                if (tracks.isEmpty()) {
                    android.widget.Toast.makeText(context, R.string.music_load_failed, android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val songs = tracks.mapNotNull(MusicTrack::savedSong)
                if (songs.size != tracks.size) {
                    android.widget.Toast.makeText(context, R.string.music_stream_warning, android.widget.Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val tags = playlistTags(tracks)
                val name = suggestPlaylistName(tags, bookmarks(Settings.musicShelf.value).withFavorites(favoritesLabel))
                updateShelf(MusicBookmark(java.util.UUID.randomUUID().toString(), name, songs = songs))
                android.widget.Toast.makeText(context, context.getString(R.string.music_added_to_playlist, name), android.widget.Toast.LENGTH_SHORT).show()
            } finally {
                savingPlaylist = false
            }
        }
    }

    fun appendTrack(track: MusicTrack, browser: MusicFolder<*>? = null) {
        scope.launch { appendTracks(listOf(track), browser) }
    }

    suspend fun appendTracks(tracks: List<MusicTrack>, browser: MusicFolder<*>? = null) {
        if (tracks.isEmpty()) return
        if (queue.isEmpty()) {
            play(tracks, 0, autoplay = false, browser = browser)
            return
        }
        // Initial album discovery can still replace the provisional single-track queue.
        val pending = opening
        pending?.join()
        if (pending !== opening || queue.isEmpty()) return
        browserFolder = browser
        queue = queue + tracks
        engine?.let(::updateNextTrack)
        showAlbums = false
        hiddenByScroll = false
    }

    private fun showDockedPreview() {
        if (!docked) return
        hidePreview()
        previewJob = scope.launch {
            delay(2000)
            androidx.compose.runtime.snapshotFlow { expanded || settingsOpen }.first { !it }
            previewJob = null
        }
    }

    fun playFromBrowser(tracks: List<MusicTrack>, start: Int, resumeAlbum: Boolean = false, folder: List<MusicTrack>? = null, browser: MusicFolder<*>? = null) {
        if (start !in tracks.indices) return
        play(tracks, start, resumeAlbum, folder = folder, browser = browser)
        showDockedPreview()
    }

    fun play(tracks: List<MusicTrack>, start: Int, resumeAlbum: Boolean = false, autoplay: Boolean = true, folder: List<MusicTrack>? = null, browser: MusicFolder<*>? = null) {
        val track = tracks.getOrNull(start) ?: return
        manuallyPaused = !autoplay
        remainingHistory = null
        cancelAlbumLoad()
        showAlbums = false
        opening?.cancel()
        release(crossfade = autoplay)
        hiddenByScroll = false
        visible = true
        saveSession(show = true, cleared = false)
        browserFolder = browser
        queue = tracks
        index = start
        if (autoplay) ensureService()
        failure = null
        opening = scope.launch {
            val saved = if (!externalOpen && resumeProgress) {
                withContext(Dispatchers.IO) {
                    runCatching { MusicHistory.load(track.albumInfo().gid) }.getOrNull()
                }
            } else {
                null
            }
            val previous = saved?.audioTrack?.let { key -> tracks.indexOfFirst { it.progressKey == key } } ?: -1
            val next = if (resumeAlbum && previous >= 0) previous else start
            val position = if (previous == next) saved?.page?.toLong() ?: 0L else 0L
            val play = autoplay && !manuallyPaused
            startPlayer(next, position, play, crossfade = play)
            if (folder != null) {
                val album = withContext(Dispatchers.IO) { folderAlbum(folder, track) }
                val player = engine ?: return@launch
                if (album.size == 1) return@launch
                // The selected file is already playing. Move its handle with it.
                queue = album
                index = album.indexOf(track)
                remoteSources.remove(0)?.let { remoteSources[index] = it }
                if (player.playbackState == Player.STATE_ENDED && player.playWhenReady && index < queue.lastIndex) {
                    startPlayer(index + 1, 0L, true)
                } else {
                    updateNextTrack(player)
                }
            }
        }
    }

    private var serverSync: MediaSync? = null

    private fun saveProgress(completed: Boolean = false, stopping: Boolean = false) {
        val album = currentAlbum ?: return
        val player = engine ?: return
        val track = queue[index]
        val key = track.progressKey
        val file = track.source as? com.hippo.ehviewer.ui.main.BrowseCover.WebDav
        if (file != null && ServerLocation.parse(file.remoteRelativeFile) != null && musicSyncEnabled) {
            val sync = serverSync ?: MediaSync().also { serverSync = it }
            val ended = completed || player.playbackState == Player.STATE_ENDED
            val state = when {
                stopping || ended -> "stopped"
                player.isPlaying -> "playing"
                else -> "paused"
            }
            val duration = track.indexedTags?.durationMs?.takeIf { it > 0 } ?: player.duration.coerceAtLeast(0)
            val source = com.hippo.ehviewer.ui.player.InternalVideoSource.WebDav(file.sourceId, file.remoteRelativeFile)
            sync.update(source, if (ended) duration else player.currentPosition, duration, state, album.gid)
        }
        val position = if (completed || player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                runCatching { MusicHistory.save(album, key, position) }
            }
        }
    }

    private fun recordPlayback(player: ExoPlayer, track: MusicTrack, transition: Boolean = false) {
        if (externalOpen) return
        progressJob = scope.launch {
            // A continuous AudioTrack may not emit another audio-position-advancing event.
            if (transition) {
                while (!player.isPlaying || player.currentPosition <= 0) {
                    if (player.playerError != null || player.playbackState == Player.STATE_ENDED) return@launch
                    delay(if (player.isPlaying) 50L else 1000L)
                }
            }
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

    private val usbManager by lazy { context.getSystemService(UsbManager::class.java) }
    private var usbReceiver: BroadcastReceiver? = null

    private var skipHostWarning = initial[Settings.musicSkipHostWarning]
    private var skipNativeWarning = initial[Settings.musicSkipNativeWarning]
    private var skipDopWarning = initial[Settings.musicSkipDopWarning]
    private var confirmedHost: Pair<Int, MusicOutput>? = null
    var hostWarning by mutableStateOf<MusicOutput?>(null)
        private set

    fun answerHostWarning(accept: Boolean, skip: Boolean = false) {
        val output = hostWarning ?: return
        hostWarning = null
        val player = engine ?: return
        if (!accept) {
            pause()
            return
        }
        if (output == MusicOutput.UsbDirectDop) {
            val device = usbDevice() ?: return
            confirmedHost = device.id to output
            if (skip) Settings.musicSkipDirectDopWarning.value = true
            if (player.playWhenReady) player.prepare()
            return
        }
        val device = usbManager?.audioDevice() ?: return
        if (device.deviceId != warningDeviceId) return
        if (skip) {
            if (output == MusicOutput.UsbNative) {
                skipNativeWarning = true
                Settings.musicSkipNativeWarning.value = true
            } else if (output == MusicOutput.UsbHost) {
                skipDopWarning = true
                Settings.musicSkipDopWarning.value = true
            } else {
                skipHostWarning = true
                Settings.musicSkipHostWarning.value = true
            }
        }
        confirmedHost = device.deviceId to output
        if (player.playWhenReady) prepareHost(player, device)
    }

    private fun watchHost(player: ExoPlayer, device: UsbDevice?) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (engine !== player) return
                val current = usbManager?.audioDevice()
                if (current?.deviceId == device?.deviceId) return
                confirmedHost = null
                // Detaching must never send ongoing playback to the speaker.
                startPlayer(index, player.currentPosition, device == null && !pausing && player.playWhenReady)
            }
        }
        hostReceiver = receiver
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private var hostReceiver: BroadcastReceiver? = null

    private var warningDeviceId: Int? = null

    private fun prepareHost(player: ExoPlayer, device: UsbDevice) {
        val output = activeOutput
        val skip = when (output) {
            MusicOutput.UsbNative -> skipNativeWarning
            MusicOutput.UsbHost -> skipDopWarning
            else -> skipHostWarning
        }
        if (!skip && confirmedHost != (device.deviceId to output)) {
            warningDeviceId = device.deviceId
            hostWarning = output
            return
        }
        val host = requireNotNull(usbManager)
        val action = "${context.packageName}.USB_AUDIO.${device.deviceId}"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (engine !== player) return
                if (intent.action == action) {
                    if (host.hasPermission(device)) {
                        player.prepare()
                    } else {
                        player.pause()
                        failure = context.getString(R.string.music_usb_host_failed)
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(action),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        usbReceiver = receiver
        if (host.hasPermission(device)) {
            player.prepare()
        } else {
            val intent = Intent(action).setPackage(context.packageName)
            try {
                host.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT))
            } catch (e: RuntimeException) {
                android.util.Log.w("UsbHost", "Cannot request device permission", e)
                player.pause()
                failure = context.getString(R.string.music_usb_host_failed)
            }
        }
    }

    private fun usbDevice() = manager.usbAudioDevice()

    fun resetSettings() {
        Settings.resetMusicSettings()
        changeStopAfter(KeepScreenOnMode.OFF)
        continuation?.cancel()
        remainingHistory = null
        afterPlayback = AfterPlayback.valueOf(Settings.musicAfterPlayback.defaultValue)
        openMode = MusicOpenMode.valueOf(Settings.musicOpenMode.defaultValue)
        resumeProgress = Settings.musicResumeProgress.defaultValue
        background = Settings.musicBackground.defaultValue
        pauseForVideo = Settings.musicPauseForVideo.defaultValue
        seamless = Settings.musicSeamless.defaultValue
        val wasDocked = docked
        preferDock = Settings.musicDock.defaultValue
        autoDock = Settings.musicAutoDock.defaultValue
        undockedHere = false
        if (wasDocked != docked) expanded = false
        updateInterruption()
        val defaults = MusicOutputs.restore(Settings.musicOutput.defaultValue, Settings.musicFallbackOutput.defaultValue)
        if (outputs != defaults) {
            outputs = defaults
            confirmedHost = null
            restartForOutput()
        } else {
            engine?.let(::updateNextTrack)
        }
    }

    fun changeOutput(value: MusicOutput) {
        val connected = if (value.usesHost || outputs.preferred.usesHost) usbManager?.audioDevice() != null else usbDevice() != null
        val previous = outputs
        val selected = outputs.choose(value, connected)
        if (selected == previous && value == output) return
        if (previous.preferred != selected.preferred) confirmedHost = null
        outputs = selected
        Settings.saveMusicOutput(outputs.preferred.name, outputs.fallback.name)
        if (!connected && value.usesUsb) {
            android.widget.Toast.makeText(context, R.string.music_no_usb, android.widget.Toast.LENGTH_SHORT).show()
            if (previous.preferred.usesUsb && previous.preferred.usesHost == value.usesHost) return
        }
        restartForOutput()
    }

    private fun restartForOutput() {
        val player = engine ?: return
        val play = !pausing && player.playWhenReady && player.playbackState != Player.STATE_ENDED
        startPlayer(index, player.currentPosition, play)
    }

    private fun watchUsb(player: ExoPlayer, usb: AudioDeviceInfo?) {
        val callback = object : AudioDeviceCallback() {
            private fun reroute() {
                if (engine !== player || player.playbackState == Player.STATE_ENDED || player.playerError != null) return
                if (outputs.preferred.usesHost) {
                    if (usbManager?.audioDevice() == null) return
                } else if (usbDevice()?.id == usb?.id) {
                    return
                }
                confirmedHost = null
                // Never send ongoing DAC playback to the speaker after unplugging.
                val play = usb == null && !pausing && player.playWhenReady
                startPlayer(index, player.currentPosition, play)
            }

            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = reroute()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = reroute()
        }
        usbCallback = callback
        manager.registerAudioDeviceCallback(callback, android.os.Handler(player.applicationLooper))
    }

    private var serviceStarted by mutableStateOf(false)

    // Keep the music session in control through pauses, buffering and track changes.
    val keepMusicControlsDuringVideo get() = serviceStarted && !pauseForVideo

    private fun ensureService() {
        if (externalOpen || serviceStarted) return
        MusicPlaybackService.start(context)
        serviceStarted = true
    }

    fun resume() {
        if ((inBackground && !background) || (pauseForVideo && videos.isNotEmpty())) return
        manuallyPaused = false
        interruption.reset()
        val player = engine
        if (player == null || failure != null) {
            val retryPosition = if (player != null && index in remoteSources && (player.playerError?.errorCode ?: 0) in 2000..2999) player.currentPosition else 0L
            select(index, retryPosition)
        } else {
            ensureService()
            if (player.playbackState == Player.STATE_ENDED) {
                if (outputs.preferred.usesUsb) {
                    select(index)
                    return
                }
                player.seekTo(0)
            }
            fadePlayback(player, true)
        }
    }

    private var albumSkip: Job? = null

    fun skipAlbum(forward: Boolean) {
        val tracks = queue
        val start = index
        albumSkip?.cancel()
        albumSkip = scope.launch {
            val target = withContext(Dispatchers.IO) { tracks.adjacentAlbumStart(start, forward) }
            albumSkip = null
            if (target != null && queue === tracks && index == start) select(target)
        }
    }

    fun select(next: Int, position: Long = 0L, play: Boolean = true) {
        if (next !in queue.indices) return
        manuallyPaused = !play
        opening?.cancel()
        startPlayer(next, position, play, crossfade = play)
    }

    private fun advanceAfterEnd(player: ExoPlayer) {
        fun finished() = engine === player && !pausing && player.playWhenReady && player.playbackState == Player.STATE_ENDED
        if (externalOpen || !finished()) return
        if (index < queue.lastIndex) {
            startPlayer(index + 1, 0L, true)
            return
        }
        val mode = afterPlayback
        if (mode == AfterPlayback.Stop || continuation?.isActive == true) return
        continuation = scope.launch {
            // A folder scan or a manual append may still be extending this queue.
            opening?.join()
            albumJob?.join()
            if (!finished()) return@launch
            if (index < queue.lastIndex) {
                startPlayer(index + 1, 0L, true)
                return@launch
            }
            if (mode == AfterPlayback.Repeat) {
                startPlayer(0, 0L, true)
                return@launch
            }
            val browser = browserFolder
            if (mode.next && browser != null) {
                val queued = queue
                val next = withContext(Dispatchers.IO) { browser.nextTracks(queued) }
                if (!finished()) return@launch
                if (index < queue.lastIndex || next.isNotEmpty()) {
                    if (index == queue.lastIndex) queue = queue + next
                    startPlayer(index + 1, 0L, true)
                    return@launch
                }
            }
            if (!mode.history) return@launch
            val rows = MusicHistory.albums().first()
            val pending = remainingHistory ?: rows.mapTo(linkedSetOf()) { it.gid }
            val candidates = historyCandidates(rows, queue, pending)
            remainingHistory = candidates.mapTo(mutableSetOf()) { it.gid }
            for (row in candidates) {
                if (!finished() || index != queue.lastIndex) return@launch
                val tracks = withContext(Dispatchers.IO) {
                    runCatching { MusicHistory.reopen(row) }.getOrNull()
                }
                remainingHistory = remainingHistory.orEmpty() - row.gid
                if (tracks.isNullOrEmpty()) continue
                if (!finished()) return@launch
                if (index == queue.lastIndex) {
                    browserFolder = null
                    queue = queue + tracks
                }
                startPlayer(index + 1, 0L, true)
                return@launch
            }
        }
    }

    private fun fileSource(at: Int, hostRateLimit: Int = 352800): MediaSource {
        val track = queue[at]
        val dop = activeOutput.usesDop(track)
        val nativeDsd = activeOutput.usesNative(track)
        val pcmChannels = when {
            !track.isDsd || activeOutput.usesHost -> emptyList()
            activeOutput.usesUsb -> usbDevice()?.channelCounts?.toList().orEmpty()
            else -> listOf(1, 2, 3, 4, 5, 6)
        }
        val pcmRates = when {
            !track.isDsd || dop || nativeDsd -> emptyList()
            activeOutput == MusicOutput.UsbHostPcm -> DsfPcmSource.DSD_PCM_RATES.filter { it <= hostRateLimit }
            activeOutput.usesUsb -> {
                val supported = usbDevice()?.sampleRates
                DsfPcmSource.DSD_PCM_RATES.filter { supported != null && it in supported }
            }
            else -> emptyList()
        }
        val remote = if (track.source is com.hippo.ehviewer.ui.main.BrowseCover.Local) {
            null
        } else {
            MusicPlaybackSource { track.playbackSource(dop = dop, pcmRates = pcmRates, nativeDsd = nativeDsd, pcmChannels = pcmChannels) }.also { remoteSources[at] = it }
        }
        val defaults = DefaultExtractorsFactory()
        val data = StreamDocDataSource.Factory("music") { remote?.acquire() ?: track.playbackSource(dop = dop, pcmRates = pcmRates, nativeDsd = nativeDsd, pcmChannels = pcmChannels) }
        val uri = StreamDocDataSource.uriFor(track.name)
        val discTrack = track.entry?.takeIf { it.dvdAudio.isNotEmpty() }
        val extension = if (discTrack != null) "aob" else track.name.substringAfterLast('.').lowercase()
        val extractors = when (extension) {
            "aob", "mlp" -> ExtractorsFactory {
                arrayOf(
                    LegacyVideoExtractor(
                        uri,
                        data,
                        audioDemuxer = if (extension == "aob") "mpeg" else "mlp",
                        audioDurationUs = discTrack?.durationMs?.times(1000),
                    ),
                )
            }
            "dts", "dtshd" -> ExtractorsFactory { arrayOf(RawDtsExtractor(), *defaults.createExtractors()) }
            else -> defaults
        }
        val source = ProgressiveMediaSource.Factory(data, extractors).createMediaSource(MediaItem.fromUri(uri))
        val entry = track.entry ?: return source
        if (entry.startUs == 0L && entry.endUs == null) return source
        val clip = ClippingMediaSource.Builder(source).setStartPositionUs(entry.startUs)
        entry.endUs?.let { clip.setEndPositionUs(it) }
        return clip.build()
    }

    // Keep only the current file and one successor in Media3. USB Direct must
    // negotiate mixer attributes per track, and URL streams may be live.
    private fun updateNextTrack(player: ExoPlayer) {
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_ENDED) return
        val next = index + 1
        val preload = seamless && !usbDirectRequested && next in queue.indices &&
            queue[index].streamUrl == null && queue[next].streamUrl == null
        val network = remoteSources.containsKey(index) || (preload && queue[next].source !is com.hippo.ehviewer.ui.main.BrowseCover.Local)
        player.setWakeMode(if (network || queue[index].streamUrl != null) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
        if (preload && !player.hasNextMediaItem()) {
            player.addMediaSource(fileSource(next))
        } else if (!preload && player.hasNextMediaItem()) {
            player.removeMediaItem(player.currentMediaItemIndex + 1)
            remoteSources.remove(next)?.close()
        }
    }

    private var usbStartup: Job? = null

    private fun startPlayer(next: Int, position: Long, play: Boolean, mixedUsb: Boolean = false, hostRateLimit: Int = 352800, crossfade: Boolean = false) {
        val track = queue.getOrNull(next) ?: return
        if (play) ensureService()
        if (engine != null) release(crossfade)
        index = next
        failure = null
        val host = if (outputs.preferred.usesHost) usbManager?.audioDevice() else null
        val usb = if (outputs.preferred.usesUsb && !outputs.preferred.usesHost) usbDevice() else null
        activeOutput = if (mixedUsb && usb != null) MusicOutput.Usb else outputs.active(usb != null || host != null)
        if (!play || activeOutput.usesDirect || activeOutput.usesHost) finishOutgoing()
        val status = usbStatus
        val directDop = activeOutput == MusicOutput.UsbDirectDop && track.isDsd
        usbDirectRequested = activeOutput.usesDirect || mixedUsb || host != null
        if (activeOutput.usesDirect && usb != null) {
            lateinit var processor: UsbDirectProcessor
            val stopDop = {
                scope.launch {
                    if (directProcessor === processor) {
                        engine?.stop()
                        failure = context.getString(R.string.music_dop_failed)
                    }
                }
                Unit
            }
            processor = UsbDirectProcessor(manager, usb, attributes, directDop, status, stopDop) { _, _ ->
                scope.launch {
                    if (directProcessor !== processor || !activeOutput.usesDirect) return@launch
                    status.description = context.getString(R.string.music_mixed_usb)
                    activeOutput = MusicOutput.Usb
                    android.widget.Toast.makeText(context, R.string.music_mixed_usb, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            directProcessor = processor
        }
        val factory = (
            if (host != null) {
                UsbHostFactory(context, host, activeOutput.usesDop(track), activeOutput.usesNative(track), status)
            } else {
                directProcessor?.factory(context) ?: DefaultRenderersFactory(context)
            }
            )
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableAudioFloatOutput(activeOutput == MusicOutput.FloatPcm || activeOutput == MusicOutput.Usb)
        val local = track.streamUrl == null && track.source is com.hippo.ehviewer.ui.main.BrowseCover.Local
        val player = ExoPlayer.Builder(context, factory)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(if (local) 15_000 else 30_000, 45_000, 350, 1_500)
                    .setBackBuffer(15_000, true)
                    .build(),
            )
            .setWakeMode(if (local) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            .build()
        engine = player
        // Only the incoming player should manage focus during the overlap.
        outgoing?.player?.setAudioAttributes(attributes, false)
        if (crossfade && !activeOutput.usesDirect && !activeOutput.usesHost) player.volume = 0f
        player.setAudioAttributes(attributes, true)
        // Claiming the interface can remove the system audio route. Monitor physical
        // detachment instead for the exclusive USB sink.
        player.setHandleAudioBecomingNoisy(host == null)
        if (usb != null) player.setPreferredAudioDevice(usb)
        if (outputs.preferred.usesHost) watchHost(player, host)
        if (outputs.preferred.usesUsb && host == null) watchUsb(player, usb)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        fun recoverUsb(start: Long) {
            if (engine !== player || !activeOutput.usesDirect || usbDevice()?.id != usb?.id) return
            if (directDop) {
                player.stop()
                failure = context.getString(R.string.music_dop_failed)
                return
            }
            android.widget.Toast.makeText(context, R.string.music_mixed_usb, android.widget.Toast.LENGTH_SHORT).show()
            // Keep the saved preference so the next track tries direct output again.
            startPlayer(index, start, play = player.playWhenReady, mixedUsb = true)
        }
        fun prepareDirectDop() {
            if (player.playbackState != Player.STATE_IDLE || !player.playWhenReady || player.playerError != null) return
            if (usb == null || usbDevice()?.id != usb.id) return
            if (confirmedHost == (usb.id to MusicOutput.UsbDirectDop) || Settings.musicSkipDirectDopWarning.value) {
                player.prepare()
            } else {
                hostWarning = MusicOutput.UsbDirectDop
            }
        }
        var audioStarted = false
        // isPlaying can turn true before a playlist entry produces any audio.
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                if (engine !== player) return
                audioStarted = true
                if (player.isPlaying && !pausing && player.volume == 0f) fadePlayback(player, true)
                usbStartup?.cancel()
                if (usbDirectRequested) android.util.Log.i("UsbDirect", "Audio clock advancing at ${player.currentPosition} ms")
                if (player.playerError == null && progressJob == null) recordPlayback(player, queue[index])
            }

            override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
                if (engine === player && usbDirectRequested) android.util.Log.w("UsbDirect", "Audio sink error", audioSinkError)
            }
        })
        val retry = NetworkPlaybackRetry(player) { engine === player && (index in remoteSources || queue.getOrNull(index)?.streamUrl != null) }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retry.reset()
                if (engine !== player || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
                saveProgress(completed = true)
                progressJob?.cancel()
                currentAlbum = null
                val previous = index
                index++
                recordPlayback(player, queue[index], transition = true)
                // Finish dispatching the transition before editing the timeline.
                android.os.Handler(player.applicationLooper).post {
                    if (engine !== player) return@post
                    player.removeMediaItem(0)
                    remoteSources.remove(previous)?.close()
                    updateNextTrack(player)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (engine !== player) return
                retry.update()
                if (!playWhenReady) {
                    finishOutgoing()
                    hostWarning = null
                }
                if (directDop && playWhenReady) prepareDirectDop()
                if (host != null && playWhenReady && usbReceiver == null) {
                    prepareHost(player, host)
                }
                if (!pausing && !manuallyPaused) {
                    PlaybackFocus.changed(context, player, playWhenReady, reason) {
                        if (engine === player && !pausing && !manuallyPaused) resume()
                    }
                }
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                if (engine === player && playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) finishOutgoing()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) retry.reset()
                if (engine !== player) return
                usbStartup?.cancel()
                if (isPlaying && !audioStarted && activeOutput.usesDirect) {
                    val start = player.currentPosition
                    usbStartup = scope.launch {
                        delay(3000)
                        if (engine !== player || audioStarted || !player.isPlaying || pausing ||
                            !activeOutput.usesDirect || player.currentPosition != start
                        ) {
                            return@launch
                        }
                        android.util.Log.w("UsbDirect", "Audio clock stalled at $start ms, buffered=${player.totalBufferedDuration} ms")
                        recoverUsb(start)
                    }
                }
                if (isPlaying && !pausing && player.volume == 0f) awaitFadeIn(player, firstStart = !audioStarted)
                if (!isPlaying) saveProgress()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (engine !== player) return
                val active = player.playWhenReady && player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                    (player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY)
                remoteSources.values.forEach { it.holder.setActive(active) }
                if (!usbDirectRequested || audioStarted) return
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                    android.util.Log.i("UsbDirect", "Startup state=${player.playbackState} play=${player.playWhenReady} suppression=${player.playbackSuppressionReason} buffered=${player.totalBufferedDuration} ms")
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) retry.reset()
                if (playbackState == Player.STATE_ENDED) {
                    android.os.Handler(player.applicationLooper).post { advanceAfterEnd(player) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (engine !== player) return
                finishOutgoing()
                if (retry.update(error)) return
                if (directDop && error.errorCode in 5000..5999) {
                    failure = context.getString(R.string.music_dop_failed)
                    return
                }
                if (activeOutput.usesDirect && !audioStarted &&
                    error.errorCode in listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
                ) {
                    android.os.Handler(player.applicationLooper).post { recoverUsb(position) }
                    return
                }
                if (activeOutput == MusicOutput.UsbHostPcm && track.isDsd && !audioStarted) {
                    val rejected = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<UnsupportedUsbRate>().firstOrNull()
                    if (rejected != null && rejected.rate in 44101..hostRateLimit) {
                        // Rebuild the WAV source and filter only after all USB profiles rejected this rate.
                        android.os.Handler(player.applicationLooper).post {
                            if (engine === player && player.playWhenReady && usbManager?.audioDevice() == host) {
                                startPlayer(next, position, true, hostRateLimit = rejected.rate / 2)
                            }
                        }
                        return
                    }
                }
                failure = if (host != null && error.errorCode in 5000..5999) context.getString(R.string.music_usb_host_failed) else error.errorCodeName
            }
        })
        if (track.streamUrl != null) {
            player.setMediaItem(MediaItem.fromUri(track.streamUrl), position)
        } else {
            player.setMediaSource(fileSource(index, hostRateLimit), position)
            updateNextTrack(player)
        }
        player.playWhenReady = play
        if (directDop) {
            prepareDirectDop()
        } else if (host == null) {
            player.prepare()
        }
        updateInterruption()
    }

    private fun release(crossfade: Boolean = false) {
        albumSkip?.cancel()
        val old = engine
        val allowOverlap = crossfade && Settings.musicCrossfade.value
        val overlap = allowOverlap && !pausing && old?.isPlaying == true && old.volume > 0f &&
            !activeOutput.usesDirect && !activeOutput.usesHost
        // A second skip during network buffering should keep the audible player.
        if (!allowOverlap || overlap) finishOutgoing()
        usbStartup?.cancel()
        usbStartup = null
        continuation?.cancel()
        continuation = null
        saveProgress(stopping = true)
        progressJob?.cancel()
        progressJob = null
        currentAlbum = null
        hostWarning = null
        hostReceiver?.let(context::unregisterReceiver)
        hostReceiver = null
        usbReceiver?.let(context::unregisterReceiver)
        usbReceiver = null
        usbCallback?.let(manager::unregisterAudioDeviceCallback)
        usbCallback = null
        interruption.reset()
        fade?.cancel()
        fade = null
        pausing = false
        PlaybackFocus.cancel(engine)
        engine = null
        if (overlap) {
            // Let the current song play until the incoming sink starts, even on slow
            // networks. Never let the outgoing player advance to its preloaded item.
            old.pauseAtEndOfMediaItems = true
            outgoing = OutgoingTrack(old, remoteSources.values.toList())
            old.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (outgoing?.player !== player || (player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED)) return
                    android.os.Handler(player.applicationLooper).post {
                        if (outgoing?.player === player) finishOutgoing()
                    }
                }
            })
        } else {
            old?.release()
            remoteSources.values.forEach { it.close() }
        }
        remoteSources.clear()
        directProcessor?.close()
        directProcessor = null
        usbStatus = UsbOutputStatus()
    }

    fun clearPlaylist() {
        saveSession(show = visible, cleared = true)
        expanded = false
        stopQueue()
    }

    private fun stopQueue() {
        changeStopAfter(KeepScreenOnMode.OFF)
        hidePreview()
        confirmedHost = null
        cancelAlbumLoad()
        serviceStarted = false
        opening?.cancel()
        release()
        browserFolder = null
        queue = emptyList()
        index = 0
        failure = null
        if (!externalOpen) context.stopService(android.content.Intent(context, MusicPlaybackService::class.java))
    }

    fun close(dismiss: Boolean = true) {
        if (dismiss) saveSession(show = false, cleared = false)
        stopQueue()
        serverSync?.close()
        serverSync = null
        expanded = false
        height = 0.dp
        visible = false
        undockedHere = false
        showAlbums = false
    }
}
