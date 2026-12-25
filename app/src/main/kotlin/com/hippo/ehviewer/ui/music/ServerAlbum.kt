package com.hippo.ehviewer.ui.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.IndexedMusic
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.CatalogItem
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.remoteCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal fun CatalogCaption.musicTags() = music?.let {
    MusicTags(
        title = title,
        artist = it.artist,
        album = it.album,
        albumArtist = it.albumArtist,
        number = it.number,
        disc = it.disc,
        year = it.year,
        durationMs = it.durationMs,
    )
}

internal fun serverAlbumTracks(sourceId: Long, dir: String, cover: BrowseCover?, items: List<CatalogItem>): List<MusicTrack> {
    val key = MusicFolderKey("webdav", sourceId, dir)
    return items.mapNotNull { item ->
        val tags = item.caption?.musicTags() ?: return@mapNotNull null
        val path = WebDavGateway.joinRelative(dir, item.address)
        MusicTrack(
            item.name,
            BrowseCover.WebDav(sourceId, path),
            item.size,
            item.modified,
            cover ?: item.poster?.let { BrowseCover.WebDav(sourceId, HistoryThumbKey.plexPosterPath(path)) },
            folderKey = key,
            indexedTags = tags,
        )
    }.sortedWith(
        compareBy<MusicTrack>({ it.indexedTags?.disc ?: 1 }, { it.indexedTags?.number ?: Int.MAX_VALUE })
            .thenComparator { a, b -> naturalCompare(a.name, b.name) },
    )
}

internal suspend fun cacheServerAlbum(source: WebDavSourceEntity, dir: String, items: List<CatalogItem>) {
    val rows = serverAlbumTracks(source.id, dir, null, items).associate {
        (it.source as BrowseCover.WebDav).remoteRelativeFile.substringAfterLast('/') to IndexedMusic(it.size, it.modified, requireNotNull(it.indexedTags))
    }
    NetworkFolderIndexCache.serverAlbum(MusicFolderKey("webdav", source.id, dir), WebDavGateway.sourceConfigKey(source), rows)
}

private val albumLoads = Semaphore(3)

// Only resolve visible albums. A failed or empty listing keeps the navigable folder.
@Composable
internal fun rememberServerAlbum(source: WebDavSourceEntity?, dir: String, cover: BrowseCover?, refresh: Int): List<MusicTrack> {
    var tracks by remember(source, dir, cover, refresh) { mutableStateOf(emptyList<MusicTrack>()) }
    LaunchedEffect(source, dir, cover, refresh) {
        if (source == null) return@LaunchedEffect
        try {
            tracks = withIOContext {
                val key = MusicFolderKey("webdav", source.id, dir)
                NetworkFolderIndexCache.serverAlbum(key, WebDavGateway.sourceConfigKey(source)).orEmpty().map { (name, row) ->
                    val path = WebDavGateway.joinRelative(dir, name)
                    MusicTrack(name.serverLabel(), BrowseCover.WebDav(source.id, path), row.size, row.modified, cover, folderKey = key, indexedTags = row.tags)
                }
            }
            tracks = albumLoads.withPermit {
                withIOContext {
                    val items = remoteCatalog.list(source, WebDavPasswordStore.get(source.id), dir, false)
                    serverAlbumTracks(source.id, dir, cover, items)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Folder navigation handles retries and reports listing errors.
        }
    }
    return tracks
}
