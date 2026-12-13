package com.hippo.ehviewer.library

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import com.ehviewer.core.files.openFileDescriptor
import com.ehviewer.core.files.toUri
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.videothumb.FetchGate
import com.hippo.ehviewer.library.videothumb.KeyframeThumbnailer
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import splitties.init.appCtx

sealed interface VideoThumbnailSource {
    /**
     * Stable disk / mutex identity. Must **not** include [knownSizeBytes] or mtime —
     * History resolves `vid-*` keys with size 0 while browse often passes listing size;
     * both must hit the same `video_thumb_cache` file.
     */
    val cacheIdentity: String
    val isNetwork: Boolean
    val fileName: String

    /**
     * Listing / stat size hint for extract seek only (`>100 MiB` → 2:00 → 30s → 2s).
     * Not part of [cacheIdentity].
     */
    val knownSizeBytes: Long

    data class Local(
        val path: String,
        override val knownSizeBytes: Long = 0L,
    ) : VideoThumbnailSource {
        override val isNetwork: Boolean = false
        override val fileName: String
            get() = path.substringAfterLast('/').substringAfterLast('\\')

        // v2: path only (v1 baked size+mtime and broke History cache hits).
        override val cacheIdentity: String get() = "v1:local:$path"
    }

    data class Smb(
        val sourceId: Long,
        val remoteRelativeFile: String,
        override val knownSizeBytes: Long = 0L,
    ) : VideoThumbnailSource {
        override val isNetwork: Boolean = true
        override val fileName: String
            get() = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\')
        override val cacheIdentity: String
            get() {
                val remote = remoteRelativeFile.replace('\\', '/').trimStart('/')
                return "v1:smb:$sourceId:$remote"
            }
    }

    data class WebDav(
        val sourceId: Long,
        val remoteRelativeFile: String,
        override val knownSizeBytes: Long = 0L,
    ) : VideoThumbnailSource {
        override val isNetwork: Boolean = true
        override val fileName: String
            get() = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\')
        override val cacheIdentity: String
            get() {
                val remote = remoteRelativeFile.replace('\\', '/').trimStart('/')
                return "v1:webdav:$sourceId:$remote"
            }
    }
}

/**
 * Lazy video frame extraction for visible browse rows.
 *
 * **Pipeline:**
 * - **MP4/MOV, MKV/WebM, TS/M2TS (local and remote):** [KeyframeThumbnailer] reads the
 *   container index, fetches the exact bytes of one keyframe per seek target under the
 *   host's fetch slot and a global byte budget, then decodes it with MediaCodec after the
 *   slot is released. Cancellation closes the remote; decode is cooperative.
 * - **Other indexed containers:** remote = head+tail snapshot, **close the remote**,
 *   then MMR from RAM. Never leave [MediaMetadataRetriever] reading a live SMB/WebDAV
 *   handle — app [ON_STOP] closes browse pools and that used to stick `media.extractor`
 *   at 100% CPU. Local = full-file MMR, keyframe seeks **2s → 30s**
 *   ([MediaMetadataRetriever.OPTION_CLOSEST_SYNC] only).
 * - **Legacy containers and Hi10P:** FFmpeg only. Android extractors can hang on
 *   these inputs. FFmpeg also handles indexed keyframes rejected by MediaCodec.
 *
 * **Timeout / leave-folder safety:**
 * - MMR runs on [decodePool]. Waiter uses [withTimeout] only — **never**
 *   [MediaMetadataRetriever.release] from the waiter. Worker releases after native returns.
 * - Probe I/O on [probePool]; timeout/cancel closes [ArchiveByteSource] (safe: not under MMR).
 * - [onAppBackgrounded] rejects **all** new extracts (local library included) so ON_STOP
 *   cannot leave `media.extractor` spinning after the UI is gone.
 * - [onBrowseFolderChanged] rotates decode/probe pools and cancels in-flight extracts when
 *   the visible folder (or library section) changes, including leave (`""`) and a side-panel
 *   window switch. Waiters close the SMB/WebDAV handle; native MMR is not interrupted.
 *
 * Disk: `cache/video_thumb_cache/` under [OriginDiskCache.THUMB_BUDGET_BYTES].
 */
object VideoThumbnail {
    private val EDGE_PX: Int get() = OriginDiskCache.THUMB_EDGE

    private const val FAILURE_RETRY_MS = 24L * 60 * 60 * 1_000

    /** Parallel native MMR decodes (and abandoned-worker budget). */
    private const val MAX_CONCURRENT_EXTRACTIONS = 3

    /**
     * How many Compose [LaunchedEffect] cells may run [getOrCreate] at once.
     * Decode/MMR is already capped at [MAX_CONCURRENT_EXTRACTIONS]; allow a small queue
     * ahead of it (×2) so a tablet grid does not stampede ~50 effects into IO/Binder.
     */
    private const val MAX_COMPOSE_EXTRACT_JOBS = MAX_CONCURRENT_EXTRACTIONS * 2

    /** Parallel local-archive (ZIP member) fetches and snapshot probes. */
    private const val MAX_CONCURRENT_PROBES = 3

    /**
     * Extra pool threads for waiter-abandoned stuck native/I/O (scroll cancel).
     * [SynchronousQueue] + AbortPolicy ⇒ hard cap, no queue behind zombies, no sticky
     * inFlight counter that blocks forever when MMR hangs past cancel.
     */
    private const val MAX_ABANDONED_WORKERS = 2

    private const val MAX_ABANDONED_PROBES = 2

    private const val MAX_DECODE_THREADS = MAX_CONCURRENT_EXTRACTIONS + MAX_ABANDONED_WORKERS

    private const val MAX_PROBE_THREADS = MAX_CONCURRENT_PROBES + MAX_ABANDONED_PROBES

    /** Fetch probe then close remote. Slightly higher for 8 MiB TS heads. */
    private const val PROBE_IO_TIMEOUT_MS = 4_000L

    /** Native setDataSource + multi-seek keyframe grabs. Waiter abandons; no cross-thread release. */
    private const val DECODE_TIMEOUT_MS = 2_500L

    /** Leave room for release after last seek inside the decode budget. */
    private const val SEEK_BUDGET_MS = 2_400L

