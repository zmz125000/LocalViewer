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
        )
        val encoded = encodeAdditionJson(
            items = items,
            values = mapOf(
                "root_folder_id" to "abc123",
                "chunk_size" to "16",
                "use_proxy" to "true",
                "legacy_extra" to "keep",
            ),
        )
        assertTrue(encoded.contains("\"chunk_size\":16"))
        assertTrue(encoded.contains("\"use_proxy\":true"))
        val parsed = parseAdditionMap(encoded)
        assertEquals("abc123", parsed["root_folder_id"])
        assertEquals("16", parsed["chunk_size"])
        assertEquals("true", parsed["use_proxy"])
        assertEquals("keep", parsed["legacy_extra"])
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
