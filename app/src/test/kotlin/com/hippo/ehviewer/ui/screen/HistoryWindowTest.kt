package com.hippo.ehviewer.ui.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryWindowTest {
    @Test
    fun folderPinsDoNotConsumeFileSlots() = runBlocking {
        val files = (1..1000).toList()
        val loads = mutableListOf<Pair<Int, Int>>()
        val pages = historyWindows(flowOf(listOf(-1, 0)), flowOf(500, 1000)) { count, offset ->
            loads += count to offset
            files.drop(offset).take(count)
        }.toList()
        assertEquals(listOf(501 to 0, 501 to 500), loads)
        assertEquals((-1..500).toList(), pages.first().rows)
        assertTrue(pages.first().hasMore)
        assertEquals((-1..1000).toList(), pages.last().rows)
        assertFalse(pages.last().hasMore)
    }

    @Test
    fun invalidationRestartsOffsetsWithUpdatedRows() = runBlocking {
        val pins = MutableStateFlow(listOf(-1))
        val limit = MutableStateFlow(2)
        var files = listOf(1, 2, 3, 4)
        val pages = mutableListOf<List<Int>>()
        val job = launch {
            historyWindows(pins, limit) { count, offset -> files.drop(offset).take(count) }.take(3).collect {
                pages.add(it.rows)
                when (pages.size) {
                    1 -> limit.value = 4
                    2 -> {
                        files = listOf(5, 1, 2, 4)
                        pins.value = listOf(-2)
                    }
                }
            }
        }
        job.join()
        assertEquals(listOf(listOf(-1, 1, 2), listOf(-1, 1, 2, 3, 4), listOf(-2, 5, 1, 2, 4)), pages)
    }
}
