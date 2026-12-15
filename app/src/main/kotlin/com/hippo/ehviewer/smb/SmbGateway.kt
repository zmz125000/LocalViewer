package com.hippo.ehviewer.smb

import android.net.TrafficStats
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.Directory
import com.hierynomus.smbj.share.DiskShare
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.gallery.RamByteSink
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseMutationRefresh
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.DirPresence
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.RemoteChild
import com.hippo.ehviewer.library.RemoteDirectorySlimPlan
import com.hippo.ehviewer.library.RemoteFileStat
import com.hippo.ehviewer.library.SMB_PROMOTE_MAX_LEAVES
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipCdParse
import com.hippo.ehviewer.library.ZipCentralDirectory
import com.hippo.ehviewer.library.ZipMemberByteSource
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.library.ZipMemberTooLargeException
import com.hippo.ehviewer.library.applySlimDirectoryHidden
import com.hippo.ehviewer.library.browseEntryFolderRoot
import com.hippo.ehviewer.library.classifyRemoteListing
import com.hippo.ehviewer.library.classifyRemoteListingWithPeeks
import com.hippo.ehviewer.library.confirmedMissingRemoteDirectories
import com.hippo.ehviewer.library.directoriesNeedingDeepScanOnMtimeChange
import com.hippo.ehviewer.library.hiddenDirectoriesNeedingDeepScan
import com.hippo.ehviewer.library.isDotHiddenName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isPromotableLeafDirName
import com.hippo.ehviewer.library.isProtectedSystemName
import com.hippo.ehviewer.library.isShallowIncompleteListing
import com.hippo.ehviewer.library.isUntrustedSlimLiveFileListing
import com.hippo.ehviewer.library.isUntrustedSlimLiveListing
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.mergeRemoteDirectorySlimRefresh
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.peekIndicatesHiddenDir
import com.hippo.ehviewer.library.planRemoteDirectorySlimRefresh
import com.hippo.ehviewer.library.preferCompleteFolderGalleries
import com.hippo.ehviewer.library.probeNomediaDirectories
import com.hippo.ehviewer.library.replaceSlimDirectFilesFromLive
import com.hippo.ehviewer.library.selectCachedFolderListing
import com.hippo.ehviewer.library.withHiddenFlags
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.util.PrivacyLog
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.ArrayDeque
import java.util.Collections
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * smbj helper with a **per-host multiplexed session pool**.
 *
 * ## Goals
 * 1. Concurrent SMB downloads (reader prefetch + thumbs)
 * 2. Reuse sessions for same host + user (tree-connect extra shares as needed)
 * 3. Stay under Win11 ~20 inbound session limit (cap TCP sessions, multiplex ops)
 * 4. Keep-alive idle sessions **while the process is foreground** (pings pause on
 *    ProcessLifecycle ON_STOP; sockets stay until screen-off / Recents / path change).
 *    Extra unused data TCPs are released after [IDLE_RELEASE_MS] so they leave the
 *    browse async group; one data + list stay.
 *
 * ## Pool model
 * - **Budget:** max [maxConnectionsPerHost] TCP/SMB **data** sessions per `host:port`
 *   (Advanced → SMB concurrent connections), plus one reserved list TCP. Data may
 *   borrow that list socket only after the data budget is full and every data TCP
 *   is out of multiplex slots.
 * - **Placement:** by default, concurrent data ops spread across TCPs before
 *   multiplexing. Advanced → Prefer SMB multiplexing instead fills available
 *   handle slots on existing TCPs before growing, retaining the same connection
 *   and [opsPerSession] limits.
 * - **Session identity:** `host|port|user|domain|password`
 * - **Multi-user same host:** several sources may share `host:port` with different
 *   usernames. List has one reserved TCP — a new user may idle-steal that slot (or
 *   grow a data TCP and borrow it for listing). Data may idle-steal other-cred TCPs
 *   when at [maxConnectionsPerHost]. Steal detaches under the pool lock then closes
 *   sockets asynchronously — sync close over EasyTier blocked the host pool (release
 *   hang on second username). Acquire waits use a wall-clock budget so freeSignal
 *   chatter cannot spin forever.
 * - **Retire only** on transport / session death / idle other-cred steal — never on
 *   access-denied / not-found
 *
 * ## TCP vs smbj
 * We only set standard socket options ([KeepAliveSocketFactory]: SO_KEEPALIVE, TCP_NODELAY)
 * and smbj timeouts. We do **not** reimplement TCP; health is inferred from smbj I/O
 * and optional idle SMB probes. Circuit-breaker only after repeated connect/path failures.
 *
 * ## Async transport (Advanced toggle)
 * Off: smbj [DirectTcpTransport] — one Packet Reader thread per TCP (legacy).
 * On: three [AsynchronousChannelGroup]s (list / browse / video). Sticky video uses
 * the video group so listing does not share that group with playback.
 * A new play leaves the sticky TCP and any open file alone; the next GET
 * multiplexes another file on the same session.
 * Browse thumbs are [ShareOp.Background]: an interactive data wait or new play
 * cancels them so they retry after the reader / video takes the slot.
 */
object SmbGateway {
    private const val POOL_CAPACITY = 5

    /**
     * Concurrent file/list ops multiplexed on one TCP session (smbj message IDs).
     * Range matches Advanced → SMB multiplex slider (1–20, default 10).
     */
    private const val OPS_PER_SESSION_MIN = 1
    private const val OPS_PER_SESSION_MAX = 20

    /** Extra TCP per host used only for folder list/peek. Not counted in [maxConnectionsPerHost]. */
    private const val LIST_RESERVED_SESSIONS = 1

    /**
     * Hard cap on simultaneous ops **per host** (all sessions including the list TCP).
     * Sized for the slider max so [hostOpSlots] does not silently clip the user budget.
     */
    private const val MAX_SAFE_HOST_OPS = (POOL_CAPACITY + LIST_RESERVED_SESSIONS) * OPS_PER_SESSION_MAX

    private const val KEEPALIVE_INTERVAL_MS = 40_000L

    /** Skip probe if the session ran a successful op recently. */
    private const val KEEPALIVE_IDLE_BEFORE_PING_MS = 35_000L

    /**
     * Extra gallery TCPs (above [MIN_WARM_DATA_SESSIONS]) unused this long are closed
     * so they leave the browse async group. The last data session + reserved list stay
     * and keep getting pings while the app is in the foreground.
     */
    private const val IDLE_RELEASE_MS = 90_000L
    private const val MIN_WARM_DATA_SESSIONS = 1
    private const val ACQUIRE_WAIT_MS = 12_000L

    /** Long enough for large comic page transfers on a busy LAN. */
    private const val SMB_IO_TIMEOUT_SEC = 120L

    /** Outer await for a process-scoped list job (shallow+deep). */
    private const val LIST_AWAIT_TIMEOUT_MS = 180_000L

    /** Deep peek/classify budget after shallow paint; keep shallow on expiry. */
    private const val DEEP_CLASSIFY_TIMEOUT_MS = 180_000L

    /**
     * Share-enum is a one-shot IPC$ client. Keep timeouts short so a hung LOGOFF/pipe
     * cannot freeze the RPC root spinner for the full browse budget (was 120s).
     */
    private const val SHARE_ENUM_TIMEOUT_SEC = 12L

    /**
     * Max FSCTL_PIPE_TRANSCEIVE output for [MsSrvsShareEnum]. Values **> 64 KiB** make
     * SMB 3.1.1 Windows return STATUS_INVALID_PARAMETER (same constraint as smbj-rpc#165).
     */
    private const val SHARE_ENUM_TRANSACT_BUFFER = 64 * 1024

    /** First connect-failure backoff; doubles each trip until [COOLDOWN_MAX_MS]. */
    private const val COOLDOWN_BASE_MS = 1_000L

    /** Cap reconnect cooldown (battery drain guard) — max 10s between host retries. */
    private const val COOLDOWN_MAX_MS = 3_000L
    private const val PATH_CHANGE_DEBOUNCE_MS = 1_000L

    /** Ops multiplexed per TCP session (fixed when the session is opened). */
    fun opsPerSession(): Int = Settings.smbOpsPerSession.value.coerceIn(OPS_PER_SESSION_MIN, OPS_PER_SESSION_MAX)

    /**
     * Max TCP sessions per host. Advanced → SMB concurrent connections.
     */
    fun maxConnectionsPerHost(): Int = Settings.multiThreadDownload.value.coerceIn(1, POOL_CAPACITY)

    fun maxConnectionsPerSource(): Int = maxConnectionsPerHost()

    /**
     * App-level download/list gate. sessions × multiplex, bounded by [MAX_SAFE_HOST_OPS].
     */
    fun maxConcurrentOpsPerHost(): Int = (maxConnectionsPerHost() * opsPerSession()).coerceIn(1, MAX_SAFE_HOST_OPS)

    /** Multiplex slider changed — drop pools so new sessions use the new op/session budget. */
    fun onPoolBudgetChanged() {
        logcat { "SmbGateway: pool budget → connections=${maxConnectionsPerHost()} ops/session=${opsPerSession()}" }
        // Never close smbj sockets on the UI thread (see [dropAllSessions]).
        dropAllSessionsAsync(cancelLists = true, clearCircuits = false)
    }

    private enum class ShareOp { Data, List, Background }

    /** Thumb / cover I/O cancelled so a reader or new play can take the data slot. */
    private class YieldCancellation : CancellationException("SMB yield to interactive")

    private const val YIELD_RETRY_MS = 80L
    private const val BACKGROUND_BACKOFF_MS = 40L

    private val backgroundCancels = ConcurrentHashMap.newKeySet<() -> Unit>()

    private fun yieldBackgroundOps(reason: String) {
        if (backgroundCancels.isEmpty()) return
        val victims = backgroundCancels.toList()
        logcat { "SmbGateway: yield ${victims.size} background op(s) ($reason)" }
        victims.forEach { cancel -> runCatching { cancel.invoke() } }
    }

    fun isVideoPlayLive(): Boolean = videoStickies.isNotEmpty()

    private suspend fun <T> withBackgroundRetry(block: suspend () -> T): T {
        while (true) {
            try {
                return supervisorScope {
                    val deferred = async { block() }
                    val cancel = { deferred.cancel(YieldCancellation()) }
                    backgroundCancels.add(cancel)
                    try {
                        deferred.await()
                    } finally {
                        backgroundCancels.remove(cancel)
                    }
                }
            } catch (e: CancellationException) {
                coroutineContext.ensureActive()
                if (e.isYieldCancellation()) {
                    delay(YIELD_RETRY_MS)
                    continue
                }
                throw e
            }
        }
    }

    private fun Throwable.isYieldCancellation(): Boolean {
        var cur: Throwable? = this
        while (cur != null) {
            if (cur is YieldCancellation) return true
            cur = cur.cause
        }
        return false
    }

    private enum class TransportRole { Browse, List, Video }

    private fun smbConfig(forList: Boolean = false): SmbConfig = smbConfig(if (forList) TransportRole.List else TransportRole.Browse)

    private fun smbConfig(role: TransportRole): SmbConfig {
        peekSmbConfig(role)?.let { return it }
        return synchronized(configLock) {
            peekSmbConfig(role) ?: buildSmbConfig(role).also { storeSmbConfig(role, it) }
        }
    }

    private fun peekSmbConfig(role: TransportRole): SmbConfig? = when (role) {
        TransportRole.Browse -> config
        TransportRole.List -> listConfig
        TransportRole.Video -> videoConfig
    }

    private fun storeSmbConfig(role: TransportRole, value: SmbConfig) {
        when (role) {
            TransportRole.Browse -> config = value
            TransportRole.List -> listConfig = value
            TransportRole.Video -> videoConfig = value
        }
    }

    /**
     * Build smbj [SmbConfig]s off the main thread. [SmbConfig.builder] loads SLF4J via
     * ServiceLoader (APK ZipFile reads) — that must not run during [SmbGateway] class init
     * on ProcessLifecycle ON_START.
     */
    fun prewarm() {
        smbConfig(TransportRole.Browse)
        smbConfig(TransportRole.List)
        smbConfig(TransportRole.Video)
    }

    /**
     * Advanced toggles (SMB3-only / encryption / async transport) changed — rebuild
     * [SmbConfig] and drop browse pools **and** sticky video/FUSE so the next op
     * reconnects with the new dialects/capabilities/transport.
     */
    fun onProtocolSettingsChanged() {
        synchronized(configLock) {
            storeSmbConfig(TransportRole.Browse, buildSmbConfig(TransportRole.Browse))
            storeSmbConfig(TransportRole.List, buildSmbConfig(TransportRole.List))
            storeSmbConfig(TransportRole.Video, buildSmbConfig(TransportRole.Video))
        }
        logcat {
            "SmbGateway: protocol settings changed " +
                "(smb3Only=${Settings.smb3Only.value}, encrypt=${Settings.smbEncryptData.value}, " +
                "async=${Settings.smbAsyncTransport.value}, crypto=${SmbCrypto.providerName}) — " +
                "resetting browse, list, and sticky"
        }
        dropAllSessionsAsync(cancelLists = true, clearCircuits = false)
        dropStickySessions("protocol")
    }

    private fun buildSmbConfig(role: TransportRole): SmbConfig {
        val builder = SmbConfig.builder()
            .withNegotiatedBufferSize()
            .withTimeout(SMB_IO_TIMEOUT_SEC, TimeUnit.SECONDS)
            .withSoTimeout(SMB_IO_TIMEOUT_SEC, TimeUnit.SECONDS)
            .withSocketFactory(KeepAliveSocketFactory)
            .withSecurityProvider(SmbCrypto.provider)
            // SMB 3.x requires signing in smbj 0.14.0; leaving this false throws at build().
            .withSigningEnabled(true)
            .withEncryptData(Settings.smbEncryptData.value)
        if (Settings.smbAsyncTransport.value) {
            builder.withTransportLayerFactory(
                when (role) {
                    TransportRole.Browse -> SmbAsyncTransport.factory
                    TransportRole.List -> SmbAsyncTransport.listFactory
                    TransportRole.Video -> SmbAsyncTransport.videoFactory
                },
            )
        }
        // Default smbj dialects: 3.1.1 … 2.0.2. SMB3-only drops 2.x.
        if (Settings.smb3Only.value) {
            builder.withDialects(
                SMB2Dialect.SMB_3_1_1,
                SMB2Dialect.SMB_3_0_2,
                SMB2Dialect.SMB_3_0,
            )
        }
        return builder.build()
    }

    /**
     * Config for in-house [MsSrvsShareEnum] only (NetrShareEnum over IPC$\srvsvc).
     *
     * Cap transact/read/write at 64 KiB — larger MaxOutputResponse is rejected on
     * SMB 3.1.1 Windows. Independent of Advanced async toggle; encryption off (pipe
     * IOCTL + session encryption is fragile). Short timeouts; caller force-closes.
     */
    private fun smbConfigForShareEnum(): SmbConfig {
        val builder = SmbConfig.builder()
            .withReadBufferSize(SHARE_ENUM_TRANSACT_BUFFER)
            .withWriteBufferSize(SHARE_ENUM_TRANSACT_BUFFER)
            .withTransactBufferSize(SHARE_ENUM_TRANSACT_BUFFER)
            .withTimeout(SHARE_ENUM_TIMEOUT_SEC, TimeUnit.SECONDS)
            .withSoTimeout(SHARE_ENUM_TIMEOUT_SEC, TimeUnit.SECONDS)
            .withSocketFactory(KeepAliveSocketFactory)
            .withSecurityProvider(SmbCrypto.provider)
            .withSigningEnabled(true)
            .withEncryptData(false)
        if (Settings.smb3Only.value) {
            builder.withDialects(
                SMB2Dialect.SMB_3_1_1,
                SMB2Dialect.SMB_3_0_2,
                SMB2Dialect.SMB_3_0,
            )
        }
        return builder.build()
    }

    private val sequenceWindowField by lazy {
        Connection::class.java.getDeclaredField("sequenceWindow").apply { isAccessible = true }
    }

