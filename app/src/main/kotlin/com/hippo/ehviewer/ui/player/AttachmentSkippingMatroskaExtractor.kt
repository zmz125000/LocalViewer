package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.mkv.EbmlProcessor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException

@UnstableApi
internal fun videoExtractorsFactory(subtitles: SubtitleParser.Factory) = object : ForwardingExtractorsFactory(DefaultExtractorsFactory().setSubtitleParserFactory(subtitles)) {
    override fun createExtractors(): Array<Extractor> = replaceMatroska(super.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> = replaceMatroska(super.createExtractors(uri, responseHeaders))

    private fun replaceMatroska(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { index ->
        val extractor = extractors[index]
        if (extractor is MatroskaExtractor) AttachmentSkippingMatroskaExtractor(subtitles) else extractor
    }
}

/** Media3 ignores attachments. Request an input seek instead of reading and discarding large payloads. */
@UnstableApi
internal class AttachmentSkippingMatroskaExtractor(subtitles: SubtitleParser.Factory) :
    ForwardingExtractor(MatroskaWithAttachmentSeek(subtitles)) {
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        super.read(input, seekPosition)
    } catch (request: AttachmentSeek) {
        seekPosition.position = request.position
        Extractor.RESULT_SEEK
    }

    private class AttachmentSeek(val position: Long) : IOException()

    private class MatroskaWithAttachmentSeek(subtitles: SubtitleParser.Factory) : MatroskaExtractor(subtitles) {
        private var attachmentEnd = -1L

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
        const val MIN_ATTACHMENT_SEEK_BYTES = 64 * 1024
    }
}
