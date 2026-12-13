package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicOutputsTest {
    @Test
    fun discIsListedAsPlaylistAndKeepsAlbumTitleInHistory() {
        val name = "Disc.ISO"
        val track = MusicTrack(name, BrowseCover.Smb(1, name), 0, 0)
        val folder = MusicFolder(mapOf(name to track), emptyList(), true, false, false)
        assertEquals(listOf(name), folder.playlists)
        assertEquals(true, folder.queue.isEmpty())
        assertEquals("Album (SACD)", musicHistoryTitle(name, "Album (SACD)"))
    }

    @Test
    fun onlyDopModeSendsDsdPayloads() {
        for (name in listOf("album.iso", "song.DSF", "track.dff", "track.flac")) {
            val track = MusicTrack(name, BrowseCover.Smb(1, name), 0, 0)
            for (mode in MusicOutput.entries) {
                assertEquals(mode == MusicOutput.UsbNative && name != "track.flac", mode.usesNative(track))
                assertEquals(mode == MusicOutput.UsbHost && name != "track.flac", mode.usesDop(track))
                assertEquals(false, mode.usesDop(track.copy(streamUrl = "https://example.org/$name")))
            }
        }
    }

    @Test
    fun reconnectRestoresUsbModesAfterRestart() {
        for (mode in listOf(MusicOutput.Usb, MusicOutput.UsbDirect, MusicOutput.UsbHost, MusicOutput.UsbHostPcm, MusicOutput.UsbNative)) {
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
