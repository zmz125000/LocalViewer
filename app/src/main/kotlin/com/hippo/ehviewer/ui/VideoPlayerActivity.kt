package com.hippo.ehviewer.ui

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.StrictMode
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.util.Rational
import android.view.ContextThemeWrapper
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.ListView
import android.widget.Toast
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ExoTimeoutException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.i18n.R as I18nR
import com.ehviewer.core.preferences.MutableSnapshot
import com.ehviewer.core.preferences.PrefDelegate
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withNonCancellableContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.hdr.StillExportTarget
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.isMedia3UnsupportedVideoFileName
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.provider.StreamDocumentProvider
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.shortcuts.FolderHomeShortcut
import com.hippo.ehviewer.ui.music.UsbDirectProcessor
import com.hippo.ehviewer.ui.music.usbAudioDevice
import com.hippo.ehviewer.ui.player.CurrentNetworkVideoPlay
import com.hippo.ehviewer.ui.player.DISC_FOLDER_TAG
import com.hippo.ehviewer.ui.player.DeinterlaceMode
import com.hippo.ehviewer.ui.player.DiscMember
import com.hippo.ehviewer.ui.player.DiscOpener
import com.hippo.ehviewer.ui.player.DiscPlaylist
import com.hippo.ehviewer.ui.player.FieldOrder
import com.hippo.ehviewer.ui.player.InternalVideoPlaylistRegistry
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.Media3AudioBoostProcessor
import com.hippo.ehviewer.ui.player.Media3AudioRenderersFactory
import com.hippo.ehviewer.ui.player.Media3SubtitleParserFactory
import com.hippo.ehviewer.ui.player.NO_VIDEO_SUBTITLES
import com.hippo.ehviewer.ui.player.NetworkPlaybackRetry
import com.hippo.ehviewer.ui.player.PLEX_SEASON_TAG
import com.hippo.ehviewer.ui.player.PlexPlaybackDataSource
import com.hippo.ehviewer.ui.player.PlexSeason
import com.hippo.ehviewer.ui.player.PreparedInternalVideo
import com.hippo.ehviewer.ui.player.SeekPlayerView
import com.hippo.ehviewer.ui.player.ServerSubtitleSource
import com.hippo.ehviewer.ui.player.SiblingTrackChoice
import com.hippo.ehviewer.ui.player.StreamDocDataSource
import com.hippo.ehviewer.ui.player.VideoChapter
import com.hippo.ehviewer.ui.player.VideoHistoryEntry
import com.hippo.ehviewer.ui.player.VideoHistoryRows
import com.hippo.ehviewer.ui.player.VideoLevelAdjustment
import com.hippo.ehviewer.ui.player.VideoLevelControl
import com.hippo.ehviewer.ui.player.VideoLoopMode
import com.hippo.ehviewer.ui.player.VideoScrubTimeBar
import com.hippo.ehviewer.ui.player.adjacentChapter
import com.hippo.ehviewer.ui.player.applyVideoSubtitleDefault
import com.hippo.ehviewer.ui.player.audioBoostFolder
import com.hippo.ehviewer.ui.player.cachedSubtitleSource
import com.hippo.ehviewer.ui.player.discPlaylist
import com.hippo.ehviewer.ui.player.folderPlaylist
import com.hippo.ehviewer.ui.player.forTitle
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import com.hippo.ehviewer.ui.player.joinedSource
import com.hippo.ehviewer.ui.player.markSeasonPlaying
import com.hippo.ehviewer.ui.player.member
import com.hippo.ehviewer.ui.player.mergeTitle
import com.hippo.ehviewer.ui.player.playbackServerError
import com.hippo.ehviewer.ui.player.plexSeason
import com.hippo.ehviewer.ui.player.progressGid
import com.hippo.ehviewer.ui.player.progressKey
import com.hippo.ehviewer.ui.player.restoreSiblingTrack
import com.hippo.ehviewer.ui.player.restoreVideoTrack
import com.hippo.ehviewer.ui.player.saveVideoFrame
import com.hippo.ehviewer.ui.player.shouldResumeVideo
import com.hippo.ehviewer.ui.player.shouldShowFilenameToast
import com.hippo.ehviewer.ui.player.siblingTrackChoice
import com.hippo.ehviewer.ui.player.supportsHdrToneMapping
import com.hippo.ehviewer.ui.player.updateVideoSubtitleHistory
import com.hippo.ehviewer.ui.player.videoChapters
import com.hippo.ehviewer.ui.player.videoDurationMinutes
import com.hippo.ehviewer.ui.player.videoExtractorsFactory
import com.hippo.ehviewer.ui.player.videoHistoryRows
import com.hippo.ehviewer.ui.player.videoResumeOptions
import com.hippo.ehviewer.ui.player.videoTrackKey
import com.hippo.ehviewer.ui.player.visibleTo
import com.hippo.ehviewer.ui.reader.KeepScreenOnMode
import com.hippo.ehviewer.ui.reader.displayLabel
import com.hippo.ehviewer.util.setReaderColorMode
import com.hippo.ehviewer.util.supportsWideColorGamut
import com.hippo.ehviewer.webdav.MediaSync
import com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING
import com.hippo.ehviewer.webdav.PlexAudioTranscode
import com.hippo.ehviewer.webdav.PlexQuality
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.mediaSyncEnabled
import com.hippo.ehviewer.webdav.remoteCatalog
import com.hippo.ehviewer.webdav.serverResume
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Full-screen in-app Media3 player.
 *
 * Local: streamdoc content URI (seekable PFD). Network: [StreamDocDataSource] from the media URI.
 */
@UnstableApi
class VideoPlayerActivity : AppCompatActivity() {
    // Stop reads as soon as exit begins. Progress and preference writes have their own lifetime.
    private val playbackReads by lazy {
        val context = lifecycleScope.coroutineContext
        CoroutineScope(context + SupervisorJob(context.job))
    }

    private val playbackThread = lazy {
        HandlerThread("LocalViewer:Playback", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    }
    private val infoVisible = androidx.compose.runtime.mutableStateOf(false)
    private var pendingFolderShortcut: Intent? = null
    private var player: ExoPlayer? = null
    private var plexAudioTranscode: PlexAudioTranscode? = null
    private var selectedPlexAudioStreamId: Long? = null
    private var selectedPlexSubtitleStreamId: Long? = null
    private var originalPlexItem: MediaItem? = null
    private var qualityJob: Job? = null
    private var activeQualityIndex = -1
    private fun effectiveQualityRates() = qualityPrefs.map { sessionPlexQuality?.kbps ?: it.value }
    private val qualityPrefs get() = listOf(Settings.plexLocalQuality, Settings.plexRemoteQuality, Settings.plexCellularQuality)
    private var plexSeasonPath by androidx.compose.runtime.mutableStateOf<String?>(null)
    private var plexAudioFallback: Job? = null
    private var ffmpegVideo = false
    private var resetVideoSurface = false
    private var renderedVideo = false
    private var playerUsesNetworkSource: Boolean? = null
    private var softwareAvchdUri: Uri? = null

    private enum class DisplayColor { AUTO, WCG, HDR, SDR }

    private var displayColor = DisplayColor.entries.getOrNull(Settings.media3DisplayColor.value) ?: DisplayColor.AUTO
    private val forceSdr get() = displayColor == DisplayColor.SDR
    private var frameRateMatchMode = Settings.media3FrameRateMatch.value
        .takeIf { it in Settings.FRAME_RATE_MATCH_OFF..Settings.FRAME_RATE_MATCH_ALWAYS }
        ?: Settings.FRAME_RATE_MATCH_SEAMLESS
    private var manualSurfaceFrameRate = false
    private val displayManager by lazy { getSystemService(android.hardware.display.DisplayManager::class.java) }
    private val displayListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = onExternalDisplayChanged()
        override fun onDisplayRemoved(displayId: Int) = onExternalDisplayChanged()
        override fun onDisplayChanged(displayId: Int) = onExternalDisplayChanged()
    }

    private var fileColor: DisplayColor? = null
    private var playerHdrMode = Settings.MEDIA3_HDR
    private var requestedHdrMode = Settings.MEDIA3_HDR
    private var trackSupportsHdrToneMapping: Boolean? = null
    private var wideColorOutputFailed = false
    private var hdrToneMappingFailed = false
    private val deinterlaceState = androidx.compose.runtime.mutableStateOf(DeinterlaceMode.fromPref(Settings.media3DeinterlaceMode.value))
    private var deinterlace: DeinterlaceMode
        get() = deinterlaceState.value
        set(value) {
            deinterlaceState.value = value
        }
    private var fieldOrder = FieldOrder.AUTO
    private var playerAudioMode = Settings.MEDIA3_AUDIO_DEVICE
    private var audioBoostDb = 0
    private var audioBoostFolder: String? = null
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private var customMediaVolume: Float? = null
    private var playerBrightness: Int? = null
    private val originalMediaVolumes = mutableMapOf<List<Int>, Int>()
    private var audioBoostProcessor: Media3AudioBoostProcessor? = null
    private var streamToken: String? = null
    private var streamFactory = StreamDocDataSource.Factory()
    private var subtitleTokens: List<String> = emptyList()
    private var playerView: SeekPlayerView? = null
    private var playlistSessionId: String? = null
    private var playlistIndex: Int = 0
    private var loopMode = VideoLoopMode.NEXT
    private var historyRows: VideoHistoryRows? = null
    private var historyRequest: Job? = null
    private var playlistDiscovery: Job? = null
    private var playerToastJob: Job? = null
    private var changingItem = false
    private var rotateMode = 0
    private var videoAspectRatio: PrefDelegate<Int>? = null
    private val aspectRatioState = androidx.compose.runtime.mutableIntStateOf(0)
    private var aspectRatioMode = 0
        set(value) {
            field = value
            aspectRatioState.intValue = value
            playerView?.preferredAspectRatio = videoAspectRatioForId(value)
        }

    private fun selectAspectRatioMode(mode: Int) {
        aspectRatioMode = mode
        videoAspectRatio?.let { preference ->
            storePlayerSettings { prefs ->
                if (mode == preference.defaultValue) prefs.remove(preference) else prefs[preference] = mode
            }
        }
    }
    private var rotateWithVideo = true
    private var manualScreenRotation = false
    private var lastVideoSize: VideoSize = VideoSize.UNKNOWN
    private var pipControlRegistered = false
    private var grabbingFrame = false

    /** Gallery id of the file currently loaded. Same row as reader progress. */
    private var progressGid = 0L
    private var seasonTrackFolder: InternalVideoSource.WebDav? = null
    private var discProgressKey: String? = null

    /** Non-zero until stored progress and track choices have been applied. */
    private var pendingResumeGid = 0L
    private var resumeProgress: ProgressInfo? = null
    private var readProgressJob: Job? = null
    private var pendingTrackDefaults = false
    private var siblingAudioChoice: SiblingTrackChoice? = null
    private var siblingSubtitleChoice: SiblingTrackChoice? = null
    private var siblingSubtitleFromHistory = false
    private var subtitleChoiceFromHistory = false
    private var savedSubtitleTrack: String? = null
    private val manualTrackChoicesBeforeRestore = mutableSetOf<Int>()
    private var subtitleHistory = ""

    private val mediaSync = MediaSync()

    private fun reportPlayback(state: String) {
        val exo = player ?: return
        if (pendingResumeGid != 0L || exo.isScrubbingModeEnabled) return
        mediaSync.update(currentSource(), exo.currentPosition, exo.duration, state)
    }

