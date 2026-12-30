/*
 * Copyright 2022 Tarsin Norbin
 *
 * This file is part of EhViewer
 *
 * EhViewer is free software: you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * EhViewer is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with EhViewer.
 * If not, see <https://www.gnu.org/licenses/>.
 */
package com.hippo.ehviewer.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.drawable.Animatable
import android.hardware.HardwareBuffer
import android.os.Build
import android.util.Log
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.bracketCase
import coil3.BitmapImage
import coil3.DrawableImage
import coil3.Image as CoilImage
import coil3.asImage
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.request.colorSpace
import coil3.request.maxBitmapSize
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import coil3.size.SizeResolver
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.read
import com.ehviewer.core.files.toUri
import com.ehviewer.core.util.isAtLeastU
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.AnimatedWebPDrawable
import com.hippo.ehviewer.coil.BitmapImageWithExtraInfo
import com.hippo.ehviewer.coil.ColorApngDecoder
import com.hippo.ehviewer.coil.ReaderApngDrawable
import com.hippo.ehviewer.coil.ReaderColorAnimation
import com.hippo.ehviewer.coil.ReaderFrameDecoder
import com.hippo.ehviewer.coil.detectGainmap
import com.hippo.ehviewer.coil.detectQrCode
import com.hippo.ehviewer.coil.hardwareThreshold
import com.hippo.ehviewer.coil.maybeCropBorder
import com.hippo.ehviewer.coil.openReaderAnimation
import com.hippo.ehviewer.image.hdr.AppleHdr
import com.hippo.ehviewer.image.hdr.BitDepthClass
import com.hippo.ehviewer.image.hdr.HdrGainmapConvert
import com.hippo.ehviewer.image.hdr.LibDirectDecode
import com.hippo.ehviewer.image.hdr.LibDirectResult
import com.hippo.ehviewer.image.hdr.OppoProxdr
import com.hippo.ehviewer.image.hdr.PlatformBitDepth
import com.hippo.ehviewer.image.hdr.PngHdrMetadata
import com.hippo.ehviewer.image.hdr.isAvifSequence
import com.hippo.ehviewer.image.hdr.isHeicImageExtension
import com.hippo.ehviewer.image.hdr.shouldPlatformHighDepthDecode
import com.hippo.ehviewer.image.hdr.withStillInput
import com.hippo.ehviewer.jni.isGif
import com.hippo.ehviewer.jni.mmap
import com.hippo.ehviewer.jni.munmap
import com.hippo.ehviewer.jni.rewriteGifDelay
import com.hippo.ehviewer.ktbuilder.execute
import com.hippo.ehviewer.ktbuilder.imageRequest
import com.hippo.ehviewer.util.FileUtils
import eu.kanade.tachiyomi.ui.reader.setting.DecodeSizeType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.updateAndFetch
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import splitties.init.appCtx

/**
 * Coil/ImageDecoder decode + gain-map presentation metadata.
 *
 * Default path: lib convert in [com.hippo.ehviewer.image.hdr.DisplaySource] then Coil here.
 * Experimental direct path: [fromLibDirect] holds a lib-decoded [Bitmap] (no UHDR JPEG).
 */
