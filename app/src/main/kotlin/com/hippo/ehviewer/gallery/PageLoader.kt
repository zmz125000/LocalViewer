package com.hippo.ehviewer.gallery

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.mutableIntStateOf
import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.bracketCase
import coil3.BitmapImage
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.ByteBufferSource
import com.hippo.ehviewer.image.HI_RES_PREVIEW_EDGE
import com.hippo.ehviewer.image.HiResTier
import com.hippo.ehviewer.image.Image
import com.hippo.ehviewer.image.ImageMetadata
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.ImageTransfer
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.byteBufferSource
import com.hippo.ehviewer.image.firstKnownColorSpace
import com.hippo.ehviewer.image.hdr.DisplaySource
import com.hippo.ehviewer.image.hdr.HdrConvertCache
import com.hippo.ehviewer.image.hdr.LibCodec
import com.hippo.ehviewer.image.hdr.LibDirectDecode
import com.hippo.ehviewer.image.hdr.LibDirectResult
import com.hippo.ehviewer.image.hdr.PlatformHeifDecode
import com.hippo.ehviewer.image.hdr.StillRoute
import com.hippo.ehviewer.image.hdr.classify
import com.hippo.ehviewer.image.hdr.classifyPath
import com.hippo.ehviewer.image.hdr.exportImageExtension
import com.hippo.ehviewer.image.hdr.hasJxlGainMap
import com.hippo.ehviewer.image.hdr.isRawStillExtension
import com.hippo.ehviewer.image.hdr.needsGeneratedPageThumb
import com.hippo.ehviewer.image.hdr.needsLibDecode
import com.hippo.ehviewer.image.hdr.withStillInput
import com.hippo.ehviewer.image.readMetadata
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.util.OSUtils
import com.hippo.ehviewer.util.detectAds
import com.hippo.ehviewer.util.displayString
import eu.kanade.tachiyomi.ui.reader.setting.PageTransitionType
import eu.kanade.tachiyomi.ui.reader.setting.ReadingModeType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock as mutexWithLock
import kotlinx.coroutines.yield
import moe.tarsin.coroutines.NamedMutex
import moe.tarsin.coroutines.withLock
import okio.Path

private val progressScope = CoroutineScope(Dispatchers.IO)

private const val PERSIST_DEBOUNCE_MS = 1_000L

/** Wait for in-flight reader decode before thumb encode (40 × 50ms). */
private const val PAGE_THUMB_IDLE_POLLS = 40
private const val PAGE_THUMB_IDLE_POLL_MS = 50L

/** Publish [PageLoader] size Snapshot updates onto the main looper. */
private val pageLoaderMainHandler = Handler(Looper.getMainLooper())

/**
 * Bound decoded-page cache to the **Java heap**, not device RAM.
 *
 * Previous logic used `totalMemory / 8` with a 256 MiB floor. On many devices
 * `Runtime.maxMemory()` is only **256 MiB** (growth limit in OOM dumps), so the
 * cache alone could claim the entire heap → OOM allocating 32 bytes after GC
 * with <1% free — independent of SMB multiplex. SMB high throughput only
 * made decode/download finish faster and fill the cache sooner.
 */
private fun pageImageCacheMaxBytes(): Int {
    val heap = OSUtils.appMaxMemory.coerceAtLeast(64L * 1024 * 1024)
    // Cache-off keeps compressed pages in the Java heap until decode finishes;
    // leave more headroom than the disk-backed path.
    val ram = Settings.disableReaderNetworkCache.value
    val targetPct = if (ram) 25L else 35L
    val capBytes = if (ram) 96L * 1024 * 1024 else 160L * 1024 * 1024
    val capPct = if (ram) 30L else 45L
    val target = (heap * targetPct / 100).toInt()
    val min = (24L * 1024 * 1024).toInt()
    val max = minOf(capBytes.toInt(), (heap * capPct / 100).toInt())
    return target.coerceIn(min, max.coerceAtLeast(min))
}

