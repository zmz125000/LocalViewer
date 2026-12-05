package com.hippo.ehviewer.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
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
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.VideoDirectLinkByteSource
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.awaitPickerReturn
import com.hippo.ehviewer.util.displayPath
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private val frameQuality = StillExportQuality(1, .5f, 95, false)
private const val FRAME_EXTRACT_BLOCK_BYTES = VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK
private const val FRAME_EXTRACT_MAX_BLOCKS = 32

/**
 * Network source for frame extraction: serves bytes already buffered in the live
 * player's [VideoDirectLinkByteSource] with zero network I/O and zero impact on
 * playback prefetch, and lazily opens an independent 256 KiB-windowed source only
 * on cache misses (never 4-8 MiB pipeline reads).
 */
private class FrameGrabNetworkByteSource(
    private val token: String,
    private val openSource: () -> ArchiveByteSource,
    knownSize: Long,
) : ArchiveByteSource {
    private val lock = Any()
    private var fallback: VideoDirectLinkByteSource? = null
    private var closed = false
    private val knownSize = knownSize

    override val size: Long by lazy {
        knownSize.takeIf { it > 0L }
            ?: CurrentNetworkVideoPlay.cachedSource(token)?.size
            ?: ensureFallback().size
    }

    override val isRandomAccess: Boolean = true

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (len <= 0) return 0
        val cached = CurrentNetworkVideoPlay.cachedSource(token)?.readCachedOnly(offset, buf, off, len) ?: 0
        if (cached > 0) return cached
        return ensureFallback().readAt(offset, buf, off, len)
    }

    private fun ensureFallback(): VideoDirectLinkByteSource = synchronized(lock) {
        check(!closed) { "Frame capture source is closed" }
        fallback ?: VideoDirectLinkByteSource(
            demand = openSource(),
            knownSize = knownSize,
            blockSize = FRAME_EXTRACT_BLOCK_BYTES,
            maxBlocks = FRAME_EXTRACT_MAX_BLOCKS,
            prefetchAhead = 0,
            pipelineBytes = FRAME_EXTRACT_BLOCK_BYTES,
        ).also { fallback = it }
    }

    override fun close() {
        val toClose = synchronized(lock) {
            closed = true
            fallback.also { fallback = null }
        }
        runCatching { toClose?.close() }
    }
}

private data class CapturedVideoFrame(
    val bitmap: Bitmap,
    val presentationTimeMs: Long,
)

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
    val frame = if (!expectHdr) {
        extractSdrFrameWithRetriever(context, item, positionMs)
            ?: extractVideoFrame(context, item, positionMs, expectHdr = false)
    } else {
        extractVideoFrame(context, item, positionMs, expectHdr = true)
    }
    try {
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
    } finally {
        frame.bitmap.recycle()
    }
}

/**
 * Direct full-resolution SDR frame decode via [MediaMetadataRetriever] (no ExoPlayer/GL
 * cold start and no throwaway frame-0 decode). Returns null if the container/codec is not
 * supported so the caller falls back to [FrameExtractor].
 */
@UnstableApi
private suspend fun extractSdrFrameWithRetriever(
    context: Context,
    item: MediaItem,
    positionMs: Long,
): CapturedVideoFrame? = withIOContext {
    val uri = item.localConfiguration?.uri ?: return@withIOContext null
    val retriever = MediaMetadataRetriever()
    var networkSource: FrameGrabNetworkByteSource? = null
    try {
        when (uri.scheme) {
            StreamDocDataSource.URI_SCHEME -> {
                val token = StreamDocDataSource.tokenFrom(uri)
                val entry = StreamDocumentRegistry.get(token) ?: return@withIOContext null
                val openSource = entry.openSource ?: return@withIOContext null
                val source = FrameGrabNetworkByteSource(token, openSource, entry.sizeBytes)
                networkSource = source
                retriever.setDataSource(
                    object : MediaDataSource() {
                        override fun getSize(): Long = source.size
                        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                            if (position < 0L || position >= source.size) return -1
                            val n = source.readAt(position, buffer, offset, size)
                            return if (n <= 0) -1 else n
                        }
                        override fun close() = Unit
                    },
                )
            }
            "file" -> {
                val path = uri.path ?: return@withIOContext null
                retriever.setDataSource(path)
            }
            else -> retriever.setDataSource(context.applicationContext, uri)
        }
        val params = MediaMetadataRetriever.BitmapParams().apply {
            preferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = retriever.getFrameAtTime(
            positionMs.coerceAtLeast(0L) * 1_000L,
            MediaMetadataRetriever.OPTION_CLOSEST,
            params,
        ) ?: return@withIOContext null
        CapturedVideoFrame(bitmap, positionMs)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
        runCatching { networkSource?.close() }
    }
}

@UnstableApi
private suspend fun extractVideoFrame(
    context: Context,
    item: MediaItem,
    positionMs: Long,
    expectHdr: Boolean,
): CapturedVideoFrame = withIOContext {
    val appContext = context.applicationContext
    val builder = FrameExtractor.Builder(appContext, item.buildUpon().setSubtitleConfigurations(emptyList()).build())
        .setMediaCodecSelector(MediaCodecSelector.DEFAULT)
    if (expectHdr && Build.VERSION.SDK_INT >= 34) builder.setExtractHdrFrames(true)
    var networkSource: FrameGrabNetworkByteSource? = null
    try {
        val uri = item.localConfiguration?.uri
        if (uri?.scheme == StreamDocDataSource.URI_SCHEME) {
            val token = StreamDocDataSource.tokenFrom(uri)
            val entry = StreamDocumentRegistry.get(token)
            val openSource = entry?.openSource
            checkNotNull(openSource) { "Video stream is no longer available" }
            val source = FrameGrabNetworkByteSource(token, openSource, entry.sizeBytes)
            networkSource = source
            val nonClosingView = object : ArchiveByteSource {
                override val size: Long get() = source.size
                override val isRandomAccess: Boolean get() = source.isRandomAccess
                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = source.readAt(offset, buf, off, len)
                override fun close() = Unit
            }
            val streamFactory = StreamDocDataSource.Factory(fixedToken = token, openIndependentSource = { nonClosingView })
            builder.setMediaSourceFactory(
                DefaultMediaSourceFactory(appContext)
                    .setDataSourceFactory(DefaultDataSource.Factory(appContext, streamFactory)),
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
        CapturedVideoFrame(frame.bitmap, frame.presentationTimeMs)
    } finally {
        runCatching { networkSource?.close() }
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