class Image private constructor(
    image: CoilImage,
    src: ImageSource,
    /**
     * Lib-direct absolute HDR (no gain map). Combined with [hasGainmap] for window HDR.
     */
    isHdrContentDirect: Boolean = false,
    contentHdrBoostOverride: Float? = null,
    isWideGamutDirect: Boolean = false,
    /**
     * Coil 8-bit still. The reader may resample this with a draw-time shader.
     * Gain maps, deep color, animated drawables, and lib-direct bitmaps stay on
     * the platform blit.
     */
    val displayScaler: Boolean = false,
    val gpuToneMapping: com.hippo.ehviewer.image.hdr.ReaderGpuToneMapping? = null,
    private val decodedColorSpaceIsSource: Boolean = true,
    private val animationColorSpace: ColorSpace? = null,
) {
    var metadata: ImageMetadata = ImageMetadata()
        internal set

    val refcnt = AtomicInt(1)

    /**
     * Animated drawables need the source until [recycle]. Bitmap pages close it in
     * [init] so a cache-off [ByteBufferSource] does not pin the compressed file
     * for the lifetime of [PageStatus.Ready].
     */
    private var src: ImageSource? = src

    internal var animationStartedAt = 0L

    // Borrow the encoded source only while pinned. Called on IO by the info widget.
    internal val platformAnimationTiming by lazy {
        if (!pin()) return@lazy null
        try {
            this.src?.let { withStillInput(it, ::animationTiming) }
        } catch (_: Exception) {
            null
        } finally {
            unpin()
        }
    }

    fun pin() = refcnt.updateAndFetch { if (it != 0) it + 1 else 0 } != 0

    fun unpin() = (refcnt.decrementAndFetch() == 0).also { if (it) recycle() }

    val intrinsicSize = with(image) { IntSize(width, height) }
    val allocationSize = image.size
    val isColorAnimation = (image as? DrawableImage)?.drawable is ReaderColorAnimation

    /**
     * Set when [com.hippo.ehviewer.Settings.readerHiResOptimize] capped this decode,
     * or when pinch-zoom replaced that cap with a full decode.
     */
    var hiResTier: HiResTier = HiResTier.Normal
        private set

    var hiResPreviewEdge: Int = HI_RES_PREVIEW_EDGE
        private set

    fun noteHiResPreview(capped: Boolean, previewEdge: Int = HI_RES_PREVIEW_EDGE) {
        if (!capped) return
        val longEdge = maxOf(intrinsicSize.width, intrinsicSize.height)
        // Gain-map redo can replace the cap with the file frame. That is not a preview.
        if (longEdge > previewEdge + 2) return
        if (longEdge >= previewEdge - 2) {
            hiResPreviewEdge = previewEdge
            hiResTier = HiResTier.Preview
        }
    }

    fun noteHiResFull(previewEdge: Int = HI_RES_PREVIEW_EDGE) {
        val longEdge = maxOf(intrinsicSize.width, intrinsicSize.height)
        hiResTier = if (longEdge > previewEdge) HiResTier.Full else HiResTier.Normal
    }

    /**
     * LRU weight. HARDWARE bitmaps may report 0 Java bytes; animated drawables
     * are one-frame in Coil [size] but keep 2+ software frames plus the source.
     */
    val estimatedCacheBytes: Long
        get() {
            val pixels = intrinsicSize.width.toLong().coerceAtLeast(0) *
                intrinsicSize.height.toLong().coerceAtLeast(0)
            val frame = pixels * 4L
            return when (val img = innerImage) {
                is DrawableImage -> {
                    val drawable = img.drawable
                    if (drawable is ReaderColorAnimation) {
                        maxOf(img.size, drawable.estimatedBytes)
                    } else {
                        val frames = if (drawable is AnimatedWebPDrawable) 2L else 4L
                        val encoded = (drawable as? ReaderApngDrawable)?.encodedBytes ?: 0
                        maxOf(img.size, frame * frames + encoded)
                    }
                }
                else -> maxOf(allocationSize, frame)
            }
        }
    val hasQrCode = when (image) {
        is BitmapImageWithExtraInfo -> image.hasQrCode
        else -> false
    }

    /**
     * True when the platform attached an Ultra HDR / gain map (API 34+).
     * Used to enable [android.view.Window] HDR color mode while this page is composed.
     */
    val hasGainmap = when (image) {
        is BitmapImageWithExtraInfo -> image.hasGainmap
        is BitmapImage -> image.detectGainmap()
        else -> false
    }

    /**
     * HDR presentation without a gain map (lib-direct F16 / linear extended path).
     */
    val isHdrContent: Boolean = isHdrContentDirect || hasGainmap

    /**
     * Wide-gamut content (Display P3 / BT.2020 source, or Bitmap [ColorSpace.isWideGamut]).
     * Diagnostic / history; Option A session WCG is gated by [Settings.readerAdvancedColor]
     * alone (not only when this is true).
     */
    val isWideGamutContent: Boolean

    /**
     * Content HDR boost / capacity (linear), for diagnostics / future headroom.
     * Gain-map path: read-only [HdrGainmapConvert.contentPeakBoost] (never rewrite
     * [android.graphics.Gainmap.displayRatioForFullHdr]). Lib-direct: decode peak.
     * Gain-map pages leave window headroom automatic. Lib-direct F16 requests this
     * boost ([com.hippo.ehviewer.util.setReaderColorMode]).
     */
    val contentHdrBoost: Float

    var innerImage: CoilImage? = when (image) {
        is BitmapImageWithExtraInfo -> image.image
        else -> image
    }

    init {
        contentHdrBoost = when {
            contentHdrBoostOverride != null -> contentHdrBoostOverride.coerceIn(1f, 64f)
            hasGainmap -> {
                val bm = when (image) {
                    is BitmapImageWithExtraInfo -> image.image.bitmap
                    is BitmapImage -> image.bitmap
                    else -> null
                }
                // Read metadata only — rewriting displayRatioForFullHdr lifts near-blacks.
                if (bm != null) HdrGainmapConvert.contentPeakBoost(bm) else 1f
            }
            else -> 1f
        }
        isWideGamutContent = isWideGamutDirect || animationColorSpace?.isWideGamut == true || bitmapIsWideGamut(image)
        val drawable = (innerImage as? DrawableImage)?.drawable
        if (drawable is Animatable) {
            metadata = ImageMetadata(animated = true, colorSpace = animationColorSpace?.name)
        }
        // AWEBP already copied the buffer into a direct native decoder source.
        if (innerImage is BitmapImage || drawable is AnimatedWebPDrawable || drawable is ReaderColorAnimation || drawable is ReaderApngDrawable) {
            this.src?.close()
            this.src = null
        }
    }

    /**
     * GPU hint for stills we built outside Coil (lib-direct JXL/JXR/PQ-AVIF,
     * auxiliary gain maps). Coil's [BitmapFactoryDecoder] / ImageDecoder already
     * call [Bitmap.prepareToDraw] on JPEG/PNG/WebP/HEIC/UHDR.
     */
    fun prepareToDraw() {
        val bm = (innerImage as? BitmapImage)?.bitmap
        bm?.prepareToDraw()
    }

    /** Color tag fallback for formats without platform header metadata, including JXR/JXL. */
    internal val decodedColorSpace: ColorSpace?
        get() = if (decodedColorSpaceIsSource) animationColorSpace ?: (innerImage as? BitmapImage)?.bitmap?.colorSpace else null

    private fun bitmapIsWideGamut(image: CoilImage): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        val bm = when (image) {
            is BitmapImageWithExtraInfo -> image.image.bitmap
            is BitmapImage -> image.bitmap
            else -> null
        } ?: return false
        return runCatching { bm.colorSpace?.isWideGamut == true }.getOrDefault(false)
    }

    private fun recycle() {
        when (val image = innerImage!!) {
            is DrawableImage -> {
                val drawable = image.drawable
                if (drawable is ReaderColorAnimation) {
                    drawable.dispose()
                } else {
                    (drawable as? Animatable)?.stop()
                    (drawable as? AnimatedWebPDrawable)?.dispose()
                    drawable.callback = null
                }
                src?.close()
            }
            is BitmapImage -> image.bitmap.recycle()
        }
        innerImage = null
        src = null
    }

    companion object {
        /**
         * Decode target = min(screen edge) × [DecodeSizeType.scale].
         * Default 1.5x (was 4/3). [DecodeSizeType.ORIGIN] / forceOriginal → full file res.
         */
        private fun sizeResolverFor(mode: DecodeSizeType): SizeResolver {
            val scale = mode.scale ?: return SizeResolver(Size.ORIGINAL)
            return with(appCtx.resources.displayMetrics) {
                val targetSize = (minOf(widthPixels, heightPixels) * scale).roundToInt().coerceAtLeast(1)
                SizeResolver(Size(targetSize, targetSize))
            }
        }

        private fun decodeMode(forceOriginal: Boolean): DecodeSizeType {
            if (forceOriginal) return DecodeSizeType.ORIGIN
            // An explicit slideshow size takes priority over the general hi-res pipeline.
            return Settings.effectiveReaderDecodeSize()
        }

        private enum class HdrGainMapSniff {
            NONE,
            GENERIC,
            OPPO_PROXDR,
            APPLE_HDR,
        }

        /**
         * Cheap gain-map header scan (no StillRoute / lib probes). False negatives fall
         * through to post-decode [Bitmap.hasGainmap] re-ORIGIN.
         * ProXDR HEIC: trailer is after mdat — use [OppoProxdr.looksLike] tail sniff.
         */
        private fun sniffHdrGainMap(src: Either<ByteBufferSource, PathSource>): HdrGainMapSniff {
            if (!isAtLeastU) return HdrGainMapSniff.NONE
            return runCatching {
                when (src) {
                    is Either.Left -> {
                        val dup = src.value.source.asReadOnlyBuffer()
                        val n = minOf(dup.remaining(), GAINMAP_SNIFF_BYTES)
                        if (n <= 0) return@runCatching HdrGainMapSniff.NONE
                        val bytes = ByteArray(n)
                        dup.get(bytes)
                        if (Settings.readerHdrDisplay.value && AppleHdr.looksLike(bytes, n)) {
                            return@runCatching HdrGainMapSniff.APPLE_HDR
                        }
                        if (bytes.containsHdrGainMapMarker(n)) return@runCatching HdrGainMapSniff.GENERIC
                        // Trailer lives in the last 768 bytes — never copy a 20 MiB page.
                        if (Settings.readerOppoProxdr.value && OppoProxdr.looksLike(src.value.source)) {
                            return@runCatching HdrGainMapSniff.OPPO_PROXDR
                        }
                        HdrGainMapSniff.NONE
                    }
                    is Either.Right -> {
                        val path = src.value.source
                        val ext = FileUtils.getExtensionFromFilename(path.name)?.lowercase()
                            ?: FileUtils.getExtensionFromFilename(src.value.type)?.lowercase()
                        // Converted UHDR and native Ultra HDR are JPEG/AVIF/HEIC family.
                        if (ext != null && ext !in GAINMAP_EXTS) return@runCatching HdrGainMapSniff.NONE
                        if (Settings.readerOppoProxdr.value &&
                            (ext == null || isHeicImageExtension(ext)) &&
                            OppoProxdr.looksLike(path)
                        ) {
                            return@runCatching HdrGainMapSniff.OPPO_PROXDR
                        }
                        path.read {
                            val bytes = ByteArray(GAINMAP_SNIFF_BYTES)
                            val n = readAtMostTo(bytes)
                            if (n > 0 && Settings.readerHdrDisplay.value && AppleHdr.looksLike(bytes, n)) {
                                HdrGainMapSniff.APPLE_HDR
                            } else if (n > 0 && bytes.containsHdrGainMapMarker(n)) {
                                HdrGainMapSniff.GENERIC
                            } else {
                                HdrGainMapSniff.NONE
                            }
                        }
                    }
                }
            }.getOrDefault(HdrGainMapSniff.NONE)
        }

        private fun decodeOppoProxdrGainmap(
            src: Either<ByteBufferSource, PathSource>,
        ): OppoProxdr.DecodedGainmap? = when (src) {
            is Either.Right -> OppoProxdr.decodeGainmap(src.value.source)
            is Either.Left -> OppoProxdr.decodeGainmap(src.value.source.asReadOnlyBuffer())
        }

        private fun attachDecodedOppoProxdr(
            image: CoilImage,
            decoded: OppoProxdr.DecodedGainmap?,
        ): CoilImage {
            if (decoded == null) return image
            val bi = image.asBitmapImage()
            if (bi == null || bi.detectGainmap()) {
                decoded.recycle()
                return image
            }
            val withMap = OppoProxdr.attachDecoded(bi.bitmap, decoded) ?: return image
            withMap.prepareToDraw()
            return BitmapImageWithExtraInfo(image = withMap.asImage(), hasGainmap = true)
        }

        private fun decodeAppleHdrGainmap(
            src: Either<ByteBufferSource, PathSource>,
        ): AppleHdr.DecodedGainmap? = when (src) {
            is Either.Right -> AppleHdr.decodeGainmap(src.value.source)
            is Either.Left -> AppleHdr.decodeGainmap(src.value.source.asReadOnlyBuffer())
        }

        private fun attachDecodedAppleHdr(
            image: CoilImage,
            decoded: AppleHdr.DecodedGainmap?,
        ): CoilImage {
            if (decoded == null) return image
            val bi = image.asBitmapImage()
            if (bi == null || bi.detectGainmap()) {
                decoded.recycle()
                return image
            }
            val withMap = AppleHdr.attachDecoded(bi.bitmap, decoded) ?: return image
            withMap.prepareToDraw()
            return BitmapImageWithExtraInfo(image = withMap.asImage(), hasGainmap = true)
        }

        /** OPPO ProXDR: attach trailer gain map after Coil HEIC base decode (no UHDR convert). */
        private fun tryAttachOppoProxdr(
            src: Either<ByteBufferSource, PathSource>,
            image: CoilImage,
        ): CoilImage {
            if (!isAtLeastU || !Settings.readerOppoProxdr.value) return image
            val bi = image.asBitmapImage() ?: return image
            if (bi.detectGainmap()) return image // already native gain-map
            val base = bi.bitmap
            val withMap = when (src) {
                is Either.Right -> OppoProxdr.attachOrCopy(base, src.value.source)
                is Either.Left -> {
                    val dup = src.value.source.asReadOnlyBuffer()
                    if (!OppoProxdr.looksLike(dup)) {
                        null
                    } else {
                        OppoProxdr.attachOrCopy(base, dup)
                    }
                }
            } ?: return image
            // The gain map is attached to Coil's original base, including HARDWARE.
            withMap.prepareToDraw()
            val wrapped = withMap.asImage()
            return BitmapImageWithExtraInfo(image = wrapped, hasGainmap = true)
        }

        /** Apple aux gain map, same present path as ProXDR. No reader setting besides HDR display. */
        private fun tryAttachAppleHdr(
            src: Either<ByteBufferSource, PathSource>,
            image: CoilImage,
        ): CoilImage {
            if (!isAtLeastU || !Settings.readerHdrDisplay.value) return image
            val bi = image.asBitmapImage() ?: return image
            if (bi.detectGainmap()) return image
            val withMap = when (src) {
                is Either.Left -> {
                    val sniff = src.value.source.slice().apply { limit(minOf(remaining(), GAINMAP_SNIFF_BYTES)) }
                    if (AppleHdr.looksLike(sniff)) AppleHdr.attachOrCopy(bi.bitmap, src.value.source) else null
                }
                is Either.Right -> {
                    val path = src.value.source
                    val urn = runCatching {
                        path.read {
                            val sniff = ByteArray(GAINMAP_SNIFF_BYTES)
                            val got = readAtMostTo(sniff)
                            got > 0 && AppleHdr.looksLike(sniff, got)
                        }
                    }.getOrDefault(false)
                    if (urn) AppleHdr.attachOrCopy(bi.bitmap, path) else null
                }
            } ?: return image
            withMap.prepareToDraw()
            return BitmapImageWithExtraInfo(image = withMap.asImage(), hasGainmap = true)
        }

        private fun CoilImage.asBitmapImage(): BitmapImage? = when (this) {
            is BitmapImageWithExtraInfo -> image
            is BitmapImage -> this
            else -> null
        }

        private fun CoilImage.recycleBitmaps() {
            asBitmapImage()?.bitmap?.recycle()
        }

        private class CoilDecoded(
            val image: CoilImage,
            val capped: Boolean,
            val previewEdge: Int = HI_RES_PREVIEW_EDGE,
            val platformHbd: Boolean = false,
            val animationColorSpace: ColorSpace? = null,
        )

        private suspend fun Either<ByteBufferSource, PathSource>.decodeCoilOnce(
            mode: DecodeSizeType,
            checkExtraneousAds: Boolean,
            /** Prefer hardware + no crop/QR so gain maps are not stripped. */
            hdrSafe: Boolean,
            /** Long-edge cap. 0 keeps [mode]. */
            longEdgeCap: Int = 0,
            /**
             * PNG high bit depth: software [BitmapFactory] + preferred [Bitmap.Config.RGBA_F16]
             * (bypasses Coil hardware-direct / ImageDecoder, which often keep only 8-bit).
             * Decode into linear extended sRGB so BitmapFactory preserves deep color and WCG
             * without a slow post-decode transfer pass. Crop/QR off; present may AHB-wrap.
             */
            platformHbd: Boolean = false,
            comicRendering: Boolean = false,
            animationColorSpace: ColorSpace? = null,
            allowCropBorder: Boolean = true,
        ): CoilImage {
            val cropEnabled = allowCropBorder && Settings.cropBorder.value && !hdrSafe && !platformHbd
            val hardwareDirect = !platformHbd && !cropEnabled && (Settings.readerHardwareBitmap.value || hdrSafe)
            // A chosen kernel decodes the full software frame, then resamples once.
            // Default 0 keeps the codec subsample. Gain maps and deep color stay on that path.
            // The 4096 px hi-res cap uses the kernel only when that toggle is on.
            val softwareHiRes = longEdgeCap > 0 && Settings.readerHiResSoftwareDownscale.value
            val kernelRequested = !platformHbd && !hdrSafe &&
                decodeDownscaleKernel() != 0 &&
                (comicRendering || softwareHiRes || (longEdgeCap <= 0 && !mode.isOriginal))
            // Header size only. A frame already within the target never takes the
            // full software decode; an unreadable header stays on the codec path.
            val kernelDownscale = kernelRequested && encodedSizeNeedsDownscale(mode, longEdgeCap, comicRendering)
            val request = with(appCtx) {
                imageRequest {
                    // Keep the original page view available for the gain-map
                    // trailer attachment and metadata reads after Coil decoding.
                    // Use duplicate() (not asReadOnlyBuffer()) so heap buffers keep
                    // hasArray() == true and ImageDecoder takes the byte[] fast path
                    // instead of JNI ByteBufferStreamAdaptor.
                    onLeft { data(it.source.duplicate()) }
                    onRight { data(it.source.toUri()) }
                    when {
                        kernelDownscale -> {
                            size(Size.ORIGINAL)
                            precision(Precision.EXACT)
                        }
                        comicRendering -> {
                            val metrics = appCtx.resources.displayMetrics
                            size(Size(metrics.widthPixels.coerceAtLeast(1), metrics.heightPixels.coerceAtLeast(1)))
                            scale(Scale.FIT)
                            precision(Precision.EXACT)
                        }
                        longEdgeCap > 0 -> {
                            // Fit inside the square so the long edge, not the short edge, is capped.
                            size(Size(longEdgeCap, longEdgeCap))
                            scale(Scale.FIT)
                            precision(Precision.INEXACT)
                        }
                        mode.isOriginal -> {
                            size(Size.ORIGINAL)
                            precision(Precision.EXACT)
                        }
                        else -> {
                            size(sizeResolverFor(mode))
                            scale(Scale.FILL)
                            precision(Precision.INEXACT)
                        }
                    }
                    maxBitmapSize(Size.ORIGINAL)
                    // AnimatedImageDrawable needs an explicit destination to retain its
                    // source color space. Keep the ICC transfer as well as the primaries.
                    animationColorSpace?.let { colorSpace(it) }
                    // No forced colorSpace(DISPLAY_P3) for stills: preserves embedded ICC under the
                    // reader WCG window (advanced color on). sRGB stays sRGB-tagged (no
                    // oversaturation); P3 stays P3. 8-bit JPEGs stay 8888/HARDWARE.
                    when {
                        platformHbd -> {
                            // bitmapConfig(F16) → Coil skips StaticImageDecoder → BitmapFactoryDecoder.
                            allowHardware(false)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                bitmapConfig(Bitmap.Config.RGBA_F16)
                                colorSpace(ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB))
                            }
                            hardwareThreshold(Settings.hardwareBitmapThreshold.value)
                            maybeCropBorder(false)
                            detectQrCode(false)
                        }
                        kernelDownscale -> {
                            // Pixels have to stay readable until the resample. Upload runs after.
                            allowHardware(false)
                            hardwareThreshold(0)
                            maybeCropBorder(cropEnabled)
                            detectQrCode(!hardwareDirect && checkExtraneousAds)
                        }
                        hardwareDirect -> {
                            // Decode prefers HARDWARE; late HardwareBitmapInterceptor still upgrades
                            // if Coil falls back to software (same threshold as the soft path).
                            allowHardware(true)
                            hardwareThreshold(Settings.hardwareBitmapThreshold.value)
                            maybeCropBorder(false)
                            detectQrCode(false)
                        }
                        else -> {
                            allowHardware(false)
                            hardwareThreshold(Settings.hardwareBitmapThreshold.value)
                            maybeCropBorder(cropEnabled)
                            detectQrCode(checkExtraneousAds)
                        }
                    }
                    memoryCachePolicy(CachePolicy.DISABLED)
                }
            }
            return when (val result = request.execute()) {
                is SuccessResult -> {
                    // adb logcat -s ReaderColor:I (HBD) / :D
                    val bm = result.image.asBitmapImage()?.bitmap
                    if (bm != null) {
                        val logHbd = platformHbd && Log.isLoggable("ReaderColor", Log.INFO)
                        val logDbg = Log.isLoggable("ReaderColor", Log.DEBUG)
                        if (logHbd || logDbg) {
                            val cs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                bm.colorSpace?.name ?: "null"
                            } else {
                                "n/a"
                            }
                            val msg = "coil decode config=${bm.config} cs=$cs hbd=$platformHbd " +
                                "${bm.width}x${bm.height}"
                            if (logHbd) Log.i("ReaderColor", msg) else Log.d("ReaderColor", msg)
                        }
                    }
                    val decoded = result.image
                    if (kernelDownscale) decoded.resampleDown(mode, longEdgeCap, comicRendering) else decoded
                }
                is ErrorResult -> throw result.throwable
            }
        }

        /** 0 keeps the codec subsample. 1–6 match the draw-time scaler. */
        private fun decodeDownscaleKernel(): Int {
            val kernel = Settings.readerDecodeScaler.value
            return if (kernel in 1..6) kernel else 0
        }

        /**
         * Full-frame software bitmap → decode-size target. No upscale.
         * Hardware upload was held off so the pixels could be read; it runs here.
         */
        private fun CoilImage.resampleDown(mode: DecodeSizeType, longEdgeCap: Int, comicRendering: Boolean): CoilImage {
            val kernel = decodeDownscaleKernel()
            val bitmap = when (this) {
                is BitmapImageWithExtraInfo -> {
                    if (hasGainmap) return this
                    image.bitmap
                }
                is BitmapImage -> {
                    if (detectGainmap()) return this
                    bitmap
                }
                else -> return this
            }
            if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return this
            if (bitmap.config == Bitmap.Config.RGBA_F16) return this
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                bitmap.config == Bitmap.Config.RGBA_1010102
            ) {
                return this
            }
            val (dstW, dstH) = decodeOutputSize(bitmap.width, bitmap.height, mode, longEdgeCap, comicRendering)
            val srcW = bitmap.width
            val srcH = bitmap.height
            val scaled = if (dstW == bitmap.width && dstH == bitmap.height) {
                bitmap
            } else {
                bitmap.downscaleDecoded(dstW, dstH, kernel).also { if (it !== bitmap) bitmap.recycle() }
            }
            if (Log.isLoggable("ReaderDecode", Log.DEBUG)) {
                Log.d(
                    "ReaderDecode",
                    "kernel=$kernel comic=$comicRendering " +
                        "${srcW}x$srcH -> ${scaled.width}x${scaled.height} " +
                        "target=${dstW}x$dstH",
                )
            }
            val shown = scaled.presentForReader()
            val wrapped = shown.asImage()
            return when (this) {
                is BitmapImageWithExtraInfo -> copy(
                    image = wrapped,
                    rect = IntRect(0, 0, wrapped.width, wrapped.height),
                )
                else -> wrapped
            }
        }

        /** Request software resampling for oversized frames or when header bounds are unavailable. */
        private fun Either<ByteBufferSource, PathSource>.encodedSizeNeedsDownscale(
            mode: DecodeSizeType,
            longEdgeCap: Int,
            comicRendering: Boolean,
        ): Boolean {
            // Unknown bounds must not silently disable an explicitly selected kernel.
            val (srcW, srcH) = encodedPixelSize() ?: return true
            val (dstW, dstH) = decodeOutputSize(srcW, srcH, mode, longEdgeCap, comicRendering)
            return dstW < srcW || dstH < srcH
        }

        private fun Either<ByteBufferSource, PathSource>.encodedPixelSize(): Pair<Int, Int>? = encodedBounds()?.let { it.outWidth to it.outHeight }

        private fun Either<ByteBufferSource, PathSource>.encodedBounds(): BitmapFactory.Options? {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            when (this) {
                is Either.Right -> {
                    val file = File(value.source.toString())
                    if (file.isFile) {
                        BitmapFactory.decodeFile(file.path, opts)
                    } else {
                        runCatching {
                            value.source.openFileDescriptor("r").use { fd ->
                                BitmapFactory.decodeFileDescriptor(fd.fileDescriptor, null, opts)
                            }
                        }.getOrElse { return null }
                    }
                }
                is Either.Left -> {
                    val dup = value.source.duplicate()
                    if (dup.hasArray()) {
                        BitmapFactory.decodeByteArray(
                            dup.array(),
                            dup.arrayOffset() + dup.position(),
                            dup.remaining(),
                            opts,
                        )
                    } else {
                        BitmapFactory.decodeStream(dup.asHeaderStream(), null, opts)
                    }
                }
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            return opts
        }

        /** Coil FILL / FIT box. A multiplier of 1 or more means the file is already small enough. */
        private fun decodeOutputSize(
            srcW: Int,
            srcH: Int,
            mode: DecodeSizeType,
            longEdgeCap: Int,
            comicRendering: Boolean,
        ): Pair<Int, Int> {
            if (srcW <= 0 || srcH <= 0) return srcW to srcH
            if (comicRendering) {
                val metrics = appCtx.resources.displayMetrics
                val scale = minOf(
                    1.0,
                    metrics.widthPixels.coerceAtLeast(1).toDouble() / srcW,
                    metrics.heightPixels.coerceAtLeast(1).toDouble() / srcH,
                )
                return (srcW * scale).roundToInt().coerceAtLeast(1) to
                    (srcH * scale).roundToInt().coerceAtLeast(1)
            }
            val fill: Boolean
            val box: Int
            if (longEdgeCap > 0) {
                fill = false
                box = longEdgeCap
            } else {
                val scale = mode.scale ?: return srcW to srcH
                fill = true
                box = with(appCtx.resources.displayMetrics) {
                    (minOf(widthPixels, heightPixels) * scale).roundToInt().coerceAtLeast(1)
                }
            }
            val sx = box.toDouble() / srcW
            val sy = box.toDouble() / srcH
            val multiplier = if (fill) maxOf(sx, sy) else minOf(sx, sy)
            if (multiplier >= 1.0) return srcW to srcH
            val dstW = (srcW * multiplier).roundToInt().coerceAtLeast(1)
            val dstH = (srcH * multiplier).roundToInt().coerceAtLeast(1)
            return dstW to dstH
        }

        /** Advanced color enabled, not gain-map, PNG/APNG with HIGH or UNKNOWN probe. */
        private fun Either<ByteBufferSource, PathSource>.resolvePlatformHbd(
            gainMap: Boolean,
        ): Boolean {
            if (gainMap) return false
            if (!Settings.readerAdvancedColor.value) return false
            val hint = fileNameHint()
            return shouldPlatformHighDepthDecode(probeBitDepth(hint), hint)
        }

        private fun Either<ByteBufferSource, PathSource>.fileNameHint(): String? = fold(
            { null },
            { it.source.name },
        )

        private fun Either<ByteBufferSource, PathSource>.probeBitDepth(hint: String?): BitDepthClass = fold(
            { buf ->
                val dup = buf.source.asReadOnlyBuffer()
                val n = minOf(dup.remaining(), 64)
                if (n <= 0) {
                    BitDepthClass.UNKNOWN
                } else {
                    val bytes = ByteArray(n)
                    dup.get(bytes)
                    PlatformBitDepth.probe(bytes, n, hint)
                }
            },
            { path -> PlatformBitDepth.probePath(path.source, hint) },
        )

        /**
         * BitmapFactory already converted the source profile into linear extended sRGB F16.
         * Optionally copy those samples once into an FP16 HardwareBuffer; no post-decode
         * transfer or gamut conversion is required.
         */
        private fun CoilImage.presentPlatformHbdLikeLibDirect(): CoilImage {
            val bi = asBitmapImage() ?: return this
            val soft = bi.bitmap
            if (soft.config != Bitmap.Config.RGBA_F16) return this
            val finalBm = tryHardwareF16Wrap(soft) ?: soft
            if (Log.isLoggable("ReaderColor", Log.INFO)) {
                val cs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    finalBm.colorSpace?.name ?: "null"
                } else {
                    "n/a"
                }
                Log.i(
                    "ReaderColor",
                    "platform HBD present config=${finalBm.config} cs=$cs " +
                        "${finalBm.width}x${finalBm.height}",
                )
            }
            val wrapped = finalBm.asImage()
            return when (this) {
                is BitmapImageWithExtraInfo -> copy(image = wrapped)
                else -> wrapped
            }
        }

        private suspend fun Either<ByteBufferSource, PathSource>.decodeCoil(
            checkExtraneousAds: Boolean,
            forceOriginal: Boolean,
            allowCropBorder: Boolean = true,
            onMemoryPressure: () -> Unit = {},
        ): CoilDecoded {
            // Gain-map Ultra HDR + animated GIF/WebP/APNG: always ORIGIN.
            val mode = decodeMode(forceOriginal)
            val hdrSniff = if (isAtLeastU) sniffHdrGainMap(this) else HdrGainMapSniff.NONE
            val looksHdr = hdrSniff != HdrGainMapSniff.NONE
            val animationHeader = sourceAnimationHeader()
            val looksAnimated = animationHeader != AnimationHeader.STILL
            val animationColorSpace = if (animationHeader == AnimationHeader.WEBP_WITH_ICC) {
                val space = runCatching { encodedBounds()?.outColorSpace }.getOrNull() as? ColorSpace.Rgb
                space?.takeIf { isAtLeastU || it.transferParameters != null }
            } else {
                null
            }
            val effectiveMode = if (readerShouldDecodeOriginal(forceOriginal, looksHdr, looksAnimated)) {
                DecodeSizeType.ORIGIN
            } else {
                mode
            }
            val hdrSafe = looksHdr
            // APNG must not take the still PNG F16 BitmapFactory path.
            val platformHbd = !looksAnimated && resolvePlatformHbd(gainMap = looksHdr)
            // Slideshow keeps the optimized hi-res preview instead of the screen-fit
            // comic preview, which Fill screen would immediately promote to full size.
            val comicRendering = Settings.readerHiResOptimize.value &&
                Settings.readingMode.value != ReadingModeType.SLIDESHOW.prefValue &&
                Settings.readerComicRendering.value && !forceOriginal &&
                !looksHdr && !looksAnimated && !platformHbd
            // Gain-map JPEG/HEIC/AVIF stay on Coil. hdrSafe skips the software kernel,
            // and the 4096 FIT below is the same cap as other Coil stills.
            val comicSourceSize = if (comicRendering) encodedPixelSize() else null
            val longEdgeCap = if (forceOriginal || looksAnimated || platformHbd || comicRendering) {
                0
            } else {
                hiResPreviewCapEdge(false)
            }

            suspend fun runDecode(m: DecodeSizeType, hdr: Boolean, hbd: Boolean): CoilImage {
                suspend fun attempt(): CoilImage = if (hbd) {
                    // Full-res F16: share lib-direct serialize lock.
                    LibDirectDecode.withHeavyDecode {
                        decodeCoilOnce(
                            m,
                            checkExtraneousAds,
                            hdrSafe = hdr,
                            platformHbd = true,
                            longEdgeCap = longEdgeCap,
                            allowCropBorder = allowCropBorder,
                        )
                    }
                } else {
                    decodeCoilOnce(
                        m,
                        checkExtraneousAds,
                        hdrSafe = hdr,
                        platformHbd = false,
                        longEdgeCap = longEdgeCap,
                        comicRendering = comicRendering && !hdr,
                        animationColorSpace = animationColorSpace,
                        allowCropBorder = allowCropBorder,
                    )
                }

                return try {
                    attempt()
                } catch (error: Throwable) {
                    if (!error.isDecodeOutOfMemory()) throw error
                    Log.w("ReaderDecode", "Decode OOM; trimming caches and retrying", error)
                    decodeOomRecoveryMutex.withLock {
                        onMemoryPressure()
                        attempt()
                    }
                }
            }

            var image = when (hdrSniff) {
                HdrGainMapSniff.OPPO_PROXDR -> {
                    // Overlap ProXDR gain-map JPEG decode with Coil's HEIC base decode.
                    coroutineScope {
                        val proxdrDeferred = async(Dispatchers.IO) { decodeOppoProxdrGainmap(this@decodeCoil) }
                        try {
                            val baseImage = runDecode(effectiveMode, hdrSafe, platformHbd)
                            val decodedGainmap = proxdrDeferred.await()
                            attachDecodedOppoProxdr(baseImage, decodedGainmap)
                        } catch (error: Throwable) {
                            proxdrDeferred.cancel()
                            runCatching {
                                if (proxdrDeferred.isCompleted && !proxdrDeferred.isCancelled) {
                                    proxdrDeferred.getCompleted()?.recycle()
                                }
                            }
                            throw error
                        }
                    }
                }
                HdrGainMapSniff.APPLE_HDR -> {
                    // Overlap Apple auxiliary HEVC gain-map decode with Coil's HEIC base decode.
                    coroutineScope {
                        val appleDeferred = async(Dispatchers.IO) { decodeAppleHdrGainmap(this@decodeCoil) }
                        try {
                            val baseImage = runDecode(effectiveMode, hdrSafe, platformHbd)
                            val decodedGainmap = appleDeferred.await()
                            attachDecodedAppleHdr(baseImage, decodedGainmap)
                        } catch (error: Throwable) {
                            appleDeferred.cancel()
                            runCatching {
                                if (appleDeferred.isCompleted && !appleDeferred.isCancelled) {
                                    appleDeferred.getCompleted()?.recycle()
                                }
                            }
                            throw error
                        }
                    }
                }
                else -> {
                    var decoded = runDecode(effectiveMode, hdrSafe, platformHbd)

                    // Sniff miss: a downscale can still attach a gain map. Redo at file
                    // resolution only while HDR display is on. Off keeps the reduced decode.
                    if (isAtLeastU && (comicRendering || !effectiveMode.isOriginal) && Settings.readerHdrDisplay.value) {
                        val bm = decoded.asBitmapImage()
                        if (bm != null && bm.detectGainmap()) {
                            decoded.recycleBitmaps()
                            decoded = runDecode(DecodeSizeType.ORIGIN, hdr = true, hbd = false)
                        }
                    }

                    // ProXDR: Coil only sees the SDR HEIC base — attach OEM gain map (platform path).
                    decoded = tryAttachOppoProxdr(this, decoded)
                    // Apple gain-map HEIC: ImageDecoder does not attach urn:com:apple:photo:2020:aux:hdrgainmap.
                    decoded = tryAttachAppleHdr(this, decoded)
                    decoded
                }
            }

            if (platformHbd && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                image = image.presentPlatformHbdLikeLibDirect()
            }

            val comicPreview = comicRendering && comicSourceSize?.let { (width, height) ->
                width > image.width || height > image.height
            } == true
            val capped = longEdgeCap > 0 || comicPreview
            val previewEdge = if (comicPreview) maxOf(image.width, image.height) else HI_RES_PREVIEW_EDGE
            // Annotate gain map when the hardware path skipped MapExtraInfoInterceptor.
            val bitmapImage = image.asBitmapImage()
            if (bitmapImage != null && image !is BitmapImageWithExtraInfo && bitmapImage.detectGainmap()) {
                return CoilDecoded(BitmapImageWithExtraInfo(image = bitmapImage, hasGainmap = true), capped, previewEdge, platformHbd)
            }
            return CoilDecoded(image, capped, previewEdge, platformHbd, animationColorSpace.takeIf { image is DrawableImage })
        }

        /**
         * @param forceOriginal if true (page menu "View original"), decode at file resolution;
         *   otherwise use [Settings.readerDecodeSize]. Gain-map Ultra HDR and animated
         *   GIF/WebP/APNG ignore that size. Hi-res optimize still asks Coil for a 4096 px
         *   long edge on gain-map JPEG, HEIC, and AVIF. Animated pages and platform
         *   high-bit-depth PNG stay uncapped.
         *
         * Prefer Coil-ready [PathSource] from [com.hippo.ehviewer.image.hdr.DisplaySource];
         * [ByteBufferSource] still supported (GIF rewrite / callers that skip prepare).
         */
        suspend fun decode(
            src: ImageSource,
            checkExtraneousAds: Boolean = false,
            forceOriginal: Boolean = false,
            allowCropBorder: Boolean = true,
            onMemoryPressure: () -> Unit = {},
        ): Image {
            try {
                LibDirectDecode.decodeColorPng(src)?.let { return fromLibDirect(it, src) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("ReaderColor", "Color PNG decode failed; using platform PNG decoder", error)
            }
            val image = when (src) {
                is PathSource -> {
                    // Pre-U GIF rewrite via mmap (platform animated decoder on U+ is fine).
                    if (!isAtLeastU) {
                        src.source.openFileDescriptor("r").use {
                            val fd = it.fd
                            if (isGif(fd)) {
                                return bracketCase(
                                    { mmap(fd)!! },
                                    { buffer ->
                                        decode(
                                            byteBufferSource(buffer) {
                                                munmap(buffer).also { src.close() }
                                            },
                                            checkExtraneousAds,
                                            forceOriginal,
                                            allowCropBorder,
                                            onMemoryPressure,
                                        )
                                    },
                                    { buffer, case -> if (case !is ExitCase.Completed) munmap(buffer) },
                                )
                            }
                        }
                    }
                    src.right().decodeCoil(checkExtraneousAds, forceOriginal, allowCropBorder, onMemoryPressure)
                }
                is ByteBufferSource -> {
                    if (!isAtLeastU) {
                        rewriteGifDelay(src.source)
                    }
                    src.left().decodeCoil(checkExtraneousAds, forceOriginal, allowCropBorder, onMemoryPressure)
                }
            }
            return Image(
                image.image,
                src,
                displayScaler = image.image.allowsDisplayScaler(),
                decodedColorSpaceIsSource = !image.platformHbd,
                animationColorSpace = image.animationColorSpace,
            ).also { it.noteHiResPreview(image.capped, image.previewEdge) }
        }

        internal fun decodeReaderAnimation(
            src: ImageSource,
            fileNameHint: String,
            onNativeAnimation: () -> Unit,
            beforeClose: (LibDirectResult?) -> Unit,
        ): Image? {
            val animation = readerAnimationDrawable(src, fileNameHint, onNativeAnimation) ?: return null
            val result = (animation as? ReaderColorAnimation)?.takeSource()
            try {
                beforeClose(result)
            } catch (error: Throwable) {
                (animation as? ReaderColorAnimation)?.dispose()
                throw error
            }
            return Image(
                image = animation.asImage(),
                src = src,
                isHdrContentDirect = result?.isHdrContent == true,
                isWideGamutDirect = result?.isWideGamutSource == true,
                displayScaler = false,
            ).also {
                it.metadata = (result?.readerMetadata() ?: ImageMetadata()).copy(animated = true)
            }
        }

        /**
         * Experimental lib-direct present: [LibDirectResult.bitmap] already decoded
         * (no Coil / UHDR JPEG). Closes [src] when the image is retained.
         */
        fun fromLibDirect(
            result: LibDirectResult,
            src: ImageSource,
            attachHeifGainMap: Boolean = false,
            onUploaded: ((Bitmap) -> Unit)? = null,
        ): Image {
            // RAW HDR is linear scRGB/BT.2020 with no CICP transfer. PQ/HLG still
            // report their source curve; this bitmap space is only the fallback.
            val decodedColorSpace = result.bitmap.colorSpace
            val shown = result.bitmap.presentForReader(retainSource = onUploaded != null)
            if (shown !== result.bitmap) onUploaded?.invoke(result.bitmap)
            var coil: CoilImage = shown.asImage()
            // Native ISO AVIF can now retain its base + Gainmap instead of a
            // baked HDR bitmap. Let gain-map metadata control window headroom.
            val bitmapImage = coil as? BitmapImage
            if (bitmapImage?.detectGainmap() == true) {
                coil = BitmapImageWithExtraInfo(image = bitmapImage, hasGainmap = true)
            }
            if (attachHeifGainMap && !result.isHdrContent) {
                val source = when (src) {
                    is PathSource -> src.right()
                    is ByteBufferSource -> src.left()
                }
                coil = tryAttachOppoProxdr(source, coil)
                coil = tryAttachAppleHdr(source, coil)
            }
            return Image(
                image = coil,
                src = src,
                isHdrContentDirect = result.isHdrContent,
                gpuToneMapping = result.gpuToneMapping,
                contentHdrBoostOverride = if (coil is BitmapImageWithExtraInfo && coil.hasGainmap) null else result.contentHdrBoost,
                isWideGamutDirect = result.isWideGamutSource,
            ).also {
                it.metadata = result.readerMetadata(decodedColorSpace)
                it.prepareToDraw()
            }
        }

        /**
         * Bitmap already chosen for the reader. Indexed PDF passes a hardware copy
         * when that copy succeeded; otherwise this is still the software buffer.
         */
        fun fromPreparedBitmap(bitmap: Bitmap): Image {
            bitmap.prepareToDraw()
            return Image(
                image = bitmap.asImage(),
                src = byteBufferSource(ByteBuffer.allocate(0)) {},
            ).also { it.prepareToDraw() }
        }

        /**
         * Long-edge target for lib-direct decode (0 = full file resolution).
         */
        fun maxEdgeForReader(forceOriginal: Boolean): Int {
            val requested = requestedDecodeEdge(forceOriginal)
            val cap = hiResPreviewCapEdge(forceOriginal)
            return when {
                cap <= 0 -> requested
                requested <= 0 -> cap
                else -> minOf(requested, cap)
            }
        }

        /**
         * Long-edge cap for [Settings.readerHiResOptimize], or 0 when this decode
         * should follow [readerDecodeSize] unchanged. 0 from [requestedDecodeEdge]
         * means original.
         */
        fun hiResPreviewCapEdge(forceOriginal: Boolean): Int {
            if (forceOriginal || !Settings.effectiveReaderHiResOptimize()) return 0
            val requested = requestedDecodeEdge(false)
            return if (requested <= 0 || requested > HI_RES_PREVIEW_EDGE) HI_RES_PREVIEW_EDGE else 0
        }

        private fun requestedDecodeEdge(forceOriginal: Boolean): Int {
            val mode = decodeMode(forceOriginal)
            if (mode.isOriginal) return 0
            val scale = mode.scale ?: return 0
            return with(appCtx.resources.displayMetrics) {
                (minOf(widthPixels, heightPixels) * scale).roundToInt().coerceAtLeast(1)
            }
        }

        /**
         * 8-bit Coil stills only. A gain map has to stay on the platform blit, and an
         * FP16 or 10-bit buffer is a deep-color page even after it becomes HARDWARE.
         */
        private fun CoilImage.allowsDisplayScaler(): Boolean {
            val bitmap = when (this) {
                is BitmapImageWithExtraInfo -> {
                    if (hasGainmap) return false
                    image.bitmap
                }
                is BitmapImage -> {
                    if (detectGainmap()) return false
                    bitmap
                }
                else -> return false
            }
            if (bitmap.isRecycled) return false
            return when (bitmap.config) {
                Bitmap.Config.ARGB_8888, Bitmap.Config.RGB_565 -> true
                Bitmap.Config.HARDWARE -> bitmap.hardwareBufferIsEightBit()
                else -> false
            }
        }

        private fun Bitmap.hardwareBufferIsEightBit(): Boolean {
            val buffer = runCatching { hardwareBuffer }.getOrNull() ?: return true
            return try {
                val format = buffer.format
                format != HardwareBuffer.RGBA_FP16 &&
                    (
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            format != HardwareBuffer.RGBA_1010102
                        )
            } finally {
                buffer.close()
            }
        }

        private val decodeOomRecoveryMutex = Mutex()
        private val GAINMAP_EXTS = setOf("jpg", "jpeg", "jpe", "jfif", "avif", "heic", "heif", "heics", "heifs", "hif")
        private const val GAINMAP_SNIFF_BYTES = 64 * 1024
        private val ANIM_SNIFF_EXTS = setOf("gif", "webp", "awebp", "png", "apng")
        private const val ANIM_SNIFF_BYTES = 4 * 1024

        /**
         * GIF / animated WebP / APNG: decode at file resolution. Coil's platform
         * [coil3.gif.AnimatedImageDecoder] would otherwise [android.graphics.ImageDecoder.setTargetSize]
         * to [DecodeSizeType] (stills only).
         */
        private fun Either<ByteBufferSource, PathSource>.sourceAnimationHeader(): AnimationHeader {
            fun classify(bytes: ByteArray, count: Int): AnimationHeader = when {
                hasAnimatedWebPIccProfile(bytes, count) -> AnimationHeader.WEBP_WITH_ICC
                looksLikeAnimatedImageHeader(bytes, count) -> AnimationHeader.ANIMATED
                else -> AnimationHeader.STILL
            }
            return runCatching {
                when (this) {
                    is Either.Left -> {
                        val dup = value.source.asReadOnlyBuffer()
                        val bytes = ByteArray(minOf(dup.remaining(), ANIM_SNIFF_BYTES))
                        dup.get(bytes)
                        classify(bytes, bytes.size)
                    }
                    is Either.Right -> {
                        val path = value.source
                        val ext = FileUtils.getExtensionFromFilename(path.name)?.lowercase()
                            ?: FileUtils.getExtensionFromFilename(value.type)?.lowercase()
                        if (ext == "gif" || ext == "apng") return@runCatching AnimationHeader.ANIMATED
                        if (ext != null && ext !in ANIM_SNIFF_EXTS) return@runCatching AnimationHeader.STILL
                        path.read {
                            val bytes = ByteArray(ANIM_SNIFF_BYTES)
                            val header = classify(bytes, readAtMostTo(bytes))
                            if (ext == "awebp" && header == AnimationHeader.STILL) AnimationHeader.ANIMATED else header
                        }
                    }
                }
            }.getOrDefault(AnimationHeader.STILL)
        }

        private enum class AnimationHeader { STILL, ANIMATED, WEBP_WITH_ICC }
    }
}

