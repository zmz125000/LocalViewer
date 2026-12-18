package com.hippo.ehviewer.easytier

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousSocketChannel
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EasyTierProxyTest {
    @Test
    fun proxyIsDefaultAndListenerIsNeverPersisted() {
        assertTrue(EasyTierTomlCodec.parseConfig(EasyTierTomlCodec.defaultToml()).proxyMode)
        val saved = EasyTierTomlCodec.build(EasyTierConfigUiState(proxyMode = true))
        assertTrue(EasyTierTomlCodec.parseConfig(saved).proxyMode)
        assertFalse(saved.contains("socks5_proxy"))
    }

    @Test
    fun savedVpnModeSurvivesReload() {
        val saved = EasyTierTomlCodec.build(EasyTierConfigUiState(proxyMode = false))
        assertFalse(EasyTierTomlCodec.parseConfig(saved).proxyMode)
    }

    @Test
    fun connectConsumesOnlyTheSocksReply() {
        val input = DataInputStream(ByteArrayInputStream(byteArrayOf(5, 0, 5, 0, 0, 1, 127, 0, 0, 1, 1, 2, 42)))
        val writes = mutableListOf<ByteArray>()
        EasyTierProxy.handshake(InetSocketAddress("10.0.0.42", 445), { writes.add(it) }, { ByteArray(it).also(input::readFully) })
        assertArrayEquals(byteArrayOf(5, 1, 0), writes[0])
        assertArrayEquals(byteArrayOf(5, 1, 0, 1, 10, 0, 0, 42, 1, 0xbd.toByte()), writes[1])
        assertEquals(42, input.read())
    }

    @Test
    fun asyncSmbHandshakePreservesFirstPayloadByte() {
        ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { listener ->
            AsynchronousSocketChannel.open().use { channel ->
                channel.connect(listener.localSocketAddress).get(3, TimeUnit.SECONDS)
                listener.accept().use { peer ->
                    peer.soTimeout = 3000
                    peer.getOutputStream().write(byteArrayOf(5, 0, 5, 0, 0, 1, 127, 0, 0, 1, 0, 0, 42))
                    EasyTierProxy.handshake(channel, InetSocketAddress("10.0.0.42", 445), 3000)
                    val request = ByteArray(13)
                    DataInputStream(peer.getInputStream()).readFully(request)
                    assertArrayEquals(byteArrayOf(5, 1, 0, 5, 1, 0, 1, 10, 0, 0, 42, 1, 0xbd.toByte()), request)
                    val payload = ByteBuffer.allocate(1)
                    assertEquals(1, channel.read(payload).get(3, TimeUnit.SECONDS).toInt())
                    assertEquals(42, payload.get(0).toInt())
                }
            }
        }
    }

    @Test(expected = IOException::class)
    fun refusedConnectionFailsBeforeProtocolTraffic() {
        val input = DataInputStream(ByteArrayInputStream(byteArrayOf(5, 0, 5, 5, 0, 1)))
        EasyTierProxy.handshake(InetSocketAddress("10.0.0.42", 443), {}, { ByteArray(it).also(input::readFully) })
    }
}
