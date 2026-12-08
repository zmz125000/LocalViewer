package com.hippo.ehviewer.library

import android.os.Looper
import android.os.ParcelFileDescriptor
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.hdr.HdrConvertCache
import com.hippo.ehviewer.image.hdr.ThumbnailWorkGate
import com.hippo.ehviewer.jni.closeArchive
import com.hippo.ehviewer.jni.extractToByteBuffer
import com.hippo.ehviewer.jni.getArchiveEntryCount
import com.hippo.ehviewer.jni.getExtension
import com.hippo.ehviewer.jni.getStreamMemberLength
import com.hippo.ehviewer.jni.getStreamMemberMethod
import com.hippo.ehviewer.jni.getStreamMemberOffset
import com.hippo.ehviewer.jni.getStreamMemberUncSize
import com.hippo.ehviewer.jni.isArchiveScanLimited
import com.hippo.ehviewer.jni.isStreamIndexComplete
import com.hippo.ehviewer.jni.isStreamIndexFinishedEmpty
import com.hippo.ehviewer.jni.loadStreamIndex
import com.hippo.ehviewer.jni.needPassword
import com.hippo.ehviewer.jni.openArchiveStream
import com.hippo.ehviewer.jni.openSolidSequential
import com.hippo.ehviewer.jni.providePassword
import com.hippo.ehviewer.jni.releaseByteBuffer
import com.hippo.ehviewer.jni.solidCurrentExtension
import com.hippo.ehviewer.jni.solidExtractCurrentToFd
import com.hippo.ehviewer.jni.solidNextPlayable
import com.hippo.ehviewer.library.document.MobiText
import com.hippo.ehviewer.util.ArchivePasswordStore
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import splitties.init.appCtx

/**
 * Result of lazy archive cover extract.
 * [NoImages] means the archive was opened and has no playable pages — demote gallery tag / drop library row.
 * [Skip] is transient (busy, password, I/O, or scan-budget abort on a large archive) — keep the row.
 */
sealed interface CoverEnsureResult {
    data class Hit(val path: Path) : CoverEnsureResult
    data object NoImages : CoverEnsureResult
    data object Skip : CoverEnsureResult

    val pathOrNull: Path? get() = (this as? Hit)?.path
}

/**
 * First-page WebP thumbs for archive galleries (library + folder / network browse).
 * Long edge [THUMB_EDGE] matches SMB/WebDAV browse thumbs ([OriginDiskCache.THUMB_EDGE]).
 *
 * - Local ZIP/TAR: stream open via [PfdArchiveByteSource] (SAF-safe) + same paths as network
 * - Local/network ZIP: EOCD+CD (uncapped); seek index load/save via [ArchiveStreamPageCache]
 * - Local/network non-ZIP: scan budget ([LOCAL_NON_ZIP_SCAN_CAP] / [NETWORK_NON_ZIP_SCAN_CAP])
 * - Network RAR/7z: [ensureSolidStreamCover] (sequential first playable only)
 * - After solid reader: [writeCoverFromExtractedPage] from extract cache page 0
 *
 * Confirmed empty (whole CD / EOF / archive fully inside budget) → [CoverEnsureResult.NoImages]
 * (callers mark [EmptyArchiveRegistry] / [LocalLibrary.hideEmptyArchive]).
 *
 * Thumbs share the fixed [OriginDiskCache.THUMB_BUDGET_BYTES] pool (not origin settings).
 */
object ArchiveCoverCache {
    /** Align with [OriginDiskCache.THUMB_EDGE] / SMB/WebDAV browse thumbs. */
    const val THUMB_EDGE = OriginDiskCache.THUMB_EDGE

    /**
     * Network TAR / solid / libarchive-fallback cover scan budget.
     * ZIP EOCD+CD is never budgeted (always small vs archive body).
     */
    const val NETWORK_NON_ZIP_SCAN_CAP = 30L * 1024L * 1024L

    /** Local non-ZIP cover scan budget (mmap-free stream path). */
    const val LOCAL_NON_ZIP_SCAN_CAP = 100L * 1024L * 1024L

    private const val THUMB_WEBP_QUALITY = OriginDiskCache.THUMB_QUALITY
    private const val FORMAT_VERSION = 2

    /** One comic page read for a MOBI/AZW3 cover. Larger records stay a placeholder. */
    private const val MAX_MOBI_COVER_BYTES = 32 * 1024 * 1024

    private val extractSlots = ThumbnailWorkGate(Settings.archiveExtractSlots, maxSlots = 5)

    // Native libarchive has one global parser. Queue cover users before the
    // extraction gate so they neither drop each other on tryWithArchive
    // nor occupy extraction capacity while waiting for that parser.
    private val nativeExtractMutex = Mutex()

    /**
     * Browse folder identity. [onBrowseFolderChanged] cancels cover jobs from the previous
     * folder so a RAR/7z page-0 extract (extraction gate + [ArchiveAccess]) cannot block the
     * next folder's archives — same idea as [VideoThumbnail.onBrowseFolderChanged].
     */
    private val browseFolderKey = AtomicReference<String?>(null)
    private val browseGeneration = AtomicLong(0L)
    private val extractJobs = ConcurrentHashMap<Job, Long>()

    /**
     * Call when the visible browse folder changes (SMB/WebDAV/local path).
     * Cancels stale cover extracts and aborts native/network work immediately.
     */
    fun onBrowseFolderChanged(folderKey: String) {
        val prev = browseFolderKey.getAndSet(folderKey)
        if (prev == null || prev == folderKey) return
        val gen = browseGeneration.incrementAndGet()
        val stale = ArrayList<Job>()
        extractJobs.forEach { job, jobGen -> if (jobGen < gen) stale += job }
        stale.forEach { it.cancel(CancellationException("archive cover $prev → $folderKey")) }
        ArchiveAccess.abortInFlightCover()
    }

    /**
     * Screen dispose / empty stack. Only cancels if this screen still owns the extract
     * generation — otherwise Library `onDispose` would wipe a folder we just entered.
     */
    fun onBrowseFolderLeft(ownerPrefix: String) {
        val current = browseFolderKey.get() ?: return
        if (current.startsWith(ownerPrefix)) {
            onBrowseFolderChanged("")
        }
    }

