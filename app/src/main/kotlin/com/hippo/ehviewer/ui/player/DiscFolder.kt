package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import kotlinx.coroutines.ensureActive
import okio.Path.Companion.toPath

@kotlinx.serialization.Serializable
internal data class VideoDisc(
    val root: InternalVideoSource,
    val programs: List<DiscProgram>,
    private val sources: Map<String, InternalVideoSource>,
    val hidden: Boolean = false,
    val name: String = root.displayName,
    val playlistsRead: Boolean = false,
    @kotlinx.serialization.Transient val lookup: DiscLookup? = null,
) {
    val feature get() = programs.filterNot { it.menuLoop }.maxBy { it.title.durationMs }
    suspend fun withPlaylists(): VideoDisc {
        if (playlistsRead || !root.displayName.equals("BDMV", true)) return this
        val byName = programs.associateBy { it.name.uppercase() }
        val paths = sources.toMutableMap()
        val lists = root.child(if (sources.values.firstOrNull()?.identity?.contains("/stream/") == true) "playlist" else "PLAYLIST")
        val names = runCatching { lists.files() }.getOrNull() ?: return this
        val titles = names.keys.filter { it.endsWith(".mpls", true) }.mapNotNull { name ->
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            try {
                val file = lists.child(name)
                val data = file.discTrack().open(readahead = false).use { it.discBytes(0, Math.toIntExact(it.size)) }
                bluRayProgram(name, data) { byName[it.uppercase()]?.title }.also { paths[name] = file }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        return copy(programs = titles.sortedByDescending { it.title.durationMs } + programs, sources = paths, playlistsRead = true)
    }

    fun source(program: DiscProgram) = sources[program.name] ?: root
    fun playlist(program: DiscProgram, folderBundle: Boolean = false): DiscPlaylist {
        val programs = programs.playerPrograms(program)
        val titles = programs.map { it.title }
        val index = programs.indexOf(program)
        val files = if (root.displayName.endsWith(".iso", true)) null else programs.map(::source)
        return DiscPlaylist(titles, index, files, folderBundle) { path ->
            (sources[path] ?: root).discTrack().open(sticky = true, readahead = false)
        }
    }
}

internal const val DISC_FOLDER_TAG = "video:disc-folder"

internal suspend fun InternalVideoSource.folderPlaylist(): DiscPlaylist = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    val loaded = requireNotNull(scanDisc {}).withPlaylists()
    loaded.playlist(loaded.lastPlayedProgram(), folderBundle = true)
}

internal fun InternalVideoSource.child(name: String) = when (this) {
    is InternalVideoSource.Local -> copy(path = path.toPath().resolveRelative(name).toString())
    is InternalVideoSource.Smb -> copy(remotePath = SmbGateway.joinRelativePath(remotePath, name))
    is InternalVideoSource.WebDav -> copy(remotePath = WebDavGateway.joinRelative(remotePath, name))
}

private suspend fun InternalVideoSource.files(): Map<String, Long> = when (this) {
    is InternalVideoSource.Local -> path.toPath().listBrowseChildrenRaw(lightSafMeta = false).filterNot { it.isDirectory }.associate { it.name to it.size }
    is InternalVideoSource.Smb -> SmbGateway.listChildFiles(requireNotNull(SmbRepository.load(sourceId)), SmbPasswordStore.get(sourceId), remotePath).associate { it.name to it.size }
    is InternalVideoSource.WebDav -> WebDavGateway.listChildFiles(com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(sourceId))), WebDavPasswordStore.get(sourceId), remotePath).associate { it.name to it.size }
}

internal suspend fun InternalVideoSource.hasDvdVideo() = files().keys.any { it.endsWith(".vob", true) }

internal suspend fun InternalVideoSource.scanDisc(onSacd: () -> Unit = {}, step: (Int) -> Unit): VideoDisc? {
    val sources = mutableMapOf<String, InternalVideoSource>()
    val programs = if (displayName.endsWith(".iso", true)) {
        discTrack().openDiscIndex().use {
            if (it.isSacdImage()) {
                onSacd()
                return null
            }
            imagePrograms(it, step)
        }
    } else if (displayName.equals("BDMV", true)) {
        var media = child("STREAM")
        val upper = runCatching { media.files() }.getOrNull()
        val streams = if (!upper.isNullOrEmpty()) {
            upper
        } else {
            media = child("stream")
            media.files()
        }
        val ranges = mutableMapOf<String, List<DiscExtent>>()
        for ((name, listedSize) in streams) {
            if (!name.endsWith(".m2ts", true) && !name.endsWith(".mts", true)) continue
            step(streams.size)
            val source = media.child(name)
            val size = if (listedSize >= 0) listedSize else source.discTrack().open(readahead = false).use { it.size }
            sources[name] = source
            ranges[name] = listOf(DiscExtent(0, size))
        }
        val info = child(if (upper.isNullOrEmpty()) "clipinf" else "CLIPINF")
        val clips = runCatching { info.files() }.getOrNull().orEmpty()
        val names = clips.keys.associateBy { it.uppercase() }
        bluRayStreams(ranges) { key ->
            val name = names[key] ?: return@bluRayStreams emptyList()
            sources[name] = info.child(name)
            listOf(DiscPart(name, DiscExtent(0, clips.getValue(name))))
        }
    } else {
        val streams = files()
        val names = streams.keys.associateBy { it.uppercase() }
        dvdPrograms(streams.keys.toList(), step, { name ->
            val source = child(name)
            sources[name] = source
            source.discTrack().open(readahead = false).use { it.discBytes(0, Math.toIntExact(it.size)) }
        }) { key ->
            val name = names[key.uppercase()] ?: return@dvdPrograms emptyList()
            val source = child(name)
            sources[name] = source
            val size = streams.getValue(name).takeIf { it > 0 } ?: source.discTrack().open().use { it.size }
            listOf(DiscPart(name, DiscExtent(0, size)))
        }
    }
    return if (programs.isEmpty()) null else VideoDisc(this, programs, sources)
}
