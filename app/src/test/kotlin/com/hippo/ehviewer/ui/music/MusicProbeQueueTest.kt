package com.hippo.ehviewer.ui.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicProbeQueueTest {
    @Test
    fun backgroundCueAndTagReadsShareOneSlotWhileVisibleTracksCanProceed() = runBlocking {
        val queue = MusicProbeQueue<String>()
        val gate = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        fun request(name: String, priority: ProbePriority) = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.run(name, priority) {
                reads.add(name)
                gate.await()
            }
        }
        val cue = request("album.cue", ProbePriority.Grouping)
        val tag = request("album.flac", ProbePriority.Grouping)
        val cell = request("visible.flac", ProbePriority.Visible)
        assertEquals(listOf("album.cue", "visible.flac"), reads)
        gate.complete(Unit)
        cue.join()
        cell.join()
        tag.join()
        assertEquals(listOf("album.cue", "visible.flac", "album.flac"), reads)
    }

    @Test
    fun playbackAndVisibleFilesOvertakeGrouping() = runBlocking {
        val queue = MusicProbeQueue<String>()
        val order = mutableListOf<String>()
        val gate = CompletableDeferred<Unit>()
        fun request(name: String, priority: ProbePriority) = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.run(name, priority) {
                order.add(name)
                gate.await()
            }
        }
        val first = request("one", ProbePriority.Visible)
        val second = request("two", ProbePriority.Visible)
        val scan = request("scan", ProbePriority.Grouping)
        val cell = request("cell", ProbePriority.Visible)
        val player = request("player", ProbePriority.Playback)
        assertEquals(listOf("one", "two"), order)
        first.cancelAndJoin()
        second.cancelAndJoin()
        gate.complete(Unit)
        player.join()
        cell.join()
        scan.join()
        assertEquals(listOf("one", "two", "player", "cell", "scan"), order)
    }

    @Test
    fun duplicateWaitsWithoutTakingAnotherSlotAndCancelledWaiterDoesNotRead() = runBlocking {
        val queue = MusicProbeQueue<String>()
        val gate = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        fun request(key: String) = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.run(key, ProbePriority.Visible) {
                reads.add(key)
                gate.await()
            }
        }
        val first = request("same")
        val duplicate = request("same")
        val other = request("other")
        assertEquals(listOf("same", "other"), reads)
        duplicate.cancelAndJoin()
        gate.complete(Unit)
        first.join()
        other.join()
        assertEquals(listOf("same", "other"), reads)
    }
}