sealed interface ImageSource : AutoCloseable

interface PathSource : ImageSource {
    val source: Path
    val type: String
}

interface ByteBufferSource : ImageSource {
    val source: ByteBuffer
}

private fun LibDirectResult.readerMetadata(colorSpace: ColorSpace? = bitmap.colorSpace): ImageMetadata = ImageMetadata(
    width = sourceWidth,
    height = sourceHeight,
    bitDepth = sourceBitDepth,
    colorSpace = if (sourceIsScRgb) "scRGB (linear)" else cicpColorSpaceName(sourcePrimaries, sourceTransfer),
    hdr = sourceHdr ?: (isHdrContent || sourceHasGainmap || sourceTransfer == 16 || sourceTransfer == 18),
    transfer = if (sourceHasGainmap) {
        ImageTransfer.GAIN_MAP
    } else {
        ImageTransfer.fromCicp(sourceTransfer) ?: ImageTransfer.fromColorSpace(colorSpace)
    },
    rawTransfer = if (sourceHasGainmap) {
        "ISO 21496-1 gain map"
    } else {
        sourceTransfer.takeIf { it != 0 }?.let { "CICP transfer $it" } ?: colorSpace.rawTransferDescription()
    },
)

private val readerAnimationExtensions = setOf("jxl", "ajxl", "avif", "avifs", "png", "apng")

