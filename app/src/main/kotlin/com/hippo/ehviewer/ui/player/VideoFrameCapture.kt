package com.hippo.ehviewer.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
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
import com.hippo.ehviewer.jni.encodeYuv10FrameJxl
import com.hippo.ehviewer.jni.endNativeReaderPixels
import com.hippo.ehviewer.jni.releaseNativeReaderPixels
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import com.hippo.ehviewer.library.VideoDirectLinkByteSource
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.ui.main.BrowseSaveAs
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.awaitPickerReturn
import com.hippo.ehviewer.util.displayPath
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

private val frameQuality = StillExportQuality(1, .5f, 95, false)
private const val FRAME_EXTRACT_RANDOM_BYTES = VideoDirectLinkByteSource.SEEK_STARTUP_CHUNK
private const val FRAME_EXTRACT_SEQ_BYTES = 2 * 1024 * 1024
private const val IMAGE_FORMAT_YCBCR_P010 = 54
private const val COLOR_FORMAT_YUV_P010 = 54
private const val P010_DECODE_TIMEOUT_MS = 15_000L
private const val P010_DEQUEUE_TIMEOUT_US = 10_000L
private const val P010_REORDER_RUNWAY_US = 500_000L
private const val P010_PTS_TOLERANCE_US = 16_000L
private val rejectedP010Decoders = ConcurrentHashMap.newKeySet<String>()

/**
 * Network source for frame extraction: serves bytes already buffered in the live
 * player's [VideoDirectLinkByteSource] with zero network I/O and zero impact on
 * playback prefetch, and lazily opens an adaptive [ReadAheadArchiveByteSource] only
 * on cache misses (256 KiB for random probes, pipelined 4 MiB for sequential moov/Cues/GOP).
 */
