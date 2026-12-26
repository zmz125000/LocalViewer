package com.hippo.ehviewer.util

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Timing for a verified route that remains available during background renewal. */
internal class RouteLifetime(now: Long = System.nanoTime()) {
    private val expiresAt = now + TimeUnit.MINUTES.toNanos(30)
    private var refreshAt = now + TimeUnit.MINUTES.toNanos(25)

    fun expired(now: Long) = now >= expiresAt

    /** Call under the route cache lock. */
    fun startRefresh(now: Long): Boolean {
        if (now < refreshAt) return false
        refreshAt = now + TimeUnit.MINUTES.toNanos(1)
        return true
    }
}

internal suspend fun <T : Any> firstVerifiedRoute(
    candidates: List<T>,
    probe: suspend (T) -> Unit,
): T = coroutineScope {
    val results = Channel<Result<T>>(candidates.size)
    val jobs = candidates.map { root ->
        launch {
            val result = try {
                probe(root)
                Result.success(root)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            }
            results.send(result)
        }
    }
    try {
        var failure: Throwable = IOException("No reachable media server address")
        repeat(candidates.size) {
            val result = results.receive()
            result.getOrNull()?.let { return@coroutineScope it }
            failure = result.exceptionOrNull() ?: failure
        }
        throw failure
    } finally {
        jobs.forEach { it.cancel() }
    }
}
