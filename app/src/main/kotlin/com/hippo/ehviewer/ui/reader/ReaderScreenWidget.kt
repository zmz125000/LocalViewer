package com.hippo.ehviewer.ui.reader

import android.graphics.drawable.Animatable
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.DrawableImage
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.ReaderApngDrawable
import com.hippo.ehviewer.coil.ReaderColorAnimation
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.gallery.Page
import com.hippo.ehviewer.gallery.PageStatus
import com.hippo.ehviewer.gallery.statusObserved
import com.hippo.ehviewer.image.AnimationProgress
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageTransfer
import com.hippo.ehviewer.image.simpleColorSpaceName
import com.hippo.ehviewer.util.FileUtils
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun BoxScope.ReaderScreenWidget(page: Page?, slideshow: Boolean, sourceName: String?) {
    val position by (if (slideshow) Settings.slideshowScreenWidgetPosition else Settings.readerScreenWidgetPosition).collectAsState()
    if (position !in 1..5) return
    val showClock by (if (slideshow) Settings.slideshowShowClock else Settings.readerShowClock).collectAsState()
    val useExifDate by (if (slideshow) Settings.slideshowUseExifDate else Settings.readerUseExifDate).collectAsState()
    val smallClock by (if (slideshow) Settings.slideshowSmallClock else Settings.readerSmallClock).collectAsState()
    val showImageInfo by (if (slideshow) Settings.slideshowShowImageInfo else Settings.readerShowImageInfo).collectAsState()
    val showColorSpace by (if (slideshow) Settings.slideshowShowColorSpace else Settings.readerShowColorSpace).collectAsState()
    val showExifInfo by (if (slideshow) Settings.slideshowShowExifInfo else Settings.readerShowExifInfo).collectAsState()
    val showLensModel by (if (slideshow) Settings.slideshowShowLensModel else Settings.readerShowLensModel).collectAsState()
    val useRawStrings by (if (slideshow) Settings.slideshowUseRawColorStrings else Settings.readerUseRawColorStrings).collectAsState()
    val showFileName by (if (slideshow) Settings.slideshowShowFileName else Settings.readerShowFileName).collectAsState()
    val autoAlign by (if (slideshow) Settings.slideshowWidgetAutoAlign else Settings.readerWidgetAutoAlign).collectAsState()
    if (!showClock && !showImageInfo && !showExifInfo && !showColorSpace && !showFileName) return
    val status = page?.statusObserved
    val image = (status as? PageStatus.Ready)?.image
    val metadata = image?.metadata
    val photoDate = if (useExifDate) metadata?.date?.let(::Date) else null
    val corner = remember(position, page, slideshow) { if (position == 5) Random.nextInt(1, 5) else position }
    val alignment = when (corner) {
        1 -> AbsoluteAlignment.TopLeft
        2 -> AbsoluteAlignment.TopRight
        3 -> AbsoluteAlignment.BottomLeft
        else -> AbsoluteAlignment.BottomRight
    }
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val dateFormat = remember(locale, photoDate != null) {
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, if (photoDate != null) "yEEE MMM d" else "EEE MMM d"), locale)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(lifecycleOwner, showClock, photoDate != null) {
        if (!showClock || photoDate != null) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                now = Date()
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }
    val leftCorner = corner == 1 || corner == 3
    val textAlignment = when {
        !autoAlign -> TextAlign.Center
        leftCorner -> TextAlign.Left
        else -> TextAlign.Right
    }
    val rowAlignment = when {
        !autoAlign -> Alignment.CenterHorizontally
        leftCorner -> AbsoluteAlignment.Left
        else -> AbsoluteAlignment.Right
    }
    val style = TextStyle(color = Color.White, shadow = Shadow(Color.Black, Offset(1f, 2f), 6f), textAlign = textAlignment)
    Column(
        modifier = Modifier.align(alignment).safeDrawingPadding().padding(24.dp),
        horizontalAlignment = rowAlignment,
    ) {
        if (showClock) {
            val date = photoDate ?: now
            val timeText = DateFormat.getTimeFormat(context).format(date)
            val dateText = dateFormat.format(date)
            if (smallClock) {
                Text(
                    "$dateText · $timeText",
                    style = style,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                )
            } else {
                val compactClock = showExifInfo || showImageInfo || showColorSpace || showFileName
                Text(
                    timeText,
                    style = style,
                    fontSize = if (compactClock) 32.sp else 52.sp,
                    lineHeight = if (compactClock) 40.sp else 60.sp,
                )
                Text(
                    dateText,
                    style = style,
                    fontSize = if (compactClock) 16.sp else 20.sp,
                    lineHeight = if (compactClock) 22.sp else 26.sp,
                )
            }
        }
        if (showExifInfo && metadata != null) {
            metadata.cameraModel?.let { Text(it, style = style, fontSize = 16.sp, lineHeight = 22.sp) }
            if (showLensModel) {
                metadata.lensModel?.let { Text(it, style = style, fontSize = 16.sp, lineHeight = 22.sp) }
            }
        }
        if (showImageInfo && metadata != null) {
            val dimensions = if (metadata.width != null && metadata.height != null) "${metadata.width} × ${metadata.height}" else null
            val depth = metadata.bitDepth?.let { stringResource(R.string.slideshow_info_bit_depth, it) }
            val extension = (metadata.loadedExtension ?: sourceName?.substringAfterLast('.', ""))?.takeIf { it.isNotBlank() }?.uppercase(Locale.ROOT)
            val fileSize = metadata.fileSize?.takeIf { it > 0 }?.let(FileUtils::humanReadableByteCount)
            val imageInfo = listOfNotNull(dimensions, depth, extension, fileSize).joinToString(" · ")
            if (imageInfo.isNotEmpty()) Text(imageInfo, style = style, fontSize = 16.sp, lineHeight = 22.sp)
            if (metadata.animated) AnimationInfo(image, style)
        }
        if (showExifInfo && metadata != null) {
            val number = remember(locale) { DecimalFormat("0.####") }
            val camera = listOfNotNull(
                metadata.aperture?.let { "f/${number.format(it)}" },
                metadata.exposureSeconds?.let {
                    if (it < 0.5) "1/${number.format(ceil(1.0 / it))}" else number.format(it)
                },
                metadata.iso?.let { stringResource(R.string.slideshow_info_iso, it) },
                (metadata.focalLength35mm?.toDouble() ?: metadata.focalLength)?.let {
                    stringResource(R.string.slideshow_info_focal_length, number.format(it))
                },
            ).joinToString(" · ")
            if (camera.isNotEmpty()) Text(camera, style = style, fontSize = 16.sp, lineHeight = 22.sp)
        }
        if (showColorSpace && metadata != null) {
            val colorSpace = metadata.colorSpace?.trim()?.takeUnless { it.isEmpty() || it.equals("Unknown", ignoreCase = true) }?.let {
                if (useRawStrings) it else simpleColorSpaceName(it)
            }
            val dynamicRange = metadata.hdr?.let { if (it) "HDR" else "SDR" }
            val transfer = if (useRawStrings) {
                metadata.rawTransfer ?: metadata.transfer?.name
            } else {
                when (metadata.transfer) {
                    ImageTransfer.PQ -> "PQ"
                    ImageTransfer.HLG -> "HLG"
                    ImageTransfer.SRGB -> "sRGB"
                    ImageTransfer.LINEAR -> stringResource(R.string.slideshow_info_transfer_linear)
                    ImageTransfer.GAIN_MAP -> stringResource(R.string.slideshow_info_transfer_gain_map)
                    null -> null
                }
            }
            val animated = if (metadata.animated) stringResource(R.string.slideshow_info_animated) else null
            val colorInfo = listOfNotNull(colorSpace, dynamicRange, transfer, animated).joinToString(" · ")
            if (colorInfo.isNotEmpty()) Text(colorInfo, style = style, fontSize = 16.sp, lineHeight = 22.sp)
        }
        if (showFileName) {
            sourceName?.replace('\\', '/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = style, fontSize = 16.sp, lineHeight = 22.sp)
            }
        }
    }
}

