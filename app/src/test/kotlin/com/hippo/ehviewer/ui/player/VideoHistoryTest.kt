package com.hippo.ehviewer.ui.player

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHistoryTest {
    private val current = InternalVideoSource.Smb(1, "private/a/movie.mkv")

    @Test
    fun fillsThreeHundredVisibleVideosAcrossPages() = runBlocking {
        fun video(id: Int) = current.copy(remotePath = "$id.mp4")
        val first = VideoHistoryRows((1..300).map { video(it) to (it == 1) }) {
            VideoHistoryRows((301..600).map { video(it) to false }) { error("Unnecessary page") }
        }
        val shown = first.recentVideos(null, emptySet()) { it == video(2) }
        assertEquals((3..302).map(::video), shown)
    }

    @Test
    fun fullPageDoesNotLoadOlderRows() = runBlocking {
        val first = VideoHistoryRows(List(300) { current.copy(remotePath = "$it.mp4") to false }) { error("Unnecessary page") }
        assertEquals(300, first.recentVideos(null, emptySet()) { false }.size)
    }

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
