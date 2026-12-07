package com.hippo.ehviewer.ui.player

import android.text.Layout
import android.text.SpannableStringBuilder
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.nio.charset.Charset

/**
 * Preserves subtitle positioning (`\an1`–`\an9`, `\pos`, style `Alignment`) for ASS and SubRip
 * while keeping text size and colors consistent with the user's caption preferences.
 */
@UnstableApi
internal class Media3SubtitleParserFactory(
    private val defaults: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory by defaults {
    override fun create(format: Format): SubtitleParser {
        val parser = defaults.create(format)
        return when (format.sampleMimeType) {
            MimeTypes.TEXT_SSA -> wrapSsaParser(parser)
            MimeTypes.APPLICATION_SUBRIP -> wrapSubripParser(parser)
            else -> parser
        }
    }

    private fun wrapSsaParser(parser: SubtitleParser): SubtitleParser = object : SubtitleParser {
        override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

        override fun reset() = parser.reset()

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            outputOptions: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>,
        ) {
            parser.parse(data, offset, length, outputOptions) { sample ->
                val normalized = sample.cues.mapNotNull { cue ->
                    val text = cue.text?.toString()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    Cue.Builder()
                        .setText(text)
                        .apply {
                            if (cue.textAlignment != null) setTextAlignment(cue.textAlignment)
                            if (cue.line != Cue.DIMEN_UNSET) setLine(cue.line, cue.lineType)
                            if (cue.lineAnchor != Cue.TYPE_UNSET) setLineAnchor(cue.lineAnchor)
                            if (cue.position != Cue.DIMEN_UNSET) setPosition(cue.position)
                            if (cue.positionAnchor != Cue.TYPE_UNSET) setPositionAnchor(cue.positionAnchor)
                            setZIndex(cue.zIndex)
                        }
                        .build()
                }
                output.accept(
                    CuesWithTiming(
                        mergeCoincidentPositionedCues(normalized),
                        sample.startTimeUs,
                        sample.durationUs,
                    ),
                )
            }
        }
    }

    private fun wrapSubripParser(parser: SubtitleParser): SubtitleParser = object : SubtitleParser {
        override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

        override fun reset() = parser.reset()

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            outputOptions: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>,
        ) {
            val normalizedBytes = normalizeSubripBytes(data, offset, length)
            val parseData = normalizedBytes ?: data
            val parseOffset = if (normalizedBytes != null) 0 else offset
            val parseLength = normalizedBytes?.size ?: length
            parser.parse(parseData, parseOffset, parseLength, outputOptions) { sample ->
                val adjusted = sample.cues.map { cue ->
                    if (cue.textAlignment != null || cue.positionAnchor == Cue.TYPE_UNSET) {
                        cue
                    } else {
                        val alignment = when (cue.positionAnchor) {
                            Cue.ANCHOR_TYPE_START -> Layout.Alignment.ALIGN_NORMAL
                            Cue.ANCHOR_TYPE_END -> Layout.Alignment.ALIGN_OPPOSITE
                            Cue.ANCHOR_TYPE_MIDDLE -> Layout.Alignment.ALIGN_CENTER
                            else -> null
                        }
                        if (alignment != null) cue.buildUpon().setTextAlignment(alignment).build() else cue
                    }
                }
                output.accept(
                    CuesWithTiming(
                        mergeCoincidentPositionedCues(adjusted),
                        sample.startTimeUs,
                        sample.durationUs,
                    ),
                )
            }
        }
    }
}

private data class CuePositionKey(
    val line: Float,
    val lineType: Int,
    val lineAnchor: Int,
    val position: Float,
    val positionAnchor: Int,
    val textAlignment: Layout.Alignment?,
)

/**
 * Stacks simultaneous cues that share the exact same fractional position (e.g. dual-language
 * `{\an9}` or `{\an8}` lines) with line breaks so [androidx.media3.ui.SubtitleView] does not
 * draw them on top of each other.
 */
