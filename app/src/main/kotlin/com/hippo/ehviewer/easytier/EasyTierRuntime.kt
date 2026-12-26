package com.hippo.ehviewer.easytier

import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import com.easytier.jni.EasyTierJNI
import com.easytier.jni.EasyTierManager
import com.easytier.jni.EasyTierVpnService
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.webdav.WebDavClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import logcat.LogPriority

/**
 * Process-scoped EasyTier controller. Survives Activity recreation so the tunnel
 * stays up while browsing SMB galleries.
 */
object EasyTierRuntime {
    const val INSTANCE_NAME = "Default"

    data class State(
        val supported: Boolean = isArm64Device(),
        val running: Boolean = false,
        /** True after start() succeeded; may briefly lack status JSON while connecting. */
        val connectingOrRunning: Boolean = false,
        val statusJson: String? = null,
        val lastError: String? = null,
        val config: EasyTierConfigUiState = EasyTierConfigUiState(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var store: EasyTierConfigStore? = null

    @Volatile
    private var manager: EasyTierManager? = null

    private var appForeground = false
    private var screenInteractive = false

    private fun isInteractive() = appForeground && screenInteractive

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        store = EasyTierConfigStore(app)
        screenInteractive = app.getSystemService(PowerManager::class.java)?.isInteractive != false
        EasyTierVpnService.onVpnLostListener = ::onSystemVpnLost
        _state.update {
            it.copy(
                supported = isArm64Device(),
                config = store!!.loadUiState(),
            )
        }
    }

    fun onAppForegroundChanged(foreground: Boolean) {
        val wasInteractive = isInteractive()
        appForeground = foreground
        updateMonitoring(wasInteractive)
    }

    fun onScreenPowerChanged(interactive: Boolean) {
        val wasInteractive = isInteractive()
        screenInteractive = interactive
        updateMonitoring(wasInteractive)
    }

    private fun updateMonitoring(wasInteractive: Boolean) {
        val interactive = isInteractive()
        if (wasInteractive != interactive) manager?.scheduleMonitor(immediate = interactive)
    }

    fun loadConfig(): EasyTierConfigUiState {
        val s = store ?: return EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.defaultToml())
        val config = s.loadUiState()
        _state.update { it.copy(config = config) }
        return config
    }

    fun saveConfig(config: EasyTierConfigUiState) {
        val s = store ?: return
        s.saveUiState(config)
        _state.update { it.copy(config = config) }
        val wasRunning = manager?.running == true
        rebuildManager()
        if (wasRunning) {
            // Config change while running stops the instance; user must start again.
            notifyPathChanged("easytier-config-reinit")
            _state.update {
                it.copy(
                    running = false,
                    connectingOrRunning = false,
                    statusJson = null,
                    lastError = null,
                )
            }
        }
    }

    /**
     * Start EasyTier after VPN permission has been granted if required.
     * Must not run [System.loadLibrary] on the main thread (StrictMode disk read).
     * @return true if native start succeeded
     */
    fun start(): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return nativeIo.submit<Boolean> { startOnWorker() }.get()
        }
        return startOnWorker()
    }

    private val startLock = Any()

    private fun startOnWorker(): Boolean = synchronized(startLock) {
        if (manager?.running == true) return true
        val ctx = appContext
        if (ctx == null) {
            _state.update { it.copy(lastError = "not initialized") }
            return false
        }
        if (!isArm64Device()) {
            _state.update { it.copy(lastError = "arm64 required", supported = false) }
            return false
        }
        if (!EasyTierJNI.ensureLoaded()) {
            val err = EasyTierJNI.libraryLoadError() ?: "native load failed"
            _state.update { it.copy(lastError = err) }
            logcat(TAG, LogPriority.ERROR) { err }
            return false
        }
        rebuildManager()
        val m = manager ?: return false
        val ok = m.start()
        if (manager !== m) return false
        if (ok) {
            // Virtual routes / TUN just came up — drop half-open SMB sockets on the old path.
            notifyPathChanged("easytier-start")
            publishStatus(m, clearError = true)
        } else {
            val err = EasyTierJNI.getLastError() ?: "start failed"
            _state.update {
                it.copy(
                    connectingOrRunning = false,
                    running = false,
                    lastError = err,
                )
            }
        }
        return ok
    }

    fun stop() {
        manager?.stop(closeVpnService = true)
        manager = null
        notifyPathChanged("easytier-stop")
        _state.update {
            it.copy(
                running = false,
                connectingOrRunning = false,
                statusJson = null,
                lastError = null,
            )
        }
    }

    /**
     * Android revoked the VPN or destroyed the active service without a stop request.
     * TUN is already gone; stop native EasyTier and mark UI stopped.
     */
    private fun onSystemVpnLost() {
        val apply = Runnable {
            if (manager?.config?.proxyMode == true) return@Runnable
            val wasActive = _state.value.connectingOrRunning || _state.value.running
            if (!wasActive && manager == null) return@Runnable
            logcat(TAG, LogPriority.WARN) { "VPN service lost — stopping EasyTier" }
            manager?.stop(closeVpnService = false)
            manager = null
            notifyPathChanged("easytier-vpn-lost")
            _state.update {
                it.copy(
                    running = false,
                    connectingOrRunning = false,
                    statusJson = null,
                    lastError = "vpn_disconnected",
                )
            }
        }
        if (android.os.Looper.myLooper() == mainHandler.looper) {
            apply.run()
        } else {
            mainHandler.post(apply)
        }
    }

    fun refreshStatus() {
        manager?.scheduleMonitor(immediate = true)
    }

    private fun publishStatus(source: EasyTierManager, clearError: Boolean = false) {
        _state.update {
            if (manager !== source || !source.running) return@update it
            val json = source.latestNetworkInfoJson
            it.copy(
                statusJson = json,
                running = !json.isNullOrEmpty(),
                connectingOrRunning = true,
                lastError = if (clearError) null else it.lastError,
            )
        }
    }

    private fun rebuildManager() {
        val ctx = appContext ?: return
        val s = store ?: EasyTierConfigStore(ctx).also { store = it }
        manager?.stop(closeVpnService = true)
        manager = EasyTierManager(ctx, INSTANCE_NAME, s.loadToml(), s.loadUiState(), ::isInteractive) { publishStatus(it) }
    }

    /**
     * Drop pooled WebDAV and SMB sessions when the EasyTier path appears/disappears.
     * Complements [com.hippo.ehviewer.EhApplication] VPN ConnectivityManager callbacks
     * (covers app-only TUN timing and explicit start/stop/revoke).
     */
    private fun notifyPathChanged(reason: String) {
        WebDavClient.onMediaRouteChanged()
        WebDavClient.resetClient()
        WebDavClient.resetStickyClient()
        runCatching { SmbGateway.onNetworkPathChanged(reason) }
            .onFailure { logcat(TAG, LogPriority.WARN) { "SMB path notify failed: ${it.message}" } }
    }

    fun isArm64Device(): Boolean = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    private const val TAG = "EasyTierRuntime"
    private val nativeIo = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "easytier-io").apply { isDaemon = true }
    }
}
