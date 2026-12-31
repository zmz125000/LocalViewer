package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import com.hippo.ehviewer.ui.player.progressGid
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun allowMediaSync(optIn: Boolean, history: Boolean, videoHistory: Boolean) = optIn && history && videoHistory

internal val mediaSyncEnabled get() = allowMediaSync(Settings.syncPlexMediaHistory.value, Settings.saveHistory.value, Settings.saveVideoHistory.value)

internal val musicSyncEnabled get() = allowMediaSync(Settings.syncPlexMusicHistory.value, Settings.saveHistory.value, Settings.saveFileHistory.value)

internal data class ServerAlbumProgress(val info: GalleryInfo, val playedAt: Long, val trackKey: String?, val position: Long)

internal fun albumProgress(sourceId: Long, dir: String, track: CatalogItem, title: String, playedAt: Long): ServerAlbumProgress? {
    val location = track.location?.takeIf { it.album.isNotEmpty() } ?: return null
    val path = WebDavGateway.joinRelative(dir, track.address)
    val info = LocalHistory.musicAlbumInfo(LocalHistoryTarget.WebDavFile(sourceId, path), title, "album:$title")
    if (track.poster != null) info.thumbKey = HistoryThumbKey.webdav(sourceId, track.musicArtworkPath ?: HistoryThumbKey.plexPosterPath(path))
    return ServerAlbumProgress(info, playedAt, location.identity, track.plexMetadata?.viewOffsetMs ?: 0L)
}

internal fun listingVideo(dir: String, item: CatalogItem): BrowseEntryRemote.VideoFile? {
    val video = item.entry() as? BrowseEntryRemote.VideoFile ?: return null
    val parents = remoteCatalog.videoParentSegments(video)
    val parent = ServerLocation.parse(dir)
    val matched = parents.indexOfLast { ServerLocation.parse(it) == parent }
    val missing = parents.drop(matched + 1)
    return video.copy(fileName = (listOf(dir) + missing + video.fileName).joinToString("/"))
}