@UnstableApi
internal fun mergeCoincidentPositionedCues(cues: List<Cue>): List<Cue> {
    if (cues.size <= 1) return cues
    val keyFor: (Cue) -> CuePositionKey? = { cue ->
        if (cue.bitmap == null && cue.text != null &&
            cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION
        ) {
            CuePositionKey(
                line = cue.line,
                lineType = cue.lineType,
                lineAnchor = cue.lineAnchor,
                position = cue.position,
                positionAnchor = cue.positionAnchor,
                textAlignment = cue.textAlignment,
            )
        } else {
            null
        }
    }

    var hasDuplicate = false
    val seen = HashSet<CuePositionKey>(cues.size)
    for (cue in cues) {
        val key = keyFor(cue) ?: continue
        if (!seen.add(key)) {
            hasDuplicate = true
            break
        }
    }
    if (!hasDuplicate) return cues

    val grouped = LinkedHashMap<CuePositionKey, MutableList<Cue>>(cues.size)
    val result = ArrayList<Cue>(cues.size)
    val keyOrder = ArrayList<Any>(cues.size)
    for (cue in cues) {
        val key = keyFor(cue)
        if (key == null) {
            keyOrder.add(cue)
        } else {
            val bucket = grouped[key]
            if (bucket == null) {
                grouped[key] = mutableListOf(cue)
                keyOrder.add(key)
            } else {
                bucket.add(cue)
            }
        }
    }

    for (entry in keyOrder) {
        if (entry is Cue) {
            result.add(entry)
        } else {
            val bucket = grouped[entry as CuePositionKey] ?: continue
            if (bucket.size == 1) {
                result.add(bucket[0])
            } else {
                val combined = SpannableStringBuilder()
                val seenText = HashSet<String>(bucket.size)
                for (cue in bucket) {
                    val text = cue.text ?: continue
                    val plain = text.toString()
                    if (plain.isEmpty() || !seenText.add(plain)) continue
                    if (combined.isNotEmpty()) combined.append('\n')
                    combined.append(text)
                }
                if (combined.isNotEmpty()) {
                    result.add(bucket[0].buildUpon().setText(combined).build())
                }
            }
        }
    }
    return result
}

private val SRT_OVERRIDE_BLOCK = Regex("""\{\\[^}]*\}""")
private val SRT_AN_TAG = Regex("""\\an([1-9])(?![0-9])""")
private val SRT_LEGACY_A_TAG = Regex("""\\a(1[01]|[1235679])(?![0-9])""")
private val SRT_TRAILING_TIMING_META = Regex(
    """(?m)^(\s*(?:\d+:)?\d+:\d+(?:,\d{3})?\s*-->\s*(?:\d+:)?\d+:\d+(?:,\d{3})?)[ \t]+\S[^\r\n]*""",
)

/**
 * Normalizes SubRip override blocks that Media3's [androidx.media3.extractor.text.subrip.SubripParser]
 * otherwise ignores:
 * - Compound blocks like `{\an8\fad(200,200)}` -> `{\an8}`
 * - Legacy SSA alignment tags like `{\a6}` -> `{\an8}`
 * - Trailing coordinates on timing lines (`00:00:01,000 --> 00:00:04,000 X1:...`) so the cue is not dropped.
 *
 * Returns null when no rewriting is needed (zero-copy fast path).
 */
private fun normalizeSubripBytes(data: ByteArray, offset: Int, length: Int): ByteArray? {
    if (length <= 0) return null
    val charset = detectUtfCharset(data, offset, length)
    val raw = String(data, offset, length, charset)
    var changed = false

    val withTags = if (raw.contains("{\\")) {
        SRT_OVERRIDE_BLOCK.replace(raw) { match ->
            val block = match.value
            val an = SRT_AN_TAG.find(block)?.groupValues?.get(1)
                ?: SRT_LEGACY_A_TAG.find(block)?.groupValues?.get(1)?.let(::legacySsaAlignmentToAn)
            if (an != null) {
                val normalized = "{\\an$an}"
                if (normalized != block) changed = true
                normalized
            } else {
                block
            }
        }
    } else {
        raw
    }

    val cleaned = if (SRT_TRAILING_TIMING_META.containsMatchIn(withTags)) {
        changed = true
        SRT_TRAILING_TIMING_META.replace(withTags, "$1")
    } else {
        withTags
    }

    return if (changed) cleaned.toByteArray(Charsets.UTF_8) else null
}

private fun legacySsaAlignmentToAn(code: String): String? = when (code) {
    "1" -> "1"
    "2" -> "2"
    "3" -> "3"
    "5" -> "7"
    "6" -> "8"
    "7" -> "9"
    "9" -> "4"
    "10" -> "5"
    "11" -> "6"
    else -> null
}

private fun detectUtfCharset(data: ByteArray, offset: Int, length: Int): Charset {
    if (length >= 3 &&
        data[offset] == 0xEF.toByte() &&
        data[offset + 1] == 0xBB.toByte() &&
        data[offset + 2] == 0xBF.toByte()
    ) {
        return Charsets.UTF_8
    }
    if (length >= 2) {
        val b0 = data[offset]
        val b1 = data[offset + 1]
        if (b0 == 0xFE.toByte() && b1 == 0xFF.toByte()) return Charsets.UTF_16BE
        if (b0 == 0xFF.toByte() && b1 == 0xFE.toByte()) return Charsets.UTF_16LE
    }
    return Charsets.UTF_8
}
