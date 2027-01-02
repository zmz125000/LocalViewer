package com.hippo.ehviewer.webdav

import android.net.TrafficStats
import android.os.Looper
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.AlistPasswordStore
import com.hippo.ehviewer.alist.AlistRuntime
import com.hippo.ehviewer.alist.AlistWebDavBridge
import com.hippo.ehviewer.easytier.EasyTierHooks
import com.hippo.ehviewer.gallery.RamByteSink
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.RemoteChild
import com.hippo.ehviewer.library.RemoteFileStat
import com.hippo.ehviewer.library.RemoteRangeNotSupportedException
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipMemberByteSource
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.library.ZipMemberTooLargeException
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.naturalCompareDisplayName
import com.hippo.ehviewer.util.AlternateAddress
import io.ktor.client.HttpClient
import io.ktor.client.call.HttpClientCall
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.http.takeFrom
import io.ktor.util.AttributeKey
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.writeFully
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * WebDAV browsing, downloads, and conditional uploads.
 *
 * **Engine:** OkHttp HTTP/2 by default ([Settings.webDavHttp2]). Off → Ktor CIO HTTP/1.1.
 * Cronet / Android HUC reject PROPFIND.
 *
 * Lifecycle (aligned with SMB):
 * - ProcessLifecycle ON_STOP → [onAppBackgrounded] **pauses** (keeps browse client).
 *   Sticky client for external FUSE PDF survives so Drive can keep ranging after ON_STOP.
 * - Screen-off / Recents → [dropBrowseClient] / [resetClient]
 * - [onNetworkPathChanged] → drop **both** clients (path is actually gone)
 * - Transport / timeout errors → reset the client used by that call + **one** retry
 *
 * Timeouts: list/PROPFIND shorter; GET downloads longer (per-request [timeout]).
 *
 * TLS: system trust by default. [Settings.webDavInsecureTls] → trust-all for self-signed LAN.
 */
object WebDavClient {
    private val connections = WebDavConnectionState()
    val connectedSources = connections.sources
    private val connectionSource = AttributeKey<String>("WebDavConnectionSource")
    private val alternateMediaSource = AttributeKey<Pair<WebDavSourceEntity, String>>("AlternateMediaSource")
    private val mediaRead = AttributeKey<MediaRead>("MediaRead")
    private val noReplay = AttributeKey<Boolean>("NoMediaReplay")

    private val plexRequest = AttributeKey<Pair<String, String>>("LinkedPlex")
    private val plexDirectPlayback = AttributeKey<PlexDirectPlay>("PlexDirectPlayback")