    private val progressSaveRunnable = Runnable {
        if (player?.isPlaying == true) reportPlayback("playing")
        savePlaybackProgress()
        if (player?.isPlaying == true) scheduleProgressSave()
    }

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isInPictureInPictureMode) return
            if (player == null) return
            when (intent.action) {
                ACTION_PIP_PREVIOUS -> {
                    moveInPlaylist(-1)
                    return
                }
                ACTION_PIP_NEXT -> {
                    moveInPlaylist(1)
                    return
                }
                ACTION_PIP_PLAY_PAUSE -> Unit
                else -> return
            }
            togglePlayback()
        }
    }

    private var externalOpen = false
    private var historyJob: Job? = null

    private fun preloadHistory() {
        if (externalOpen || historyJob != null) return
        historyJob = playbackReads.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    videoHistoryRows().collect { historyRows = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("VideoPlayer", "Unable to preload video history", e)
                } finally {
                    historyRows = null
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val music = (application as com.hippo.ehviewer.EhApplication).musicPlayer
        music.videoChanged(this, true)
        lifecycleScope.launch {
            snapshotFlow { music.keepMusicControlsDuringVideo }.collect { updateScreenOffService(player) }
        }
        subtitleHistory = Settings.media3SubtitleHistory.value
        requestedHdrMode = when (val saved = Settings.media3HdrToneMapping.value) {
            // Retired Auto Tone preferences used the corresponding piecewise curve.
            7 -> Settings.MEDIA3_SKIV_PIECEWISE
            8 -> Settings.MEDIA3_SKIV_PIECEWISE_WCG
            else -> saved
        }
        loopMode = VideoLoopMode.entries.getOrNull(Settings.media3VideoLoopMode.value) ?: VideoLoopMode.NEXT
        customMediaVolume = Settings.media3PlayerVolume.value.takeIf { it in 0f..1f }
        playerBrightness = Settings.media3PlayerBrightness.value.takeIf { it in 1..100 }
        applyBrightness()
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
        )
        applyDisplayColor(displayColor)
        setContentView(R.layout.activity_video_player)

        val view = findViewById<SeekPlayerView>(R.id.player_view)
        playerView = view
        for (id in listOf(R.id.video_info, R.id.video_portrait_info)) {
            findViewById<ImageButton>(id).apply {
                tooltipText = contentDescription
                setOnClickListener { showVideoInfo() }
            }
        }
        view.controllerShowTimeoutMs = CONTROLLER_TIMEOUT_MS
        view.controllerAutoShow = false

        // Switching USB Direct to mixed output during fast forward may replace the active player.
        view.restorePlaybackSpeed = { player?.playbackParameters = it }
        view.onClosePlayer = { finish() }
        view.onPlayerMessage = ::showPlayerToast
        bindControls()
        hideSystemBars()
        if (!applyPlayIntent(intent, replacePlaylist = false)) {
            finish()
            return
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                Settings.media3Stats.valueFlow().collectLatest { enabled ->
                    if (enabled) view.showPlaybackStats { player }
                }
            }
        }
        registerPipControl()
        view.hideController()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!applyPlayIntent(intent, replacePlaylist = true)) return
        resetScreenTimer()
        playerView?.hideController()
    }

    private var opening: Job? = null

    private fun applyPlayIntent(intent: Intent, replacePlaylist: Boolean): Boolean {
        externalOpen = intent.action == Intent.ACTION_VIEW
        playerView?.showLibraryControls = !externalOpen
        if (externalOpen) {
            historyRequest?.cancel()
            historyJob?.cancel()
            historyJob = null
            historyRows = null
        }
        opening?.cancel()
        if (intent.data != null || intent.hasExtra(EXTRA_STREAM_TOKEN)) return playIntent(intent, replacePlaylist)
        val id = intent.getStringExtra(EXTRA_PLAYLIST_SESSION) ?: return false
        val index = intent.getIntExtra(EXTRA_PLAYLIST_INDEX, 0)
        val source = InternalVideoPlaylistRegistry.get(id)?.items?.getOrNull(index) ?: return false
        changingItem = true
        updatePlaylistButtons()
        opening = playbackReads.launch {
            var prepared: PreparedInternalVideo? = null
            try {
                val item = OpenFileExternally.prepareInternalVideo(source, intent.getStringExtra(EXTRA_TITLE) ?: source.displayName, intent.type ?: source.mimeType)
                prepared = item
                lifecycle.withStarted {
                    intent.setDataAndType(item.uri, item.mimeType)
                    intent.putExtra(EXTRA_STREAM_TOKEN, item.token)
                    intent.putExtra(EXTRA_SUBTITLE_TOKENS, item.subtitleTokens.toTypedArray())
                    item.clip?.let { intent.putExtra(EXTRA_DISC_CLIP, longArrayOf(it.first, it.last + 1)) }
                    if (!playIntent(intent, replacePlaylist)) finish()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("VideoPlayer", "Unable to prepare video", e)
                showPlayerToast(getString(I18nR.string.history_unavailable))
                if (player == null) finish()
            } finally {
                if (playlistSessionId != id) {
                    InternalVideoPlaylistRegistry.remove(id)
                    prepared?.let {
                        StreamDocumentRegistry.remove(it.token)
                        it.subtitleTokens.forEach(StreamDocumentRegistry::remove)
                    }
                }
                changingItem = false
                updatePlaylistButtons()
            }
        }
        return true
    }

    /** @return false when the intent has no playable URI. */
    private fun playIntent(intent: Intent, replacePlaylist: Boolean): Boolean {
        val token = intent.getStringExtra(EXTRA_STREAM_TOKEN)
        val title = intent.getStringExtra(EXTRA_TITLE)
        val mimeType = intent.type
        val entry = token?.let { StreamDocumentRegistry.get(it) }
        val networkToken = token?.takeIf { entry?.openSource != null }
        val playUri = when {
            networkToken != null -> StreamDocDataSource.uriFor(networkToken)
            intent.data != null -> intent.data!!
            token != null -> StreamDocumentProvider.uriFor(token)
            else -> return false
        }
        screenTimerExpired = false
        val oldToken = streamToken
        val oldPlaylist = playlistSessionId
        val nextSession = intent.getStringExtra(EXTRA_PLAYLIST_SESSION)
        val nextIndex = intent.getIntExtra(EXTRA_PLAYLIST_INDEX, 0)
        val session = InternalVideoPlaylistRegistry.get(nextSession)
        val nextItems = session?.items.orEmpty()
        val nextSource = nextItems.getOrNull(nextIndex)
        val previousSource = currentSource()
        val nextSubtitleTokens = intent.getStringArrayExtra(EXTRA_SUBTITLE_TOKENS)?.toList().orEmpty()
        val oldSubtitleTokens = subtitleTokens
        reportPlayback("stopped")
        savePlaybackProgress()
        try {
            playPrepared(
                uri = playUri,
                title = title,
                mimeType = mimeType,
                network = networkToken != null,
                subtitleTokens = nextSubtitleTokens,
                holdForResume = nextSource != null,
                inheritTracks = nextSource != null && nextSource != previousSource && previousSource in nextItems,
                source = nextSource,
                clip = intent.getLongArrayExtra(EXTRA_DISC_CLIP)?.takeIf { it.size == 2 }?.let { it[0] until it[1] },
            )
        } catch (e: Throwable) {
            Log.e("VideoPlayer", "Unable to open the media item", e)
            nextSubtitleTokens.filterNot(oldSubtitleTokens::contains).forEach(StreamDocumentRegistry::remove)
            token?.let(StreamDocumentRegistry::remove)
            return oldToken != null
        }
        streamToken = token
        subtitleTokens = nextSubtitleTokens
        playlistSessionId = nextSession
        playlistIndex = nextIndex
        if (session?.disc != null || session?.plexSeason != null) {
            showBundleFilename(entry?.displayName ?: title ?: nextSource?.displayName)
        }
        armResume(nextSource)
        if (oldToken != null && oldToken != token) StreamDocumentRegistry.remove(oldToken)
        oldSubtitleTokens.filterNot(nextSubtitleTokens::contains).forEach(StreamDocumentRegistry::remove)
        if (replacePlaylist && oldPlaylist != null && oldPlaylist != playlistSessionId) {
            InternalVideoPlaylistRegistry.remove(oldPlaylist)
        }
        updatePlaylistButtons()
        discoverPlaylistSiblings(nextSource)
        return true
    }

    private fun discoverPlaylistSiblings(current: InternalVideoSource?) {
        playlistDiscovery?.cancel()
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId) ?: return
        if ((!session.discoverSiblings && !session.discoverServerSeason) || current == null) return
        playlistDiscovery = playbackReads.launch {
            val serverEpisodes = if (session.discoverServerSeason && current is InternalVideoSource.WebDav) {
                try {
                    OpenFileExternally.loadServerEpisodeSiblings(current)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("VideoPlayer", "Unable to list season episodes", error)
                    emptyList()
                }
            } else {
                emptyList()
            }
            if (playlistSessionId != session.id) return@launch
            if (serverEpisodes.isNotEmpty() && current is InternalVideoSource.WebDav) {
                val result = InternalVideoPlaylistRegistry.completeServerSeason(session, current, serverEpisodes)
                if (result != null) {
                    playlistIndex = result.initialIndex
                    updatePlaylistButtons()
                    player?.takeIf { it.playWhenReady && it.playbackState == Player.STATE_ENDED }?.let(::onVideoEnded)
                    return@launch
                }
            }
            if (!session.discoverSiblings) return@launch
            val siblings = try {
                OpenFileExternally.loadInternalVideoSiblings(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VideoPlayer", "Unable to list sibling videos", e)
                emptyList()
            }
            if (playlistSessionId != session.id) return@launch
            val result = InternalVideoPlaylistRegistry.completeDiscovery(session, current, siblings) ?: return@launch
            playlistIndex = result.initialIndex
            updatePlaylistButtons()
            player?.takeIf { it.playWhenReady && it.playbackState == Player.STATE_ENDED }?.let(::onVideoEnded)
        }
    }

    private enum class PlaybackMode(val label: Int) {
        AUTO(R.string.video_field_order_auto),
        VIDEO_ONLY(R.string.video_video_only),
        AUDIO_ONLY(R.string.video_audio_only),
        SCREEN_OFF(R.string.video_screen_off),
    }

    private var playbackMode = PlaybackMode.entries.getOrNull(Settings.media3PlaybackMode.value) ?: PlaybackMode.AUTO
    private var playingWithScreenOff = false
    private var audioOff = false
    private var mediaControlSource: InternalVideoSource? = null
    private var mediaControl = VideoMediaControl.entries.firstOrNull { it.pref == Settings.media3MediaControl.value } ?: VideoMediaControl.OFF
    private var screenOffBound = false
    private var playbackService: ScreenOffPlaybackService? = null
    private val screenOffConnection = object : android.content.ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName, service: android.os.IBinder) {
            playbackService = (service as ScreenOffPlaybackService.Connection).service
            updateScreenOffService(player)
        }

        override fun onServiceDisconnected(name: android.content.ComponentName) {
            playbackService = null
        }
    }

    private var playbackStarted = false
    private var privacySource: InternalVideoSource? = null
    private var privacyCheck: Job? = null
    private var controlsAllowed = false

    private fun updateScreenOffService(exo: ExoPlayer?) {
        val music = (application as com.hippo.ehviewer.EhApplication).musicPlayer
        val requested = playbackStarted && !changingItem && exo != null && !isFinishing &&
            mediaControl != VideoMediaControl.OFF && !music.keepMusicControlsDuringVideo &&
            (playingWithScreenOff || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isInPictureInPictureMode)
        val source = mediaControlSource ?: exo?.currentMediaItem?.localConfiguration?.uri?.takeIf { it.scheme == "file" }
            ?.path?.let { InternalVideoSource.Local(it) }
        // Withhold the session itself while checking, including during sibling changes.
        val check = source.takeIf { requested && mediaControl.privacy }
        if (privacySource != check) {
            privacyCheck?.cancel()
            privacySource = check
            controlsAllowed = false
            if (check != null) {
                privacyCheck = playbackReads.launch {
                    controlsAllowed = try {
                        withIOContext { !check.isHiddenForFrameGrab() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    updateScreenOffService(player)
                }
            }
        }
        val controls = requested && (!mediaControl.privacy || controlsAllowed)
        val keepAlive = playbackMode == PlaybackMode.SCREEN_OFF && !audioOff && exo?.playWhenReady == true &&
            exo.playbackState != Player.STATE_ENDED && exo.playbackState != Player.STATE_IDLE
        if (exo == null || isFinishing || (!controls && !keepAlive)) {
            if (screenOffBound) {
                playbackService?.clear()
                playbackService = null
                unbindService(screenOffConnection)
                screenOffBound = false
            }
            return
        }
        if (!screenOffBound) {
            screenOffBound = bindService(Intent(this, ScreenOffPlaybackService::class.java), screenOffConnection, Context.BIND_AUTO_CREATE)
        }
        val service = playbackService ?: return
        val items = InternalVideoPlaylistRegistry.get(playlistSessionId)?.items.orEmpty()
        service.update(
            exo,
            if (controls) mediaControl else VideoMediaControl.OFF,
            source,
            !changingItem && (chapters.isNotEmpty() || adjacentPlaylistIndex(items, -1) != null),
            !changingItem && (chapters.isNotEmpty() || adjacentPlaylistIndex(items, 1) != null),
            ::moveChapterOrFile,
        )
    }

    private fun applyPlaybackMode(exo: ExoPlayer, network: Boolean) {
        val audioOnly = playbackMode == PlaybackMode.AUDIO_ONLY || playingWithScreenOff
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, audioOff || playbackMode == PlaybackMode.VIDEO_ONLY)
            .build()
        exo.setWakeMode(
            when {
                playbackMode != PlaybackMode.SCREEN_OFF -> C.WAKE_MODE_NONE
                network -> C.WAKE_MODE_NETWORK
                else -> C.WAKE_MODE_LOCAL
            },
        )
    }

    private fun selectPlaybackMode(mode: PlaybackMode) {
        audioOff = false
        playbackMode = mode
        Settings.media3PlaybackMode.value = mode.ordinal
        player?.let { applyPlaybackMode(it, playerUsesNetworkSource == true) }
        updateScreenOffService(player)
    }

    private var screenMode = KeepScreenOnMode.fromPreference(Settings.media3KeepScreenOnMode.value)
    private var screenTimer: Job? = null
    private var screenTimerExpired = false

    private fun resetScreenTimer() {
        screenTimer?.cancel()
        if (screenMode == KeepScreenOnMode.OFF || screenTimerExpired) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val timeout = screenMode.timeoutMs ?: return
        screenTimer = lifecycleScope.launch {
            delay(timeout)
            screenTimerExpired = true
            PlaybackFocus.cancel(player)
            player?.pause()
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (screenMode.timeoutMs != null && !screenTimerExpired) resetScreenTimer()
    }

    override fun onStart() {
        super.onStart()
        displayManager?.registerDisplayListener(displayListener, Handler(android.os.Looper.getMainLooper()))
        val returningFromScreenOff = playingWithScreenOff
        if (returningFromScreenOff) {
            playingWithScreenOff = false
            player?.let { applyPlaybackMode(it, playerUsesNetworkSource == true) }
        }
        resetScreenTimer()
        customMediaVolume?.let { fraction ->
            setPlayerMediaVolume((fraction * audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt())
            updateVolumeButton()
        }
        // Resume seeks once duration is known. Starting here would play from 0 first.
        if (!returningFromScreenOff && !screenTimerExpired && pendingResumeGid == 0L) player?.playWhenReady = true
        updateScreenOffService(player)
    }

    override fun finish() {
        playbackReads.cancel()
        super.finish()
    }

    override fun onStop() {
        if (isFinishing) playbackReads.cancel()
        playerView?.cancelSurfaceDrag()
        playingWithScreenOff = !isFinishing && !audioOff && playbackMode == PlaybackMode.SCREEN_OFF &&
            !getSystemService(android.os.PowerManager::class.java).isInteractive && player?.playWhenReady == true
        if (playingWithScreenOff) {
            player?.let { applyPlaybackMode(it, playerUsesNetworkSource == true) }
        } else {
            playerView?.removeCallbacks(progressSaveRunnable)
        }
        if (!playingWithScreenOff && !isInPictureInPictureMode) reportPlayback("stopped")
        savePlaybackProgress()
        // PiP stays started. Pausing here would freeze the small window.
        if (!isInPictureInPictureMode && !playingWithScreenOff) {
            screenTimer?.cancel()
            PlaybackFocus.cancel(player)
            player?.playWhenReady = false
        }
        if ((!isInPictureInPictureMode && !playingWithScreenOff) || isFinishing) restoreSystemMediaVolume()
        if (!playingWithScreenOff && !isInPictureInPictureMode) updateScreenOffService(null)
        displayManager?.unregisterDisplayListener(displayListener)
        super.onStop()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // Closing the system window stops the activity (CREATED). Expanding it resumes first.
        if (!isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) {
            finish()
            return
        }
        applyBrightness(isInPictureInPictureMode)
        playerView?.useController = !isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            infoVisible.value = false
            playerView?.cancelSurfaceDrag()
            playerView?.hideController()
            pendingFolderShortcut?.let { intent ->
                pendingFolderShortcut = null
                startActivity(intent)
            }
        } else {
            hideSystemBars()
            applySystemOrientationForVideo(lastVideoSize)
        }
        applyFrameRateMatch()
        updatePipParams()
    }

    override fun onDestroy() {
        clearPreferredDisplayMode()
        reportPlayback("stopped")
        mediaSync.close()
        playbackReads.cancel()
        unregisterPipControl()
        updateScreenOffService(null)
        restoreSystemMediaVolume()
        releasePlayer()
        if (playbackThread.isInitialized()) {
            val thread = playbackThread.value
            Handler(thread.looper).post { thread.quitSafely() }
        }
        streamToken?.let(StreamDocumentRegistry::remove)
        streamToken = null
        subtitleTokens.forEach(StreamDocumentRegistry::remove)
        subtitleTokens = emptyList()
        InternalVideoPlaylistRegistry.remove(playlistSessionId)
        playlistSessionId = null
        playerView = null
        (application as com.hippo.ehviewer.EhApplication).musicPlayer.videoChanged(this, false)
        super.onDestroy()
    }

    private fun bindControls() {
        findViewById<VideoScrubTimeBar>(androidx.media3.ui.R.id.exo_progress).apply {
            onChapterTap = { player?.seekTo(it) }
            onChapterChange = ::updatePlaylistButtons
        }
        findViewById<ImageButton>(R.id.video_previous).setOnClickListener { moveChapterOrFile(-1) }
        findViewById<ImageButton>(R.id.video_next).setOnClickListener { moveChapterOrFile(1) }
        findViewById<ImageButton>(R.id.video_frame_grab).apply {
            tooltipText = contentDescription
            setOnClickListener { requestFrameGrab(longPress = false) }
            setOnLongClickListener {
                if (Settings.media3FrameGrab.value == Settings.MEDIA3_FRAME_GRAB_HIDDEN_LONG_PRESS) {
                    requestFrameGrab(longPress = true)
                    true
                } else {
                    false
                }
            }
        }
        findViewById<ImageButton>(R.id.video_rewind).setOnClickListener { seekByStep(forward = false) }
        findViewById<ImageButton>(R.id.video_forward).setOnClickListener { seekByStep(forward = true) }
        findViewById<ImageButton>(R.id.video_audio_boost).apply {
            tooltipText = contentDescription
            setOnClickListener(::showAudioBoostMenu)
        }
        findViewById<ImageButton>(R.id.video_hdr).apply {
            tooltipText = contentDescription
            setOnClickListener(::showHdrMenu)
        }
        findViewById<ImageButton>(R.id.video_audio_output).apply {
            tooltipText = contentDescription
            setOnClickListener(::showPlayerSettingsMenu)
        }
        findViewById<ImageButton>(R.id.video_volume).apply {
            tooltipText = contentDescription
            setOnClickListener { playerView?.showLevelMenu(it, VideoLevelControl.VOLUME) }
        }
        findViewById<ImageButton>(R.id.video_brightness).apply {
            tooltipText = contentDescription
            setOnClickListener { playerView?.showLevelMenu(it, VideoLevelControl.BRIGHTNESS) }
        }
        playerView?.levelAdjustment = { control ->
            when (control) {
                VideoLevelControl.VOLUME -> volumeAdjustment()
                VideoLevelControl.BRIGHTNESS -> brightnessAdjustment()
            }
        }
        updateVolumeButton()
        updateBrightnessButton()
        findViewById<ImageButton>(R.id.video_more).setOnClickListener(::showMoreControls)
        playerAudioMode = Settings.media3AudioDownmixing.value
        updatePlaybackOptionButtons()
        rotateMode = Settings.media3RotateMode.value
        rotateWithVideo = Settings.videoRotateWithVideo.value
        playerView?.playlistSwipeMinutes = Settings.videoScrollToNext.value
        playerView?.swapLevelGestures = Settings.media3SwapLevelGestures.value
        playerView?.onPlaylistScroll = { delta -> moveInPlaylist(delta) }
        playerView?.onTwoFingerTap = ::togglePlayback
        playerView?.onVideoPinch = ::setVideoFit
        playerView?.onTwoFingerSwipe = { up -> if (up) handleRotation(fromButton = false) else enterPip() }
        playerView?.customTrackMenu = ::plexTranscodeTrackMenu
        playerView?.onTrackSelectionChanged = { type, subtitleLanguage ->
            if (type == C.TRACK_TYPE_AUDIO) {
                audioOff = player?.trackSelectionParameters?.disabledTrackTypes?.contains(type) == true
                if ((audioOff && playbackMode == PlaybackMode.AUDIO_ONLY) || (!audioOff && playbackMode == PlaybackMode.VIDEO_ONLY)) {
                    selectPlaybackMode(if (audioOff) PlaybackMode.VIDEO_ONLY else PlaybackMode.AUTO)
                } else {
                    updateScreenOffService(player)
                }
            }
            if (pendingTrackDefaults) manualTrackChoicesBeforeRestore += type
            if (type == C.TRACK_TYPE_TEXT) subtitleChoiceFromHistory = false
            if (subtitleLanguage != null) {
                subtitleHistory = updateVideoSubtitleHistory(subtitleHistory, subtitleLanguage)
                lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    withNonCancellableContext {
                        Settings.withMutableSnapshot { preferences ->
                            val key = Settings.media3SubtitleHistory
                            preferences[key] = updateVideoSubtitleHistory(preferences[key], subtitleLanguage)
                        }
                    }
                }
            }
            savePlaybackProgress()
        }
        findViewById<ImageButton>(R.id.video_history).apply {
            tooltipText = contentDescription
            setOnClickListener(::showVideoHistory)
        }
        findViewById<ImageButton>(R.id.video_playlist).apply {
            tooltipText = contentDescription
            setOnClickListener(::showPlaylist)
        }
        findViewById<ImageButton>(R.id.video_rotate).setOnClickListener { handleRotation(fromButton = true) }
        refreshRotateButton()
        findViewById<ImageButton>(R.id.video_fit).setOnClickListener { toggleVideoFit() }
        applyVideoFit(Settings.media3PlayerCrop.value)
        val pip = findViewById<ImageButton>(R.id.video_pip)
        val pipAvailable = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        pip.visibility = if (pipAvailable) View.VISIBLE else View.GONE
        pip.setOnClickListener { enterPip() }
    }

    private fun audioBoostLabel(gainDb: Int): String = if (gainDb == 0) {
        getString(R.string.video_audio_boost_off)
    } else {
        getString(R.string.video_audio_boost_gain, gainDb)
    }

    private fun showAudioBoostMenu(anchor: View) {
        val levels = (0..16 step 2).toList()
        playerView?.showControlMenu(anchor, levels.map(::audioBoostLabel), levels.indexOf(audioBoostDb)) { index ->
            val level = levels[index]
            if (level == audioBoostDb) return@showControlMenu
            val previous = audioBoostDb
            audioBoostDb = level
            if (level == 0 || previous == 0) {
                if (!restartCurrentMediaItem(playerHdrMode)) audioBoostDb = previous
            } else {
                audioBoostProcessor?.setGainDb(level)
            }
            if (audioBoostDb != previous) {
                audioBoostFolder?.let { folder ->
                    if (audioBoostDb == 0) {
                        sessionAudioBoostByFolder.remove(folder)
                    } else {
                        sessionAudioBoostByFolder[folder] = audioBoostDb
                    }
                }
            }
            updatePlaybackOptionButtons()
        }
    }

    private var overlayAttached = false

    private fun showVideoInfo() {
        if (isInPictureInPictureMode) return
        ensurePlaybackOverlay()
        infoVisible.value = true
    }

    private fun ensurePlaybackOverlay() {
        if (overlayAttached) return
        val view = playerView ?: return
        overlayAttached = true
        val overlay = androidx.compose.ui.platform.ComposeView(this)
        view.addView(overlay, android.widget.FrameLayout.LayoutParams(-1, -1))
        overlay.setContent {
            VideoPlaybackOverlay(
                { player }, { currentSource() }, view, infoVisible.value, streamToken,
                plexAudioTranscode?.original, plexSeasonPath, ::openEpisodeFolder, ::openSourceFolder,
                sessionPlexQuality, if (originalPlexItem != null) ::selectSessionQuality else null,
                ::isCellularPlayback, plexAudioTranscode?.local,
                aspectRatioState.intValue, ::selectAspectRatioMode,
                deinterlaceState.value, ::selectDeinterlaceMode,
            ) { infoVisible.value = false }
        }
    }

    private fun plexTranscodeTrackMenu(trackType: Int): SeekPlayerView.TrackMenu? {
        val session = plexAudioTranscode ?: return null
        val current = player ?: return null
        if (trackType == C.TRACK_TYPE_AUDIO) {
            if (session.audioTracks.isEmpty()) return null
            val offLabel = getString(I18nR.string.pref_keep_screen_on_off)
            val labels = session.audioTracks.map { it.label } + offLabel
            val audioOffIndex = session.audioTracks.size
            val disabled = C.TRACK_TYPE_AUDIO in current.trackSelectionParameters.disabledTrackTypes
            val selected = if (disabled) {
                audioOffIndex
            } else {
                session.audioTracks.indexOfFirst { it.id == session.selectedAudioId }.takeIf { it >= 0 }
                    ?: session.audioTracks.indexOfFirst { it.selected }.coerceAtLeast(0)
            }
            return SeekPlayerView.TrackMenu(labels, selected, null) { choice ->
                if (player !== current) return@TrackMenu
                if (choice == audioOffIndex) {
                    current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                        .build()
                    playerView?.onTrackSelectionChanged?.invoke(C.TRACK_TYPE_AUDIO, null)
                } else {
                    val track = session.audioTracks.getOrNull(choice) ?: return@TrackMenu
                    if (disabled) {
                        current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .build()
                        playerView?.onTrackSelectionChanged?.invoke(C.TRACK_TYPE_AUDIO, null)
                    }
                    if (track.id != session.selectedAudioId) {
                        switchPlexTranscodeStream(audioStreamId = track.id, subtitleStreamId = selectedPlexSubtitleStreamId)
                    }
                }
            }
        }
        if (trackType == C.TRACK_TYPE_TEXT) {
            if (session.subtitleTracks.isEmpty()) return null
            val captionPreferences = getString(R.string.video_caption_preferences)
            val labels = listOf(getString(androidx.media3.ui.R.string.exo_track_selection_none)) + session.subtitleTracks.map { it.label }
            val disabled = C.TRACK_TYPE_TEXT in current.trackSelectionParameters.disabledTrackTypes
            val externalTracks = current.currentTracks.groups
                .filter { it.type == C.TRACK_TYPE_TEXT }
                .flatMap { group ->
                    (0 until group.length).filter { group.isTrackSupported(it) }.map { index ->
                        group to index
                    }
                }
            val selectedExternalIndex = if (disabled || session.selectedSubtitleId != null) {
                -1
            } else {
                val activeExternal = externalTracks.indexOfFirst { (group, index) -> group.isTrackSelected(index) }
                if (activeExternal >= 0) {
                    session.subtitleTracks.mapIndexedNotNull { i, t -> i.takeIf { t.external } }.getOrNull(activeExternal) ?: -1
                } else {
                    -1
                }
            }
            val selected = when {
                disabled -> 0
                session.selectedSubtitleId != null -> session.subtitleTracks.indexOfFirst { it.id == session.selectedSubtitleId }.let { if (it >= 0) it + 1 else 0 }
                selectedExternalIndex >= 0 -> selectedExternalIndex + 1
                else -> 0
            }
            return SeekPlayerView.TrackMenu(labels, selected, captionPreferences) { choice ->
                if (choice == labels.size) {
                    playerView?.openCaptionPreferences()
                    return@TrackMenu
                }
                if (player !== current) return@TrackMenu
                if (choice == 0) {
                    current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        .build()
                    selectedPlexSubtitleStreamId = null
                    playerView?.updateSubtitleButton()
                    playerView?.onTrackSelectionChanged?.invoke(C.TRACK_TYPE_TEXT, NO_VIDEO_SUBTITLES)
                } else {
                    val track = session.subtitleTracks.getOrNull(choice - 1) ?: return@TrackMenu
                    if (track.external && session.selectedSubtitleId == null) {
                        val extOrdinal = session.subtitleTracks.take(choice - 1).count { it.external }
                        val match = externalTracks.getOrNull(extOrdinal)
                        if (match != null) {
                            current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(androidx.media3.common.TrackSelectionOverride(match.first.mediaTrackGroup, match.second))
                                .build()
                            playerView?.updateSubtitleButton()
                            playerView?.onTrackSelectionChanged?.invoke(C.TRACK_TYPE_TEXT, null)
                            return@TrackMenu
                        }
                    }
                    current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                    if (track.id != session.selectedSubtitleId) {
                        switchPlexTranscodeStream(audioStreamId = selectedPlexAudioStreamId, subtitleStreamId = track.id)
                    } else {
                        playerView?.updateSubtitleButton()
                    }
                }
            }
        }
        return null
    }

    private fun switchPlexTranscodeStream(audioStreamId: Long?, subtitleStreamId: Long?) {
        val current = player ?: return
        val session = plexAudioTranscode ?: return
        val video = currentSource() as? InternalVideoSource.WebDav ?: return
        val base = originalPlexItem ?: current.currentMediaItem ?: return
        qualityJob?.cancel()
        qualityJob = playbackReads.launch {
            val next = try {
                withIOContext {
                    val source = WebDavRepository.load(video.sourceId)?.let(com.hippo.ehviewer.webdav.MediaAccess::grant) ?: return@withIOContext null
                    WebDavClient.preparePlexAudioTranscode(
                        source,
                        WebDavPasswordStore.get(video.sourceId),
                        video.remotePath,
                        audioStreamId = audioStreamId,
                        subtitleStreamId = subtitleStreamId,
                        select = session.quality.takeIf { it != PlexQuality.Original }?.let { q -> { q } },
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (player !== current || isFinishing || changingItem) {
                next?.stop()
                return@launch
            }
            if (next == null) {
                showPlayerToast("Track unavailable during transcode")
                return@launch
            }
            selectedPlexAudioStreamId = audioStreamId
            selectedPlexSubtitleStreamId = subtitleStreamId
            val hls = base.buildUpon().setUri(Uri.parse(next.url.toString())).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            try {
                startMediaItem(
                    hls,
                    network = true,
                    playWhenReady = current.playWhenReady,
                    hdrMode = playerHdrMode,
                    positionMs = current.currentPosition,
                    preservePlaybackSettings = true,
                    transcode = next,
                )
            } catch (_: Exception) {
                next.stop()
            }
        }
    }

    private fun selectSessionQuality(quality: PlexQuality?) {
        if (changingItem || originalPlexItem == null) return
        val previous = sessionPlexQuality
        sessionPlexQuality = quality
        if (restartCurrentMediaItem(playerHdrMode, resetQuality = true)) {
            infoVisible.value = false
        } else {
            sessionPlexQuality = previous
        }
    }

    private fun launchFolderShortcut(kind: String, ownerId: Long, path: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = FolderHomeShortcut.ACTION
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(FolderHomeShortcut.EXTRA_KIND, kind)
            putExtra(FolderHomeShortcut.EXTRA_OWNER, ownerId)
            putExtra(FolderHomeShortcut.EXTRA_PATH, path)
        }
        infoVisible.value = false
        if (isInPictureInPictureMode) {
            startActivity(intent)
            return
        }
        pendingFolderShortcut = intent
        if (!enterPip()) {
            pendingFolderShortcut = null
            intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            startActivity(intent)
            finish()
        }
    }

    private fun openEpisodeFolder(path: String) {
        val video = currentSource() as? InternalVideoSource.WebDav ?: return
        launchFolderShortcut(FolderHomeShortcut.KIND_WEBDAV, video.sourceId, path)
    }

    private fun openSourceFolder() {
        when (val video = currentSource()) {
            is InternalVideoSource.Smb -> launchFolderShortcut(
                FolderHomeShortcut.KIND_SMB,
                video.sourceId,
                video.remotePath.trim('/').substringBeforeLast('/', ""),
            )
            is InternalVideoSource.WebDav -> launchFolderShortcut(
                FolderHomeShortcut.KIND_WEBDAV,
                video.sourceId,
                video.remotePath.trim('/').substringBeforeLast('/', ""),
            )
            is InternalVideoSource.Local -> lifecycleScope.launch {
                val parent = withIOContext { LocalLibrary.resolveArchiveBrowseParent(video.path) } ?: return@launch
                launchFolderShortcut(FolderHomeShortcut.KIND_LOCAL, parent.rootId, parent.parentRelativePath)
            }
            null -> Unit
        }
    }

    private fun currentQualityIndex(): Int? = when {
        isCellularPlayback() -> 2
        plexAudioTranscode != null -> if (plexAudioTranscode?.local == true) 0 else 1
        activeQualityIndex in 0..2 -> activeQualityIndex
        else -> when (streamToken?.let(StreamDocumentRegistry::get)?.videoSourceLabel?.invoke()) {
            "Local" -> 0
            "Remote" -> 1
            else -> null
        }
    }

    private fun showPlayerSettingsMenu(anchor: View) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        fun menuChoice(title: Int, labels: List<String>, modes: IntArray, current: Int, select: (Int) -> Unit) {
            val selected = modes.indexOf(current)
            val label = labels.getOrNull(selected)?.let { "${getString(title)} · $it" } ?: getString(title)
            actions += label to {
                playerView?.showControlMenu(anchor, labels, selected, wrapText = true) { select(modes[it]) }
            }
        }
        fun choice(title: Int, entries: Int, values: Int, current: Int, select: (Int) -> Unit) {
            menuChoice(title, resources.getStringArray(entries).toList(), resources.getIntArray(values), current, select)
        }
        fun toggle(title: Int, enabled: Boolean, change: (Boolean) -> Unit) {
            val state = if (enabled) I18nR.string.pref_keep_screen_on_on else I18nR.string.pref_keep_screen_on_off
            actions += "${getString(title)} · ${getString(state)}" to { change(!enabled) }
        }
        actions += getString(I18nR.string.settings_media3_audio_downmixing) to { showDownmixingMenu(anchor) }
        actions += getString(R.string.video_playback_speed) to { playerView?.showPlaybackSpeedMenu(anchor) }
        toggle(I18nR.string.dark_theme, Settings.media3DarkTheme.value) { Settings.media3DarkTheme.value = it }
        toggle(R.string.video_stats, Settings.media3Stats.value) { Settings.media3Stats.value = it }
        actions += getString(R.string.video_deinterlace, getString(deinterlace.label)) to { showDeinterlaceMenu(anchor) }
        actions += getString(R.string.video_field_order, getString(fieldOrder.label)) to { showFieldOrderMenu(anchor) }
        menuChoice(
            R.string.video_playback_mode,
            PlaybackMode.entries.map { getString(it.label) },
            IntArray(PlaybackMode.entries.size) { it },
            playbackMode.ordinal,
        ) { selectPlaybackMode(PlaybackMode.entries[it]) }
        menuChoice(
            R.string.video_display_color,
            listOf(getString(R.string.video_field_order_auto), "WCG", "HDR", getString(R.string.video_forced_sdr)),
            IntArray(DisplayColor.entries.size) { it },
            displayColor.ordinal,
        ) {
            val wasForced = forceSdr
            displayColor = DisplayColor.entries[it]
            Settings.media3DisplayColor.value = it
            if (wasForced != forceSdr) {
                refreshHdrButton()
                val target = effectiveVideoColorMode(requestedHdrMode)
                if (target != playerHdrMode) restartCurrentMediaItem(target)
            }
            applyVideoColorMode(playerHdrMode)
        }
        menuChoice(
            R.string.video_frame_rate_match,
            listOf(
                getString(I18nR.string.pref_keep_screen_on_off),
                getString(R.string.video_frame_rate_seamless),
                getString(R.string.video_frame_rate_always),
            ),
            intArrayOf(
                Settings.FRAME_RATE_MATCH_OFF,
                Settings.FRAME_RATE_MATCH_SEAMLESS,
                Settings.FRAME_RATE_MATCH_ALWAYS,
            ),
            frameRateMatchMode,
        ) {
            frameRateMatchMode = it
            Settings.media3FrameRateMatch.value = it
            applyFrameRateMatch()
        }
        menuChoice(
            R.string.video_media_control,
            VideoMediaControl.entries.map { getString(it.label) },
            IntArray(VideoMediaControl.entries.size) { it },
            mediaControl.ordinal,
        ) {
            mediaControl = VideoMediaControl.entries[it]
            Settings.media3MediaControl.value = mediaControl.pref
            updateScreenOffService(player)
        }
        actions += "${getString(R.string.video_loop)} · ${loopModeLabel(loopMode)}" to { showLoopMenu(anchor) }
        menuChoice(
            R.string.video_aspect_ratio,
            VIDEO_ASPECT_RATIO_OPTIONS.map { it.label ?: getString(R.string.video_field_order_auto) },
            IntArray(VIDEO_ASPECT_RATIO_OPTIONS.size) { VIDEO_ASPECT_RATIO_OPTIONS[it].id },
            aspectRatioMode,
            ::selectAspectRatioMode,
        )
        menuChoice(
            R.string.video_rotate_mode,
            listOf(getString(R.string.video_rotate_fit), getString(R.string.video_rotate_screen)),
            intArrayOf(0, 1),
            rotateMode,
        ) {
            rotateMode = it
            Settings.media3RotateMode.value = it
            refreshRotateButton()
        }
        actions += "${getString(I18nR.string.pref_keep_screen_on)} · ${screenMode.displayLabel(resources)}" to { showKeepScreenOnMenu(anchor) }
        choice(
            R.string.video_frame_grab_setting,
            R.array.media3_frame_grab_entries,
            R.array.media3_frame_grab_values,
            Settings.media3FrameGrab.value,
        ) { Settings.media3FrameGrab.value = it }
        menuChoice(
            R.string.video_frame_capture_mode,
            listOf(
                getString(R.string.video_field_order_auto),
                getString(R.string.video_frame_extract),
                getString(R.string.video_surface_buffer),
                getString(R.string.video_screen_capture),
            ),
            intArrayOf(Settings.FRAME_CAPTURE_AUTO, Settings.FRAME_CAPTURE_GRAB, Settings.FRAME_CAPTURE_SURFACE, Settings.FRAME_CAPTURE_SCREEN),
            Settings.media3FrameCaptureMode.value,
        ) { Settings.media3FrameCaptureMode.value = it }
        val resumeOptions = videoResumeOptions()
        menuChoice(
            I18nR.string.settings_media3_playback_resume,
            resumeOptions.values.toList(),
            resumeOptions.keys.toIntArray(),
            Settings.media3PlaybackResume.value,
        ) { Settings.media3PlaybackResume.value = it }
        choice(
            I18nR.string.settings_video_scroll_to_next,
            R.array.video_scroll_to_next_entries,
            R.array.video_scroll_to_next_values,
            Settings.videoScrollToNext.value,
        ) {
            Settings.videoScrollToNext.value = it
            playerView?.playlistSwipeMinutes = it
        }
        val toastModes = intArrayOf(0, -1) + videoDurationMinutes
        val toastLabels = toastModes.map { minutes ->
            when (minutes) {
                0 -> getString(I18nR.string.pref_keep_screen_on_off)
                -1 -> getString(I18nR.string.pref_keep_screen_on_on)
                else -> getString(I18nR.string.pref_keep_screen_on_minutes, minutes)
            }
        }
        menuChoice(R.string.video_filename_toast, toastLabels, toastModes, Settings.media3FilenameToastMinutes.value) {
            Settings.media3FilenameToastMinutes.value = it
        }
        val speeds = intArrayOf(0, 125, 150, 175, 200, 250, 300, 400)
        val speedLabels = speeds.map {
            if (it == 0) getString(I18nR.string.pref_keep_screen_on_off) else SeekPlayerView.speedLabel(it)
        }
        menuChoice(R.string.video_hold_fast_forward, speedLabels, speeds, Settings.media3HoldSpeedPercent.value) {
            Settings.media3HoldSpeedPercent.value = it
        }
        val skipSteps = intArrayOf(0, 3, 5, 10, 15, 20, 30, 60)
        val skipLabels = skipSteps.map { seconds ->
            if (seconds == 0) getString(I18nR.string.pref_keep_screen_on_off) else "${seconds}s"
        }
        menuChoice(R.string.video_skip_forward, skipLabels, skipSteps, Settings.media3DoubleTapSeekSeconds.value) {
            Settings.media3DoubleTapSeekSeconds.value = it
        }
        menuChoice(
            R.string.video_fast_seek,
            listOf(getString(I18nR.string.pref_keep_screen_on_off), getString(I18nR.string.pref_keep_screen_on_on)),
            intArrayOf(0, 1),
            if (Settings.media3FastSeeking.value) 1 else 0,
        ) { Settings.media3FastSeeking.value = it == 1 }
        toggle(R.string.video_swap_gestures, Settings.media3SwapLevelGestures.value) {
            Settings.media3SwapLevelGestures.value = it
            playerView?.swapLevelGestures = it
        }
        if (originalPlexItem != null) {
            val labels = PlexQuality.entries.map { it.label }
            val titles = listOf("Local Quality", "Remote Quality", "Cellular Quality")
            qualityPrefs.forEachIndexed { index, pref ->
                val current = PlexQuality.entries.firstOrNull { it.kbps == pref.value } ?: PlexQuality.Original
                actions += "${titles[index]} · ${current.label}" to {
                    playerView?.showControlMenu(anchor, labels, current.ordinal, wrapText = true) { selected ->
                        val next = PlexQuality.entries[selected]
                        if (next != current) {
                            pref.value = next.kbps
                            if (sessionPlexQuality == null && currentQualityIndex() == index) {
                                restartCurrentMediaItem(playerHdrMode, resetQuality = true)
                            }
                        }
                    }
                }
            }
        }
        actions += getString(R.string.reset_menu_settings) to { playerDialogContext().confirmMenuReset(::resetPlayerSettings) }
        playerView?.showControlMenu(anchor, actions.map { it.first }, -1, wrapText = true) { actions[it].second() }
    }

    private fun playerDialogContext(): Context = if (Settings.media3DarkTheme.value) {
        ContextThemeWrapper(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog)
    } else {
        this
    }

    private fun resetPlayerSettings() {
        val audio = Settings.media3AudioDownmixing.defaultValue
        displayColor = DisplayColor.AUTO
        refreshHdrButton()
        val target = effectiveVideoColorMode(requestedHdrMode)
        val defaultDeinterlace = DeinterlaceMode.fromPref(Settings.media3DeinterlaceMode.defaultValue)
        val resetQuality = originalPlexItem != null && (sessionPlexQuality != null || qualityPrefs.any { it.value != 0 })
        sessionPlexQuality = null
        val restart = resetQuality || target != playerHdrMode || audio != playerAudioMode || deinterlace != defaultDeinterlace ||
            (defaultDeinterlace != DeinterlaceMode.OFF && fieldOrder != FieldOrder.AUTO)
        deinterlace = defaultDeinterlace
        fieldOrder = FieldOrder.AUTO
        applyLoopMode(Settings.media3VideoLoopMode.defaultValue)
        audioOff = false
        mediaControl = VideoMediaControl.OFF
        playbackMode = PlaybackMode.AUTO
        player?.let { applyPlaybackMode(it, playerUsesNetworkSource == true) }
        updateScreenOffService(player)
        rotateMode = Settings.media3RotateMode.defaultValue
        val aspectRatio = videoAspectRatio
        aspectRatioMode = aspectRatio?.defaultValue ?: 0
        refreshRotateButton()
        screenMode = KeepScreenOnMode.fromPreference(Settings.media3KeepScreenOnMode.defaultValue)
        screenTimerExpired = false
        resetScreenTimer()
        playerView?.playlistSwipeMinutes = Settings.videoScrollToNext.defaultValue
        playerView?.swapLevelGestures = Settings.media3SwapLevelGestures.defaultValue
        storePlayerSettings { prefs ->
            prefs.remove(Settings.media3AudioDownmixing)
            prefs.remove(Settings.media3DeinterlaceMode)
            prefs.remove(Settings.media3VideoLoopMode)
            prefs.remove(Settings.media3DisplayColor)
            prefs.remove(Settings.media3MediaControl)
            prefs.remove(Settings.media3PlaybackMode)
            prefs.remove(Settings.media3RotateMode)
            if (aspectRatio != null) prefs.remove(aspectRatio)
            prefs.remove(Settings.media3KeepScreenOnMode)
            prefs.remove(Settings.media3FrameGrab)
            prefs.remove(Settings.media3FrameCaptureMode)
            prefs.remove(Settings.media3PlaybackResume)
            prefs.remove(Settings.videoScrollToNext)
            prefs.remove(Settings.media3FilenameToastMinutes)
            qualityPrefs.forEach { prefs.remove(it) }
            prefs.remove(Settings.media3DarkTheme)
            prefs.remove(Settings.media3Stats)
            prefs.remove(Settings.media3HoldSpeedPercent)
            prefs.remove(Settings.media3DoubleTapSeekSeconds)
            prefs.remove(Settings.media3FastSeeking)
            prefs.remove(Settings.media3SwapLevelGestures)
        }
        if (restart) restartCurrentMediaItem(target, audio, resetQuality)
        applyVideoColorMode(playerHdrMode)
    }

    private fun showKeepScreenOnMenu(anchor: View) {
        val modes = KeepScreenOnMode.entries
        playerView?.showControlMenu(anchor, modes.map { it.displayLabel(resources) }, screenMode.ordinal, wrapText = true) { index ->
            screenMode = modes[index]
            Settings.media3KeepScreenOnMode.value = screenMode.prefValue
            screenTimerExpired = false
            resetScreenTimer()
        }
    }

    private fun showDownmixingMenu(anchor: View) {
        val labels = resources.getStringArray(R.array.media3_audio_downmixing_entries)
        val modes = resources.getIntArray(R.array.media3_audio_downmixing_values)
        val options = modes.indices.filter { Build.VERSION.SDK_INT >= 34 || modes[it] != Settings.MEDIA3_AUDIO_USB_DIRECT }
        playerView?.showControlMenu(anchor, options.map { labels[it] }, options.indexOf(modes.indexOf(playerAudioMode)), wrapText = true) { index ->
            val mode = modes[options[index]]
            if (mode == playerAudioMode || restartCurrentMediaItem(playerHdrMode, mode)) {
                Settings.media3AudioDownmixing.value = mode
            }
        }
    }

    private fun selectDeinterlaceMode(mode: DeinterlaceMode) {
        val previous = deinterlace
        deinterlace = mode
        if (previous != deinterlace && !restartCurrentMediaItem(playerHdrMode)) {
            deinterlace = previous
        } else {
            Settings.media3DeinterlaceMode.value = deinterlace.prefValue
        }
    }

    private fun showDeinterlaceMenu(anchor: View) {
        val choices = DeinterlaceMode.entries
        playerView?.showControlMenu(anchor, choices.map { getString(it.label) }, deinterlace.ordinal, wrapText = true) { index ->
            selectDeinterlaceMode(choices[index])
        }
    }

    private fun showFieldOrderMenu(anchor: View) {
        val choices = FieldOrder.entries
        playerView?.showControlMenu(anchor, choices.map { getString(it.label) }, fieldOrder.ordinal) { index ->
            val previous = fieldOrder
            fieldOrder = choices[index]
            if (previous != fieldOrder && deinterlace != DeinterlaceMode.OFF && !restartCurrentMediaItem(playerHdrMode)) {
                fieldOrder = previous
            }
        }
    }

    private fun volumeAdjustment(): VideoLevelAdjustment {
        val stream = AudioManager.STREAM_MUSIC
        val volume = audioManager.getStreamVolume(stream)
        updateVolumeButton(volume)
        return VideoLevelAdjustment(
            range = audioManager.getStreamMinVolume(stream)..audioManager.getStreamMaxVolume(stream),
            level = volume.takeIf { customMediaVolume != null },
            systemLevel = { audioManager.getStreamVolume(stream) },
            adjustable = !audioManager.isVolumeFixed,
        ) { level ->
            val current = if (level == null) {
                rememberPlayerVolume(null)
                restoreSystemMediaVolume()
                audioManager.getStreamVolume(stream)
            } else {
                setPlayerMediaVolume(level).also(::rememberCurrentPlayerVolume)
            }
            updateVolumeButton(current)
            current.takeIf { level != null }
        }
    }

    private fun mediaVolumeRoute(): List<Int> {
        if (Build.VERSION.SDK_INT < 33) return emptyList()
        val attributes = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        return audioManager.getAudioDevicesForAttributes(attributes).map { it.id }.sorted()
    }

    private fun setPlayerMediaVolume(level: Int): Int {
        val stream = AudioManager.STREAM_MUSIC
        if (!audioManager.isVolumeFixed) {
            val current = audioManager.getStreamVolume(stream)
            originalMediaVolumes.putIfAbsent(mediaVolumeRoute(), current)
            val next = level.coerceIn(audioManager.getStreamMinVolume(stream), audioManager.getStreamMaxVolume(stream))
            if (next != current) audioManager.setStreamVolume(stream, next, 0)
        }
        return audioManager.getStreamVolume(stream)
    }

    private fun restoreSystemMediaVolume() {
        if (originalMediaVolumes.isEmpty()) return
        val original = originalMediaVolumes[mediaVolumeRoute()]
        originalMediaVolumes.clear()
        val stream = AudioManager.STREAM_MUSIC
        if (original != null && original != audioManager.getStreamVolume(stream)) audioManager.setStreamVolume(stream, original, 0)
    }

    private fun rememberCurrentPlayerVolume(level: Int) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        rememberPlayerVolume((level.toFloat() / max).coerceIn(0f, 1f))
    }

    private fun rememberPlayerVolume(fraction: Float?) {
        if (fraction == customMediaVolume) return
        customMediaVolume = fraction
        storePlayerSettings { it[Settings.media3PlayerVolume] = fraction ?: -1f }
    }

    private fun storePlayerSettings(update: (MutableSnapshot) -> Unit) {
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withNonCancellableContext { Settings.withMutableSnapshot(update) }
        }
    }

    private fun brightnessAdjustment(): VideoLevelAdjustment = VideoLevelAdjustment(
        range = 1..100,
        level = playerBrightness,
        systemLevel = {
            val brightness = AndroidSettings.System.getInt(contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS, 128)
            (brightness * 100f / 255f).roundToInt()
        },
    ) { level ->
        if (level != playerBrightness) {
            playerBrightness = level
            applyBrightness()
            storePlayerSettings { it[Settings.media3PlayerBrightness] = level ?: -1 }
            updateBrightnessButton()
        }
        level
    }

    private fun applyBrightness(inPip: Boolean = isInPictureInPictureMode) {
        val level = playerBrightness.takeUnless { inPip }
        val brightness = level?.div(100f) ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val attributes = window.attributes
        if (attributes.screenBrightness != brightness) {
            attributes.screenBrightness = brightness
            window.attributes = attributes
        }
    }

    private fun updateVolumeButton(volume: Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        findViewById<ImageButton>(R.id.video_volume).apply {
            setImageResource(if (volume == 0) R.drawable.ic_video_volume_muted else R.drawable.ic_video_volume)
            stateDescription = if (volume == 0) {
                getString(R.string.video_volume_mute)
            } else {
                getString(R.string.video_level_percent, (volume * 100.0 / maxOf(maxVolume, 1)).roundToInt())
            }
        }
    }

    private fun updateBrightnessButton() {
        findViewById<ImageButton>(R.id.video_brightness).stateDescription =
            playerBrightness?.let { getString(R.string.video_level_percent, it) } ?: getString(R.string.video_level_system)
    }

    private fun showMoreControls(anchor: View) {
        val view = playerView ?: return
        val portraitInfoVisible = findViewById<ImageButton>(R.id.video_portrait_info).visibility == View.VISIBLE
        val buttons = listOf(
            androidx.media3.ui.R.id.exo_audio_track,
            R.id.video_subtitle,
            R.id.video_audio_boost,
            R.id.video_audio_output,
            R.id.video_info,
            R.id.video_hdr,
            R.id.video_frame_grab,
            R.id.video_history,
            R.id.video_playlist,
            R.id.video_fit,
        ).map { findViewById<ImageButton>(it) }.filter {
            it.isEnabled && it.visibility == View.GONE && !(it.id == R.id.video_info && portraitInfoVisible)
        }
        val labels = buttons.map { it.contentDescription.toString() }
        view.showControlMenu(anchor, labels, -1) { index ->
            val button = buttons[index]
            when (button.id) {
                androidx.media3.ui.R.id.exo_audio_track -> view.showTrackMenu(anchor, C.TRACK_TYPE_AUDIO)
                R.id.video_subtitle -> view.showTrackMenu(anchor, C.TRACK_TYPE_TEXT)
                R.id.video_audio_boost -> showAudioBoostMenu(anchor)
                R.id.video_audio_output -> showPlayerSettingsMenu(anchor)
                R.id.video_info -> showVideoInfo()
                R.id.video_hdr -> showHdrMenu(anchor)
                R.id.video_frame_grab -> requestFrameGrab(longPress = false)
                R.id.video_history -> showVideoHistory(anchor)
                R.id.video_playlist -> showPlaylist(anchor)
                R.id.video_fit -> toggleVideoFit()
            }
        }
    }

    private fun showBundleFilename(name: String?) {
        if (!name.isNullOrBlank() && Settings.media3FilenameToastMinutes.value != 0) showPlayerToast(name)
    }

    private fun showPlayerToast(message: String) {
        playerToastJob?.cancel()
        playerToastJob = lifecycleScope.launch { showBriefToast(message) }
    }

    private fun requestFrameGrab(longPress: Boolean) {
        val mode = Settings.media3FrameGrab.value
        if (mode == Settings.MEDIA3_FRAME_GRAB_OFF) {
            showPlayerToast(getString(com.ehviewer.core.i18n.R.string.video_frame_grab_off))
            return
        }
        val exo = player ?: return
        val item = exo.currentMediaItem ?: return
        if (grabbingFrame || changingItem) return
        val maxPosition = if (exo.duration > 0) exo.duration - 1 else Long.MAX_VALUE
        val positionMs = exo.currentPosition.coerceIn(0L, maxPosition)
        if (mode == Settings.MEDIA3_FRAME_GRAB_ON) {
            grabFrame(positionMs)
            return
        }
        val source = currentSource() ?: item.localConfiguration?.uri?.takeIf { it.scheme == "file" }
            ?.path?.let { InternalVideoSource.Local(it) }
        lifecycleScope.launch {
            val hidden = try {
                withIOContext { source?.isHiddenForFrameGrab() == true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VideoPlayer", "Unable to check frame grab privacy", e)
                if (player === exo && exo.currentMediaItem === item) {
                    showPlayerToast(getString(com.ehviewer.core.i18n.R.string.error_cant_save_image))
                }
                return@launch
            }
            if (player !== exo || exo.currentMediaItem !== item || changingItem || Settings.media3FrameGrab.value != mode) return@launch
            when {
                hidden && mode == Settings.MEDIA3_FRAME_GRAB_HIDDEN_OFF ->
                    showPlayerToast(getString(com.ehviewer.core.i18n.R.string.video_frame_grab_hidden_off))
                hidden && !longPress ->
                    showPlayerToast(getString(com.ehviewer.core.i18n.R.string.video_frame_grab_hidden_hint))
                hidden || !longPress -> grabFrame(positionMs)
            }
        }
    }

    private fun grabFrame(positionMs: Long) {
        val exo = player ?: return
        val item = exo.currentMediaItem ?: return
        val format = exo.videoFormat ?: return
        if (grabbingFrame || changingItem) return
        val hdr = ColorInfo.isTransferHdr(format.colorInfo) || format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        val mode = Settings.media3FrameCaptureMode.value
        val capture = when {
            mode != Settings.FRAME_CAPTURE_AUTO -> mode
            hdr -> Settings.FRAME_CAPTURE_GRAB
            minOf(format.width, format.height) in 1 until 600 -> Settings.FRAME_CAPTURE_SCREEN
            else -> Settings.FRAME_CAPTURE_SURFACE
        }
        val screenCapture = capture == Settings.FRAME_CAPTURE_SCREEN
        val surface = if (renderedVideo && (screenCapture || capture == Settings.FRAME_CAPTURE_SURFACE)) {
            playerView?.videoSurfaceView as? SurfaceView
        } else {
            null
        }
        if (hdr && surface == null && !StillExportTarget.JxlHlg.available) {
            showPlayerToast(getString(R.string.video_frame_grab_hdr_unavailable))
            return
        }
        val name = currentSource()?.displayName ?: streamToken?.let(StreamDocumentRegistry::get)?.displayName
            ?: exo.mediaMetadata.title?.toString() ?: "video"
        grabbingFrame = true
        val camera = findViewById<ImageButton>(R.id.video_frame_grab)
        camera.setEnabledAppearance(false)
        updatePipParams()
        lifecycleScope.launch {
            try {
                val path = saveVideoFrame(
                    this@VideoPlayerActivity,
                    item,
                    name,
                    if (surface != null) exo.currentPosition else positionMs,
                    hdr,
                    videoFormat = format,
                    videoSurface = surface,
                    screenCapture = screenCapture,
                ) { message ->
                    showPlayerToast(getString(message))
                }
                if (path != null) {
                    showPlayerToast(getString(com.ehviewer.core.i18n.R.string.image_saved, path))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("VideoPlayer", "Unable to save the video frame", error)
                showPlayerToast(getString(com.ehviewer.core.i18n.R.string.error_cant_save_image))
            } finally {
                grabbingFrame = false
                camera.setEnabledAppearance(true)
                updatePipParams()
            }
        }
    }

    private fun showHdrMenu(anchor: View) {
        val labels = resources.getStringArray(R.array.media3_hdr_tone_mapping_entries)
        val modes = resources.getIntArray(R.array.media3_hdr_tone_mapping_values)
        playerView?.showControlMenu(anchor, labels.asList(), modes.indexOf(requestedHdrMode)) { index ->
            if (playerView?.player !== player) return@showControlMenu
            val requestedMode = modes[index]
            hdrToneMappingFailed = false
            val mode = effectiveVideoColorMode(requestedMode)
            if (mode == playerHdrMode || restartCurrentMediaItem(mode)) {
                requestedHdrMode = requestedMode
                storePlayerSettings { it[Settings.media3HdrToneMapping] = requestedMode }
                refreshHdrButton()
            }
        }
    }

    private fun updatePlaybackOptionButtons() {
        findViewById<ImageButton>(R.id.video_audio_boost).apply {
            isSelected = audioBoostDb > 0
            alpha = if (isSelected) 1f else 0.6f
            stateDescription = audioBoostLabel(audioBoostDb)
        }
        findViewById<ImageButton>(R.id.video_audio_output).apply {
            val modes = resources.getIntArray(R.array.media3_audio_downmixing_values)
            stateDescription = resources.getStringArray(R.array.media3_audio_downmixing_entries).getOrNull(modes.indexOf(playerAudioMode))
        }
        refreshHdrButton()
    }

    private fun refreshHdrButton() {
        // The selected mode stays stable while the renderer probes the track or falls back.
        findViewById<ImageButton>(R.id.video_hdr).apply {
            isEnabled = !forceSdr
            if (forceSdr) {
                isSelected = false
                alpha = 0.35f
                stateDescription = getString(R.string.video_forced_sdr)
                return@apply
            }
            isSelected = requestedHdrMode == Settings.MEDIA3_HDR
            alpha = if (isSelected) 1f else 0.6f
            val modes = resources.getIntArray(R.array.media3_hdr_tone_mapping_values)
            stateDescription = resources.getStringArray(R.array.media3_hdr_tone_mapping_entries).getOrNull(modes.indexOf(requestedHdrMode))
        }
    }

    private fun handleRotation(fromButton: Boolean) {
        val rotateScreenOnTap = rotateMode == 1
        if (fromButton == rotateScreenOnTap) rotateScreen() else toggleRotateWithVideo()
    }

    private fun toggleRotateWithVideo() {
        manualScreenRotation = false
        rotateWithVideo = !rotateWithVideo
        Settings.videoRotateWithVideo.value = rotateWithVideo
        refreshRotateButton()
        if (rotateWithVideo) {
            applySystemOrientationForVideo(lastVideoSize)
        } else {
            requestPlayerOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        }
    }

    private fun refreshRotateButton() {
        findViewById<ImageButton>(R.id.video_rotate).apply {
            val screen = rotateMode == 1
            contentDescription = getString(if (screen) R.string.video_rotate_screen else R.string.video_rotate_with_video)
            tooltipText = contentDescription
            isSelected = !screen && rotateWithVideo
            alpha = if (screen || rotateWithVideo) 1f else 0.4f
        }
    }

    private fun toggleVideoFit() {
        val view = playerView ?: return
        setVideoFit(view.resizeMode != AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
    }

    private fun setVideoFit(cropped: Boolean) {
        applyVideoFit(cropped)
        storePlayerSettings { it[Settings.media3PlayerCrop] = cropped }
    }

    private fun rotateScreen() {
        manualScreenRotation = true
        val target = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        requestPlayerOrientation(target)
    }

    private fun togglePlayback() {
        val exo = player ?: return
        when {
            exo.playbackState == Player.STATE_ENDED -> {
                exo.seekTo(0L)
                exo.play()
            }
            exo.playWhenReady -> exo.pause()
            else -> exo.play()
        }
    }

    private fun applyVideoFit(cropped: Boolean) {
        playerView?.resizeMode = if (cropped) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        val icon = if (cropped) {
            androidx.media3.ui.R.drawable.exo_styled_controls_fullscreen_exit
        } else {
            androidx.media3.ui.R.drawable.exo_styled_controls_fullscreen_enter
        }
        val description = getString(if (cropped) R.string.video_fit_to_screen else R.string.video_crop_to_fill)
        findViewById<ImageButton>(R.id.video_fit).apply {
            setImageResource(icon)
            contentDescription = description
            tooltipText = description
        }
    }

    private fun seekByStep(forward: Boolean) {
        val step = skipStepMs(player?.duration ?: C.TIME_UNSET)
        seekBy(if (forward) step else -step)
    }

    private fun seekBy(deltaMs: Long) {
        val exo = player ?: return
        val duration = exo.duration
        val target = if (duration > 0L && duration != C.TIME_UNSET) {
            (exo.currentPosition + deltaMs).coerceIn(0L, duration)
        } else {
            (exo.currentPosition + deltaMs).coerceAtLeast(0L)
        }
        exo.seekTo(target)
    }

    private fun showVideoHistory(anchor: View) {
        if (externalOpen) return
        historyRequest?.cancel()
        val current = currentSource()
        historyRequest = playbackReads.launch {
            val items = mutableListOf<VideoHistoryEntry>()
            var append: ((List<String>, Int) -> Unit)? = null
            fun publish(rows: List<VideoHistoryEntry>) {
                if (changingItem || current != currentSource() || !anchor.isAttachedToWindow) return
                if (rows.isEmpty()) {
                    showPlayerToast(getString(I18nR.string.library_empty_videos))
                    return
                }
                if (rows.size <= items.size) return
                val extra = rows.drop(items.size)
                items.addAll(extra)
                val selectedSource = InternalVideoPlaylistRegistry.get(playlistSessionId)?.plexSeason?.folder ?: current
                val selected = items.indexOfFirst { it.source == selectedSource }
                append?.let {
                    it(extra.map { row -> row.label }, selected)
                    return
                }
                showVideoList(anchor, items.map { it.source }, selected, labels = items.map { it.label }, onListReady = { list, adapter ->
                    append = { labels, checked ->
                        adapter.addAll(labels)
                        if (checked >= 0) list.setItemChecked(checked, true)
                    }
                }) { index ->
                    if (current != currentSource() || changingItem) return@showVideoList
                    val source = items[index].source
                    if (source == current) return@showVideoList
                    val sibling = InternalVideoPlaylistRegistry.get(playlistSessionId)?.items?.indexOf(source) ?: -1
                    if (sibling >= 0) openPlaylistItem(sibling, showFilename = false) else openVideo(source, null, false)
                }
            }
            try {
                val prepared = historyRows
                val rows = withIOContext {
                    (prepared ?: videoHistoryRows().first()).visibleTo(current) { batch ->
                        withContext(Dispatchers.Main.immediate) { publish(batch) }
                    }
                }
                publish(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VideoPlayer", "Unable to load video history", e)
            }
        }
    }

    private var chapterJob: Job? = null
    private var chapters = emptyList<VideoChapter>()

    private fun loadChapters(source: InternalVideoSource?) {
        val entry = streamToken?.let { StreamDocumentRegistry.get(it) }
        val known = (entry?.openSource as? DiscOpener)?.title?.chapters
        fun applyMarkers(markers: List<VideoChapter>) {
            chapters = markers
            findViewById<VideoScrubTimeBar>(androidx.media3.ui.R.id.exo_progress).chapters = markers
            updatePlaylistButtons()
        }
        applyMarkers(known.orEmpty())
        if (known != null || source == null) return
        chapterJob = playbackReads.launch {
            val markers = try {
                withContext(Dispatchers.IO) { entry?.videoChapters?.markers() ?: source.videoChapters() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch
            }
            if (markers.isNotEmpty()) applyMarkers(markers)
        }
    }

    private fun moveChapterOrFile(delta: Int) {
        val exo = player ?: return
        val chapter = chapters.adjacentChapter(exo.currentPosition, delta)
        if (chapter != null) exo.seekTo(chapter.startMs) else moveInPlaylist(delta)
    }

    private fun showPlaylist(anchor: View) {
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId) ?: return
        val current = playlistIndex
        val labels = session.disc?.titles?.map { it.label } ?: session.plexSeason?.labels
        showVideoList(anchor, session.items, current, labels = labels) { row ->
            if (playlistSessionId != session.id || playlistIndex != current) return@showVideoList
            openPlaylistItem(row, showFilename = false)
        }
    }

    private fun showVideoList(anchor: View, items: List<InternalVideoSource>, selected: Int, labels: List<String>? = null, onListReady: ((ListView, ArrayAdapter<String>) -> Unit)? = null, open: (Int) -> Unit) {
        playerView?.showControlMenu(
            anchor,
            labels ?: items.map { it.displayName },
            selected,
            widthDp = 360,
            spacedRows = true,
            wrapText = true,
            onListReady = onListReady,
            onSelection = open,
        )
    }

    private fun loopModeLabel(mode: VideoLoopMode): String = getString(
        when (mode) {
            VideoLoopMode.OFF -> R.string.video_loop_off
            VideoLoopMode.VIDEO -> R.string.video_loop_video
            VideoLoopMode.PLAYLIST -> R.string.video_playlist
            VideoLoopMode.NEXT -> R.string.video_loop_next
            VideoLoopMode.EXIT -> R.string.video_loop_exit
        },
    )

    private fun showLoopMenu(anchor: View) {
        playerView?.showControlMenu(anchor, VideoLoopMode.entries.map(::loopModeLabel), loopMode.ordinal) { index ->
            applyLoopMode(index)
            storePlayerSettings { it[Settings.media3VideoLoopMode] = index }
        }
    }

    private fun applyLoopMode(index: Int) {
        loopMode = VideoLoopMode.entries[index]
        player?.repeatMode = videoRepeatMode()
        updatePlaylistButtons()
    }

    private fun videoRepeatMode() = if (loopMode == VideoLoopMode.VIDEO) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

    private fun adjacentPlaylistIndex(items: List<InternalVideoSource>, delta: Int): Int? {
        val skipUnsupported = Settings.useMedia3Player.value && Settings.media3SkipUnsupportedFormats.value
        return loopMode.adjacentIndex(playlistIndex, items.size, delta) { index ->
            skipUnsupported && isMedia3UnsupportedVideoFileName(items[index].displayName)
        }
    }

    private fun moveInPlaylist(delta: Int) {
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId) ?: return
        val target = adjacentPlaylistIndex(session.items, delta) ?: return
        openAdjacentVideo(target)
    }

    private fun openAdjacentVideo(target: Int) {
        val duration = player?.duration ?: C.TIME_UNSET
        openPlaylistItem(target, shouldShowFilenameToast(Settings.media3FilenameToastMinutes.value, duration))
    }

    private fun onVideoEnded(exo: ExoPlayer) {
        if (changingItem || isFinishing || !exo.playWhenReady || exo.isScrubbingModeEnabled) return
        when (loopMode) {
            VideoLoopMode.OFF -> exo.pause()
            VideoLoopMode.EXIT -> finish()
            VideoLoopMode.VIDEO -> Unit // Media3 handles repeat-one itself.
            VideoLoopMode.NEXT, VideoLoopMode.PLAYLIST -> {
                val session = InternalVideoPlaylistRegistry.get(playlistSessionId)
                if (session?.discoverSiblings == true) return
                val target = session?.items?.let { adjacentPlaylistIndex(it, 1) }
                if (target != null) {
                    openAdjacentVideo(target)
                } else if (loopMode == VideoLoopMode.PLAYLIST) {
                    exo.seekTo(0L)
                }
            }
        }
    }

    private fun openPlaylistItem(target: Int, showFilename: Boolean) {
        if (changingItem || target == playlistIndex) return
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId) ?: return
        val source = session.items.getOrNull(target) ?: return
        openVideo(source, target, showFilename)
    }

    private fun openVideo(source: InternalVideoSource, target: Int?, showFilename: Boolean) {
        if (screenTimerExpired) {
            screenTimerExpired = false
            resetScreenTimer()
        }
        changingItem = true
        PlaybackFocus.cancel(player)
        updatePlaylistButtons()
        reportPlayback("stopped")
        savePlaybackProgress()
        opening = playbackReads.launch {
            try {
                val session = InternalVideoPlaylistRegistry.get(playlistSessionId)
                val existing = if (target != null) session?.disc else null
                val tags = if (target == null) EhDB.loadGalleryInfo(source.progressGid())?.simpleTags.orEmpty() else emptyList()
                val season = if (source is InternalVideoSource.WebDav && PLEX_SEASON_TAG in tags) source.plexSeason() else null
                val episode = season?.current ?: source
                val disc = when {
                    existing != null -> existing
                    season != null || session?.plexSeason != null && target != null -> null
                    DISC_FOLDER_TAG in tags -> source.folderPlaylist()
                    else -> source.discPlaylist()
                }
                val prepared = disc?.prepare(if (existing == null) disc.initialIndex else requireNotNull(target)) ?: OpenFileExternally.prepareInternalVideo(episode)
                switchToPrepared(target, episode, prepared, disc.takeIf { existing == null }, season)
                if (showFilename) {
                    showPlayerToast(prepared.displayName)
                } else if (target == null && (disc != null || season != null)) {
                    showBundleFilename(prepared.displayName)
                }
                // Next/prev (and end-of-file auto-next) skips browse open — record here.
                // Parent browse-dir pin is bumped inside putHistoryInfo.
                if (season == null && (target == null || session?.plexSeason == null)) {
                    OpenFileExternally.scheduleRecordVideoPlaybackHistory(source, disc?.folderBundle == true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("VideoPlayer", "Unable to open the media item", e)
                if (target == null) showPlayerToast(getString(I18nR.string.history_unavailable))
            } finally {
                changingItem = false
                updatePlaylistButtons()
            }
        }
    }

    private fun switchToPrepared(index: Int?, source: InternalVideoSource, prepared: PreparedInternalVideo, disc: DiscPlaylist?, season: PlexSeason?) {
        val oldToken = streamToken
        val oldSubtitleTokens = subtitleTokens
        val playUri = if (prepared.network) {
            StreamDocDataSource.uriFor(prepared.token)
        } else {
            prepared.uri
        }
        try {
            playPrepared(
                uri = playUri,
                title = prepared.displayName,
                mimeType = prepared.mimeType,
                network = prepared.network,
                subtitleTokens = prepared.subtitleTokens,
                holdForResume = true,
                inheritTracks = index != null,
                source = source,
                clip = prepared.clip,
            )
        } catch (e: Throwable) {
            prepared.subtitleTokens.forEach(StreamDocumentRegistry::remove)
            StreamDocumentRegistry.remove(prepared.token)
            throw e
        }
        streamToken = prepared.token
        subtitleTokens = prepared.subtitleTokens
        if (index == null || disc != null) {
            // History can leave the current playlist. Replace it only after playback preparation succeeded.
            val created = when {
                season != null -> InternalVideoPlaylistRegistry.createSeason(season)
                disc != null -> InternalVideoPlaylistRegistry.createDisc(source, disc)
                else -> InternalVideoPlaylistRegistry.create(source, emptyList())
            }
            InternalVideoPlaylistRegistry.remove(playlistSessionId)
            playlistSessionId = created.session.id
            playlistIndex = created.initialIndex
            discoverPlaylistSiblings(source)
        } else {
            playlistIndex = index
        }
        if (oldToken != prepared.token) oldToken?.let(StreamDocumentRegistry::remove)
        oldSubtitleTokens.filterNot(prepared.subtitleTokens::contains).forEach(StreamDocumentRegistry::remove)
        armResume(source)
    }

    private fun playPrepared(
        uri: Uri,
        title: String?,
        mimeType: String?,
        network: Boolean,
        subtitleTokens: List<String>,
        holdForResume: Boolean,
        inheritTracks: Boolean,
        source: InternalVideoSource?,
        clip: LongRange?,
    ) {
        historyRequest?.cancel()
        selectedPlexAudioStreamId = null
        selectedPlexSubtitleStreamId = null
        playerView?.dismissControlMenu()
        // Drop the previous file's id before prepare callbacks, so a reset position
        // is not written over the progress just saved for that file.
        progressGid = 0L
        pendingResumeGid = 0L
        readProgressJob?.cancel()
        resumeProgress = null
        pendingTrackDefaults = true
        manualTrackChoicesBeforeRestore.clear()
        val previous = player.takeIf { inheritTracks }
        siblingAudioChoice = previous?.siblingTrackChoice(C.TRACK_TYPE_AUDIO)
        siblingSubtitleChoice = previous?.siblingTrackChoice(C.TRACK_TYPE_TEXT)
        siblingSubtitleFromHistory = inheritTracks && subtitleChoiceFromHistory
        subtitleChoiceFromHistory = false
        savedSubtitleTrack = null
        trackSupportsHdrToneMapping = null
        fileColor = null
        hdrToneMappingFailed = false
        val sidecars = mutableMapOf<String, () -> ArchiveByteSource>()
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .apply {
                if (!mimeType.isNullOrBlank()) setMimeType(mimeType)
                if (clip != null) {
                    setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(clip.first)
                            .setEndPositionMs(clip.last + 1)
                            .build(),
                    )
                }
                var selectFirstSubtitle = true
                val subtitles = subtitleTokens.mapNotNull { token ->
                    val entry = StreamDocumentRegistry.get(token) ?: return@mapNotNull null
                    if (entry.mimeType !in MEDIA3_SUBTITLE_MIMES) return@mapNotNull null
                    val subtitle = MediaItem.SubtitleConfiguration.Builder(
                        if (network && entry.openSource is ServerSubtitleSource) {
                            sidecars[token] = entry.openSource
                            StreamDocDataSource.uriFor(token)
                        } else if (network && entry.mimeType == MimeTypes.TEXT_SSA && entry.openSource != null) {
                            sidecars[token] = cachedSubtitleSource(entry.openSource)
                            StreamDocDataSource.uriFor(token)
                        } else {
                            StreamDocumentProvider.uriFor(token, entry.displayName)
                        },
                    )
                        .setMimeType(entry.mimeType)
                        .setId(entry.displayName)
                        .setLabel(entry.displayName)
                    if (selectFirstSubtitle) {
                        subtitle.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        selectFirstSubtitle = false
                    }
                    subtitle.build()
                }
                if (subtitles.isNotEmpty()) setSubtitleConfigurations(subtitles)
                if (!title.isNullOrBlank()) {
                    setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
                }
            }
            .build()

        // Start on the direct path. The selected video track enables tone mapping only if it is HDR.
        val boostFolder = source?.audioBoostFolder()
        val boost = boostFolder?.let { sessionAudioBoostByFolder[it] } ?: 0
        playerView?.cancelSurfaceDrag()
        val videoId = source?.progressGid() ?: stableGalleryId(0L, "video-uri:$uri")
        val aspectRatio = Settings.media3VideoAspectRatio(videoId, clip?.first)
        val savedAspectRatio = aspectRatio.value
        startMediaItem(mediaItem, network, !holdForResume, Settings.MEDIA3_HDR, boostDb = boost, source = source, streams = StreamDocDataSource.Factory(sidecars = sidecars))
        videoAspectRatio = aspectRatio
        aspectRatioMode = savedAspectRatio
        audioBoostFolder = boostFolder
    }

    private fun restartCurrentMediaItem(hdrMode: Int, audioOutputMode: Int = playerAudioMode, resetQuality: Boolean = false): Boolean {
        val current = player ?: return false
        if (playerView?.player !== current) return false
        val mediaItem = (if (resetQuality) originalPlexItem else current.currentMediaItem) ?: return false
        return runCatching {
            startMediaItem(
                mediaItem,
                playerUsesNetworkSource == true,
                current.playWhenReady,
                hdrMode,
                current.currentPosition,
                preservePlaybackSettings = true,
                audioOutputMode = audioOutputMode,
                transcode = plexAudioTranscode.takeUnless { resetQuality },
            )
        }.onFailure { Log.e("VideoPlayer", "Unable to restart playback", it) }.isSuccess
    }

    private fun effectiveVideoColorMode(mode: Int): Int {
        // MEDIA3_HDR selects the unmodified renderer, without a tone-mapping shader.
        if (forceSdr || hdrToneMappingFailed || trackSupportsHdrToneMapping != true) return Settings.MEDIA3_HDR
        if (mode !in Settings.MEDIA3_HDR..Settings.MEDIA3_MPCVR_WCG) return Settings.MEDIA3_HDR
        val sdrMode = Settings.media3SdrFallback(mode)
        return if (mode != sdrMode && (wideColorOutputFailed || !supportsWideColorGamut())) sdrMode else mode
    }

    private fun applyDisplayColor(color: DisplayColor, force: Boolean = false) {
        if (color == DisplayColor.AUTO) return
        setReaderColorMode(hdr = color == DisplayColor.HDR, wideColor = color == DisplayColor.WCG, force = force)
    }

    private fun onExternalDisplayChanged() {
        if (player == null || isFinishing || isDestroyed) return
        applyVideoColorMode(playerHdrMode, force = true)
        applyFrameRateMatch()
    }

    private fun clearPreferredDisplayMode() {
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId != 0) {
            attrs.preferredDisplayModeId = 0
            window.attributes = attrs
        }
        if (manualSurfaceFrameRate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            manualSurfaceFrameRate = false
            val surface = (playerView?.videoSurfaceView as? SurfaceView)?.holder?.surface
            if (surface != null && surface.isValid) {
                runCatching {
                    surface.setFrameRate(
                        0f,
                        android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                        android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                    )
                }
            }
        }
    }

    private fun applyFrameRateMatch(exo: ExoPlayer? = player) {
        val strategy = when (frameRateMatchMode) {
            Settings.FRAME_RATE_MATCH_SEAMLESS -> C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            else -> C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        }
        exo?.videoChangeFrameRateStrategy = strategy
        if (frameRateMatchMode != Settings.FRAME_RATE_MATCH_ALWAYS || isInPictureInPictureMode) {
            clearPreferredDisplayMode()
            return
        }
        val fps = exo?.videoFormat?.frameRate?.takeIf { it.isFinite() && it > 1f } ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val surface = (playerView?.videoSurfaceView as? SurfaceView)?.holder?.surface
            if (surface != null && surface.isValid) {
                runCatching {
                    surface.setFrameRate(
                        fps,
                        android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        android.view.Surface.CHANGE_FRAME_RATE_ALWAYS,
                    )
                    manualSurfaceFrameRate = true
                }
            }
        }
        val display = androidx.core.content.ContextCompat.getDisplayOrDefault(this)
        val current = display.mode
        val modeId = pickDisplayModeId(current, display.supportedModes, fps)
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId != modeId) {
            attrs.preferredDisplayModeId = modeId
            window.attributes = attrs
        }
    }

    private fun pickDisplayModeId(current: android.view.Display.Mode, modes: Array<android.view.Display.Mode>, fps: Float): Int {
        val sameRes = modes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        if (sameRes.isEmpty()) return 0
        val exact = sameRes
            .filter { kotlin.math.abs(it.refreshRate - fps) <= 0.05f }
            .minByOrNull { kotlin.math.abs(it.refreshRate - fps) }
        if (exact != null) return exact.modeId
        for (mult in 2..5) {
            val target = fps * mult
            val match = sameRes
                .filter { kotlin.math.abs(it.refreshRate - target) <= 0.05f * mult }
                .minByOrNull { kotlin.math.abs(it.refreshRate - target) }
            if (match != null) return match.modeId
        }
        return 0
    }

    private fun applyVideoColorMode(mode: Int, force: Boolean = false) {
        // Recompute from the preference on every track change so an HDR upgrade
        // lasts only as long as the current video needs it.
        val output = when {
            forceSdr -> DisplayColor.SDR
            displayColor == DisplayColor.HDR -> DisplayColor.HDR
            fileColor == null -> displayColor
            fileColor == DisplayColor.HDR && mode == Settings.MEDIA3_HDR -> DisplayColor.HDR
            displayColor == DisplayColor.WCG || fileColor == DisplayColor.WCG -> DisplayColor.WCG
            mode != Settings.media3SdrFallback(mode) -> DisplayColor.WCG
            else -> DisplayColor.SDR
        }
        applyDisplayColor(output, force)
    }

    private fun Tracks.displayColor(): DisplayColor {
        for (group in groups) {
            if (group.type != C.TRACK_TYPE_VIDEO || !group.isSelected) continue
            for (index in 0 until group.length) {
                if (!group.isTrackSelected(index)) continue
                val format = group.getTrackFormat(index)
                return when {
                    ColorInfo.isTransferHdr(format.colorInfo) || format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> DisplayColor.HDR
                    format.colorInfo?.colorSpace == C.COLOR_SPACE_BT2020 -> DisplayColor.WCG
                    else -> DisplayColor.SDR
                }
            }
        }
        return DisplayColor.SDR
    }

    private fun startMediaItem(
        mediaItem: MediaItem,
        network: Boolean,
        playWhenReady: Boolean,
        hdrMode: Int,
        positionMs: Long = C.TIME_UNSET,
        preservePlaybackSettings: Boolean = false,
        audioOutputMode: Int = playerAudioMode,
        boostDb: Int = audioBoostDb,
        source: InternalVideoSource? = mediaControlSource,
        streams: StreamDocDataSource.Factory = streamFactory,
        transcode: PlexAudioTranscode? = null,
    ) {
        if (transcode == null) {
            plexAudioFallback?.cancel()
            plexAudioFallback = null
        }
        val previous = player
        val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        val usb = if (audioOutputMode == Settings.MEDIA3_AUDIO_USB_DIRECT && Build.VERSION.SDK_INT >= 34 && boostDb == 0 &&
            (previous?.playbackParameters?.speed ?: 1f) == 1f
        ) {
            audioManager.usbAudioDevice()
        } else {
            null
        }
        val direct = usb?.let {
            UsbDirectProcessor(audioManager, it, attributes) { message, detail ->
                lifecycleScope.launch { showPlayerToast(getString(message, detail)) }
            }
        }
        // Device downmixing is the fallback when USB Direct cannot be used.
        val audioMode = when {
            audioOutputMode == Settings.MEDIA3_AUDIO_USB_DIRECT -> Settings.MEDIA3_AUDIO_DEVICE
            audioOutputMode == Settings.MEDIA3_AUDIO_PASSTHROUGH && boostDb > 0 -> Settings.MEDIA3_AUDIO_DEVICE
            else -> audioOutputMode
        }
        val boost = if (boostDb > 0) Media3AudioBoostProcessor(boostDb) else null
        val renderersFactory = Media3AudioRenderersFactory(this, audioMode, hdrMode, deinterlace, fieldOrder, boost, direct)
        val builder = ExoPlayer.Builder(this, renderersFactory)
            .setPlaybackLooper(playbackThread.value.looper)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // Resume network playback promptly after a handoff without shrinking the forward buffer.
                    .setBufferDurationsMsForLocalPlayback(
                        DefaultLoadControl.DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
                        DefaultLoadControl.DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
                        200,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
                    )
                    .setBufferDurationsMsForStreaming(
                        DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
                        DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
                        200,
                        1_500,
                    )
                    .build(),
            )
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setDeviceVolumeControlEnabled(true)

        val subtitles = Media3SubtitleParserFactory()
        val directSources = if (network) DefaultDataSource.Factory(this, streams) else DefaultDataSource.Factory(this)
        fun hlsSources(session: PlexAudioTranscode): DataSource.Factory {
            val http = OkHttpDataSource.Factory(session.calls)
            val subtitleUris = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty().mapTo(mutableSetOf()) { it.uri }
            return DataSource.Factory { PlexPlaybackDataSource(http.createDataSource(), directSources.createDataSource(), subtitleUris) }
        }
        val sources = transcode?.let(::hlsSources) ?: directSources
        val loadErrors = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = if (playbackServerError(loadErrorInfo.exception) != null) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
        }
        fun factory(data: androidx.media3.datasource.DataSource.Factory) = DefaultMediaSourceFactory(this, videoExtractorsFactory(subtitles, sources = data, softwareAvchdUri = softwareAvchdUri))
            .setDataSourceFactory(data)
            .setSubtitleParserFactory(subtitles)
            .setLoadErrorHandlingPolicy(loadErrors)
        val mediaSourceFactory = factory(sources)
        val exo = builder.setMediaSourceFactory(mediaSourceFactory).build()
        if (usb != null) exo.setPreferredAudioDevice(usb)
        applyFrameRateMatch(exo)
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                if (player !== exo) return
                ffmpegVideo = decoderName.startsWith("ffmpeg-")
                Log.d("VideoPlayer", "Decoder=$decoderName fps=${exo.videoFormat?.frameRate}")
            }

            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (player === exo) Log.w("VideoPlayer", "Dropped $droppedFrames video frames in ${elapsedMs}ms")
            }
        })
        val retry = NetworkPlaybackRetry(exo) {
            player === exo && network && !isFinishing && currentSource() !is InternalVideoSource.Local
        }
        exo.addListener(
            object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (this@VideoPlayerActivity.player === exo && events.containsAny(
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED,
                            Player.EVENT_POSITION_DISCONTINUITY,
                            Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                            Player.EVENT_TIMELINE_CHANGED,
                        )
                    ) {
                        updateScreenOffService(exo)
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    if (player !== exo) return
                    applyFrameRateMatch(exo)
                    if (tracks.groups.isEmpty()) return
                    val color = tracks.displayColor()
                    val supportsToneMapping = tracks.supportsHdrToneMapping()
                    if (fileColor == color && trackSupportsHdrToneMapping == supportsToneMapping) return
                    fileColor = color
                    trackSupportsHdrToneMapping = supportsToneMapping
                    if (supportsToneMapping == null || effectiveVideoColorMode(requestedHdrMode) == playerHdrMode) {
                        applyVideoColorMode(playerHdrMode)
                    } else {
                        playerView?.post {
                            if (player !== exo || fileColor != color || trackSupportsHdrToneMapping != supportsToneMapping) return@post
                            val target = effectiveVideoColorMode(requestedHdrMode)
                            if (target != playerHdrMode) restartCurrentMediaItem(target)
                        }
                    }
                }

                override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
                    if (player !== exo) return
                    val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    updateVolumeButton(current)
                    if (customMediaVolume != null && mediaVolumeRoute() in originalMediaVolumes) {
                        rememberCurrentPlayerVolume(current)
                    }
                    playerView?.refreshLevelMenu(R.id.video_volume, current.takeIf { customMediaVolume != null })
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    retry.reset()
                    if (player === exo) renderedVideo = false
                }

                override fun onRenderedFirstFrame() {
                    if (player === exo) {
                        renderedVideo = true
                        if (chapterJob == null && chapters.isEmpty()) loadChapters(currentSource())
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (player !== exo) return
                    lastVideoSize = videoSize
                    applySystemOrientationForVideo(videoSize)
                    applyFrameRateMatch(exo)
                    updatePipParams()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (player !== exo) return
                    retry.update()
                    if (playWhenReady && screenTimerExpired) {
                        screenTimerExpired = false
                        resetScreenTimer()
                    }
                    if (network) CurrentNetworkVideoPlay.touch()
                    PlaybackFocus.changed(application, exo, playWhenReady, reason) {
                        if (player === exo && !isFinishing && !changingItem) exo.play()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) retry.reset()
                    if (player !== exo) return
                    updatePipParams()
                    if (isPlaying) {
                        reportPlayback("playing")
                    } else if (exo.playbackState == Player.STATE_ENDED) {
                        reportPlayback("stopped")
                    } else if (!exo.playWhenReady) {
                        reportPlayback("paused")
                    }
                    if (isPlaying) {
                        // The subsequent onEvents callback can now check privacy and register controls.
                        if (!playbackStarted) {
                            markPlexEpisodePlaying()
                            val season = InternalVideoPlaylistRegistry.get(playlistSessionId)?.plexSeason
                            val video = season?.folder ?: currentSource() as? InternalVideoSource.WebDav
                            if (video != null) {
                                plexPosterJob = playbackReads.launch { OpenFileExternally.cachePlexHistoryPoster(video) }
                            }
                        }
                        playbackStarted = true
                        preloadHistory()
                        scheduleProgressSave()
                    } else {
                        playerView?.removeCallbacks(progressSaveRunnable)
                        savePlaybackProgress()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) retry.reset()
                    if (player !== exo) return
                    if (playbackState == Player.STATE_READY) tryResume()
                    if (playbackState == Player.STATE_ENDED) {
                        reportPlayback("stopped")
                        onVideoEnded(exo)
                    }
                    updatePipParams()
                }

                override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                    if (player !== exo || audioOutputMode != Settings.MEDIA3_AUDIO_USB_DIRECT || boostDb > 0) return
                    if ((playbackParameters.speed == 1f && audioManager.usbAudioDevice() != null) != (direct != null)) {
                        playerView?.post { if (player === exo) restartCurrentMediaItem(hdrMode) }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val status = playbackServerError(error)
                    if (status != null && player === exo && !isFinishing) {
                        retry.reset()
                        if (plexAudioTranscode == null && tryPlexAudioFallback(exo, source, status)) return
                        finishForServerError(status)
                        return
                    }
                    if (retry.update(error)) return
                    val failed = (error as? ExoPlaybackException)?.rendererFormat
                    val uri = exo.currentMediaItem?.localConfiguration?.uri
                    if (player === exo && uri != null && uri != softwareAvchdUri &&
                        failed?.id?.startsWith("avchd-") == true && failed.sampleMimeType == MimeTypes.VIDEO_H264 &&
                        error.errorCode in listOf(
                            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FAILED,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                        )
                    ) {
                        softwareAvchdUri = uri
                        Log.w("VideoPlayer", "Retrying AVCHD with FFmpeg video decoding", error)
                        if (restartCurrentMediaItem(hdrMode)) return
                    }
                    if (player === exo && direct?.isActive == true &&
                        error.errorCode in listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
                    ) {
                        playerView?.post {
                            if (player === exo && restartCurrentMediaItem(hdrMode, Settings.MEDIA3_AUDIO_DEVICE)) {
                                showPlayerToast(getString(R.string.music_direct_stalled))
                            }
                        }
                        return
                    }
                    val timeoutReason = when (val cause = error.cause) {
                        is StuckPlayerException -> "watchdog timeout (${cause.message})"
                        is ExoTimeoutException ->
                            "release timeout"
                                .takeIf { cause.timeoutOperation == ExoTimeoutException.TIMEOUT_OPERATION_RELEASE }
                        else -> null
                    }
                    if (timeoutReason != null) {
                        val playback = exo.playbackLooper.thread
                        val trace = Throwable(playback.name).apply { stackTrace = playback.stackTrace }
                        Log.w("VideoPlayer", "Playback thread at $timeoutReason (HDR mode $hdrMode, network=$network)", trace)
                    }
                    Log.e("VideoPlayer", "Media3 playback failed", error)
                    if (player === exo && (hdrMode != Settings.MEDIA3_HDR || deinterlace != DeinterlaceMode.OFF) &&
                        (
                            error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ||
                                error.errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED ||
                                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                            )
                    ) {
                        playerView?.post {
                            if (player !== exo) return@post
                            if (deinterlace != DeinterlaceMode.OFF) {
                                deinterlace = DeinterlaceMode.OFF
                                if (restartCurrentMediaItem(hdrMode)) return@post
                            }
                            val sdrMode = Settings.media3SdrFallback(hdrMode)
                            if (sdrMode != hdrMode && error.errorCode != PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) {
                                wideColorOutputFailed = true
                                if (restartCurrentMediaItem(sdrMode)) return@post
                            }
                            // Some devices cannot expose their HDR decoder output to OpenGL.
                            hdrToneMappingFailed = true
                            restartCurrentMediaItem(Settings.MEDIA3_HDR)
                        }
                    }
                }
            },
        )
        try {
            if (preservePlaybackSettings && previous != null) {
                exo.trackSelectionParameters = previous.trackSelectionParameters
            }
            applyPlaybackMode(exo, network)
            previous?.let { exo.playbackParameters = it.playbackParameters }
            exo.repeatMode = videoRepeatMode()
            val joined = mediaItem.joinedSource(sources, ::factory)
            if (joined == null) exo.setMediaItem(mediaItem, positionMs) else exo.setMediaSource(joined, positionMs)
            val frameRate = if (preservePlaybackSettings) previous?.videoFormat?.frameRate else null
            val effects = deinterlace.effects(frameRate ?: -1f, fieldOrder)
            if (hdrMode != Settings.MEDIA3_HDR || effects.isNotEmpty()) {
                // An empty effect list still enables the HDR shader graph.
                exo.setVideoEffects(effects)
            }
            releasePlayer(nextMode = hdrMode, keepTranscode = transcode)
            val plex = (source as? InternalVideoSource.WebDav)?.takeIf { ServerLocation.parse(it.remotePath)?.service == "p" }
            if (transcode == null) {
                originalPlexItem = mediaItem.takeIf { plex != null }
                activeQualityIndex = -1
            }
            plexAudioTranscode = transcode
            streamFactory = streams
            mediaControlSource = source
            player = exo
            if (playbackService != null && mediaControl != VideoMediaControl.OFF) updateScreenOffService(exo)
            playerUsesNetworkSource = network
            playerHdrMode = hdrMode
            playerAudioMode = audioOutputMode
            audioBoostProcessor = boost
            audioBoostDb = boostDb
            updatePlaybackOptionButtons()
            exo.playWhenReady = playWhenReady
            fun prepare() {
                attachVideoSurface(exo)
                if (plex == null || transcode != null || effectiveQualityRates().all { it == 0 }) {
                    exo.prepare()
                    return
                }
                qualityJob = playbackReads.launch {
                    val session = selectedPlexStream(plex)
                    if (player !== exo || isFinishing) return@launch
                    if (session != null) {
                        plexAudioTranscode = session
                        val hls = mediaItem.buildUpon().setUri(Uri.parse(session.url.toString())).setMimeType(MimeTypes.APPLICATION_M3U8).build()
                        exo.setMediaSource(factory(hlsSources(session)).createMediaSource(hls), exo.currentPosition)
                    }
                    exo.prepare()
                }
            }
            if (previous == null) {
                prepare()
            } else {
                // release() can return before the playback thread has released its
                // codec and video graph. Keep the SurfaceView detached until then.
                val main = Handler(exo.applicationLooper)
                Handler(exo.playbackLooper).post {
                    main.post prepare@{
                        if (player !== exo || isFinishing || isDestroyed) return@prepare
                        runCatching { prepare() }.onFailure {
                            Log.e("VideoPlayer", "Unable to prepare replacement player", it)
                            releasePlayer()
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            if (player === exo) {
                releasePlayer()
            } else {
                exo.release()
            }
            throw e
        }
    }

    private fun attachVideoSurface(exo: ExoPlayer) {
        applyVideoColorMode(playerHdrMode)
        if (resetVideoSurface) {
            // Renew the Surface after the old playback thread drains. The previous
            // producer may have locked it for CPU output or tagged it as Display P3.
            val surface = playerView?.videoSurfaceView as? SurfaceView
            val parent = surface?.parent as? ViewGroup
            if (surface != null && parent != null && surface.isAttachedToWindow) {
                val index = parent.indexOfChild(surface)
                parent.removeViewAt(index)
                parent.addView(surface, index)
            }
            resetVideoSurface = false
        }
        playerView?.player = exo
    }

    private fun applySystemOrientationForVideo(videoSize: VideoSize) {
        if (!rotateWithVideo || manualScreenRotation || isInPictureInPictureMode) return
        if (videoSize.width <= 0 || videoSize.height <= 0) return
        // Media3 applies rotation internally; width/height are already display size.
        val target = when {
            videoSize.width > videoSize.height -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            videoSize.height > videoSize.width -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        requestPlayerOrientation(target)
    }

    private fun requestPlayerOrientation(target: Int) {
        if (requestedOrientation == target) return
        // The framework orientation request can report disk writes through Binder.
        val oldPolicy = StrictMode.allowThreadDiskWrites()
        try {
            requestedOrientation = target
        } finally {
            StrictMode.setThreadPolicy(oldPolicy)
        }
    }

    private fun finishForServerError(status: Int) {
        Toast.makeText(this, getString(I18nR.string.video_server_http_error, status), Toast.LENGTH_LONG).show()
        finish()
    }

    private fun isCellularPlayback(): Boolean {
        val manager = getSystemService(android.net.ConnectivityManager::class.java)
        return manager?.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }

    private suspend fun selectedPlexStream(video: InternalVideoSource.WebDav): PlexAudioTranscode? {
        val prefs = effectiveQualityRates()
        var index = -1
        val session = try {
            withIOContext {
                val source = WebDavRepository.load(video.sourceId)?.let(com.hippo.ehviewer.webdav.MediaAccess::grant) ?: return@withIOContext null
                val cellular = isCellularPlayback()
                WebDavClient.preparePlexAudioTranscode(
                    source,
                    WebDavPasswordStore.get(video.sourceId),
                    video.remotePath,
                    audioStreamId = selectedPlexAudioStreamId,
                    subtitleStreamId = selectedPlexSubtitleStreamId,
                ) { local ->
                    index = if (cellular) {
                        2
                    } else if (local) {
                        0
                    } else {
                        1
                    }
                    PlexQuality.entries.firstOrNull { it.kbps == prefs[index] } ?: PlexQuality.Original
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        activeQualityIndex = index
        if (session == null && prefs.getOrNull(index) != 0) showPlayerToast("Plex quality unavailable · Playing original")
        return session
    }

    private fun tryPlexAudioFallback(exo: ExoPlayer, source: InternalVideoSource?, status: Int): Boolean {
        val video = source as? InternalVideoSource.WebDav ?: return false
        if (ServerLocation.parse(video.remotePath)?.service != "p") return false
        if (plexAudioFallback?.isActive == true) return true
        val original = exo.currentMediaItem ?: return false
        plexAudioFallback = playbackReads.launch {
            val session = try {
                withIOContext {
                    val catalog = WebDavRepository.load(video.sourceId)?.let(com.hippo.ehviewer.webdav.MediaAccess::grant) ?: return@withIOContext null
                    WebDavClient.preparePlexAudioTranscode(catalog, WebDavPasswordStore.get(video.sourceId), video.remotePath)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (player !== exo || isFinishing || changingItem) {
                session?.stop()
                return@launch
            }
            if (session == null) {
                finishForServerError(status)
                return@launch
            }
            val item = original.buildUpon().setUri(Uri.parse(session.url.toString())).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            try {
                startMediaItem(
                    item,
                    network = true,
                    playWhenReady = exo.playWhenReady,
                    hdrMode = playerHdrMode,
                    positionMs = exo.currentPosition,
                    preservePlaybackSettings = true,
                    transcode = session,
                )
            } catch (_: Exception) {
                session.stop()
                finishForServerError(status)
            }
        }
        return true
    }

    private fun currentSource(): InternalVideoSource? = InternalVideoPlaylistRegistry.get(playlistSessionId)?.items?.getOrNull(playlistIndex)

    private var plexPosterJob: Job? = null

    private fun armResume(source: InternalVideoSource?) {
        plexPosterJob?.cancel()
        plexPosterJob = null
        chapterJob?.cancel()
        chapterJob = null
        loadChapters(null)
        val gid = source?.progressGid() ?: return
        val disc = InternalVideoPlaylistRegistry.get(playlistSessionId)?.disc
        val key = disc?.progressKey(source, playlistIndex)
        val member = disc?.member(playlistIndex)
        discProgressKey = key
        progressGid = gid
        pendingResumeGid = gid
        seasonTrackFolder = null
        plexSeasonPath = null
        readProgressJob = playbackReads.launch {
            val saved = try {
                val folder = InternalVideoPlaylistRegistry.get(playlistSessionId)?.plexSeason?.folder
                    ?: (source as? InternalVideoSource.WebDav)?.let { resolveTrackSeason(it) }
                if (progressGid == gid) {
                    seasonTrackFolder = folder
                    plexSeasonPath = folder?.remotePath
                }
                val seasonGid = folder?.progressGid()
                val local = progressIo.withLock {
                    val episode = member?.load(gid) ?: EhDB.getVideoProgress(gid)?.forTitle(key)
                    val season = seasonGid?.let { EhDB.getVideoProgress(it) }
                    if (season == null) {
                        episode
                    } else {
                        ProgressInfo(
                            gid,
                            episode?.page ?: 0,
                            episode?.audioTrack ?: season.audioTrack,
                            episode?.subtitleTrack ?: season.subtitleTrack,
                        )
                    }
                }
                val offset = if (mediaSyncEnabled && source is InternalVideoSource.WebDav) {
                    try {
                        kotlinx.coroutines.withTimeoutOrNull(3500) { source.serverResume() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                if (offset != null) {
                    ProgressInfo(gid, offset, local?.audioTrack, local?.subtitleTrack)
                } else {
                    local ?: (source as? InternalVideoSource.WebDav)
                        ?.takeIf { it.remotePath.startsWith("$PLEX_CONTINUE_WATCHING/") }
                        ?.let { video ->
                            val catalog = WebDavRepository.load(video.sourceId)?.let(com.hippo.ehviewer.webdav.MediaAccess::grant) ?: return@let null
                            val offset = remoteCatalog.plexResumePosition(catalog, WebDavPasswordStore.get(video.sourceId), video.remotePath)
                            ProgressInfo(gid, offset)
                        }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("VideoPlayer", "Unable to read video progress", e)
                null
            }
            resumeProgress = saved ?: ProgressInfo(gid, 0)
            tryResume()
        }
    }

    private fun tryResume() {
        val exo = player ?: return
        val saved = resumeProgress
        if (exo.playbackState != Player.STATE_READY || (pendingResumeGid != 0L && pendingResumeGid != saved?.gid)) return
        if (pendingTrackDefaults) {
            pendingTrackDefaults = false
            savedSubtitleTrack = saved?.subtitleTrack
            val parameters = exo.trackSelectionParameters.buildUpon()
            if (C.TRACK_TYPE_AUDIO !in exo.trackSelectionParameters.disabledTrackTypes &&
                C.TRACK_TYPE_AUDIO !in manualTrackChoicesBeforeRestore &&
                !parameters.restoreSiblingTrack(exo, C.TRACK_TYPE_AUDIO, siblingAudioChoice)
            ) {
                parameters.restoreVideoTrack(exo, C.TRACK_TYPE_AUDIO, saved?.audioTrack)
            }
            if (C.TRACK_TYPE_TEXT !in manualTrackChoicesBeforeRestore) {
                subtitleChoiceFromHistory = when {
                    parameters.restoreSiblingTrack(exo, C.TRACK_TYPE_TEXT, siblingSubtitleChoice) -> siblingSubtitleFromHistory
                    parameters.restoreVideoTrack(exo, C.TRACK_TYPE_TEXT, saved?.subtitleTrack) -> false
                    else -> parameters.applyVideoSubtitleDefault(exo, subtitleHistory)
                }
            }
            siblingAudioChoice = null
            siblingSubtitleChoice = null
            exo.trackSelectionParameters = parameters.build()
        }
        if (saved == null) {
            manualTrackChoicesBeforeRestore.clear()
            return
        }
        resumeProgress = null

        val duration = exo.duration
        val mode = Settings.media3PlaybackResume.value
        if (shouldResumeVideo(mode, duration) &&
            saved.page.toLong() in 1_000L until (duration - RESUME_END_MARGIN_MS)
        ) {
            exo.seekTo(saved.page.toLong())
        }
        pendingResumeGid = 0L
        if (manualTrackChoicesBeforeRestore.isNotEmpty()) savePlaybackProgress()
        manualTrackChoicesBeforeRestore.clear()
        if (!screenTimerExpired && (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || isInPictureInPictureMode || playingWithScreenOff)) {
            exo.playWhenReady = true
        }
    }

    private suspend fun resolveTrackSeason(episode: InternalVideoSource.WebDav): InternalVideoSource.WebDav? {
        val location = com.hippo.ehviewer.library.ServerLocation.parse(episode.remotePath)
        if (location?.service !in setOf("p", "j", "e")) return null
        return try {
            kotlinx.coroutines.withTimeoutOrNull(1500) {
                val source = WebDavRepository.load(episode.sourceId)?.let(com.hippo.ehviewer.webdav.MediaAccess::grant) ?: return@withTimeoutOrNull null
                val password = WebDavPasswordStore.get(episode.sourceId)
                remoteCatalog.seasonPathForEpisode(source, password, episode.remotePath)?.let { episode.copy(remotePath = it) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun markPlexEpisodePlaying() {
        val season = InternalVideoPlaylistRegistry.get(playlistSessionId)?.plexSeason
        val folder = season?.folder ?: seasonTrackFolder ?: return
        val episode = currentSource() as? InternalVideoSource.WebDav ?: return
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withNonCancellableContext {
                progressIo.withLock {
                    runCatching { markSeasonPlaying(folder, episode, season?.title) }
                        .onFailure { Log.w("VideoPlayer", "Unable to save Plex season", it) }
                }
            }
        }
    }

    private fun scheduleProgressSave() {
        val view = playerView ?: return
        view.removeCallbacks(progressSaveRunnable)
        view.postDelayed(progressSaveRunnable, PROGRESS_SAVE_INTERVAL_MS)
    }

    private fun savePlaybackProgress() {
        val gid = progressGid
        val key = discProgressKey
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId)
        val disc = session?.disc
        if (gid == 0L || pendingResumeGid == gid) return
        val member = disc?.member(playlistIndex)
        val exo = player ?: return
        if (exo.isScrubbingModeEnabled || exo.currentTracks.isEmpty) return
        val progress = ProgressInfo(
            gid,
            storedPositionMs(exo),
            videoTrackKey(exo, C.TRACK_TYPE_AUDIO),
            if (subtitleChoiceFromHistory) savedSubtitleTrack else videoTrackKey(exo, C.TRACK_TYPE_TEXT),
        )
        val source = currentSource()
        val seasonFolder = seasonTrackFolder
        lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withNonCancellableContext {
                progressIo.withLock {
                    runCatching {
                        if (seasonFolder != null) EhDB.saveSeasonTracks(seasonFolder, progress)
                        if (source != null && session?.plexSeason != null) {
                            DiscMember(source, null).save(progress)
                            return@runCatching
                        }
                        if (source != null && EhDB.loadGalleryInfo(gid) == null) {
                            OpenFileExternally.recordVideoPlaybackHistory(source, disc?.folderBundle == true)
                        }
                        val row = if (disc != null) progress.mergeTitle(key, EhDB.getVideoProgress(gid)) else progress
                        EhDB.putVideoProgress(row)
                        member?.save(progress)
                    }.onFailure { Log.w("VideoPlayer", "Unable to save video progress", it) }
                }
            }
        }
    }

    private fun storedPositionMs(exo: Player): Int {
        val position = exo.currentPosition
        if (position < 1_000L) return 0
        val duration = exo.duration
        if (duration > 0L && duration != C.TIME_UNSET && position >= duration - RESUME_END_MARGIN_MS) {
            return 0
        }
        return position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun enterPip(): Boolean {
        if (isInPictureInPictureMode) return true
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        val params = pipParams(autoEnter = false) ?: return false
        infoVisible.value = false
        return runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
    }

    /** Home leaves a playing video in the system PiP window. Paused playback does not. */
    private fun updatePipParams() {
        val params = pipParams(autoEnter = !grabbingFrame && player?.isPlaying == true) ?: return
        runCatching { setPictureInPictureParams(params) }
    }

    private fun pipParams(autoEnter: Boolean): PictureInPictureParams? {
        val fraction = pipAspectFraction(
            lastVideoSize.width,
            lastVideoSize.height,
            lastVideoSize.pixelWidthHeightRatio,
        )
        val items = InternalVideoPlaylistRegistry.get(playlistSessionId)?.items.orEmpty()
        val builder = PictureInPictureParams.Builder()
            .setAutoEnterEnabled(autoEnter)
            .setActions(
                buildList {
                    if (player != null) {
                        if (items.size > 1) add(pipPlaylistAction(-1, items))
                        pipPlayPauseAction()?.let(::add)
                        if (items.size > 1) add(pipPlaylistAction(1, items))
                    }
                },
            )
        if (fraction != null) {
            builder.setAspectRatio(Rational(fraction.first, fraction.second))
        }
        val view = playerView
        if (view != null) {
            val rect = Rect()
            if (view.getGlobalVisibleRect(rect) && !rect.isEmpty) builder.setSourceRectHint(rect)
        }
        return runCatching { builder.build() }.getOrNull()
    }

    private fun registerPipControl() {
        if (pipControlRegistered) return
        ContextCompat.registerReceiver(
            this,
            pipControlReceiver,
            IntentFilter().apply {
                addAction(ACTION_PIP_PREVIOUS)
                addAction(ACTION_PIP_PLAY_PAUSE)
                addAction(ACTION_PIP_NEXT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        pipControlRegistered = true
    }

    private fun unregisterPipControl() {
        if (!pipControlRegistered) return
        unregisterReceiver(pipControlReceiver)
        pipControlRegistered = false
    }

    /** Play/pause on the system PiP window. The icon follows [player]. */
    private fun pipPlayPauseAction(): RemoteAction? {
        val exo = player ?: return null
        val playing = exo.isPlaying
        val title = getString(
            if (playing) {
                androidx.media3.ui.R.string.exo_controls_pause_description
            } else {
                androidx.media3.ui.R.string.exo_controls_play_description
            },
        )
        val icon = Icon.createWithResource(
            this,
            if (playing) {
                R.drawable.ic_video_pause
            } else {
                R.drawable.ic_video_play
            },
        )
        val pending = PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return RemoteAction(icon, title, title, pending)
    }

    private fun pipPlaylistAction(delta: Int, items: List<InternalVideoSource>): RemoteAction {
        val previous = delta < 0
        val title = getString(if (previous) androidx.media3.ui.R.string.exo_controls_previous_description else androidx.media3.ui.R.string.exo_controls_next_description)
        val icon = Icon.createWithResource(this, if (previous) R.drawable.ic_video_previous else R.drawable.ic_video_next)
        val intent = Intent(if (previous) ACTION_PIP_PREVIOUS else ACTION_PIP_NEXT).setPackage(packageName)
        val pending = PendingIntent.getBroadcast(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return RemoteAction(icon, title, title, pending).apply {
            isEnabled = !changingItem && adjacentPlaylistIndex(items, delta) != null
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideSystemBars()
        if (player != null) applyVideoColorMode(playerHdrMode, force = true)
        playerView?.requestLayout()
    }

    private fun releasePlayer(nextMode: Int? = null, keepTranscode: PlexAudioTranscode? = null) {
        val previous = player
        qualityJob?.cancel()
        qualityJob = null
        PlaybackFocus.cancel(previous)
        player = null
        playbackStarted = false
        if (nextMode == null) updateScreenOffService(null)
        val leavingWideColor = playerHdrMode != Settings.media3SdrFallback(playerHdrMode) &&
            (nextMode == null || nextMode == Settings.media3SdrFallback(nextMode))
        if (ffmpegVideo || leavingWideColor) resetVideoSurface = true
        if (nextMode == null) {
            setReaderColorMode(hdr = false, wideColor = false)
        }
        ffmpegVideo = false
        renderedVideo = false
        runCatching { previous?.release() }
            .onFailure { Log.e("VideoPlayer", "Unable to release player", it) }
        playerView?.player = null
        playerUsesNetworkSource = null
        audioBoostProcessor = null
        if (plexAudioTranscode !== keepTranscode) {
            plexAudioTranscode?.stop()
            plexAudioTranscode = null
        }
    }

    private fun updatePlaylistButtons() {
        val session = InternalVideoPlaylistRegistry.get(playlistSessionId)
        val items = session?.items.orEmpty()
        val position = player?.currentPosition ?: 0L
        val previousEnabled = !changingItem && (chapters.adjacentChapter(position, -1) != null || adjacentPlaylistIndex(items, -1) != null)
        val nextEnabled = !changingItem && (chapters.adjacentChapter(position, 1) != null || adjacentPlaylistIndex(items, 1) != null)
        findViewById<ImageButton>(R.id.video_previous).setEnabledAppearance(previousEnabled)
        findViewById<ImageButton>(R.id.video_next).setEnabledAppearance(nextEnabled)
        findViewById<ImageButton>(R.id.video_history).setEnabledAppearance(!externalOpen && !changingItem)
        updateScreenOffService(player)
        val playlistEnabled = !externalOpen && !changingItem && session?.discoverSiblings == false
        findViewById<ImageButton>(R.id.video_playlist).setEnabledAppearance(playlistEnabled)
        updatePipParams()
    }

    private fun ImageButton.setEnabledAppearance(value: Boolean) {
        isEnabled = value
        alpha = if (value) 1f else 0.35f
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        internal const val EXTRA_DISC_CLIP = "discClip"
        const val EXTRA_STREAM_TOKEN = "stream_token"
        const val EXTRA_SUBTITLE_TOKENS = "subtitle_tokens"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PLAYLIST_SESSION = "playlist_session"
        const val EXTRA_PLAYLIST_INDEX = "playlist_index"

        private val progressIo = Mutex()
        private var sessionPlexQuality: PlexQuality? = null
        private val sessionAudioBoostByFolder = mutableMapOf<String, Int>()

        private const val CONTROLLER_TIMEOUT_MS = 2_800
        private const val PROGRESS_SAVE_INTERVAL_MS = 5_000L
        private const val RESUME_END_MARGIN_MS = 3_000L
        private const val ACTION_PIP_PLAY_PAUSE = "com.hippo.ehviewer.action.PIP_PLAY_PAUSE"
        private const val ACTION_PIP_PREVIOUS = "com.hippo.ehviewer.action.PIP_PREVIOUS"
        private const val ACTION_PIP_NEXT = "com.hippo.ehviewer.action.PIP_NEXT"
        private val MEDIA3_SUBTITLE_MIMES = setOf(
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_SSA,
            MimeTypes.TEXT_VTT,
            MimeTypes.APPLICATION_TTML,
        )

        fun intent(
            context: Context,
            uri: Uri,
            title: String,
            mimeType: String,
            streamToken: String,
            playlistSessionId: String? = null,
            playlistIndex: Int = 0,
            subtitleTokens: List<String> = emptyList(),
        ): Intent = Intent(context, VideoPlayerActivity::class.java).apply {
            setDataAndType(uri, mimeType)
            putExtra(EXTRA_STREAM_TOKEN, streamToken)
            putExtra(EXTRA_TITLE, title)
            if (subtitleTokens.isNotEmpty()) {
                putExtra(EXTRA_SUBTITLE_TOKENS, subtitleTokens.toTypedArray())
            }
            if (playlistSessionId != null) {
                putExtra(EXTRA_PLAYLIST_SESSION, playlistSessionId)
                putExtra(EXTRA_PLAYLIST_INDEX, playlistIndex)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

/**
 * Android rejects a PiP aspect outside about 1:2.39 … 2.39:1.
 * Returns numerator to 10_000, or null when the video size is unknown.
 */
internal fun pipAspectFraction(width: Int, height: Int, pixelWidthHeightRatio: Float): Pair<Int, Int>? {
    if (width <= 0 || height <= 0) return null
    val raw = width * pixelWidthHeightRatio / height.toFloat()
    if (!raw.isFinite() || raw <= 0f) return null
    val clamped = raw.coerceIn(PIP_ASPECT_MIN, PIP_ASPECT_MAX)
    return (clamped * 10_000f).toInt().coerceAtLeast(1) to 10_000
}

/** Inside the platform limit so [android.util.Rational] is accepted. */
internal const val PIP_ASPECT_MIN = 0.42f

/** Inside the platform limit so [android.util.Rational] is accepted. */
internal const val PIP_ASPECT_MAX = 2.38f

/** Rewind / forward step from the video length. */
internal fun skipStepMs(durationMs: Long): Long = when {
    durationMs in 1L until 60_000L -> 3_000L
    durationMs in 60_000L..10 * 60_000L -> 5_000L
    else -> 10_000L
}
