package com.hippo.ehviewer.ui.player

import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.hippo.ehviewer.library.videothumb.TsIndex

/** Expose 188-byte packets to Media3, including its duration probe and binary seeker. */
@UnstableApi
internal class PacketizedTsExtractor(delegate: Extractor) : ForwardingExtractor(delegate) {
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
        val layout = packets ?: return super.init(output)
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                super.seekMap(object : SeekMap by seekMap {
                    private fun physical(point: SeekPoint) = SeekPoint(point.timeUs, layout.physical(point.position))

                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                        val points = seekMap.getSeekPoints(timeUs)
                        return SeekMap.SeekPoints(physical(points.first), physical(points.second))
                    }
                })
            }
        })
    }

    override fun seek(position: Long, timeUs: Long) {
        source = null
        normalized = null
        super.seek(packets?.logical(position) ?: position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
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
