package com.hippo.ehviewer.alist

import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal enum class CloudDriveAuthorization {
    Aliyun,
    AliyunTv,
    Cloud115,
    ;

    fun managesField(name: String): Boolean = when (this) {
        Aliyun, AliyunTv -> name in setOf("refresh_token", "use_online_api", "api_url_address", "oauth_token_url", "client_id", "client_secret")
        Cloud115 -> name == "qrcode_token" || name == "cookie"
    }

    fun credentials(token: String, driver: AlistDriverInfo): Map<String, String> = when (this) {
        Aliyun, AliyunTv -> buildMap {
            put("refresh_token", token)
            for (item in driver.additional) {
                when (item.name) {
                    "api_url_address", "oauth_token_url" -> put(item.name, "$TOKEN_ORIGIN/alicloud/renewapi")
                    "use_online_api" -> put(item.name, "true")
                    "client_id", "client_secret" -> put(item.name, "")
                }
            }
        }
        Cloud115 -> mapOf("qrcode_token" to token)
    }
}

internal fun AlistDriverInfo.automaticAuthorization(values: Map<String, String>): CloudDriveAuthorization? = when (config.name) {
    "AliyundriveOpen" -> when (values["alipan_type"]) {
        "alipanTV" -> CloudDriveAuthorization.AliyunTv
        else -> CloudDriveAuthorization.Aliyun
    }
    "115 Cloud", "115 Share" -> CloudDriveAuthorization.Cloud115
    else -> null
}

// APIPages also supports browser sign-in for drivers that cannot return credentials to the app.
internal val AlistDriverInfo.supportsTokenPage: Boolean
    get() = config.name in tokenPageDrivers

private val tokenPageDrivers = setOf(
    "115 Cloud",
    "115 Open",
    "115 Share",
    "123 Open",
    "Aliyundrive",
    "AliyundriveOpen",
    "AliyundriveShare",
    "BaiduNetdisk",
    "Dropbox",
    "GoogleDrive",
    "Onedrive",
    "QuarkOpen",
    "YandexDisk",
)

internal enum class CloudDriveQrStatus { Waiting, Scanned, Expired, Failed }

internal suspend fun authorizeCloudDrive(
    authorization: CloudDriveAuthorization,
    onQr: (String) -> Unit,
    onStatus: (CloudDriveQrStatus) -> Unit,
): String? {
    // APIPages stores the selected Aliyun OAuth client in cookies for the callback.
    val client = tokenClient.newBuilder().cookieJar(AuthorizationCookies()).build()
    val token = withTimeoutOrNull(180_000L) {
        when (authorization) {
            CloudDriveAuthorization.Aliyun, CloudDriveAuthorization.AliyunTv -> {
                val driver = if (authorization == CloudDriveAuthorization.AliyunTv) "alicloud_tv" else "alicloud_qr"
                val qrRequest = tokenUrl("alicloud/requests").newBuilder()
                    .addQueryParameter("driver_txt", driver)
                    .addQueryParameter("server_use", "true")
                    .addQueryParameter("_", UUID.randomUUID().toString())
                    .build()
                val (code, response) = client.request(qrRequest)
                if (code != 200) throw IOException()
                val qr = Json.parseToJsonElement(response).jsonObject
                val session = qr.string("sid") ?: throw IOException()
                onQr(qr.string("text") ?: throw IOException())
                val callback = tokenUrl("alicloud/callback").newBuilder()
                    .addQueryParameter("grant_type", "authorization_code")
                    .addQueryParameter("code", session)
                    .addQueryParameter("sid", session)
                    .addQueryParameter("server_use", "true")
                    .build()
                pollForToken(onStatus) {
                    val (status, body) = client.request(callback)
                    aliyunQrResult(status, body)
                }
            }
            CloudDriveAuthorization.Cloud115 -> authorize115(client, onQr, onStatus)
        }
    }
    if (token == null) onStatus(CloudDriveQrStatus.Expired)
    return token
}

