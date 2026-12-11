package com.hippo.ehviewer.gallery

import android.graphics.Bitmap
import android.os.SystemClock
import arrow.autoCloseScope
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.byteBufferSource
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.BrowseThumbComposeJobs
import com.hippo.ehviewer.library.DocumentExtractCache
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.PfdArchiveByteSource
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.document.DocumentImageEngine
import com.hippo.ehviewer.library.document.EpubEngine
import com.hippo.ehviewer.library.document.MobiImageEngine
import com.hippo.ehviewer.library.document.PdfImageEngine
import com.hippo.ehviewer.library.document.ProgressiveDocumentImageEngine
import com.hippo.ehviewer.library.isEpubFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import moe.tarsin.kt.install
import okio.Path

/**
 * Image-only document reader (PDF/EPUB/MOBI): index + extract pages into
 * [DocumentExtractCache], same delivery model as solid/stream.
 *
 * Does **not** hold [com.hippo.ehviewer.library.ArchiveAccess] (pure Kotlin ZIP / PDF).
 *
 * The public entry stays inline so ReaderScreen can pass its loader block, but the
 * body is [runDocumentExtractPageLoader]. Inlining that body into the SMB call site
 * made R8 emit a continuation ART rejects (`VerifyError` on every network PDF).
 */
suspend inline fun <T> useDocumentExtractPageLoader(
    source: ArchiveByteSource,
    cacheKey: String,
    titleHint: String,
    formatHint: String,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    hasAds: Boolean = false,
    remoteSize: Long = 0L,
    isCloudSource: Boolean = false,
    /** Network PDFs may publish a prefix and grow their page list on demand. */
    progressivePdf: Boolean = false,
    /** Optional local path for library page-count updates. */
    localPathForLibrary: String? = null,
    /** Extra handles for parallel PDF page extract. Null keeps the single parser lane. */
    noinline openExtractSource: (() -> ArchiveByteSource)? = null,
    crossinline block: suspend (PageLoader) -> T,
): T = runDocumentExtractPageLoader(
    source = source,
    cacheKey = cacheKey,
    titleHint = titleHint,
    formatHint = formatHint,
    info = info,
    startPage = startPage,
    hasAds = hasAds,
    remoteSize = remoteSize,
    isCloudSource = isCloudSource,
    progressivePdf = progressivePdf,
    localPathForLibrary = localPathForLibrary,
    openExtractSource = openExtractSource,
) { loader ->
    block(loader)
}