    /**
     * One-line negotiate dump so htop / speed gaps can be matched to dialect, credits,
     * and which MAC implementation is running. Safe to call more than once.
     */
    private fun logNegotiated(role: String, host: String, port: Int, connection: Connection, session: Session) {
        runCatching {
            val ctx = connection.connectionContext
            val proto = connection.negotiatedProtocol
            logcat {
                "SmbGateway: negotiated role=$role $host:$port " +
                    "dialect=${proto.dialect} " +
                    "maxRead=${proto.maxReadSize} maxWrite=${proto.maxWriteSize} " +
                    "maxTransact=${proto.maxTransactSize} " +
                    "multiCredit=${ctx.supportsMultiCredit()} " +
                    "credits=${availableCredits(connection)} " +
                    "serverSign=${if (ctx.isServerRequiresSigning) {
                        "required"
                    } else if (ctx.isServerSigningEnabled) {
                        "enabled"
                    } else {
                        "off"
                    }} " +
                    "sessionSign=${session.isSigningRequired} " +
                    "encryptPref=${Settings.smbEncryptData.value} " +
                    "serverEncrypt=${ctx.supportsEncryption()} " +
                    "crypto=${SmbCrypto.providerName} " +
                    "transport=${roleTransportName(role)} " +
                    "browseHosts=${browsePoolHostCount()} sticky=${stickyConnectionCount()} " +
                    "httpStickyFree=${httpStickyPoolAvailable()}/${httpStickyPoolSize()}"
            }
        }.onFailure { e ->
            logcat { "SmbGateway: negotiated role=$role $host:$port (partial) ${e.message}" }
        }
    }

    private fun availableCredits(connection: Connection): String = runCatching {
        val window = sequenceWindowField.get(connection) ?: return@runCatching "?"
        val credits = window.javaClass.getMethod("available").invoke(window) ?: return@runCatching "?"
        credits.toString()
    }.getOrDefault("?")

    private fun roleTransportName(role: String): String {
        val cfg = when (role) {
            "list" -> smbConfig(TransportRole.List)
            "sticky" -> smbConfig(TransportRole.Video)
            else -> smbConfig(TransportRole.Browse)
        }
        return cfg.transportLayerFactory.javaClass.simpleName
    }

    /**
     * Rebuilt when Advanced SMB dialect/encryption toggles change.
     * Always read via [smbConfig]; never cache a stale client config across toggles.
     * Null until first [smbConfig] / [prewarm] so class init does not hit smbj/SLF4J disk I/O.
     */
    private val configLock = Any()

    @Volatile
    private var config: SmbConfig? = null

    @Volatile
    private var listConfig: SmbConfig? = null

    @Volatile
    private var videoConfig: SmbConfig? = null

    private val hostPools = ConcurrentHashMap<String, HostPool>()
    private val browseKeepAlivePings = AtomicBoolean(true)
    private val connectedHosts = ConcurrentHashMap.newKeySet<String>()
    private val _connectionRevision = MutableStateFlow(0L)

    /** Passive SMB-pool signal for UI only; this never probes or gates network work. */
    val connectionRevision = _connectionRevision.asStateFlow()

    fun isHostConnected(host: String, port: Int): Boolean = hostKey(host, port) in connectedHosts

    /** Connected-pool signal for this source's live TCP endpoint (see [endpointHost]). */
    fun isSourceConnected(source: SmbSourceEntity): Boolean = isHostConnected(endpointHost(source), source.port)

    private fun setHostConnected(key: String, connected: Boolean) {
        val changed = if (connected) connectedHosts.add(key) else connectedHosts.remove(key)
        if (changed) _connectionRevision.update { it + 1L }
    }

    /**
     * Live Fuse / HTTP sticky [Connection]s (outside [hostPools]). Closed by [dropStickySessions]
     * on screen-off in limited keep-alive mode.
     */
    private val stickyConnections = ConcurrentHashMap.newKeySet<Connection>()

    /**
     * Sticky TCPs opened for a [beginVideoPlay] generation. A newer play does not
     * close them: SMB multiplex keeps the current file open and the next GET opens
     * another file on the same [DiskShare]. PDF / non-video FUSE stickies are not
     * registered here. Screen-off still drops these via [dropStickySessions].
     */
    private data class VideoSticky(val epoch: Int, val connection: Connection)

    private val videoStickies = ConcurrentHashMap.newKeySet<VideoSticky>()
    private val videoPlayEpoch = AtomicInteger(0)
    private val videoPlayListeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * Bump the video generation and yield browse thumbs. Does not close the sticky
     * TCP or the file already open: the app calls this before the external player
     * sends a GET, and a leftover open with no new request is harmless. When a GET
     * does arrive, [openStickyConnection] multiplexes the next file on that session.
     *
     * Listeners are in-app playback only. HTTP warm bodies stay until their own
     * idle timeout or an explicit close.
     *
     * One call per play. Prefetch shares this generation — do not invoke again for it.
     */
    fun beginVideoPlay(reason: String): Int {
        val epoch = videoPlayEpoch.incrementAndGet()
        logcat { "SmbGateway: begin video play epoch=$epoch ($reason)" }
        videoPlayListeners.forEach { listener ->
            runCatching { listener.invoke() }
        }
        yieldBackgroundOps("video-play-$epoch")
        return epoch
    }

    fun currentVideoPlayEpoch(): Int = videoPlayEpoch.get()

    fun addVideoPlayListener(listener: () -> Unit) {
        videoPlayListeners.addIfAbsent(listener)
    }

    /**
     * Cap concurrent **video** sticky file opens (HTTP loopback + in-app streamdoc).
     * That many files share one sticky TCP via SMB multiplex.
     */
    private const val HTTP_STICKY_POOL_SIZE = 5

    /** Safety bound if an evicted SMB transport does not release its permit promptly. */
    private const val HTTP_STICKY_WAIT_TIMEOUT_MS = 10_000L
    private val httpStickyPermits = Semaphore(HTTP_STICKY_POOL_SIZE)

    /**
     * One logical claim on an HTTP sticky slot.
     *
     * A pressure eviction cancels the lease synchronously so the replacement video can
     * acquire the slot without waiting for slow smbj transport teardown. The worker's
     * normal `finally` release is idempotent and cannot over-release the semaphore.
     */
    class HttpStickyLease internal constructor() {
        private val state = AtomicInteger(LEASE_IDLE)

        internal fun attach(): Boolean = state.compareAndSet(LEASE_IDLE, LEASE_ACQUIRED)

        internal fun release(): Boolean = state.compareAndSet(LEASE_ACQUIRED, LEASE_IDLE)

        /** @return true when cancellation must release an acquired semaphore permit. */
        internal fun cancel(): Boolean {
            while (true) {
                when (state.get()) {
                    LEASE_CANCELLED -> return false
                    LEASE_IDLE -> {
                        if (state.compareAndSet(LEASE_IDLE, LEASE_CANCELLED)) return false
                    }
                    LEASE_ACQUIRED -> {
                        if (state.compareAndSet(LEASE_ACQUIRED, LEASE_CANCELLED)) return true
                    }
                }
            }
        }

        private companion object {
            const val LEASE_IDLE = 0
            const val LEASE_ACQUIRED = 1
            const val LEASE_CANCELLED = 2
        }
    }

    internal fun newHttpStickyLease(): HttpStickyLease = HttpStickyLease()

    internal fun cancelHttpStickyLease(lease: HttpStickyLease) {
        if (lease.cancel()) releaseHttpStickyPermit("preempt")
    }

    /**
     * Called when the HTTP sticky pool is under pressure (before blocking for a slot).
     * [ExternalHttpStreamServer] registers this to close idle warm video bodies and free TCPs.
     */
    @Volatile
    var onHttpStickyPoolPressure: (() -> Unit)? = null

    /** Free slots in the HTTP sticky pool (0…[HTTP_STICKY_POOL_SIZE]). */
    fun httpStickyPoolAvailable(): Int = httpStickyPermits.availablePermits

    fun httpStickyPoolSize(): Int = HTTP_STICKY_POOL_SIZE

    /** Live Fuse/HTTP sticky TCP connections (outside the browse pool). */
    fun stickyConnectionCount(): Int = stickyConnections.size

    /** Browse-pool host keys still held (usually 0 after ON_STOP). */
    fun browsePoolHostCount(): Int = hostPools.size
    private val poolCreateLock = Mutex()
    private val sourceIdToHostKey = ConcurrentHashMap<Long, String>()
    private val hostKeyToSourceIds = ConcurrentHashMap<String, MutableSet<Long>>()
    private val hostConnectLocks = ConcurrentHashMap<String, Mutex>()
    private val hostCircuits = ConcurrentHashMap<String, HostCircuit>()
    private val connectGuard = SmbConnectGuard()
    private val lastPathChangeMs = AtomicLong(0L)

    private val gatewayScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listJobs = ConcurrentHashMap<String, Deferred<List<BrowseEntryRemote>>>()

    private data class HostCircuit(
        val failures: AtomicInteger = AtomicInteger(0),
        val cooldownUntilMs: AtomicLong = AtomicLong(0L),
    )

    /**
     * One authenticated SMB session (one TCP toward Win11 quota).
     * Multiple ops run concurrently via [opSlots] — smbj multiplexes on the connection.
     */
    private class PooledSession(
        val credKey: String,
        val client: SMBClient,
        val connection: Connection,
        val session: Session,
        val reservedForList: Boolean = false,
        /** Last finished user op. Keep-alive ping must not bump this or extra TCPs never idle-release. */
        val lastUsedMs: AtomicLong = AtomicLong(System.currentTimeMillis()),
    ) {
        private val shares = ConcurrentHashMap<String, DiskShare>()
        private val shareLock = Any()

        /** Snapshot of [opsPerSession] at open — do not resize mid-life. */
        val opsLimit: Int = opsPerSession()
        val opSlots = Semaphore(opsLimit)
        val outstanding = AtomicInteger(0)
        val retired = AtomicBoolean(false)

        val isConnected: Boolean
            get() = !retired.get() && connection.isConnected

        // Called under the host pool lock: never wait for a tree-connect network request.
        fun hasShare(shareName: String): Boolean = shares[shareName]?.isConnected == true

        /**
         * Cached tree connect. Reopens if the share was closed under us (common after
         * archive keep-open teardown / idle kill) so folder list never sticks on
         * "DiskShare has already been closed" until process death.
         */
        fun diskShare(shareName: String): DiskShare {
            shares[shareName]?.takeIf { it.isConnected }?.let { return it }
            return synchronized(shareLock) {
                shares[shareName]?.let { existing ->
                    if (existing.isConnected) return existing
                    runCatching { existing.close() }
                    shares.remove(shareName)
                }
                val opened = session.connectShare(shareName) as DiskShare
                shares[shareName] = opened
                opened
            }
        }

        /** Drop a dead tree without retiring the whole TCP session. */
        fun dropShare(shareName: String) = synchronized(shareLock) {
            shares.remove(shareName)?.let { runCatching { it.close() } }
        }

        /**
         * Lightweight health check. Prefer a real tree op when a share is open;
         * otherwise rely on [Connection.isConnected] (half-open still possible).
         */
        fun ping(): Boolean {
            if (!isConnected) return false
            val probe = synchronized(shareLock) { shares.entries.firstOrNull() }
            return if (probe != null) {
                try {
                    probe.value.folderExists("")
                    true
                } catch (e: SMBApiException) {
                    // Access / path errors still mean the session is alive.
                    isIgnorableListError(e) || !isSessionRejectError(e)
                } catch (e: Throwable) {
                    !isTransportError(e) && !isSessionRejectError(e) && isConnected
                }
            } else {
                isConnected
            }
        }

        fun closeQuietly() {
            retired.set(true)
            synchronized(shareLock) {
                shares.values.forEach { runCatching { it.close() } }
                shares.clear()
            }
            runCatching { connection.close() }
            runCatching { session.close() }
            runCatching { client.close() }
        }
    }

    private class HostPool(val hostPortKey: String) {
        private val sessions = ArrayList<PooledSession>(POOL_CAPACITY)
        private val sessionsLock = Any()
        private val size = AtomicInteger(0)
        private val growLock = Mutex()
        private val closed = AtomicBoolean(false)

        /**
         * Host-wide op gate (≤ [MAX_SAFE_HOST_OPS]). Matches the Advanced multiplex
         * slider max so high-throughput configs are not silently clipped.
         */
        private val hostOpSlots = Semaphore(MAX_SAFE_HOST_OPS)

        /** Wakes waiters when an op finishes or a session is added. */
        private val freeSignal = Channel<Unit>(Channel.CONFLATED)
        private var keepAliveJob: Job? = null

        /** Interactive data acquires currently blocked on a slot. */
        private val interactiveWaiters = AtomicInteger(0)

        fun startKeepAlive() {
            if (keepAliveJob?.isActive == true) return
            keepAliveJob = gatewayScope.launch {
                while (isActive && !closed.get()) {
                    delay(KEEPALIVE_INTERVAL_MS)
                    if (closed.get()) break
                    pingIdleSessions()
                }
            }
        }

        private fun stopKeepAlive() {
            keepAliveJob?.cancel()
            keepAliveJob = null
        }

        /** ProcessLifecycle ON_STOP: keep idle retirement running without network probes. */
        fun pauseKeepAlive() {
            if (size.get() > 0) startKeepAlive()
        }

        /** ProcessLifecycle ON_START: resume pings; first op still retires a half-open TCP. */
        fun resumeKeepAlive() {
            if (closed.get() || size.get() == 0) return
            startKeepAlive()
            // Do not wait [KEEPALIVE_INTERVAL_MS] to notice sockets the OS already aborted.
            gatewayScope.launch { pingIdleSessions() }
        }

        /**
         * Drop client-side sessions whose TCP is already gone. Safe on the main thread:
         * socket close is async. Returns live (data+list) count after the sweep.
         *
         * Must run on ProcessLifecycle ON_START **before** Activity ON_RESUME: folder
         * view skips listing while [connectedHosts] is still true.
         */
        fun retireDisconnectedNow(): Int {
            val dead = synchronized(sessionsLock) {
                sessions.filter { !it.retired.get() && !it.connection.isConnected }
            }
            val idleDead = ArrayList<PooledSession>(dead.size)
            for (ps in dead) {
                ps.retired.set(true)
                if (ps.outstanding.get() <= 0) {
                    synchronized(sessionsLock) {
                        if (sessions.remove(ps)) {
                            size.updateAndGet { (it - 1).coerceAtLeast(0) }
                        }
                    }
                    idleDead.add(ps)
                }
                signalFree()
            }
            if (idleDead.isNotEmpty()) {
                logcat {
                    "SmbGateway: host $hostPortKey foreground swept ${idleDead.size} dead session(s)"
                }
                gatewayScope.launch {
                    idleDead.forEach { runCatching { it.closeQuietly() } }
                }
            }
            val live = liveDataCount() + liveListCount()
            dropEmptyPoolIfDisconnected()
            return live
        }

        private fun dropEmptyPoolIfDisconnected() {
            if (liveDataCount() + liveListCount() > 0) return
            setHostConnected(hostPortKey, false)
            if (size.get() == 0) {
                stopKeepAlive()
                hostPools.remove(hostPortKey, this)
            }
        }

        private fun signalFree() {
            freeSignal.trySend(Unit)
        }

        /**
         * Probe only **idle** sessions (no outstanding ops). Does not remove them from
         * the pool while probing — previous design evacuated the free list and starved
         * concurrent downloads during keep-alive.
         *
         * Extra data TCPs unused for [IDLE_RELEASE_MS] are closed (oldest first) so they
         * leave the browse async group. [MIN_WARM_DATA_SESSIONS] + the reserved list
         * stay and are pinged.
         */
        private fun pingIdleSessions() {
            sweepDeadSessions()
            val candidates = synchronized(sessionsLock) {
                sessions.filter { !it.retired.get() && it.outstanding.get() == 0 && it.isConnected }
                    .sortedWith(
                        compareBy<PooledSession> { it.reservedForList }
                            .thenBy { it.lastUsedMs.get() },
                    )
            }
            if (candidates.isEmpty()) {
                dropEmptyPoolIfDisconnected()
                return
            }
            var kept = 0
            var dropped = 0
            var released = 0
            val now = System.currentTimeMillis()
            for (ps in candidates) {
                if (closed.get()) break
                if (ps.outstanding.get() != 0 || ps.retired.get()) {
                    kept++
                    continue
                }
                val idleMs = now - ps.lastUsedMs.get()
                if (idleMs < KEEPALIVE_IDLE_BEFORE_PING_MS) {
                    kept++
                    continue
                }
                if (retireIdleExtra(ps, now)) {
                    released++
                } else if (!browseKeepAlivePings.get() || isHostCoolingDown(hostPortKey)) {
                    kept++
                } else if (ps.ping()) {
                    kept++
                } else {
                    markDyingAndMaybeClose(ps)
                    dropped++
                }
            }
            if (dropped > 0 || released > 0) signalFree()
            dropEmptyPoolIfDisconnected()
            if (dropped > 0 || released > 0 || kept > 0) {
                logcat {
                    "SmbGateway: keep-alive $hostPortKey idle-ok≈$kept dropped=$dropped " +
                        "released=$released sessions=${size.get()}"
                }
            }
        }

        private fun retireIdleExtra(ps: PooledSession, nowMs: Long): Boolean {
            val retired = synchronized(sessionsLock) {
                // A handle may have opened or finished since the idle snapshot. Recheck
                // under the same lock used to reserve handles before detaching this TCP.
                if (ps !in sessions || ps.retired.get() || !ps.connection.isConnected ||
                    !smbShouldReleaseIdleData(
                        ps.reservedForList,
                        ps.outstanding.get(),
                        nowMs - ps.lastUsedMs.get(),
                        liveDataCount(),
                        MIN_WARM_DATA_SESSIONS,
                        IDLE_RELEASE_MS,
                    )
                ) {
                    false
                } else {
                    ps.retired.set(true)
                    sessions.remove(ps)
                    size.updateAndGet { (it - 1).coerceAtLeast(0) }
                    true
                }
            }
            if (retired) {
                // Slow SMB CLOSE/LOGOFF must not block retirement of the other idle TCPs.
                SmbAsyncClose.run { ps.closeQuietly() }
            }
            return retired
        }

        private fun liveDataCount(): Int = synchronized(sessionsLock) {
            sessions.count {
                smbCountsTowardDataCap(it.retired.get(), it.reservedForList, it.connection.isConnected)
            }
        }

        private fun liveListCount(): Int = synchronized(sessionsLock) {
            sessions.count {
                !it.retired.get() && it.reservedForList && it.connection.isConnected
            }
        }

        /** Drop client-side sessions whose TCP is already gone so they cannot fill the cap. */
        private fun sweepDeadSessions(): Int {
            val dead = synchronized(sessionsLock) {
                sessions.filter { !it.retired.get() && !it.connection.isConnected }
            }
            if (dead.isEmpty()) return 0
            dead.forEach { markDyingAndMaybeClose(it) }
            logcat {
                "SmbGateway: host $hostPortKey swept ${dead.size} disconnected session(s), " +
                    "data=${liveDataCount()}/${maxConnectionsPerHost()}"
            }
            return dead.size
        }

        private fun poolDebugSummary(): String = synchronized(sessionsLock) {
            if (sessions.isEmpty()) return@synchronized "empty"
            sessions.joinToString(",") { ps ->
                val role = if (ps.reservedForList) "L" else "D"
                val st = when {
                    ps.retired.get() -> "dead"
                    !ps.connection.isConnected -> "down"
                    else -> "up"
                }
                "$role$st o=${ps.outstanding.get()}/${ps.opsLimit} p=${ps.opSlots.availablePermits}"
            }
        }

        private fun tryReserveSession(
            credKey: String,
            shareName: String,
            reservedOnly: Boolean,
            dataOnly: Boolean,
            allowBusyData: Boolean = false,
        ): PooledSession? = synchronized(sessionsLock) {
            val matching = sessions.filter { !it.retired.get() && it.credKey == credKey && it.isConnected }
                .filter { ps ->
                    when {
                        reservedOnly -> ps.reservedForList
                        dataOnly -> !ps.reservedForList
                        else -> true
                    }
                }
            if (dataOnly) {
                val place = smbPlaceDataOp(
                    outstanding = IntArray(matching.size) { matching[it].outstanding.get() },
                    availableSlots = IntArray(matching.size) { matching[it].opSlots.availablePermits },
                    maxConnections = maxConnectionsPerHost(),
                    allowBusyData = allowBusyData,
                    hasShare = BooleanArray(matching.size) { matching[it].hasShare(shareName) },
                    preferMultiplex = Settings.smbPreferMultiplex.value,
                    lastUsedMs = LongArray(matching.size) { matching[it].lastUsedMs.get() },
                )
                val ps = (place as? SmbDataPlacement.Use)?.let { matching[it.index] } ?: return@synchronized null
                return@synchronized takeSlot(ps)
            }
            val ordered = matching.sortedWith(
                compareByDescending<PooledSession> { it.reservedForList }
                    .thenByDescending { it.hasShare(shareName) }
                    .thenBy { it.outstanding.get() },
            )
            for (ps in ordered) {
                takeSlot(ps)?.let { return@synchronized it }
            }
            null
        }

        private fun takeSlot(ps: PooledSession): PooledSession? {
            if (!ps.opSlots.tryAcquire()) return null
            if (ps.retired.get() || !ps.connection.isConnected) {
                ps.opSlots.release()
                return null
            }
            ps.outstanding.incrementAndGet()
            return ps
        }

        /**
         * Matching-cred TCP with a free slot.
         * Data placement follows the multiplex preference and connection budget.
         * List fallback only when the data budget is already full (do not absorb
         * concurrent files onto the reserved list TCP instead of growing).
         */
        private fun tryReserveExisting(
            credKey: String,
            shareName: String,
            forList: Boolean,
        ): PooledSession? {
            tryReserveSession(credKey, shareName, reservedOnly = forList, dataOnly = !forList)
                ?.let { return it }
            if (!forList && liveDataCount() >= maxConnectionsPerHost()) {
                tryReserveSession(credKey, shareName, reservedOnly = true, dataOnly = false)
                    ?.let { return it }
            }
            return null
        }

        /**
         * End one op. If the session was marked dying, the **last** outstanding op closes it
         * (never close while siblings still read — that crashed high multiplex throughput).
         */
        private fun releaseOp(ps: PooledSession, killSession: Boolean) {
            // Idle time starts when the last handle finishes, including cancellation.
            ps.lastUsedMs.set(System.currentTimeMillis())
            if (killSession) {
                ps.retired.set(true)
            }
            val left = ps.outstanding.decrementAndGet()
            if (!ps.retired.get()) {
                ps.opSlots.release()
            }
            if (ps.retired.get() && left <= 0) {
                removeAndClose(ps)
            }
            signalFree()
        }

        private fun markDyingAndMaybeClose(ps: PooledSession) {
            ps.retired.set(true)
            if (ps.outstanding.get() <= 0) {
                removeAndClose(ps)
            }
            // else: last in-flight op's releaseOp will close
            signalFree()
        }

        private fun removeAndClose(ps: PooledSession) {
            synchronized(sessionsLock) {
                if (sessions.remove(ps)) {
                    size.updateAndGet { (it - 1).coerceAtLeast(0) }
                }
            }
            ps.closeQuietly()
        }

        /**
         * Free one TCP owned by a **different** credential so [credKey] can grow.
         * [listOnly]=true targets the reserved list slot (needed when a second username
         * lists the same host while async keep-alive holds the first user's list TCP).
         *
         * Detach under [sessionsLock], then tear down sockets **off this thread** —
         * smbj close over EasyTier/VPN can block for soTimeout and used to freeze the
         * whole host pool (release hang when opening a second username).
         *
         * [force]=true retires even with in-flight ops (marks dying; last releaser / async
         * close finishes teardown). Used after the acquire wall-clock budget expires.
         */
        private fun retireOneOtherCred(
            credKey: String,
            listOnly: Boolean = false,
            force: Boolean = false,
        ): Boolean {
            val victim = synchronized(sessionsLock) {
                sessions.firstOrNull {
                    !it.retired.get() &&
                        it.reservedForList == listOnly &&
                        it.credKey != credKey &&
                        it.isConnected &&
                        (force || it.outstanding.get() == 0)
                }?.also {
                    sessions.remove(it)
                    size.updateAndGet { (it - 1).coerceAtLeast(0) }
                    it.retired.set(true)
                }
            } ?: return false
            logcat {
                "SmbGateway: host $hostPortKey idle-steal ${if (listOnly) "list" else "data"} " +
                    "TCP for another username" + if (force) " (force)" else ""
            }
            // Never close under sessionsLock / growLock — EasyTier path can stall.
            // If ops are still in flight, last releaseOp closes; only async-close when idle
            // (closing under concurrent smbj reads has crashed high multiplex).
            if (victim.outstanding.get() <= 0) {
                SmbAsyncClose.run { victim.closeQuietly() }
            }
            signalFree()
            return true
        }

        private suspend fun tryGrow(
            credKey: String,
            shareName: String,
            forList: Boolean,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
        ): PooledSession? {
            sweepDeadSessions()
            // Apply the configured placement policy before considering another TCP.
            tryReserveExisting(credKey, shareName, forList)?.let { return it }
            if (connectGuard.isCoolingDown(hostPortKey)) {
                return tryReserveSession(
                    credKey,
                    shareName,
                    reservedOnly = forList,
                    dataOnly = !forList,
                    allowBusyData = true,
                )
            }
            val atCap = if (forList) {
                liveListCount() >= LIST_RESERVED_SESSIONS
            } else {
                liveDataCount() >= maxConnectionsPerHost()
            }
            if (atCap && !retireOneOtherCred(credKey, listOnly = forList)) return null
            return growLock.withLock {
                if (closed.get()) return@withLock null
                // Another waiter may have opened a TCP; recheck its available slots
                // under the configured placement policy before opening another.
                tryReserveExisting(credKey, shareName, forList)?.let { return@withLock it }
                val stillAtCap = if (forList) {
                    liveListCount() >= LIST_RESERVED_SESSIONS
                } else {
                    liveDataCount() >= maxConnectionsPerHost()
                }
                if (stillAtCap) {
                    if (!retireOneOtherCred(credKey, listOnly = forList)) return@withLock null
                    val stillFull = if (forList) {
                        liveListCount() >= LIST_RESERVED_SESSIONS
                    } else {
                        liveDataCount() >= maxConnectionsPerHost()
                    }
                    if (stillFull) return@withLock null
                }
                val opened = try {
                    openSession(forList)
                } catch (e: Throwable) {
                    if (isHostCapacityError(e) || e is SmbConnectSuppressedException && connectGuard.isCoolingDown(hostPortKey)) {
                        logcat {
                            "SmbGateway: host $hostPortKey at capacity on open — keeping existing sessions"
                        }
                        return@withLock tryReserveSession(
                            credKey,
                            shareName,
                            reservedOnly = forList,
                            dataOnly = !forList,
                            allowBusyData = true,
                        )
                    }
                    throw e
                }
                check(opened.opSlots.tryAcquire())
                opened.outstanding.incrementAndGet()
                synchronized(sessionsLock) { sessions.add(opened) }
                size.incrementAndGet()
                startKeepAlive()
                logcat {
                    "SmbGateway: host $hostPortKey opened ${if (forList) "list" else "data"} TCP " +
                        "data=${liveDataCount()}/${maxConnectionsPerHost()} " +
                        "list=${liveListCount()}/$LIST_RESERVED_SESSIONS"
                }
                opened
            }
        }

        private data class Acquired(val session: PooledSession, val heldHostSlot: Boolean)

        private suspend fun acquire(
            credKey: String,
            shareName: String,
            kind: ShareOp,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
        ): Acquired {
            if (kind == ShareOp.List) return acquireList(credKey, shareName, openSession)
            if (kind == ShareOp.Background) return acquireBackground(credKey, shareName, openSession)
            if (!hostOpSlots.tryAcquire()) {
                interactiveWaiters.incrementAndGet()
                try {
                    yieldBackgroundOps("host-op-wait $hostPortKey")
                    hostOpSlots.acquire()
                } finally {
                    interactiveWaiters.decrementAndGet()
                }
            }
            try {
                return Acquired(
                    acquireDataSession(credKey, shareName, openSession, yieldThumbs = true),
                    heldHostSlot = true,
                )
            } catch (e: Throwable) {
                hostOpSlots.release()
                throw e
            }
        }

        private suspend fun acquireBackground(
            credKey: String,
            shareName: String,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
        ): Acquired {
            while (interactiveWaiters.get() > 0) {
                delay(BACKGROUND_BACKOFF_MS)
            }
            hostOpSlots.acquire()
            try {
                return Acquired(
                    acquireDataSession(credKey, shareName, openSession, yieldThumbs = false),
                    heldHostSlot = true,
                )
            } catch (e: Throwable) {
                hostOpSlots.release()
                throw e
            }
        }

        private fun canBorrowDataForList(): Boolean = interactiveWaiters.get() == 0 && !isVideoPlayLive()

        /** Prefer reserved list TCP; else borrow/grow a matching-cred data TCP for listing. */
        private suspend fun tryBorrowDataForList(
            credKey: String,
            shareName: String,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
        ): Acquired? {
            if (!canBorrowDataForList() || !hostOpSlots.tryAcquire()) return null
            tryReserveSession(credKey, shareName, reservedOnly = false, dataOnly = true)
                ?.let { return Acquired(it, heldHostSlot = true) }
            // New username often has no data TCP yet — grow one (may idle-steal other cred).
            tryGrow(credKey, shareName, forList = false, openSession)
                ?.let { return Acquired(it, heldHostSlot = true) }
            hostOpSlots.release()
            return null
        }

        private suspend fun acquireList(
            credKey: String,
            shareName: String,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
        ): Acquired {
            tryReserveSession(credKey, shareName, reservedOnly = true, dataOnly = false)
                ?.let { return Acquired(it, heldHostSlot = false) }
            tryGrow(credKey, shareName, forList = true, openSession)
                ?.let { return Acquired(it, heldHostSlot = false) }
            tryBorrowDataForList(credKey, shareName, openSession)?.let { return it }

            // Wall-clock budget: freeSignal is conflated and keep-alive/other-user ops
            // can keep waking us without ever freeing *this* cred's list slot — counting
            // only receive timeouts spun forever (release + EasyTier second username).
            val deadlineNs = System.nanoTime() + ACQUIRE_WAIT_MS * 3 * 1_000_000L
            var forcedSteal = false
            while (true) {
                tryReserveSession(credKey, shareName, reservedOnly = true, dataOnly = false)
                    ?.let { return Acquired(it, heldHostSlot = false) }
                tryGrow(credKey, shareName, forList = true, openSession)
                    ?.let { return Acquired(it, heldHostSlot = false) }
                tryBorrowDataForList(credKey, shareName, openSession)?.let { return it }

                val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                if (remainingMs == 0L) {
                    if (!forcedSteal) {
                        forcedSteal = true
                        // Other user's list TCP still busy — detach anyway so we can grow.
                        retireOneOtherCred(credKey, listOnly = true, force = true)
                        tryGrow(credKey, shareName, forList = true, openSession)
                            ?.let { return Acquired(it, heldHostSlot = false) }
                        tryBorrowDataForList(credKey, shareName, openSession)?.let { return it }
                        // One short grace after force-steal for openSession / freeSignal.
                        withTimeoutOrNull(ACQUIRE_WAIT_MS) { freeSignal.receive() }
                        continue
                    }
                    error(
                        "SMB host $hostPortKey list busy: no free list slot " +
                            "(data=${liveDataCount()}/${maxConnectionsPerHost()}, " +
                            "list=${liveListCount()}/$LIST_RESERVED_SESSIONS)",
                    )
                }
                withTimeoutOrNull(remainingMs.coerceAtMost(ACQUIRE_WAIT_MS)) {
                    freeSignal.receive()
                }
            }
        }

        private suspend fun acquireDataSession(
            credKey: String,
            shareName: String,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
            yieldThumbs: Boolean,
        ): PooledSession {
            tryReserveExisting(credKey, shareName, forList = false)?.let { return it }
            tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }

            var waiting = false
            val deadlineNs = System.nanoTime() + ACQUIRE_WAIT_MS * 3 * 1_000_000L
            var forcedSteal = false
            try {
                while (true) {
                    if (yieldThumbs && !waiting) {
                        waiting = true
                        interactiveWaiters.incrementAndGet()
                        yieldBackgroundOps("data-wait $hostPortKey")
                    }
                    sweepDeadSessions()
                    tryReserveExisting(credKey, shareName, forList = false)?.let { return it }
                    tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }

                    val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
                    if (remainingMs == 0L) {
                        sweepDeadSessions()
                        tryReserveExisting(credKey, shareName, forList = false)?.let { return it }
                        tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }
                        if (!forcedSteal && liveDataCount() >= maxConnectionsPerHost()) {
                            forcedSteal = true
                            retireOneOtherCred(credKey, listOnly = false, force = true)
                            tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }
                            withTimeoutOrNull(ACQUIRE_WAIT_MS) { freeSignal.receive() }
                            continue
                        }
                        error(
                            "SMB host $hostPortKey busy: no free op slot for this user " +
                                "(sessions=${liveDataCount()}/${maxConnectionsPerHost()}, " +
                                "ops/session=${opsPerSession()}, hostOps≤$MAX_SAFE_HOST_OPS, " +
                                "pool=${poolDebugSummary()})",
                        )
                    }
                    withTimeoutOrNull(remainingMs.coerceAtMost(ACQUIRE_WAIT_MS)) {
                        freeSignal.receive()
                    }
                    tryReserveExisting(credKey, shareName, forList = false)?.let { return it }
                    if (liveDataCount() >= maxConnectionsPerHost()) {
                        if (retireOneOtherCred(credKey)) {
                            tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }
                        }
                    } else {
                        tryGrow(credKey, shareName, forList = false, openSession)?.let { return it }
                    }
                }
            } finally {
                if (waiting) interactiveWaiters.decrementAndGet()
            }
        }

        fun retireMatchingCred(credKey: String) {
            val doomed = synchronized(sessionsLock) {
                sessions.filter { it.credKey == credKey }.also { list ->
                    sessions.removeAll(list.toSet())
                }
            }
            doomed.forEach { ps ->
                ps.retired.set(true)
                size.updateAndGet { (it - 1).coerceAtLeast(0) }
            }
            signalFree()
            // Force-close off caller if needed — dead path can block Socket.close.
            if (doomed.isNotEmpty()) {
                gatewayScope.launch {
                    doomed.forEach { ps -> runCatching { ps.closeQuietly() } }
                }
            }
        }

        fun isClosed(): Boolean = closed.get()

        /**
         * Reject new borrows and detach sessions **synchronously**. Socket teardown is
         * [closeSockets] (often async) so [dropAllSessionsAsync] never leaves a live
         * map-removed pool that still accepts ops until close runs.
         */
        fun markClosed(): List<PooledSession> {
            closed.set(true)
            setHostConnected(hostPortKey, false)
            stopKeepAlive()
            val snapshot = synchronized(sessionsLock) {
                val copy = sessions.toList()
                sessions.clear()
                copy
            }
            size.set(0)
            snapshot.forEach { it.retired.set(true) }
            signalFree()
            return snapshot
        }

        fun closeSockets(sessions: List<PooledSession>) {
            sessions.forEach { ps ->
                runCatching { ps.closeQuietly() }
            }
        }

        fun closeAll() {
            closeSockets(markClosed())
        }

        /**
         * Run [block] under host-op + per-session multiplex slots.
         *
         * On transport death: mark session dying but **do not close sockets until the last
         * in-flight op releases** — closing under concurrent smbj reads crashed the process
         * at 5 sessions × 3 multiplex under large-page load.
         */
        suspend fun <T> borrowForShare(
            credKey: String,
            shareName: String,
            kind: ShareOp,
            openSession: suspend (reservedForList: Boolean) -> PooledSession,
            block: suspend (DiskShare) -> T,
        ): T {
            check(!closed.get()) { "SMB host pool closed" }
            val acquired = acquire(credKey, shareName, kind, openSession)
            val ps = acquired.session
            var killSession = false
            try {
                if (!ps.isConnected) {
                    killSession = true
                    throw IOException("SMB session disconnected")
                }
                val disk = ps.diskShare(shareName)
                val result = block(disk)
                return result
            } catch (e: Throwable) {
                if (isShareClosedError(e)) {
                    // Tree dead; drop cached DiskShare. Retire session if transport also gone.
                    ps.dropShare(shareName)
                }
                val cancelledCaller = e is CancellationException ||
                    e.isYieldCancellation() ||
                    !coroutineContext.isActive
                val fileAbort = isFileHandleAbortError(e)
                killSession = when {
                    // DiskShare gone: retire-and-replace. File-handle abort / caller cancel
                    // must not kill a TCP that is still connected.
                    isShareClosedError(e) -> true
                    cancelledCaller || fileAbort -> !ps.connection.isConnected
                    else -> isTransportError(e) ||
                        isSessionRejectError(e) ||
                        !ps.isConnected
                }
                throw e
            } finally {
                releaseOp(ps, killSession = killSession || closed.get())
                if (acquired.heldHostSlot) hostOpSlots.release()
            }
        }
    }

    private suspend fun <T> withHostConnect(
        source: SmbSourceEntity,
        password: String,
        block: () -> T,
    ): T = hostConnectLocks.getOrPut(hostKey(endpointHost(source), source.port)) { Mutex() }.withLock {
        coroutineContext.ensureActive()
        guardedConnect(source, password, block)
    }

    private fun <T> guardedConnect(source: SmbSourceEntity, password: String, block: () -> T): T {
        val key = hostKey(endpointHost(source), source.port)
        val credential = credKey(source, password)
        connectGuard.checkAllowed(key, credential)
        var attempt = 0
        while (true) {
            try {
                return block().also {
                    connectGuard.connected(key)
                    SmbConnectionNotices.connected(endpointHost(source))
                }
            } catch (error: Throwable) {
                if (error !is CancellationException &&
                    attempt == 0 &&
                    isPeerResetError(error)
                ) {
                    attempt++
                    logcat {
                        "SmbGateway: peer reset during connect to $key (${error.message}) — retrying once"
                    }
                    continue
                }
                if (error !is CancellationException) {
                    connectGuard.failed(
                        key,
                        credential,
                        authentication = isSmbAuthenticationFailure(error),
                        transient = isSmbTransientConnectFailure(error),
                    )
                    SmbConnectionNotices.failed(endpointHost(source), error)
                }
                throw error
            }
        }
    }

    private fun auth(source: SmbSourceEntity, password: String): AuthenticationContext {
        val user = source.username.ifBlank { "Guest" }
        return AuthenticationContext(user, password.toCharArray(), source.domain)
    }

    /**
     * TCP host used for connect / pool / circuit keys.
     *
     * Main (default channel): always [SmbSourceEntity.host].
     * EasyTier channel overrides this to prefer [SmbSourceEntity.easytierHost] while the
     * tunnel is up — keep all connect sites on [endpointHost] so merges stay one-line.
     * Disk cache / [sourceConfigKey] identity stay on the regular host.
     */
    private fun endpointHost(source: SmbSourceEntity): String = source.host

    private fun credPrefix(source: SmbSourceEntity): String = buildString {
        append(endpointHost(source).trim().lowercase(Locale.US))
        append('|')
        append(source.port)
        append('|')
        append(source.username)
        append('|')
        append(source.domain)
        append('|')
    }

    private fun credKey(source: SmbSourceEntity, password: String): String = credPrefix(source) + password

    /** Configured share on the source (empty = server root: list shares via MS-SRVS). */
    private fun fixedShare(source: SmbSourceEntity): String = source.share.trim().trim('/')

    /** True when the source has no fixed share — browse path starts with a share name. */
    fun isServerRootSource(source: SmbSourceEntity): Boolean = fixedShare(source).isEmpty()

    /**
     * Disk share + path inside that share for a browse-relative path.
     * - Fixed share: entity share + pathPrefix + relative.
     * - Server root: first relative segment is the share; rest is the path (pathPrefix ignored).
     */
    private data class SmbLocation(val share: String, val pathInShare: String)

    private fun resolveLocation(source: SmbSourceEntity, relative: String): SmbLocation {
        val fixed = fixedShare(source)
        if (fixed.isNotEmpty()) {
            return SmbLocation(fixed, joinPath(source.pathPrefix, relative))
        }
        val segs = relative.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        require(segs.isNotEmpty()) {
            "SMB share name required (server-root source needs a share as the first path segment)"
        }
        val share = segs.first()
        val rest = segs.drop(1).joinToString("/")
        return SmbLocation(share, joinPath("", rest))
    }

    private fun joinPath(prefix: String, vararg parts: String): String {
        val segments = buildList {
            if (prefix.isNotBlank()) add(prefix.trim('/'))
            parts.forEach { p ->
                val t = p.trim('/')
                if (t.isNotEmpty()) add(t)
            }
        }
        return segments.joinToString("\\")
    }

    private fun joinRelative(parent: String, child: String): String = if (parent.isEmpty()) child else "$parent/$child"

    /**
     * Enumerate disk shares via [MsSrvsShareEnum] (NetrShareEnum level 1 over IPC$).
     * Hides IPC and admin shares (names ending with `$`).
     */
    private fun listDiskShareNamesOnSession(session: Session): List<String> = MsSrvsShareEnum.listSharesLevel1(session)
        .asSequence()
        .filter { it.type and MsSrvsShareEnum.STYPE_TYPE_MASK == MsSrvsShareEnum.STYPE_DISKTREE }
        .map { it.name.trim() }
        .filter { it.isNotEmpty() }
        .filterNot { it.endsWith('$') }
        .distinct()
        .sortedWith { a, b -> naturalCompare(a, b) }
        .toList()

    private fun shareRootEntries(names: List<String>): List<BrowseEntryRemote> = names.map { name ->
        BrowseEntryRemote.Directory(
            name = name,
            hasVideo = false,
            hasGallery = false,
            presence = DirPresence.Navigable,
        )
    }

    private suspend fun listShareRootEntries(
        source: SmbSourceEntity,
        password: String,
    ): List<BrowseEntryRemote> = withIOContext {
        val host = endpointHost(source)
        ensureHostNotCoolingDown(host, source.port)
        trackSource(source)
        val connectJob = coroutineContext[Job]
        withHostConnect(source, password) {
            // Dedicated 64 KiB-transact client — see [smbConfigForShareEnum].
            val smbClient = SMBClient(smbConfigForShareEnum())
            val connecting = AtomicReference<SMBClient?>(smbClient)
            val cancelClose = connectJob?.closeFileOnCancelling(connecting)
            val t0 = System.nanoTime()
            fun elapsedMs() = (System.nanoTime() - t0) / 1_000_000L
            try {
                // Skip session.logoff after IPC$ enum — LOGOFF can wait full transactTimeout.
                val connection = smbClient.connectSmb(host, source.port)
                try {
                    val session = connection.authenticate(auth(source, password))
                    val names = listDiskShareNamesOnSession(session)
                    clearHostCircuit(host, source.port)
                    setHostConnected(hostKey(host, source.port), true)
                    logcat {
                        "SmbGateway: share-enum ok host=$host shares=${names.size} ${elapsedMs()}ms"
                    }
                    shareRootEntries(names)
                } finally {
                    runCatching { connection.close(true) }
                }
            } catch (e: Throwable) {
                connectJob?.ensureActive()
                if (e is CancellationException) throw e
                noteConnectFailure(host, e)
                logcat {
                    "SmbGateway: share-enum failed host=$host ${elapsedMs()}ms: ${e.message}"
                }
                throw e
            } finally {
                cancelClose?.dispose()
                connecting.set(null)
                runCatching { smbClient.close() }
            }
        }
    }

    private fun hostKey(host: String, port: Int) = "${host.trim().lowercase(Locale.US)}:$port"

    private fun trackSource(source: SmbSourceEntity) {
        val key = hostKey(endpointHost(source), source.port)
        sourceIdToHostKey[source.id] = key
        hostKeyToSourceIds.getOrPut(key) {
            java.util.concurrent.ConcurrentHashMap.newKeySet()
        }.add(source.id)
    }

    private fun isHostCoolingDown(key: String): Boolean {
        val circuit = hostCircuits[key] ?: return false
        return System.currentTimeMillis() < circuit.cooldownUntilMs.get()
    }

    private fun ensureHostNotCoolingDown(host: String, port: Int) {
        val key = hostKey(host, port)
        val circuit = hostCircuits[key] ?: return
        val until = circuit.cooldownUntilMs.get()
        val now = System.currentTimeMillis()
        if (now < until) {
            val leftSec = ((until - now + 999) / 1000).coerceAtLeast(1)
            throw IOException(
                "SMB host $host unreachable or recovering — retry in ${leftSec}s ",
            )
        }
    }

    private fun clearHostCircuit(host: String, port: Int) {
        hostCircuits.remove(hostKey(host, port))
    }

    private fun tripHostCircuit(key: String, networkUnreachable: Boolean) {
        setHostConnected(key, false)
        val circuit = hostCircuits.getOrPut(key) { HostCircuit() }
        val n = circuit.failures.incrementAndGet().coerceAtMost(8)
        val base = if (networkUnreachable) COOLDOWN_BASE_MS * 2 else COOLDOWN_BASE_MS
        val cooldown = min(base * (1L shl (n - 1).coerceAtMost(5)), COOLDOWN_MAX_MS)
        circuit.cooldownUntilMs.set(System.currentTimeMillis() + cooldown)
        logcat {
            "SmbGateway: host $key circuit open ${cooldown}ms (failures=$n, unreachable=$networkUnreachable)"
        }
    }

    private fun tripHostCircuit(host: String, port: Int, error: Throwable) {
        tripHostCircuit(hostKey(host, port), networkUnreachable = isNetworkUnreachable(error))
    }

    fun disconnect(sourceId: Long) {
        listJobs.keys.filter { it.startsWith("$sourceId|") }.forEach { key ->
            listJobs.remove(key)?.cancel()
        }
        BrowseSession.invalidateSmbListing(sourceId)
        BrowseSession.clearSmbSegments(sourceId)
        val key = sourceIdToHostKey.remove(sourceId)
        if (key != null) {
            hostKeyToSourceIds[key]?.remove(sourceId)
            val remaining = hostKeyToSourceIds[key]
            if (remaining.isNullOrEmpty()) {
                hostKeyToSourceIds.remove(key)
                setHostConnected(key, false)
                val pool = hostPools.remove(key)
                if (pool != null) {
                    val sessions = pool.markClosed()
                    gatewayScope.launch { runCatching { pool.closeSockets(sessions) } }
                }
            }
            // If other sources remain on this host, leave the host pool (shared sessions).
        }
    }

    fun disconnectAll() {
        sourceIdToHostKey.keys.toList().forEach { id ->
            listJobs.keys.filter { it.startsWith("$id|") }.forEach { key ->
                listJobs.remove(key)?.cancel()
            }
            BrowseSession.invalidateSmbListing(id)
            BrowseSession.clearSmbSegments(id)
        }
        sourceIdToHostKey.values.toSet().forEach { setHostConnected(it, false) }
        sourceIdToHostKey.clear()
        hostKeyToSourceIds.clear()
        val doomed = hostPools.keys.toList().mapNotNull { k ->
            val pool = hostPools.remove(k) ?: return@mapNotNull null
            pool to pool.markClosed()
        }
        if (doomed.isNotEmpty()) {
            gatewayScope.launch {
                doomed.forEach { (pool, sessions) ->
                    runCatching { pool.closeSockets(sessions) }
                }
            }
        }
    }

    fun disconnectHost(host: String, port: Int) {
        val key = hostKey(host, port)
        setHostConnected(key, false)
        val pool = hostPools.remove(key)
        hostKeyToSourceIds.remove(key)?.forEach { sid ->
            sourceIdToHostKey.remove(sid)
            listJobs.keys.filter { it.startsWith("$sid|") }.forEach { k ->
                listJobs.remove(k)?.cancel()
            }
        }
        if (pool != null) {
            val sessions = pool.markClosed()
            gatewayScope.launch {
                runCatching { pool.closeSockets(sessions) }
            }
        }
    }

    /**
     * Pause browse keep-alive pings (ProcessLifecycle ON_STOP / activity switch).
     * List + data sockets stay in the map so folder → external player → back reuses them.
     * Extra idle data TCPs still expire; cleanup does not send keep-alive probes.
     * Screen-off and Recents still call [dropBrowseSessions].
     */
    fun onAppBackgrounded(reason: String = "app background") {
        logcat { "SmbGateway: $reason — pausing browse keep-alive (sessions kept)" }
        browseKeepAlivePings.set(false)
        hostPools.values.forEach { it.pauseKeepAlive() }
    }

    /**
     * Resume keep-alive pings (ProcessLifecycle ON_START).
     *
     * Android often aborts linger-0 SMB sockets a few seconds after ON_STOP. Sweep those
     * **synchronously** so [isSourceConnected] is false before Activity ON_RESUME; otherwise
     * folder view keeps the cached listing and never opens a new TCP.
     */
    fun onAppForegrounded() {
        logcat { "SmbGateway: app foreground — resuming browse keep-alive" }
        browseKeepAlivePings.set(true)
        hostPools.values.toList().forEach { pool ->
            val live = pool.retireDisconnectedNow()
            if (live > 0) pool.resumeKeepAlive()
        }
    }

    /**
     * Drop browse/reader host pools (not sticky FUSE/HTTP). Used on screen-off and Recents
     * swipe so keep-alive does not chatter through VPN while idle.
     */
    fun dropBrowseSessions(reason: String = "drop browse") {
        logcat { "SmbGateway: $reason — closing browse SMB sessions" }
        dropAllSessionsAsync(cancelLists = true, clearCircuits = false)
    }

    /**
     * Background DNS/mDNS recheck for a manual folder refresh.
     * Does not open a socket and does not close browse-pool sessions.
     * A new address is dialed by the pool connection already in progress, or the next one.
     */
    fun refreshNameLookup(source: SmbSourceEntity) {
        SmbDualStack.refresh(endpointHost(source))
    }

    /**
     * Pull-to-refresh. A live pool just re-reads the folder. A disconnected host drops
     * its backoff (and a rejected login for this account) so the reload dials now.
     * The toolbar button stays a connection indicator and does not call this.
     */
    fun prepareUserRefresh(source: SmbSourceEntity) {
        refreshNameLookup(source)
        if (isSourceConnected(source)) return
        connectGuard.allowManual(hostKey(endpointHost(source), source.port), credPrefix(source))
    }

    /**
     * Path change (Wi‑Fi/cell/VPN/EasyTier stop). Safe to call from **main**, binder, or
     * EasyTier UI stop — pool maps are cleared immediately; socket teardown is async.
     *
     * **ANR note:** when EasyTier/VPN dies, half-open SMB sockets can block
     * [java.net.Socket.close] until SO timeout (up to [SMB_IO_TIMEOUT_SEC]). That must
     * never run on the main thread.
     */
    fun onNetworkPathChanged(reason: String) {
        SmbMdns.clear()
        val now = System.currentTimeMillis()
        val prev = lastPathChangeMs.getAndSet(now)
        val debounced = prev != 0L && now - prev < PATH_CHANGE_DEBOUNCE_MS
        val hasSticky = stickyConnections.isNotEmpty() ||
            synchronized(reusableStickyLock) { reusableStickies.isNotEmpty() }
        val hasBrowse = hostPools.isNotEmpty() || listJobs.isNotEmpty()
        val plan = planSmbNetworkPathChange(
            debounced = debounced,
            hasBrowseWork = hasBrowse,
            hasStickyWork = hasSticky,
        )
        if (plan.clearCircuits) {
            hostCircuits.clear()
            connectGuard.clearHostBackoffs()
            // Wake a probe that is already sleeping on the old backoff. Session drops
            // bump this too when the flag changes; a host that was already down would not.
            _connectionRevision.update { it + 1L }
        }
        if (plan.dropSticky) dropStickySessions(reason)
        if (plan.dropBrowse) {
            logcat { "SmbGateway: network path changed ($reason) — dropping SMB sessions + lists (async close)" }
            dropAllSessionsAsync(cancelLists = true, clearCircuits = false)
            return
        }
        if (plan.dropSticky) {
            logcat { "SmbGateway: network path changed ($reason) — sticky dropped, browse idle" }
        } else {
            logcat {
                "SmbGateway: network path changed ($reason) — " +
                    if (debounced) "debounced, circuits cleared" else "idle, cooldowns cleared"
            }
        }
    }

    /**
     * Detach pools / cancel lists **synchronously** so new ops open fresh sessions, then
     * close TCP sockets on [gatewayScope] (never block the caller).
     *
     * [HostPool.markClosed] runs before map removal completes so in-flight holders fail
     * fast with "pool closed" and [withShare] retries on a new pool — not on a half-detached
     * instance that still accepted borrows until async [closeAll].
     */
    private fun dropAllSessionsAsync(cancelLists: Boolean, clearCircuits: Boolean) {
        if (cancelLists) {
            listJobs.keys.toList().forEach { key -> listJobs.remove(key)?.cancel() }
        }
        val poolKeys = hostPools.keys.toList()
        poolKeys.forEach { setHostConnected(it, false) }
        val doomed = ArrayList<Pair<HostPool, List<PooledSession>>>(poolKeys.size)
        poolKeys.forEach { k ->
            val pool = hostPools.remove(k) ?: return@forEach
            doomed += pool to pool.markClosed()
        }
        hostKeyToSourceIds.clear()
        sourceIdToHostKey.clear()
        if (clearCircuits) hostCircuits.clear()
        if (doomed.isEmpty()) return
        gatewayScope.launch {
            doomed.forEach { (pool, sessions) ->
                runCatching { pool.closeSockets(sessions) }
            }
        }
    }

    /**
     * Stable identity for browse config / content (regular host only).
     * Alternate connect hosts must not fork cache keys.
     */
    fun sourceConfigKey(source: SmbSourceEntity): String = buildString {
        append(source.host)
        append('|')
        append(source.port)
        append('|')
        append(source.share)
        append('|')
        append(source.pathPrefix)
        append('|')
        append(source.username)
        append('|')
        append(source.domain)
    }

    suspend fun testConnection(source: SmbSourceEntity, password: String): Result<Unit> = withIOContext {
        runCatching {
            LocalNetworkPermission.requireGranted()
            val host = endpointHost(source)
            ensureHostNotCoolingDown(host, source.port)
            connectGuard.retryCredentials(credKey(source, password))
            val connectJob = coroutineContext[Job]
            withHostConnect(source, password) {
                val fixed = fixedShare(source)
                // Empty share uses share-enum config (64 KiB transact); fixed share uses browse config.
                val smbClient = SMBClient(if (fixed.isEmpty()) smbConfigForShareEnum() else smbConfig())
                val connecting = AtomicReference<SMBClient?>(smbClient)
                val cancelClose = connectJob?.closeFileOnCancelling(connecting)
                try {
                    val connection = smbClient.connectSmb(host, source.port)
                    try {
                        val session = connection.authenticate(auth(source, password))
                        if (fixed.isNotEmpty()) {
                            (session.connectShare(fixed) as DiskShare).use { share ->
                                val path = joinPath(source.pathPrefix, "")
                                share.list(path.ifEmpty { "" })
                            }
                            runCatching { session.close() }
                        } else {
                            listDiskShareNamesOnSession(session)
                        }
                    } finally {
                        runCatching { connection.close(true) }
                    }
                } catch (e: Throwable) {
                    connectJob?.ensureActive()
                    throw e
                } finally {
                    cancelClose?.dispose()
                    connecting.set(null)
                    runCatching { smbClient.close() }
                }
                clearHostCircuit(host, source.port)
                Unit
            }
        }.onFailure { noteConnectFailure(endpointHost(source), it) }
    }

    /** Milliseconds an automatic reconnect probe should sleep before dialing this source again. */
    fun connectBackoffRemainingMs(source: SmbSourceEntity, password: String): Long = connectGuard.remainingMs(
        hostKey(endpointHost(source), source.port),
        credKey(source, password),
    )

    /**
     * Cheap pool-backed signal refresh used only by the cached-folder toolbar state.
     * It does not list/classify a folder and its result never gates another operation.
     */
    suspend fun refreshConnectionSignal(source: SmbSourceEntity, password: String) {
        runCatching {
            if (isServerRootSource(source)) {
                // Cheap enough: auth + share enum proves the host is live for toolbar state.
                listShareRootEntries(source, password)
            } else {
                val loc = resolveLocation(source, "")
                withShare(source, password, ShareOp.List, loc.share) { share ->
                    share.folderExists(loc.pathInShare.ifEmpty { "" })
                }
            }
        }.onFailure { error ->
            if (isTransportError(error) || isNetworkUnreachable(error)) {
                setHostConnected(hostKey(endpointHost(source), source.port), false)
            }
        }
    }

    fun isListing(sourceId: Long, relativeDir: String): Boolean = isListJobActive(BrowseSession.smbListingKey(sourceId, relativeDir))

    /** Join existing background refresh without starting or cancelling network work. */
    suspend fun awaitListing(sourceId: Long, relativeDir: String) {
        listJobs[BrowseSession.smbListingKey(sourceId, relativeDir)]?.join()
    }

    internal fun cancelListingsForMutation(sourceId: Long, parent: String) {
        var dir = parent.replace('\\', '/').trim('/')
        while (true) {
            listJobs.remove(BrowseSession.smbListingKey(sourceId, dir))?.cancel()
            if (dir.isEmpty()) break
            dir = dir.substringBeforeLast('/', "")
        }
    }

    suspend fun listDirectory(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        useCache: Boolean = true,
        onCached: ((List<BrowseEntryRemote>) -> Unit)? = null,
        onRefreshDone: (() -> Unit)? = null,
    ): List<BrowseEntryRemote> {
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return listZipVirtualDirectory(
                    source,
                    password,
                    relativeDir,
                    zipRel,
                    inner,
                    useCache,
                    onCached,
                )
            }
        }
        val cacheKey = BrowseSession.smbListingKey(source.id, relativeDir)
        val mutation = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.Smb, source.id, relativeDir))
        val configKey = sourceConfigKey(source)
        if (useCache && isListJobActive(cacheKey)) {
            BrowseSession.getSmbCachedListing(source.id, relativeDir)?.let { ram ->
                val painted = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    ram.entries,
                    ram.sessionCurrent,
                )
                publishCachedOnMain(painted, onCached)
                if (!isShallowIncompleteListing(ram.entries)) {
                    return painted
                }
            }
            return awaitListJob(cacheKey) {
                error("joined in-flight SMB list job")
            }
        }
        if (useCache) {
            // RAM hit keeps its generation unless it is a shallow stub hiding a complete disk index.
            val ram = BrowseSession.getSmbCachedListing(source.id, relativeDir)
            val needDisk = ram == null ||
                !ram.sessionCurrent ||
                isShallowIncompleteListing(ram.entries)
            val disk = if (needDisk) {
                NetworkFolderIndexCache.loadSmb(source.id, configKey, relativeDir)
            } else {
                null
            }
            val selected = selectCachedFolderListing(
                ramEntries = ram?.entries,
                ramSessionCurrent = ram?.sessionCurrent == true,
                diskEntries = disk,
            )
            val cached = selected?.let { (entries, sessionCurrent) ->
                if (ram == null || ram.entries !== entries || ram.sessionCurrent != sessionCurrent) {
                    BrowseSession.putSmbListing(
                        source.id,
                        relativeDir,
                        entries,
                        sessionCurrent = sessionCurrent,
                    )
                }
                BrowseSession.CachedRemoteListing(entries = entries, sessionCurrent = sessionCurrent)
            }
            if (cached != null) {
                val presented = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    cached.entries,
                    cached.sessionCurrent,
                )
                publishCachedOnMain(presented, onCached)
                // Quick scan only for old (non-current) listings — every directory independently,
                // including subfolders hydrated from disk later in the same process.
                val shouldQuickScan = mutation.pending || (
                    Settings.networkFolderIndexQuickScan.value &&
                        !cached.sessionCurrent &&
                        isSourceConnected(source)
                    )
                if (!shouldQuickScan) return presented
                // In-progress shallow stubs must not use slim (would skip peeks forever).
                if (isShallowIncompleteListing(cached.entries)) {
                    ensureHostNotCoolingDown(endpointHost(source), source.port)
                    return awaitListJob(cacheKey) {
                        listDirectoryShallowThenDeep(
                            source = source,
                            password = password,
                            relativeDir = relativeDir,
                            configKey = configKey,
                            onCached = onCached,
                        )
                    }
                }
                startListJob(cacheKey) {
                    try {
                        val refresh = listDirectorySlim(
                            source,
                            password,
                            relativeDir,
                            cached.entries,
                            configKey,
                            mutation,
                        )
                        if (!refresh.persist) {
                            logcat("FolderIndex") {
                                "SMB slim ignored untrusted listing for source=${source.id} " +
                                    "dir=$relativeDir; keeping cache"
                            }
                            return@startListJob presented
                        }
                        removeDeletedDirectoryCaches(source.id, relativeDir, refresh.removedDirectoryNames)
                        // Successful slim marks this exact directory current (even if unchanged).
                        val toKeep = if (!mutation.pending && refresh.persist &&
                            (refresh.entries != cached.entries || refresh.zipInteriors.isNotEmpty())
                        ) {
                            persistParentAndZipInteriors(
                                source,
                                configKey,
                                relativeDir,
                                refresh.entries,
                                refresh.zipInteriors,
                                refresh.removedDirectoryNames,
                            )
                        } else {
                            refresh.entries
                        }
                        val refreshedEntries = if (mutation.pending) {
                            NetworkFolderIndexCache.saveMutationRefresh(ExplorerWindows.Kind.Smb, source.id, configKey, relativeDir, refresh.entries)
                            persistParentAndZipInteriors(source, configKey, relativeDir, refresh.entries, refresh.zipInteriors, refresh.removedDirectoryNames)
                        } else {
                            toKeep
                        }
                        val slimmed = presentListingForZipAsDirToggle(
                            source,
                            configKey,
                            relativeDir,
                            refreshedEntries,
                            sessionCurrent = true,
                            previousForZipNames = cached.entries,
                        )
                        BrowseSession.mutationRefresh.complete(mutation)
                        publishCachedOnMain(slimmed, onCached)
                        slimmed
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // Leave sessionCurrent false so a later visit can retry quick scan.
                        logcat("FolderIndex") {
                            "SMB slim refresh failed for source=${source.id} dir=$relativeDir " +
                                "(${e.message}); keeping cache"
                        }
                        presented
                    } finally {
                        publishRefreshDoneOnMain(onRefreshDone)
                    }
                }
                return presented
            }
        } else {
            BrowseSession.invalidateSmbListing(source.id, relativeDir)
            listJobs.remove(cacheKey)?.cancel()
        }

        BrowseSession.getSmbListing(source.id, relativeDir)?.let { return it }
        ensureHostNotCoolingDown(endpointHost(source), source.port)
        // Cold miss: shallow-first (one QUERY_DIRECTORY → paint), then deferred peeks.
        // Avoids OOM / endless spinner on huge comic trees (thousands of child dirs).
        return awaitListJob(cacheKey) {
            listDirectoryShallowThenDeep(
                source = source,
                password = password,
                relativeDir = relativeDir,
                configKey = configKey,
                onCached = onCached,
            )
        }
    }

    /**
     * Cold list: publish name-only shallow rows immediately, then peek/classify.
     * Deep failure / timeout / cancel keeps shallow in RAM+disk (`sessionCurrent=false`).
     */
    private suspend fun listDirectoryShallowThenDeep(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        configKey: String,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ): List<BrowseEntryRemote> {
        val previous = BrowseSession.getSmbListing(source.id, relativeDir)
            ?: NetworkFolderIndexCache.loadSmb(source.id, configKey, relativeDir)
        if (isServerRootSource(source) && relativeDir.isBlank()) {
            val shares = listShareRootEntries(source, password)
            val merged = if (previous != null) {
                preferCompleteFolderGalleries(previous, shares)
            } else {
                shares
            }
            val stored = NetworkFolderIndexCache.saveSmb(source.id, configKey, relativeDir, merged)
            BrowseSession.putSmbListing(source.id, relativeDir, stored, sessionCurrent = true)
            return stored
        }

        val t0 = System.nanoTime()
        val children = listChildrenForRelativeDir(source, password, relativeDir)
        val deleted = confirmedMissingRemoteDirectories(previous.orEmpty(), children, maxConcurrentOpsPerHost()) { name ->
            pathIsMissing(source, password, joinRelative(relativeDir, name))
        }
        val retained = previous?.filter { browseEntryFolderRoot(it) !in deleted }
        val dirName = relativeDir.substringAfterLast('/').substringAfterLast('\\')
            .ifEmpty { source.displayName }
        // No peeks: dirs are Empty shells; files/archives/videos by basename; current-dir
        // images still form a FolderGallery from this single listing.
        // Zip-as-dir: paint zip/cbz as Pending folders so folder view is not ArchiveGallery.
        val shallowChildren = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.zipFilesAsPendingDirectories(children)
        } else {
            children
        }
        val shallow = classifyRemoteListing(dirName, shallowChildren.withHiddenFlags())
        val shallowMerged = if (retained != null) {
            preferCompleteFolderGalleries(retained, shallow)
        } else {
            shallow
        }
        // RAM-only until deep succeeds — disk-saving Empty shells would make slim
        // quick-scan treat the folder as unchanged and never upgrade.
        BrowseSession.putSmbListing(
            source.id,
            relativeDir,
            shallowMerged,
            sessionCurrent = false,
        )
        logcat("FolderIndex") {
            "SMB shallow list source=${source.id} dir=$relativeDir " +
                "children=${children.size} entries=${shallowMerged.size} " +
                "ms=${(System.nanoTime() - t0) / 1_000_000}"
        }
        // Compose state must update on Main (loader runs on gatewayScope IO).
        publishCachedOnMain(shallowMerged, onCached)

        // Another waiter may have finished deep classify while we painted shallow.
        BrowseSession.getSmbCachedListing(source.id, relativeDir)?.let { cached ->
            if (cached.sessionCurrent) return cached.entries
        }

        return try {
            withTimeout(DEEP_CLASSIFY_TIMEOUT_MS) {
                coroutineContext.ensureActive()
                val t1 = System.nanoTime()
                val zipInteriors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
                val deep = classifyDirectoryChildren(
                    source,
                    password,
                    relativeDir,
                    children,
                    zipInteriors,
                    onPartial = { partial ->
                        val merged = preferCompleteFolderGalleries(shallowMerged, partial)
                        BrowseSession.putSmbListing(
                            source.id,
                            relativeDir,
                            merged,
                            sessionCurrent = false,
                        )
                        withContext(Dispatchers.Main.immediate) {
                            onCached?.invoke(merged)
                        }
                    },
                )
                val fromRam = preferCompleteFolderGalleries(shallowMerged, deep)
                if (deleted.isNotEmpty()) {
                    removeDeletedDirectoryCaches(source.id, relativeDir, deleted)
                    NetworkFolderIndexCache.saveSmb(source.id, configKey, relativeDir, fromRam, deleted)
                }
                val zipOn = Settings.browseZipAsDir.value
                val presented = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    fromRam,
                    sessionCurrent = true,
                    previousForZipNames = shallowMerged,
                    persist = !zipOn,
                )
                val stored = if (zipOn) {
                    val kept = persistParentAndZipInteriors(
                        source,
                        configKey,
                        relativeDir,
                        presented,
                        zipInteriors,
                    )
                    BrowseSession.putSmbListing(
                        source.id,
                        relativeDir,
                        kept,
                        sessionCurrent = true,
                    )
                    kept
                } else {
                    presented
                }
                logcat("FolderIndex") {
                    "SMB deep classify source=${source.id} dir=$relativeDir " +
                        "entries=${stored.size} ms=${(System.nanoTime() - t1) / 1_000_000}"
                }
                stored
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TimeoutCancellationException) {
            logcat("FolderIndex") {
                "SMB deep classify timed out source=${source.id} dir=$relativeDir; keeping shallow"
            }
            shallowMerged
        } catch (e: Throwable) {
            logcat("FolderIndex") {
                "SMB deep classify failed source=${source.id} dir=$relativeDir " +
                    "(${e.message}); keeping shallow"
            }
            shallowMerged
        }
    }

    /**
     * Entering a subdir must not leave the parent’s deep peek storm running in parallel
     * (that was the reason shallow rows used to stay hidden until classify finished).
     */
    private fun cancelSiblingListJobs(sourceId: Long, keepKey: String) {
        val prefix = "$sourceId|"
        listJobs.keys.forEach { key ->
            if (key.startsWith(prefix) && key != keepKey) {
                listJobs.remove(key)?.cancel()
            }
        }
    }

    private fun isListJobActive(cacheKey: String): Boolean = listJobs[cacheKey]?.isActive == true

    /** Start [loader] if none is running. Does not wait — cache paint is not blocked by slim. */
    private fun startListJob(
        cacheKey: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ) {
        ensureListJob(cacheKey, loader)
    }

    private suspend fun publishCachedOnMain(
        entries: List<BrowseEntryRemote>,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ) {
        if (onCached == null) return
        withContext(Dispatchers.Main.immediate) {
            onCached(entries)
        }
    }

    private suspend fun publishRefreshDoneOnMain(onRefreshDone: (() -> Unit)?) {
        if (onRefreshDone == null) return
        withContext(Dispatchers.Main.immediate) {
            onRefreshDone()
        }
    }

    private suspend fun awaitListJob(
        cacheKey: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ): List<BrowseEntryRemote> {
        val deferred = ensureListJob(cacheKey, loader)
        return try {
            withTimeout(LIST_AWAIT_TIMEOUT_MS) {
                deferred.await()
            }
        } catch (e: TimeoutCancellationException) {
            if (listJobs.remove(cacheKey, deferred)) {
                deferred.cancel()
            }
            val pipe = cacheKey.indexOf('|')
            val sourceId = if (pipe > 0) cacheKey.substring(0, pipe).toLongOrNull() else null
            val cached = if (sourceId != null && pipe > 0) {
                BrowseSession.getSmbListing(sourceId, cacheKey.substring(pipe + 1))
            } else {
                null
            }
            logcat("FolderIndex") {
                "SMB list await timed out key=$cacheKey; returning cached=${cached?.size ?: 0}"
            }
            cached ?: throw IOException("SMB list timed out", e)
        } catch (e: CancellationException) {
            // UI leaving (folder → gallery) only cancels this await. Keep the
            // process-scoped list job so shallow+deep can finish and mark sessionCurrent.
            coroutineContext.ensureActive()
            throw IOException("SMB list cancelled (network lost or refresh)", e)
        }
    }

    private fun ensureListJob(
        cacheKey: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ): Deferred<List<BrowseEntryRemote>> {
        val pipe = cacheKey.indexOf('|')
        val sourceId = if (pipe > 0) cacheKey.substring(0, pipe).toLongOrNull() else null
        if (sourceId != null) {
            cancelSiblingListJobs(sourceId, keepKey = cacheKey)
        }
        return listJobs.compute(cacheKey) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                // Drop completed/cancelled leftovers so a hung prior job cannot stick forever.
                existing?.cancel()
                gatewayScope.async { loader() }.also { job ->
                    job.invokeOnCompletion { listJobs.remove(cacheKey, job) }
                }
            }
        }!!
    }

    private data class SlimDirectoryRefresh(
        val entries: List<BrowseEntryRemote>,
        val removedDirectoryNames: Set<String>,
        /** False: gap/empty live list — keep cache, do not mark session-current. */
        val persist: Boolean = true,
        val zipInteriors: Map<String, List<BrowseEntryRemote>> = emptyMap(),
    )

    private suspend fun listDirectoryUncached(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): List<BrowseEntryRemote> {
        // Server-root source at "" → MS-SRVS share list (not a DiskShare tree).
        if (isServerRootSource(source) && relativeDir.isBlank()) {
            return listShareRootEntries(source, password)
        }
        val children = listChildrenForRelativeDir(source, password, relativeDir)
        return classifyDirectoryChildren(source, password, relativeDir, children)
    }

    /**
     * Cache-hit refresh: list only the current directory. Newly discovered folders and
     * existing folders whose mtime changed run the normal peeks. Direct files are
     * always reconciled (drop stale / add new) from the live listing.
     */
    private suspend fun listDirectorySlim(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        cached: List<BrowseEntryRemote>,
        configKey: String,
        mutation: BrowseMutationRefresh.Snapshot,
    ): SlimDirectoryRefresh {
        if (isServerRootSource(source) && relativeDir.isBlank()) {
            val children = listShareRootEntries(source, password).map {
                RemoteChild(name = it.name, isDirectory = true)
            }
            if (isUntrustedSlimLiveListing(cached, children)) {
                return SlimDirectoryRefresh(cached, emptySet(), persist = false)
            }
            val plan = planRemoteDirectorySlimRefresh(cached, children)
            if (plan.isUnchanged) return SlimDirectoryRefresh(cached, emptySet())
            val addedEntries = shareRootEntries(plan.addedDirectories.map { it.name })
            return SlimDirectoryRefresh(
                entries = mergeRemoteDirectorySlimRefresh(cached, plan, addedEntries),
                removedDirectoryNames = emptySet(),
            )
        }
        BrowseSession.invalidateSmbRawChildren(source.id, relativeDir)
        val children = listChildrenForRelativeDir(source, password, relativeDir)
        val deleted = confirmedMissingRemoteDirectories(cached, children, maxConcurrentOpsPerHost()) { name ->
            pathIsMissing(source, password, joinRelative(relativeDir, name))
        }
        val retained = if (deleted.isEmpty()) cached else cached.filter { browseEntryFolderRoot(it) !in deleted }
        val plan = planRemoteDirectorySlimRefresh(retained, children)
        val preserveCachedFiles = !mutation.currentChanged && isUntrustedSlimLiveFileListing(retained, children) &&
            plan.addedDirectories.isNotEmpty()
        if (!mutation.currentChanged && isUntrustedSlimLiveListing(retained, children) && !preserveCachedFiles) {
            return SlimDirectoryRefresh(retained, deleted, persist = deleted.isNotEmpty())
        }
        if (preserveCachedFiles) {
            logcat("FolderIndex") {
                "SMB slim classifying ${plan.addedDirectories.size} new folder(s) from sparse file listing " +
                    "source=${source.id} dir=$relativeDir; retaining cached files"
            }
        }
        val (nomediaProbed, nomediaHit) = probeNomediaDirectories(
            retained,
            children,
        ) { name ->
            listChildrenForRelativeDir(source, password, joinRelative(relativeDir, name))
        }
        val zipFileNames = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.zipFileNames(children)
        } else {
            emptySet()
        }
        val deepHidden = if (com.hippo.ehviewer.library.BrowseHiddenFilesPersist.effective(com.hippo.ehviewer.library.BrowseFolderId.smb(source.id, relativeDir))) {
            hiddenDirectoriesNeedingDeepScan(retained, children)
        } else {
            emptyList()
        }
        val mtimeChanged = (
            directoriesNeedingDeepScanOnMtimeChange(retained, children) +
                mutation.changedChildren(children)
            ).distinctBy { it.name }
        val reclassifyNames = (deepHidden.asSequence() + mtimeChanged.asSequence())
            .mapTo(HashSet()) { it.name }
        val cachedZipAsDir = if (zipFileNames.isEmpty()) {
            emptySet()
        } else {
            ZipAsDirListing.cachedDirectZipAsDirNames(retained)
        }
        val newZips = if (zipFileNames.isEmpty()) {
            emptyList()
        } else {
            children.filter { it.name in zipFileNames && it.name !in cachedZipAsDir }
        }
        val toClassify = (plan.addedDirectories + deepHidden + mtimeChanged + newZips)
            .distinctBy { it.name }
        val dirName = relativeDir.substringAfterLast('/').substringAfterLast('\\')
            .ifEmpty { source.displayName }
        val zipAdjustedUnreachable = plan.unreachableDirectoryNames - zipFileNames
        val recovered = plan.recoveredDirectoryNames
        val dirsUnchanged = plan.addedDirectories.isEmpty() &&
            zipAdjustedUnreachable.isEmpty() &&
            recovered.isEmpty()
        if (dirsUnchanged && deepHidden.isEmpty() && mtimeChanged.isEmpty() && newZips.isEmpty()) {
            // Dirs same — still patch surviving file size/mtime/hidden; add/drop direct files.
            return SlimDirectoryRefresh(
                entries = applySlimDirectoryHidden(
                    replaceSlimDirectFilesFromLive(retained, children, dirName),
                    children,
                    nomediaProbed,
                    nomediaHit,
                ),
                removedDirectoryNames = deleted,
            )
        }
        val effectivePlan = RemoteDirectorySlimPlan(
            addedDirectories = toClassify,
            removedDirectoryNames = reclassifyNames,
            unreachableDirectoryNames = zipAdjustedUnreachable,
            recoveredDirectoryNames = recovered,
        )
        val zipInteriors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
        val addedEntries = if (toClassify.isEmpty()) {
            emptyList()
        } else {
            classifyDirectoryChildren(source, password, relativeDir, toClassify, zipInteriors)
        }
        val merged = mergeRemoteDirectorySlimRefresh(retained, effectivePlan, addedEntries)
        val reconciled = if (preserveCachedFiles) {
            merged
        } else {
            replaceSlimDirectFilesFromLive(merged, children, dirName)
        }
        return SlimDirectoryRefresh(
            entries = applySlimDirectoryHidden(reconciled, children, nomediaProbed, nomediaHit),
            removedDirectoryNames = deleted,
            zipInteriors = zipInteriors,
        )
    }

    private suspend fun classifyDirectoryChildren(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        children: List<RemoteChild>,
        zipInteriors: MutableMap<String, List<BrowseEntryRemote>>? = null,
        onPartial: (suspend (List<BrowseEntryRemote>) -> Unit)? = null,
    ): List<BrowseEntryRemote> {
        val deepScanHidden = com.hippo.ehviewer.library.BrowseHiddenFilesPersist.effective(com.hippo.ehviewer.library.BrowseFolderId.smb(source.id, relativeDir))
        // Dot folders stay tag-only while Hidden files is off. The toggle peeks them
        // so a `.folder` (and its subdirs) get a real classify, not an Empty shell.
        val dirsToPeek = children.filter { c ->
            c.isDirectory &&
                !isProtectedSystemName(c.name) &&
                (deepScanHidden || !isDotHiddenName(c.name)) &&
                (deepScanHidden || !c.hidden)
        }
        val peeks = ConcurrentHashMap<String, List<RemoteChild>>()
        val parallelism = maxConcurrentOpsPerHost().coerceAtLeast(1)
        val gate = Semaphore(parallelism)
        if (dirsToPeek.isNotEmpty()) {
            // Wave 1: peek each direct subdir (S). Discovers leaves before any promotion peeks.
            coroutineScope {
                dirsToPeek.map { c ->
                    async {
                        gate.withPermit {
                            peeks[c.name] = listChildrenForRelativeDir(
                                source,
                                password,
                                joinRelative(relativeDir, c.name),
                            )
                        }
                    }
                }.awaitAll()
            }
        }

        // Wave 2: if S has 1..3 immediate child dirs, peek those leaves for promotion.
        // >3 leaves: still peek the first leaf only (folder-thumb cover fallback).
        // S itself is NOT re-listed — dual-gallery images come from wave-1 peek.
        val grandPeeks = ConcurrentHashMap<String, List<RemoteChild>>()
        val leavesToPeek = ArrayList<Pair<String, String>>() // (subName, leafName)
        for ((subName, peek) in peeks) {
            // First peek already ran (needed for `.nomedia` detection). Skip grandchild
            // scans into hidden dirs when Hidden files is off.
            if (!deepScanHidden && peekIndicatesHiddenDir(subName, peek)) continue
            // sample/ does not count toward the 1..3 leaf budget or grand-peek work.
            val leaves = peek.filter { it.isDirectory && isPromotableLeafDirName(it.name) }
            if (leaves.size in 1..SMB_PROMOTE_MAX_LEAVES) {
                for (leaf in leaves) {
                    leavesToPeek += subName to leaf.name
                }
            } else if (leaves.isNotEmpty()) {
                // Cover-only: first leaf when promote budget exceeded.
                leavesToPeek += subName to leaves.first().name
            }
        }
        if (leavesToPeek.isNotEmpty()) {
            coroutineScope {
                leavesToPeek.map { (subName, leafName) ->
                    async {
                        gate.withPermit {
                            val leafRel = "$subName/$leafName"
                            grandPeeks[leafRel] = listChildrenForRelativeDir(
                                source,
                                password,
                                joinRelative(joinRelative(relativeDir, subName), leafName),
                            )
                        }
                    }
                }.awaitAll()
            }
        }

        val dirName = relativeDir.substringAfterLast('/').substringAfterLast('\\')
            .ifEmpty { source.displayName }
        val zipListings = if (Settings.browseZipAsDir.value &&
            children.any { !it.isDirectory && isZipArchiveFileName(it.name) }
        ) {
            if (onPartial != null) {
                val nonZip = children.filter { it.isDirectory || !isZipArchiveFileName(it.name) }
                val partial = classifyRemoteListingWithPeeks(
                    dirName,
                    nonZip,
                    peeks,
                    grandPeeks,
                ) + ZipAsDirListing.pendingZipDirectoryRows(children)
                onPartial(partial)
            }
            zipRootListings(source, password, relativeDir, children, zipInteriors)
        } else {
            emptyMap()
        }
        return ZipAsDirListing.classifyListingWithZipAsDirs(
            currentDirName = dirName,
            children = children,
            childPeeks = peeks,
            grandPeeks = grandPeeks,
        ) { zipListings[it] }
    }

    private suspend fun listZipVirtualDirectory(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        zipRel: String,
        inner: String,
        useCache: Boolean,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ): List<BrowseEntryRemote> {
        val configKey = sourceConfigKey(source)
        val zipName = zipRel.substringAfterLast('/').substringAfterLast('\\')
        val parentRel = ZipAsDirListing.parentRelative(zipRel)
        val parentEntries = BrowseSession.getSmbListing(source.id, parentRel)
            ?: NetworkFolderIndexCache.loadSmb(source.id, configKey, parentRel)
        val stale = ZipAsDirListing.isZipAsDirStale(parentEntries, zipName)
        if (useCache && !stale) {
            val cached = BrowseSession.getSmbListing(source.id, relativeDir)
                ?: NetworkFolderIndexCache.loadSmb(source.id, configKey, relativeDir)
            if (cached != null) {
                // EOCD listings are complete; there is no slim scan of a virtual zip path.
                BrowseSession.putSmbListing(source.id, relativeDir, cached, sessionCurrent = true)
                onCached?.invoke(cached)
                return cached
            }
        } else if (!useCache) {
            BrowseSession.invalidateSmbListing(source.id, relativeDir)
        }
        if (stale) {
            BrowseSession.invalidateSmbListingsUnder(source.id, zipRel)
            NetworkFolderIndexCache.removeSmbUnder(source.id, zipRel)
        }
        val title = inner.substringAfterLast('/').ifEmpty {
            zipName.ifEmpty { source.displayName }
        }
        val entries = withIOContext {
            try {
                SmbArchiveByteSource(
                    source,
                    password,
                    zipRel,
                    pipeline = false,
                    yieldable = true,
                    readahead = false,
                ).use { src ->
                    val cd = ZipCentralDirectory.open(src, ZipCdParse.Enter) ?: run {
                        if (!useCache) error("Cannot read ZIP central directory")
                        return@use emptyList()
                    }
                    val clearedParent = if (stale && parentEntries != null) {
                        ZipAsDirListing.clearZipAsDirStale(parentEntries, zipName)
                    } else {
                        null
                    }
                    persistZipVirtualFolderTree(
                        source,
                        configKey,
                        zipRel,
                        cd,
                        parentEntries = clearedParent?.takeIf { it !== parentEntries },
                    )
                    if (clearedParent != null && clearedParent !== parentEntries) {
                        BrowseSession.putSmbListing(
                            source.id,
                            ZipAsDirListing.parentRelative(zipRel),
                            clearedParent,
                            sessionCurrent = true,
                        )
                    }
                    if (!useCache) {
                        val fresh = ZipAsDirListing.listingAt(cd, inner, title)
                        val stored = FolderGalleryIndex.persistPhotoGridListing(ExplorerWindows.Kind.Smb, source.id, configKey, relativeDir, fresh)
                        BrowseSession.putSmbListing(source.id, relativeDir, stored, sessionCurrent = true)
                        stored
                    } else {
                        BrowseSession.getSmbListing(source.id, relativeDir)
                            ?: ZipAsDirListing.listingAt(cd, inner, title)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!useCache) throw e
                emptyList()
            }
        }
        onCached?.invoke(entries)
        return entries
    }

    private suspend fun zipRootListings(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        children: List<RemoteChild>,
        zipInteriors: MutableMap<String, List<BrowseEntryRemote>>?,
    ): Map<String, ZipAsDirListing.ZipRootListing> {
        if (!Settings.browseZipAsDir.value) return emptyMap()
        val zips = children.filter { !it.isDirectory && isZipArchiveFileName(it.name) }
        if (zips.isEmpty()) return emptyMap()
        val out = ConcurrentHashMap<String, ZipAsDirListing.ZipRootListing>()
        val interiors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
        // Each synchronous CD parser waits on a separate KeepOpenSmbFileSource IO
        // worker (and possibly pipelined reads). The handle budget can be 45 by
        // default, or hundreds with custom settings: using it here exhausts the
        // shared IO dispatcher before those workers can run.
        val gate = Semaphore(smbZipProbeParallelism(maxConcurrentOpsPerHost()))
        val t0 = System.nanoTime()
        coroutineScope {
            zips.map { child ->
                async {
                    gate.withPermit {
                        val zipRel = joinRelative(relativeDir, child.name)
                        runCatching {
                            SmbArchiveByteSource(
                                source,
                                password,
                                zipRel,
                                pipeline = false,
                                yieldable = true,
                                knownSize = child.size,
                                readahead = false,
                            ).use { src ->
                                val cd = ZipCentralDirectory.open(src, ZipCdParse.Parent) ?: return@use
                                val listing = ZipAsDirListing.zipRootListingFromCd(cd) ?: return@use
                                out[child.name] = listing
                                val added = ZipAsDirListing.parentListingInteriors(cd, child.name)
                                interiors.putAll(added)
                                for ((rel, entries) in added) {
                                    BrowseSession.putSmbListing(
                                        source.id,
                                        ZipAsDirListing.joinPrefix(relativeDir, rel),
                                        entries,
                                        sessionCurrent = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        zipInteriors?.putAll(interiors)
        logcat("FolderIndex") {
            "SMB zip-as-dir EOCD source=${source.id} dir=$relativeDir " +
                "zips=${zips.size} ok=${out.size} interiors=${interiors.size} " +
                "ms=${(System.nanoTime() - t0) / 1_000_000}"
        }
        return out
    }

    private suspend fun persistZipVirtualFolderTree(
        source: SmbSourceEntity,
        configKey: String,
        zipRel: String,
        cd: ZipCentralDirectory,
        parentEntries: List<BrowseEntryRemote>? = null,
    ) {
        val zipName = zipRel.substringAfterLast('/').substringAfterLast('\\')
        persistZipVirtualInteriors(
            source,
            configKey,
            ZipAsDirListing.parentRelative(zipRel),
            ZipAsDirListing.virtualFolderTree(cd, zipName),
            parentEntries = parentEntries,
        )
    }

    private suspend fun persistZipVirtualInteriors(
        source: SmbSourceEntity,
        configKey: String,
        parentRelativeDir: String,
        interiors: Map<String, List<BrowseEntryRemote>>,
        parentEntries: List<BrowseEntryRemote>? = null,
    ) {
        if (interiors.isEmpty() && parentEntries == null) return
        ZipAsDirListing.persistFolderIndexes(
            parentRelativeDir = parentRelativeDir,
            interiors = interiors,
            saveAll = { folders ->
                NetworkFolderIndexCache.saveSmbAll(source.id, configKey, folders)
            },
            putRam = { dir, entries ->
                BrowseSession.putSmbListing(source.id, dir, entries, sessionCurrent = true)
            },
            parentEntries = parentEntries,
        )
    }

    private suspend fun removeDeletedDirectoryCaches(sourceId: Long, relativeDir: String, names: Set<String>) {
        for (name in names) {
            val childDir = joinRelative(relativeDir, name)
            val childKey = BrowseSession.smbListingKey(sourceId, childDir)
            for ((key, job) in listJobs.entries.toList()) {
                if ((key == childKey || key.startsWith("$childKey/")) && listJobs.remove(key, job)) {
                    job.cancelAndJoin()
                }
            }
            BrowseSession.invalidateSmbListingsUnder(sourceId, childDir)
        }
    }

    /** Persist explicit deletions, then the parent and any zip-as-dir interiors. */
    private suspend fun persistParentAndZipInteriors(
        source: SmbSourceEntity,
        configKey: String,
        relativeDir: String,
        parentEntries: List<BrowseEntryRemote>,
        interiors: Map<String, List<BrowseEntryRemote>>,
        removedChildDirs: Set<String> = emptySet(),
    ): List<BrowseEntryRemote> {
        val parent = if (removedChildDirs.isNotEmpty()) {
            NetworkFolderIndexCache.saveSmb(source.id, configKey, relativeDir, parentEntries, removedChildDirs)
        } else {
            parentEntries
        }
        if (interiors.isEmpty()) {
            if (removedChildDirs.isNotEmpty()) return parent
            return NetworkFolderIndexCache.saveSmb(source.id, configKey, relativeDir, parentEntries)
        }
        val stored = ZipAsDirListing.persistFolderIndexes(
            parentRelativeDir = relativeDir,
            interiors = interiors,
            saveAll = { folders ->
                NetworkFolderIndexCache.saveSmbAll(source.id, configKey, folders)
            },
            putRam = { dir, entries ->
                BrowseSession.putSmbListing(source.id, dir, entries, sessionCurrent = true)
            },
            parentEntries = parent,
        )
        return stored[relativeDir.replace('\\', '/').trim('/')] ?: parent
    }

    /**
     * Shape a listing for the current zip-as-dir toggle and land it in RAM.
     *
     * On: keep zip Directory/FolderGallery rows. [persist] writes the parent index
     * (deep classify). Slim/cache hits only [BrowseSession.putSmbListing] so
     * [BrowseSession.isSmbListingSessionCurrent] can allow folder thumbs.
     *
     * Off: demote zip rows to ArchiveGallery, persist that, and drop interior keys
     * (`dir/file.zip`, `dir/file.zip/Album`).
     */
    private suspend fun presentListingForZipAsDirToggle(
        source: SmbSourceEntity,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
        previousForZipNames: List<BrowseEntryRemote>? = null,
        persist: Boolean = false,
    ): List<BrowseEntryRemote> {
        if (Settings.browseZipAsDir.value) {
            val stored = if (persist) {
                NetworkFolderIndexCache.saveSmb(source.id, configKey, relativeDir, entries)
            } else {
                entries
            }
            BrowseSession.putSmbListing(source.id, relativeDir, stored, sessionCurrent = sessionCurrent)
            return stored
        }
        var zips = ZipAsDirListing.cachedDirectZipAsDirNames(previousForZipNames ?: entries)
        if (zips.isEmpty()) {
            zips = ZipAsDirListing.cachedDirectZipAsDirNames(
                NetworkFolderIndexCache.loadSmb(source.id, configKey, relativeDir).orEmpty(),
            )
        }
        val presented = ZipAsDirListing.demoteZipFoldersToArchives(entries)
        if (zips.isEmpty() && presented == entries && !persist) {
            BrowseSession.putSmbListing(source.id, relativeDir, entries, sessionCurrent = sessionCurrent)
            return entries
        }
        val stored = NetworkFolderIndexCache.saveSmb(
            source.id,
            configKey,
            relativeDir,
            presented,
            zips,
        )
        BrowseSession.putSmbListing(source.id, relativeDir, stored, sessionCurrent = sessionCurrent)
        for (name in zips) {
            BrowseSession.invalidateSmbListingsUnder(source.id, joinRelative(relativeDir, name))
        }
        return stored
    }

    /** Only an explicit missing-path status confirms a deletion. */
    private suspend fun pathIsMissing(
        source: SmbSourceEntity,
        password: String,
        relativePath: String,
    ): Boolean = try {
        val loc = resolveLocation(source, relativePath)
        withShare(source, password, ShareOp.List, loc.share) { share ->
            share.getFileInformation(loc.pathInShare)
            false
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: SMBApiException) {
        e.status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ||
            e.status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ||
            e.status == NtStatus.STATUS_NO_SUCH_FILE
    } catch (_: Exception) {
        false
    }

    /**
     * One QUERY_DIRECTORY, reused when a parent peek already listed this relative path.
     */
    private suspend fun listChildrenForRelativeDir(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): List<RemoteChild> = BrowseSession.rememberSmbRawChildren(source.id, relativeDir) {
        val loc = resolveLocation(source, relativeDir)
        withShare(source, password, ShareOp.List, loc.share) { share ->
            listChildrenLenient(share, loc.pathInShare)
        }
    }

    /**
     * SMB QUERY_DIRECTORY → [RemoteChild] with MS-FSCC attributes from
     * FileIdBothDirectoryInformation (size, lastWrite, HIDDEN, READONLY, DIRECTORY).
     */
    private fun listChildren(share: DiskShare, path: String): List<RemoteChild> = share.list(path.ifEmpty { "" }).mapNotNull { info ->
        val name = info.fileName
        if (name == "." || name == "..") return@mapNotNull null
        val attrs = info.fileAttributes
        val isDir = attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        val hidden = attrs and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L ||
            isDotHiddenName(name)
        val readOnly = attrs and FileAttributes.FILE_ATTRIBUTE_READONLY.value != 0L
        val size = if (isDir) 0L else info.endOfFile.coerceAtLeast(0L)
        val lastModifiedMs = runCatching { info.lastWriteTime.toEpochMillis() }.getOrDefault(0L).coerceAtLeast(0L)
        RemoteChild(
            name = name,
            isDirectory = isDir,
            path = name,
            size = size,
            lastModifiedMs = lastModifiedMs,
            hidden = hidden,
            readOnly = readOnly,
        )
    }

    /**
     * Flat non-directory child basenames (one [share.list], no classify / peeks).
     * Used by HTTP access-dir so folder playlists are not limited to a partial
     * browse-session or classified UI listing.
     */
    suspend fun listChildFileNames(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): List<String> = listChildFiles(source, password, relativeDir).map { it.name }

    suspend fun listChildFiles(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): List<RemoteChild> = withIOContext {
        if (isServerRootSource(source) && relativeDir.isBlank()) return@withIOContext emptyList()
        // Virtual zip-as-dir paths are never real SMB directories.
        if (ZipAsDirListing.splitZipBrowsePath(relativeDir) != null) return@withIOContext emptyList()
        val loc = resolveLocation(source, relativeDir)
        withShare(source, password, ShareOp.List, loc.share) { share ->
            listChildren(share, loc.pathInShare)
                .asSequence()
                .filterNot { it.isDirectory || isProtectedSystemName(it.name) || it.name.startsWith('.') }
                .toList()
        }
    }

    /**
     * Flat child files and directories (one [share.list], no classify / peeks).
     * Used by HTML loopback HTTP to serve a folder tree.
     */
    suspend fun listChildFilesAndDirs(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): Pair<List<String>, List<String>> = withIOContext {
        if (isServerRootSource(source) && relativeDir.isBlank()) {
            return@withIOContext emptyList<String>() to emptyList()
        }
        if (ZipAsDirListing.splitZipBrowsePath(relativeDir) != null) {
            return@withIOContext emptyList<String>() to emptyList()
        }
        val loc = resolveLocation(source, relativeDir)
        withShare(source, password, ShareOp.List, loc.share) { share ->
            val children = listChildren(share, loc.pathInShare)
            val files = ArrayList<String>()
            val dirs = ArrayList<String>()
            for (child in children) {
                if (isProtectedSystemName(child.name) || child.name.startsWith('.')) continue
                if (child.isDirectory) dirs += child.name else files += child.name
            }
            files.sorted() to dirs.sorted()
        }
    }

    /**
     * Folder-bar submit search. Hits come from SMB2 QUERY_DIRECTORY with a FileName
     * search pattern ([FolderSearch.smbSearchPattern]) — the FIND/SEARCH command —
     * not from listing `*` and filtering names here. Subdirectories are visited so
     * nested matches appear; user cancel closes the directory handle immediately
     * ([Job.closeFileOnCancelling]) so the outstanding QUERY_DIRECTORY is aborted.
     */
    suspend fun searchDirectory(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        query: String,
        includeHidden: Boolean = false,
        onHits: suspend (List<BrowseEntryRemote>) -> Unit = {},
    ): List<BrowseEntryRemote> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return searchZipVirtualDirectory(
                    source,
                    password,
                    zipRel,
                    inner,
                    q,
                    includeHidden,
                    onHits,
                )
            }
        }
        val pattern = FolderSearch.smbSearchPattern(q)
        return withIOContext {
            val zipAsDir = Settings.browseZipAsDir.value
            val hits = Collections.synchronizedList(ArrayList<BrowseEntryRemote>())
            val seen = HashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(relativeDir)
            val parallelism = maxConcurrentOpsPerHost().coerceAtLeast(1)
            val gate = Semaphore(parallelism)
            var visited = 0
            val job = coroutineContext[Job]
            while (queue.isNotEmpty() &&
                hits.size < FolderSearch.MAX_RESULTS &&
                visited < FolderSearch.MAX_DIRS
            ) {
                coroutineContext.ensureActive()
                val batch = ArrayList<String>()
                while (queue.isNotEmpty() &&
                    batch.size < parallelism &&
                    visited + batch.size < FolderSearch.MAX_DIRS
                ) {
                    val dir = queue.removeFirst()
                    if (seen.add(dir)) batch += dir
                }
                if (batch.isEmpty()) break
                visited += batch.size
                val nextDirs = ConcurrentLinkedQueue<String>()
                coroutineScope {
                    for (dir in batch) {
                        launch {
                            gate.withPermit {
                                val matchAll = FolderSearch.isMatchAllPattern(pattern)
                                val found = listSearchChildren(
                                    source,
                                    password,
                                    dir,
                                    pattern,
                                    job,
                                )
                                for (child in found) {
                                    if (hits.size >= FolderSearch.MAX_RESULTS) return@withPermit
                                    if (!includeHidden && (child.hidden || isDotHiddenName(child.name))) {
                                        continue
                                    }
                                    if (isProtectedSystemName(child.name)) continue
                                    val childRel = if (dir.isEmpty()) {
                                        child.name
                                    } else {
                                        joinRelative(dir, child.name)
                                    }
                                    val rel = FolderSearch.relativeFromRoot(relativeDir, childRel)
                                    val hit = FolderSearch.hitFromChild(rel, child, zipAsDir)
                                    synchronized(hits) {
                                        if (hits.size < FolderSearch.MAX_RESULTS) hits += hit
                                    }
                                }
                                val dirs = if (matchAll) {
                                    found
                                } else {
                                    BrowseSession.peekSmbRawChildren(source.id, dir)
                                        ?: listSearchChildren(source, password, dir, "*", job)
                                }
                                for (child in dirs) {
                                    if (!child.isDirectory) continue
                                    if (!includeHidden && (child.hidden || isDotHiddenName(child.name))) {
                                        continue
                                    }
                                    if (isProtectedSystemName(child.name)) continue
                                    nextDirs += if (dir.isEmpty()) {
                                        child.name
                                    } else {
                                        joinRelative(dir, child.name)
                                    }
                                }
                            }
                        }
                    }
                }
                onHits(ArrayList(hits))
                if (hits.size >= FolderSearch.MAX_RESULTS) break
                queue.addAll(nextDirs)
            }
            val sorted = hits.sortedWith { a, b -> naturalCompare(a.name, b.name) }
            onHits(sorted)
            sorted
        }
    }

    private suspend fun listSearchChildren(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
        pattern: String,
        job: Job?,
    ): List<RemoteChild> = try {
        if (isServerRootSource(source) && relativeDir.isBlank()) {
            listShareRootEntries(source, password).mapNotNull { entry ->
                val name = (entry as? BrowseEntryRemote.Directory)?.relativeName ?: entry.name
                val keep = FolderSearch.isMatchAllPattern(pattern) ||
                    FolderSearch.globMatches(name, pattern)
                if (keep) RemoteChild(name = name, isDirectory = true) else null
            }
        } else {
            val loc = resolveLocation(source, relativeDir)
            withShare(source, password, ShareOp.List, loc.share) { share ->
                queryDirectoryCancellable(share, loc.pathInShare, pattern, job)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: SMBApiException) {
        if (job?.isCancelled == true) throw CancellationException("SMB search cancelled", e)
        if (isIgnorableListError(e) ||
            e.status == NtStatus.STATUS_NO_SUCH_FILE ||
            e.status == NtStatus.STATUS_NO_MORE_FILES
        ) {
            emptyList()
        } else {
            throw e
        }
    } catch (e: Throwable) {
        if (job?.isCancelled == true) {
            throw CancellationException("SMB search cancelled", e)
        }
        logcat { "SmbGateway: search skip dir=$relativeDir ${e.message}" }
        emptyList()
    }

    /**
     * SMB2 QUERY_DIRECTORY with [pattern] (FIND/SEARCH). The directory handle is
     * closed as soon as [job] is cancelled so the server aborts the outstanding
     * search instead of finishing the listing.
     */
    private fun queryDirectoryCancellable(
        share: DiskShare,
        path: String,
        pattern: String,
        job: Job?,
    ): List<RemoteChild> {
        val active = AtomicReference<Directory?>(null)
        val cancelClose = job?.closeFileOnCancelling(active)
        try {
            val directory = share.openDirectory(
                path.ifEmpty { "" },
                EnumSet.of(
                    AccessMask.FILE_LIST_DIRECTORY,
                    AccessMask.FILE_READ_ATTRIBUTES,
                    AccessMask.FILE_READ_EA,
                ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
            armSmbFileForCancelClose(job, active, directory)
            job?.ensureActive()
            val infos = directory.list(FileIdBothDirectoryInformation::class.java, pattern)
            return infos.mapNotNull { info -> remoteChildFromDirInfo(info) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (job?.isCancelled == true) {
                throw CancellationException("SMB search cancelled", e)
            }
            if (e is SMBApiException &&
                (
                    isIgnorableListError(e) ||
                        e.status == NtStatus.STATUS_NO_SUCH_FILE ||
                        e.status == NtStatus.STATUS_NO_MORE_FILES ||
                        e.status == NtStatus.STATUS_CANCELLED
                    )
            ) {
                return emptyList()
            }
            throw e
        } finally {
            cancelClose?.dispose()
            val opened = active.getAndSet(null)
            if (opened != null) runCatching { opened.close() }
        }
    }

    private fun remoteChildFromDirInfo(info: FileIdBothDirectoryInformation): RemoteChild? {
        val name = info.fileName
        if (name == "." || name == "..") return null
        val attrs = info.fileAttributes
        val isDir = attrs and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        val hidden = attrs and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L ||
            isDotHiddenName(name)
        val readOnly = attrs and FileAttributes.FILE_ATTRIBUTE_READONLY.value != 0L
        val size = if (isDir) 0L else info.endOfFile.coerceAtLeast(0L)
        val lastModifiedMs = runCatching { info.lastWriteTime.toEpochMillis() }
            .getOrDefault(0L)
            .coerceAtLeast(0L)
        return RemoteChild(
            name = name,
            isDirectory = isDir,
            path = name,
            size = size,
            lastModifiedMs = lastModifiedMs,
            hidden = hidden,
            readOnly = readOnly,
        )
    }

    private suspend fun searchZipVirtualDirectory(
        source: SmbSourceEntity,
        password: String,
        zipRel: String,
        inner: String,
        query: String,
        includeHidden: Boolean,
        onHits: suspend (List<BrowseEntryRemote>) -> Unit,
    ): List<BrowseEntryRemote> = withIOContext {
        SmbArchiveByteSource(
            source,
            password,
            zipRel,
            pipeline = false,
            yieldable = true,
            readahead = false,
        ).use { src ->
            val cd = ZipCentralDirectory.open(src, ZipCdParse.Enter) ?: return@use emptyList()
            FolderSearch.searchZipCentralDirectory(cd, inner, query, includeHidden, onHits)
        }
    }

    private fun listChildrenLenient(share: DiskShare, path: String): List<RemoteChild> = try {
        listChildren(share, path)
    } catch (e: SMBApiException) {
        if (isIgnorableListError(e)) emptyList() else throw e
    }

    /** One unclassified folder listing; preserves source size/date without opening each image. */
    suspend fun imageFileMetadata(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): Map<String, FolderGalleryIndex.FileMetadata> = withIOContext {
        if (ZipAsDirListing.splitZipBrowsePath(relativeDir) != null) return@withIOContext emptyMap()
        listChildrenForRelativeDir(source, password, relativeDir)
            .filter { !it.isDirectory && isImageFileName(it.name) }
            .associate { it.name to FolderGalleryIndex.FileMetadata(it.size, it.lastModifiedMs) }
    }

    suspend fun listImageFileNames(
        source: SmbSourceEntity,
        password: String,
        relativeDir: String,
    ): List<String> {
        // History / capped folder opens with empty names. Complete index → no network.
        // Cache miss → live list like before (isSourceConnected is a pool signal, not
        // reachability; gating on it skipped connect after restart / dropped session and
        // surfaced "No images in SMB folder").
        FolderGalleryIndex.loadSmb(source.id, sourceConfigKey(source), relativeDir)?.let { return it }
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return withIOContext {
                    runCatching {
                        SmbArchiveByteSource(
                            source,
                            password,
                            zipRel,
                            pipeline = false,
                            yieldable = true,
                        ).use { src ->
                            val cd = ZipCentralDirectory.open(src) ?: return@use emptyList()
                            ZipAsDirListing.directImageNames(cd, inner)
                        }
                    }.getOrDefault(emptyList())
                }
            }
        }
        return withIOContext {
            val loc = resolveLocation(source, relativeDir)
            withShare(source, password, ShareOp.List, loc.share) { share ->
                share.list(loc.pathInShare.ifEmpty { "" })
                    .map { it.fileName }
                    .filter { isImageFileName(it) }
                    .sortedWith { a, b -> naturalCompare(a, b) }
            }
        }
    }

    /** Remote file size in bytes, or null if unavailable. */
    suspend fun fileSizeOrNull(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
    ): Long? = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, member) ->
            return@withIOContext runCatching {
                SmbArchiveByteSource(
                    source,
                    password,
                    zipRel,
                    pipeline = false,
                    yieldable = true,
                    readahead = false,
                ).use { zip ->
                    ZipMemberByteSource.uncompressedSize(zip, member)
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                if (e is ZipMemberTooLargeException) throw e
                null
            }
        }
        fileStatOrNull(source, password, relativeFilePath)?.size
    }

    /**
     * Remote last-write time in epoch ms, or null if unavailable.
     *
     * Host-pool [copyOpenFile] + QUERY_INFO — same session as listing/size, not a
     * sticky/orphan TCP. Zip-as-dir members use the zip file's mtime, not a
     * central-directory walk of that member.
     */
    suspend fun fileMtimeOrNull(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
    ): Long? = fileStatOrNull(source, password, relativeFilePath)?.mtimeMs

    /**
     * Remote size and last-write in one host-pool QUERY_INFO.
     *
     * Zip-as-dir members stat the zip file itself — no CD listing.
     */
    suspend fun fileStatOrNull(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
    ): RemoteFileStat? = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, _) ->
            return@withIOContext fileStatOrNull(source, password, zipRel)
        }
        try {
            copyOpenFile(source, password, relativeFilePath, coroutineContext) { file ->
                val info = file.fileInformation
                RemoteFileStat(
                    size = info.standardInformation.endOfFile.takeIf { it >= 0L },
                    mtimeMs = info.basicInformation.lastWriteTime.toEpochMillis().takeIf { it > 0L },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * One-shot random-access read (open → read → close). Prefer [withOpenFile] when
     * issuing many ranges (stream archives).
     */
    suspend fun readRange(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        fileOffset: Long,
        buf: ByteArray,
        off: Int,
        len: Int,
    ): Int = withIOContext {
        copyOpenFile(source, password, relativeFilePath, coroutineContext) { file ->
            file.read(buf, fileOffset, off, len)
        }
    }

    /**
     * Hold one remote file open for the duration of [block] (keeps a host-pool op slot).
     * Stream archives use this so EOCD/CD/page extracts do not pay CREATE+CLOSE per range.
     *
     * Uses the same smbj [DiskShare.openFile] API as folder downloads. Enum names are
     * SMB2-* because SMB 3.x still speaks the SMB2 protocol family; dialect selection
     * is the shared pool [buildSmbConfig] (SMB3 preferred when the server negotiates it).
     *
     * **Not for external FUSE / other-app viewers** — Recents / screen-off
     * [dropBrowseSessions] drops this pool. Use [withStickyOpenFile] instead.
     */
    suspend fun <T> withOpenFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        yieldable: Boolean = false,
        block: (file: com.hierynomus.smbj.share.File, size: Long) -> T,
    ): T = withIOContext {
        val kind = if (yieldable) ShareOp.Background else ShareOp.Data
        val open = suspend {
            val ctx = coroutineContext
            copyOpenFile(source, password, relativeFilePath, ctx, kind) { file ->
                val size = file.fileInformation.standardInformation.endOfFile
                block(file, size)
            }
        }
        if (yieldable) withBackgroundRetry { open() } else open()
    }

    /**
     * Dedicated TCP session **outside** the browse/reader [hostPools].
     *
     * Survives ProcessLifecycle ON_STOP so an external PDF viewer (Drive, etc.) can keep
     * reading via [com.hippo.ehviewer.provider.StreamDocumentProvider] after LocalViewer
     * is stopped. Session lives only for [block]; closed in `finally` (not pooled).
     *
     * [dropStickySessions] (screen-off limited mode) force-closes registered connections;
     * [SmbArchiveByteSource] reconnects on the next read.
     *
     * Still subject to real path loss (caller reconnects). Does not consume pool op slots.
     */
    suspend fun <T> withStickyOpenFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        videoPlayEpoch: Int? = null,
        block: (file: com.hierynomus.smbj.share.File, size: Long) -> T,
    ): T = withIOContext {
        openStickyConnection(source, password, relativeFilePath, videoPlayEpoch, block)
    }

    /**
     * Sticky open limited by [HTTP_STICKY_POOL_SIZE] for **video** (HTTP + streamdoc).
     *
     * Before the video lane blocks for a slot, invokes [onHttpStickyPoolPressure] so idle
     * warm HTTP bodies can release their stickies (new GET first).
     */
    suspend fun <T> withHttpStickyOpenFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        waitForSlot: Boolean = true,
        lease: HttpStickyLease? = null,
        videoPlayEpoch: Int? = null,
        block: (file: com.hierynomus.smbj.share.File, size: Long) -> T,
    ): T = withIOContext {
        val permitLease = lease ?: HttpStickyLease()
        val got = acquireHttpStickyPermit(waitForSlot)
        if (!got || !permitLease.attach()) {
            if (got) releaseHttpStickyPermit("cancelled-before-open")
            throw IOException(
                "HTTP SMB sticky pool full or cancelled (cap=$HTTP_STICKY_POOL_SIZE, " +
                    "available=${httpStickyPermits.availablePermits})",
            )
        }
        try {
            openStickyConnection(source, password, relativeFilePath, videoPlayEpoch, block)
        } finally {
            releaseHttpStickyPermit(permitLease, "close")
        }
    }

    private fun releaseHttpStickyPermit(lease: HttpStickyLease, reason: String) {
        if (lease.release()) releaseHttpStickyPermit(reason)
    }

    private fun releaseHttpStickyPermit(reason: String) {
        httpStickyPermits.release()
        logcat {
            "SmbGateway: HTTP sticky release reason=$reason " +
                "inUse=${HTTP_STICKY_POOL_SIZE - httpStickyPermits.availablePermits}/$HTTP_STICKY_POOL_SIZE"
        }
    }

    private suspend fun acquireHttpStickyPermit(waitForSlot: Boolean): Boolean {
        if (httpStickyPermits.tryAcquire()) return true
        if (!waitForSlot) return false
        // Free idle warm HTTP backends, then retry.
        runCatching { onHttpStickyPoolPressure?.invoke() }
        if (httpStickyPermits.tryAcquire()) return true
        logcat {
            "SmbGateway: HTTP sticky wait inUse=${HTTP_STICKY_POOL_SIZE - httpStickyPermits.availablePermits}/$HTTP_STICKY_POOL_SIZE"
        }
        return withTimeoutOrNull(HTTP_STICKY_WAIT_TIMEOUT_MS) {
            httpStickyPermits.acquire()
            true
        } ?: false
    }

    /**
     * Up to [STICKY_SHARE_SLOTS] live video/FUSE trees. Each share keeps its own TCP.
     * Next file on a share is [DiskShare.openFile] only. A third share replaces the
     * older of the two. An older play must not connect back over that replacement.
     * Dropped by [dropStickySessions].
     */
    private data class ReusableSticky(
        val key: String,
        val epoch: Int,
        val client: SMBClient,
        val connection: Connection,
        val session: Session,
        val share: DiskShare,
        val usage: StickyUsage = StickyUsage(),
    )

    // Shared by epoch copies. An idle player must never tear down a sibling file.
    private class StickyUsage {
        var files = 0
        var lastRead = 0L
        var retirement: Job? = null
    }

    internal fun noteStickyRead(share: DiskShare) {
        synchronized(reusableStickyLock) {
            reusableStickies.firstOrNull { it.share === share }?.usage?.lastRead = System.currentTimeMillis()
        }
    }

    private fun <T> withStickyFile(share: DiskShare, path: String, block: (com.hierynomus.smbj.share.File, Long) -> T): T {
        val usage = synchronized(reusableStickyLock) {
            val live = reusableStickies.firstOrNull { it.share === share } ?: throw IOException("SMB share closed")
            live.usage.apply {
                retirement?.cancel()
                retirement = null
                files++
                lastRead = System.currentTimeMillis()
            }
        }
        try {
            return withSmbTrafficTag { openFileOnShare(share, path, block) }
        } finally {
            synchronized(reusableStickyLock) {
                usage.files--
                if (usage.files == 0) {
                    val idle = System.currentTimeMillis() - usage.lastRead
                    usage.retirement = gatewayScope.launch {
                        delay((com.hippo.ehviewer.library.VideoBackendHolder.IDLE_MS - idle).coerceAtLeast(0L))
                        val old = synchronized(reusableStickyLock) {
                            if (usage.files != 0 || usage.retirement !== coroutineContext[Job]) return@launch
                            val live = reusableStickies.firstOrNull { it.usage === usage } ?: return@launch
                            reusableStickies.remove(live)
                            live
                        }
                        retireReusable(old, "idle")
                    }
                }
            }
        }
    }

    private const val STICKY_SHARE_SLOTS = 2
    private val reusableStickyLock = Any()
    private val reusableStickies = ArrayList<ReusableSticky>(STICKY_SHARE_SLOTS)

    private fun stickyShareKey(source: SmbSourceEntity, host: String, share: String): String = "$host:${source.port}:${source.id}:$share"

    /**
     * True when this share may open a TCP: its slot is free, or it is newer than the
     * oldest of [STICKY_SHARE_SLOTS] live shares.
     */
    private fun mayReplaceForeignSticky(
        source: SmbSourceEntity,
        host: String,
        share: String,
        epoch: Int?,
    ): Boolean {
        val key = stickyShareKey(source, host, share)
        val live = synchronized(reusableStickyLock) {
            reusableStickies.filter { stickyStillUp(it) }
        }
        if (live.any { it.key == key }) return true
        if (live.size < STICKY_SHARE_SLOTS) return true
        val oldest = live.minOf { it.epoch }
        return (epoch ?: 0) >= oldest
    }

    /** Bump a share's epoch while its videos are still opening, so a third share drops the other one. */
    private fun noteStickyUse(sticky: ReusableSticky, epoch: Int?) {
        if (epoch == null || epoch <= sticky.epoch) return
        synchronized(reusableStickyLock) {
            val index = reusableStickies.indexOfFirst { it === sticky }
            if (index >= 0) reusableStickies[index] = sticky.copy(epoch = epoch)
        }
    }

    private fun stickyStillUp(sticky: ReusableSticky): Boolean = try {
        sticky.connection.isConnected && sticky.share.isConnected
    } catch (_: Throwable) {
        false
    }

    private suspend fun <T> openStickyConnection(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        videoPlayEpoch: Int? = null,
        block: (file: com.hierynomus.smbj.share.File, size: Long) -> T,
    ): T {
        val host = endpointHost(source)
        ensureHostNotCoolingDown(host, source.port)
        val loc = resolveLocation(source, relativeFilePath)
        val path = loc.pathInShare
        val reused = takeReusableSticky(source, host, loc.share)
        if (reused != null) {
            try {
                adoptVideoEpoch(reused.connection, videoPlayEpoch)
                noteStickyUse(reused, videoPlayEpoch)
                logcat {
                    "SmbGateway: sticky reuse ${reused.key} file=${PrivacyLog.file(path)}"
                }
                return withStickyFile(reused.share, path, block)
            } catch (e: Throwable) {
                // Closing this file (player done, warm-cache trim) must not drop the
                // TCP. Other HTTP requests still have files open on it.
                if (e is CancellationException || isFileHandleAbortError(e) || e is SmbStickyMovedException) {
                    throw e
                }
                if (!isShareClosedError(e) && !isTransportError(e)) throw e
                logcat { "SmbGateway: sticky reuse failed, reconnect: ${e.message}" }
                retireReusable(reused, "reuse-fail")
                if (!mayReplaceForeignSticky(source, host, loc.share, videoPlayEpoch)) {
                    throw SmbStickyMovedException()
                }
            }
        } else if (!mayReplaceForeignSticky(source, host, loc.share, videoPlayEpoch)) {
            throw SmbStickyMovedException()
        }
        val share = hostConnectLocks.getOrPut(hostKey(host, source.port)) { Mutex() }.withLock {
            coroutineContext.ensureActive()
            // Another request may have installed this share while we waited.
            takeReusableSticky(source, host, loc.share)?.let { sticky ->
                adoptVideoEpoch(sticky.connection, videoPlayEpoch)
                noteStickyUse(sticky, videoPlayEpoch)
                sticky.share
            } ?: run {
                if (!mayReplaceForeignSticky(source, host, loc.share, videoPlayEpoch)) {
                    throw SmbStickyMovedException()
                }
                val connectContext = coroutineContext
                guardedConnect(source, password) {
                    withSmbTrafficTag {
                        connectReusableSticky(source, password, host, loc.share, videoPlayEpoch, connectContext)
                    }
                }
            }
        }
        try {
            return withStickyFile(share, path, block)
        } catch (e: Throwable) {
            // A newly installed session can die on its first file too. Never evict
            // the replacement session or siblings on a normal seek/file close.
            if (e !is CancellationException && !isFileHandleAbortError(e) && isTransportError(e)) {
                synchronized(reusableStickyLock) { reusableStickies.firstOrNull { it.share === share } }
                    ?.let { retireReusable(it, "first-file-fail") }
            }
            throw e
        }
    }

    private fun <T> withSmbTrafficTag(block: () -> T): T {
        val previous = TrafficStats.getThreadStatsTag()
        TrafficStats.setThreadStatsTag(KeepAliveSocketFactory.SMB_TRAFFIC_TAG)
        try {
            return block()
        } finally {
            if (previous == -1) TrafficStats.clearThreadStatsTag() else TrafficStats.setThreadStatsTag(previous)
        }
    }

    private fun takeReusableSticky(
        source: SmbSourceEntity,
        host: String,
        share: String,
    ): ReusableSticky? {
        val key = stickyShareKey(source, host, share)
        val dead = ArrayList<ReusableSticky>()
        val found = synchronized(reusableStickyLock) {
            var match: ReusableSticky? = null
            val iter = reusableStickies.iterator()
            while (iter.hasNext()) {
                val live = iter.next()
                if (!stickyStillUp(live)) {
                    iter.remove()
                    dead.add(live)
                } else if (live.key == key) {
                    match = live
                }
            }
            match
        }
        dead.forEach { retireReusable(it, "disconnected") }
        return found
    }

    private fun connectReusableSticky(
        source: SmbSourceEntity,
        password: String,
        host: String,
        shareName: String,
        videoPlayEpoch: Int?,
        connectContext: kotlin.coroutines.CoroutineContext,
    ): DiskShare {
        val smbClient = SMBClient(smbConfig(TransportRole.Video))
        val connecting = AtomicReference<SMBClient?>(smbClient)
        val cancelClose = connectContext[Job]?.closeFileOnCancelling(connecting)
        val connection = try {
            smbClient.connectSmb(host, source.port)
        } catch (error: Throwable) {
            cancelClose?.dispose()
            connecting.set(null)
            runCatching { smbClient.close() }
            connectContext.ensureActive()
            noteConnectFailure(host, error)
            throw error
        }
        stickyConnections.add(connection)
        val videoSticky = videoPlayEpoch?.let { VideoSticky(it, connection) }
        videoSticky?.let { videoStickies.add(it) }
        val share = try {
            val session = connection.authenticate(auth(source, password))
            connecting.set(null)
            cancelClose?.dispose()
            logNegotiated("sticky", host, source.port, connection, session)
            val tree = session.connectShare(shareName) as DiskShare
            val created = ReusableSticky(
                key = stickyShareKey(source, host, shareName),
                epoch = videoPlayEpoch ?: 0,
                client = smbClient,
                connection = connection,
                session = session,
                share = tree,
            )
            val dead = ArrayList<ReusableSticky>()
            val previous = synchronized(reusableStickyLock) {
                val gone = reusableStickies.filter { !stickyStillUp(it) }
                if (gone.isNotEmpty()) reusableStickies.removeAll(gone.toSet())
                dead.addAll(gone)
                val same = reusableStickies.find { it.key == created.key }
                if (same != null) {
                    reusableStickies.remove(same)
                    reusableStickies.add(created)
                    same
                } else if (reusableStickies.size < STICKY_SHARE_SLOTS) {
                    reusableStickies.add(created)
                    null
                } else {
                    val oldest = reusableStickies.minBy { it.epoch }
                    if ((videoPlayEpoch ?: 0) < oldest.epoch) {
                        null
                    } else {
                        reusableStickies.remove(oldest)
                        reusableStickies.add(created)
                        oldest
                    }
                }
            }
            dead.forEach { retireReusable(it, "disconnected") }
            val installed = synchronized(reusableStickyLock) {
                reusableStickies.any { it === created }
            }
            if (!installed) throw SmbStickyMovedException()
            logcat {
                val slots = synchronized(reusableStickyLock) { reusableStickies.size }
                "SmbGateway: sticky share slot $slots/$STICKY_SHARE_SLOTS ${created.key}"
            }
            if (previous != null && previous.connection !== connection) {
                retireReusable(previous, "replaced")
            }
            tree
        } catch (e: Throwable) {
            cancelClose?.dispose()
            connecting.set(null)
            // Connect / auth / tree failed before any other file could multiplex.
            videoSticky?.let { videoStickies.remove(it) }
            stickyConnections.remove(connection)
            synchronized(reusableStickyLock) {
                reusableStickies.removeAll { it.connection === connection }
            }
            runCatching { connection.close() }
            runCatching { smbClient.close() }
            connectContext.ensureActive()
            noteConnectFailure(host, e)
            throw e
        }
        // File close and worker cancel end this open only. The TCP stays for the
        // other files HTTP already has open on this session.
        return share
    }

    private fun <T> openFileOnShare(
        share: DiskShare,
        path: String,
        block: (file: com.hierynomus.smbj.share.File, size: Long) -> T,
    ): T = share.openFile(
        path,
        EnumSet.of(AccessMask.GENERIC_READ),
        null,
        SMB2ShareAccess.ALL,
        SMB2CreateDisposition.FILE_OPEN,
        null,
    ).use { file ->
        val size = file.fileInformation.standardInformation.endOfFile
        block(file, size)
    }

    private fun adoptVideoEpoch(connection: Connection, epoch: Int?) {
        if (epoch == null) return
        val stale = videoStickies.filter { it.connection === connection }
        stale.forEach { videoStickies.remove(it) }
        videoStickies.add(VideoSticky(epoch, connection))
    }

    private fun retireReusable(sticky: ReusableSticky, reason: String) {
        synchronized(reusableStickyLock) {
            reusableStickies.removeAll { it === sticky || it.connection === sticky.connection }
        }
        videoStickies.removeIf { it.connection === sticky.connection }
        stickyConnections.remove(sticky.connection)
        logcat { "SmbGateway: retire reusable sticky ($reason) ${sticky.key}" }
        gatewayScope.launch {
            runCatching { sticky.share.close() }
            runCatching { sticky.session.close() }
            runCatching { sticky.connection.close() }
            runCatching { sticky.client.close() }
        }
    }

    /**
     * Force-close dedicated Fuse sticky TCP sessions (async). Does not touch browse pools.
     * Active [SmbArchiveByteSource] sticky workers fail their open handle and reconnect
     * on the next demand read.
     */
    fun dropStickySessions(reason: String) {
        val reused = synchronized(reusableStickyLock) {
            reusableStickies.toList().also { reusableStickies.clear() }
        }
        val list = stickyConnections.toList()
        if (list.isEmpty() && reused.isEmpty()) return
        list.forEach { stickyConnections.remove(it) }
        videoStickies.clear()
        logcat { "SmbGateway: drop sticky sessions ($reason) count=${list.size}" }
        gatewayScope.launch {
            reused.forEach { sticky ->
                runCatching { sticky.share.close() }
                runCatching { sticky.session.close() }
                runCatching { sticky.client.close() }
            }
            list.forEach { conn ->
                runCatching { conn.close() }
            }
        }
    }

    /**
     * Open [relativeFilePath] once and range-read it. Used to pull an embedded
     * RAW JPEG without copying the sensor data into RAM.
     */
    suspend fun <T> withFileRangeRead(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        block: suspend (fileSize: Long, readAt: suspend (offset: Long, length: Int) -> ByteArray?) -> T,
    ): T = withIOContext {
        val downloadContext = coroutineContext
        copyOpenFile(source, password, relativeFilePath, downloadContext) { file ->
            val size = file.fileInformation.standardInformation.endOfFile
            val readAt: suspend (Long, Int) -> ByteArray? = { offset, length ->
                if (length <= 0 || offset < 0L || offset >= size) {
                    null
                } else {
                    val n = minOf(length.toLong(), size - offset).toInt()
                    val out = ByteArray(n)
                    var got = 0
                    while (got < n) {
                        downloadContext.ensureActive()
                        val r = file.read(out, offset + got, got, n - got)
                        if (r <= 0) break
                        got += r
                    }
                    when {
                        got <= 0 -> null
                        got == n -> out
                        else -> out.copyOf(got)
                    }
                }
            }
            block(size, readAt)
        }
    }

    suspend fun downloadFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        out: OutputStream,
    ) = downloadFile(source, password, relativeFilePath, out, yieldable = false)

    suspend fun downloadFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        out: OutputStream,
        yieldable: Boolean,
    ) = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, member) ->
            val copied = ZipMemberCover.copyTo("smb:${source.id}:$zipRel", member, out) {
                SmbArchiveByteSource(
                    source,
                    password,
                    zipRel,
                    pipeline = false,
                    yieldable = yieldable,
                )
            }
            check(copied) { "Cannot extract ZIP member $member from $zipRel" }
            return@withIOContext
        }
        val downloadContext = coroutineContext
        val kind = if (yieldable) ShareOp.Background else ShareOp.Data
        val copy = suspend {
            copyOpenFile(source, password, relativeFilePath, downloadContext, kind) { file ->
                val aborted = AtomicBoolean(false)
                val fileSize = file.getFileInformation(com.hierynomus.msfscc.fileinformation.FileStandardInformation::class.java).endOfFile
                if (out is RamByteSink) out.reserve(fileSize)
                SmbTransferCopy.copy(
                    read = SmbSequentialCopy.of(file),
                    start = 0L,
                    size = fileSize,
                    readWindow = SmbSequentialCopy.READ_PIPELINE,
                    onFailure = {
                        if (aborted.compareAndSet(false, true)) SmbAsyncClose.run { file.close() }
                    },
                ) { buf, off, len -> out.write(buf, off, len) }
            }
        }
        if (yieldable) withBackgroundRetry { copy() } else copy()
    }

    /**
     * Stream a bounded file prefix through the normal browse/reader host pool.
     * This never opens a sticky StreamDocumentProvider or loopback-HTTP session.
     */
    suspend fun downloadFilePrefix(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        destination: java.io.File,
        maxBytes: Long,
    ): Long = withIOContext {
        require(maxBytes > 0L)
        val downloadContext = coroutineContext
        copyOpenFile(source, password, relativeFilePath, downloadContext) { file ->
            destination.outputStream().buffered().use { out ->
                SmbSequentialCopy.copySuspending(
                    read = SmbSequentialCopy.of(file),
                    start = 0L,
                    maxBytes = maxBytes,
                    isActive = { downloadContext.isActive },
                ) { buf, off, len -> out.write(buf, off, len) }
            }
        }
    }

    /**
     * Add a bounded file tail to an existing prefix as a sparse local file.
     * The remote file stays on the normal browse/reader host pool.
     */
    suspend fun downloadFileTail(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        destination: java.io.File,
        maxBytes: Long,
    ): Long = withIOContext {
        require(maxBytes > 0L)
        val downloadContext = coroutineContext
        copyOpenFile(source, password, relativeFilePath, downloadContext) { file ->
            val size = file.fileInformation.standardInformation.endOfFile
            val prefixLength = destination.length().coerceAtMost(size)
            val tailStart = maxOf(prefixLength, size - maxBytes)
            if (tailStart >= size) {
                0L
            } else {
                RandomAccessFile(destination, "rw").use { out ->
                    out.setLength(size)
                    out.seek(tailStart)
                    SmbSequentialCopy.copySuspending(
                        read = SmbSequentialCopy.of(file),
                        start = tailStart,
                        maxBytes = size - tailStart,
                        isActive = { downloadContext.isActive },
                    ) { buf, off, len -> out.write(buf, off, len) }
                }
            }
        }
    }

    fun joinRelativePath(parent: String, child: String) = joinRelative(parent, child)

    /** Fresh, unclassified rows for a transfer manifest. */
    suspend fun transferChildren(source: SmbSourceEntity, password: String, relative: String, connection: UploadConnection? = null): List<RemoteChild> {
        val loc = resolveLocation(source, relative)
        return withUploadShare(source, password, loc.share, connection) { listChildren(it, loc.pathInShare) }
    }

    suspend fun transferExists(source: SmbSourceEntity, password: String, relative: String, connection: UploadConnection? = null): Boolean {
        val loc = resolveLocation(source, relative)
        return withUploadShare(source, password, loc.share, connection) {
            it.fileExists(loc.pathInShare) || it.folderExists(loc.pathInShare)
        }
    }

    suspend fun transferMkdir(source: SmbSourceEntity, password: String, relative: String, connection: UploadConnection? = null) {
        val loc = resolveLocation(source, relative)
        withUploadShare(source, password, loc.share, connection) {
            if (!it.folderExists(loc.pathInShare)) {
                try {
                    it.mkdir(loc.pathInShare)
                } catch (e: SMBApiException) {
                    if (e.statusCode == 0xC0000035L) {
                        if (!it.folderExists(loc.pathInShare)) throw com.hippo.ehviewer.library.TransferNameConflict(relative)
                    } else {
                        throw e
                    }
                }
            }
        }
    }

    /** SMB requires a recursive client operation to remove a nonempty directory. */
    suspend fun deleteEntry(source: SmbSourceEntity, password: String, relative: String, directory: Boolean, recursive: Boolean, checkpoint: suspend () -> Unit) = withIOContext {
        val loc = resolveLocation(source, relative)
        require(loc.pathInShare.isNotBlank()) { "Cannot delete a share root" }
        val host = endpointHost(source)
        trackSource(source)
        ensureHostNotCoolingDown(host, source.port)
        val credential = credKey(source, password)
        // A lost delete acknowledgement must not cause an automatic transport replay.
        hostPoolFor(host, source.port).borrowForShare(
            credential,
            loc.share,
            ShareOp.Data,
            openSession = { reserved -> openSession(source, password, credential, reservedForList = reserved) },
        ) { share ->
            checkpoint()
            if (directory) share.rmdir(loc.pathInShare, recursive) else share.rm(loc.pathInShare)
        }
    }

    /** One SMB rename for a file or entire directory; never fall back to copy/delete. */
    suspend fun moveToTrash(
        source: SmbSourceEntity,
        password: String,
        relative: String,
        date: String,
        checkpoint: suspend () -> Unit,
    ): String = moveEntryWithoutOverwrite(source, password, relative, com.hippo.ehviewer.library.trashDestinationDirectory(relative, date), checkpoint)

    suspend fun restoreFromTrash(source: SmbSourceEntity, password: String, relative: String, checkpoint: suspend () -> Unit): String {
        val restored = requireNotNull(com.hippo.ehviewer.library.trashRestorePath(relative)) { "Not a restorable trash item" }
        val parent = restored.substringBeforeLast('/', "")
        val name = moveEntryWithoutOverwrite(source, password, relative, parent, checkpoint, restoring = true)
        return listOf(parent, name).filter { it.isNotEmpty() }.joinToString("/")
    }

    private suspend fun moveEntryWithoutOverwrite(
        source: SmbSourceEntity,
        password: String,
        relative: String,
        destinationDirectory: String,
        checkpoint: suspend () -> Unit,
        restoring: Boolean = false,
    ): String = withIOContext {
        val origin = resolveLocation(source, relative)
        val destination = resolveLocation(source, destinationDirectory)
        if (!restoring) com.hippo.ehviewer.library.requireOutsideTrash(origin.pathInShare)
        require(origin.pathInShare.isNotBlank() && origin.share == destination.share) { "Cannot move a share root" }
        val host = endpointHost(source)
        trackSource(source)
        ensureHostNotCoolingDown(host, source.port)
        val credential = credKey(source, password)
        // Do not use withShare's transport retry: a lost reply may already have moved the item.
        hostPoolFor(host, source.port).borrowForShare(
            credential,
            origin.share,
            ShareOp.Data,
            openSession = { reserved -> openSession(source, password, credential, reservedForList = reserved) },
        ) { share ->
            suspend fun ensureDirectory(path: String) {
                checkpoint()
                if (share.folderExists(path)) return
                try {
                    share.mkdir(path)
                } catch (error: SMBApiException) {
                    if (error.status != NtStatus.STATUS_OBJECT_NAME_COLLISION || !share.folderExists(path)) throw error
                }
            }
            if (restoring) {
                var parent = ""
                for (part in destination.pathInShare.replace('\\', '/').split('/').filter { it.isNotEmpty() }) {
                    parent = listOf(parent, part).filter { it.isNotEmpty() }.joinToString("/")
                    ensureDirectory(parent)
                }
            } else {
                val (trashRoot, datedTrash) = smbTrashDirectories(destination.pathInShare)
                ensureDirectory(trashRoot)
                ensureDirectory(datedTrash)
            }
            checkpoint()
            // DiskShare.open accepts either a file or a directory. FILE_OPEN never creates it.
            val entry = share.open(
                origin.pathInShare,
                setOf(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                emptySet(),
                setOf(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
                SMB2CreateDisposition.FILE_OPEN,
                emptySet(),
            )
            try {
                val directory = entry is Directory
                val name = relative.replace('\\', '/').trim('/').substringAfterLast('/')
                com.hippo.ehviewer.library.moveToTrashWithoutOverwrite(name, directory) { candidate ->
                    checkpoint()
                    val target = smbTrashTarget(destination.pathInShare, candidate)
                    if (share.fileExists(target) || share.folderExists(target)) {
                        throw com.hippo.ehviewer.library.TransferNameConflict(candidate)
                    }
                    try {
                        entry.rename(target, false)
                    } catch (error: SMBApiException) {
                        if (error.status == NtStatus.STATUS_OBJECT_NAME_COLLISION) {
                            throw com.hippo.ehviewer.library.TransferNameConflict(candidate)
                        }
                        throw error
                    }
                }
            } finally {
                // A confirmed rename remains successful even if closing its handle fails.
                runCatching { entry.close() }.onFailure { logcat("SmbTrash", it) }
            }
        }
    }

    /** Exclusive create by default; replacement uploads stage before committing with rename. */
    suspend fun transferWrite(
        source: SmbSourceEntity,
        destination: String,
        mtimeMs: Long,
        inputStream: java.io.InputStream?,
        copyFrom: String?,
        checkpoint: suspend () -> Unit,
        progress: (Long) -> Unit,
        copySource: SmbSourceEntity = source,
        onServerCopy: (Boolean) -> Unit = {},
        connection: UploadConnection,
        replaceExisting: Boolean = false,
    ) {
        val dest = resolveLocation(source, destination)
        val outputPath = if (replaceExisting) {
            val parent = dest.pathInShare.substringBeforeLast('\\', "")
            listOf(parent, ".upload-${java.util.UUID.randomUUID()}").filter { it.isNotEmpty() }.joinToString("\\")
        } else {
            dest.pathInShare
        }
        val origin = copyFrom?.let { resolveLocation(copySource, it) }
        connection.withShare(dest.share) { share ->
            val originShare = origin?.let {
                if (it.share.equals(dest.share, ignoreCase = true)) {
                    share
                } else {
                    share.treeConnect.session.connectShare(it.share) as DiskShare
                }
            }
            val output = try {
                share.openFile(
                    outputPath,
                    EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.DELETE),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_CREATE,
                    null,
                )
            } catch (e: SMBApiException) {
                if (e.statusCode == 0xC0000035L) throw com.hippo.ehviewer.library.TransferNameConflict(destination)
                throw e
            }
            output.use { target ->
                val activeOutput = AtomicReference<AutoCloseable?>(null)
                val outputJob = coroutineContext[Job]
                val cancelOutput = if (connection.sharedAcrossJobs) outputJob?.closeFileOnCancelling(activeOutput) else null
                try {
                    // Arm cleanup before publishing the handle to cancellation. Shared
                    // uploads close this file on Stop, leaving other jobs' TCP alive.
                    target.deleteOnClose()
                    if (connection.sharedAcrossJobs) armSmbFileForCancelClose(outputJob, activeOutput, target)
                    coroutineContext.ensureActive()
                    if (origin != null) {
                        requireNotNull(originShare).openFile(
                            origin.pathInShare,
                            EnumSet.of(AccessMask.GENERIC_READ),
                            null,
                            SMB2ShareAccess.ALL,
                            SMB2CreateDisposition.FILE_OPEN,
                            null,
                        ).use { input ->
                            val size = input.fileInformation.standardInformation.endOfFile
                            var offset = 0L
                            var remote = true
                            var resumeKey: ByteArray? = null
                            var chunkSize = 16L * 1024 * 1024
                            while (offset < size && remote) {
                                checkpoint()
                                val count = minOf(chunkSize, size - offset)
                                if (remote) {
                                    try {
                                        val key = resumeKey ?: input.ioctl(0x00140078, true, byteArrayOf(), 0, 0, 32).also {
                                            check(it.size >= 24) { "Invalid SMB resume key" }
                                        }.copyOf(24).also { resumeKey = it }
                                        val request = com.hierynomus.mssmb2.copy.CopyChunkRequest(
                                            key,
                                            buildList {
                                                var position = offset
                                                val end = offset + count
                                                while (position < end) {
                                                    val blockSize = minOf(1024L * 1024, end - position)
                                                    add(com.hierynomus.mssmb2.copy.CopyChunkRequest.Chunk(position, position, blockSize))
                                                    position += blockSize
                                                }
                                            },
                                        )
                                        val encoded = com.hierynomus.smb.SMBBuffer()
                                        request.write(encoded)
                                        val data = encoded.compactData
                                        // COPYCHUNK_WRITE accepts a write-only target and works across trees.
                                        onServerCopy(true)
                                        val response = target.ioctl(0x001480F2, true, data, 0, data.size, 12)
                                        val result = com.hierynomus.mssmb2.copy.CopyChunkResponse()
                                        result.read(com.hierynomus.smb.SMBBuffer(response))
                                        val copied = result.totalBytesWritten
                                        check(copied in 1..count) { "SMB copy made invalid progress" }
                                        offset += copied
                                        progress(copied)
                                        continue
                                    } catch (e: SMBApiException) {
                                        if (e.statusCode == NtStatus.STATUS_INVALID_PARAMETER.value && chunkSize > 64 * 1024) {
                                            chunkSize /= 2
                                            continue
                                        }
                                        if (!isTransferCopyUnsupported(e.statusCode)) throw e
                                        remote = false
                                        onServerCopy(false)
                                    }
                                }
                            }
                            if (offset < size) {
                                withSmbTransferInput(
                                    read = SmbSequentialCopy.of(input),
                                    size = size - offset,
                                    startOffset = offset,
                                    abortRead = { input.close() },
                                ) { stream ->
                                    com.hippo.ehviewer.library.copyTransferBlocksPipelined(
                                        stream,
                                        checkpoint,
                                        progress,
                                        startOffset = offset,
                                        maxBytes = size - offset,
                                        timeoutMillis = SMB_IO_TIMEOUT_SEC * 1000,
                                    ) { buffer, position, count ->
                                        target.writeAsync(buffer, position, 0, count)
                                    }
                                }
                            }
                        }
                    } else {
                        com.hippo.ehviewer.library.copyTransferBlocksPipelined(
                            requireNotNull(inputStream),
                            checkpoint,
                            progress,
                            timeoutMillis = SMB_IO_TIMEOUT_SEC * 1000,
                        ) { buffer, position, count ->
                            target.writeAsync(buffer, position, 0, count)
                        }
                    }
                    target.flush()
                    if (mtimeMs > 0) {
                        target.setFileInformation(
                            com.hierynomus.msfscc.fileinformation.FileBasicInformation(
                                com.hierynomus.msfscc.fileinformation.FileBasicInformation.DONT_SET,
                                com.hierynomus.msfscc.fileinformation.FileBasicInformation.DONT_SET,
                                com.hierynomus.msdtyp.FileTime.ofEpochMillis(mtimeMs),
                                com.hierynomus.msfscc.fileinformation.FileBasicInformation.DONT_SET,
                                0L,
                            ),
                        )
                    }
                    checkpoint()
                    target.setFileInformation(com.hierynomus.msfscc.fileinformation.FileDispositionInformation(false))
                    if (replaceExisting) {
                        if (!Settings.enableFileDeletion.value) throw com.hippo.ehviewer.library.TransferReplacementDisabled()
                        target.rename(dest.pathInShare, true)
                    }
                } catch (e: Throwable) {
                    runCatching { target.deleteOnClose() }
                    throw e
                } finally {
                    activeOutput.set(null)
                    cancelOutput?.dispose()
                }
            }
        }
    }

    internal fun isTransferCopyUnsupported(status: Long): Boolean = status in setOf(
        NtStatus.STATUS_NOT_SUPPORTED.value,
        0xC0000010L, // STATUS_INVALID_DEVICE_REQUEST
        NtStatus.STATUS_INVALID_PARAMETER.value,
        NtStatus.STATUS_ACCESS_DENIED.value,
        0xC0000008L, // STATUS_INVALID_HANDLE
        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value,
    )

    fun canTransferCopy(from: SmbSourceEntity, fromPassword: String, to: SmbSourceEntity, toPassword: String): Boolean = com.hippo.ehviewer.library.canCopySmbOnServer(from, fromPassword, to, toPassword)

    /** One destination TCP, optionally shared by parallel lanes through separate file handles. */
    class UploadConnection internal constructor(
        private val source: SmbSourceEntity,
        private val password: String,
        internal val sharedAcrossJobs: Boolean = false,
    ) {
        private val resource = SmbTransferResources<PooledSession>(
            usable = { it.isConnected },
            close = { closeTransferSession(it) },
        )

        internal suspend fun <T> withShare(shareName: String, block: suspend (DiskShare) -> T): T = withContext(Dispatchers.IO) {
            trackSource(source)
            val session = resource.get { openSession(source, password, credKey(source, password)) }
            val abort = AutoCloseable { session.connection.close(true) }
            val cancel = if (sharedAcrossJobs) null else coroutineContext[Job]?.closeFileOnCancelling(AtomicReference<AutoCloseable?>(abort))
            try {
                coroutineContext.ensureActive()
                block(session.diskShare(shareName))
            } catch (error: Throwable) {
                // Never replay a write: its input may already be consumed. Reconnect for the next file.
                val cancelledSharedHandle = sharedAcrossJobs && !coroutineContext.isActive
                if (!session.isConnected || !cancelledSharedHandle && (isTransportError(error) || isSessionRejectError(error))) {
                    withContext(kotlinx.coroutines.NonCancellable) { resource.discard(session) }
                }
                throw error
            } finally {
                cancel?.dispose()
            }
        }

        suspend fun close() = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            resource.closeAll()
        }
    }

    fun uploadConnection(source: SmbSourceEntity, password: String): UploadConnection = UploadConnection(source, password)

    private val multiplexedUploads = SharedSmbUploads<String, UploadConnection> { it.close() }

    internal suspend fun <T> withMultiplexedUploadConnection(source: SmbSourceEntity, password: String, block: suspend (UploadConnection) -> T): T = multiplexedUploads.withConnection(credKey(source, password), { UploadConnection(source, password, sharedAcrossJobs = true) }, block)

    private fun closeTransferSession(session: PooledSession) {
        session.retired.set(true)
        // Handles are already closed. Skip graceful TREE_DISCONNECT/LOGOFF timeout waits.
        runCatching { session.connection.close(true) }
        runCatching { session.client.close() }
    }

    private suspend fun <T> withUploadShare(
        source: SmbSourceEntity,
        password: String,
        share: String,
        connection: UploadConnection?,
        block: suspend (DiskShare) -> T,
    ): T = if (connection != null) connection.withShare(share, block) else withShare(source, password, ShareOp.List, share, block)

    suspend fun <T> transferRead(
        source: SmbSourceEntity,
        password: String,
        relative: String,
        block: suspend (java.io.InputStream) -> T,
    ): T = withContext(Dispatchers.IO) {
        copyOpenFile(source, password, relative, coroutineContext) { file ->
            withSmbTransferInput(
                read = SmbSequentialCopy.of(file),
                size = file.fileInformation.standardInformation.endOfFile,
                abortRead = { file.close() },
                consume = block,
            )
        }
    }

    /**
     * Open [relativeFilePath] and run [block]. If the caller is cancelled, close the
     * handle **as soon as the job enters cancelling** ([Job.closeFileOnCancelling]) so a
     * blocking smbj READ unblocks and the host-pool slot is released. Default
     * [Job.invokeOnCompletion] waits until the coroutine body returns — too late for a
     * pipelined [SmbSequentialCopy] read. The pooled [Connection] is kept unless the
     * socket itself is dead.
     */
    private suspend fun <T> copyOpenFile(
        source: SmbSourceEntity,
        password: String,
        relativeFilePath: String,
        downloadContext: kotlin.coroutines.CoroutineContext,
        kind: ShareOp = ShareOp.Data,
        block: suspend (com.hierynomus.smbj.share.File) -> T,
    ): T {
        val activeFile = AtomicReference<com.hierynomus.smbj.share.File?>(null)
        val cancelClose = downloadContext[Job]?.closeFileOnCancelling(activeFile)
        var blockFailure: Throwable? = null
        var blockEntered = false
        try {
            val loc = resolveLocation(source, relativeFilePath)
            return withShare(source, password, kind, loc.share) { share ->
                // Pool reconnects may retry acquisition, but a streaming sink cannot be replayed.
                if (blockEntered) throw blockFailure ?: IOException("SMB read cannot replay into an existing stream")
                share.openFile(
                    loc.pathInShare,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null,
                ).use { file ->
                    armSmbFileForCancelClose(downloadContext[Job], activeFile, file)
                    downloadContext.ensureActive()
                    blockEntered = true
                    try {
                        block(file)
                    } catch (error: Throwable) {
                        blockFailure = error
                        throw error
                    } finally {
                        activeFile.compareAndSet(file, null)
                    }
                }
            }
        } catch (e: Throwable) {
            downloadContext.ensureActive()
            throw e
        } finally {
            cancelClose?.dispose()
            activeFile.set(null)
        }
    }

    private suspend fun <T> withShare(
        source: SmbSourceEntity,
        password: String,
        kind: ShareOp = ShareOp.Data,
        shareName: String = fixedShare(source),
        block: suspend (DiskShare) -> T,
    ): T = withContext(Dispatchers.IO) {
        require(shareName.isNotBlank()) { "SMB share name required" }
        val host = endpointHost(source)
        val ck = credKey(source, password)
        val share = shareName.trim().trim('/')
        trackSource(source)
        ensureHostNotCoolingDown(host, source.port)
        val pool = hostPoolFor(host, source.port)
        val open: suspend (Boolean) -> PooledSession = { reserved ->
            openSession(source, password, ck, reservedForList = reserved)
        }

        try {
            val result = pool.borrowForShare(
                credKey = ck,
                shareName = share,
                kind = kind,
                openSession = open,
                block = block,
            )
            clearHostCircuit(host, source.port)
            setHostConnected(hostKey(host, source.port), true)
            result
        } catch (first: Throwable) {
            if (first is SMBApiException && isIgnorableListError(first)) throw first
            if (first is kotlinx.coroutines.CancellationException) throw first
            if (isSmbAuthenticationFailure(first) || first is SmbConnectSuppressedException) throw first
            // File.close() from a cancelled caller often surfaces as IOException.
            // Do not treat that as a transport blip and restart the whole transfer.
            ensureActive()
            if (isFileHandleAbortError(first)) throw first
            if (first is IOException && first.message?.contains("recovering") == true) throw first
            if (first is IOException && first.message?.contains("busy:") == true) throw first
            logcat(first)

            // App background / video ON_STOP closed this pool under us — never circuit;
            // lazy-recreate on a fresh HostPool.
            if (isPoolClosedFailure(first)) {
                logcat { "SmbGateway: pool closed mid-op — retry on fresh pool ($host:$share)" }
                trackSource(source)
                val result = hostPoolFor(host, source.port).borrowForShare(
                    credKey = ck,
                    shareName = share,
                    kind = kind,
                    openSession = open,
                    block = block,
                )
                clearHostCircuit(host, source.port)
                setHostConnected(hostKey(host, source.port), true)
                return@withContext result
            }

            if (isHostCapacityError(first)) {
                logcat { "SmbGateway: capacity reject — retry borrow without wiping host pool" }
                return@withContext hostPoolFor(host, source.port).borrowForShare(
                    credKey = ck,
                    shareName = share,
                    kind = kind,
                    openSession = open,
                    block = block,
                )
            }

            // Only wipe the host pool for true path/network loss — not every transport blip.
            if (isNetworkUnreachable(first)) {
                noteConnectFailure(host, first)
                disconnectHost(host, source.port)
                tripHostCircuit(host, source.port, first)
                throw first
            }

            // Transport error: failed op already retired its session; retry up to twice
            // so multiple stale NAT/idle-reset pooled sessions can drain into a fresh TCP.
            var lastError: Throwable = first
            for (retry in 1..2) {
                try {
                    trackSource(source)
                    val result = hostPoolFor(host, source.port).borrowForShare(
                        credKey = ck,
                        shareName = share,
                        kind = kind,
                        openSession = open,
                        block = block,
                    )
                    clearHostCircuit(host, source.port)
                    setHostConnected(hostKey(host, source.port), true)
                    return@withContext result
                } catch (err: Throwable) {
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    ensureActive()
                    logcat(err)
                    lastError = err
                    if (isPoolClosedFailure(err)) {
                        // Closed-pool race: one fresh attempt, still no circuit.
                        trackSource(source)
                        return@withContext hostPoolFor(host, source.port).borrowForShare(
                            credKey = ck,
                            shareName = share,
                            kind = kind,
                            openSession = open,
                            block = block,
                        )
                    }
                    if (isSmbAuthenticationFailure(err) || err is SmbConnectSuppressedException) throw err
                    if (isHostCapacityError(err)) throw err
                    if (isNetworkUnreachable(err)) {
                        noteConnectFailure(host, err)
                        disconnectHost(host, source.port)
                        tripHostCircuit(host, source.port, err)
                        throw err
                    }
                    if (!isTransportError(err)) throw err
                }
            }
            throw lastError
        }
    }

    private fun isPoolClosedFailure(error: Throwable): Boolean {
        val msg = error.message ?: return false
        return error is IllegalStateException && msg.contains("pool closed")
    }

    private suspend fun hostPoolFor(host: String, port: Int): HostPool {
        val key = hostKey(host, port)
        hostPools[key]?.takeUnless { it.isClosed() }?.let { return it }
        return poolCreateLock.withLock {
            hostPools[key]?.takeUnless { it.isClosed() }?.let { return@withLock it }
            hostPools.remove(key)
            HostPool(key).also { hostPools[key] = it }
        }
    }

    private suspend fun openSession(
        source: SmbSourceEntity,
        password: String,
        ck: String,
        reservedForList: Boolean = false,
    ): PooledSession {
        val host = endpointHost(source)
        ensureHostNotCoolingDown(host, source.port)
        val key = hostKey(host, source.port)
        val lock = hostConnectLocks.getOrPut(key) { Mutex() }
        return lock.withLock {
            ensureHostNotCoolingDown(host, source.port)
            coroutineContext.ensureActive()
            val connectContext = coroutineContext
            guardedConnect(source, password) {
                // Dedicated SMBClient per session so smbj's host Connection cache
                // cannot poison other pool slots / shares on half-open TCP.
                val smbClient = SMBClient(smbConfig(forList = reservedForList))
                // Socket.connect is not a cancellation point. Hop / source.close()
                // cancel this Job while we still hold growLock + a hostOpSlot;
                // close the client as soon as the job enters cancelling so connect
                // unblocks now instead of after SMB_IO_TIMEOUT_SEC.
                val connecting = AtomicReference<SMBClient?>(smbClient)
                val cancelClose = connectContext[Job]?.closeFileOnCancelling(connecting)
                val prevTag = TrafficStats.getThreadStatsTag()
                TrafficStats.setThreadStatsTag(KeepAliveSocketFactory.SMB_TRAFFIC_TAG)
                try {
                    val connection = smbClient.connectSmb(host, source.port)
                    try {
                        val session = connection.authenticate(auth(source, password))
                        connecting.set(null)
                        logNegotiated(
                            if (reservedForList) "list" else "browse",
                            host,
                            source.port,
                            connection,
                            session,
                        )
                        PooledSession(
                            credKey = ck,
                            client = smbClient,
                            connection = connection,
                            session = session,
                            reservedForList = reservedForList,
                        ).also {
                            setHostConnected(key, true)
                        }
                    } catch (e: Throwable) {
                        runCatching { connection.close() }
                        throw e
                    }
                } catch (e: Throwable) {
                    runCatching { smbClient.close() }
                    connectContext.ensureActive()
                    noteConnectFailure(host, e)
                    throw e
                } finally {
                    cancelClose?.dispose()
                    connecting.set(null)
                    if (prevTag == -1) {
                        TrafficStats.clearThreadStatsTag()
                    } else {
                        TrafficStats.setThreadStatsTag(prevTag)
                    }
                }
            }
        }
    }
}

