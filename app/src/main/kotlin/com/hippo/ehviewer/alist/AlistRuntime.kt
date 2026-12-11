package com.hippo.ehviewer.alist

import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import splitties.init.appCtx

/** Lifecycle and mount management for the embedded OpenList server. */
object AlistRuntime {
    const val LOOPBACK_HOST = "127.0.0.1"
    const val ADMIN_USER = "admin"

    private val mutex = Mutex()

    private val _state = MutableStateFlow<AlistServerState>(AlistServerState.Stopped)
    val state: StateFlow<AlistServerState> = _state.asStateFlow()

    private val _storages = MutableStateFlow<List<AlistStorage>>(emptyList())
    val storages: StateFlow<List<AlistStorage>> = _storages.asStateFlow()

    private val _drivers = MutableStateFlow<Map<String, AlistDriverInfo>>(emptyMap())
    val drivers: StateFlow<Map<String, AlistDriverInfo>> = _drivers.asStateFlow()

    private val dataDir: File
        get() = File(appCtx.filesDir, "openlist")

    fun hasExistingData(): Boolean = File(dataDir, "data.db").exists() || File(appCtx.filesDir, "alist/data.db").exists()

    private fun currentPortOrNull(): Int? = (_state.value as? AlistServerState.Running)
        ?.port?.takeIf { it == AlistJni.getPort() }

    suspend fun autoStartIfNeeded() {
        if (!hasExistingData() && !AlistWebDavBridge.hasManagedSources()) return
        ensureStarted().onFailure {
            logcat("AlistRuntime") { "Auto-start failed: ${it.message}" }
        }
    }

    suspend fun ensureStarted(): Result<Int> = withServer { it }

    suspend fun resolveMount(storageId: Long): Pair<Int, String> {
        val port = currentPortOrNull() ?: ensureStarted().getOrThrow()
        val mount = _storages.value.firstOrNull { it.id == storageId && !it.disabled }
            ?: throw IOException("OpenList storage $storageId is unavailable")
        return port to mount.mountPath
    }

    private suspend fun startLocked(): Int {
        currentPortOrNull()?.let { return it }
        if (!AlistJni.isAvailable) {
            _state.value = AlistServerState.Unavailable
            throw IOException("Embedded OpenList native library is not bundled for this ABI")
        }
        _state.value = AlistServerState.Starting
        try {
            AlistApiClient.invalidateToken()
            val password = AlistPasswordStore.getOrCreateAdminPassword()
            val error = AlistJni.start(dataDir.absolutePath, LOOPBACK_HOST, 0, password)
            if (error.isNotEmpty()) throw IOException(error)
            val port = AlistJni.getPort().takeIf { it > 0 } ?: throw IOException("OpenList started without a valid port")
            awaitReady(port)
            refreshStoragesLocked(port)
            _state.value = AlistServerState.Running(port, AlistJni.getVersion())
            return port
        } catch (failure: Exception) {
            AlistJni.stop()
            _state.value = if (failure is CancellationException) {
                AlistServerState.Stopped
            } else {
                AlistServerState.Error(failure.message ?: "Failed to start OpenList")
            }
            throw failure
        }
    }

    suspend fun stop(): Result<Unit> = withIOContext {
        mutex.withLock {
            if (!AlistJni.isAvailable) return@withLock Result.success(Unit)
            _state.value = AlistServerState.Stopped
            AlistApiClient.invalidateToken()
            val error = AlistJni.stop()
            if (error.isEmpty()) {
                Result.success(Unit)
            } else {
                _state.value = AlistServerState.Error(error)
                Result.failure(IOException(error))
            }
        }
    }

    suspend fun refreshStorages(): Result<List<AlistStorage>> = withServer { port -> refreshStoragesLocked(port) }

    suspend fun loadDrivers(forceRefresh: Boolean = false): Result<Map<String, AlistDriverInfo>> = withServer { port ->
        val cached = _drivers.value
        if (!forceRefresh && cached.isNotEmpty()) return@withServer cached
        AlistApiClient.listDrivers(port).getOrThrow().toSortedMap(String.CASE_INSENSITIVE_ORDER).also {
            _drivers.value = it
        }
    }

    suspend fun createStorage(storage: AlistStorage): Result<Long> = changeStorage { AlistApiClient.createStorage(it, storage) }

    suspend fun updateStorage(storage: AlistStorage): Result<Unit> = changeStorage { AlistApiClient.updateStorage(it, storage) }

    suspend fun deleteStorage(id: Long): Result<Unit> = changeStorage { AlistApiClient.deleteStorage(it, id) }

    suspend fun setStorageEnabled(id: Long, enabled: Boolean): Result<Unit> = changeStorage { port ->
        if (enabled) AlistApiClient.enableStorage(port, id) else AlistApiClient.disableStorage(port, id)
    }

    suspend fun reloadStorages(): Result<Unit> = changeStorage { port ->
        AlistApiClient.reloadStorages(port).onSuccess { awaitReady(port) }
    }

    private suspend fun <T> changeStorage(change: suspend (Int) -> Result<T>): Result<T> = withServer { port ->
        val result = change(port)
        // OpenList can persist a source even if its driver fails to initialize.
        refreshStoragesLocked(port)
        result.getOrThrow()
    }

    private suspend fun <T> withServer(block: suspend (Int) -> T): Result<T> = withIOContext {
        mutex.withLock {
            try {
                Result.success(block(startLocked()))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logcat(error)
                Result.failure(error)
            }
        }
    }

    private suspend fun awaitReady(port: Int) {
        val ready = withTimeoutOrNull(30_000) {
            while (!AlistApiClient.ping(port)) delay(150)
            true
        }
        if (ready != true) throw IOException("OpenList did not finish loading its storages")
    }

    private suspend fun refreshStoragesLocked(port: Int): List<AlistStorage> {
        val list = AlistApiClient.listStorages(port).getOrThrow()
        val sorted = list.sortedWith(compareBy<AlistStorage> { it.order }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.mountPath })
        _storages.value = sorted
        AlistWebDavBridge.syncStorages(sorted)
        return sorted
    }
}