@PublishedApi
internal suspend fun <T> runDocumentExtractPageLoader(
    source: ArchiveByteSource,
    cacheKey: String,
    titleHint: String,
    formatHint: String,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    hasAds: Boolean = false,
    remoteSize: Long = 0L,
    isCloudSource: Boolean = false,
    progressivePdf: Boolean = false,
    localPathForLibrary: String? = null,
    openExtractSource: (() -> ArchiveByteSource)? = null,
    block: suspend (PageLoader) -> T,
): T = autoCloseScope {
    coroutineScope {
        val sizeHint = remoteSize.takeIf { it > 0L }
            ?: runCatching { source.size }.getOrDefault(0L)
        DocumentExtractCache.invalidateIfRemoteSizeMismatch(cacheKey, sizeHint)
        DocumentExtractCache.pin(cacheKey)
        install({ }, { _, _ -> DocumentExtractCache.unpin(cacheKey) })
        install({ source }, { s, _ -> s.close() })

        val ready = DocumentExtractCache.isCompleteAndReady(cacheKey, remoteSize = sizeHint)
        if (ready != null) {
            DocumentExtractCache.touchAsync(cacheKey)
            val loader = install(
                cachedDocumentLoader(
                    scope = this,
                    cacheKey = cacheKey,
                    docIndex = ready,
                    titleHint = titleHint,
                    info = info,
                    startPage = startPage,
                    hasAds = hasAds,
                ),
            )
            return@coroutineScope block(loader)
        }

        check(sizeHint > 0L) { "Cannot open document (size unknown): $cacheKey" }

        // Prefer durable page list: skip PDF page-tree / EPUB OPF on reopen.
        val cachedIdx = DocumentExtractCache.loadUsableIndex(cacheKey, remoteSize = sizeHint)
        // Close engine with the reader session (DocumentImageEngine is AutoCloseable).
        val engine: DocumentImageEngine = install(
            {
                openDocumentEngine(
                    source = source,
                    sizeHint = sizeHint,
                    formatHint = formatHint,
                    titleHint = titleHint,
                    cacheKey = cacheKey,
                    cachedIndex = cachedIdx,
                    progressivePdf = progressivePdf,
                )
            },
            { value, _ -> value.close() },
        )
        val progressiveEngine = engine as? ProgressiveDocumentImageEngine

        check(engine.pageCount > 0) { "Document has no playable images" }

        // Persist index early (incomplete until all pages extracted).
        DocumentExtractCache.saveIndex(engine.toIndex(cacheKey, complete = false))

        val pagePaths = ConcurrentHashMap<Int, Path>()

        /** DCT JPEG and other non-indexed images kept in RAM when network page cache is off. */
        val ramPages = ConcurrentHashMap<Int, ByteArray>()

        /** Reader network cache off: page bytes stay in [ramPages], for every format and source. */
        fun cacheOff(): Boolean = Settings.isReaderNetworkCacheDisabled(isCloudSource)

        /** Indexed-color WebP is always written; the encode is too heavy to repeat. */
        fun storePdfExtract(index: Int, ext: String, bytes: ByteArray): Path? {
            val indexed = (engine as? PdfImageEngine)?.persistsExtract(index) == true
            if (cacheOff() && !indexed) {
                ramPages[index] = bytes
                return null
            }
            val path = DocumentExtractCache.writePage(cacheKey, index, ext, bytes)
            pagePaths[index] = path
            return path
        }

        /** EPUB / MOBI page. Null when the page went to [ramPages] or the extract failed. */
        fun extractEnginePage(index: Int): Path? {
            if (!cacheOff()) return engine.extractToCache(cacheKey, index)
            engine.extractBytes(index)?.let { ramPages[index] = it }
            return null
        }

        fun noteLibraryPages(cover: Path?) {
            val pathStr = localPathForLibrary ?: return
            launch(Dispatchers.IO) {
                val resolved = cover ?: ArchiveCoverCache.tryDiskCover(pathStr)
                val gid = info?.gid
                if (gid != null && gid != 0L) {
                    LocalLibrary.updateGalleryPageAndCover(gid, engine.pageCount, resolved?.toString())
                } else {
                    LocalLibrary.updateGalleryPageAndCoverByContentPath(pathStr, engine.pageCount, resolved?.toString())
                }
            }
        }
        val readyWaiters = ConcurrentHashMap<Int, CopyOnWriteArrayList<() -> Unit>>()
        val extractJobs = ConcurrentHashMap<Int, Job>()
        val backgroundJobs = ConcurrentHashMap.newKeySet<Int>()
        val gridWanted = ConcurrentHashMap.newKeySet<Int>()
        val gridReady = ConcurrentHashMap.newKeySet<Int>()
        val gridJobs = ConcurrentHashMap<Int, Job>()
        val gridSources = ConcurrentHashMap<Int, ArchiveByteSource>()
        val interactivePending = ConcurrentHashMap.newKeySet<Int>()
        val deferredExtracts = ConcurrentHashMap.newKeySet<Int>()
        val extractPool = openExtractSource?.let { open ->
            install({ PdfExtractPool(open) }, { pool, _ -> pool.close() })
        }
        val serialExtractSlots = Semaphore(1)
        val parallelExtractSlots = Semaphore((PDF_EXTRACT_SLOTS - 1).coerceAtLeast(1))
        val extractMutex = Mutex()
        var visiblePages: IntRange? = null
        val coverWritten = AtomicBoolean(false)
        val sessionClosed = AtomicBoolean(false)
        val discoveryJob = AtomicReference<Job?>(null)
        val hostScope = this

        val resumePage = startPage.coerceIn(0, (engine.pageCount - 1).coerceAtLeast(0))
        val pendingIndexed = ConcurrentHashMap<Int, Bitmap>()

        // Seed the page the reader will actually show.
        val cachedResume = DocumentExtractCache.findCachedPage(cacheKey, resumePage)
        if (cachedResume != null) {
            pagePaths[resumePage] = cachedResume
        } else {
            extractMutex.withLock {
                val pdf = engine as? PdfImageEngine
                val seeded = if (pdf != null) {
                    val bytes = pdf.extractBytes(resumePage) { bitmap ->
                        pendingIndexed[resumePage] = bitmap
                        true
                    }
                    if (bytes != null) {
                        val ext = pdf.extOf(resumePage) ?: "bin"
                        storePdfExtract(resumePage, ext, bytes)
                    } else {
                        pendingIndexed.remove(resumePage)?.let { bmp ->
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                        null
                    }
                } else {
                    extractEnginePage(resumePage)
                }
                seeded?.let { pagePaths[resumePage] = it }
            }
            check(
                pagePaths[resumePage] != null ||
                    ramPages.containsKey(resumePage) ||
                    DocumentExtractCache.isPageCached(
                        cacheKey,
                        resumePage,
                        engine.extOf(resumePage) ?: "bin",
                    ),
            ) {
                "Failed to extract document page $resumePage"
            }
            if (!ramPages.containsKey(resumePage)) {
                pagePaths[resumePage] = pagePaths[resumePage]
                    ?: DocumentExtractCache.pagePath(
                        cacheKey,
                        resumePage,
                        engine.extOf(resumePage) ?: "bin",
                    )
            }
        }

        // Reuse page 0 for the cover when it is already cached. Do not fetch it ahead
        // of a different resume page just for metadata.
        if (resumePage != 0) {
            DocumentExtractCache.findCachedPage(cacheKey, 0)?.let { pagePaths[0] = it }
        }

        // Cover / library metadata after loader publish (never blocks open on encode).
        val page0Cached = pagePaths[0]
        if (page0Cached != null && coverWritten.compareAndSet(false, true)) {
            ArchiveCoverCache.scheduleEncodeFromExtractedPage(cacheKey, page0Cached) { cover ->
                localPathForLibrary?.let { pathStr ->
                    val resolved = cover ?: ArchiveCoverCache.tryDiskCover(pathStr)
                    val gid = info?.gid
                    if (gid != null && gid != 0L) {
                        LocalLibrary.updateGalleryPageAndCover(
                            gid,
                            engine.pageCount,
                            resolved?.toString(),
                        )
                    } else {
                        LocalLibrary.updateGalleryPageAndCoverByContentPath(
                            pathStr,
                            engine.pageCount,
                            resolved?.toString(),
                        )
                    }
                }
            }
        } else if (ramPages.containsKey(0) && coverWritten.compareAndSet(false, true)) {
            // No page file to encode a cover from. Still record the page count.
            noteLibraryPages(null)
        }

        val loader = install(
            object : PageLoader(
                hostScope,
                info,
                resumePage,
                engine.pageCount,
                hasAds,
            ) {
                override val title by lazy { info?.title ?: titleHint }

                init {
                    requestDiscovery()
                }

                override fun getImageExtension(index: Int): String? = engine.extOf(index)
                    ?: pagePaths[index]?.name?.substringAfterLast('.', "")?.takeIf { it.isNotEmpty() }
                    ?: DocumentExtractCache.findCachedPage(cacheKey, index)?.name?.substringAfterLast('.', "")

                override fun savePage(index: Int, file: Path): Boolean = runCatching {
                    ramPages[index]?.let { bytes ->
                        File(file.toString()).writeBytes(bytes)
                        return@runCatching true
                    }
                    val path = pagePaths[index]
                        ?: DocumentExtractCache.findCachedPage(cacheKey, index)
                        ?: engine.extOf(index)?.let { ext ->
                            DocumentExtractCache.pagePath(cacheKey, index, ext)
                                .takeIf { DocumentExtractCache.isCachedFile(it) }
                        }
                        ?: error("Not cached")
                    pagePaths[index] = path
                    File(path.toString()).copyTo(File(file.toString()), overwrite = true)
                    true
                }.getOrDefault(false)

                override fun takePreparedBitmap(index: Int): Bitmap? = synchronized(pendingIndexed) {
                    if (sessionClosed.get()) null else pendingIndexed.remove(index)
                }

                override fun releaseRamPage(index: Int) {
                    ramPages.remove(index)
                    if (!isDecodedDemand(index)) clearSourceReady(index)
                }

                override fun openSource(index: Int): ImageSource {
                    ramPages[index]?.let { bytes ->
                        return byteBufferSource(ByteBuffer.wrap(bytes)) {}
                    }
                    val path = pagePaths[index]
                        ?: DocumentExtractCache.findCachedPage(cacheKey, index)
                        ?: run {
                            val ext = engine.extOf(index) ?: "bin"
                            DocumentExtractCache.pagePath(cacheKey, index, ext)
                                .takeIf { DocumentExtractCache.isCachedFile(it) }
                        }
                        ?: throw java.io.FileNotFoundException("Document page $index not extracted")
                    pagePaths[index] = path
                    val ext = path.name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }
                        ?: engine.extOf(index) ?: "bin"
                    return object : PathSource {
                        override val source: Path = path
                        override val type: String = ext
                        override fun close() = Unit
                    }
                }

                override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
                    // Cache-off matches folder galleries: do not pull source-only pages
                    // into RAM. Decode-ahead still extracts through onRequest.
                    if (cacheOff()) return
                    // Same gate as decode-ahead: no prefetch until the page tree is listed.
                    if (deferDocumentBackgroundWork(progressiveEngine?.structureComplete ?: true)) {
                        return
                    }
                    pages.forEach { index ->
                        if (!isPageMapped(index)) ensureExtract(index, interactive = false)
                    }
                }

                override fun requestPageSource(index: Int) {
                    // Photo-grid thumbs. Not the reader prefetch window: those ranks
                    // are NOT_IN_ORDER for cells outside the viewport and never run.
                    if (index !in 0 until size) return
                    gridWanted.add(index)
                    if (isPageMapped(index) || index in gridReady) return
                    ensureExtract(index, interactive = false, fromGrid = true)
                }

                override fun releasePageSource(index: Int) {
                    gridWanted.remove(index)
                    // Reader viewport / prefetch still owns this page. Leave its extract.
                    if (prefetchRank(index) != NOT_IN_ORDER) return
                    val job = gridJobs[index] ?: return
                    gridJobs.remove(index, job)
                    gridSources.remove(index)?.let { extractPool?.retire(it) }
                    backgroundJobs.remove(index)
                    extractJobs.remove(index, job)
                    job.cancel()
                }

                override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
                    // Only the viewport may snatch [extractMutex] from discovery.
                    // Decode-ahead used to be interactive and cancelled the walk for the
                    // first preload window (typically 3 decode + 5 source pages).
                    val interactive = documentExtractIsVisible(index, visiblePages, orgImg)
                    ensureExtract(index, interactive) {
                        notifySourceReady(index, orgImg)
                    }
                    if (interactivePending.isEmpty()) requestDiscovery()
                }

                override fun onNavigation(demand: ReaderDemand) {
                    visiblePages = demand.navigation.visiblePages
                    if (cacheOff()) {
                        readyWaiters.forEach { idx, _ ->
                            if (idx !in demand.decodedPages) readyWaiters.remove(idx)
                        }
                        ramPages.keys.toList().forEach { idx ->
                            if (idx !in demand.decodedPages) {
                                ramPages.remove(idx)
                                clearSourceReady(idx)
                            }
                        }
                        val stale = extractJobs.keys.toList()
                        for (idx in stale) {
                            if (idx in demand.sourcePages) continue
                            val job = extractJobs.remove(idx) ?: continue
                            backgroundJobs.remove(idx)
                            job.cancel()
                        }
                    }
                    // Decode-ahead may already own inflight and have deferred extract.
                    // requestDecode is then a no-op — promote the new viewport here.
                    demand.visibleDecode.forEach { index ->
                        val wasDeferred = deferredExtracts.remove(index)
                        val running = extractJobs[index]
                        val alreadyVisible = running != null &&
                            running.isActive &&
                            !backgroundJobs.contains(index)
                        if (alreadyVisible || isPageMapped(index)) return@forEach
                        if (wasDeferred || readyWaiters.containsKey(index)) {
                            ensureExtract(index, interactive = true)
                        }
                    }
                    if (interactivePending.isEmpty()) requestDiscovery()
                }

                override fun close() {
                    // Snapshot: cancel handlers remove from extractJobs concurrently
                    // (live CHM.values iter on main → NoSuchElementException).
                    sessionClosed.set(true)
                    deferredExtracts.clear()
                    progressiveEngine?.pauseDiscovery()
                    discoveryJob.getAndSet(null)?.cancel()
                    extractJobs.values.toList().forEach { it.cancel() }
                    extractJobs.clear()
                    readyWaiters.clear()
                    // Trust in-memory extract map only — never stat/write on main (onDispose).
                    val count = engine.pageCount
                    val structureComplete = progressiveEngine?.structureComplete ?: true
                    val complete = count > 0 &&
                        structureComplete &&
                        (0 until count).all { pagePaths.containsKey(it) }
                    DocumentExtractCache.saveIndexAsync(
                        engine.toIndex(cacheKey, complete = complete),
                    )
                    // Unblock any smbj read waiting on the network source (back / hop).
                    runCatching { source.close() }
                    super.close()
                    val leftover = synchronized(pendingIndexed) {
                        val held = pendingIndexed.values.toList()
                        pendingIndexed.clear()
                        held
                    }
                    leftover.forEach { bmp -> if (!bmp.isRecycled) bmp.recycle() }
                }

                /** In-memory only — safe on main / onDispose. */
                private fun isPageMapped(index: Int): Boolean = pagePaths.containsKey(index) || ramPages.containsKey(index)

                /** Disk probe; call only from [Dispatchers.IO]. */
                private fun probePageOnDisk(index: Int): Boolean {
                    if (pagePaths.containsKey(index) || ramPages.containsKey(index)) return true
                    val cached = DocumentExtractCache.findCachedPage(cacheKey, index)
                    if (cached != null) {
                        pagePaths[index] = cached
                        return true
                    }
                    val ext = engine.extOf(index) ?: return false
                    val p = DocumentExtractCache.pagePath(cacheKey, index, ext)
                    if (DocumentExtractCache.isCachedFile(p)) {
                        pagePaths[index] = p
                        return true
                    }
                    return false
                }

                private fun markReady(index: Int) {
                    markSourceReady(index)
                    val path = pagePaths[index]
                    if (path != null && index == 0 && coverWritten.compareAndSet(false, true)) {
                        ArchiveCoverCache.scheduleEncodeFromExtractedPage(cacheKey, path) { cover ->
                            localPathForLibrary?.let { pathStr ->
                                val resolved = cover ?: ArchiveCoverCache.tryDiskCover(pathStr)
                                val gid = info?.gid
                                if (gid != null && gid != 0L) {
                                    LocalLibrary.updateGalleryPageAndCover(
                                        gid,
                                        engine.pageCount,
                                        resolved?.toString(),
                                    )
                                } else {
                                    LocalLibrary.updateGalleryPageAndCoverByContentPath(
                                        pathStr,
                                        engine.pageCount,
                                        resolved?.toString(),
                                    )
                                }
                            }
                        }
                    } else if (path == null && index == 0 && ramPages.containsKey(0) &&
                        coverWritten.compareAndSet(false, true)
                    ) {
                        noteLibraryPages(null)
                    }
                    readyWaiters.remove(index)?.forEach { runCatching { it() } }
                }

                private fun drainDeferredExtracts() {
                    if (sessionClosed.get()) {
                        deferredExtracts.clear()
                        return
                    }
                    val pending = deferredExtracts.toTypedArray()
                    deferredExtracts.clear()
                    pending.forEach { ensureExtract(it, interactive = false) }
                }

                private fun ensureExtract(
                    index: Int,
                    interactive: Boolean,
                    fromGrid: Boolean = false,
                    onReady: (() -> Unit)? = null,
                ) {
                    if (sessionClosed.get() || index !in 0 until engine.pageCount) return
                    if (onReady != null) {
                        readyWaiters.getOrPut(index) { CopyOnWriteArrayList() }.add(onReady)
                        if (isPageMapped(index)) {
                            markReady(index)
                            return
                        }
                    } else if (isPageMapped(index)) {
                        return
                    }
                    val structureDone = progressiveEngine?.structureComplete ?: true
                    // Grid cells poll until the page is listed. Do not park them in
                    // the reader prefetch queue, which stays closed until the tree ends.
                    if (!fromGrid && !interactive && deferDocumentBackgroundWork(structureDone)) {
                        deferredExtracts.add(index)
                        return
                    }
                    deferredExtracts.remove(index)
                    if (interactive && extractPool == null) {
                        interactivePending.add(index)
                    }
                    val existing = extractJobs[index]
                    if (existing != null && existing.isActive) {
                        if (interactive && backgroundJobs.contains(index)) {
                            // Upgrade an enqueued prefetch into a visible-page request.
                            gridJobs.remove(index)
                            existing.cancel()
                            extractJobs.remove(index, existing)
                        } else {
                            if (interactive) interactivePending.remove(index)
                            return
                        }
                    }
                    if (interactive && extractPool == null) {
                        // Stop the current tree-walk step (not the whole job queue) so
                        // extract can take the parser. Mapped pages return above and must
                        // not pause: growTo → replan re-requests the current page.
                        progressiveEngine?.pauseDiscovery()
                        discoveryJob.get()?.cancel()
                        // Freedom-slot extracts must not keep the 1-wide parser.
                        backgroundJobs.forEach { idx ->
                            if (idx != index) extractJobs[idx]?.cancel()
                        }
                    }
                    if (!interactive) backgroundJobs.add(index)
                    val job = hostScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        try {
                            ensureActive()
                            if (interactive && extractPool == null) {
                                runCatching { source.dropQueuedReads() }
                            }
                            if (probePageOnDisk(index)) {
                                markReady(index)
                                return@launch
                            }
                            val structureDone = progressiveEngine?.structureComplete ?: true
                            if (!fromGrid && !interactive && deferDocumentBackgroundWork(structureDone)) {
                                return@launch
                            }
                            if (fromGrid) {
                                ensureActive()
                                if (index !in gridWanted && prefetchRank(index) == NOT_IN_ORDER) {
                                    return@launch
                                }
                                val pdf = engine as? PdfImageEngine
                                val listed = pdf == null ||
                                    pdf.streamOffsetOf(index) >= 0L ||
                                    structureDone
                                // Unknown offset still needs the parser. Leave the index
                                // walker alone; the sheet polls again once the page is listed.
                                if (listed) extractListedPage(index, fromGrid = true)
                                return@launch
                            }
                            // Probe above missed. A stale sourceReady flag would skip this page.
                            clearSourceReady(index)
                            withOrderedPermits(
                                rank = { pdfExtractOrderRank(prefetchRank(index), interactive) },
                                serialSlots = serialExtractSlots,
                                fallbackSlots = parallelExtractSlots,
                                fallbackPermits = PDF_EXTRACT_SLOTS - 1,
                            ) {
                                ensureActive()
                                if (probePageOnDisk(index)) {
                                    markReady(index)
                                    return@withOrderedPermits
                                }
                                if (extractPool != null) {
                                    val needsList = interactive &&
                                        index >= engine.pageCount &&
                                        !(progressiveEngine?.structureComplete ?: true)
                                    if (needsList) {
                                        interactivePending.add(index)
                                        progressiveEngine.pauseDiscovery()
                                    }
                                    try {
                                        extractListedPage(index)
                                    } finally {
                                        if (needsList) {
                                            interactivePending.remove(index)
                                            if (interactivePending.isEmpty()) {
                                                progressiveEngine.resumeDiscovery()
                                            }
                                        }
                                    }
                                } else {
                                    withDocumentParserAccess(
                                        waitForParser = documentExtractWaitsForParser(interactive),
                                        retryWhileIdle = !interactive && readyWaiters.containsKey(index),
                                        interactivePending = interactivePending,
                                        extractMutex = extractMutex,
                                    ) {
                                        ensureActive()
                                        if (!probePageOnDisk(index)) {
                                            val pdf = engine as? PdfImageEngine
                                            val path = if (pdf != null) {
                                                val bytes = pdf.extractBytes(index) { bitmap ->
                                                    publishPreparedBitmap(index, bitmap)
                                                }
                                                if (bytes != null) {
                                                    val ext = pdf.extOf(index) ?: "bin"
                                                    storePdfExtract(index, ext, bytes)
                                                } else {
                                                    null
                                                }
                                            } else {
                                                extractEnginePage(index)
                                            }
                                            path?.let { pagePaths[index] = it }
                                        }
                                    }
                                }
                                if (probePageOnDisk(index)) markSourceReady(index)
                            }
                            if (probePageOnDisk(index)) {
                                markReady(index)
                                if (
                                    progressiveEngine?.structureComplete ?: true &&
                                    pagePaths.size >= engine.pageCount
                                ) {
                                    DocumentExtractCache.saveIndexAsync(
                                        engine.toIndex(cacheKey, complete = true),
                                    )
                                }
                            } else {
                                val waiters = readyWaiters.remove(index).orEmpty()
                                if (waiters.isNotEmpty()) {
                                    notifyPageFailed(index, "Extract incomplete")
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            logcat("DocumentExtract", e)
                            val waiters = readyWaiters.remove(index).orEmpty()
                            if (waiters.isNotEmpty() || interactive) {
                                notifyPageFailed(index, e.message)
                            }
                        } finally {
                            val thisJob = coroutineContext[Job]
                            val wonSlot = extractJobs[index] === thisJob ||
                                extractJobs[index] == null
                            if (interactive && wonSlot) {
                                interactivePending.remove(index)
                                if (interactivePending.isEmpty() && !sessionClosed.get()) {
                                    progressiveEngine?.resumeDiscovery()
                                    requestDiscovery()
                                }
                            }
                            if (!interactive) backgroundJobs.remove(index)
                            if (fromGrid) gridJobs.remove(index, thisJob)
                            extractJobs.remove(index, thisJob)
                        }
                    }
                    if (fromGrid) gridJobs.putIfAbsent(index, job)
                    val prev = extractJobs.putIfAbsent(index, job)
                    if (prev != null) {
                        if (prev.isActive) {
                            if (fromGrid) gridJobs.remove(index, job)
                            job.cancel()
                            if (!interactive) backgroundJobs.remove(index)
                        } else {
                            extractJobs[index] = job
                            job.start()
                        }
                    } else {
                        job.start()
                    }
                }

                private suspend fun extractListedPage(index: Int, fromGrid: Boolean = false) {
                    if (fromGrid) {
                        extractGridThumb(index)
                        return
                    }
                    if (index >= engine.pageCount) {
                        progressiveEngine?.ensureListedThrough(index)
                    }
                    if (probePageOnDisk(index) || index >= engine.pageCount) return
                    val pdf = engine as? PdfImageEngine
                    val pool = extractPool
                    if (pdf != null) {
                        val known = if (pool != null && pdf.streamOffsetOf(index) >= 0L) {
                            if (fromGrid && index !in gridWanted && prefetchRank(index) == NOT_IN_ORDER) {
                                return
                            }
                            pool.use { readSource ->
                                if (fromGrid) gridSources[index] = readSource
                                try {
                                    if (fromGrid && index !in gridWanted && prefetchRank(index) == NOT_IN_ORDER) {
                                        return@use null
                                    }
                                    pdf.extractKnownBytes(index, readSource) { bitmap ->
                                        publishPreparedBitmap(index, bitmap)
                                    }
                                } finally {
                                    if (fromGrid) gridSources.remove(index, readSource)
                                }
                            }
                        } else {
                            null
                        }
                        if (known != null) {
                            val ext = pdf.extOf(index) ?: "bin"
                            storePdfExtract(index, ext, known)
                            return
                        }
                        if (fromGrid && index !in gridWanted && prefetchRank(index) == NOT_IN_ORDER) {
                            return
                        }
                        val bytes = pdf.extractBytes(index) { bitmap ->
                            publishPreparedBitmap(index, bitmap)
                        } ?: return
                        val ext = pdf.extOf(index) ?: "bin"
                        storePdfExtract(index, ext, bytes)
                        return
                    }
                    extractEnginePage(index)?.let { pagePaths[index] = it }
                }

                /**
                 * Grid cells get a 768px thumb, not a full page. Indexed color used to
                 * queue a full lossless encode on the shared parser for every cell that
                 * scrolled by, and cancel could not pull those jobs off the lock.
                 */
                private suspend fun extractGridThumb(index: Int) {
                    fun wanted() = index in gridWanted || prefetchRank(index) != NOT_IN_ORDER
                    if (!wanted() || index in gridReady) return
                    val identity = "doc:$cacheKey:$index"
                    if (ReaderPageThumb.find(identity) != null) {
                        gridReady.add(index)
                        return
                    }
                    val pdf = engine as? PdfImageEngine ?: return
                    val pool = extractPool ?: return
                    if (pdf.streamOffsetOf(index) < 0L) return
                    // Admit actual extraction only. Cells awaiting page discovery or
                    // checking their cache must not hold these permits.
                    val bytes = BrowseThumbComposeJobs.withJob {
                        pool.use { readSource ->
                            if (!wanted()) return@use null
                            gridSources[index] = readSource
                            try {
                                if (!wanted()) return@use null
                                pdf.extractGridThumb(index, readSource, ::wanted)
                            } finally {
                                gridSources.remove(index, readSource)
                            }
                        }
                    } ?: return
                    if (!wanted()) return
                    if (ReaderPageThumb.writeEncoded(identity, bytes) != null) {
                        gridReady.add(index)
                    }
                }

                /**
                 * Keep listing playable PDF pages until the page tree ends.
                 *
                 * Discovery shares [extractMutex] with [extractToCache] because [PdfParser]
                 * is not concurrent-safe. Priority while incomplete:
                 * visible extract > discovery > decode-ahead / prefetch.
                 * [tryLock] so a visible extract never waits behind a queued tree-walk;
                 * [pauseDiscovery] aborts the in-flight cursor step.
                 * [growTo] (seek bar / pager) is published at most every
                 * [PDF_INDEX_PUBLISH_MS], same update as the old per-page grow.
                 */
                private fun requestDiscovery() {
                    val progressive = progressiveEngine ?: return
                    if (sessionClosed.get() || progressive.structureComplete) return
                    if (interactivePending.isNotEmpty()) return
                    while (true) {
                        val active = discoveryJob.get()
                        if (active?.isActive == true) return
                        if (active != null && !discoveryJob.compareAndSet(active, null)) continue
                        val job = hostScope.launch(
                            context = Dispatchers.IO,
                            start = CoroutineStart.LAZY,
                        ) {
                            try {
                                var lastSavedCount = progressive.pageCount
                                var lastPublishAt = 0L
                                fun publishListed(force: Boolean = false) {
                                    val listed = progressive.pageCount
                                    if (listed <= 0) return
                                    val now = SystemClock.elapsedRealtime()
                                    if (!force && now - lastPublishAt < PDF_INDEX_PUBLISH_MS) return
                                    lastPublishAt = now
                                    growTo(listed)
                                }
                                while (!progressive.structureComplete) {
                                    ensureActive()
                                    // Prefer visible-page extract over page-tree Range storms.
                                    if (interactivePending.isNotEmpty()) {
                                        delay(PDF_INDEX_YIELD_MS)
                                        continue
                                    }
                                    // Single-source mode: never queue behind extract.
                                    // Parallel mode: the walker only shares the parser lock
                                    // with extracts that still need xref.
                                    if (extractPool == null && !extractMutex.tryLock()) {
                                        delay(PDF_INDEX_YIELD_MS)
                                        continue
                                    }
                                    val before = progressive.pageCount
                                    val after = try {
                                        ensureActive()
                                        if (interactivePending.isNotEmpty()) {
                                            before
                                        } else {
                                            progressive.ensureListedThrough(before)
                                        }
                                    } finally {
                                        if (extractPool == null) extractMutex.unlock()
                                    }
                                    if (after > before) {
                                        publishListed()
                                        val shouldSave = progressive.structureComplete ||
                                            after - lastSavedCount >= PDF_INDEX_SAVE_EVERY
                                        if (shouldSave) {
                                            lastSavedCount = after
                                            DocumentExtractCache.saveIndexAsync(
                                                progressive.toIndex(cacheKey, complete = false),
                                            )
                                        }
                                    } else {
                                        // No progress: paused for extract, transport blip, or true
                                        // end. Do not spin hot; extract/onNavigation restarts us.
                                        if (interactivePending.isNotEmpty()) {
                                            delay(PDF_INDEX_YIELD_MS)
                                            continue
                                        }
                                        break
                                    }
                                    yield()
                                }
                                publishListed(force = true)
                                if (progressive.structureComplete) {
                                    DocumentExtractCache.saveIndexAsync(
                                        progressive.toIndex(cacheKey, complete = false),
                                    )
                                    drainDeferredExtracts()
                                    if (!sessionClosed.get()) replan()
                                }
                            } catch (e: CancellationException) {
                                growTo(progressive.pageCount)
                                throw e
                            } catch (e: Throwable) {
                                logcat("PdfProgressiveIndex", e)
                            } finally {
                                discoveryJob.compareAndSet(coroutineContext[Job], null)
                            }
                        }
                        if (discoveryJob.compareAndSet(null, job)) {
                            job.start()
                            return
                        }
                        job.cancel()
                    }
                }
            },
        )
        block(loader)
    }
}

