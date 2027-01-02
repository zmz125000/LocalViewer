package com.hippo.ehviewer.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets as PlatformInsets
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.browseListSizeLabel
import com.hippo.ehviewer.ui.player.DeinterlaceMode
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.SeekPlayerView
import com.hippo.ehviewer.ui.theme.EhTheme
import com.hippo.ehviewer.webdav.PlexQuality
import com.hippo.ehviewer.webdav.RemoteCatalog
import com.hippo.ehviewer.webdav.remoteCatalog
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val chipGap = 6.dp
private val chipShape = RoundedCornerShape(8.dp)

internal data class VideoAspectRatioOption(
    val id: Int,
    val label: String?,
    val ratio: Float,
)

internal val VIDEO_ASPECT_RATIO_OPTIONS = listOf(
    VideoAspectRatioOption(0, null, 0f),
    VideoAspectRatioOption(1, "1:1", 1f),
    VideoAspectRatioOption(2, "5:4", 5f / 4f),
    VideoAspectRatioOption(3, "4:3", 4f / 3f),
    VideoAspectRatioOption(4, "3:2", 3f / 2f),
    VideoAspectRatioOption(5, "16:10", 16f / 10f),
    VideoAspectRatioOption(6, "16:9", 16f / 9f),
    VideoAspectRatioOption(7, "1.85:1", 1.85f),
    VideoAspectRatioOption(8, "21:9", 21f / 9f),
    VideoAspectRatioOption(9, "2.35:1", 2.35f),
    VideoAspectRatioOption(10, "2.39:1", 2.39f),
)

internal fun videoAspectRatioForId(id: Int): Float = VIDEO_ASPECT_RATIO_OPTIONS.firstOrNull { it.id == id }?.ratio ?: 0f

private val COMMON_ASPECT_RATIO_LABELS = listOf(
    "16:9" to 16f / 9f,
    "4:3" to 4f / 3f,
    "16:10" to 16f / 10f,
    "3:2" to 3f / 2f,
    "5:4" to 5f / 4f,
    "1:1" to 1f,
    "1.85:1" to 1.85f,
    "2:1" to 2f,
    "21:9" to 21f / 9f,
    "2.35:1" to 2.35f,
    "2.39:1" to 2.39f,
    "9:16" to 9f / 16f,
    "3:4" to 3f / 4f,
    "2:3" to 2f / 3f,
    "4:5" to 4f / 5f,
)