/**
 * Where a new **data** file op should go.
 *
 * Under the connection budget: reuse an idle TCP, otherwise grow. Do not pile
 * more ops onto a busy session's leftover multiplex slots: that made
 * [SmbGateway.maxConnectionsPerHost] only a cap while browse/reader/thumbs
 * queued on one TCP, and left extra sessions connected but unused.
 *
 * At cap: multiplex onto the least-loaded session that still has a slot.
 * Prefer-multiplex mode instead fills the busiest available session first,
 * growing only when every matching session has exhausted its handle slots. Equal
 * loads prefer the recently used TCP so older extra connections can idle out,
 * even when they already have the requested archive's share connected.
 */
internal sealed interface SmbDataPlacement {
    data class Use(val index: Int) : SmbDataPlacement
    data object Grow : SmbDataPlacement
    data object Wait : SmbDataPlacement
}

/** Bound parser/worker pairs independently of TCP multiplex and connection settings. */
internal fun smbZipProbeParallelism(maxHostOps: Int): Int = maxHostOps.coerceIn(1, 4)

internal fun smbPlaceDataOp(
    outstanding: IntArray,
    availableSlots: IntArray,
    maxConnections: Int,
    hasShare: BooleanArray? = null,
    allowBusyData: Boolean = false,
    preferMultiplex: Boolean = false,
    lastUsedMs: LongArray? = null,
): SmbDataPlacement {
    require(outstanding.size == availableSlots.size)
    require(hasShare == null || hasShare.size == outstanding.size)
    require(lastUsedMs == null || lastUsedMs.size == outstanding.size)
    val cap = maxConnections.coerceAtLeast(1)
    val atCap = outstanding.size >= cap
    var best = -1
    var bestOut = Int.MAX_VALUE
    var bestHasShare = false
    var bestUsed = Long.MIN_VALUE
    for (i in outstanding.indices) {
        if (availableSlots[i] <= 0) continue
        if (!atCap && !allowBusyData && !preferMultiplex && outstanding[i] >= 1) continue
        val share = hasShare?.get(i) == true
        val used = if (preferMultiplex) lastUsedMs?.get(i) ?: 0L else 0L
        val better = best < 0 ||
            (if (preferMultiplex) outstanding[i] > bestOut else outstanding[i] < bestOut) ||
            (
                outstanding[i] == bestOut &&
                    (used > bestUsed || used == bestUsed && share && !bestHasShare)
                )
        if (better) {
            best = i
            bestOut = outstanding[i]
            bestHasShare = share
            bestUsed = used
        }
    }
    if (best >= 0) return SmbDataPlacement.Use(best)
    return if (!atCap && !allowBusyData) SmbDataPlacement.Grow else SmbDataPlacement.Wait
}

