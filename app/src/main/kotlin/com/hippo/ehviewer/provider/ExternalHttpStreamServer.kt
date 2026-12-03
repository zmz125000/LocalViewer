package com.hippo.ehviewer.provider

import android.content.Context
import android.net.TrafficStats
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.VideoDirectLinkByteSource
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.util.PrivacyLog
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.BindException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import splitties.init.appCtx

/**
 * Loopback HTTP server for **external** video open (MX / VLC / mpv).
 *
 * Same idea as SMB file explorers:
 * `http://127.0.0.1:{port}/s/{sessionId}/{fileName}`
 *
 * **Stateless HTTP + timed backend:**
 * - Session map is a **token** (pre-registered files and sizes) until idle max age.
 * - Player may re-Range anytime while the session exists (no need for a live pipe).
 * - Network video keeps a **warm** one-lane body across Ranges. No [readAt] for
 *   [INACTIVE_MS] drops that lane. A new play does not close it: the sticky session
 *   stays up, and the next GET opens another file on the same share.
 * - Warm video bodies are capped by the HTTP sticky pool. Each body is one SMB
 *   file on the shared session.
 *
 * Slim FGS: process rank for the listener + session map. No wake lock, no idle-ping.
 * Resume is a new Range; SMB starts then. Screen off drops sticky unless a body is live.
 */
object ExternalHttpStreamServer {
    /**
     * @param sizeBytes known length, or **−1** if unknown (resolved on first open).
     * @param cacheBody when true, reuse one [StreamBody] across Ranges with idle **timeout**
     *   (network video). Local/Pfd bodies are not cached.
     */
    class FileEntry(
        val displayName: String,
        val mimeType: String,
        sizeBytes: Long,
        val cacheBody: Boolean = false,
        /** Whether an idle cached body may be closed to free an HTTP SMB pool slot. */
        val evictOnSmbPoolPressure: Boolean = false,
        /**
         * Fired once when an external player starts real playback of this entry
         * (long Range / full GET — not short header probes). Used to bump History.
         */
        private val onPlaybackStart: (() -> Unit)? = null,
        /** Open a random-access source (cached with idle timeout when [cacheBody]). */
        val open: () -> StreamBody,
    ) {
        private val sizeRef = AtomicLong(sizeBytes)
        private val playbackNotified = AtomicBoolean(false)

        /** Known length, or −1 until first successful open. */
        var sizeBytes: Long
            get() = sizeRef.get()
            set(value) {
                sizeRef.set(value)
            }

        fun publishSize(size: Long) {
            if (size >= 1L) sizeRef.updateAndGet { cur -> if (cur >= 1L) cur else size }
        }

        /** One-shot; safe to call from the HTTP worker thread. */
        fun notifyPlaybackStart() {
            val cb = onPlaybackStart ?: return
            if (!playbackNotified.compareAndSet(false, true)) return
            runCatching { cb.invoke() }
        }
    }

    /** One directory listing for HTML / folder HTTP (files + child dirs). */
    data class HttpDirIndex(
        val files: List<String> = emptyList(),
        val dirs: List<String> = emptyList(),
    ) {
        val isEmpty: Boolean get() = files.isEmpty() && dirs.isEmpty()
    }

    /**
     * Lazy whole-dir serve (HTML). HTTP worker threads call this; implementations
     * may block (SMB/WebDAV).
     */
    interface HttpDirSource {
        fun list(relativeDir: String): HttpDirIndex
        fun open(relativeFile: String): FileEntry?
    }

    sealed interface StreamBody : AutoCloseable {
        val size: Long
        fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int

        fun warm(offset: Long, length: Int) = Unit

        /** Re-open a dead sticky SMB/WebDAV handle. Default no-op for local bodies. */
        fun requestReconnect() = Unit

        /**
         * Playhead jump: sequential 256 KiB until [untilEpochMs], then 4×1 MiB.
         * Header / moov / resume peeks must not call this.
         */
        fun noteSeek(untilEpochMs: Long) = Unit
    }

    class ArchiveBody(private val source: ArchiveByteSource) : StreamBody {
        override val size: Long get() = source.size
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int = source.readAt(offset, buf, off, len)
        override fun warm(offset: Long, length: Int) = source.warm(offset, length)
        override fun requestReconnect() = source.requestReconnect()
        override fun noteSeek(untilEpochMs: Long) = source.noteSeek(untilEpochMs)
        override fun close() = source.close()
    }

