package com.hippo.ehviewer.library

import com.hippo.ehviewer.ui.music.isMusic
import com.hippo.ehviewer.ui.music.isPlaylist
import com.hippo.ehviewer.ui.music.musicCover
import kotlinx.serialization.Serializable

@Serializable
data class MusicChild(val name: String, val size: Long, val modified: Long, val hidden: Boolean)

@Serializable
data class IndexedAlbums(val files: List<MusicChild>, val nested: Boolean, val cover: String?)

internal fun musicFile(name: String) = isMusic(name) || isPlaylist(name)

internal fun indexAlbums(children: List<RemoteChild>, parent: String, deeper: Map<String, List<RemoteChild>>): IndexedAlbums {
    val files = mutableListOf<MusicChild>()
    val covers = mutableMapOf<String, String>()
    var nested = false
    for (child in children) {
        val name = child.name
        if (isProtectedSystemName(name) || isOsMetadataJunkName(name) || name in listOf(".", "..") || '/' in name || '\\' in name) continue
        val hidden = child.hidden || name.startsWith('.')
        when {
            child.isDirectory -> {
                // Missing grand peeks are unknown, never evidence of an empty branch.
                if (deeper["$parent/$name"]?.any { it.isDirectory || musicFile(it.name) } != false) nested = true
            }
            musicFile(name) -> files += MusicChild(name, child.size, child.lastModifiedMs, hidden)
            !hidden && isImageFileName(name) -> covers[name] = name
        }
    }
    return IndexedAlbums(files.sortedWith { a, b -> naturalCompare(a.name, b.name) }, nested, musicCover(covers))
}

data class PromotedMusic(val folder: String, val cover: String?)

internal fun <T> musicRows(
    directory: T,
    folder: String,
    index: IndexedAlbums?,
    hidden: Boolean,
    promote: Boolean,
    file: (MusicChild, PromotedMusic) -> T,
): List<T> = buildList {
    if (index == null) {
        add(directory)
        return@buildList
    }
    val tracks = index.files.filter { hidden || !it.hidden }
    if (index.nested || (!promote && tracks.isNotEmpty())) add(directory)
    if (promote) {
        val origin = PromotedMusic(folder, index.cover)
        for (track in tracks) add(file(track, origin))
    }
}