/**
 * Simulate [opCount] overlapping data ops using the configured placement policy.
 * Returns outstanding counts per session (stable open order).
 */
internal fun smbSpreadDataOps(opCount: Int, maxConnections: Int, opsPerSession: Int, preferMultiplex: Boolean = false): List<Int> {
    val outstanding = ArrayList<Int>()
    val available = ArrayList<Int>()
    repeat(opCount) {
        when (
            val place = smbPlaceDataOp(
                outstanding.toIntArray(),
                available.toIntArray(),
                maxConnections,
                preferMultiplex = preferMultiplex,
            )
        ) {
            is SmbDataPlacement.Use -> {
                outstanding[place.index]++
                available[place.index]--
            }
            SmbDataPlacement.Grow -> {
                outstanding.add(1)
                available.add(opsPerSession.coerceAtLeast(1) - 1)
            }
            SmbDataPlacement.Wait -> error("data pool full with no multiplex slot")
        }
    }
    return outstanding
}

/** Idle cleanup is independent of keep-alive pings and never retires an active handle. */
internal fun smbShouldReleaseIdleData(
    reservedForList: Boolean,
    outstanding: Int,
    idleMs: Long,
    liveDataCount: Int,
    minWarmData: Int,
    idleReleaseMs: Long,
): Boolean = !reservedForList && outstanding == 0 && idleMs >= idleReleaseMs && liveDataCount > minWarmData

