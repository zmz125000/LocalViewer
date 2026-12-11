package com.hippo.ehviewer.alist

import com.ehviewer.core.util.withIOContext
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Local loopback HTTP client for the embedded OpenList v4 admin API.
 */
object AlistApiClient {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedTokenPort: Int = 0

    fun invalidateToken() {
        cachedToken = null
        cachedTokenPort = 0
    }

    suspend fun ping(port: Int): Boolean = withIOContext {
        runCatching {
            val req = Request.Builder()
                .url("http://${AlistRuntime.LOOPBACK_HOST}:$port/ping")
                .get()
                .build()
            http.newCall(req).apply { timeout().timeout(2, TimeUnit.SECONDS) }.execute().use { resp ->
                resp.isSuccessful && resp.body.string().trim() == "pong"
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
    }

    suspend fun listDrivers(port: Int): Result<Map<String, AlistDriverInfo>> = runCatching {
        val serializer = MapSerializer(String.serializer(), AlistDriverInfo.serializer())
        authedRequest(
            port = port,
            method = "GET",
            path = "/api/admin/driver/list",
            bodyJson = null,
            dataSerializer = serializer,
        ) ?: emptyMap()
    }

    suspend fun listStorages(port: Int): Result<List<AlistStorage>> = runCatching {
        val page = authedRequest(
            port = port,
            method = "GET",
            path = "/api/admin/storage/list?page=1&per_page=0",
            bodyJson = null,
            dataSerializer = AlistStoragePage.serializer(),
        )
        if (page == null || page.content.size != page.total) throw IOException("OpenList returned an incomplete storage list")
        page.content
    }

    suspend fun createStorage(port: Int, storage: AlistStorage): Result<Long> = runCatching {
        val body = json.encodeToString(AlistStorage.serializer(), storage)
        val data = authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/create",
            bodyJson = body,
            dataSerializer = AlistCreateStorageData.serializer(),
        )
        data?.id ?: 0L
    }

    suspend fun updateStorage(port: Int, storage: AlistStorage): Result<Unit> = runCatching {
        val body = json.encodeToString(AlistStorage.serializer(), storage)
        authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/update",
            bodyJson = body,
            dataSerializer = JsonElement.serializer(),
        )
    }.map { Unit }

    suspend fun deleteStorage(port: Int, id: Long): Result<Unit> = runCatching {
        authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/delete?id=$id",
            bodyJson = "{}",
            dataSerializer = JsonElement.serializer(),
        )
    }.map { Unit }

    suspend fun enableStorage(port: Int, id: Long): Result<Unit> = runCatching {
        authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/enable?id=$id",
            bodyJson = "{}",
            dataSerializer = JsonElement.serializer(),
        )
    }.map { Unit }

    suspend fun disableStorage(port: Int, id: Long): Result<Unit> = runCatching {
        authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/disable?id=$id",
            bodyJson = "{}",
            dataSerializer = JsonElement.serializer(),
        )
    }.map { Unit }

    suspend fun reloadStorages(port: Int): Result<Unit> = runCatching {
        authedRequest(
            port = port,
            method = "POST",
            path = "/api/admin/storage/load_all",
            bodyJson = "{}",
            dataSerializer = JsonElement.serializer(),
        )
    }.map { Unit }

    private suspend fun getToken(port: Int, forceRefresh: Boolean = false): String = tokenMutex.withLock {
        val existing = cachedToken
        if (!forceRefresh && !existing.isNullOrEmpty() && cachedTokenPort == port) {
            return existing
        }
        val password = AlistPasswordStore.getOrCreateAdminPassword()
        val reqBody = json.encodeToString(
            AlistLoginReq.serializer(),
            AlistLoginReq(username = AlistRuntime.ADMIN_USER, password = password),
        )
        val parsed = executeRequest(
            port = port,
            method = "POST",
            path = "/api/auth/login",
            bodyJson = reqBody,
            token = null,
            dataSerializer = AlistLoginData.serializer(),
        )
        if (parsed.code != 200 || parsed.data?.token.isNullOrEmpty()) {
            throw IOException("OpenList login failed (${parsed.code}): ${parsed.message}")
        }
        val fresh = parsed.data.token
        cachedToken = fresh
        cachedTokenPort = port
        fresh
    }

    private suspend fun <T> authedRequest(
        port: Int,
        method: String,
        path: String,
        bodyJson: String?,
        dataSerializer: KSerializer<T>,
    ): T? {
        var token = getToken(port, forceRefresh = false)
        var parsed = executeRequest(port, method, path, bodyJson, token, dataSerializer)
        if (parsed.code == 401) {
            token = getToken(port, forceRefresh = true)
            parsed = executeRequest(port, method, path, bodyJson, token, dataSerializer)
        }
        if (parsed.code != 200) {
            throw IOException(parsed.message.ifBlank { "OpenList API error ${parsed.code}" })
        }
        return parsed.data
    }

    private suspend fun <T> executeRequest(
        port: Int,
        method: String,
        path: String,
        bodyJson: String?,
        token: String?,
        dataSerializer: KSerializer<T>,
    ): AlistApiResponse<T> = withIOContext {
        val url = "http://${AlistRuntime.LOOPBACK_HOST}:$port$path"
        val builder = Request.Builder().url(url)
        if (!token.isNullOrEmpty()) {
            builder.header("Authorization", token)
        }
        if (method == "POST") {
            builder.post((bodyJson ?: "{}").toRequestBody(jsonMediaType))
        } else {
            builder.get()
        }
        http.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body.string()
            if (!resp.isSuccessful && raw.isBlank()) {
                throw IOException("HTTP ${resp.code} for $path")
            }
            json.decodeFromString(AlistApiResponse.serializer(dataSerializer), raw)
        }
    }
}
