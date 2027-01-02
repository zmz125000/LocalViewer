package com.hippo.ehviewer.ui.player

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class Media3SubtitleParserFactoryTest {
    @Test
    fun parsesAssBgrColorsWithAndWithoutPrefix() {
        // samples/2.ass line 128: \1c1557F4 -> B=15, G=57, R=F4 -> #FFF45715
        assertEquals(0xFFF45715.toInt(), parseAssBgrColor("1557F4"))
        // Standard yellow &H00FFFF& -> B=00, G=FF, R=FF -> #FFFFFF00
        assertEquals(0xFFFFFF00.toInt(), parseAssBgrColor("&H00FFFF&"))
        // 8-digit with inverted ASS alpha (&H80 = 50% transparent -> Android alpha 0x7F)
        assertEquals(0x7F0000FF, parseAssBgrColor("&H80FF0000&"))
    }

    @Test
    fun parsesAssDialogueInlineBasicTagsAndIgnoresEffectTags() {
        val raw = """{\fn@方正粗雅宋_GBK\fsp30\fr-90\1c1557F4\bord0\fs140\pos(520,695)}約定"""
        val parsed = parseAssDialogueInlineStyles(raw)
        assertNotNull(parsed)
        assertEquals("約定", parsed!!.first)
        assertEquals(1, parsed.second.size)
        assertEquals(0xFFF45715.toInt(), parsed.second[0].style.color)
        assertEquals(140f, parsed.second[0].style.fontSize)
        assertEquals("serif", parsed.second[0].style.fontFamily)

        val scaled = """{\fn方正粗雅宋_GBK\bord0\fs130\fscx105\3c&H102030&\pos(1380,442)}下"""
        val scaledParsed = parseAssDialogueInlineStyles(scaled)
        assertNotNull(scaledParsed)
        assertEquals("下", scaledParsed!!.first)
        assertEquals(130f, scaledParsed.second[0].style.fontSize)
        assertEquals(1.05f, scaledParsed.second[0].style.scaleX)
        assertEquals(0xFF302010.toInt(), scaledParsed.second[0].style.outlineColor)
        assertEquals("serif", scaledParsed.second[0].style.fontFamily)

        val multi = """{\b1\i1\c&H00FF00&\t(\1c&H0000FF&)}Hello{\b0\u1\s1} world{\r} plain"""
        val multiParsed = parseAssDialogueInlineStyles(multi)
        assertNotNull(multiParsed)
        assertEquals("Hello world plain", multiParsed!!.first)
        assertEquals(2, multiParsed.second.size)
        assertEquals(0 to 5, multiParsed.second[0].start to multiParsed.second[0].end)
        assertEquals(0xFF00FF00.toInt(), multiParsed.second[0].style.color)
        assertEquals(true, multiParsed.second[0].style.bold)
        assertEquals(true, multiParsed.second[0].style.italic)

        assertEquals(5 to 11, multiParsed.second[1].start to multiParsed.second[1].end)
        assertEquals(false, multiParsed.second[1].style.bold)
        assertEquals(true, multiParsed.second[1].style.underline)
        assertEquals(true, multiParsed.second[1].style.strikeout)
    }

    @Test
    fun ignoresAssLinesWithOnlyEffectTags() {
        val raw = """{\an9\fad(500,500)}見渡してみて色がなじんだ"""
        assertNull(parseAssDialogueInlineStyles(raw))
    }

    @Test
    fun stripsAssVectorDrawingCommandsButKeepsNormalText() {
        val ass = """
            [Events]
            Dialogue: 0,0:00:02.23,0:00:05.44,Default,,0,0,0,,{\p1\bord0\1cFEFEFE\pos(156.8,224)}m 1345 577 l 1659 574 1660 795 1348 796{\p1}
            Dialogue: 0,0:00:06.00,0:00:08.00,Default,,0,0,0,,Before{\p1}m 0 0 l 10 10{\p0}After
            Dialogue: 0,0:00:09.00,0:00:10.00,Default,,0,0,0,,{\pos(100,200)}Normal
        """.trimIndent()
        val bytes = ass.toByteArray(Charsets.UTF_8)
        val stripped = stripAssDrawingCommands(bytes, 0, bytes.size)
        assertNotNull(stripped)
        val out = String(stripped!!, Charsets.UTF_8)
        assertTrue(!out.contains("m 1345 577"))
        assertTrue(!out.contains("m 0 0 l 10 10"))
        assertTrue(out.contains("Before{\\p1}{\\p0}After"))
        assertTrue(out.contains("{\\pos(100,200)}Normal"))
    }

    @Test
    fun extractsStyleOutlineColorForLyricsWithAndWithoutInlineTags() {
        val ass = """
            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Default,方正准圆简体,20,&H00040405,&H000000FF,&H00FFFFFF,&H00000000,-1,0,0,0,100,100,0,0,1,0,0,2,10,10,10,1
            Style: OP-ED,华康少女文字W5(P),70,&H00050506,&H000000FF,&H00FFFFFF,&H00000000,-1,0,0,0,100,100,0,0,1,6,0,2,30,30,30,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:39.18,0:00:41.60,OP-ED,,0,0,0,,{\an8}どうしたら(どうしたの)
            Dialogue: 0,0:00:39.18,0:00:41.60,OP-ED,,0,0,0,,要怎么做 要怎么做
        """.trimIndent()
        val styles = parseSsaStylesSection(ass)
        assertEquals(0xFFFFFFFF.toInt(), styles["OP-ED"]?.outlineColor)
        assertEquals(6f, styles["OP-ED"]?.outlineWidth)
        assertEquals(true, styles["OP-ED"]?.hasOutline)
        assertEquals(false, styles["Default"]?.hasOutline)

        val bytes = ass.toByteArray(Charsets.UTF_8)
        val extracted = extractSsaInlineStyles(bytes, 0, bytes.size)
        assertEquals(0xFFFFFFFF.toInt(), extracted["どうしたら(どうしたの)"]?.baseStyle?.outlineColor)
        assertEquals(0xFFFFFFFF.toInt(), extracted["要怎么做 要怎么做"]?.baseStyle?.outlineColor)
    }

    @Test
    fun normalizesSubripBasicAndAlignmentTags() {
        val srt = """
            1
            00:00:01,000 --> 00:00:04,000 X1:100 X2:600 Y1:50 Y2:100
            {\an8\c&H00FFFF&\b1\fad(200,200)}Top yellow{\b0}
            <font color="FFAA00">Orange</font>
        """.trimIndent()
        val bytes = srt.toByteArray(Charsets.UTF_8)
        val normalized = normalizeSubripBytes(bytes, 0, bytes.size)
        assertNotNull(normalized)
        val out = String(normalized!!, Charsets.UTF_8)
        assertTrue(out.contains("00:00:01,000 --> 00:00:04,000\n"))
        assertTrue(out.contains("""{\an8}<font color="#FFFF00"><b>Top yellow</b>"""))
        assertTrue(out.contains("""<font color="#FFAA00">Orange</font>"""))
        assertTrue(out.endsWith("</font>"))
    }

    @Test
    fun sniffsMisnamedSubripAndAssSubtitles() {
        val srtWithBom = ("\uFEFF1\r\n00:00:26,906 --> 00:00:29,931\r\n在我的記憶中\r\n\r\n").toByteArray(Charsets.UTF_8)
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_SUBRIP,
            sniffTextSubtitleMimeType(srtWithBom, 0, srtWithBom.size),
        )
        val ass = "[Script Info]\nTitle: test\n\n[Events]\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,Hello\n".toByteArray(Charsets.UTF_8)
        assertEquals(
            androidx.media3.common.MimeTypes.TEXT_SSA,
            sniffTextSubtitleMimeType(ass, 0, ass.size),
        )
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello\n".toByteArray(Charsets.UTF_8)
        assertEquals(
            androidx.media3.common.MimeTypes.TEXT_VTT,
            sniffTextSubtitleMimeType(vtt, 0, vtt.size),
        )
    }
}
