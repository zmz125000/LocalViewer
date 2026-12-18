package com.hippo.ehviewer.smb

import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.util.logcat
import com.hierynomus.smbj.share.File
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.ReadAheadArchiveByteSource
import com.hippo.ehviewer.library.RemoteArchiveOpen
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.openZipContainedFileSource
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Random-access SMB archive source for stream open.
 *
 * Holds **one** open file for the reader session and wraps it in
 * [ReadAheadArchiveByteSource] for sequential/random windowing.
 *
 * - Default: [SmbGateway.withOpenFile] on the **shared host pool** (browse/reader).
 *   Pool is dropped on app [Lifecycle.Event.ON_STOP].
 * - [stickySession] = true: [SmbGateway.withStickyOpenFile] — dedicated TCP outside the
 *   browse pool so external FUSE viewers keep working after LocalViewer backgrounds.
 * - [httpStickyPool] = true: same sticky TCP but limited by [SmbGateway] HTTP sticky pool
 *   (cap 4); used for loopback HTTP external video.
 *
 * Reconnects when the share dies under us so a later resume does not stick on
 * "DiskShare has already been closed".
 */
class SmbArchiveByteSource(
    source: SmbSourceEntity,
    password: String,
    remoteRelativeFile: String,
    /**
     * Solid / TAR chunk: always fixed sequential windows so traffic stays saturated
     * while decompress/parse runs.
     */
    preferSequential: Boolean = false,
    /** Pipeline next fixed window (reader solid/TAR). Off for cover thumbs. */
    pipeline: Boolean = true,
    /** Fixed window size (default 8 MiB). */
    sequentialWindow: Int = ReadAheadArchiveByteSource.SEQUENTIAL_WINDOW,
    /**
     * Dedicated session outside the shared pool (survives app background).
     * Use for [com.hippo.ehviewer.provider.StreamDocumentProvider] / external apps.
     */
    stickySession: Boolean = false,
    /**
     * When true with [stickySession], use the capped HTTP sticky pool ([SmbGateway.withHttpStickyOpenFile]).
     */
    httpStickyPool: Boolean = false,
    /**
     * If [httpStickyPool]: wait for a free slot. Always true — one video, one lane.
     */
    httpStickyWait: Boolean = true,
    /**
     * When known (e.g. external PDF registration), skip a separate size open before
     * the first [readAt]. Must match the remote file.
     */
    knownSize: Long = -1L,
    /**
     * This handle belongs to a [SmbGateway.beginVideoPlay] generation. A newer play
     * leaves this TCP and file open; the next video multiplexes on the same session.
     * PDF / non-video FUSE must leave this false.
     */
    videoPlay: Boolean = false,
    /**
     * Browse-pool cover / video-thumb I/O. Interactive reader or a new play can cancel
     * this borrow so it retries after they take the slot. Sticky sessions ignore this.
     */
    yieldable: Boolean = false,
    /**
     * Windowed readahead for sequential archive parsing. Off when a higher layer
     * (e.g. [com.hippo.ehviewer.library.BlockCacheArchiveByteSource]) owns caching.
     */
    readahead: Boolean = true,
    readTimeoutMs: Long? = null,
) : ArchiveByteSource {
    // Only plain sticky files opt in; ZIP members and browse/reader retain their windows.
    internal val videoReadWindowBytes: Int = if (videoPlay && stickySession && !readahead && ZipAsDirListing.zipMemberPath(remoteRelativeFile) == null) {
        8 * 1024 * 1024
    } else {
        4 * 1024 * 1024
    }

    private val raw: KeepOpenSmbFileSource?
    private val inner: ArchiveByteSource

    init {
        val zipMember = ZipAsDirListing.zipMemberPath(remoteRelativeFile)
        if (zipMember != null) {
            val (zipRel, memberRel) = zipMember
            raw = null
            inner = openZipContainedFileSource("smb:${source.id}:$zipRel", memberRel) {
                // Honor the outer flags. Video already windows in VideoDirectLink
                // (2 MiB × 28). Forcing readahead here slides a 16 MiB array on every
                // inflater/64 KiB ZIP read → LOS GC storm and 4K never starts.
                SmbArchiveByteSource(
                    source = source,
                    password = password,
                    remoteRelativeFile = zipRel,
                    pipeline = pipeline,
                    yieldable = yieldable,
                    stickySession = stickySession,
                    httpStickyPool = httpStickyPool,
                    httpStickyWait = httpStickyWait,
                    videoPlay = videoPlay,
                    readahead = readahead,
                    readTimeoutMs = readTimeoutMs,
                )
            }
        } else {
            val smb = KeepOpenSmbFileSource(
                source,
                password,
                remoteRelativeFile,
                stickySession,
                httpStickyPool,
                httpStickyWait,
                knownSize,
                videoPlay,
                yieldable,
                readTimeoutMs,
            )
            raw = smb
            inner = if (readahead) {
                ReadAheadArchiveByteSource(
                    inner = smb,
                    sequentialWindow = sequentialWindow,
                    preferSequential = preferSequential,
                    pipeline = pipeline,
                )
            } else {
                smb
            }
        }
    }

    override val size: Long get() = inner.size

    override val isRandomAccess: Boolean get() = inner.isRandomAccess

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = inner.readAt(offset, buf, off, len)

    override fun prefetchReadAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = inner.prefetchReadAt(offset, buf, off, len)

    override fun warm(offset: Long, length: Int) = inner.warm(offset, length)

    override fun dropQueuedReads() {
        raw?.dropQueuedReads()
        // Zip-as-dir: [raw] is null; the keep-open handle lives under [inner]
        // ([ZipMemberByteSource] → nested [SmbArchiveByteSource]).
        if (raw == null) inner.dropQueuedReads()
    }

    /** Re-open the remote handle after the browse pool's TCP died in the background. */
    override fun requestReconnect() {
        raw?.requestReconnect()
        if (raw == null) inner.requestReconnect()
    }

    override fun close() = inner.close()
}

