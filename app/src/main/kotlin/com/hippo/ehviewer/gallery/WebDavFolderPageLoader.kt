package com.hippo.ehviewer.gallery

import arrow.autoCloseScope
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistWebDavBridge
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
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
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
 * WebDAV folder reader — same waiter/prefetch shape as SMB, without TCP pool.
 * HTTP client multiplexes; download fan-out is capped inside [WebDavClient].
 * Every download slot takes the next page from the viewport in demand order.
 * The head waits on one reserved slot; the rest fill the following pages.
 * Cache-off width is that slot plus [RAM_PREFETCH_PERMITS].
 * Convert-mode lib-HDR/avif: cache-on prefetch capped at 2 (B1). Direct-Bitmap
 * uses the normal prefetch slots.
 */
suspend inline fun <T> useWebDavFolderPageLoader(
    source: WebDavSourceEntity,
    remoteDir: String,
    imageFileNames: List<String>,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    crossinline block: suspend (PageLoader) -> T,
) = autoCloseScope {
    coroutineScope {
        check(imageFileNames.isNotEmpty()) { "No images in WebDAV folder" }
        val password = WebDavPasswordStore.get(source.id)
        val isCloudSource = AlistWebDavBridge.isAlistSource(source)
        val size = imageFileNames.size
        // History/library opens may have no live listing, or only name-only photo-grid rows.
        val originalImageMetadata = try {
            FolderGalleryIndex.loadWebDavDirectFileMetadata(source.id, WebDavGateway.sourceConfigKey(source), remoteDir)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyMap()
        }
        val serialPrefetchSlots = Semaphore(1)
        val prefetchPermitCount = 3
        val prefetchSlots = Semaphore(prefetchPermitCount)
        val ramPrefetchSlots = Semaphore(RAM_PREFETCH_PERMITS)
        // Cap concurrent lib downloads; full UHDR convert is serial in HdrConvertCache.
        val libHdrPrefetchSlots = Semaphore(LIB_HDR_PREFETCH_PERMITS)
        val downloadJobs = KeyedJobRegistry<Int>()
        val closed = AtomicBoolean(false)
        val readyWaiters = ConcurrentHashMap<Int, CopyOnWriteArrayList<() -> Unit>>()
        val ramPages = ConcurrentHashMap<Int, ByteArray>()

        /** Cache-off RAW pages whose RAM bytes are the embedded JPEG, not the sensor file. */
        val ramJpegPages = ConcurrentHashMap.newKeySet<Int>()

        val loader = install(
            object : PageLoader(this, info, startPage.coerceIn(0, size - 1), size) {
                private fun cacheOff() = Settings.isReaderNetworkCacheDisabled(isCloudSource)

                override val title by lazy {
                    info?.title
                        ?: remoteDir.substringAfterLast('/').ifEmpty { source.displayName }
                }

                override fun getImageExtension(index: Int): String? {
                    if (ramJpegPages.contains(index)) return "jpg"
                    return FileUtils.getExtensionFromFilename(imageFileNames[index])
                }

                override fun getOriginalImageFileName(index: Int) = imageFileNames[index]

                override fun getOriginalImageDate(index: Int): Long? = BrowseSession.getWebDavListing(source.id, remoteDir)
                    ?.filterIsInstance<BrowseEntryRemote.RegularFile>()
                    ?.firstOrNull { it.fileName == imageFileNames[index] }?.lastModifiedMs?.takeIf { it > 0 }
                    ?: originalImageMetadata[imageFileNames[index]]?.lastModifiedMs?.takeIf { it > 0 }

                override fun getOriginalImageSize(index: Int): Long? = BrowseSession.getWebDavListing(source.id, remoteDir)
                    ?.filterIsInstance<BrowseEntryRemote.RegularFile>()
                    ?.firstOrNull { it.fileName == imageFileNames[index] }?.size?.takeIf { it > 0 }
                    ?: originalImageMetadata[imageFileNames[index]]?.size?.takeIf { it > 0 }

                private fun relativeFile(index: Int): String = imageFileNames[index].let { name ->
                    if (remoteDir.isEmpty()) name else "$remoteDir/$name"
                }

                // Called only on IO/decode threads; reuse existing ZIP cache paths directly.
                private fun cachedZipMember(index: Int): Path? {
                    val (zip, member) = ZipAsDirListing.zipMemberPath(relativeFile(index)) ?: return null
                    return ZipMemberCover.cachedPath("webdav:${source.id}:$zip", member)
                }

                override fun originalFile(index: Int): ReaderOriginalFile = ReaderOriginalFile.WebDav(
                    source.id,
                    relativeFile(index),
                    readerOriginalRamHit(ramPages[index], ramJpegPages.contains(index), imageFileNames[index]),
                )

                override fun savePage(index: Int, file: Path): Boolean = runCatching {
                    ramPages[index]?.let {
                        java.io.File(file.toString()).writeBytes(it)
                        return@runCatching true
                    }
                    val primary = WebDavCache.cachePath(source.id, remoteDir, imageFileNames[index])
                    val resolved = WebDavCache.resolveReaderPath(primary)
                    val cached = if (WebDavCache.isCachedOnDisk(resolved)) resolved else cachedZipMember(index) ?: resolved
                    check(WebDavCache.isCachedOnDisk(cached)) { "Not cached" }
                    cached sendTo file
                    true
                }.getOrDefault(false)

                override fun openSource(index: Int): ImageSource {
                    ramPages[index]?.let { bytes ->
                        return byteBufferSource(ByteBuffer.wrap(bytes)) {}
                    }
                    val name = imageFileNames[index]
                    val primary = WebDavCache.cachePath(source.id, remoteDir, name)
                    val resolved = WebDavCache.resolveReaderPath(primary)
                    val path = if (WebDavCache.isCachedOnDisk(resolved)) resolved else cachedZipMember(index) ?: resolved
                    check(WebDavCache.isCachedOnDisk(path)) { "WebDAV page $index not downloaded" }
                    return object : PathSource {
                        override val source = path
                        override val type by lazy {
                            FileUtils.getExtensionFromFilename(path.name)
                                ?: FileUtils.getExtensionFromFilename(name)
                                ?: "jpg"
                        }

                        override fun close() = Unit
                    }
                }

                override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
                    val cacheOff = cacheOff()
                    if (cacheOff && !Settings.readerAllowNetworkCacheRaw.value) return
                    pages.forEach { index ->
                        if (cacheOff && !RawNetworkPageCache.wantsDisk(imageFileNames[index], cacheOff)) return@forEach
                        ensureDownload(index)
                    }
                }

                override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) {
                    ensureDownload(index) {
                        notifySourceReady(index, orgImg)
                    }
                }

                override fun onNavigation(demand: ReaderDemand) {
                    cancelStaleDownloads(demand.sourcePages, demand.decodedPages)
                }

                override fun onForeground() {
                    downloadJobs.cancelAll()
                    super.onForeground()
                }

                override fun close() {
                    closed.set(true)
                    readyWaiters.clear()
                    ramPages.clear()
                    ramJpegPages.clear()
                    downloadJobs.cancelAll()
                    super.close()
                }

                private fun isLibHdrCandidate(name: String): Boolean = HdrConvertCache.usesNetworkLibConvert(name)

                private fun cancelStaleDownloads(sourcePages: Set<Int>, decodedPages: Set<Int>) {
                    readyWaiters.forEach { idx, _ -> if (idx !in decodedPages) readyWaiters.remove(idx) }
                    ramPages.keys.toList().forEach { idx ->
                        if (idx !in decodedPages) {
                            ramPages.remove(idx)
                            ramJpegPages.remove(idx)
                            clearSourceReady(idx)
                        }
                    }
                    downloadJobs.cancelOutside(sourcePages)
                }

                override fun convertDestPath(index: Int): Path = WebDavCache.cachePath(source.id, remoteDir, imageFileNames[index])

                override fun releaseRamPage(index: Int) {
                    ramPages.remove(index)
                    ramJpegPages.remove(index)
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

                private fun ensureDownload(
                    index: Int,
                    onReady: (() -> Unit)? = null,
                ) {
                    if (closed.get() || index !in 0 until size) return
                    val name = imageFileNames[index]
                    val cache = WebDavCache.cachePath(source.id, remoteDir, name)
                    val skipDisk = cacheOff() && !RawNetworkPageCache.wantsDisk(name, cacheDisabled = true)
                    // Never probe disk here — onRequest/retryPage run on main (lifecycle).
                    if (onReady == null && !skipDisk && WebDavCache.isPageCached(cache)) {
                        markSourceReady(index)
                        return
                    }
                    if (onReady == null && skipDisk && ramPages.containsKey(index)) {
                        markSourceReady(index)
                        return
                    }
                    if (onReady != null) addReadyWaiter(index, onReady)

                    val existing = downloadJobs.owner(index)
                    if (existing != null && !existing.isCompleted) return

                    val job = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        try {
                            val skipDisk = cacheOff() && !RawNetworkPageCache.wantsDisk(name, cacheDisabled = true)
                            if (skipDisk && ramPages.containsKey(index)) {
                                dispatchReady(index)
                                return@launch
                            }
                            // Authoritative disk check on IO (StrictMode + LRU correctness).
                            if (!skipDisk && WebDavCache.isPageCachedOnDisk(cache)) {
                                RawNetworkPageCache.note(name, cache, cacheOff())
                                dispatchReady(index)
                                return@launch
                            }
                            if (skipDisk && WebDavCache.isPageCachedOnDisk(cache)) {
                                dispatchReady(index)
                                return@launch
                            }
                            // Bytes are missing. sourceReady would park this job outside the
                            // ordered window; 1.12.4 still ran it on a free slot.
                            clearSourceReady(index)
                            withFolderNetworkPermit(
                                rank = { prefetchRank(index) },
                                cacheOff = skipDisk,
                                libHdr = isLibHdrCandidate(name),
                                serialSlots = serialPrefetchSlots,
                                ramPrefetchSlots = ramPrefetchSlots,
                                libHdrPrefetchSlots = libHdrPrefetchSlots,
                                prefetchSlots = prefetchSlots,
                                prefetchPermitCount = prefetchPermitCount,
                            ) {
                                if (skipDisk) {
                                    if (ramPages.containsKey(index) || WebDavCache.isPageCachedOnDisk(cache) || cachedZipMember(index) != null) {
                                        dispatchReady(index)
                                        return@withFolderNetworkPermit
                                    }
                                    downloadToRam(index)
                                    if (ramPages.containsKey(index) || WebDavCache.isPageCachedOnDisk(cache) || cachedZipMember(index) != null) {
                                        dispatchReady(index)
                                    } else if (readyWaiters.containsKey(index)) {
                                        notifyPageFailed(index, "WebDAV download incomplete")
                                        takeReadyWaiters(index)
                                    }
                                } else {
                                    if (WebDavCache.isPageCachedOnDisk(cache)) {
                                        RawNetworkPageCache.note(name, cache, cacheOff())
                                        dispatchReady(index)
                                        return@withFolderNetworkPermit
                                    }
                                    val remote = relativeFile(index)
                                    WebDavCache.downloadIfNeeded(cache, originalFileName = name) { out ->
                                        WebDavClient.downloadFile(source, password, remote, out)
                                    }
                                    RawNetworkPageCache.note(name, cache, cacheOff())
                                    if (WebDavCache.isPageCachedOnDisk(cache)) {
                                        dispatchReady(index)
                                    } else if (readyWaiters.containsKey(index)) {
                                        notifyPageFailed(index, "WebDAV download incomplete")
                                        takeReadyWaiters(index)
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            val runningJob = coroutineContext[Job]
                            val owns = downloadJobs.owns(index, runningJob)
                            if (retryFolderDownloadAfterCancel(closed.get(), scope.isActive, owns)) {
                                val waiters = takeReadyWaiters(index)
                                if (waiters.isNotEmpty()) {
                                    waiters.forEach { addReadyWaiter(index, it) }
                                    downloadJobs.release(index, runningJob)
                                    ensureDownload(index)
                                }
                            }
                            throw e
                        } catch (e: Throwable) {
                            if (downloadJobs.owns(index, coroutineContext[Job])) {
                                val waiters = takeReadyWaiters(index)
                                if (waiters.isNotEmpty()) {
                                    notifyPageFailed(index, e.message)
                                }
                            }
                        } finally {
                            downloadJobs.release(index, coroutineContext[Job])
                        }
                    }
                    val ownsSlot = downloadJobs.register(index, job)
                    if (ownsSlot) job.start() else job.cancel()
                }

                private suspend fun downloadToRam(index: Int) {
                    if (ramPages.containsKey(index)) return
                    val name = imageFileNames[index]
                    val cache = WebDavCache.cachePath(source.id, remoteDir, name)
                    if (WebDavCache.isPageCachedOnDisk(cache)) return
                    if (cachedZipMember(index) != null) return
                    val remote = relativeFile(index)
                    ZipAsDirListing.zipMemberPath(remote)?.let { (zipRel, member) ->
                        val bytes = ZipMemberCover.extractBytes(
                            "webdav:${source.id}:$zipRel",
                            member,
                        ) {
                            WebDavArchiveByteSource(source, password, zipRel, pipeline = false)
                        } ?: error("Cannot extract ZIP member $member from $zipRel")
                        if (isDecodedDemand(index)) ramPages[index] = bytes
                        return
                    }
                    // RAW images on needs the sensor bytes. Off uses the embedded JPEG only.
                    if (!Settings.readerCameraRaw.value &&
                        isRawStillExtension(FileUtils.getExtensionFromFilename(name))
                    ) {
                        val jpeg = try {
                            val size = WebDavClient.fileSizeOrNull(source, password, remote)
                            if (size == null) {
                                null
                            } else {
                                readEmbeddedRawJpeg(size) { off, len ->
                                    val buf = ByteArray(len)
                                    val n = WebDavClient.readRange(
                                        source,
                                        password,
                                        remote,
                                        off,
                                        buf,
                                        0,
                                        len,
                                    )
                                    when {
                                        n <= 0 -> null
                                        n == len -> buf
                                        else -> buf.copyOf(n)
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            null
                        }
                        if (jpeg != null && isDecodedDemand(index)) {
                            ramPages[index] = jpeg
                            ramJpegPages.add(index)
                        }
                        return
                    }
                    val sink = RamByteSink(expectedSize = ramSinkExpectedSize(getOriginalImageSize(index)))
                    WebDavClient.downloadFile(source, password, remote, sink)
                    val bytes = sink.take()
                    if (isDecodedDemand(index)) ramPages[index] = bytes
                }
            },
        )
        block(loader)
    }
}
