package com.hippo.ehviewer.webdav

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Last HTTP result per source configuration; this does not imply a persistent HTTP session. */
internal class WebDavConnectionState {
    data class Request(val source: String, val generation: Long)

    private var generation = 0L
    private val connected = MutableStateFlow<Set<String>>(emptySet())
    val sources = connected.asStateFlow()

    // OkHttp catalog calls validate the server's response body, including Subsonic
    // authentication errors delivered with HTTP 200, before reporting success.
    suspend fun <T> track(source: String, block: suspend () -> T): T {
        val request = begin(source)
        return try {
            block().also { response(request, 200) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            when (error) {
                is MediaServerHttpError -> response(request, error.status)
                is MediaPolicyError -> Unit
                else -> failed(request)
            }
            throw error
        }
    }

    @Synchronized
    fun begin(source: String) = Request(source, generation)

    @Synchronized
    fun response(request: Request, status: Int) {
        // An HTTP response confirms reachability independently of request success.
        finish(request, status in 200..599)
    }

    @Synchronized
    fun failed(request: Request) = finish(request, false)

    private fun finish(request: Request, success: Boolean) {
        if (request.generation != generation) return
        if ((request.source in connected.value) == success) return
        connected.value = if (success) connected.value + request.source else connected.value - request.source
    }

    @Synchronized
    fun invalidate(source: String? = null) {
        // Responses from the previous network or credentials must not bring the icon back.
        generation++
        connected.value = if (source == null) emptySet() else connected.value - source
    }
}
