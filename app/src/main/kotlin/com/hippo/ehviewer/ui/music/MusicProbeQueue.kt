package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal enum class ProbePriority { Playback, Visible, Grouping }

private val probes = MusicProbeQueue<BrowseCover>()

internal suspend fun <T> MusicTrack.withMusicProbe(priority: ProbePriority, read: suspend () -> T): T = probes.run(source, priority, read)

private const val MUSIC_READ_LIMIT = 4

internal const val MUSIC_BATCH_MS = 400L

// Publish immutable snapshots in listing order even when the four workers finish out of order.
internal suspend fun <T : Any> scanMusicTags(
    count: Int,
    publish: ((Map<Int, T>) -> Unit)? = null,
    read: suspend (Int) -> T,
): List<T> = coroutineScope {
    val next = AtomicInteger()
    val results = MutableList<T?>(count) { null }
    var completed = 0
    val partial = publish?.let { callback ->
        launch {
            var published = 0
            while (true) {
                delay(MUSIC_BATCH_MS)
                val batch = synchronized(results) {
                    if (completed == published || completed == count) {
                        null
                    } else {
                        published = completed
                        buildMap<Int, T> { results.forEachIndexed { i, item -> if (item != null) put(i, item) } }
                    }
                }
                if (batch != null) callback(batch)
            }
        }
    }
    List(minOf(count, MUSIC_READ_LIMIT)) {
        launch {
            while (true) {
                ensureActive()
                val index = next.getAndIncrement()
                if (index >= count) break
                val item = read(index)
                synchronized(results) {
                    results[index] = item
                    completed++
                }
            }
        }
    }.forEach { it.join() }
    partial?.cancel()
    results.requireNoNulls()
}

/** Reserve file reads across suspensions. A second request for the same
 * source waits outside the slots and rechecks the cache when admitted. */
internal class MusicProbeQueue<K> {
    private class Request<K>(val key: K, val priority: ProbePriority) {
        val ready = CompletableDeferred<Unit>()
    }

    private val waiting = mutableListOf<Request<K>>()
    private val active = mutableSetOf<Request<K>>()

    suspend fun <T> run(key: K, priority: ProbePriority, read: suspend () -> T): T {
        val request = Request(key, priority)
        try {
            synchronized(this) {
                waiting.add(request)
                dispatch()
            }
            request.ready.await()
            currentCoroutineContext().ensureActive()
            return read()
        } finally {
            synchronized(this) {
                if (!active.remove(request)) waiting.remove(request)
                dispatch()
            }
        }
    }

    private fun dispatch() {
        while (active.size < MUSIC_READ_LIMIT) {
            val next = waiting.asSequence()
                .filter { candidate -> active.none { it.key == candidate.key } }
                .minByOrNull { it.priority } ?: return
            waiting.remove(next)
            active.add(next)
            next.ready.complete(Unit)
        }
    }
}
