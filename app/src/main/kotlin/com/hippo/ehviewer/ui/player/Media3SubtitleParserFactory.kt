package com.hippo.ehviewer.ui.player

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Annotation
import android.text.Layout
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ScaleXSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.text.style.UpdateAppearance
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
 * Preserves subtitle positioning (`\an1`–`\an9`, `\pos`, style `Alignment`) and Android
 * `SubtitleView`/`StaticLayout`-supported basic styling (colors, alpha, bold, italic, underline,
 * strikethrough, relative font size `\fs`, horizontal scale `\fscx`, opaque-box `\3c`, and
 * generic font families `\fn`) while keeping base font size governed by caption preferences.
 */
@UnstableApi
internal class Media3SubtitleParserFactory(
    private val defaults: SubtitleParser.Factory = DefaultSubtitleParserFactory(),
) : SubtitleParser.Factory by defaults {
    override fun create(format: Format): SubtitleParser {
        val parser = defaults.create(format)
        return when (format.sampleMimeType) {
            MimeTypes.TEXT_SSA -> wrapSsaParser(parser, format)
            MimeTypes.APPLICATION_SUBRIP -> wrapSubripParser(parser)
            MimeTypes.TEXT_VTT -> wrapWebvttParser(parser)
            else -> parser
        }
    }

    private fun createDelegate(mimeType: String): SubtitleParser {
        val format = Format.Builder().setSampleMimeType(mimeType).build()
        val parser = defaults.create(format)
        return when (mimeType) {
            MimeTypes.TEXT_SSA -> wrapSsaParser(parser, format, allowSniff = false)
            MimeTypes.APPLICATION_SUBRIP -> wrapSubripParser(parser, allowSniff = false)
            else -> parser
        }
    }

    private fun wrapSsaParser(
        parser: SubtitleParser,
        format: Format,
        allowSniff: Boolean = format.initializationData.isEmpty(),
    ): SubtitleParser {
        val initFormat = parseSsaEventColumns(format.initializationData.firstOrNull())
        val initStyles = parseSsaHeaderStyles(format.initializationData.getOrNull(1))
        var delegateMime: String? = null
        var delegate: SubtitleParser? = null
        return object : SubtitleParser {
            override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

            override fun reset() {
                parser.reset()
                delegate?.reset()
            }

            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>,
            ) {
                if (allowSniff) {
                    val sniffed = sniffTextSubtitleMimeType(data, offset, length)
                    if (sniffed != null && sniffed != MimeTypes.TEXT_SSA) {
                        val target = if (delegateMime == sniffed && delegate != null) {
                            delegate!!
                        } else {
                            createDelegate(sniffed).also {
                                delegateMime = sniffed
                                delegate = it
                            }
                        }
                        target.parse(data, offset, length, outputOptions, output)
                        return
                    }
                }
                val cleanedBytes = stripAssDrawingCommands(data, offset, length)
                val parseData = cleanedBytes ?: data
                val parseOffset = if (cleanedBytes != null) 0 else offset
                val parseLength = cleanedBytes?.size ?: length
                val inlineStyles = extractSsaInlineStyles(parseData, parseOffset, parseLength, initFormat, initStyles)
                parser.parse(parseData, parseOffset, parseLength, outputOptions) { sample ->
                    val normalized = sample.cues.mapNotNull { cue ->
                        val rawText = cue.text ?: return@mapNotNull null
                        val plain = rawText.toString()
                        if (plain.isEmpty()) return@mapNotNull null
                        val parsedLine = inlineStyles[plain]
                        val styledText: CharSequence = if (parsedLine != null) {
                            applyAssInlineStyles(rawText, parsedLine)
                        } else {
                            rawText
                        }
                        Cue.Builder()
                            .setText(styledText)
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
    }

    private fun wrapSubripParser(parser: SubtitleParser, allowSniff: Boolean = true): SubtitleParser {
        var delegateMime: String? = null
        var delegate: SubtitleParser? = null
        return object : SubtitleParser {
            override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

            override fun reset() {
                parser.reset()
                delegate?.reset()
            }

            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>,
            ) {
                if (allowSniff) {
                    val sniffed = sniffTextSubtitleMimeType(data, offset, length)
                    if (sniffed != null && sniffed != MimeTypes.APPLICATION_SUBRIP) {
                        val target = if (delegateMime == sniffed && delegate != null) {
                            delegate!!
                        } else {
                            createDelegate(sniffed).also {
                                delegateMime = sniffed
                                delegate = it
                            }
                        }
                        target.parse(data, offset, length, outputOptions, output)
                        return
                    }
                }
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

    private fun wrapWebvttParser(parser: SubtitleParser): SubtitleParser {
        var delegateMime: String? = null
        var delegate: SubtitleParser? = null
        return object : SubtitleParser {
            override fun getCueReplacementBehavior(): Int = parser.cueReplacementBehavior

            override fun reset() {
                parser.reset()
                delegate?.reset()
            }

            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>,
            ) {
                val sniffed = sniffTextSubtitleMimeType(data, offset, length)
                if (sniffed != null && sniffed != MimeTypes.TEXT_VTT) {
                    val target = if (delegateMime == sniffed && delegate != null) {
                        delegate!!
                    } else {
                        createDelegate(sniffed).also {
                            delegateMime = sniffed
                            delegate = it
                        }
                    }
                    target.parse(data, offset, length, outputOptions, output)
                    return
                }
                parser.parse(data, offset, length, outputOptions, output)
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
 * Stacks simultaneous text cues that share the exact same position — including default/unpositioned
 * SRT cues (`line == Cue.DIMEN_UNSET`), fractional ASS/SRT cues (`{\an1}`–`{\an9}`), and
 * line-numbered cues — with line breaks so [androidx.media3.ui.SubtitleView] does not draw them
 * on top of each other.
 */
@UnstableApi
internal fun mergeCoincidentPositionedCues(cues: List<Cue>): List<Cue> {
    if (cues.size <= 1) return cues
    val keyFor: (Cue) -> CuePositionKey? = { cue ->
        if (cue.bitmap == null && cue.text != null) {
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

// --- ASS / SSA basic inline tag parser ---

internal data class AssEventColumns(
    val styleIndex: Int,
    val textIndex: Int,
)

private const val ASS_OUTLINE_COLOR_ANNOTATION = "ehv_ass_outline"

/**
 * Overrides Media3 `SubtitlePainter`'s stroke pass color (`edgeLayout`) without affecting the
 * normal fill pass (`textLayout`). `SubtitlePainter` strips `ForegroundColorSpan` from `edgeLayout`
 * and draws it with `Paint.Style.FILL_AND_STROKE`, then draws `textLayout` with `Paint.Style.FILL`.
 *
 * Media3's `CueEncoder` (`TextUtils.writeToParcel`) drops non-`ParcelableSpan` custom spans between
 * extractor parsing and UI rendering, so we emit standard [Annotation] spans during parsing and
 * hydrate them into [AssOutlineColorSpan] in [prepareSubtitleCues] right before `SubtitleView`.
 */
internal class AssOutlineColorSpan(val color: Int) : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(tp: TextPaint) {
        if (tp.style == Paint.Style.FILL_AND_STROKE || tp.style == Paint.Style.STROKE) {
            tp.color = color
        }
    }
}

@UnstableApi
internal fun prepareSubtitleCues(cues: List<Cue>): List<Cue> {
    val merged = mergeCoincidentPositionedCues(cues)
    var changed = merged !== cues
    val hydrated = ArrayList<Cue>(merged.size)
    for (cue in merged) {
        val text = cue.text
        val spanned = text as? Spanned
        val annotations = spanned?.getSpans(0, text.length, Annotation::class.java)
            ?.filter { it.key == ASS_OUTLINE_COLOR_ANNOTATION }
        if (annotations.isNullOrEmpty()) {
            hydrated.add(cue)
        } else {
            val builder = SpannableStringBuilder(text)
            for (ann in annotations) {
                val start = builder.getSpanStart(ann)
                val end = builder.getSpanEnd(ann)
                val color = ann.value.toIntOrNull()
                builder.removeSpan(ann)
                if (color != null && start >= 0 && end > start) {
                    builder.setSpan(AssOutlineColorSpan(color), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            hydrated.add(cue.buildUpon().setText(builder).build())
            changed = true
        }
    }
    return if (changed) hydrated else cues
}

internal data class AssStyleMeta(
    val fontSize: Float = 0f,
    val borderStyle: Int = 1,
    val outlineColor: Int? = null,
    val outlineWidth: Float = 0f,
) {
    val hasOutline: Boolean get() = borderStyle != 3 && outlineColor != null && outlineWidth > 0f
}

internal data class AssInlineStyleState(
    val color: Int? = null,
    val alpha: Int? = null,
    val outlineColor: Int? = null,
    val outlineAlpha: Int? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strikeout: Boolean? = null,
    val fontSize: Float? = null,
    val scaleX: Float? = null,
    val fontFamily: String? = null,
) {
    fun hasAny(): Boolean = color != null || alpha != null || outlineColor != null || outlineAlpha != null ||
        bold != null || italic != null || underline != null || strikeout != null ||
        fontSize != null || scaleX != null || fontFamily != null
}

internal data class AssInlineStyleRun(
    val start: Int,
    val end: Int,
    val style: AssInlineStyleState,
)

internal data class ParsedAssDialogueStyles(
    val baseStyle: AssStyleMeta?,
    val runs: List<AssInlineStyleRun>,
)

private val ASS_BRACES_REGEX = Regex("""\{[^}]*\}""")
private val ASS_LINE_BREAK_REGEX = Regex("""\\[Nn]""")
private val ASS_DRAWING_START_REGEX = Regex("""\\p[1-9]\d*(?![a-zA-Z0-9])""")
private val ASS_DRAWING_TAG_REGEX = Regex("""^p(\d+)$""")
private const val ASS_MIN_RELATIVE_FONT_SCALE = 0.4f
private const val ASS_MAX_RELATIVE_FONT_SCALE = 2.5f
private const val ASS_MIN_SCALE_X = 0.5f
private const val ASS_MAX_SCALE_X = 2.0f

/**
 * Strips ASS vector drawing coordinates (`\p1` / `\p2` / `\p4` ... `\p0`) so Media3's
 * [androidx.media3.extractor.text.ssa.SsaParser] does not render raw path commands like
 * `m 1345 577 l 1659 574 ...` as literal subtitle text.
 *
 * Returns null when no drawing commands are present (zero-copy fast path).
 */
internal fun stripAssDrawingCommands(data: ByteArray, offset: Int, length: Int): ByteArray? {
    if (length <= 0) return null
    val charset = detectUtfCharset(data, offset, length)
    val raw = String(data, offset, length, charset)
    if (!ASS_DRAWING_START_REGEX.containsMatchIn(raw)) return null

    var changed = false
    val out = StringBuilder(raw.length)
    val lines = raw.split('\n')
    for (idx in lines.indices) {
        val rawLine = lines[idx]
        val hasCr = rawLine.endsWith('\r')
        val line = if (hasCr) rawLine.dropLast(1) else rawLine
        val rewritten = if (line.startsWith("Dialogue:", ignoreCase = true) && ASS_DRAWING_START_REGEX.containsMatchIn(line)) {
            val stripped = stripAssDrawingFromDialogueLine(line)
            if (stripped != line) changed = true
            stripped
        } else {
            line
        }
        out.append(rewritten)
        if (hasCr) out.append('\r')
        if (idx < lines.lastIndex) out.append('\n')
    }
    return if (changed) out.toString().toByteArray(Charsets.UTF_8) else null
}

private fun stripAssDrawingFromDialogueLine(line: String): String {
    val sb = StringBuilder(line.length)
    var drawingMode = false
    var cursor = 0
    for (match in ASS_BRACES_REGEX.findAll(line)) {
        if (match.range.first > cursor && !drawingMode) {
            sb.append(line, cursor, match.range.first)
        }
        val block = match.value
        sb.append(block)
        drawingMode = updateAssDrawingMode(block.substring(1, block.length - 1), drawingMode)
        cursor = match.range.last + 1
    }
    if (cursor < line.length && !drawingMode) {
        sb.append(line, cursor, line.length)
    }
    return sb.toString()
}

private fun updateAssDrawingMode(inner: String, initial: Boolean): Boolean {
    var drawing = initial
    var i = 0
    val n = inner.length
    while (i < n) {
        if (inner[i] != '\\') {
            i++
            continue
        }
        i++
        val start = i
        var parenDepth = 0
        while (i < n) {
            val c = inner[i]
            if (c == '(') {
                parenDepth++
            } else if (c == ')' && parenDepth > 0) {
                parenDepth--
            } else if (c == '\\' && parenDepth == 0) {
                break
            }
            i++
        }
        val tag = inner.substring(start, i).trim()
        if (tag.isEmpty() || tag.contains('(')) continue
        val pMatch = ASS_DRAWING_TAG_REGEX.matchEntire(tag)
        if (pMatch != null) {
            drawing = (pMatch.groupValues[1].toIntOrNull() ?: 0) > 0
        } else if (tag == "r" || (tag.startsWith("r") && tag.length > 1 && !tag[1].isDigit())) {
            drawing = false
        }
    }
    return drawing
}

private fun parseSsaEventColumns(formatBytes: ByteArray?): AssEventColumns? {
    if (formatBytes == null || formatBytes.isEmpty()) return null
    val line = String(formatBytes, Charsets.UTF_8).trim()
    val body = if (line.startsWith("Format:", ignoreCase = true)) line.substring(7) else line
    val cols = body.split(',').map { it.trim().lowercase() }
    val textIdx = cols.indexOf("text")
    if (textIdx < 0) return null
    return AssEventColumns(styleIndex = cols.indexOf("style"), textIndex = textIdx)
}

private fun parseSsaHeaderStyles(headerBytes: ByteArray?): Map<String, AssStyleMeta> {
    if (headerBytes == null || headerBytes.isEmpty()) return emptyMap()
    val raw = String(headerBytes, detectUtfCharset(headerBytes, 0, headerBytes.size))
    return parseSsaStylesSection(raw)
}

internal fun parseSsaStylesSection(raw: String): Map<String, AssStyleMeta> {
    val styles = HashMap<String, AssStyleMeta>()
    var inStyles = false
    var nameIdx = 0
    var fontSizeIdx = 2
    var outlineColorIdx = 5
    var borderStyleIdx = 15
    var outlineWidthIdx = 16

    for (rawLine in raw.lineSequence()) {
        val line = rawLine.trimEnd('\r')
        when {
            line.equals("[V4+ Styles]", ignoreCase = true) || line.equals("[V4 Styles]", ignoreCase = true) -> {
                inStyles = true
            }
            line.startsWith("[") && line.endsWith("]") -> {
                inStyles = false
            }
            inStyles && line.startsWith("Format:", ignoreCase = true) -> {
                val cols = line.substring(7).split(',').map { it.trim().lowercase() }
                cols.indexOf("name").takeIf { it >= 0 }?.let { nameIdx = it }
                cols.indexOf("fontsize").takeIf { it >= 0 }?.let { fontSizeIdx = it }
                cols.indexOf("outlinecolour").takeIf { it >= 0 }?.let { outlineColorIdx = it }
                cols.indexOf("borderstyle").takeIf { it >= 0 }?.let { borderStyleIdx = it }
                cols.indexOf("outline").takeIf { it >= 0 }?.let { outlineWidthIdx = it }
            }
            inStyles && line.startsWith("Style:", ignoreCase = true) -> {
                val parts = line.substring(6).split(',')
                val name = parts.getOrNull(nameIdx)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val fontSize = parts.getOrNull(fontSizeIdx)?.trim()?.toFloatOrNull() ?: 0f
                val outlineColor = parts.getOrNull(outlineColorIdx)?.let(::parseAssBgrColor)
                val borderStyle = parts.getOrNull(borderStyleIdx)?.trim()?.toIntOrNull() ?: 1
                val outlineWidth = parts.getOrNull(outlineWidthIdx)?.trim()?.toFloatOrNull() ?: 0f
                styles[name] = AssStyleMeta(
                    fontSize = fontSize,
                    borderStyle = borderStyle,
                    outlineColor = outlineColor,
                    outlineWidth = outlineWidth,
                )
            }
        }
    }
    return styles
}

internal fun extractSsaInlineStyles(
    data: ByteArray,
    offset: Int,
    length: Int,
    initColumns: AssEventColumns? = null,
    initStyles: Map<String, AssStyleMeta> = emptyMap(),
): Map<String, ParsedAssDialogueStyles> {
    if (length <= 0) return emptyMap()
    val charset = detectUtfCharset(data, offset, length)
    val raw = String(data, offset, length, charset)

    val styles = if (initStyles.isNotEmpty()) initStyles else parseSsaStylesSection(raw)
    val hasOutlineStyles = styles.values.any { it.hasOutline }
    if (!hasOutlineStyles && !raw.contains("{\\")) return emptyMap()

    var styleIdx = initColumns?.styleIndex ?: 3
    var textIdx = initColumns?.textIndex ?: 9
    var inEvents = initColumns != null
    val result = HashMap<String, ParsedAssDialogueStyles>()

    for (rawLine in raw.lineSequence()) {
        val line = rawLine.trimEnd('\r')
        when {
            line.equals("[Events]", ignoreCase = true) -> {
                inEvents = true
            }
            line.startsWith("[") && line.endsWith("]") -> {
                inEvents = false
            }
            inEvents && line.startsWith("Format:", ignoreCase = true) -> {
                val cols = line.substring(7).split(',').map { it.trim().lowercase() }
                cols.indexOf("style").takeIf { it >= 0 }?.let { styleIdx = it }
                cols.indexOf("text").takeIf { it >= 0 }?.let { textIdx = it }
            }
            line.startsWith("Dialogue:", ignoreCase = true) -> {
                val body = line.substring(9)
                val dialogueText = extractCsvFieldFrom(body, textIdx) ?: continue
                val styleName = if (styleIdx >= 0) extractCsvSingleField(body, styleIdx)?.trim() else null
                val baseStyle = styleName?.let(styles::get)
                val parsed = if (dialogueText.contains("{\\")) parseAssDialogueInlineStyles(dialogueText) else null
                if (parsed != null) {
                    result[parsed.first] = ParsedAssDialogueStyles(
                        baseStyle = baseStyle,
                        runs = parsed.second,
                    )
                } else if (baseStyle?.hasOutline == true) {
                    val plain = normalizeAssPlainChunk(ASS_BRACES_REGEX.replace(dialogueText, ""))
                    if (plain.isNotEmpty()) {
                        result[plain] = ParsedAssDialogueStyles(
                            baseStyle = baseStyle,
                            runs = emptyList(),
                        )
                    }
                }
            }
        }
    }
    return result
}

private fun extractCsvFieldFrom(line: String, fieldIndex: Int): String? {
    if (fieldIndex <= 0) return line.trimStart()
    var commas = 0
    for (i in line.indices) {
        if (line[i] == ',') {
            commas++
            if (commas == fieldIndex) return line.substring(i + 1)
        }
    }
    return null
}

private fun extractCsvSingleField(line: String, fieldIndex: Int): String? {
    if (fieldIndex < 0) return null
    var start = 0
    var commas = 0
    for (i in line.indices) {
        if (line[i] == ',') {
            if (commas == fieldIndex) return line.substring(start, i)
            commas++
            start = i + 1
        }
    }
    return if (commas == fieldIndex) line.substring(start) else null
}

/**
 * Parses basic inline override tags from an ASS dialogue text field.
 * Returns `(plainText, runs)` or `null` if the line contains no basic style overrides.
 */
internal fun parseAssDialogueInlineStyles(dialogueText: String): Pair<String, List<AssInlineStyleRun>>? {
    val plainBuilder = StringBuilder(dialogueText.length)
    val runs = ArrayList<AssInlineStyleRun>()
    var state = AssInlineStyleState()
    var hasAnyStyle = false
    var cursor = 0

    for (match in ASS_BRACES_REGEX.findAll(dialogueText)) {
        if (match.range.first > cursor) {
            val chunk = normalizeAssPlainChunk(dialogueText.substring(cursor, match.range.first))
            if (chunk.isNotEmpty()) {
                val start = plainBuilder.length
                plainBuilder.append(chunk)
                if (state.hasAny()) {
                    runs.add(AssInlineStyleRun(start, plainBuilder.length, state))
                }
            }
        }
        val block = match.value
        val next = applyAssOverrideBlock(block.substring(1, block.length - 1), state)
        if (next != state) {
            state = next
            if (state.hasAny()) hasAnyStyle = true
        }
        cursor = match.range.last + 1
    }

    if (cursor < dialogueText.length) {
        val chunk = normalizeAssPlainChunk(dialogueText.substring(cursor))
        if (chunk.isNotEmpty()) {
            val start = plainBuilder.length
            plainBuilder.append(chunk)
            if (state.hasAny()) {
                runs.add(AssInlineStyleRun(start, plainBuilder.length, state))
            }
        }
    }

    if (!hasAnyStyle || runs.isEmpty() || plainBuilder.isEmpty()) return null
    return plainBuilder.toString() to runs
}

private fun normalizeAssPlainChunk(chunk: String): String = ASS_LINE_BREAK_REGEX.replace(chunk, "\n").replace("\\h", "\u00A0")

internal fun applyAssOverrideBlock(inner: String, initial: AssInlineStyleState): AssInlineStyleState {
    var state = initial
    var i = 0
    val n = inner.length
    while (i < n) {
        if (inner[i] != '\\') {
            i++
            continue
        }
        i++ // skip '\'
        val start = i
        var parenDepth = 0
        while (i < n) {
            val c = inner[i]
            if (c == '(') {
                parenDepth++
            } else if (c == ')' && parenDepth > 0) {
                parenDepth--
            } else if (c == '\\' && parenDepth == 0) {
                break
            }
            i++
        }
        val tag = inner.substring(start, i).trim()
        if (tag.isEmpty()) continue
        // Skip effect/animation tags containing parentheses (e.g. \t(...), \fad(...), \pos(...)).
        if (tag.contains('(')) continue

        state = when {
            tag == "r" || (tag.startsWith("r") && tag.length > 1 && !tag[1].isDigit()) -> {
                AssInlineStyleState()
            }
            tag == "c" || tag == "1c" -> state.copy(color = null)
            tag.startsWith("1c") -> parseAssBgrColor(tag.substring(2))?.let { state.copy(color = it) } ?: state
            tag.startsWith("c") && tag.length > 1 && (tag[1] == '&' || tag[1] == 'H' || tag[1] == 'h' || tag[1].isHexDigit()) ->
                parseAssBgrColor(tag.substring(1))?.let { state.copy(color = it) } ?: state
            tag == "3c" -> state.copy(outlineColor = null)
            tag.startsWith("3c") -> parseAssBgrColor(tag.substring(2))?.let { state.copy(outlineColor = it) } ?: state
            tag == "alpha" || tag == "1a" -> state.copy(alpha = null)
            tag.startsWith("alpha") -> parseAssAlpha(tag.substring(5))?.let { state.copy(alpha = it) } ?: state
            tag.startsWith("1a") -> parseAssAlpha(tag.substring(2))?.let { state.copy(alpha = it) } ?: state
            tag == "3a" -> state.copy(outlineAlpha = null)
            tag.startsWith("3a") -> parseAssAlpha(tag.substring(2))?.let { state.copy(outlineAlpha = it) } ?: state
            tag == "b" -> state.copy(bold = null)
            tag.startsWith("b") && tag.length > 1 && tag.substring(1).all { it.isDigit() } -> {
                val weight = tag.substring(1).toIntOrNull()
                if (weight != null) state.copy(bold = weight > 0) else state
            }
            tag == "i" -> state.copy(italic = null)
            tag == "i1" -> state.copy(italic = true)
            tag == "i0" -> state.copy(italic = false)
            tag == "u" -> state.copy(underline = null)
            tag == "u1" -> state.copy(underline = true)
            tag == "u0" -> state.copy(underline = false)
            tag == "s" -> state.copy(strikeout = null)
            tag == "s1" -> state.copy(strikeout = true)
            tag == "s0" -> state.copy(strikeout = false)
            tag == "fs" -> state.copy(fontSize = null)
            tag.startsWith("fs") && tag.length > 2 && (tag[2].isDigit() || tag[2] == '.') -> {
                val size = tag.substring(2).toFloatOrNull()
                if (size != null && size > 0f) state.copy(fontSize = size) else state
            }
            tag == "fscx" -> state.copy(scaleX = null)
            tag.startsWith("fscx") && tag.length > 4 -> {
                val pct = tag.substring(4).toFloatOrNull()
                if (pct != null && pct > 0f) {
                    state.copy(scaleX = (pct / 100f).coerceIn(ASS_MIN_SCALE_X, ASS_MAX_SCALE_X))
                } else {
                    state
                }
            }
            tag == "fn" -> state.copy(fontFamily = null)
            tag.startsWith("fn") && tag.length > 2 -> {
                state.copy(fontFamily = mapGenericFontFamily(tag.substring(2)))
            }
            else -> state
        }
    }
    return state
}

internal fun mapGenericFontFamily(fontName: String): String? {
    val lower = fontName.trim().removePrefix("@").lowercase()
    if (lower.isEmpty()) return null
    return when {
        "mono" in lower || "courier" in lower || "consolas" in lower || "code" in lower -> "monospace"
        "serif" in lower && "sans" !in lower -> "serif"
        "times" in lower || "georgia" in lower || "garamond" in lower || "mincho" in lower ||
            "明朝" in lower || "宋" in lower || "明體" in lower || "明体" in lower -> "serif"
        else -> null
    }
}

internal fun parseAssBgrColor(raw: String): Int? {
    val cleaned = raw.trim().removePrefix("&").removePrefix("H").removePrefix("h").removeSuffix("&")
    if (cleaned.isEmpty() || cleaned.length > 8) return null
    val value = cleaned.toLongOrNull(16) ?: return null
    val r = (value and 0xFF).toInt()
    val g = ((value shr 8) and 0xFF).toInt()
    val b = ((value shr 16) and 0xFF).toInt()
    val a = if (cleaned.length > 6) {
        (255 - ((value shr 24) and 0xFF).toInt()).coerceIn(0, 255)
    } else {
        255
    }
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

internal fun parseAssAlpha(raw: String): Int? {
    val cleaned = raw.trim().removePrefix("&").removePrefix("H").removePrefix("h").removeSuffix("&")
    if (cleaned.isEmpty() || cleaned.length > 2) return null
    val assAlpha = cleaned.toIntOrNull(16) ?: return null
    return (255 - assAlpha).coerceIn(0, 255)
}

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

private fun applyAssInlineStyles(
    baseText: CharSequence,
    parsed: ParsedAssDialogueStyles,
): SpannableStringBuilder {
    val builder = SpannableStringBuilder(baseText)
    val len = builder.length
    val spanned = baseText as? Spanned
    val baseFg = spanned?.getSpans(0, len, ForegroundColorSpan::class.java)?.firstOrNull()?.foregroundColor
    val baseBg = spanned?.getSpans(0, len, BackgroundColorSpan::class.java)?.firstOrNull()?.backgroundColor
    val baseStyle = parsed.baseStyle
    val opaqueBox = baseStyle?.borderStyle == 3 || baseBg != null
    val baseFontSize = baseStyle?.fontSize ?: 0f

    if (!opaqueBox && baseStyle?.hasOutline == true && len > 0) {
        builder.setSpan(
            Annotation(ASS_OUTLINE_COLOR_ANNOTATION, baseStyle.outlineColor!!.toString()),
            0,
            len,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }

    for (run in parsed.runs) {
        val start = run.start.coerceIn(0, len)
        val end = run.end.coerceIn(start, len)
        if (start >= end) continue
        val st = run.style

        if (st.color != null || st.alpha != null) {
            val rgb = st.color ?: baseFg ?: Color.WHITE
            val alpha = st.alpha ?: Color.alpha(rgb)
            val resolved = Color.argb(alpha, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
            clearSpanRange(builder, ForegroundColorSpan::class.java, start, end) { ForegroundColorSpan(it.foregroundColor) }
            builder.setSpan(ForegroundColorSpan(resolved), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (st.outlineColor != null || st.outlineAlpha != null) {
            if (opaqueBox) {
                val rgb = st.outlineColor ?: baseBg ?: Color.BLACK
                val alpha = st.outlineAlpha ?: Color.alpha(rgb)
                val resolved = Color.argb(alpha, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
                clearSpanRange(builder, BackgroundColorSpan::class.java, start, end) { BackgroundColorSpan(it.backgroundColor) }
                builder.setSpan(BackgroundColorSpan(resolved), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            } else {
                val rgb = st.outlineColor ?: baseStyle?.outlineColor ?: Color.BLACK
                val alpha = st.outlineAlpha ?: Color.alpha(rgb)
                val resolved = Color.argb(alpha, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
                clearSpanRange(builder, Annotation::class.java, start, end) { Annotation(it.key, it.value) }
                builder.setSpan(
                    Annotation(ASS_OUTLINE_COLOR_ANNOTATION, resolved.toString()),
                    start,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        if (st.bold != null || st.italic != null) {
            val existingStyle = effectiveTypefaceStyleAt(builder, start, end)
            val effBold = st.bold ?: (existingStyle == Typeface.BOLD || existingStyle == Typeface.BOLD_ITALIC)
            val effItalic = st.italic ?: (existingStyle == Typeface.ITALIC || existingStyle == Typeface.BOLD_ITALIC)
            clearSpanRange(builder, StyleSpan::class.java, start, end) { StyleSpan(it.style) }
            val typefaceStyle = when {
                effBold && effItalic -> Typeface.BOLD_ITALIC
                effBold -> Typeface.BOLD
                effItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (typefaceStyle != Typeface.NORMAL) {
                builder.setSpan(StyleSpan(typefaceStyle), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        when (st.underline) {
            true -> builder.setSpan(UnderlineSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            false -> clearSpanRange(builder, UnderlineSpan::class.java, start, end) { UnderlineSpan() }
            null -> Unit
        }
        when (st.strikeout) {
            true -> builder.setSpan(StrikethroughSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            false -> clearSpanRange(builder, StrikethroughSpan::class.java, start, end) { StrikethroughSpan() }
            null -> Unit
        }
        val inlineFontSize = st.fontSize
        if (inlineFontSize != null && baseFontSize > 0f) {
            val ratio = (inlineFontSize / baseFontSize).coerceIn(ASS_MIN_RELATIVE_FONT_SCALE, ASS_MAX_RELATIVE_FONT_SCALE)
            if (kotlin.math.abs(ratio - 1f) >= 0.02f) {
                builder.setSpan(RelativeSizeSpan(ratio), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val scaleX = st.scaleX
        if (scaleX != null && kotlin.math.abs(scaleX - 1f) >= 0.02f) {
            builder.setSpan(ScaleXSpan(scaleX), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val family = st.fontFamily
        if (family != null) {
            builder.setSpan(TypefaceSpan(family), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
    return builder
}

private fun effectiveTypefaceStyleAt(builder: SpannableStringBuilder, start: Int, end: Int): Int {
    var bold = false
    var italic = false
    for (span in builder.getSpans(start, end, StyleSpan::class.java)) {
        val s = builder.getSpanStart(span)
        val e = builder.getSpanEnd(span)
        if (s < end && e > start) {
            if (span.style == Typeface.BOLD || span.style == Typeface.BOLD_ITALIC) bold = true
            if (span.style == Typeface.ITALIC || span.style == Typeface.BOLD_ITALIC) italic = true
        }
    }
    return when {
        bold && italic -> Typeface.BOLD_ITALIC
        bold -> Typeface.BOLD
        italic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    }
}

/**
 * Removes or splits spans of type [spanClass] overlapping `[start, end)` so turning off a
 * style-level attribute (e.g. `\b0`, `\i0`, `\u0`, `\s0`) leaves the surrounding text intact.
 */
private fun <T : Any> clearSpanRange(
    builder: SpannableStringBuilder,
    spanClass: Class<T>,
    start: Int,
    end: Int,
    clone: (T) -> T,
) {
    for (span in builder.getSpans(start, end, spanClass)) {
        val s = builder.getSpanStart(span)
        val e = builder.getSpanEnd(span)
        val flags = builder.getSpanFlags(span)
        if (s < 0 || e <= s || e <= start || s >= end) continue
        builder.removeSpan(span)
        if (s < start) builder.setSpan(clone(span), s, start, flags)
        if (e > end) builder.setSpan(clone(span), end, e, flags)
    }
}

// --- SubRip (.srt) tag & position normalization ---

private val SRT_OVERRIDE_BLOCK = Regex("""\{\\[^}]*\}""")
private val SRT_AN_TAG = Regex("""\\an([1-9])(?![0-9])""")
private val SRT_LEGACY_A_TAG = Regex("""\\a(1[01]|[1235679])(?![0-9])""")
private val SRT_FONT_COLOR_NO_HASH = Regex("""(?i)(<font\b[^>]*\bcolor\s*=\s*["']?)([0-9a-f]{6})(["'\s>])""")
private val SRT_TRAILING_TIMING_META = Regex(
    """(?m)^(\s*(?:\d+:)?\d+:\d+(?:,\d{3})?\s*-->\s*(?:\d+:)?\d+:\d+(?:,\d{3})?)[ \t]+\S[^\r\n]*""",
)

/**
 * Normalizes SubRip tags that Media3's [androidx.media3.extractor.text.subrip.SubripParser]
 * otherwise ignores:
 * - Compound alignment blocks like `{\an8\fad(200,200)}` -> `{\an8}`
 * - Legacy SSA alignment tags like `{\a6}` -> `{\an8}`
 * - ASS-style inline basic tags (`{\c&HBBGGRR&}`, `{\1c...}`, `{\b1}`, `{\i1}`, `{\u1}`, `{\s1}`, `{\r}`)
 *   converted to HTML tags so `SubripParser`'s `Html.fromHtml` applies them
 * - `<font color="RRGGBB">` missing `#` -> `<font color="#RRGGBB">`
 * - Trailing coordinates on timing lines (`00:00:01,000 --> 00:00:04,000 X1:...`) so the cue is not dropped.
 *
 * Returns null when no rewriting is needed (zero-copy fast path).
 */
internal fun normalizeSubripBytes(data: ByteArray, offset: Int, length: Int): ByteArray? {
    if (length <= 0) return null
    val charset = detectUtfCharset(data, offset, length)
    val raw = String(data, offset, length, charset)
    var changed = false

    val withAssTags = if (raw.contains("{\\")) {
        val converted = convertSrtAssBlocks(raw)
        if (converted != raw) changed = true
        converted
    } else {
        raw
    }

    val withFontColor = if (SRT_FONT_COLOR_NO_HASH.containsMatchIn(withAssTags)) {
        changed = true
        SRT_FONT_COLOR_NO_HASH.replace(withAssTags, "$1#$2$3")
    } else {
        withAssTags
    }

    val cleaned = if (SRT_TRAILING_TIMING_META.containsMatchIn(withFontColor)) {
        changed = true
        SRT_TRAILING_TIMING_META.replace(withFontColor, "$1")
    } else {
        withFontColor
    }

    return if (changed) cleaned.toByteArray(Charsets.UTF_8) else null
}

private fun convertSrtAssBlocks(raw: String): String {
    val sb = StringBuilder(raw.length)
    var state = AssInlineStyleState()
    var openFont = false
    var openBold = false
    var openItalic = false
    var openUnderline = false
    var openStrike = false

    fun closeAll(out: StringBuilder) {
        if (openStrike) {
            out.append("</s>")
            openStrike = false
        }
        if (openUnderline) {
            out.append("</u>")
            openUnderline = false
        }
        if (openItalic) {
            out.append("</i>")
            openItalic = false
        }
        if (openBold) {
            out.append("</b>")
            openBold = false
        }
        if (openFont) {
            out.append("</font>")
            openFont = false
        }
        state = AssInlineStyleState()
    }

    fun emitDelta(out: StringBuilder, prev: AssInlineStyleState, next: AssInlineStyleState) {
        if (prev.color != next.color || prev.fontFamily != next.fontFamily) {
            if (openFont) {
                out.append("</font>")
                openFont = false
            }
            if (next.color != null || next.fontFamily != null) {
                out.append("<font")
                if (next.color != null) {
                    out.append(String.format(" color=\"#%06X\"", next.color and 0xFFFFFF))
                }
                if (next.fontFamily != null) {
                    out.append(" face=\"").append(next.fontFamily).append('"')
                }
                out.append('>')
                openFont = true
            }
        }
        if ((next.bold == true) != openBold) {
            out.append(if (next.bold == true) "<b>" else "</b>")
            openBold = next.bold == true
        }
        if ((next.italic == true) != openItalic) {
            out.append(if (next.italic == true) "<i>" else "</i>")
            openItalic = next.italic == true
        }
        if ((next.underline == true) != openUnderline) {
            out.append(if (next.underline == true) "<u>" else "</u>")
            openUnderline = next.underline == true
        }
        if ((next.strikeout == true) != openStrike) {
            out.append(if (next.strikeout == true) "<s>" else "</s>")
            openStrike = next.strikeout == true
        }
    }

    val lines = raw.split('\n')
    for (idx in lines.indices) {
        val rawLine = lines[idx]
        val hasCr = rawLine.endsWith('\r')
        val line = if (hasCr) rawLine.dropLast(1) else rawLine
        if (line.isBlank()) {
            closeAll(sb)
            sb.append(line)
        } else if (!line.contains("{\\")) {
            sb.append(line)
        } else {
            var cursor = 0
            for (match in SRT_OVERRIDE_BLOCK.findAll(line)) {
                sb.append(line, cursor, match.range.first)
                val block = match.value
                val an = SRT_AN_TAG.find(block)?.groupValues?.get(1)
                    ?: SRT_LEGACY_A_TAG.find(block)?.groupValues?.get(1)?.let(::legacySsaAlignmentToAn)
                if (an != null) {
                    sb.append("{\\an").append(an).append('}')
                }
                val next = applyAssOverrideBlock(block.substring(1, block.length - 1), state)
                emitDelta(sb, state, next)
                state = next
                cursor = match.range.last + 1
            }
            sb.append(line, cursor, line.length)
        }
        if (hasCr) sb.append('\r')
        if (idx < lines.lastIndex) sb.append('\n')
    }
    closeAll(sb)
    return sb.toString()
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

private val SUBRIP_SNIFF_TIMING = Regex("""^\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\b""")

internal fun sniffTextSubtitleMimeType(data: ByteArray, offset: Int, length: Int): String? {
    if (length <= 0) return null
    val sampleLen = minOf(length, 4096)
    val charset = detectUtfCharset(data, offset, sampleLen)
    val head = String(data, offset, sampleLen, charset).removePrefix("\uFEFF")
    var checkedFirstLine = false
    for (rawLine in head.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        if (!checkedFirstLine) {
            checkedFirstLine = true
            if (line == "WEBVTT" || line.startsWith("WEBVTT ") || line.startsWith("WEBVTT\t")) {
                return MimeTypes.TEXT_VTT
            }
        }
        if (line.equals("[Script Info]", ignoreCase = true) ||
            line.equals("[Events]", ignoreCase = true) ||
            line.startsWith("Dialogue:", ignoreCase = true)
        ) {
            return MimeTypes.TEXT_SSA
        }
        if (SUBRIP_SNIFF_TIMING.containsMatchIn(line)) {
            return MimeTypes.APPLICATION_SUBRIP
        }
    }
    return null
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
