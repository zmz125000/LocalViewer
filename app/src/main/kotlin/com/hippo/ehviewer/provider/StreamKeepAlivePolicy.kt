package com.hippo.ehviewer.provider

import android.content.Context
import android.os.Process
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.MediaStoreWatch
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.ui.main.HttpShare
import com.hippo.ehviewer.webdav.WebDavClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import splitties.init.appCtx

/**
 * Slim foreground service for external Fuse **and** loopback HTTP.
 *
 * FGS is process rank only: HTTP listener + session/token map stay in RAM. No wake lock,
 * no idle-ping, no sticky TCP while idle. Resume is a new Range / URI open — HTTP or
 * streamdoc starts SMB then.
 *
 * **Playing** (proxy FD or HTTP body): keep the process so the connection can work.
 * **Idle grants:** keep FGS so loopback + session survive freeze.
 * **Screen off:** drop sticky unless something is playing (background playback);
 * always drop **browse** SMB/WebDAV pools so keep-alive does not chatter through
 * VPN/EasyTier while the display is off.
 *
 * Limited (default): idle grants age out after 20 minutes, then FGS stops.
 * Unlimited (Advanced): grants stay; FGS stays until Recents swipe.
 * Folder tasks hold the same FGS only when Advanced "Keep tasks running in background" is on.
 *
 * **Recents swipe:** [shutdownAndKillProcess] — user kill means die.
 */
object StreamKeepAlivePolicy {
    /** Idle token / HTTP session age when limited. */
    const val LIMITED_TOKEN_MAX_AGE_MS = 20L * 60L * 1000L

    /** Brief pause so session replace does not flicker the notification. */
    const val FGS_STOP_GRACE_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val reconcileLock = Any()
    private var stopJob: Job? = null

    /** Unfinished folder batch. The setting decides whether this holds the FGS. */
    private var taskWantsFgs = false

    @Volatile private var uploadWantsFgs = false

    @Volatile private var unlimited = Settings.streamKeepAliveUnlimited.defaultValue

    @Volatile private var browseTaskForegroundService = Settings.browseTaskForegroundService.defaultValue

    /** Load saved values before playback. Media3 can interrupt its loader during close. */
    fun initialize() {
        unlimited = Settings.streamKeepAliveUnlimited.value
        browseTaskForegroundService = Settings.browseTaskForegroundService.value
    }

    fun taskHoldsFgs(): Boolean = uploadWantsFgs || (browseTaskForegroundService && taskWantsFgs)

    fun setUploadActive(active: Boolean) {
        uploadWantsFgs = active
        runCatching { reconcileFgs() }
    }

    /**
     * Idle grant lifetime. Null = never age out (unlimited).
     * Callers must skip age-prune when this is null.
     */
    fun tokenMaxAgeMs(): Long? = if (unlimited) null else LIMITED_TOKEN_MAX_AGE_MS

    fun isPlaying(): Boolean = StreamDocumentRegistry.networkOpenCount() > 0 ||
        ExternalHttpStreamServer.networkActivityCount() > 0

    fun hasIdleGrant(): Boolean = StreamDocumentRegistry.networkTokenCount() > 0 ||
        ExternalHttpStreamServer.networkSessionCount() > 0 ||
        ExternalHttpStreamServer.shareSessionCount() > 0

    fun shouldHoldFgs(): Boolean = isPlaying() || hasIdleGrant() || taskHoldsFgs()

    fun onUnlimitedChanged(enabled: Boolean) {
        unlimited = enabled
        StreamDocumentRegistry.pruneStale()
        ExternalHttpStreamServer.pruneStale()
        reconcileFgs(appCtx)
    }

    /** Folder batch started, finished, or the Advanced toggle changed. */
    fun setBrowseTaskActive(active: Boolean) {
        synchronized(reconcileLock) {
            if (taskWantsFgs == active) return
            taskWantsFgs = active
        }
        runCatching { reconcileFgs() }
    }

    fun onBrowseTaskSettingChanged(enabled: Boolean) {
        browseTaskForegroundService = enabled
        runCatching { reconcileFgs() }
    }

    /** Start FGS while a grant or transfer exists; stop shortly after the last one is gone. */
    fun reconcileFgs(context: Context = appCtx) {
        val app = context.applicationContext
        synchronized(reconcileLock) {
            if (shouldHoldFgs()) {
                stopJob?.cancel()
                stopJob = null
                StreamKeepAliveService.start(app)
            } else {
                stopJob?.cancel()
                stopJob = scope.launch {
                    delay(FGS_STOP_GRACE_MS)
                    synchronized(reconcileLock) {
                        if (!shouldHoldFgs()) {
                            StreamKeepAliveService.stop(app)
                            stopJob = null
                        }
                    }
                }
            }
        }
    }

