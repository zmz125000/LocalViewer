package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.CatalogCaption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import org.w3c.dom.Element

// A local URL fragment keeps the source type in existing backups. Never sent to the server.
internal const val OPDS_MARKER = "#opds"
internal val WebDavSourceEntity.isOpds get() = baseUrl.endsWith(OPDS_MARKER)
internal val WebDavSourceEntity.opdsBaseUrl get() = normalizeOpdsScheme(baseUrl.substringBefore('#'))
internal const val OPDS_PAGE_PLACEHOLDER = "LVOPDSPAGENUMBER"
private const val PSE = "http://vaemendis.net/opds-pse/stream"
internal const val OPDS_COVER = ".opds-cover.jpg"
private const val OPDS_IMAGE = "http://opds-spec.org/image"
private const val ACQUIRE = "http://opds-spec.org/acquisition"

private data class Link(val href: String, val rel: String, val type: String, val count: Int = 0)

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

internal fun parseOpds(base: HttpUrl, bytes: ByteArray): Map<String, CatalogItem> {
    val items = linkedMapOf<String, CatalogItem>()
    fun add(title: String, links: List<Link>, details: String = "", images: List<Link> = emptyList()) {
        val options = links.mapNotNull { link ->
            val streaming = link.rel == PSE && link.count in 1..100000 && "{pageNumber}" in link.href
            val href = link.href.replace("{pageNumber}", OPDS_PAGE_PLACEHOLDER).replace("{maxWidth}", "8192")
            val url = base.resolveOpdsLink(href) ?: return@mapNotNull null
            val type = link.type.substringBefore(';').trim().lowercase()
            val ext = when (type) {
                "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
                "application/vnd.comicbook-rar", "application/x-cbr" -> "cbr"
                "application/epub+zip" -> "epub"
                "application/pdf" -> "pdf"
                "application/zip" -> "zip"
                "text/plain" -> "txt"
                else -> url.pathSegments.last().substringAfterLast('.', "").lowercase()
            }
            val label = title.replace(Regex("""[\\/\p{Cc}]"""), " ").trim().trim('.').trim().take(180).ifEmpty { "OPDS" }
            when {
                streaming -> CatalogItem(label, url, true, link.count, type.substringAfter('/').takeIf { it in setOf("png", "webp", "avif") } ?: "jpg")
                (link.rel == ACQUIRE || link.rel == "$ACQUIRE/open-access") && ext in setOf("cbz", "cbr", "zip", "pdf", "epub", "txt") ->
                    CatalogItem(if (label.endsWith(".$ext", true)) label.dropLast(ext.length) + ext else "$label.$ext", url, false)
                link.rel == "next" || (link.rel in listOf("", "subsection", "alternate", "collection") && type in listOf("application/atom+xml", "application/opds+json", "")) -> CatalogItem(label, url, true)
                else -> null
            }
        }
        val item = options.firstOrNull { it.count > 0 } ?: options.firstOrNull { !it.folder } ?: options.firstOrNull() ?: return
        var name = item.name
        var i = 1
        while (name in items) {
            i++
            name = if (item.folder) "${item.name} ($i)" else "${item.name.substringBeforeLast('.')} ($i).${item.name.substringAfterLast('.')}"
        }
        val poster = links.asSequence()
            .filter { it.rel == "$OPDS_IMAGE/thumbnail" || it.rel == "http://opds-spec.org/thumbnail" }
            .firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
            ?: images.firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
            ?: links.asSequence().filter { it.rel == OPDS_IMAGE }.firstNotNullOfOrNull { base.resolveOpdsLink(it.href) }
        items[name] = item.copy(
            name = name,
            fileName = name,
            poster = poster,
            caption = if (details.isBlank() && poster == null) null else CatalogCaption(title.trim(), details, poster = poster != null),
        )
    }
    val text = bytes.decodeToString().removePrefix("\uFEFF").trimStart()
    if (text.startsWith("{")) {
        val root = Json.parseToJsonElement(text) as JsonObject
        fun JsonObject.link(default: String = "") = Link(text("href"), text("rel").ifEmpty { default }, text("type"))
        require(root.keys.any { it in listOf("navigation", "publications", "groups", "metadata") })
        for (group in listOf(root) + root.rows("groups")) {
            for (nav in group.rows("navigation")) add(nav.text("title"), listOf(nav.link("subsection")))
            for (book in group.rows("publications")) {
                val meta = book["metadata"] as? JsonObject ?: continue
                val authors = when (val author = meta["author"]) {
                    is JsonObject -> author.text("name")
                    is JsonArray -> author.joinToString(", ") { (it as? JsonObject)?.text("name") ?: (it as? JsonPrimitive)?.content.orEmpty() }
                    else -> meta.text("author")
                }
                val series = (meta["belongsTo"] as? JsonObject)?.get("series")
                val groupInfo = (series as? JsonObject) ?: (series as? JsonArray)?.firstOrNull() as? JsonObject
                val details = listOfNotNull(authors, groupInfo?.text("name"), groupInfo?.text("position")?.takeIf { it.isNotBlank() }?.let { "#$it" }).filter { it.isNotBlank() }.joinToString(" · ")
                add(meta.text("title"), book.rows("links").map { it.link() }, details, book.rows("images").map { it.link() })
            }
        }
        root.rows("links").filter { it.text("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    } else {
        val root = catalogXml(text)
        require(root.localName == "feed" || root.localName == "entry")
        fun Element.link() = Link(getAttribute("href"), getAttribute("rel"), getAttribute("type"), getAttributeNS("http://vaemendis.net/opds-pse/ns", "count").toIntOrNull() ?: 0)
        val books = if (root.localName == "entry") sequenceOf(root) else root.children("entry")
        for (book in books) {
            val authors = book.children("author").mapNotNull { it.children("name").firstOrNull()?.textContent?.trim() }.joinToString(", ")
            val series = book.children("series").firstOrNull()?.textContent ?: book.children("Series").firstOrNull()?.textContent
            val number = book.children("number").firstOrNull()?.textContent ?: book.children("Number").firstOrNull()?.textContent
            val details = listOfNotNull(authors, series, number?.let { "#$it" }).filter { it.isNotBlank() }.joinToString(" · ")
            add(book.children("title").firstOrNull()?.textContent.orEmpty(), book.children("link").map { it.link() }.toList(), details)
        }
        root.children("link").filter { it.getAttribute("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    }
    return items
}
