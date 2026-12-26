package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import com.hippo.ehviewer.library.videothumb.isHigh10Avc
import java.io.IOException

@UnstableApi
internal fun videoExtractorsFactory(
    subtitles: SubtitleParser.Factory,
    videoOnly: Boolean = false,
    sources: DataSource.Factory? = null,
    softwareAvchdUri: Uri? = null,
) = object : ForwardingExtractorsFactory(
    DefaultExtractorsFactory()
        .setSubtitleParserFactory(subtitles)
        // AVCHD open GOPs may use non-IDR I pictures and omit access unit delimiters.
        .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        // High-bitrate AVCHD can have more than 600 packets between PCR samples.
        .setTsExtractorTimestampSearchBytes(188 * 3072),
) {
    override fun createExtractors(): Array<Extractor> = configureExtractors(super.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val defaults = configureExtractors(super.createExtractors(uri, responseHeaders), uri)
        if (sources == null || videoOnly || !FfmpegLibrary.isAvailable()) return defaults
        return Array(defaults.size + 1) { index ->
            if (index == 0) LegacyVideoExtractor(uri, sources, uri == softwareAvchdUri) else SoftwareCodecExtractor(defaults[index - 1])
        }
    }

    private fun configureExtractors(extractors: Array<Extractor>, uri: Uri? = null): Array<Extractor> = Array(extractors.size) { index ->
        when (val extractor = extractors[index]) {
            is MatroskaExtractor -> AttachmentSkippingMatroskaExtractor(subtitles, videoOnly, uri, sources)
            is TsExtractor -> PacketizedTsExtractor(if (videoOnly) extractor else subtitleTsExtractor(subtitles), uri, sources).let { if (videoOnly) VideoTrackExtractor(it) else it }
            else -> if (videoOnly) VideoTrackExtractor(extractor) else extractor
        }
    }
}

// Media3 can derive codecs from the SPS, hiding a conflicting QuickTime avcC header.
internal fun legacyCameraAvc(codecs: String?, width: Int, height: Int, rotation: Int): Boolean = (codecs?.startsWith("avc1.64", true) == true && codecs.takeLast(2).equals("0d", true)) ||
    (codecs?.startsWith("avc1.42", true) == true && codecs.takeLast(2).equals("0d", true) && width > 0 && width % 16 != 0) ||
    (rotation != 0 && width in 1..720 && height in 1..576)

// The first five AudioSpecificConfig bits are the MPEG-4 audio object type.
internal fun isAacMain(config: ByteArray?): Boolean = config != null && config.size >= 2 && (config[0].toInt() ushr 3) == 1

// Field-coded transport streams can stall hardware decoders after the first picture.
// Inspect the SPS rather than guessing from the nominal frame rate or resolution.
@UnstableApi
internal fun allowsAvcFields(initialization: List<ByteArray>): Boolean = initialization.any { data ->
    val start = NalUnitUtil.findNalUnit(data, 0, data.size, BooleanArray(3))
    if (start + 3 >= data.size || NalUnitUtil.getNalUnitType(data, start) != NalUnitUtil.H264_NAL_UNIT_TYPE_SPS) return@any false
    try {
        !NalUnitUtil.parseSpsNalUnit(data, start + 3, data.size).frameMbsOnlyFlag
    } catch (_: RuntimeException) {
        false
    }
}

@UnstableApi
private class SoftwareCodecExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    private val transportStream = extractor is PacketizedTsExtractor

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                val track = super.track(id, type)
                if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) return track
                return object : ForwardingTrackOutput(track) {
                    override fun format(format: Format) {
                        val mime = format.sampleMimeType
                        val softwareMime = when {
                            mime == MimeTypes.AUDIO_AAC && format.drmInitData == null &&
                                isAacMain(format.initializationData.firstOrNull()) -> "audio/x-lv-aac"
                            mime == MimeTypes.VIDEO_H263 -> "video/x-lv-h263"
                            mime == MimeTypes.VIDEO_MP4V -> "video/x-lv-mpeg4"
                            mime == MimeTypes.VIDEO_H264 && (
                                isHigh10Avc(format.codecs, format.initializationData) ||
                                    (transportStream && allowsAvcFields(format.initializationData)) ||
                                    legacyCameraAvc(format.codecs, format.width, format.height, format.rotationDegrees)
                                ) -> "video/x-lv-h264"
                            else -> null
                        }
                        super.format(if (softwareMime == null) format else format.buildUpon().setSampleMimeType(softwareMime).build())
                    }
                }
            }
        })
    }
}

@UnstableApi
private class VideoTrackExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) super.track(id, type) else DiscardingTrackOutput()
        })
    }
}

