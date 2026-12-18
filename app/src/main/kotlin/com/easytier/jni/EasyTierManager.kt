package com.easytier.jni

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.easytier.EasyTierConfigUiState
import com.hippo.ehviewer.easytier.EasyTierProxy
import logcat.LogPriority
import org.json.JSONException
import org.json.JSONObject

class EasyTierManager(
    context: Context,
    private val instanceName: String,
    private val networkConfig: String,
    val config: EasyTierConfigUiState,
    private val isInteractive: () -> Boolean,
    private val onStatusChanged: (EasyTierManager) -> Unit,
) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var isRunning = false

    @Volatile
    var latestNetworkInfoJson: String? = null
        private set

    val running: Boolean
        get() = isRunning

    private val monitorRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            monitorNetworkStatus()
            if (!isRunning) return
            onStatusChanged(this@EasyTierManager)
            handler.postDelayed(this, monitorInterval())
        }
    }

    // Route changes still matter to streams that are active with the screen off.
    private fun monitorInterval() = if (isInteractive()) MONITOR_INTERVAL_MS else BACKGROUND_MONITOR_INTERVAL_MS

    fun scheduleMonitor(immediate: Boolean) {
        val schedule = Runnable {
            handler.removeCallbacks(monitorRunnable)
            if (isRunning) handler.postDelayed(monitorRunnable, if (immediate) 0L else monitorInterval())
        }
        if (Looper.myLooper() == handler.looper) schedule.run() else handler.post(schedule)
    }

    fun start(): Boolean {
        if (isRunning) return true
        if (!EasyTierJNI.ensureLoaded()) {
            logcat(TAG, LogPriority.ERROR) {
                "Native load failed: ${EasyTierJNI.libraryLoadError()}"
            }
            return false
        }
        return try {
            val endpoint = EasyTierProxy.allocate()
            val toml = "socks5_proxy = \"socks5://127.0.0.1:${endpoint.port}\"\n$networkConfig"
            val rc = EasyTierJNI.runNetworkInstance(toml)
            if (rc == 0) {
                EasyTierProxy.start(appContext, endpoint, config.ipv4)
                EasyTierProxy.awaitReady(endpoint)
                isRunning = true
                logcat(TAG) { "EasyTier instance started: $instanceName" }
                scheduleMonitor(immediate = true)
                true
            } else {
                logcat(TAG, LogPriority.ERROR) {
                    "runNetworkInstance failed ($rc): ${EasyTierJNI.getLastError()}"
                }
                false
            }
        } catch (e: Exception) {
            stop()
            logcat(TAG, LogPriority.ERROR) { "start exception: ${e.message}" }
            false
        }
    }

    fun stop() {
        isRunning = false
        handler.removeCallbacks(monitorRunnable)
        latestNetworkInfoJson = null
        EasyTierProxy.stop(appContext)
        if (EasyTierJNI.isLibraryLoaded()) {
            runCatching { EasyTierJNI.stopAllInstances() }
                .onFailure { logcat(TAG, LogPriority.ERROR) { "Stop failed: ${it.message}" } }
        }
    }

    private fun monitorNetworkStatus() {
        try {
            val infosJson = EasyTierJNI.collectNetworkInfos(1)
            latestNetworkInfoJson = infosJson

            if (infosJson.isNullOrEmpty()) return
            var newIpv4: String? = null
            val newProxyCidrs = ArrayList<String>()

            try {
                val root = JSONObject(infosJson)
                val instance = resolveInstanceInfo(root) ?: return
                val myNodeInfo = instance.optJSONObject("my_node_info")
                if (myNodeInfo != null) {
                    val virtualIpv4 = myNodeInfo.optJSONObject("virtual_ipv4")
                    if (virtualIpv4 != null) {
                        val myAddrInt = virtualIpv4.getJSONObject("address").getInt("addr")
                        val myPrefix = virtualIpv4.getInt("network_length")
                        val myIp = ipFromInt(myAddrInt)
                        newIpv4 = "$myIp/$myPrefix"
                    }
                }

                val routes = instance.optJSONArray("routes")
                if (routes != null) {
                    for (i in 0 until routes.length()) {
                        val route = routes.getJSONObject(i)
                        val proxyCidrsArray = route.optJSONArray("proxy_cidrs")
                        if (proxyCidrsArray != null) {
                            for (j in 0 until proxyCidrsArray.length()) {
                                newProxyCidrs.add(proxyCidrsArray.getString(j))
                            }
                        }
                    }
                }
            } catch (e: JSONException) {
                logcat(TAG, LogPriority.ERROR) { "Parse network info failed: ${e.message}" }
                return
            }
            EasyTierProxy.updateRoutes(newIpv4, newProxyCidrs)
        } catch (e: Exception) {
            logcat(TAG, LogPriority.ERROR) { "Monitor error: ${e.message}" }
            latestNetworkInfoJson = null
        }
    }

    private fun resolveInstanceInfo(root: JSONObject): JSONObject? {
        val instances = root.optJSONObject("map") ?: return null
        instances.optJSONObject(instanceName)?.let { return it }
        val keys = instances.keys()
        while (keys.hasNext()) {
            val fallbackName = keys.next()
            val fallback = instances.optJSONObject(fallbackName)
            if (fallback != null) {
                logcat(TAG, LogPriority.WARN) {
                    "Instance '$instanceName' missing; using '$fallbackName'"
                }
                return fallback
            }
        }
        return null
    }

    private fun ipFromInt(addr: Int): String = "${(addr ushr 24) and 0xFF}.${(addr ushr 16) and 0xFF}.${(addr ushr 8) and 0xFF}.${addr and 0xFF}"

    companion object {
        private const val TAG = "EasyTierManager"
        private const val MONITOR_INTERVAL_MS = 3000L
        private const val BACKGROUND_MONITOR_INTERVAL_MS = 30_000L
    }
}