/**
 * Persist progressive PDF structure every N newly listed images (TAR persists ~every 24).
 * Sync [DocumentExtractCache.saveIndex] under discovery used to freeze scroll while encoding
 * a large JSON index on the same mutex path as the visible page extract.
 */
@PublishedApi
internal const val PDF_INDEX_SAVE_EVERY = 16

/** Publish [PageLoader.growTo] at this interval while the page list is still growing. */
@PublishedApi
internal const val PDF_INDEX_PUBLISH_MS = 500L

/** Back off while interactive pages wait for [extractMutex]. */
@PublishedApi
internal const val PDF_INDEX_YIELD_MS = 16L

/**
 * PdfParser is 1-wide. Decode-ahead / prefetch are multi-megabyte Range reads
 * and must not run until the page tree is listed.
 */
@PublishedApi
internal fun deferDocumentBackgroundWork(structureComplete: Boolean): Boolean = !structureComplete

/**
 * Only the serial/viewport page may enqueue on [extractMutex].
 *
 * Decode-ahead used to wait whenever it had a UI waiter. kotlinx Mutex is FIFO, so
 * that freedom-slot extract sat in front of the viewport and blocked the serial lane.
 */
@PublishedApi
internal fun documentExtractWaitsForParser(interactive: Boolean): Boolean = interactive