    class LocalFileBody(private val file: File) : StreamBody {
        private val raf = RandomAccessFile(file, "r")
        override val size: Long get() = raf.length()
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (offset >= size) return 0
            raf.seek(offset)
            val n = raf.read(buf, off, minOf(len, (size - offset).toInt()))
            return if (n < 0) 0 else n
        }
        override fun close() = raf.close()
    }

    class PfdBody(private val pfd: ParcelFileDescriptor) : StreamBody {
        private val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        private val channel = stream.channel
        override val size: Long get() = channel.size()
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (offset >= size) return 0
            val want = minOf(len.toLong(), size - offset).toInt()
            val bb = java.nio.ByteBuffer.wrap(buf, off, want)
            val n = channel.read(bb, offset)
            return if (n < 0) 0 else n
        }
        override fun close() {
            runCatching { stream.close() }
        }
    }

    /** In-memory body (e.g. generated m3u playlist). */
    class BytesBody(private val bytes: ByteArray) : StreamBody {
        override val size: Long get() = bytes.size.toLong()
        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (offset >= size) return 0
            val start = offset.toInt()
            val n = minOf(len, bytes.size - start)
            System.arraycopy(bytes, start, buf, off, n)
            return n
        }
        override fun close() = Unit
    }

    class Session(
        val id: String,
        val network: Boolean,
        val randomizedToken: Boolean,
        /**
         * Scoped identity for reuse across compatible opens (folder-wide or one-video access).
         */
        val dirKey: String,
        val files: ConcurrentHashMap<String, FileEntry> = ConcurrentHashMap(),
        @Volatile var lastAccessMs: Long = SystemClock.elapsedRealtime(),
        /**
         * When set, GET/listing may resolve nested paths under the session root
         * (HTML sites: CSS, images, subdirectories).
         */
        @Volatile var dirSource: HttpDirSource? = null,
        @Volatile var title: String = "",
        @Volatile var galleryMode: Boolean = false,
    ) {
        private val bodyLock = Any()
        private val bodyCache = HashMap<String, CachedBody>()
        private val bodyIdleJobs = HashMap<String, Job>()
        private val dirIndexCache = ConcurrentHashMap<String, Pair<Long, HttpDirIndex>>()

        /** Live client sockets serving this session (abort on teardown). */
        private val liveSockets = ConcurrentHashMap.newKeySet<Socket>()

        fun touch() {
            lastAccessMs = SystemClock.elapsedRealtime()
        }

        fun attachSocket(socket: Socket) {
            liveSockets.add(socket)
        }

        fun detachSocket(socket: Socket) {
            liveSockets.remove(socket)
        }

        fun hasLiveSockets(): Boolean = liveSockets.isNotEmpty()

        fun liveSocketCount(): Int = liveSockets.size

        fun put(entry: FileEntry) {
            files[pathKey(entry.displayName)] = entry
            touch()
        }

        fun get(fileName: String): FileEntry? {
            touch()
            val key = normalizeRelativePath(fileName)
            if (key.isEmpty() || !isSafeRelativePath(key)) return null
            files[key]?.let { return it }
            files.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.let {
                return it
            }
            val resolved = dirSource?.open(key) ?: return null
            put(resolved)
            return resolved
        }

        fun listDir(relativeDir: String): HttpDirIndex {
            touch()
            val rel = normalizeRelativePath(relativeDir)
            if (rel.isNotEmpty() && !isSafeRelativePath(rel)) return HttpDirIndex()
            val src = dirSource
            if (src != null) {
                val now = SystemClock.elapsedRealtime()
                dirIndexCache[rel]?.let { (cachedAt, cached) ->
                    if (now - cachedAt < DIR_INDEX_CACHE_MS) return cached
                }
                val fresh = src.list(rel)
                dirIndexCache[rel] = now to fresh
                return fresh
            }
            return listingFromRegistered(rel)
        }

        private fun listingFromRegistered(rel: String): HttpDirIndex {
            val fileNames = ArrayList<String>()
            val dirs = linkedSetOf<String>()
            val prefix = if (rel.isEmpty()) "" else "$rel/"
            for (key in files.keys) {
                val rest = if (rel.isEmpty()) {
                    key
                } else {
                    if (!key.startsWith(prefix)) continue
                    key.substring(prefix.length)
                }
                if (rest.isEmpty()) continue
                val slash = rest.indexOf('/')
                if (slash < 0) {
                    fileNames += rest
                } else {
                    dirs += rest.substring(0, slash)
                }
            }
            return HttpDirIndex(
                files = fileNames.distinct().sortedWith { a, b -> naturalCompare(a, b) },
                dirs = dirs.sortedWith { a, b -> naturalCompare(a, b) },
            )
        }

        /**
         * Open a body for this response. Caller must [StreamBody.close] when the response ends.
         *
         * [FileEntry.cacheBody]: reuse one warm backend across Ranges (open/close is costly on
         * SMB). No [readAt] for [INACTIVE_MS] drops the lane. Warm bodies are capped
         * by the HTTP sticky pool, one SMB file each.
         */
        fun acquireBody(entry: FileEntry): StreamBody {
            touch()
            if (!entry.cacheBody) {
                return entry.open().also { body ->
                    entry.publishSize(body.size)
                }
            }
            val key = pathKey(entry.displayName)
            synchronized(bodyLock) {
                cancelBodyIdleJob(key)
                bodyCache[key]?.let { cached ->
                    cached.refs.incrementAndGet()
                    cached.touch()
                    armInactiveClose(key, cached)
                    entry.publishSize(cached.body.size)
                    return RefBody(key, cached)
                }
            }
            // New video file on an existing sticky session: multiplex, do not close
            // the file already open. Same-file Range hits return above.
            if (entry.evictOnSmbPoolPressure) {
                SmbGateway.beginVideoPlay("http:$id/${PrivacyLog.file(key)}")
            }
            // Make room under the sticky-pool cap before opening another file.
            // Idle bodies only; a live HTTP reader keeps its SMB file.
            trimWarmCacheTo(SmbGateway.httpStickyPoolSize() - 1, protectSessionId = id, protectKey = key)
            val body = entry.open()
            entry.publishSize(body.size)
            synchronized(bodyLock) {
                // Another thread may have populated the same key; prefer existing warm.
                bodyCache[key]?.let { cached ->
                    runCatching { body.close() }
                    cached.refs.incrementAndGet()
                    cached.touch()
                    entry.publishSize(cached.body.size)
                    return RefBody(key, cached)
                }
                val cached = CachedBody(body, entry.evictOnSmbPoolPressure)
                cached.refs.set(1)
                bodyCache[key] = cached
                armInactiveClose(key, cached)
                return RefBody(key, cached)
            }
        }

        fun warmBodyCount(): Int = synchronized(bodyLock) { bodyCache.size }

        fun snapshotWarmBodies(): List<WarmBodyRef> = synchronized(bodyLock) {
            bodyCache.map { (key, cached) ->
                WarmBodyRef(
                    session = this,
                    key = key,
                    refs = cached.refs.get(),
                    lastAccessMs = cached.lastAccessMs,
                    evictOnSmbPoolPressure = cached.evictOnSmbPoolPressure,
                )
            }
        }

        /** Close one warm body by key; active eviction is reserved for exhausted SMB demand. */
        fun evictWarmBody(
            key: String,
            reason: String,
            allowActive: Boolean = false,
        ): Boolean = synchronized(bodyLock) {
            val cached = bodyCache[key] ?: return false
            val active = cached.refs.get() > 0
            if (active && !allowActive) return false
            cancelBodyIdleJob(key)
            bodyCache.remove(key)
            runCatching { cached.body.close() }
            logcat("ExtHttp") {
                "evict ${if (active) "active" else "idle"} warm body ($reason) session=$id file=${PrivacyLog.file(key)}"
            }
            true
        }

        /**
         * Attach this HTTP Range to the shared body.
         *
         * A long / open-ended Range is the playhead. Older streaming Ranges stop at the
         * next read so they release the SMB lane. Only that Range's socket is reset —
         * not the session's other sockets (closing every socket aborted MX start/resume),
         * and not a clean short 206. A clean end before Content-Length makes MX store
         * the truncated length: the next open starts at 0 and seek closes the player.
         */
        fun prepareRange(body: StreamBody, start: Long, streaming: Boolean) {
            (body as? RefBody)?.prepareRange(start, streaming)
        }

        private fun releaseBody(key: String, cached: CachedBody) {
            synchronized(bodyLock) {
                if (cached.refs.decrementAndGet() > 0) return
                // Keep the backend. Session revisit / seek reuses it; 60s inactive closes.
            }
        }

        private fun cancelBodyIdleJob(key: String) {
            bodyIdleJobs.remove(key)?.cancel()
        }

        /** Close after [INACTIVE_MS] with no [StreamBody.readAt], even if a Range is still open. */
        private fun armInactiveClose(key: String, cached: CachedBody) {
            if (bodyIdleJobs[key] != null) return
            bodyIdleJobs[key] = scope.launch {
                while (isActive) {
                    val wait = INACTIVE_MS - (SystemClock.elapsedRealtime() - cached.lastAccessMs)
                    if (wait <= 0L) break
                    delay(wait.coerceAtLeast(50L))
                }
                evictWarmBody(key, reason = "inactive-${INACTIVE_MS}ms", allowActive = true)
            }
        }

        /**
         * Close warm backends with no active HTTP readers (free HTTP sticky SMB slots).
         * @return number of bodies closed
         */
        fun evictAllSmbBodies(reason: String): Int {
            var n = 0
            for (ref in snapshotWarmBodies()) {
                if (ref.evictOnSmbPoolPressure && evictWarmBody(ref.key, reason, allowActive = true)) {
                    n++
                }
            }
            return n
        }

        fun evictIdleSmbBodies(): Int {
            synchronized(bodyLock) {
                val doomed = bodyCache.entries.filter { (_, c) ->
                    c.evictOnSmbPoolPressure && c.refs.get() == 0
                }
                for ((k, c) in doomed) {
                    cancelBodyIdleJob(k)
                    bodyCache.remove(k)
                    runCatching { c.body.close() }
                    logcat("ExtHttp") {
                        "evict idle warm body (SMB pool pressure) session=$id file=${PrivacyLog.file(k)}"
                    }
                }
                return doomed.size
            }
        }

        /**
         * Abort client sockets and close any warm backends (session replace / prune / FGS stop).
         */
        fun closeBodies() {
            for (socket in liveSockets.toList()) {
                // Mid-body FIN is a short 200/206. MX stores that length.
                abortHttpClient(socket)
            }
            liveSockets.clear()
            synchronized(bodyLock) {
                for (job in bodyIdleJobs.values) job.cancel()
                bodyIdleJobs.clear()
                for ((_, cached) in bodyCache) {
                    runCatching { cached.body.close() }
                }
                bodyCache.clear()
            }
        }

        private class CachedBody(
            val body: StreamBody,
            val evictOnSmbPoolPressure: Boolean,
        ) {
            val refs = AtomicInteger(0)

            /**
             * Byte offset of the latest **streaming** Range (playhead). Probes do not
             * update this. [Long.MIN_VALUE] = none yet.
             */
            val playhead = AtomicLong(Long.MIN_VALUE)

            @Volatile var lastAccessMs: Long = SystemClock.elapsedRealtime()

            fun touch() {
                lastAccessMs = SystemClock.elapsedRealtime()
            }
        }

        class WarmBodyRef(
            val session: Session,
            val key: String,
            val refs: Int,
            val lastAccessMs: Long,
            val evictOnSmbPoolPressure: Boolean,
        ) {
            val idle: Boolean get() = refs == 0
        }

        /**
         * Shared session body: [close] releases a ref and arms idle timeout (not immediate SMB drop).
         * A new Range does not wait for the previous read to finish; the old playhead
         * stops at its next call. Offset reads do not share a cursor.
         * Short header / moov probes are not streaming, so they are not cut off.
         */
        private inner class RefBody(
            private val key: String,
            private val cached: CachedBody,
        ) : StreamBody {
            private val closed = AtomicBoolean(false)

            @Volatile
            private var rangeStart = 0L

            @Volatile
            private var streaming = false

            override val size: Long get() = cached.body.size
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                if (streaming && cached.playhead.get() != rangeStart) return 0
                cached.touch()
                val n = cached.body.readAt(offset, buf, off, len)
                if (streaming && cached.playhead.get() != rangeStart) return 0
                return n
            }

            override fun warm(offset: Long, length: Int) {
                cached.touch()
                cached.body.warm(offset, length)
            }

            override fun requestReconnect() {
                cached.body.requestReconnect()
            }

            fun prepareRange(start: Long, streaming: Boolean) {
                rangeStart = start
                this.streaming = streaming
                if (!streaming) return
                val previous = cached.playhead.getAndSet(start)
                // Short header / moov / resume peeks are not streaming, so they never
                // arm this and never move the playhead. A real seek does.
                if (httpRangeIsPlaybackSeek(previous, start)) {
                    cached.body.noteSeek(
                        System.currentTimeMillis() + VideoDirectLinkByteSource.SEEK_STARTUP_MS,
                    )
                }
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    releaseBody(key, cached)
                }
            }
        }
    }

    private val sessions = ConcurrentHashMap<String, Session>()

    /** LAN “Share via HTTP” sessions. Separate from loopback player tokens. */
    private val shareSessions = ConcurrentHashMap<String, Session>()
    private val tokenSaltLock = Any()

    @Volatile
    private var processTokenSalt: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val connectionPool = ThreadPoolExecutor(
        0,
        MAX_CONCURRENT_CONNECTIONS,
        60L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        { runnable ->
            Thread(
                {
                    // Tag before any socket I/O on this worker (StrictMode UntaggedSocketViolation).
                    TrafficStats.setThreadStatsTag(LOOPBACK_HTTP_TRAFFIC_TAG)
                    try {
                        runnable.run()
                    } finally {
                        TrafficStats.clearThreadStatsTag()
                    }
                },
                "ext-http-stream",
            ).apply { isDaemon = true }
        },
        ThreadPoolExecutor.AbortPolicy(),
    )

    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var listenerRandomizedPort: Boolean? = null

    @Volatile
    private var port: Int = -1

    private val lanLock = Any()
    private var lanServerSocket: ServerSocket? = null
    private var lanAcceptThread: Thread? = null

    @Volatile
    private var lanPort: Int = -1

    private val activeTransfers = AtomicInteger(0)
    private val sessionLock = Any()
    private val pruneLock = Any()
    private var pruneJob: Job? = null

    /**
     * In-flight network HTTP **body** transfers (playing).
     *
     * Warm backends and idle sessions do **not** count. Stall abort ([BODY_STALL_MS]) prevents
     * half-open Ranges from pinning this counter forever.
     */
    fun networkActivityCount(): Int = activeTransfers.get()

    /** Registered HTTP session tokens (warm body optional). */
    fun sessionCount(): Int = sessions.size

    /** LAN share sessions (stay until the user stops them). */
    fun shareSessionCount(): Int = shareSessions.size

    /** Network HTTP sessions (idle grants that hold slim FGS). */
    fun networkSessionCount(): Int = sessions.values.count { it.network } +
        shareSessions.values.count { it.network }

    /** Process-wide warm video/network bodies still held. */
    fun warmBodyCount(): Int = sessions.values.sumOf { it.warmBodyCount() } +
        shareSessions.values.sumOf { it.warmBodyCount() }

    /** Live client sockets currently serving a Range. */
    fun liveSocketCount(): Int = sessions.values.sumOf { it.liveSocketCount() } +
        shareSessions.values.sumOf { it.liveSocketCount() }

    /**
     * Stop loopback HTTP playback and LAN shares without killing the worker pool.
     * Used by the FGS **Stop streaming** action so a later share/open can listen again.
     */
    fun stopStreaming(reason: String = "stop-streaming") {
        logcat("ExtHttp") {
            "stop streaming ($reason) sessions=${sessionCount()} shares=${shareSessionCount()} " +
                "warm=${warmBodyCount()} transfers=${activeTransfers.get()}"
        }
        synchronized(pruneLock) {
            pruneJob?.cancel()
            pruneJob = null
        }
        val doomed = sessions.keys.toList()
        for (id in doomed) {
            sessions.remove(id)?.closeBodies()
        }
        shutdownLan(reason)
        activeTransfers.set(0)
        synchronized(lock) {
            val ss = serverSocket
            serverSocket = null
            port = -1
            listenerRandomizedPort = null
            runCatching { ss?.close() }
            acceptThread = null
        }
    }

    /**
     * Tear down loopback listener, all sessions, warm bodies, and the worker pool.
     * Used when the user swipes the app from Recents ([StreamKeepAliveService.onTaskRemoved]).
     */
    fun shutdown(reason: String = "shutdown") {
        stopStreaming(reason)
        runCatching { connectionPool.shutdownNow() }
    }

    fun evictAllSmbVideoBodies(reason: String): Int {
        var n = 0
        for (session in sessions.values + shareSessions.values) {
            n += session.evictAllSmbBodies(reason)
        }
        if (n > 0) {
            logcat("ExtHttp") { "evict all SMB video bodies ($reason) count=$n" }
        }
        return n
    }

    /**
     * Free sticky SMB slots for a new demand read.
     *
     * Idle bodies go first. The cap is [SmbGateway.httpStickyPoolSize] files on the sticky session.
     */
    fun relieveSmbPoolPressure(): Int {
        var n = 0
        for (session in sessions.values + shareSessions.values) {
            n += session.evictIdleSmbBodies()
        }
        if (n == 0 && SmbGateway.httpStickyPoolAvailable() == 0) {
            val victim = (sessions.values + shareSessions.values)
                .flatMap { it.snapshotWarmBodies() }
                .filter { it.evictOnSmbPoolPressure }
                .minByOrNull { it.lastAccessMs }
            if (victim != null &&
                victim.session.evictWarmBody(
                    victim.key,
                    reason = "SMB-pool-pressure-lru",
                    allowActive = true,
                )
            ) {
                n++
            }
        }
        if (n > 0) {
            logcat("ExtHttp") {
                "relieved SMB pool pressure with $n body eviction(s) " +
                    "(available=${SmbGateway.httpStickyPoolAvailable()}/${SmbGateway.httpStickyPoolSize()})"
            }
        }
        return n
    }

    /**
     * Keep at most [max] warm video bodies process-wide. Evicts **idle** bodies oldest-first.
     * Never closes a body with active HTTP readers.
     */
    private fun trimWarmCacheTo(
        max: Int,
        protectSessionId: String? = null,
        protectKey: String? = null,
    ) {
        if (max < 0) return
        while (true) {
            val all = (sessions.values + shareSessions.values).flatMap { it.snapshotWarmBodies() }
            if (all.size <= max) return
            val victim = all
                .filter { it.idle }
                .filterNot { it.session.id == protectSessionId && it.key == protectKey }
                .minByOrNull { it.lastAccessMs }
                ?: return // all remaining are in-use
            if (!victim.session.evictWarmBody(victim.key, "warm-cap-$max")) return
        }
    }

    fun ensureStarted(
        randomizePort: Boolean = Settings.externalVideoRandomizeToken.value,
    ): Int = synchronized(lock) {
        serverSocket?.let { current ->
            if (listenerRandomizedPort == randomizePort) return port
            serverSocket = null
            port = -1
            listenerRandomizedPort = null
            runCatching { current.close() }
            acceptThread = null
        }
        // New HTTP sticky acquires may free idle warm bodies via this pressure hook.
        SmbGateway.onHttpStickyPoolPressure = {
            relieveSmbPoolPressure()
        }
        val ss = createServerSocket(randomizePort)
        port = ss.localPort
        serverSocket = ss
        listenerRandomizedPort = randomizePort
        acceptThread = Thread(
            {
                // Accept() creates client sockets under this thread's tag (StrictMode).
                TrafficStats.setThreadStatsTag(LOOPBACK_HTTP_TRAFFIC_TAG)
                try {
                    while (!ss.isClosed) {
                        val socket = try {
                            ss.accept()
                        } catch (_: Throwable) {
                            break
                        }
                        runCatching { TrafficStats.tagSocket(socket) }
                        runCatching { socket.tcpNoDelay = true }
                        runCatching {
                            connectionPool.execute { handleClient(socket, sessions) }
                        }.onFailure {
                            // Bound loopback resource use if another local app floods the port.
                            runCatching { socket.close() }
                        }
                    }
                } catch (e: Throwable) {
                    logcat("ExtHttp", e)
                } finally {
                    TrafficStats.clearThreadStatsTag()
                }
            },
            "ext-http-accept",
        ).apply {
            isDaemon = true
            start()
        }
        logcat("ExtHttp") {
            val mode = if (randomizePort) "random" else "stable"
            "loopback HTTP listening on 127.0.0.1:$port ($mode port)"
        }
        port
    }

    private fun createServerSocket(randomizePort: Boolean, bindAll: Boolean = false): ServerSocket {
        val address = InetAddress.getByName(if (bindAll) "0.0.0.0" else "127.0.0.1")
        // Tag on this thread before ServerSocket() — accept-thread tag is too late for bind.
        TrafficStats.setThreadStatsTag(if (bindAll) LAN_HTTP_TRAFFIC_TAG else LOOPBACK_HTTP_TRAFFIC_TAG)
        return try {
            if (randomizePort) {
                ServerSocket(0, 50, address)
            } else {
                val preferredPort = Settings.externalVideoStablePort.value
                    .takeIf { it in MIN_STABLE_PORT..MAX_PORT }
                val socket = if (preferredPort != null) {
                    try {
                        ServerSocket(preferredPort, 50, address)
                    } catch (e: BindException) {
                        logcat("ExtHttp") {
                            "stable port $preferredPort unavailable (${e.message}); selecting a replacement"
                        }
                        ServerSocket(0, 50, address)
                    }
                } else {
                    ServerSocket(0, 50, address)
                }
                if (Settings.externalVideoStablePort.value != socket.localPort) {
                    Settings.externalVideoStablePort.value = socket.localPort
                }
                socket
            }
        } finally {
            TrafficStats.clearThreadStatsTag()
        }
    }

    /**
     * Find a live session for [dirKey], or null if pruned / never opened.
     */
    fun findSessionByDirKey(
        dirKey: String,
        randomizedToken: Boolean? = null,
    ): Session? {
        val key = dirKey.trim()
        if (key.isEmpty()) return null
        return sessions.values.firstOrNull {
            it.dirKey == key && (randomizedToken == null || it.randomizedToken == randomizedToken)
        }?.also { it.touch() }
    }

    /**
     * Reuse the session for [dirKey] if present; otherwise create one.
     *
     * Same folder → same session id (player playlist / next video keep working).
     * New folder → **new session**; other dir sessions stay until **idle prune** / soft cap
     * (not closed just because the user opened another folder). Warm SMB backends still
     * drop per-body after [INACTIVE_MS] with no [readAt].
     *
     * @return session and whether it was reused (caller should not destroy a reused session on launch failure).
     */
    fun obtainSession(network: Boolean, dirKey: String): Pair<Session, Boolean> {
        val randomizedToken = Settings.externalVideoRandomizeToken.value
        ensureStarted(randomizePort = randomizedToken)
        val key = dirKey.trim().ifEmpty { "dir:${UUID.randomUUID()}" }
        val result = synchronized(sessionLock) {
            findSessionByDirKey(key, randomizedToken)?.let { existing ->
                return@synchronized existing to true
            }
            val id = if (randomizedToken) {
                UUID.randomUUID().toString().replace("-", "")
            } else {
                stableSessionId(key)
            }
            val session = Session(
                id = id,
                network = network,
                randomizedToken = randomizedToken,
                dirKey = key,
            )
            sessions[id] = session
            session to false
        }
        if (network) {
            onNetworkSessionRegistered()
        }
        if (result.second) {
            logcat("ExtHttp") {
                "reuse dir session ${result.first.id} dirKey=${PrivacyLog.dirKey(key)} " +
                    "files=${result.first.files.size}"
            }
        } else {
            // Soft cap: drop oldest idle sessions (no live sockets) when over limit.
            pruneStale(protectedSessionId = result.first.id)
            logcat("ExtHttp") {
                "new dir session ${result.first.id} dirKey=${PrivacyLog.dirKey(key)}"
            }
        }
        schedulePrune()
        return result
    }

    private fun stableSessionId(dirKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(STABLE_TOKEN_DOMAIN.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(stableTokenSalt().toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        return digest.digest(dirKey.toByteArray(Charsets.UTF_8)).toLowerHex()
    }

    private fun stableTokenSalt(): String {
        processTokenSalt?.let { return it }
        return synchronized(tokenSaltLock) {
            processTokenSalt ?: Settings.externalVideoTokenSalt.value.ifBlank {
                val bytes = ByteArray(TOKEN_SALT_BYTES)
                SecureRandom().nextBytes(bytes)
                bytes.toLowerHex().also { Settings.externalVideoTokenSalt.value = it }
            }.also { processTokenSalt = it }
        }
    }

    private fun ByteArray.toLowerHex(): String = buildString(size * 2) {
        for (byte in this@toLowerHex) {
            val value = byte.toInt() and 0xff
            append(HEX_DIGITS[value ushr 4])
            append(HEX_DIGITS[value and 0x0f])
        }
    }

    fun removeSession(id: String) {
        val removed = sessions.remove(id)
        removed?.closeBodies()
        schedulePrune()
        StreamKeepAlivePolicy.reconcileFgs()
    }

    /**
     * Drop every HTTP session (folder + one-file tokens). Used when
     * [Settings.externalVideoAccessDir] flips so the next open rebuilds
     * with the new exposure mode instead of reusing a stale map.
     */
    fun removeAllSessions(reason: String = "clear") {
        val doomed = sessions.keys.toList()
        if (doomed.isEmpty()) return
        logcat("ExtHttp") { "remove all sessions ($reason) count=${doomed.size}" }
        for (id in doomed) {
            sessions.remove(id)?.closeBodies()
        }
        schedulePrune()
        StreamKeepAlivePolicy.reconcileFgs()
    }

    /** True if [id] is still registered. */
    fun hasSession(id: String): Boolean = sessions.containsKey(id)

    fun uriFor(sessionId: String, fileName: String): Uri {
        val randomizePort = sessions[sessionId]?.randomizedToken
            ?: Settings.externalVideoRandomizeToken.value
        val p = ensureStarted(randomizePort)
        val encoded = encodeRelativePath(fileName)
        return Uri.parse("http://127.0.0.1:$p/s/$sessionId/$encoded")
    }

    /**
     * LAN share URL (`http://{host}:{lanPort}/s/{sessionId}/[file]`).
     * [fileName] empty → directory index of the share root.
     */
    fun lanUriFor(sessionId: String, fileName: String, host: String): Uri {
        val p = ensureLanStarted()
        val encoded = if (fileName.isEmpty()) "" else encodeRelativePath(fileName)
        val path = if (encoded.isEmpty()) "/s/$sessionId/" else "/s/$sessionId/$encoded"
        return Uri.parse("http://$host:$p$path")
    }

    fun lanPort(): Int = lanPort

    fun findShareSessionByDirKey(dirKey: String): Session? {
        val key = dirKey.trim()
        if (key.isEmpty()) return null
        return shareSessions.values.firstOrNull { it.dirKey == key }?.also { it.touch() }
    }

    /**
     * Dedicated 0.0.0.0 listener for [obtainShareSession]. Not the loopback player.
     */
    fun ensureLanStarted(): Int = synchronized(lanLock) {
        lanServerSocket?.let { return lanPort }
        val ss = createServerSocket(randomizePort = true, bindAll = true)
        lanPort = ss.localPort
        lanServerSocket = ss
        lanAcceptThread = Thread(
            {
                TrafficStats.setThreadStatsTag(LAN_HTTP_TRAFFIC_TAG)
                try {
                    while (!ss.isClosed) {
                        val socket = try {
                            ss.accept()
                        } catch (_: Throwable) {
                            break
                        }
                        runCatching { TrafficStats.tagSocket(socket) }
                        runCatching { socket.tcpNoDelay = true }
                        runCatching {
                            connectionPool.execute { handleClient(socket, shareSessions) }
                        }.onFailure {
                            runCatching { socket.close() }
                        }
                    }
                } catch (e: Throwable) {
                    logcat("LanHttp", e)
                } finally {
                    TrafficStats.clearThreadStatsTag()
                }
            },
            "lan-http-accept",
        ).apply {
            isDaemon = true
            start()
        }
        logcat("LanHttp") { "LAN HTTP listening on 0.0.0.0:$lanPort" }
        lanPort
    }

    /**
     * Create or reuse a LAN share session. Tokens are always random.
     * Sessions are **not** idle-pruned — [removeShareSession] stops them.
     */
    fun obtainShareSession(network: Boolean, dirKey: String): Pair<Session, Boolean> {
        ensureLanStarted()
        val key = dirKey.trim().ifEmpty { "share:${UUID.randomUUID()}" }
        val result = synchronized(sessionLock) {
            findShareSessionByDirKey(key)?.let { existing ->
                return@synchronized existing to true
            }
            val id = UUID.randomUUID().toString().replace("-", "")
            val session = Session(
                id = id,
                network = network,
                randomizedToken = true,
                dirKey = key,
            )
            shareSessions[id] = session
            session to false
        }
        if (network) {
            onNetworkSessionRegistered()
        } else {
            StreamKeepAlivePolicy.reconcileFgs()
        }
        if (result.second) {
            logcat("LanHttp") {
                "reuse share session ${result.first.id} dirKey=${PrivacyLog.dirKey(key)}"
            }
        } else {
            logcat("LanHttp") {
                "new share session ${result.first.id} dirKey=${PrivacyLog.dirKey(key)}"
            }
        }
        return result
    }

    fun removeShareSession(id: String) {
        val removed = shareSessions.remove(id)
        removed?.closeBodies()
        HttpShareAccessControl.clearShare(id)
        if (shareSessions.isEmpty()) {
            stopLanListener()
        }
        StreamKeepAlivePolicy.reconcileFgs()
    }

    /**
     * Rotate every active LAN share session's URL token and drop live client sockets so
     * previously issued links stop working immediately.
     *
     * @return map of `oldSessionId -> newSessionId`.
     */
    fun refreshShareSessionTokens(): Map<String, String> {
        val remapped = LinkedHashMap<String, String>()
        val closed = ArrayList<Session>()
        synchronized(sessionLock) {
            val entries = shareSessions.entries.toList()
            for ((oldId, oldSession) in entries) {
                val newId = UUID.randomUUID().toString().replace("-", "")
                val fresh = Session(
                    id = newId,
                    network = oldSession.network,
                    randomizedToken = oldSession.randomizedToken,
                    dirKey = oldSession.dirKey,
                    files = ConcurrentHashMap(oldSession.files),
                    dirSource = oldSession.dirSource,
                    title = oldSession.title,
                    galleryMode = oldSession.galleryMode,
                )
                shareSessions.remove(oldId, oldSession)
                shareSessions[newId] = fresh
                remapped[oldId] = newId
                closed += oldSession
            }
        }
        for (old in closed) {
            old.closeBodies()
            HttpShareAccessControl.clearShare(old.id)
        }
        if (remapped.isNotEmpty()) {
            logcat("LanHttp") { "refreshed ${remapped.size} share session token(s)" }
        }
        return remapped
    }

    fun hasShareSession(id: String): Boolean = shareSessions.containsKey(id)

    fun shutdownLan(reason: String = "lan-shutdown") {
        val doomed = shareSessions.keys.toList()
        if (doomed.isNotEmpty()) {
            logcat("LanHttp") { "shutdown LAN ($reason) shares=${doomed.size}" }
        }
        for (sid in doomed) {
            shareSessions.remove(sid)?.closeBodies()
        }
        stopLanListener()
    }

    private fun stopLanListener() = synchronized(lanLock) {
        val ss = lanServerSocket
        lanServerSocket = null
        lanPort = -1
        lanAcceptThread = null
        runCatching { ss?.close() }
    }

    fun pathKey(displayName: String): String {
        val n = normalizeRelativePath(displayName)
        return n.ifEmpty { "file" }
    }

    fun normalizeRelativePath(path: String): String = path.replace('\\', '/').trim().trim('/')

    fun encodeRelativePath(fileName: String): String = pathKey(fileName).split('/').joinToString("/") { Uri.encode(it) }

    /** Nested path under a session (`css/style.css`). Each segment must be a safe file name. */
    fun isSafeRelativePath(path: String): Boolean {
        val n = normalizeRelativePath(path)
        if (n.isEmpty() || n.length > MAX_RELATIVE_PATH_LENGTH) return false
        val segs = n.split('/')
        if (segs.size > MAX_RELATIVE_DEPTH) return false
        return segs.all { isSafeFileName(it) }
    }

    /** A resolver may only receive one ordinary file-name component. */
    fun isSafeFileName(fileName: String): Boolean {
        val name = fileName.trim()
        return name.isNotEmpty() &&
            name.length <= MAX_FILE_NAME_LENGTH &&
            name != "." &&
            name != ".." &&
            name.none { it == '/' || it == '\\' || it == '\u0000' || it == '\r' || it == '\n' }
    }

    // region keep-alive
    //
    // HTTP session token stays in the map until prune (resume without warm SMB).
    // Warm backend: short seek grace, then evict. Stall / pause drops SMB now.
    // Slim FGS holds the process for the listener + session map. No wake lock.

    private fun onNetworkSessionRegistered(context: Context = appCtx) {
        StreamKeepAlivePolicy.reconcileFgs(context)
    }

    private fun onTransferStarted(network: Boolean, context: Context = appCtx) {
        if (!network) return
        val n = activeTransfers.incrementAndGet()
        logcat("ExtHttp") { "transfer start active=$n" }
        StreamKeepAlivePolicy.reconcileFgs(context)
    }

    private fun onTransferEnded(network: Boolean) {
        if (!network) return
        val n = activeTransfers.updateAndGet { (it - 1).coerceAtLeast(0) }
        logcat("ExtHttp") { "transfer end active=$n" }
        StreamKeepAlivePolicy.reconcileFgs()
    }

    private fun schedulePrune(nowMs: Long = SystemClock.elapsedRealtime()) {
        val maxAge = StreamKeepAlivePolicy.tokenMaxAgeMs()
        val next = if (maxAge == null) {
            null
        } else {
            sessions.values.minOfOrNull { maxAge - (nowMs - it.lastAccessMs) }
                ?.coerceAtLeast(1L)
        }
        synchronized(pruneLock) {
            pruneJob?.cancel()
            pruneJob = next?.let { delayMs ->
                scope.launch {
                    delay(delayMs)
                    pruneStale()
                    schedulePrune()
                }
            }
        }
    }

    fun pruneStale(
        nowMs: Long = SystemClock.elapsedRealtime(),
        protectedSessionId: String? = null,
    ) {
        val maxAge = StreamKeepAlivePolicy.tokenMaxAgeMs()
        // lastAccess is touched on every request/byte progress — idle budget is activity-based.
        if (maxAge != null) {
            for ((id, session) in sessions) {
                if (nowMs - session.lastAccessMs >= maxAge) {
                    if (sessions.remove(id, session)) {
                        session.closeBodies()
                    }
                }
            }
        }
        // Soft cap
        if (sessions.size > MAX_SESSIONS) {
            val overflow = sessions.size - MAX_SESSIONS
            sessions.entries
                .filterNot { (id, session) -> id == protectedSessionId || session.hasLiveSockets() }
                .sortedBy { it.value.lastAccessMs }
                .take(overflow)
                .forEach { (id, session) ->
                    if (sessions.remove(id, session)) {
                        session.closeBodies()
                    }
                }
        }
        StreamKeepAlivePolicy.reconcileFgs()
    }

    // endregion

    private fun handleClient(socket: Socket, table: ConcurrentHashMap<String, Session>) {
        var boundSession: Session? = null
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream(), HTTP_BODY_BUFFER)
            var requests = 0
            while (requests < MAX_REQUESTS_PER_CONNECTION) {
                socket.soTimeout = REQUEST_HEADER_TIMEOUT_MS
                val request = try {
                    readRequest(input)
                } catch (_: SocketTimeoutException) {
                    break
                } catch (_: IOException) {
                    break
                } ?: break
                requests++
                // Header idle uses SO_TIMEOUT; body uses a progress watchdog (writes block
                // without SO_TIMEOUT when the player pauses with a full TCP window).
                socket.soTimeout = 0
                val moreAllowed = requests < MAX_REQUESTS_PER_CONNECTION
                val clientWantsKeepAlive = wantsKeepAlive(request) && moreAllowed
                val keepAlive = when (request.method) {
                    "GET", "HEAD" -> {
                        val session = sessionForPath(request.path, table)
                        if (session != null && session !== boundSession) {
                            boundSession?.detachSocket(socket)
                            session.attachSocket(socket)
                            boundSession = session
                        }
                        serve(
                            request,
                            output,
                            socket,
                            table,
                            headOnly = request.method == "HEAD",
                            preferKeepAlive = clientWantsKeepAlive,
                        )
                    }
                    else -> {
                        writeSimple(output, 405, "Method Not Allowed", keepAlive = false)
                        false
                    }
                }
                output.flush()
                if (!keepAlive) break
            }
        } catch (e: Throwable) {
            if (e !is IOException) logcat("ExtHttp", e)
        } finally {
            boundSession?.detachSocket(socket)
            runCatching { socket.close() }
        }
    }

    private fun sessionForPath(path: String, table: ConcurrentHashMap<String, Session>): Session? {
        val rawPath = path.substringBefore('?')
        val segs = runCatching {
            rawPath.trim('/').split('/').map { URLDecoder.decode(it, "UTF-8") }
        }.getOrNull() ?: return null
        if (segs.size < 2 || segs[0] != "s") return null
        return table[segs[1]]
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val httpVersion: String,
        val headers: Map<String, String>,
    )

    private fun wantsKeepAlive(request: HttpRequest): Boolean {
        val conn = request.headers["connection"]?.lowercase().orEmpty()
        if (conn.contains("close")) return false
        if (conn.contains("keep-alive")) return true
        // HTTP/1.1 default is keep-alive.
        return request.httpVersion.startsWith("HTTP/1.1")
    }

    private fun readRequest(input: InputStream): HttpRequest? {
        val line = readLine(input, MAX_REQUEST_LINE_LENGTH) ?: return null
        val parts = line.split(' ', limit = 3)
        if (parts.size != 3 || !parts[2].startsWith("HTTP/")) return null
        val method = parts[0].uppercase()
        val path = parts[1]
        val httpVersion = parts[2].trim()
        val headers = LinkedHashMap<String, String>()
        var headerCount = 0
        while (true) {
            val h = readLine(input, MAX_HEADER_LINE_LENGTH) ?: return null
            if (h.isEmpty()) break
            if (++headerCount > MAX_HEADER_COUNT) return null
            val colon = h.indexOf(':')
            if (colon > 0) {
                val name = h.substring(0, colon).trim().lowercase()
                val value = h.substring(colon + 1).trim()
                headers[name] = value
            }
        }
        return HttpRequest(method, path, httpVersion, headers)
    }

    private fun readLine(input: InputStream, maxLength: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c != '\r'.code) {
                if (sb.length >= maxLength) return null
                sb.append(c.toChar())
            }
        }
        return sb.toString()
    }

    /**
     * @return whether the connection should stay open for another request.
     */
    private fun serve(
        request: HttpRequest,
        output: OutputStream,
        socket: Socket,
        table: ConcurrentHashMap<String, Session>,
        headOnly: Boolean,
        preferKeepAlive: Boolean,
    ): Boolean {
        // /s/{sessionId}[/] → directory index of registered media
        // /s/{sessionId}/{fileName} → file body (Range)
        val rawPath = request.path.substringBefore('?')
        val segs = runCatching {
            rawPath.trim('/').split('/').map { URLDecoder.decode(it, "UTF-8") }
        }.getOrElse {
            writeSimple(output, 400, "Bad Request", keepAlive = false)
            return false
        }
        if (segs.isEmpty() || segs[0] != "s") {
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        if (segs.size == 1) {
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        val sessionId = segs[1]
        val session = table[sessionId]
        if (session == null) {
            writeSimple(output, 404, "Session expired", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        if (table === shareSessions &&
            !HttpShareAccessControl.authorize(
                sessionId = session.id,
                shareName = session.title.ifBlank { session.id },
                rawClientIp = socket.inetAddress?.hostAddress,
            )
        ) {
            writeSimple(output, 403, "Forbidden", keepAlive = false)
            return false
        }
        session.touch()
        val relSegs = segs.drop(2).filter { it.isNotEmpty() }
        val trailingSlash = rawPath.endsWith('/')
        val rel = relSegs.joinToString("/")
        val download = queryParam(request.path, "dl")
        // Directory listing: session root, trailing slash, or a nested folder.
        if (segs.size == 2 || trailingSlash || rel.isEmpty()) {
            if (rel.isNotEmpty() && !isSafeRelativePath(rel)) {
                writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
                return preferKeepAlive
            }
            if (download == "zip") {
                writeZipDownload(output, session, rel, headOnly)
                return false
            }
            writeDirectoryListing(output, session, rel, headOnly, preferKeepAlive)
            return preferKeepAlive
        }
        if (!isSafeRelativePath(rel)) {
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        val fileName = rel
        val entry = session.get(fileName)
        if (entry == null) {
            val index = session.listDir(rel)
            if (!index.isEmpty) {
                if (download == "zip") {
                    writeZipDownload(output, session, rel, headOnly)
                    return false
                }
                writeDirectoryListing(output, session, rel, headOnly, preferKeepAlive)
                return preferKeepAlive
            }
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }

        val body = try {
            session.acquireBody(entry)
        } catch (e: Throwable) {
            // Missing remote file / player subtitle probes: 404 only, no ERROR stack spam.
            if (e !is IOException && !isBenignNotFound(e)) logcat("ExtHttp", e)
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }

        val total = try {
            entry.sizeBytes.takeIf { it >= 1L } ?: body.size
        } catch (e: Throwable) {
            runCatching { body.close() }
            if (e !is IOException && !isBenignNotFound(e)) logcat("ExtHttp", e)
            writeSimple(output, 404, "Not Found", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        if (total < 1L) {
            runCatching { body.close() }
            writeSimple(output, 404, "Empty", keepAlive = preferKeepAlive)
            return preferKeepAlive
        }
        entry.publishSize(total)

        val rangeHeader = request.headers["range"]
        val range = parseRange(rangeHeader, total)
        if (!rangeHeader.isNullOrBlank() && range == null) {
            runCatching { body.close() }
            writeSimple(
                output,
                416,
                "Range Not Satisfiable",
                extraHeaders = listOf("Content-Range: bytes */$total"),
                keepAlive = preferKeepAlive,
            )
            return preferKeepAlive
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (total - 1L)
        if (start < 0L || end < start || start >= total) {
            runCatching { body.close() }
            writeSimple(
                output,
                416,
                "Range Not Satisfiable",
                extraHeaders = listOf("Content-Range: bytes */$total"),
                keepAlive = preferKeepAlive,
            )
            return preferKeepAlive
        }
        val contentLength = end - start + 1L
        // Open-ended / long Ranges are playback. Short finite Ranges are MX probes
        // (header, moov, resume peek) and must not become the playhead or the
        // post-seek 256 KiB window.
        val streaming = contentLength > VideoDirectLinkByteSource.VIDEO_BLOCK
        val attachment = download == "1"
        // History: first real playback GET (full file or long Range), not HEAD / probes / saves.
        if (!headOnly && !attachment && (range == null || streaming)) {
            entry.notifyPlaybackStart()
        }
        session.prepareRange(
            body,
            start,
            streaming = streaming,
        )
        val status = if (range != null) 206 else 200
        val statusText = if (range != null) "Partial Content" else "OK"
        val mime = entry.mimeType.ifBlank { mimeTypeForFileName(entry.displayName) }
        val connHeader = if (preferKeepAlive) "keep-alive" else "close"

        val headers = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $mime\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Content-Length: $contentLength\r\n")
            if (range != null) {
                append("Content-Range: bytes $start-$end/$total\r\n")
            }
            // Real file name for players that read Content-Disposition.
            // ?dl=1 saves the file. A plain link stays inline so players can stream it.
            val saveName = entry.displayName.substringAfterLast('/').substringAfterLast('\\')
            val disposition = if (attachment) "attachment" else "inline"
            append("Content-Disposition: $disposition; filename=\"${escapeHeader(saveName)}\"\r\n")
            append("Connection: $connHeader\r\n")
            if (preferKeepAlive) {
                append("Keep-Alive: timeout=${KEEP_ALIVE_TIMEOUT_SEC}\r\n")
            }
            if (table === shareSessions && !attachment) {
                // LAN share URLs use unguessable per-session tokens; let browsers cache
                // gallery images across grid/lightbox/scroll instead of re-fetching over Wi-Fi.
                append("Cache-Control: private, max-age=3600\r\n")
            } else {
                append("Cache-Control: no-store\r\n")
            }
            append("\r\n")
        }
        var bodyOpen = false
        try {
            output.write(headers.toByteArray(Charsets.US_ASCII))
            if (headOnly) {
                runCatching { body.close() }
                return preferKeepAlive
            }

            onTransferStarted(session.network)
            bodyOpen = true
            // Player pause / stop often leaves the Range open without closing TCP; write
            // then blocks forever and used to pin activeTransfers + FGS. Reset on no
            // progress. A clean FIN here is a short body, which MX stores as the file length.
            val lastProgressMs = AtomicLong(SystemClock.elapsedRealtime())
            val stallWatch = if (session.network) {
                scope.launch {
                    while (isActive) {
                        delay(BODY_STALL_CHECK_MS)
                        val idle = SystemClock.elapsedRealtime() - lastProgressMs.get()
                        if (idle >= BODY_STALL_MS) {
                            logcat("ExtHttp") {
                                "body stall ${idle}ms session=${session.id} " +
                                    "name=${PrivacyLog.file(entry.displayName)} — " +
                                    "reset socket (lane stays for 60s inactive)"
                            }
                            abortHttpClient(socket)
                            break
                        }
                    }
                }
            } else {
                null
            }
            try {
                val buf = ByteArray(minOf(HTTP_BODY_BUFFER.toLong(), contentLength).toInt().coerceAtLeast(4096))
                var remaining = contentLength
                var offset = start
                var lastWriteMs = lastProgressMs.get()
                while (remaining > 0L) {
                    val want = minOf(buf.size.toLong(), remaining).toInt()
                    val n = body.readAt(offset, buf, 0, want)
                    if (n > 0) {
                        output.write(buf, 0, n)
                        val now = SystemClock.elapsedRealtime()
                        lastWriteMs = now
                        lastProgressMs.set(now)
                        offset += n
                        remaining -= n
                        session.touch()
                        continue
                    }
                    // `-1` is a dead sticky handle (retry + reconnect). `0` is the playhead
                    // moving to a newer Range. Neither may finish as a short 200/206.
                    if (!httpBodyShouldRetryRead(n, remaining)) break
                    val idle = SystemClock.elapsedRealtime() - lastWriteMs
                    if (httpReadRetryGaveUp(idle, HTTP_READ_RETRY_MS)) break
                    body.requestReconnect()
                    // Pause watchdog stays armed only when writes block. Retries are progress
                    // enough that a path change is not a 15s FIN.
                    lastProgressMs.set(SystemClock.elapsedRealtime())
                    try {
                        Thread.sleep(HTTP_BODY_RECONNECT_DELAY_MS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                if (httpIncompleteBodyAbortsClient(remaining)) {
                    runCatching { body.close() }
                    abortHttpClient(socket)
                    return false
                }
            } catch (e: Throwable) {
                if (e !is IOException) logcat("ExtHttp", e)
                runCatching { body.close() }
                abortHttpClient(socket)
                return false
            } finally {
                stallWatch?.cancel()
                onTransferEnded(session.network)
            }
            runCatching { body.close() }
            return preferKeepAlive
        } catch (e: Throwable) {
            if (e !is IOException) logcat("ExtHttp", e)
            runCatching { body.close() }
            if (bodyOpen) abortHttpClient(socket)
            return false
        }
    }

    /** Inclusive range, or null for full resource. */
    private fun parseRange(header: String?, total: Long): Pair<Long, Long>? {
        if (header.isNullOrBlank()) return null
        // bytes=start-end | bytes=start- | bytes=-suffix
        if (!header.startsWith("bytes=", ignoreCase = true)) return null
        val spec = header.substring(6).trim()
        if (spec.contains(',')) {
            // Multi-range not supported — treat as unsatisfiable at call site.
            return null
        }
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startStr = spec.substring(0, dash)
        val endStr = spec.substring(dash + 1)
        return when {
            startStr.isEmpty() && endStr.isNotEmpty() -> {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                val len = suffix.coerceAtMost(total)
                total - len to total - 1L
            }
            startStr.isNotEmpty() && endStr.isEmpty() -> {
                val start = startStr.toLongOrNull() ?: return null
                if (start < 0L || start >= total) return null
                start to total - 1L
            }
            startStr.isNotEmpty() && endStr.isNotEmpty() -> {
                val start = startStr.toLongOrNull() ?: return null
                val end = endStr.toLongOrNull() ?: return null
                if (start < 0L || end < start || start >= total) return null
                start to minOf(end, total - 1L)
            }
            else -> null
        }
    }

    private fun writeSimple(
        output: OutputStream,
        code: Int,
        message: String,
        extraHeaders: List<String> = emptyList(),
        keepAlive: Boolean = false,
    ) {
        val body = message.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $message\r\n")
        sb.append("Content-Type: text/plain; charset=utf-8\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        for (h in extraHeaders) sb.append(h).append("\r\n")
        sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        output.write(body)
    }

    /** HTML index of registered files and (when [Session.dirSource] is set) live subdirs. */
    private fun writeDirectoryListing(
        output: OutputStream,
        session: Session,
        relativeDir: String,
        headOnly: Boolean,
        keepAlive: Boolean,
    ) {
        val rel = normalizeRelativePath(relativeDir)
        val index = session.listDir(rel)
        val heading = if (rel.isEmpty()) session.title.ifBlank { "Files" } else rel.substringAfterLast('/')
        val galleryMode = shouldRenderGalleryHtml(
            dirs = index.dirs,
            files = index.files,
            forceGallery = session.galleryMode && rel.isEmpty(),
        )
        val html = buildShareIndexHtml(
            heading = heading,
            showParent = rel.isNotEmpty(),
            dirs = index.dirs,
            files = index.files,
            galleryMode = galleryMode,
        )
        val body = html.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (!headOnly) output.write(body)
    }

    /** Zip of this folder and the folders nested under it. */
    private fun writeZipDownload(
        output: OutputStream,
        session: Session,
        relativeDir: String,
        headOnly: Boolean,
    ) {
        val rel = normalizeRelativePath(relativeDir)
        val baseZipName = if (rel.isEmpty()) {
            session.title.ifBlank { "files" }.replace('/', '_').replace('\\', '_')
        } else {
            rel.substringAfterLast('/')
        }
        val zipName = "$baseZipName.zip"
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/zip\r\n")
            append("Content-Disposition: attachment; filename=\"${escapeHeader(zipName)}\"\r\n")
            append("Transfer-Encoding: chunked\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        if (headOnly) return
        val chunked = ChunkedOutputStream(output)
        try {
            ZipOutputStream(chunked).use { zip ->
                // Most shared media (JPEG/WebP/PNG/AVIF/MP4) is already compressed;
                // store-level deflate streams at Wi-Fi wire speed without CPU bottleneck.
                zip.setLevel(Deflater.NO_COMPRESSION)
                val buf = ByteArray(HTTP_BODY_BUFFER)
                val seen = HashSet<String>()
                fun addFile(path: String, zipPath: String) {
                    if (!isSafeRelativePath(path)) return
                    val entry = session.get(path) ?: return
                    val body = try {
                        session.acquireBody(entry)
                    } catch (e: Throwable) {
                        if (e !is IOException && !isBenignNotFound(e)) logcat("ExtHttp", e)
                        return
                    }
                    try {
                        zip.putNextEntry(ZipEntry(zipPath))
                        var offset = 0L
                        while (true) {
                            val n = body.readAt(offset, buf, 0, buf.size)
                            if (n <= 0) break
                            zip.write(buf, 0, n)
                            offset += n
                        }
                        zip.closeEntry()
                    } catch (e: Throwable) {
                        runCatching { zip.closeEntry() }
                        if (e !is IOException && !isBenignNotFound(e)) logcat("ExtHttp", e)
                    } finally {
                        runCatching { body.close() }
                    }
                }
                fun walk(dirRel: String, zipPrefix: String) {
                    if (!seen.add(dirRel)) return
                    val index = session.listDir(dirRel)
                    for (name in index.files) {
                        if (!isSafeFileName(name)) continue
                        val path = if (dirRel.isEmpty()) name else "$dirRel/$name"
                        addFile(path, zipPrefix + name)
                    }
                    for (name in index.dirs) {
                        if (!isSafeFileName(name)) continue
                        val child = if (dirRel.isEmpty()) name else "$dirRel/$name"
                        if (!isSafeRelativePath(child)) continue
                        val prefix = zipPrefix + name + "/"
                        zip.putNextEntry(ZipEntry(prefix))
                        zip.closeEntry()
                        walk(child, prefix)
                    }
                }
                walk(rel, "")
            }
        } catch (e: Throwable) {
            if (e !is IOException) logcat("ExtHttp", e)
        } finally {
            runCatching { chunked.finish() }
        }
    }

    private fun queryParam(path: String, key: String): String? {
        val query = path.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            val name = if (eq < 0) part else part.substring(0, eq)
            if (name != key) continue
            if (eq < 0) return ""
            return runCatching {
                URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            }.getOrDefault("")
        }
        return null
    }

    private class ChunkedOutputStream(private val out: OutputStream) : OutputStream() {
        private val pending = ByteArrayOutputStream(64 * 1024)

        override fun write(b: Int) {
            pending.write(b)
            if (pending.size() >= 64 * 1024) flushChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            pending.write(b, off, len)
            if (pending.size() >= 64 * 1024) flushChunk()
        }

        fun finish() {
            flushChunk()
            out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
        }

        private fun flushChunk() {
            val n = pending.size()
            if (n == 0) return
            out.write("${n.toString(16)}\r\n".toByteArray(Charsets.US_ASCII))
            pending.writeTo(out)
            out.write("\r\n".toByteArray(Charsets.US_ASCII))
            pending.reset()
        }
    }

    /** SMB/WebDAV “file does not exist” — expected for players inventing subtitle URLs. */
    private fun isBenignNotFound(t: Throwable): Boolean {
        var c: Throwable? = t
        while (c != null) {
            val msg = c.message.orEmpty()
            if (msg.contains("STATUS_OBJECT_NAME_NOT_FOUND", ignoreCase = true) ||
                msg.contains("STATUS_OBJECT_PATH_NOT_FOUND", ignoreCase = true) ||
                msg.contains("STATUS_NO_SUCH_FILE", ignoreCase = true) ||
                msg.contains("404", ignoreCase = true) ||
                msg.contains("Not Found", ignoreCase = true)
            ) {
                return true
            }
            c = c.cause
        }
        return false
    }

    private fun escapeHeader(name: String): String = pathKey(name)
        .filterNot { it == '\r' || it == '\n' || it == '\u0000' }
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")

    internal fun shouldRenderGalleryHtml(
        dirs: List<String>,
        files: List<String>,
        forceGallery: Boolean = false,
    ): Boolean {
        if (files.none { isImageFileName(it) }) return false
        return forceGallery || dirs.isEmpty()
    }

    internal fun buildShareIndexHtml(
        heading: String,
        showParent: Boolean,
        dirs: List<String>,
        files: List<String>,
        galleryMode: Boolean = false,
    ): String {
        val photoCount = files.count { isImageFileName(it) }
        val videoCount = files.count { isVideoFileName(it) }
        val otherCount = files.size - photoCount - videoCount
        val categoryCount = (if (photoCount > 0) 1 else 0) +
            (if (videoCount > 0) 1 else 0) +
            (if (otherCount > 0) 1 else 0)
        val initialMode = if (galleryMode && photoCount > 0) "grid" else "files"
        val showContentFilter = files.isNotEmpty() && (!galleryMode || showParent || categoryCount > 1)
        val showModeButtons = photoCount > 0
        return buildString(files.size * 240 + 5120) {
            append("<!DOCTYPE html><html><head><meta charset=\"utf-8\"/>")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
            append("<title>").append(escapeHtml(heading)).append("</title>")
            append("<style>")
            append(":root{--bg:#f6f6f7;--fg:#18181b;--card:#fff;--border:#ddd;--muted:#666;--accent:#2563eb;--grid-size:200px;--grid-gap:12px;}")
            append("@media(max-width:600px){:root{--grid-size:100px;--grid-gap:6px;}}")
            append("@media(prefers-color-scheme:dark){:root{--bg:#111214;--fg:#f1f5f9;--card:#1c1e22;--border:#2e3138;--muted:#9ca3af;--accent:#60a5fa;}}")
            append("*{box-sizing:border-box;}")
            append("body{font-family:system-ui,-apple-system,sans-serif;margin:0;background:var(--bg);color:var(--fg);}")
            append("header{position:sticky;top:0;z-index:10;background:var(--card);border-bottom:1px solid var(--border);padding:12px 16px;display:flex;flex-wrap:wrap;gap:10px;align-items:center;}")
            append("header h1{margin:0;font-size:1.1rem;flex:1;min-width:140px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}")
            append(".meta{font-size:.85rem;color:var(--muted);margin-left:6px;font-weight:400;}")
            append(".bar{display:flex;flex-wrap:wrap;gap:6px;align-items:center;}")
            append("a.btn,button.btn,select.btn{display:inline-block;padding:6px 10px;border:1px solid var(--border);border-radius:6px;text-decoration:none;color:var(--fg);white-space:nowrap;background:var(--card);font:inherit;font-size:.86rem;cursor:pointer;}")
            append("button.btn.active{border-color:var(--accent);color:var(--accent);font-weight:600;}")
            append("main{padding:14px 16px;max-width:1440px;margin:0 auto;}")
            append("@media(max-width:600px){main{padding:10px;}}")
            append("ul.aux{list-style:none;padding:0;margin:0 0 12px;}")
            append("ul.aux li{display:flex;gap:12px;align-items:center;padding:8px 0;border-bottom:1px solid var(--border);}")
            append("ul.aux .name{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;color:var(--fg);text-decoration:none;}")
            append(".hidden{display:none!important;}")
            append("#gallery.mode-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(var(--grid-size),1fr));gap:var(--grid-gap);}")
            append("#gallery.mode-grid .card{background:var(--card);border:1px solid var(--border);border-radius:8px;overflow:hidden;display:flex;flex-direction:column;}")
            append("#gallery.mode-grid .thumb{display:block;aspect-ratio:3/4;background:#0001;overflow:hidden;cursor:pointer;}")
            append("#gallery.mode-grid .thumb img{width:100%;height:100%;object-fit:cover;display:block;}")
            append("#gallery.mode-grid .badge{aspect-ratio:3/4;display:flex;align-items:center;justify-content:center;background:#0001;color:var(--muted);font-size:.82rem;text-decoration:none;}")
            append("#gallery.mode-grid .foot{padding:5px 7px;display:flex;gap:4px;align-items:center;}")
            append("#gallery.mode-grid .cap{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.78rem;color:var(--muted);text-decoration:none;}")
            append("#gallery.mode-grid .file-dl{padding:2px 6px;font-size:.74rem;}")
            append("@media(max-width:600px){#gallery.mode-grid .foot{padding:4px;}#gallery.mode-grid .cap{font-size:.7rem;}#gallery.mode-grid .file-dl{padding:2px 5px;font-size:.68rem;}}")
            append("#gallery.mode-scroll{display:flex;flex-direction:column;align-items:center;gap:12px;}")
            append("#gallery.mode-scroll .card{width:100%;max-width:960px;background:var(--card);border:1px solid var(--border);border-radius:8px;overflow:hidden;}")
            append("#gallery.mode-scroll .thumb{display:block;cursor:pointer;}")
            append("#gallery.mode-scroll .thumb img{width:100%;height:auto;display:block;}")
            append("#gallery.mode-scroll .badge{display:none;}")
            append("#gallery.mode-scroll .foot{padding:8px 12px;display:flex;gap:10px;align-items:center;border-top:1px solid var(--border);}")
            append("#gallery.mode-scroll .cap{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.85rem;color:var(--muted);text-decoration:none;}")
            append("#gallery.mode-files{display:flex;flex-direction:column;}")
            append("#gallery.mode-files .card{display:flex;align-items:center;gap:12px;padding:8px 0;border-bottom:1px solid var(--border);}")
            append("#gallery.mode-files .thumb,#gallery.mode-files .badge{display:none;}")
            append("#gallery.mode-files .foot{display:flex;flex:1;gap:12px;align-items:center;min-width:0;}")
            append("#gallery.mode-files .cap{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--fg);text-decoration:none;}")
            append("#lb{position:fixed;inset:0;z-index:100;background:rgba(0,0,0,.94);color:#fff;display:none;flex-direction:column;}")
            append("#lb.open{display:flex;}")
            append("#lb-top{display:flex;align-items:center;gap:10px;padding:10px 14px;background:rgba(0,0,0,.6);}")
            append("#lb-title{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.9rem;}")
            append("#lb-stage{flex:1;min-height:0;position:relative;display:flex;align-items:center;justify-content:center;overflow:hidden;user-select:none;}")
            append("#lb-img{max-width:100%;max-height:100%;object-fit:contain;display:block;}")
            append(".lb-nav{position:absolute;top:0;bottom:0;width:30%;display:flex;align-items:center;cursor:pointer;background:transparent;border:0;color:#fff;font-size:2rem;opacity:.6;padding:0 16px;}")
            append(".lb-nav:hover{opacity:1;}")
            append("#lb-prev{left:0;justify-content:flex-start;}#lb-next{right:0;justify-content:flex-end;}")
            append("#lb .btn{background:rgba(255,255,255,.12);border-color:rgba(255,255,255,.25);color:#fff;}")
            append("</style></head><body>")
            append("<header>")
            append("<h1>").append(escapeHtml(heading))
            if (files.isNotEmpty()) {
                append("<span class=\"meta\">(").append(files.size).append(")</span>")
            }
            append("</h1>")
            append("<div class=\"bar\">")
            if (showContentFilter) {
                append("<button type=\"button\" class=\"btn active\" id=\"filter-all\" data-filter=\"all\">All</button>")
                if (photoCount > 0) {
                    append("<button type=\"button\" class=\"btn\" id=\"filter-photo\" data-filter=\"photo\">Photo (").append(photoCount).append(")</button>")
                }
                if (videoCount > 0) {
                    append("<button type=\"button\" class=\"btn\" id=\"filter-video\" data-filter=\"video\">Video (").append(videoCount).append(")</button>")
                }
                if (otherCount > 0) {
                    append("<button type=\"button\" class=\"btn\" id=\"filter-file\" data-filter=\"file\">Files (").append(otherCount).append(")</button>")
                }
            }
            if (showModeButtons) {
                append("<button type=\"button\" class=\"btn").append(if (initialMode == "grid") " active" else "").append("\" id=\"mode-grid\">Grid</button>")
                append("<button type=\"button\" class=\"btn\" id=\"mode-scroll\">Scroll</button>")
                append("<button type=\"button\" class=\"btn").append(if (initialMode == "files") " active" else "").append("\" id=\"mode-files\">Files</button>")
                append("<select class=\"btn\" id=\"grid-size\" aria-label=\"Grid size\">")
                append("<option value=\"auto\" selected>Grid: Auto</option>")
                append("<option value=\"100px\">Grid: 100</option>")
                append("<option value=\"150px\">Grid: 150</option>")
                append("<option value=\"200px\">Grid: 200</option>")
                append("<option value=\"260px\">Grid: 260</option>")
                append("</select>")
            }
            append("<button type=\"button\" class=\"btn\" id=\"dl-files\">Download</button>")
            append("<a class=\"btn\" href=\"?dl=zip\">Download as zip</a>")
            append("</div></header><main>")
            if (showParent || dirs.isNotEmpty()) {
                append("<ul class=\"aux\" id=\"dirs\">")
                if (showParent) {
                    append("<li><a class=\"name\" href=\"../\">..</a></li>")
                }
                for (name in dirs) {
                    val href = encodeShareHref(name) + "/"
                    append("<li><a class=\"name\" href=\"").append(href).append("\">")
                    append(escapeHtml(name)).append("/</a></li>")
                }
                append("</ul>")
            }
            append("<div id=\"gallery\" class=\"mode-").append(initialMode).append("\">")
            var photoIndex = 0
            for (name in files) {
                val href = encodeShareHref(name)
                val escName = escapeHtml(name)
                val isPhoto = isImageFileName(name)
                val isVideo = !isPhoto && isVideoFileName(name)
                val kind = when {
                    isPhoto -> "photo"
                    isVideo -> "video"
                    else -> "file"
                }
                append("<div class=\"card\" data-kind=\"").append(kind).append("\">")
                if (isPhoto) {
                    val idx = photoIndex++
                    append("<a class=\"thumb\" href=\"").append(href).append("\" data-i=\"").append(idx).append("\">")
                    if (initialMode == "grid") {
                        val prio = if (idx < 6) " fetchpriority=\"high\"" else " loading=\"lazy\""
                        append("<img src=\"").append(href).append("\" alt=\"").append(escName).append("\" decoding=\"async\"").append(prio).append("/>")
                    } else {
                        append("<img data-src=\"").append(href).append("\" alt=\"").append(escName).append("\" decoding=\"async\" loading=\"lazy\"/>")
                    }
                    append("</a>")
                } else {
                    val badgeText = if (isVideo) "VIDEO" else "FILE"
                    append("<a class=\"badge\" href=\"").append(href).append("\">").append(badgeText).append("</a>")
                }
                append("<div class=\"foot\">")
                append("<a class=\"cap\" href=\"").append(href).append("\" title=\"").append(escName).append("\">").append(escName).append("</a>")
                append("<a class=\"file-dl btn\" href=\"").append(href).append("?dl=1\" download=\"")
                append(escName).append("\">Download</a>")
                append("</div></div>")
            }
            append("</div></main>")
            if (photoCount > 0) {
                append("<div id=\"lb\" aria-hidden=\"true\">")
                append("<div id=\"lb-top\">")
                append("<span id=\"lb-pos\"></span>")
                append("<span id=\"lb-title\"></span>")
                append("<a class=\"btn\" id=\"lb-dl\" href=\"#\" download>Download</a>")
                append("<button type=\"button\" class=\"btn\" id=\"lb-close\">Close</button>")
                append("</div><div id=\"lb-stage\">")
                append("<button type=\"button\" class=\"lb-nav\" id=\"lb-prev\" aria-label=\"Previous\">&#8249;</button>")
                append("<img id=\"lb-img\" alt=\"\"/>")
                append("<button type=\"button\" class=\"lb-nav\" id=\"lb-next\" aria-label=\"Next\">&#8250;</button>")
                append("</div></div>")
            }
            append("<script>")
            append("(function(){")
            append("var gal=document.getElementById(\"gallery\"),dirs=document.getElementById(\"dirs\");")
            append("var modes={grid:document.getElementById(\"mode-grid\"),scroll:document.getElementById(\"mode-scroll\"),files:document.getElementById(\"mode-files\")};")
            append("var gridSel=document.getElementById(\"grid-size\");")
            append("function hydrateImages(){var imgs=gal.querySelectorAll(\"img[data-src]\");for(var i=0;i<imgs.length;i++){imgs[i].src=imgs[i].getAttribute(\"data-src\");imgs[i].removeAttribute(\"data-src\");}}")
            append("function setMode(m){if(!gal)return;gal.className=\"mode-\"+m;for(var k in modes){if(modes[k])modes[k].classList.toggle(\"active\",k===m);}if(gridSel)gridSel.classList.toggle(\"hidden\",m!==\"grid\");if(m===\"grid\"||m===\"scroll\")hydrateImages();}")
            append("if(modes.grid)modes.grid.onclick=function(){setMode(\"grid\");};")
            append("if(modes.scroll)modes.scroll.onclick=function(){setMode(\"scroll\");};")
            append("if(modes.files)modes.files.onclick=function(){setMode(\"files\");};")
            append("if(gridSel){gridSel.classList.toggle(\"hidden\",gal.className!==\"mode-grid\");gridSel.onchange=function(){var v=gridSel.value;if(v===\"auto\")document.documentElement.style.removeProperty(\"--grid-size\");else document.documentElement.style.setProperty(\"--grid-size\",v);};}")
            append("var filterBtns=document.querySelectorAll(\"button[data-filter]\");")
            append("function setFilter(f){for(var i=0;i<filterBtns.length;i++){filterBtns[i].classList.toggle(\"active\",filterBtns[i].getAttribute(\"data-filter\")===f);}if(dirs)dirs.classList.toggle(\"hidden\",f!==\"all\");var cards=gal.querySelectorAll(\".card\");for(var j=0;j<cards.length;j++){var k=cards[j].getAttribute(\"data-kind\");cards[j].classList.toggle(\"hidden\",f!==\"all\"&&k!==f);}if(f===\"photo\"&&modes.grid)setMode(\"grid\");else if(f!==\"all\"&&modes.files)setMode(\"files\");}")
            append("for(var fi=0;fi<filterBtns.length;fi++){(function(b){b.onclick=function(){setFilter(b.getAttribute(\"data-filter\"));};})(filterBtns[fi]);}")
            append("document.getElementById(\"dl-files\").onclick=function(){")
            append("var links=document.querySelectorAll(\"a.file-dl\");var delay=0;")
            append("for(var i=0;i<links.length;i++){var card=links[i].closest(\".card\");if(card&&card.classList.contains(\"hidden\"))continue;(function(el,d){setTimeout(function(){el.click();},d);})(links[i],delay);delay+=300;}")
            append("};")
            if (photoCount > 0) {
                append("var thumbs=Array.prototype.slice.call(document.querySelectorAll(\"#gallery a.thumb\"));")
                append("var items=thumbs.map(function(a){var img=a.querySelector(\"img\");return{src:a.getAttribute(\"href\"),name:img?img.getAttribute(\"alt\"):\"\"};});")
                append("var lb=document.getElementById(\"lb\"),lbImg=document.getElementById(\"lb-img\"),lbPos=document.getElementById(\"lb-pos\"),lbTitle=document.getElementById(\"lb-title\"),lbDl=document.getElementById(\"lb-dl\");")
                append("var cur=-1;")
                append("function preload(idx){if(idx>=0&&idx<items.length){var p=new Image();p.src=items[idx].src;}}")
                append("function show(idx){if(!items.length)return;cur=(idx+items.length)%items.length;var it=items[cur];")
                append("lbImg.src=it.src;lbImg.alt=it.name;lbPos.textContent=(cur+1)+\" / \"+items.length;lbTitle.textContent=it.name;")
                append("lbDl.href=it.src+\"?dl=1\";lbDl.setAttribute(\"download\",it.name);lb.classList.add(\"open\");lb.setAttribute(\"aria-hidden\",\"false\");")
                append("preload(cur+1);preload(cur-1);}")
                append("function close(){lb.classList.remove(\"open\");lb.setAttribute(\"aria-hidden\",\"true\");cur=-1;}")
                append("thumbs.forEach(function(a,i){a.onclick=function(e){e.preventDefault();show(i);};});")
                append("document.getElementById(\"lb-prev\").onclick=function(){show(cur-1);};")
                append("document.getElementById(\"lb-next\").onclick=function(){show(cur+1);};")
                append("document.getElementById(\"lb-close\").onclick=close;")
                append("document.addEventListener(\"keydown\",function(e){if(cur<0)return;if(e.key===\"Escape\")close();else if(e.key===\"ArrowRight\"||e.key===\" \")show(cur+1);else if(e.key===\"ArrowLeft\")show(cur-1);});")
                append("var tx=0;var st=document.getElementById(\"lb-stage\");")
                append("st.addEventListener(\"touchstart\",function(e){if(e.touches.length===1)tx=e.touches[0].clientX;},{passive:true});")
                append("st.addEventListener(\"touchend\",function(e){if(cur<0||!e.changedTouches.length)return;var dx=e.changedTouches[0].clientX-tx;if(Math.abs(dx)>40)show(dx<0?cur+1:cur-1);},{passive:true});")
            }
            append("})();")
            append("</script></body></html>")
        }
    }

    internal fun encodeShareHref(name: String): String = buildString {
        for (b in name.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                append(ch)
            } else {
                append('%')
                append("0123456789ABCDEF"[c ushr 4])
                append("0123456789ABCDEF"[c and 0xf])
            }
        }
    }

    private fun escapeHtml(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                else -> append(c)
            }
        }
    }

    private const val MAX_SESSIONS = 16
    private const val MIN_STABLE_PORT = 1024
    private const val MAX_PORT = 65535
    private const val STABLE_TOKEN_DOMAIN = "LocalViewer external HTTP session v1"
    private const val TOKEN_SALT_BYTES = 32
    private const val HEX_DIGITS = "0123456789abcdef"
    private const val MAX_CONCURRENT_CONNECTIONS = 16
    private const val MAX_FILE_NAME_LENGTH = 1024
    private const val MAX_RELATIVE_PATH_LENGTH = 2048
    private const val MAX_RELATIVE_DEPTH = 16
    private const val MAX_REQUEST_LINE_LENGTH = 4096
    private const val MAX_HEADER_LINE_LENGTH = 8192
    private const val MAX_HEADER_COUNT = 64
    private const val MAX_REQUESTS_PER_CONNECTION = 100
    private const val KEEP_ALIVE_TIMEOUT_SEC = 60
    private const val DIR_INDEX_CACHE_MS = 5_000L

    /** Idle timeout while reading request line + headers only. */
    private const val REQUEST_HEADER_TIMEOUT_MS = 15_000

    /** TrafficStats tag for loopback HTTP ("LHTTP" truncated). Must be set before accept/create. */
    private const val LOOPBACK_HTTP_TRAFFIC_TAG = 0x4C485454

    /** TrafficStats tag for LAN share HTTP ("LANH"). */
    private const val LAN_HTTP_TRAFFIC_TAG = 0x4C414E48

    /**
     * No successful body write for this long, and no SMB retry in progress → player
     * paused (full buffer) or stopped. Reset the socket so [activeTransfers] drops.
     * The next Range reconnects. Reset, not FIN: a clean close is a short body.
     */
    private const val BODY_STALL_MS = 15_000L
    private const val BODY_STALL_CHECK_MS = 3_000L
    private const val HTTP_BODY_RECONNECT_DELAY_MS = 400L

    /**
     * No [StreamBody.readAt] for this long → drop the SMB lane. Session token stays;
     * the next Range reopens one lane.
     */
    private const val INACTIVE_MS = 60_000L

    /** Loopback Range body + socket buffer. 64 KiB was 80 copies/syscalls per 40 Mbps. */
    private const val HTTP_BODY_BUFFER = 256 * 1024
}

/**
 * Retry only transport/sticky death (`-1`). `0` is the playhead moving to a newer
 * Range, or a finished read — reconnecting the shared warm body fights the new Range.
 * The old Range's socket is reset; it is not a clean short body.
 */
internal fun httpBodyShouldRetryRead(n: Int, remaining: Long): Boolean = n < 0 && remaining > 0L

/**
 * A 200/206 that ends before [remaining] bytes is a successful short file to MX Player.
 * It stores that length, then the next open starts at 0 and seek closes the player.
 * Reset the TCP connection instead.
 */
internal fun httpIncompleteBodyAbortsClient(remaining: Long): Boolean = remaining > 0L

/**
 * Dead sticky reads keep the Range open across a path change. The 15s pause watchdog
 * is only a blocked write. Giving up at that same 15s used to FIN the response and
 * poison MX playback history.
 */
internal fun httpReadRetryGaveUp(idleMs: Long, giveUpMs: Long): Boolean = idleMs >= giveUpMs

/** TCP RST. A graceful close after a short Content-Length body is what MX records. */
internal fun abortHttpClient(socket: Socket) {
    runCatching { socket.setSoLinger(true, 0) }
    runCatching { socket.close() }
}

/** How long a dead sticky read may stall one Range before [abortHttpClient]. */
internal const val HTTP_READ_RETRY_MS = 60_000L

/**
 * True when a new **streaming** Range is a seek or a resume away from byte 0.
 * Callers must not pass header / moov / resume peeks (those are not streaming).
 * Playing from the start and retrying the same playhead keep the 4×1 MiB pipeline.
 */
internal fun httpRangeIsPlaybackSeek(previousPlayhead: Long, start: Long): Boolean {
    if (start <= 0L) return false
    if (previousPlayhead == Long.MIN_VALUE) return true
    return start != previousPlayhead
}
