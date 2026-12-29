package com.hippo.ehviewer.ui.player

import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.ui.music.dvdAudioFiles
import com.hippo.ehviewer.ui.music.hasDvdAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal fun ArchiveByteSource.isSacdImage(): Boolean {
    val toc = 510L * 2048
    return size >= toc + 8 && String(discBytes(toc, 8)) == "SACDMTOC"
}

private const val ISO_PROBE_VERSION = 1

@Serializable
internal data class IndexedDisc(val identity: String, val size: Long, val modified: Long, val sacd: Boolean, val video: VideoDisc?, val other: Boolean = false, val dvdAudio: Boolean? = null, val dvdVideo: Boolean = false, val isoProbeVersion: Int = 0) {
    val audio get() = sacd || dvdAudio == true
}

internal data class DiscLookup(val folder: MusicFolderKey?, val path: String, val size: Long, val modified: Long) {
    suspend fun cached(root: InternalVideoSource) = folder?.let { NetworkFolderIndexCache.disc(it, path) }
        ?.takeIf {
            it.identity == root.identity && it.size == size && it.modified == modified &&
                (!path.endsWith(".iso", true) || it.sacd || it.isoProbeVersion == ISO_PROBE_VERSION)
        }

    suspend fun read(root: InternalVideoSource, full: Boolean, step: (Int) -> Unit): IndexedDisc? {
        val cached = cached(root)
        if (cached != null && (!full || (cached.audio && !cached.dvdVideo) || cached.other || cached.video != null)) {
            return cached
        }
        val result = if (!full && root.displayName.endsWith(".iso", true)) {
            root.discTrack().copy(size = size).open(readahead = false).use { source ->
                val sacd = source.isSacdImage()
                currentCoroutineContext().ensureActive()
                val image = DiscImage(source)
                val roots = if (sacd) emptyList() else image.list("")
                val dvdAudio = roots.any { it.directory && it.name.equals("AUDIO_TS", true) } && source.dvdAudioFiles().hasDvdAudio()
                val video = image.hasVideoRoot(roots)
                IndexedDisc(root.identity, size, modified, sacd, null, other = !sacd && !dvdAudio && !video, dvdAudio = dvdAudio, dvdVideo = dvdAudio && video, isoProbeVersion = ISO_PROBE_VERSION)
            }
        } else if (!full && root.displayName.equals("VIDEO_TS", true)) {
            // A named VIDEO_TS folder may lack a cached child peek. Verify by listing only.
            if (!root.hasDvdVideo()) return null
            IndexedDisc(root.identity, size, modified, false, null)
        } else {
            val video = root.scanDisc(step = step) ?: return null
            cached?.copy(video = video) ?: IndexedDisc(root.identity, size, modified, false, video, dvdAudio = false)
        }
        currentCoroutineContext().ensureActive()
        if (folder != null) NetworkFolderIndexCache.disc(folder, path, result)
        return result
    }
}

internal suspend fun VideoDisc.resolve(): VideoDisc = withContext(Dispatchers.IO) {
    if (programs.isNotEmpty()) {
        if (playlistsRead || !root.displayName.equals("BDMV", true)) return@withContext this@resolve
        val key = lookup
        val saved = key?.cached(root)?.video
        if (saved?.playlistsRead == true) return@withContext saved.copy(name = name, hidden = hidden)
        val loaded = withPlaylists()
        if (loaded !== this@resolve && key?.folder != null) {
            NetworkFolderIndexCache.disc(key.folder, key.path, IndexedDisc(root.identity, key.size, key.modified, false, loaded))
        }
        return@withContext loaded
    }
    val loaded = requireNotNull(lookup?.read(root, true) {}?.video)
    loaded.copy(name = name, hidden = hidden)
}