/**
 * Take PdfParser without letting freedom-slot work occupy the mutex queue.
 *
 * [waitForParser]: viewport/serial — [Mutex.withLock].
 * [retryWhileIdle]: decode-ahead with waiters — tryLock + yield while serial is pending.
 * Else: one-shot prefetch; give up if the parser is busy.
 */
@PublishedApi
internal suspend inline fun withDocumentParserAccess(
    waitForParser: Boolean,
    retryWhileIdle: Boolean,
    interactivePending: Set<*>,
    extractMutex: Mutex,
    crossinline block: suspend () -> Unit,
) {
    if (waitForParser) {
        extractMutex.withLock { block() }
        return
    }
    while (true) {
        currentCoroutineContext().ensureActive()
        if (interactivePending.isNotEmpty()) {
            if (!retryWhileIdle) return
            delay(PDF_INDEX_YIELD_MS)
            continue
        }
        if (!extractMutex.tryLock()) {
            if (!retryWhileIdle) return
            delay(PDF_INDEX_YIELD_MS)
            continue
        }
        var done = false
        try {
            if (interactivePending.isEmpty()) {
                block()
                done = true
            }
        } finally {
            extractMutex.unlock()
        }
        if (done || !retryWhileIdle) return
        delay(PDF_INDEX_YIELD_MS)
    }
}