/** Media3 ignores attachments. Request an input seek instead of reading and discarding large payloads. */
@UnstableApi
internal class AttachmentSkippingMatroskaExtractor(
    subtitles: SubtitleParser.Factory,
    videoOnly: Boolean,
    private val uri: Uri?,
    private val sources: DataSource.Factory?,
) : ForwardingExtractor(MatroskaWithAttachmentSeek(subtitles, videoOnly)) {
    private val mkv get() = underlyingImplementation as MatroskaWithAttachmentSeek
    private var length = -1L
    private var fallback: MatroskaFallbackSeekMap? = null

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) {
                if (seekMap.isSeekable || seekMap.durationUs <= 0 || length <= 0) {
                    super.seekMap(seekMap)
                    return
                }
                val map = MatroskaFallbackSeekMap(seekMap.durationUs)
                fallback = map
                if (uri != null && sources != null) {
                    val size = minOf(length, 256L * 1024).toInt()
                    val source = sources.createDataSource()
                    try {
                        try {
                            source.open(DataSpec.Builder().setUri(uri).setPosition(length - size).setLength(size.toLong()).build())
                            map.readTail(DataSourceUtil.readExactly(source, size), length, mkv.segment, mkv.scaleNs, mkv.video)
                        } finally {
                            source.close()
                        }
                    } catch (_: IOException) {
                        // An optional tail range must not prevent sequential playback.
                    }
                }
                super.seekMap(map)
            }

            override fun track(id: Int, type: Int): TrackOutput {
                val out = super.track(id, type)
                if (type != C.TRACK_TYPE_VIDEO) return out
                return object : ForwardingTrackOutput(out) {
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                        if (flags and C.BUFFER_FLAG_KEY_FRAME != 0) fallback?.record(timeUs, mkv.cluster)
                        super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    }
                }
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        length = input.length
        super.read(input, seekPosition)
    } catch (request: AttachmentSeek) {
        seekPosition.position = request.position
        Extractor.RESULT_SEEK
    }

    private class AttachmentSeek(val position: Long) : IOException()

    private class MatroskaWithAttachmentSeek(subtitles: SubtitleParser.Factory, private val videoOnly: Boolean) : MatroskaExtractor(subtitles) {
        private var attachmentEnd = -1L
        private var zlibCompression = false

        var segment = -1L
        var cluster = -1L
        var video = -1L
        var scaleNs = 1_000_000L

        override fun startMasterElement(id: Int, contentPosition: Long, contentSize: Long) {
            when (id) {
                TRACK_ENTRY_ID -> zlibCompression = false
                0x18538067 -> segment = contentPosition
                // Media3 can resume at the cluster payload, before its Timestamp.
                0x1F43B675 -> cluster = contentPosition
            }
            super.startMasterElement(id, contentPosition, contentSize)
        }

        override fun integerElement(id: Int, value: Long) {
            if (id == 0x2AD7B1) scaleNs = value
            if (id == CONTENT_COMPRESSION_ALGORITHM_ID && value == 0L) {
                zlibCompression = true
                return
            }
            super.integerElement(id, value)
        }

        override fun endMasterElement(id: Int) {
            if (id != TRACK_ENTRY_ID) return super.endMasterElement(id)
            val track = getCurrentTrack(id)
            // PgsParser already inflates zlib samples. Keep the original packets and
            // delegate other codecs back to Media3's compression validation.
            if (zlibCompression && track.codecId != "S_HDMV/PGS") {
                super.integerElement(CONTENT_COMPRESSION_ALGORITHM_ID, 0L)
            }
            if (track.type == C.TRACK_TYPE_VIDEO) {
                if (video < 0) video = track.number.toLong()
                val original = track.codecId
                val software = matroskaSoftwareVideo(original, track.codecPrivate)
                if (software != null && FfmpegLibrary.isAvailable()) {
                    val (decoder, headers) = software
                    // Media3 drops unknown tracks. Use its opaque VP8 block handling to
                    // register the track, then restore the codec before Tracks emits formats.
                    track.codecId = "V_VP8"
                    super.endMasterElement(id)
                    track.codecId = original
                    track.format = checkNotNull(track.format).buildUpon()
                        .setContainerMimeType(MimeTypes.VIDEO_MATROSKA)
                        .setCodecs(original)
                        .setSampleMimeType("video/x-lv-$decoder")
                        .setInitializationData(listOfNotNull(headers?.takeIf { it.isNotEmpty() }))
                        .build()
                    return
                }
            } else if (videoOnly && !track.codecId.isNullOrEmpty()) {
                // Unsupported tracks take MatroskaExtractor's block-skip path, before sample parsing.
                track.codecId = ""
            }
            super.endMasterElement(id)
        }

        override fun getElementType(id: Int): Int = if (id == ATTACHMENTS_ID) EbmlProcessor.ELEMENT_TYPE_BINARY else super.getElementType(id)

        override fun binaryElement(id: Int, contentSize: Int, input: ExtractorInput) {
            if (id != ATTACHMENTS_ID) {
                super.binaryElement(id, contentSize, input)
                return
            }
            // DefaultEbmlReader leaves the binary element pending when its callback throws.
            // It calls us again at the new position, where the payload is already skipped.
            val start = input.position
            if (start == attachmentEnd) {
                attachmentEnd = -1L
                return
            }
            if (contentSize >= MIN_ATTACHMENT_SEEK_BYTES && contentSize.toLong() <= input.length - start) {
                attachmentEnd = start + contentSize
                throw AttachmentSeek(attachmentEnd)
            }
            input.skipFully(contentSize)
        }

        override fun seek(position: Long, timeUs: Long) {
            attachmentEnd = -1L
            cluster = -1L
            super.seek(position, timeUs)
        }
    }

    private companion object {
        const val ATTACHMENTS_ID = 0x1941A469
        const val TRACK_ENTRY_ID = 0xAE
        const val CONTENT_COMPRESSION_ALGORITHM_ID = 0x4254
        const val MIN_ATTACHMENT_SEEK_BYTES = 64 * 1024
    }
}
