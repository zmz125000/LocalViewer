package com.hippo.ehviewer.alist

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.net.URI
import kotlinx.coroutines.flow.first

/**
 * Maps embedded AList mounted storages to managed [WebDavSourceEntity] rows pointing
 * at `http://127.0.0.1:<port>/dav` so the existing folder viewer, image/archive/PDF
 * reader, thumbnailer, and Media3 player work identically on cloud drives.
 */
object AlistWebDavBridge {
    fun davBaseUrl(port: Int): String = "http://${AlistRuntime.LOOPBACK_HOST}:$port/dav"

    /**
     * Identifies [WebDavSourceEntity] rows managed by the embedded AList server.
     */
    fun isAlistSource(source: WebDavSourceEntity): Boolean {
        val uri = runCatching { URI(source.baseUrl) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        val path = (uri.path ?: "").trimEnd('/')
        return host == AlistRuntime.LOOPBACK_HOST &&
            path.equals("/dav", ignoreCase = true) &&
            source.username == AlistRuntime.ADMIN_USER
    }

    suspend fun hasManagedSources(): Boolean = withIOContext {
        WebDavRepository.sourcesFlow().first().any { isAlistSource(it) }
    }

    suspend fun syncStorages(port: Int, storages: List<AlistStorage>) = withIOContext {
        val baseUrl = davBaseUrl(port)
        val password = AlistPasswordStore.getOrCreateAdminPassword()
        val existing = WebDavRepository.sourcesFlow().first().filter { isAlistSource(it) }
        val existingByPrefix = existing.associateBy { it.pathPrefix.trim().trim('/') }

        val enabled = storages.filter { !it.disabled }
        val desiredPrefixes = HashSet<String>(enabled.size)

        for (storage in enabled) {
            val prefix = storage.mountPath.trim().trim('/')
            desiredPrefixes += prefix
            val displayName = storage.remark.trim().ifBlank { storage.displayLabel }
            val match = existingByPrefix[prefix]
            if (match == null) {
                WebDavRepository.add(
                    displayName = displayName,
                    baseUrl = baseUrl,
                    pathPrefix = prefix,
                    username = AlistRuntime.ADMIN_USER,
                    password = password,
                )
            } else {
                val passwordChanged = WebDavPasswordStore.get(match.id) != password
                if (match.baseUrl != baseUrl || match.displayName != displayName || passwordChanged) {
                    WebDavRepository.update(
                        match.copy(
                            displayName = displayName,
                            baseUrl = baseUrl,
                            pathPrefix = prefix,
                        ),
                        password = password,
                    )
                }
            }
        }

        for (source in existing) {
            val prefix = source.pathPrefix.trim().trim('/')
            if (prefix !in desiredPrefixes) {
                WebDavRepository.delete(source)
            }
        }
    }

    suspend fun findSourceForStorage(storage: AlistStorage): WebDavSourceEntity? = withIOContext {
        val prefix = storage.mountPath.trim().trim('/')
        WebDavRepository.sourcesFlow().first().firstOrNull {
            isAlistSource(it) && it.pathPrefix.trim().trim('/') == prefix
        }
    }
}
