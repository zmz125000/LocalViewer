package com.hippo.ehviewer.ui.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHistoryTest {
    private val current = InternalVideoSource.Smb(1, "private/a/movie.mkv")

    @Test
    fun offNeverGrantsAnException() = runBlocking {
        assertNull(videoHistoryScope(current, 0) { true })
    }

    @Test
    fun sameFolderIsSourceSpecific() = runBlocking {
        val scope = requireNotNull(videoHistoryScope(current, 1) { true })
        assertTrue(scope.contains(current.copy(remotePath = "private/a/other.mp4")))
        assertFalse(scope.contains(current.copy(remotePath = "private/a/sub/other.mp4")))
        assertFalse(scope.contains(current.copy(sourceId = 2)))
        assertFalse(scope.contains(InternalVideoSource.WebDav(1, current.remotePath)))
    }

    @Test
    fun treeStopsAtFirstVisibleParent() = runBlocking {
        val scope = requireNotNull(videoHistoryScope(current, 2) { (it as InternalVideoSource.Smb).remotePath.isNotEmpty() })
        assertTrue(scope.contains(current.copy(remotePath = "private/b/sub/movie.mp4")))
        assertFalse(scope.contains(current.copy(remotePath = "private2/b/movie.mp4")))
        assertFalse(scope.contains(current.copy(sourceId = 2)))
    }

    @Test
    fun individualHiddenFileCannotExposeDescendants() = runBlocking {
        val source = InternalVideoSource.Local("/movies/.clip.mp4")
        val scope = requireNotNull(videoHistoryScope(source, 2) { false })
        assertTrue(scope.contains(source))
        assertFalse(scope.contains(InternalVideoSource.Local("/movies/hidden/clip.mp4")))
    }
}
