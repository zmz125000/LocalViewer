package com.hippo.ehviewer.webdav

import android.net.TrafficStats
import com.hippo.ehviewer.util.LocalNetworkPermission
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl

private const val PLEX_GDM_TRAFFIC_TAG = 0x47444D // "GDM"

internal data class PlexHint(val id: String, val ip: String, val port: Int)

internal fun parseGdm(reply: String, sender: InetAddress): PlexHint? {
    if (sender !is Inet4Address || !sender.isSiteLocalAddress) return null
    val lines = reply.lines()
    if (lines.first().trim() !in listOf("HTTP/1.0 200 OK", "HTTP/1.1 200 OK")) return null
    val fields = lines.drop(1).filter { ':' in it }.associate {
        it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
    }
    val id = fields["resource-identifier"]?.takeIf { it.isNotBlank() } ?: return null
    val port = fields["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return PlexHint(id, sender.hostAddress ?: return null, port)
}

// Only plex.tv supplies the certificate domain. Never trust a hostname from UDP.
internal fun PlexServer.localUrl(hint: PlexHint): HttpUrl? {
    if (hint.id != id) return null
    val template = addresses.firstOrNull {
        it.url.isHttps && it.url.host.matches(Regex("[^.]+[.][a-z0-9-]+[.]plex[.]direct")) && it.url.encodedPath == "/"
    }?.url ?: return null
    val host = hint.ip.replace('.', '-') + "." + template.host.substringAfter('.')
    return template.newBuilder().host(host).port(hint.port).build()
}

internal suspend fun discoverPlex(): List<PlexHint> = withContext(Dispatchers.IO) {
    if (LocalNetworkPermission.isGranted()) queryGdm() else emptyList()
}

private fun queryGdm(): List<PlexHint> {
    val hints = mutableListOf<PlexHint>()
    val previousTag = TrafficStats.getThreadStatsTag()
    TrafficStats.setThreadStatsTag(PLEX_GDM_TRAFFIC_TAG)
    try {
        MulticastSocket(null).use { socket ->
            socket.timeToLive = 1
            val query = "M-SEARCH * HTTP/1.0\r\n\r\n".toByteArray()
            for (destination in listOf("239.0.0.250", "255.255.255.255")) {
                try {
                    if (destination == "255.255.255.255") socket.broadcast = true
                    socket.send(DatagramPacket(query, query.size, InetAddress.getByName(destination), 32414))
                } catch (_: IOException) {
                    // Some networks support only one of these destinations.
                }
            }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(750)
            val buffer = ByteArray(2048)
            for (attempt in 1..64) {
                val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                if (remaining <= 0) break
                socket.soTimeout = remaining.toInt()
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                parseGdm(buffer.decodeToString(0, packet.length), packet.address)?.let { hints.add(it) }
            }
        }
    } catch (_: SocketTimeoutException) {
        // End of the discovery window.
    } catch (_: IOException) {
        // Multicast is optional.
    } catch (_: SecurityException) {
        // LAN access may have been revoked.
    } finally {
        if (previousTag == -1) TrafficStats.clearThreadStatsTag() else TrafficStats.setThreadStatsTag(previousTag)
    }
    return hints.distinctBy { it.id }
}

// Resolve private IPv4 plex.direct names even on routers that filter private DNS answers.
// The original hostname remains in the URL for SNI and certificate verification.
internal object PlexDns : Dns {
    private val direct = Regex("([0-9]{1,3}(?:-[0-9]{1,3}){3})[.][a-z0-9-]+[.]plex[.]direct")

    override fun lookup(hostname: String): List<InetAddress> {
        val match = direct.matchEntire(hostname)
        if (match != null) {
            val octets = match.groupValues[1].split('-').map { it.toInt() }
            if (octets.all { it <= 255 }) {
                val address = InetAddress.getByAddress(ByteArray(4) { octets[it].toByte() })
                if (address.isSiteLocalAddress) return listOf(address)
            }
        }
        return Dns.SYSTEM.lookup(hostname)
    }
}
