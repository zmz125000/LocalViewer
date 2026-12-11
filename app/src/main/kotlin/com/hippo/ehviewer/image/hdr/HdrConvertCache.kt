package com.hippo.ehviewer.image.hdr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Process
import android.util.Log
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.toUri
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.byteBufferSource
import com.hippo.ehviewer.jni.convertAvifBufferToUltraHdr
import com.hippo.ehviewer.jni.convertAvifBytesToUltraHdr
import com.hippo.ehviewer.jni.convertAvifBytesToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertAvifFdToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJpeg2000BufferToUltraHdr
import com.hippo.ehviewer.jni.convertJpeg2000BytesToUltraHdr
import com.hippo.ehviewer.jni.convertJpeg2000BytesToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJpeg2000FdToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJxlBufferToUltraHdr
import com.hippo.ehviewer.jni.convertJxlBytesToUltraHdr
import com.hippo.ehviewer.jni.convertJxlBytesToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJxlFdToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJxrBufferToUltraHdr
import com.hippo.ehviewer.jni.convertJxrBytesToUltraHdr
import com.hippo.ehviewer.jni.convertJxrBytesToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.convertJxrFdToUltraHdrMaxEdge
import com.hippo.ehviewer.jni.decodeJpeg2000Bitmap
import com.hippo.ehviewer.jni.decodeJpeg2000BufferBitmap
import com.hippo.ehviewer.jni.extractRawPreviewBytes
import com.hippo.ehviewer.jni.probeAvifBufferHdrKind
import com.hippo.ehviewer.jni.probeAvifHdrKind
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.util.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

/**
 * Lib still codecs (JXR / JXL / absolute PQ-AVIF) and Ultra HDR convert cache.
 *
 * ## All Lib routes → Ultra HDR JPEG
 * Platform cannot open JXR/JXL; convert is the unified Coil path for both SDR and HDR
 * content (SDR simply yields a base JPEG without a useful gain map).
 *
 * ## Network B1 pipeline (lib candidates)
 * Download to **RAM** → convert slot → commit only `.jpg` (drop original).
 * No discarded multi-30MB originals on disk after convert.
 *
 * Platform formats (gain-map AVIF, JPEG, HEIC including ProXDR…) stay on ImageDecoder.
 * ProXDR attaches [android.graphics.Gainmap] after Coil decode (no UHDR convert).
 *
 * Public surface: [ensureCoilReady], [ensureUhdrFromBytes], [finalizeNetworkBytes],
 * [finalizeNetworkDownload], [writeThumb] / [writeThumbFromBytes].
 */
object HdrConvertCache {
    private const val TAG = "HdrConvert"

    // ICC working-gamut / HLG fixes and shared scRGB white normalization.
    // Local derived JPEGs must be regenerated rather than replaying old colors.
    private const val COLOR_PIPELINE_REVISION = 2
    private const val THUMB_WEBP_QUALITY = OriginDiskCache.THUMB_QUALITY

    private val pathLocks = ConcurrentHashMap<String, Mutex>()

    /**
     * Full-page UHDR (reader / page cache, [maxEdge] = 0).
     * One full-res JXR/JXL/PQ-AVIF holds multi‑MB compressed + F16 RGBA + encode
     * scratch — keep concurrency bounded to avoid blocking GC Alloc.
     * **Not shared with thumbs** so library scroll MaxEdge work cannot starve the reader.
     */
    private val fullConvertSlots = Semaphore(2)

    /**
     * Shared image, PDF and archive thumbnail work. Separate from full reader
     * conversions; nested stages of one thumbnail reuse the same admission.
     */
    private val thumbConvertSlots = ThumbnailWorkGate()

