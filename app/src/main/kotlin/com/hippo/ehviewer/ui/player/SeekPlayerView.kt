package com.hippo.ehviewer.ui.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.CaptioningManager
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import androidx.window.core.layout.WindowSizeClass.Companion.WIDTH_DP_MEDIUM_LOWER_BOUND
import com.ehviewer.core.i18n.R as I18nR
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings as AppSettings
import com.hippo.ehviewer.ui.theme.resolveEhColorScheme
import java.text.NumberFormat
import java.util.Formatter
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Stock [PlayerView] plus surface gestures: tap toggles chrome, double-tap closes the player,
 * horizontal drag seeks (with more travel in landscape and on long videos). Touches on the
 * visible bottom bar go to Media3.
 *
 * Media3's built-in chrome animation slides the bottom bar; we disable it and fade alpha
 * instead. Auto-hide is also owned here so the fade path is used (Media3's timeout would
 * snap visibility off when its animation is disabled).
 */
@UnstableApi
class SeekPlayerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : PlayerView(context, attrs, defStyleAttr) {
    /** Double-tap on the video. The activity finishes so playback and the window both go away. */
    var onClosePlayer: (() -> Unit)? = null

    /** Vertical swipe: +1 next (up), -1 previous (down). */
    var onPlaylistScroll: ((Int) -> Unit)? = null

    /** Shorts-style swipe between playlist items. Horizontal scrub stays available. */
    var playlistSwipeMinutes = 0
    var swapLevelGestures = true

    private var videoAspectRatio = 0f
    private val contentFrame: AspectRatioFrameLayout?
        get() = findViewById(androidx.media3.ui.R.id.exo_content_frame)

    /** Landscape ratio to apply, or zero to use the video's display ratio. */
    var preferredAspectRatio = 0f
        set(value) {
            if (field == value) return
            field = value
            onContentAspectRatioChanged(contentFrame, videoAspectRatio)
        }

    override fun onContentAspectRatioChanged(contentFrame: AspectRatioFrameLayout?, aspectRatio: Float) {
        videoAspectRatio = aspectRatio
        val preferred = preferredAspectRatio
        val target = when {
            preferred == 0f || aspectRatio <= 0f -> aspectRatio
            aspectRatio < 1f -> 1f / preferred
            else -> preferred
        }
        super.onContentAspectRatioChanged(contentFrame, target)
    }
    private val isTablet: Boolean
        get() = resources.configuration.smallestScreenWidthDp >= WIDTH_DP_MEDIUM_LOWER_BOUND

    internal var onTrackSelectionChanged: ((type: Int, subtitleLanguage: String?) -> Unit)? = null
    internal var customTrackMenu: ((trackType: Int) -> TrackMenu?)? = null
    internal var levelAdjustment: ((VideoLevelControl) -> VideoLevelAdjustment)? = null
    internal var onPlayerMessage: ((String) -> Unit)? = null
    internal var onTwoFingerTap: (() -> Unit)? = null
    internal var onVideoPinch: ((fillScreen: Boolean) -> Unit)? = null
    internal var onTwoFingerSwipe: ((up: Boolean) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val edgeGuardPx = 32f * resources.displayMetrics.density
    private val verticalEdgeGuardPx = 56f * resources.displayMetrics.density
    private val scrubStartPx = maxOf(touchSlop * 3f, edgeGuardPx)
    private var downX = 0f
    private var downY = 0f
    private var seekStartMs = 0L
    private var seeking = false
    private var scrollingNext = false
    private var lastSeekMs = C.TIME_UNSET
    private var previewPlayer: ExoPlayer? = null
    private var previousSeekParameters: SeekParameters? = null
    private var controllerGesture = false
    private var shownOnThisTap = false
    private var canStartDrag = false
    private var multiTouch = false
    private var twoFingerGesture: TwoFingerGesture? = null
    private var twoFingerAction: TwoFingerAction? = null

    private var controlMenu: PopupWindow? = null
    private var levelMenuRefresh: ((Int, Int?) -> Unit)? = null
    private var speedMenuRefresh: ((Float) -> Unit)? = null
    private var levelDrag: LevelDrag? = null
    private var fadingLevelPanel: View? = null
    private val captions = context.getSystemService(CaptioningManager::class.java)
    private val captionListener = object : CaptioningManager.CaptioningChangeListener() {
        override fun onEnabledChanged(enabled: Boolean) = updateCaptionStyle()
        override fun onFontScaleChanged(fontScale: Float) = updateCaptionStyle()
        override fun onUserStyleChanged(userStyle: CaptioningManager.CaptionStyle) = updateCaptionStyle()
    }

    /** Caller-facing auto-hide timeout; Media3's own timer is kept at 0 (see [setControllerShowTimeoutMs]). */
    private var autoHideTimeoutMs = 0
    private var hiding = false
    private var showingSeekRowOnly = false
    private val seekClockBuffer = StringBuilder()
    private val seekClockFormatter = Formatter(seekClockBuffer)

    private val autoHideRunnable = Runnable {
        if (isControllerFullyVisible && !hiding) {
            hideController()
        }
    }

    private val playbackListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            onPlaybackUiChanged()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            onPlaybackUiChanged()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            speedMenuRefresh?.invoke(playbackParameters.speed)
        }

        override fun onTracksChanged(tracks: Tracks) {
            updateSubtitleButton()
            updateAudioTrackButton()
            post { updateAudioTrackButton() }
        }

