package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal fun ArchiveByteSource.isSacdImage(): Boolean {
    val toc = 510L * 2048
    return size >= toc + 8 && String(discBytes(toc, 8)) == "SACDMTOC"
}

@Serializable
internal data class IndexedDisc(val identity: String, val size: Long, val modified: Long, val sacd: Boolean, val video: VideoDisc?)

internal data class DiscLookup(val folder: MusicFolderKey?, val path: String, val size: Long, val modified: Long) {
    suspend fun read(root: InternalVideoSource, full: Boolean, step: (Int) -> Unit): IndexedDisc? {
        val cached = folder?.let { NetworkFolderIndexCache.disc(it, path) }
        if (cached != null && cached.video?.programs?.firstOrNull()?.name?.endsWith(".mpls", true) != true &&
            cached.identity == root.identity && cached.size == size && cached.modified == modified &&
            (!full || cached.sacd || cached.video != null)
        ) {
            return cached
        }
        val result = if (!full && root.displayName.endsWith(".iso", true)) {
            root.discTrack().copy(size = size).open(readahead = false).use { source ->
                val sacd = source.isSacdImage()
                if (!sacd && !DiscImage(source).hasVideoRoot()) return null
                IndexedDisc(root.identity, size, modified, sacd, null)
            }
        } else {
            val video = root.scanDisc(step = step) ?: return null
            IndexedDisc(root.identity, size, modified, false, video)
        }
        if (folder != null) NetworkFolderIndexCache.disc(folder, path, result)
        return result
    }
}

internal suspend fun VideoDisc.resolve(): VideoDisc = withContext(Dispatchers.IO) {
    if (programs.isNotEmpty()) return@withContext this@resolve
    val loaded = requireNotNull(lookup?.read(root, true) {}?.video)
    loaded.copy(name = name, hidden = hidden)
}
