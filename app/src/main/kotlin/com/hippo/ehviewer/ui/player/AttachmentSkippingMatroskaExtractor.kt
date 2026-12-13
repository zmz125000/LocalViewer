package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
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
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor
import com.hippo.ehviewer.library.videothumb.isHigh10Avc
import java.io.IOException

@UnstableApi
internal fun videoExtractorsFactory(subtitles: SubtitleParser.Factory, videoOnly: Boolean = false, sources: DataSource.Factory? = null) = object : ForwardingExtractorsFactory(DefaultExtractorsFactory().setSubtitleParserFactory(subtitles)) {
    override fun createExtractors(): Array<Extractor> = configureExtractors(super.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val defaults = configureExtractors(super.createExtractors(uri, responseHeaders))
        if (sources == null || videoOnly || !FfmpegLibrary.isAvailable()) return defaults
        return Array(defaults.size + 1) { index ->
            if (index == 0) LegacyVideoExtractor(uri, sources) else SoftwareVideoExtractor(defaults[index - 1])
        }
    }

    private fun configureExtractors(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { index ->
        when (val extractor = extractors[index]) {
            is MatroskaExtractor -> AttachmentSkippingMatroskaExtractor(subtitles, videoOnly)
            is TsExtractor -> PacketizedTsExtractor(extractor).let { if (videoOnly) VideoTrackExtractor(it) else it }
            else -> if (videoOnly) VideoTrackExtractor(extractor) else extractor
        }
    }
}

// Media3 can derive codecs from the SPS, hiding a conflicting QuickTime avcC header.
internal fun legacyCameraAvc(codecs: String?, width: Int, height: Int, rotation: Int): Boolean = (codecs?.startsWith("avc1.64", true) == true && codecs.takeLast(2).equals("0d", true)) ||
    (rotation != 0 && width in 1..720 && height in 1..576)

@UnstableApi
private class SoftwareVideoExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                val track = super.track(id, type)
                if (type != C.TRACK_TYPE_VIDEO) return track
                return object : ForwardingTrackOutput(track) {
                    override fun format(format: Format) {
                        val mime = format.sampleMimeType
                        val softwareMime = when {
                            mime == MimeTypes.VIDEO_MP4V -> "video/x-lv-mpeg4"
                            mime == MimeTypes.VIDEO_H264 && (
                                isHigh10Avc(format.codecs, format.initializationData) ||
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
internal class AttachmentSkippingMatroskaExtractor(subtitles: SubtitleParser.Factory, videoOnly: Boolean) :
    ForwardingExtractor(MatroskaWithAttachmentSeek(subtitles, videoOnly)) {
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        super.read(input, seekPosition)
    } catch (request: AttachmentSeek) {
        seekPosition.position = request.position
        Extractor.RESULT_SEEK
    }

    private class AttachmentSeek(val position: Long) : IOException()

    private class MatroskaWithAttachmentSeek(subtitles: SubtitleParser.Factory, private val videoOnly: Boolean) : MatroskaExtractor(subtitles) {
        private var attachmentEnd = -1L

        override fun endMasterElement(id: Int) {
            if (videoOnly && id == TRACK_ENTRY_ID) {
                val track = getCurrentTrack(id)
                // Unsupported tracks take MatroskaExtractor's block-skip path, before sample parsing.
                if (track.type != C.TRACK_TYPE_VIDEO && !track.codecId.isNullOrEmpty()) track.codecId = ""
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
            super.seek(position, timeUs)
        }
    }

    private companion object {
        const val ATTACHMENTS_ID = 0x1941A469
        const val TRACK_ENTRY_ID = 0xAE
        const val MIN_ATTACHMENT_SEEK_BYTES = 64 * 1024
    }
}
