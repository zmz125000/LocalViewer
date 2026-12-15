package com.hippo.ehviewer.ui.screen

import com.hippo.ehviewer.library.DEVICE_MUSIC_PATH
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.MEDIASTORE_ROOT_URI
import com.hippo.ehviewer.library.mediaStoreTreeUriToPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryMusicTest {
    @Test
    fun deviceMusicAndVisualMediaHaveSeparateRoots() {
        val music = mediaStoreTreeUriToPath(DEVICE_MUSIC_URI)
        assertEquals(DEVICE_MUSIC_PATH, music.toString())
        assertNotEquals(mediaStoreTreeUriToPath(MEDIASTORE_ROOT_URI), music)
        assertEquals("", musicRootPrefix(DEVICE_MUSIC_URI))
        assertNull(musicRootPrefix(MEDIASTORE_ROOT_URI))
    }

    @Test
    fun overlappingMusicTreesUseDeviceRelativePathsOnlyForExternalStorage() {
        val tree = "content://com.android.externalstorage.documents/tree/"
        assertEquals("Music/Artist", musicRootPrefix("${tree}primary%3AMusic%2FArtist"))
        assertEquals("@volume-abcd-1234/Music", musicRootPrefix("${tree}ABCD-1234%3AMusic"))
        assertNull(musicRootPrefix("content://other.documents/tree/primary%3AMusic"))
    }
}
