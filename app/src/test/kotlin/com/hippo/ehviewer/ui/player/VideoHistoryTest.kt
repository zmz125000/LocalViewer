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
        fun page(start: Int): VideoHistoryRows = VideoHistoryRows((start until start + 50).map { VideoHistoryEntry(video(it), it == 1) }) {
            check(start < 301)
            page(start + 50)
        }
        val shown = page(1).recentVideos(null, emptySet()) { it == video(2) }
        assertEquals((3..302).map(::video), shown.map { it.source })
    }

    @Test
    fun previewOnlyWaitsForFirstVisibleRows() = runBlocking {
        val videos = (0..110).map { current.copy(remotePath = "$it.mp4") }
        val page = VideoHistoryRows(videos.mapIndexed { index, video -> VideoHistoryEntry(video, index == 0) })
        var checked = 0
        val previews = mutableListOf<List<VideoHistoryEntry>>()
        val shown = page.recentVideos(null, emptySet(), preview = {
            assertEquals(it.size + 1, checked)
            previews.add(it)
        }) {
            checked++
            it == videos[1]
        }
        assertEquals(videos.drop(2), shown.map { it.source })
        assertEquals(listOf(shown.take(50), shown.take(100)), previews)
    }

    @Test
    fun fullPageDoesNotLoadOlderRows() = runBlocking {
        val first = VideoHistoryRows(List(300) { VideoHistoryEntry(current.copy(remotePath = "$it.mp4"), false) }) { error("Unnecessary page") }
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
