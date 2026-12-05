package com.hippo.ehviewer.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import android.os.Process
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.inspector.frame.FrameExtractor
import com.ehviewer.core.files.toUri
import com.ehviewer.core.util.withIOContext
import com.google.common.util.concurrent.MoreExecutors
import com.hippo.ehviewer.image.hdr.DirectPixels
import com.hippo.ehviewer.image.hdr.StillExportQuality
import com.hippo.ehviewer.image.hdr.StillExportTarget
import com.hippo.ehviewer.image.hdr.fileExtension
import com.hippo.ehviewer.image.hdr.writeResolved
import com.hippo.ehviewer.jni.beginNativeExportPixels
import com.hippo.ehviewer.jni.captureExportBitmap
import com.hippo.ehviewer.jni.encodeHlgFrameJxl
import com.hippo.ehviewer.jni.endNativeReaderPixels
import com.hippo.ehviewer.jni.releaseNativeReaderPixels
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.awaitPickerReturn
import com.hippo.ehviewer.util.displayPath
import java.io.File
import java.util.Locale
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private val frameQuality = StillExportQuality(1, .5f, 95, false)

/** Decode the source at the requested playback position, independently of the display effects. */
@UnstableApi
internal suspend fun saveVideoFrame(
    context: Context,
    item: MediaItem,
    name: String,
    positionMs: Long,
    expectHdr: Boolean,
    onPickerError: suspend (Int) -> Unit,
): String? {
    val builder = FrameExtractor.Builder(context.applicationContext, item.buildUpon().setSubtitleConfigurations(emptyList()).build())
        .setMediaCodecSelector(MediaCodecSelector.DEFAULT)
    if (Build.VERSION.SDK_INT >= 34) builder.setExtractHdrFrames(true)
    val uri = item.localConfiguration?.uri
    if (uri?.scheme == StreamDocDataSource.URI_SCHEME) {
        // A second seek must not disturb the player's read-ahead lane.
        val token = StreamDocDataSource.tokenFrom(uri)
        val openSource = withIOContext { StreamDocumentRegistry.get(token)?.openSource }
        checkNotNull(openSource) { "Video stream is no longer available" }
        val streamFactory = StreamDocDataSource.Factory(fixedToken = token, openIndependentSource = openSource)
        builder.setMediaSourceFactory(
            DefaultMediaSourceFactory(context.applicationContext)
                .setDataSourceFactory(DefaultDataSource.Factory(context.applicationContext, streamFactory)),
        )
    }
    val frame = builder.build().use { extractor ->
        checkNotNull(
            withTimeoutOrNull(25_000L) {
                val future = extractor.getFrame(positionMs)
                suspendCancellableCoroutine<FrameExtractor.Frame> { continuation ->
                    future.addListener({ continuation.resumeWith(runCatching { future.get() }) }, MoreExecutors.directExecutor())
                    continuation.invokeOnCancellation { future.cancel(true) }
                }
            },
        ) { "Video frame extraction timed out" }
    }
    val hdr = Build.VERSION.SDK_INT >= 34 && frame.bitmap.colorSpace == ColorSpace.get(ColorSpace.Named.BT2020_HLG)
    check(!expectHdr || hdr) { "HDR frame extraction returned SDR" }
    val target = if (hdr) StillExportTarget.JxlHlg else StillExportTarget.Jpeg
    check(target.available) { "Video frame export target is unavailable" }
    val stem = FileUtils.getNameFromFilename(name)?.takeIf { it.isNotBlank() } ?: "video"
    val seconds = frame.presentationTimeMs.coerceAtLeast(0) / 1000
    val timecode = String.format(Locale.ROOT, "%02d-%02d-%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    val filename = FileUtils.sanitizeFilename("${stem}_frame_$timecode.${target.fileExtension()}")
    val directory = with(context) { BrowseSaveAs.pickConvertDirectory(onPickerError) } ?: return null
    with(context) { awaitPickerReturn() }
    return withIOContext {
        val encoded = File.createTempFile("video-frame-", ".${target.fileExtension()}", context.cacheDir)
        try {
            val ok = if (hdr) {
                encodeHlgFrameJxl(frame.bitmap, encoded.absolutePath) == 0
            } else {
                writeVideoFrameJpeg(frame.bitmap, encoded)
            }
            check(ok && encoded.length() > 0) { "Unable to encode the video frame" }
            val path = BrowseSaveAs.writeConvertFile(directory, filename, encoded)
            path.toUri().displayPath ?: path.toString()
        } finally {
            encoded.delete()
        }
    }
}

private fun writeVideoFrameJpeg(bitmap: Bitmap, out: File): Boolean {
    if (!Process.is64Bit()) {
        return out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, frameQuality.codecQuality, it) }
    }
    val handle = beginNativeExportPixels(false)
    if (handle == 0L) return false
    try {
        val captured = captureExportBitmap(bitmap)
        val native = endNativeReaderPixels(handle)
        if (captured == null || native == null || bitmap.config != Bitmap.Config.ARGB_8888) return false
        val pixels = DirectPixels(
            captured, bitmap.width, bitmap.height, f16 = false, isHdr = false, gamut = 0,
            premultiplied = bitmap.isPremultiplied, nativePixels = native, sourceBitDepth = 8,
        )
        return pixels.writeResolved(StillExportTarget.Jpeg, out, frameQuality)
    } finally {
        releaseNativeReaderPixels(handle)
    }
}
