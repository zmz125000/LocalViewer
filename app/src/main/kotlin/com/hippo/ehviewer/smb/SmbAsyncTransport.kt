package com.hippo.ehviewer.smb

import android.net.InetAddresses
import android.net.TrafficStats
import com.ehviewer.core.util.logcat
import com.hierynomus.protocol.transport.PacketHandlers
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.protocol.transport.TransportLayer
import com.hierynomus.smb.SMBPacket
import com.hierynomus.smb.SMBPacketData
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.transport.TransportLayerFactory
import com.hierynomus.smbj.transport.tcp.async.AsyncDirectTcpTransport
import com.hierynomus.smbj.transport.tcp.async.AsyncPacketReader
import com.hippo.ehviewer.easytier.EasyTierHooks
import com.hippo.ehviewer.util.LocalNetworkPermission
import java.io.IOException
import java.net.InetSocketAddress
import java.net.StandardSocketOptions
import java.nio.channels.AsynchronousChannelGroup
import java.nio.channels.AsynchronousSocketChannel
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Role-isolated NIO groups for smbj [AsyncDirectTcpTransport].
 *
 * Sync [com.hierynomus.smbj.transport.tcp.direct.DirectTcpTransport] starts one
 * `Packet Reader for <host>` thread per TCP. Async must recreate that isolation
 * explicitly: one [AsynchronousChannelGroup] is a shared completion pool, so
 * video READs on the browse group delay listing/reader/new-play handshake.
 *
 *   list   — reserved QUERY_DIRECTORY TCP (1 session)
 *   browse — host-pool gallery data (reader, thumbs, archives); sized for 3–5 TCPs
 *   video  — sticky FUSE / loopback-HTTP / in-app streamdoc
 *
 * The Advanced async toggle installs all three factories or none.
 *
 * Socket options that [KeepAliveSocketFactory] sets on blocking sockets are
 * applied here after the channel is opened (async transport ignores SocketFactory),
 * including 2 MiB `SO_RCVBUF`. Recv uses [LargeAsyncPacketReader] (1 MiB) instead
 * of smbj's 9 KiB jumbo-frame reader — that 9 KiB cap was ~150 Mbps/TCP on Win11.
 *
 * Connect is implemented here (not [AsyncDirectTcpTransport.connect]): Android
 * leaves failed DNS unresolved (NIO throws [java.nio.channels.UnresolvedAddressException]),
 * and smbj's async connect is hard-capped at 5s (EasyTier / VPN SYN often needs longer).
 * mDNS names are resolved again even when system DNS already returned an address,
 * matching share-enum's socket factory.
 */
internal object SmbAsyncTransport {
    /**
     * Completions for gallery HostPool TCPs. Advanced allows 1 / 3 / 5 sessions;
     * 5 threads lets a full pool finish SMB3 sign/decrypt without queuing.
     */
    private const val BROWSE_GROUP_THREADS = 5
    private const val LIST_GROUP_THREADS = 2

    /** Extra threads so a leftover close cannot starve the next-file handshake. */
    private const val VIDEO_GROUP_THREADS = 8

    /** TCP connect only — matches smbj AsyncDirectTcpTransport's 5s cap. */
    private const val CONNECT_TIMEOUT_MS = 5_000L

    private val browseGroup: AsynchronousChannelGroup by lazy {
        createGroup("smb-nio", BROWSE_GROUP_THREADS)
    }
    private val listGroup: AsynchronousChannelGroup by lazy {
        createGroup("smb-nio-list", LIST_GROUP_THREADS)
    }
    private val videoGroup: AsynchronousChannelGroup by lazy {
        createGroup("smb-nio-video", VIDEO_GROUP_THREADS)
    }

    // Lazy so SmbGateway init (network callback) does not reflect in <clinit>.
    private val socketChannelField by lazy { field("socketChannel") }
    private val connectedField by lazy { field("connected") }
    private val packetReaderField by lazy { field("packetReader") }
    private val soTimeoutField by lazy { field("soTimeout") }
    private val handlersField by lazy { field("handlers") }

    val factory: TransportLayerFactory<SMBPacketData<*>, SMBPacket<*, *>> =
        KeepAliveAsyncTransportFactory(browseGroup, "browse")

    /** Same async toggle; separate group so folder-list packets are not queued behind video READs. */
    val listFactory: TransportLayerFactory<SMBPacketData<*>, SMBPacket<*, *>> =
        KeepAliveAsyncTransportFactory(listGroup, "list")

    /** Sticky video/FUSE; isolated so a stale play cannot stall browse or a new play handshake. */
    val videoFactory: TransportLayerFactory<SMBPacketData<*>, SMBPacket<*, *>> =
        KeepAliveAsyncTransportFactory(videoGroup, "video")

    private fun field(name: String) = try {
        AsyncDirectTcpTransport::class.java.getDeclaredField(name).apply {
            isAccessible = true
        }
    } catch (e: NoSuchFieldException) {
        throw IllegalStateException(
            "AsyncDirectTcpTransport.$name missing — keep it in proguard-rules.pro",
            e,
        )
    }

    private fun createGroup(namePrefix: String, threads: Int): AsynchronousChannelGroup {
        val seq = AtomicInteger()
        val pool = Executors.newFixedThreadPool(threads) { runnable ->
            Thread(
                {
                    TrafficStats.setThreadStatsTag(KeepAliveSocketFactory.SMB_TRAFFIC_TAG)
                    try {
                        runnable.run()
                    } finally {
                        TrafficStats.clearThreadStatsTag()
                    }
                },
                "$namePrefix-${seq.incrementAndGet()}",
            ).apply { isDaemon = true }
        }
        return AsynchronousChannelGroup.withThreadPool(pool)
    }