        override fun onCues(cueGroup: CueGroup) {
            val prepared = prepareSubtitleCues(cueGroup.cues)
            if (prepared !== cueGroup.cues) {
                subtitleView?.setCues(prepared)
            }
        }
    }

    init {
        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { positionSpeedBadge() })
        // Media3's default chrome animation slides the bottom bar. Fade instead.
        setControllerAnimationEnabled(false)
        findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)?.setProgressUpdateListener { _, _ ->
            if (seeking && lastSeekMs != C.TIME_UNSET) updateSeekClock()
        }
        // Exact mode restores normal seeking before PlayerControlView commits the target.
        scrubTimeBar?.beforeRelease = {
            if (!AppSettings.media3FastSeeking.value) endSeekPreview()
        }
        // Fast mode keeps CLOSEST_SYNC until after PlayerControlView commits the target.
        scrubTimeBar?.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                beginSeekPreview()
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                previewSeek(position)
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                endSeekPreview()
                hideScrubChrome()
            }
        })
        // Stock layout lifts exo_progress by exo_styled_progress_margin_bottom (52dp) so it
        // clears a separate bottom bar. That margin is reapplied on controller width changes.
        // Our clocks sit beside the bar, so a non-zero margin stretches the row.
        findViewById<View>(androidx.media3.ui.R.id.exo_progress)?.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return@addOnLayoutChangeListener
            if (lp.bottomMargin != 0) {
                lp.bottomMargin = 0
                v.layoutParams = lp
            }
        }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutSubtitles() }
        findViewById<View>(androidx.media3.ui.R.id.exo_audio_track)?.setOnClickListener {
            showTrackMenu(it, C.TRACK_TYPE_AUDIO)
        }
        findViewById<View>(R.id.video_subtitle)?.setOnClickListener {
            showTrackMenu(it, C.TRACK_TYPE_TEXT)
        }
        subtitleView?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutSubtitles() }
    }

    private fun layoutSubtitles() {
        val subtitles = subtitleView ?: return
        if (subtitles.width <= 0 || subtitles.height <= 0 || width <= 0 || height <= 0) return
        // The content frame can extend past the screen in crop mode. Keep captions in the visible part.
        val hiddenWidth = (subtitles.width - width).coerceAtLeast(0)
        val hiddenHeight = (subtitles.height - height).coerceAtLeast(0)
        subtitles.setPadding(hiddenWidth / 2, hiddenHeight / 2, (hiddenWidth + 1) / 2, (hiddenHeight + 1) / 2)
        val scale = if (captions?.isEnabled == true) captions.fontScale else 1f
        val textSizePx = minOf(
            (subtitles.width - hiddenWidth) * 0.042f,
            (subtitles.height - hiddenHeight) * 0.075f,
            24f * resources.displayMetrics.density,
        )
        subtitles.setFixedTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx * scale)
    }

    private fun updateCaptionStyle() {
        subtitleView?.apply {
            if (captions?.isEnabled == true) {
                setUserDefaultStyle()
            } else {
                // Media3's default adds a black box even to styled ASS cues.
                setStyle(embeddedCaptionStyle)
            }
        }
        layoutSubtitles()
    }

    private val controllerView: View?
        get() = findViewById(androidx.media3.ui.R.id.exo_controller)

    /**
     * Store the desired auto-hide timeout but leave Media3 at 0 ms so its layout manager
     * never snap-hides. We schedule [autoHideRunnable] ourselves and fade via [hideController].
     */
    override fun setControllerShowTimeoutMs(controllerShowTimeoutMs: Int) {
        autoHideTimeoutMs = controllerShowTimeoutMs
        super.setControllerShowTimeoutMs(0)
        if (isControllerFullyVisible) {
            scheduleAutoHide()
        }
    }

    override fun getControllerShowTimeoutMs(): Int = autoHideTimeoutMs

    override fun setPlayer(player: Player?) {
        val previous = getPlayer()
        if (previous !== player && heldSpeed == null) cancelSurfaceDrag()
        previous?.removeListener(playbackListener)
        super.setPlayer(player)
        if (player != null && player.isCommandAvailable(Player.COMMAND_GET_TEXT)) {
            val current = player.currentCues.cues
            val prepared = prepareSubtitleCues(current)
            if (prepared !== current) {
                subtitleView?.setCues(prepared)
            }
        }
        player?.addListener(playbackListener)
        onPlaybackUiChanged()
        updateSubtitleButton()
        updateAudioTrackButton()
        post { updateAudioTrackButton() }
    }

    private fun updateAudioTrackButton() {
        val button = findViewById<View>(androidx.media3.ui.R.id.exo_audio_track) ?: return
        val enabled = player?.currentTracks?.isTypeSupported(C.TRACK_TYPE_AUDIO) == true
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.35f
    }

    internal fun updateSubtitleButton() {
        val button = findViewById<ImageButton>(R.id.video_subtitle) ?: return
        val current = player
        val enabled = current != null && C.TRACK_TYPE_TEXT !in current.trackSelectionParameters.disabledTrackTypes &&
            current.currentTracks.isTypeSelected(C.TRACK_TYPE_TEXT)
        button.setImageResource(
            if (enabled) {
                androidx.media3.ui.R.drawable.exo_styled_controls_subtitle_on
            } else {
                androidx.media3.ui.R.drawable.exo_styled_controls_subtitle_off
            },
        )
        button.stateDescription = context.getString(
            if (enabled) {
                androidx.media3.ui.R.string.exo_controls_cc_enabled_description
            } else {
                androidx.media3.ui.R.string.exo_controls_cc_disabled_description
            },
        )
    }

    internal fun openCaptionPreferences() {
        try {
            context.startActivity(Intent(Settings.ACTION_CAPTIONING_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            onPlayerMessage?.invoke(context.getString(I18nR.string.browse_action_not_supported))
        }
    }

    internal class TrackMenu(val labels: List<String>, val selected: Int, val action: String?, val select: (Int) -> Unit)

    internal fun showTrackMenu(anchor: View, trackType: Int) {
        val menu = trackMenu(trackType) ?: return
        showControlMenu(anchor, menu.labels, menu.selected, menu.action, spacedRows = true, wrapText = true, onSelection = menu.select)
    }

    internal fun trackMenu(trackType: Int): TrackMenu? {
        customTrackMenu?.invoke(trackType)?.let { return it }
        val isSubtitle = trackType == C.TRACK_TYPE_TEXT
        val captionPreferences = if (isSubtitle) context.getString(R.string.video_caption_preferences) else null
        val current = player
        if (current == null || !current.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)) {
            return captionPreferences?.let { TrackMenu(listOf(it), -1, null) { openCaptionPreferences() } }
        }
        val nameProvider = DefaultTrackNameProvider(resources)
        val mediaItem = current.currentMediaItem
        val labels = mutableListOf(
            context.getString(
                if (isSubtitle) androidx.media3.ui.R.string.exo_track_selection_none else I18nR.string.video_audio_auto,
            ),
        )
        val overrides = mutableListOf<TrackSelectionOverride>()
        val trackTypeDisabled = trackType in current.trackSelectionParameters.disabledTrackTypes
        var selected = 0
        for (group in current.currentTracks.groups) {
            if (group.type != trackType) continue
            for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val format = group.getTrackFormat(index)
                val codec = if (isSubtitle) null else audioCodecLabel(format)
                val name = if (isSubtitle) {
                    format.label?.takeIf { it.isNotBlank() } ?: nameProvider.getTrackName(format)
                } else {
                    nameProvider.getTrackName(format)
                }
                labels += name + (codec?.let { " ($it)" } ?: "")
                overrides += TrackSelectionOverride(group.mediaTrackGroup, index)
                if (!trackTypeDisabled && group.isTrackSelected(index) &&
                    (isSubtitle || current.trackSelectionParameters.overrides.containsKey(group.mediaTrackGroup))
                ) {
                    selected = labels.lastIndex
                }
            }
        }
        val audioOff = if (isSubtitle) -1 else labels.size
        if (!isSubtitle) {
            labels += context.getString(I18nR.string.pref_keep_screen_on_off)
            if (trackTypeDisabled) selected = audioOff
        }
        return TrackMenu(labels, selected, captionPreferences) { choice ->
            if (choice == labels.size) {
                openCaptionPreferences()
            } else if (player === current && current.currentMediaItem == mediaItem) {
                val parameters = current.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(trackType)
                val override = overrides.getOrNull(choice - 1)
                if (override != null) {
                    parameters.selectVideoTrack(override)
                } else if (isSubtitle) {
                    parameters.hideVideoSubtitles()
                } else {
                    parameters.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, choice == audioOff)
                }
                current.trackSelectionParameters = parameters.build()
                if (isSubtitle) updateSubtitleButton()
                val subtitleLanguage = when {
                    !isSubtitle -> null
                    override == null -> NO_VIDEO_SUBTITLES
                    else -> current.subtitleLanguage(override.mediaTrackGroup.getFormat(override.trackIndices.single()))
                }
                onTrackSelectionChanged?.invoke(trackType, subtitleLanguage)
            }
        }
    }

    private fun audioCodecLabel(format: Format): String? = when (format.sampleMimeType) {
        MimeTypes.AUDIO_DTS_HD -> when (format.codecs) {
            "dtsl" -> "DTS-HD MA"
            "dtsh" -> "DTS-HD HRA"
            else -> "DTS-HD"
        }
        "audio/x-lv-pcm_bluray" -> "LPCM"
        MimeTypes.AUDIO_DTS_UHD_P2 -> "DTS:X"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
        MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Atmos"
        MimeTypes.AUDIO_E_AC3 -> "E-AC-3"
        MimeTypes.AUDIO_AC3 -> "AC-3"
        MimeTypes.AUDIO_TRUEHD -> "TrueHD"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_AAC, "audio/x-lv-aac" -> "AAC"
        "audio/x-lv-cook" -> "Cook"
        else -> format.codecs?.takeIf { it.isNotBlank() }
            ?: format.sampleMimeType?.substringAfter('/')?.takeIf { it.isNotBlank() }
    }

    override fun showController() {
        restoreFullChrome()
        showChromeWithFade()
    }

    private fun showChromeWithFade() {
        hiding = false
        removeCallbacks(autoHideRunnable)
        val bar = controllerView
        bar?.animate()?.cancel()
        val alreadyShown = bar != null && bar.visibility == VISIBLE && bar.alpha >= 0.99f
        if (alreadyShown) {
            super.showController()
            scheduleAutoHide()
            return
        }
        bar?.alpha = 0f
        super.showController()
        bar?.animate()?.alpha(1f)?.setDuration(FADE_MS)?.start()
        scheduleAutoHide()
    }

    override fun hideController() {
        removeCallbacks(autoHideRunnable)
        val bar = controllerView
        if (bar == null || bar.visibility != VISIBLE || hiding) {
            hiding = false
            super.hideController()
            restoreFullChrome()
            return
        }
        hiding = true
        bar.animate().cancel()
        bar.animate()
            .alpha(0f)
            .setDuration(if (showingSeekRowOnly) LEVEL_OVERLAY_FADE_MS else FADE_MS)
            .withEndAction {
                hiding = false
                super.hideController()
                restoreFullChrome()
                // Reset so the next show starts from a clean fully-opaque controller.
                bar.alpha = 1f
            }
            .start()
    }

    private fun scheduleAutoHide() {
        removeCallbacks(autoHideRunnable)
        if (controlMenu != null || levelDrag != null || seeking || previewPlayer != null || multiTouch ||
            showingSeekRowOnly || autoHideTimeoutMs <= 0 || hiding
        ) {
            return
        }
        if (!shouldAutoHide()) return
        postDelayed(autoHideRunnable, autoHideTimeoutMs.toLong())
    }

    private fun showSeekRow() {
        if (isControllerFullyVisible && !hiding) return
        val buttons = findViewById<View>(R.id.video_controls_buttons) ?: return
        showingSeekRowOnly = true
        buttons.visibility = GONE
        showChromeWithFade()
    }

    private fun restoreFullChrome() {
        if (!showingSeekRowOnly) return
        showingSeekRowOnly = false
        findViewById<View>(R.id.video_controls_buttons)?.visibility = VISIBLE
    }

    private fun hideScrubChrome() {
        if (showingSeekRowOnly) {
            hideController()
        } else if (isControllerFullyVisible) {
            scheduleAutoHide()
        }
    }

    private fun updateSeekClock() {
        findViewById<TextView>(androidx.media3.ui.R.id.exo_position)?.text =
            Util.getStringForTime(seekClockBuffer, seekClockFormatter, lastSeekMs)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Set visibility before the control groups measure their children for this orientation.
        layoutControls(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    var showLibraryControls = true
        set(value) {
            field = value
            requestLayout()
        }

    private fun layoutControls(playerWidth: Int, playerHeight: Int) {
        val row = findViewById<View>(R.id.video_controls_buttons) ?: return
        val more = findViewById<View>(R.id.video_more) ?: return
        val transport = findViewById<ViewGroup>(R.id.video_transport) ?: return
        val available = playerWidth - paddingLeft - paddingRight - row.paddingLeft - row.paddingRight
        if (available <= 0) return
        val actionWidth = resources.getDimensionPixelSize(R.dimen.video_action_size)
        val playWidth = findViewById<View>(androidx.media3.ui.R.id.exo_play_pause).layoutParams.width
        val portrait = playerWidth < playerHeight
        val phonePortrait = portrait && !isTablet
        val plan = videoControlLayout(available, actionWidth, playWidth, phonePortrait, isTablet && !portrait)

        fun button(id: Int, visible: Boolean) {
            findViewById<View>(id).visibility = if (visible) VISIBLE else GONE
        }
        button(R.id.video_rewind, plan.steps)
        button(R.id.video_forward, plan.steps)
        button(R.id.video_portrait_info, phonePortrait)
        button(R.id.video_frame_grab, !phonePortrait)
        button(R.id.video_subtitle, plan.slots >= 3)
        button(androidx.media3.ui.R.id.exo_audio_track, plan.slots >= 3)
        button(R.id.video_audio_output, plan.slots >= 4)
        button(R.id.video_info, !phonePortrait && plan.slots >= 5)
        button(R.id.video_audio_boost, plan.slots >= 6)
        button(R.id.video_hdr, plan.slots >= 6)
        button(R.id.video_playlist, showLibraryControls && plan.slots >= 4)
        button(R.id.video_history, showLibraryControls && plan.slots >= 5)
        button(R.id.video_fit, plan.slots >= 6)
        more.visibility = if (plan.slots < 6) VISIBLE else GONE

        // Both groups have the same budget so the transport stays centered even without PiP.
        for (id in intArrayOf(R.id.video_track_buttons, R.id.video_extra_buttons)) {
            val group = findViewById<ViewGroup>(id)
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.layoutParams.width != plan.width) {
                    child.layoutParams = child.layoutParams.apply { width = plan.width }
                    val inset = resources.getDimensionPixelSize(R.dimen.video_action_icon_padding)
                    val padding = (inset - (actionWidth - plan.width) / 2).coerceAtLeast(0)
                    child.setPadding(padding, child.paddingTop, padding, child.paddingBottom)
                }
            }
        }
        if (transport.layoutParams.width != plan.transportWidth) {
            transport.layoutParams = transport.layoutParams.apply { width = plan.transportWidth }
        }
    }

    internal fun showControlMenu(
        anchor: View,
        labels: List<String>,
        selected: Int,
        actionLabel: String? = null,
        widthDp: Int? = null,
        spacedRows: Boolean = false,
        wrapText: Boolean = false,
        onListReady: ((ListView, ArrayAdapter<String>) -> Unit)? = null,
        onSelection: (Int) -> Unit,
    ) {
        if (!anchor.isAttachedToWindow) return
        val density = resources.displayMetrics.density
        val gap = (8 * density).toInt()

        val itemLayout = if (onListReady != null || selected in labels.indices) {
            R.layout.video_control_menu_choice
        } else {
            android.R.layout.simple_list_item_1
        }
        val menuContext = controlMenuContext()
        val adapter = object : ArrayAdapter<String>(menuContext, itemLayout, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = super.getView(position, convertView, parent) as TextView
                if (convertView == null) item.applyControlMenuRowStyle(wrapText)
                return item
            }
        }
        val list = ListView(menuContext).apply {
            divider = if (spacedRows) ColorDrawable(Color.TRANSPARENT) else null
            dividerHeight = if (spacedRows) dp(4) else 0
            setPadding(0, gap, 0, gap)
        }
        if (actionLabel != null) {
            val action = LayoutInflater.from(menuContext).inflate(android.R.layout.simple_list_item_1, list, false) as TextView
            action.applyControlMenuRowStyle(wrapText)
            action.text = actionLabel
            list.addFooterView(action, null, true)
        }
        list.apply {
            setAdapter(adapter)
            if (onListReady != null || selected in labels.indices) {
                choiceMode = ListView.CHOICE_MODE_SINGLE
                if (selected in labels.indices) setItemChecked(selected, true)
            }
        }

        var contentWidth = ((widthDp ?: 160) * density).toInt()
        if (widthDp == null) {
            val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val menuAdapter = list.adapter
            for (index in 0 until menuAdapter.count) {
                val item = menuAdapter.getView(index, null, list)
                item.measure(unspecified, unspecified)
                contentWidth = maxOf(contentWidth, item.measuredWidth)
            }
        }

        val popup = showControlsPopup(anchor, list, contentWidth) ?: return
        onListReady?.invoke(list, adapter)
        list.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            onSelection(position)
        }
        list.post {
            if (popup.isShowing && selected > list.lastVisiblePosition) list.setSelection(selected)
        }
    }

    private fun TextView.applyControlMenuTextSize() {
        if (!isTablet) setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.video_phone_menu_text_size))
    }

    private fun TextView.applyControlMenuRowStyle(wrapText: Boolean) {
        setTextColor(controlMenuColorScheme().onSurface.toArgb())
        if (!wrapText) {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        if (isTablet) return
        applyControlMenuTextSize()
        setPaddingRelative(dp(16), dp(6), dp(16), dp(6))
        val rowHeight = dp(36)
        minHeight = rowHeight
        minimumHeight = rowHeight
    }

    internal fun showPlaybackSpeedMenu(anchor: View) {
        val current = player ?: return
        if (!current.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) return
        val scheme = controlMenuColorScheme()
        val panel = LayoutInflater.from(controlMenuContext()).inflate(R.layout.video_level_popup, null)
        fun setSpeed(speed: Float) {
            val active = player ?: return
            if (active.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) active.setPlaybackSpeed(speed)
        }
        panel.findViewById<ImageView>(R.id.video_level_icon).apply {
            setImageResource(androidx.media3.ui.R.drawable.exo_ic_speed)
            imageTintList = ColorStateList.valueOf(scheme.onSurface.toArgb())
            contentDescription = context.getString(R.string.video_speed_reset)
            setOnClickListener { setSpeed(1f) }
        }
        val value = panel.findViewById<TextView>(R.id.video_level_value).apply {
            applyControlMenuTextSize()
            setTextColor(scheme.onSurface.toArgb())
            isFocusable = true
            setOnClickListener { setSpeed(1f) }
        }
        val slider = panel.findViewById<SeekBar>(R.id.video_level_slider).apply {
            val accent = ColorStateList.valueOf(scheme.primary.toArgb())
            progressTintList = accent
            thumbTintList = accent
        }
        val format = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 2
        }
        value.minWidth = value.paint.measureText("${format.format(0.25f)}×").roundToInt() + value.paddingLeft + value.paddingRight
        fun renderSpeed(speed: Float) {
            slider.progress = if (speed < 0.3f) 2 else (speed * 10).roundToInt().coerceIn(3, 40)
            value.text = "${format.format(speed)}×"
            slider.stateDescription = value.text
        }

        // Keep 1× on the tenths grid and include 0.25× as the first stop.
        slider.min = 2
        slider.max = 40
        slider.contentDescription = anchor.contentDescription
        renderSpeed(current.playbackParameters.speed)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit

            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) setSpeed(if (progress == 2) 0.25f else progress / 10f)
            }
        })
        val volumeMax = levelAdjustment?.invoke(VideoLevelControl.VOLUME)?.range?.last ?: 100
        if (showControlsPopup(anchor, panel, levelPopupWidth(anchor, levelValueWidth(value, volumeMax))) != null) {
            speedMenuRefresh = ::renderSpeed
        }
    }

    private fun levelValueWidth(label: TextView, maxLevel: Int): Int = maxOf(
        label.paint.measureText(context.getString(R.string.video_level_system_short)),
        label.paint.measureText(maxOf(100, maxLevel).toString()),
    ).roundToInt() + 2 * dp(12)

    private fun referenceSliderWidth(availableWidth: Int, valueWidth: Int): Int = (minOf(dp(264), availableWidth) - dp(48) - valueWidth).coerceAtLeast(1)

    private fun levelPopupWidth(anchor: View, valueWidth: Int): Int {
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        val trackWidth = referenceSliderWidth(frame.width() - 2 * dp(8), valueWidth)
        return dp(48) + valueWidth + (trackWidth * 3f / 5).roundToInt()
    }

    private inner class LevelPanel(
        private val control: VideoLevelControl,
        private val adjustment: VideoLevelAdjustment,
        vertical: Boolean = false,
    ) {
        val view: View = LayoutInflater.from(controlMenuContext()).inflate(
            if (vertical) R.layout.video_level_gesture_overlay else R.layout.video_level_popup,
            null,
        )
        private val icon = view.findViewById<ImageView>(R.id.video_level_icon)
        private val value = view.findViewById<TextView>(R.id.video_level_value)
        private val slider = view.findViewById<ProgressBar>(R.id.video_level_slider)
        private val systemLabel = context.getString(R.string.video_level_system)
        private val shortSystemLabel = context.getString(R.string.video_level_system_short)
        private val valueWidth: Int

        init {
            val scheme = controlMenuColorScheme()
            val onSurface = ColorStateList.valueOf(scheme.onSurface.toArgb())
            val accent = ColorStateList.valueOf(scheme.primary.toArgb())
            icon.imageTintList = onSurface
            value.applyControlMenuTextSize()
            value.setTextColor(onSurface)
            slider.progressTintList = accent
            (slider as? SeekBar)?.thumbTintList = accent
            slider.contentDescription = context.getString(control.title)
            slider.min = adjustment.range.first
            slider.max = adjustment.range.last
            slider.isEnabled = adjustment.adjustable
            valueWidth = levelValueWidth(value, adjustment.range.last)
            if (!vertical) value.minWidth = valueWidth
            render(adjustment.level)
        }

        fun popupWidth(anchor: View): Int = levelPopupWidth(anchor, valueWidth)

        fun sizeVerticalTrack(availableWidth: Int, availableHeight: Int) {
            value.measure(
                MeasureSpec.makeMeasureSpec(dp(48).coerceAtMost(availableWidth), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            val availableTrackHeight = availableHeight - icon.layoutParams.height - value.measuredHeight
            val length = (referenceSliderWidth(availableWidth, valueWidth) * .5f).roundToInt()
                .coerceIn(1, availableTrackHeight.coerceAtLeast(1))
            val track = view.findViewById<View>(R.id.video_level_track)
            track.layoutParams = track.layoutParams.apply { height = length }
            slider.layoutParams = slider.layoutParams.apply { width = length }
        }

        fun render(current: Int?) {
            val effective = (current ?: adjustment.systemLevel()).coerceIn(adjustment.range)
            slider.progress = effective
            icon.setImageResource(control.icon(effective))
            value.text = current?.toString() ?: shortSystemLabel
            value.contentDescription = systemLabel.takeIf { current == null }
        }

        fun enableControls() {
            (slider as SeekBar).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit

                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) render(adjustment.setLevel(progress))
                }
            })
            icon.contentDescription = context.getString(
                if (control == VideoLevelControl.VOLUME) R.string.video_volume_mute else R.string.video_level_reset_system,
            )
            icon.setOnClickListener {
                val level = if (control == VideoLevelControl.VOLUME) adjustment.range.first else null
                render(adjustment.setLevel(level))
            }
            icon.isEnabled = adjustment.adjustable
            value.isFocusable = true
            value.setOnClickListener { render(adjustment.setLevel(null)) }
        }
    }

    private inner class LevelDrag(
        val control: VideoLevelControl,
        private val adjustment: VideoLevelAdjustment,
        private val activationY: Float,
    ) {
        val panel = LevelPanel(control, adjustment, vertical = true)
        private val startLevel = (adjustment.level ?: adjustment.systemLevel()).coerceIn(adjustment.range)
        private var requestedLevel = startLevel

        fun update(totalY: Float) {
            val target = videoDragLevel(startLevel, totalY - activationY, height, adjustment.range, isTablet)
            if (target == requestedLevel) return
            requestedLevel = target
            panel.render(adjustment.setLevel(target))
        }
    }

    internal fun showLevelMenu(anchor: View, control: VideoLevelControl) {
        val adjustment = levelAdjustment?.invoke(control) ?: return
        val panel = LevelPanel(control, adjustment)
        panel.enableControls()
        if (showControlsPopup(anchor, panel.view, panel.popupWidth(anchor)) == null) return
        levelMenuRefresh = { anchorId, current ->
            if (anchorId == anchor.id) panel.render(current)
        }
    }

    internal fun refreshLevelMenu(anchorId: Int, level: Int?) {
        levelMenuRefresh?.invoke(anchorId, level)
        if (anchorId == R.id.video_volume) {
            levelDrag?.takeIf { it.control == VideoLevelControl.VOLUME }?.panel?.render(level)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun startLevelDrag(control: VideoLevelControl, totalY: Float): Boolean {
        val adjustment = levelAdjustment?.invoke(control)?.takeIf { it.adjustable } ?: return false
        val drag = LevelDrag(control, adjustment, totalY.sign * scrubStartPx)
        val panel = drag.panel.view
        val gap = dp(16)
        val insets = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val left = gap + (insets?.left ?: 0)
        val right = gap + (insets?.right ?: 0)
        val controlsHeight = if (isControllerFullyVisible) {
            findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.height ?: 0
        } else {
            0
        }
        val verticalClearance = gap + maxOf(controlsHeight, insets?.top ?: 0, insets?.bottom ?: 0)
        val availableWidth = (width - left - right).coerceAtLeast(1)
        drag.panel.sizeVerticalTrack(availableWidth, height - 2 * verticalClearance)
        panel.background = controlMenuBackground()
        panel.clipToOutline = true
        panel.elevation = 8 * resources.displayMetrics.density
        panel.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        panel.alpha = 0f
        val side = if (control == VideoLevelControl.VOLUME) Gravity.LEFT else Gravity.RIGHT
        addView(
            panel,
            FrameLayout.LayoutParams(
                dp(48).coerceAtMost(availableWidth),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL or side,
            ).apply {
                leftMargin = left
                rightMargin = right
            },
        )
        panel.animate().alpha(1f).setDuration(LEVEL_OVERLAY_FADE_MS).start()
        levelDrag = drag
        removeCallbacks(autoHideRunnable)
        drag.update(totalY)
        return true
    }

    private fun clearLevelDrag(fade: Boolean = false) {
        fadingLevelPanel?.let {
            it.animate().cancel()
            removeView(it)
            fadingLevelPanel = null
        }
        val drag = levelDrag ?: return
        levelDrag = null
        val panel = drag.panel.view
        panel.animate().cancel()
        if (!fade) {
            removeView(panel)
            return
        }
        fadingLevelPanel = panel
        panel.animate().alpha(0f).setDuration(LEVEL_OVERLAY_FADE_MS).withEndAction {
            fadingLevelPanel = null
            removeView(panel)
        }.start()
    }

    internal var restorePlaybackSpeed: ((PlaybackParameters) -> Unit)? = null
    private var heldSpeed: PlaybackParameters? = null
    private var speedBadge: TextView? = null

    private fun positionSpeedBadge() {
        val badge = speedBadge ?: return
        val controls = findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)
        val bottom = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())?.bottom ?: 0
        val clearance = if (controls?.isShown == true) maxOf(bottom, controls.height) else bottom
        badge.translationY = -clearance.toFloat()
    }

    private val startFastForward = Runnable {
        val current = player ?: return@Runnable
        if (!canStartDrag || !useController || !current.isPlaying ||
            !current.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
        ) {
            return@Runnable
        }
        val percent = AppSettings.media3HoldSpeedPercent.value
        if (percent <= 0) return@Runnable
        clearTapSeek()
        heldSpeed = current.playbackParameters
        current.setPlaybackSpeed(percent / 100f)
        showSpeedBadge(speedLabel(percent))
    }

    private fun showSpeedBadge(label: String) {
        speedBadge?.let {
            it.text = label
            return
        }
        speedBadge = TextView(context).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            text = label
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            background = GradientDrawable().apply {
                setColor(0xB3000000.toInt())
                cornerRadius = dp(24).toFloat()
            }
        }
        addView(
            speedBadge,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(16) },
        )
        positionSpeedBadge()
    }

    private fun endFastForward() {
        removeCallbacks(startFastForward)
        val original = heldSpeed ?: return
        heldSpeed = null
        removeSpeedBadge()
        restorePlaybackSpeed?.invoke(original)
    }

    private fun removeSpeedBadge() {
        speedBadge?.let { removeView(it) }
        speedBadge = null
    }

    private var tapSeekSeconds = 0
    private val finishTapSeek = Runnable { clearTapSeek() }

    private fun clearTapSeek() {
        removeCallbacks(finishTapSeek)
        if (tapSeekSeconds != 0) removeSpeedBadge()
        tapSeekSeconds = 0
    }

    private fun tapSeek(step: Int) {
        val current = player ?: return
        val duration = current.duration
        if (!canStartDrag || !useController || duration <= 0 || !current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return
        current.seekTo((current.currentPosition + step * 1000L).coerceIn(0L, duration - 1))
        tapSeekSeconds = accumulateTapSeek(tapSeekSeconds, step)
        showSpeedBadge(if (tapSeekSeconds > 0) "+${tapSeekSeconds}s" else "${tapSeekSeconds}s")
        removeCallbacks(finishTapSeek)
        postDelayed(finishTapSeek, 600L)
    }

    internal fun cancelSurfaceDrag(keepTapSeek: Boolean = false) {
        if (!keepTapSeek) clearTapSeek()
        endFastForward()
        twoFingerGesture = null
        twoFingerAction = null
        clearLevelDrag()
        finishSeekDrag()
        if (previewPlayer != null) scrubTimeBar?.cancelScrub()
        endSeekPreview()
        if (showingSeekRowOnly) {
            controllerView?.let {
                it.animate().cancel()
                it.alpha = 1f
            }
            hiding = false
            super.hideController()
            restoreFullChrome()
        }
        scrollingNext = false
        canStartDrag = false
    }

    private fun useDarkControlMenuTheme(): Boolean = AppSettings.media3DarkTheme.value ||
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun controlMenuContext(): Context {
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (!useDarkControlMenuTheme() || isNight) return context
        val config = Configuration(resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        return context.createConfigurationContext(config).apply {
            setTheme(R.style.AppTheme_VideoPlayer)
        }
    }

    private fun controlMenuColorScheme(): ColorScheme = resolveEhColorScheme(context, useDarkControlMenuTheme())

    private fun controlMenuBackground(): GradientDrawable {
        val color = controlMenuColorScheme().surfaceContainer.toArgb()
        return GradientDrawable().apply {
            cornerRadius = 12 * resources.displayMetrics.density
            setColor(color)
        }
    }

    internal fun dismissControlMenu() {
        controlMenu?.dismiss()
    }

    private fun showControlsPopup(anchor: View, content: View, contentWidth: Int): PopupWindow? {
        if (!anchor.isAttachedToWindow) return null
        controlMenu?.dismiss()
        val density = resources.displayMetrics.density
        val gap = (8 * density).toInt()
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        frame.inset(gap, gap)
        if (frame.isEmpty) return null

        val popupWidth = contentWidth.coerceAtMost(minOf(frame.width(), (360 * density).toInt()))
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val above = location[1] - frame.top - gap
        val below = frame.bottom - location[1] - anchor.height - gap
        val availableHeight = maxOf(above, below)
        if (availableHeight <= 0) return null
        content.measure(
            MeasureSpec.makeMeasureSpec(popupWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST),
        )
        val popupHeight = content.measuredHeight
        val showAbove = popupHeight <= above
        val left = location[0].coerceIn(frame.left, frame.right - popupWidth)
        val top = if (showAbove) location[1] - popupHeight - gap else location[1] + anchor.height + gap
        content.background = controlMenuBackground()
        content.clipToOutline = true
        val popup = PopupWindow(content, popupWidth, popupHeight, true).apply {
            setBackgroundDrawable(controlMenuBackground())
            isOutsideTouchable = true
            setIsLaidOutInScreen(true)
            setIsClippedToScreen(true)
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            elevation = 8 * density
            enterTransition = null
            exitTransition = null
            animationStyle = R.style.VideoControlMenuAnimation
        }
        popup.setOnDismissListener {
            if (controlMenu === popup) {
                controlMenu = null
                levelMenuRefresh = null
                speedMenuRefresh = null
            }
            scheduleAutoHide()
        }
        controlMenu = popup
        showController()
        popup.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, left, top)
        return popup
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        captions?.addCaptioningChangeListener(captionListener)
        updateCaptionStyle()
    }

    override fun onDetachedFromWindow() {
        captions?.removeCaptioningChangeListener(captionListener)
        controlMenu?.dismiss()
        cancelSurfaceDrag()
        removeCallbacks(autoHideRunnable)
        super.onDetachedFromWindow()
    }

    private fun hitsView(view: View?, event: MotionEvent): Boolean {
        if (view == null || view.visibility != VISIBLE) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val x = event.rawX
        val y = event.rawY
        return x >= loc[0] && x < loc[0] + view.width && y >= loc[1] && y < loc[1] + view.height
    }

    /** Match Media3: keep chrome up while paused / idle / ended. */
    private fun shouldAutoHide(): Boolean {
        val current = player ?: return false
        val state = current.playbackState
        if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return false
        return current.playWhenReady
    }

    private fun onPlaybackUiChanged() {
        if (!isControllerFullyVisible || hiding) return
        if (shouldAutoHide()) {
            scheduleAutoHide()
        } else {
            removeCallbacks(autoHideRunnable)
        }
    }

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (seeking) return true
                if (tapSeekSeconds != 0) {
                    val step = videoTapSeekSeconds(downX, width, AppSettings.media3DoubleTapSeekSeconds.value)
                    if (step != 0) {
                        shownOnThisTap = true
                        tapSeek(step)
                        return true
                    }
                }
                // Show on first tap — do not wait for double-tap confirmation.
                if (!isControllerFullyVisible) {
                    showController()
                    shownOnThisTap = true
                    return true
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (seeking) return true
                if (shownOnThisTap) {
                    shownOnThisTap = false
                    return true
                }
                if (isControllerFullyVisible) hideController()
                return true
            }

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                removeCallbacks(startFastForward)
                if (e.actionMasked == MotionEvent.ACTION_UP &&
                    hypot(e.x - downX, e.y - downY) <= touchSlop
                ) {
                    val step = videoTapSeekSeconds(downX, width, AppSettings.media3DoubleTapSeekSeconds.value)
                    if (step == 0) onClosePlayer?.invoke() else tapSeek(step)
                }
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float,
            ): Boolean {
                if (!canStartDrag || !useController) return false
                val current = player ?: return false
                clearTapSeek()
                val totalX = e2.x - downX
                val totalY = e2.y - downY
                levelDrag?.let {
                    it.update(totalY)
                    return true
                }
                if (scrollingNext) return true
                if (!seeking && abs(totalY) >= scrubStartPx && abs(totalY) > abs(totalX) * 1.5f) {
                    val control = videoLevelControlAt(downX, width, swapLevelGestures)
                    if (control != null) return startLevelDrag(control, totalY)
                    scrollingNext = playlistSwipeAllowed(playlistSwipeMinutes, current.duration)
                    return scrollingNext
                }
                if (!seeking) {
                    if (abs(totalX) < scrubStartPx || abs(totalX) <= abs(totalY) * 1.5f) return false
                    val duration = current.duration
                    if (duration <= 0L || !current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return false
                    seeking = true
                    seekStartMs = current.currentPosition
                    lastSeekMs = C.TIME_UNSET
                    showSeekRow()
                    beginSeekPreview()
                }
                val duration = current.duration
                if (duration <= 0L || duration == C.TIME_UNSET) return true
                val target = (
                    seekStartMs + scrubSeekDeltaMs(
                        totalX,
                        width,
                        duration,
                        scrubWindowMs(width, height, isTablet),
                    )
                    ).coerceIn(0L, duration)
                scrubTimeBar?.showDragPosition(target)
                lastSeekMs = target
                updateSeekClock()
                previewSeek(target)
                return true
            }
        },
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            multiTouch = false
            downX = event.x
            downY = event.y
            val gestureInsets = rootWindowInsets?.getInsets(WindowInsets.Type.systemGestures())
            val barInsets = rootWindowInsets?.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            val left = maxOf(edgeGuardPx, (gestureInsets?.left ?: 0).toFloat())
            val right = maxOf(edgeGuardPx, (gestureInsets?.right ?: 0).toFloat())
            val top = maxOf(verticalEdgeGuardPx, (gestureInsets?.top ?: 0).toFloat(), (barInsets?.top ?: 0).toFloat())
            val bottom = maxOf(verticalEdgeGuardPx, (gestureInsets?.bottom ?: 0).toFloat(), (barInsets?.bottom ?: 0).toFloat())
            cancelSurfaceDrag(keepTapSeek = videoTapSeekSeconds(downX, width) != 0)
            canStartDrag = downX in left..(width - right) && downY in top..(height - bottom)
            lastSeekMs = C.TIME_UNSET
            shownOnThisTap = false
            controllerGesture = isControllerFullyVisible &&
                hitsView(findViewById(androidx.media3.ui.R.id.exo_bottom_bar), event)
            if (controllerGesture) {
                // User is interacting with the bar — defer auto-hide.
                removeCallbacks(autoHideRunnable)
            }
        }
        if (controllerGesture) {
            val handled = super.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleAutoHide()
            }
            return handled
        }

        if (multiTouch || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            handleTwoFingerTouch(event)
            return true
        }

        if (heldSpeed != null) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                gestures.onTouchEvent(cancel)
                cancel.recycle()
                endFastForward()
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (canStartDrag && useController && AppSettings.media3HoldSpeedPercent.value > 0) {
                if (downX in width * 0.1f..width * 0.9f && downY in height * 0.1f..height * 0.9f) {
                    postDelayed(startFastForward, 500L)
                }
            }
            MotionEvent.ACTION_MOVE -> if (hypot(event.x - downX, event.y - downY) > touchSlop) removeCallbacks(startFastForward)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(startFastForward)
        }
        val handled = gestures.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (levelDrag != null) {
                    if (event.actionMasked == MotionEvent.ACTION_UP) levelDrag?.update(event.y - downY)
                    clearLevelDrag(fade = true)
                    if (isControllerFullyVisible) scheduleAutoHide()
                    return true
                }
                if (scrollingNext) {
                    val up = event.actionMasked == MotionEvent.ACTION_UP
                    val totalY = event.y - downY
                    scrollingNext = false
                    if (up && abs(totalY) >= scrubStartPx) {
                        onPlaylistScroll?.invoke(if (totalY < 0f) 1 else -1)
                    }
                    return true
                }
                if (seeking) {
                    val current = player
                    val target = lastSeekMs.takeIf { event.actionMasked == MotionEvent.ACTION_UP && it != C.TIME_UNSET }
                    finishSeekDrag(target ?: current?.currentPosition)
                    // Media3 commits the last pending preview when scrubbing ends.
                    if (target != null && current != null && (!AppSettings.media3FastSeeking.value || target == current.duration)) {
                        current.seekTo(target)
                    }
                    hideScrubChrome()
                    return true
                }
            }
        }
        if (seeking) return true
        return handled || super.onTouchEvent(event)
    }

    private fun handleTwoFingerTouch(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (multiTouch) {
                twoFingerGesture = null
                twoFingerAction = null
                return
            }
            multiTouch = true
            val first = 1 - event.actionIndex
            val canTap = hypot(event.getX(first) - downX, event.getY(first) - downY) <= touchSlop &&
                heldSpeed == null && !seeking && !scrollingNext && levelDrag == null
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            gestures.onTouchEvent(cancel)
            cancel.recycle()
            cancelSurfaceDrag()
            removeCallbacks(autoHideRunnable)
            if (useController && event.pointerCount == 2) {
                twoFingerGesture = TwoFingerGesture(event, canTap)
            }
            return
        }
        val gesture = twoFingerGesture
        gesture?.trackTap(event, touchSlop)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP -> {
                val action = gesture?.classify(event, touchSlop, scrubStartPx)
                if (useController && (action == TwoFingerAction.FILL || action == TwoFingerAction.FIT)) {
                    // Apply once and consume the rest of this touch sequence.
                    twoFingerGesture = null
                    twoFingerAction = null
                    onVideoPinch?.invoke(action == TwoFingerAction.FILL)
                } else if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    twoFingerAction = action
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val action = twoFingerAction.takeIf { event.actionMasked == MotionEvent.ACTION_UP && useController }
                multiTouch = false
                twoFingerGesture = null
                twoFingerAction = null
                when (action) {
                    TwoFingerAction.TAP -> if (gesture?.canTap == true) onTwoFingerTap?.invoke()
                    TwoFingerAction.SWIPE_UP -> onTwoFingerSwipe?.invoke(true)
                    TwoFingerAction.SWIPE_DOWN -> onTwoFingerSwipe?.invoke(false)
                    TwoFingerAction.FILL, TwoFingerAction.FIT, null -> Unit
                }
                if (isControllerFullyVisible) scheduleAutoHide()
            }
        }
    }

    private val scrubTimeBar: VideoScrubTimeBar?
        get() = findViewById(androidx.media3.ui.R.id.exo_progress)

    private fun finishSeekDrag(positionMs: Long? = null) {
        if (!seeking) return
        seeking = false
        lastSeekMs = C.TIME_UNSET
        endSeekPreview()
        scrubTimeBar?.finishDrag(positionMs)
    }

    private fun beginSeekPreview() {
        val current = player as? ExoPlayer ?: return
        if (previewPlayer != null || !current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return
        previewPlayer = current
        previousSeekParameters = current.seekParameters
        removeCallbacks(autoHideRunnable)
        setShowBuffering(SHOW_BUFFERING_NEVER)
        current.setSeekParameters(SeekParameters.CLOSEST_SYNC)
    }

    private fun previewSeek(targetMs: Long) {
        val current = previewPlayer ?: return
        // A simple tap only needs PlayerControlView's release seek.
        if (!current.isScrubbingModeEnabled) current.setScrubbingModeEnabled(true)
        // Leave seeking to the end of the video to the final seek on release.
        if (current.duration > 0) current.seekTo(targetMs.coerceIn(0L, current.duration - 1))
    }

    private fun endSeekPreview() {
        val current = previewPlayer ?: return
        previewPlayer = null
        if (current.isScrubbingModeEnabled) current.setScrubbingModeEnabled(false)
        current.setSeekParameters(previousSeekParameters)
        previousSeekParameters = null
        setShowBuffering(SHOW_BUFFERING_WHEN_PLAYING)
    }

    companion object {
        private val embeddedCaptionStyle = CaptionStyleCompat(
            Color.WHITE,
            Color.TRANSPARENT,
            Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            Color.BLACK,
            null,
        )

        internal fun speedLabel(percent: Int): String = "${percent / 100f}×"

        private const val FADE_MS = 120L
        private const val LEVEL_OVERLAY_FADE_MS = 100L
    }
}

