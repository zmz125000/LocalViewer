package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.PlexKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl

internal data class SeriesCollection(val name: String, val shows: List<SeriesLink>)
internal data class SeriesLink(val parent: String, val entry: BrowseEntryRemote.Directory) {
    val path get() = WebDavGateway.joinRelative(parent, entry.relativeName)
}

internal class SeriesCollections(
    private val fetch: suspend (WebDavSourceEntity, String, HttpUrl) -> Map<String, CatalogItem>,
) {
    private data class Members(val name: String, val ids: Set<String>)

    // Jellyfin and Emby expose BoxSet -> items. Share the reverse lookup across
    // series and retain completed boxes if the user navigates away mid-scan.
    private class Index {
        val lock = Mutex()
        var boxes: List<CatalogItem>? = null
        val members = mutableMapOf<String, Members>()
    }

    private val indexes = linkedMapOf<String, Index>()

    fun invalidate(source: WebDavSourceEntity) {
        synchronized(indexes) { indexes.keys.removeAll { it.removePrefix(NetworkFolderIndexCache.SERVER_CONFIG_PREFIX).startsWith("${source.id}|") } }
    }

    private suspend fun boxSets(source: WebDavSourceEntity, password: String, showId: String): List<Members> {
        val index = synchronized(indexes) {
            indexes.getOrPut(WebDavGateway.sourceConfigKey(source)) { Index() }.also {
                if (indexes.size > 4) indexes.remove(indexes.keys.first())
            }
        }
        return index.lock.withLock {
            val emby = source.baseUrl.mediaServer == MediaServer.Emby
            val boxes = index.boxes ?: run {
                val url = source.finRoot.newBuilder().addPathSegments("Users/${source.finUser}/Items")
                    .addQueryParameter("Recursive", "true").addQueryParameter("IncludeItemTypes", "BoxSet")
                    .apply { if (emby) addQueryParameter("ListItemIds", showId) }.build()
                fetch(source, password, url).values.filter { it.boxSet }.also { if (!emby) index.boxes = it }
            }
            boxes.map { box ->
                index.members.getOrPut(box.plexKey) {
                    val url = box.url.newBuilder().addQueryParameter("IncludeItemTypes", "Series").build()
                    val shows = fetch(source, password, url).values.filter { it.plexKind == PlexKind.Show }
                    Members(box.name, shows.mapTo(mutableSetOf()) { it.plexKey })
                }
            }
        }
    }

    suspend fun related(
        source: WebDavSourceEntity,
        password: String,
        current: CatalogItem,
        siblings: Collection<CatalogItem>,
        section: HttpUrl?,
        parent: String,
        otherLibraries: suspend (Set<String>) -> Map<String, SeriesLink>,
    ): List<SeriesCollection> {
        // Use actual sibling names (including duplicate-title suffixes) so history,
        // progress, hidden items and posters all retain their original paths.
        val shows = siblings.filter { it.plexKind == PlexKind.Show && it.plexKey != current.plexKey && it.plexKey.isNotEmpty() }
            .distinctBy { it.plexKey }
        if (!source.isFin && shows.isEmpty()) return emptyList()
        val groups = if (source.isFin) {
            boxSets(source, password, current.plexKey).filter { current.plexKey in it.ids }
        } else {
            val id = current.plexKey.toLongOrNull() ?: return emptyList()
            val tags = current.collectionTags.ifEmpty {
                val url = plexCatalogOrigin.resolve("library/metadata/$id")!!
                fetch(source, password, url).values.firstOrNull { it.plexKey == current.plexKey }?.collectionTags.orEmpty()
            }
            tags.map { (name, tagId) ->
                val matches = shows.filter { name in it.collectionTags }
                val members = if (matches.isEmpty() && section != null && tagId.toLongOrNull() != null) {
                    val url = section.newBuilder().addQueryParameter("type", "2").addQueryParameter("collection", tagId).build()
                    fetch(source, password, url).values.filter { it.plexKind == PlexKind.Show }
                } else {
                    matches
                }
                Members(name, members.mapTo(mutableSetOf()) { it.plexKey })
            }
        }
        val links = shows.associate { it.plexKey to SeriesLink(parent, it.entry() as BrowseEntryRemote.Directory) }.toMutableMap()
        if (source.isFin) {
            val missing = groups.flatMapTo(mutableSetOf()) { it.ids } - links.keys - current.plexKey
            if (missing.isNotEmpty()) links.putAll(otherLibraries(missing))
        }
        return groups.mapNotNull { group ->
            val entries = group.ids.mapNotNull(links::get)
            if (entries.isEmpty()) null else SeriesCollection(group.name, entries)
        }
    }
}