    /**
     * One-line dump of stream keep-alive / SMB sticky residual work.
     * Use on screen-off and before process kill to see what is still alive.
     */
    fun runtimeSnapshot(): String {
        val stickyInUse = SmbGateway.httpStickyPoolSize() - SmbGateway.httpStickyPoolAvailable()
        return buildString {
            append("unlimited=").append(unlimited)
            append(" taskFgs=").append(taskHoldsFgs())
            append(" fgs=").append(StreamKeepAliveService.isRunning())
            append(" playing=").append(isPlaying())
            append(" streamdocFds=").append(StreamDocumentRegistry.networkOpenCount())
            append(" streamdocTokens=").append(StreamDocumentRegistry.networkTokenCount())
            append(" httpTransfers=").append(ExternalHttpStreamServer.networkActivityCount())
            append(" httpSessions=").append(ExternalHttpStreamServer.sessionCount())
            append(" lanShares=").append(ExternalHttpStreamServer.shareSessionCount())
            append(" httpWarm=").append(ExternalHttpStreamServer.warmBodyCount())
            append(" httpLiveSess=").append(ExternalHttpStreamServer.liveSocketCount())
            append(" smbStickyTcp=").append(SmbGateway.stickyConnectionCount())
            append(" smbHttpPool=").append(stickyInUse).append('/').append(SmbGateway.httpStickyPoolSize())
            append(" smbBrowseHosts=").append(SmbGateway.browsePoolHostCount())
        }
    }

    /**
     * Close sticky SMB/WebDAV transports. Live proxy FDs / in-flight HTTP Ranges stay open
     * at the app layer; next read reconnects.
     *
     * Idle HTTP warm video bodies are dropped first so dual-sticky pool permits free
     * immediately — otherwise KeepOpen can sit up to ~45s in idle-ping on a dead
     * DiskShare after [SmbGateway.dropStickySessions] and log "already been closed".
     */
    fun dropStickyNetwork(reason: String) {
        logcat("StreamKeepAlive") { "drop sticky network ($reason)" }
        runCatching { ExternalHttpStreamServer.relieveSmbPoolPressure() }
        runCatching { SmbGateway.dropStickySessions(reason) }
        runCatching { WebDavClient.resetStickyClient() }
    }

    fun onScreenOff() {
        logcat("StreamKeepAlive") { "screen_off before: ${runtimeSnapshot()}" }
        if (isPlaying() || taskHoldsFgs() || com.hippo.ehviewer.ui.music.MusicPlaybackService.networkPlayback) {
            // Background playback or a folder task: leave the live SMB/WebDAV handle alone.
            logcat("StreamKeepAlive") { "screen_off: transfer — sticky kept" }
        } else {
            dropStickyNetwork("screen_off")
        }
        // Browse keep-alive is for interactive listing/reader only. Drop it on screen-off
        // even while playing so idle host pools do not ping through EasyTier/VPN.
        // A folder task still reads through those pools, so leave them until it finishes.
        if (!taskHoldsFgs()) {
            runCatching { SmbGateway.dropBrowseSessions("screen_off") }
            runCatching { WebDavClient.dropBrowseClient("screen_off") }
        }
        logcat("StreamKeepAlive") { "screen_off after: ${runtimeSnapshot()}" }
    }

    fun onScreenOn(context: Context) {
        logcat("StreamKeepAlive") { "screen_on: ${runtimeSnapshot()}" }
        if (shouldHoldFgs()) StreamKeepAliveService.start(context)
    }

    private val processExiting = AtomicBoolean(false)

    /**
     * User tapped **Stop streaming** on the FGS notification. Close loopback HTTP playback,
     * LAN shares, streamdoc grants, and sticky stream backends. Keep the process and
     * HTTP worker pool so a later open/share can listen again.
     */
    fun stopStreaming(reason: String = "notification") {
        logcat("StreamKeepAlive") { "stopStreaming ($reason) ${runtimeSnapshot()}" }
        runCatching { HttpShare.stopAll() }
        runCatching { ExternalHttpStreamServer.stopStreaming(reason) }
        runCatching { StreamDocumentRegistry.clearAll(reason) }
        runCatching { dropStickyNetwork(reason) }
        synchronized(reconcileLock) {
            stopJob?.cancel()
            stopJob = null
        }
        if (shouldHoldFgs()) {
            runCatching { StreamKeepAliveService.start(appCtx) }
        } else {
            runCatching { StreamKeepAliveService.stop(appCtx) }
        }
    }

    /**
     * User swiped the app away from Recents. Tear down stream infrastructure and **kill the
     * process** so FGS / loopback HTTP / sticky SMB cannot keep LocalViewer alive in the
     * background after an explicit dismiss.
     */
    fun shutdownAndKillProcess(reason: String) {
        if (!processExiting.compareAndSet(false, true)) return
        logcat("StreamKeepAlive") { "shutdownAndKillProcess ($reason) ${runtimeSnapshot()}" }
        // Drop a leftover MediaStore content job. The next library visit catch-up
        // applies rows missed while the process was dead.
        runCatching { MediaStoreWatch.onTaskRemoved() }
        runCatching { StreamKeepAliveService.stop(appCtx) }
        runCatching { ExternalHttpStreamServer.shutdown(reason) }
        runCatching { StreamDocumentRegistry.clearAll(reason) }
        runCatching { dropStickyNetwork(reason) }
        runCatching { SmbGateway.dropBrowseSessions("recents") }
        runCatching { WebDavClient.resetClient() }
        runCatching { WebDavClient.resetStickyClient() }
        // Hard exit: non-daemon coroutine pools would otherwise keep the process.
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }
}