/** Viewport (or original-size) pages may snatch the parser from discovery. */
@PublishedApi
internal fun documentExtractIsVisible(
    index: Int,
    visiblePages: IntRange?,
    orgImg: Boolean,
): Boolean = orgImg || visiblePages?.let { index in it } ?: true

suspend inline fun <T> useLocalDocumentExtractPageLoader(
    file: Path,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    hasAds: Boolean = false,
    crossinline block: suspend (PageLoader) -> T,
): T {
    val pathStr = file.toString()
    val leaf = ZipPaths.memberLeafName(pathStr) ?: file.name
    val format = when {
        isEpubFileName(leaf) -> "epub"
        isPdfFileName(leaf) -> "pdf"
        isMobiContainerFileName(leaf) -> MobiImageEngine.FORMAT
        else -> error("Not a document: $leaf")
    }
    // zipfile: members have no filesystem descriptor. Unwrap to the zip entry.
    val source = if (ZipPaths.isZipPath(pathStr)) {
        openLocalArchiveByteSource(file) ?: error("Cannot open archive member: $leaf")
    } else {
        val pfd = file.openFileDescriptor("r")
        PfdArchiveByteSource(pfd, ownsPfd = true)
    }
    val titleHint = leaf.ifEmpty { "Document" }
    // cacheKey = path string so browse thumbs share the same document_extract + cover key.
    return useDocumentExtractPageLoader(
        source = source,
        cacheKey = pathStr,
        titleHint = titleHint,
        formatHint = format,
        info = info,
        startPage = startPage,
        hasAds = hasAds,
        remoteSize = runCatching { source.size }.getOrDefault(0L),
        localPathForLibrary = pathStr,
        progressivePdf = format == "pdf",
        openExtractSource = if (format == "pdf" || ZipPaths.isZipPath(pathStr)) {
            { openLocalArchiveByteSource(file) ?: error("Cannot open extract source") }
        } else {
            null
        },
    ) { loader ->
        block(loader)
    }
}

