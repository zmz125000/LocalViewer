package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import okio.Path.Companion.toPath

internal data class DiscBrowser(val disc: VideoDisc, val path: String = "") {
    constructor(root: InternalVideoSource) : this(VideoDisc(root, emptyList(), emptyMap()))

    val name get() = path.substringAfterLast('/').ifEmpty { disc.name }
    val parent get() = if (path.isEmpty()) null else copy(path = path.substringBeforeLast('/', ""))
    fun child(name: String) = copy(path = if (path.isEmpty()) name else "$path/$name")
    private val iso get() = disc.root.displayName.endsWith(".iso", true)
    private val source get() = path.split('/').filter(String::isNotEmpty).fold(disc.root) { dir, item -> dir.child(item) }

    suspend fun list(): List<DiscEntry> {
        if (iso) return disc.root.discTrack().open(readahead = false).use { DiscImage(it).list(path) }
        val children = when (val dir = source) {
            is InternalVideoSource.Local -> return dir.path.toPath().listBrowseChildrenRaw().map { DiscEntry(it.name, it.isDirectory, it.size, it.lastModifiedMs) }
            is InternalVideoSource.Smb -> SmbGateway.listChildFiles(
                requireNotNull(SmbRepository.load(dir.sourceId)),
                SmbPasswordStore.get(dir.sourceId),
                dir.remotePath,
                includeDirectories = true,
            )
            is InternalVideoSource.WebDav -> WebDavGateway.listChildFiles(
                com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(dir.sourceId))),
                WebDavPasswordStore.get(dir.sourceId),
                dir.remotePath,
                includeDirectories = true,
            )
        }
        return children.map { DiscEntry(it.name, it.isDirectory, it.size, it.lastModifiedMs) }
    }

    suspend fun playback(): Pair<InternalVideoSource, DiscPlaylist?> {
        val file = path.uppercase()
        val playlist = file.endsWith(".IFO") || file.endsWith(".MPLS")
        if (!iso && !playlist) return source to null
        if (playlist) {
            val loaded = if (disc.lookup != null || disc.programs.isNotEmpty()) disc.resolve() else requireNotNull(disc.root.scanDisc {})
            val program = if (name.equals("VIDEO_TS.IFO", true)) loaded.feature else loaded.programs.first { it.name.equals(name, true) }
            return loaded.source(program) to loaded.playlist(program)
        }
        val parts = disc.root.discTrack().open(readahead = false).use { DiscImage(it).file(path) }.map { DiscPart(path, it) }
        return disc.root to DiscPlaylist(listOf(DiscTitle(name, 0, parts))) { disc.root.discTrack().open(sticky = true, readahead = false) }
    }
}
