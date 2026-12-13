package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.IOException
import java.nio.ByteBuffer

internal fun hasLegacyVideoHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 12) return false
    val header = ByteBuffer.wrap(bytes)
    return when (val magic = header.int) {
        0x52494646 -> header.getInt(8) == 0x41564920 // RIFF AVI
        0x3026b275, // ASF
        0x000001ba, // MPEG program stream
        0x4f676753, // Ogg
        -> true
        else -> magic ushr 8 == 0x464c56 // FLV
    }
}

/** Sequential packets come from Media3. Only synchronous libavformat index probes need a second range. */
@Keep
@UnstableApi
internal class LegacyVideoExtractor(private val uri: Uri, private val sources: DataSource.Factory) : Extractor {
    private lateinit var output: ExtractorOutput
    private val tracks = mutableMapOf<Int, TrackOutput>()
    private var handle = 0L
    private var seekUs = -1L
    private var input: ExtractorInput? = null
    private var probe: DataSource? = null
    private var probePosition = -1L

    override fun sniff(input: ExtractorInput): Boolean {
        val bytes = ByteArray(12)
        if (!input.peekFully(bytes, 0, bytes.size, true)) return false
        return hasLegacyVideoHeader(bytes) && FfmpegLibrary.isAvailable()
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        this.input = input
        val position = try {
            if (handle == 0L) {
                val info = LongArray(2)
                handle = open(input.length, info)
                if (handle == 0L) throw IOException("No supported video stream")
                val duration = info[0].takeIf { it > 0 } ?: C.TIME_UNSET
                val canSeek = input.length > 0 && duration > 0
                output.seekMap(object : SeekMap {
                    override fun isSeekable() = canSeek
                    override fun getDurationUs() = duration

                    // FFmpeg resolves the time against its own index on the loader thread.
                    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0))
                })
                output.endTracks()
                info[1]
            } else {
                readPacket(handle, seekUs).also { seekUs = -1 }
            }
        } finally {
            this.input = null
            closeProbe()
        }
        return when {
            position == -1L -> Extractor.RESULT_END_OF_INPUT
            position < 0 -> throw IOException("FFmpeg demux or seek failed")
            position != input.position && position != input.length -> {
                seekPosition.position = position
                Extractor.RESULT_SEEK
            }
            else -> Extractor.RESULT_CONTINUE
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        seekUs = if (handle == 0L && timeUs == 0L) -1L else timeUs
    }

    override fun release() {
        close(handle)
        handle = 0
    }

    private fun closeProbe() {
        val source = probe
        probe = null
        probePosition = -1
        source?.close()
    }

    private fun readAt(position: Long, data: ByteArray): Int {
        val current = checkNotNull(input)
        if (position == current.position) return current.read(data, 0, data.size)
        if (position != probePosition) {
            closeProbe()
            val source = sources.createDataSource()
            probe = source
            source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            probePosition = position
        }
        return checkNotNull(probe).read(data, 0, data.size).also { if (it > 0) probePosition += it }
    }

    private fun track(id: Int, video: Boolean, codec: String, first: Int, second: Int, extra: ByteArray, language: String, aspect: Float) {
        val format = Format.Builder().setId(id).setLanguage(language.ifEmpty { null })
        if (extra.isNotEmpty()) format.setInitializationData(listOf(extra))
        if (video) {
            format.setSampleMimeType("video/x-lv-$codec").setWidth(first).setHeight(second).setPixelWidthHeightRatio(aspect)
        } else {
            val mime = when (codec) {
                "ac3" -> MimeTypes.AUDIO_AC3
                "eac3" -> MimeTypes.AUDIO_E_AC3
                "dca" -> MimeTypes.AUDIO_DTS
                "pcm_s16le" -> {
                    format.setPcmEncoding(C.ENCODING_PCM_16BIT)
                    MimeTypes.AUDIO_RAW
                }
                "mp3" -> MimeTypes.AUDIO_MPEG
                "aac" -> MimeTypes.AUDIO_AAC
                "wmav1", "wmav2", "wmapro", "wmalossless", "mp2", "pcm_dvd", "vorbis" -> "audio/x-lv-$codec"
                else -> return
            }
            format.setSampleMimeType(mime).setSampleRate(first).setChannelCount(second)
        }
        val track = output.track(id, if (video) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO)
        track.format(format.build())
        tracks[id] = track
    }

    private fun sample(id: Int, timeUs: Long, key: Boolean, bytes: ByteArray) {
        val track = tracks[id] ?: return
        track.sampleData(ParsableByteArray(bytes), bytes.size)
        track.sampleMetadata(timeUs, if (key) C.BUFFER_FLAG_KEY_FRAME else 0, bytes.size, 0, null)
    }

    private external fun open(size: Long, info: LongArray): Long
    private external fun readPacket(handle: Long, timeUs: Long): Long
    private external fun close(handle: Long)
}
