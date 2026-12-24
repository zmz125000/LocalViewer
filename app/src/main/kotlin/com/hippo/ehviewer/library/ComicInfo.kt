package com.hippo.ehviewer.library

import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

@Serializable
data class ComicCandidate(val name: String, val xml: String?, val modified: Long, val size: Long, val hidden: Boolean)

internal fun comicCandidates(children: List<RemoteChild>, parent: String, peeks: Map<String, List<RemoteChild>>): List<ComicCandidate> {
    val candidates = mutableListOf<ComicCandidate>()
    for (child in children) {
        if (child.name.startsWith('.') || isProtectedSystemName(child.name) || isOsMetadataJunkName(child.name)) continue
        if (child.name == ".." || child.name.any { it == '/' || it == '\\' }) return emptyList()
        var hidden = child.hidden
        val xml = when {
            child.name.endsWith(".cbz", true) -> null
            child.isDirectory -> {
                val peek = peeks["$parent/${child.name}"]
                if (peek == null) {
                    "ComicInfo.xml"
                } else {
                    hidden = peekIndicatesHiddenDir(child.name, peek, child.hidden)
                    if (peek.none { !it.isDirectory && isImageFileName(it.name) }) return emptyList()
                    peek.firstOrNull { !it.isDirectory && it.name.equals("ComicInfo.xml", true) }?.name ?: return emptyList()
                }
            }
            isImageFileName(child.name) || child.name.endsWith(".xml", true) -> continue
            else -> return emptyList()
        }
        candidates += ComicCandidate(child.name, xml, child.lastModifiedMs, child.size, hidden)
    }
    return candidates
}

internal const val MAX_COMIC_INFO = 512 * 1024
internal data class ComicInfo(val series: String, val number: String, val title: String, val writer: String = "")

internal fun parseComicInfo(bytes: ByteArray): ComicInfo? {
    if (bytes.size !in 1..MAX_COMIC_INFO) return null
    // Reject DTDs before parsing, including UTF-16/32 encodings.
    if (bytes.toString(Charsets.ISO_8859_1).replace("\u0000", "").contains("<!DOCTYPE", true)) return null
    val fields = mutableMapOf<String, String>()
    val text = StringBuilder()
    var depth = 0
    val handler = object : DefaultHandler() {
        override fun resolveEntity(publicId: String?, systemId: String?) = throw SAXException("External entity")
        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (++depth == 1 && !localName.equals("ComicInfo", true)) throw SAXException("Unexpected root")
            if (depth > 32) throw SAXException("Too deeply nested")
            text.clear()
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (depth == 2 && text.length < 512) text.append(ch, start, minOf(length, 512 - text.length))
        }
        override fun endElement(uri: String, localName: String, qName: String) {
            if (depth-- == 2) fields[localName.lowercase()] = text.trim().toString()
        }
    }
    return try {
        SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().parse(ByteArrayInputStream(bytes), handler)
        ComicInfo(fields["series"].orEmpty(), fields["number"].orEmpty(), fields["title"].orEmpty(), fields["writer"].orEmpty())
    } catch (_: Exception) {
        null
    }
}

internal fun ArchiveByteSource.cbzComicInfo(): ByteArray? {
    val zip = ZipCentralDirectory.open(this) ?: return null
    val entry = zip.entries.firstOrNull { it.name.substringAfterLast('/').equals("ComicInfo.xml", true) } ?: return null
    return zip.extract(entry, MAX_COMIC_INFO.toLong())
}