    /**
     * Dispose of the screen that published [folderKey]. A side-panel switch may already
     * have published the next window's key; do not clear that one.
     */
    fun onBrowseFolderLeftIfCurrent(folderKey: String) {
        val current = browseFolderKey.get() ?: return
        if (folderKey.isNotEmpty() && current == folderKey) {
            onBrowseFolderChanged("")
        }
    }

    /**
     * Independently limited cover extract. Folder change cancels waiters and holders so the
     * next listing is not stuck behind a leftover RAR/ZIP page-0.
     */
    private suspend fun <T> withCoverExtractSlot(nativeArchive: Boolean = false, block: suspend () -> T): T {
        val gen = browseGeneration.get()
        val job = currentCoroutineContext().job
        extractJobs[job] = gen
        try {
            currentCoroutineContext().ensureActive()
            if (browseGeneration.get() != gen) {
                throw CancellationException("archive cover folder changed")
            }
            val extract: suspend () -> T = {
                extractSlots.run {
                    currentCoroutineContext().ensureActive()
                    if (browseGeneration.get() != gen) {
                        throw CancellationException("archive cover folder changed")
                    }
                    block()
                }
            }
            return if (nativeArchive) nativeExtractMutex.withLock { extract() } else extract()
        } finally {
            extractJobs.remove(job, gen)
        }
    }

    /** Test hook: same slot + folder-generation cancel as live cover extract. */
    internal suspend fun runCoverExtractForTest(block: suspend () -> Unit) = withCoverExtractSlot(block = block)

    /**
     * JPEG/UHDR cover encode runs here — **not** as a child of [ArchiveAccess.withArchive].
     * Superseding a reader must not wait for ImageDecoder/libultrahdr to finish.
     */
    private val coverEncodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class FileEncodeWork(
        val archiveKey: String,
        var pageFile: Path,
        val callbacks: MutableList<suspend (Path?) -> Unit>,
    )

    private val fileEncodeLock = Any()
    private val fileEncodes = HashMap<String, FileEncodeWork>()

    /** Paths known present on disk — main-thread [isCached] must not touch the filesystem. */
    private val knownPresent = ConcurrentHashMap.newKeySet<String>()

    private val thumbRoot: Path by lazy(LazyThreadSafetyMode.PUBLICATION) {
        File(appCtx.applicationInfo.dataDir, "cache/archive_thumb").toOkioPath()
    }

    fun thumbPathFor(archivePath: String, mtimeMs: Long = 0L, sizeBytes: Long = 0L): Path {
        val key = "archthumb:v$FORMAT_VERSION:$archivePath:$mtimeMs:$sizeBytes@$THUMB_EDGE"
        return thumbRoot / OriginDiskCache.thumbFileName(sha256Hex(key))
    }

    /**
     * Remote stream cache keys (`smb:…`, `webdav:…`) and solid archives always use mtime/size 0
     * so browse [ensureStreamCover] and the reader share one thumb path.
     */
    private fun stableCoverHints(
        archiveKey: String,
        destHintMtime: Long,
        destHintSize: Long,
    ): Pair<Long, Long> {
        val base = archiveKey.substringAfterLast('/').substringAfterLast('\\').substringAfterLast(':')
        val solid = base.isNotEmpty() && isSolidArchiveFileName(base)
        val remote = isRemoteStreamArchiveKey(archiveKey)
        return if (solid || remote) 0L to 0L else destHintMtime to destHintSize
    }

    /** True for reader/browse keys that are not real local file paths with mtime/size. */
    fun isRemoteStreamArchiveKey(archiveKey: String): Boolean {
        // Reader cacheKey shapes: "smb:id:path", "webdav:id:path"
        return archiveKey.startsWith("smb:") || archiveKey.startsWith("webdav:")
    }

    /**
     * Final cover thumb destination for [archiveKey].
     * Solid + remote stream keys force mtime/size = 0 (shared browse/reader path).
     */
    fun resolveCoverDest(
        archiveKey: String,
        destHintMtime: Long = 0L,
        destHintSize: Long = 0L,
    ): Path {
        val (mtime, size) = stableCoverHints(archiveKey, destHintMtime, destHintSize)
        return thumbPathFor(archiveKey, mtime, size)
    }

    /**
     * True if the cover JPEG already exists — check **before** archive extract / heap copy.
     * Safe on IO threads (disk probe).
     */
    fun isCoverCached(
        archiveKey: String,
        destHintMtime: Long = 0L,
        destHintSize: Long = 0L,
    ): Boolean = existingCover(resolveCoverDest(archiveKey, destHintMtime, destHintSize)) != null

    /**
     * Encode from a page file already published by the reader. The worker is application-owned:
     * navigation can close the reader/archive session without waiting for thumbnail conversion.
     * Work is deduplicated by destination, but unrelated covers are never dropped.
     */
    fun scheduleEncodeFromExtractedPage(
        archiveKey: String,
        pageFile: Path,
        onDone: (suspend (Path?) -> Unit)? = null,
    ) {
        val dest = resolveCoverDest(archiveKey)
        val destKey = dest.toString()
        existingCover(dest)?.let { hit ->
            dispatchEncodeDone(onDone, hit)
            return
        }
        val start = synchronized(fileEncodeLock) {
            val existing = fileEncodes[destKey]
            if (existing != null) {
                existing.pageFile = pageFile
                if (onDone != null) existing.callbacks += onDone
                false
            } else {
                fileEncodes[destKey] = FileEncodeWork(
                    archiveKey = archiveKey,
                    pageFile = pageFile,
                    callbacks = if (onDone != null) mutableListOf(onDone) else mutableListOf(),
                )
                true
            }
        }
        if (!start) return
        coverEncodeScope.launch {
            val work = synchronized(fileEncodeLock) { fileEncodes[destKey] } ?: return@launch
            val path = writeCoverFromExtractedPage(work.archiveKey, work.pageFile)
            val callbacks = synchronized(fileEncodeLock) {
                fileEncodes.remove(destKey)?.callbacks?.toList().orEmpty()
            }
            callbacks.forEach { runEncodeDone(it, path) }
        }
    }

