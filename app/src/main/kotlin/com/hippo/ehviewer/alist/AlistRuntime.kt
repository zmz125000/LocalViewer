package com.hippo.ehviewer.alist

import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import splitties.init.appCtx

/**
 * Lifecycle manager for the embedded AList v3 server.
 *
 * Starts lazily when the user opens AList management or accesses an AList-backed
 * cloud source, or automatically at app launch if AList was previously configured.
 */
object AlistRuntime {
    const val LOOPBACK_HOST = "127.0.0.1"
    const val DEFAULT_PORT = 15244
    const val ADMIN_USER = "admin"

    private val mutex = Mutex()

    private val _state = MutableStateFlow<AlistServerState>(
        if (AlistJni.isAvailable) AlistServerState.Stopped else AlistServerState.Unavailable,
    )
    val state: StateFlow<AlistServerState> = _state.asStateFlow()

    private val _storages = MutableStateFlow<List<AlistStorage>>(emptyList())
    val storages: StateFlow<List<AlistStorage>> = _storages.asStateFlow()

    private val _drivers = MutableStateFlow<Map<String, AlistDriverInfo>>(emptyMap())
    val drivers: StateFlow<Map<String, AlistDriverInfo>> = _drivers.asStateFlow()

    val dataDir: File
        get() = File(appCtx.filesDir, "alist")

    fun hasExistingData(): Boolean = File(dataDir, "data.db").exists()

    fun currentPortOrNull(): Int? = (_state.value as? AlistServerState.Running)?.port

    suspend fun autoStartIfNeeded() {
        if (!AlistJni.isAvailable) return
        if (!hasExistingData() && !AlistWebDavBridge.hasManagedSources()) return
        ensureStarted().onFailure {
            logcat("AlistRuntime") { "Auto-start failed: ${it.message}" }
        }
    }

    suspend fun ensureStarted(): Result<Int> = mutex.withLock {
        if (!AlistJni.isAvailable) {
            _state.value = AlistServerState.Unavailable
            return Result.failure(IOException("Embedded AList native library is not bundled for this ABI"))
        }

        val current = _state.value
        if (current is AlistServerState.Running && AlistJni.isRunning()) {
            val port = AlistJni.getPort()
            if (port > 0 && AlistApiClient.ping(port)) {
                return Result.success(port)
            }
        }

        _state.value = AlistServerState.Starting
        return withIOContext {
            runCatching {
                val dir = dataDir
                dir.mkdirs()
                val password = AlistPasswordStore.getOrCreateAdminPassword()
                val err = AlistJni.start(dir.absolutePath, LOOPBACK_HOST, DEFAULT_PORT, password)
                if (err.isNotEmpty()) {
                    throw IOException(err)
                }

                val port = AlistJni.getPort()
                if (port <= 0) {
                    throw IOException("AList started without a valid port")
                }

                // Wait until HTTP router responds to /ping.
                var ready = false
                repeat(40) {
                    if (AlistApiClient.ping(port)) {
                        ready = true
                        return@repeat
                    }
                    delay(150)
                }
                if (!ready) {
                    throw IOException("AList server did not respond on 127.0.0.1:$port")
                }

                val version = runCatching { AlistJni.getVersion() }.getOrDefault("3.x")
                _state.value = AlistServerState.Running(port = port, version = version)

                // Sync storages to WebDAV bridge best-effort.
                refreshStoragesInternal(port)
                port
            }.onFailure { t ->
                logcat(t)
                _state.value = AlistServerState.Error(t.message ?: "Failed to start AList")
            }
        }
    }

    suspend fun stop(): Result<Unit> = mutex.withLock {
        if (!AlistJni.isAvailable) return Result.success(Unit)
        return withIOContext {
            runCatching {
                val err = AlistJni.stop()
                AlistApiClient.invalidateToken()
                _state.value = AlistServerState.Stopped
                if (err.isNotEmpty()) {
                    throw IOException(err)
                }
            }.onFailure { t ->
                logcat(t)
                _state.value = AlistServerState.Error(t.message ?: "Failed to stop AList")
            }
        }
    }

    suspend fun refreshStorages(): Result<List<AlistStorage>> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return refreshStoragesInternal(port)
    }

    suspend fun loadDrivers(forceRefresh: Boolean = false): Result<Map<String, AlistDriverInfo>> {
        val cached = _drivers.value
        if (!forceRefresh && cached.isNotEmpty()) {
            return Result.success(cached)
        }
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return AlistApiClient.listDrivers(port).onSuccess { map ->
            _drivers.value = map.toSortedMap(String.CASE_INSENSITIVE_ORDER)
        }
    }

    suspend fun createStorage(storage: AlistStorage): Result<Long> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return AlistApiClient.createStorage(port, storage).onSuccess {
            refreshStoragesInternal(port)
        }
    }

    suspend fun updateStorage(storage: AlistStorage): Result<Unit> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return AlistApiClient.updateStorage(port, storage).onSuccess {
            refreshStoragesInternal(port)
        }
    }

    suspend fun deleteStorage(id: Long): Result<Unit> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return AlistApiClient.deleteStorage(port, id).onSuccess {
            refreshStoragesInternal(port)
        }
    }

    suspend fun setStorageEnabled(id: Long, enabled: Boolean): Result<Unit> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        val result = if (enabled) {
            AlistApiClient.enableStorage(port, id)
        } else {
            AlistApiClient.disableStorage(port, id)
        }
        return result.onSuccess {
            refreshStoragesInternal(port)
        }
    }

    suspend fun reloadStorages(): Result<Unit> {
        val port = ensureStarted().getOrElse { return Result.failure(it) }
        return AlistApiClient.reloadStorages(port).onSuccess {
            delay(400)
            refreshStoragesInternal(port)
        }
    }

    private suspend fun refreshStoragesInternal(port: Int): Result<List<AlistStorage>> = AlistApiClient.listStorages(port).onSuccess { list ->
        val sorted = list.sortedWith(compareBy<AlistStorage> { it.order }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.mountPath })
        _storages.value = sorted
        runCatching {
            AlistWebDavBridge.syncStorages(port, sorted)
        }.onFailure { logcat(it) }
    }
}
