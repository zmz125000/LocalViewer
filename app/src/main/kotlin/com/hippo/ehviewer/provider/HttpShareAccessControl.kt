package com.hippo.ehviewer.provider

import com.hippo.ehviewer.Settings
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class HttpShareAccessDecision {
    Block,
    Once,
    Session,
    Always,
}

data class HttpShareAccessPrompt(
    val id: Long,
    val sessionId: String,
    val shareName: String,
    val clientIp: String,
)

/**
 * Per-IP access control for LAN HTTP shares.
 *
 * - **Block**: deny this client IP for the current share session (403).
 * - **Once**: allow this client IP for the current share session only (per-share).
 * - **Session**: allow this client IP for every share in the current app session.
 * - **Always**: persist this client IP in the whitelist across app restarts.
 */
internal class HttpShareAccessGate(
    private val isEnabled: () -> Boolean,
    private val loadPersistedIps: () -> Set<String>,
    private val savePersistedIps: (Set<String>) -> Unit,
    private val promptTimeoutMs: Long = DEFAULT_PROMPT_TIMEOUT_MS,
) {
    private data class PendingEntry(
        val key: Pair<String, String>,
        val prompt: HttpShareAccessPrompt,
        val future: CompletableFuture<Boolean>,
    )

    private val lock = Any()
    private val nextPromptId = AtomicLong(1L)
    private var loadedPersisted = false
    private val alwaysAllowedIps = LinkedHashSet<String>()
    private val sessionAllowedIps = HashSet<String>()
    private val shareAllowedIps = HashMap<String, MutableSet<String>>()
    private val shareBlockedIps = HashMap<String, MutableSet<String>>()
    private val pendingQueue = ArrayDeque<PendingEntry>()
    private val pendingByKey = HashMap<Pair<String, String>, PendingEntry>()

    private val _pendingPrompt = MutableStateFlow<HttpShareAccessPrompt?>(null)
    val pendingPrompt: StateFlow<HttpShareAccessPrompt?> = _pendingPrompt

    private fun ensurePersistedLoadedLocked() {
        if (loadedPersisted) return
        loadedPersisted = true
        alwaysAllowedIps.clear()
        for (raw in loadPersistedIps()) {
            val ip = normalizeIp(raw)
            if (ip.isNotEmpty()) alwaysAllowedIps += ip
        }
    }

    private fun publishHeadLocked() {
        _pendingPrompt.value = pendingQueue.firstOrNull()?.prompt
    }

    fun authorize(sessionId: String, shareName: String, rawClientIp: String?): Boolean {
        if (!isEnabled()) return true
        val ip = normalizeIp(rawClientIp)
        if (ip.isEmpty()) return false
        val key = sessionId to ip
        val pending: PendingEntry = synchronized(lock) {
            ensurePersistedLoadedLocked()
            if (ip in alwaysAllowedIps || ip in sessionAllowedIps) return true
            if (shareAllowedIps[sessionId]?.contains(ip) == true) return true
            if (shareBlockedIps[sessionId]?.contains(ip) == true) return false
            pendingByKey[key] ?: run {
                val entry = PendingEntry(
                    key = key,
                    prompt = HttpShareAccessPrompt(
                        id = nextPromptId.getAndIncrement(),
                        sessionId = sessionId,
                        shareName = shareName.ifBlank { sessionId },
                        clientIp = ip,
                    ),
                    future = CompletableFuture(),
                )
                pendingByKey[key] = entry
                pendingQueue.addLast(entry)
                publishHeadLocked()
                entry
            }
        }
        return try {
            pending.future.get(promptTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            synchronized(lock) {
                if (pendingByKey[key] === pending) {
                    pendingByKey.remove(key)
                    pendingQueue.remove(pending)
                    pending.future.complete(false)
                    publishHeadLocked()
                }
            }
            false
        }
    }

    fun respond(promptId: Long, decision: HttpShareAccessDecision) {
        var toPersist: Set<String>? = null
        val target: PendingEntry? = synchronized(lock) {
            ensurePersistedLoadedLocked()
            val entry = pendingQueue.firstOrNull { it.prompt.id == promptId } ?: return@synchronized null
            pendingQueue.remove(entry)
            if (pendingByKey[entry.key] === entry) {
                pendingByKey.remove(entry.key)
            }
            val (sessionId, ip) = entry.key
            when (decision) {
                HttpShareAccessDecision.Block -> {
                    shareBlockedIps.getOrPut(sessionId) { HashSet() }.add(ip)
                }
                HttpShareAccessDecision.Once -> {
                    shareAllowedIps.getOrPut(sessionId) { HashSet() }.add(ip)
                    shareBlockedIps[sessionId]?.remove(ip)
                }
                HttpShareAccessDecision.Session -> {
                    sessionAllowedIps.add(ip)
                    shareBlockedIps.values.forEach { it.remove(ip) }
                }
                HttpShareAccessDecision.Always -> {
                    alwaysAllowedIps.add(ip)
                    shareBlockedIps.values.forEach { it.remove(ip) }
                    toPersist = alwaysAllowedIps.toSet()
                }
            }
            publishHeadLocked()
            entry
        }
        toPersist?.let(savePersistedIps)
        target?.future?.complete(decision != HttpShareAccessDecision.Block)
    }

    fun dismiss(promptId: Long) {
        val target: PendingEntry? = synchronized(lock) {
            val entry = pendingQueue.firstOrNull { it.prompt.id == promptId } ?: return@synchronized null
            pendingQueue.remove(entry)
            if (pendingByKey[entry.key] === entry) {
                pendingByKey.remove(entry.key)
            }
            publishHeadLocked()
            entry
        }
        target?.future?.complete(false)
    }

    fun clearShare(sessionId: String) {
        val cancelled = ArrayList<PendingEntry>()
        synchronized(lock) {
            shareAllowedIps.remove(sessionId)
            shareBlockedIps.remove(sessionId)
            val it = pendingQueue.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.key.first == sessionId) {
                    it.remove()
                    if (pendingByKey[entry.key] === entry) {
                        pendingByKey.remove(entry.key)
                    }
                    cancelled += entry
                }
            }
            publishHeadLocked()
        }
        for (entry in cancelled) {
            entry.future.complete(false)
        }
    }

    fun revokeSessionAccess() {
        val cancelled = ArrayList<PendingEntry>()
        synchronized(lock) {
            sessionAllowedIps.clear()
            shareAllowedIps.clear()
            shareBlockedIps.clear()
            cancelled.addAll(pendingQueue)
            pendingQueue.clear()
            pendingByKey.clear()
            publishHeadLocked()
        }
        for (entry in cancelled) {
            entry.future.complete(false)
        }
    }

    fun revokeAllAccess() {
        val cancelled = ArrayList<PendingEntry>()
        synchronized(lock) {
            loadedPersisted = true
            alwaysAllowedIps.clear()
            sessionAllowedIps.clear()
            shareAllowedIps.clear()
            shareBlockedIps.clear()
            cancelled.addAll(pendingQueue)
            pendingQueue.clear()
            pendingByKey.clear()
            publishHeadLocked()
        }
        savePersistedIps(emptySet())
        for (entry in cancelled) {
            entry.future.complete(false)
        }
    }

    companion object {
        private const val DEFAULT_PROMPT_TIMEOUT_MS = 60_000L

        fun normalizeIp(raw: String?): String {
            var s = raw?.trim().orEmpty()
            if (s.isEmpty()) return ""
            val pct = s.indexOf('%')
            if (pct >= 0) s = s.substring(0, pct)
            if (s.startsWith("::ffff:", ignoreCase = true) && s.indexOf('.') >= 0) {
                s = s.substring(7)
            }
            return s.lowercase()
        }

        fun parseIpList(serialized: String): Set<String> = serialized
            .split('\n', ',')
            .map(::normalizeIp)
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())

        fun serializeIpList(ips: Set<String>): String = ips.joinToString("\n")
    }
}

object HttpShareAccessControl {
    private val gate = HttpShareAccessGate(
        isEnabled = { Settings.httpShareIpAccessControl.value },
        loadPersistedIps = { HttpShareAccessGate.parseIpList(Settings.httpShareAllowedIps.value) },
        savePersistedIps = { ips ->
            Settings.httpShareAllowedIps.value = HttpShareAccessGate.serializeIpList(ips)
        },
    )

    val pendingPrompt: StateFlow<HttpShareAccessPrompt?> = gate.pendingPrompt

    fun authorize(sessionId: String, shareName: String, rawClientIp: String?): Boolean = gate.authorize(sessionId, shareName, rawClientIp)

    fun respond(promptId: Long, decision: HttpShareAccessDecision) = gate.respond(promptId, decision)

    fun dismiss(promptId: Long) = gate.dismiss(promptId)

    fun clearShare(sessionId: String) = gate.clearShare(sessionId)

    fun revokeSessionAccess() = gate.revokeSessionAccess()

    fun revokeAllAccess() = gate.revokeAllAccess()
}