    private fun dispatchEncodeDone(done: (suspend (Path?) -> Unit)?, path: Path?) {
        if (done != null) coverEncodeScope.launch { runEncodeDone(done, path) }
    }

    private suspend fun runEncodeDone(done: (suspend (Path?) -> Unit)?, path: Path?) {
        if (done == null) return
        try {
            done(path)
        } catch (e: Throwable) {
            // Completion belongs to a caller lifecycle; it must never cancel the global worker.
            logcat("ArchiveCover", e)
        }
    }

    /**
     * Fast cache presence check (matches [com.hippo.ehviewer.smb.SmbCache.isCached]).
     * - **Main**: memory only — no [File] I/O / StrictMode.
     * - **Background**: probes disk and updates [knownPresent].
     */
    fun isCached(path: Path): Boolean {
        if (Looper.getMainLooper().isCurrentThread) {
            return knownPresent.contains(path.toString())
        }
        return isCachedOnDisk(path)
    }

    /** Authoritative disk probe — call from IO or accept StrictMode if on main. */
    fun isCachedOnDisk(path: Path): Boolean {
        val key = path.toString()
        val f = File(key)
        val ok = f.isFile && f.length() > 0L
        if (ok) knownPresent.add(key) else knownPresent.remove(key)
        return ok
    }

    /** WebP cover, else leftover JPEG of the same hash. */
    fun cachedCoverIfPresent(dest: Path): Path? = existingCover(dest)

    private fun existingCover(dest: Path): Path? {
        val hit = OriginDiskCache.existingThumb(dest) ?: return null
        markPresent(hit)
        return hit
    }

    fun markPresent(path: Path) {
        knownPresent.add(path.toString())
    }

    fun markAbsent(path: Path) {
        val key = path.toString()
        knownPresent.remove(key)
        val f = File(key)
        knownPresent.remove(f.absolutePath)
        knownPresent.remove(f.path)
    }

    /**
     * Whether a stored cover path is still openable.
     * Absolute filesystem paths (e.g. `…/cache/archive_thumb/…jpg`) are probed on disk
     * and [knownPresent] is updated. Non-absolute schemes (`content:`, `mediastore:`) are
     * trusted here — [com.hippo.ehviewer.coil.CoverPathFetcher] resolves them later.
     */
    fun isCoverPathReadable(path: String): Boolean {
        if (path.isBlank()) return false
        if (!path.startsWith('/')) return true
        return isCachedOnDisk(path.toPath())
    }

