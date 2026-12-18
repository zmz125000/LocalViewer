package com.hippo.ehviewer.ui.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import java.io.ByteArrayOutputStream

// PGS segments span PES packets. Media3 expects a complete display set,
// including the END segment, or a single complete DVD subpicture unit.
internal class BitmapPackets(private val pgs: Boolean, private val emit: (Long, ByteArray) -> Unit) {
    private val buffer = ByteArrayOutputStream()
    private val header = ByteArray(3)
    private val prefix = if (pgs) 3 else 2
    private var filled = 0
    private var remaining = 0
    private var start = C.TIME_UNSET

    fun reset() {
        buffer.reset()
        filled = 0
        remaining = 0
        start = C.TIME_UNSET
    }

    fun append(timeUs: Long, bytes: ByteArray) {
        var pos = 0
        while (pos < bytes.size) {
            if (filled < prefix) {
                if (filled == 0) {
                    if (pgs && bytes[pos].toInt() == 0x16) buffer.reset()
                    if (buffer.size() == 0) start = timeUs
                }
                header[filled++] = bytes[pos++]
                if (filled < prefix) continue
                val length = ((header[prefix - 2].toInt() and 255) shl 8) or (header[prefix - 1].toInt() and 255)
                remaining = if (pgs) length else length - 2
                if ((!pgs && length < 4) || buffer.size() + length > 4194304) return reset()
                buffer.write(header, 0, prefix)
            }
            val count = minOf(bytes.size - pos, remaining)
            buffer.write(bytes, pos, count)
            remaining -= count
            pos += count
            if (remaining == 0) {
                filled = 0
                if (!pgs || header[0] == 0x80.toByte()) {
                    if (start != C.TIME_UNSET) emit(start, buffer.toByteArray())
                    reset()
                }
            }
        }
    }
}

@UnstableApi
internal fun TrackOutput.bitmapPackets(pgs: Boolean) = BitmapPackets(pgs) { time, data ->
    sampleData(ParsableByteArray(data), data.size)
    sampleMetadata(time, C.BUFFER_FLAG_KEY_FRAME, data.size, 0, null)
}

@UnstableApi
internal fun subtitleTsExtractor(subtitles: SubtitleParser.Factory): TsExtractor {
    val defaults = DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
    val readers = object : TsPayloadReader.Factory by defaults {
        override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? = if (streamType == 0x90) PesReader(PgsReader(esInfo.language)) else defaults.createPayloadReader(streamType, esInfo)
    }
    return TsExtractor(TsExtractor.MODE_SINGLE_PMT, 0, subtitles, TimestampAdjuster(0), readers, 188 * 3072)
}

@UnstableApi
private class PgsReader(private val language: String?) : ElementaryStreamReader {
    private lateinit var packets: BitmapPackets
    private var time = C.TIME_UNSET

    override fun createTracks(output: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
        ids.generateNewId()
        val track = output.track(ids.trackId, C.TRACK_TYPE_TEXT)
        track.format(Format.Builder().setId(ids.formatId).setLanguage(language).setSampleMimeType(MimeTypes.APPLICATION_PGS).build())
        packets = track.bitmapPackets(true)
    }

    override fun seek() = packets.reset()

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        time = pesTimeUs
    }

    override fun consume(data: ParsableByteArray) {
        val bytes = ByteArray(data.bytesLeft())
        data.readBytes(bytes, 0, bytes.size)
        packets.append(time, bytes)
    }
}
