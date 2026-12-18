package com.hippo.ehviewer.library

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test

class PlaybackHandoffTest {
    @Test
    fun replacementRouteReleasesAllReadersAndFutureOpens() = runBlocking {
        PlaybackHandoff.lost()
        try {
            val reads = List(2) { async(start = CoroutineStart.UNDISPATCHED) { PlaybackHandoff.awaitRoute() } }
            reads.forEach { assertFalse(it.isCompleted) }
            PlaybackHandoff.available()
            withTimeout(1000) {
                reads.forEach { it.await() }
                PlaybackHandoff.awaitRoute()
            }
        } finally {
            PlaybackHandoff.available()
        }
    }
}