abstract class PageLoader(
    val scope: CoroutineScope,
    override val info: GalleryInfo?,
    startPage: Int,
    initialSize: Int,
    val hasAds: Boolean = false,
) : ReaderSession {
    /**
     * Page count. Snapshot-backed so Compose pager/list recompose when solid extract
     * grows the lazy list. [growTo] publishes on the main thread.
     */
    private val sizeState = mutableIntStateOf(initialSize.coerceAtLeast(0))

    /** Observable page count (Compose Snapshot). Seek bar / pager must read this. */
    override val size: Int
        get() = sizeState.intValue

    /** Whether this loader respects [Settings.cropBorder]. PDF image loaders ignore it. */
    protected open val allowCropBorder: Boolean = true

    override var startPage = if (size <= 0) 0 else startPage.coerceIn(0, size - 1)
        set(value) {
            val next = if (size <= 0) 0 else value.coerceIn(0, (size - 1).coerceAtLeast(0))
            if (field == next) return
            field = next
            schedulePersistProgress()
        }

    private val jobs = HashMap<Int, Job>()
    private val hiResEpoch = ConcurrentHashMap<Int, Int>()
    private val hiResWant = ConcurrentHashMap<Int, Boolean>()
    private val hiResFull = ConcurrentHashMap<Int, Image>()
    private val hiResFullFlows = ConcurrentHashMap<Int, MutableStateFlow<Image?>>()

    /**
     * Indices that have entered [onRequest] / decode and are not yet Ready/Error/cancelled.
     * Covers the download/extract window **before** [notifySourceReady] puts a job in [jobs],
     * so a second [request] (status collect, dual mate, slider) cannot start the same page twice.
     * Guarded by the same lock as [jobs].
     */
    private val inflight = HashSet<Int>()
    private val forcedDecode = HashSet<Int>()
    private val mutex = NamedMutex<Int>()

    /**
     * Coil-ready file from the last [DisplaySource.ensureReady] (UHDR `.jpg` after
     * JXR/JXL/PQ-AVIF convert). Save/share use this path and its extension so the
     * exported name matches the bytes, not the original `.jxr`.
     */
    private val exportFiles = ConcurrentHashMap<Int, Path>()

    /**
     * Peak software decode is large; keep concurrency low on a 256 MiB heap.
     * Cache-off also holds compressed bytes on the heap, so decode is 2-wide.
     * Lib-direct F16 is further serialized inside [LibDirectDecode] (one at a time).
     *
     * Every slot decodes the next still-needed page from the viewport. The first
     * waits on one reserved permit; the rest fill the following pages in that
     * same order and do not start past the window.
     */
    private val decodeSlotCount = when {
        Settings.disableReaderNetworkCache.value -> 2
        Settings.readerLibDirectBitmap.value -> 2
        else -> 4
    }
    private val serialDecodeSlots = Semaphore(1)
    private val parallelDecodeSlots = Semaphore((decodeSlotCount - 1).coerceAtLeast(1))

    /**
     * Decoded-page budget. Weight is clamped so one huge bitmap can occupy the
     * cache instead of being inserted and immediately evicted.
     *
     * [LruCache], not androidx SieveCache: Sieve `put` trims before linking, and
     * after ~255 unique pages that crashes with `length=255; index=2147483647`.
     */
    private val imageCacheMaxBytes = pageImageCacheMaxBytes()

    private val cache = object : LruCache<Int, Image>(imageCacheMaxBytes) {
        override fun sizeOf(key: Int, value: Image): Int = cacheWeightOf(value)

        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: Image, newValue: Image?) {
            if (oldValue !== newValue) oldValue.unpin()
        }
    }

    private fun cacheWeightOf(image: Image): Int {
        val estimated = image.estimatedCacheBytes
        if (estimated <= 0L) return 1
        return estimated.coerceAtMost(imageCacheMaxBytes.toLong()).toInt().coerceAtLeast(1)
    }

    private suspend fun atomicallyDecodeAndUpdate(index: Int, forceOriginal: Boolean) {
        val prepared = takePreparedBitmap(index)
        if (prepared != null) {
            val image = Image.fromPreparedBitmap(prepared)
            try {
                currentCoroutineContext().ensureActive()
            } catch (e: CancellationException) {
                image.unpin()
                throw e
            }
            val runningJob = currentCoroutineContext()[Job]
            if (!commitDecodedImage(index, image, runningJob)) {
                image.unpin()
            } else {
                schedulePhotoGridThumb(
                    index,
                    byteBufferSource(java.nio.ByteBuffer.allocate(0)) {},
                    image,
                )
            }
            return
        }
        // Local archives: ByteBuffer from mmap extract stays in memory (Coil data(buffer)).
        // Lib stills (JXL/JXR/PQ-AVIF) convert to UHDR jpeg even when network cache is off —
        // ImageDecoder cannot open those codecs. Folder/network PathSource as before.
        // Experimental [Settings.readerLibDirectBitmap]: lib → Bitmap, skip convert.
        for (attempt in 0..1) {
            try {
                bracketCase(
                    { openSource(index) },
                    { raw ->
                        val image = decodeOpened(index, raw, forceOriginal)
                        try {
                            currentCoroutineContext().ensureActive()
                        } catch (e: CancellationException) {
                            image.unpin()
                            throw e
                        }
                        val runningJob = currentCoroutineContext()[Job]
                        if (!commitDecodedImage(index, image, runningJob)) {
                            // Navigation changed or this job was replaced before publication.
                            image.unpin()
                        } else {
                            schedulePhotoGridThumb(index, raw, image)
                        }
                    },
                    { src, case -> if (case !is ExitCase.Completed) src.close() },
                )
                return
            } catch (e: Throwable) {
                if (attempt == 0 && isMissingFileError(e)) continue
                throw e
            }
        }
    }

    private fun isMissingFileError(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is java.io.FileNotFoundException || cur is java.nio.file.NoSuchFileException) return true
            cur = cur.cause
        }
        return false
    }

    private suspend fun decodeOpened(index: Int, raw: ImageSource, forceOriginal: Boolean): Image {
        var metadata = ImageMetadata()
        fun readSourceMetadata(decoded: LibDirectResult? = null) {
            metadata = runCatching {
                raw.readMetadata(
                    runCatching { getOriginalImageDate(index) }.getOrNull(),
                    sourceLeafName(index),
                    decoded?.sourceExif,
                    decoded?.sourceBitDepth,
                    decoded?.sourceWidth,
                    decoded?.sourceHeight,
                    decoded?.sourcePrimaries in listOf(1, 9, 11, 12),
                )
            }.getOrDefault(ImageMetadata()).let { sourceMetadata ->
                if (sourceMetadata.fileSize != null) sourceMetadata else sourceMetadata.copy(fileSize = runCatching { getOriginalImageSize(index) }.getOrNull())
            }
        }
        val checkAds = hasAds && detectAds(index, size)
        val hint = getImageExtension(index)?.let { "page.$it" } ?: "page.bin"
        val persistTo = if (Settings.disableReaderNetworkCache.value) {
            convertDestPath(index)
        } else {
            null
        }
        val image = Image.decodeReaderAnimation(
            raw,
            hint,
            onNativeAnimation = { hasHdrDependentImage = true },
            beforeClose = ::readSourceMetadata,
        )
            ?: tryDecodeLibDirect(index, raw, forceOriginal, hint, ::readSourceMetadata)
            ?: run {
                readSourceMetadata()
                val ready = DisplaySource.ensureReady(raw, hint, persistTo = persistTo)
                if (ready is PathSource) {
                    exportFiles[index] = ready.source
                }
                if (persistTo != null && ready is PathSource) {
                    releaseRamPage(index)
                }
                Image.decode(
                    ready,
                    checkExtraneousAds = checkAds,
                    forceOriginal = forceOriginal,
                    allowCropBorder = allowCropBorder,
                    onMemoryPressure = { trimMemoryForDecodeRetry(index) },
                )
            }
        val transfer = when {
            // A gain map describes HDR reconstruction; the base may still use sRGB.
            image.hasGainmap || metadata.transfer == ImageTransfer.GAIN_MAP || image.metadata.transfer == ImageTransfer.GAIN_MAP -> ImageTransfer.GAIN_MAP
            else -> image.metadata.transfer ?: metadata.transfer
        }
        image.metadata = metadata.copy(
            animated = image.metadata.animated,
            width = image.metadata.width ?: metadata.width,
            height = image.metadata.height ?: metadata.height,
            bitDepth = image.metadata.bitDepth ?: metadata.bitDepth,
            colorSpace = firstKnownColorSpace(image.metadata.colorSpace, metadata.colorSpace, image.decodedColorSpace?.name),
            hdr = if (image.isHdrContent) {
                true
            } else {
                image.metadata.hdr ?: metadata.hdr
                    ?: image.decodedColorSpace?.let { false }
            },
            transfer = transfer,
            rawTransfer = when {
                transfer == ImageTransfer.GAIN_MAP -> metadata.rawTransfer.takeIf { metadata.transfer == ImageTransfer.GAIN_MAP }
                    ?: image.metadata.rawTransfer.takeIf { image.metadata.transfer == ImageTransfer.GAIN_MAP }
                    ?: "Gainmap"
                transfer == image.metadata.transfer -> image.metadata.rawTransfer
                transfer == metadata.transfer -> metadata.rawTransfer
                else -> null
            },
        )
        // Compressed ramPages are only needed until decode. Keep them while this
        // index is still demanded (save / retry); drop as soon as the bitmap exists
        // if navigation already moved on.
        if (!isDecodedDemand(index)) releaseRamPage(index)
        return image
    }

    /**
     * Lib-direct preference or a format that needs HDR/deep-color preservation:
     * decode straight to Bitmap. Other files fall through to convert + Coil.
     * Camera RAW never falls through: ImageDecoder cannot open it.
     */
    private suspend fun tryDecodeLibDirect(
        index: Int,
        raw: ImageSource,
        forceOriginal: Boolean,
        hint: String,
        readSourceMetadata: (LibDirectResult) -> Unit,
    ): Image? {
        val pathName = (raw as? PathSource)?.source?.name.orEmpty()
        val pageExt = getImageExtension(index)
        val nameHint = when {
            isRawStillExtension(FileUtils.getExtensionFromFilename(pathName)) -> pathName
            isRawStillExtension(pageExt) -> hint
            pathName.isNotBlank() -> pathName
            else -> hint
        }
        val route = when (raw) {
            is PathSource -> classifyPath(raw.source, nameHint)
            is ByteBufferSource -> classify(raw.source, nameHint)
        }
        val jxlGainMap = route == StillRoute.Lib(LibCodec.Jxl) &&
            withStillInput(raw) { it.hasJxlGainMap() } == true
        // RAW is always a direct bitmap. Bypass-UHDR does not apply, and there is no gain map.
        val rawStill = (route is StillRoute.Lib && route.codec == LibCodec.Raw) ||
            isRawStillExtension(pageExt)
        // PQ/HLG HEIC uses bundled software HEVC, even when lib-direct is off.
        // Unsupported ABIs can use MediaCodec; failed HDR decode falls through
        // to the platform SDR image.
        val hevcHdr = route is StillRoute.Lib && route.codec == LibCodec.HevcHdr
        val advanced = Settings.readerAdvancedColor.value
        val avifDirect = route is StillRoute.Lib && route.codec == LibCodec.AvifPq && (advanced || route.forceDirect)
        val precision = if (advanced && route == StillRoute.Platform) PlatformHeifDecode.precision(raw, nameHint) else null
        val deepHeif = precision?.highDepth == true
        if (rawStill) noteRawLoaded()
        if (!rawStill && !hevcHdr && !avifDirect && !deepHeif && !jxlGainMap && !Settings.readerLibDirectBitmap.value && !Settings.readerSdrToneMappingEnabled) return null
        if (!route.needsLibDecode && !rawStill && !deepHeif) return null
        val maxEdge = Image.maxEdgeForReader(forceOriginal)
        val direct = (if (deepHeif) PlatformHeifDecode.decode(raw, precision, maxEdge) else null)
            ?: LibDirectDecode.decode(raw, nameHint, maxEdge, knownRoute = route)
        if (direct == null) {
            if (rawStill) {
                error("RAW decode failed: $nameHint")
            }
            if (route is StillRoute.Lib && route.forceDirect) error("Native HEIF/AVIF decode failed: $nameHint")
            if (deepHeif || avifDirect) error("High-bit-depth image decode failed: $nameHint")
            return null
        }
        // Read from the still-open original before Image takes ownership/closes it.
        // Native JXL/AVIF have already collected EXIF while decoding.
        readSourceMetadata(direct)
        if (jxlGainMap && direct.sourceHasGainmap) hasHdrDependentImage = true
        val thumb = if (raw is PathSource || exportFiles[index] != null || direct.bitmap.config == Bitmap.Config.HARDWARE) {
            null
        } else {
            generatedThumbIdentity(index)
        }
        return Image.fromLibDirect(
            direct,
            raw,
            attachHeifGainMap = hevcHdr || (deepHeif && precision.avif == false),
            onUploaded = thumb?.let { identity -> { bitmap -> scheduleUploadedThumb(identity, bitmap) } },
        ).also {
            it.noteHiResPreview(Image.hiResPreviewCapEdge(forceOriginal) > 0)
        }
    }

    // Only detached software copies enter this queue. Never wait for a slot during page decode.
    private val uploadedThumbSlots = Semaphore(2)

    private fun scheduleUploadedThumb(identity: String, bitmap: Bitmap) {
        if (!uploadedThumbSlots.tryAcquire()) {
            bitmap.recycle()
            return
        }
        scope.launch(HdrConvertCache.thumbDispatcher) {
            runCatching { ReaderPageThumb.ensureFromBitmap(identity, bitmap) }
        }.invokeOnCompletion {
            bitmap.recycle()
            uploadedThumbSlots.release()
        }
    }

    /**
     * Photo-grid thumb identity for [index], or null to skip.
     * Set by the reader UI from [com.hippo.ehviewer.ui.main.browseCoverThumbIdentity].
     */
    @Volatile
    var pageThumbIdentity: ((Int) -> String?)? = null

    private fun generatedThumbIdentity(index: Int): String? {
        if (!Settings.readerGeneratePageThumb.value) return null
        val identity = pageThumbIdentity?.invoke(index) ?: return null
        if (identity.startsWith("local:") && !needsGeneratedPageThumb(getImageExtension(index))) return null
        return identity
    }

    private fun schedulePhotoGridThumb(index: Int, source: ImageSource, image: Image) {
        val identity = generatedThumbIdentity(index) ?: return
        val path = (source as? PathSource)?.source ?: exportFiles[index]
        if (path != null) {
            scope.launch(Dispatchers.IO) {
                waitForDecodeIdle()
                runCatching {
                    // Compression may have replaced the downloaded page while decode was busy.
                    val primary = convertDestPath(index)
                    val resolved = if (path == primary) HdrConvertCache.resolvePagePath(path) else path
                    ReaderPageThumb.ensureFromFile(identity, resolved)
                }
            }
            return
        }
        val bitmap = (image.innerImage as? BitmapImage)?.bitmap ?: return
        // HARDWARE copy is a GPU readback and can hitch the viewport. Skip.
        if (bitmap.config == Bitmap.Config.HARDWARE) return
        scope.launch(Dispatchers.IO) {
            waitForDecodeIdle()
            if (!image.pin()) return@launch
            try {
                if (!bitmap.isRecycled) {
                    runCatching { ReaderPageThumb.ensureFromBitmap(identity, bitmap) }
                }
            } finally {
                image.unpin()
            }
        }
    }

    /**
     * Let this page's decode job (and any in-flight neighbors) finish so thumb
     * ImageDecoder / WebP encode does not share the heap with reader decode.
     */
    private suspend fun waitForDecodeIdle() {
        yield()
        repeat(PAGE_THUMB_IDLE_POLLS) {
            val busy = synchronized(jobs) { jobs.values.any { it.isActive } }
            if (!busy) return
            delay(PAGE_THUMB_IDLE_POLL_MS)
        }
    }

    private val lock = ReentrantReadWriteLock()

    private val pageList = ArrayList<Page>(initialSize.coerceAtLeast(1)).apply {
        repeat(initialSize.coerceAtLeast(0)) { add(Page(it)) }
    }

    /** Live page slots; grows with [growTo] for solid lazy lists. */
    override val pages: List<Page> get() = pageList

    /**
     * Expand lazy list to [newSize] (seek bar + pager max). Only grows; never shrinks.
     *
     * Public: solid extract is inlined into the reader; coroutines must call this without
     * protected cross-package access. Size is published on the main looper so Compose
     * Snapshot invalidates HorizontalPager / LazyColumn (IO-thread writes alone do not).
     */
    fun growTo(newSize: Int) {
        if (newSize <= pageList.size && newSize <= sizeState.intValue) return
        val published: Int
        synchronized(pageList) {
            while (pageList.size < newSize) {
                pageList.add(Page(pageList.size))
            }
            published = pageList.size
        }
        publishSize(published)
    }

    private fun publishSize(n: Int) {
        if (n <= sizeState.intValue) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (n > sizeState.intValue) {
                sizeState.intValue = n
                replan()
            }
        } else {
            pageLoaderMainHandler.post {
                if (n > sizeState.intValue) {
                    sizeState.intValue = n
                    replan()
                }
            }
        }
    }

    @Volatile
    private var transitionPages: Set<Int> = emptySet()
    private val transitionPins = TransitionImagePins<Image>({ it.pin() }, { it.unpin() })

    @Synchronized
    override fun setTransitionPages(indices: Set<Int>) {
        val valid = indices.filter { it in 0 until size }.toSet()
        if (transitionPages == valid) return
        transitionPages = valid
        val stale = transitionPins.setWanted(valid) { index ->
            when (val status = pages.getOrNull(index)?.status) {
                is PageStatus.Ready -> status.image
                is PageStatus.Blocked -> status.ad
                else -> null
            }
        }
        stale.forEach { (index, image) ->
            val page = pages.getOrNull(index) ?: return@forEach
            val status = page.status
            if (status is PageStatus.Ready && status.image === image &&
                page.statusFlow.compareAndSet(status, PageStatus.Queued)
            ) {
                page.displayReadyFlow.value = false
            }
        }
        if (lastNavigation == null && size > 0) {
            navigate(ReaderNavigation(startPage, startPage..startPage, NavigationKind.Settled))
        } else {
            replan()
        }
    }

    private val demandPlanner = ReaderDemandPlanner()
    private var slideshowShuffle: SlideshowShuffle? = null
    private var slideshowPagesPerSlide = 1
    private var slideshowFirstPageAlone = false

    @Synchronized
    override fun setSlideshowShuffle(enabled: Boolean, pagesPerSlide: Int, firstPageAlone: Boolean) {
        require(pagesPerSlide in 1..2)
        if ((slideshowShuffle != null) == enabled &&
            slideshowPagesPerSlide == pagesPerSlide && slideshowFirstPageAlone == firstPageAlone
        ) {
            return
        }
        slideshowPagesPerSlide = pagesPerSlide
        slideshowFirstPageAlone = firstPageAlone
        slideshowShuffle = if (enabled) SlideshowShuffle(pagesPerSlide, firstPageAlone) else null
        replan()
    }

    @Synchronized
    override fun nextSlideshowPage(currentPage: Int, repeat: Boolean): Int? {
        val next = slideshowShuffle?.next(currentPage, size, repeat)
        // A new shuffled pass changes speculative loading even before the viewport moves.
        replan()
        return next
    }

    @Volatile
    private var lastNavigation: ReaderNavigation? = null

    @Volatile
    private var desiredDecodedPages: Set<Int> = emptySet()

    /** Visible + decode-ahead in demand order (viewport first, then reading direction). */
    @Volatile
    private var orderedDecodePages: List<Int> = emptyList()

    /** [orderedDecodePages] then source-only prefetch, same order. */
    @Volatile
    private var orderedSourcePages: List<Int> = emptyList()

    /** Pages whose compressed source is known present this session (disk, RAM, or mmap). */
    private val sourceReady = ConcurrentHashMap.newKeySet<Int>()

    override fun restart() {
        cancelDecodeJobs()
        transitionPins.releaseImages()
        releaseAllHiResFull()
        exportFiles.clear()
        sourceReady.clear()
        lock.write { cache.evictAll() }
        pages.forEach(Page::reset)
        replan()
    }

    /** Drop decode work outside the explicit visible + decode-ahead demand set. */
    private fun prioritizeDecode(desired: Set<Int>) {
        val obsolete = synchronized(jobs) {
            val staleJobs = jobs.entries
                .filter { (jobIndex, job) -> job.isActive && jobIndex !in desired }
                .map { it.key to it.value }
            staleJobs.forEach { (jobIndex, _) ->
                jobs.remove(jobIndex)
                inflight.remove(jobIndex)
                forcedDecode.remove(jobIndex)
            }
            // Download/extract may be claimed with no decode job yet — drop far claims so
            // a later scroll-back can request again instead of sticking forever.
            inflight.filter { it !in desired }.forEach { inflight.remove(it) }
            forcedDecode.filter { it !in desired }.forEach { forcedDecode.remove(it) }
            staleJobs
        }
        obsolete.forEach { (_, job) -> job.cancel() }
    }

    protected fun cancelDecodeJobs() {
        val active = synchronized(jobs) {
            inflight.clear()
            forcedDecode.clear()
            jobs.values.toList().also { jobs.clear() }
        }
        active.forEach { it.cancel() }
    }

    /** True if this call now owns [index]; false if download/decode is already running. */
    private fun claimInflight(index: Int): Boolean = synchronized(jobs) {
        if (index in inflight || jobs[index]?.isActive == true) return false
        inflight.add(index)
        true
    }

    private fun releaseInflight(index: Int) {
        synchronized(jobs) {
            inflight.remove(index)
            forcedDecode.remove(index)
        }
    }

    private fun isDecodeDemanded(index: Int): Boolean = index in desiredDecodedPages || synchronized(jobs) { index in forcedDecode }

    private fun ownsDecodeSlot(index: Int, job: Job?): Boolean = synchronized(jobs) {
        job != null && jobs[index] === job
    }

    override fun hiResFullFlow(index: Int): StateFlow<Image?> = hiResFullState(index)

    private fun hiResFullState(index: Int): MutableStateFlow<Image?> = synchronized(hiResFullFlows) {
        hiResFullFlows.getOrPut(index) { MutableStateFlow(hiResFull[index]) }
    }

    override fun retainHiResFull(index: Int) {
        if (index !in 0 until size || !Settings.effectiveReaderHiResOptimize()) return
        if (hiResFull.containsKey(index)) return
        // One decode per page. Zooming in again reuses the bitmap until release.
        if (hiResWant.put(index, true) == true) return
        val epoch = hiResEpoch.merge(index, 1) { prev, _ -> prev + 1 }
        scope.launch {
            try {
                if (!hiResPageStillResident(index)) return@launch
                val decoded = try {
                    mutex.withLock(index) {
                        bracketCase(
                            { openSource(index) },
                            { raw ->
                                val image = decodeOpened(index, raw, forceOriginal = true)
                                image to raw
                            },
                            { src, case -> if (case !is ExitCase.Completed) src.close() },
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(e)
                    return@launch
                }
                val (image, raw) = decoded
                try {
                    currentCoroutineContext().ensureActive()
                    val preview = (pages[index].status as? PageStatus.Ready)?.image
                    image.noteHiResFull(preview?.hiResPreviewEdge ?: HI_RES_PREVIEW_EDGE)
                    val keep = hiResEpoch[index] == epoch &&
                        hiResWant[index] == true &&
                        hiResPageStillResident(index) &&
                        image.hiResTier == HiResTier.Full
                    if (!keep) {
                        image.unpin()
                        return@launch
                    }
                    val replaced = hiResFull.put(index, image)
                    hiResFullState(index).value = image
                    replaced?.unpin()
                    schedulePhotoGridThumb(index, raw, image)
                } catch (e: CancellationException) {
                    image.unpin()
                    throw e
                }
            } finally {
                // A newer retain/release owns the flag once the epoch moves on.
                if (hiResEpoch[index] == epoch) hiResWant.remove(index, true)
            }
        }
    }

    override fun releaseHiResFull(index: Int) {
        hiResWant.remove(index)
        hiResEpoch.merge(index, 1) { prev, _ -> prev + 1 }
        val removed = hiResFull.remove(index) ?: return
        hiResFullFlows[index]?.value = null
        removed.unpin()
    }

    private fun releaseAllHiResFull() {
        hiResWant.clear()
        val held = hiResFull.values.toList()
        hiResFull.clear()
        hiResFullFlows.values.forEach { it.value = null }
        held.forEach { it.unpin() }
    }

    /** False after the page was dropped from the decode window, so a late zoom decode is discarded. */
    private fun hiResPageStillResident(index: Int): Boolean {
        val status = pages.getOrNull(index)?.status
        return status is PageStatus.Ready || status is PageStatus.Blocked || isDecodeDemanded(index)
    }

    override fun retryPage(index: Int, orgImg: Boolean) {
        cancelRequest(index)
        clearSourceReady(index)
        notifyPageWait(index)
        lock.write { cache.remove(index) }
        if (index !in 0 until size) return
        if (!claimInflight(index)) return
        synchronized(jobs) { forcedDecode.add(index) }
        try {
            onRequest(index, true, orgImg)
        } catch (e: Throwable) {
            releaseInflight(index)
            notifyPageFailed(index, e.displayString())
        }
    }

    protected abstract fun prefetchPages(pages: List<Int>, bounds: IntRange)

    override fun requestPageSource(index: Int) {
        if (index !in 0 until size) return
        prefetchPages(listOf(index), index..index)
    }

    /**
     * @param orgImg if true, force full-resolution decode for this page (page menu).
     *   Otherwise uses [Settings.readerDecodeSize] (1.5x…3x / origin).
     */
    protected abstract fun onRequest(index: Int, force: Boolean = false, orgImg: Boolean = false)

    /** Source adapters may reprioritize transport/extraction once per navigation update. */
    protected open fun onNavigation(demand: ReaderDemand) = Unit

    fun notifyPageWait(index: Int) {
        // In-progress work must be Loading so the reader can show a spinner. Queued is
        // reserved for undemanded cache-window leftovers (static placeholder, no animation).
        pages[index].statusFlow.update { current ->
            if (current is PageStatus.Loading) current else PageStatus.Loading(MutableStateFlow(0f))
        }
    }

    fun notifyPagePercent(index: Int, percent: Float) {
        pages[index].statusFlow.update {
            when (it) {
                is PageStatus.Loading -> it.apply { progress.update { percent } }
                else -> PageStatus.Loading(MutableStateFlow(percent))
            }
        }
    }

    private fun publishPageSucceed(index: Int, image: Image, replaceCache: Boolean) {
        transitionPins.publish(index, image) {
            if (replaceCache) {
                lock.write {
                    try {
                        val existing = cache.get(index)
                        if (existing !== image) {
                            // Replace any prior entry first so put() doesn't sum two huge weights.
                            if (existing != null) cache.remove(index)
                            // Construction refcnt=1 is the cache ownership; do not pin again.
                            cache.put(index, image)
                        }
                    } catch (e: Throwable) {
                        logcat(e)
                    }
                }
            }
            pages[index].rememberLayout(image.intrinsicSize.width, image.intrinsicSize.height)
            if (index == 0) {
                val gid = info?.gid ?: 0L
                if (gid != 0L) {
                    com.hippo.ehviewer.library.LandscapeCoverMarks.note(
                        gid,
                        image.intrinsicSize.width,
                        image.intrinsicSize.height,
                    )
                }
            }
            pages[index].statusFlow.update { if (image.hasQrCode) PageStatus.Blocked(image) else PageStatus.Ready(image) }
        }
    }

    private fun notifyPageSucceed(index: Int, image: Image, replaceCache: Boolean = true) {
        publishPageSucceed(index, image, replaceCache)
        releaseInflight(index)
    }

    /** Validate, publish, and release one decode owner in the same critical section. */
    private fun commitDecodedImage(index: Int, image: Image, runningJob: Job?): Boolean = synchronized(jobs) {
        val demanded = index in desiredDecodedPages || index in forcedDecode
        if (!demanded || runningJob == null || jobs[index] !== runningJob) return@synchronized false
        publishPageSucceed(index, image, replaceCache = true)
        jobs.remove(index)
        inflight.remove(index)
        forcedDecode.remove(index)
        true
    }

    fun notifyPageFailed(index: Int, error: String?) {
        pages[index].statusFlow.update { PageStatus.Error(error) }
        releaseInflight(index)
    }

    override fun close() {
        cancelDecodeJobs()
        transitionPins.clear()
        transitionPages = emptySet()
        releaseAllHiResFull()
        exportFiles.clear()
        sourceReady.clear()
        lock.write { cache.evictAll() }
        persistProgress()
    }

    override fun persistProgress() {
        debouncePersistJob?.cancel()
        debouncePersistJob = null
        if (info == null) return
        progressScope.launch { persistProgressNow() }
    }

    private var debouncePersistJob: Job? = null
    private val persistMutex = Mutex()

    @Volatile
    private var lastPersistedPage = Int.MIN_VALUE

    private fun schedulePersistProgress() {
        if (info == null) return
        debouncePersistJob?.cancel()
        debouncePersistJob = progressScope.launch {
            delay(PERSIST_DEBOUNCE_MS)
            persistProgressNow()
        }
    }

    private suspend fun persistProgressNow() {
        val gallery = info ?: return
        val page = startPage
        persistMutex.mutexWithLock {
            if (page == lastPersistedPage) return
            runCatching { EhDB.putReadProgress(gallery, page) }
                .onSuccess { lastPersistedPage = page }
        }
    }

    abstract override val title: String

    // JXL gain maps and native color animations select different pixels for SDR and HDR display.
    @Volatile
    private var hasHdrDependentImage = false

    override fun hasHdrDependentDecode(): Boolean = hasHdrDependentImage

    private val rawLoadedState = MutableStateFlow(false)

    /** Latches when this session decodes a camera RAW page. */
    override val rawLoaded: StateFlow<Boolean> = rawLoadedState

    private fun noteRawLoaded() {
        rawLoadedState.value = true
    }

    /** True when any page is a camera RAW still. HDR display then reloads, because the bitmap changes. */
    override fun containsRawStill(): Boolean {
        val n = size
        if (n <= 0) return false
        for (i in 0 until n) {
            if (isRawStillExtension(getImageExtension(i))) return true
        }
        return false
    }

    protected abstract fun getImageExtension(index: Int): String?

    /**
     * Original page file name (including extension) when the source has one.
     * Folder / SMB / WebDAV / zip-as-dir override this so save keeps `photo.jpg`
     * instead of `Album - 1.jpg`.
     */
    protected open fun getOriginalImageFileName(index: Int): String? = null

    /** Original modification date, never the download/conversion cache timestamp. */
    protected open fun getOriginalImageDate(index: Int): Long? = null

    protected open fun getOriginalImageSize(index: Int): Long? = null

    override fun getImageFilename(index: Int): String? {
        val originalExt = getImageExtension(index) ?: return null
        val ext = exportImageExtension(originalExt, exportFiles[index]?.name)
        val originalName = getOriginalImageFileName(index)
        val stem = originalName?.let { FileUtils.getNameFromFilename(it) ?: it }
            ?: "$title - ${index + 1}"
        return FileUtils.sanitizeFilename("$stem.${ext.lowercase()}")
    }

    override fun sourceLeafName(index: Int): String? {
        getOriginalImageFileName(index)?.let { return it }
        val ext = getImageExtension(index)?.removePrefix(".")?.ifBlank { null } ?: return null
        return "page.$ext"
    }

    override fun saveOriginal(index: Int, file: Path): Boolean = savePage(index, file)

    private fun requestDecode(index: Int) {
        if (index !in 0 until size) return
        val page = pages.getOrNull(index) ?: return
        when (val st = page.status) {
            is PageStatus.Ready -> {
                // Keep showing a live decode; only reload if bitmap was recycled.
                if (st.image.innerImage != null) {
                    return
                }
            }
            is PageStatus.Blocked -> {
                return
            }
            else -> Unit
        }

        val image = lock.read { cache.get(index) }
        if (image != null && image.innerImage != null) {
            // Re-publish status; same-instance replace is a no-op in notifyPageSucceed.
            notifyPageSucceed(index, image, replaceCache = true)
            return
        }

        // Claim before onRequest so a second call during download/extract (jobs still empty)
        // cannot notifyPageWait + start the same page again.
        val started = claimInflight(index)
        if (!started) return
        // Already Loading: keep progress. Queued/Error: show wait until source is ready.
        if (page.status !is PageStatus.Loading) {
            notifyPageWait(index)
        }
        try {
            onRequest(index)
        } catch (e: Throwable) {
            releaseInflight(index)
            notifyPageFailed(index, e.displayString())
        }
    }

    /**
     * Submit complete viewport truth. This is the only method that changes scheduling direction
     * or creates speculative work; composed [PagerItem]s do not request pages independently.
     */
    @Synchronized
    override fun navigate(navigation: ReaderNavigation) {
        if (size <= 0) return
        val slideshow = Settings.readingMode.value == ReadingModeType.SLIDESHOW.prefValue
        val policy = ReaderLoadPolicy(
            sourceAhead = Settings.preloadImage.value.coerceIn(0, 6),
            decodeAhead = if (slideshow) {
                1
            } else {
                Settings.readerDecodeAhead.value.coerceAtLeast(
                    if (PageTransitionType.fromPreference(Settings.effectivePageTransition()).isFade) slideshowPagesPerSlide else 0,
                )
            },
        )
        val sequential = demandPlanner.plan(navigation, size, policy, forceForward = slideshow)
        val demand = (slideshowShuffle?.plan(sequential, size, policy) ?: sequential)
            .withTransitionPages(transitionPages, replaceLookahead = slideshow && transitionPages.isNotEmpty())
        lastNavigation = demand.navigation
        desiredDecodedPages = demand.decodedPages
        orderedDecodePages = demand.visibleDecode + demand.decodeAhead
        orderedSourcePages = demand.visibleDecode + demand.decodeAhead + demand.sourceOnly
        startPage = demand.navigation.anchor

        onNavigation(demand)
        prioritizeDecode(demand.decodedPages)
        dropUndemandedDecodedPages(demand.decodedPages)
        // Interactive viewport first, then nearest decoded neighbors.
        demand.visibleDecode.forEach(::requestDecode)
        demand.decodeAhead.forEach(::requestDecode)
        prefetchAbsent(demand.sourceOnly)
    }

    /**
     * Ready pages pin bitmaps / animated decoders until status changes. Local zip
     * always extracts to RAM, so this is not cache-off-only. Keep ±1 so webtoon
     * reverse scroll does not collapse item height and fight the same page.
     */
    private fun dropUndemandedDecodedPages(desired: Set<Int>) {
        val n = size
        if (n <= 0) return
        val visible = lastNavigation?.visiblePages
        val keepMin = ((if (slideshowShuffle != null) visible?.first else desired.minOrNull()) ?: 0) - 1
        val keepMax = ((if (slideshowShuffle != null) visible?.last else desired.maxOrNull()) ?: 0) + 1
        fun keep(i: Int) = i in desired || i in keepMin..keepMax
        for (i in 0 until n) {
            val page = pages.getOrNull(i) ?: continue
            if (keep(i)) {
                // prioritizeDecode already cancelled decode work outside [desired];
                // don't leave an idle ±1 neighbor stuck in Loading with no active job.
                if (i !in desired && page.status is PageStatus.Loading) {
                    page.reset()
                }
                continue
            }
            releaseRamPage(i)
            when (page.status) {
                is PageStatus.Ready, is PageStatus.Blocked, is PageStatus.Loading -> page.reset()
                else -> Unit
            }
        }
        lock.write {
            for (i in 0 until n) {
                if (!keep(i)) cache.remove(i)
            }
        }
    }

    /** Free browse thumbs and offscreen decoded pages before retrying an OOM decode. */
    private fun trimMemoryForDecodeRetry(keepIndex: Int) {
        runCatching { EhApplication.thumbMemoryCache.clear() }
        val keep = buildSet {
            lastNavigation?.visiblePages?.forEach(::add)
            addAll(transitionPages)
            add(keepIndex)
        }
        val n = size
        for (i in 0 until n) {
            if (i in keep) continue
            val page = pages.getOrNull(i) ?: continue
            when (page.status) {
                is PageStatus.Ready, is PageStatus.Blocked -> page.reset()
                else -> Unit
            }
        }
        lock.write {
            for (i in 0 until n) {
                if (i !in keep) cache.remove(i)
            }
        }
    }

    /** Recompute windows after policy/catalog changes without clearing decoded images. */
    override fun replan() {
        lastNavigation?.let(::navigate)
    }

    /**
     * Retry currently demanded pages after network transports die in the background.
     * Drop inflight claims so a hung SMB/WebDAV job cannot block [requestDecode] forever.
     */
    override fun onForeground() {
        cancelDecodeJobs()
        replan()
    }

    private fun prefetchAbsent(prefetchIndices: List<Int>) {
        if (prefetchIndices.isEmpty()) return
        val pagesAbsent = prefetchIndices.filter {
            it in 0 until size && when (pages[it].status) {
                PageStatus.Queued, is PageStatus.Error -> true
                else -> false
            }
        }
        if (pagesAbsent.isEmpty()) return
        val start = pagesAbsent.min()
        val end = pagesAbsent.max()
        prefetchPages(pagesAbsent, start - 5..end + 5)
    }

    /**
     * Optional cancel of an in-flight decode (e.g. reader close). Prefer not cancelling
     * on pager dispose — let decode finish into memory cache to avoid Queued/no-job races.
     */
    fun cancelRequest(index: Int) {
        val job = synchronized(jobs) {
            inflight.remove(index)
            forcedDecode.remove(index)
            jobs.remove(index)
        }
        job?.cancel()
    }

    final override fun save(index: Int, file: Path): Boolean {
        val export = exportFiles[index]
        if (export != null && HdrConvertCache.isPresent(export)) {
            return runCatching {
                export sendTo file
                true
            }.getOrDefault(false)
        }
        return savePage(index, file)
    }

    /** Copy the original source page when no converted export file is available. */
    protected abstract fun savePage(index: Int, file: Path): Boolean

    /**
     * Decode [index] when the source file is ready.
     * @param orgImg one-shot full-res (page sheet "View original"); otherwise
     *   [Settings.readerDecodeSize] controls Coil target size.
     */
    fun notifySourceReady(index: Int, orgImg: Boolean = false) {
        if (index !in 0 until size) return
        markSourceReady(index)
        if (!isDecodeDemanded(index)) {
            // A cancelled/old source operation completed after a seek or reversal.
            releaseInflight(index)
            return
        }
        // Already have a live Ready image — skip redundant decode.
        val st = pages.getOrNull(index)?.status
        if (st is PageStatus.Ready && st.image.innerImage != null && !orgImg) {
            releaseInflight(index)
            return
        }
        if (st is PageStatus.Blocked && !orgImg) {
            releaseInflight(index)
            return
        }

        synchronized(jobs) {
            val existing = jobs[index]
            if (existing?.isActive == true) return
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val runningJob = currentCoroutineContext()[Job]
                try {
                    mutex.withLock(index) {
                        withOrderedPermits(
                            rank = { decodeRank(index) },
                            serialSlots = serialDecodeSlots,
                            fallbackSlots = parallelDecodeSlots,
                            fallbackPermits = decodeSlotCount - 1,
                        ) {
                            atomicallyDecodeAndUpdate(index, forceOriginal = orgImg)
                        }
                    }
                } catch (e: CancellationException) {
                    // A replacement job may already own this index after a jump/restart.
                    // Never clear its claim or overwrite its Loading/Ready state.
                    if (ownsDecodeSlot(index, runningJob)) {
                        releaseInflight(index)
                        val cur = pages.getOrNull(index)?.status
                        if (cur !is PageStatus.Ready && cur !is PageStatus.Blocked) {
                            notifyPageWait(index)
                        }
                    }
                    throw e
                } catch (e: Throwable) {
                    if (ownsDecodeSlot(index, runningJob)) {
                        notifyPageFailed(index, e.displayString())
                    }
                } finally {
                    synchronized(jobs) {
                        if (jobs[index] === runningJob) {
                            jobs.remove(index)
                            inflight.remove(index)
                            forcedDecode.remove(index)
                        }
                    }
                }
            }
            jobs[index] = job
            job.start()
        }
    }

    abstract fun openSource(index: Int): ImageSource

    /**
     * Cache-off: page-cache primary for this index (`hash.jxl`, `0.jxr`, …).
     * Lib convert writes the Ultra HDR `.jpg` sibling so the next [onRequest]
     * hits disk instead of re-fetching. Null → content-hash derived cache only
     * (local mmap archives).
     */
    protected open fun convertDestPath(index: Int): Path? = null

    /** Drop the compressed RAM copy after a lib still was persisted to disk. */
    protected open fun releaseRamPage(index: Int) {}

    /** True while [index] is in the current viewport + decode-ahead window. */
    protected fun isDecodedDemand(index: Int): Boolean = index in desiredDecodedPages

    /**
     * Bitmap produced while extracting, before a WebP file exists.
     * The opening page stashes one; later pages publish directly.
     */
    protected open fun takePreparedBitmap(index: Int): Bitmap? = null

    /**
     * Show [bitmap] now and skip Coil. Caller must not recycle [bitmap] when this returns true.
     * False when the page is outside the decode window or already has a frame.
     */
    protected fun publishPreparedBitmap(index: Int, bitmap: Bitmap): Boolean {
        if (index !in 0 until size || !isDecodedDemand(index)) return false
        val status = pages.getOrNull(index)?.status
        if (status is PageStatus.Ready && status.image.innerImage != null) return false
        val image = Image.fromPreparedBitmap(bitmap)
        publishPageSucceed(index, image, replaceCache = true)
        releaseInflight(index)
        return true
    }

    /**
     * Viewport anchor of the last [navigate], or [startPage] before the first plan.
     *
     * Public to inline folder loaders: their download jobs are inlined as
     * ReaderScreen lambdas, which cannot call a [protected] PageLoader method
     * (ART InaccessibleObject / "method is inaccessible").
     */
    @PublishedApi
    internal fun isAnchorPage(index: Int): Boolean = (lastNavigation?.anchor ?: startPage) == index

    /** Record that [index] is on disk / in RAM so the ordered prefetch window can advance. */
    @PublishedApi
    internal fun markSourceReady(index: Int) {
        sourceReady.add(index)
    }

    /**
     * The ordered window skips [index] while this is set. Cache-off drops the RAM
     * copy on scroll-away; the flag has to drop with it or the re-download polls
     * outside the window (no network, spinner). Long-press reload already clears it.
     */
    @PublishedApi
    internal fun clearSourceReady(index: Int) {
        sourceReady.remove(index)
    }

    /**
     * Position of [index] among source pages from the viewport that are not yet
     * available. 0 waits on the reserved prefetch slot; the next ranks fill the
     * remaining slots. [NOT_IN_ORDER] waits outside the window.
     */
    @PublishedApi
    internal fun prefetchRank(index: Int): Int = orderedWorkRank(orderedSourcePages, index) { candidate ->
        candidate in sourceReady || pages.getOrNull(candidate)?.status is PageStatus.Error
    }

    /**
     * Position of [index] among still-needed decodes from the viewport.
     * Same window rule as [prefetchRank].
     */
    private fun decodeRank(index: Int): Int = orderedWorkRank(orderedDecodePages, index) { !needsSerialDecode(it) }

    private fun needsSerialDecode(index: Int): Boolean {
        if (!isDecodeDemanded(index)) return false
        return when (val st = pages.getOrNull(index)?.status) {
            is PageStatus.Ready -> st.image.innerImage == null
            is PageStatus.Blocked, is PageStatus.Error -> false
            else -> true
        }
    }
}
