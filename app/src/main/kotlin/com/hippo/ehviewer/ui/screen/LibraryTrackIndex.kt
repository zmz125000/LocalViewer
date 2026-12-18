package com.hippo.ehviewer.ui.screen

import com.ehviewer.core.database.model.LibraryTrackEntity
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseChild
import com.hippo.ehviewer.library.DEVICE_MUSIC_URI
import com.hippo.ehviewer.library.MediaPermissions
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.NetworkFolderIndexCache.MusicFolderKey
import com.hippo.ehviewer.library.localLibraryDb
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.music.MusicScanProgress
import com.hippo.ehviewer.ui.music.MusicTags
import com.hippo.ehviewer.ui.music.MusicTrack
import com.hippo.ehviewer.ui.music.PlaylistEntry
import com.hippo.ehviewer.ui.music.ProbePriority
import com.hippo.ehviewer.ui.music.isDisc
import com.hippo.ehviewer.ui.music.isPlaylist
import com.hippo.ehviewer.ui.music.playlistEntries
import com.hippo.ehviewer.ui.music.readTags
import com.hippo.ehviewer.ui.music.scanMusicTags
import com.hippo.ehviewer.ui.music.withMusicProbe
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import okio.Path.Companion.toPath
import splitties.init.appCtx

// A snapshot must match the grants and visibility rules before any saved path is displayed.
internal fun MusicCatalogKey.signature(): String {
    val fields = listOf(hidden.toString(), charset.toString()) +
        sources.map { "${it.id}:${it.treeUri}" } + manual.sorted()
    return Json.encodeToString(fields).encodeUtf8().sha256().hex()
}

internal fun LibrarySong.toEntity(key: String): LibraryTrackEntity {
    val t = tags ?: MusicTags()
    return LibraryTrackEntity(
        folder.sourceId, file.path.toString(), folder.dir, file.name, file.size, file.lastModifiedMs, cover,
        t.title, t.artist, t.album, t.albumArtist, t.number, t.disc, t.year, t.rate, t.durationMs, t.art,
        t.reusedArt, t.cue?.let { Json.encodeToString(it) }, key,
    )
}

internal fun LibraryTrackEntity.toSong(rootName: String): LibrarySong {
    val entries = cueEntries?.let { Json.decodeFromString<List<PlaylistEntry>>(it) }
    return LibrarySong(
        BrowseChild(name, false, path.toPath(), size, modified),
        MusicFolderKey("local", rootId, directory),
        directory.substringAfterLast('/').ifEmpty { rootName },
        cover,
        MusicTags(title, artist, album, albumArtist, trackNumber, disc, year, rate, artwork, reusedArt, entries, durationMs),
    )
}

internal fun LibraryTrackEntity.matches(song: LibrarySong): Boolean = rootId == song.folder.sourceId &&
    path == song.file.path.toString() && name == song.file.name && cover == song.cover &&
    size == song.file.size && modified > 0 && modified == song.file.lastModifiedMs

private suspend fun LibrarySong.probe(charset: Int): MusicTags {
    val track = MusicTrack(
        file.name,
        BrowseCover.Local(file.path),
        file.size,
        file.lastModifiedMs,
        cover?.let { name -> file.path.parent?.let { BrowseCover.Local(it / name) } },
        folderKey = folder,
    )
    return when {
        file.name.endsWith(".cue", true) -> track.withMusicProbe(ProbePriority.Grouping) {
            val entries = runCatching { track.playlistEntries(charset) }.onFailure { currentCoroutineContext().ensureActive() }.getOrNull()
            MusicTags(cue = entries)
        }
        isPlaylist(file.name) && !track.isDisc -> MusicTags()
        else -> track.readTags(ProbePriority.Grouping)
    }
}

internal suspend fun loadMusicIndex(
    key: MusicCatalogKey,
    force: Boolean,
    progress: (MusicScanProgress) -> Unit,
    publish: (List<LibrarySong>) -> Unit,
) {
    val dao = localLibraryDb.libraryTrackDao()
    val signature = key.signature()
    val roots = key.sources.associateBy { it.id }
    val generation = MediaStoreFs.volumeGeneration()
    val stamp = "$signature:$generation"
    val saved = runCatching {
        dao.list().filter { it.rootId in roots && it.catalogKey.substringBefore(':') == signature }
    }.onFailure {
        currentCoroutineContext().ensureActive()
        logcat("LibraryMusic", it)
    }.getOrDefault(emptyList())
    val grants = appCtx.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri.toString() }
    val accessible = key.sources.all {
        if (it.treeUri == DEVICE_MUSIC_URI) MediaPermissions.hasAudioAccess() else it.treeUri in grants
    }
    var displayed = false
    if (!force && accessible && saved.isNotEmpty()) {
        val snapshot = runCatching { saved.map { it.toSong(roots.getValue(it.rootId).displayName) } }.getOrNull()
        if (snapshot != null) {
            publish(snapshot)
            displayed = true
            val unchanged = generation > 0 && saved.first().catalogKey == stamp && key.sources.all { musicRootPrefix(it.treeUri) != null }
            if (!Settings.libraryStartupScan.value && (!key.live || unchanged)) return
        }
    }
    val old = saved.associateBy { it.rootId to it.path }
    var complete = accessible
    val files = librarySongs(key.sources, key.hidden, key.manual) { complete = false }
    val scan = MusicScanProgress(files.size)
    progress(scan)
    // Keep a complete cached listing visible while validating it.
    val partial: ((Map<Int, LibrarySong>) -> Unit)? = if (displayed) null else { batch -> publish(batch.values.toList()) }
    val songs = scanMusicTags(files.size, partial) { index ->
        val song = files[index]
        val file = song.file
        val row = old[song.folder.sourceId to file.path.toString()]
        val cached = row?.takeIf { it.matches(song) }
            ?.let { runCatching { it.toSong(song.label).tags }.getOrNull() }
            ?.takeUnless { it == MusicTags() }
        song.copy(tags = cached ?: song.probe(key.charset)).also { scan.advance() }
    }
    currentCoroutineContext().ensureActive()
    publish(songs)
    if (complete) {
        val rows = songs.map { it.toEntity(stamp) }
        if (rows != saved || rows.isEmpty()) dao.replace(rows)
    }
}