private enum class TwoFingerAction { TAP, FILL, FIT, SWIPE_UP, SWIPE_DOWN }

private class TwoFingerGesture(event: MotionEvent, canTap: Boolean) {
    private val firstId = event.getPointerId(0)
    private val secondId = event.getPointerId(1)
    private val firstX = event.getX(0)
    private val firstY = event.getY(0)
    private val secondX = event.getX(1)
    private val secondY = event.getY(1)
    private val initialSpan = hypot(secondX - firstX, secondY - firstY)
    var canTap = canTap
        private set

    fun trackTap(event: MotionEvent, touchSlop: Int) {
        if (!canTap) return
        val first = event.findPointerIndex(firstId)
        val second = event.findPointerIndex(secondId)
        canTap = event.eventTime - event.downTime <= ViewConfiguration.getTapTimeout() * 2L &&
            (first < 0 || hypot(event.getX(first) - firstX, event.getY(first) - firstY) <= touchSlop) &&
            (second < 0 || hypot(event.getX(second) - secondX, event.getY(second) - secondY) <= touchSlop)
    }

    fun classify(event: MotionEvent, touchSlop: Int, swipeDistance: Float): TwoFingerAction? {
        val first = event.findPointerIndex(firstId)
        val second = event.findPointerIndex(secondId)
        if (first < 0 || second < 0) return null
        val dx1 = event.getX(first) - firstX
        val dy1 = event.getY(first) - firstY
        val dx2 = event.getX(second) - secondX
        val dy2 = event.getY(second) - secondY
        val dx = (dx1 + dx2) / 2f
        val dy = (dy1 + dy2) / 2f
        val spanDelta = hypot(event.getX(second) - event.getX(first), event.getY(second) - event.getY(first)) - initialSpan
        return when {
            abs(spanDelta) >= maxOf(touchSlop * 2f, initialSpan * 0.15f, hypot(dx, dy)) ->
                if (spanDelta > 0f) TwoFingerAction.FILL else TwoFingerAction.FIT
            abs(dy) >= swipeDistance && abs(dy) > abs(dx) * 1.5f && dy1 * dy2 > 0f &&
                minOf(abs(dy1), abs(dy2)) >= touchSlop ->
                if (dy < 0f) TwoFingerAction.SWIPE_UP else TwoFingerAction.SWIPE_DOWN
            canTap -> TwoFingerAction.TAP
            else -> null
        }
    }
}

