package com.hippo.ehviewer.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Give Android a short window to announce the replacement route before spending playback retries. */
internal object PlaybackHandoff {
    private val lostAt = MutableStateFlow<Long?>(null)

    fun lost() {
        lostAt.value = System.nanoTime()
    }

    fun available() {
        lostAt.value = null
    }

    suspend fun awaitRoute() {
        val start = lostAt.value ?: return
        val remaining = 2500L - (System.nanoTime() - start) / 1_000_000L
        if (remaining > 0) withTimeoutOrNull(remaining) { lostAt.first { it == null } }
    }
}
