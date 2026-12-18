package com.hippo.ehviewer.ui.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.hippo.ehviewer.library.videothumb.Ebml
import com.hippo.ehviewer.library.videothumb.MkvIndex
import java.util.TreeMap

/** Only used when Media3 has a duration but cannot locate a usable index. */
@UnstableApi
internal class MatroskaFallbackSeekMap(private val duration: Long) : SeekMap {
    private val points = TreeMap<Long, Long>().apply { put(0L, 0L) }

    override fun isSeekable() = true
    override fun getDurationUs() = duration

    @Synchronized
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val point = points.floorEntry(timeUs.coerceAtLeast(0))!!
        return SeekMap.SeekPoints(SeekPoint(point.key, point.value))
    }

    @Synchronized
    fun record(timeUs: Long, cluster: Long) {
        if (timeUs in 0 until duration && cluster > 0 && points.size < 65536) points.putIfAbsent(timeUs, cluster)
    }

    // A muxer can append Cues without backpatching SeekHead. Validate the element
    // and its offsets before using any bytes found by scanning compressed data.
    fun readTail(bytes: ByteArray, length: Long, segment: Long, scaleNs: Long, video: Long) {
        if (segment !in 0 until length || scaleNs <= 0) return
        for (i in bytes.size - 6 downTo 0) {
            if (bytes[i] != 0x1c.toByte() || Ebml.id(bytes, i)?.value != 0x1C53BB6BL) continue
            val size = Ebml.size(bytes, i + 4) ?: continue
            val start = i + 4 + size.length
            if (size.value !in 1L..(bytes.size - start).toLong()) continue
            val cues = MkvIndex.parseCues(bytes.copyOfRange(start, start + size.value.toInt()), video)
            if (cues.isEmpty() || cues.any {
                    it.clusterPosition !in 0 until length - segment || it.time !in 0..Long.MAX_VALUE / scaleNs ||
                        it.time * scaleNs / 1000 >= duration
                }
            ) {
                continue
            }
            for (cue in cues) record(cue.time * scaleNs / 1000, segment + cue.clusterPosition)
            return
        }
    }
}