private suspend fun authorize115(
    client: OkHttpClient,
    onQr: (String) -> Unit,
    onStatus: (CloudDriveQrStatus) -> Unit,
): String? {
    val qrUrl = tokenUrl("115cloud_qr/get_qr").newBuilder()
        .addQueryParameter("_", UUID.randomUUID().toString())
        .build()
    val (code, response) = client.request(qrUrl)
    var direct = code in 500..599
    val qr = if (direct) {
        // APIPages proxies the provider's two QR endpoints. Use the same provider
        // endpoint when the relay returns a server error.
        val (providerCode, providerResponse) = client.request(qr115Url("api/1.0/web/1.0/token"))
        if (providerCode != 200) throw IOException()
        Json.parseToJsonElement(providerResponse).jsonObject["data"]?.jsonObject ?: throw IOException()
    } else {
        if (code != 200) throw IOException()
        Json.parseToJsonElement(response).jsonObject
    }
    val uid = qr.string("uid") ?: throw IOException()
    val statusUrl = qr115Url("get/status/").newBuilder()
        .addQueryParameter("uid", uid)
        .addQueryParameter("time", qr.string("time") ?: throw IOException())
        .addQueryParameter("sign", qr.string("sign") ?: throw IOException())
        .addQueryParameter("_", qr.string("_") ?: (System.currentTimeMillis() / 1000L).toString())
        .build()
    onQr(qr.string("qrcode") ?: throw IOException())
    val challenge = qr.toString().toRequestBody(jsonMediaType)
    return pollForToken(onStatus) {
        try {
            if (!direct) {
                val (status, body) = client.request(tokenUrl("115cloud_qr/check_status"), challenge)
                if (status == 200) return@pollForToken cloud115QrResult(body, uid)
                if (status !in 500..599) throw IOException()
                direct = true
            }
            val (status, body) = client.request(statusUrl)
            if (status != 200) throw IOException()
            cloud115ProviderQrResult(body, uid)
        } catch (_: InterruptedIOException) {
            // 115 holds the request open while waiting for the scan.
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting)
        }
    }
}

internal sealed interface CloudDriveQrResult {
    data class Progress(val status: CloudDriveQrStatus) : CloudDriveQrResult
    data class Authorized(val token: String) : CloudDriveQrResult
}

internal fun aliyunQrResult(status: Int, body: String): CloudDriveQrResult {
    val result = Json.parseToJsonElement(body).jsonObject
    val message = result.string("text")
    return when {
        status == 200 -> result.string("refresh_token")?.let(CloudDriveQrResult::Authorized)
            ?: CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed)
        status == 202 || status == 401 && message == "Login failed:WaitLogin" ->
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting)
        status == 401 && message == "Login failed:ScanSuccess" ->
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Scanned)
        status == 401 && message == "Login failed:QRCodeExpired" ->
            CloudDriveQrResult.Progress(CloudDriveQrStatus.Expired)
        else -> CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed)
    }
}

internal fun cloud115QrResult(body: String, uid: String): CloudDriveQrResult = when (body.trim()) {
    "0" -> CloudDriveQrResult.Progress(CloudDriveQrStatus.Waiting)
    "1" -> CloudDriveQrResult.Progress(CloudDriveQrStatus.Scanned)
    "2" -> CloudDriveQrResult.Authorized(uid)
    "-1" -> CloudDriveQrResult.Progress(CloudDriveQrStatus.Expired)
    else -> CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed)
}

internal fun cloud115ProviderQrResult(body: String, uid: String): CloudDriveQrResult {
    val response = Json.parseToJsonElement(body).jsonObject
    if (response.string("state") !in setOf("1", "true")) {
        return CloudDriveQrResult.Progress(CloudDriveQrStatus.Failed)
    }
    // The long poll can return a successful heartbeat without a status.
    val status = (response["data"] as? JsonObject)?.string("status") ?: "0"
    return cloud115QrResult(status, uid)
}

private suspend fun pollForToken(
    onStatus: (CloudDriveQrStatus) -> Unit,
    poll: suspend () -> CloudDriveQrResult,
): String? {
    while (true) {
        delay(2_000)
        when (val result = poll()) {
            is CloudDriveQrResult.Authorized -> return result.token
            is CloudDriveQrResult.Progress -> {
                if (result.status == CloudDriveQrStatus.Failed) throw IOException()
                if (result.status == CloudDriveQrStatus.Expired) return null
                onStatus(result.status)
            }
        }
    }
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)

private const val TOKEN_ORIGIN = "https://api.oplist.org"
internal const val OPENLIST_TOKEN_PAGE = "$TOKEN_ORIGIN/"
private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
private val tokenClient = OkHttpClient.Builder()
    .retryOnConnectionFailure(false)
    .followRedirects(false)
    .followSslRedirects(false)
    .callTimeout(40, TimeUnit.SECONDS)
    .build()

private fun tokenUrl(path: String): HttpUrl = "$TOKEN_ORIGIN/$path".toHttpUrl()

private fun qr115Url(path: String): HttpUrl = "https://qrcodeapi.115.com/$path".toHttpUrl()

private suspend fun OkHttpClient.request(url: HttpUrl, body: RequestBody? = null): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
    val request = Request.Builder()
        .url(url)
        .cacheControl(CacheControl.FORCE_NETWORK)
        .header("Accept", "application/json, text/plain")
        .apply { if (body != null) post(body) }
        .build()
    val call = newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                val result = runCatching { it.code to it.peekBody(65_536).string() }
                continuation.resumeWith(result)
            }
        }
    })
}

private class AuthorizationCookies : CookieJar {
    private val cookies = mutableMapOf<String, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        for (cookie in cookies) {
            if (cookie.name == "driver_txt" || cookie.name == "server_use") this.cookies[cookie.name] = cookie
        }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.values.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
}
