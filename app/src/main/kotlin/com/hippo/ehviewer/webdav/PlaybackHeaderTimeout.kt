package com.hippo.ehviewer.webdav

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Interceptor
import okhttp3.Response

/** The client interceptor strips this marker before any network request. */
internal const val PLAYBACK_DEADLINE_HEADER = "X-LocalViewer-Playback-Deadline"

internal class PlaybackHeaderTimeout(private val timeoutMs: Long, private val allRequests: Boolean = false) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!allRequests && request.header(PLAYBACK_DEADLINE_HEADER) == null) return chain.proceed(request)
        val remaining = if (allRequests) request.header(PLAYBACK_DEADLINE_HEADER)?.toLongOrNull() else null
        val waiting = AtomicBoolean(true)
        val deadline = deadlines.schedule({
            if (waiting.compareAndSet(true, false)) chain.call().cancel()
        }, minOf(timeoutMs, remaining ?: timeoutMs), TimeUnit.MILLISECONDS)
        try {
            val response = try {
                chain.proceed(request.newBuilder().removeHeader(PLAYBACK_DEADLINE_HEADER).build())
            } catch (error: IOException) {
                if (waiting.getAndSet(false)) throw error
                throw SocketTimeoutException("Media server playback response headers timed out").apply { initCause(error) }
            }
            if (waiting.getAndSet(false)) return response
            response.close()
            throw SocketTimeoutException("Media server playback response headers timed out")
        } finally {
            waiting.set(false)
            deadline.cancel(false)
        }
    }

    private companion object {
        val deadlines = ScheduledThreadPoolExecutor(1) { work ->
            Thread(work, "media-server-playback-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
