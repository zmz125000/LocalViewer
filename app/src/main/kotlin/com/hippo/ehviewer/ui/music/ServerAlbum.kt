package com.hippo.ehviewer.ui.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.IndexedMusic
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.webdav.CatalogItem
import com.hippo.ehviewer.webdav.RemoteCatalog
import com.hippo.ehviewer.webdav.ServerMusicView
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

internal fun serverTracks(sourceId: Long, dir: String, cover: BrowseCover?, items: List<CatalogItem>): List<MusicTrack> {
    val key = MusicFolderKey("webdav", sourceId, dir)
    return items.mapNotNull { item ->
        val tags = item.caption?.musicTags() ?: return@mapNotNull null
        val path = WebDavGateway.joinRelative(dir, item.address)
        MusicTrack(
            item.name,
            BrowseCover.WebDav(sourceId, path),
            item.size,
            item.modified,
            item.musicArtworkPath?.let { BrowseCover.WebDav(sourceId, it) }
                ?: cover ?: item.poster?.let { BrowseCover.WebDav(sourceId, HistoryThumbKey.plexPosterPath(path)) },
            folderKey = key,
            indexedTags = tags,
            serverRelations = item.caption.relations,
        )
    }
}

internal fun serverAlbumTracks(sourceId: Long, dir: String, cover: BrowseCover?, items: List<CatalogItem>): List<MusicTrack> = serverTracks(sourceId, dir, cover, items).sortedWith(
    compareBy<MusicTrack>({ it.indexedTags?.disc ?: 1 }, { it.indexedTags?.number ?: Int.MAX_VALUE })
        .thenComparator { a, b -> naturalCompare(a.name, b.name) },
)

internal suspend fun cacheServerAlbum(source: WebDavSourceEntity, dir: String, items: List<CatalogItem>) {
    val rows = serverAlbumTracks(source.id, dir, null, items).associate {
        (it.source as BrowseCover.WebDav).remoteRelativeFile.substringAfterLast('/') to IndexedMusic(it.size, it.modified, requireNotNull(it.indexedTags), serverRelations = it.serverRelations)
    }
    NetworkFolderIndexCache.serverAlbum(MusicFolderKey("webdav", source.id, dir), WebDavGateway.sourceConfigKey(source), rows)
}

private val albumLoads = Semaphore(3)

private suspend fun cachedServerAlbumTracks(source: WebDavSourceEntity, dir: String, cover: BrowseCover?): List<MusicTrack> {
    val key = MusicFolderKey("webdav", source.id, dir)
    return NetworkFolderIndexCache.serverAlbum(key, WebDavGateway.sourceConfigKey(source)).orEmpty().map { (name, row) ->
        val path = WebDavGateway.joinRelative(dir, name)
        MusicTrack(name.serverLabel(), BrowseCover.WebDav(source.id, path), row.size, row.modified, cover, folderKey = key, indexedTags = row.tags, serverRelations = row.serverRelations)
    }
}

internal suspend fun loadServerAlbum(source: WebDavSourceEntity, dir: String, cover: BrowseCover?): List<MusicTrack> = withIOContext {
    try {
        val items = remoteCatalog.list(source, WebDavPasswordStore.get(source.id), dir, false)
        serverAlbumTracks(source.id, dir, cover, items)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        cachedServerAlbumTracks(source, dir, cover).ifEmpty { throw e }
    }
}