    /**
     * Background-priority workers for native thumbnail decode/encode so folder
     * scroll UI/RenderThread are not starved by software codecs.
     */
    internal val thumbDispatcher by lazy {
        val nextId = AtomicInteger(1)
        Executors.newFixedThreadPool(3) { runnable ->
            Thread(
                {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    runnable.run()
                },
                "LocalViewer:Thumb-${nextId.getAndIncrement()}",
            ).apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }

    suspend fun <T> withThumbConvertSlot(block: suspend () -> T): T = thumbConvertSlots.run(block)

    internal suspend fun <T> withFullConvertSlot(block: suspend () -> T): T = fullConvertSlots.withPermit { block() }

    private suspend fun <T> withConvertSlot(maxEdge: Int, block: suspend () -> T): T = if (maxEdge > 0) withThumbConvertSlot(block) else fullConvertSlots.withPermit { block() }

    /**
     * Exts that *can* use the RAM → classify → UHDR convert pipeline on network download
     * (avoids writing full original then discarding it).
     *
     * Prefer [usesNetworkLibConvert] for actual download routing — experimental
     * [Settings.readerLibDirectBitmap] keeps the original and decodes via [LibDirectDecode].
     */
    fun isRamPipelineCandidate(fileName: String): Boolean {
        val ext = FileUtils.getExtensionFromFilename(fileName)?.lowercase()
        return isLibStillExtension(ext) || ext == "avif"
    }

    /**
     * Network page download should RAM→convert→`.jpg` (B1).
     * Lib-direct or advanced-color AVIF/HEIF keeps the original and uses normal
     * prefetch slots. The reader selects the platform or native deep-color decoder.
     */
    fun usesNetworkLibConvert(fileName: String): Boolean = isRamPipelineCandidate(fileName) && !keepOriginalOnNetwork(fileName)

    /** Keep original bytes on network finalize (no UHDR encode). */
    private fun keepOriginalOnNetwork(fileName: String): Boolean = Settings.readerLibDirectBitmap.value || Settings.readerSdrToneMappingEnabled ||
        keepHeifPrecisionOriginal(fileName, Settings.readerAdvancedColor.value, Settings.preferNativeHeifAvif.value)

    /** Derived Ultra HDR for local files (user originals untouched). */
    private val localRoot: Path by lazy(LazyThreadSafetyMode.PUBLICATION) {
        File(appCtx.applicationInfo.dataDir, "cache/hdr_ultrahdr").toOkioPath()
    }

    fun ensureLocalRoot() {
        File(localRoot.toString()).mkdirs()
    }

    /**
     * Sibling path with [ext] for a network/extract page cache file.
     * `…/deadbeef.png` → `…/deadbeef.webp`.
     */
    fun siblingOf(cachePath: Path, ext: String): Path {
        val hash = cachePath.name.substringBefore('.')
        val cleanExt = ext.lowercase().removePrefix(".").ifEmpty { "bin" }
        return cachePath.parent!! / "$hash.$cleanExt"
    }

    /**
     * Converted Ultra HDR path for a network/extract page cache file.
     * `…/deadbeef.avif` → `…/deadbeef.jpg`; already-`*.jpg` primary stays itself.
     */
    fun uhdrSiblingOf(cachePath: Path): Path = siblingOf(cachePath, "jpg")

    /**
     * All possible on-disk cache paths for [primary] (primary + compressed/UHDR siblings).
     * Pure path math (no File I/O) — safe on the main thread.
     */
    fun pageCacheCandidates(primary: Path): List<Path> {
        val ext = FileUtils.getExtensionFromFilename(primary.name)?.lowercase().orEmpty()
        return when {
            NetworkCacheCompression.hasCompressedSiblings(ext) -> buildList(4) {
                add(primary)
                for (s in COMPRESSED_SIBLING_EXTS) {
                    if (s != ext) add(siblingOf(primary, s))
                }
            }
            ext == "jxl" || ext == "ajxl" || ext == "avif" -> listOf(primary, uhdrSiblingOf(primary))
            else -> listOf(primary)
        }
    }

    private val COMPRESSED_SIBLING_EXTS = listOf("webp", "jxl", "jpg")

    /**
     * Network page cache name (original extension for primary key).
     * After convert/compression, [resolvePagePath] prefers the cached sibling.
     */
    fun networkStorageName(hash: String, originalExt: String): String {
        val ext = originalExt.lowercase().removePrefix(".").ifEmpty { "bin" }
        return "$hash.$ext"
    }

    /**
     * Prefer converted Ultra HDR or compressed sibling when present; else [primary].
     * With [Settings.readerLibDirectBitmap], prefer [primary] when present so
     * [LibDirectDecode] gets the original codec file (stale `.jpg` siblings ignored).
     *
     * **Disk I/O** ([File.isFile]) — call off main only. Main-thread presence checks must use
     * pure [pageCacheCandidates] + an in-memory set (see Smb/WebDav `isPageCached`).
     */
    fun resolvePagePath(primary: Path): Path {
        val primaryPresent = isPresent(primary)
        if (primaryPresent) {
            if (Settings.readerLibDirectBitmap.value || Settings.readerSdrToneMappingEnabled || keepHeifPrecisionOriginal(primary.name, Settings.readerAdvancedColor.value, Settings.preferNativeHeifAvif.value)) {
                return primary
            }
            val uhdr = uhdrSiblingOf(primary)
            if (uhdr.toString() != primary.toString() && isPresent(uhdr)) {
                if (primary.name.endsWith(".avif", ignoreCase = true)) {
                    val route = classifyPath(primary)
                    if (route is StillRoute.Lib && route.forceDirect) return primary
                }
                return uhdr
            }
            return primary
        }
        val candidates = pageCacheCandidates(primary)
        for (i in 1 until candidates.size) {
            val cand = candidates[i]
            if (isPresent(cand)) return cand
        }
        return primary
    }

    /** Disk presence probe — not StrictMode-safe on main. */
    fun isPresent(path: Path): Boolean {
        val f = File(path.toString())
        return f.isFile && f.length() > 0L
    }

    fun localDerivedPath(source: Path, keyPrefix: String = "local"): Path {
        val meta = source.metadataOrNull()
        val mtime = meta?.lastModifiedAtMillis ?: 0L
        val size = meta?.size ?: 0L
        val key = "$COLOR_PIPELINE_REVISION:$keyPrefix:$source:$mtime:$size"
        return localRoot / "${sha256Hex(key)}.jpg"
    }

    /**
     * Ensure lib sources are available as Ultra HDR JPEG for Coil.
     * Platform / gain-map return [source] unchanged.
     */
    suspend fun ensureDisplayFile(source: Path, fileNameHint: String = source.name): Path = withContext(Dispatchers.IO) {
        val route = classifyPath(source, fileNameHint)
        if (!route.needsUhdr) return@withContext source
        ensureUhdrLocal(source, (route as StillRoute.Lib).codec)
    }

    /** Alias for [ensureDisplayFile]. */
    suspend fun ensureReadable(source: Path, fileNameHint: String = source.name): Path = ensureDisplayFile(source, fileNameHint)

    /** Local Coil covers: Coil-ready path (UHDR for lib, else original). */
    suspend fun ensureCoverSource(source: Path, fileNameHint: String = source.name): Path = ensureCoilReady(source, fileNameHint)

    /**
     * Reader/cache chokepoint: any path → **Coil / ImageDecoder-ready** file.
     * - Platform / gain-map / ProXDR HEIC → [source] (ProXDR attaches Gainmap after decode)
     * - Lib (JXR/JXL/JPEG 2000/PQ-AVIF) → JPEG under [localRoot]
     */
    suspend fun ensureCoilReady(source: Path, fileNameHint: String = source.name): Path = withContext(Dispatchers.IO) {
        val ext = FileUtils.getExtensionFromFilename(fileNameHint)?.lowercase()
            ?: FileUtils.getExtensionFromFilename(source.name)?.lowercase()
        if (!isHdrConvertCandidateExtension(ext)) return@withContext source
        // Already a derived Ultra HDR jpeg in our cache.
        if (source.name.endsWith(".jpg", ignoreCase = true) &&
            source.toString().contains("hdr_ultrahdr")
        ) {
            return@withContext source
        }
        val route = classifyPath(source, fileNameHint)
        // OppoProxdr / PlatformGainMap / Platform: leave original HEIC for Coil.
        if (!route.needsUhdr) return@withContext source
        ensureUhdrLocal(source, (route as StillRoute.Lib).codec)
    }

    /**
     * In-memory archive pages → Coil-ready file on disk.
     * Platform / ProXDR bytes written as-is; lib formats converted.
     */
    suspend fun ensureCoilReadyFromBytes(bytes: ByteArray, fileNameHint: String): Path = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) error("empty image buffer: $fileNameHint")
        val route = classify(bytes, bytes.size, fileNameHint)
        when {
            route.needsUhdr -> ensureUhdrFromBytes(bytes, fileNameHint)
            else -> {
                // Platform / gain-map / ProXDR: materialize so PathSource open is uniform.
                ensureLocalRoot()
                val ext = guessPlatformExt(bytes, fileNameHint)
                val dest = localRoot / "${sha256HexBytes(bytes)}.$ext"
                val f = File(dest.toString())
                if (!f.isFile || f.length() == 0L) {
                    writeBytesAtomic(bytes, f)
                }
                dest
            }
        }
    }

    private fun guessPlatformExt(bytes: ByteArray, fileNameHint: String): String {
        FileUtils.getExtensionFromFilename(fileNameHint)?.lowercase()
            ?.takeIf { it.isNotEmpty() && it != "bin" }
            ?.let { return it }
        if (bytes.size >= 3 &&
            bytes[0].toInt() and 0xff == 0xff &&
            bytes[1].toInt() and 0xff == 0xd8
        ) {
            return "jpg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte()
        ) {
            return "png"
        }
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()
        ) {
            return "webp"
        }
        if (bytes.size >= 12 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            return "avif"
        }
        return "jpg"
    }

    /**
     * Write a long-edge [maxEdge] browse/cover thumb next to caller-owned [dest]
     * (canonical `.webp` path, or leftover `.jpg`).
     *
     * - Lib (JXR/JXL/PQ-AVIF): MaxEdge Ultra HDR JPEG on the `.jpg` sibling — no WebP
     * - Platform: ImageDecoder subsample → WebP at [dest]
     */
    suspend fun writeThumbJpeg(
        source: Path,
        destJpeg: File,
        maxEdge: Int = OriginDiskCache.THUMB_EDGE,
        quality: Int = THUMB_WEBP_QUALITY,
        fileNameHint: String = source.name,
    ): Boolean = writeThumb(source, destJpeg, maxEdge, quality, fileNameHint)

    suspend fun writeThumb(
        source: Path,
        dest: File,
        maxEdge: Int = OriginDiskCache.THUMB_EDGE,
        quality: Int = THUMB_WEBP_QUALITY,
        fileNameHint: String = source.name,
        onDecoded: ((width: Int, height: Int) -> Unit)? = null,
    ): Boolean = withContext(thumbDispatcher) {
        // Existing thumb is not a decode — do not report a size.
        if (OriginDiskCache.existingThumb(dest) != null) return@withContext true
        withThumbConvertSlot {
            val edge = maxEdge.coerceIn(64, 2048)
            // Like the video thumbnail path, try the provider's cached/embedded
            // preview before decoding the HEIC primary image. Keep the Binder
            // request inside thumbnail admission, including for plain SDR HEIC.
            if (isHeicImageExtension(FileUtils.getExtensionFromFilename(fileNameHint)) &&
                writeProviderThumb(source, dest, edge, quality)
            ) {
                onDecoded?.let { reportThumbSize(dest, it) }
                OriginDiskCache.scheduleTrim()
                return@withThumbConvertSlot true
            }
            val route = classifyPath(source, fileNameHint, forNativeThumbnail = android.os.Process.is64Bit())
            ThumbnailMemory.withPath(source, (route as? StillRoute.Lib)?.codec, edge) {
                if (route is StillRoute.Lib && route.codec == LibCodec.Raw) {
                    val preview = RawPreviewCache.ensureJpeg(source, demosaicFallback = false) ?: return@withPath false
                    val rawOk = writePlatformThumb(preview, dest, edge, quality)
                    if (rawOk && OriginDiskCache.existingThumb(dest) != null) {
                        onDecoded?.let { reportThumbSize(dest, it) }
                        OriginDiskCache.scheduleTrim()
                        return@withPath true
                    }
                    return@withPath false
                }
                val ok = if (route is StillRoute.Lib && route.codec == LibCodec.HevcHdr) {
                    val input = object : PathSource {
                        override val source = source
                        override val type = FileUtils.getExtensionFromFilename(fileNameHint) ?: "heic"
                        override fun close() = Unit
                    }
                    writeHeifThumb(input, dest, edge, quality)
                } else if (route.needsUhdr) {
                    val lib = route as StillRoute.Lib
                    writeConvertThumb(source, dest, edge, fileNameHint, lib.codec)
                } else {
                    writePlatformThumb(source, dest, edge, quality)
                }
                if (ok && OriginDiskCache.existingThumb(dest) != null) {
                    onDecoded?.let { reportThumbSize(dest, it) }
                    OriginDiskCache.scheduleTrim()
                    true
                } else {
                    false
                }
            }
        }
    }

    /**
     * Archive / in-memory absolute HDR → Ultra HDR under [localRoot].
     * Used by [com.hippo.ehviewer.image.Image] for [com.hippo.ehviewer.image.ByteBufferSource].
     */
    suspend fun ensureUhdrFromBytes(bytes: ByteArray, fileNameHint: String): Path = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) error("empty HDR buffer: $fileNameHint")
        val route = classify(bytes, bytes.size, fileNameHint)
        if (!route.needsUhdr) error("not UHDR content: $fileNameHint route=$route")
        val lib = route as StillRoute.Lib
        ensureLocalRoot()
        val dest = localRoot / "$COLOR_PIPELINE_REVISION-${sha256HexBytes(bytes)}.jpg"
        val destFile = File(dest.toString())
        if (destFile.isFile && destFile.length() > 0L) return@withContext dest
        if (lib.codec == LibCodec.AvifPq) {
            when (probeAvifHdrKind(bytes)) {
                1 -> error("gain-map AVIF should use platform path: $fileNameHint")
            }
        }
        if (!convertToUhdr(bytes, destFile, lib.codec, maxEdge = 0)) {
            if (lib.codec == LibCodec.AvifPq) {
                // Soft path: caller may fall back to Coil; we still need a file — write raw.
                Log.w(TAG, "AVIF PQ convert failed from bytes: $fileNameHint")
                error("AVIF PQ convert failed: $fileNameHint")
            }
            error("${lib.codec} convert failed: $fileNameHint")
        }
        OriginDiskCache.scheduleTrim()
        dest
    }

    /**
     * Network B1: bytes already in RAM → classify → lib convert to `.jpg` / else keep original.
     * With [Settings.readerLibDirectBitmap], always keep original (no convert).
     * Uses [fullConvertSlots] so downloads need not hold convert CPU.
     */
    suspend fun finalizeNetworkBytes(
        bytes: ByteArray,
        primaryPath: Path,
        originalFileName: String,
    ): Path = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) error("empty download: $originalFileName")
        if (keepOriginalOnNetwork(originalFileName)) {
            writeBytesAtomic(bytes, File(primaryPath.toString()))
            NetworkCacheCompression.scheduleBackgroundCompress(primaryPath, originalFileName)
            return@withContext primaryPath
        }
        val route = classify(bytes, bytes.size, originalFileName)
        if (!route.needsUhdr || (route is StillRoute.Lib && route.forceDirect) ||
            (route is StillRoute.Lib && ByteBuffer.wrap(bytes).keepReaderContainer(route.codec))
        ) {
            writeBytesAtomic(bytes, File(primaryPath.toString()))
            NetworkCacheCompression.scheduleBackgroundCompress(primaryPath, originalFileName)
            return@withContext primaryPath
        }
        val lib = route as StillRoute.Lib
        val outPath = uhdrSiblingOf(primaryPath)
        val outFile = File(outPath.toString())
        File(outFile.parent ?: error("no parent")).mkdirs()
        val ok = convertToUhdr(bytes, outFile, lib.codec, maxEdge = 0)
        if (ok) {
            val primary = File(primaryPath.toString())
            if (primary.absolutePath != outFile.absolutePath) primary.delete()
            return@withContext outPath
        }
        if (lib.codec == LibCodec.AvifPq) {
            writeBytesAtomic(bytes, File(primaryPath.toString()))
            return@withContext primaryPath
        }
        error("Lib convert failed for $originalFileName")
    }

    /**
     * Commit a network page download from a disk temp (legacy / non-RAM path).
     * Prefer [finalizeNetworkBytes] for lib/avif candidates when convert is on.
     * With [Settings.readerLibDirectBitmap], commits original to [primaryPath] only.
     */
    suspend fun finalizeNetworkDownload(
        tmp: File,
        primaryPath: Path,
        originalFileName: String,
    ): Path = withContext(Dispatchers.IO) {
        if (keepOriginalOnNetwork(originalFileName)) {
            commitTmp(tmp, File(primaryPath.toString()))
            NetworkCacheCompression.scheduleBackgroundCompress(primaryPath, originalFileName)
            return@withContext primaryPath
        }
        val route = classify(tmp, fileNameHint = originalFileName)
        if (!route.needsUhdr || (route is StillRoute.Lib && route.forceDirect) ||
            (route is StillRoute.Lib && withStillInput(tmp.toOkioPath()) { it.keepReaderContainer(route.codec) } == true)
        ) {
            commitTmp(tmp, File(primaryPath.toString()))
            NetworkCacheCompression.scheduleBackgroundCompress(primaryPath, originalFileName)
            return@withContext primaryPath
        }
        val lib = route as StillRoute.Lib
        val outPath = uhdrSiblingOf(primaryPath)
        val outFile = File(outPath.toString())
        val ok = convertFileToUhdr(tmp.toOkioPath(), outFile, lib.codec)
        if (ok) {
            tmp.delete()
            val primary = File(primaryPath.toString())
            if (primary.absolutePath != outFile.absolutePath) primary.delete()
            return@withContext outPath
        }
        if (lib.codec == LibCodec.AvifPq) {
            commitTmp(tmp, File(primaryPath.toString()))
            return@withContext primaryPath
        }
        tmp.delete()
        error("HDR convert failed for $originalFileName")
    }

    /**
     * [writeThumbFromBytes] hint when [bytes] are the embedded preview JPEG, not the
     * RAW container. A RAW extension would send those bytes through LibRaw.
     */
    const val EMBEDDED_JPEG_NAME = "preview.jpg"

    /**
     * Browse thumb from in-memory download — **MaxEdge only** for HDR (no full-page UHDR).
     * Does not write page-cache originals.
     */
    suspend fun writeThumbFromBytes(
        bytes: ByteArray,
        destJpeg: File,
        maxEdge: Int = OriginDiskCache.THUMB_EDGE,
        quality: Int = THUMB_WEBP_QUALITY,
        fileNameHint: String,
        onDecoded: ((width: Int, height: Int) -> Unit)? = null,
    ): Boolean = withContext(thumbDispatcher) {
        if (OriginDiskCache.existingThumb(destJpeg) != null) return@withContext true
        if (bytes.isEmpty()) return@withContext false
        withThumbConvertSlot {
            val edge = maxEdge.coerceIn(64, 2048)
            val route = classify(bytes, bytes.size, fileNameHint, forNativeThumbnail = android.os.Process.is64Bit())
            ThumbnailMemory.withBytes(bytes, (route as? StillRoute.Lib)?.codec, edge) {
                if (route is StillRoute.Lib && route.codec == LibCodec.Raw) {
                    val preview = File.createTempFile("rawprev", ".jpg", appCtx.cacheDir)
                    val rawOk = try {
                        (
                            writeLocatedRawJpeg(bytes, preview) ||
                                extractRawPreviewBytes(bytes, preview.absolutePath, false) == 0
                            ) &&
                            writePlatformThumb(preview.toOkioPath(), destJpeg, edge, quality)
                    } finally {
                        preview.delete()
                    }
                    if (rawOk && OriginDiskCache.existingThumb(destJpeg) != null) {
                        onDecoded?.let { reportThumbSize(destJpeg, it) }
                        OriginDiskCache.scheduleTrim()
                        return@withBytes true
                    }
                    return@withBytes false
                }
                val ok = if (route is StillRoute.Lib && route.codec == LibCodec.HevcHdr) {
                    writeHeifThumb(byteBufferSource(ByteBuffer.wrap(bytes)) {}, destJpeg, edge, quality)
                } else if (route.needsUhdr) {
                    val lib = route as StillRoute.Lib
                    writeConvertThumbBytes(bytes, destJpeg, edge, lib.codec)
                } else {
                    writePlatformThumbBytes(bytes, destJpeg, edge, quality)
                }
                if (ok && OriginDiskCache.existingThumb(destJpeg) != null) {
                    onDecoded?.let { reportThumbSize(destJpeg, it) }
                    OriginDiskCache.scheduleTrim()
                    true
                } else {
                    false
                }
            }
        }
    }

    /** Aspect of a thumb just written. Uniform scale keeps landscape vs portrait. */
    private fun reportThumbSize(dest: File, onDecoded: (Int, Int) -> Unit) {
        val path = OriginDiskCache.existingThumb(dest)?.toString() ?: dest.takeIf { it.isFile }?.path ?: return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) onDecoded(opts.outWidth, opts.outHeight)
    }

    // ── private convert pipeline ──────────────────────────────────────────

    private suspend fun ensureUhdrLocal(source: Path, codec: LibCodec): Path {
        if (codec == LibCodec.AvifPq && isHeicImageExtension(source.name.substringAfterLast('.', ""))) {
            Log.i(TAG, "HEIC/HEIF → platform path (not libavif): ${source.name}")
            return source
        }
        val dest = localDerivedPath(source)
        ensureLocalRoot()
        val destFile = File(dest.toString())
        if (destFile.isFile && destFile.length() > 0L) return dest

        if (convertFileToUhdr(source, destFile, codec)) return dest
        if (codec == LibCodec.AvifPq) {
            Log.w(TAG, "AVIF PQ convert failed, platform fallback: ${source.name}")
            return source
        }
        error("${codec.name} → Ultra HDR convert failed: ${source.name}")
    }

    internal suspend fun finalizeFileSource(source: Path, primaryPath: Path, fileNameHint: String): Path {
        val route = classifyPath(source, fileNameHint)
        if (!route.needsUhdr || (route is StillRoute.Lib && route.forceDirect)) return source
        val codec = (route as StillRoute.Lib).codec
        val output = uhdrSiblingOf(primaryPath)
        if (convertFileToUhdr(source, File(output.toString()), codec)) return output
        if (codec == LibCodec.AvifPq) return source
        error("HDR file convert failed: $fileNameHint")
    }

    internal suspend fun convertFileToUhdr(source: Path, output: File, codec: LibCodec): Boolean = convertCapturedUhdr(output, codec) { tmp ->
        withStillInput(source) { encodeBufferUhdr(it, tmp, codec) } ?: -1
    }

    private fun encodeBufferUhdr(buffer: ByteBuffer, output: File, codec: LibCodec): Int {
        if (codec == LibCodec.AvifPq && probeAvifBufferHdrKind(buffer) == 1) return -1
        return when (codec) {
            LibCodec.Jxr -> convertJxrBufferToUltraHdr(buffer, output.absolutePath)
            LibCodec.Jxl -> convertJxlBufferToUltraHdr(buffer, output.absolutePath)
            LibCodec.AvifPq -> convertAvifBufferToUltraHdr(buffer, output.absolutePath)
            LibCodec.Jpeg2000 -> convertJpeg2000BufferToUltraHdr(buffer, output.absolutePath).let { result ->
                if (result == -100) convertJpeg2000ToJpeg(buffer, output, 0) else result
            }
            LibCodec.Raw, LibCodec.HevcHdr -> -1
        }
    }

    /** Archive mappings remain borrowed until conversion and atomic cache publication finish. */
    internal suspend fun ensureCoilReadyFromBuffer(input: ByteBuffer, fileNameHint: String, persistTo: Path?): Path = withContext(Dispatchers.IO) {
        val buffer = input.slice()
        check(buffer.isDirect && buffer.hasRemaining())
        val route = classify(buffer, fileNameHint)
        val original = persistTo != null && (keepOriginalOnNetwork(fileNameHint) || !route.needsUhdr || (route is StillRoute.Lib && route.forceDirect))
        if (original) {
            writeBufferAtomic(buffer, File(persistTo.toString()))
            return@withContext checkNotNull(persistTo)
        }
        val codec = (route as? StillRoute.Lib)?.codec ?: error("Not native image data: $fileNameHint")
        ensureLocalRoot()
        val output = if (persistTo != null) {
            uhdrSiblingOf(persistTo)
        } else {
            val digest = MessageDigest.getInstance("SHA-256").apply { update(buffer.duplicate()) }.digest()
            val hash = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
            localRoot / "$COLOR_PIPELINE_REVISION-$hash.jpg"
        }
        if (convertCapturedUhdr(File(output.toString()), codec) { encodeBufferUhdr(buffer, it, codec) }) return@withContext output
        if (codec == LibCodec.AvifPq && persistTo != null) {
            writeBufferAtomic(buffer, File(persistTo.toString()))
            return@withContext persistTo
        }
        error("Native archive convert failed: $fileNameHint")
    }

    private fun writeBufferAtomic(buffer: ByteBuffer, output: File) {
        output.parentFile?.mkdirs()
        val tmp = File("${output.absolutePath}.tmp.${System.nanoTime()}")
        try {
            FileOutputStream(tmp).channel.use { channel ->
                val source = buffer.duplicate()
                while (source.hasRemaining()) check(channel.write(source) > 0)
            }
            commitTmp(tmp, output)
        } finally {
            tmp.delete()
        }
    }

    private suspend fun convertCapturedUhdr(output: File, codec: LibCodec, encode: (File) -> Int): Boolean = withContext(Dispatchers.IO) {
        if (output.isFile && output.length() > 0L) return@withContext true
        fullConvertSlots.withPermit {
            pathLocks.getOrPut(output.absolutePath) { Mutex() }.withLock {
                if (output.isFile && output.length() > 0L) return@withLock true
                output.parentFile?.mkdirs()
                val tmp = File("${output.absolutePath}.tmp.${System.nanoTime()}")
                try {
                    val code = encode(tmp)
                    if (code != 0 || !tmp.isFile || tmp.length() <= 0L) {
                        Log.e(TAG, "File convert failed codec=$codec code=$code output=$output")
                        false
                    } else {
                        commitTmp(tmp, output)
                        OriginDiskCache.scheduleTrim()
                        true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Native convert failed: $output", e)
                    false
                } finally {
                    tmp.delete()
                }
            }
        }
    }

    /**
     * Single convert path: full vs thumb slot + per-dest mutex + tmp + native + commit.
     * @param maxEdge 0 = full page (p99.99 MaxCLL); >0 = thumb fixed 1000 nits MaxEdge JNI
     */
    private suspend fun convertToUhdr(
        input: ByteArray,
        output: File,
        codec: LibCodec,
        maxEdge: Int = 0,
    ): Boolean = withContext(if (maxEdge > 0) thumbDispatcher else Dispatchers.IO) {
        if (output.isFile && output.length() > 0L) return@withContext true
        if (input.isEmpty()) return@withContext false
        // Full-page gain-map AVIF stays on the direct bitmap path. A thumb (maxEdge > 0)
        // has to be generated here: ImageDecoder does not paint these files.
        if (codec == LibCodec.AvifPq && maxEdge <= 0) {
            when (probeAvifHdrKind(input)) {
                1 -> return@withContext false
            }
        }
        // Thumbs and full pages use separate permits so browse MaxEdge cannot block reader.
        withConvertSlot(maxEdge) {
            val lockKey = output.absolutePath
            val mutex = pathLocks.getOrPut(lockKey) { Mutex() }
            mutex.withLock {
                if (output.isFile && output.length() > 0L) return@withLock true
                output.parentFile?.mkdirs()
                val tmp = File("${output.absolutePath}.tmp.${System.nanoTime()}")
                try {
                    val code = if (maxEdge > 0) {
                        when (codec) {
                            LibCodec.Jxr -> convertJxrBytesToUltraHdrMaxEdge(input, tmp.absolutePath, maxEdge)
                            LibCodec.Jxl -> convertJxlBytesToUltraHdrMaxEdge(input, tmp.absolutePath, maxEdge)
                            LibCodec.Jpeg2000 -> convertJpeg2000(input, tmp, maxEdge)
                            LibCodec.AvifPq -> convertAvifBytesToUltraHdrMaxEdge(input, tmp.absolutePath, maxEdge)
                            LibCodec.Raw -> -1
                            LibCodec.HevcHdr -> -1
                        }
                    } else {
                        when (codec) {
                            LibCodec.Jxr -> convertJxrBytesToUltraHdr(input, tmp.absolutePath)
                            LibCodec.Jxl -> convertJxlBytesToUltraHdr(input, tmp.absolutePath)
                            LibCodec.Jpeg2000 -> convertJpeg2000(input, tmp, 0)
                            LibCodec.AvifPq -> convertAvifBytesToUltraHdr(input, tmp.absolutePath)
                            LibCodec.Raw -> -1
                            LibCodec.HevcHdr -> -1
                        }
                    }
                    if (code != 0 || !tmp.isFile || tmp.length() <= 0L) {
                        Log.e(TAG, "convertToUhdr failed codec=$codec code=$code edge=$maxEdge in=${input.size}b")
                        tmp.delete()
                        return@withLock false
                    }
                    commitTmp(tmp, output)
                    if (maxEdge <= 0) OriginDiskCache.scheduleTrim()
                    true
                } catch (e: Throwable) {
                    Log.e(TAG, "convertToUhdr exception codec=$codec", e)
                    tmp.delete()
                    false
                }
            }
        }
    }

    /**
     * OpenJPEG → the shared linear packer (gamut tag + PQ/HLG Ultra HDR).
     * 32-bit builds have no skcms; they fall back to an untagged baseline JPEG.
     */
    private fun convertJpeg2000(input: ByteArray, dest: File, maxEdge: Int): Int {
        val code = if (maxEdge > 0) {
            convertJpeg2000BytesToUltraHdrMaxEdge(input, dest.absolutePath, maxEdge)
        } else {
            convertJpeg2000BytesToUltraHdr(input, dest.absolutePath)
        }
        if (code != -100) return code
        return convertJpeg2000ToJpeg(input, dest, maxEdge)
    }

    /** OpenJPEG → baseline JPEG. SDR only; the convert cache is always `.jpg`. */
    private fun convertJpeg2000ToJpeg(input: ByteArray, dest: File, maxEdge: Int): Int = compressJpeg2000Bitmap(runCatching { decodeJpeg2000Bitmap(input, maxEdge) }.getOrNull(), dest)

    private fun convertJpeg2000ToJpeg(input: ByteBuffer, dest: File, maxEdge: Int): Int = compressJpeg2000Bitmap(runCatching { decodeJpeg2000BufferBitmap(input, maxEdge) }.getOrNull(), dest)

    private fun compressJpeg2000Bitmap(bitmap: Bitmap?, dest: File): Int {
        val bmp = bitmap ?: return -1
        return try {
            FileOutputStream(dest).use { out ->
                if (bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)) 0 else -2
            }
        } catch (_: Throwable) {
            -3
        } finally {
            bmp.recycle()
        }
    }

    private fun writeBytesAtomic(bytes: ByteArray, dest: File) {
        dest.parentFile?.mkdirs()
        val tmp = File("${dest.absolutePath}.tmp.${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { it.write(bytes) }
            commitTmp(tmp, dest)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    /**
     * Platform thumb from RAM. Decode via [ImageDecoder.createSource] on a [ByteBuffer]
     * (minSdk 31) — never dump the full source to flash just to re-read it.
     */
    private fun writePlatformThumbBytes(
        bytes: ByteArray,
        destJpeg: File,
        maxEdge: Int,
        quality: Int,
    ): Boolean = runCatching {
        destJpeg.parentFile?.mkdirs()
        val tmp = File("${destJpeg.absolutePath}.tmp.${System.nanoTime()}")
        try {
            // ImageDecoder keeps a reference for the decode call only; wrap is fine.
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                if (w <= 0 || h <= 0) error("bad bounds")
                val longEdge = maxOf(w, h)
                if (longEdge > maxEdge) {
                    val scale = maxEdge.toFloat() / longEdge
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
            try {
                FileOutputStream(tmp).use { out ->
                    check(decoded.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out))
                }
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
            commitTmp(tmp, destJpeg)
            true
        } finally {
            if (tmp.exists() && tmp.absolutePath != destJpeg.absolutePath) tmp.delete()
        }
    }.onFailure {
        Log.e(TAG, "writePlatformThumbBytes failed", it)
    }.getOrDefault(false)

    private fun writeProviderThumb(source: Path, dest: File, edge: Int, quality: Int): Boolean {
        val uri = runCatching { source.toUri() }.getOrNull() ?: return false
        if (uri.scheme != "content") return false
        val bitmap = runCatching {
            appCtx.contentResolver.loadThumbnail(uri, android.util.Size(edge, edge), null)
        }.getOrNull() ?: return false
        val tmp = File("${dest.absolutePath}.tmp.${System.nanoTime()}")
        return try {
            dest.parentFile?.mkdirs()
            FileOutputStream(tmp).use { check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, it)) }
            commitTmp(tmp, dest)
            true
        } catch (error: Exception) {
            Log.w(TAG, "Provider HEIC thumbnail failed; using decoder", error)
            false
        } finally {
            bitmap.recycle()
            tmp.delete()
        }
    }

    private suspend fun writeHeifThumb(source: ImageSource, dest: File, edge: Int, quality: Int): Boolean {
        val output = OriginDiskCache.jpegSibling(dest)
        return pathLocks.getOrPut(output.absolutePath) { Mutex() }.withLock {
            if (output.isFile && output.length() > 0L) return@withLock true
            output.parentFile?.mkdirs()
            val tmp = File("${output.absolutePath}.tmp.${System.nanoTime()}")
            try {
                if (!LibDirectDecode.writeHeifThumbnail(source, edge, tmp, quality) || tmp.length() <= 0L) {
                    return@withLock false
                }
                commitTmp(tmp, output)
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Native HEIF thumbnail failed", error)
                false
            } finally {
                tmp.delete()
            }
        }
    }

    private suspend fun writeConvertThumb(
        source: Path,
        dest: File,
        maxEdge: Int,
        fileNameHint: String,
        codec: LibCodec,
    ): Boolean {
        val output = OriginDiskCache.jpegSibling(dest)
        val mutex = pathLocks.getOrPut(output.absolutePath) { Mutex() }
        return mutex.withLock {
            if (output.isFile && output.length() > 0L) return@withLock true
            output.parentFile?.mkdirs()
            val tmp = File("${output.absolutePath}.tmp.${System.nanoTime()}")
            try {
                var code = convertThumbDescriptor(source, tmp, maxEdge, codec)
                if (code == -101) {
                    // Some SAF providers expose pipes. Stage them with bounded copy buffers,
                    // then map the temporary regular file; never materialize a Java array.
                    val staged = File.createTempFile("thumb-input", ".bin", appCtx.cacheDir)
                    try {
                        appCtx.contentResolver.openInputStream(source.toUri()).use { input ->
                            checkNotNull(input) { "Unreadable thumbnail source: $fileNameHint" }
                            staged.outputStream().use { input.copyTo(it) }
                        }
                        code = convertThumbDescriptor(staged.toOkioPath(), tmp, maxEdge, codec)
                    } finally {
                        staged.delete()
                    }
                }
                if (code == -100 && codec == LibCodec.Jpeg2000) {
                    // The 32-bit OpenJPEG bitmap fallback predates the HDR codec suite.
                    // Keep its existing behavior on ABIs without the native HDR encoder.
                    code = withStillInput(source) { convertJpeg2000ToJpeg(it, tmp, maxEdge) } ?: -1
                }
                if (code != 0 || !tmp.isFile || tmp.length() <= 0L) {
                    Log.e(TAG, "Native file thumb failed codec=$codec code=$code source=$fileNameHint")
                    false
                } else {
                    commitTmp(tmp, output)
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Native file thumb failed: $fileNameHint", e)
                false
            } finally {
                tmp.delete()
            }
        }
    }

    private fun convertThumbDescriptor(source: Path, dest: File, maxEdge: Int, codec: LibCodec): Int {
        val opened = runCatching { source.openFileDescriptor("r") }.getOrNull() ?: return -101
        return opened.use { descriptor ->
            when (codec) {
                LibCodec.Jxr -> convertJxrFdToUltraHdrMaxEdge(descriptor.fd, dest.absolutePath, maxEdge)
                LibCodec.Jxl -> convertJxlFdToUltraHdrMaxEdge(descriptor.fd, dest.absolutePath, maxEdge)
                LibCodec.AvifPq -> convertAvifFdToUltraHdrMaxEdge(descriptor.fd, dest.absolutePath, maxEdge)
                LibCodec.Jpeg2000 -> convertJpeg2000FdToUltraHdrMaxEdge(descriptor.fd, dest.absolutePath, maxEdge)
                LibCodec.Raw, LibCodec.HevcHdr -> -1
            }
        }
    }

    /** Native MaxEdge Ultra HDR JPEG on the `.jpg` sibling — no second encode. */
    private suspend fun writeConvertThumbBytes(
        bytes: ByteArray,
        dest: File,
        maxEdge: Int,
        codec: LibCodec,
    ): Boolean = convertToUhdr(
        bytes,
        OriginDiskCache.jpegSibling(dest),
        codec,
        maxEdge = maxEdge,
    )

    private fun writePlatformThumb(source: Path, destJpeg: File, maxEdge: Int, quality: Int): Boolean = runCatching {
        // MediaStore and SAF paths are virtual; resolve them through the same
        // content resolver used by Coil instead of treating them as OS files.
        val decoderSource = ImageDecoder.createSource(appCtx.contentResolver, source.toUri())
        destJpeg.parentFile?.mkdirs()
        val tmp = File("${destJpeg.absolutePath}.tmp.${System.nanoTime()}")
        val decoded = ImageDecoder.decodeBitmap(decoderSource) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            if (w <= 0 || h <= 0) error("bad bounds")
            val longEdge = maxOf(w, h)
            if (longEdge > maxEdge) {
                val scale = maxEdge.toFloat() / longEdge
                decoder.setTargetSize(
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                )
            }
        }
        try {
            FileOutputStream(tmp).use { out ->
                check(decoded.compress(Bitmap.CompressFormat.WEBP_LOSSY, quality, out))
            }
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
        }
        commitTmp(tmp, destJpeg)
        true
    }.onFailure {
        Log.e(TAG, "writePlatformThumb failed $source", it)
    }.getOrDefault(false)

    private fun commitTmp(tmp: File, dest: File) {
        if (!tmp.isFile || tmp.length() == 0L) {
            tmp.delete()
            error("Empty Ultra HDR temp for ${dest.name}")
        }
        if (tmp.renameTo(dest)) return
        if (dest.isFile && dest.length() > 0L) {
            tmp.delete()
            return
        }
        try {
            try {
                Files.move(
                    tmp.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Throwable) {
            tmp.delete()
            if (dest.isFile && dest.length() > 0L) return
            throw IllegalStateException("Failed to commit Ultra HDR for ${dest.name}", e)
        }
    }

    private fun sha256Hex(s: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val dig = md.digest(s.toByteArray(Charsets.UTF_8))
        return dig.joinToString("") { b -> "%02x".format(b) }
    }

    private fun sha256HexBytes(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val dig = md.digest(bytes)
        return dig.joinToString("") { b -> "%02x".format(b) }
    }
}