/**
 * Horizontal scrub distance mapped to a seek delta.
 * A full screen width moves up to [maxWindowMs], doubled for videos longer than 20 minutes.
 */
internal fun scrubSeekDeltaMs(
    dragXPx: Float,
    viewWidthPx: Int,
    durationMs: Long,
    maxWindowMs: Long = SCRUB_WINDOW_PORTRAIT_MS,
): Long {
    if (durationMs <= 0L || viewWidthPx <= 0) return 0L
    val window = minOf(durationMs, if (durationMs > 20 * 60_000L) maxWindowMs * 2 else maxWindowMs)
    return (dragXPx / viewWidthPx.toFloat() * window).toLong()
}

/** Full-width drag on phone when the player is taller than it is wide (1x). */
internal const val SCRUB_WINDOW_PORTRAIT_MS = 60L * 1000L

/** Full-width drag on phone when the player is wider than it is tall, or square (2x). */
internal const val SCRUB_WINDOW_LANDSCAPE_MS = 2L * 60L * 1000L

/** Full-width drag on tablet when the player is taller than it is wide (2x). */
internal const val SCRUB_WINDOW_TABLET_PORTRAIT_MS = 2L * 60L * 1000L

/** Full-width drag on tablet when the player is wider than it is tall, or square (3x). */
internal const val SCRUB_WINDOW_TABLET_LANDSCAPE_MS = 3L * 60L * 1000L