/** Data TCP counts toward [SmbGateway.maxConnectionsPerHost] only while the socket is live. */
internal fun smbCountsTowardDataCap(
    retired: Boolean,
    reservedForList: Boolean,
    connected: Boolean,
): Boolean = !retired && !reservedForList && connected

/**
 * Toolbar / folder-resume "connected" follows live TCPs, not map occupancy.
 * After a background abort the sockets can sit in the pool with transport down;
 * leaving the flag true makes [SmbBrowserScreen] skip listing and the reconnect probe.
 */
internal fun smbUiHostConnected(liveSessionCount: Int): Boolean = liveSessionCount > 0

/**
 * First reconnect probe after resume is immediate; later attempts wait [gapMs].
 * A connect-guard cooldown longer than [gapMs] wins, so the probe does not dial
 * again (and does not send another mDNS query) while the host is backing off.
 */
internal fun smbReconnectProbeDelayMs(
    attemptIndex: Int,
    gapMs: Long,
    cooldownRemainingMs: Long = 0L,
): Long {
    val gap = if (attemptIndex <= 0) 0L else gapMs
    return maxOf(gap, cooldownRemainingMs.coerceAtLeast(0L))
}

/**
 * Wi-Fi / VPN identity change. Browse pools used to be the only work considered, so an
 * HTTP external player (sticky-only) kept a half-open TCP and never reconnected.
 * Debounce skips a second drop so lost→up within 1s does not kill the reconnect;
 * circuits still clear so [ensureHostNotCoolingDown] cannot block the new path.
 */
