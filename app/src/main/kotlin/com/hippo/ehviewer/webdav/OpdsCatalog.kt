package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.DirPresence
import com.hippo.ehviewer.library.RemoteChild
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.w3c.dom.Element

// A local URL fragment keeps the source type in existing backups. Never sent to the server.
internal const val OPDS_MARKER = "#opds"
internal val WebDavSourceEntity.isOpds get() = baseUrl.endsWith(OPDS_MARKER)
private const val PAGE = "LVOPDSPAGENUMBER"
private const val PSE = "http://vaemendis.net/opds-pse/stream"
private const val ACQUIRE = "http://opds-spec.org/acquisition"

internal data class OpdsItem(val name: String, val url: HttpUrl, val folder: Boolean, val count: Int = 0, val extension: String = "jpg") {
    fun pages() = List(count) { "${(it + 1).toString().padStart(6, '0')}.$extension" }
    fun page(name: String): String {
        val index = name.substringBefore('.').toIntOrNull() ?: throw IOException("Invalid page")
        require(index in 1..count)
        return url.toString().replace(PAGE, (index - 1).toString())
    }

    fun entry(): BrowseEntryRemote = when {
        count > 0 -> BrowseEntryRemote.FolderGallery(name, name, count, coverFileName = "000001.$extension", imageFileNames = emptyList())
        folder -> BrowseEntryRemote.Directory(name, hasVideo = false, hasGallery = true, hasDocument = true, presence = DirPresence.Navigable)
        name.endsWith(".cbz") || name.endsWith(".cbr") || name.endsWith(".zip") -> BrowseEntryRemote.ArchiveGallery(name, name)
        else -> BrowseEntryRemote.RegularFile(name)
    }
}

private data class Link(val href: String, val rel: String, val type: String, val count: Int = 0)