// Only consume freshly fetched rows. Replaying a disk listing could undo newer local playback.
internal suspend fun syncListingProgress(source: WebDavSourceEntity, dir: String, items: Collection<CatalogItem>) {
    if (dir.isEmpty() || (!mediaSyncEnabled && !musicSyncEnabled)) return
    val videos = mutableListOf<BrowseEntryRemote.VideoFile>()
    val albums = mutableMapOf<Long, ServerAlbumProgress>()
    for (item in items) {
        val metadata = item.plexMetadata ?: continue
        if (item.folder || item.location == null || metadata.lastViewedAtMs <= 0 && metadata.viewOffsetMs <= 0) continue
        val music = item.caption?.music
        if (music != null && musicSyncEnabled) {
            val row = albumProgress(source.id, dir, item, music.album, metadata.lastViewedAtMs) ?: continue
            val previous = albums[row.info.gid]
            if (previous == null || row.playedAt > previous.playedAt) albums[row.info.gid] = row
        } else if (mediaSyncEnabled && item.caption?.movie == true) {
            listingVideo(dir, item)?.let(videos::add)
        }
    }
    if (videos.isEmpty() && albums.isEmpty()) return
    try {
        val current = WebDavRepository.load(source.id) ?: return
        if (WebDavGateway.sourceConfigKey(current) != WebDavGateway.sourceConfigKey(source)) return
        videos.chunked(100).forEach { EhDB.importServerHistory(source.id, it, fromListing = true) }
        albums.values.chunked(100).forEach { EhDB.importServerMusicHistory(it) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        logcat("MediaSync", error)
    }
}

internal suspend fun refreshServerHistory(
    source: WebDavSourceEntity,
    password: String,
): List<BrowseEntryRemote.VideoFile> {
    if (!mediaSyncEnabled) return emptyList()
    val rows = remoteCatalog.historyVideos(source, password)
    val current = WebDavRepository.load(source.id) ?: return emptyList()
    if (WebDavGateway.sourceConfigKey(current) != WebDavGateway.sourceConfigKey(source)) return emptyList()
    if (mediaSyncEnabled) EhDB.importServerHistory(source.id, rows)
    return rows
}

internal const val SERVER_REFRESH_INTERVAL_MS = 20_000L
internal const val SERVER_REFRESH_WINDOW_MS = 120_000L

internal suspend fun refreshServerRootFeeds(
    source: WebDavSourceEntity,
    password: String,
) {
    if (!source.isVideoServer) return
    val libraries = try {
        remoteCatalog.list(source, password, "", false)
            .filter { it.library in videoLibraries }
            .map { it.address }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        emptyList()
    }
    val feeds: List<String?> = (if (mediaSyncEnabled) listOf(null) else emptyList()) + libraries
    if (feeds.isEmpty()) return
    val requests = Semaphore(3)
    coroutineScope {
        for (library in feeds) {
            launch {
                try {
                    requests.withPermit {
                        if (library == null) {
                            refreshServerHistory(source, password)
                        } else {
                            remoteCatalog.rootVideos(source, password, library)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logcat("MediaSync", error)
                }
            }
        }
    }
}

internal suspend fun refreshPlexAlbumHistory(source: WebDavSourceEntity) {
    if (!source.isPlex || !musicSyncEnabled) return
    val password = WebDavPasswordStore.get(source.id)
    val libraries = remoteCatalog.list(source, password, "", false)
    for (library in libraries) {
        if (!musicSyncEnabled) return
        if (library.library == com.hippo.ehviewer.library.MediaLibrary.Music) {
            remoteCatalog.recentLibraryProgress(source, password, library.address)
        }
    }
}

private val syncedNavidromeSources = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

internal suspend fun refreshNavidromeHistory(source: WebDavSourceEntity, password: String, automatic: Boolean = false) {
    val key = WebDavGateway.sourceConfigKey(source)
    if (!source.isNavidrome || !musicSyncEnabled || (automatic && !syncedNavidromeSources.add(key))) return
    try {
        val rows = navidromeBookmarks(source, password) + navidromeRecentAlbums(source, password)
        val latest = rows.sortedByDescending { it.playedAt }.distinctBy { it.id }.take(SERVER_HISTORY_LIMIT)
        val library = if (rows.isEmpty()) null else remoteCatalog.list(source, password, "", false).singleOrNull()
        val albums = library?.let { ServerMusicView.Albums.path(it.address).joinToString("/") } ?: NAVIDROME_ALBUMS_BY_ID
        val current = WebDavRepository.load(source.id) ?: return
        if (WebDavGateway.sourceConfigKey(current) != key || !musicSyncEnabled) return
        EhDB.importServerMusicHistory(
            latest.mapNotNull { row ->
                val album = ServerLocation.create("n", row.id)?.segment(row.title) ?: return@mapNotNull null
                val progress = albumProgress(source.id, "$albums/$album", row.track, row.title, row.playedAt) ?: return@mapNotNull null
                // A recent album without song timestamps only tells us which album was played.
                if (row.track.plexMetadata?.lastViewedAtMs == 0L && progress.position == 0L) progress.copy(trackKey = null) else progress
            },
        )
        syncedNavidromeSources.add(key)
    } catch (error: Exception) {
        syncedNavidromeSources.remove(key)
        throw error
    }
}

private fun syncEnabled(albumGid: Long?) = if (albumGid == null) mediaSyncEnabled else musicSyncEnabled

private suspend fun InternalVideoSource.WebDav.syncSource(albumGid: Long? = null): WebDavSourceEntity? {
    if (!syncEnabled(albumGid)) return null
    val source = WebDavRepository.load(sourceId)?.takeIf { it.isVideoServer || albumGid != null && it.isNavidrome } ?: return null
    if (isHiddenForFrameGrab() || EhDB.isHistoryHidden(albumGid ?: progressGid())) return null
    return source
}

internal suspend fun InternalVideoSource.WebDav.serverResume(): Int? = withContext(Dispatchers.IO) {
    val source = syncSource() ?: return@withContext null
    val token = WebDavPasswordStore.get(sourceId)
    val item = remoteCatalog.item(source, token, remotePath)
    val url = if (source.isPlex) {
        plexCatalogOrigin.resolve("library/metadata/${item.plexRatingKey ?: return@withContext null}")!!
    } else {
        source.finRoot.resolve("Users/${source.finUser}/Items/${item.serverItemId ?: return@withContext null}")!!
    }
    val fresh = WebDavClient.fetchCatalog(source, token, url).values.firstOrNull { it.plexPartKey == item.plexPartKey }
    fresh?.plexMetadata?.viewOffsetMs?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt()
}

internal fun plexTimeline(id: Long, position: Long, duration: Long, state: String) = plexCatalogOrigin.newBuilder().addPathSegments(":/timeline")
    .addQueryParameter("ratingKey", id.toString()).addQueryParameter("key", "/library/metadata/$id")
    .addQueryParameter("identifier", "com.plexapp.plugins.library")
    .addQueryParameter("state", state).addQueryParameter("time", position.toString())
    .addQueryParameter("duration", duration.toString()).build()

internal fun finProgress(item: CatalogItem, session: String, position: Long, paused: Boolean) = buildJsonObject {
    put("ItemId", requireNotNull(item.serverItemId))
    put("MediaSourceId", item.mediaSourceId)
    put("PlaySessionId", session)
    put("PlayMethod", "DirectPlay")
    put("PositionTicks", position * 10000)
    put("IsPaused", paused)
    put("CanSeek", true)
    put("EventName", if (paused) "Pause" else "TimeUpdate")
}

// Serialize the final stop and the next start without holding the player's database lock.
internal class MediaSync {
    private class Event(val video: InternalVideoSource.WebDav, val position: Long, val duration: Long, val state: String, val albumGid: Long?)
    private val events = Channel<Event>(32)
    private var active: InternalVideoSource.WebDav? = null

    init {
        CoroutineScope(Dispatchers.IO).launch {
            var session: String? = null
            var previous: InternalVideoSource.WebDav? = null
            var navidromeTrack: InternalVideoSource.WebDav? = null
            for (event in events) {
                try {
                    val source = event.video.syncSource(event.albumGid) ?: continue
                    val token = WebDavPasswordStore.get(source.id)
                    if (source.isNavidrome) {
                        val track = ServerLocation.parse(event.video.remotePath)?.takeIf { it.service == "n" } ?: continue
                        if (navidromeTrack != event.video) {
                            if (event.state != "playing") continue
                            reportNavidromePlayback(source, token, track.id, event.position, "starting")
                            navidromeTrack = event.video
                        }
                        if (event.state == "stopped") navidromeTrack = null
                        reportNavidromePlayback(source, token, track.id, event.position, event.state)
                        continue
                    }
                    val item = remoteCatalog.item(source, token, event.video.remotePath)
                    if (event.albumGid != null) {
                        if (!musicSyncEnabled || item.caption?.music == null) continue
                    } else if (!mediaSyncEnabled || item.caption?.movie != true) {
                        continue
                    }
                    if (source.isPlex) {
                        val id = item.plexRatingKey ?: continue
                        val duration = event.duration.takeIf { it > 0 } ?: item.plexMetadata?.durationMs ?: 0
                        WebDavClient.reportPlex(source, token, plexTimeline(id, event.position, duration, event.state))
                    } else {
                        val start = previous != event.video || session == null
                        val key = if (start) UUID.randomUUID().toString().replace("-", "") else requireNotNull(session)
                        val suffix = when {
                            event.state == "stopped" -> "/Stopped"
                            start -> ""
                            else -> "/Progress"
                        }
                        val url = source.finRoot.resolve("Sessions/Playing$suffix")!!
                        val body = finProgress(item, key, event.position, event.state == "paused")
                        finServerRequest(source, url, token, body, readBody = false)
                        previous = event.video
                        session = key.takeUnless { event.state == "stopped" }
                    }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } catch (_: Exception) {
                    // Local playback and local progress remain available offline.
                }
            }
        }
    }

    fun update(video: InternalVideoSource?, position: Long, duration: Long, state: String, albumGid: Long? = null) {
        if (video !is InternalVideoSource.WebDav) return
        if (!syncEnabled(albumGid)) return
        if (state != "playing" && active != video) return
        active = video.takeUnless { state == "stopped" }
        events.trySend(Event(video, position.coerceAtLeast(0), duration, state, albumGid))
    }

    fun close() {
        events.close()
    }
}
