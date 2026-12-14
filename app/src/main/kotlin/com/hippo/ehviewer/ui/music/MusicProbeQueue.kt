package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.WebDavCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ProbePriority { Playback, Visible, Grouping }

private val probes = MusicProbeQueue<BrowseCover>()

internal suspend fun <T> MusicTrack.withMusicProbe(priority: ProbePriority, read: suspend () -> T): T = probes.run(source, priority) {
    when (source) {
        is BrowseCover.Smb -> SmbCache.withBrowseThumbFetchSlot(read)
        is BrowseCover.WebDav -> WebDavCache.withBrowseThumbFetchSlot(read)
        else -> read()
    }
}

/** Reserve two file reads across suspensions. A second request for the same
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
        while (active.size < 2) {
            val next = waiting.asSequence()
                .filter { candidate -> active.none { it.key == candidate.key } }
                .minByOrNull { it.priority } ?: return
            // Leave capacity for the next foreground request during a folder scan.
            if (next.priority == ProbePriority.Grouping && active.isNotEmpty()) return
            waiting.remove(next)
            active.add(next)
            next.ready.complete(Unit)
        }
    }
}
