package com.hippo.ehviewer.gallery

import arrow.autoCloseScope
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.byteBufferSource
import com.hippo.ehviewer.image.hdr.HdrConvertCache
import com.hippo.ehviewer.image.hdr.isRawStillExtension
import com.hippo.ehviewer.image.hdr.readEmbeddedRawJpeg
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.isSmbReadFailure
import com.hippo.ehviewer.smb.retrySmbPage
import com.hippo.ehviewer.util.FileUtils
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import moe.tarsin.kt.install
import okio.Path

/**
 * SMB folder reader with seek-friendly downloads:
 * - Host pool multiplexes ops ([SmbGateway.maxConcurrentOpsPerHost] ≈ sessions × ops/session).
 * - Every download slot takes the next page from the viewport in demand order.
 *   The head waits on one reserved slot; the rest fill the following pages and
 *   do not jump ahead. Lane caps still apply (RAM / lib-HDR / pool).
 * - Cache-off keeps compressed bytes on the heap: the window is the reserved
 *   slot plus [RAM_PREFETCH_PERMITS] — browse-thumb width, not the full pool.
 * - Per-file mutex in [SmbCache] joins overlapping downloads (small jump / prefetch race).
 * - Large jumps cancel far-away prefetch jobs so they stop holding pool op slots.
 * - UI waiters ([onReady] / notifySourceReady) are registered on a list so cancel/join
 *   races never leave a page spinning forever (manual refresh worked because it
 *   forced a clean onRequest).
 */