    // Derive Ktor and native playback clients from the same TLS configuration and pool.
    internal val plexHomeClient by lazy {
        OkHttpClient.Builder()
            .socketFactory(WebDavSocketFactory(TRAFFIC_TAG))
            .dns(PlexDns)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request).also { PlexConnectionNotices.httpError(request.url.host, it.code) }
            }
            .build()
    }
    private val linkedPlexHttp by lazy { buildOkHttpClient(insecureTls = false, replay = false, plex = true) }
    private val opdsConnections = ConnectionPool()
    private val opdsHttp by lazy { buildOkHttpClient(insecureTls = false, replay = false, pool = opdsConnections) }

    internal fun onMediaRouteChanged() {
        playbackRoute.incrementAndGet()
        CleartextCalls.cancelAll()
        AlternateMediaRoute.invalidate()
        AlternateAddress.invalidate()
        // Eviction closes idle TLS sockets, which can send data during close.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { evictMediaConnections() }
        } else {
            evictMediaConnections()
        }
    }

    private fun evictMediaConnections() {
        plexHomeClient.connectionPool.evictAll()
        opdsConnections.evictAll()
        evictMediaApiConnections()
    }

    private val connectionSignal = createClientPlugin("WebDavConnectionSignal") {
        on(Send) { request ->
            val key = request.attributes.getOrNull(connectionSource)
            val signal = key?.let(connections::begin)
            val playback = request.headers[PLAYBACK_DEADLINE_HEADER] != null
            try {
                val plex = request.attributes.getOrNull(plexRequest)
                val direct = request.attributes.getOrNull(alternateMediaSource)
                val read = request.attributes.getOrNull(mediaRead)
                val started = System.nanoTime()
                val budget = read?.remainingMs ?: 20_000L
                fun remainingMs() = budget - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
                fun beforeSend() {
                    if (remainingMs() <= 0) throw SocketTimeoutException("Media connection timed out")
                    request.headers[PLAYBACK_DEADLINE_HEADER] = remainingMs().coerceAtLeast(1L).toString()
                    if (read != null) read.sends++
                }
                val retry = request.attributes.getOrNull(noReplay) != true && (read?.sends ?: 0) == 0
                val call = if (direct != null) {
                    val (source, password) = direct
                    val url = request.url.buildString().toHttpUrl()
                    AlternateMediaRoute.execute(source, retry, playback, onAttempt = { root, version ->
                        read?.failed = { AlternateMediaRoute.failed(source, root, version) }
                    }) { root ->
                        val target = url.atMediaRoot(source.finRoot, root)
                        request.url.replaceMediaUrl(target)
                        if (source.isNavidrome) {
                            requireNavidromeEndpoint(root, target)
                            navidromeAuth(source.username, password).forEach { (key, value) -> request.url.parameters.append(key, value) }
                        } else {
                            request.headers["Authorization"] = finAuthorization(password)
                            request.headers["X-Emby-Token"] = password
                        }
                        beforeSend()
                        proceed(request).also { it.checkGateway() }
                    }
                } else if (plex == null) {
                    proceed(request)
                } else {
                    val path = request.url.buildString().toHttpUrl()
                    require(path.scheme == plexCatalogOrigin.scheme && path.host == plexCatalogOrigin.host && path.port == plexCatalogOrigin.port)
                    suspend fun send(): HttpClientCall {
                        val network = playbackRoute.get()
                        val route = kotlinx.coroutines.withTimeoutOrNull(remainingMs()) {
                            PlexRoutes.resolve(plex.first, plex.second, network, ::probePlexRoute)
                        } ?: throw SocketTimeoutException("Plex route selection timed out")
                        if (playbackRoute.get() != network) throw SocketException("Network changed during Plex discovery")
                        require(route.url.isHttps)
                        read?.failed = { PlexRoutes.invalidate(route) }
                        val target = route.url.newBuilder()
                            .encodedPath(route.url.encodedPath.trimEnd('/') + path.encodedPath)
                            .encodedQuery(path.encodedQuery)
                            .build()
                        val session = request.attributes.getOrNull(plexDirectPlayback)?.sessionFor(route, path, remainingMs())
                        if (playbackRoute.get() != network) throw SocketException("Network changed during Plex discovery")
                        request.url.replaceMediaUrl(target)
                        request.headers.remove("X-Plex-Session-Identifier")
                        request.headers.remove("X-Plex-Client-Profile-Extra")
                        if (session != null) {
                            request.headers["X-Plex-Session-Identifier"] = session.id
                            request.headers["X-Plex-Client-Profile-Extra"] = session.profile
                        }
                        request.headers["X-Plex-Token"] = route.token
                        request.headers["X-Plex-Client-Identifier"] = route.clientId
                        beforeSend()
                        return try {
                            proceed(request).also {
                                if (it.response.status == HttpStatusCode.Unauthorized) PlexRoutes.invalidate(route, unauthorized = true)
                            }
                        } catch (error: Throwable) {
                            coroutineContext.ensureActive()
                            if (alternateMediaFailure(error)) PlexRoutes.invalidate(route)
                            throw error
                        }
                    }
                    // Resolve again if the server moved or refused a previously issued token.
                    val first = try {
                        send()
                    } catch (error: Throwable) {
                        coroutineContext.ensureActive()
                        if (!retry || !alternateMediaFailure(error)) throw error
                        null
                    }
                    if (first == null || retry && first.response.status == HttpStatusCode.Unauthorized) {
                        first?.response?.bodyAsChannel()?.cancel(null)
                        send()
                    } else {
                        first
                    }
                }
                call.also {
                    read?.remainingMs = remainingMs()
                    signal?.let { connections.response(it, call.response.status.value) }
                }
            } catch (error: Throwable) {
                // Navigation, leaving the foreground, and local HTTP policy refusals do not imply a disconnect.
                if (error is MediaServerHttpError) {
                    signal?.let { connections.response(it, error.status) }
                } else if (error !is CancellationException && error !is MediaPolicyError) {
                    signal?.let(connections::failed)
                }
                throw error
            }
        }
    }

    private fun MediaRead.validateResponse(
        response: io.ktor.client.statement.HttpResponse,
        path: String,
        offset: Long,
        end: Long? = null,
        expectedSize: Long? = null,
    ) = validate(
        path, offset, end, expectedSize, response.status.value,
        response.headers[HttpHeaders.ContentRange],
        response.headers[HttpHeaders.ContentLength]?.toLongOrNull(),
        response.headers[HttpHeaders.ETag],
        response.headers[HttpHeaders.ContentEncoding],
    )

    private suspend fun HttpClientCall.checkGateway() {
        if (response.status.value in setOf(502, 503, 504)) {
            response.bodyAsChannel().cancel(null)
            throw MediaServerHttpError(response.status.value)
        }
    }

    fun invalidateConnection(source: WebDavSourceEntity) {
        AlternateMediaRoute.invalidate(source)
        remoteCatalog.invalidate(source)
        connections.invalidate(WebDavGateway.sourceConfigKey(source))
    }

    /** Depth zero checks the source without enumerating or changing cached folder contents. */
    suspend fun refreshConnectionSignal(source: WebDavSourceEntity, password: String) = withIOContext {
        try {
            if (source.isMediaServer) {
                val key = WebDavGateway.sourceConfigKey(source)
                when {
                    source.isNavidrome -> connections.track(key) { pingNavidrome(source, password) }
                    source.isFin -> connections.track(key) {
                        val url = source.finRoot.resolve("Users/${source.finUser}")!!
                        finServerRequest(source, url, password, readBody = false)
                    }
                    else -> probePlexConnection(source, password, key)
                }
                return@withIOContext
            }
            if (source.isCatalog) return@withIOContext
            http().request(dirUrl(source, "")) {
                method = PropFind
                header("Depth", "0")
                attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                basicAuthHeader(source, password)?.let { header(HttpHeaders.Authorization, it) }
                contentType(ContentType.Application.Xml)
                setBody(PropfindBody)
                timeout {
                    connectTimeoutMillis = LIST_CONNECT_MS
                    requestTimeoutMillis = LIST_REQUEST_MS
                    socketTimeoutMillis = LIST_SOCKET_MS
                }
            }.bodyAsText()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Connection tracking publishes failure without changing the listing or showing an error.
        }
    }

    /** Scope the HTTP response to the whole streaming transfer; no replay into a partial sink. */
    suspend fun <T> transferRead(
        source: WebDavSourceEntity,
        password: String,
        relative: String,
        block: suspend (java.io.InputStream) -> T,
    ): T = withIOContext {
        readClient(source).prepareGet(readUrl(source, password, relative)) {
            attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
            timeout {
                requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                socketTimeoutMillis = DL_SOCKET_MS
            }
            readCredentials(source, password, MediaRead())
        }.execute { response ->
            if (source.isPlex && relative.substringAfterLast('/').startsWith(PLEX_SUBTITLE_PREFIX) && response.status.value != 200) {
                throw IOException("Expected full Plex subtitle, got HTTP ${response.status.value}")
            }
            check(response.status.value in 200..299) { "WebDAV GET: ${response.status}" }
            response.bodyAsChannel().toInputStream().use { block(it) }
        }
    }

    suspend fun transferExists(source: WebDavSourceEntity, password: String, relative: String): Boolean = withIOContext {
        val url = absoluteUrl(source, relative)
        val auth = basicAuthHeader(source, password)
        val method = if (AlistWebDavBridge.isAlistSource(source)) PropFind else HttpMethod.Head
        val response = if (method == PropFind) {
            requestDepthZero(source, url, auth)
        } else {
            http().request(url) {
                this.method = method
                attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                auth?.let { header(HttpHeaders.Authorization, it) }
            }
        }
        when (response.status.value) {
            404 -> false
            in 200..299 -> true
            else -> error("WebDAV ${method.value}: ${response.status}")
        }
    }

    suspend fun transferMkdir(source: WebDavSourceEntity, password: String, relative: String) = withIOContext {
        val response = noRedirectHttp().request(dirUrl(source, relative)) {
            method = HttpMethod("MKCOL")
            attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
            basicAuthHeader(source, password)?.let { header(HttpHeaders.Authorization, it) }
        }
        if (response.status.value == 405) {
            val parent = relative.substringBeforeLast('/', "")
            val name = relative.substringAfterLast('/')
            val existing = listChildren(source, password, parent).firstOrNull { it.name == name }
                ?: throw WebDavTrashException(405, "MKCOL")
            if (!existing.isDirectory) {
                throw com.hippo.ehviewer.library.TransferNameConflict(relative)
            }
        }
        check(response.status.value in listOf(200, 201, 204, 405)) {
            "WebDAV MKCOL: ${response.status}"
        }
    }

    /** DELETE removes the collection on the server, with no client-side traversal. */
    suspend fun deleteEntry(source: WebDavSourceEntity, password: String, relative: String, directory: Boolean) = withIOContext {
        require(relative.trim('/').isNotEmpty()) { "Cannot delete a source root" }
        val response = noRedirectHttp().request(if (directory) dirUrl(source, relative) else absoluteUrl(source, relative)) {
            method = HttpMethod.Delete
            attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
            basicAuthHeader(source, password)?.let { header(HttpHeaders.Authorization, it) }
            timeout {
                connectTimeoutMillis = LIST_CONNECT_MS
                requestTimeoutMillis = DL_REQUEST_MS
                socketTimeoutMillis = DL_SOCKET_MS
            }
        }
        val result = if (response.status.value == 207) parseTrashMultiStatus(response.bodyAsText()) else WebDavTrashResponse(response.status.value)
        if (result.failureStatus != null || result.status !in 200..299) {
            throw WebDavTrashException(result.failureStatus ?: result.status, "DELETE")
        }
    }

    /** One exclusive server MOVE, shared by trash and restore. */
    suspend fun moveToTrash(source: WebDavSourceEntity, password: String, relative: String, directory: Boolean, date: String, checkpoint: suspend () -> Unit): String = withIOContext {
        com.hippo.ehviewer.library.requireOutsideTrash(decodeHref(absoluteUrl(source, relative).encodedPath))
        moveWebDavToTrash(relative, directory, date, checkpoint) { mutationRequest(source, password, it) }
    }

    suspend fun restoreFromTrash(source: WebDavSourceEntity, password: String, relative: String, directory: Boolean, checkpoint: suspend () -> Unit): String = withIOContext {
        restoreWebDavFromTrash(relative, directory, checkpoint) { mutationRequest(source, password, it) }
    }

    /** Null means the mount declined COPY before making any changes. */
    internal suspend fun copyWithinMount(source: WebDavSourceEntity, from: String, to: String, mtimeMs: Long): Boolean? = withIOContext {
        require(AlistWebDavBridge.isAlistSource(source))
        require(from != to)
        val status = mutationRequest(source, "", WebDavTrashRequest("COPY", from, destination = to, overwrite = "F"))
        when (status.status) {
            200, 201, 204 -> mtimeMs <= 0 || fileMtimeOrNull(source, "", to)?.let {
                kotlin.math.abs(it - mtimeMs) < 2000
            } == true
            403, 405, 501 -> null
            412 -> throw com.hippo.ehviewer.library.TransferNameConflict(to)
            else -> throw WebDavTrashException(status.failureStatus ?: status.status, "COPY")
        }
    }

    private suspend fun mutationRequest(source: WebDavSourceEntity, password: String, operation: WebDavTrashRequest): WebDavTrashResponse {
        val client = noRedirectHttp()
        val auth = basicAuthHeader(source, password)
        val root = rootUrl(source)
        val url = if (operation.directory) dirUrl(root, operation.path) else absoluteUrl(root, operation.path)
        val response = client.request(url) {
            method = HttpMethod(operation.method)
            attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
            auth?.let { header(HttpHeaders.Authorization, it) }
            operation.depth?.let { header("Depth", it) }
            operation.overwrite?.let { header("Overwrite", it) }
            operation.destination?.let {
                header("Destination", (if (operation.directory) dirUrl(root, it) else absoluteUrl(root, it)).toString())
            }
            if (operation.method == "PROPFIND") {
                contentType(ContentType.Application.Xml)
                setBody("<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>")
            }
            timeout {
                connectTimeoutMillis = LIST_CONNECT_MS
                requestTimeoutMillis = DL_REQUEST_MS
                socketTimeoutMillis = DL_SOCKET_MS
            }
        }
        return if (response.status.value == 207) {
            parseTrashMultiStatus(response.bodyAsText())
        } else {
            WebDavTrashResponse(response.status.value)
        }
    }

    private fun parseTrashMultiStatus(xml: String): WebDavTrashResponse {
        val parser = XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        var collection = false
        var failureStatus: Int? = null
        var inResourceType = false
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            val name = parser.name?.substringAfterLast(':').orEmpty()
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (name) {
                    "resourcetype" -> inResourceType = true
                    "collection" -> if (inResourceType) collection = true
                    "status" -> {
                        val status = parser.nextText().trim().split(Regex("\\s+")).getOrNull(1)?.toIntOrNull()
                        if (status != null && status >= 400 && failureStatus == null) failureStatus = status
                    }
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && name == "resourcetype") {
                inResourceType = false
            }
            parser.next()
        }
        return WebDavTrashResponse(207, collection, failureStatus)
    }

    /** Stage under a private name, then MOVE with Overwrite:F so existing files remain intact. */
    suspend fun transferWrite(
        source: WebDavSourceEntity,
        password: String,
        relative: String,
        input: java.io.InputStream,
        size: Long,
        mtimeMs: Long,
        checkpoint: suspend () -> Unit,
        progress: (Long) -> Unit,
        replaceExisting: Boolean = false,
    ): Boolean = withIOContext {
        val temp = webDavUploadPath(relative)
        val auth = basicAuthHeader(source, password)
        // A cancelled/failed PUT may already have created a partial file on the server.
        val tempUrl = absoluteUrl(source, temp)
        checkpoint()
        var ownsTemp = true
        var putCompleted = false
        try {
            val response = noRedirectHttp().request(tempUrl) {
                method = HttpMethod.Put
                timeout {
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = DL_SOCKET_MS
                }
                attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                auth?.let { header(HttpHeaders.Authorization, it) }
                if (mtimeMs > 0) header("X-OC-Mtime", (mtimeMs / 1000).toString())
                header(HttpHeaders.IfNoneMatch, "*")
                setBody(object : io.ktor.http.content.OutgoingContent.WriteChannelContent() {
                    override val contentLength = size.takeIf { it >= 0 }
                    override val contentType = ContentType.Application.OctetStream
                    override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            var sent = 0L
                            com.hippo.ehviewer.library.copyTransferBlocks(input, checkpoint, progress) { buffer, count ->
                                sent += count
                                if (size >= 0 && sent > size) throw java.io.IOException("Upload source grew during transfer")
                                channel.writeFully(buffer, 0, count)
                            }
                            if (size >= 0 && sent != size) throw java.io.EOFException("Upload source ended early")
                        }
                    }
                })
            }
            if (response.status.value == 412) ownsTemp = false // Never delete an existing file on a name conflict.
            check(response.status.value in listOf(200, 201, 204)) { "WebDAV PUT: ${response.status}" }
            putCompleted = true
            checkpoint()
            if (size >= 0) {
                val storedSize = fileStatOrNull(source, password, temp)?.size
                if (storedSize != null && storedSize != size) {
                    throw java.io.IOException("WebDAV upload size mismatch: expected $size bytes, got $storedSize")
                }
            }
            if (mtimeMs > 0) {
                val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(
                    java.time.Instant.ofEpochMilli(mtimeMs).atZone(java.time.ZoneOffset.UTC),
                )
                // Some servers accept getlastmodified; others use X-OC-Mtime on PUT.
                runCatching {
                    noRedirectHttp().request(tempUrl) {
                        method = HttpMethod("PROPPATCH")
                        attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                        auth?.let { header(HttpHeaders.Authorization, it) }
                        contentType(ContentType.Application.Xml)
                        setBody("<d:propertyupdate xmlns:d=\"DAV:\"><d:set><d:prop><d:getlastmodified>$date</d:getlastmodified></d:prop></d:set></d:propertyupdate>")
                    }.bodyAsText()
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            }
            checkpoint()
            if (replaceExisting && !Settings.enableFileDeletion.value) throw com.hippo.ehviewer.library.TransferReplacementDisabled()
            val move = WebDavTrashRequest("MOVE", temp, destination = relative, overwrite = if (replaceExisting) "T" else "F")
            val moved = mutationRequest(source, password, move)
            when (moved.status) {
                200, 201, 204 -> ownsTemp = false
                412 -> throw com.hippo.ehviewer.library.TransferNameConflict(relative)
                else -> throw WebDavTrashException(moved.failureStatus ?: moved.status, "MOVE")
            }
            mtimeMs <= 0 || fileMtimeOrNull(source, password, relative)?.let {
                kotlin.math.abs(it - mtimeMs) < 2000
            } == true
        } finally {
            if (ownsTemp) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    val cleaned = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                        cleanupWebDavUpload(
                            putCompleted = putCompleted,
                            delete = {
                                noRedirectHttp().request(tempUrl) {
                                    method = HttpMethod.Delete
                                    timeout {
                                        connectTimeoutMillis = 3000
                                        requestTimeoutMillis = 3000
                                        socketTimeoutMillis = 3000
                                    }
                                    attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                                    auth?.let { header(HttpHeaders.Authorization, it) }
                                }.status.value
                            },
                            onFailure = { logcat("FileTransfer", it) },
                        )
                    } == true
                    if (!cleaned) {
                        logcat("FileTransfer", java.io.IOException("Cannot clean up WebDAV temporary upload: $temp"))
                    }
                }
            }
        }
    }

    private val PropFind = HttpMethod("PROPFIND")

    private val PropfindBody = "" +
        "<?xml version=\"1.0\" encoding=\"utf-8\" ?>" +
        "<d:propfind xmlns:d=\"DAV:\">" +
        "<d:prop>" +
        "<d:displayname/>" +
        "<d:resourcetype/>" +
        "<d:getcontentlength/>" +
        "<d:getcontenttype/>" +
        "<d:getlastmodified/><d:creationdate/>" +
        "<d:ishidden/>" +
        "</d:prop>" +
        "</d:propfind>"

    // List / PROPFIND — fail faster on dead path (EasyTier stop, Wi‑Fi flip).
    private const val LIST_CONNECT_MS = 15_000L
    private const val LIST_REQUEST_MS = 45_000L
    private const val LIST_SOCKET_MS = 45_000L

    private const val PLAYBACK_CONNECT_MS = 4_000L
    private const val PLAYBACK_HEADERS_MS = 8_000L

    // Page / thumb GET — large studio files over LAN/VPN.
    private const val DL_CONNECT_MS = 30_000L
    private const val DL_REQUEST_MS = 120_000L
    private const val DL_SOCKET_MS = 120_000L

    private const val PATH_CHANGE_DEBOUNCE_MS = 1_500L

    /**
     * TrafficStats tag for WebDAV sockets ("WDV1").
     * Tag CIO / dispatcher workers and OkHttp's socket factory, including sockets
     * opened by OkHttp's independent fast-fallback workers.
     */
    private const val TRAFFIC_TAG = 0x57445631

    private class RequestGate {
        private var limit = 0
        private var slots = Semaphore(1)

        @Synchronized
        fun atLimit(cap: Int): Semaphore {
            if (limit != cap) {
                slots = Semaphore(cap)
                limit = cap
            }
            return slots
        }
    }

    private val listSlots = RequestGate()
    private val alistListSlots = RequestGate()
    private val catalogListSlots = Semaphore(6)
    private val downloadSlots = RequestGate()
    private val alistDownloadSlots = RequestGate()
    private val mediaServerDownloadSlots = Semaphore(4)
    private val mediaServerPlaybackSlots = Semaphore(2)

    private fun listingGate(source: WebDavSourceEntity): Semaphore {
        if (source.isCatalog) return catalogListSlots
        val gate = if (source.alistStorageId != null) alistListSlots else listSlots
        return gate.atLimit(WebDavGateway.peekConcurrency(source))
    }

    /** Parallel page / Range GET fan-out. Advanced → WebDAV concurrent downloads. */
    private fun downloadGate(source: WebDavSourceEntity, playback: Boolean = false): Semaphore {
        if (source.isMediaServer) return if (playback) mediaServerPlaybackSlots else mediaServerDownloadSlots
        if (source.alistStorageId != null) return alistDownloadSlots.atLimit(Settings.alistWebDavDownloadSlots.value.coerceIn(1, 8))
        return downloadSlots.atLimit(Settings.webDavDownloadSlots.value.coerceIn(1, 8))
    }

    /**
     * Dedicated CIO workers with [TrafficStats] tag set for the whole thread lifetime
     * so [SocketChannel] opens are not UntaggedSocketViolation in debug StrictMode.
     */
    private val cioThreadSeq = AtomicInteger(0)
    private val cioExecutor = Executors.newFixedThreadPool(
        8,
        ThreadFactory { runnable ->
            Thread(
                {
                    TrafficStats.setThreadStatsTag(TRAFFIC_TAG)
                    try {
                        runnable.run()
                    } finally {
                        // Leave tag set for thread reuse; clear only if the worker exits.
                        TrafficStats.clearThreadStatsTag()
                    }
                },
                "webdav-cio-${cioThreadSeq.incrementAndGet()}",
            ).apply { isDaemon = true }
        },
    )
    private val cioDispatcher = cioExecutor.asCoroutineDispatcher()

    /** Browse / in-app reader HTTP client — kept across activity switches; closed on screen-off. */
    @Volatile
    private var client: HttpClient? = null

    /**
     * External FUSE / other-app stream client — **not** closed on app background.
     * Closing it when the user switches to Drive would kill mid-PDF range I/O.
     */
    @Volatile
    private var stickyClient: HttpClient? = null

    // True when client was built with insecure TLS trust-all.
    @Volatile
    private var clientInsecure: Boolean = false

    @Volatile
    private var stickyClientInsecure: Boolean = false

    @Volatile
    private var clientHttp2: Boolean = false

    @Volatile
    private var stickyClientHttp2: Boolean = false

    private var noRedirectClient: HttpClient? = null
    private var noRedirectClientConfig: Pair<Boolean, Boolean>? = null

    private var stickyNoRedirectClient: HttpClient? = null
    private var stickyNoRedirectClientConfig: Pair<Boolean, Boolean>? = null

    @Synchronized
    private fun noRedirectHttp(sticky: Boolean = false): HttpClient {
        val config = Settings.webDavInsecureTls.value to Settings.webDavHttp2.value
        val existing = if (sticky) stickyNoRedirectClient else noRedirectClient
        val existingConfig = if (sticky) stickyNoRedirectClientConfig else noRedirectClientConfig
        if (existing != null && existingConfig == config) return existing
        runCatching { existing?.close() }
        val built = if (config.second || EasyTierHooks.proxyActive) buildOkHttpClient(config.first, replay = false) else buildCioClient(config.first, redirects = false)
        if (sticky) {
            stickyNoRedirectClient = built
            stickyNoRedirectClientConfig = config
        } else {
            noRedirectClient = built
            noRedirectClientConfig = config
        }
        return built
    }

    private val lastPathChangeMs = AtomicLong(0L)
    private val playbackRoute = AtomicLong(0L)

    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val trustAllSslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
    }

    private fun http(sticky: Boolean = false): HttpClient {
        if (sticky) return stickyHttp()
        val wantInsecure = Settings.webDavInsecureTls.value
        val wantHttp2 = Settings.webDavHttp2.value
        client?.let { existing ->
            if (clientInsecure == wantInsecure && clientHttp2 == wantHttp2) return existing
            resetClient()
        }
        synchronized(this) {
            client?.let { existing ->
                if (clientInsecure == wantInsecure && clientHttp2 == wantHttp2) return existing
            }
            val built = buildClient(wantInsecure, wantHttp2)
            client = built
            clientInsecure = wantInsecure
            clientHttp2 = wantHttp2
            return built
        }
    }

    private fun stickyHttp(): HttpClient {
        val wantInsecure = Settings.webDavInsecureTls.value
        val wantHttp2 = Settings.webDavHttp2.value
        stickyClient?.let { existing ->
            if (stickyClientInsecure == wantInsecure && stickyClientHttp2 == wantHttp2) return existing
            resetStickyClient()
        }
        synchronized(this) {
            stickyClient?.let { existing ->
                if (stickyClientInsecure == wantInsecure && stickyClientHttp2 == wantHttp2) return existing
            }
            val built = buildClient(wantInsecure, wantHttp2)
            stickyClient = built
            stickyClientInsecure = wantInsecure
            stickyClientHttp2 = wantHttp2
            return built
        }
    }

    private fun taggedExecutor(namePrefix: String) = Executors.newCachedThreadPool(
        ThreadFactory { runnable ->
            Thread(
                {
                    TrafficStats.setThreadStatsTag(TRAFFIC_TAG)
                    try {
                        runnable.run()
                    } finally {
                        TrafficStats.clearThreadStatsTag()
                    }
                },
                "$namePrefix-${okHttpThreadSeq.incrementAndGet()}",
            ).apply { isDaemon = true }
        },
    )

    private val okHttpThreadSeq = AtomicInteger(0)

    private fun buildClient(insecureTls: Boolean, http2: Boolean): HttpClient = if (http2 || EasyTierHooks.proxyActive) buildOkHttpClient(insecureTls) else buildCioClient(insecureTls)

    private fun buildCioClient(insecureTls: Boolean, redirects: Boolean = true): HttpClient = HttpClient(CIO) {
        followRedirects = redirects
        engine {
            dispatcher = cioDispatcher
            requestTimeout = DL_REQUEST_MS
            maxConnectionsCount = 32
            if (insecureTls) {
                https {
                    trustManager = trustAllManager
                }
            }
        }
        installListDownloadTimeout()
        expectSuccess = false
    }

    private fun buildOkHttpClient(insecureTls: Boolean, replay: Boolean = true, plex: Boolean = false, pool: ConnectionPool? = null): HttpClient = HttpClient(OkHttp) {
        followRedirects = replay
        engine {
            if (plex) preconfigured = plexHomeClient
            config {
                if (pool != null) connectionPool(pool)
                if (!plex) {
                    socketFactory(WebDavSocketFactory(TRAFFIC_TAG))
                    protocols(if (Settings.webDavHttp2.value) listOf(Protocol.HTTP_2, Protocol.HTTP_1_1) else listOf(Protocol.HTTP_1_1))
                }
                dispatcher(
                    Dispatcher(taggedExecutor("webdav-okhttp")).apply {
                        maxRequests = 32
                        maxRequestsPerHost = 16
                    },
                )
                connectTimeout(DL_CONNECT_MS, TimeUnit.MILLISECONDS)
                readTimeout(DL_SOCKET_MS, TimeUnit.MILLISECONDS)
                writeTimeout(DL_SOCKET_MS, TimeUnit.MILLISECONDS)
                callTimeout(0, TimeUnit.MILLISECONDS)
                if (plex) {
                    eventListener(CleartextCalls)
                    addNetworkInterceptor(localMediaHttpOnly)
                    addInterceptor(PlaybackHeaderTimeout(PLAYBACK_HEADERS_MS, allRequests = true))
                }
                retryOnConnectionFailure(replay)
                followRedirects(replay)
                followSslRedirects(replay)
                if (insecureTls) {
                    sslSocketFactory(trustAllSslContext.socketFactory, trustAllManager)
                    hostnameVerifier { _, _ -> true }
                }
            }
        }
        installListDownloadTimeout()
        expectSuccess = false
    }

    private fun io.ktor.client.HttpClientConfig<*>.installListDownloadTimeout() {
        install(connectionSignal)
        install(opdsRedirects)
        install(HttpTimeout) {
            requestTimeoutMillis = DL_REQUEST_MS
            connectTimeoutMillis = DL_CONNECT_MS
            socketTimeoutMillis = DL_SOCKET_MS
        }
    }

    /**
     * Close browse/reader HTTP client (drops keep-alive sockets). Safe from any thread.
     * Next request opens a fresh client. Does **not** touch the sticky FUSE client.
     */
    fun resetClient() {
        synchronized(this) {
            val old = client
            client = null
            runCatching { noRedirectClient?.close() }
            noRedirectClient = null
            noRedirectClientConfig = null
            runCatching { old?.close() }
        }
    }

    /** Close external-stream sticky client only. */
    fun resetStickyClient() {
        synchronized(this) {
            val old = stickyClient
            stickyClient = null
            runCatching { stickyNoRedirectClient?.close() }
            stickyNoRedirectClient = null
            stickyNoRedirectClientConfig = null
            runCatching { old?.close() }
        }
    }

    /**
     * ProcessLifecycle ON_STOP: keep the browse HTTP client so switching to an external
     * player does not drop keep-alive sockets. Screen-off still calls [dropBrowseClient].
     */
    fun onAppBackgrounded(reason: String = "app background") {
        logcat { "WebDavClient: $reason — pause browse keep-alive (client kept)" }
    }

    /** ProcessLifecycle ON_START: browse client was not dropped. */
    fun onAppForegrounded() {
        logcat { "WebDavClient: app foreground — browse client still live" }
    }

    /**
     * Drop browse/reader HTTP client + listings (screen-off / Recents).
     * Sticky FUSE client is left alone (external PDF viewers stay foreground).
     */
    fun dropBrowseClient(reason: String = "drop browse") {
        logcat { "WebDavClient: $reason — reset browse client + listings (sticky kept)" }
        resetClient()
        BrowseSession.invalidateAllWebDavListings()
    }

    /**
     * Network identity change (Wi‑Fi/cell/VPN/EasyTier). Debounced like SMB.
     * Drops **both** HTTP clients so the next request does not hang on a dead keep-alive.
     */
    fun onNetworkPathChanged(reason: String) {
        val now = System.currentTimeMillis()
        val prev = lastPathChangeMs.getAndSet(now)
        // close() alone lets active requests wait on the old socket until timeout.
        val old = synchronized(this) {
            playbackRoute.incrementAndGet()
            stickyClient.also { stickyClient = null }
        }
        old?.cancel()
        old?.close()
        MediaAccess.reset()
        onMediaRouteChanged()
        if (prev != 0L && now - prev < PATH_CHANGE_DEBOUNCE_MS) return
        logcat { "WebDavClient: network path changed ($reason) — reset browse + sticky clients" }
        connections.invalidate()
        resetClient()
        BrowseSession.invalidateAllWebDavListings()
    }

    /**
     * Run [block]; on transport/timeout, reset the matching client and retry **once**.
     * Auth / 4xx-style failures are not retried (they rethrow immediately).
     */
    private suspend fun <T> withTransportRetry(source: WebDavSourceEntity, sticky: Boolean = false, read: MediaRead? = null, block: suspend () -> T): T {
        if (source.isMediaServer) {
            // Sends handle their own retry. Only replay a buffered, uncommitted body.
            return try {
                block()
            } catch (failure: Exception) {
                coroutineContext.ensureActive()
                if (read == null || read.writing || !alternateMediaFailure(failure)) throw failure
                read.failed()
                if (!read.canReplay) throw failure
                try {
                    block()
                } catch (second: Exception) {
                    coroutineContext.ensureActive()
                    if (alternateMediaFailure(second)) read.failed()
                    throw second
                }
            }
        }
        val route = playbackRoute.get()
        try {
            return block()
        } catch (e: Throwable) {
            coroutineContext.ensureActive()
            if (sticky && playbackRoute.get() != route && e !is RemoteRangeNotSupportedException) {
                return block()
            }
            if (!isRetryableTransport(e)) throw e
            if (source.easytierHost.isNotBlank()) AlternateAddress.invalidate()
            logcat {
                "WebDavClient: transport error — reset ${if (sticky) "sticky" else "browse"} + one retry: ${e.message}"
            }
            if (sticky) resetStickyClient() else resetClient()
            return block()
        }
    }

    private fun isRetryableTransport(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            when (cur) {
                is RemoteRangeNotSupportedException -> return false
                is SocketException,
                is SocketTimeoutException,
                is ConnectException,
                is UnknownHostException,
                is HttpRequestTimeoutException,
                is IOException,
                -> return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("timeout", ignoreCase = true) ||
                msg.contains("Broken pipe", ignoreCase = true) ||
                msg.contains("Connection reset", ignoreCase = true) ||
                msg.contains("Connection refused", ignoreCase = true) ||
                msg.contains("Software caused connection abort", ignoreCase = true)
            ) {
                return true
            }
            // Explicit HTTP status from our own errors — do not retry 401/403/404.
            if (msg.contains("WebDAV PROPFIND") || msg.contains("WebDAV GET")) {
                val code = Regex("""\b([45]\d\d)\b""").find(msg)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (code != null && code in 400..499) return false
            }
            cur = cur.cause
        }
        return false
    }

    fun isExplicitHttp(url: String): Boolean {
        val t = url.trim().lowercase()
        return t.startsWith("http://")
    }

    fun isExplicitHttps(url: String): Boolean {
        val t = url.trim().lowercase()
        return t.startsWith("https://")
    }

    // Explicit http or https kept; missing scheme defaults to https.
    fun normalizeBaseUrl(raw: String): String {
        var s = normalizeOpdsScheme(raw.trim())
        if (s.isEmpty()) return s
        if (!s.contains("://")) s = "https://$s"
        if (s.endsWith(OPDS_MARKER) || s.mediaServer != null) return s
        if (!s.endsWith('/')) s += "/"
        return s
    }

    fun connectBaseUrl(source: WebDavSourceEntity): String {
        if (source.isCatalog || source.easytierHost.isBlank()) return source.baseUrl
        val base = normalizeBaseUrl(source.baseUrl).toHttpUrl()
        return AlternateAddress.webDavUrl(base, source.easytierHost).toString()
    }

    private suspend fun rootUrl(source: WebDavSourceEntity): Url {
        check(!source.isCatalog) { "Catalogs are read-only" }
        val storageId = AlistWebDavBridge.managedStorageId(source)
        val (baseUrl, pathPrefix) = if (storageId == null) {
            connectBaseUrl(source) to source.pathPrefix
        } else {
            val (port, mountPath) = AlistRuntime.resolveMount(storageId)
            AlistWebDavBridge.davBaseUrl(port) to mountPath
        }
        val base = normalizeBaseUrl(baseUrl)
        val prefix = pathPrefix.trim().trim('/')
        return if (prefix.isEmpty()) {
            Url(base)
        } else {
            URLBuilder().takeFrom(base).apply {
                encodedPath = encodedPath.trimEnd('/') + "/" +
                    prefix.split('/').joinToString("/") { encodePathSegment(it) } + "/"
            }.build()
        }
    }

    private suspend fun absoluteUrl(source: WebDavSourceEntity, relativePath: String): Url = absoluteUrl(rootUrl(source), relativePath)

    private fun absoluteUrl(root: Url, relativePath: String): Url {
        val rel = relativePath.replace('\\', '/').trim('/')
        if (rel.isEmpty()) return root
        return URLBuilder().takeFrom(root).apply {
            val basePath = encodedPath.trimEnd('/')
            val segs = rel.split('/').filter { it.isNotEmpty() }.joinToString("/") { encodePathSegment(it) }
            encodedPath = "$basePath/$segs"
        }.build()
    }

    private suspend fun dirUrl(source: WebDavSourceEntity, relativeDir: String): Url = dirUrl(rootUrl(source), relativeDir)

    private fun dirUrl(root: Url, relativeDir: String): Url {
        val u = absoluteUrl(root, relativeDir)
        val builder = URLBuilder().takeFrom(u)
        if (!builder.encodedPath.endsWith('/')) {
            builder.encodedPath = builder.encodedPath + "/"
        }
        return builder.build()
    }

    private fun encodePathSegment(seg: String): String = java.net.URLEncoder.encode(seg, Charsets.UTF_8.name()).replace("+", "%20")

    private fun basicAuthHeader(source: WebDavSourceEntity, savedPassword: String): String? {
        val username = source.username
        val password = if (AlistWebDavBridge.isAlistSource(source)) AlistPasswordStore.getOrCreateAdminPassword() else savedPassword
        if (username.isEmpty() && password.isEmpty()) return null
        val token = Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
        return "Basic $token"
    }

    private suspend fun probePlexConnection(source: WebDavSourceEntity, password: String, key: String) {
        try {
            val host = connections.track(key) {
                linkedPlexHttp.prepareGet(plexCatalogOrigin.resolve("library/sections")!!.toString()) {
                    readCredentials(source, password)
                    timeout {
                        connectTimeoutMillis = 4_000
                        socketTimeoutMillis = 4_000
                        requestTimeoutMillis = 6_000
                    }
                }.execute { response ->
                    if (response.status.value !in 200..299) throw MediaServerHttpError(response.status.value)
                    response.call.request.url.host
                }
            }
            PlexConnectionNotices.show(key, source.displayName, host)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error !is MediaServerHttpError) {
                PlexConnectionNotices.show(key, source.displayName, host = null, reason = error.javaClass.simpleName)
            }
            throw error
        }
    }

    private suspend fun probePlexRoute(route: PlexRoutes.Route): Boolean {
        val url = route.url.newBuilder().addPathSegment("identity").build()
        return linkedPlexHttp.prepareGet(url.toString()) {
            timeout {
                connectTimeoutMillis = 2000
                requestTimeoutMillis = 3000
                socketTimeoutMillis = 3000
            }
            header(HttpHeaders.Accept, "application/xml")
            plexClientHeaders.forEach { (name, value) -> headers[name] = value }
            header("X-Plex-Client-Identifier", route.clientId)
        }.execute {
            if (it.status != HttpStatusCode.OK) return@execute false
            val identity = runCatching { catalogXml(it.limitedBody(64 * 1024).decodeToString()) }.getOrNull()
            identity?.getAttribute("machineIdentifier") == route.serverId
        }
    }

    // Never replay the Plex token across a redirect.
    private fun readClient(source: WebDavSourceEntity, sticky: Boolean = false) = when {
        source.isMediaServer -> linkedPlexHttp
        source.isOpds -> opdsHttp
        else -> http(sticky)
    }

    private fun io.ktor.client.request.HttpRequestBuilder.readCredentials(
        source: WebDavSourceEntity,
        password: String,
        read: MediaRead? = null,
        idleMs: Long = 30_000L,
    ) {
        if (source.isMediaServer) {
            if (read != null) {
                attributes.put(mediaRead, read)
                headers[HttpHeaders.AcceptEncoding] = "identity"
            }
            timeout {
                connectTimeoutMillis = minOf(PLAYBACK_CONNECT_MS, idleMs)
                socketTimeoutMillis = idleMs
                requestTimeoutMillis = if (read == null) 15_000L else HttpTimeoutConfig.INFINITE_TIMEOUT_MS
            }
        }
        if (source.isNavidrome || source.isFin) {
            attributes.put(alternateMediaSource, source to password)
        } else if (source.isPlex) {
            val serverId = source.baseUrl.linkedPlexId() ?: error("Link this Plex source again")
            attributes.put(plexRequest, serverId to password)
            plexClientHeaders.forEach { (name, value) -> headers[name] = value }
        } else {
            if (source.isOpds) {
                attributes.put(opdsCredentialOrigin, source.opdsBaseUrl.toHttpUrl())
            }
            basicAuthHeader(source, password)?.let { header(HttpHeaders.Authorization, it) }
        }
    }

    private suspend fun readUrl(source: WebDavSourceEntity, password: String, path: String): Url = if (source.isCatalog) Url(remoteCatalog.readUrl(source, password, path)) else absoluteUrl(source, path)

    internal suspend fun warmPlexRoutes() {
        val sources = WebDavRepository.list().filter { it.isPlex }
        if (sources.isEmpty()) return
        val network = playbackRoute.get()
        supervisorScope {
            for (source in sources) {
                val serverId = source.baseUrl.linkedPlexId() ?: continue
                val token = WebDavPasswordStore.get(source.id)
                if (token.isBlank()) continue
                launch {
                    runCatching { PlexRoutes.resolve(serverId, token, network, ::probePlexRoute) }
                }
            }
        }
    }

    internal suspend fun preparePlexAudioTranscode(
        source: WebDavSourceEntity,
        token: String,
        remotePath: String,
        audioStreamId: Long? = null,
        subtitleStreamId: Long? = null,
        select: ((Boolean) -> PlexQuality)? = null,
    ): PlexAudioTranscode? {
        val serverId = source.baseUrl.linkedPlexId() ?: return null
        val network = playbackRoute.get()
        val route = PlexRoutes.resolve(serverId, token, network, ::probePlexRoute)
        if (playbackRoute.get() != network) throw SocketException("Network changed during Plex discovery")
        val quality = select?.invoke(route.local)
        if (quality == PlexQuality.Original) return null
        return PlexAudioTranscode.prepare(route, remotePath, quality ?: PlexQuality.Original, audioStreamId, subtitleStreamId)
    }

    internal suspend fun reportPlex(source: WebDavSourceEntity, token: String, url: HttpUrl) {
        require(source.isPlex)
        linkedPlexHttp.prepareGet(url.toString()) {
            readCredentials(source, token)
            timeout { requestTimeoutMillis = 8000 }
            attributes.put(noReplay, true)
        }.execute { response ->
            if (response.status.value !in 200..299) throw IOException("Plex timeline HTTP ${response.status.value}")
        }
    }

    internal suspend fun fetchCatalog(source: WebDavSourceEntity, password: String, url: okhttp3.HttpUrl): Map<String, CatalogItem> {
        require(url.username.isEmpty() && url.password.isEmpty())
        if (source.isNavidrome || source.isFin) {
            return connections.track(WebDavGateway.sourceConfigKey(source)) {
                if (source.isNavidrome) fetchNavidrome(source, password, url) else fetchFin(source, password, url)
            }
        }
        if (!source.isPlex) {
            val (resolved, bytes) = catalogPage(source, password, url, 0)
            return parseOpds(resolved, bytes)
        }
        if (url.encodedPath == plexContinueWatchingUrl.encodedPath) {
            val rows = fetchPlexContinueWatching(url) { catalogPage(source, password, it, 0) }
            return fillPlexHistoryLibraryIds(rows) { catalogPage(source, password, it, 0).second }
        }
        val items = linkedMapOf<String, CatalogItem>()
        var start = 0
        do {
            val (resolved, bytes) = catalogPage(source, password, url, start)
            start = items.appendPlexPage(resolved, bytes, start, catalogPath = url.encodedPath, progressOnly = url.queryParameter("sort") == "lastViewedAt:desc") ?: break
        } while (url.queryParameter("sort") != "addedAt:desc" && start < 1_000_000)
        return items
    }

    private suspend fun catalogPage(source: WebDavSourceEntity, password: String, url: okhttp3.HttpUrl, start: Int): Pair<okhttp3.HttpUrl, ByteArray> {
        val read = MediaRead()
        suspend fun fetch() = readClient(source).prepareGet(url.toString()) {
            attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
            readCredentials(source, password)
            if (source.isPlex) {
                attributes.put(mediaRead, read)
                header("X-Plex-Container-Start", start.toString())
                val size = when (url.queryParameter("sort")) {
                    "addedAt:desc" -> LATEST_VIDEO_LIMIT
                    else -> 400
                }
                header("X-Plex-Container-Size", size.toString())
            }
            header(HttpHeaders.Accept, if (source.isPlex) "application/xml" else "application/atom+xml, application/opds+json, application/xml, application/json")
        }.execute { response ->
            if (response.status.value !in 200..299) throw IOException("Catalog HTTP ${response.status.value}")
            val bytes = response.limitedBody(8 * 1024 * 1024)
            val resolved = response.call.request.url.toString().toHttpUrl()
            resolved to bytes
        }
        return if (source.isPlex) withTransportRetry(source, read = read) { fetch() } else fetch()
    }

    private suspend fun io.ktor.client.statement.HttpResponse.limitedBody(limit: Int): ByteArray = bodyAsChannel().toInputStream().use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > limit) throw IOException("Response too large")
            out.write(buffer, 0, n)
        }
        out.toByteArray()
    }

    suspend fun testConnection(source: WebDavSourceEntity, password: String): Result<Unit> = withIOContext {
        runCatching {
            if (source.isMediaServer) {
                MediaAccess.test(source) { remoteCatalog.list(source, password, "", true) }
            } else if (source.isCatalog) {
                remoteCatalog.list(source, password, "", true)
            } else {
                propfindChildren(source, password, relativeDir = "")
            }
            Unit
        }
    }

    /**
     * List direct children of [relativeDir] (not including self).
     * Only successful results are returned — callers must not cache on failure.
     */
    suspend fun listChildren(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<RemoteChild> = withIOContext {
        listingGate(source).withPermit {
            withTransportRetry(source) {
                if (source.isCatalog) remoteCatalog.children(source, password, relativeDir) else propfindChildren(source, password, relativeDir)
            }
        }
    }

    suspend fun listImageFileNames(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<String> = listChildren(source, password, relativeDir)
        .filter { !it.isDirectory && isImageFileName(it.name) }
        .map { it.name }
        .sortedWith(::naturalCompareDisplayName)

    suspend fun downloadFile(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        out: OutputStream,
    ) = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, member) ->
            val copied = ZipMemberCover.copyTo("webdav:${source.id}:$zipRel", member, out) {
                WebDavArchiveByteSource(source, password, zipRel, pipeline = false)
            }
            check(copied) { "Cannot extract ZIP member $member from $zipRel" }
            return@withIOContext
        }
        val downloadContext = coroutineContext
        downloadGate(source).withPermit {
            val read = MediaRead()
            withTransportRetry(source, read = read) {
                suspend fun fetchUrl(url: Url, allowFallback: Boolean) {
                    var failedCode = 0
                    readClient(source).prepareGet(url) {
                        timeout {
                            connectTimeoutMillis = DL_CONNECT_MS
                            requestTimeoutMillis = DL_REQUEST_MS
                            socketTimeoutMillis = DL_SOCKET_MS
                        }
                        attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                        readCredentials(source, password, read)
                        if (source.isMediaServer && read.committed > 0) {
                            header(HttpHeaders.Range, "bytes=${read.committed}-")
                            header(HttpHeaders.IfRange, requireNotNull(read.validator))
                        }
                    }.execute { response ->
                        val code = response.status.value
                        if (code !in 200..299) {
                            val isPosterFallback = relativeFilePath.endsWith("/$POSTER") && (code == 403 || code == 404 || code in 500..599)
                            val isPartFallback = url.encodedPath.startsWith("/library/parts/") && (code == 403 || code in 500..599)
                            if (allowFallback && read.committed == 0L && (isPosterFallback || isPartFallback)) {
                                failedCode = code
                                return@execute
                            }
                            error("WebDAV GET $code for $relativeFilePath")
                        }
                        if (source.isMediaServer) read.validateResponse(response, relativeFilePath, read.committed)
                        if (out is RamByteSink && read.committed == 0L) {
                            response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let(out::reserve)
                        }
                        response.bodyAsChannel().toInputStream().use { input ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                downloadContext.ensureActive()
                                val n = input.read(buffer)
                                if (n <= 0) break
                                read.writing = true
                                out.write(buffer, 0, n)
                                read.writing = false
                                if (source.isMediaServer) read.committed += n
                            }
                            if (source.isMediaServer) read.checkComplete()
                        }
                    }
                    if (failedCode != 0) {
                        val fallbackStr = if (relativeFilePath.endsWith("/$POSTER")) {
                            remoteCatalog.plexPhotoFullUrl(source, password, relativeFilePath.removeSuffix("/$POSTER"))
                        } else {
                            remoteCatalog.plexPhotoFallbackUrl(source, password, relativeFilePath)
                        }
                        val fallback = fallbackStr?.takeIf { it != url.toString() }?.let(::Url)
                            ?: error("WebDAV GET $failedCode for $relativeFilePath")
                        fetchUrl(fallback, allowFallback = false)
                    }
                }
                val url = readUrl(source, password, relativeFilePath)
                fetchUrl(
                    url,
                    allowFallback = source.isVideoServer && (relativeFilePath.endsWith("/$POSTER") || url.encodedPath.startsWith("/library/parts/")),
                )
            }
        }
    }

    /**
     * Stream a bounded file prefix through the normal browse/reader client and
     * [downloadGate]. Closing the response after [maxBytes] stops the remaining body.
     * This never touches the sticky external-player client or loopback HTTP.
     */
    suspend fun downloadFilePrefix(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        destination: java.io.File,
        maxBytes: Long,
    ): Long = withIOContext {
        require(maxBytes > 0L)
        val downloadContext = coroutineContext
        downloadGate(source).withPermit {
            val read = MediaRead()
            withTransportRetry(source, read = read) {
                val url = readUrl(source, password, relativeFilePath)
                val end = maxBytes - 1L
                readClient(source).prepareGet(url) {
                    timeout {
                        connectTimeoutMillis = DL_CONNECT_MS
                        requestTimeoutMillis = DL_REQUEST_MS
                        socketTimeoutMillis = DL_SOCKET_MS
                    }
                    attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                    readCredentials(source, password, read)
                    header(HttpHeaders.Range, "bytes=0-$end")
                }.execute { response ->
                    if (response.status.value !in 200..299) {
                        error("WebDAV prefix GET ${response.status.value} for $relativeFilePath")
                    }
                    destination.outputStream().buffered().use { out ->
                        response.bodyAsChannel().toInputStream().use { input ->
                            val buffer = ByteArray(256 * 1024)
                            var copied = 0L
                            while (copied < maxBytes) {
                                downloadContext.ensureActive()
                                val request = minOf(buffer.size.toLong(), maxBytes - copied).toInt()
                                val read = input.read(buffer, 0, request)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                                copied += read
                            }
                            copied
                        }
                    }
                }
            }
        }
    }

    /**
     * Add a bounded file tail to an existing prefix as a sparse local file.
     * Uses the normal browse/reader client and range path, never the sticky player client.
     */
    suspend fun downloadFileTail(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        destination: java.io.File,
        maxBytes: Long,
    ): Long = withIOContext {
        require(maxBytes > 0L)
        val size = fileSizeOrNull(source, password, relativeFilePath) ?: return@withIOContext 0L
        val prefixLength = destination.length().coerceAtMost(size)
        val tailStart = maxOf(prefixLength, size - maxBytes)
        if (tailStart >= size) return@withIOContext 0L

        val buffer = ByteArray((size - tailStart).toInt())
        val read = readRange(
            source = source,
            password = password,
            relativeFilePath = relativeFilePath,
            fileOffset = tailStart,
            buf = buffer,
            off = 0,
            len = buffer.size,
        )
        if (read > 0) {
            RandomAccessFile(destination, "rw").use { out ->
                out.setLength(size)
                out.seek(tailStart)
                out.write(buffer, 0, read)
            }
        }
        read.toLong()
    }

    /**
     * Remote file size for stream archives.
     *
     * 1. HEAD Content-Length
     * 2. Range GET `bytes=0-0` → Content-Range total (some servers restart and drop HEAD briefly)
     *
     * Null if unknown / unreachable. Never throws to callers (transport blips return null).
     *
     * @param sticky Use the external-FUSE HTTP client (survives [onAppBackgrounded]).
     */
    @PublishedApi
    internal suspend fun fileSizeOrNull(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        sticky: Boolean = false,
        playback: Boolean = false,
        directPlay: PlexDirectPlay? = null,
    ): Long? = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, member) ->
            return@withIOContext runCatching {
                WebDavArchiveByteSource(
                    source,
                    password,
                    zipRel,
                    pipeline = false,
                    stickySession = sticky,
                    readahead = false,
                    playback = playback,
                ).use { zip ->
                    ZipMemberByteSource.uncompressedSize(zip, member)
                }
            }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is ZipMemberTooLargeException) throw e
                null
            }
        }
        // Direct-play catalog sizes refer to the selected part. Avoid a separate HEAD
        // for every chapter probe and playback lane on servers with slow HEAD support.
        if (source.isVideoServer && com.hippo.ehviewer.library.ServerLocation.parse(relativeFilePath) != null) {
            val item = remoteCatalog.item(source, password, relativeFilePath)
            if (item.caption?.movie == true && item.size > 0L) return@withIOContext item.size
        }
        val prioritize = playback && source.isMediaServer
        if (!prioritize) {
            fileStatOrNull(source, password, relativeFilePath, sticky)?.size?.takeIf { it > 0L }
                ?.let { return@withIOContext it }
        }
        runCatching {
            downloadGate(source, prioritize).withPermit {
                withTransportRetry(source, sticky) {
                    val url = readUrl(source, password, relativeFilePath)
                    suspend fun probe(method: HttpMethod): Long? = readClient(source, sticky).prepareRequest(url) {
                        this.method = method
                        timeout {
                            connectTimeoutMillis = if (prioritize) PLAYBACK_CONNECT_MS else LIST_CONNECT_MS
                            requestTimeoutMillis = LIST_REQUEST_MS
                            socketTimeoutMillis = LIST_SOCKET_MS
                        }
                        if (prioritize) header(PLAYBACK_DEADLINE_HEADER, "1")
                        attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                        readCredentials(source, password)
                        directPlay?.let { attributes.put(plexDirectPlayback, it) }
                        if (method == HttpMethod.Get) header(HttpHeaders.Range, "bytes=0-0")
                    }.execute { response ->
                        val code = response.status.value
                        if (playback && code in 500..599) throw MediaServerHttpError(code)
                        if (code !in 200..299) return@execute null
                        val size = parseContentRangeTotal(response.headers[HttpHeaders.ContentRange])
                            ?: response.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.takeUnless { prioritize && code == 206 }
                        size?.takeIf { it > 0L }
                    }

                    // Use a one-byte range first and accept HEAD if the server omits the range total.
                    probe(HttpMethod.Get) ?: if (prioritize) probe(HttpMethod.Head) else null
                }
            }
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException || playback && it is MediaServerHttpError) throw it
            logcat("WebDavSize", it)
        }.getOrNull()
    }

    /**
     * Remote last-write time in epoch ms, or null if unavailable.
     *
     * Zip-as-dir members use the zip file's mtime, not a central-directory walk.
     */
    suspend fun fileMtimeOrNull(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        sticky: Boolean = false,
    ): Long? = fileStatOrNull(source, password, relativeFilePath, sticky)?.mtimeMs

    /**
     * Remote size and last-write via PROPFIND Depth 0, with a HEAD fast path for regular servers.
     *
     * Browse HTTP client (not the sticky FUSE client unless [sticky]). Zip-as-dir
     * members stat the zip file itself — no CD listing. Transport blips return null.
     */
    suspend fun fileStatOrNull(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        sticky: Boolean = false,
    ): RemoteFileStat? = withIOContext {
        ZipAsDirListing.zipMemberPath(relativeFilePath)?.let { (zipRel, _) ->
            return@withIOContext fileStatOrNull(source, password, zipRel, sticky)
        }
        runCatching {
            listingGate(source).withPermit {
                withTransportRetry(source, sticky) {
                    val url = readUrl(source, password, relativeFilePath)
                    val auth = basicAuthHeader(source, password)
                    var size: Long? = null
                    var mtime: Long? = null
                    // Cloud download redirects may be signed for GET only. Get metadata from DAV.
                    if (!AlistWebDavBridge.isAlistSource(source)) {
                        runCatching {
                            val response = readClient(source, sticky).request(url) {
                                method = HttpMethod.Head
                                timeout {
                                    connectTimeoutMillis = LIST_CONNECT_MS
                                    requestTimeoutMillis = LIST_REQUEST_MS
                                    socketTimeoutMillis = LIST_SOCKET_MS
                                }
                                attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                                readCredentials(source, password)
                            }
                            if (response.status.value in 200..299) {
                                size = (
                                    response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                                        ?: response.headers["Content-Length"]?.toLongOrNull()
                                    )?.takeIf { it >= 0L }
                                mtime = headerLastModifiedMs(response.headers)
                            }
                        }
                    }
                    if (source.isCatalog || (size != null && mtime != null)) return@withTransportRetry RemoteFileStat(size, mtime)

                    val response = requestDepthZero(source, url, auth, sticky)
                    val code = response.status
                    if (code != HttpStatusCode.fromValue(207) && code.value !in 200..299) {
                        return@withTransportRetry RemoteFileStat(size, mtime).takeIf {
                            it.size != null || it.mtimeMs != null
                        }
                    }
                    val parsed = parseFirstStat(response.bodyAsText())
                    RemoteFileStat(
                        size = size ?: parsed.size,
                        mtimeMs = mtime ?: parsed.mtimeMs,
                    ).takeIf { it.size != null || it.mtimeMs != null }
                }
            }
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            logcat("WebDavStat", it)
        }.getOrNull()
    }

    /** Deletion confirmation: auth, transport and unsupported-method errors are not absence. */
    internal suspend fun pathIsMissing(
        source: WebDavSourceEntity,
        password: String,
        relativePath: String,
    ): Boolean = withIOContext {
        if (source.isCatalog) return@withIOContext true
        try {
            listingGate(source).withPermit {
                val response = requestDepthZero(source, absoluteUrl(source, relativePath), basicAuthHeader(source, password))
                response.status.value == 404 || response.status.value == 410
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun requestDepthZero(source: WebDavSourceEntity, url: Url, auth: String?, sticky: Boolean = false) = http(sticky).request(url) {
        method = PropFind
        timeout {
            connectTimeoutMillis = LIST_CONNECT_MS
            requestTimeoutMillis = LIST_REQUEST_MS
            socketTimeoutMillis = LIST_SOCKET_MS
        }
        header("Depth", "0")
        attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
        auth?.let { header(HttpHeaders.Authorization, it) }
        contentType(ContentType.Application.Xml)
        setBody(PropfindBody)
    }

    private fun headerLastModifiedMs(headers: io.ktor.http.Headers): Long? {
        val raw = headers[HttpHeaders.LastModified] ?: headers["Last-Modified"]
        return parseHttpDateMs(raw.orEmpty()).takeIf { it > 0L }
    }

    /** First DAV:getcontentlength / getlastmodified in a PROPFIND multistatus. */
    private fun parseFirstStat(xml: String): RemoteFileStat {
        val parser = XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        var size: Long? = null
        var mtime: Long? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val local = parser.name?.substringAfterLast(':').orEmpty()
                when {
                    local.equals("getcontentlength", ignoreCase = true) -> {
                        size = parser.nextText().trim().toLongOrNull()?.takeIf { it >= 0L } ?: size
                    }
                    local.equals("getlastmodified", ignoreCase = true) -> {
                        val ms = parseHttpDateMs(parser.nextText().trim())
                        if (ms > 0L) mtime = ms
                    }
                }
                if (size != null && mtime != null) return RemoteFileStat(size, mtime)
            }
            event = parser.next()
        }
        return RemoteFileStat(size, mtime)
    }

    /** Parse Content-Range total length (RFC 7233 complete-length after the slash). */
    private fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        // RFC 7233: bytes <range-spec>/<complete-length> | bytes */<complete-length>
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash >= header.length - 1) return null
        val total = header.substring(slash + 1).trim()
        if (total == "*") return null
        return total.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * HTTP Range read for stream archives.
     *
     * Per RFC 7233, servers may ignore Range and return `200` with the full entity.
     * Accepting that as a ranged read corrupts ZIP/TAR/PDF parsers at nonzero offsets.
     * Only `206` with a matching [Content-Range] start, or `200` at offset 0, is accepted.
     *
     * @param sticky Use the external-FUSE HTTP client (survives [onAppBackgrounded]).
     * @return bytes copied into [buf]
     * @throws RemoteRangeNotSupportedException when the server ignores Range at nonzero offset
     */
    @PublishedApi
    internal suspend fun readRange(
        source: WebDavSourceEntity,
        password: String,
        relativeFilePath: String,
        fileOffset: Long,
        buf: ByteArray,
        off: Int,
        len: Int,
        sticky: Boolean = false,
        readTimeoutMs: Long? = null,
        playback: Boolean = false,
        expectedSize: Long? = null,
        directPlay: PlexDirectPlay? = null,
    ): Int = withIOContext {
        val prioritize = playback && source.isMediaServer
        downloadGate(source, prioritize).withPermit {
            val read = MediaRead()
            withTransportRetry(source, sticky, read) {
                val url = readUrl(source, password, relativeFilePath)
                val end = fileOffset + len - 1
                readClient(source, sticky).prepareGet(url) {
                    timeout {
                        connectTimeoutMillis = if (prioritize) PLAYBACK_CONNECT_MS else readTimeoutMs ?: DL_CONNECT_MS
                        requestTimeoutMillis = DL_REQUEST_MS
                        socketTimeoutMillis = readTimeoutMs ?: DL_SOCKET_MS
                    }
                    if (prioritize) header(PLAYBACK_DEADLINE_HEADER, "1")
                    attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                    readCredentials(source, password, read, minOf(readTimeoutMs ?: Long.MAX_VALUE, if (prioritize) 15_000L else 30_000L))
                    directPlay?.let { attributes.put(plexDirectPlayback, it) }
                    header(HttpHeaders.Range, "bytes=$fileOffset-$end")
                    read.validator?.let { header(HttpHeaders.IfRange, it) }
                }.execute { response ->
                    val code = response.status.value
                    if (playback && (code in 500..599 || source.isMediaServer && code in 400..499)) throw MediaServerHttpError(code)
                    if (source.isMediaServer && code in 200..299) {
                        read.validateResponse(response, relativeFilePath, fileOffset, end, expectedSize)
                    }
                    when (code) {
                        206 -> {
                            val cr = response.headers[HttpHeaders.ContentRange]
                                ?: response.headers["Content-Range"]
                            val rangeStart = parseContentRangeStart(cr)
                            // Invalid 206 is a permanent capability failure, not a transient error.
                            if (rangeStart == null || rangeStart != fileOffset) {
                                throw RemoteRangeNotSupportedException(
                                    remotePath = relativeFilePath,
                                    requestedOffset = fileOffset,
                                    message = "WebDAV invalid 206 Content-Range for " +
                                        "$relativeFilePath offset=$fileOffset range=$cr",
                                )
                            }
                        }
                        // Offset 0: full-entity 200 is the only non-206 success allowed.
                        200 if fileOffset == 0L -> Unit
                        200 -> throw RemoteRangeNotSupportedException(
                            remotePath = relativeFilePath,
                            requestedOffset = fileOffset,
                        )
                        in 201..299 -> {
                            error(
                                "WebDAV Range GET unexpected $code for " +
                                    "$relativeFilePath offset=$fileOffset",
                            )
                        }
                        else -> error("WebDAV Range GET $code for $relativeFilePath")
                    }
                    response.bodyAsChannel().toInputStream().use { input ->
                        var total = 0
                        val required = read.total?.let { minOf(len.toLong(), it - fileOffset).toInt() } ?: len
                        while (total < required) {
                            val n = input.read(buf, off + total, required - total)
                            // InputStream normally blocks or returns data, but treating a
                            // zero-length result as progress would spin forever on a broken
                            // WebDAV/ContentProvider bridge.
                            if (n <= 0) {
                                if (source.isMediaServer) throw EOFException("Incomplete media range")
                                break
                            }
                            total += n
                        }
                        total
                    }
                }
            }
        }
    }

    /** Parse Content-Range first-byte-pos (`bytes START-END/TOTAL`). */
    private fun parseContentRangeStart(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        // RFC 7233: bytes <first>-<last>/<complete-length>
        val s = header.trim()
        if (!s.startsWith("bytes", ignoreCase = true)) return null
        val afterUnit = s.substring(5).trimStart()
        if (afterUnit.startsWith("*")) return null
        val dash = afterUnit.indexOf('-')
        if (dash <= 0) return null
        return afterUnit.substring(0, dash).trim().toLongOrNull()
    }

    private suspend fun propfindChildren(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<RemoteChild> {
        val root = rootUrl(source)
        val url = dirUrl(root, relativeDir)
        val auth = basicAuthHeader(source, password)
        val response = try {
            http().request(url) {
                method = PropFind
                timeout {
                    connectTimeoutMillis = LIST_CONNECT_MS
                    requestTimeoutMillis = LIST_REQUEST_MS
                    socketTimeoutMillis = LIST_SOCKET_MS
                }
                header("Depth", "1")
                attributes.put(connectionSource, WebDavGateway.sourceConfigKey(source))
                auth?.let { header(HttpHeaders.Authorization, it) }
                contentType(ContentType.Application.Xml)
                setBody(PropfindBody)
            }
        } catch (e: Throwable) {
            val msg = e.message.orEmpty()
            if (msg.contains("PROPFIND", ignoreCase = true) && msg.contains("Expected one of", ignoreCase = true)) {
                error("WebDAV client rejected PROPFIND (engine must support custom methods). $msg")
            }
            throw e
        }
        val code = response.status
        // 207 Multi-Status is success for PROPFIND
        if (code != HttpStatusCode.fromValue(207) && code.value !in 200..299) {
            val body = runCatching { response.bodyAsText() }.getOrNull().orEmpty()
            error("WebDAV PROPFIND ${code.value}: ${body.take(200)}")
        }
        val xml = response.bodyAsText()
        return parseMultistatus(xml, root, url, relativeDir)
    }

    /**
     * Parse multistatus XML into children of [relativeDir].
     * Skips the collection itself (href equals requested dir).
     */
    fun parseMultistatus(
        xml: String,
        rootUrl: Url,
        dirUrl: Url,
        relativeDir: String,
    ): List<RemoteChild> {
        val parser = XmlPullParserFactory.newInstance().newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(xml.reader())
        }
        val out = ArrayList<RemoteChild>()
        var event = parser.eventType
        var href: String? = null
        var displayName: String? = null
        var isCollection = false
        var contentLength: Long = 0L
        var createdAtMs = 0L
        var lastModifiedMs: Long = 0L
        var hiddenFlag = false
        var inResponse = false
        var inResourceType = false

        fun resetResponse() {
            href = null
            displayName = null
            isCollection = false
            contentLength = 0L
            createdAtMs = 0L
            lastModifiedMs = 0L
            hiddenFlag = false
        }

        fun finishResponse() {
            val h = href ?: return
            // Resolve from the raw href: it is already percent-encoded, and URLBuilder
            // decodes path segments itself. Decoding first made the builder try to decode a
            // string that still contained a literal '%' (a file actually named `…100%…`),
            // which threw and silently dropped that entry from the listing.
            val abs = resolveHref(dirUrl, h)
            if (sameCollection(abs, dirUrl)) {
                resetResponse()
                return
            }
            val name = displayName?.takeIf { it.isNotBlank() }
                ?: abs.encodedPath.trimEnd('/').substringAfterLast('/').let { decodeHref(it) }
            if (name.isEmpty() || name == "." || name == "..") {
                resetResponse()
                return
            }
            // Only include direct children of relativeDir.
            val childRel = relativeFromRoot(rootUrl, abs) ?: run {
                resetResponse()
                return
            }
            val parent = relativeDir.replace('\\', '/').trim('/')
            val expectedPrefix = if (parent.isEmpty()) "" else "$parent/"
            if (parent.isNotEmpty() && !childRel.startsWith(expectedPrefix)) {
                resetResponse()
                return
            }
            val remainder = if (parent.isEmpty()) childRel else childRel.removePrefix(expectedPrefix)
            if (remainder.isEmpty() || remainder.contains('/')) {
                // Self or nested deeper than depth-1 noise.
                resetResponse()
                return
            }
            out += RemoteChild(
                name = remainder,
                isDirectory = isCollection,
                path = remainder,
                size = if (isCollection) 0L else contentLength.coerceAtLeast(0L),
                lastModifiedMs = lastModifiedMs.coerceAtLeast(0L),
                createdAtMs = createdAtMs,
                hidden = hiddenFlag || remainder.startsWith('.'),
                readOnly = false,
            )
            resetResponse()
        }

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val local = parser.name?.substringAfterLast(':').orEmpty()
                    when {
                        local.equals("response", ignoreCase = true) -> {
                            inResponse = true
                            resetResponse()
                        }
                        inResponse && local.equals("href", ignoreCase = true) -> {
                            href = parser.nextText().trim()
                        }
                        inResponse && local.equals("displayname", ignoreCase = true) -> {
                            displayName = parser.nextText().trim()
                        }
                        inResponse && local.equals("getcontentlength", ignoreCase = true) -> {
                            contentLength = parser.nextText().trim().toLongOrNull() ?: 0L
                        }
                        inResponse && local.equals("creationdate", ignoreCase = true) -> {
                            val date = parser.nextText().trim()
                            createdAtMs = runCatching { java.time.Instant.parse(date).toEpochMilli() }.getOrElse { parseHttpDateMs(date) }
                        }
                        inResponse && local.equals("getlastmodified", ignoreCase = true) -> {
                            lastModifiedMs = parseHttpDateMs(parser.nextText().trim())
                        }
                        inResponse && local.equals("ishidden", ignoreCase = true) -> {
                            val text = parser.nextText().trim()
                            hiddenFlag = text == "1" || text.equals("true", ignoreCase = true)
                        }
                        inResponse && local.equals("resourcetype", ignoreCase = true) -> {
                            inResourceType = true
                        }
                        inResourceType && local.equals("collection", ignoreCase = true) -> {
                            isCollection = true
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val local = parser.name?.substringAfterLast(':').orEmpty()
                    when {
                        local.equals("resourcetype", ignoreCase = true) -> inResourceType = false
                        local.equals("response", ignoreCase = true) && inResponse -> {
                            finishResponse()
                            inResponse = false
                        }
                    }
                }
            }
            event = parser.next()
        }
        return out.distinctBy { it.name }
    }

    /** RFC 1123 / HTTP-date for DAV:getlastmodified → epoch ms, or 0. */
    private fun parseHttpDateMs(raw: String): Long {
        if (raw.isBlank()) return 0L
        // Instant.parse handles ISO-8601 some servers send; HTTP-date via SimpleDateFormat fallbacks.
        runCatching { return java.time.Instant.parse(raw).toEpochMilli() }
        val patterns = arrayOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy",
        )
        for (p in patterns) {
            val ms = runCatching {
                java.text.SimpleDateFormat(p, java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("GMT")
                    isLenient = true
                }.parse(raw)?.time
            }.getOrNull()
            if (ms != null && ms > 0L) return ms
        }
        return 0L
    }

    private fun decodeHref(href: String): String = try {
        URLDecoder.decode(href.replace("+", "%2B"), Charsets.UTF_8.name())
    } catch (_: Exception) {
        href
    }

    internal fun resolveHref(base: Url, href: String): Url = try {
        buildHrefUrl(base, href)
    } catch (e: Exception) {
        logcat(e)
        // A stray '%' the server left unencoded is the other way this build() call throws.
        // Escape those and retry once so the entry still lands in the listing rather than
        // being dropped (which used to hide whole files from the folder).
        runCatching { buildHrefUrl(base, escapeStrayPercents(href)) }.getOrDefault(base)
    }

    private fun buildHrefUrl(base: Url, href: String): Url = if (href.startsWith("http://") || href.startsWith("https://")) {
        Url(href)
    } else {
        URLBuilder().takeFrom(base).apply {
            if (href.startsWith('/')) {
                encodedPath = href
            } else {
                val parent = encodedPath.trimEnd('/').substringBeforeLast('/', missingDelimiterValue = "")
                val path = if (parent.isEmpty()) "/$href" else "$parent/$href"
                encodedPath = path
            }
        }.build()
    }

    /** `%` not followed by two hex digits — a literal percent left unencoded by the server. */
    private fun escapeStrayPercents(href: String): String = STRAY_PERCENT.replace(href, "%25")

    private fun decodedPathSegments(url: Url): List<String> = url.encodedPath
        .trim('/')
        .takeIf { it.isNotEmpty() }
        ?.split('/')
        ?.map { decodeHref(it) }
        .orEmpty()

    internal fun sameCollection(a: Url, b: Url): Boolean = a.host.equals(b.host, ignoreCase = true) && decodedPathSegments(a) == decodedPathSegments(b)

    internal fun relativeFromRoot(root: Url, abs: Url): String? {
        if (!abs.host.equals(root.host, ignoreCase = true)) return null
        val rootSegs = decodedPathSegments(root)
        val absSegs = decodedPathSegments(abs)
        if (absSegs == rootSegs) return ""
        if (absSegs.size >= rootSegs.size && absSegs.subList(0, rootSegs.size) == rootSegs) {
            return absSegs.subList(rootSegs.size, absSegs.size).joinToString("/")
        }
        return absSegs.joinToString("/")
    }
}

/** `%` that is not followed by two hex digits — see [WebDavClient.resolveHref]. */
private val STRAY_PERCENT = Regex("%(?![0-9A-Fa-f]{2})")
