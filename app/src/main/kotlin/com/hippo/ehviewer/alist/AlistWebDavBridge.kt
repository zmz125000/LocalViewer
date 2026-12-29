package com.hippo.ehviewer.alist

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.IOException
import java.net.URI

/** Maps OpenList storage IDs to persistent WebDAV source IDs used by history and favorites. */
object AlistWebDavBridge {
    private const val MANAGED_BASE_URL = "http://127.0.0.1/dav/"

    fun davBaseUrl(port: Int): String = "http://${AlistRuntime.LOOPBACK_HOST}:$port/dav"

    fun isAlistSource(source: WebDavSourceEntity): Boolean = source.alistStorageId != null

    fun setMediaScanning(storageId: Long, enabled: Boolean) {
        val key = storageId.toString()
        val saved = Settings.cloudMediaScanning
        saved.value = if (enabled) saved.value + key else saved.value - key
    }

    suspend fun managedStorageId(source: WebDavSourceEntity): Long? {
        source.alistStorageId?.let { return it }
        if (!hasLegacyEndpoint(source)) return null
        val password = AlistPasswordStore.existingAdminPassword() ?: return null
        if (WebDavPasswordStore.get(source.id) != password) return null
        AlistRuntime.ensureStarted().getOrThrow()
        return WebDavRepository.load(source.id)?.alistStorageId
            ?: throw IOException("OpenList could not identify the existing mount ${source.displayName}")
    }

    suspend fun syncStorages(storages: List<AlistStorage>) {
        val password = AlistPasswordStore.getOrCreateAdminPassword()
        val existing = WebDavRepository.allSources()
        val managed = existing.filter(::isAlistSource).associateBy { it.alistStorageId }
        val legacy = existing.filter { hasLegacyEndpoint(it) && WebDavPasswordStore.get(it.id) == password }
            .groupBy { it.pathPrefix.trim().trim('/') }

        for (storage in storages) {
            val prefix = storage.mountPath.trim().trim('/')
            val displayName = storage.remark.trim().ifBlank { storage.displayLabel }
            // The previous branch did not persist ownership. Adopt a single matching row only
            // if it holds the local instance's random password.
            val source = managed[storage.id] ?: legacy[prefix]?.singleOrNull()
            if (source == null) {
                if (storage.disabled) continue
                WebDavRepository.add(
                    displayName = displayName,
                    baseUrl = MANAGED_BASE_URL,
                    pathPrefix = prefix,
                    username = AlistRuntime.ADMIN_USER,
                    password = password,
                    alistStorageId = storage.id,
                )
            } else {
                val updated = source.copy(
                    baseUrl = MANAGED_BASE_URL,
                    displayName = displayName,
                    pathPrefix = prefix,
                    alistStorageId = storage.id,
                    alistDisabled = storage.disabled,
                )
                val passwordChanged = WebDavPasswordStore.get(source.id) != password
                if (source != updated || passwordChanged) {
                    WebDavRepository.update(updated, password.takeIf { passwordChanged })
                }
            }
        }

        val currentIds = storages.mapTo(HashSet(), AlistStorage::id)
        for (source in managed.values) {
            if (source.alistStorageId !in currentIds && !source.alistDisabled) {
                WebDavRepository.update(source.copy(alistDisabled = true), password = null)
            }
        }
    }

    suspend fun findSourceForStorage(storage: AlistStorage): WebDavSourceEntity? = WebDavRepository.loadAlist(storage.id)?.takeUnless { it.alistDisabled }

    private fun hasLegacyEndpoint(source: WebDavSourceEntity): Boolean {
        if (isAlistSource(source) || source.username != AlistRuntime.ADMIN_USER) return false
        val uri = runCatching { URI(source.baseUrl) }.getOrNull() ?: return false
        return uri.scheme == "http" && uri.host == AlistRuntime.LOOPBACK_HOST &&
            uri.port > 0 && uri.path.orEmpty().trimEnd('/') == "/dav"
    }
}

/** Managed cloud mounts use a single-directory listing unless their owner enables media scanning. */
internal val WebDavSourceEntity.usesPlainCloudListing: Boolean
    get() = AlistWebDavBridge.isAlistSource(this) && alistStorageId.toString() !in Settings.cloudMediaScanning.value
