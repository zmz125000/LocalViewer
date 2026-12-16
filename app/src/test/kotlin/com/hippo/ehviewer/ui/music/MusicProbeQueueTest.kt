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
    fun publishesReadyTracksWhileAnEarlierReadIsBlocked() = runBlocking {
        val firstBatch = CompletableDeferred<Map<Int, Int>>()
        val result = kotlinx.coroutines.withTimeout(5000) {
            scanMusicTags(6, publish = { batch: Map<Int, Int> -> firstBatch.complete(batch) }) { index ->
                if (index == 0) firstBatch.await()
                index
            }
        }
        assertEquals((1..5).toList(), firstBatch.await().values.toList())
        assertEquals((0..5).toList(), result)
    }

    @Test
    fun scanUsesFourWorkersAndRetainsListingOrder() = runBlocking {
        val progress = MusicScanProgress(8)
        var active = 0
        var peak = 0
        val result = scanMusicTags(8) { index ->
            peak = maxOf(peak, ++active)
            kotlinx.coroutines.yield()
            if (index == 0) kotlinx.coroutines.yield()
            active--
            progress.advance()
            index
        }
        assertEquals(4, peak)
        assertEquals((0..7).toList(), result)
        assertEquals(8, progress.completed.value)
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
        request("three", ProbePriority.Grouping)
        request("four", ProbePriority.Grouping)
        val scan = request("scan", ProbePriority.Grouping)
        val cell = request("cell", ProbePriority.Visible)
        val player = request("player", ProbePriority.Playback)
        assertEquals(listOf("one", "two", "three", "four"), order)
        first.cancelAndJoin()
        second.cancelAndJoin()
        gate.complete(Unit)
        player.join()
        cell.join()
        scan.join()
        assertEquals(listOf("one", "two", "three", "four", "player", "cell", "scan"), order)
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
