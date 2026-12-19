package com.hippo.ehviewer.image.hdr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.util.Log
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.sourceGainmapMarker
import com.hippo.ehviewer.jni.decodeJpeg2000BufferBitmap
import com.hippo.ehviewer.library.CachePagePublish
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.util.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath

/**
 * Network page cache compression for inefficient formats and, when enabled,
 * large still images in formats that benefit from recompression.
 */
enum class NetworkCacheCompression(val value: Int) {
    Original(0),
    Auto(1),
    Webp(2),
    Jpg(3),
    Jxl(4),
    ;

    companion object {
        private const val TAG = "NetCacheCompress"
        private const val CACHE_WEBP_QUALITY = 90
        private const val CACHE_JPEG_QUALITY = 90
        private const val LOSSY_RECOMPRESSION_MIN_BYTES = 512L * 1024
        private const val BACKGROUND_START_DELAY_MS = 400L

        private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val scheduledPaths = ConcurrentHashMap.newKeySet<String>()

        /** Mid preset (JXL distance 1.0, JPEG 90), no tone-mapping, preserve scRGB on JXR→JXL. */
        private val CACHE_EXPORT_QUALITY = StillExportQuality(
            value = 2,
            jxlDistance = 1.0f,
            codecQuality = CACHE_JPEG_QUALITY,
            jpegTranscoding = false,
            jxlXyb = true,
            extendedSrgbBt2020 = false,
            keepExif = false,
            srgbClamp = false,
            toneMapping = SdrToneMapping(mapper = 0),
        )

        /** Ineffective / heavy raster extensions eligible for cache compression. */
        internal val INEFFECTIVE_EXTENSIONS = setOf(
            "png",
            "bmp",
            "jxr",
            "wdp",
            "hdp",
            "jp2",
            "j2k",
            "j2c",
            "jpc",
            "jpx",
        )

        private val JXR_EXTENSIONS = setOf("jxr", "wdp", "hdp")
        private val JPEG_EXTENSIONS = setOf("jpg", "jpeg", "jpe", "jfif")
        private val RECOMPRESSION_EXTENSIONS = JPEG_EXTENSIONS + setOf("gif", "ico", "wbmp", "jxl")

        fun fromValue(v: Int): NetworkCacheCompression = entries.firstOrNull { it.value == v } ?: Original

        fun current(): NetworkCacheCompression = fromValue(Settings.readerNetworkCacheCompression.value)

        fun isIneffectiveExtension(ext: String?): Boolean {
            val e = ext?.lowercase()?.removePrefix(".") ?: return false
            return e in INEFFECTIVE_EXTENSIONS
        }

        fun isIneffectiveName(fileName: String?): Boolean {
            val leaf = fileName?.substringAfterLast('/')?.substringAfterLast('\\') ?: return false
            return isIneffectiveExtension(FileUtils.getExtensionFromFilename(leaf))
        }

        fun hasCompressedSiblings(ext: String?): Boolean = isIneffectiveExtension(ext) ||
            ext?.lowercase()?.removePrefix(".") in RECOMPRESSION_EXTENSIONS

        private fun acceptsSource(mode: NetworkCacheCompression, ext: String?): Boolean =
            mode != Original && !(mode == Auto && ext?.removePrefix(".").equals("jxl", ignoreCase = true))

        fun isActiveForExtension(ext: String?): Boolean = acceptsSource(current(), ext) &&
            (isIneffectiveExtension(ext) || Settings.readerNetworkCacheCompressLossy.value && hasCompressedSiblings(ext))

        fun isActiveForName(fileName: String?): Boolean = isActiveForExtension(FileUtils.getExtensionFromFilename(fileName?.substringAfterLast('/')?.substringAfterLast('\\')))

        internal fun shouldCompress(ext: String, size: Long, compressLossy: Boolean, mode: NetworkCacheCompression): Boolean =
            size > 0 && acceptsSource(mode, ext) &&
                (isIneffectiveExtension(ext) || compressLossy && size > LOSSY_RECOMPRESSION_MIN_BYTES && hasCompressedSiblings(ext))

        internal enum class ResolvedFormat(val ext: String) {
            Webp("webp"),
            Jpg("jpg"),
            Jxl("jxl"),
        }

        /** Pure format selection for unit tests and runtime routing. */
        internal fun resolveTarget(
            mode: NetworkCacheCompression,
            isHdr: Boolean,
            isDeepColor: Boolean = false,
            jxlAvailable: Boolean = BuildConfig.JXL_ENCODER_ENABLED,
        ): ResolvedFormat? = when (mode) {
            Original -> null
            Auto -> when {
                jxlAvailable -> ResolvedFormat.Jxl
                isHdr || isDeepColor -> null
                else -> ResolvedFormat.Webp
            }
            Webp -> ResolvedFormat.Webp
            Jpg -> ResolvedFormat.Jpg
            Jxl -> if (jxlAvailable) ResolvedFormat.Jxl else null
        }

        /**
         * Schedule asynchronous background compression for an already-published cache file
         * [primaryPath] so the reader can decode and display [primaryPath] immediately without
         * waiting for transcode. Deduplicated per path and serialized via
         * [HdrConvertCache.withFullConvertSlot].
         */
        fun scheduleBackgroundCompress(
            primaryPath: Path,
            originalFileName: String,
            onPublished: ((Path) -> Unit)? = null,
        ) {
            val mode = current()
            if (mode == Original) return
            val ext = FileUtils.getExtensionFromFilename(
                originalFileName.substringAfterLast('/').substringAfterLast('\\'),
            )?.lowercase()?.removePrefix(".") ?: return
            val sourceFile = File(primaryPath.toString())
            if (!sourceFile.isFile || !shouldCompress(ext, sourceFile.length(), Settings.readerNetworkCacheCompressLossy.value, mode)) {
                return
            }
            val key = sourceFile.absolutePath
            if (!scheduledPaths.add(key)) return
            backgroundScope.launch {
                try {
                    // Let foreground decode + display finish without CPU/RAM contention.
                    delay(BACKGROUND_START_DELAY_MS)
                    if (!sourceFile.isFile) return@launch
                    val published = compressFileIfNeeded(sourceFile, primaryPath, originalFileName)
                    if (published != null) {
                        OriginDiskCache.scheduleTrim()
                        onPublished?.invoke(published)
                    }
                } finally {
                    scheduledPaths.remove(key)
                }
            }
        }

        /**
         * Compress a staged temp file [sourceFile] into a sibling of [primaryPath] if
         * compression is enabled and [originalFileName] is eligible.
         *
         * Returns the published compressed sibling [Path] on success (with [sourceFile]
         * untouched; caller deletes [sourceFile] as appropriate), or `null` if skipped
         * (original mode, efficient format, animated PNG, compressed not smaller, or
         * codec failure).
         */
        suspend fun compressFileIfNeeded(
            sourceFile: File,
            primaryPath: Path,
            originalFileName: String,
        ): Path? {
            val mode = current()
            if (mode == Original) return null
            val ext = FileUtils.getExtensionFromFilename(
                originalFileName.substringAfterLast('/').substringAfterLast('\\'),
            )?.lowercase()?.removePrefix(".") ?: return null
            if (!sourceFile.isFile || !shouldCompress(ext, sourceFile.length(), Settings.readerNetworkCacheCompressLossy.value, mode)) return null

            return withContext(Dispatchers.IO) {
                HdrConvertCache.withFullConvertSlot {
                    try {
                        when {
                            ext in JXR_EXTENSIONS || ext == "jxl" -> compressLibFile(
                                sourceFile = sourceFile,
                                primaryPath = primaryPath,
                                originalFileName = originalFileName,
                                codec = if (ext == "jxl") LibCodec.Jxl else LibCodec.Jxr,
                                mode = mode,
                            )
                            ext in JPEG2000_EXTENSIONS -> compressJpeg2000File(
                                sourceFile = sourceFile,
                                primaryPath = primaryPath,
                                originalFileName = originalFileName,
                                mode = mode,
                            )
                            else -> compressPlatformFile(
                                sourceFile = sourceFile,
                                primaryPath = primaryPath,
                                originalFileName = originalFileName,
                                ext = ext,
                                mode = mode,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.w(TAG, "Compression failed for $originalFileName ($mode): ${t.message}")
                        null
                    }
                }
            }
        }

        /**
         * Compress in-memory [bytes] into a sibling of [primaryPath] if compression is enabled.
         * Writes [bytes] to a temporary file under [primaryPath]'s parent so native codecs
         * can mmap without duplicating the buffer.
         */
        suspend fun compressBytesIfNeeded(
            bytes: ByteArray,
            primaryPath: Path,
            originalFileName: String,
        ): Path? {
            val ext = FileUtils.getExtensionFromFilename(originalFileName.substringAfterLast('/').substringAfterLast('\\')) ?: return null
            if (!shouldCompress(ext, bytes.size.toLong(), Settings.readerNetworkCacheCompressLossy.value, current())) return null
            return withContext(Dispatchers.IO) {
                val parent = File(primaryPath.parent!!.toString()).apply { mkdirs() }
                val tmp = File(parent, "${primaryPath.name}.ncsrc.${System.nanoTime()}")
                try {
                    FileOutputStream(tmp).use { it.write(bytes) }
                    compressFileIfNeeded(tmp, primaryPath, originalFileName)
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
        }

        private suspend fun compressPlatformFile(
            sourceFile: File,
            primaryPath: Path,
            originalFileName: String,
            ext: String,
            mode: NetworkCacheCompression,
        ): Path? {
            if (ext == "gif") {
                val thumbnail = ImageDecoder.decodeDrawable(ImageDecoder.createSource(sourceFile)) { decoder, _, _ ->
                    decoder.setTargetSize(1, 1)
                }
                if (thumbnail is AnimatedImageDrawable) return null
            }
            if (ext in JPEG_EXTENSIONS) {
                val hasGainMap = withStillInput(sourceFile.toOkioPath()) { input ->
                    val header = ByteArray(minOf(input.remaining(), 128 * 1024)).also { input.duplicate().get(it) }
                    sourceGainmapMarker(header) != null || AppleHdr.looksLike(header, header.size)
                }
                if (hasGainMap != false) return null
            }
            var isAnimated = false
            var isHdr = false
            var isDeepColor = false
            if (ext == "png") {
                withStillInput(sourceFile.toOkioPath()) { buf ->
                    isAnimated = isAnimatedPng(buf)
                    if (!isAnimated) {
                        isHdr = isHdrPng(buf)
                        isDeepColor = isDeepColorPng(buf, originalFileName)
                    }
                }
                if (isAnimated) return null
            }
            val target = resolveTarget(mode, isHdr = isHdr, isDeepColor = isDeepColor) ?: return null
            val outPath = HdrConvertCache.siblingOf(primaryPath, target.ext)
            val parent = File(outPath.parent!!.toString()).apply { mkdirs() }
            val tmpOut = File(parent, "${outPath.name}.tmp.${System.nanoTime()}")
            try {
                val ok = when (target) {
                    ResolvedFormat.Webp -> encodePlatformFileToWebp(sourceFile, tmpOut)
                    ResolvedFormat.Jxl -> encodeSourceToJxl(sourceFile, originalFileName, tmpOut)
                    ResolvedFormat.Jpg -> encodePlatformFileToJpg(sourceFile, originalFileName, isHdr, tmpOut)
                }
                if (!ok || tmpOut.length() <= 0L) return null
                // Keep the original when re-encoding would not save space.
                if (tmpOut.length() >= sourceFile.length()) return null
                return publishCompressed(tmpOut, primaryPath, outPath)
            } finally {
                if (tmpOut.exists()) tmpOut.delete()
            }
        }

        private suspend fun compressLibFile(
            sourceFile: File,
            primaryPath: Path,
            originalFileName: String,
            codec: LibCodec,
            mode: NetworkCacheCompression,
        ): Path? {
            if (codec == LibCodec.Jxl && withStillInput(sourceFile.toOkioPath()) { it.keepReaderContainer(codec) } != false) return null
            if (codec == LibCodec.Jxr && mode == Jpg) {
                val outPath = HdrConvertCache.siblingOf(primaryPath, ResolvedFormat.Jpg.ext)
                val outFile = File(outPath.toString())
                File(outFile.parent ?: return null).mkdirs()
                val ok = HdrConvertCache.convertFileToUhdr(sourceFile.toOkioPath(), outFile, LibCodec.Jxr)
                if (!ok || outFile.length() <= 0L) return null
                removeOtherSiblings(primaryPath, outPath)
                return outPath
            }
            if (mode == Jxl && !BuildConfig.JXL_ENCODER_ENABLED) return null

            val decodeTarget = when (mode) {
                Jxl, Auto -> StillExportTarget.JxlScRgb
                Webp, Jpg -> StillExportTarget.Jpeg
                else -> return null
            }
            val src = sourceFile.toOkioPath().asPathSource()
            return withContext(CACHE_EXPORT_QUALITY) {
                LibDirectDecode.withExportPixels(src, originalFileName, maxEdge = 0, target = decodeTarget) { pixels ->
                    val isHdr = pixels.isHdr || pixels.scrgb
                    val isDeepColor = pixels.sourceBitDepth > 8 || pixels.f16 || pixels.f32
                    val target = resolveTarget(mode, isHdr = isHdr, isDeepColor = isDeepColor) ?: return@withExportPixels null
                    val outPath = HdrConvertCache.siblingOf(primaryPath, target.ext)
                    val parent = File(outPath.parent!!.toString()).apply { mkdirs() }
                    val tmpOut = File(parent, "${outPath.name}.tmp.${System.nanoTime()}")
                    try {
                        val ok = when (target) {
                            ResolvedFormat.Jxl -> {
                                // Match original transfer with zero pixel processing:
                                // scRGB JXR encodes directly as scRGB linear JXL (format 3/4).
                                val jxlTarget = if (isHdr) StillExportTarget.JxlScRgb else StillExportTarget.Jxl
                                pixels.writeResolved(jxlTarget, tmpOut, CACHE_EXPORT_QUALITY)
                            }
                            ResolvedFormat.Webp -> encodeDirectPixelsToWebp(pixels, tmpOut)
                            ResolvedFormat.Jpg -> pixels.writeResolved(
                                if (isHdr) StillExportTarget.JpegHdr else StillExportTarget.Jpeg,
                                tmpOut,
                                CACHE_EXPORT_QUALITY,
                            )
                        }
                        if (!ok || tmpOut.length() <= 0L) return@withExportPixels null
                        if (tmpOut.length() >= sourceFile.length()) return@withExportPixels null
                        publishCompressed(tmpOut, primaryPath, outPath)
                    } finally {
                        if (tmpOut.exists()) tmpOut.delete()
                    }
                }
            }
        }

        private suspend fun compressJpeg2000File(
            sourceFile: File,
            primaryPath: Path,
            originalFileName: String,
            mode: NetworkCacheCompression,
        ): Path? {
            if (mode == Jpg) {
                val outPath = HdrConvertCache.siblingOf(primaryPath, ResolvedFormat.Jpg.ext)
                val outFile = File(outPath.toString())
                File(outFile.parent ?: return null).mkdirs()
                val ok = HdrConvertCache.convertFileToUhdr(sourceFile.toOkioPath(), outFile, LibCodec.Jpeg2000)
                if (!ok || outFile.length() <= 0L) return null
                removeOtherSiblings(primaryPath, outPath)
                return outPath
            }
            if (mode == Webp) {
                val outPath = HdrConvertCache.siblingOf(primaryPath, ResolvedFormat.Webp.ext)
                val parent = File(outPath.parent!!.toString()).apply { mkdirs() }
                val tmpOut = File(parent, "${outPath.name}.tmp.${System.nanoTime()}")
                try {
                    val bmp = withStillInput(sourceFile.toOkioPath()) { buf ->
                        decodeJpeg2000BufferBitmap(buf, 0)
                    } ?: return null
                    val ok = try {
                        compressBitmapToWebp(bmp, tmpOut)
                    } finally {
                        bmp.recycle()
                    }
                    if (!ok || tmpOut.length() <= 0L) return null
                    return publishCompressed(tmpOut, primaryPath, outPath)
                } finally {
                    if (tmpOut.exists()) tmpOut.delete()
                }
            }
            if (mode == Jxl && !BuildConfig.JXL_ENCODER_ENABLED) return null
            val src = sourceFile.toOkioPath().asPathSource()
            return withContext(CACHE_EXPORT_QUALITY) {
                LibDirectDecode.withExportPixels(src, originalFileName, maxEdge = 0, target = StillExportTarget.Jxl) { pixels ->
                    val isDeepColor = pixels.sourceBitDepth > 8 || pixels.f16 || pixels.f32
                    val target = resolveTarget(mode, isHdr = false, isDeepColor = isDeepColor) ?: return@withExportPixels null
                    val outPath = HdrConvertCache.siblingOf(primaryPath, target.ext)
                    val parent = File(outPath.parent!!.toString()).apply { mkdirs() }
                    val tmpOut = File(parent, "${outPath.name}.tmp.${System.nanoTime()}")
                    try {
                        val ok = when (target) {
                            ResolvedFormat.Jxl -> pixels.writeResolved(StillExportTarget.Jxl, tmpOut, CACHE_EXPORT_QUALITY)
                            ResolvedFormat.Webp -> encodeDirectPixelsToWebp(pixels, tmpOut)
                            ResolvedFormat.Jpg -> pixels.writeResolved(StillExportTarget.Jpeg, tmpOut, CACHE_EXPORT_QUALITY)
                        }
                        if (!ok || tmpOut.length() <= 0L || tmpOut.length() >= sourceFile.length()) return@withExportPixels null
                        publishCompressed(tmpOut, primaryPath, outPath)
                    } finally {
                        if (tmpOut.exists()) tmpOut.delete()
                    }
                }
            }
        }

        private suspend fun encodeSourceToJxl(
            sourceFile: File,
            originalFileName: String,
            tmpOut: File,
        ): Boolean {
            val res = sourceEncodedExport(
                source = sourceFile.toOkioPath(),
                name = originalFileName,
                target = StillExportTarget.Jxl,
                quality = CACHE_EXPORT_QUALITY,
            ) ?: return false
            return try {
                if (res.file.length() <= 0L) return false
                CachePagePublish.atomicReplaceFile(res.file, tmpOut)
            } finally {
                if (res.file.exists()) res.file.delete()
            }
        }

        private suspend fun encodePlatformFileToJpg(
            sourceFile: File,
            originalFileName: String,
            isHdr: Boolean,
            tmpOut: File,
        ): Boolean {
            if (isHdr) {
                val src = sourceFile.toOkioPath().asPathSource()
                return withContext(CACHE_EXPORT_QUALITY) {
                    LibDirectDecode.withExportPixels(src, originalFileName, maxEdge = 0, target = StillExportTarget.JpegHdr) { pixels ->
                        pixels.writeResolved(StillExportTarget.JpegHdr, tmpOut, CACHE_EXPORT_QUALITY)
                    } == true
                }
            }
            val res = sourceEncodedExport(
                source = sourceFile.toOkioPath(),
                name = originalFileName,
                target = StillExportTarget.Jpeg,
                quality = CACHE_EXPORT_QUALITY,
            )
            if (res != null) {
                return try {
                    res.file.length() > 0L && CachePagePublish.atomicReplaceFile(res.file, tmpOut)
                } finally {
                    if (res.file.exists()) res.file.delete()
                }
            }
            val bmp = decodePlatformSoftwareBitmap(sourceFile) ?: return false
            return try {
                FileOutputStream(tmpOut).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, CACHE_JPEG_QUALITY, out)
                }
            } finally {
                bmp.recycle()
            }
        }

        private fun encodePlatformFileToWebp(sourceFile: File, tmpOut: File): Boolean {
            val bmp = decodePlatformSoftwareBitmap(sourceFile) ?: return false
            return try {
                compressBitmapToWebp(bmp, tmpOut)
            } finally {
                bmp.recycle()
            }
        }

        private fun decodePlatformSoftwareBitmap(sourceFile: File): Bitmap? {
            val decoded = runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(sourceFile)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) return decoded
            return BitmapFactory.decodeFile(
                sourceFile.absolutePath,
                BitmapFactory.Options().apply {
                    inScaled = false
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            )
        }

        private fun encodeDirectPixelsToWebp(pixels: DirectPixels, tmpOut: File): Boolean {
            val w = pixels.width
            val h = pixels.height
            if (w <= 0 || h <= 0 || pixels.f32) return false
            val buf = pixels.nativePixels?.duplicate()?.apply { clear() }
                ?: ByteBuffer.wrap(pixels.pixels)
            val cs = when {
                pixels.f16 -> ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
                pixels.gamut == 1 -> ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
                pixels.gamut == 2 -> ColorSpace.get(ColorSpace.Named.BT2020)
                else -> ColorSpace.get(ColorSpace.Named.SRGB)
            }
            val cfg = if (pixels.f16) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
            val bmp = Bitmap.createBitmap(w, h, cfg, true, cs)
            return try {
                bmp.copyPixelsFromBuffer(buf)
                compressBitmapToWebp(bmp, tmpOut)
            } finally {
                bmp.recycle()
            }
        }

        private fun compressBitmapToWebp(bitmap: Bitmap, tmpOut: File): Boolean {
            val encodable = if (bitmap.config == Bitmap.Config.ARGB_8888 || bitmap.config == Bitmap.Config.RGB_565) {
                bitmap
            } else {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return false
            }
            return try {
                FileOutputStream(tmpOut).use { out ->
                    encodable.compress(Bitmap.CompressFormat.WEBP_LOSSY, CACHE_WEBP_QUALITY, out)
                }
            } finally {
                if (encodable !== bitmap) encodable.recycle()
            }
        }

        private fun publishCompressed(tmpOut: File, primaryPath: Path, outPath: Path): Path? {
            val outFile = File(outPath.toString())
            if (!CachePagePublish.atomicReplaceFile(tmpOut, outFile)) return null
            removeOtherSiblings(primaryPath, outPath)
            return outPath
        }

        private fun removeOtherSiblings(primaryPath: Path, keep: Path) {
            val keepAbs = File(keep.toString()).absolutePath
            for (candidate in HdrConvertCache.pageCacheCandidates(primaryPath)) {
                val f = File(candidate.toString())
                if (f.absolutePath != keepAbs && f.exists()) {
                    f.delete()
                }
            }
        }

        /** True when PNG contains an `acTL` animation control chunk before `IDAT`. */
        internal fun isAnimatedPng(buffer: ByteBuffer): Boolean {
            val bytes = buffer.asReadOnlyBuffer().order(ByteOrder.BIG_ENDIAN)
            if (bytes.remaining() < 33 || bytes.long != 0x89504e470d0a1a0aUL.toLong()) return false
            bytes.position(bytes.position() + 25) // IHDR chunk (4 len + 4 type + 13 data + 4 crc)
            while (bytes.remaining() >= 12) {
                val size = bytes.int.toLong() and 0xffffffffL
                val type = bytes.int
                if (size > bytes.remaining() - 4L) return false
                when (type) {
                    0x6163544c -> return true // acTL
                    0x49444154, 0x49454e44 -> return false // IDAT / IEND
                }
                bytes.position(bytes.position() + size.toInt() + 4)
            }
            return false
        }

        private fun isDeepColorPng(buffer: ByteBuffer, fileNameHint: String): Boolean {
            val dup = buffer.asReadOnlyBuffer()
            val n = minOf(dup.remaining(), 64)
            if (n < 25) return false
            val prefix = ByteArray(n)
            dup.get(prefix)
            return PlatformBitDepth.probe(prefix, n, fileNameHint) == BitDepthClass.HIGH
        }

        private fun isHdrPng(buffer: ByteBuffer): Boolean {
            val meta = PngHdrMetadata.probe(buffer)
            if (meta != null && (meta.transfer == 16 || meta.transfer == 18)) return true
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(StillBufferInputStream(buffer.slice()), null, opts)
            val cs = opts.outColorSpace ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                if (cs == ColorSpace.get(ColorSpace.Named.BT2020_PQ) ||
                    cs == ColorSpace.get(ColorSpace.Named.BT2020_HLG)
                ) {
                    return true
                }
            }
            return cs == ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB) ||
                cs == ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)
        }

        private fun Path.asPathSource(): PathSource = object : PathSource {
            override val source: Path = this@asPathSource
            override val type: String = FileUtils.getExtensionFromFilename(name) ?: "bin"
            override fun close() = Unit
        }
    }
}
