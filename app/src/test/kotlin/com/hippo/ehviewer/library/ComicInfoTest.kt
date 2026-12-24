package com.hippo.ehviewer.library

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicInfoTest {
    @Test
    fun readsCompressedMetadataFromNestedCbzEntry() {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use {
            it.putNextEntry(ZipEntry("issue/ComicInfo.xml"))
            it.write("<ComicInfo><Series>Series</Series></ComicInfo>".toByteArray())
        }
        val data = output.toByteArray()
        val source = object : ArchiveByteSource {
            override val size = data.size.toLong()
            override fun close() = Unit
            override fun readAt(offset: Long, buf: ByteArray, off: Int, len: Int): Int {
                val count = minOf(len, data.size - offset.toInt())
                data.copyInto(buf, off, offset.toInt(), offset.toInt() + count)
                return count
            }
        }
        assertEquals("Series", parseComicInfo(requireNotNull(source.cbzComicInfo()))?.series)
    }

    @Test
    fun readsSeriesNumberAndTitle() {
        val data = """<ComicInfo><Series>A &amp; B</Series><Number>10.5</Number><Title>卷一</Title><Pages><Page Image="0"/></Pages></ComicInfo>"""
        assertEquals(ComicInfo("A & B", "10.5", "卷一"), parseComicInfo(data.toByteArray()))
    }

    @Test
    fun rejectsMalformedUnrelatedAndExternalXml() {
        assertNull(parseComicInfo("<ComicInfo>".toByteArray()))
        assertNull(parseComicInfo("<data/>".toByteArray()))
        assertNull(parseComicInfo("<!DOCTYPE ComicInfo SYSTEM 'file:///missing'><ComicInfo/>".toByteArray()))
        assertNull(parseComicInfo(ByteArray(MAX_COMIC_INFO + 1)))
    }

    @Test
    fun preservesMixedChapterCandidatesAcrossPromotion() {
        val rows = classifyRemoteListingWithPeeks(
            "root",
            listOf(RemoteChild("Series", true)),
            mapOf("Series" to listOf(RemoteChild("Ch1", true), RemoteChild("Ch2.cbz", false))),
            mapOf("Series/Ch1" to listOf(RemoteChild("a.jpg", false), RemoteChild("comicinfo.XML", false))),
        )
        val folder = rows.filterIsInstance<BrowseEntryRemote.Directory>().single()
        assertEquals(listOf("comicinfo.XML", null), folder.comicCandidates.map { it.xml })
        assertTrue(comicCandidates(listOf(RemoteChild("Ch1", true)), "Series", mapOf("Series/Ch1" to listOf(RemoteChild("a.jpg", false)))).isEmpty())
    }
}