internal data class SmbNetworkPathPlan(
    val clearCircuits: Boolean,
    val dropSticky: Boolean,
    val dropBrowse: Boolean,
)

internal fun planSmbNetworkPathChange(
    debounced: Boolean,
    hasBrowseWork: Boolean,
    hasStickyWork: Boolean,
): SmbNetworkPathPlan {
    if (debounced) {
        return SmbNetworkPathPlan(clearCircuits = true, dropSticky = false, dropBrowse = false)
    }
    return SmbNetworkPathPlan(
        clearCircuits = true,
        dropSticky = hasStickyWork,
        dropBrowse = hasBrowseWork,
    )
}

/**
 * smbj [com.hierynomus.smbj.share.Share] throws [com.hierynomus.smbj.common.SMBRuntimeException]
 * with `getClass().getSimpleName() + " has already been closed"` when a cached tree was
 * closed but left in the pool map. Release builds R8-rename DiskShare (e.g. `Rk1`), so
 * do **not** require the literal "DiskShare" / "Share" in the text.
 *
 * [com.hierynomus.smbj.share.File] uses "File has already been closed" — that is a
 * handle abort, not pooled session death ([isFileHandleAbortError]).
 */
private fun isShareClosedError(t: Throwable): Boolean {
    fun chain(start: Throwable?): Boolean {
        var cur: Throwable? = start
        while (cur != null) {
            val msg = cur.message.orEmpty()
            if (msg.contains("has already been closed", ignoreCase = true) &&
                !msg.contains("file has already been closed", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
    if (chain(t)) return true
    return t.suppressed.any(::chain)
}

/**
 * Cancel-close of an smbj [com.hierynomus.smbj.share.File] — not pooled session death.
 * [java.net.SocketTimeoutException] extends [InterruptedIOException] and is real transport loss.
 *
 * Hop / [KeepOpenSmbFileSource.close] closes the file under in-flight READ_PIPELINE
 * workers; the server then returns [NtStatus.STATUS_FILE_CLOSED] (0xc0000128).
 */
private fun isFileHandleAbortError(t: Throwable): Boolean {
    fun chain(start: Throwable?): Boolean {
        var cur: Throwable? = start
        while (cur != null) {
            if (cur is java.io.InterruptedIOException && cur !is java.net.SocketTimeoutException) {
                return true
            }
            if (cur is SMBApiException) {
                if (cur.status == NtStatus.STATUS_FILE_CLOSED) return true
                val code = runCatching { cur.statusCode }.getOrNull()
                if (code != null && code and 0xFFFFFFFFL == 0xC0000128L) return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("file has already been closed", ignoreCase = true) ||
                msg.contains("STATUS_FILE_CLOSED", ignoreCase = true) ||
                msg.contains("0xc0000128", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }
    if (chain(t)) return true
    return t.suppressed.any(::chain)
}

/** Share death **or** file-id abort — quiet for archive reads; do not retry. */
internal fun isSmbExpectedCloseError(t: Throwable): Boolean = isShareClosedError(t) || isFileHandleAbortError(t)

/**
 * This open lost both sticky slots to newer plays on other shares.
 * Reconnecting would drop one of those shares.
 */
internal class SmbStickyMovedException : IOException(
    "SMB sticky session belongs to a newer share",
)

/** True only for pooled DiskShare/session death (kill TCP). File-id abort is not this. */
internal fun isSmbShareSessionDeath(t: Throwable): Boolean = isShareClosedError(t)

/**
 * A failed TCP connect, or a lookup that produced no usable address.
 * Wrong-password and mid-transfer SMB errors are not this.
 */
private fun isNameLookupFailure(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
        when (cur) {
            is java.net.ConnectException,
            is java.net.UnknownHostException,
            is java.net.NoRouteToHostException,
            is java.net.SocketTimeoutException,
            is java.nio.channels.UnresolvedAddressException,
            -> return true
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("SMB connect timed out", ignoreCase = true) ||
            msg.contains("SMB connect failed", ignoreCase = true) ||
            msg.contains("SMB connect cancelled", ignoreCase = true) ||
            msg.contains("failed to connect", ignoreCase = true) ||
            msg.contains("Network is unreachable", ignoreCase = true) ||
            msg.contains("No route to host", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

private fun noteConnectFailure(host: String, error: Throwable) {
    if (error is CancellationException) return
    if (!isNameLookupFailure(error) && !isNetworkUnreachable(error)) return
    // One host's dead path must not bump the global mDNS generation. That
    // cancelled every other in-flight dial and made each of them query again.
    SmbMdns.forgetLookup(host)
}

/** Connect/lookup/capacity failures arm host backoff. A file-access error does not. */
internal fun isSmbTransientConnectFailure(error: Throwable): Boolean = isHostCapacityError(error) ||
    isTransportError(error) ||
    isNetworkUnreachable(error) ||
    isNameLookupFailure(error)

/**
 * Transient peer TCP reset during connect/negotiate/auth (e.g. server or L3 VPN reset
 * right after a prior RST-closed session such as RPC share-enum). Worth one immediate retry
 * before arming host backoff.
 */
internal fun isPeerResetError(t: Throwable): Boolean {
    if (isSmbAuthenticationFailure(t) || t is SmbConnectSuppressedException || isNetworkUnreachable(t)) {
        return false
    }
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is java.io.EOFException) return true
        val msg = cur.message.orEmpty()
        if (msg.contains("Connection reset", ignoreCase = true) ||
            msg.contains("ECONNRESET", ignoreCase = true) ||
            msg.contains("Broken pipe", ignoreCase = true) ||
            msg.contains("Connection closed by server", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

private fun isTransportError(t: Throwable): Boolean {
    if (isShareClosedError(t)) return true
    var cur: Throwable? = t
    while (cur != null) {
        when (cur) {
            is java.net.SocketException,
            is java.net.SocketTimeoutException,
            is java.net.ConnectException,
            is java.nio.channels.UnresolvedAddressException,
            is java.net.UnknownHostException,
            is java.net.NoRouteToHostException,
            is java.io.EOFException,
            is java.io.InterruptedIOException,
            is com.hierynomus.protocol.transport.TransportException,
            -> return true
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("Broken pipe", ignoreCase = true) ||
            msg.contains("Connection reset", ignoreCase = true) ||
            msg.contains("Connection closed", ignoreCase = true) ||
            msg.contains("Connection aborted", ignoreCase = true) ||
            msg.contains("Software caused connection abort", ignoreCase = true) ||
            msg.contains("ETIMEDOUT", ignoreCase = true) ||
            msg.contains("ECONNRESET", ignoreCase = true) ||
            msg.contains("ENETUNREACH", ignoreCase = true) ||
            msg.contains("EHOSTUNREACH", ignoreCase = true) ||
            msg.contains("Network is unreachable", ignoreCase = true) ||
            msg.contains("SMB connect timed out", ignoreCase = true) ||
            msg.contains("SMB connect failed", ignoreCase = true) ||
            msg.contains("SMB connect cancelled", ignoreCase = true) ||
            msg.contains("transport is disconnected", ignoreCase = true) ||
            msg.contains("Transport is closed", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

/**
 * True path loss / cannot establish a new session — not a mid-transfer stall.
 * SocketTimeoutException during an open transfer is [isTransportError] only
 * (retire that session, retry) and must **not** trip the host circuit alone.
 */
private fun isNetworkUnreachable(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
        when (cur) {
            is java.net.ConnectException,
            is java.net.UnknownHostException,
            is java.net.NoRouteToHostException,
            is java.nio.channels.UnresolvedAddressException,
            is java.util.concurrent.TimeoutException,
            -> return true
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("Network is unreachable", ignoreCase = true) ||
            msg.contains("No route to host", ignoreCase = true) ||
            msg.contains("ENETUNREACH", ignoreCase = true) ||
            msg.contains("EHOSTUNREACH", ignoreCase = true) ||
            msg.contains("ECONNREFUSED", ignoreCase = true) ||
            msg.contains("failed to connect", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

private fun isHostCapacityError(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is SMBApiException) {
            val statusName = cur.status.name
            if (statusName.contains("REQUEST_NOT_ACCEPTED") ||
                statusName.contains("TOO_MANY_SESSIONS") ||
                statusName.contains("INSUFF_SERVER_RESOURCES")
            ) {
                return true
            }
            val code = runCatching { cur.status.value }.getOrNull()
            if (code != null && code and 0xFFFFFFFFL == 0xC00000D0L) return true
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("STATUS_REQUEST_NOT_ACCEPTED", ignoreCase = true) ||
            msg.contains("0xc00000d0", ignoreCase = true) ||
            msg.contains("too many", ignoreCase = true) ||
            msg.contains("connection limit", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

private fun isSessionRejectError(t: Throwable): Boolean {
    if (isHostCapacityError(t)) return true
    var cur: Throwable? = t
    while (cur != null) {
        if (cur is SMBApiException) {
            val statusName = cur.status.name
            if (statusName.contains("NETWORK_SESSION_EXPIRED") ||
                statusName.contains("USER_SESSION_DELETED") ||
                statusName.contains("CONNECTION_DISCONNECTED") ||
                statusName.contains("CONNECTION_RESET") ||
                statusName.contains("LOGON_FAILURE") ||
                statusName.contains("PASSWORD_EXPIRED")
            ) {
                return true
            }
        }
        val msg = cur.message.orEmpty()
        if (msg.contains("Authentication failed", ignoreCase = true) ||
            msg.contains("STATUS_NETWORK_SESSION_EXPIRED", ignoreCase = true) ||
            msg.contains("STATUS_USER_SESSION_DELETED", ignoreCase = true)
        ) {
            return true
        }
        cur = cur.cause
    }
    return false
}

private fun isIgnorableListError(e: SMBApiException): Boolean {
    val status = e.status
    return status == NtStatus.STATUS_ACCESS_DENIED ||
        status == NtStatus.STATUS_PRIVILEGE_NOT_HELD ||
        status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ||
        status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ||
        status == NtStatus.STATUS_OBJECT_NAME_INVALID
}

private fun SMBClient.connectSmb(host: String, port: Int): Connection {
    SmbDualStack.prefetch(host)
    return connect(host, port)
}

/**
 * Standard socket options + bounded connect for smbj DirectTcp.
 * `SO_RCVBUF`/`SO_SNDBUF` sized for gigabit × Wi-Fi RTT (see [SO_RCVBUF]).
 *
 * Dual stack: IPv4 and IPv6 are dialed together. A dead family does not block the other.
 * With mDNS on, a late multicast address is dialed as soon as it arrives.
 *
 * TrafficStats: StrictMode [UntaggedSocketViolation] fires at native socket *create*,
 * so [TrafficStats.setThreadStatsTag] must run **before** [SocketFactory.createSocket].
 */
internal object KeepAliveSocketFactory : SocketFactory() {
    /** Distinct app traffic tag for SMB (see TrafficStats.setThreadStatsTag). */
    const val SMB_TRAFFIC_TAG = 0x534D42 // "SMB"

    /** Gigabit × 10–20 ms Wi-Fi BDP. Android defaults are often 128–512 KiB. */
    const val SO_RCVBUF = 2 * 1024 * 1024
    const val SO_SNDBUF = 512 * 1024

    private const val CONNECT_TIMEOUT_MS = 8_000

    private val defaultFactory: SocketFactory = getDefault()

    private fun withSmbTrafficTag(create: () -> Socket): Socket {
        val previous = TrafficStats.getThreadStatsTag()
        TrafficStats.setThreadStatsTag(SMB_TRAFFIC_TAG)
        return try {
            create()
        } finally {
            if (previous == -1) {
                TrafficStats.clearThreadStatsTag()
            } else {
                TrafficStats.setThreadStatsTag(previous)
            }
        }
    }

    private fun Socket.configure(): Socket = apply {
        runCatching { TrafficStats.tagSocket(this) }
        keepAlive = true
        tcpNoDelay = true
        runCatching { setSoLinger(true, 0) }
        runCatching { receiveBufferSize = SO_RCVBUF }
        runCatching { sendBufferSize = SO_SNDBUF }
    }

    private fun connectDualStack(host: String, port: Int): Socket {
        LocalNetworkPermission.requireGranted()
        return SmbDualStack.open(host, port, CONNECT_TIMEOUT_MS) {
            defaultFactory.createSocket().configure()
        }
    }

    override fun createSocket(): Socket = withSmbTrafficTag {
        defaultFactory.createSocket().configure()
    }

    override fun createSocket(host: String, port: Int): Socket = withSmbTrafficTag {
        connectDualStack(host, port)
    }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = withSmbTrafficTag {
        LocalNetworkPermission.requireGranted()
        SmbDualStack.open(host, port, CONNECT_TIMEOUT_MS) {
            defaultFactory.createSocket().configure().apply {
                bind(InetSocketAddress(localHost, localPort))
            }
        }
    }

    override fun createSocket(host: InetAddress, port: Int): Socket = withSmbTrafficTag {
        LocalNetworkPermission.requireGranted()
        val socket = defaultFactory.createSocket()
        socket.configure()
        socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        socket
    }

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket = withSmbTrafficTag {
        LocalNetworkPermission.requireGranted()
        val socket = defaultFactory.createSocket()
        socket.configure()
        socket.bind(InetSocketAddress(localAddress, localPort))
        socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
        socket
    }
}
