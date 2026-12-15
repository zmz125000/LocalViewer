package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.hippo.ehviewer.library.videothumb.BlockCache
import com.hippo.ehviewer.library.videothumb.RangeSource
import com.hippo.ehviewer.library.videothumb.TsIndex
import com.hippo.ehviewer.library.videothumb.UnsupportedVideoException
import java.io.IOException
import kotlinx.coroutines.runBlocking

internal const val TS_PREROLL_US = 1500000L

/** Expose 188-byte packets to Media3, including its duration probe and binary seeker. */
@UnstableApi
internal class PacketizedTsExtractor(delegate: Extractor, private val uri: Uri?, private val sources: DataSource.Factory?) : ForwardingExtractor(delegate) {
    private var videoIndex: TsIndex? = null
    private var pendingUs = 0L
    private var length = -1L
    private var packets: TsPackets? = null
    private var source: ExtractorInput? = null
    private var normalized: ExtractorInput? = null

    override fun sniff(input: ExtractorInput): Boolean {
        val head = ByteArray(940)
        input.peekFully(head, 0, head.size)
        input.resetPeekPosition()
        val stride = TsIndex.detectStride(head)
        if (stride == null || stride == 188) return super.sniff(input)
        packets = TsPackets(stride)
        return true
    }

    override fun init(output: ExtractorOutput) {
        val layout = packets
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                if (!seekMap.isSeekable && length > 0 && uri != null && sources != null) {
                    videoIndex = probeVideo(uri, sources)
                    val duration = videoIndex?.durationUs ?: seekMap.durationUs.takeIf { it > 0 }
                    if (duration != null) {
                        super.seekMap(TsEstimatedSeekMap(length, duration, layout ?: TsPackets(188)))
                        return
                    }
                }
                if (!seekMap.isSeekable) return super.seekMap(seekMap)
                super.seekMap(object : SeekMap by seekMap {
                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        val points = seekMap.getSeekPoints((timeUs - TS_PREROLL_US).coerceAtLeast(0))
                        return SeekMap.SeekPoints(SeekPoint(timeUs, layout?.physical(points.first.position) ?: points.first.position))
                    }
                })
            }
        })
    }

    // Only probe on the loader thread when the transport clock is missing.
    private fun probeVideo(uri: Uri, sources: DataSource.Factory): TsIndex? {
        val ranges = object : RangeSource {
            override val size = length

            override suspend fun read(offset: Long, len: Int): ByteArray {
                val source = sources.createDataSource()
                try {
                    source.open(DataSpec.Builder().setUri(uri).setPosition(offset).setLength(len.toLong()).build())
                    return DataSourceUtil.readExactly(source, len)
                } finally {
                    source.close()
                }
            }
        }
        return try {
            runBlocking { TsIndex.open(BlockCache(ranges, 512 * 1024)).takeIf { it.durationUs != null } }
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedVideoException) {
            null
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        source = null
        normalized = null
        // Start decoding before the requested time so Media3 has a sync frame.
        val prerollUs = (timeUs - TS_PREROLL_US).coerceAtLeast(0)
        pendingUs = if (videoIndex != null) prerollUs else 0L
        super.seek(packets?.logical(position) ?: position, prerollUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        length = input.length
        if (pendingUs > 0) {
            val target = pendingUs
            pendingUs = 0
            val offset = try {
                runBlocking { checkNotNull(videoIndex).positionBefore(target) }
            } catch (_: IOException) {
                input.position
            }
            if (offset != input.position) {
                seekPosition.position = offset
                return Extractor.RESULT_SEEK
            }
        }
        val layout = packets ?: return super.read(input, seekPosition)
        if (source !== input) {
            source = input
            normalized = DefaultExtractorInput(layout.reader(input, input.position), layout.logical(input.position), layout.logical(input.length))
        }
        val result = super.read(checkNotNull(normalized), seekPosition)
        if (result == Extractor.RESULT_SEEK) {
            seekPosition.position = layout.physical(seekPosition.position)
            source = null
            normalized = null
        }
        return result
    }
}

// No PCR binary search is possible. Estimate a packet boundary from the video PTS span.
@UnstableApi
internal class TsEstimatedSeekMap(length: Long, private val duration: Long, private val layout: TsPackets) : SeekMap {
    private val packets = (layout.logical(length) / 188).coerceAtLeast(1)

    override fun isSeekable() = true
    override fun getDurationUs() = duration

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val target = timeUs.coerceIn(0, duration)
        val packet = ((target - TS_PREROLL_US).coerceAtLeast(0).toDouble() / duration * packets).toLong().coerceAtMost(packets - 1)
        return SeekMap.SeekPoints(SeekPoint(target, layout.physical(packet * 188)))
    }
}

@UnstableApi
internal class TsPackets(private val stride: Int) {
    private val prefix = if (stride == 192) 4 else 0

    fun physical(position: Long): Long = if (position <= 0) position else position / 188 * stride + prefix + position % 188

    fun logical(position: Long): Long = if (position <= 0) position else position / stride * 188 + (position % stride - prefix).coerceIn(0, 188)

    // Compact each bulk read in place. Reads may start or end inside the timestamp or parity bytes.
    fun reader(input: DataReader, start: Long): DataReader {
        var position = start
        return DataReader { buffer, offset, length ->
            if (length == 0) return@DataReader 0
            var written = 0
            while (written == 0) {
                val count = input.read(buffer, offset, length)
                if (count <= 0) return@DataReader count
                var consumed = 0
                while (consumed < count) {
                    val within = (position % stride).toInt()
                    val end = minOf(stride, within + count - consumed)
                    val first = maxOf(within, prefix)
                    val bytes = minOf(end, prefix + 188) - first
                    if (bytes > 0) {
                        val from = offset + consumed + first - within
                        buffer.copyInto(buffer, offset + written, from, from + bytes)
                        written += bytes
                    }
                    consumed += end - within
                    position += end - within
                }
            }
            written
        }
    }
}
