package com.hippo.ehviewer.ui.player

import android.net.Uri
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.mimeTypeForFileName
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.library.stableGalleryId
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Lightweight playlist entry. Stream tokens are created when the item is selected. */
@kotlinx.serialization.Serializable
sealed interface InternalVideoSource {
    val displayName: String
    val mimeType: String get() = mimeTypeForFileName(displayName)
    val identity: String

    @kotlinx.serialization.Serializable
    data class Local(val path: String) : InternalVideoSource {
        override val displayName: String
            get() = ZipPaths.memberLeafName(path)
                ?: path.substringAfterLast('/').substringAfterLast('\\')
        override val identity: String get() = "local:$path"
    }

    @kotlinx.serialization.Serializable
    data class Smb(val sourceId: Long, val remotePath: String) : InternalVideoSource {
        override val displayName: String
            get() = remotePath.substringAfterLast('/').substringAfterLast('\\')
        override val identity: String get() = "smb:$sourceId:$remotePath"
    }

    @kotlinx.serialization.Serializable
    data class WebDav(val sourceId: Long, val remotePath: String) : InternalVideoSource {
        override val displayName: String
            get() = remotePath.substringAfterLast('/').substringAfterLast('\\').serverLabel()
        override val identity: String get() = "dav:$sourceId:${serverHistoryKey(remotePath)}"
    }
}

internal fun InternalVideoSource.audioBoostFolder(): String = when (this) {
    is InternalVideoSource.Local -> ZipPaths.parse(path)?.let { (archive, member) ->
        "zip:$archive!${member.substringBeforeLast('/', "")}"
    } ?: "local:${path.substringBeforeLast('/', "")}"
    is InternalVideoSource.Smb -> "smb:$sourceId:${remotePath.replace('\\', '/').trim('/').substringBeforeLast('/', "")}"
    is InternalVideoSource.WebDav -> "dav:$sourceId:${remotePath.trim('/').substringBeforeLast('/', "")}"
}

/**
 * Same gallery id [com.hippo.ehviewer.library.LocalHistory] writes for this file,
 * so playback position shares the reader progress row.
 */
fun InternalVideoSource.progressGid(): Long = when (this) {
    is InternalVideoSource.Local -> stableGalleryId(0L, "local-file:$path")
    is InternalVideoSource.Smb -> stableGalleryId(sourceId, "smbf:${progressRelative(remotePath)}")
    is InternalVideoSource.WebDav -> stableGalleryId(sourceId, "davf:${progressRelative(remotePath)}")
}

/** Match LocalHistory path keys: trim slashes, drop a lone ".". */
private fun progressRelative(path: String): String = path.trim('/').let { if (it == "." || it.isEmpty()) "" else it }

data class PreparedInternalVideo(
    val token: String,
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val network: Boolean,
    val subtitleTokens: List<String> = emptyList(),
    val clip: LongRange? = null,
)

internal object InternalVideoPlaylistRegistry {
    data class Session(
        val id: String,
        val items: List<InternalVideoSource>,
        val discoverSiblings: Boolean = false,
        val discoverServerSeason: Boolean = false,
        internal val disc: DiscPlaylist? = null,
        internal val plexSeason: PlexSeason? = null,
    )

    data class Created(
        val session: Session,
        val initialIndex: Int,
    )

    private val sessions = ConcurrentHashMap<String, Session>()

    internal fun createDisc(current: InternalVideoSource, disc: DiscPlaylist): Created {
        val session = Session(UUID.randomUUID().toString(), disc.streamSources?.takeUnless { disc.folderBundle } ?: List(disc.titles.size) { current }, disc = disc)
        sessions[session.id] = session
        return Created(session, disc.initialIndex)
    }

    fun create(
        current: InternalVideoSource,
        candidates: List<InternalVideoSource>,
    ): Created {
        val items = buildList {
            val seen = HashSet<String>()
            for (item in candidates) {
                if (seen.add(item.identity)) add(item)
            }
            if (seen.add(current.identity)) add(current)
        }
        val id = UUID.randomUUID().toString()
        val serverVideo = current is InternalVideoSource.WebDav && ServerLocation.parse(current.remotePath)?.service in setOf("p", "j", "e")
        val session = Session(id = id, items = items, discoverSiblings = candidates.isEmpty(), discoverServerSeason = serverVideo)
        sessions[id] = session
        return Created(
            session = session,
            initialIndex = items.indexOfFirst { it.identity == current.identity }.coerceAtLeast(0),
        )
    }

    internal fun createSeason(season: PlexSeason): Created {
        val session = Session(UUID.randomUUID().toString(), season.episodes, plexSeason = season)
        sessions[session.id] = session
        return Created(session, season.episodes.indexOf(season.current))
    }

    fun get(id: String?): Session? = id?.let(sessions::get)

    fun completeServerSeason(
        session: Session,
        current: InternalVideoSource.WebDav,
        episodes: List<InternalVideoSource.WebDav>,
    ): Created? {
        val key = serverHistoryKey(current.remotePath)
        val index = episodes.indexOfFirst { serverHistoryKey(it.remotePath) == key }
        if (index < 0) return null
        val items = episodes.toMutableList().apply { set(index, current) }
        val updated = session.copy(items = items, discoverSiblings = false, discoverServerSeason = false)
        if (!sessions.replace(session.id, session, updated)) return null
        return Created(updated, index)
    }

    fun completeDiscovery(
        session: Session,
        current: InternalVideoSource,
        siblings: List<InternalVideoSource>,
    ): Created? {
        val items = (listOf(current) + siblings)
            .distinctBy { it.identity }
            .sortedWith { a, b -> naturalCompare(a.displayName, b.displayName) }
        val updated = session.copy(items = items, discoverSiblings = false, discoverServerSeason = false)
        if (!sessions.replace(session.id, session, updated)) return null
        return Created(updated, items.indexOf(current))
    }

    fun remove(id: String?) {
        if (id != null) sessions.remove(id)
    }
}

internal fun shouldShowFilenameToast(minutes: Int, durationMs: Long): Boolean = minutes == -1 || (minutes > 0 && durationMs >= minutes * 60_000L)
