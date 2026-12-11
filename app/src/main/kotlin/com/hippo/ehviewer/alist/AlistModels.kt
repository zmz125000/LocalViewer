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
)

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