suspend inline fun <T> useSmbFolderPageLoader(
    source: SmbSourceEntity,
    remoteDir: String,
    imageFileNames: List<String>,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    crossinline block: suspend (PageLoader) -> T,
) = autoCloseScope {
    coroutineScope {
        check(imageFileNames.isNotEmpty()) { "No images in SMB folder" }
        val password = SmbPasswordStore.get(source.id)
        val size = imageFileNames.size
        // History/library opens may have no live listing, or only name-only photo-grid rows.
        val originalImageMetadata = try {
            FolderGalleryIndex.loadSmbDirectFileMetadata(source.id, SmbGateway.sourceConfigKey(source), remoteDir)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
        val maxOps = SmbGateway.maxConcurrentOpsPerHost().coerceAtLeast(1)
        // One reserved slot for the next page; the rest of the pool continues in order.
        val serialPrefetchSlots = Semaphore(1)
        val prefetchPermitCount = (maxOps - 1).coerceAtLeast(0)
        val prefetchSlots = if (prefetchPermitCount == 0) {
            serialPrefetchSlots
        } else {
            Semaphore(prefetchPermitCount)
        }
        // Cache-off: bounded extra copies so decode-ahead does not serialize on the
        // reserved slot and does not open the full pool onto the Java heap.
        val ramPrefetchSlots = Semaphore(RAM_PREFETCH_PERMITS)
        // B1 convert mode: cap concurrent lib downloads (full convert is serial in
        // HdrConvertCache.fullConvertSlots). Direct-Bitmap uses normal prefetchSlots.
        val libHdrPrefetchSlots = Semaphore(LIB_HDR_PREFETCH_PERMITS)
        // In-flight downloads by page index — join small-jump overlap, cancel large jumps.
        val downloadJobs = KeyedJobRegistry<Int>()
        val closed = AtomicBoolean(false)

        /** UI/decode callbacks waiting for [index] to land in [SmbCache]. */
        val readyWaiters = ConcurrentHashMap<Int, CopyOnWriteArrayList<() -> Unit>>()
        val ramPages = ConcurrentHashMap<Int, ByteArray>()

        /** Cache-off RAW pages whose RAM bytes are the embedded JPEG, not the sensor file. */
        val ramJpegPages = ConcurrentHashMap.newKeySet<Int>()
        val loader = install(
            object : PageLoader(this, info, startPage.coerceIn(0, size - 1), size) {
                override val title by lazy {
                    info?.title
                        ?: remoteDir.substringAfterLast('/').substringAfterLast('\\')
                            .ifEmpty { source.displayName }
                }

                override fun getImageExtension(index: Int): String? {
                    if (ramJpegPages.contains(index)) return "jpg"
                    return FileUtils.getExtensionFromFilename(imageFileNames[index])
                }

                override fun getOriginalImageFileName(index: Int) = imageFileNames[index]

                override fun getOriginalImageDate(index: Int): Long? = BrowseSession.getSmbListing(source.id, remoteDir)
                    ?.filterIsInstance<BrowseEntryRemote.RegularFile>()
                    ?.firstOrNull { it.fileName == imageFileNames[index] }?.lastModifiedMs?.takeIf { it > 0 }
                    ?: originalImageMetadata[imageFileNames[index]]?.lastModifiedMs?.takeIf { it > 0 }

                override fun getOriginalImageSize(index: Int): Long? = BrowseSession.getSmbListing(source.id, remoteDir)
                    ?.filterIsInstance<BrowseEntryRemote.RegularFile>()
                    ?.firstOrNull { it.fileName == imageFileNames[index] }?.size?.takeIf { it > 0 }
                    ?: originalImageMetadata[imageFileNames[index]]?.size?.takeIf { it > 0 }

                private fun relativeFile(index: Int): String = imageFileNames[index].let { name ->
                    if (remoteDir.isEmpty()) name else "$remoteDir/$name"
                }

                // Called only on IO/decode threads; avoid loading existing ZIP cache files into RAM.
                private fun cachedZipMember(index: Int): Path? {
                    val (zip, member) = ZipAsDirListing.zipMemberPath(relativeFile(index)) ?: return null
                    return ZipMemberCover.cachedPath("smb:${source.id}:$zip", member)
                }

                override fun originalFile(index: Int): ReaderOriginalFile = ReaderOriginalFile.Smb(
                    source.id,
                    relativeFile(index),
                    readerOriginalRamHit(ramPages[index], ramJpegPages.contains(index), imageFileNames[index]),
                )

                override fun savePage(index: Int, file: Path): Boolean = runCatching {
                    ramPages[index]?.let {
                        java.io.File(file.toString()).writeBytes(it)
                        return@runCatching true
                    }
                    val primary = SmbCache.cachePath(source.id, remoteDir, imageFileNames[index])
                    val resolved = SmbCache.resolveReaderPath(primary)
                    val cached = if (SmbCache.isCachedOnDisk(resolved)) resolved else cachedZipMember(index) ?: resolved
                    check(SmbCache.isCachedOnDisk(cached)) { "Not cached" }
                    cached sendTo file
                    true
                }.getOrDefault(false)

                override fun openSource(index: Int): ImageSource {
                    ramPages[index]?.let { bytes ->
                        return byteBufferSource(ByteBuffer.wrap(bytes)) {}
                    }
                    val name = imageFileNames[index]
                    val primary = SmbCache.cachePath(source.id, remoteDir, name)
                    val resolved = SmbCache.resolveReaderPath(primary)
                    val path = if (SmbCache.isCachedOnDisk(resolved)) resolved else cachedZipMember(index) ?: resolved
                    // Always re-probe disk: knownPresent can outlive LRU eviction of cover pages.
                    check(SmbCache.isCachedOnDisk(path)) { "SMB page $index not downloaded" }
                    return object : PathSource {
                        override val source = path

                        // Converted Ultra HDR is JPEG; original name may be .jxr
                        override val type by lazy {
                            FileUtils.getExtensionFromFilename(path.name)
                                ?: FileUtils.getExtensionFromFilename(name)
                                ?: "jpg"
                        }

                        override fun close() = Unit
                    }
                }

                override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
                    val cacheOff = Settings.disableReaderNetworkCache.value
                    if (cacheOff && !Settings.readerAllowNetworkCacheRaw.value) return
                    pages.forEach { index ->
                        if (cacheOff && !RawNetworkPageCache.wantsDisk(imageFileNames[index])) return@forEach
                        ensureDownload(index)
                    }
                }

                override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
                    ensureDownload(index) {
                        notifySourceReady(index, orgImg)
                    }
                }

                override fun onNavigation(demand: ReaderDemand) {
                    // Reprioritize once per viewport update, not once for every decode-ahead page.
                    cancelStaleDownloads(demand.sourcePages, demand.decodedPages)
                }

                override fun onForeground() {
                    downloadJobs.cancelAll()
                    super.onForeground()
                    if (!SmbGateway.isSourceConnected(source)) {
                        scope.launch(Dispatchers.IO) {
                            SmbGateway.refreshConnectionSignal(source, password)
                        }
                    }
                }

                override fun close() {
                    closed.set(true)
                    readyWaiters.clear()
                    ramPages.clear()
                    ramJpegPages.clear()
                    downloadJobs.cancelAll()
                    super.close()
                }

                /** Restrict prefetch only when download will RAM→UHDR convert. */
                private fun isLibHdrCandidate(name: String): Boolean = HdrConvertCache.usesNetworkLibConvert(name)

                private fun cancelStaleDownloads(sourcePages: Set<Int>, decodedPages: Set<Int>) {
                    // A waiter represents decode demand. Drop it before cancelling so the
                    // cancellation handler cannot resurrect an obsolete interactive transfer.
                    readyWaiters.forEach { idx, _ -> if (idx !in decodedPages) readyWaiters.remove(idx) }
                    ramPages.keys.toList().forEach { idx ->
                        if (idx !in decodedPages) {
                            ramPages.remove(idx)
                            ramJpegPages.remove(idx)
                            clearSourceReady(idx)
                        }
                    }
                    // ConcurrentHashMap.forEach (BiConsumer) — never entries/keys iterator.
                    // Android EntryIterator.next can throw NoSuchElementException under concurrent
                    // put/remove; dual-page fires two onRequest close together.
                    downloadJobs.cancelOutside(sourcePages)
                }

                override fun convertDestPath(index: Int): Path = SmbCache.cachePath(source.id, remoteDir, imageFileNames[index])

                override fun releaseRamPage(index: Int) {
                    ramPages.remove(index)
                    ramJpegPages.remove(index)
                    // Still on screen: decode may have persisted a file and the page stays
                    // in the ordered window. Clearing here would pin rank 0 with no job.
                    if (!isDecodedDemand(index)) clearSourceReady(index)
                }

                private fun addReadyWaiter(index: Int, onReady: () -> Unit) {
                    readyWaiters.getOrPut(index) { CopyOnWriteArrayList() }.add(onReady)
                }

                private fun takeReadyWaiters(index: Int): List<() -> Unit> = readyWaiters.remove(index)?.toList().orEmpty()

                private fun dispatchReady(index: Int) {
                    markSourceReady(index)
                    takeReadyWaiters(index).forEach { runCatching { it() } }
                }

                /**
                 * Start or join a download for [index].
                 * - Small jump / same page: reuses the existing job; [onReady] is queued.
                 * - Slot is chosen at copy time via [withFolderNetworkPermit] (next pages in
                 *   demand order, capped by cache-off RAM / lib-HDR / pool width).
                 * - Always completes waiters: success → notifySourceReady; fail/cancel with waiters
                 *   → retry once or [notifyPageFailed] (never silent forever-spinner).
                 */
                private fun ensureDownload(
                    index: Int,
                    onReady: (() -> Unit)? = null,
                ) {
                    if (closed.get() || index !in 0 until size) return
                    val name = imageFileNames[index]
                    val cache = SmbCache.cachePath(source.id, remoteDir, name)
                    val skipDisk = Settings.disableReaderNetworkCache.value && !RawNetworkPageCache.wantsDisk(name)
                    // Never probe disk here — onRequest/retryPage run on main (lifecycle
                    // ON_RESUME). Memory-only skip for prefetch when known present.
                    if (onReady == null && !skipDisk && SmbCache.isPageCached(cache)) {
                        markSourceReady(index)
                        return
                    }
                    if (onReady == null && skipDisk && ramPages.containsKey(index)) {
                        markSourceReady(index)
                        return
                    }
                    if (onReady != null) {
                        addReadyWaiter(index, onReady)
                    }
                    val existing = downloadJobs.owner(index)
                    if (existing != null && !existing.isCompleted) {
                        // Waiters already registered; in-flight job will dispatch or retry.
                        return
                    }
                    val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        try {
                            val skipDisk = Settings.disableReaderNetworkCache.value && !RawNetworkPageCache.wantsDisk(name)
                            if (skipDisk && ramPages.containsKey(index)) {
                                dispatchReady(index)
                                return@launch
                            }
                            // Authoritative disk check on IO (StrictMode + LRU correctness).
                            // Skip mtime touch when not writing cache.
                            if (!skipDisk && SmbCache.isPageCachedOnDisk(cache)) {
                                RawNetworkPageCache.note(name, cache)
                                dispatchReady(index)
                                return@launch
                            }
                            if (skipDisk && SmbCache.isPageCachedOnDisk(cache)) {
                                dispatchReady(index)
                                return@launch
                            }
                            // 1.12.4 still copied this page on a free slot: sourceReady made
                            // it not the serial head. The ordered window instead returns
                            // NOT_IN_ORDER and polls forever once cache-off has dropped the RAM.
                            clearSourceReady(index)
                            val nameForSlot = imageFileNames[index]
                            withFolderNetworkPermit(
                                rank = { prefetchRank(index) },
                                cacheOff = skipDisk,
                                libHdr = isLibHdrCandidate(nameForSlot),
                                serialSlots = serialPrefetchSlots,
                                ramPrefetchSlots = ramPrefetchSlots,
                                libHdrPrefetchSlots = libHdrPrefetchSlots,
                                prefetchSlots = prefetchSlots,
                                prefetchPermitCount = prefetchPermitCount,
                            ) {
                                retrySmbPage {
                                    if (skipDisk) downloadToRam(index) else downloadToCache(index)
                                }
                            }
                            val ready = if (skipDisk) {
                                ramPages.containsKey(index) || SmbCache.isPageCachedOnDisk(cache) || cachedZipMember(index) != null
                            } else {
                                SmbCache.isPageCachedOnDisk(cache)
                            }
                            if (ready) {
                                dispatchReady(index)
                            } else {
                                val waiters = takeReadyWaiters(index)
                                if (waiters.isNotEmpty()) {
                                    notifyPageFailed(index, "Download incomplete")
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            // Lost putIfAbsent must not steal waiters from the in-flight owner.
                            // Do not restart after reader close — close() runs while the VM
                            // scope is still alive (exit animation / sibling hop).
                            val runningJob = coroutineContext[Job]
                            val owns = downloadJobs.owns(index, runningJob)
                            if (retryFolderDownloadAfterCancel(closed.get(), scope.isActive, owns)) {
                                val waiters = takeReadyWaiters(index)
                                if (waiters.isNotEmpty()) {
                                    waiters.forEach { addReadyWaiter(index, it) }
                                    // Release the cancelled owner before registering its retry.
                                    downloadJobs.release(index, runningJob)
                                    ensureDownload(index)
                                }
                            }
                            throw e
                        } catch (e: Throwable) {
                            // Never rethrow: a failed child would cancel the whole reader scope.
                            if (downloadJobs.owns(index, coroutineContext[Job])) {
                                val waiters = takeReadyWaiters(index)
                                if (waiters.isNotEmpty()) {
                                    notifyPageFailed(index, e.message)
                                }
                            }
                        } finally {
                            // Only remove *this* job — a replacement may already be registered.
                            downloadJobs.release(index, coroutineContext[Job])
                        }
                    }
                    val ownsSlot = downloadJobs.register(index, job)
                    if (ownsSlot) {
                        job.start()
                    } else {
                        // Lost the race — keep the owner; waiters are already registered.
                        job.cancel()
                    }
                }

                private suspend fun downloadToRam(index: Int) {
                    if (ramPages.containsKey(index)) return
                    val name = imageFileNames[index]
                    val cache = SmbCache.cachePath(source.id, remoteDir, name)
                    if (SmbCache.isPageCachedOnDisk(cache)) return
                    if (cachedZipMember(index) != null) return
                    val rel = relativeFile(index)
                    ZipAsDirListing.zipMemberPath(rel)?.let { (zipRel, member) ->
                        val bytes = ZipMemberCover.extractBytes(
                            "smb:${source.id}:$zipRel",
                            member,
                        ) {
                            SmbArchiveByteSource(
                                source,
                                password,
                                zipRel,
                                pipeline = false,
                                yieldable = false,
                            )
                        } ?: error("Cannot extract ZIP member $member from $zipRel")
                        if (isDecodedDemand(index)) ramPages[index] = bytes
                        return
                    }
                    // RAW images on needs the sensor bytes. Off uses the embedded JPEG only.
                    if (!Settings.readerCameraRaw.value &&
                        isRawStillExtension(FileUtils.getExtensionFromFilename(name))
                    ) {
                        val jpeg = try {
                            SmbGateway.withFileRangeRead(source, password, rel) { size, readAt ->
                                readEmbeddedRawJpeg(size, readAt)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (error: Throwable) {
                            if (isSmbReadFailure(error)) throw error
                            null
                        }
                        if (jpeg != null && isDecodedDemand(index)) {
                            ramPages[index] = jpeg
                            ramJpegPages.add(index)
                        }
                        return
                    }
                    val sink = RamByteSink()
                    SmbGateway.downloadFile(source, password, rel, sink)
                    val bytes = sink.take()
                    if (isDecodedDemand(index)) ramPages[index] = bytes
                }

                private suspend fun downloadToCache(index: Int) {
                    val name = imageFileNames[index]
                    val cache = SmbCache.cachePath(source.id, remoteDir, name)
                    if (SmbCache.isPageCachedOnDisk(cache)) {
                        RawNetworkPageCache.note(name, cache)
                        return
                    }
                    val rel = relativeFile(index)
                    // Per-path mutex: two connections never write the same cache file.
                    SmbCache.downloadIfNeeded(cache, originalFileName = name) { out ->
                        SmbGateway.downloadFile(source, password, rel, out)
                    }
                    RawNetworkPageCache.note(name, cache)
                }
            },
        )
        block(loader)
    }
}
