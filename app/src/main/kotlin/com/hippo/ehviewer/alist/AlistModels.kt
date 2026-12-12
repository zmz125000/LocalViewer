package com.hippo.ehviewer.alist

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AlistApiResponse<T>(
    val code: Int = 0,
    val message: String = "",
    val data: T? = null,
)

@Serializable
data class AlistLoginReq(
    val username: String,
    val password: String,
)

@Serializable
data class AlistLoginData(
    val token: String = "",
)

@Serializable
data class AlistCreateStorageData(
    val id: Long = 0L,
)

@Serializable
data class AlistDriverItem(
    val name: String = "",
    val type: String = "string",
    val default: String = "",
    val options: String = "",
    val required: Boolean = false,
    val help: String = "",
    @SerialName("show_when")
    val showWhen: String = "",
) {
    fun optionList(): List<String> = options
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    /**
     * Evaluates OpenList's `show_when` UI hint, e.g. `auth_mode=token` or
     * `auth_mode=token|client_credentials`. Empty means always shown.
     */
    fun isVisibleFor(values: Map<String, String>): Boolean {
        val expr = showWhen.trim()
        if (expr.isEmpty()) return true
        val eq = expr.indexOf('=')
        if (eq <= 0) return true
        val key = expr.substring(0, eq).trim()
        val allowed = expr.substring(eq + 1).split('|').map { it.trim() }
        val actual = values[key]?.trim().orEmpty()
        return actual in allowed
    }
}

@Serializable
data class AlistDriverConfig(
    val name: String = "",
    @SerialName("local_sort")
    val localSort: Boolean = false,
    @SerialName("only_local")
    val onlyLocal: Boolean = false,
    @SerialName("only_proxy")
    val onlyProxy: Boolean = false,
    @SerialName("no_cache")
    val noCache: Boolean = false,
    @SerialName("no_upload")
    val noUpload: Boolean = false,
    @SerialName("need_ms")
    val needMs: Boolean = false,
    @SerialName("default_root")
    val defaultRoot: String = "",
    @SerialName("check_status")
    val checkStatus: Boolean = false,
    val alert: String = "",
)

@Serializable
data class AlistDriverInfo(
    val common: List<AlistDriverItem> = emptyList(),
    val additional: List<AlistDriverItem> = emptyList(),
    val config: AlistDriverConfig = AlistDriverConfig(),
) {
    internal val webDavPolicies: List<String>
        get() = common.firstOrNull { it.name == "webdav_policy" }?.optionList()
            .orEmpty().ifEmpty { listOf(AlistStorage.WEBDAV_POLICY_NATIVE_PROXY) }

    internal val defaultWebDavPolicy: String
        get() = if (config.name in directDownloadDrivers &&
            common.any { it.name == "webdav_policy" && it.default == AlistStorage.WEBDAV_POLICY_302_REDIRECT } &&
            AlistStorage.WEBDAV_POLICY_302_REDIRECT in webDavPolicies
        ) {
            AlistStorage.WEBDAV_POLICY_302_REDIRECT
        } else {
            AlistStorage.WEBDAV_POLICY_NATIVE_PROXY
        }
}

// These drivers return self-contained download URLs. Other drivers may rely on provider headers
// (115 Cloud), a range adapter, or limits enforced by the server's proxy (AliyundriveOpen).
private val directDownloadDrivers = setOf("Doge", "Dropbox", "MoPan", "Onedrive", "S3", "YandexDisk")

/**
 * The driver schema supplies defaults, required inputs, and AList's optional visibility hints.
 * Providers whose metadata omits an authentication alternative or a mode dependency are handled here.
 */
