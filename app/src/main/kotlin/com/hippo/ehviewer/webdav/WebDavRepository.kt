package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.localLibraryDb
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import okhttp3.HttpUrl.Companion.toHttpUrl

object WebDavRepository {
    private val dao get() = localLibraryDb.webDavSourceDao()
    private val memCache = java.util.concurrent.ConcurrentHashMap<Long, WebDavSourceEntity>()

    /** Synchronous in-memory lookup for UI first-frame seeding and nav-window recall. */
    fun peek(id: Long): WebDavSourceEntity? = memCache[id]?.takeIf {
        it.alistStorageId == null && !(it.isCatalog && isServiceDisabled(it.id))
    }

    fun parseDisabledIds(raw: String): Set<Long> = raw.split(',').mapNotNull { it.trim().toLongOrNull() }.toSet()

    private fun disabledIds(): Set<Long> = parseDisabledIds(Settings.disabledNetworkServices.value)

    fun isServiceDisabled(id: Long): Boolean = id in disabledIds()

    suspend fun setServiceEnabled(source: WebDavSourceEntity, enabled: Boolean) = withIOContext {
        val current = disabledIds().toMutableSet()
        val changed = if (enabled) current.remove(source.id) else current.add(source.id)
        if (!changed) return@withIOContext
        Settings.disabledNetworkServices.value = current.sorted().joinToString(",")
        if (!enabled) {
            memCache.remove(source.id)
            WebDavClient.invalidateConnection(source)
            BrowseSession.invalidateWebDavListing(source.id)
            BrowseSession.clearWebDavSegments(source.id)
        }
    }

    /** All stored sources (including disabled network services) for Manage Sources UI. */
    fun allSourcesFlow(): Flow<List<WebDavSourceEntity>> = dao.listFlow()

    fun sourcesFlow(): Flow<List<WebDavSourceEntity>> = combine(
        dao.listFlow(),
        Settings.disabledNetworkServices.valueFlow(),
    ) { sources, raw ->
        val disabled = parseDisabledIds(raw)
        if (disabled.isEmpty()) sources else sources.filterNot { it.isCatalog && it.id in disabled }
    }

    suspend fun list(): List<WebDavSourceEntity> {
        val disabled = disabledIds()
        return dao.list().filter { it.alistStorageId == null && !(it.isCatalog && it.id in disabled) }.also { rows ->
            rows.forEach { memCache[it.id] = it }
        }
    }

    // Managed mounts are stored for the cloud editions, which provide their WebDAV server.
    suspend fun load(id: Long): WebDavSourceEntity? = dao.load(id)?.takeIf {
        it.alistStorageId == null && !(it.isCatalog && isServiceDisabled(it.id))
    }?.also { memCache[id] = it } ?: run {
        memCache.remove(id)
        null
    }

    suspend fun loadStored(id: Long): WebDavSourceEntity? = dao.load(id)?.takeIf { it.alistStorageId == null }

    suspend fun hasStoredSource(id: Long): Boolean = dao.load(id) != null

    suspend fun add(
        displayName: String,
        baseUrl: String,
        pathPrefix: String,
        username: String,
        password: String,
        easytierHost: String = "",
        alternateServerUrl: String = "",
        mediaServerId: String = "",
    ): Long = withIOContext {
        val normalized = validatedSourceUrl(baseUrl)
        val id = dao.insert(
            WebDavSourceEntity(
                displayName = displayName.ifBlank {
                    runCatching { java.net.URI(normalized).host }.getOrNull().orEmpty().ifBlank { normalized }
                },
                baseUrl = normalized,
                easytierHost = easytierHost.trim(),
                pathPrefix = pathPrefix.trim().trim('/'),
                username = username,
                alternateServerUrl = alternateServerUrl,
                mediaServerId = mediaServerId,
                addedAt = Clock.System.now().toEpochMilliseconds(),
            ),
        )
        WebDavPasswordStore.set(id, password)
        id
    }

    /** Returns true when a different media server or account was added as a separate source. */
    suspend fun update(source: WebDavSourceEntity, password: String?): Boolean = withIOContext {
        val normalized = source.copy(
            baseUrl = validatedSourceUrl(source.baseUrl),
            easytierHost = source.easytierHost.trim(),
            pathPrefix = source.pathPrefix.trim().trim('/'),
        )
        val previous = loadStored(source.id) ?: return@withIOContext false
        if (changedCatalogBinding(previous, normalized)) {
            add(
                displayName = normalized.displayName,
                baseUrl = normalized.baseUrl,
                pathPrefix = normalized.pathPrefix,
                username = normalized.username,
                password = requireNotNull(password),
                easytierHost = normalized.easytierHost,
                alternateServerUrl = normalized.alternateServerUrl,
                mediaServerId = normalized.mediaServerId,
            )
            return@withIOContext true
        }
        WebDavClient.invalidateConnection(previous)
        dao.update(normalized)
        memCache[normalized.id] = normalized
        if (password != null) {
            WebDavPasswordStore.set(source.id, password)
        }
        BrowseSession.invalidateWebDavListing(source.id)
        BrowseSession.clearWebDavSegments(source.id)
        false
    }

    suspend fun delete(source: WebDavSourceEntity) = withIOContext {
        memCache.remove(source.id)
        WebDavClient.invalidateConnection(source)
        runCatching { LocalHistory.deleteHistoryForWebDavSource(source.id) }.onFailure { logcat(it) }
        BrowseSession.invalidateWebDavListing(source.id)
        BrowseSession.clearWebDavSegments(source.id)
        WebDavPasswordStore.remove(source.id)
        NetworkFolderIndexCache.deleteWebDav(source.id)
        setServiceEnabled(source, true)
        dao.delete(source)
    }

    suspend fun markOk(id: Long) = withIOContext {
        val src = load(id) ?: return@withIOContext
        dao.update(
            src.copy(
                lastOkAt = Clock.System.now().toEpochMilliseconds(),
                lastError = null,
            ),
        )
    }

    suspend fun markError(id: Long, message: String) = withIOContext {
        val src = load(id) ?: return@withIOContext
        dao.update(src.copy(lastError = message.take(500)))
    }
}

internal fun changedCatalogBinding(previous: WebDavSourceEntity, next: WebDavSourceEntity): Boolean {
    if (!previous.isCatalog && !next.isCatalog) return false
    if (previous.isPlex && next.isPlex) {
        return previous.baseUrl.linkedPlexId() != next.baseUrl.linkedPlexId() || previous.pathPrefix != next.pathPrefix
    }
    if (previous.baseUrl != next.baseUrl || previous.pathPrefix != next.pathPrefix) return true
    return (previous.isNavidrome || previous.isOpds) && previous.username != next.username
}

internal fun validatedSourceUrl(input: String): String {
    val normalized = WebDavClient.normalizeBaseUrl(input)
    if (normalized.endsWith(OPDS_MARKER)) {
        val url = normalized.removeSuffix(OPDS_MARKER).toHttpUrl()
        require(url.username.isEmpty() && url.password.isEmpty()) { "Use the separate OPDS credential fields" }
    }
    return normalized
}
