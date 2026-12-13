package com.hippo.ehviewer.ui.music

import org.junit.Assert.assertEquals
import org.junit.Test

class MusicOutputsTest {
    @Test
    fun reconnectRestoresEitherUsbModeAfterRestart() {
        for (mode in listOf(MusicOutput.Usb, MusicOutput.UsbDirect, MusicOutput.UsbHost)) {
            val selected = MusicOutputs.restore("FloatPcm", "System").choose(mode, connected = true)
            val restored = MusicOutputs.restore(selected.preferred.name, selected.fallback.name)
            assertEquals(MusicOutput.FloatPcm, restored.active(false))
            assertEquals(mode, restored.active(true))
            assertEquals(MusicOutput.FloatPcm, restored.active(false))
        }
    }

    @Test
    fun selectingFallbackWhileUnpluggedKeepsUsbPreference() {
        val outputs = MusicOutputs.restore("UsbDirect", "System").choose(MusicOutput.FloatPcm, connected = false)
        assertEquals(MusicOutput.FloatPcm, outputs.active(false))
        assertEquals(MusicOutput.UsbDirect, outputs.active(true))
        assertEquals(MusicOutput.System, outputs.choose(MusicOutput.System, connected = true).active(true))
    }

    @Test
    fun previousUsbPreferenceDefaultsToSystemWithoutDevice() {
        assertEquals(MusicOutput.System, MusicOutputs.restore("Usb", "System").active(false))
        assertEquals(MusicOutput.System, MusicOutputs.restore("UsbDirect", "Usb").active(false))
    }
}