internal fun scrubWindowMs(
    viewWidthPx: Int,
    viewHeightPx: Int,
    tablet: Boolean = false,
): Long {
    val landscape = viewWidthPx >= viewHeightPx
    return when {
        tablet && landscape -> SCRUB_WINDOW_TABLET_LANDSCAPE_MS
        tablet -> SCRUB_WINDOW_TABLET_PORTRAIT_MS
        landscape -> SCRUB_WINDOW_LANDSCAPE_MS
        else -> SCRUB_WINDOW_PORTRAIT_MS
    }
}

// Negative means Always. Unknown duration is eligible only in that mode.
internal fun playlistSwipeAllowed(minutes: Int, durationMs: Long): Boolean = minutes < 0 || minutes > 0 && durationMs in 1..(minutes * 60_000L)

internal data class VideoControlLayout(val slots: Int, val width: Int, val transportWidth: Int, val steps: Boolean)

internal fun videoControlLayout(available: Int, action: Int, play: Int, phonePortrait: Boolean, allowSteps: Boolean): VideoControlLayout {
    val basic = play + 2 * action
    val steps = allowSteps && available >= basic + 12 * action
    val transport = basic + if (steps) 2 * action else 0
    val side = (available - transport) / 2
    // Keep four shortcuts plus More at 40dp or wider before overflowing additional actions.
    val slots = when {
        phonePortrait -> 2
        side >= 6 * action -> 6
        else -> (side / (action * 5 / 6).coerceAtLeast(1)).coerceIn(3, 5)
    }
    val width = minOf(action, maxOf(side / slots, action * 5 / 6), available / (2 * slots + 3))
    return VideoControlLayout(slots, width, minOf(transport, available - 2 * slots * width), steps)
}