private fun readerAnimationDrawable(
    src: ImageSource,
    fileNameHint: String,
    onNativeAnimation: () -> Unit,
): android.graphics.drawable.Drawable? {
    if (src is PathSource) {
        val extension = FileUtils.getExtensionFromFilename(src.source.name)?.lowercase()
        val hint = fileNameHint.substringAfterLast('.', "").lowercase()
        if (extension !in readerAnimationExtensions && src.type.trimStart('.').lowercase() !in readerAnimationExtensions &&
            hint !in readerAnimationExtensions
        ) {
            return null
        }
    }
    fun createNative(decoder: ReaderFrameDecoder): ReaderColorAnimation? {
        onNativeAnimation()
        return ReaderColorAnimation.create(decoder)
    }
    return try {
        withStillInput(src) { input ->
            if (input.remaining() !in 12..(128 * 1024 * 1024)) return@withStillInput null
            val native = android.os.Process.is64Bit()
            when {
                native && input.looksLikeJxl() -> input.openReaderAnimation(avif = false)?.let(::createNative)
                native && input.isAvifSequence() -> input.openReaderAnimation(avif = true)?.let(::createNative)
                input.hasApngAnimation() -> {
                    val encoded = ByteBuffer.allocateDirect(input.remaining())
                    encoded.put(input.duplicate())
                    encoded.flip()
                    val tags = if (native) PngHdrMetadata.probe(encoded, allowAnimation = true) else null
                    val decoder = tags?.takeIf { it.needsNativeReader }?.let { ColorApngDecoder.open(encoded, it) }
                    decoder?.let(::createNative) ?: ReaderApngDrawable(encoded)
                }
                else -> null
            }
        }
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w("ReaderColor", "Animation decode failed", error)
        null
    } catch (_: UnsatisfiedLinkError) {
        null
    }
}

