package com.hippo.ehviewer.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioProfileTest {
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
}
