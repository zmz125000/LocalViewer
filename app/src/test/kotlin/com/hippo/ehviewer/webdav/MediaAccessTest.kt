package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaAccessTest {
    private val local = WebDavSourceEntity(
        id = 42,
        displayName = "Music",
        baseUrl = "http://192.168.1.3/music/#navidrome",
        addedAt = 0,
    )

    @Test
    fun explicitBrowserAccessDoesNotAuthorizeHistoryOrSurviveNetworkChange() = runBlocking {
        suspend fun read(source: WebDavSourceEntity) = runCatching {
            AlternateMediaRoute.execute(source, automatic = { false }) { it.host }
        }
        assertTrue(read(local).exceptionOrNull() is MediaPolicyError)
        MediaAccess.open(local)
        val session = requireNotNull(MediaAccess.consume(local.id))
        try {
            session.attach(local)
            assertEquals("192.168.1.3", read(local).getOrThrow())
            assertTrue(read(local.copy()).exceptionOrNull() is MediaPolicyError)
            val changed = local.copy(username = "someone else")
            session.attach(changed)
            assertTrue(read(changed).exceptionOrNull() is MediaPolicyError)
            val stream = local.copy()
            MediaAccess.handOffPlayback(stream)
            session.close()
            assertEquals("192.168.1.3", read(stream).getOrThrow())
            assertTrue(read(local).exceptionOrNull() is MediaPolicyError)
            assertTrue(read(stream.copy()).exceptionOrNull() is MediaPolicyError)
            MediaAccess.reset()
            assertTrue(read(stream).exceptionOrNull() is MediaPolicyError)
            session.attach(local)
            assertTrue(read(local).exceptionOrNull() is MediaPolicyError)
        } finally {
            session.close()
        }
    }

    @Test
    fun automaticRequestsSkipHttpAndNeverDowngradeHttps() = runBlocking {
        val remote = "https://music.example/"
        val mixed = local.copy(alternateServerUrl = remote)
        assertEquals(remote, AlternateMediaRoute.execute(mixed, approval = { true }, automatic = { false }, probe = { _, _ -> }) { it.toString() })
        assertTrue(
            runCatching {
                AlternateMediaRoute.execute(mixed, approval = { false }, automatic = { false }) { error("unapproved") }
            }.exceptionOrNull() is MediaPolicyError,
        )
        val secure = local.copy(baseUrl = "$remote#navidrome", alternateServerUrl = local.finRoot.toString())
        val hosts = mutableListOf<String>()
        runCatching {
            AlternateMediaRoute.execute(secure, approval = { true }, automatic = { true }, probe = { _, _ -> }) {
                hosts += it.host
                throw SocketTimeoutException()
            }
        }
        assertEquals(listOf("music.example"), hosts)
        AlternateMediaRoute.invalidate()
    }

    @Test
    fun onlyLocalAddressesAreEligibleForCleartext() {
        for (address in listOf("127.0.0.1", "10.0.0.1", "192.168.0.1", "fd00::1", "::1")) {
            assertTrue(InetAddress.getByName(address).localMediaAddress())
        }
        for (address in listOf("8.8.8.8", "2001:db8::1", "0.0.0.0")) {
            assertFalse(InetAddress.getByName(address).localMediaAddress())
        }
    }

    @Test
    fun failoverRequiresTransientTransportOrGatewayFailure() {
        assertTrue(alternateMediaFailure(SocketTimeoutException()))
        assertTrue(alternateMediaFailure(MediaServerHttpError(503)))
        assertFalse(alternateMediaFailure(IOException()))
        assertFalse(alternateMediaFailure(SSLHandshakeException("certificate")))
        for (status in listOf(401, 403, 404, 429)) assertFalse(alternateMediaFailure(MediaServerHttpError(status)))
    }

    @Test
    fun directGrantAuthorizesReaderAndPlayerWithoutImplicitHttpToggle() = runBlocking {
        MediaAccess.reset()
        val opened = local.copy()
        assertTrue(
            runCatching {
                AlternateMediaRoute.execute(opened, automatic = { false }) { it.host }
            }.exceptionOrNull() is MediaPolicyError,
        )
        MediaAccess.grant(opened)
        assertEquals("192.168.1.3", AlternateMediaRoute.execute(opened, automatic = { false }) { it.host })
        // Other instances (e.g. background history cover loads) remain blocked.
        assertTrue(
            runCatching {
                AlternateMediaRoute.execute(opened.copy(), automatic = { false }) { it.host }
            }.exceptionOrNull() is MediaPolicyError,
        )
        MediaAccess.reset()
    }
}