// Resolve a missing track count for visible albums.
@Composable
internal fun rememberServerAlbum(source: WebDavSourceEntity?, dir: String, cover: BrowseCover?, refresh: Int): List<MusicTrack> {
    var tracks by remember(source, dir, cover, refresh) { mutableStateOf(emptyList<MusicTrack>()) }
    LaunchedEffect(source, dir, cover, refresh) {
        if (source == null) return@LaunchedEffect
        try {
            tracks = withIOContext { cachedServerAlbumTracks(source, dir, cover) }
            tracks = albumLoads.withPermit { loadServerAlbum(source, dir, cover) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Folder navigation handles retries and reports listing errors.
        }
    }
    return tracks
}

internal data class ServerArtistCounts(val albums: Int? = null, val tracks: Int? = null)

@Composable
internal fun rememberServerArtistCounts(
    source: WebDavSourceEntity?,
    dir: String,
    caption: CatalogCaption?,
    enabled: Boolean,
    refresh: Int,
): ServerArtistCounts {
    val initial = ServerArtistCounts(caption?.albumCount, caption?.trackCount)
    val counts by produceState(initial, source, dir, initial, enabled, refresh) {
        value = initial
        if (source == null || !enabled || (initial.albums != null && initial.tracks != null)) return@produceState
        try {
            val items = albumLoads.withPermit {
                withIOContext { remoteCatalog.list(source, WebDavPasswordStore.get(source.id), dir, false) }
            }
            val albums = items.filter { it.musicAlbum }
            val directTracks = items.count { it.caption?.music != null }
            value = ServerArtistCounts(
                initial.albums ?: albums.size,
                initial.tracks ?: albums.takeIf { rows -> rows.all { it.trackCount != null } }
                    ?.sumOf { it.trackCount ?: 0 }?.plus(directTracks),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep counts supplied by the artist listing.
        }
    }
    return counts
}

internal suspend fun serverArtistQueue(source: WebDavSourceEntity, dir: String): List<MusicTrack> {
    val password = WebDavPasswordStore.get(source.id)
    val entries = remoteCatalog.list(source, password, dir, false)
    return serverAlbumTracks(source.id, dir, null, entries) + entries.filter { it.musicAlbum }.flatMap { album ->
        val path = WebDavGateway.joinRelative(dir, album.address)
        serverAlbumTracks(source.id, path, null, remoteCatalog.list(source, password, path, false))
    }
}

internal suspend fun serverPlaylistQueue(
    source: WebDavSourceEntity,
    paths: List<String>,
    catalog: RemoteCatalog = remoteCatalog,
    password: String = WebDavPasswordStore.get(source.id),
): List<MusicTrack> = paths.flatMap { path ->
    serverTracks(source.id, path, null, catalog.list(source, password, path, false))
}

internal suspend fun serverGenreQueue(
    source: WebDavSourceEntity,
    library: String,
    paths: List<String>,
    catalog: RemoteCatalog = remoteCatalog,
    password: String = WebDavPasswordStore.get(source.id),
): List<MusicTrack> {
    val albums = paths.flatMap { path -> catalog.list(source, password, path, false) }
        .filter { it.musicAlbum }
        .distinctBy { it.location?.identity ?: it.address }
        .map { WebDavGateway.joinRelative(ServerMusicView.Albums.path(library).joinToString("/"), it.address) }
    return serverMusicQueue(source, library, albums, byAlbum = true, catalog, password)
}

// A library-wide track feed avoids fetching every album separately. Artist and
// album headers use the same grouping, with the displayed album order when available.
internal suspend fun serverMusicQueue(
    source: WebDavSourceEntity,
    library: String,
    albums: List<String>?,
    byAlbum: Boolean,
    catalog: RemoteCatalog = remoteCatalog,
    password: String = WebDavPasswordStore.get(source.id),
): List<MusicTrack> {
    val dir = ServerMusicView.Tracks.path(library).joinToString("/")
    val items = catalog.list(source, password, dir, false)
    if (!byAlbum) return serverTracks(source.id, dir, null, items)
    if (albums != null) {
        val grouped = items.groupBy { it.location?.album.orEmpty() }
        return albums.flatMap { path ->
            val id = ServerLocation.parse(path)?.id
            val songs = id?.let { grouped[it] }
            if (songs != null) {
                serverAlbumTracks(source.id, dir, null, songs)
            } else {
                serverAlbumTracks(source.id, path, null, catalog.list(source, password, path, false))
            }
        }
    }
    return items.groupBy { it.location?.album?.ifEmpty { null } ?: it.caption?.music?.let { tags -> tags.albumArtist to tags.album } }
        .values.flatMap { serverAlbumTracks(source.id, dir, null, it) }
}