@Composable
private fun AnimationInfo(image: Image, style: TextStyle) {
    val drawable = (image.innerImage as? DrawableImage)?.drawable as? Animatable ?: return
    val owner = LocalLifecycleOwner.current
    var progress by remember(image) { mutableStateOf<AnimationProgress?>(null) }
    LaunchedEffect(image, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val timing = when (drawable) {
                is ReaderColorAnimation, is ReaderApngDrawable -> null
                else -> withContext(Dispatchers.IO) { image.platformAnimationTiming } ?: return@repeatOnLifecycle
            }
            while (true) {
                progress = when (drawable) {
                    is ReaderColorAnimation -> drawable.progress
                    is ReaderApngDrawable -> drawable.frameSeqDecoder.let { decoder ->
                        val index = decoder.frameIndex
                        val count = decoder.frameCount
                        if (index in 0 until count) {
                            decoder.getFrame(index)?.let { AnimationProgress(index + 1, count, it.frameDuration) }
                        } else {
                            null
                        }
                    }
                    else -> {
                        val start = image.animationStartedAt
                        if (start == 0L) null else timing?.progress(SystemClock.uptimeMillis() - start, !drawable.isRunning)
                    }
                }
                val interval = if (drawable.isRunning) (progress?.delayMs?.div(2) ?: 50).coerceIn(16, 100) else 250
                delay(interval.toLong())
            }
        }
    }
    progress?.let { Text(it.label, style = style, fontSize = 16.sp, lineHeight = 22.sp) }
}