    /**
     * Ensure a small cover JPEG exists for a **local** [archivePath] (real file or SAF).
     *
     * Uses [Path.openFileDescriptor] + [PfdArchiveByteSource] so `content://` tree documents
     * work. ZIP reuses [ArchiveStreamPageCache] seek index (same as the stream reader).
     * Non-ZIP scans abort after [LOCAL_NON_ZIP_SCAN_CAP] unless the whole file is smaller.
     *
     * [CoverEnsureResult.NoImages] when the archive is confirmed empty — callers demote the
     * gallery tag ([EmptyArchiveRegistry]) and/or drop the library row ([LocalLibrary.hideEmptyArchive]).
     */
    suspend fun ensureCover(archivePath: Path): CoverEnsureResult = withIOContext {
        try {
            val name = archivePath.name
            if (isMobiContainerFileName(name)) {
                val key = archivePath.toString()
                return@withIOContext ensureMobiCover(key) {
                    val pfd = archivePath.openFileDescriptor("r")
                    val owned = ParcelFileDescriptor.dup(pfd.fileDescriptor)
                    pfd.close()
                    PfdArchiveByteSource(owned, ownsPfd = true)
                }
            }
            if (!isArchiveFileName(name)) return@withIOContext CoverEnsureResult.Skip

            val solid = isSolidArchiveFileName(name)
            val document = isDocumentFileName(name)
            val key = archivePath.toString()
            if (solid || document) {
                tryDiskCover(key)?.let { return@withIOContext CoverEnsureResult.Hit(it) }
            }
            if (document) {
                return@withIOContext ensureLocalDocumentCover(archivePath, key)
            }

            val openLocalSource: suspend () -> ArchiveByteSource = {
                val pfd = archivePath.openFileDescriptor("r")
                // Dup so the source owns a FD independent of the temporary open handle.
                val owned = ParcelFileDescriptor.dup(pfd.fileDescriptor)
                pfd.close()
                PfdArchiveByteSource(owned, ownsPfd = true)
            }

            if (solid) {
                return@withIOContext ensureSolidStreamCoverInternal(
                    cacheKey = key,
                    openSource = openLocalSource,
                    scanCap = LOCAL_NON_ZIP_SCAN_CAP,
                )
            }

            // ZIP/TAR (and other non-solid archives): stream path + caps / index cache.
            val file = File(key)
            val realFile = file.isFile
            val mtime = if (!realFile) 0L else file.lastModified()
            val sizeHint = if (!realFile) 0L else file.length()
            val dest = thumbPathFor(key, mtime, sizeHint)
            existingCover(dest)?.let { return@withIOContext CoverEnsureResult.Hit(it) }

            ensureStreamCoverInternal(
                cacheKey = key,
                openSource = openLocalSource,
                destOverride = dest,
                scanCapNonZip = LOCAL_NON_ZIP_SCAN_CAP,
                fileName = name,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat("ArchiveCover", e)
            CoverEnsureResult.Skip
        }
    }

    /**
     * Encode a cover JPEG from already-extracted page-0 bytes (no archive lock needed).
     * Use when the caller extracted under a short critical section and wants encode outside.
     */
    suspend fun writeCoverFromPageBytes(
        archiveKey: String,
        bytes: ByteArray,
        extHint: String,
        destHintMtime: Long = 0L,
        destHintSize: Long = 0L,
    ): Path? {
        val dest = resolveCoverDest(archiveKey, destHintMtime, destHintSize)
        existingCover(dest)?.let { return it }
        return try {
            encodePage0Jpeg(archiveKey, bytes, extHint, dest)
            existingCover(dest)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(e)
            null
        }
    }

    // Note: [resolveCoverDest] already forces remote-stream keys to mtime/size 0.

    /**
     * Cover from an already-extracted page file (solid fake-stream page 0).
     * Handles solid/remote keys without reopening native archive state.
     * Encode only — safe to call outside [ArchiveAccess].
     */
    suspend fun writeCoverFromExtractedPage(archiveKey: String, pageFile: Path): Path? {
        val dest = thumbPathFor(archiveKey, 0L, 0L)
        existingCover(dest)?.let { return it }
        return try {
            val src = File(pageFile.toString())
            if (!src.isFile || src.length() == 0L) return null
            File(dest.parent!!.toString()).mkdirs()
            val destFile = File(dest.toString())
            writeSubsampledThumb(archiveKey, src, destFile, THUMB_EDGE, THUMB_WEBP_QUALITY)
            existingCover(dest)?.also { OriginDiskCache.scheduleTrim() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(e)
            null
        }
    }

    /**
     * Stream-open a remote ZIP/TAR archive, extract page 0 cover, close. No full-archive download.
     *
     * [openSource] is invoked **only after** the extract slot is held so SMB/WebDAV
     * connections are not opened for every grid cell waiting in the queue.
     * Cache key uses size=0 so hits work without a network size probe.
     *
     * ZIP: loads/saves [ArchiveStreamPageCache] seek index (same as stream reader).
     * Non-ZIP: [NETWORK_NON_ZIP_SCAN_CAP] budget.
     *
     * Solid formats: use [ensureSolidStreamCover].
     * Documents (EPUB/PDF): use [ensureDocumentStreamCover].
     */
    suspend fun ensureStreamCover(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
    ): CoverEnsureResult = withIOContext {
        val base = cacheKey.substringAfterLast('/').substringAfterLast(':')
        if (base.isNotEmpty() && isSolidArchiveFileName(base)) return@withIOContext CoverEnsureResult.Skip
        if (base.isNotEmpty() && isDocumentFileName(base)) {
            return@withIOContext ensureDocumentStreamCover(cacheKey, openSource)
        }
        if (base.isNotEmpty() && isMobiContainerFileName(base)) {
            return@withIOContext ensureMobiCover(cacheKey, openSource)
        }
        ensureStreamCoverInternal(
            cacheKey = cacheKey,
            openSource = openSource,
            destOverride = null,
            scanCapNonZip = NETWORK_NON_ZIP_SCAN_CAP,
            fileName = base,
        )
    }

    /**
     * Native open/extract outcome held only long enough to leave [ArchiveAccess]
     * before JPEG/UHDR encode.
     */
    private sealed interface StreamExtractOutcome {
        data class Terminal(val result: CoverEnsureResult) : StreamExtractOutcome
        data class Page0(val bytes: ByteArray, val extHint: String) : StreamExtractOutcome
    }

    /**
     * Shared ZIP/TAR cover open for local + network.
     * @param destOverride when set (local real-file mtime/size key), write thumb there;
     *   otherwise [thumbPathFor](cacheKey, 0, 0).
     */
    private suspend fun ensureStreamCoverInternal(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
        destOverride: Path?,
        scanCapNonZip: Long,
        fileName: String,
    ): CoverEnsureResult {
        val dest = destOverride ?: thumbPathFor(cacheKey, 0L, 0L)
        existingCover(dest)?.let { return CoverEnsureResult.Hit(it) }
        val isZip = fileName.isNotEmpty() && isZipArchiveFileName(fileName)
        val outcome = withCoverExtractSlot(nativeArchive = true) {
            existingCover(dest)?.let {
                return@withCoverExtractSlot StreamExtractOutcome.Terminal(CoverEnsureResult.Hit(it))
            }
            // Cached empty ZIP from a prior thumb/reader open — skip re-parse.
            if (isZip) {
                val cachedEmpty = ArchiveStreamPageCache.loadIndex(cacheKey)
                    ?.takeIf { it.format == "zip" && it.members.isEmpty() && it.complete }
                if (cachedEmpty != null) {
                    return@withCoverExtractSlot StreamExtractOutcome.Terminal(CoverEnsureResult.NoImages)
                }
            }
            // Hold ArchiveAccess only for open + page-0 extract; encode outside.
            // registerAbortAction closes the network source so blocking Range reads unblock
            // when a reader preempts (native abort alone cannot cancel CIO/smbj mid-read).
            try {
                ArchiveAccess.tryWithArchive {
                    openSource().use { source ->
                        ArchiveAccess.registerAbortAction {
                            runCatching { source.close() }
                        }.use {
                            val archiveSize = runCatching { source.size }.getOrDefault(0L)
                            val bridge = ArchiveStreamBridge(source)
                            try {
                                currentCoroutineContext().ensureActive()
                                // Prefer disk seek index (reader or prior thumb EOCD parse).
                                var n = tryOpenCoverFromSeekIndex(cacheKey, bridge, archiveSize)
                                val openedFromDisk = n > 0
                                if (n <= 0) {
                                    currentCoroutineContext().ensureActive()
                                    // ZIP: full CD (same net cost as coverOnly) so we persist the
                                    // full seek table for the reader. TAR: stop at first image.
                                    n = bridge.checkedNative {
                                        openArchiveStream(
                                            bridge,
                                            archiveSize,
                                            /* sortEntries = */
                                            false,
                                            /* coverOnly = */
                                            !isZip,
                                            /* progressiveTar = */
                                            false,
                                            /* maxScanBytes = */
                                            if (isZip) 0L else scanCapNonZip,
                                        )
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                val encrypted = needPassword()
                                when {
                                    n <= 0 -> {
                                        // Never classify a password-protected archive as empty / non-gallery.
                                        if (encrypted) {
                                            if (tryUnlockArchiveForCover(cacheKey) && getArchiveEntryCount() > 0) {
                                                currentCoroutineContext().ensureActive()
                                                val page0 = extractPage0Bytes(bridge)
                                                StreamExtractOutcome.Page0(page0.bytes, page0.extHint)
                                            } else {
                                                StreamExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                            }
                                        } else {
                                            val empty = zeroImagesResult(
                                                archiveSize,
                                                if (isZip) 0L else scanCapNonZip,
                                            )
                                            if (empty is CoverEnsureResult.NoImages && isZip && !openedFromDisk) {
                                                persistEmptyZipIndex(cacheKey, archiveSize)
                                            }
                                            StreamExtractOutcome.Terminal(empty)
                                        }
                                    }
                                    encrypted -> {
                                        if (tryUnlockArchiveForCover(cacheKey)) {
                                            currentCoroutineContext().ensureActive()
                                            val page0 = extractPage0Bytes(bridge)
                                            StreamExtractOutcome.Page0(page0.bytes, page0.extHint)
                                        } else {
                                            StreamExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                        }
                                    }
                                    else -> {
                                        if (!openedFromDisk && isZip) {
                                            persistZipSeekIndex(cacheKey, archiveSize, n)
                                        }
                                        currentCoroutineContext().ensureActive()
                                        val page0 = extractPage0Bytes(bridge)
                                        StreamExtractOutcome.Page0(page0.bytes, page0.extHint)
                                    }
                                }
                            } finally {
                                closeArchive()
                                bridge.close()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("ArchiveCover", e)
                null
            } ?: StreamExtractOutcome.Terminal(CoverEnsureResult.Skip)
        }

        return when (outcome) {
            is StreamExtractOutcome.Terminal -> outcome.result
            is StreamExtractOutcome.Page0 -> {
                // Release both ArchiveAccess and the scarce extraction permit before conversion.
                currentCoroutineContext().ensureActive()
                val thumb = try {
                    encodePage0Jpeg(cacheKey, outcome.bytes, outcome.extHint, dest)
                    existingCover(dest)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat("ArchiveCover", e)
                    null
                }
                if (thumb != null) CoverEnsureResult.Hit(thumb) else CoverEnsureResult.Skip
            }
        }
    }

    /**
     * Try remembered archive password and (when enabled) the encrypted password book to
     * unlock an encrypted archive for thumbnail extraction. Never prompts the user.
     */
    private suspend fun tryUnlockArchiveForCover(archiveKey: String): Boolean {
        val remembered = ArchivePasswordStore.getForArchive(archiveKey)
        if (remembered != null && providePassword(remembered)) return true
        if (Settings.archiveUsePasswordBook.value) {
            val book = ArchivePasswordStore.getPasswordBook()
            for (pw in book) {
                currentCoroutineContext().ensureActive()
                if (pw != remembered && providePassword(pw)) return true
            }
        }
        return false
    }

    /** Load [ArchiveStreamPageCache] seek table and bind for page-0 extract. */
    private fun tryOpenCoverFromSeekIndex(
        cacheKey: String,
        bridge: ArchiveStreamBridge,
        archiveSize: Long,
    ): Int {
        val idx = ArchiveStreamPageCache.loadIndex(cacheKey) ?: return 0
        if (archiveSize > 0L && idx.remoteSize > 0L && idx.remoteSize != archiveSize) return 0
        // Prefer full ZIP index; for cover alone the first seekable member is enough.
        val members = when {
            idx.format == "zip" && idx.hasFullSeekIndex() -> idx.members.sortedBy { it.i }
            else -> {
                val first = idx.members.filter { it.hasSeek }.minByOrNull { it.i }
                    ?: return 0
                listOf(first)
            }
        }
        if (members.isEmpty()) return 0
        val n = members.size
        val offsets = LongArray(n) { members[it].offset }
        val unc = LongArray(n) { members[it].uncSize }
        val comp = LongArray(n) {
            val c = members[it].compSize
            if (c > 0L) c else members[it].uncSize
        }
        val methods = IntArray(n) {
            val m = members[it].method
            if (m >= 0) m else 0
        }
        val names = Array(n) { i ->
            val ext = members[i].ext.ifBlank { "bin" }
            members[i].name.ifBlank { "%06d.%s".format(members[i].i, ext) }
        }
        val isTar = idx.format == "tar"
        return runCatching {
            bridge.checkedNative {
                loadStreamIndex(
                    bridge,
                    archiveSize.coerceAtLeast(1L),
                    offsets,
                    unc,
                    comp,
                    methods,
                    names,
                    isTar,
                )
            }
        }.getOrDefault(0)
    }

    /** Persist full ZIP CD member table after a cold cover open (warms the reader). */
    private fun persistZipSeekIndex(cacheKey: String, archiveSize: Long, pageCount: Int) {
        if (pageCount <= 0) return
        val members = ArrayList<ArchiveStreamPageCache.Member>(pageCount)
        for (i in 0 until pageCount) {
            val ext = runCatching { getExtension(i) }.getOrNull()?.ifBlank { null } ?: "bin"
            val off = getStreamMemberOffset(i)
            val comp = getStreamMemberLength(i)
            val unc = getStreamMemberUncSize(i)
            val method = getStreamMemberMethod(i)
            if (off < 0L || unc <= 0L) continue
            members += ArchiveStreamPageCache.Member(
                i = i,
                name = "",
                ext = ext,
                uncSize = unc,
                offset = off,
                compSize = if (comp >= 0L) comp else unc,
                method = if (method >= 0) method else 0,
            )
        }
        if (members.isEmpty() || !members.all { it.hasSeek }) return
        ArchiveStreamPageCache.saveIndexAsync(
            ArchiveStreamPageCache.Index(
                v = ArchiveStreamPageCache.INDEX_VERSION,
                cacheKey = cacheKey,
                remoteSize = archiveSize,
                format = "zip",
                complete = false,
                structureComplete = true, // full ZIP CD
                members = members,
            ),
        )
    }

    private fun persistEmptyZipIndex(cacheKey: String, archiveSize: Long) {
        ArchiveStreamPageCache.saveIndexAsync(
            ArchiveStreamPageCache.Index(
                v = ArchiveStreamPageCache.INDEX_VERSION,
                cacheKey = cacheKey,
                remoteSize = archiveSize,
                format = "zip",
                complete = true,
                structureComplete = true,
                members = emptyList(),
            ),
        )
    }

    /**
     * Decide [NoImages] vs [Skip] after a zero-page open.
     * Confirmed empty when the container finished, or the whole file fits in the scan budget.
     * Large archives aborted by the budget stay [Skip] (may still contain images later).
     */
    private fun zeroImagesResult(archiveSize: Long, scanCap: Long): CoverEnsureResult {
        val limited = isArchiveScanLimited()
        val finishedEmpty = isStreamIndexFinishedEmpty()
        val complete = isStreamIndexComplete()
        val wholeFileInBudget = scanCap > 0L && archiveSize > 0L && archiveSize <= scanCap
        return when {
            // Uncapped ZIP CD (or finished TAR/libarchive) with 0 playable.
            finishedEmpty && !limited -> CoverEnsureResult.NoImages
            complete && !limited -> CoverEnsureResult.NoImages
            // Whole archive fits in budget — we effectively scanned it all.
            wholeFileInBudget -> CoverEnsureResult.NoImages
            // Budget abort on a larger archive — do not hide the row.
            limited -> CoverEnsureResult.Skip
            else -> CoverEnsureResult.Skip
        }
    }

    /**
     * MOBI / AZW / AZW3 cover: the first image record in reader order.
     * Does not walk the other pages and does not write a document-extract index.
     * No image record stays [CoverEnsureResult.Skip] so a text novel keeps its photo row.
     */
    private suspend fun ensureMobiCover(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
    ): CoverEnsureResult {
        val dest = thumbPathFor(cacheKey, 0L, 0L)
        existingCover(dest)?.let { return CoverEnsureResult.Hit(it) }
        return withCoverExtractSlot {
            existingCover(dest)?.let { return@withCoverExtractSlot CoverEnsureResult.Hit(it) }
            try {
                openSource().use { source ->
                    ArchiveAccess.registerAbortAction {
                        runCatching { source.close() }
                    }.use {
                        val page = MobiText.coverPage(source) ?: return@use CoverEnsureResult.Skip
                        if (page.length <= 0 || page.length > MAX_MOBI_COVER_BYTES) {
                            return@use CoverEnsureResult.Skip
                        }
                        val bytes = ByteArray(page.length)
                        var got = 0
                        while (got < page.length) {
                            val n = source.readAt(page.offset + got, bytes, got, page.length - got)
                            if (n <= 0) return@use CoverEnsureResult.Skip
                            got += n
                        }
                        val ext = page.ext ?: MobiText.imageExt(bytes) ?: return@use CoverEnsureResult.Skip
                        val thumb = writeCoverFromPageBytes(cacheKey, bytes, ext)
                        if (thumb != null) CoverEnsureResult.Hit(thumb) else CoverEnsureResult.Skip
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("ArchiveCover", e)
                CoverEnsureResult.Skip
            }
        }
    }

    /**
     * Network/local-stream document cover (PDF via [PdfCoverRenderer], EPUB via image extract).
     * Does not use libarchive / [ArchiveAccess].
     */
    suspend fun ensureDocumentStreamCover(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
    ): CoverEnsureResult = withIOContext {
        val dest = thumbPathFor(cacheKey, 0L, 0L)
        existingCover(dest)?.let { return@withIOContext CoverEnsureResult.Hit(it) }
        coverFromDocumentExtractCache(cacheKey)?.let { return@withIOContext CoverEnsureResult.Hit(it) }
        withCoverExtractSlot {
            existingCover(dest)?.let { return@withCoverExtractSlot CoverEnsureResult.Hit(it) }
            coverFromDocumentExtractCache(cacheKey)?.let { return@withCoverExtractSlot CoverEnsureResult.Hit(it) }
            if (isPdfCacheKey(cacheKey)) {
                return@withCoverExtractSlot PdfCoverRenderer.renderStreamCover(
                    cacheKey = cacheKey,
                    openSource = openSource,
                    dest = dest,
                    maxEdge = THUMB_EDGE,
                    quality = THUMB_WEBP_QUALITY,
                    onDecoded = { w, h -> noteCoverDecoded(cacheKey, w, h) },
                ).also { if (it is CoverEnsureResult.Hit) onPdfCoverWritten(it.path) }
            }
            try {
                openSource().use { source ->
                    ArchiveAccess.registerAbortAction {
                        runCatching { source.close() }
                    }.use {
                        val size = runCatching { source.size }.getOrDefault(0L)
                        val engine = openEpubCoverEngine(source, size)
                            ?: return@use CoverEnsureResult.Skip
                        // Opened and no image pages: drop the photo tag. Document mode
                        // still keeps PDF/EPUB by filename. A failed open stays Skip.
                        if (engine.pageCount <= 0) return@use CoverEnsureResult.NoImages
                        // Extract page 0 only (coverOnly engine). Do **not** saveIndex:
                        // a 1-member incomplete index is treated as a full page list by
                        // openFromIndex and makes multi-page EPUBs open as 1 page.
                        val thumb = extractDocumentCover(cacheKey, engine)
                        if (thumb != null) CoverEnsureResult.Hit(thumb) else CoverEnsureResult.Skip
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("ArchiveCover", e)
                CoverEnsureResult.Skip
            }
        }
    }

    private suspend fun ensureLocalDocumentCover(archivePath: Path, key: String): CoverEnsureResult {
        val dest = thumbPathFor(key, 0L, 0L)
        existingCover(dest)?.let { return CoverEnsureResult.Hit(it) }
        coverFromDocumentExtractCache(key)?.let { return CoverEnsureResult.Hit(it) }
        return withCoverExtractSlot {
            existingCover(dest)?.let { return@withCoverExtractSlot CoverEnsureResult.Hit(it) }
            coverFromDocumentExtractCache(key)?.let { return@withCoverExtractSlot CoverEnsureResult.Hit(it) }
            if (isPdfFileName(archivePath.name) || isPdfCacheKey(key)) {
                return@withCoverExtractSlot PdfCoverRenderer.renderLocalCover(
                    archivePath = archivePath,
                    cacheKey = key,
                    dest = dest,
                    maxEdge = THUMB_EDGE,
                    quality = THUMB_WEBP_QUALITY,
                    onDecoded = { w, h -> noteCoverDecoded(key, w, h) },
                ).also { if (it is CoverEnsureResult.Hit) onPdfCoverWritten(it.path) }
            }
            try {
                archivePath.openFileDescriptor("r").use { pfd ->
                    PfdArchiveByteSource(pfd, ownsPfd = false).use { source ->
                        val engine = openEpubCoverEngine(source, pfd.statSize)
                            ?: return@withCoverExtractSlot CoverEnsureResult.Skip
                        // Opened and no image pages: drop the photo tag. Document mode
                        // still keeps PDF/EPUB by filename. A failed open stays Skip.
                        if (engine.pageCount <= 0) return@withCoverExtractSlot CoverEnsureResult.NoImages
                        // Extract page 0 only; never persist coverOnly as document index
                        // (would pin multi-page docs to 1 page via openFromIndex).
                        val thumb = extractDocumentCover(key, engine)
                        if (thumb != null) CoverEnsureResult.Hit(thumb) else CoverEnsureResult.Skip
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("ArchiveCover", e)
                CoverEnsureResult.Skip
            }
        }
    }

    private fun isPdfCacheKey(cacheKey: String): Boolean {
        val base = cacheKey.substringAfterLast('/').substringAfterLast('\\').substringAfterLast(':')
        return isPdfFileName(base) || cacheKey.endsWith(".pdf", ignoreCase = true)
    }

    private fun onPdfCoverWritten(path: Path) {
        markPresent(path)
        OriginDiskCache.scheduleTrim()
    }

    private suspend fun extractDocumentCover(
        cacheKey: String,
        engine: com.hippo.ehviewer.library.document.DocumentImageEngine,
    ): Path? {
        val page = engine.extractToCache(cacheKey, 0) ?: return null
        return writeCoverFromExtractedPage(cacheKey, page)
    }

    private fun openEpubCoverEngine(
        source: ArchiveByteSource,
        size: Long,
    ): com.hippo.ehviewer.library.document.DocumentImageEngine? = com.hippo.ehviewer.library.document.EpubEngine.open(source, size, coverOnly = true)

    /**
     * Lazy browse thumb for network solid archives (RAR/CBR/7z):
     * 1. Hit existing JPEG thumb
     * 2. Hit solid extract page 0 already on disk (after a prior reader session)
     * 3. Sequential open → first playable member only → subsample JPEG → close
     *
     * Scan budget [NETWORK_NON_ZIP_SCAN_CAP]. Does **not** full-download a huge archive
     * when the first image is early; aborts after the budget if none found.
     * Passworded solids are skipped. [ArchiveAccess] busy → [Skip] (grid ON_RESUME retries).
     */
    suspend fun ensureSolidStreamCover(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
    ): CoverEnsureResult = withIOContext {
        ensureSolidStreamCoverInternal(cacheKey, openSource, NETWORK_NON_ZIP_SCAN_CAP)
    }

    /**
     * Solid extract under [ArchiveAccess]: either a terminal cover result or a temp page file
     * path that must be encoded (and deleted) **outside** the archive lock.
     */
    private sealed interface SolidExtractOutcome {
        data class Terminal(val result: CoverEnsureResult) : SolidExtractOutcome
        data class PageFile(val tmp: File, val cacheKey: String) : SolidExtractOutcome
    }

    private suspend fun ensureSolidStreamCoverInternal(
        cacheKey: String,
        openSource: suspend () -> ArchiveByteSource,
        scanCap: Long,
    ): CoverEnsureResult {
        val dest = thumbPathFor(cacheKey, 0L, 0L)
        existingCover(dest)?.let { return CoverEnsureResult.Hit(it) }

        // Prefer page already extracted by a prior solid reader session.
        coverFromSolidExtractCache(cacheKey)?.let { return CoverEnsureResult.Hit(it) }

        val outcome = withCoverExtractSlot(nativeArchive = true) {
            existingCover(dest)?.let {
                return@withCoverExtractSlot SolidExtractOutcome.Terminal(CoverEnsureResult.Hit(it))
            }

            try {
                ArchiveAccess.tryWithArchive {
                    openSource().use { source ->
                        ArchiveAccess.registerAbortAction {
                            runCatching { source.close() }
                        }.use {
                            val archiveSize = runCatching { source.size }.getOrDefault(0L)
                            val bridge = ArchiveStreamBridge(source)
                            try {
                                currentCoroutineContext().ensureActive()
                                val opened = bridge.checkedNative {
                                    openSolidSequential(bridge, archiveSize, scanCap)
                                }
                                if (opened == 0) {
                                    logcat("SolidCover") { "openSolidSequential failed key=$cacheKey" }
                                    return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                }
                                currentCoroutineContext().ensureActive()
                                val idx = bridge.checkedNative { solidNextPlayable() }
                                if (idx < 0) {
                                    if (needPassword()) {
                                        if (!tryUnlockArchiveForCover(cacheKey)) {
                                            logcat("SolidCover") { "passworded solid skipped key=$cacheKey idx=$idx" }
                                            return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                        }
                                        val unlockedIdx = bridge.checkedNative { solidNextPlayable() }
                                        if (unlockedIdx < 0) {
                                            return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                        }
                                    } else if (idx == -2) {
                                        logcat("SolidCover") { "unreadable solid skipped key=$cacheKey idx=$idx" }
                                        return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                    } else {
                                        val limited = isArchiveScanLimited()
                                        val wholeFileInBudget =
                                            scanCap > 0L && archiveSize > 0L && archiveSize <= scanCap
                                        return@tryWithArchive SolidExtractOutcome.Terminal(
                                            when {
                                                limited && !wholeFileInBudget -> {
                                                    logcat("SolidCover") {
                                                        "scan cap hit key=$cacheKey size=$archiveSize cap=$scanCap"
                                                    }
                                                    CoverEnsureResult.Skip
                                                }
                                                else -> {
                                                    logcat("SolidCover") { "no playable member key=$cacheKey" }
                                                    CoverEnsureResult.NoImages
                                                }
                                            },
                                        )
                                    }
                                }
                                currentCoroutineContext().ensureActive()
                                if (needPassword()) {
                                    if (!tryUnlockArchiveForCover(cacheKey)) {
                                        logcat("SolidCover") { "passworded solid skipped key=$cacheKey" }
                                        return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                    }
                                    // providePassword() re-opened solid_ctx clean at index 0; re-advance to page 0.
                                    val unlockedIdx = bridge.checkedNative { solidNextPlayable() }
                                    if (unlockedIdx < 0) {
                                        return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                    }
                                }
                                val ext = solidCurrentExtension().ifBlank { "bin" }.take(8)
                                val tmp = File(
                                    appCtx.cacheDir,
                                    "solid_cover_${System.nanoTime()}.$ext",
                                )
                                currentCoroutineContext().ensureActive()
                                ParcelFileDescriptor.open(
                                    tmp,
                                    ParcelFileDescriptor.MODE_READ_WRITE or
                                        ParcelFileDescriptor.MODE_CREATE or
                                        ParcelFileDescriptor.MODE_TRUNCATE,
                                ).use { pfd ->
                                    if (!bridge.checkedNative { solidExtractCurrentToFd(pfd.fd) }) {
                                        logcat("SolidCover") { "extract page0 failed key=$cacheKey" }
                                        tmp.delete()
                                        return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                    }
                                }
                                if (!tmp.isFile || tmp.length() == 0L) {
                                    tmp.delete()
                                    return@tryWithArchive SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
                                }
                                runCatching {
                                    SolidExtractCache.writePageFromFdCopy(cacheKey, 0, ext, tmp)
                                }
                                // Leave tmp for encode outside ArchiveAccess (caller deletes).
                                SolidExtractOutcome.PageFile(tmp, cacheKey)
                            } finally {
                                closeArchive()
                                bridge.close()
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat("SolidCover", e)
                null
            } ?: run {
                logcat("SolidCover") { "archive busy key=$cacheKey" }
                SolidExtractOutcome.Terminal(CoverEnsureResult.Skip)
            }
        }

        return when (outcome) {
            is SolidExtractOutcome.Terminal -> outcome.result
            is SolidExtractOutcome.PageFile -> {
                try {
                    // Temp file is complete; release archive + extraction permit before encode.
                    currentCoroutineContext().ensureActive()
                    val thumb = writeCoverFromExtractedPage(
                        outcome.cacheKey,
                        outcome.tmp.toOkioPath(),
                    )
                    if (thumb != null) CoverEnsureResult.Hit(thumb) else CoverEnsureResult.Skip
                } finally {
                    outcome.tmp.delete()
                }
            }
        }
    }

    /**
     * Disk-only cover resolve (no network): existing WebP/JPEG thumb, or encode from page 0
     * (solid / document extract cache). Used by browse rows when network covers are off
     * or before extract. May encode a thumb if only the raw page is present.
     */
    suspend fun tryDiskCover(cacheKey: String): Path? {
        val dest = thumbPathFor(cacheKey, 0L, 0L)
        existingCover(dest)?.let { return it }
        return coverFromSolidExtractCache(cacheKey) ?: coverFromDocumentExtractCache(cacheKey)
    }

    /** Cover from solid_extract pages/000000.* if present. */
    private suspend fun coverFromSolidExtractCache(cacheKey: String): Path? {
        val ext = SolidExtractCache.extensionFor(cacheKey, 0) ?: return null
        val page = SolidExtractCache.pagePath(cacheKey, 0, ext)
        if (!SolidExtractCache.isCachedFile(page)) return null
        return writeCoverFromExtractedPage(cacheKey, page)
    }

    /** Cover from document_extract pages/000000.* if present. */
    private suspend fun coverFromDocumentExtractCache(cacheKey: String): Path? {
        val ext = DocumentExtractCache.extensionFor(cacheKey, 0) ?: return null
        val page = DocumentExtractCache.pagePath(cacheKey, 0, ext)
        if (!DocumentExtractCache.isCachedFile(page)) return null
        return writeCoverFromExtractedPage(cacheKey, page)
    }

    private data class Page0Bytes(val bytes: ByteArray, val extHint: String)

    /**
     * Page 0 raw bytes from an **already open** archive. Does not encode —
     * keep this under [ArchiveAccess] and run [encodePage0Jpeg] after release.
     */
    private fun extractPage0Bytes(bridge: ArchiveStreamBridge): Page0Bytes {
        val buffer = bridge.checkedNative { extractToByteBuffer(0) }
            ?: error("extract page 0 failed")
        val bytes = try {
            check(buffer.isDirect)
            val dup = buffer.duplicate()
            dup.clear()
            ByteArray(dup.remaining()).also { dup.get(it) }
        } finally {
            releaseByteBuffer(buffer)
        }
        val ext = runCatching { getExtension(0) }.getOrNull()
            ?.trim()?.removePrefix(".")?.ifBlank { null }
            ?: "bin"
        return Page0Bytes(bytes, ext)
    }

    /**
     * Page 0 bytes → small WebP, or Ultra HDR JPEG for lib stills, under [dest]'s hash.
     * Safe outside [ArchiveAccess] (ImageDecoder / libultrahdr). No full-page dump under archive_thumb.
     */
    private suspend fun encodePage0Jpeg(archiveKey: String, bytes: ByteArray, ext: String, dest: Path) {
        val hint = "page0.$ext"
        File(dest.parent!!.toString()).mkdirs()
        val destFile = File(dest.toString())
        val ok = HdrConvertCache.writeThumbFromBytes(
            bytes = bytes,
            destJpeg = destFile,
            maxEdge = THUMB_EDGE,
            quality = THUMB_WEBP_QUALITY,
            fileNameHint = hint,
            onDecoded = { w, h -> noteCoverDecoded(archiveKey, w, h) },
        )
        val hit = OriginDiskCache.existingThumb(dest)
        check(ok && hit != null) {
            "thumb encode failed: $hint size=${bytes.size}"
        }
        markPresent(hit)
        OriginDiskCache.scheduleTrim()
    }

    private suspend fun writeSubsampledThumb(
        archiveKey: String,
        source: File,
        dest: File,
        maxEdge: Int,
        quality: Int,
    ) {
        val ok = HdrConvertCache.writeThumb(
            source = source.toOkioPath(),
            dest = dest,
            maxEdge = maxEdge,
            quality = quality,
            fileNameHint = source.name,
            onDecoded = { w, h -> noteCoverDecoded(archiveKey, w, h) },
        )
        check(ok && OriginDiskCache.existingThumb(dest) != null) {
            "thumb encode failed: ${source.name}"
        }
    }

    private fun noteCoverDecoded(archiveKey: String, width: Int, height: Int) {
        coverEncodeScope.launch {
            runCatching { LandscapeCoverMarks.noteArchiveKey(archiveKey, width, height) }
        }
    }

    private fun sha256Hex(s: String): String {
        val dig = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return dig.joinToString("") { "%02x".format(it) }
    }
}
