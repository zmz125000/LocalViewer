package com.hippo.ehviewer.library.videothumb

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Millisecond-clock AVIs may use an empty chunk and a 16-byte idx1 entry for
// every skipped tick. Avoid loading several MiB of index before the first frame.
internal const val AVI_HEADER_BYTES = 144

internal fun deferAviIndex(header: ByteArray): Boolean {
    if (header.size < AVI_HEADER_BYTES) return false
    val data = ByteBuffer.wrap(header)
    if (data.getInt(0) != 0x52494646 || data.getInt(8) != 0x41564920 ||
        data.getInt(20) != 0x6864726c || data.getInt(24) != 0x61766968
    ) {
        return false
    }
    data.order(ByteOrder.LITTLE_ENDIAN)
    val flags = data.getInt(44)
    // AVIF_MUSTUSEINDEX and non-interleaved files require the index for playback.
    if (flags and 0x20 != 0 || flags and 0x100 == 0) return false
    if (data.getInt(32) in 1..5000 && data.getInt(48) >= 131072) return true
    // Some writers put the actual frame rate in avih and the tick rate in strh.
    if (data.getInt(100) != 0x68727473 || data.getInt(108) != 0x73646976) return false
    val scale = data.getInt(128)
    return scale > 0 && data.getInt(132) >= 200L * scale && data.getInt(140) >= 131072
}

object VideoContainers {
    private const val LARGE_FILE_BYTES = 100L * 1024L * 1024L
    private const val SNIFF_BYTES = 4096

    /** Sniffs the head (not the file name) and opens the matching index. */
    suspend fun open(cache: BlockCache): ContainerIndex {
        val head = cache.bytes(0, SNIFF_BYTES)
        return when {
            Mp4Index.sniff(head) -> Mp4Index.open(cache)
            MkvIndex.sniff(head) -> MkvIndex.open(cache)
            TsIndex.sniff(head) -> TsIndex.open(cache)
            else -> throw UnsupportedVideoException("unknown container")
        }
    }

    /**
     * Seek targets in try order: large files 2:00 → 30s → 2s → 0, others 2s → 30s → 0.
     * Clamped inside a known duration; the caller stops at the first non-black frame.
     */
    fun candidateTimesUs(durationUs: Long?, sizeBytes: Long): List<Long> {
        val base = if (sizeBytes > LARGE_FILE_BYTES) {
            listOf(120_000_000L, 30_000_000L, 2_000_000L, 0L)
        } else {
            listOf(2_000_000L, 30_000_000L, 0L)
        }
        if (durationUs == null || durationUs <= 0) return base
        val last = durationUs * 9 / 10
        return base.map { minOf(it, last) }.distinct()
    }
}
