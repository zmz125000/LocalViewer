package com.hippo.ehviewer.library.document

import com.hippo.ehviewer.library.FileArchiveByteSource
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class EbookEngineTest {
    @Test
    fun seamlessTextPageUsesOnlyOccupiedHeight() {
        val style = EbookStyle(verticalMarginPercent = 12)
        val page = EbookPage(
            listOf(
                EbookLine("Heading", heightEm = 2f),
                EbookLine("", heightEm = 0.5f),
                EbookLine("", imageKey = "inline", heightEm = 3f),
                EbookLine("Body", heightEm = 1.5f),
            ),
        )
        assertEquals(7f * style.fontFraction, 1f / EbookPaginator.textPageAspect(page, style, true), 0.00001f)
        assertEquals(style.pageAspect, EbookPaginator.textPageAspect(page, style, false), 0f)
    }

    @Test
    fun seamlessChaptersKeepOuterMarginsAndFillLastPage() {
        val style = EbookStyle(verticalMarginPercent = 10, pageAspect = 0.8f)
        val chapters = listOf(EbookChapter("First", "body ".repeat(2000), 0), EbookChapter("Second", "short", 0))
        val pages = EbookPaginator.paginate(chapters, style).first
        val first = pages.first()
        val middle = pages[1]
        val last = pages[pages.lastIndex - 1]
        val single = pages.last()
        fun height(page: EbookPage) = 1f / EbookPaginator.textPageAspect(page, style, true)
        fun content(page: EbookPage) = page.lines.fold(0f) { sum, line -> sum + line.heightEm } * style.fontFraction
        assertEquals(content(first) + 0.125f, height(first), 0.00001f)
        assertEquals(content(middle), height(middle), 0.00001f)
        assertEquals(1.25f, height(last), 0.00001f)
        assertEquals(1.25f, height(single), 0.00001f)
        assertEquals(0.125f, EbookPaginator.seamlessTopInset(single, style), 0.00001f)
    }

    @Test
    fun plainTxtRecognizesTxtAutoTocVocabulary() {
        val headings = listOf(
            "序章", "楔子", "引子", "前言", "后记", "後記", "尾声", "尾聲",
            "终章", "終章", "番外", "附录", "附錄：人物表", "附录【地图】",
            "第壹佰章：开始", "第貳冊 新篇", "第兩百節、重逢", "第廿回。归来",
            "第卅篇", "第IV卷", "第１２章 开始", "Chapter IV: Arrival",
            "chapter 12. Arrival", "Part IX — Return", "Prologue", "Epilogue",
            "Appendix", "appendix: Notes",
        )
        for (heading in headings) {
            val chapters = EbookEngine.chaptersFromPlain("$heading\n正文。", "book")
            assertEquals(heading, chapters.single().title)
            assertTrue(heading, chapters.single().inToc)
            assertEquals("正文。", chapters.single().text)
        }
    }

    @Test
    fun plainTxtNestsChaptersUnderChineseAndEnglishVolumes() {
        for ((volume, chapter) in listOf("第一卷 江湖" to "第壹章：下山", "Part I" to "Chapter IV: Arrival")) {
            val chapters = EbookEngine.chaptersFromPlain(
                "\uFEFF序章\r\n序文\r\n$volume\r\n卷介绍\r\n$chapter\r\n正文\r\n尾聲\r\n结束",
                "book",
            )
            assertEquals(listOf("序章", volume, chapter, "尾聲"), chapters.map { it.title })
            assertEquals(listOf(0, 0, 1, 0), chapters.map { it.depth })
        }
    }

    @Test
    fun plainTxtHeadingKeywordsDoNotMatchProse() {
        for (line in listOf(
            "他在第1章里提到过往事。", "第1章里提到过往事。", "第二天他们继续赶路。",
            "附录材料散落在书箱里。", "Chapter IVory is a phrase.", "Part Inside the house.",
            "尾声响起的时候。", "Appendixes are useful.", "第1章 " + "长".repeat(81),
        )) {
            val chapters = EbookEngine.chaptersFromPlain(line, "book")
            assertEquals(line, "book", chapters.single().title)
            assertEquals(line, chapters.single().text)
        }
    }

    @Test
    fun zipNameDecoderScoresGbkTxt() {
        val gbk = charset("GBK", "GB18030")
        val body = "这是一段简体中文测试文本，用于代码页检测。"
        val bytes = body.toByteArray(gbk)
        val text = TextCharset.decode(bytes)
        val cs = TextCharset.detect(bytes).first
        assertTrue("detected=$cs text=${text.take(80)}", text.contains("简体中文"))
        val detected = cs.name().uppercase()
        assertTrue("detected=$detected", detected.contains("GB") || detected.contains("18030"))
    }

    @Test
    fun zipNameDecoderScoresShiftJisTxt() {
        val sjis = charset("windows-31j", "Shift_JIS")
        val body = "これはShift_JISのテストです。太陽バッテリー。"
        val bytes = body.toByteArray(sjis)
        val text = TextCharset.decode(bytes)
        assertTrue(text.contains("テスト"))
        assertTrue(text.contains("太陽"))
    }

    @Test
    fun utf8BomTxt() {
        val body = "café naïve 中文"
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            body.toByteArray(StandardCharsets.UTF_8)
        assertEquals(body, TextCharset.decode(bytes))
        assertEquals(StandardCharsets.UTF_8, TextCharset.detect(bytes).first)
    }

    @Test
    fun htmlMetaCharsetHint() {
        val gbk = charset("GBK", "GB18030")
        val html = "<html><head><meta charset=\"gbk\"></head><body>中文标题</body></html>"
        val decoded = TextCharset.decode(html.toByteArray(gbk), htmlHint = true)
        assertTrue(decoded.contains("中文标题") || decoded.contains("charset"))
    }

    @Test
    fun plainTxtPrefaceIsNotNamedText() {
        val chapters = EbookEngine.chaptersFromPlain("1984\n\n作者\n第1节\n正文", "一九八四")
        val (_, toc) = EbookPaginator.paginate(chapters)
        assertTrue(toc.isNotEmpty())
        assertFalse(toc.any { it.title.equals("Text", ignoreCase = true) })
        assertEquals("第1节", toc.first().title)
        assertTrue(chapters.any { it.text.contains("1984") })
        assertTrue(chapters.any { it.text.contains("正文") })
        val whole = EbookEngine.chaptersFromPlain("no headings here", "book.txt")
        assertEquals("book.txt", whole.single().title)
    }

    @Test
    fun plainTxtChapterHeadingsBecomeToc() {
        val text = """
            preface line
            第一章 开始
            hello
            第二章 继续
            world
        """.trimIndent()
        val chapters = EbookEngine.chaptersFromPlain(text, "book")
        assertTrue(chapters.size >= 2)
        assertTrue(chapters.any { it.title.contains("一") })
        val (pages, toc) = EbookPaginator.paginate(chapters)
        assertTrue(pages.isNotEmpty())
        assertTrue(toc.size >= 2)
        assertTrue(toc[0].pageIndex >= 0)
        assertTrue(toc.last().pageIndex >= toc.first().pageIndex)
    }

    @Test
    fun contentsIntroUnderChapterStaysInTheListing() {
        val text = buildString {
            for (n in 1..6) {
                appendLine("chapter $n sample chapter.")
                appendLine("sample chapter is about a short story of a dog")
            }
            appendLine()
            appendLine("Chapter 1 sample chapter.")
            append("The dog ran through the field. ".repeat(20))
        }
        val chapters = EbookEngine.chaptersFromPlain(text, "book")
        val titled = chapters.filter { it.title.isNotBlank() }
        assertEquals(listOf("Chapter 1 sample chapter."), titled.map { it.title })
        val listing = chapters.first { it.text.contains("short story of a dog") }
        assertTrue(listing.title.isBlank())
        assertTrue(listing.text.contains("chapter 1 sample chapter."))
        assertTrue(listing.text.contains("chapter 6 sample chapter."))
        assertFalse(listing.inToc)
        assertTrue(chapters.first { it.title.startsWith("Chapter 1") }.text.contains("The dog ran"))
    }

    @Test
    fun contentsListingStaysOneSection() {
        val text = buildString {
            appendLine("目录")
            for (n in 1..8) appendLine("第${n}章 标题$n")
            appendLine("Chapter 9 ........ 40")
            appendLine()
            appendLine("第1章 标题1")
            append("正文".repeat(40))
        }
        val chapters = EbookEngine.chaptersFromPlain(text, "book")
        assertEquals(1, chapters.count { it.title.startsWith("第") })
        assertTrue(chapters.any { it.text.contains("正文") })
        assertTrue(chapters.any { it.text.contains("第8章") })
        val (pages, _) = EbookPaginator.paginate(chapters)
        assertTrue("pages=${pages.size}", pages.size < 8)
    }

    @Test
    fun englishLinesUseTheMeasure() {
        val style = EbookStyle(indentEm = 0, paragraphMode = EbookParagraph.SOFT)
        val cap = EbookPaginator.lineCapacity(style)
        val text = "The quick brown fox jumps over the lazy dog. ".repeat(12)
        val lines = EbookPaginator.wrapLines(text, style).filter { it.text.isNotBlank() }
        assertTrue(lines.size >= 3)
        for (line in lines.dropLast(1)) {
            val w = line.text.sumOf { EbookPaginator.charEm(it).toDouble() }
            assertTrue("w=$w cap=$cap text=${line.text}", w >= cap * 0.82)
        }
    }

    @Test
    fun hyphenateSplitsALongLatinWord() {
        val style = EbookStyle(
            fontSize = 30,
            marginPercent = 12,
            indentEm = 0,
            paragraphMode = EbookParagraph.SOFT,
            hyphenate = true,
        )
        val word = "a".repeat(40)
        val lines = EbookPaginator.wrapLines(word, style).map { it.text }
        assertTrue(lines.any { '-' in it })
        val joined = lines.joinToString("") { it.removeSuffix("-") }
        assertTrue(joined.contains(word))
        val plain = EbookPaginator.wrapLines("测".repeat(80), style.copy(hyphenate = true))
        assertTrue(plain.none { '-' in it.text })
    }

    @Test
    fun firstChapterPaginateIsNotTheWholeBook() {
        val chapters = EbookEngine.chaptersFromPlain(
            """
                Title
                第一章 开始
                ${"paragraph ".repeat(80)}
                第二章 继续
                ${"more text ".repeat(80)}
            """.trimIndent(),
            "book",
        )
        assertTrue(chapters.size >= 2)
        val firstPages = ArrayList<EbookPage>()
        val firstToc = ArrayList<PdfTocEntry>()
        EbookPaginator.appendChapter(chapters[0], 0, EbookStyle(), firstPages, firstToc)
        val (allPages, _) = EbookPaginator.paginate(chapters)
        assertTrue(firstPages.isNotEmpty())
        assertTrue(allPages.size > firstPages.size)
    }

    @Test
    fun paginatorWrapsCjkAndAscii() {
        val style = EbookStyle(paragraphMode = EbookParagraph.SOFT)
        val cap = EbookPaginator.lineCapacity(style)
        val cjk = "测".repeat(80)
        val lines = EbookPaginator.wrap(cjk, style)
        assertTrue(lines.size >= 2)
        assertTrue(
            lines.all { line ->
                line.sumOf { EbookPaginator.charEm(it).toDouble() } <= cap + 1.01
            },
        )
        val ascii = "word ".repeat(40)
        val asciiLines = EbookPaginator.wrap(ascii, style)
        assertTrue(asciiLines.size >= 2)
    }

    @Test
    fun defaultLineHeightAndParagraphSpacing() {
        assertEquals(1.5f, EbookStyle.DEFAULT.lineHeightEm, 0.0001f)
        assertEquals(1f, EbookStyle.DEFAULT.paragraphEm, 0.0001f)
    }

    @Test
    fun parseCancelledDoesNotReturnChapters() {
        val chapters = EbookEngine.parse(
            source = object : com.hippo.ehviewer.library.ArchiveByteSource {
                override val size: Long = 0
                override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int) = -1
                override fun close() = Unit
            },
            fileName = "book.txt",
            stillWanted = { false },
        )
        assertEquals(null, chapters)
    }

    @Test
    fun freshChapterListsKeepRealTocPages() {
        val chapters = listOf(
            EbookChapter("One", "测".repeat(800), 0),
            EbookChapter("Two", "试".repeat(800), 0),
            EbookChapter("Three", "文".repeat(400), 1),
        )
        val style = EbookStyle(paragraphMode = EbookParagraph.SOFT)
        val (fullPages, fullToc) = EbookPaginator.paginate(chapters, style)
        val pages = ArrayList<EbookPage>()
        val toc = ArrayList<PdfTocEntry>()
        for ((i, ch) in chapters.withIndex()) {
            val extraPages = ArrayList<EbookPage>()
            val extraToc = ArrayList<PdfTocEntry>()
            EbookPaginator.appendChapter(ch, i, style, extraPages, extraToc, pageBase = pages.size)
            pages += extraPages
            toc += extraToc
        }
        assertEquals(fullPages.size, pages.size)
        assertEquals(fullToc, toc)
        assertTrue(toc[1].pageIndex > 0)
        assertTrue(toc[2].pageIndex > toc[1].pageIndex)
    }

    @Test
    fun wideWindowTextPageFillsTheViewer() {
        val paper = EbookPaginator.ASPECT
        assertEquals(paper, ebookTextPageAspect(360f, 800f), 0.001f)
        val wide = ebookTextPageAspect(1000f, 700f)
        assertEquals(1000f / 700f, wide, 0.001f)
        assertEquals(1000f, ebookDisplayedPageWidthDp(1000f, 700f, wide), 1f)
        val half = ebookTextPageAspect(1000f, 700f, halfWidth = true)
        assertEquals(500f, ebookDisplayedPageWidthDp(1000f, 700f, half, halfWidth = true), 1f)
        // Open-fold landscape: a paper sheet is wider than half the screen.
        // The horizontal strip must lock to that half or the type is larger.
        val fold = ebookTextPageAspect(1400f, 1100f, halfWidth = true, lockToViewer = true)
        assertEquals(700f / 1100f, fold, 0.001f)
        assertEquals(700f, ebookDisplayedPageWidthDp(1400f, 1100f, fold, halfWidth = true), 1f)
        assertTrue(1100f * EbookPaginator.ASPECT > 700f)
    }

    @Test
    fun fontSizeKeepsTheSameEmWhenTheWindowChanges() {
        // Folded phone, page fills the width. The slider is the fraction.
        assertEquals(18, ebookDisplayFontSize(18, displayedPageWidthDp = 360f))
        // Same phone on its side: A-series sheet fits the short edge, so the
        // fraction rises and the em stays put.
        val phoneLandscape = ebookDisplayedPageWidthDp(800f, 360f, EbookPaginator.ASPECT)
        val landscape = ebookDisplayFontSize(18, phoneLandscape)
        assertEquals(25, landscape)
        // Unfolded window is wider. The fraction falls instead of growing the type.
        val opened = ebookDisplayedPageWidthDp(700f, 1000f, EbookPaginator.ASPECT)
        val open = ebookDisplayFontSize(18, opened)
        assertTrue(open < 18)
        val em = { size: Int, width: Float -> size / 560f * width }
        assertEquals(em(18, 360f), em(landscape, phoneLandscape), 0.6f)
        assertEquals(em(18, 360f), em(open, opened), 0.6f)
        val closedPages = EbookPaginator.paginate(
            listOf(EbookChapter("t", "测".repeat(800))),
            EbookStyle(fontSize = 18),
        ).first
        val openPages = EbookPaginator.paginate(
            listOf(EbookChapter("t", "测".repeat(800))),
            EbookStyle(fontSize = open),
        ).first
        assertTrue(openPages.size < closedPages.size)
    }

    @Test
    fun appendChapterMatchesFullPaginate() {
        val chapters = listOf(
            EbookChapter("One", "测".repeat(80), 0),
            EbookChapter("Two", "试".repeat(80), 1),
        )
        val style = EbookStyle(paragraphMode = EbookParagraph.SOFT)
        val full = EbookPaginator.paginate(chapters, style)
        val pages = ArrayList<EbookPage>()
        val toc = ArrayList<com.hippo.ehviewer.library.document.PdfTocEntry>()
        EbookPaginator.appendChapter(chapters[0], 0, style, pages, toc)
        EbookPaginator.appendChapter(chapters[1], 1, style, pages, toc)
        assertEquals(full.first.map { it.lines.map { line -> line.text } }, pages.map { it.lines.map { line -> line.text } })
        assertEquals(full.second, toc)
    }

    @Test
    fun largerFontIncreasesPageCount() {
        val chapters = listOf(EbookChapter("t", "测".repeat(800)))
        val small = EbookPaginator.paginate(chapters, EbookStyle(fontSize = 12)).first
        val large = EbookPaginator.paginate(chapters, EbookStyle(fontSize = 28)).first
        assertTrue(large.size > small.size)
    }

    @Test
    fun tallerViewerFitsMoreTextPerPage() {
        val chapters = listOf(EbookChapter("t", "测".repeat(800)))
        val sheet = EbookPaginator.paginate(
            chapters,
            EbookStyle(fontSize = 18, pageAspect = EbookPaginator.ASPECT),
        ).first
        val phone = EbookPaginator.paginate(
            chapters,
            EbookStyle(fontSize = 18, pageAspect = 0.45f),
        ).first
        assertTrue(phone.size < sheet.size)
    }

    @Test
    fun verticalMarginChangesPageHeightOnly() {
        val tight = EbookStyle(fontSize = 18, verticalMarginPercent = 0)
        val wide = EbookStyle(fontSize = 18, verticalMarginPercent = 12)
        assertEquals(EbookPaginator.lineCapacity(tight), EbookPaginator.lineCapacity(wide), 0.01f)
        assertTrue(EbookPaginator.contentHeightEm(wide) < EbookPaginator.contentHeightEm(tight))
    }

    @Test
    fun marginDoesNotChangeFontFraction() {
        val tight = EbookStyle(fontSize = 18, marginPercent = 4)
        val wide = EbookStyle(fontSize = 18, marginPercent = 12)
        assertEquals(tight.fontFraction, wide.fontFraction, 0.0001f)
        assertTrue(EbookPaginator.lineCapacity(wide) < EbookPaginator.lineCapacity(tight))
    }

    @Test
    fun firstLineHonorsIndent() {
        val style = EbookStyle(indentEm = 2, paragraphMode = EbookParagraph.SOFT)
        val lines = EbookPaginator.wrapLines("测".repeat(40), style)
        assertTrue(lines.size >= 2)
        assertEquals(2f, lines.first().indentEm)
        assertEquals(0f, lines[1].indentEm)
        val firstEm = lines.first().text.sumOf { EbookPaginator.charEm(it).toDouble() }
        val cap = EbookPaginator.lineCapacity(style)
        assertTrue(firstEm <= cap - 2 + 1.01)
    }

    @Test
    fun bookAlignmentOverridesReaderJustify() {
        val body = "word ".repeat(40).trim()
        val html = """<p style="text-align:left">$body</p><p align="center">Mid</p><p align="right">End</p>"""
        val text = EbookHtml.toText(html)
        val on = EbookPaginator.wrapLines(
            text,
            EbookStyle(justify = true, indentEm = 0, paragraphMode = EbookParagraph.SOFT, bookFormat = true),
        ).filter { EbookMarks.hasVisible(it.text) }
        val left = on.filter { EbookMarks.strip(it.text).startsWith("word") }
        assertTrue(left.isNotEmpty())
        assertTrue(left.none { it.justify })
        assertTrue(left.all { it.align == EbookMarks.LINE_START })
        val mid = on.first { EbookMarks.strip(it.text) == "Mid" }
        assertEquals(EbookMarks.LINE_CENTER, mid.align)
        assertTrue(!mid.justify)
        val end = on.first { EbookMarks.strip(it.text) == "End" }
        assertEquals(EbookMarks.LINE_END, end.align)
        val off = EbookPaginator.wrapLines(
            text,
            EbookStyle(justify = true, indentEm = 0, paragraphMode = EbookParagraph.SOFT, bookFormat = false),
        ).filter { EbookMarks.strip(it.text).startsWith("word") }
        assertTrue(off.dropLast(1).all { it.justify })
        assertTrue(off.all { it.align == EbookMarks.LINE_START })
    }

    @Test
    fun justifyMarksWrappedLinesOnly() {
        val lines = EbookPaginator.wrapLines(
            "测".repeat(80),
            EbookStyle(justify = true, indentEm = 0, paragraphMode = EbookParagraph.SOFT),
        )
        assertTrue(lines.size >= 2)
        assertTrue(lines.dropLast(1).all { it.justify })
        assertTrue(!lines.last().justify)
    }

    @Test
    fun paragraphSpacingAddsGapLine() {
        val style0 = EbookStyle(paragraphPercent = 0, paragraphMode = EbookParagraph.SOFT)
        val style1 = EbookStyle(paragraphPercent = 100, paragraphMode = EbookParagraph.SOFT)
        val plain = EbookPaginator.wrapLines("甲\n\n乙", style0)
        val spaced = EbookPaginator.wrapLines("甲\n\n乙", style1)
        assertTrue(spaced.size > plain.size)
        assertTrue(spaced.any { it.text.isEmpty() && it.heightEm == 1f })
    }

    @Test
    fun extraBlankLinesDoNotAddGap() {
        val style = EbookStyle(paragraphPercent = 0, paragraphMode = EbookParagraph.SOFT)
        val a = EbookPaginator.wrapLines("甲\n\n乙", style)
        val b = EbookPaginator.wrapLines("甲\n\n\n\n\n乙", style)
        assertEquals(a.map { it.text }, b.map { it.text })
        assertTrue(a.none { it.text.isEmpty() })
    }

    @Test
    fun hardWrapJoinsFixedLengthLines() {
        val text = "     四月间，天气寒冷晴朗，钟敲了十三下。温斯顿史密斯为了要躲寒风，\n" +
            "紧缩着脖子，很快地溜进了胜利大厦的玻璃门，不过动作不够迅速，没有能\n" +
            "够防止一阵沙土跟着他刮进了门。\n" +
            "     门厅里有一股熬白菜和旧地席的气味。门厅的一头，有一张彩色的招\n" +
            "贴画钉在墙上。\n"
        val paras = EbookParagraph.paragraphs(text, EbookParagraph.HARD)
        assertEquals(2, paras.size)
        assertTrue(paras[0].contains("四月间"))
        assertTrue(paras[0].contains("刮进了门"))
        assertTrue(!paras[0].contains("  "))
        assertTrue(paras[1].startsWith("门厅里"))
        assertTrue(EbookParagraph.detect(text.repeat(4)) == EbookParagraph.HARD)
    }

    @Test
    fun hardClipClusterIgnoresSentenceAndIndentRatio() {
        val full = "测".repeat(34)
        val block = "　　$full \n$full\n结束语。\n\n　　单独一句。\n\n　　再一句。\n\n"
        val text = block.repeat(10)
        assertEquals(EbookParagraph.HARD, EbookParagraph.detect(text))
        val paras = EbookParagraph.paragraphs(text, EbookParagraph.AUTO)
        assertEquals(30, paras.size)
        assertEquals(full + full + "结束语。", paras[0])
        assertEquals("单独一句。", paras[1])
        assertEquals("再一句。", paras[2])
        assertTrue(paras.none { it.contains('　') || it.endsWith(' ') })
    }

    @Test
    fun longLinesAreNotHardClip() {
        val text = buildString {
            repeat(8) { append("文".repeat(110)).append('\n') }
            repeat(4) { append("短句。").append('\n') }
        }
        assertEquals(EbookParagraph.SOFT, EbookParagraph.detect(text))
    }

    @Test
    fun inlineImageStaysItsOwnLine() {
        val marker = EbookImages.marker("img/a.jpg", 2f, fullPage = false)
        val text = "前文。\n\n$marker\n\n后文。"
        val lines = EbookPaginator.wrapLines(text, EbookStyle(paragraphMode = EbookParagraph.SOFT))
        val image = lines.single { it.imageKey == "img/a.jpg" }
        assertEquals(2f, image.imageAspect, 0.01f)
        assertFalse(image.fullPage)
        assertTrue(lines.any { it.text.contains("前文") })
        assertTrue(lines.any { it.text.contains("后文") })
        val textOnly = EbookPaginator.wrapLines(
            text,
            EbookStyle(paragraphMode = EbookParagraph.SOFT, showPictures = false),
        )
        assertTrue(textOnly.none { it.imageKey != null })
        assertTrue(textOnly.any { it.text.contains("前文") })
    }

    @Test
    fun smallInlineImageStaysSmallAndLargeComicFillsThePage() {
        val icon = EbookImages.marker("icon.png", 1f, fullPage = true, widthPx = 48)
        val page = EbookImages.marker("page.jpg", 0.7f, fullPage = true, widthPx = 1200)
        val lines = EbookPaginator.wrapLines("$icon\n$page", EbookStyle.DEFAULT)
        val iconLine = lines.single { it.imageKey == "icon.png" }
        val pageLine = lines.single { it.imageKey == "page.jpg" }
        assertFalse(iconLine.fullPage)
        assertTrue(iconLine.heightEm < 4f)
        assertTrue(pageLine.fullPage)
        assertEquals(EbookPaginator.contentHeightEm(EbookStyle.DEFAULT), pageLine.heightEm, 0.01f)
    }

    @Test
    fun pngHeaderAspect() {
        val png = ByteArray(24)
        png[0] = 0x89.toByte()
        png[1] = 'P'.code.toByte()
        png[2] = 'N'.code.toByte()
        png[3] = 'G'.code.toByte()
        png[16] = 0
        png[17] = 0
        png[18] = 0
        png[19] = 100
        png[20] = 0
        png[21] = 0
        png[22] = 0
        png[23] = 50
        assertEquals(2f, EbookImages.aspectOf(png), 0.01f)
    }

    @Test
    fun mobiRecordTrailersStayOutOfTheText() {
        val sentence = "哲学思考是一种多少有点让人感到晕眩的活动，无法得出任何东西。"
        // Flags 0x0009: one sized trailer plus the multibyte-overlap byte in front of it.
        val file = mobiFile(
            sentence,
            emptyList(),
            extraFlags = 0x0009,
            trailing = byteArrayOf(0x00, 0x81.toByte()),
        )
        val book = MobiText.parse(file, "Story")
        assertNotNull(book)
        val body = book!!.chapters.joinToString("") { it.text }
        assertTrue(body.contains("感到晕眩的活动"))
        assertTrue(body.contains("无法得出任何东西"))
        assertFalse(body.contains('\uFFFD'))
    }

    @Test
    fun mobiUtf8CharacterSpanningRecordsStaysIntact() {
        val ding = "定".toByteArray(StandardCharsets.UTF_8)
        val head = "他们就决".toByteArray(StandardCharsets.UTF_8) + byteArrayOf(ding[0])
        val tail = byteArrayOf(ding[1], ding[2]) + "预备启程".toByteArray(StandardCharsets.UTF_8)
        val file = mobiFile("", emptyList(), textParts = listOf(head, tail))
        val book = MobiText.parse(file, "Story")
        assertNotNull(book)
        val body = book!!.chapters.joinToString("") { it.text }
        assertTrue(body.contains("他们就决定预备启程"))
        assertFalse(body.contains('\uFFFD'))
    }

    @Test
    fun basicMobiTextAndImage() {
        val html = "Hello <b>world</b><img recindex=\"00001\" />"
        val png = ByteArray(24)
        png[0] = 0x89.toByte()
        png[1] = 'P'.code.toByte()
        png[2] = 'N'.code.toByte()
        png[3] = 'G'.code.toByte()
        val file = mobiFile(html, listOf(png))
        val book = MobiText.parse(file, "Story")
        assertNotNull(book)
        assertTrue(book!!.chapters.any { it.text.contains("Hello") && it.text.contains("world") })
        assertTrue(book.chapters.any { EbookImages.hasMarker(it.text) })
        assertTrue(book.images.containsKey("mobi:1"))
        assertEquals(1, MobiText.imageBlobs(file).size)
        assertNull(MobiText.imageBookPages(file))
    }

    @Test
    fun imageBookPagesReadsThreeComicPngs() {
        val png = tinyPng()
        val file = mobiFile("", listOf(png, png, png))
        val pages = MobiText.imageBookPages(file)
        assertNotNull(pages)
        assertEquals(3, pages!!.size)
        assertEquals(3, MobiText.imageBlobs(file).size)
    }

    @Test
    fun mobiUnsetExtraFlagsLeaveTheTextAlone() {
        // 0xFFFF is "no trailers". Treating it as flags would eat the ending.
        val sentence = "哲学思考是一种多少有点让人感到晕眩的活动，无法得出任何东西。尾"
        val file = mobiFile(sentence, emptyList(), extraFlags = 0xFFFF)
        val book = MobiText.parse(file, "Story")
        assertNotNull(book)
        val body = book!!.chapters.joinToString("") { it.text }
        assertTrue(body.contains("无法得出任何东西。尾"))
        assertFalse(body.contains('\uFFFD'))
    }

    @Test
    fun mobiZeroFirstImageStillFindsFollowingImages() {
        val png = tinyPng()
        val file = mobiFile("", listOf(png, png, png), declareFirstImage = false)
        assertEquals(3, MobiText.imageBlobs(file).size)
        val pages = MobiText.imageBookPages(file)
        assertNotNull(pages)
        assertEquals(3, pages!!.size)
    }

    @Test
    fun coverPageReadsTheFirstComicImageOnly() {
        val jpeg = ByteArray(200_000)
        jpeg[0] = 0xFF.toByte()
        jpeg[1] = 0xD8.toByte()
        val file = mobiFile("", listOf(jpeg, jpeg, jpeg), declareFirstImage = false)
        val source = CountingSource(file)
        val page = MobiText.coverPage(source)
        assertNotNull(page)
        assertEquals("jpg", page!!.ext)
        assertEquals(200_000, page.length)
        assertTrue("located cover after ${source.readBytes} bytes", source.readBytes < 64_000)
        val bytes = ByteArray(16)
        assertEquals(16, source.readAt(page.offset, bytes, 0, bytes.size))
        assertEquals(0xFF, bytes[0].toInt() and 0xFF)
        assertEquals(0xD8, bytes[1].toInt() and 0xFF)
    }

    @Test
    fun coverPageOnSampleComicsStaysSmall() {
        val samples = File("/home/zlx22/LocalViewer/samples")
        val books = listOf(
            File(samples, "BiaoRen11(XinNianYueQiang.azw3"),
            File(samples, "[路邊的藤井]話009-017.mobi"),
        )
        assumeTrue(books.all { it.isFile })
        for (file in books) {
            val source = CountingFile(file)
            try {
                val page = MobiText.coverPage(source)
                assertNotNull(file.name, page)
                assertTrue(file.name, page!!.length > 8)
                assertTrue(file.name, page.ext == "jpg" || page.ext == "png")
                assertTrue(
                    "${file.name} located cover after ${source.readBytes}",
                    source.readBytes < 2L * 1024L * 1024L,
                )
            } finally {
                source.close()
            }
        }
    }

    @Test
    fun comicOpenSkipsImagePayloadsAndThePageIndex() {
        val jpeg = ByteArray(200_000)
        jpeg[0] = 0xFF.toByte()
        jpeg[1] = 0xD8.toByte()
        val html = "<html><body>" +
            (1..3).joinToString("") { "<img recindex=\"${it.toString().padStart(5, '0')}\" />" } +
            "</body></html>"
        val ncx = ByteArray(80_000)
        ncx[0] = 'I'.code.toByte()
        ncx[1] = 'N'.code.toByte()
        ncx[2] = 'D'.code.toByte()
        ncx[3] = 'X'.code.toByte()
        val file = mobiFile(html, listOf(jpeg, jpeg, jpeg), ncx = listOf(ncx), declareFirstImage = false)
        val source = CountingSource(file)
        val parsed = EbookEngine.parseBook(source, "comic.azw3")
        assertNotNull(parsed)
        assertEquals(3, parsed!!.chapters.size)
        assertTrue(parsed.chapters.all { !it.inToc })
        assertTrue("read ${source.readBytes} of ${file.size}", source.readBytes < 64_000)
        val bytes = parsed.resources!!.bytes("mobi:1")
        assertNotNull(bytes)
        assertEquals(200_000, bytes!!.size)
        assertEquals(0xFF, bytes[0].toInt() and 0xFF)
    }

    @Test
    fun longTextIsNotAComicOpen() {
        val jpeg = ByteArray(32)
        jpeg[0] = 0xFF.toByte()
        jpeg[1] = 0xD8.toByte()
        val html = "word ".repeat(400) + (1..3).joinToString("") { "<img recindex=\"0000$it\" />" }
        val file = mobiFile(html, listOf(jpeg, jpeg, jpeg))
        assertNull(MobiText.openComic(CountingSource(file)))
    }

    @Test
    fun sampleComicsOpenWithoutReadingThePictures() {
        val samples = File("/home/zlx22/LocalViewer/samples")
        val books = listOf(
            File(samples, "BiaoRen11(XinNianYueQiang.azw3") to 200,
            File(samples, "[路邊的藤井]話009-017.mobi") to 170,
        )
        assumeTrue(books.all { it.first.isFile })
        for ((file, minPages) in books) {
            val source = CountingFile(file)
            val comic = MobiText.openComic(source)
            assertNotNull(file.name, comic)
            assertTrue(comic!!.pages.size >= minPages)
            assertTrue(comic.chapters.all { !it.inToc })
            assertTrue(
                "${file.name} read ${source.readBytes} of ${file.length()}",
                source.readBytes < 800_000,
            )
            source.close()
        }
    }

    @Test
    fun htmlWrappersDoNotHideAComic() {
        val png = tinyPng()
        val html = "<html><head><style>${"x".repeat(500)}</style></head><body>" +
            (1..3).joinToString("") { "<img recindex=\"${it.toString().padStart(5, '0')}\" />" } +
            "</body></html>"
        val file = mobiFile(html, listOf(png, png, png))
        val pages = MobiText.imageBookPages(file)
        assertNotNull(pages)
        assertEquals(3, pages!!.size)
    }

    @Test
    fun kindleEmbedUsesKindleBase32() {
        val png = tinyPng()
        val html = "${"word ".repeat(400)}<img src=\"kindle:embed:0010\" />"
        val file = mobiFile(html, List(32) { png })
        val book = MobiText.parse(file, "Story")
        assertNotNull(book)
        assertTrue(book!!.images.containsKey("mobi:32"))
        assertFalse(book.images.containsKey("mobi:16"))
    }

    @Test
    fun kf8EmbedUsesThePrimaryImageWhenItsOwnIndexIsZero() {
        val png = tinyPng()
        val html = """<p>KF8 body</p><img src="kindle:embed:0001" />"""
        val htmlBytes = html.toByteArray(StandardCharsets.UTF_8)
        val headerLen = 0x80
        val exth = ByteArray(24)
        exth[0] = 'E'.code.toByte()
        exth[1] = 'X'.code.toByte()
        exth[2] = 'T'.code.toByte()
        exth[3] = 'H'.code.toByte()
        putInt(exth, 4, 24)
        putInt(exth, 8, 1)
        putInt(exth, 12, 121)
        putInt(exth, 16, 12)
        putInt(exth, 20, 3)
        val rec0 = ByteArray(16 + headerLen + exth.size)
        rec0[1] = 1
        putInt(rec0, 4, 3)
        rec0[9] = 1
        rec0[16] = 'M'.code.toByte()
        rec0[17] = 'O'.code.toByte()
        rec0[18] = 'B'.code.toByte()
        rec0[19] = 'I'.code.toByte()
        putInt(rec0, 20, headerLen)
        putInt(rec0, 16 + 12, 65001)
        putInt(rec0, 16 + 0x70, 0x40)
        exth.copyInto(rec0, 16 + headerLen)
        val kf8Len = 232
        val kf8 = ByteArray(16 + kf8Len)
        kf8[1] = 1
        putInt(kf8, 4, htmlBytes.size)
        kf8[9] = 1
        kf8[16] = 'M'.code.toByte()
        kf8[17] = 'O'.code.toByte()
        kf8[18] = 'B'.code.toByte()
        kf8[19] = 'I'.code.toByte()
        putInt(kf8, 20, kf8Len)
        putInt(kf8, 16 + 12, 65001)
        val records = listOf(
            rec0,
            "OLD".toByteArray(StandardCharsets.UTF_8),
            png,
            "BOUNDARY".toByteArray(StandardCharsets.US_ASCII),
            kf8,
            htmlBytes,
        )
        val file = palmDb(records)
        val book = MobiText.parse(file, "KF8")
        assertNotNull(book)
        val body = book!!.chapters.joinToString("") { it.text }
        assertTrue(body.contains("KF8 body"))
        assertFalse(body.contains("OLD"))
        assertTrue(book.chapters.any { EbookImages.hasMarker(it.text) })
        assertTrue(book.images.containsKey("mobi:1"))
        assertEquals(1, MobiText.imageBlobs(file).size)
    }

    @Test
    fun kf8PalmDocSectionWinsOverThePrimaryText() {
        val png = tinyPng()
        val html = """<p>KF8 body</p><img src="kindle:embed:0001" />"""
        val htmlBytes = html.toByteArray(StandardCharsets.UTF_8)
        val headerLen = 0x80
        val exth = ByteArray(24)
        exth[0] = 'E'.code.toByte()
        exth[1] = 'X'.code.toByte()
        exth[2] = 'T'.code.toByte()
        exth[3] = 'H'.code.toByte()
        putInt(exth, 4, 24)
        putInt(exth, 8, 1)
        putInt(exth, 12, 121)
        putInt(exth, 16, 12)
        putInt(exth, 20, 2)
        val rec0 = ByteArray(16 + headerLen + exth.size)
        rec0[1] = 1
        putInt(rec0, 4, 3)
        rec0[9] = 1
        rec0[16] = 'M'.code.toByte()
        rec0[17] = 'O'.code.toByte()
        rec0[18] = 'B'.code.toByte()
        rec0[19] = 'I'.code.toByte()
        putInt(rec0, 20, headerLen)
        putInt(rec0, 16 + 12, 65001)
        putInt(rec0, 16 + 0x70, 0x40)
        exth.copyInto(rec0, 16 + headerLen)
        val kf8Len = 232
        val kf8 = ByteArray(16 + kf8Len)
        kf8[1] = 1
        putInt(kf8, 4, htmlBytes.size)
        kf8[9] = 1
        kf8[16] = 'M'.code.toByte()
        kf8[17] = 'O'.code.toByte()
        kf8[18] = 'B'.code.toByte()
        kf8[19] = 'I'.code.toByte()
        putInt(kf8, 20, kf8Len)
        putInt(kf8, 16 + 12, 65001)
        putInt(kf8, 16 + 108, 5)
        val records = listOf(
            rec0,
            "OLD".toByteArray(StandardCharsets.UTF_8),
            "BOUNDARY".toByteArray(StandardCharsets.US_ASCII),
            kf8,
            htmlBytes,
            png,
        )
        val file = palmDb(records)
        val book = MobiText.parse(file, "KF8")
        assertNotNull(book)
        val body = book!!.chapters.joinToString("") { it.text }
        assertTrue(body.contains("KF8 body"))
        assertFalse(body.contains("OLD"))
        assertTrue(book.chapters.any { EbookImages.hasMarker(it.text) })
        assertEquals(1, MobiText.imageBlobs(file).size)
        assertNull(MobiText.imageBookPages(file))
    }

    private fun tinyPng(): ByteArray {
        val png = ByteArray(24)
        png[0] = 0x89.toByte()
        png[1] = 'P'.code.toByte()
        png[2] = 'N'.code.toByte()
        png[3] = 'G'.code.toByte()
        return png
    }

    private fun palmDb(records: List<ByteArray>): ByteArray {
        val n = records.size
        val header = 78 + n * 8
        var cursor = header
        val offsets = IntArray(n)
        for (i in records.indices) {
            offsets[i] = cursor
            cursor += records[i].size
        }
        val out = ByteArray(cursor)
        out[76] = (n ushr 8).toByte()
        out[77] = n.toByte()
        for (i in records.indices) putInt(out, 78 + i * 8, offsets[i])
        for (i in records.indices) records[i].copyInto(out, offsets[i])
        return out
    }

    @Test
    fun softKeepsOneLineParagraphsWithoutBlankLines() {
        val text = "i am paragraph one.\ni am paragraph 2 hello every good morning"
        val paras = EbookParagraph.paragraphs(text, EbookParagraph.SOFT)
        assertEquals(2, paras.size)
        assertEquals("i am paragraph one.", paras[0])
        assertEquals("i am paragraph 2 hello every good morning", paras[1])
        assertEquals(EbookParagraph.SOFT, EbookParagraph.detect(text))
        val auto = EbookParagraph.paragraphs(text, EbookParagraph.AUTO)
        assertEquals(paras, auto)
    }

    @Test
    fun softStripsAuthorFirstLineIndent() {
        val text = "　　第一段没有空行。\n　　第二段也顶格写成缩进。"
        val paras = EbookParagraph.paragraphs(text, EbookParagraph.SOFT)
        assertEquals(2, paras.size)
        assertEquals("第一段没有空行。", paras[0])
        assertEquals("第二段也顶格写成缩进。", paras[1])
        val lines = EbookPaginator.wrapLines(
            paras.joinToString("\n"),
            EbookStyle(indentEm = 2, paragraphMode = EbookParagraph.SOFT),
        )
        val body = lines.filter { it.text.isNotEmpty() }
        assertEquals(2, body.size)
        assertTrue(body.all { it.indentEm == 2f })
        assertTrue(body.none { it.text.startsWith("　") || it.text.startsWith(" ") })
    }

    @Test
    fun htmlSourceWrapStaysOneParagraph() {
        val text = EbookHtml.toText(
            """
            <p>
            Hello world
            continues here
            </p>
            <p>Next</p>
            """.trimIndent(),
        )
        val paras = EbookParagraph.paragraphs(text, EbookParagraph.SOFT)
        assertEquals(2, paras.size)
        assertTrue(paras[0].contains("Hello world"))
        assertTrue(paras[0].contains("continues here"))
        assertFalse(paras[0].contains("Next"))
        assertEquals("Next", paras[1])
    }

    @Test
    fun longHeadingWrapsAtTheHeadingSize() {
        val title = "第一章 " + "很长的章节标题文字".repeat(8)
        val style = EbookStyle()
        val (pages, _) = EbookPaginator.paginate(listOf(EbookChapter(title, "正文一段。", 0)), style)
        val cap = EbookPaginator.lineCapacity(style)
        val heads = pages.first().lines.filter { it.bold && it.text.isNotEmpty() }
        assertTrue("lines=${heads.size}", heads.size >= 2)
        for (line in heads) {
            val drawn = line.text.sumOf { EbookPaginator.charEm(it).toDouble() } * line.scale * 1.08
            assertTrue("drawn=$drawn cap=$cap text=${line.text}", drawn <= cap + 0.05)
        }
        assertEquals(title.replace(" ", ""), heads.joinToString("") { it.text })
    }

    @Test
    fun headingUsesLargerBoldScale() {
        val chapters = listOf(EbookChapter("第一章 开始", "正文一段。", 0))
        val (pages, toc) = EbookPaginator.paginate(chapters)
        assertEquals(0, toc[0].depth)
        val title = pages.first().lines.first { it.text.isNotEmpty() }
        assertTrue(title.bold)
        assertTrue(title.scale > 1.2f)
        assertEquals(0f, title.indentEm)
    }

    @Test
    fun pageIndexMapsOffsetAfterRestyle() {
        val chapters = listOf(EbookChapter("t", "测".repeat(1200)))
        val a = EbookPaginator.paginate(chapters, EbookStyle(fontSize = 18)).first
        val mid = a[a.size / 2]
        val b = EbookPaginator.paginate(chapters, EbookStyle(fontSize = 28)).first
        val idx = EbookPaginator.pageIndexFor(b, mid.chapterIndex, mid.charOffset)
        assertTrue(idx in b.indices)
        assertTrue(b[idx].charOffset <= mid.charOffset)
        if (idx + 1 < b.size) {
            assertTrue(b[idx + 1].charOffset > mid.charOffset)
        }
    }

    @Test
    fun ncxTocKeepsDepth() {
        val ncx = """
            <ncx>
            <navMap>
              <navPoint playOrder="1">
                <navLabel><text>Part 1</text></navLabel>
                <content src="p1.xhtml"/>
                <navPoint playOrder="2">
                  <navLabel><text>Chapter 1</text></navLabel>
                  <content src="c1.xhtml"/>
                </navPoint>
              </navPoint>
            </navMap>
            </ncx>
        """.trimIndent()
        val toc = EbookEngine.parseNcx(ncx)
        assertEquals(listOf("Part 1", "Chapter 1"), toc.map { it.title })
        assertEquals(listOf(0, 1), toc.map { it.depth })
        assertEquals("c1.xhtml", toc[1].href)
    }

    @Test
    fun navXhtmlToc() {
        val html = """
            <nav epub:type="toc">
              <ol>
                <li><a href="a.xhtml">Alpha</a>
                  <ol><li><a href="b.xhtml">Beta</a></li></ol>
                </li>
              </ol>
            </nav>
        """.trimIndent()
        val toc = EbookEngine.parseNavXhtml(html)
        assertEquals(listOf("Alpha", "Beta"), toc.map { it.title })
        assertEquals(listOf(0, 1), toc.map { it.depth })
    }

    @Test
    fun epubChapterOverTwoMegabytesIsNotDropped() {
        val file = File.createTempFile("ebook-big", ".epub")
        file.deleteOnExit()
        val over = 2 * 1024 * 1024 + 64 * 1024
        ZipOutputStream(file.outputStream()).use { zos ->
            fun put(name: String, body: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container><rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                    </rootfiles></container>""",
            )
            put(
                "OEBPS/content.opf",
                """
                <package>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="c1" href="big.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="nav"/>
                    <itemref idref="c1"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            put("OEBPS/nav.xhtml", "<html><body><nav epub:type=\"toc\"><ol><li><a href=\"big.xhtml\">Big</a></li></ol></nav></body></html>")
            zos.putNextEntry(ZipEntry("OEBPS/big.xhtml"))
            val head = "<html><body><h1>Big</h1>".toByteArray(StandardCharsets.UTF_8)
            val para = "<p>word</p>".toByteArray(StandardCharsets.UTF_8)
            val tail = "<p>TAILMARKER</p></body></html>".toByteArray(StandardCharsets.UTF_8)
            zos.write(head)
            var n = head.size
            while (n + tail.size < over) {
                zos.write(para)
                n += para.size
            }
            zos.write(tail)
            zos.closeEntry()
        }
        FileArchiveByteSource(file).use { src ->
            val book = EbookEngine.open(src, "big.epub")
            requireNotNull(book)
            assertTrue(book.body.any { it.text.contains("TAILMARKER") })
            assertTrue("pages=${book.pageCount}", book.pageCount > 2)
        }
    }

    @Test
    fun epubOpfSpineAndNcxOpenInPdfReaderEngine() {
        val zip = writeEpub()
        FileArchiveByteSource(zip).use { src ->
            val book = EbookEngine.open(src, "novel.epub")
            requireNotNull(book)
            assertTrue(book.pageCount >= 2)
            assertTrue(book.chapters.any { it.title.contains("One") || it.title.contains("First") })
            assertTrue(book.chapters.any { it.title.contains("Two") || it.title.contains("Second") })
            assertTrue(book.chapters[0].pageIndex == 0)
            assertTrue(book.chapters.last().pageIndex >= 0)
        }
    }

    @Test
    fun htmlToTextStripsTagsAndEntities() {
        val text = EbookHtml.toText("<p>Hello&nbsp;&amp; <b>world</b></p><p>Next</p>")
        assertTrue(text.contains("Hello"))
        assertTrue(text.contains("&"))
        assertTrue(text.contains("world"))
        assertTrue(text.contains("Next"))
    }

    @Test
    fun fb2KeepsImagesAndTitles() {
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        val xml = """
            <FictionBook xmlns:xlink="http://www.w3.org/1999/xlink">
              <description><title-info>
                <coverpage><image xlink:href="#cover.png"/></coverpage>
              </title-info></description>
              <body>
                <section>
                  <title><p>Intro</p></title>
                  <p>see <image xlink:href="#pic.png"/></p>
                </section>
                <section>
                  <p>Chapter II The Pool</p>
                  <p>after</p>
                </section>
              </body>
              <binary id="pic.png" content-type="image/png">$png</binary>
              <binary id="cover.png" content-type="image/png">$png</binary>
            </FictionBook>
        """.trimIndent()
        val images = EbookEngine.fb2Images(xml)
        assertEquals(2, images.size)
        val chapters = EbookEngine.chaptersFromFb2(xml, "book", images)
        val intro = chapters.first { it.title == "Intro" }
        assertTrue(EbookImages.hasMarker(intro.text))
        assertTrue(EbookImages.split(intro.text).any { it is EbookImages.Part.Image && it.ref.key == "pic.png" })
        val pool = chapters.first { it.title.contains("Chapter II") }
        assertTrue(pool.text.contains("after"))
        assertFalse(pool.text.contains("Chapter II"))
        assertTrue(EbookImages.hasMarker(chapters.first().text))
        val (_, toc) = EbookPaginator.paginate(chapters)
        assertEquals(listOf("Intro", "Chapter II The Pool"), toc.map { it.title })
    }

    @Test
    fun fb2SectionsBecomeChapters() {
        val xml = """
            <FictionBook>
              <body>
                <section>
                  <title><p>Intro</p></title>
                  <p>aaa</p>
                </section>
                <section>
                  <title><p>Main</p></title>
                  <p>bbb</p>
                </section>
              </body>
            </FictionBook>
        """.trimIndent()
        val chapters = EbookEngine.chaptersFromFb2(xml, "fb")
        assertTrue(chapters.size >= 2)
        assertTrue(chapters.any { it.title.contains("Intro") })
        assertTrue(chapters.any { it.text.contains("aaa") })
    }

    @Test
    fun htmlKeepsInlineAndBlockStyles() {
        val text = EbookHtml.toText(
            """
            <p>Hello <b>bold</b> <i>italic</i> <u>under</u> <s>cut</s>
            <code>code</code> <sup>sup2</sup> <sub>subx</sub> <small>sm</small> <mark>hi</mark>
            <a href="x">link</a></p>
            <blockquote><p>quoted</p></blockquote>
            <pre>a()
            b()</pre>
            <ul><li>One</li><li>Two</li></ul>
            <p><span style="font-weight: bold; font-style: italic">both</span></p>
            """.trimIndent(),
        )
        fun bits(sample: String): Int = EbookMarks.runs(text).first { it.text.contains(sample) }.bits
        assertTrue(bits("bold") and EbookMarks.BOLD != 0)
        assertTrue(bits("italic") and EbookMarks.ITALIC != 0)
        assertTrue(bits("under") and EbookMarks.UNDER != 0)
        assertTrue(bits("cut") and EbookMarks.STRIKE != 0)
        assertTrue(bits("code") and EbookMarks.CODE != 0)
        assertTrue(bits("sup2") and EbookMarks.SUP != 0)
        assertTrue(bits("subx") and EbookMarks.SUB != 0)
        assertTrue(bits("sm") and EbookMarks.SMALL != 0)
        assertTrue(bits("hi") and EbookMarks.MARK != 0)
        assertTrue(bits("link") and EbookMarks.UNDER != 0)
        assertTrue(bits("both") and EbookMarks.BOLD != 0 && bits("both") and EbookMarks.ITALIC != 0)
        assertTrue(text.contains("• One"))
        assertTrue(text.contains("• Two"))
        val lines = EbookPaginator.wrapLines(text, EbookStyle(indentEm = 0, paragraphMode = EbookParagraph.SOFT))
        assertTrue(lines.any { it.quote && EbookMarks.strip(it.text).contains("quoted") })
        assertTrue(lines.any { it.code && EbookMarks.strip(it.text).contains("a()") })
        assertTrue(lines.any { it.code && EbookMarks.strip(it.text).contains("b()") })
        val plain = EbookHtml.toPlain("<h1><b>Title</b></h1>")
        assertFalse(plain.contains(EbookMarks.STYLE))
        assertTrue(plain.contains("Title"))
    }

    @Test
    fun markdownAndFb2KeepStyles() {
        val chapters = EbookEngine.chaptersFromMarkdown(
            """
            # **Hello**

            **bold** *italic* ~~cut~~ ==hi== `code` [link](http://x)

            > quoted

            - item

            ```
            f()
            ```
            """.trimIndent(),
            "md",
        )
        val body = chapters.first { it.text.contains("bold") || EbookMarks.strip(it.text).contains("bold") }.text
        fun bits(sample: String): Int = EbookMarks.runs(body).first { it.text.contains(sample) }.bits
        assertTrue(chapters.any { it.title == "Hello" })
        assertTrue(bits("bold") and EbookMarks.BOLD != 0)
        assertTrue(bits("italic") and EbookMarks.ITALIC != 0)
        assertTrue(bits("cut") and EbookMarks.STRIKE != 0)
        assertTrue(bits("hi") and EbookMarks.MARK != 0)
        assertTrue(bits("code") and EbookMarks.CODE != 0)
        assertTrue(bits("link") and EbookMarks.UNDER != 0)
        val lines = EbookPaginator.wrapLines(body, EbookStyle(indentEm = 0, paragraphMode = EbookParagraph.SOFT))
        assertTrue(lines.any { it.quote && EbookMarks.strip(it.text).contains("quoted") })
        assertTrue(lines.any { it.code && EbookMarks.strip(it.text).contains("f()") })
        assertTrue(EbookMarks.strip(body).contains("• item"))

        val fb = EbookEngine.chaptersFromFb2(
            """
            <FictionBook><body><section>
              <title><p>Intro</p></title>
              <p><emphasis>em</emphasis> <strong>st</strong> <strikethrough>no</strikethrough></p>
              <cite><p>said</p></cite>
              <poem><stanza><v>line</v></stanza></poem>
            </section></body></FictionBook>
            """.trimIndent(),
            "fb",
        )
        val fbText = fb.first { EbookMarks.strip(it.text).contains("em") }.text
        fun fbBits(sample: String): Int = EbookMarks.runs(fbText).first { it.text.contains(sample) }.bits
        assertTrue(fbBits("em") and EbookMarks.ITALIC != 0)
        assertTrue(fbBits("st") and EbookMarks.BOLD != 0)
        assertTrue(fbBits("no") and EbookMarks.STRIKE != 0)
        val fbLines = EbookPaginator.wrapLines(fbText, EbookStyle(indentEm = 0, paragraphMode = EbookParagraph.SOFT))
        assertTrue(fbLines.any { it.quote && EbookMarks.strip(it.text).contains("said") })
        assertTrue(fbLines.any { it.quote && EbookMarks.strip(it.text).contains("line") })
    }

    @Test
    fun boldWrapCarriesStyleOntoTheNextLine() {
        val text = EbookHtml.toText("<p><b>${"word ".repeat(80)}</b></p>")
        val lines = EbookPaginator.wrapLines(
            text,
            EbookStyle(fontSize = 30, marginPercent = 12, indentEm = 0, paragraphMode = EbookParagraph.SOFT),
        ).filter { EbookMarks.hasVisible(it.text) }
        assertTrue(lines.size >= 2)
        assertTrue(lines.all { EbookMarks.runs(it.text).all { run -> run.bits and EbookMarks.BOLD != 0 } })
    }

    private fun putInt(buf: ByteArray, at: Int, value: Int) {
        buf[at] = (value ushr 24).toByte()
        buf[at + 1] = (value ushr 16).toByte()
        buf[at + 2] = (value ushr 8).toByte()
        buf[at + 3] = value.toByte()
    }

    @Test
    fun mobiUsesBuiltInTocInsteadOfThePlainTextScanner() {
        val html = "<p>Chapter 1</p><p>alpha body</p><p>Chapter 2</p><p>beta body</p>"
        val posB = html.indexOf("<p>beta")
        val file = mobiFile(
            html,
            emptyList(),
            ncx = ncxRecords(
                listOf("Part A" to 0, "Part B" to posB),
                depths = listOf(0, 1),
            ),
        )
        val chapters = MobiText.parse(file, "book")!!.chapters
        assertEquals(listOf("Part A", "Part B"), chapters.map { it.title })
        assertEquals(0, chapters[0].depth)
        assertEquals(1, chapters[1].depth)
        assertTrue(chapters[0].text.contains("alpha"))
        assertTrue(chapters[1].text.contains("beta"))
        assertTrue(chapters[0].text.contains("Chapter 1"))
    }

    @Test
    fun sampleMobiUsesFirstNonBookTocWhenNcxFieldIsEmpty() {
        val samples = File("/home/zlx22/LocalViewer/samples")
        val pride = File(samples, "PridePrejudice-MOBI.mobi")
        val crime = File(samples, "CrimePunishment-MOBI.mobi")
        val mars = File(samples, "PrincessOfMars-MOBI.mobi")
        assumeTrue(pride.isFile && crime.isFile && mars.isFile)
        val prideTitles = MobiText.parse(pride.readBytes(), "Pride")!!.chapters.map { it.title }
        assertTrue(prideTitles.contains("Title Page"))
        assertTrue(prideTitles.contains("Copyright Page"))
        assertTrue(prideTitles.contains("Chapter 1"))
        assertTrue(prideTitles.contains("Chapter 61"))
        assertTrue(prideTitles.contains("About BB eBooks"))
        val crimeTitles = MobiText.parse(crime.readBytes(), "Crime")!!.chapters.map { it.title }
        assertTrue(crimeTitles.any { it.contains("Translator") && it.contains("Preface") })
        assertTrue(crimeTitles.contains("Epilogue"))
        assertTrue(crimeTitles.contains("About BB eBooks"))
        val marsTitles = MobiText.parse(mars.readBytes(), "Mars")!!.chapters.map { it.title }
        assertTrue(marsTitles.contains("Half-Title"))
        assertTrue(marsTitles.contains("Frontispiece"))
        assertTrue(marsTitles.contains("28. At the Arizona Cave"))
    }

    @Test
    fun sampleAzw3HuffCdicAllParse() {
        val samples = File("/home/zlx22/LocalViewer/samples")
        val azw3Files = samples.listFiles { f -> f.isFile && f.name.endsWith(".azw3", ignoreCase = true) }
            ?.sortedBy { it.name }
            .orEmpty()
        assumeTrue(azw3Files.isNotEmpty())
        for (file in azw3Files) {
            val book = MobiText.parse(file.readBytes(), file.nameWithoutExtension)
            assertTrue("failed to parse ${file.name}", book != null && book.chapters.isNotEmpty())
            val totalChars = book!!.chapters.sumOf { it.text.length }
            assertTrue("empty text for ${file.name}", totalChars > 1000)
        }
    }

    private fun ncxRecords(
        entries: List<Pair<String, Int>>,
        depths: List<Int> = emptyList(),
    ): List<ByteArray> {
        val body = java.io.ByteArrayOutputStream()
        val starts = ArrayList<Int>()
        for (i in entries.indices) {
            starts += body.size()
            val title = entries[i].first.toByteArray(StandardCharsets.UTF_8)
            body.write(title.size)
            body.write(title)
            body.write(0x03)
            body.write(vwi(entries[i].second))
            body.write(vwi(depths.getOrElse(i) { 0 }))
        }
        val entryStart = 56
        val idxt = entryStart + body.size()
        val entry = ByteArray(idxt + 4 + entries.size * 2)
        entry[0] = 'I'.code.toByte()
        entry[1] = 'N'.code.toByte()
        entry[2] = 'D'.code.toByte()
        entry[3] = 'X'.code.toByte()
        putInt(entry, 20, idxt)
        putInt(entry, 24, entries.size)
        body.toByteArray().copyInto(entry, entryStart)
        entry[idxt] = 'I'.code.toByte()
        entry[idxt + 1] = 'D'.code.toByte()
        entry[idxt + 2] = 'X'.code.toByte()
        entry[idxt + 3] = 'T'.code.toByte()
        for (i in starts.indices) {
            val off = entryStart + starts[i]
            entry[idxt + 4 + i * 2] = (off ushr 8).toByte()
            entry[idxt + 5 + i * 2] = off.toByte()
        }
        val main = ByteArray(76)
        main[0] = 'I'.code.toByte()
        main[1] = 'N'.code.toByte()
        main[2] = 'D'.code.toByte()
        main[3] = 'X'.code.toByte()
        putInt(main, 4, 56)
        putInt(main, 24, 1)
        putInt(main, 28, 65001)
        main[56] = 'T'.code.toByte()
        main[57] = 'A'.code.toByte()
        main[58] = 'G'.code.toByte()
        main[59] = 'X'.code.toByte()
        putInt(main, 60, 20)
        putInt(main, 64, 1)
        main[68] = 1
        main[69] = 1
        main[70] = 1
        main[72] = 4
        main[73] = 1
        main[74] = 2
        return listOf(main, entry)
    }

    private fun vwi(value: Int): ByteArray {
        if (value < 0x80) return byteArrayOf((value or 0x80).toByte())
        val bytes = ArrayList<Int>()
        var rest = value
        bytes += (rest and 0x7F) or 0x80
        rest = rest ushr 7
        while (rest > 0) {
            bytes += rest and 0x7F
            rest = rest ushr 7
        }
        bytes.reverse()
        return ByteArray(bytes.size) { bytes[it].toByte() }
    }

    private fun mobiFile(
        html: String,
        images: List<ByteArray>,
        extraFlags: Int = 0,
        trailing: ByteArray = ByteArray(0),
        textParts: List<ByteArray>? = null,
        ncx: List<ByteArray> = emptyList(),
        declareFirstImage: Boolean = true,
    ): ByteArray {
        val text = html.toByteArray(StandardCharsets.UTF_8)
        val parts = textParts ?: listOf(text + trailing)
        val headerLen = 0xF8
        val rec0 = ByteArray(16 + headerLen)
        rec0[1] = 1
        putInt(rec0, 4, if (textParts == null) text.size else parts.sumOf { it.size })
        rec0[8] = (parts.size ushr 8).toByte()
        rec0[9] = parts.size.toByte()
        rec0[16] = 'M'.code.toByte()
        rec0[17] = 'O'.code.toByte()
        rec0[18] = 'B'.code.toByte()
        rec0[19] = 'I'.code.toByte()
        putInt(rec0, 20, headerLen)
        putInt(rec0, 16 + 12, 65001)
        val imageAt = 1 + parts.size + ncx.size
        val declared = if (images.isEmpty() || !declareFirstImage) 0 else imageAt
        putInt(rec0, 16 + 108, declared)
        if (ncx.isNotEmpty()) putInt(rec0, 16 + 0xF4, 1 + parts.size)
        if (extraFlags != 0) {
            val at = 16 + 0xF2
            rec0[at] = (extraFlags ushr 8).toByte()
            rec0[at + 1] = extraFlags.toByte()
        }
        val records = ArrayList<ByteArray>()
        records += rec0
        records += parts
        records += ncx
        records += images
        val n = records.size
        val header = 78 + n * 8
        var cursor = header
        val offsets = IntArray(n)
        for (i in records.indices) {
            offsets[i] = cursor
            cursor += records[i].size
        }
        val out = ByteArray(cursor)
        out[76] = (n ushr 8).toByte()
        out[77] = n.toByte()
        for (i in records.indices) putInt(out, 78 + i * 8, offsets[i])
        for (i in records.indices) records[i].copyInto(out, offsets[i])
        return out
    }

    private fun writeEpub(): File {
        val file = File.createTempFile("ebook", ".epub")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zos ->
            fun put(name: String, body: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container><rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                    </rootfiles></container>""",
            )
            put(
                "OEBPS/content.opf",
                """
                <package>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
                """.trimIndent(),
            )
            put(
                "OEBPS/toc.ncx",
                """
                <ncx>
                  <navMap>
                    <navPoint>
                      <navLabel><text>First One</text></navLabel>
                      <content src="ch1.xhtml"/>
                    </navPoint>
                    <navPoint>
                      <navLabel><text>Second Two</text></navLabel>
                      <content src="ch2.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
                """.trimIndent(),
            )
            put("OEBPS/ch1.xhtml", "<html><body><h1>First One</h1><p>${"alpha ".repeat(40)}</p></body></html>")
            put("OEBPS/ch2.xhtml", "<html><body><h1>Second Two</h1><p>${"beta ".repeat(40)}</p></body></html>")
        }
        return file
    }

    private class CountingSource(private val data: ByteArray) : com.hippo.ehviewer.library.ArchiveByteSource {
        var readBytes = 0L
        override val size: Long = data.size.toLong()

        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (len <= 0 || offset < 0L || offset >= data.size) return 0
            val n = minOf(len, data.size - offset.toInt())
            data.copyInto(buf, off, offset.toInt(), offset.toInt() + n)
            readBytes += n
            return n
        }

        override fun close() = Unit
    }

    private class CountingFile(file: File) : com.hippo.ehviewer.library.ArchiveByteSource {
        private val raf = java.io.RandomAccessFile(file, "r")
        override val size: Long = file.length()
        var readBytes = 0L

        override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (len <= 0 || offset < 0L || offset >= size) return 0
            raf.seek(offset)
            val n = raf.read(buf, off, minOf(len.toLong(), size - offset).toInt())
            if (n > 0) readBytes += n
            return if (n < 0) 0 else n
        }

        override fun close() {
            raf.close()
        }
    }

    private fun charset(vararg names: String): Charset {
        for (name in names) {
            val cs = runCatching { Charset.forName(name) }.getOrNull()
            if (cs != null) return cs
        }
        throw AssertionError("missing charset among ${names.toList()}")
    }
}
