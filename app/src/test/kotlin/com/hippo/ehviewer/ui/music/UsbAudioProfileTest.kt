package com.hippo.ehviewer.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioProfileTest {
    @Test
    fun dopVerifiesUnityAndRestoresOnFailedVerification() {
        val writes = mutableListOf<Int>()
        val original = -10 * 256
        val write: (Int) -> Boolean = { writes.add(it) }
        establishDopUnity(original, { 0 }, write) {}
        assertEquals(listOf(0), writes)
        writes.clear()
        establishDopUnity(0, { 0 }, write) {}
        assertTrue(writes.isEmpty())
        val result = runCatching { establishDopUnity(original, { null }, write) {} }
        assertTrue(result.isFailure)
        assertEquals(listOf(0, original), writes)
    }

    @Test
    fun dopRestoresOriginalVolumeButRespectsExternalChanges() {
        val writes = mutableListOf<Int>()
        val reads = listOf(null, 0).iterator()
        restoreDopVolume(-2560, reads::next) { writes.add(it) }
        assertEquals(listOf(-2560), writes)
        restoreDopVolume(-2560, { -5120 }) { error("External adjustment must be kept") }
        assertTrue(runCatching { restoreDopVolume(-2560, { 0 }) { false } }.isFailure)
    }

    @Test
    fun startupVolumeWaitsForControlAndConfirmsReset() {
        val attempts = listOf(null, -2560, null, -2560, -2560).iterator()
        var elapsed = 0L
        assertEquals(-2560, establishUsbVolume(true, { elapsed += it }) { attempts.next() })
        assertEquals(400L, elapsed)
        assertEquals(-1280, establishUsbVolume(false, { error("unnecessary wait") }) { -1280 })
        var tries = 0
        val failed = establishUsbVolume(true, {}) {
            tries++
            null
        }
        assertEquals(null, failed)
        assertEquals(6, tries)
    }

    private fun descriptors(v3: Boolean): ByteArray {
        val protocol: Byte = if (v3) 0x30 else 0x20
        val control = byteArrayOf(9, 4, 0, 0, 0, 1, 1, protocol, 0)
        val terminal = ByteArray(if (v3) 20 else 17)
        byteArrayOf(terminal.size.toByte(), 0x24, 2, 1, 1, 1, 0, 9).copyInto(terminal)
        val stream = byteArrayOf(9, 4, 1, 2, 2, 1, 2, protocol, 0)
        val header = if (v3) {
            byteArrayOf(23, 0x24, 1, 1, 0, 0, 0, 0, 7, 0, 1, 0, 0, 0, 0, 0, 0, 0, 4, 32, 0, 0, 0)
        } else {
            byteArrayOf(16, 0x24, 1, 1, 0, 1, 1, 0, 0, 0, 2, 3, 0, 0, 0, 0, 6, 0x24, 2, 1, 4, 32)
        }
        return control + terminal + stream + header + byteArrayOf(7, 5, 2, 5, 0, 2, 1, 7, 5, -127, 17, 4, 0, 4)
    }

    @Test
    fun separatesRawDsdAndPcmAlternates() {
        val raw = descriptors(false)
        val header = 9 + 17 + 9
        assertTrue(!usbAudioProfiles(raw).single().rawDsd)
        raw[header + 6] = 0
        raw[header + 9] = -128
        assertTrue(usbAudioProfiles(raw).single().rawDsd)
    }

    @Test
    fun basicUac3StereoHeadphones() {
        val profile = usbAudioProfiles(
            byteArrayOf(
                8, 11, 0, 2, 1, 0x21, 0x30, 0,
                9, 4, 0, 0, 0, 1, 1, 0x30, 0,
                9, 4, 1, 1, 1, 1, 2, 0x30, 0,
                7, 5, 1, 13, -64, 0, 1,
            ),
        ).single()
        assertTrue(profile.basic)
        assertEquals(16, profile.bits)
        assertEquals(10, profile.power?.id)
    }

    @Test
    fun stereoTypeIAndExplicitFeedback() {
        for (v3 in listOf(false, true)) {
            val raw = descriptors(v3)
            val profile = usbAudioProfiles(raw).single()
            assertEquals(9, profile.clock)
            assertEquals(if (v3) 7 else 0, profile.cluster)
            assertEquals(4, profile.slot)
            assertEquals(32, profile.bits)
            assertEquals(512, profile.capacity)
            assertEquals(129, profile.feedback)
            for (size in raw.indices) assertTrue(usbAudioProfiles(raw.copyOf(size)).isEmpty())
        }
    }

    @Test
    fun uac1StereoWithEndpointRateAndMasterVolume() {
        val raw = byteArrayOf(
            9, 4, 0, 0, 0, 1, 1, 0, 0,
            10, 0x24, 6, 5, 1, 1, 2, 0, 0, 0,
            9, 4, 1, 1, 1, 1, 2, 0, 0,
            7, 0x24, 1, 1, 0, 1, 0,
            14, 0x24, 2, 1, 2, 2, 16, 2, 68, -84, 0, -128, -69, 0,
            9, 5, 1, 9, -64, 0, 1, 0, 0,
            7, 0x25, 1, 1, 0, 0, 0,
        )
        val profile = usbAudioProfiles(raw).single()
        val legacy = requireNotNull(profile.legacy)
        assertTrue(legacy.programmable && legacy.accepts(44100) && legacy.accepts(48000))
        assertTrue(!legacy.accepts(96000))
        assertEquals(5, profile.volumeUnit)
        assertTrue(UsbLegacyRates(listOf(44100, 96000), true, true).accepts(88200))
    }

    @Test
    fun implicitFeedbackRequiresDeclaredPairAndSharedClock() {
        val raw = descriptors(false)
        val control = raw.copyOfRange(0, 26)
        val playback = raw.copyOfRange(26, raw.size - 7)
        val capture = playback.copyOf().apply {
            this[2] = 2
            this[12] = 3
            this[size - 5] = -127
            this[size - 4] = 0x25
        }
        val terminal = byteArrayOf(12, 0x24, 3, 3, 1, 1, 0, 2, 9, 0, 0, 0)
        fun parse() = usbAudioProfiles(control + terminal + playback + capture)
        assertEquals(129, parse().single().implicit?.endpoint)
        terminal[8] = 8
        assertTrue(parse().isEmpty())
        terminal[8] = 9
        capture[capture.size - 4] = 5
        assertTrue(parse().isEmpty())
    }

    @Test
    fun volumeControlAndSavedLevelsStayWithinAppAndDacLimits() {
        val levels = usbVolumeLevels(-96 * 256, 6 * 256, 128)
        assertEquals(-40 * 256, levels.first)
        assertEquals(0, levels.last)
        assertEquals(-10 * 256, levels.startupVolume(-10 * 256))
        assertEquals(0, levels.startupVolume(6 * 256))
        assertEquals(-40 * 256, levels.startupVolume(-55 * 256))
        val coarse = usbVolumeLevels(-90 * 256, 0, 3 * 256)
        assertEquals(-39 * 256, coarse.startupVolume(-40 * 256))
        assertEquals(-12 * 256, coarse.startupVolume(-10 * 256))
        val narrow = usbVolumeLevels(-30 * 256, -6 * 256, 256)
        assertEquals(-6 * 256, narrow.startupVolume(0))
        assertEquals(-30 * 256, narrow.startupVolume(-80 * 256))
        assertTrue(usbVolumeLevels(-90 * 256, -45 * 256, 256).isEmpty())
    }
}
