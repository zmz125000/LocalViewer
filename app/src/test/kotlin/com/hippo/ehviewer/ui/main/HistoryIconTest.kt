package com.hippo.ehviewer.ui.main

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.MusicNote
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.library.LOCAL_FILE_TOKEN
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.ui.screen.sourceIcon
import com.hippo.ehviewer.webdav.MediaServer
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryIconTest {
    @Test
    fun mediaServerCaptionIconsIdentifyEachService() {
        for (server in MediaServer.entries) {
            val source = WebDavSourceEntity(baseUrl = "https://media.example/${server.marker}", displayName = "Home", addedAt = 0)
            assertEquals(server.name, source.sourceIcon().name)
        }
    }

    @Test
    fun albumAndCueUseMusicNoteRegardlessOfDisplayTitle() {
        for (file in listOf("track.flac", "CDImage.cue", "mix.m3u8")) {
            val album = LocalHistory.musicAlbumInfo(LocalHistoryTarget.SmbFile(1, "Music/$file"), "Album · Artist", file)
            assertEquals(Icons.Default.MusicNote, historyIcon(album))
        }
    }

    @Test
    fun packageUsesFolderIconFromPath() {
        val info = BaseGalleryInfo(gid = 1, token = LOCAL_FILE_TOKEN, title = "Installer", uploader = "/Downloads/app.APK")
        assertEquals(Icons.Default.Android, historyIcon(info))
    }
}
