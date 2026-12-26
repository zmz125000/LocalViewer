package com.hippo.ehviewer.easytier

import android.content.Context
import android.content.Intent
import android.net.InetAddresses
import android.net.IpPrefix
import android.net.TrafficStats
import androidx.core.content.ContextCompat
import com.hippo.ehviewer.webdav.WebDavClient
import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousSocketChannel
import java.util.concurrent.TimeUnit

internal object EasyTierProxy {
    private const val PROXY_STARTUP_TRAFFIC_TAG = 0x455450 // "ETP"

    private data class Session(
        val endpoint: InetSocketAddress,
        val virtualNetwork: IpPrefix,
        val reportedIpv4: String? = null,
        val advertised: Set<String> = emptySet(),
        val routes: Set<IpPrefix> = setOf(virtualNetwork),
    )

    @Volatile
    private var session: Session? = null
    val active get() = session != null

    fun allocate(): InetSocketAddress = withStartupTrafficTag {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use {
            it.localSocketAddress as InetSocketAddress
        }
    }

    private inline fun <T> withStartupTrafficTag(block: () -> T): T {
        val previousTag = TrafficStats.getThreadStatsTag()
        TrafficStats.setThreadStatsTag(PROXY_STARTUP_TRAFFIC_TAG)
        try {
            return block()
        } finally {
            if (previousTag == -1) TrafficStats.clearThreadStatsTag() else TrafficStats.setThreadStatsTag(previousTag)
        }
    }

    @Synchronized
    fun start(context: Context, endpoint: InetSocketAddress, ipv4: String) {
        session = Session(endpoint, IpPrefix(InetAddresses.parseNumericAddress(ipv4.ifBlank { "10.0.0.1" }), 24))
        ContextCompat.startForegroundService(context, Intent(context, EasyTierProxyService::class.java))
    }

    fun awaitReady(endpoint: InetSocketAddress) = withStartupTrafficTag {
        // Native instance startup is asynchronous. Verify the portal before publishing routes.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (session?.endpoint == endpoint) {
            try {
                Socket().use {
                    it.connect(endpoint, 500)
                    it.soTimeout = 500
                    it.getOutputStream().write(greeting)
                    checkGreeting(DataInputStream(it.getInputStream()).readUnsignedShort())
                }
                return@withStartupTrafficTag
            } catch (e: IOException) {
                if (System.nanoTime() >= deadline) throw e
                Thread.sleep(100)
            }
        }
        throw IOException("EasyTier proxy stopped during startup")
    }

    @Synchronized
    fun stop(context: Context) {
        if (!active) return
        session = null
        context.stopService(Intent(context, EasyTierProxyService::class.java))
    }

    @Synchronized
    fun updateRoutes(ipv4: String?, advertised: List<String>) {
        val current = session ?: return
        val prefixes = advertised.toSet()
        if (current.reportedIpv4 == ipv4 && current.advertised == prefixes) return
        val routes = prefixes.mapNotNullTo(mutableSetOf(), ::parsePrefix)
        routes.add(ipv4?.let(::parsePrefix) ?: current.virtualNetwork)
        session = current.copy(reportedIpv4 = ipv4, advertised = prefixes, routes = routes)
        if (routes != current.routes) WebDavClient.onMediaRouteChanged()
    }

    private fun parsePrefix(cidr: String): IpPrefix? = runCatching {
        val address = InetAddresses.parseNumericAddress(cidr.substringBefore('/').trim())
        IpPrefix(address, cidr.substringAfter('/', "24").toInt())
    }.getOrNull()

    fun endpointFor(address: InetAddress?): InetSocketAddress? {
        val current = session ?: return null
        if (address !is Inet4Address || address.isLoopbackAddress) return null
        return current.endpoint.takeIf { current.routes.any { it.contains(address) } }
    }

    fun socket(): Socket = if (!active) {
        Socket()
    } else {
        object : Socket() {
            private var destination: InetSocketAddress? = null

            override fun getRemoteSocketAddress(): SocketAddress? = destination ?: super.getRemoteSocketAddress()

            override fun connect(endpoint: SocketAddress, timeout: Int) {
                val target = endpoint as? InetSocketAddress
                val proxy = endpointFor(target?.address)
                if (proxy == null || target == null) return super.connect(endpoint, timeout)
                super.connect(proxy, timeout)
                val original = soTimeout
                try {
                    soTimeout = timeout.takeIf { it > 0 } ?: 15000
                    val input = DataInputStream(getInputStream())
                    handshake(target, { getOutputStream().write(it) }, { ByteArray(it).also(input::readFully) })
                    destination = target
                } finally {
                    soTimeout = original
                }
            }
        }
    }

    fun handshake(channel: AsynchronousSocketChannel, target: InetSocketAddress, timeoutMs: Long) {
        fun transfer(bytes: ByteArray, write: Boolean) {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                val operation = if (write) channel.write(buffer) else channel.read(buffer)
                if (operation.get(timeoutMs, TimeUnit.MILLISECONDS) < 0) throw IOException("EasyTier SOCKS closed")
            }
        }
        handshake(target, { transfer(it, true) }, { ByteArray(it).also { bytes -> transfer(bytes, false) } })
    }

    private val greeting = byteArrayOf(5, 1, 0)

    private fun checkGreeting(value: Int) {
        if (value != 0x0500) throw IOException("EasyTier SOCKS negotiation failed")
    }

    internal fun handshake(target: InetSocketAddress, write: (ByteArray) -> Unit, read: (Int) -> ByteArray) {
        write(greeting)
        checkGreeting(ByteBuffer.wrap(read(2)).short.toInt())
        write(byteArrayOf(5, 1, 0, 1) + target.address.address + byteArrayOf((target.port ushr 8).toByte(), target.port.toByte()))
        val reply = read(4)
        if (reply[0].toInt() != 5 || reply[1].toInt() != 0) throw IOException("EasyTier SOCKS connect failed (${reply[1]})")
        val length = when (reply[3].toInt()) {
            1 -> 4
            3 -> read(1)[0].toInt() and 255
            4 -> 16
            else -> throw IOException("Invalid EasyTier SOCKS address")
        }
        read(length + 2)
    }
}
