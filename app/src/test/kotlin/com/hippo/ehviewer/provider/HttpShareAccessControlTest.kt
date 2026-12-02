package com.hippo.ehviewer.provider

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpShareAccessControlTest {
    private fun waitForPrompt(gate: HttpShareAccessGate): HttpShareAccessPrompt {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (System.nanoTime() < deadline) {
            gate.pendingPrompt.value?.let { return it }
            Thread.sleep(5)
        }
        error("Timed out waiting for access prompt")
    }

    @Test
    fun disabledAllowsWithoutPrompt() {
        val gate = HttpShareAccessGate(
            isEnabled = { false },
            loadPersistedIps = { emptySet() },
            savePersistedIps = {},
        )
        assertTrue(gate.authorize("s1", "Gallery", "192.168.1.10"))
        assertNull(gate.pendingPrompt.value)
    }

    @Test
    fun onceIsScopedPerShare() {
        val gate = HttpShareAccessGate(
            isEnabled = { true },
            loadPersistedIps = { emptySet() },
            savePersistedIps = {},
            promptTimeoutMs = 3_000L,
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            val f1 = pool.submit<Boolean> { gate.authorize("s1", "Album A", "::ffff:192.168.1.20") }
            val prompt1 = waitForPrompt(gate)
            assertEquals("Album A", prompt1.shareName)
            assertEquals("192.168.1.20", prompt1.clientIp)
            gate.respond(prompt1.id, HttpShareAccessDecision.Once)
            assertTrue(f1.get(3, TimeUnit.SECONDS))

            // Same share, same IP: immediately allowed without prompt.
            assertTrue(gate.authorize("s1", "Album A", "192.168.1.20"))
            assertNull(gate.pendingPrompt.value)

            // Different share, same IP: prompts again.
            val f2 = pool.submit<Boolean> { gate.authorize("s2", "Album B", "192.168.1.20") }
            val prompt2 = waitForPrompt(gate)
            assertEquals("Album B", prompt2.shareName)
            gate.respond(prompt2.id, HttpShareAccessDecision.Block)
            assertFalse(f2.get(3, TimeUnit.SECONDS))

            // Blocked for s2 without re-prompting, still allowed for s1.
            assertFalse(gate.authorize("s2", "Album B", "192.168.1.20"))
            assertTrue(gate.authorize("s1", "Album A", "192.168.1.20"))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun sessionAndAlwaysAndRevokeSemantics() {
        var persisted = emptySet<String>()
        val gate = HttpShareAccessGate(
            isEnabled = { true },
            loadPersistedIps = { persisted },
            savePersistedIps = { persisted = it },
            promptTimeoutMs = 3_000L,
        )
        val pool = Executors.newSingleThreadExecutor()
        try {
            // Session approval covers all shares.
            val fSession = pool.submit<Boolean> { gate.authorize("s1", "A", "10.0.0.2") }
            gate.respond(waitForPrompt(gate).id, HttpShareAccessDecision.Session)
            assertTrue(fSession.get(3, TimeUnit.SECONDS))
            assertTrue(gate.authorize("s2", "B", "10.0.0.2"))

            // Always approval persists.
            val fAlways = pool.submit<Boolean> { gate.authorize("s1", "A", "10.0.0.3") }
            gate.respond(waitForPrompt(gate).id, HttpShareAccessDecision.Always)
            assertTrue(fAlways.get(3, TimeUnit.SECONDS))
            assertEquals(setOf("10.0.0.3"), persisted)

            // Revoke session clears Session IP, keeps Always IP.
            gate.revokeSessionAccess()
            assertTrue(gate.authorize("s9", "Z", "10.0.0.3"))
            val fAfterSessionRevoke = pool.submit<Boolean> { gate.authorize("s1", "A", "10.0.0.2") }
            val rePrompt = waitForPrompt(gate)
            assertEquals("10.0.0.2", rePrompt.clientIp)
            gate.dismiss(rePrompt.id)
            assertFalse(fAfterSessionRevoke.get(3, TimeUnit.SECONDS))

            // Revoke all clears Always IP and persisted storage.
            gate.revokeAllAccess()
            assertTrue(persisted.isEmpty())
            val fAfterAllRevoke = pool.submit<Boolean> { gate.authorize("s1", "A", "10.0.0.3") }
            val rePrompt2 = waitForPrompt(gate)
            assertNotNull(rePrompt2)
            assertEquals("10.0.0.3", rePrompt2.clientIp)
            gate.dismiss(rePrompt2.id)
            assertFalse(fAfterAllRevoke.get(3, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentRequestsCoalesceSinglePrompt() {
        val gate = HttpShareAccessGate(
            isEnabled = { true },
            loadPersistedIps = { emptySet() },
            savePersistedIps = {},
            promptTimeoutMs = 3_000L,
        )
        val pool = Executors.newFixedThreadPool(2)
        try {
            val f1 = pool.submit<Boolean> { gate.authorize("s1", "Gallery", "192.168.0.5") }
            val f2 = pool.submit<Boolean> { gate.authorize("s1", "Gallery", "192.168.0.5") }
            val prompt = waitForPrompt(gate)
            Thread.sleep(50)
            gate.respond(prompt.id, HttpShareAccessDecision.Once)
            assertTrue(f1.get(3, TimeUnit.SECONDS))
            assertTrue(f2.get(3, TimeUnit.SECONDS))
            assertNull(gate.pendingPrompt.value)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun normalizeIpStripsZoneAndIpv4MappedPrefix() {
        assertEquals("192.168.1.9", HttpShareAccessGate.normalizeIp("::ffff:192.168.1.9"))
        assertEquals("fe80::1", HttpShareAccessGate.normalizeIp("FE80::1%wlan0"))
        assertEquals("", HttpShareAccessGate.normalizeIp("   "))
    }
}