    /**
     * When true, skip **all** new extracts (local + network). App background / pool
     * teardown — library video thumbs used to keep starting MMR after ON_STOP.
     */
    private val extractPaused = AtomicBoolean(false)
    private val extractEnabledState = MutableStateFlow(true)

    /** Compose [LaunchedEffect] key: false while the app is backgrounded. */
    val extractEnabled: StateFlow<Boolean> = extractEnabledState.asStateFlow()

    private const val PROBE_HEAD_BYTES = 2 * 1024 * 1024
    private const val PROBE_TAIL_BYTES = 2 * 1024 * 1024

    /** MPEG-TS is sequential — contiguous head only (no zero-filled mid-file). */
    private const val PROBE_TS_HEAD_BYTES = 8 * 1024 * 1024

    private const val KEYFRAME_2S_US = 2_000_000L
    private const val KEYFRAME_30S_US = 30_000_000L
    private const val KEYFRAME_2M_US = 120_000_000L

    /** Lazy-scan size threshold: large files try 2:00 → 30s → 2s. */
    private const val LARGE_FILE_BYTES = 100L * 1024L * 1024L

    private const val SAMPLE_GRID = 12
    private const val BLACK_LUMA = 24
    private const val MIN_VISIBLE_SAMPLES = SAMPLE_GRID * SAMPLE_GRID * 15 / 100

    private val extractSemaphore = Semaphore(MAX_CONCURRENT_EXTRACTIONS)
    private val composeExtractSemaphore = Semaphore(MAX_COMPOSE_EXTRACT_JOBS)
    private val probeSemaphore = Semaphore(MAX_CONCURRENT_PROBES)
    private val pathLocks = ConcurrentHashMap<String, Mutex>()
    private val leftoverMarkersCleared = AtomicBoolean(false)
    private val poolLock = Any()

    /** cacheIdentity → absolute thumb path. Main-thread hits must not stat the file. */
    private val knownPresent = ConcurrentHashMap<String, String>()

    /** Empty string = no visible folder (root picker / screen disposed / library left). */
    private val browseFolderKey = AtomicReference("")

    /** Per browse folder: distinct thumb failures, until one cover succeeds. */
    private val folderThumbLock = Any()
    private val folderThumbStats = HashMap<String, FolderThumbStats>()

    /** Bumped on every real folder change so a side-panel switch drops the previous extract. */
    private val browseGeneration = AtomicLong(0L)
    private val extractJobs = ConcurrentHashMap<Job, Long>()

    /**
     * Hard-capped MMR threads. SynchronousQueue: never queue behind cancelled zombies.
     * Replaced on [onBrowseFolderChanged] so a new folder is not blocked by the previous
     * folder’s stuck `getFrameAtTime` workers (old pool drains without interrupt).
     */
    @Volatile
    private var decodePool: ThreadPoolExecutor = newDecodePool()

    @Volatile
    private var probePool: ThreadPoolExecutor = newProbePool()

