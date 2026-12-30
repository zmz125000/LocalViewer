package com.hippo.ehviewer.ui

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.serverDisplayPath
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.SeekPlayerView
import com.hippo.ehviewer.ui.reader.readerSettingsSheetBox
import com.hippo.ehviewer.ui.theme.EhTheme
import com.hippo.ehviewer.webdav.remoteCatalog
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoPlaybackOverlay(
    player: () -> ExoPlayer?,
    source: () -> InternalVideoSource?,
    view: SeekPlayerView,
    visible: Boolean,
    dismiss: () -> Unit,
) {
    val stats by Settings.media3Stats.collectAsState()
    if (stats) PlaybackStats(player)
    if (!visible) return
    val exo = player() ?: return
    val item = exo.currentMediaItem
    val current = source()
    var video by remember(item) { mutableStateOf(exo.videoFormat) }
    var audio by remember(item) { mutableStateOf(exo.audioFormat) }
    fun metadata() = (current as? InternalVideoSource.WebDav)?.let { remoteCatalog.playbackMetadata(it.sourceId, it.remotePath) }
    var info by remember(item) { mutableStateOf(metadata()) }
    LaunchedEffect(item) {
        while (player() === exo && exo.currentMediaItem == item) {
            video = exo.videoFormat
            audio = exo.audioFormat
            if (info == null) info = metadata()
            delay(500)
        }
        dismiss()
    }
    val path = info?.serverPath.orEmpty().ifBlank {
        when (current) {
            is InternalVideoSource.Local -> current.path
            is InternalVideoSource.Smb -> current.remotePath
            is InternalVideoSource.WebDav -> current.remotePath.serverDisplayPath()
            null -> item?.localConfiguration?.uri?.path.orEmpty()
        }
    }
    val name = info?.serverFileName.orEmpty().ifBlank {
        current?.displayName ?: exo.mediaMetadata.title?.toString() ?: path.substringAfterLast('/')
    }
    EhTheme(useDarkTheme = true, applySystemBarAppearance = false) {
        ModalBottomSheet(
            onDismissRequest = dismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            scrimColor = Color.Transparent,
            dragHandle = null,
            contentWindowInsets = { WindowInsets() },
        ) {
            Column(
                Modifier.readerSettingsSheetBox().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    FramePreview(view.videoSurfaceView as? SurfaceView, Modifier.fillMaxWidth(0.32f))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (label in formatLabels(video, audio)) {
                        Text(
                            label,
                            Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(8.dp)).padding(9.dp, 5.dp),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                info?.let { details ->
                    if (details.videoTitle.isNotBlank()) Text(details.videoTitle, style = MaterialTheme.typography.titleLarge)
                    val description = (listOf(details.releaseDate) + details.genres).filter(String::isNotBlank).joinToString(" · ")
                    if (description.isNotEmpty()) Text(description, style = MaterialTheme.typography.labelLarge)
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
    frame?.let { Image(it.asImageBitmap(), null, modifier.clip(RoundedCornerShape(10.dp)).aspectRatio(it.width.toFloat() / it.height)) }
}

@UnstableApi
private fun formatLabels(video: Format?, audio: Format?) = buildList {
    video?.let {
        if (it.width > 0 && it.height > 0) add("${it.width} × ${it.height}")
        it.sampleMimeType?.let { mime -> add(mime.substringAfter('/').uppercase()) }
        if (it.frameRate > 0) add("${it.frameRate} fps")
        it.colorInfo?.let { color -> add(color.toLogString()) }
    }
    audio?.let {
        it.sampleMimeType?.let { mime -> add(mime.substringAfter('/').uppercase()) }
        if (it.channelCount > 0) add("${it.channelCount} ch")
        if (it.sampleRate > 0) add("${it.sampleRate} Hz")
    }
}

@UnstableApi
@Composable
private fun PlaybackStats(player: () -> ExoPlayer?) {
    var text by remember { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val exo = player()
                val counters = exo?.videoDecoderCounters
                counters?.ensureUpdated()
                val before = counters?.renderedOutputBufferCount ?: 0
                val start = SystemClock.elapsedRealtime()
                delay(1000)
                if (exo == null || player() !== exo || counters == null || counters !== exo.videoDecoderCounters) {
                    text = ""
                    continue
                }
                counters.ensureUpdated()
                val rendered = counters.renderedOutputBufferCount
                val fps = (rendered - before) * 1000.0 / (SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
                text = buildString {
                    appendLine(formatLabels(exo.videoFormat, exo.audioFormat).joinToString(" · "))
                    appendLine("%.1f fps · %d rendered · %d dropped".format(fps, rendered, counters.droppedBufferCount))
                    append("${counters.skippedOutputBufferCount} skipped · ${exo.totalBufferedDuration} ms buffered")
                }
            }
        }
    }
    if (text.isNotEmpty()) {
        Box(Modifier.safeDrawingPadding().padding(12.dp)) {
            Text(text, Modifier.background(Color.Black.copy(alpha = 0.72f)).padding(8.dp), color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        }
    }
}