// Give Compose soft wrap points inside long paths.
internal fun breakableVideoPath(path: String): String = buildString {
    path.forEachIndexed { index, char ->
        append(char)
        if (index == path.lastIndex) return@forEachIndexed
        when (char) {
            '/', '\\', '.', '-', '_', '+', ',', ';', '&', '|', '~', '=', '@', '#', ')', ']', '}', '·', '–', '—' -> append('\u200B')
        }
    }
}

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoPlaybackOverlay(
    player: () -> ExoPlayer?,
    source: () -> InternalVideoSource?,
    view: SeekPlayerView,
    visible: Boolean,
    streamToken: String?,
    original: RemoteCatalog.PlaybackMetadata?,
    seasonPath: String?,
    openFolder: (String) -> Unit,
    openSourceFolder: () -> Unit,
    sessionQuality: PlexQuality?,
    selectQuality: ((PlexQuality?) -> Unit)?,
    isCellular: () -> Boolean,
    transcodeLocal: Boolean?,
    aspectRatioMode: Int,
    selectAspectRatioMode: (Int) -> Unit,
    deinterlaceMode: DeinterlaceMode,
    selectDeinterlaceMode: (DeinterlaceMode) -> Unit,
    dismiss: () -> Unit,
) {
    if (!visible) return
    val exo = player() ?: return
    val item = exo.currentMediaItem
    val current = source()
    val cellular = remember(item) { selectQuality != null && isCellular() }
    fun sourceLabel() = when (current) {
        is InternalVideoSource.Smb -> "SMB"
        is InternalVideoSource.WebDav -> when {
            cellular -> "Cellular"
            transcodeLocal != null -> if (transcodeLocal) "Local" else "Remote"
            else -> streamToken?.let(StreamDocumentRegistry::get)?.videoSourceLabel?.invoke() ?: if (selectQuality != null) "Plex" else "WebDAV"
        }
        is InternalVideoSource.Local -> "Local"
        null -> if (item?.localConfiguration?.uri?.scheme in setOf("http", "https")) "Remote" else "Local"
    }
    var origin by remember(item) { mutableStateOf(sourceLabel()) }
    var video by remember(item) { mutableStateOf(exo.videoFormat) }
    var videoSize by remember(item) { mutableStateOf(exo.videoSize) }
    var audio by remember(item) { mutableStateOf(exo.audioFormat) }
    var tracks by remember(item) { mutableStateOf(exo.currentTracks) }
    fun metadata() = original ?: (current as? InternalVideoSource.WebDav)?.let { remoteCatalog.playbackMetadata(it.sourceId, it.remotePath) }
    var info by remember(item) { mutableStateOf(metadata()) }
    LaunchedEffect(item) {
        while (player() === exo && exo.currentMediaItem == item) {
            if (origin == "Plex") origin = sourceLabel()
            video = exo.videoFormat
            videoSize = exo.videoSize
            audio = exo.audioFormat
            tracks = exo.currentTracks
            if (info == null) info = metadata()
            delay(500)
        }
        dismiss()
    }
    val server = info
    val details = server?.details
    val path = details?.serverPath.orEmpty().ifBlank {
        when (current) {
            is InternalVideoSource.Local -> current.path
            is InternalVideoSource.Smb -> current.remotePath
            is InternalVideoSource.WebDav -> current.remotePath.serverDisplayPath()
            null -> item?.localConfiguration?.uri?.path.orEmpty()
        }
    }
    val name = details?.videoTitle.orEmpty().ifBlank {
        details?.serverFileName.orEmpty().ifBlank {
            current?.displayName ?: exo.mediaMetadata.title?.toString() ?: path.substringAfterLast('/')
        }
    }
    val subtitle = server?.let {
        val episode = episodeCodeLabel(it.seasonNumber, it.episodeNumber)
            ?: it.episodeNumber?.let { number -> stringResource(R.string.video_info_episode, number) }
        val size = it.size.takeIf { bytes -> bytes > 0 } ?: streamToken?.let(StreamDocumentRegistry::get)?.videoSizeBytes ?: 0L
        val labels = if (episode == null) it.details.genres else listOf(episode)
        (labels + it.details.releaseDate + browseListSizeLabel(size))
            .filter(String::isNotBlank).joinToString(" · ")
    }.orEmpty()
    val displayPath = if (details != null) path else path.take(path.lastIndexOfAny(charArrayOf('/', '\\')) + 1)
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val tablet = configuration.smallestScreenWidthDp >= 600
    val height = configuration.screenHeightDp.dp * when {
        tablet && !landscape -> 0.4f
        landscape && !tablet -> 0.7f
        else -> 0.5f
    }
    // A centered, width-capped sheet already clears part or all of the side insets.
    val screenWidth = configuration.screenWidthDp.dp
    val sheetWidth = if (tablet && landscape) screenWidth / 2 else BottomSheetDefaults.SheetMaxWidth
    val margin = ((screenWidth - sheetWidth) / 2).coerceAtLeast(0.dp)
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
        .exclude(WindowInsets(left = margin, right = margin))
    val darkTheme by Settings.media3DarkTheme.collectAsState()
    EhTheme(useDarkTheme = darkTheme || isSystemInDarkTheme(), applySystemBarAppearance = false) {
        ModalBottomSheet(
            onDismissRequest = dismiss,
            sheetMaxWidth = sheetWidth,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            scrimColor = Color.Transparent,
            dragHandle = null,
            contentWindowInsets = { WindowInsets() },
        ) {
            Column(
                Modifier.fillMaxWidth().height(height)
                    .windowInsetsPadding(insets)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = if (tablet) 20.dp else 14.dp, vertical = if (tablet) 20.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.width(minOf(144.dp, height * 0.36f, configuration.screenWidthDp.dp * 0.28f)).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp))) {
                        FramePreview(view.videoSurfaceView as? SurfaceView, Modifier.matchParentSize())
                        if (current is InternalVideoSource.WebDav) {
                            var poster by remember(current) { mutableStateOf<java.io.File?>(null) }
                            LaunchedEffect(current) { poster = OpenFileExternally.videoPoster(current)?.toFile() }
                            poster?.let { AsyncImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.labelLarge)
                        if (displayPath.isNotBlank()) Text(remember(displayPath) { breakableVideoPath(displayPath) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(chipGap),
                            verticalArrangement = Arrangement.spacedBy(chipGap),
                        ) {
                            Text(
                                origin,
                                Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, chipShape).padding(9.dp, 5.dp),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            val resolution = resolutionLabel(video, original)
                            if (resolution != null && selectQuality != null) {
                                ResolutionChip(resolution, sessionQuality) { quality ->
                                    if (player() === exo && exo.currentMediaItem == item) selectQuality(quality)
                                }
                            }
                            val videoHasTrackBitrate = (video?.let(::formatBitrate) != null)
                            val fallbackBitrate = if (!videoHasTrackBitrate) {
                                val sizeBytes = server?.size?.takeIf { it > 0L }
                                    ?: streamToken?.let(StreamDocumentRegistry::get)?.videoSizeBytes?.takeIf { it > 0L }
                                    ?: 0L
                                val durationMs = exo.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
                                if (sizeBytes > 0L && durationMs > 0L) {
                                    formatBitrateBps((sizeBytes * 8_000L / durationMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                                } else {
                                    null
                                }
                            } else {
                                null
                            }
                            for (label in formatLabels(video, null, original, includeResolution = selectQuality == null) + listOfNotNull(fallbackBitrate)) {
                                Text(
                                    label,
                                    Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, chipShape).padding(9.dp, 5.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            formatVideoAspectRatio(video, videoSize)?.let { arLabel ->
                                AspectRatioChip(arLabel, aspectRatioMode, selectAspectRatioMode)
                            }
                            DeinterlaceChip(deinterlaceMode, selectDeinterlaceMode)
                            if (audio != null || tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                                val labels = formatLabels(null, audio, original).ifEmpty { listOf("Audio") }
                                for (label in labels) TrackChip(label, view, C.TRACK_TYPE_AUDIO)
                            }
                            val textGroup = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
                            val subtitleTrack = textGroup?.let { group ->
                                (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let(group::getTrackFormat)
                            }
                            for (label in subtitleChipLabels(subtitleTrack?.sampleMimeType, subtitleTrack?.codecs, subtitleTrack?.language)) {
                                TrackChip(label, view, C.TRACK_TYPE_TEXT)
                            }
                            val hasSeasonChips = seasonPath != null && ServerLocation.parse(seasonPath)?.service in setOf("p", "j", "e")
                            if (hasSeasonChips) {
                                val show = seasonPath.substringBeforeLast('/', "")
                                fun valid(path: String) = ServerLocation.parse(path)?.service in setOf("p", "j", "e")
                                for ((label, target) in listOf("TV show" to show, "Season" to seasonPath)) {
                                    if (!valid(target)) continue
                                    Text(
                                        label,
                                        Modifier.clip(chipShape).background(MaterialTheme.colorScheme.primaryContainer)
                                            .clickable { openFolder(target) }.padding(9.dp, 5.dp),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                            val canOpenFolder = when (current) {
                                is InternalVideoSource.Smb -> true
                                is InternalVideoSource.WebDav -> !hasSeasonChips
                                is InternalVideoSource.Local -> {
                                    var hasRoot by remember(current) { mutableStateOf(false) }
                                    LaunchedEffect(current) {
                                        hasRoot = withIOContext { LocalLibrary.resolveArchiveBrowseParent(current.path) != null }
                                    }
                                    hasRoot
                                }
                                null -> false
                            }
                            if (canOpenFolder) {
                                Text(
                                    "Folder",
                                    Modifier.clip(chipShape).background(MaterialTheme.colorScheme.primaryContainer)
                                        .clickable { openSourceFolder() }.padding(9.dp, 5.dp),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            val statsEnabled by Settings.media3Stats.collectAsState()
                            Text(
                                "Stats",
                                Modifier.clip(chipShape)
                                    .background(if (statsEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .clickable { Settings.media3Stats.value = !statsEnabled }
                                    .padding(9.dp, 5.dp),
                                color = if (statsEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
                details?.let {
                    if (server.episodeNumber != null) {
                        val genres = details.genres.filter(String::isNotBlank).joinToString(" · ")
                        if (genres.isNotEmpty()) Text(genres, style = MaterialTheme.typography.labelLarge)
                    }
                    if (details.synopsis.isNotBlank()) Text(details.synopsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun FramePreview(surface: SurfaceView?, modifier: Modifier) {
    var frame by remember(surface) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(surface) {
        if (surface == null || !surface.holder.surface.isValid || surface.width <= 0 || surface.height <= 0) return@LaunchedEffect
        val scale = 480f / maxOf(surface.width, surface.height)
        val bitmap = Bitmap.createBitmap((surface.width * scale).roundToInt().coerceAtLeast(1), (surface.height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surface, bitmap, { if (it == PixelCopy.SUCCESS) frame = bitmap }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // The surface can disappear during rotation.
        }
    }
    frame?.let { Image(it.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop) }
}

internal fun episodeCodeLabel(seasonNumber: Int?, episodeNumber: Int?): String? {
    if (episodeNumber == null || seasonNumber == null) return null
    return "S${seasonNumber.toString().padStart(2, '0')}E${episodeNumber.toString().padStart(2, '0')}"
}

@UnstableApi
internal fun subtitleChipLabels(mime: String?, codecs: String?, language: String?): List<String> {
    // Media3 keeps the original subtitle MIME in codecs after parsing to cues.
    val source = if (mime == MimeTypes.APPLICATION_MEDIA3_CUES) codecs?.substringBefore(' ') else mime
    val format = when (source) {
        MimeTypes.TEXT_SSA -> "ASS"
        MimeTypes.APPLICATION_SUBRIP -> "SRT"
        MimeTypes.TEXT_VTT, MimeTypes.APPLICATION_MP4VTT -> "WebVTT"
        MimeTypes.APPLICATION_TTML -> "TTML"
        MimeTypes.APPLICATION_TX3G -> "TX3G"
        MimeTypes.APPLICATION_VOBSUB -> "VobSub"
        MimeTypes.APPLICATION_PGS -> "PGS"
        MimeTypes.APPLICATION_DVBSUBS -> "DVB"
        MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_MP4CEA608 -> "CEA-608"
        MimeTypes.APPLICATION_CEA708 -> "CEA-708"
        else -> null
    }
    val lang = language?.trim()?.takeUnless { it.isEmpty() || it.equals("und", ignoreCase = true) }
    return listOfNotNull(lang?.let { "Subtitles · $it" }, format).ifEmpty { listOf("Subtitles") }
}

// Extend only the popup anchor above and below the chip. The visible chip and
// its touch target keep their normal size in the flow row.
@Composable
private fun BoxScope.ChipMenuAnchor(content: @Composable () -> Unit) {
    Box(
        Modifier.matchParentSize().layout { measurable, constraints ->
            val gap = chipGap.roundToPx()
            val height = constraints.maxHeight + 2 * gap
            val anchor = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(anchor.width, constraints.maxHeight) { anchor.place(0, -gap) }
        },
    ) { content() }
}

@UnstableApi
@Composable
private fun TrackChip(label: String, view: SeekPlayerView, type: Int) {
    var menu by remember { mutableStateOf<SeekPlayerView.TrackMenu?>(null) }
    Box {
        Text(
            label,
            Modifier.clip(chipShape).background(MaterialTheme.colorScheme.primaryContainer)
                .clickable { menu = view.trackMenu(type) }.padding(9.dp, 5.dp),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelMedium,
        )
        menu?.let { choices ->
            ChipMenuAnchor {
                DropdownMenu(shape = chipShape, expanded = true, onDismissRequest = { menu = null }) {
                    choices.labels.forEachIndexed { index, name ->
                        DropdownMenuItem(
                            text = { Text(name) },
                            leadingIcon = { RadioButton(selected = choices.selected == index, onClick = null) },
                            onClick = {
                                menu = null
                                choices.select(index)
                            },
                        )
                    }
                    choices.action?.let { action ->
                        DropdownMenuItem(text = { Text(action) }, onClick = {
                            menu = null
                            choices.select(choices.labels.size)
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ResolutionChip(label: String, selected: PlexQuality?, select: (PlexQuality?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Text(
            label,
            Modifier.clip(chipShape).background(MaterialTheme.colorScheme.primaryContainer)
                .clickable { expanded = true }.padding(9.dp, 5.dp),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelMedium,
        )
        ChipMenuAnchor {
            DropdownMenu(shape = chipShape, expanded = expanded, onDismissRequest = { expanded = false }) {
                for (quality in listOf(null) + PlexQuality.entries) {
                    DropdownMenuItem(
                        text = { Text(quality?.label ?: "Use settings") },
                        leadingIcon = { RadioButton(selected = selected == quality, onClick = null) },
                        onClick = {
                            expanded = false
                            select(quality)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AspectRatioChip(
    label: String,
    selectedMode: Int,
    selectMode: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedOption = VIDEO_ASPECT_RATIO_OPTIONS.firstOrNull { it.id == selectedMode }
    val display = if (selectedOption?.label != null && selectedOption.label != label) {
        "$label → ${selectedOption.label}"
    } else {
        label
    }
    Box {
        Text(
            display,
            Modifier.clip(chipShape).background(MaterialTheme.colorScheme.primaryContainer)
                .clickable { expanded = true }.padding(9.dp, 5.dp),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            style = MaterialTheme.typography.labelMedium,
        )
        ChipMenuAnchor {
            DropdownMenu(shape = chipShape, expanded = expanded, onDismissRequest = { expanded = false }) {
                val autoLabel = stringResource(R.string.video_field_order_auto)
                for (option in VIDEO_ASPECT_RATIO_OPTIONS) {
                    DropdownMenuItem(
                        text = { Text(option.label ?: autoLabel) },
                        leadingIcon = { RadioButton(selected = selectedMode == option.id, onClick = null) },
                        onClick = {
                            expanded = false
                            selectMode(option.id)
                        },
                    )
                }
            }
        }
    }
}

@UnstableApi
@Composable
private fun DeinterlaceChip(
    selectedMode: DeinterlaceMode,
    selectMode: (DeinterlaceMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val active = selectedMode != DeinterlaceMode.OFF
    Box {
        Text(
            "Deinterlacing",
            Modifier.clip(chipShape)
                .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable { expanded = true }.padding(9.dp, 5.dp),
            color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.labelMedium,
        )
        ChipMenuAnchor {
            DropdownMenu(shape = chipShape, expanded = expanded, onDismissRequest = { expanded = false }) {
                for (mode in DeinterlaceMode.entries) {
                    DropdownMenuItem(
                        text = { Text(stringResource(mode.label)) },
                        leadingIcon = { RadioButton(selected = selectedMode == mode, onClick = null) },
                        onClick = {
                            expanded = false
                            selectMode(mode)
                        },
                    )
                }
            }
        }
    }
}

private fun formatVideoAspectRatio(video: Format?, videoSize: VideoSize?): String? {
    val (w, h, par) = when {
        video != null && video.width > 0 && video.height > 0 -> {
            val ratio = video.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
            if (video.rotationDegrees % 180 != 0) {
                Triple(video.height, video.width, 1f / ratio)
            } else {
                Triple(video.width, video.height, ratio)
            }
        }
        videoSize != null && videoSize.width > 0 && videoSize.height > 0 -> {
            Triple(videoSize.width, videoSize.height, videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f)
        }
        else -> return null
    }
    val dar = (w * par) / h
    if (!dar.isFinite() || dar <= 0f) return null
    val matched = COMMON_ASPECT_RATIO_LABELS.minByOrNull { (_, ratio) -> kotlin.math.abs(dar - ratio) / ratio }
    if (matched != null && kotlin.math.abs(dar - matched.second) / matched.second <= 0.015f) {
        return matched.first
    }
    return "${String.format(java.util.Locale.US, "%.2f", dar)}:1"
}

private fun resolutionLabel(video: Format?, original: RemoteCatalog.PlaybackMetadata?): String? {
    if (video == null || video.width <= 0 || video.height <= 0) return null
    val output = "${video.width} × ${video.height}"
    val source = original?.details?.resolution
    return if (source.isNullOrBlank() || source == output) output else "$source → $output"
}

private fun formatFps(fps: Double): String = String.format(java.util.Locale.US, "%.2f", fps)

private fun formatBitrateBps(bps: Int): String? = when {
    bps >= 1_000_000 -> String.format(java.util.Locale.US, "%.1f Mbps", bps / 1_000_000.0)
    bps >= 1_000 -> "${(bps + 500) / 1_000} kbps"
    bps > 0 -> "$bps bps"
    else -> null
}

@UnstableApi
private fun formatBitrate(format: Format): String? {
    val bps = format.averageBitrate.takeIf { it > 0 }
        ?: format.peakBitrate.takeIf { it > 0 }
        ?: format.bitrate.takeIf { it > 0 }
        ?: return null
    return formatBitrateBps(bps)
}

@UnstableApi
private fun formatLabels(video: Format?, audio: Format?, original: RemoteCatalog.PlaybackMetadata? = null, includeResolution: Boolean = true) = buildList {
    fun codec(mime: String) = when (mime) {
        "audio/mp4a-latm" -> "AAC"
        "video/avc" -> "H264"
        else -> mime.substringAfter('/').uppercase()
    }
    fun paired(source: String?, output: String) = if (source.isNullOrBlank() || source == output) output else "$source → $output"
    video?.let {
        if (includeResolution) resolutionLabel(it, original)?.let { label -> add(label) }
        it.sampleMimeType?.let { mime -> add(paired(original?.details?.videoCodec, codec(mime))) }
        if (it.frameRate > 0) add("${formatFps(it.frameRate.toDouble())} fps")
        formatBitrate(it)?.let(::add)
        it.colorInfo?.let { color ->
            if (color.isDataSpaceValid) addAll(color.toLogString().split('/').take(3))
            if (color.isBitdepthValid) {
                if (color.lumaBitdepth == color.chromaBitdepth) {
                    add("${color.lumaBitdepth}-bit")
                } else {
                    add("${color.lumaBitdepth}-bit luma")
                    add("${color.chromaBitdepth}-bit chroma")
                }
            }
        }
    }
    audio?.let {
        it.sampleMimeType?.let { mime -> add(paired(original?.details?.audioCodec, codec(mime))) }
        if (it.channelCount > 0) add("${it.channelCount} ch")
        if (it.sampleRate > 0) add("${it.sampleRate} Hz")
        formatBitrate(it)?.let(::add)
    }
}

@UnstableApi
internal suspend fun SeekPlayerView.showPlaybackStats(player: () -> ExoPlayer?) {
    val density = resources.displayMetrics.density
    val margin = (12 * density).roundToInt()
    val padding = (8 * density).roundToInt()
    val label = TextView(context).apply {
        visibility = View.GONE
        setTextColor(android.graphics.Color.WHITE)
        setBackgroundColor(0xB8000000.toInt())
        typeface = Typeface.MONOSPACE
        textSize = 11f
        setPadding(padding, padding, padding, padding)
        setOnApplyWindowInsetsListener { view, insets ->
            val safe = insets.getInsets(PlatformInsets.Type.systemBars() or PlatformInsets.Type.displayCutout())
            val params = view.layoutParams as FrameLayout.LayoutParams
            params.setMargins(margin + safe.left, margin + safe.top, margin + safe.right, margin + safe.bottom)
            view.layoutParams = params
            insets
        }
    }
    addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    label.requestApplyInsets()
    try {
        while (true) {
            val exo = player()
            val counters = exo?.videoDecoderCounters
            counters?.ensureUpdated()
            val beforeRendered = counters?.renderedOutputBufferCount ?: 0
            val beforeDecoded = counters?.let { it.renderedOutputBufferCount + it.droppedBufferCount + it.skippedOutputBufferCount - it.droppedInputBufferCount } ?: 0
            val start = SystemClock.elapsedRealtime()
            delay(1000)
            if (exo == null || player() !== exo || counters == null || counters !== exo.videoDecoderCounters) {
                label.visibility = View.GONE
                continue
            }
            counters.ensureUpdated()
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
            val rendered = counters.renderedOutputBufferCount
            val decoded = rendered + counters.droppedBufferCount + counters.skippedOutputBufferCount - counters.droppedInputBufferCount
            val renderedDelta = (rendered - beforeRendered).coerceAtLeast(0)
            val decodedDelta = (decoded - beforeDecoded).coerceAtLeast(0)
            val fps = renderedDelta * 1000.0 / elapsed
            val decodeFps = decodedDelta * 1000.0 / elapsed
            label.visibility = View.VISIBLE
            label.text = buildString {
                appendLine(formatLabels(exo.videoFormat, exo.audioFormat).joinToString(" · "))
                val rate = if (decodedDelta > renderedDelta) "${formatFps(fps)} fps (${formatFps(decodeFps)} dec)" else "${formatFps(fps)} fps"
                appendLine("$rate · $rendered rendered · ${counters.droppedBufferCount} dropped")
                append("${counters.skippedOutputBufferCount} skipped · ${exo.totalBufferedDuration} ms buffered")
            }
        }
    } finally {
        removeView(label)
    }
}
