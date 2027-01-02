package com.hippo.ehviewer.webdav

import android.content.Context
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.Settings
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.IdentityHashMap
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import splitties.init.appCtx

internal class MediaPolicyError(message: String) : IOException(message)

internal fun InetAddress.localMediaAddress(): Boolean = isLoopbackAddress || isSiteLocalAddress ||
    isLinkLocalAddress || (address.size == 16 && (address[0].toInt() and 0xfe) == 0xfc)

// Check the connected peer, including pooled sockets, before OkHttp writes any credentials.
internal val localMediaHttpOnly = Interceptor { chain ->
    if (!chain.request().url.isHttps) {
        val connection = chain.connection()
        // EasyTier's socket exposes the destination rather than the local SOCKS peer.
        val destination = (connection?.socket()?.remoteSocketAddress as? InetSocketAddress)?.address
        if (connection?.route()?.proxy?.type() != Proxy.Type.DIRECT ||
            destination?.localMediaAddress() != true
        ) {
            throw MediaPolicyError("Unencrypted media connections require a direct local address")
        }
    }
    chain.proceed(chain.request())
}

// Calls can outlive the browser while a body is being consumed. Cancel cleartext
// calls on a network transition, including API calls still waiting for a socket.
internal object CleartextCalls : EventListener() {
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()

    override fun callStart(call: Call) {
        if (!call.request().url.isHttps) active.add(call)
    }

    override fun callEnd(call: Call) {
        active.remove(call)
    }

    override fun callFailed(call: Call, ioe: IOException) {
        active.remove(call)
    }

    fun cancelAll() = active.toList().forEach { it.cancel() }
}

@PublishedApi
internal object MediaAccess {
    private val approvals get() = appCtx.getSharedPreferences("media_alternates", Context.MODE_PRIVATE)
    private fun binding(primary: String, alternate: String, user: String, id: String) = listOf(primary, alternate, user, id).joinToString("") { "${it.length}:$it" }

    fun setApproval(primary: String, alternate: String, user: String, id: String, enabled: Boolean) {
        val key = binding(primary, alternate, user, id)
        val editor = approvals.edit()
        if (enabled) editor.putBoolean(key, true) else editor.remove(key)
        editor.apply()
    }

    fun approved(primary: String, alternate: String, user: String, id: String) = approvals.getBoolean(binding(primary, alternate, user, id), false)

    fun approved(source: WebDavSourceEntity) = approved(source.baseUrl, source.alternateServerUrl, source.username, source.pathPrefix)

    // A database reload by history or sync must never inherit a browser's permission.
    private val grants = IdentityHashMap<WebDavSourceEntity, Session>()
    private val players = mutableListOf<WeakReference<WebDavSourceEntity>>()
    private var pending: Session? = null
    private var openedAt = 0L
    private var generation = 0L

    class Session(private val id: Long, private val key: String, private val version: Long, val browser: Boolean = true) {
        private var closed = false
        fun matches(sourceId: Long) = id == sourceId && !closed && generation == version
        fun attach(source: WebDavSourceEntity) = synchronized(grants) {
            if (matches(source.id) && WebDavGateway.sourceConfigKey(source) == key) grants[source] = this
        }
        fun close() = synchronized(grants) {
            closed = true
            grants.values.removeAll { it === this }
        }
    }

    fun open(source: WebDavSourceEntity) = synchronized(grants) {
        openedAt = System.nanoTime()
        pending = if ((source.isFin || source.isNavidrome) &&
            (source.baseUrl.startsWith("http://", ignoreCase = true) || source.alternateServerUrl.startsWith("http://", ignoreCase = true))
        ) {
            Session(source.id, WebDavGateway.sourceConfigKey(source), generation)
        } else {
            null
        }
    }

    fun consume(id: Long) = synchronized(grants) {
        pending?.takeIf { it.matches(id) && System.nanoTime() - openedAt < 10_000_000_000L }.also { pending = null }
    }

    fun reset() = synchronized(grants) {
        generation++
        pending = null
        grants.clear()
        players.clear()
    }

    suspend fun <T> test(source: WebDavSourceEntity, block: suspend () -> T): T {
        val session = synchronized(grants) { Session(source.id, WebDavGateway.sourceConfigKey(source), generation, browser = false) }
        session.attach(source)
        return try {
            block()
        } finally {
            session.close()
        }
    }

    // Grant cleartext HTTP access for a user-initiated reader or player open
    // regardless of whether a browser screen is currently open.
    @PublishedApi
    internal fun grant(source: WebDavSourceEntity): WebDavSourceEntity = source.also {
        if (!source.isFin && !source.isNavidrome) return@also
        synchronized(grants) {
            players.removeAll { it.get() == null }
            if (players.none { it.get() === source }) {
                players += WeakReference(source)
            }
        }
    }

    // The stream registry owns this instance. Never grant access by database ID alone.
    fun handOffPlayback(source: WebDavSourceEntity) = synchronized(grants) {
        if (!source.isFin && !source.isNavidrome) return@synchronized
        players.removeAll { it.get() == null }
        if (players.any { it.get() === source }) return@synchronized
        val key = WebDavGateway.sourceConfigKey(source)
        if (grants.any { (opened, session) -> session.browser && WebDavGateway.sourceConfigKey(opened) == key }) {
            players += WeakReference(source)
        }
    }

    fun manual(source: WebDavSourceEntity, playback: Boolean) = synchronized(grants) {
        if (grants.containsKey(source)) return@synchronized true
        if (playback) handOffPlayback(source)
        players.any { it.get() === source }
    }

    fun automatic() = Settings.allowImplicitHttpConnections.value
}