@PublishedApi
internal fun openDocumentEngine(
    source: ArchiveByteSource,
    sizeHint: Long,
    formatHint: String,
    titleHint: String,
    cacheKey: String,
    cachedIndex: DocumentExtractCache.Index? = null,
    progressivePdf: Boolean = false,
): DocumentImageEngine {
    val isEpub = formatHint == "epub" ||
        isEpubFileName(titleHint) ||
        isEpubFileName(cacheKey) ||
        cacheKey.endsWith(".epub", ignoreCase = true) ||
        titleHint.endsWith(".epub", ignoreCase = true) ||
        cachedIndex?.format == "epub"
    val isPdf = formatHint == "pdf" ||
        isPdfFileName(titleHint) ||
        isPdfFileName(cacheKey) ||
        cacheKey.endsWith(".pdf", ignoreCase = true) ||
        titleHint.endsWith(".pdf", ignoreCase = true) ||
        cachedIndex?.format == "pdf"
    return when {
        isEpub -> {
            // Bind elvis to the whole if (not only the last branch).
            val engine = if (cachedIndex != null) {
                EpubEngine.openFromIndex(source, cachedIndex, remoteSize = sizeHint)
                    ?: EpubEngine.open(source, remoteSize = sizeHint, coverOnly = false)
            } else {
                EpubEngine.open(source, remoteSize = sizeHint, coverOnly = false)
            }
            engine ?: error("Not a readable EPUB/ZIP")
        }
        isPdf -> {
            // Same: openFromIndex / open are nullable; elvis must cover both branches.
            val engine = if (cachedIndex != null) {
                PdfImageEngine.openFromIndex(
                    source,
                    cachedIndex,
                    remoteSize = sizeHint,
                    progressive = progressivePdf,
                ) ?: PdfImageEngine.open(
                    source,
                    remoteSize = sizeHint,
                    coverOnly = false,
                    progressive = progressivePdf,
                )
            } else {
                PdfImageEngine.open(
                    source,
                    remoteSize = sizeHint,
                    coverOnly = false,
                    progressive = progressivePdf,
                )
            }
            (engine ?: error("Not a readable PDF (encrypted or unsupported)")).also {
                com.hippo.ehviewer.library.PdfPageCounts.note(cacheKey, it.metadataPageCount)
            }
        }
        isMobiContainer(formatHint, titleHint, cacheKey, cachedIndex) -> {
            MobiImageEngine.open(source, remoteSize = sizeHint, cachedIndex = cachedIndex)
                ?: error("Not a readable MOBI (DRM, Huff/CDIC, or truncated)")
        }
        else -> error("Unsupported document format: $formatHint")
    }
}