/** Walk PNG chunk headers without copying static PNG pages into a sniff buffer. */
private fun ByteBuffer.hasApngAnimation(): Boolean {
    val png = duplicate().order(ByteOrder.BIG_ENDIAN)
    val start = png.position()
    if (png.remaining() < 33 || png.get(start) != 0x89.toByte() ||
        png.get(start + 1) != 'P'.code.toByte() || png.get(start + 2) != 'N'.code.toByte() ||
        png.get(start + 3) != 'G'.code.toByte()
    ) {
        return false
    }
    var offset = start + 8
    while (offset.toLong() + 12 <= png.limit()) {
        val length = png.getInt(offset).toLong() and 0xffffffffL
        val end = offset.toLong() + 12 + length
        if (end > png.limit()) return false
        val type = png.getInt(offset + 4)
        if (type == 0x6163544c) return true // acTL
        if (type == 0x49444154 || type == 0x49454e44) return false // IDAT / IEND
        offset = end.toInt()
    }
    return false
}

private fun ByteBuffer.looksLikeJxl(): Boolean {
    val head = duplicate()
    if (head.remaining() < 2) return false
    val first = head.get().toInt() and 0xff
    val second = head.get().toInt() and 0xff
    if (first == 0xff && second == 0x0a) return true
    if (head.remaining() < 10 || first != 0 || second != 0) return false
    val rest = ByteArray(10)
    head.get(rest)
    return rest.contentEquals(byteArrayOf(0, 12, 0x4a, 0x58, 0x4c, 0x20, 0x0d, 0x0a, 0x87.toByte(), 0x0a))
}