/**
 * Single open handle + looped reads. No readahead (see [ReadAheadArchiveByteSource]).
 * All I/O is serialized on a worker that owns the pool borrow for the session.
 * Worker **reconnects** if the share/session dies under us.
 *
 * [close] completes [sizeReady] so cancellation during open cannot wait forever.
 */
private class KeepOpenSmbFileSource(
    private val source: SmbSourceEntity,
    private val password: String,
    remoteRelativeFile: String,
    private val stickySession: Boolean = false,
    private val httpStickyPool: Boolean = false,
    private val httpStickyWait: Boolean = true,
    knownSize: Long = -1L,
    private val videoPlay: Boolean = false,
    private val yieldable: Boolean = false,
    private val readTimeoutMs: Long? = null,
) : ArchiveByteSource {
    private val remote = RemoteArchiveOpen.normalizeRemoteRelative(remoteRelativeFile)

    /** Play generation at open. A later share switch must not be stolen back by this file. */
    private val videoEpoch = if (videoPlay) SmbGateway.currentVideoPlayEpoch() else null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val closed = AtomicBoolean(false)
    private val httpStickyLease = if (stickySession && httpStickyPool) {
        SmbGateway.newHttpStickyLease()
    } else {
        null
    }

    /** Active handle so close/deadline cancellation interrupts a blocking smbj read. */
    private val activeFile = AtomicReference<File?>(null)

    // A half-open TCP can hang CREATE before there is a file handle to invalidate.
    private val playbackShare = AtomicReference<com.hierynomus.smbj.share.DiskShare?>(null)

    private fun expireRead() {
        if (closed.get()) return
        playbackShare.getAndSet(null)?.let { SmbGateway.invalidateSticky(it) }
        close()
    }

    private val sizeReady = CompletableDeferred<Long>().also { deferred ->
        if (knownSize > 0L) deferred.complete(knownSize)
    }
    private val ops = Channel<Op>(capacity = 64)

    /** Seek / player / header reads. Sticky mode starts these without waiting for [ops]. */
    private val urgent = Channel<Op>(capacity = 64, onUndeliveredElement = { it.result.complete(-1) })

    /** Opens/reopens the remote handle only when size/read demand exists. */
    private val demand = Channel<Unit>(capacity = Channel.CONFLATED)
    private val worker: Job

    private data class Op(
        val offset: Long,
        val buf: ByteArray,
        val off: Int,
        val len: Int,
        val result: CompletableDeferred<Int>,
        val cancel: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
    )

    init {
        worker = scope.launch {
            val job = coroutineContext[Job]!!
            val cancelClose = job.closeFileOnCancelling(activeFile)
            try {
                while (isActive && !closed.get()) {
                    if (demand.receiveCatching().getOrNull() == null) break
                    var openAttempts = 0
                    try {
                        while (isActive && !closed.get()) {
                            var opened = false
                            try {
                                // Sticky: dedicated TCP for FUSE/external viewers (not ON_STOP pool).
                                // Default: shared host pool for in-app reader/cover.
                                fun drain(file: com.hierynomus.smbj.share.File, fileSize: Long) {
                                    armSmbFileForCancelClose(job, activeFile, file)
                                    opened = true
                                    try {
                                        if (closed.get() || !job.isActive) {
                                            activeFile.getAndSet(null)?.let { leftover ->
                                                SmbAsyncClose.run { leftover.close() }
                                            }
                                            return
                                        }
                                        if (!sizeReady.isCompleted) sizeReady.complete(fileSize)
                                        // Blocking drain: open-file callback is not a suspend lambda.
                                        // Sticky sessions idle-ping so NAS/NAT idle timeouts do not kill the
                                        // handle during player buffer periods (external video can pause I/O
                                        // for minutes while still holding the Fuse FD).
                                        runBlocking {
                                            suspend fun handle(op: Op) {
                                                demand.tryReceive()
                                                if (closed.get()) {
                                                    op.result.complete(-1)
                                                    return
                                                }
                                                try {
                                                    if (op.cancel.get()) {
                                                        op.result.complete(-1)
                                                        return
                                                    }
                                                    if (stickySession) SmbGateway.noteStickyRead(file.diskShare)
                                                    op.result.complete(
                                                        readFullyWithRetry(
                                                            file,
                                                            op.offset,
                                                            op.buf,
                                                            op.off,
                                                            op.len,
                                                            rolling = stickySession && videoPlay,
                                                        ) { op.cancel.get() },
                                                    )
                                                } catch (e: Throwable) {
                                                    if (stickySession && !closed.get() && !op.cancel.get() && isSmbReadFailure(e)) {
                                                        SmbGateway.invalidateSticky(file.diskShare)
                                                    }
                                                    if (!isSmbExpectedCloseError(e)) logcat("SmbArchive", e)
                                                    if (closed.get() || isSmbExpectedCloseError(e)) {
                                                        op.result.complete(-1)
                                                    } else {
                                                        op.result.completeExceptionally(e)
                                                    }
                                                    if (isSmbExpectedCloseError(e) || closed.get() || (stickySession && (isSmbReadFailure(e) || isSmbTransientConnectFailure(e)))) throw e
                                                }
                                            }
                                            suspend fun runBatch(first: Op) {
                                                val batch = ArrayList<Op>(READ_PIPELINE)
                                                batch.add(first)
                                                while (batch.size < READ_PIPELINE) {
                                                    batch.add(ops.tryReceive().getOrNull() ?: break)
                                                }
                                                if (batch.size == 1) {
                                                    handle(batch[0])
                                                    return
                                                }
                                                // Concurrent File.read multiplexes on one smbj session
                                                // (message IDs / credits). readAsync is package-private.
                                                coroutineScope {
                                                    for (op in batch) {
                                                        launch(Dispatchers.IO) { handle(op) }
                                                    }
                                                }
                                            }
                                            if (stickySession) {
                                                // Launch each READ and keep receiving. A seek on [urgent]
                                                // starts while a prefetch batch is still on the wire.
                                                val activeReads = AtomicInteger()
                                                while (isActive && !closed.get()) {
                                                    val op = urgent.tryReceive().getOrNull()
                                                        ?: withTimeoutOrNull(STICKY_IDLE_PING_MS) {
                                                            select {
                                                                urgent.onReceive { it }
                                                                ops.onReceive { it }
                                                            }
                                                        }
                                                    if (op == null) {
                                                        if (closed.get()) break
                                                        if (activeReads.get() > 0) continue
                                                        // Keepalive against NAS/NAT idle drop. Share may
                                                        // already be dead after dropStickySessions (screen
                                                        // off) — exit drain cleanly so the HTTP sticky
                                                        // permit is released; next demand reconnects.
                                                        try {
                                                            file.fileInformation.standardInformation.endOfFile
                                                        } catch (e: Throwable) {
                                                            if (closed.get() || !isActive) break
                                                            if (isSmbReadFailure(e)) SmbGateway.invalidateSticky(file.diskShare)
                                                            if (isSmbExpectedCloseError(e)) {
                                                                logcat("SmbArchive") {
                                                                    "sticky idle: transport gone, reconnect on demand"
                                                                }
                                                                if (!ops.isEmpty || !urgent.isEmpty) {
                                                                    demand.trySend(Unit)
                                                                }
                                                                break
                                                            }
                                                            logcat("SmbArchive", e)
                                                            throw e
                                                        }
                                                        continue
                                                    }
                                                    activeReads.incrementAndGet()
                                                    launch(Dispatchers.IO) {
                                                        try {
                                                            handle(op)
                                                        } finally {
                                                            activeReads.decrementAndGet()
                                                        }
                                                    }.invokeOnCompletion { op.result.complete(-1) }
                                                }
                                            } else {
                                                // Do not iterate until ops.close(): that held the host-pool
                                                // slot for the whole zip-as-dir reader session. Release
                                                // after a short idle; the worker re-opens on next demand.
                                                drainUntilIdle(
                                                    channel = ops,
                                                    idleMs = BROWSE_IDLE_RELEASE_MS,
                                                    isActive = { isActive && !closed.get() },
                                                    handle = { runBatch(it) },
                                                )
                                                if (!ops.isEmpty) demand.trySend(Unit)
                                            }
                                        }
                                    } finally {
                                        activeFile.compareAndSet(file, null)
                                    }
                                }
                                val playEpoch = videoEpoch
                                when {
                                    stickySession && httpStickyPool -> {
                                        SmbGateway.withHttpStickyOpenFile(
                                            source,
                                            password,
                                            remote,
                                            waitForSlot = httpStickyWait,
                                            lease = checkNotNull(httpStickyLease),
                                            videoPlayEpoch = playEpoch,
                                            block = ::drain,
                                        )
                                    }
                                    stickySession -> {
                                        SmbGateway.withStickyOpenFile(
                                            source,
                                            password,
                                            remote,
                                            videoPlayEpoch = playEpoch,
                                            onShare = playbackShare::set,
                                            block = ::drain,
                                        )
                                    }
                                    else -> {
                                        SmbGateway.withOpenFile(
                                            source,
                                            password,
                                            remote,
                                            yieldable = yieldable && !stickySession,
                                            block = ::drain,
                                        )
                                    }
                                }
                                break
                            } catch (e: Throwable) {
                                if (e is SmbStickyMovedException) {
                                    logcat("SmbArchive") {
                                        "sticky belongs to a newer share; not reconnecting"
                                    }
                                    while (true) {
                                        val op = ops.tryReceive().getOrNull() ?: break
                                        op.result.complete(-1)
                                    }
                                    while (true) {
                                        val op = urgent.tryReceive().getOrNull() ?: break
                                        op.result.complete(-1)
                                    }
                                    break
                                }
                                if (closed.get() || !isActive) throw e
                                // Share/transport death mid-session is expected after screen-off
                                // dropSticky / NAS idle; reconnect on next demand without Error spam.
                                if (isSmbExpectedCloseError(e)) {
                                    logcat("SmbArchive") {
                                        "sticky share closed (${if (opened) "reconnect on demand" else "retry open"}): ${e.message}"
                                    }
                                } else {
                                    logcat("SmbArchive", e)
                                }
                                if (opened) {
                                    // The active request already received its failure. Do not spin
                                    // reconnecting with no consumer; wait for fresh read demand.
                                    // Re-arm if reads are already queued (demand may be empty).
                                    if (!ops.isEmpty || !urgent.isEmpty) demand.trySend(Unit)
                                    break
                                }
                                openAttempts++
                                if (!isSmbExpectedCloseError(e) || openAttempts >= MAX_OPEN_ATTEMPTS) {
                                    // Keep a known-size playback source usable after a failed handoff.
                                    // Fail this batch, then let the next range reopen on the new route.
                                    val reopen = stickySession && sizeReady.isCompleted &&
                                        (isSmbReadFailure(e) || e is SmbConnectSuppressedException || isSmbExpectedCloseError(e))
                                    if (!sizeReady.isCompleted) sizeReady.completeExceptionally(e)
                                    if (!reopen) urgent.close(e)
                                    while (true) {
                                        val op = ops.tryReceive().getOrNull() ?: break
                                        op.result.completeExceptionally(e)
                                    }
                                    while (true) {
                                        val op = urgent.tryReceive().getOrNull() ?: break
                                        op.result.completeExceptionally(e)
                                    }
                                    if (reopen) break
                                    ops.close(e)
                                    demand.close(e)
                                    return@launch
                                }
                                delay(OPEN_RETRY_BACKOFF_MS * openAttempts)
                            }
                        }
                    } catch (e: Throwable) {
                        if (closed.get() || !isActive) break
                        // App ON_STOP / pool drop under an open drain — expected, not a fault.
                        if (isSmbExpectedCloseError(e)) {
                            logcat("SmbArchive") { "share closed under drain: ${e.message}" }
                            continue
                        }
                        logcat("SmbArchive", e)
                    }
                }
                failClosedSizeReady()
                // Source closed or worker ending: fail anything still waiting.
                for (op in ops) {
                    op.result.complete(-1)
                }
                for (op in urgent) {
                    op.result.complete(-1)
                }
            } finally {
                urgent.cancel()
                cancelClose.dispose()
            }
        }
    }

    /** Re-open the remote handle after the browse pool's TCP died in the background. */
    override fun requestReconnect() {
        if (!closed.get()) demand.trySend(Unit)
    }

    override val size: Long
        get() {
            if (closed.get() && !sizeReady.isCompleted) {
                throw IOException("SMB archive source closed")
            }
            if (!sizeReady.isCompleted) demand.trySend(Unit)
            return runBlocking {
                if (readTimeoutMs == null) return@runBlocking sizeReady.await()
                withTimeoutOrNull(readTimeoutMs) { sizeReady.await() } ?: run {
                    expireRead()
                    throw IOException("SMB size timed out")
                }
            }
        }

    override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = submit(offset, buf, off, len, urgentRead = true)

    override fun prefetchReadAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = submit(offset, buf, off, len, urgentRead = false)

    private fun submit(
        offset: Long,
        buf: ByteArray,
        off: Int,
        len: Int,
        urgentRead: Boolean,
    ): Int {
        if (len <= 0) return 0
        if (closed.get()) return -1
        val fileSize = try {
            size
        } catch (_: Throwable) {
            return -1
        }
        if (offset >= fileSize) return 0
        val toRead = minOf(len.toLong(), fileSize - offset).toInt()
        val result = CompletableDeferred<Int>()
        val channel = if (urgentRead && stickySession) urgent else ops
        val op = Op(offset, buf, off, toRead, result)
        return try {
            runBlocking {
                if (closed.get()) return@runBlocking -1
                channel.send(op)
                demand.trySend(Unit)
                if (readTimeoutMs == null) return@runBlocking result.await()
                withTimeoutOrNull(readTimeoutMs) { result.await() } ?: run {
                    // Music uses private readahead buffers. A late SMB read cannot
                    // overwrite bytes delivered by the replacement handle.
                    op.cancel.set(true)
                    expireRead()
                    -1
                }
            }
        } catch (e: Throwable) {
            // Player seek interrupts the loader thread. runBlocking surfaces that as
            // InterruptedException or CancellationException. Stop this old-offset read
            // so the next open can buffer the new position instead of retrying this one.
            if (closed.get() || isCallerGone(e)) {
                op.cancel.set(true)
                Thread.interrupted()
                throw SmbReadCancelledException()
            }
            // App background closes the browse pool under mid-read; caller soft-fails.
            if (isSmbExpectedCloseError(e)) return -1
            logcat("SmbArchive", e)
            -1
        }
    }

    /** Loader interrupt, or the coroutine cancel that runBlocking turns it into. */
    private fun isCallerGone(e: Throwable): Boolean {
        var current: Throwable? = e
        var depth = 0
        while (current != null && depth++ < 8) {
            if (current is InterruptedException || current is CancellationException) return true
            current = current.cause
        }
        return Thread.currentThread().isInterrupted
    }

    override fun dropQueuedReads() {
        if (closed.get()) return
        // Prefetch only. [urgent] holds the seek, the header probe, and playback;
        // failing those returns -1 to a read the player still needs.
        while (true) {
            val op = ops.tryReceive().getOrNull() ?: break
            op.result.complete(-1)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Pool ownership ends now; smbj/file teardown below is intentionally asynchronous.
        httpStickyLease?.let { SmbGateway.cancelHttpStickyLease(it) }
        ops.close()
        urgent.cancel()
        demand.close()
        failClosedSizeReady()
        activeFile.getAndSet(null)?.let { file ->
            // smbj close may itself touch a dead socket. Off-caller so Fuse timeout/onRelease
            // stays bounded. Shared pool — not Thread().start() per close.
            SmbAsyncClose.run { file.close() }
        }
        worker.cancel()
        scope.coroutineContext[Job]?.cancel()
    }

    private fun failClosedSizeReady() {
        if (!sizeReady.isCompleted) {
            sizeReady.completeExceptionally(IOException("SMB archive source closed"))
        }
    }

    private companion object {
        const val MAX_OPEN_ATTEMPTS = 2
        const val OPEN_RETRY_BACKOFF_MS = 100L
        const val READ_ATTEMPTS = 3
        const val READ_RETRY_BACKOFF_MS = 30L

        /** Sticky external stream: ping before typical NAS idle drop (~2–5 min). */
        const val STICKY_IDLE_PING_MS = 45_000L

        /**
         * Browse-pool keep-open: drop the host-pool borrow after this idle so zip-as-dir
         * page viewing does not pin an op slot until the reader closes.
         */
        const val BROWSE_IDLE_RELEASE_MS = 2_000L

        /**
         * SMB2/3 READ size. 1 MiB matches [SmbSequentialCopy] and typical max read;
         * a 2 MiB video block is two credits in flight instead of one stop-and-wait.
         */
        const val READ_CHUNK = 1024 * 1024

        /** Outstanding SMB READs on one handle (credits / message IDs). */
        const val READ_PIPELINE = 4

        /**
         * Transient SMB READ blips (credit / stall) should not surface as Fuse EIO. Retry a
         * few times on the same handle before failing the op (share-closed still reconnects).
         */
        private suspend fun readFullyWithRetry(
            file: File,
            fileOffset: Long,
            buf: ByteArray,
            off: Int,
            len: Int,
            rolling: Boolean = false,
            shouldAbort: () -> Boolean = { false },
        ): Int {
            var last: Throwable? = null
            for (attempt in 0 until READ_ATTEMPTS) {
                if (shouldAbort()) return -1
                try {
                    val n = if (rolling && len > READ_CHUNK) {
                        readSmbVideoRange(SmbSequentialCopy.of(file), fileOffset, buf, off, len, shouldAbort)
                    } else {
                        readFully(file, fileOffset, buf, off, len, shouldAbort)
                    }
                    // n==0 on a positive request is rare; treat as retryable empty.
                    if (n > 0 || len == 0 || shouldAbort()) return n
                    last = IOException("SMB read returned 0 at offset=$fileOffset len=$len")
                } catch (e: Throwable) {
                    if (e is CancellationException || e is SmbReadCancelledException || isSmbExpectedCloseError(e) || isSmbReadFailure(e)) throw e
                    last = e
                }
                if (attempt < READ_ATTEMPTS - 1) {
                    delay(READ_RETRY_BACKOFF_MS * (attempt + 1L))
                }
            }
            throw last ?: IOException("SMB read failed")
        }

        private suspend fun readFully(
            file: File,
            fileOffset: Long,
            buf: ByteArray,
            off: Int,
            len: Int,
            shouldAbort: () -> Boolean = { false },
        ): Int {
            if (shouldAbort()) return -1
            if (len <= READ_CHUNK) {
                return file.read(buf, fileOffset, off, len)
            }
            var filled = 0
            while (filled < len) {
                if (shouldAbort()) return if (filled > 0) filled else -1
                val remain = len - filled
                val batch = ArrayList<Int>(READ_PIPELINE)
                var batchBytes = 0
                while (batch.size < READ_PIPELINE && batchBytes < remain) {
                    val chunk = minOf(READ_CHUNK, remain - batchBytes)
                    if (chunk <= 0) break
                    batch.add(chunk)
                    batchBytes += chunk
                }
                val got = IntArray(batch.size)
                coroutineScope {
                    var pos = filled
                    for (i in batch.indices) {
                        val at = pos
                        val chunk = batch[i]
                        launch(Dispatchers.IO) {
                            got[i] = try {
                                file.read(buf, fileOffset + at, off + at, chunk)
                            } catch (e: Throwable) {
                                // Hop close / idle drop: sibling READs must not
                                // CancellationException-suppress a 4-wide FILE_CLOSED fan-out.
                                if (isSmbExpectedCloseError(e)) -1 else throw e
                            }
                        }
                        pos += chunk
                    }
                }
                var short = false
                for (i in batch.indices) {
                    val piece = got[i]
                    if (piece <= 0) return if (filled > 0) filled else piece
                    filled += piece
                    if (piece < batch[i]) {
                        short = true
                        break
                    }
                }
                if (short) continue
            }
            return filled
        }
    }
}

/**
 * The caller stopped waiting (player seek). The SMB read must not be retried at the old offset.
 */
internal class SmbReadCancelledException : IOException("SMB read cancelled")

/**
 * Consume [channel] until it is idle for [idleMs] or closed.
 * Used so browse-pool keep-open returns from [SmbGateway.withOpenFile] and releases
 * the host-pool slot instead of holding it until the archive source is closed.
 */
internal suspend fun <T> drainUntilIdle(
    channel: ReceiveChannel<T>,
    idleMs: Long,
    isActive: () -> Boolean = { true },
    handle: suspend (T) -> Unit,
) {
    while (isActive()) {
        val item = withTimeoutOrNull(idleMs) {
            channel.receiveCatching().getOrNull()
        } ?: channel.tryReceive().getOrNull() ?: return
        handle(item)
    }
}
