package com.hippo.ehviewer.ui.music

import com.hippo.ehviewer.ui.main.BrowseCover
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private data class AlbumKey(val folder: BrowseCover, val album: String, val artist: String?)

private fun MusicTrack.albumKey(tags: MusicTags): AlbumKey? {
    val album = tags.album?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val folder = when (source) {
        is BrowseCover.Local -> BrowseCover.Local(source.path.parent ?: return null)
        is BrowseCover.Smb -> source.copy(remoteRelativeFile = source.remoteRelativeFile.substringBeforeLast('/', ""))
        is BrowseCover.WebDav -> source.copy(remoteRelativeFile = source.remoteRelativeFile.substringBeforeLast('/', ""))
        else -> return null
    }
    return AlbumKey(folder, album, tags.albumArtist?.trim()?.lowercase()?.ifEmpty { null })
}

internal val albumCovers = AlbumCovers()

internal class AlbumCovers {
    private val paths = LinkedHashMap<AlbumKey, String>(64, 0.75f, true)
    private val locks = Array(64) { Mutex() }

    fun remember(track: MusicTrack, tags: MusicTags) {
        val key = track.albumKey(tags) ?: return
        val path = tags.art ?: return
        synchronized(paths) {
            paths[key] = path
            if (paths.size > 512) paths.remove(paths.keys.first())
        }
    }

    suspend fun resolve(track: MusicTrack, tags: MusicTags, reuse: Boolean, extract: suspend () -> String?): MusicTags {
        if (!reuse) return tags.copy(art = extract())
        if (track.cover != null) return tags.copy(reusedArt = true)
        val key = track.albumKey(tags) ?: return tags.copy(art = extract())
        // Concurrent tag workers may finish the same album's text fields together.
        return locks[key.hashCode() and (locks.size - 1)].withLock {
            val path = synchronized(paths) { paths[key] }
            if (path != null && File(path).isFile) {
                tags.copy(art = path, reusedArt = true)
            } else {
                tags.copy(art = extract()).also { remember(track, it) }
            }
        }
    }
}
