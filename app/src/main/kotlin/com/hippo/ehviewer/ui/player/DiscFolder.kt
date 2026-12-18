package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.resolveRelative
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import okio.Path.Companion.toPath

@kotlinx.serialization.Serializable
internal data class VideoDisc(
    val root: InternalVideoSource,
    val programs: List<DiscProgram>,
    private val sources: Map<String, InternalVideoSource>,
    val hidden: Boolean = false,
    val name: String = root.displayName,
    @kotlinx.serialization.Transient val lookup: DiscLookup? = null,
) {
    private val streamList get() = programs.first().name.let { it.endsWith(".m2ts", true) || it.endsWith(".mts", true) }
    val feature get() = if (streamList) programs.first() else programs.maxBy { it.featureLength }
    fun source(program: DiscProgram) = sources[program.name] ?: root
    fun playlist(program: DiscProgram): DiscPlaylist {
        val streams = streamList
        val titles = if (streams) programs.map { it.titles.single() } else program.titles
        val index = if (streams) programs.indexOf(program) else 0
        val files = if (streams && !root.displayName.endsWith(".iso", true)) programs.map(::source) else null
        return DiscPlaylist(titles, index, files) { path ->
            (sources[path] ?: root).discTrack().open(sticky = true, readahead = false)
        }
    }
}

private fun InternalVideoSource.child(name: String) = when (this) {
    is InternalVideoSource.Local -> copy(path = path.toPath().resolveRelative(name).toString())
    is InternalVideoSource.Smb -> copy(remotePath = SmbGateway.joinRelativePath(remotePath, name))
    is InternalVideoSource.WebDav -> copy(remotePath = WebDavGateway.joinRelative(remotePath, name))
}

private suspend fun InternalVideoSource.files(): Map<String, Long> = when (this) {
    is InternalVideoSource.Local -> path.toPath().listBrowseChildrenRaw(lightSafMeta = false).filterNot { it.isDirectory }.associate { it.name to it.size }
    is InternalVideoSource.Smb -> SmbGateway.listChildFiles(requireNotNull(SmbRepository.load(sourceId)), SmbPasswordStore.get(sourceId), remotePath).associate { it.name to it.size }
    is InternalVideoSource.WebDav -> WebDavGateway.listChildFiles(requireNotNull(WebDavRepository.load(sourceId)), WebDavPasswordStore.get(sourceId), remotePath).associate { it.name to it.size }
}

internal suspend fun InternalVideoSource.scanDisc(onSacd: () -> Unit = {}, step: (Int) -> Unit): VideoDisc? {
    val sources = mutableMapOf<String, InternalVideoSource>()
    val programs = if (displayName.endsWith(".iso", true)) {
        discTrack().open(readahead = false).use {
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
        bluRayStreams(ranges)
    } else {
        val streams = files()
        val names = streams.keys.associateBy { it.uppercase() }
        val paths = streams.keys.filter { it.endsWith("_0.ifo", true) }
        dvdPrograms(paths, step, { name ->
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
