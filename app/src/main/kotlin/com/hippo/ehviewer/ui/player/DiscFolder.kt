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
    val feature get() = programs.maxBy { it.featureLength }
    fun source(program: DiscProgram) = sources[program.name] ?: root
    fun playlist(program: DiscProgram) = DiscPlaylist(program.titles) { path ->
        (sources[path] ?: root).discTrack().open(sticky = true, readahead = false)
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
    } else {
        val bd = displayName.equals("BDMV", true)
        suspend fun folder(name: String): Pair<InternalVideoSource, Map<String, Long>> {
            if (!bd) return this to files()
            val dir = child(name)
            val children = runCatching { dir.files() }.getOrNull()
            if (!children.isNullOrEmpty()) return dir to children
            val lower = child(name.lowercase())
            return lower to lower.files()
        }
        val (info, entries) = folder("PLAYLIST")
        val (media, streams) = if (bd) folder("STREAM") else info to entries
        val names = streams.keys.associateBy { it.uppercase() }
        val paths = entries.keys.filter { it.endsWith(if (bd) ".mpls" else "_0.ifo", true) }
        discPrograms(paths, step, { name ->
            val source = info.child(name)
            sources[name] = source
            source.discTrack().open(readahead = false).use { it.discBytes(0, Math.toIntExact(it.size)) }
        }) { key ->
            val name = names[key.uppercase()] ?: return@discPrograms emptyList()
            val source = media.child(name)
            sources[name] = source
            val size = streams.getValue(name).takeIf { it > 0 } ?: source.discTrack().open().use { it.size }
            listOf(DiscPart(name, DiscExtent(0, size)))
        }
    }
    return if (programs.isEmpty()) null else VideoDisc(this, programs, sources)
}
