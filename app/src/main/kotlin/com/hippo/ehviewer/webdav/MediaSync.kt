package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import com.hippo.ehviewer.ui.player.progressGid
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun allowMediaSync(optIn: Boolean, history: Boolean, videoHistory: Boolean) = optIn && history && videoHistory

internal val mediaSyncEnabled get() = allowMediaSync(Settings.syncMediaHistory.value, Settings.saveHistory.value, Settings.saveVideoHistory.value)

internal val musicSyncEnabled get() = allowMediaSync(Settings.syncMusicHistory.value, Settings.saveHistory.value, Settings.saveFileHistory.value)

private val syncedHistorySources = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

internal suspend fun refreshColdServerHistory(source: WebDavSourceEntity, password: String) {
    val key = WebDavGateway.sourceConfigKey(source)
    if (!mediaSyncEnabled || !syncedHistorySources.add(key)) return
    try {
        refreshServerHistory(source, password, automatic = true)
    } catch (error: Exception) {
        syncedHistorySources.remove(key)
        throw error
    }
}

internal suspend fun refreshServerHistory(
    source: WebDavSourceEntity,
    password: String,
    automatic: Boolean = false,
): List<BrowseEntryRemote.VideoFile> {
    val rows = remoteCatalog.historyVideos(source, password)
    val current = WebDavRepository.load(source.id) ?: return emptyList()
    if (WebDavGateway.sourceConfigKey(current) != WebDavGateway.sourceConfigKey(source)) return emptyList()
    if (Settings.saveHistory.value && Settings.saveVideoHistory.value && (!automatic || mediaSyncEnabled)) {
        EhDB.importServerHistory(source.id, rows)
        syncedHistorySources.add(WebDavGateway.sourceConfigKey(source))
    }
    return rows
}

private fun syncEnabled(albumGid: Long?) = if (albumGid == null) mediaSyncEnabled else musicSyncEnabled

private suspend fun InternalVideoSource.WebDav.syncSource(albumGid: Long? = null): WebDavSourceEntity? {
    if (!syncEnabled(albumGid)) return null
    val source = WebDavRepository.load(sourceId)?.takeIf { it.isVideoServer } ?: return null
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
            for (event in events) {
                try {
                    val source = event.video.syncSource(event.albumGid) ?: continue
                    val token = WebDavPasswordStore.get(source.id)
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
                        serverRequest(finRequest(source.finRoot, url, token, body), readBody = false)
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