inline fun byteBufferSource(buffer: ByteBuffer, crossinline release: () -> Unit) = object : ByteBufferSource {
    override val source = buffer
    override fun close() = release()
}

/** ASCII marker scan for Ultra HDR / gain-map sidecars in JPEG/XMP headers. */
private fun ByteArray.containsHdrGainMapMarker(length: Int = size): Boolean {
    val n = length.coerceIn(0, size)
    return AppleHdr.looksLike(this, n) ||
        indexOfAscii("GainMap", n) >= 0 ||
        indexOfAscii("hdrgm", n) >= 0 ||
        indexOfAscii("HDRGainMap", n) >= 0 ||
        indexOfAscii("urn:iso:std:iso:ts:21496:-1", n) >= 0 ||
        indexOfAscii("tmap", n) >= 0
}

private fun ByteArray.indexOfAscii(needle: String, length: Int = size): Int {
    if (needle.isEmpty() || length < needle.length) return -1
    val first = needle[0].code.toByte()
    outer@ for (i in 0..length - needle.length) {
        if (this[i] != first) continue
        for (j in 1 until needle.length) {
            if (this[i + j] != needle[j].code.toByte()) continue@outer
        }
        return i
    }
    return -1
}

private fun ByteBuffer.asHeaderStream(): InputStream = object : InputStream() {
    override fun read(): Int = if (!hasRemaining()) -1 else get().toInt() and 0xff

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (!hasRemaining()) return -1
        val n = minOf(len, remaining())
        get(b, off, n)
        return n
    }
}

/**
 * True for Java-heap OOM or Android ImageDecoder/Skia native OOM
 * (e.g. `ImageDecoder$DecodeException: getPixels failed with error out of memory`).
 */
internal fun Throwable.isDecodeOutOfMemory(): Boolean {
    var cur: Throwable? = this
    val seen = HashSet<Throwable>(4)
    repeat(8) {
        val node = cur ?: return false
        if (!seen.add(node)) return false
        if (node is OutOfMemoryError) return true
        val msg = node.message.orEmpty()
        if (msg.contains("out of memory", ignoreCase = true) ||
            msg.contains("Failed to allocate", ignoreCase = true)
        ) {
            return true
        }
        cur = node.cause
    }
    return false
}

external fun detectBorder(bitmap: Bitmap): IntArray
external fun hasQrCode(bitmap: Bitmap): Boolean
external fun copyBitmapToAHB(src: Bitmap, dst: HardwareBuffer, x: Int, y: Int)
external fun copyByteArrayToAHB(src: ByteArray, dst: HardwareBuffer)