    private class KeepAliveAsyncTransportFactory(
        private val group: AsynchronousChannelGroup,
        private val role: String,
    ) : TransportLayerFactory<SMBPacketData<*>, SMBPacket<*, *>> {
        override fun createTransportLayer(
            handlers: PacketHandlers<SMBPacketData<*>, SMBPacket<*, *>>,
            config: SmbConfig,
        ): TransportLayer<SMBPacket<*, *>> {
            val transport = AsyncDirectTcpTransport<SMBPacketData<*>, SMBPacket<*, *>>(
                config.soTimeout,
                handlers,
                group,
            )
            configureChannel(transport)
            return ResolvingTransport(transport)
        }

        override fun toString(): String = "KeepAliveAsyncTransportFactory($role)"
    }

    private fun configureChannel(transport: AsyncDirectTcpTransport<*, *>) {
        val channel = socketChannel(transport) ?: return
        runCatching { channel.setOption(StandardSocketOptions.SO_KEEPALIVE, true) }
        runCatching { channel.setOption(StandardSocketOptions.TCP_NODELAY, true) }
        runCatching { channel.setOption(StandardSocketOptions.SO_LINGER, 0) }
        runCatching { channel.setOption(StandardSocketOptions.SO_RCVBUF, KeepAliveSocketFactory.SO_RCVBUF) }
        runCatching { channel.setOption(StandardSocketOptions.SO_SNDBUF, KeepAliveSocketFactory.SO_SNDBUF) }
    }

    private class ResolvingTransport(
        private val inner: AsyncDirectTcpTransport<SMBPacketData<*>, SMBPacket<*, *>>,
    ) : TransportLayer<SMBPacket<*, *>> by inner {
        private val writes = SmbAsyncWriteLifecycle.of(inner)

        override fun write(packet: SMBPacket<*, *>) {
            try {
                writes.write { inner.write(packet) }
            } catch (error: IOException) {
                throw TransportException.Wrapper.wrap(error)
            }
        }

        override fun disconnect() {
            writes.disconnect { inner.disconnect() }
        }

        override fun connect(remoteAddress: InetSocketAddress) {
            try {
                LocalNetworkPermission.requireGranted()
            } catch (e: IOException) {
                throw TransportException.Wrapper.wrap(e)
            }
            val host = remoteAddress.hostString
            val targetAddress = if (InetAddresses.isNumericAddress(host)) {
                InetAddresses.parseNumericAddress(host)
            } else {
                val probed = SmbDualStack.open(host, remoteAddress.port, CONNECT_TIMEOUT_MS.toInt()) {
                    EasyTierHooks.createSocket()
                }
                val winner = probed.remoteSocketAddress as InetSocketAddress
                runCatching { probed.close() }
                winner.address
            }
            val channel = socketChannel(inner)
                ?: throw TransportException("async transport has no socketChannel")
            val target = InetSocketAddress(targetAddress, remoteAddress.port)
            val proxy = EasyTierHooks.proxyEndpointFor(targetAddress)
            val future = channel.connect(proxy ?: target)
            try {
                future.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (proxy != null) EasyTierHooks.proxyHandshake(channel, target, CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                runCatching { channel.close() }
                throw TransportException.Wrapper.wrap(e)
            } catch (e: TimeoutException) {
                future.cancel(true)
                runCatching { channel.close() }
                throw TransportException.Wrapper.wrap(e)
            } catch (e: ExecutionException) {
                runCatching { channel.close() }
                throw TransportException.Wrapper.wrap(e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                future.cancel(true)
                runCatching { channel.close() }
                throw TransportException.Wrapper.wrap(e)
            }
            (connectedField.get(inner) as AtomicBoolean).set(true)
            val soTimeout = soTimeoutField.getInt(inner)
            val large = largeReader(inner, channel, writes)
            if (large != null) {
                large.start(remoteAddress.hostString, soTimeout)
            } else {
                @Suppress("UNCHECKED_CAST")
                val reader = packetReaderField.get(inner) as AsyncPacketReader<SMBPacketData<*>>
                reader.start(remoteAddress.hostString, soTimeout)
            }
        }
    }

    /**
     * Replace smbj's 9 KiB [AsyncPacketReader] with [LargeAsyncPacketReader].
     * Writes still go through [AsyncDirectTcpTransport]; we just own recv.
     */
    private fun largeReader(
        transport: AsyncDirectTcpTransport<SMBPacketData<*>, SMBPacket<*, *>>,
        channel: AsynchronousSocketChannel,
        writes: SmbAsyncWriteLifecycle,
    ): LargeAsyncPacketReader<SMBPacketData<*>>? {
        @Suppress("UNCHECKED_CAST")
        val handlers = runCatching {
            handlersField.get(transport) as PacketHandlers<SMBPacketData<*>, SMBPacket<*, *>>
        }.getOrElse { e ->
            logcat { "SmbAsyncTransport: no handlers (${e.message}) — 9KiB smbj reader" }
            return null
        }
        return LargeAsyncPacketReader(channel, handlers.packetFactory, handlers.receiver) {
            writes.markDisconnected()
        }
    }

    private fun socketChannel(transport: AsyncDirectTcpTransport<*, *>): AsynchronousSocketChannel? = runCatching { socketChannelField.get(transport) as AsynchronousSocketChannel }.getOrElse { e ->
        logcat { "SmbAsyncTransport: no socketChannel (${e.message})" }
        null
    }
}