private fun isMobiContainer(
    formatHint: String,
    titleHint: String,
    cacheKey: String,
    cachedIndex: DocumentExtractCache.Index?,
): Boolean = formatHint == MobiImageEngine.FORMAT ||
    cachedIndex?.format == MobiImageEngine.FORMAT ||
    isMobiContainerFileName(titleHint) ||
    isMobiContainerFileName(cacheKey)

@PublishedApi
internal fun cachedDocumentLoader(
    scope: CoroutineScope,
    cacheKey: String,
    docIndex: DocumentExtractCache.Index,
    titleHint: String,
    info: GalleryInfo?,
    startPage: Int,
    hasAds: Boolean,
): PageLoader {
    val pageCount = docIndex.members.size
    val exts = docIndex.members.associate { it.i to it.ext }
    return object : PageLoader(
        scope,
        info,
        startPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
        pageCount,
        hasAds,
    ) {
        override val title by lazy { info?.title ?: titleHint }

        override fun getImageExtension(index: Int) = exts[index]

        override fun savePage(index: Int, file: Path): Boolean = runCatching {
            val ext = exts[index] ?: return@runCatching false
            val path = DocumentExtractCache.pagePath(cacheKey, index, ext)
            File(path.toString()).copyTo(File(file.toString()), overwrite = true)
            true
        }.getOrDefault(false)

        override fun openSource(index: Int): ImageSource {
            // Index already verified complete — construct path, no open-time File.stat.
            val ext = exts[index] ?: "bin"
            val path = DocumentExtractCache.pagePath(cacheKey, index, ext)
            return object : PathSource {
                override val source: Path = path
                override val type: String = ext
                override fun close() = Unit
            }
        }

        override fun prefetchPages(pages: List<Int>, bounds: IntRange) = Unit

        override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
            notifySourceReady(index, orgImg)
        }
    }
}