private class FrameGrabNetworkByteSource(
    private val token: String,
    private val openSource: () -> ArchiveByteSource,
    knownSize: Long,
) : ArchiveByteSource {
    private val lock = Any()
    private var fallback: ArchiveByteSource? = null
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

    private fun ensureFallback(): ArchiveByteSource = synchronized(lock) {
        check(!closed) { "Frame capture source is closed" }
        fallback ?: ReadAheadArchiveByteSource(
            inner = openSource(),
            sequentialWindow = FRAME_EXTRACT_SEQ_BYTES,
            randomWindow = FRAME_EXTRACT_RANDOM_BYTES,
            preferSequential = true,
            pipeline = false,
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

private data class EncodedVideoFrame(
    val file: File,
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
    videoFormat: Format? = null,
    onPickerError: suspend (Int) -> Unit,
): String? {
    // Fast direct 10-bit P010 path for HDR: preserves exact PQ or HLG transfer codes
    // without Media3 FrameExtractor's GL PQ->HLG conversion or throwaway frame-0 decode.
    if (expectHdr && StillExportTarget.JxlHlg.available) {
        val directHdr = extractHdrP010ToJxl(context, item, positionMs, videoFormat)
        if (directHdr != null) {
            try {
                val filename = buildFrameFilename(name, directHdr.presentationTimeMs, StillExportTarget.JxlHlg.fileExtension())
                val directory = with(context) { BrowseSaveAs.pickConvertDirectory(onPickerError) } ?: return null
                with(context) { awaitPickerReturn() }
                return withIOContext {
                    val path = BrowseSaveAs.writeConvertFile(directory, filename, directHdr.file)
                    path.toUri().displayPath ?: path.toString()
                }
            } finally {
                directHdr.file.delete()
            }
        }
    }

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
        val filename = buildFrameFilename(name, frame.presentationTimeMs, target.fileExtension())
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

private fun buildFrameFilename(name: String, presentationTimeMs: Long, extension: String): String {
    val stem = FileUtils.getNameFromFilename(name)?.takeIf { it.isNotBlank() } ?: "video"
    val seconds = presentationTimeMs.coerceAtLeast(0) / 1000
    val timecode = String.format(Locale.ROOT, "%02d-%02d-%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    return FileUtils.sanitizeFilename("${stem}_frame_$timecode.$extension")
}

/**
 * Direct 10-bit HDR frame extraction via [MediaExtractor] + hardware [MediaCodec] ->
 * raw `YCBCR_P010` -> native BT.2020 YCbCr->RGB -> JXL.
 *
 * Preserves the source transfer function (PQ cICP 16 or HLG cICP 18) with zero
 * transfer-function round-trip and skips ExoPlayer / GL / frame-0 warm-up.
 * Returns null when the stream or decoder cannot expose 10-bit P010 (e.g. Dolby Vision
 * Profile 5 without an HDR10/HLG base layer), letting the caller fall back to [FrameExtractor].
 */
@UnstableApi
private suspend fun extractHdrP010ToJxl(
    context: Context,
    item: MediaItem,
    positionMs: Long,
    videoFormat: Format?,
): EncodedVideoFrame? = withIOContext {
    val uri = item.localConfiguration?.uri ?: return@withIOContext null
    val extractor = MediaExtractor()
    var networkSource: FrameGrabNetworkByteSource? = null
    try {
        when (uri.scheme) {
            StreamDocDataSource.URI_SCHEME -> {
                val token = StreamDocDataSource.tokenFrom(uri)
                val entry = StreamDocumentRegistry.get(token) ?: return@withIOContext null
                val openSource = entry.openSource ?: return@withIOContext null
                val source = FrameGrabNetworkByteSource(token, openSource, entry.sizeBytes)
                networkSource = source
                extractor.setDataSource(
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
                extractor.setDataSource(path)
            }
            else -> extractor.setDataSource(context.applicationContext, uri, null)
        }

        var trackIndex = -1
        var trackFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/")) {
                trackIndex = i
                trackFormat = fmt
                break
            }
        }
        if (trackIndex < 0 || trackFormat == null) return@withIOContext null
        extractor.selectTrack(trackIndex)

        var codecMime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return@withIOContext null
        if (codecMime == MimeTypes.VIDEO_DOLBY_VISION) {
            // Decode the compatible HDR10/HLG base layer (e.g. HEVC for DV Profile 7/8).
            // DV Profile 5 has no standard base layer -> fall back to FrameExtractor.
            val altMime = videoFormat?.let { MediaCodecUtil.getAlternativeCodecMimeType(it) }
                ?: return@withIOContext null
            codecMime = altMime
            trackFormat.setString(MediaFormat.KEY_MIME, altMime)
            if (trackFormat.containsKey(MediaFormat.KEY_PROFILE)) trackFormat.removeKey(MediaFormat.KEY_PROFILE)
            if (trackFormat.containsKey(MediaFormat.KEY_LEVEL)) trackFormat.removeKey(MediaFormat.KEY_LEVEL)
        }

        val trackWidth = trackFormat.getInteger(MediaFormat.KEY_WIDTH, videoFormat?.width ?: 0)
        val trackHeight = trackFormat.getInteger(MediaFormat.KEY_HEIGHT, videoFormat?.height ?: 0)
        if (trackWidth <= 0 || trackHeight <= 0) return@withIOContext null
        val rotation = trackFormat.getInteger(MediaFormat.KEY_ROTATION, videoFormat?.rotationDegrees ?: 0)

        // ByteBuffer mode only (never ImageReader Surface: Qualcomm/vendor Gralloc can
        // negotiate UBWC-compressed tiled P010 on Surfaces and expose raw tiles to CPU).
        val candidates = findP010ByteBufferDecoders(codecMime, trackWidth, trackHeight)
        if (candidates.isEmpty()) return@withIOContext null

        val targetUs = positionMs.coerceAtLeast(0L) * 1_000L
        for (decoderName in candidates) {
            currentCoroutineContext().ensureActive()
            val decoded = decodeP010WithDecoder(
                context = context,
                extractor = extractor,
                trackFormat = MediaFormat(trackFormat),
                videoFormat = videoFormat,
                codecMime = codecMime,
                decoderName = decoderName,
                targetUs = targetUs,
                rotation = rotation,
            )
            if (decoded != null) return@withIOContext decoded
        }
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { extractor.release() }
        runCatching { networkSource?.close() }
    }
}

@UnstableApi
private suspend fun decodeP010WithDecoder(
    context: Context,
    extractor: MediaExtractor,
    trackFormat: MediaFormat,
    videoFormat: Format?,
    codecMime: String,
    decoderName: String,
    targetUs: Long,
    rotation: Int,
): EncodedVideoFrame? {
    val rejectKey = "$codecMime:$decoderName"
    var codec: MediaCodec? = null
    var outFile: File? = null
    try {
        val decoder = MediaCodec.createByCodecName(decoderName)
        codec = decoder
        trackFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT_YUV_P010)
        val configuredP010 = runCatching {
            decoder.configure(trackFormat, null, null, 0)
        }.isSuccess
        if (!configuredP010) {
            decoder.reset()
            trackFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            decoder.configure(trackFormat, null, null, 0)
        }
        decoder.start()

        extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val seekStartUs = extractor.sampleTime
        Log.d(
            "VideoFrameCapture",
            "P010 seek targetMs=${targetUs / 1000} keyframeMs=${seekStartUs / 1000} deltaMs=${(targetUs - seekStartUs) / 1000} decoder=$decoderName",
        )

        var outputFormat: MediaFormat? = null
        var inputDone = false
        var queuedFrames = 0
        var verifiedP010 = false
        val info = MediaCodec.BufferInfo()
        val deadlineNs = System.nanoTime() + P010_DECODE_TIMEOUT_MS * 1_000_000L

        while (System.nanoTime() < deadlineNs) {
            currentCoroutineContext().ensureActive()
            if (!inputDone) {
                val inIndex = decoder.dequeueInputBuffer(P010_DEQUEUE_TIMEOUT_US)
                if (inIndex >= 0) {
                    val inBuf = decoder.getInputBuffer(inIndex) ?: return null
                    val sampleSize = extractor.readSampleData(inBuf, 0)
                    val sampleTime = extractor.sampleTime
                    if (sampleSize < 0 || sampleTime < 0L || (queuedFrames > 0 && sampleTime > targetUs + P010_REORDER_RUNWAY_US)) {
                        decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        decoder.queueInputBuffer(inIndex, 0, sampleSize, sampleTime, flags)
                        queuedFrames++
                        extractor.advance()
                    }
                }
            }

            val outIndex = decoder.dequeueOutputBuffer(info, P010_DEQUEUE_TIMEOUT_US)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    outputFormat = decoder.outputFormat
                    // Fast reject if the decoder explicitly downgraded to non-P010 in ByteBuffer mode.
                    val outColorFmt = outputFormat.getInteger(MediaFormat.KEY_COLOR_FORMAT, -1)
                    if (outColorFmt != -1 && outColorFmt != COLOR_FORMAT_YUV_P010 &&
                        outColorFmt != MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    ) {
                        rejectedP010Decoders.add(rejectKey)
                        Log.d("VideoFrameCapture", "Decoder $decoderName output colorFormat=$outColorFmt (not P010), trying next")
                        return null
                    }
                }
                outIndex >= 0 -> {
                    val isEos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val hasFrame = info.size > 0
                    val matched = hasFrame && (info.presentationTimeUs >= targetUs - P010_PTS_TOLERANCE_US || isEos)
                    if (!matched) {
                        // Verify P010 on the very first decoded frame so a decoder that silently
                        // downgrades to 8-bit YUV_420_888 is rejected immediately instead of
                        // decoding the entire GOP first.
                        if (hasFrame && !verifiedP010) {
                            val probeImage = decoder.getOutputImage(outIndex)
                            val ok = probeImage != null &&
                                probeImage.format == IMAGE_FORMAT_YCBCR_P010 &&
                                probeImage.planes.size >= 3 &&
                                probeImage.planes[0].pixelStride >= 2
                            val fmt = probeImage?.format
                            runCatching { probeImage?.close() }
                            decoder.releaseOutputBuffer(outIndex, false)
                            if (!ok) {
                                rejectedP010Decoders.add(rejectKey)
                                Log.d("VideoFrameCapture", "Decoder $decoderName first frame format=$fmt (need P010), trying next")
                                return null
                            }
                            verifiedP010 = true
                        } else {
                            decoder.releaseOutputBuffer(outIndex, false)
                        }
                        if (isEos) break
                        continue
                    }

                    val transfer = resolveCicpTransfer(outputFormat, trackFormat, videoFormat)
                    if (transfer != 16 && transfer != 18) {
                        decoder.releaseOutputBuffer(outIndex, false)
                        return null
                    }
                    val fullRange = resolveFullRange(outputFormat, trackFormat, videoFormat)

                    val image: Image? = decoder.getOutputImage(outIndex)
                    try {
                        if (image == null || image.format != IMAGE_FORMAT_YCBCR_P010 || image.planes.size < 3) {
                            rejectedP010Decoders.add(rejectKey)
                            Log.d("VideoFrameCapture", "Decoder $decoderName output image format=${image?.format} (need P010), trying next")
                            return null
                        }
                        val planes = image.planes
                        if (planes[0].pixelStride < 2 || planes[1].pixelStride < 2 || planes[2].pixelStride < 2) {
                            rejectedP010Decoders.add(rejectKey)
                            Log.d("VideoFrameCapture", "Decoder $decoderName pixelStride=${planes[0].pixelStride} (not 10-bit), trying next")
                            return null
                        }
                        val crop = image.cropRect
                        val cropLeft = crop.left.coerceAtLeast(0)
                        val cropTop = crop.top.coerceAtLeast(0)
                        val cropW = crop.width().takeIf { it > 0 } ?: image.width
                        val cropH = crop.height().takeIf { it > 0 } ?: image.height
                        val encoded = File.createTempFile("video-frame-", ".jxl", context.cacheDir)
                        outFile = encoded
                        val rc = encodeYuv10FrameJxl(
                            planes[0].buffer.slice(),
                            planes[0].rowStride,
                            planes[0].pixelStride,
                            planes[1].buffer.slice(),
                            planes[1].rowStride,
                            planes[1].pixelStride,
                            planes[2].buffer.slice(),
                            planes[2].rowStride,
                            planes[2].pixelStride,
                            cropLeft,
                            cropTop,
                            cropW,
                            cropH,
                            fullRange,
                            transfer,
                            rotation,
                            encoded.absolutePath,
                        )
                        if (rc != 0 || encoded.length() <= 0L) {
                            Log.d("VideoFrameCapture", "encodeYuv10FrameJxl failed rc=$rc for $decoderName")
                            encoded.delete()
                            outFile = null
                            return null
                        }
                        val result = EncodedVideoFrame(encoded, info.presentationTimeUs.coerceAtLeast(0L) / 1_000L)
                        outFile = null // ownership transferred to caller
                        return result
                    } finally {
                        runCatching { image?.close() }
                        runCatching { decoder.releaseOutputBuffer(outIndex, false) }
                    }
                }
            }
        }
        return null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Log.d("VideoFrameCapture", "P010 decode failed on $decoderName: ${e.message}")
        return null
    } finally {
        runCatching { outFile?.delete() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
    }
}

private fun findP010ByteBufferDecoders(mime: String, width: Int, height: Int): List<String> {
    val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
    return list.codecInfos
        .asSequence()
        .filter { !it.isEncoder && "$mime:${it.name}" !in rejectedP010Decoders && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
        .mapNotNull { info ->
            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: return@mapNotNull null
            val supportsSize = caps.videoCapabilities?.isSizeSupported(width, height) ?: true
            if (!supportsSize) return@mapNotNull null
            val formats = caps.colorFormats
            val hasP010 = COLOR_FORMAT_YUV_P010 in formats
            val hasFlex = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible in formats
            if (!hasP010 && !hasFlex) return@mapNotNull null
            val rank = when {
                info.isHardwareAccelerated && hasP010 -> 0
                !info.isHardwareAccelerated && hasP010 -> 1
                info.isHardwareAccelerated -> 2
                else -> 3
            }
            rank to info.name
        }
        .sortedBy { it.first }
        .map { it.second }
        .distinct()
        .take(3)
        .toList()
}

private fun resolveCicpTransfer(
    outputFormat: MediaFormat?,
    trackFormat: MediaFormat?,
    videoFormat: Format?,
): Int? {
    for (fmt in listOf(outputFormat, trackFormat)) {
        if (fmt == null) continue
        when (fmt.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)) {
            MediaFormat.COLOR_TRANSFER_ST2084 -> return 16
            MediaFormat.COLOR_TRANSFER_HLG -> return 18
        }
    }
    return when (videoFormat?.colorInfo?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> 16
        C.COLOR_TRANSFER_HLG -> 18
        else -> null
    }
}

private fun resolveFullRange(
    outputFormat: MediaFormat?,
    trackFormat: MediaFormat?,
    videoFormat: Format?,
): Boolean {
    for (fmt in listOf(outputFormat, trackFormat)) {
        if (fmt == null) continue
        when (fmt.getInteger(MediaFormat.KEY_COLOR_RANGE, -1)) {
            MediaFormat.COLOR_RANGE_FULL -> return true
            MediaFormat.COLOR_RANGE_LIMITED -> return false
        }
    }
    return videoFormat?.colorInfo?.colorRange == C.COLOR_RANGE_FULL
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
