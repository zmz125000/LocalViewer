package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.localLibraryDb
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow

object WebDavRepository {
    private val dao get() = localLibraryDb.webDavSourceDao()

    fun sourcesFlow(): Flow<List<WebDavSourceEntity>> = dao.listFlow()

    suspend fun load(id: Long): WebDavSourceEntity? = dao.load(id)

    suspend fun hasStoredSource(id: Long): Boolean = dao.load(id) != null

    suspend fun allSources(): List<WebDavSourceEntity> = dao.list()

    suspend fun loadAlist(storageId: Long): WebDavSourceEntity? = dao.loadAlist(storageId)

    suspend fun add(
        displayName: String,
        baseUrl: String,
        pathPrefix: String,
        username: String,
        password: String,
        easytierHost: String = "",
        alistStorageId: Long? = null,
    ): Long = withIOContext {
        val normalized = WebDavClient.normalizeBaseUrl(baseUrl)
        val id = dao.insert(
            WebDavSourceEntity(
                displayName = displayName.ifBlank {
                    runCatching { java.net.URI(normalized).host }.getOrNull().orEmpty().ifBlank { normalized }
                },
                baseUrl = normalized,
                easytierHost = easytierHost.trim(),
                pathPrefix = pathPrefix.trim().trim('/'),
                username = username,
                addedAt = Clock.System.now().toEpochMilliseconds(),
                alistStorageId = alistStorageId,
            ),
        )
        WebDavPasswordStore.set(id, password)
        id
    }

    suspend fun update(source: WebDavSourceEntity, password: String?) = withIOContext {
        val normalized = source.copy(
            baseUrl = WebDavClient.normalizeBaseUrl(source.baseUrl),
            easytierHost = source.easytierHost.trim(),
            pathPrefix = source.pathPrefix.trim().trim('/'),
        )
        WebDavClient.invalidateConnection(source)
        dao.update(normalized)
        if (password != null) {
            WebDavPasswordStore.set(source.id, password)
        }
        BrowseSession.invalidateWebDavListing(source.id)
        BrowseSession.clearWebDavSegments(source.id)
    }

    suspend fun delete(source: WebDavSourceEntity) = withIOContext {
        WebDavClient.invalidateConnection(source)
        runCatching { LocalHistory.deleteHistoryForWebDavSource(source.id) }.onFailure { logcat(it) }
        BrowseSession.invalidateWebDavListing(source.id)
        BrowseSession.clearWebDavSegments(source.id)
        WebDavPasswordStore.remove(source.id)
        NetworkFolderIndexCache.deleteWebDav(source.id)
        dao.delete(source)
    }

    suspend fun markOk(id: Long) = withIOContext {
        dao.markOk(id, Clock.System.now().toEpochMilliseconds())
    }

    suspend fun markError(id: Long, message: String) = withIOContext {
        dao.markError(id, message.take(500))
    }
}