private fun Element.children(tag: String) = sequence {
    var node = firstChild
    while (node != null) {
        if (node is Element && node.localName == tag) yield(node)
        node = node.nextSibling
    }
}

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
private fun JsonObject.rows(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

internal fun parseOpds(base: HttpUrl, bytes: ByteArray): Map<String, OpdsItem> {
    val items = linkedMapOf<String, OpdsItem>()
    fun add(title: String, links: List<Link>) {
        val options = links.mapNotNull { link ->
            val streaming = link.rel == PSE && link.count in 1..100000 && "{pageNumber}" in link.href
            val href = link.href.replace("{pageNumber}", PAGE).replace("{maxWidth}", "8192")
            if (href.isBlank()) return@mapNotNull null
            val url = base.resolve(href) ?: return@mapNotNull null
            // Only use source credentials on the configured origin.
            if (url.host != base.host || url.port != base.port || url.scheme != base.scheme || url.username.isNotEmpty() || url.password.isNotEmpty()) return@mapNotNull null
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
                streaming -> OpdsItem(label, url, true, link.count, type.substringAfter('/').takeIf { it in setOf("png", "webp", "avif") } ?: "jpg")
                (link.rel == ACQUIRE || link.rel == "$ACQUIRE/open-access") && ext in setOf("cbz", "cbr", "zip", "pdf", "epub", "txt") ->
                    OpdsItem(if (label.endsWith(".$ext", true)) label.dropLast(ext.length) + ext else "$label.$ext", url, false)
                link.rel == "next" || (link.rel in listOf("", "subsection", "alternate", "collection") && type in listOf("application/atom+xml", "application/opds+json", "")) -> OpdsItem(label, url, true)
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
        items[name] = item.copy(name = name)
    }
    val text = bytes.decodeToString().removePrefix("\uFEFF").trimStart()
    if (text.startsWith("{")) {
        val root = Json.parseToJsonElement(text) as JsonObject
        fun JsonObject.link(default: String = "") = Link(text("href"), text("rel").ifEmpty { default }, text("type"))
        require(root.keys.any { it in listOf("navigation", "publications", "groups", "metadata") })
        for (group in listOf(root) + root.rows("groups")) {
            for (nav in group.rows("navigation")) add(nav.text("title"), listOf(nav.link("subsection")))
            for (book in group.rows("publications")) add((book["metadata"] as? JsonObject)?.text("title").orEmpty(), book.rows("links").map { it.link() })
        }
        root.rows("links").filter { it.text("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    } else {
        require(!text.replace("\u0000", "").contains("<!DOCTYPE", true))
        val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw IOException("External entity") }
        val root = builder.parse(org.xml.sax.InputSource(text.reader())).documentElement
        require(root.localName == "feed" || root.localName == "entry")
        fun Element.link() = Link(getAttribute("href"), getAttribute("rel"), getAttribute("type"), getAttributeNS("http://vaemendis.net/opds-pse/ns", "count").toIntOrNull() ?: 0)
        val books = if (root.localName == "entry") sequenceOf(root) else root.children("entry")
        for (book in books) add(book.children("title").firstOrNull()?.textContent.orEmpty(), book.children("link").map { it.link() }.toList())
        root.children("link").filter { it.getAttribute("rel") == "next" }.forEach { add("Next →", listOf(it.link())) }
    }
    return items
}

internal val opdsCatalog = OpdsCatalog { source, password, url -> WebDavClient.fetchOpds(source, password, url) }

internal class OpdsCatalog(private val fetch: suspend (WebDavSourceEntity, String, HttpUrl) -> Map<String, OpdsItem>) {
    private val locks = Array(16) { Mutex() }
    private val cache = LinkedHashMap<Pair<String, String>, Map<String, OpdsItem>>(32, 0.75f, true)

    fun invalidate(source: WebDavSourceEntity) {
        synchronized(cache) { cache.keys.removeAll { it.first.startsWith("${source.id}|") } }
    }

    private suspend fun feed(source: WebDavSourceEntity, password: String, dir: String, refresh: Boolean = false): Map<String, OpdsItem> {
        require(dir.count { it == '/' } < 100)
        val key = WebDavGateway.sourceConfigKey(source) to dir
        if (!refresh) synchronized(cache) { cache[key] }?.let { return it }
        val url = if (dir.isEmpty()) {
            source.baseUrl.removeSuffix(OPDS_MARKER).toHttpUrl()
        } else {
            val parent = item(source, password, dir)
            require(parent.folder && parent.count == 0)
            parent.url
        }
        return locks[key.hashCode() and 15].withLock {
            if (!refresh) synchronized(cache) { cache[key] }?.let { return it }
            val result = fetch(source, password, url)
            synchronized(cache) {
                cache[key] = result
                if (cache.size > 48) cache.remove(cache.keys.first())
            }
            result
        }
    }

    private suspend fun item(source: WebDavSourceEntity, password: String, path: String): OpdsItem = feed(source, password, path.substringBeforeLast('/', ""))[path.substringAfterLast('/')] ?: throw IOException("Missing OPDS entry")

    suspend fun readUrl(source: WebDavSourceEntity, password: String, path: String): String {
        val dir = path.substringBeforeLast('/', "")
        if (dir.isNotEmpty()) {
            val parent = item(source, password, dir)
            if (parent.count > 0) return parent.page(path.substringAfterLast('/'))
        }
        val file = item(source, password, path)
        require(!file.folder)
        return file.url.toString()
    }

    suspend fun list(source: WebDavSourceEntity, password: String, dir: String, refresh: Boolean): List<OpdsItem> {
        if (dir.isNotEmpty()) {
            val parent = item(source, password, dir)
            if (parent.count > 0) return parent.pages().map { OpdsItem(it, parent.url, false) }
        }
        return feed(source, password, dir, refresh).values.toList()
    }

    suspend fun pages(source: WebDavSourceEntity, password: String, dir: String) = item(source, password, dir).pages()

    suspend fun children(source: WebDavSourceEntity, password: String, dir: String) = list(source, password, dir, false).map { RemoteChild(it.name, it.folder, readOnly = true) }
}