internal fun AlistDriverInfo.setupFields(values: Map<String, String>): List<AlistDriverItem> {
    val effectiveValues = additional.associate { it.name to it.default } + values
    val modeFields = additional.mapNotNull {
        it.showWhen.takeIf { expr -> '=' in expr }?.substringBefore('=')?.trim()
    }.toSet()
    val sharePoint = effectiveValues["is_sharepoint"].equals("true", ignoreCase = true)
    val onlineApi = effectiveValues["use_online_api"]?.equals("true", ignoreCase = true)

    val providerFields = when (config.name) {
        "115 Cloud", "115 Share" -> setOf("cookie", "qrcode_token")
        "123 Open" -> if ("auth_mode" in effectiveValues) {
            setOf("auth_mode", "refresh_token")
        } else if (!effectiveValues["AccessToken"].isNullOrBlank() || !effectiveValues["RefreshToken"].isNullOrBlank()) {
            setOf("AccessToken", "RefreshToken")
        } else {
            setOf("ClientID", "ClientSecret")
        }
        "139Yun" -> setOf("type", "authorization", "username", "password", "mail_cookies")
        "189CloudPC" -> setOf("login_type", "username", "password", "access_token", "refresh_token")
        "189CloudTV" -> setOf("access_token")
        "AList V3", "OpenList" -> setOf("username", "password", "token", "meta_password")
        "Seafile" -> setOf("username", "password", "token")
        "Cloudreve" -> setOf("username", "password", "cookie")
        "Cloudreve V4" -> setOf("username", "password", "refresh_token", "access_token")
        "Degoo", "KodBox", "360AIYunPan", "Quqi" -> setOf("username", "password", "cookie", "api_key")
        "Doubao", "DoubaoNew", "DoubaoShare" -> setOf("cookie", "authorization")
        "Emby" -> setOf("username", "password", "api_key", "user_id")
        "GitHub Releases" -> setOf("repo_structure")
        "GuangYaPan" -> setOf("phone_number", "send_code", "verify_code", "access_token", "refresh_token")
        "HalalCloudOpen" -> setOf("refresh_token")
        "Lanzou" -> when (effectiveValues["type"]) {
            "account" -> setOf("type", "account", "password")
            "url" -> setOf("type", "shareUrl", "share_password")
            else -> setOf("type", "cookie")
        }
        "Lark" -> setOf("app_id", "app_secret", "refresh_token")
        "Local" -> setOf("root_folder_path")
        "Onedrive" -> if (sharePoint) setOf("region", "site_id") else setOf("region")
        "OnedriveAPP" -> if (sharePoint) setOf("region", "tenant_id", "site_id") else setOf("region", "tenant_id", "email")
        "PikPak" -> setOf("username", "password")
        "QuarkOpen" -> setOf("access_token")
        "QuarkTV", "UCTV" -> setOf("query_token", "refresh_token", "device_id")
        "SFTP" -> setOf("password", "private_key", "passphrase")
        "SMB" -> setOf("password")
        "UrlTree" -> setOf("url_structure")
        "WoPan" -> setOf("refresh_token", "access_token")
        else -> emptySet()
    }

    return additional.filter { item ->
        if (!item.isVisibleFor(effectiveValues)) return@filter false
        when {
            // The metadata marks both Thunder Expert login and signing methods as required.
            "login_type" in effectiveValues && config.name.startsWith("Thunder") -> when (item.name) {
                "login_type" -> true
                "username", "password" -> effectiveValues["login_type"] != "refresh_token"
                "refresh_token" -> effectiveValues["login_type"] == "refresh_token"
                "captcha_sign", "timestamp" -> effectiveValues["sign_type"] == "captcha_sign"
                else -> item.name in modeFields || item.needsSetupValue()
            }
            config.name == "PikPak" && item.name == "refresh_token" -> false
            item.name in providerFields || item.name in modeFields -> true
            config.name == "Onedrive" && item.name == "redirect_uri" -> onlineApi == false
            (item.name == "client_id" || item.name == "client_secret") && onlineApi != null &&
                config.name in customOAuthDrivers -> !onlineApi && item.default.isBlank()
            else -> item.needsSetupValue()
        }
    }
}

private val customOAuthDrivers = setOf(
    "AliyundriveOpen",
    "BaiduNetdisk",
    "Dropbox",
    "GoogleDrive",
    "Onedrive",
    "YandexDisk",
)

private fun AlistDriverItem.needsSetupValue(): Boolean = required && default.isBlank() && !type.equals("bool", ignoreCase = true)

@Serializable
data class AlistStoragePage(
    val content: List<AlistStorage> = emptyList(),
    val total: Int = 0,
)

@Serializable
data class AlistStorage(
    val id: Long = 0L,
    @SerialName("mount_path")
    val mountPath: String = "",
    val order: Int = 0,
    val driver: String = "",
    @SerialName("cache_expiration")
    val cacheExpiration: Int = 30,
    val status: String = "",
    val addition: String = "{}",
    val remark: String = "",
    val disabled: Boolean = false,
    @SerialName("disable_index")
    val disableIndex: Boolean = false,
    @SerialName("enable_sign")
    val enableSign: Boolean = false,
    @SerialName("order_by")
    val orderBy: String = "",
    @SerialName("order_direction")
    val orderDirection: String = "",
    @SerialName("extract_folder")
    val extractFolder: String = "",
    @SerialName("web_proxy")
    val webProxy: Boolean = false,
    @SerialName("webdav_policy")
    val webdavPolicy: String = WEBDAV_POLICY_NATIVE_PROXY,
    @SerialName("proxy_range")
    val proxyRange: Boolean = false,
    @SerialName("down_proxy_url")
    val downProxyUrl: String = "",
    @SerialName("down_proxy_sign")
    val downProxySign: Boolean = true,
) {
    val displayLabel: String
        get() = mountPath.trim().trim('/').ifBlank { driver.ifBlank { "OpenList" } }

    companion object {
        const val WEBDAV_POLICY_NATIVE_PROXY = "native_proxy"
        const val WEBDAV_POLICY_302_REDIRECT = "302_redirect"
        const val WEBDAV_POLICY_USE_PROXY_URL = "use_proxy_url"
    }
}

sealed interface AlistServerState {
    data object Unavailable : AlistServerState
    data object Stopped : AlistServerState
    data object Starting : AlistServerState
    data class Running(val port: Int, val version: String) : AlistServerState
    data class Error(val message: String) : AlistServerState
}
