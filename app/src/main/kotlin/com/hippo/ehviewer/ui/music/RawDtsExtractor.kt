package com.hippo.ehviewer.ui.music

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ConstantBitrateSeekMap
import androidx.media3.extractor.DtsUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.ts.DtsReader
import androidx.media3.extractor.ts.TsPayloadReader
import java.nio.ByteBuffer

/** Media3 normally feeds DtsReader from MPEG-TS. Bare DTS files have no PES timestamps. */
@UnstableApi
internal class RawDtsExtractor : Extractor {
    private val reader = DtsReader(null, 0, 5408, MimeTypes.AUDIO_DTS)
    private val buffer = ParsableByteArray(32768)
    private var seekMap: SeekMap = SeekMap.Unseekable(androidx.media3.common.C.TIME_UNSET)

    override fun sniff(input: ExtractorInput): Boolean {
        val header = ByteArray(18)
        input.peekFully(header, 0, header.size)
        if (DtsUtil.getFrameType(ByteBuffer.wrap(header).int) != DtsUtil.FRAME_TYPE_CORE) return false
        val frame = DtsUtil.getDtsFrameSize(header)
        val samples = DtsUtil.parseDtsAudioSampleCount(header)
        val rate = DtsUtil.parseDtsFormat(header, "0", null, 0, MimeTypes.AUDIO_DTS, null).sampleRate
        if (frame < header.size || rate <= 0 || samples <= 0) return false
        // Do not assume a fixed core stride for streams with HD extensions.
        if (input.length >= frame * 2L && input.length % frame == 0L) {
            input.advancePeekPosition(frame - header.size)
            input.peekFully(header, 0, header.size)
            if (DtsUtil.getFrameType(ByteBuffer.wrap(header).int) == DtsUtil.FRAME_TYPE_CORE && DtsUtil.getDtsFrameSize(header) == frame) {
                seekMap = ConstantBitrateSeekMap(input.length, 0L, (frame * 8L * rate / samples).toInt(), frame)
            }
        }
        return true
    }

    override fun init(output: ExtractorOutput) {
        reader.createTracks(output, TsPayloadReader.TrackIdGenerator(0, 1))
        output.endTracks()
        output.seekMap(seekMap)
        reader.packetStarted(0L, 0)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val count = input.read(buffer.data, 0, buffer.capacity())
        if (count < 0) {
            reader.endOfInputReached()
            return Extractor.RESULT_END_OF_INPUT
        }
        buffer.reset(count)
        reader.consume(buffer)
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        reader.seek()
        reader.packetStarted(timeUs, 0)
    }

    override fun release() = Unit
}
