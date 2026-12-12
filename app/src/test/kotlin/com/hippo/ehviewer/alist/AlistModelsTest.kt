package com.hippo.ehviewer.alist

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.ui.screen.encodeAdditionJson
import com.hippo.ehviewer.ui.screen.parseAdditionMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlistModelsTest {
    @Test
    fun defaultWebDavPolicyRequiresADirectDownloadDriverAndServerSupport() {
        val redirect = AlistStorage.WEBDAV_POLICY_302_REDIRECT
        val native = AlistStorage.WEBDAV_POLICY_NATIVE_PROXY
        val policy = AlistDriverItem(name = "webdav_policy", options = "$redirect,$native", default = redirect)
        val direct = AlistDriverInfo(common = listOf(policy), config = AlistDriverConfig(name = "MoPan"))

        assertEquals(redirect, direct.defaultWebDavPolicy)
        assertEquals(native, direct.copy(config = AlistDriverConfig(name = "115 Cloud")).defaultWebDavPolicy)
        assertEquals(native, direct.copy(config = AlistDriverConfig(name = "AliyundriveOpen")).defaultWebDavPolicy)
        assertEquals(native, direct.copy(common = listOf(policy.copy(default = native))).defaultWebDavPolicy)
        assertEquals(native, direct.copy(common = listOf(policy.copy(options = native))).defaultWebDavPolicy)
        assertEquals(native, direct.copy(common = emptyList()).defaultWebDavPolicy)
    }

    @Test
    fun showWhenVisibilityRules() {
        val always = AlistDriverItem(name = "root_folder_id", showWhen = "")
        assertTrue(always.isVisibleFor(emptyMap()))

        val single = AlistDriverItem(name = "token", showWhen = "auth_mode=token")
        assertTrue(single.isVisibleFor(mapOf("auth_mode" to "token")))
        assertFalse(single.isVisibleFor(mapOf("auth_mode" to "oauth")))

        val multi = AlistDriverItem(name = "client_id", showWhen = "auth_mode=token|client_credentials")
        assertTrue(multi.isVisibleFor(mapOf("auth_mode" to "token")))
        assertTrue(multi.isVisibleFor(mapOf("auth_mode" to "client_credentials")))
        assertFalse(multi.isVisibleFor(mapOf("auth_mode" to "none")))
    }

    @Test
    fun additionJsonRoundTripPreservesTypes() {
        val items = listOf(
            AlistDriverItem(name = "root_folder_id", type = "string", default = "root"),
            AlistDriverItem(name = "chunk_size", type = "number", default = "5"),
            AlistDriverItem(name = "use_proxy", type = "bool", default = "false"),
            AlistDriverItem(name = "limit_rate", type = "float", default = "1.5"),
        )
        val encoded = encodeAdditionJson(
            items = items,
            values = mapOf(
                "root_folder_id" to "abc123",
                "chunk_size" to "16",
                "use_proxy" to "true",
                "legacy_extra" to "keep",
                "provider_state" to """{"access":42}""",
            ),
            originalAddition = """{"provider_state":{"access":42}}""",
        )
        assertTrue(encoded.contains("\"chunk_size\":16"))
        assertTrue(encoded.contains("\"use_proxy\":true"))
        assertTrue(encoded.contains("\"limit_rate\":1.5"))
        assertTrue(encoded.contains("\"provider_state\":{\"access\":42}"))
        val parsed = parseAdditionMap(encoded)
        assertEquals("abc123", parsed["root_folder_id"])
        assertEquals("16", parsed["chunk_size"])
        assertEquals("true", parsed["use_proxy"])
        assertEquals("keep", parsed["legacy_extra"])
    }

    @Test
    fun setupFieldsKeepCredentialsAndSkipDriverDefaults() {
        val root = AlistDriverItem(name = "root_folder_id", required = true, default = "0")
        val access = AlistDriverItem(name = "access_token", required = true)
        val refresh = AlistDriverItem(name = "refresh_token", required = true)
        val cookie = AlistDriverItem(name = "cookie")
        val qr = AlistDriverItem(name = "qrcode_token")
        val open = AlistDriverInfo(additional = listOf(root, access, refresh), config = AlistDriverConfig(name = "115 Open"))
        val cloud = AlistDriverInfo(additional = listOf(root, cookie, qr), config = AlistDriverConfig(name = "115 Cloud"))

        assertEquals(listOf(access, refresh), open.setupFields(emptyMap()))
        assertEquals(listOf(cookie, qr), cloud.setupFields(emptyMap()))
    }

    @Test
    fun setupFieldsUseTheSelectedAuthenticationMode() {
        val mode = AlistDriverItem(name = "auth_mode", type = "select", default = "client_credentials")
        val clientId = AlistDriverItem(name = "client_id", required = true, showWhen = "auth_mode=client_credentials")
        val access = AlistDriverItem(name = "access_token", required = true, showWhen = "auth_mode=token")
        val auth = AlistDriverInfo(additional = listOf(mode, clientId, access))
        assertEquals(listOf(mode, clientId), auth.setupFields(emptyMap()))
        assertEquals(listOf(mode, access), auth.setupFields(mapOf("auth_mode" to "token")))
    }

    @Test
    fun setupFieldsShowCustomOAuthCredentialsWhenOnlineApiIsDisabled() {
        val online = AlistDriverItem(name = "use_online_api", type = "bool", default = "true")
        val refresh = AlistDriverItem(name = "refresh_token", required = true)
        val clientId = AlistDriverItem(name = "client_id")
        val clientSecret = AlistDriverItem(name = "client_secret")
        val google = AlistDriverInfo(
            additional = listOf(online, refresh, clientId, clientSecret),
            config = AlistDriverConfig(name = "GoogleDrive"),
        )
        assertEquals(listOf(refresh), google.setupFields(emptyMap()))
        assertEquals(listOf(refresh, clientId, clientSecret), google.setupFields(mapOf("use_online_api" to "false")))
    }

    @Test
    fun alistSourceIdentification() {
        val alist = WebDavSourceEntity(
            id = 1,
            displayName = "OneDrive",
            baseUrl = "http://127.0.0.1/dav/",
            pathPrefix = "OneDrive",
            username = "admin",
            addedAt = 0L,
            alistStorageId = 17L,
        )
        val regular = WebDavSourceEntity(
            id = 2,
            displayName = "NAS",
            baseUrl = "https://nas.local:5006/dav",
            pathPrefix = "",
            username = "admin",
            addedAt = 0L,
        )
        val manualLoopback = alist.copy(baseUrl = "http://127.0.0.1:15244/dav/", alistStorageId = null)
        assertTrue(AlistWebDavBridge.isAlistSource(alist))
        assertFalse(AlistWebDavBridge.isAlistSource(regular))
        assertFalse(AlistWebDavBridge.isAlistSource(manualLoopback))
    }
}
