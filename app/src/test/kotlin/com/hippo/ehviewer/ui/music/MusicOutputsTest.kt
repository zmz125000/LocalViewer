package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.R
import com.hippo.ehviewer.ui.main.BrowseCover
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicOutputsTest {
    @Test
    fun discIsListedAsMusicAndKeepsAlbumTitleInHistory() {
        val name = "Disc.ISO"
        val track = MusicTrack(name, BrowseCover.Smb(1, name), 0, 0)
        val folder = MusicFolder(mapOf(name to track), emptyList(), true, false, false)
        assertEquals(listOf(name), folder.musicFiles)
        assertEquals(setOf(name), folder.discAlbums)
        assertEquals(true, folder.playlists.isEmpty())
        assertEquals(true, folder.queue.isEmpty())
        assertEquals("Album (SACD)", musicHistoryTitle(name, "Album (SACD)"))
    }

    @Test
    fun directDsdDisplaysBitRateFamilyInsteadOfPackedWordRate() {
        val track = MusicTrack("song.dsf", BrowseCover.Smb(1, "song.dsf"), 0, 0)
        for (rate in dsdRates) {
            val family = "DSD${rate / 44100}"
            assertEquals("$family · Native", MusicOutput.UsbNative.rateLabel(track, rate / 32, 88200))
            assertEquals("$family · DoP", MusicOutput.UsbDirectDop.rateLabel(track, rate / 16, 88200))
            assertEquals("$family · DoP", MusicOutput.UsbHost.rateLabel(track, rate / 16, 88200))
        }
        assertEquals(null, MusicOutput.UsbNative.rateLabel(track, null, 88200))
        assertEquals("88.2 kHz", MusicOutput.UsbHostPcm.rateLabel(track, 88200, 2822400))
        assertEquals("192 kHz", MusicOutput.UsbNative.rateLabel(track.copy(name = "song.flac"), 192000, null))
    }

    @Test
    fun disablingDopVolumeOnlyForcesUnityForDopStreams() {
        val pcm = MusicTrack("song.flac", BrowseCover.Smb(1, "song.flac"), 0, 0)
        val dsd = MusicTrack("song.dsf", BrowseCover.Smb(1, "song.dsf"), 0, 0)
        for (mode in MusicOutput.entries.filter { it.usesHost }) {
            assertEquals(R.string.music_usb_pcm_warning, mode.usbWarning(pcm, dopVolume = false))
        }
        assertEquals(R.string.music_usb_pcm_warning, MusicOutput.UsbHostPcm.usbWarning(dsd, dopVolume = false))
        assertEquals(R.string.music_usb_unity_warning, MusicOutput.UsbHost.usbWarning(dsd, dopVolume = false))
        assertEquals(R.string.music_usb_host_warning, MusicOutput.UsbHost.usbWarning(dsd, dopVolume = true))
    }

    @Test
    fun onlyDopModeSendsDsdPayloads() {
        for (name in listOf("album.iso", "song.DSF", "track.dff", "track.flac")) {
            val track = MusicTrack(name, BrowseCover.Smb(1, name), 0, 0)
            for (mode in MusicOutput.entries) {
                assertEquals(mode == MusicOutput.UsbNative && name != "track.flac", mode.usesNative(track))
                assertEquals((mode == MusicOutput.UsbHost || mode == MusicOutput.UsbDirectDop) && name != "track.flac", mode.usesDop(track))
                assertEquals(false, mode.usesDop(track.copy(streamUrl = "https://example.org/$name")))
            }
        }
    }

    @Test
    fun reconnectRestoresUsbModesAfterRestart() {
        for (mode in listOf(MusicOutput.Usb, MusicOutput.UsbDirect, MusicOutput.UsbDirectDop, MusicOutput.UsbHost, MusicOutput.UsbHostPcm, MusicOutput.UsbNative)) {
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