    private fun newDecodePool() = ThreadPoolExecutor(
        MAX_CONCURRENT_EXTRACTIONS,
        MAX_DECODE_THREADS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { r -> Thread(r, "video-thumb-mmr").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).also { it.allowCoreThreadTimeOut(true) }

    private fun newProbePool() = ThreadPoolExecutor(
        MAX_CONCURRENT_PROBES,
        MAX_PROBE_THREADS,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { r -> Thread(r, "video-thumb-probe").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    ).also { it.allowCoreThreadTimeOut(true) }

    fun cacheDirectory(): File = File(appCtx.applicationInfo.dataDir, "cache/video_thumb_cache").apply { mkdirs() }

    /**
     * Call when the visible browse folder / library section changes.
     * [folderKey] empty = left the folder (root picker, screen dispose). Rotates thumb
     * pools so leave→enter is not blocked by abandoned MMR threads and `media.extractor`
     * is not kept busy on the previous folder’s files. Does **not** interrupt native.
     */
    fun onBrowseFolderChanged(folderKey: String) {
        val prev = browseFolderKey.getAndSet(folderKey)
        if (prev == folderKey) return
        rotatePools(
            "browse ${prev.ifEmpty { "none" }} → ${folderKey.ifEmpty { "none" }}",
        )
        cancelStaleExtracts(prev, folderKey)
    }

    /**
     * Screen dispose / empty stack. [ownerPrefix] is a kind prefix (`smb:`, `local:`).
     * Only clears if this screen still owns the extract — otherwise Library `onDispose`
     * would wipe a folder we just entered.
     */
    fun onBrowseFolderLeft(ownerPrefix: String) {
        val current = browseFolderKey.get()
        if (current.startsWith(ownerPrefix)) {
            onBrowseFolderChanged("")
        }
    }

    /**
     * Dispose of the screen that published [folderKey]. A side-panel switch may already
     * have published the next window's key; do not clear that one.
     */
    fun onBrowseFolderLeftIfCurrent(folderKey: String) {
        if (folderKey.isNotEmpty() && browseFolderKey.get() == folderKey) {
            onBrowseFolderChanged("")
        }
    }

    private fun cancelStaleExtracts(prev: String, folderKey: String) {
        val gen = browseGeneration.incrementAndGet()
        val stale = ArrayList<Job>()
        extractJobs.forEach { (job, jobGen) -> if (jobGen < gen) stale += job }
        stale.forEach { it.cancel(CancellationException("video thumb $prev → $folderKey")) }
    }

    private fun ensureFolder(gen: Long) {
        if (browseGeneration.get() != gen) {
            throw CancellationException("video thumb folder changed")
        }
    }

    /** Test hook: same generation cancel as a live video-thumb extract. */
    internal suspend fun runExtractForTest(block: suspend () -> Unit) {
        val gen = browseGeneration.get()
        val job = currentCoroutineContext().job
        extractJobs[job] = gen
        try {
            ensureFolder(gen)
            block()
            ensureFolder(gen)
        } finally {
            extractJobs.remove(job, gen)
        }
    }

    internal fun browseFolderKeyForTest(): String = browseFolderKey.get()

    /**
     * App [Lifecycle.Event.ON_STOP]: reject new local **and** network thumbs. In-flight
     * probes still close their [ArchiveByteSource]; in-flight MMR is not [release]d from
     * the waiter. Rotate pools so abandoned `getFrameAtTime` workers drain off-thread.
     */
    fun onAppBackgrounded() {
        extractPaused.set(true)
        extractEnabledState.value = false
        // Drop zombies from the previous foreground session before pool teardown races.
        rotatePools("app-background")
        logcat("VideoThumb") { "app background — pause all thumbs" }
    }

    fun onAppForegrounded() {
        extractPaused.set(false)
        extractEnabledState.value = true
    }

    private fun skipIfPaused(label: String? = null): Boolean {
        if (!extractPaused.get()) return false
        logcat("VideoThumb") {
            if (label != null) "skip thumb ($label): app background" else "skip thumb: app background"
        }
        return true
    }

    private fun rotatePools(reason: String) {
        val oldDecode: ThreadPoolExecutor
        val oldProbe: ThreadPoolExecutor
        synchronized(poolLock) {
            oldDecode = decodePool
            oldProbe = probePool
            decodePool = newDecodePool()
            probePool = newProbePool()
        }
        // Do not shutdownNow / interrupt — that path stuck media.extractor at 100% CPU.
        oldDecode.allowCoreThreadTimeOut(true)
        oldProbe.allowCoreThreadTimeOut(true)
        oldDecode.shutdown()
        oldProbe.shutdown()
        logcat("VideoThumb") {
            "rotate pools ($reason) retiring decodeActive=${oldDecode.activeCount} " +
                "probeActive=${oldProbe.activeCount}"
        }
    }

    /**
     * Deletes per-file skip notes (`*.failed`) under the video-thumb data dir.
     * Does not touch cached thumbs. Safe if the directory is missing.
     */
    fun clearFailureMarkers() {
        synchronized(folderThumbLock) { folderThumbStats.clear() }
        val directory = File(appCtx.applicationInfo.dataDir, "cache/video_thumb_cache")
        if (!directory.isDirectory) return
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".failed")) {
                file.delete()
            }
        }
    }

    fun cachedJpegIfPresent(source: VideoThumbnailSource): File? = cachedIfPresent(source)

    /**
     * Memory-only path for Compose first paint (no File I/O / StrictMode).
     * May be stale after LRU trim — [cachedIfPresent] revalidates on IO.
     */
    fun cachedPathIfKnown(source: VideoThumbnailSource): String? {
        for (identity in cacheIdentities(source)) {
            knownPresent[identity]?.let { return it }
        }
        return null
    }

    fun markAbsent(file: File) {
        val abs = file.absolutePath
        knownPresent.entries.removeIf { it.value == abs || it.value == file.path }
    }

    fun cachedIfPresent(source: VideoThumbnailSource): File? {
        val directory = cacheDirectory()
        for (identity in cacheIdentities(source)) {
            val key = sha256(identity)
            val webp = File(directory, "$key.${OriginDiskCache.THUMB_EXT}")
            if (isCachedThumb(webp)) {
                rememberPresent(identity, webp)
                return webp
            }
            val jpg = File(directory, "$key.${OriginDiskCache.THUMB_LEGACY_EXT}")
            if (isCachedThumb(jpg)) {
                rememberPresent(identity, jpg)
                return jpg
            }
        }
        return null
    }

    suspend fun getOrCreate(context: Context, source: VideoThumbnailSource): File? {
        val gen = browseGeneration.get()
        val job = currentCoroutineContext().job
        extractJobs[job] = gen
        try {
            ensureFolder(gen)
            return getOrCreateLocked(context, source, gen)
        } finally {
            extractJobs.remove(job, gen)
        }
    }

    /**
     * Admit one browse/library Compose extraction attempt into [getOrCreate].
     * Disk cache hits should run outside this so a full grid of cached thumbs
     * does not serialize. Publication also stays outside.
     * Scroll-away cancels the waiter and frees the permit.
     */
    suspend fun <T> withComposeExtractJob(block: suspend () -> T): T = composeExtractSemaphore.withPermit { block() }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun getOrCreateLocked(
        context: Context,
        source: VideoThumbnailSource,
        gen: Long,
    ): File? = withIOContext {
        ensureFolder(gen)
        if (!Settings.saveFileMarkers.value && leftoverMarkersCleared.compareAndSet(false, true)) {
            clearFailureMarkers()
        }
        val directory = cacheDirectory()
        val cacheKey = cacheKey(source)
        val folderKey = browseFolderKey.get()
        cachedIfPresent(source)?.let {
            noteFolderThumbSuccess(folderKey)
            return@withIOContext it
        }
        val target = File(directory, "$cacheKey.${OriginDiskCache.THUMB_EXT}")
        val failure = File(directory, "$cacheKey.v2.failed")
        if (shouldSkipFailed(failure)) {
            noteFolderThumbFailure(folderKey, source.cacheIdentity)
            return@withIOContext null
        }
        if (skipRestOfFolder(folderKey, failure)) return@withIOContext null
        if (source.isNetwork && !Settings.downloadNetworkVideoThumbs.value) {
            return@withIOContext null
        }
        if (skipIfPaused(privacyLogLabel(source))) return@withIOContext null
        if (!isVideoFileName(source.fileName)) return@withIOContext null

        val mutex = pathLocks.getOrPut(source.cacheIdentity) { Mutex() }
        mutex.withLock {
            cachedIfPresent(source)?.let { return@withLock it }
            if (shouldSkipFailed(failure)) {
                noteFolderThumbFailure(folderKey, source.cacheIdentity)
                return@withLock null
            }
            if (skipRestOfFolder(folderKey, failure)) return@withLock null
            if (source.isNetwork && !Settings.downloadNetworkVideoThumbs.value) {
                return@withLock null
            }
            if (skipIfPaused(privacyLogLabel(source))) return@withLock null
            // Library flatten / local browse: MediaStore already has a thumb cache.
            // Seed video_thumb_cache from it before MMR so a grid of hundreds of
            // files is not stuck on 3 native extractors + 24h failure markers.
            if (source is VideoThumbnailSource.Local &&
                ZipPaths.parse(source.path) == null &&
                isPlatformVideoThumbFileName(source.fileName) &&
                persistOsThumbnail(source, target)
            ) {
                failure.delete()
                rememberPresent(source.cacheIdentity, target)
                noteFolderThumbSuccess(folderKey)
                return@withLock target
            }
            val frame = try {
                ensureFolder(gen)
                extractThumbnailFrame(source, persistTarget = target, gen = gen)
            } catch (e: CancellationException) {
                throw e
            } catch (_: TransientVideoThumbException) {
                return@withLock null
            } catch (_: Throwable) {
                writeFailureMarker(failure)
                noteFolderThumbFailure(folderKey, source.cacheIdentity)
                return@withLock null
            }
            if (frame == null) {
                if (extractPaused.get()) return@withLock null
                writeFailureMarker(failure)
                noteFolderThumbFailure(folderKey, source.cacheIdentity)
                return@withLock null
            }
            if (!persistThumb(target, frame)) {
                return@withLock null
            }
            failure.delete()
            rememberPresent(source.cacheIdentity, target)
            noteFolderThumbSuccess(folderKey)
            target
        }
    }

    /** Local / SMB / WebDAV folder keys. Library and empty keys are not a folder skip. */
    private fun isBrowseFolderKey(folderKey: String): Boolean = folderKey.startsWith("local:") ||
        folderKey.startsWith("smb:") ||
        folderKey.startsWith("dav:")

    private fun skipRestOfFolder(folderKey: String, failure: File): Boolean {
        if (!isBrowseFolderKey(folderKey)) return false
        val skipped = synchronized(folderThumbLock) { folderThumbStats[folderKey]?.skipped == true }
        if (!skipped) return false
        writeFailureMarker(failure)
        return true
    }

    private fun noteFolderThumbSuccess(folderKey: String) {
        if (!isBrowseFolderKey(folderKey)) return
        synchronized(folderThumbLock) {
            val stats = folderThumbStats.getOrPut(folderKey) { FolderThumbStats() }
            stats.anySuccess = true
            stats.skipped = false
        }
    }

    private fun noteFolderThumbFailure(folderKey: String, identity: String) {
        if (!isBrowseFolderKey(folderKey) || identity.isEmpty()) return
        synchronized(folderThumbLock) {
            val stats = folderThumbStats.getOrPut(folderKey) { FolderThumbStats() }
            if (stats.anySuccess || !stats.failed.add(identity)) return
            stats.skipped = shouldSkipFolderAfterThumbFailures(stats.failed.size, stats.anySuccess)
        }
    }

    private class FolderThumbStats {
        val failed = HashSet<String>()
        var anySuccess = false
        var skipped = false
    }

    private fun persistThumb(target: File, frame: Bitmap): Boolean {
        val scaled = scale(frame)
        return try {
            val temporary = File(target.path + ".tmp." + System.nanoTime())
            val written = temporary.outputStream().buffered().use { output ->
                scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, output)
            }
            if (!written || !temporary.renameTo(target)) {
                temporary.delete()
                false
            } else {
                OriginDiskCache.scheduleTrim()
                true
            }
        } finally {
            if (scaled !== frame) scaled.recycle()
            frame.recycle()
        }
    }

    private fun shouldSkipFailed(failure: File): Boolean {
        if (!failure.isFile) return false
        if (!Settings.saveFileMarkers.value) {
            failure.delete()
            return false
        }
        if (System.currentTimeMillis() - failure.lastModified() < FAILURE_RETRY_MS) {
            return true
        }
        failure.delete()
        return false
    }

    private fun writeFailureMarker(failure: File) {
        if (!Settings.saveFileMarkers.value) return
        runCatching { failure.createNewFile() }
    }

    private fun isCachedThumb(target: File): Boolean = target.isFile && target.length() > 0L

    private fun rememberPresent(identity: String, file: File) {
        knownPresent[identity] = file.absolutePath
    }

    private fun cacheIdentities(source: VideoThumbnailSource): List<String> = when (source) {
        is VideoThumbnailSource.Local ->
            localVideoPathAliases(source.path).map { "v1:local:$it" }
        else -> listOf(source.cacheIdentity)
    }

    /**
     * Copy a MediaStore/OS video thumb into [video_thumb_cache] when it is not a
     * black first frame. Binder IPC — does not occupy the MMR decode pool.
     */
    private fun persistOsThumbnail(source: VideoThumbnailSource.Local, target: File): Boolean {
        val uri = localVideoContentUri(source.path) ?: return false
        val frame = runCatching {
            appCtx.contentResolver.loadThumbnail(uri, Size(EDGE_PX, EDGE_PX), null)
        }.getOrNull() ?: return false
        if (visibleSampleCount(frame) < MIN_VISIBLE_SAMPLES) {
            frame.recycle()
            return false
        }
        return persistThumb(target, frame)
    }

    private fun localVideoContentUri(path: String): Uri? {
        if (path.isBlank() || ZipPaths.parse(path) != null) return null
        val okio = path.toPath()
        if (okio.isMediaStorePath()) {
            return MediaStoreFs.resolveContentUri(okio)
        }
        if (path.contains("content:")) {
            return runCatching { okio.toUri() }.getOrNull()
        }
        val ms = filesystemToMediaStorePath(path) ?: return null
        return MediaStoreFs.resolveContentUri(ms.toPath())
    }

    /**
     * Index-first for every source: [KeyframeThumbnailer] parses MP4/MOV, MKV/WebM or
     * TS/M2TS and fetches exactly one keyframe per seek target. Containers it does not
     * index fall back to [MediaMetadataRetriever]: the platform path for local files, an
     * offline head(+tail) snapshot for remote ones (never MMR over a live remote handle).
     *
     * @param persistTarget when an MMR waiter is cancelled/timed out but native still
     * returns a frame, write WebP here so the next visit is a disk hit.
     */
    private suspend fun extractThumbnailFrame(
        source: VideoThumbnailSource,
        persistTarget: File,
        gen: Long,
    ): Bitmap? {
        if (skipIfPaused(privacyLogLabel(source))) return null
        ensureFolder(gen)
        return when (source) {
            is VideoThumbnailSource.Local -> {
                val zipMember = ZipPaths.parse(source.path)
                if (zipMember != null) {
                    val (zipAbs, member) = zipMember
                    val zip = openLocalArchiveByteSource(zipAbs.toPath()) ?: return null
                    val memberSrc = ZipMemberByteSource.open(
                        zip,
                        member,
                        ownsZip = true,
                        prefixCap = ZipMemberByteSource.DEFLATE_PREFIX_CAP,
                    ) ?: run {
                        runCatching { zip.close() }
                        return null
                    }
                    extractRemoteFrame(memberSrc, source, persistTarget, gen, localArchiveGate)
                } else {
                    // Same extract slots as MMR — unbounded keyframe index/decode
                    // from dozens of Compose cells was still possible before admission.
                    extractSemaphore.withPermit {
                        when (val result = extractLocalKeyframe(source, gen)) {
                            is KeyframeThumbnailer.Result.Frame -> return@withPermit result.bitmap
                            KeyframeThumbnailer.Result.Transient -> throw TransientVideoThumbException()
                            is KeyframeThumbnailer.Result.Failed -> if (!result.allowLocalFallback) return@withPermit null
                            KeyframeThumbnailer.Result.Unsupported -> Unit
                        }
                        ensureFolder(gen)
                        if (isPlatformVideoThumbFileName(source.fileName)) extractLocalFrame(source, persistTarget) else null
                    }
                }
            }
            is VideoThumbnailSource.Smb -> {
                val smb = SmbRepository.load(source.sourceId) ?: error("SMB source missing")
                val raw = SmbArchiveByteSource(
                    source = smb,
                    password = SmbPasswordStore.get(source.sourceId),
                    remoteRelativeFile = source.remoteRelativeFile,
                    pipeline = false,
                    readahead = false,
                    yieldable = true,
                )
                extractRemoteFrame(raw, source, persistTarget, gen, smbGate)
            }
            is VideoThumbnailSource.WebDav -> {
                val webDav = WebDavRepository.load(source.sourceId) ?: error("WebDAV source missing")
                val raw = WebDavArchiveByteSource(
                    source = webDav,
                    password = WebDavPasswordStore.get(source.sourceId),
                    remoteRelativeFile = source.remoteRelativeFile,
                    pipeline = false,
                    readahead = false,
                )
                extractRemoteFrame(raw, source, persistTarget, gen, webDavGate)
            }
        }
    }

    private val smbGate = object : FetchGate {
        override suspend fun <T> withSlot(block: suspend () -> T): T = SmbCache.withBrowseThumbFetchSlot(block)
    }

    private val webDavGate = object : FetchGate {
        override suspend fun <T> withSlot(block: suspend () -> T): T = WebDavCache.withBrowseThumbFetchSlot(block)
    }

    private val localArchiveGate = object : FetchGate {
        override suspend fun <T> withSlot(block: suspend () -> T): T = probeSemaphore.withPermit { block() }
    }

    /** Preserve the decoder result so unsafe tracks cannot fall through to MMR. */
    private suspend fun extractLocalKeyframe(source: VideoThumbnailSource.Local, gen: Long): KeyframeThumbnailer.Result {
        val raw = withIOContext { openLocalArchiveByteSource(source.path.toPath()) } ?: return KeyframeThumbnailer.Result.Unsupported
        try {
            return extractKeyframe(raw, source, FetchGate.None)
        } finally {
            runCatching { raw.close() }
            ensureFolder(gen)
        }
    }

    private suspend fun extractKeyframe(
        raw: ArchiveByteSource,
        source: VideoThumbnailSource,
        gate: FetchGate,
    ): KeyframeThumbnailer.Result = KeyframeThumbnailer.extract(
        raw = raw,
        label = privacyLogLabel(source),
        maxEdge = EDGE_PX,
        gate = gate,
        score = ::visibleSampleCount,
        goodScore = MIN_VISIBLE_SAMPLES,
        softwareOnly = !isPlatformVideoThumbFileName(source.fileName),
    )

    /**
     * SMB / WebDAV / ZIP member. Keyframe path first; an indexed container the sniffer
     * does not recognize uses an offline snapshot for MMR. Legacy and Hi10P files skip MMR. Closes [raw].
     */
    private suspend fun extractRemoteFrame(
        raw: ArchiveByteSource,
        source: VideoThumbnailSource,
        persistTarget: File,
        gen: Long,
        gate: FetchGate,
    ): Bitmap? {
        try {
            if (raw.isRandomAccess) {
                when (val result = extractKeyframe(raw, source, gate)) {
                    is KeyframeThumbnailer.Result.Frame -> return result.bitmap
                    is KeyframeThumbnailer.Result.Failed -> return null
                    KeyframeThumbnailer.Result.Transient -> throw TransientVideoThumbException()
                    KeyframeThumbnailer.Result.Unsupported -> Unit
                }
                ensureFolder(gen)
            }
            if (!isPlatformVideoThumbFileName(source.fileName)) return null
            val snapshot = gate.withSlot { fetchProbeSnapshot(raw, source) } ?: return null
            ensureFolder(gen)
            return extractSemaphore.withPermit { decodeSnapshot(snapshot, source, persistTarget) }
        } finally {
            runCatching { raw.close() }
        }
    }

    /**
     * Pull probe bytes then close [raw] before native decode.
     * Runs on [probePool]; stuck SMB read is unblocked via [ArchiveByteSource.close].
     * Waiter timeout **or** cancel abandons the worker and counts it so permits are not
     * reused under still-running I/O (leave-folder / scroll-away pile-up).
     */
    private suspend fun fetchProbeSnapshot(
        raw: ArchiveByteSource,
        source: VideoThumbnailSource,
    ): ProbeSnapshot? {
        val fileName = source.fileName
        val done = CompletableDeferred<ProbeSnapshot?>()
        val task = Runnable {
            try {
                done.complete(buildProbeSnapshot(raw, fileName))
            } catch (_: Throwable) {
                done.complete(null)
            } finally {
                runCatching { raw.close() }
            }
        }
        try {
            probePool.execute(task)
        } catch (_: RejectedExecutionException) {
            logcat("VideoThumb") {
                "probe pool full (${privacyLogLabel(source)}) active=${probePool.activeCount}"
            }
            runCatching { raw.close() }
            throw TransientVideoThumbException()
        }
        return try {
            withTimeout(PROBE_IO_TIMEOUT_MS) { done.await() }
        } catch (e: TimeoutCancellationException) {
            // Close remote to unblock stuck read; pool thread frees when worker finally runs.
            runCatching { raw.close() }
            logcat("VideoThumb") {
                "probe timeout ${PROBE_IO_TIMEOUT_MS}ms (${privacyLogLabel(source)}) — " +
                    "abandon waiter (active=${probePool.activeCount})"
            }
            throw TransientVideoThumbException()
        } catch (e: CancellationException) {
            runCatching { raw.close() }
            logcat("VideoThumb") {
                "probe cancel (${privacyLogLabel(source)}) — abandon waiter " +
                    "(active=${probePool.activeCount})"
            }
            throw e
        }
    }

    /**
     * Build an offline snapshot then close [raw] (caller/worker).
     * TS → contiguous head; else head+tail so trailing `moov` stays at its real offset.
     */
    private fun buildProbeSnapshot(raw: ArchiveByteSource, fileName: String): ProbeSnapshot? {
        val size = raw.size
        if (size <= 0L) return null
        val sequential = isMpegTsVideoName(fileName) || !raw.isRandomAccess
        val headCap = if (sequential) PROBE_TS_HEAD_BYTES else PROBE_HEAD_BYTES
        val headLen = minOf(headCap.toLong(), size).toInt()
        val head = readPrefix(raw, 0L, headLen)
        if (head.isEmpty()) return null
        val ts = sequential || looksLikeMpegTs(head)
        if (ts || size <= head.size) {
            return ProbeSnapshot(
                mode = ProbeMode.ContiguousHead,
                fileSize = head.size.toLong(),
                head = head,
                tail = null,
            )
        }
        val tailLen = minOf(PROBE_TAIL_BYTES.toLong(), size - head.size).toInt()
        val tail = readPrefix(raw, size - tailLen, tailLen)
        return ProbeSnapshot(
            mode = ProbeMode.HeadAndTail,
            fileSize = size,
            head = head,
            tail = tail.takeIf { it.isNotEmpty() },
        )
    }

    private fun readPrefix(source: ArchiveByteSource, offset: Long, max: Int): ByteArray {
        val buf = ByteArray(max)
        var filled = 0
        while (filled < max) {
            val n = source.readAt(offset + filled, buf, filled, max - filled)
            if (n <= 0) break
            filled += n
        }
        return if (filled == max) buf else buf.copyOf(filled)
    }

    private suspend fun decodeSnapshot(
        snapshot: ProbeSnapshot,
        source: VideoThumbnailSource,
        persistTarget: File,
    ): Bitmap? {
        val label = privacyLogLabel(source)
        return when (snapshot.mode) {
            ProbeMode.ContiguousHead -> {
                val tmp = File(cacheDirectory(), "mmr-${System.nanoTime()}.bin")
                try {
                    tmp.outputStream().use { it.write(snapshot.head) }
                    decodeFrameWatchdog(
                        label = label,
                        timeoutMs = DECODE_TIMEOUT_MS,
                        setDataSource = { it.setDataSource(tmp.absolutePath) },
                        getFrame = { cancelled ->
                            selectKeyframeFrame(
                                preferEarlyOnly = true,
                                cancelled = cancelled,
                                knownSizeBytes = source.knownSizeBytes.takeIf { it > 0L }
                                    ?: snapshot.fileSize,
                            )
                        },
                        cleanup = { tmp.delete() },
                        persistTarget = persistTarget,
                    )
                } catch (e: Throwable) {
                    tmp.delete()
                    throw e
                }
            }
            ProbeMode.HeadAndTail -> {
                // Offline MDS — mid-file holes are zeros. Still pass listing size so
                // large files try 30s first when random access is available (local);
                // network sparse MDS keeps early-only to avoid NULL/hangs into holes.
                val data = ProbeMediaDataSource(snapshot.fileSize, snapshot.head, snapshot.tail)
                val sizeHint = source.knownSizeBytes.takeIf { it > 0L } ?: snapshot.fileSize
                decodeFrameWatchdog(
                    label = label,
                    timeoutMs = DECODE_TIMEOUT_MS,
                    setDataSource = { it.setDataSource(data) },
                    getFrame = { cancelled ->
                        selectKeyframeFrame(
                            preferEarlyOnly = true,
                            cancelled = cancelled,
                            knownSizeBytes = sizeHint,
                        )
                    },
                    persistTarget = persistTarget,
                )
            }
        }
    }

    /** Local files go through the platform path — full random access. */
    private suspend fun extractLocalFrame(
        source: VideoThumbnailSource.Local,
        persistTarget: File,
    ): Bitmap? {
        val label = privacyLogLabel(source)
        if (skipIfPaused(label)) return null
        val file = File(source.path)
        if (source.path.startsWith('/') && file.isFile) {
            return decodeFrameWatchdog(
                label = label,
                timeoutMs = DECODE_TIMEOUT_MS,
                setDataSource = { it.setDataSource(file.absolutePath) },
                getFrame = { cancelled ->
                    selectKeyframeFrame(
                        preferEarlyOnly = false,
                        cancelled = cancelled,
                        knownSizeBytes = source.resolvedSizeBytes(),
                    )
                },
                persistTarget = persistTarget,
            )
        }
        val pfd = source.path.toPath().openFileDescriptor("r")
        val length = pfd.statSize.coerceAtLeast(0L)
        return decodeFrameWatchdog(
            label = label,
            timeoutMs = DECODE_TIMEOUT_MS,
            setDataSource = { it.setDataSource(pfd.fileDescriptor, 0L, length) },
            getFrame = { cancelled ->
                selectKeyframeFrame(
                    preferEarlyOnly = false,
                    cancelled = cancelled,
                    knownSizeBytes = source.knownSizeBytes.takeIf { it > 0L } ?: length,
                )
            },
            cleanup = { runCatching { pfd.close() } },
            persistTarget = persistTarget,
        )
    }

    private fun VideoThumbnailSource.Local.resolvedSizeBytes(): Long = knownSizeBytes.takeIf { it > 0L } ?: File(path).length()

    /**
     * Logcat identity only: extension + short hash of [VideoThumbnailSource.cacheIdentity].
     * Never full path or display name. Example: `mts#a1b2c3d4`
     */
    private fun privacyLogLabel(source: VideoThumbnailSource): String {
        val ext = source.fileName
            .substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .take(8)
            .ifEmpty { "bin" }
        return "$ext#${sha256(source.cacheIdentity).take(8)}"
    }

    private fun cacheKey(source: VideoThumbnailSource): String = sha256(source.cacheIdentity)

    /**
     * Keyframe seeks ([MediaMetadataRetriever.OPTION_CLOSEST_SYNC]):
     * - Default / small files: **2s → 30s → 0**
     * - [knownSizeBytes] > 100 MiB: **2:00 → 30s → 2s → 0**
     *
     * @param preferEarlyOnly Snapshot / TS path: only early seeks (sparse holes).
     * @param cancelled Waiter timeout/cancel — stop between seeks so the pool thread frees.
     */
    private fun MediaMetadataRetriever.selectKeyframeFrame(
        preferEarlyOnly: Boolean,
        cancelled: AtomicBoolean? = null,
        knownSizeBytes: Long = 0L,
    ): Bitmap? {
        val deadline = System.nanoTime() + SEEK_BUDGET_MS * 1_000_000L
        var best: Bitmap? = null
        var bestScore = -1
        fun consider(candidate: Bitmap?) {
            if (candidate == null) return
            val score = visibleSampleCount(candidate)
            if (score > bestScore) {
                best?.recycle()
                best = candidate
                bestScore = score
            } else {
                candidate.recycle()
            }
        }
        fun syncAt(timeUs: Long): Boolean {
            if (cancelled?.get() == true) return false
            if (System.nanoTime() >= deadline) return false
            consider(
                runCatching {
                    getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull(),
            )
            return cancelled?.get() != true
        }

        val durationUs = runCatching {
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?.times(1_000L)
        }.getOrNull()
        val lastUs = durationUs?.minus(1_000L)?.coerceAtLeast(0L)

        fun clamp(targetUs: Long): Long {
            if (lastUs == null) return targetUs
            return minOf(targetUs, lastUs)
        }

        fun trySeek(timeUs: Long): Boolean {
            if (!syncAt(clamp(timeUs))) return false
            return bestScore < MIN_VISIBLE_SAMPLES
        }

        val large = knownSizeBytes > LARGE_FILE_BYTES
        if (preferEarlyOnly) {
            // Sparse snapshot / TS: only early times that may exist in the head.
            if (!trySeek(KEYFRAME_2S_US)) return best
            syncAt(0L)
            return best
        }

        if (large) {
            // >100 MiB: 2:00 → 30s → 2s → 0
            if (!trySeek(KEYFRAME_2M_US)) return best
            if (!trySeek(KEYFRAME_30S_US)) return best
            if (!trySeek(KEYFRAME_2S_US)) return best
        } else {
            // Small: 2s → 30s → 0
            if (!trySeek(KEYFRAME_2S_US)) return best
            if (!trySeek(KEYFRAME_30S_US)) return best
        }
        syncAt(0L)
        return best
    }

    private fun visibleSampleCount(bitmap: Bitmap): Int = runCatching {
        var visible = 0
        for (sampleY in 0 until SAMPLE_GRID) {
            val y = (sampleY * bitmap.height / SAMPLE_GRID).coerceAtMost(bitmap.height - 1)
            for (sampleX in 0 until SAMPLE_GRID) {
                val x = (sampleX * bitmap.width / SAMPLE_GRID).coerceAtMost(bitmap.width - 1)
                val color = bitmap.getPixel(x, y)
                val luma = 77 * android.graphics.Color.red(color) +
                    150 * android.graphics.Color.green(color) +
                    29 * android.graphics.Color.blue(color) shr 8
                if (luma >= BLACK_LUMA) visible++
            }
        }
        visible
    }.getOrDefault(MIN_VISIBLE_SAMPLES)

    /**
     * MMR [getFrameAtTime] / [setDataSource] are blocking native calls into
     * `media.extractor`. Coroutine [withTimeout] cannot abort them.
     *
     * Decode on the bounded [decodePool] so the permit is released on timeout.
     * **Do not** [MediaMetadataRetriever.release] from the waiter — that leaves
     * `mediaex` at 100% CPU until reboot. The worker [release]s after native returns.
     */
    private suspend fun decodeFrameWatchdog(
        label: String,
        timeoutMs: Long,
        setDataSource: (MediaMetadataRetriever) -> Unit,
        getFrame: MediaMetadataRetriever.(cancelled: AtomicBoolean) -> Bitmap?,
        cleanup: () -> Unit = {},
        /** Called immediately on waiter timeout/cancel (must not release MMR). */
        onAbandon: () -> Unit = {},
        /** If the waiter is gone but native still returns a frame, write JPEG here. */
        persistTarget: File? = null,
    ): Bitmap? {
        val cancelled = AtomicBoolean(false)
        val retriever = MediaMetadataRetriever()
        val done = CompletableDeferred<Bitmap?>()
        val task = Runnable {
            try {
                setDataSource(retriever)
                val frame = getFrame(retriever, cancelled)
                if (!done.complete(frame)) {
                    // Waiter already timed out / cancelled — still cache a good frame.
                    if (frame != null && persistTarget != null && visibleSampleCount(frame) > 0) {
                        runCatching {
                            persistThumb(persistTarget, frame) // recycles [frame]
                            logcat("VideoThumb") { "late persist ($label)" }
                        }
                    } else {
                        frame?.recycle()
                    }
                }
            } catch (e: Throwable) {
                if (!done.complete(null)) {
                    logcat("VideoThumb") { "mmr late ($label): ${e.message}" }
                }
            } finally {
                runCatching { retriever.release() }
                runCatching { cleanup() }
            }
        }
        try {
            decodePool.execute(task)
        } catch (_: RejectedExecutionException) {
            logcat("VideoThumb") {
                "decode pool full ($label) active=${decodePool.activeCount}/$MAX_DECODE_THREADS"
            }
            runCatching { retriever.release() }
            runCatching { cleanup() }
            throw TransientVideoThumbException()
        }
        return try {
            withTimeout(timeoutMs) { done.await() }
        } catch (e: TimeoutCancellationException) {
            cancelled.set(true)
            runCatching { onAbandon() }
            logcat("VideoThumb") {
                "mmr timeout ${timeoutMs}ms ($label) — abandon waiter " +
                    "(active=${decodePool.activeCount})"
            }
            throw TransientVideoThumbException()
        } catch (e: CancellationException) {
            cancelled.set(true)
            runCatching { onAbandon() }
            logcat("VideoThumb") {
                "mmr cancel ($label) — abandon waiter (active=${decodePool.activeCount})"
            }
            throw e
        }
    }

    private fun scale(bitmap: Bitmap): Bitmap {
        val edge = EDGE_PX
        val largest = maxOf(bitmap.width, bitmap.height)
        if (largest <= edge) return bitmap
        val factor = edge.toFloat() / largest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * factor).toInt().coerceAtLeast(1),
            (bitmap.height * factor).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/** First this many distinct covers fail, and none succeeded: skip the rest of that folder. */
internal const val FOLDER_THUMB_FAILS_BEFORE_SKIP = 3

internal fun shouldSkipFolderAfterThumbFailures(failures: Int, anySuccess: Boolean): Boolean = !anySuccess && failures >= FOLDER_THUMB_FAILS_BEFORE_SKIP

/** Pool-full / timeout / leave-folder — retry next compose, do not write `.failed`. */
private class TransientVideoThumbException : Exception()

/**
 * Local video paths that should share a [VideoThumbnail] disk identity.
 * Library flatten stores `mediastore:/…`; folder browse often uses `/storage/emulated/0/…`.
 */
internal fun localVideoPathAliases(path: String): List<String> {
    val out = LinkedHashSet<String>()
    if (path.isNotBlank()) out += path
    filesystemToMediaStorePath(path)?.let { out += it }
    mediaStoreToFilesystemPath(path)?.let { out += it }
    if (path.contains("content:")) {
        runCatching { tryConvertSafPathToMediaStore(path.toPath())?.toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { out += it }
    }
    return out.toList()
}

internal fun filesystemToMediaStorePath(path: String): String? {
    val full = path.replace('\\', '/').removePrefix("file://")
    if (full.startsWith("mediastore:")) return null
    val prefixes = listOf(
        "/storage/emulated/0/",
        "/storage/self/primary/",
        "/sdcard/",
        "/mnt/sdcard/",
    )
    for (prefix in prefixes) {
        if (full.startsWith(prefix, ignoreCase = true)) {
            val rel = full.substring(prefix.length).trim('/')
            if (rel.isEmpty()) return null
            return "$MEDIASTORE_PATH_ROOT$rel"
        }
    }
    return null
}

internal fun mediaStoreToFilesystemPath(path: String): String? {
    if (!path.startsWith("mediastore:")) return null
    val rel = path.removePrefix("mediastore:").trimStart('/')
    if (rel.isEmpty()) return null
    return "/storage/emulated/0/$rel"
}

private enum class ProbeMode {
    /** Truncated real bytes; [ProbeSnapshot.fileSize] == head size. For MPEG-TS. */
    ContiguousHead,

    /** Head at 0 + tail at EOF; [ProbeSnapshot.fileSize] = full remote size (MP4 moov). */
    HeadAndTail,
}

private class ProbeSnapshot(
    val mode: ProbeMode,
    val fileSize: Long,
    val head: ByteArray,
    val tail: ByteArray?,
)

/**
 * Head at 0, tail at EOF, [fileSize] so `moov`-at-end stays at its real offset.
 * Mid-file holes are zeros. Used only after the remote is closed.
 */
private class ProbeMediaDataSource(
    private val fileSize: Long,
    private val head: ByteArray,
    private val tail: ByteArray?,
) : android.media.MediaDataSource() {
    override fun getSize(): Long = fileSize

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = readVideoThumbProbe(fileSize, head, tail, position, buffer, offset, size)

    override fun close() {}
}

/** Copy one [MediaDataSource.readAt] window from a head+tail probe (unit tests / offline MDS). */
internal fun readVideoThumbProbe(
    fileSize: Long,
    head: ByteArray,
    tail: ByteArray?,
    position: Long,
    buffer: ByteArray,
    offset: Int,
    size: Int,
): Int {
    if (position < 0L || position >= fileSize) return -1
    if (size <= 0) return 0
    val want = minOf(size.toLong(), fileSize - position).toInt()
    val tailStart = if (tail != null) fileSize - tail.size else fileSize
    var copied = 0
    while (copied < want) {
        val pos = position + copied
        val dest = offset + copied
        val remaining = want - copied
        when {
            pos < head.size -> {
                val n = minOf(remaining, head.size - pos.toInt())
                System.arraycopy(head, pos.toInt(), buffer, dest, n)
                copied += n
            }
            pos >= tailStart && tail != null -> {
                val tailOff = (pos - tailStart).toInt()
                val n = minOf(remaining, tail.size - tailOff)
                System.arraycopy(tail, tailOff, buffer, dest, n)
                copied += n
            }
            else -> {
                val n = minOf(remaining.toLong(), tailStart - pos).toInt()
                buffer.fill(0, dest, dest + n)
                copied += n
            }
        }
    }
    return copied
}

internal fun isMpegTsVideoName(name: String): Boolean {
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext == "ts" || ext == "m2ts" || ext == "mts"
}

/** MPEG-TS packets start with sync byte 0x47 every 188 (or 192 Blu-ray) bytes. */
internal fun looksLikeMpegTs(head: ByteArray): Boolean {
    if (head.size < 188 * 3) return false
    fun syncAt(packet: Int, stride: Int): Boolean {
        var i = 0
        while (i < 3) {
            val off = i * stride
            if (off >= head.size || head[off] != 0x47.toByte()) return false
            i++
        }
        return true
    }
    return syncAt(0, 188) || syncAt(0, 192)
}
