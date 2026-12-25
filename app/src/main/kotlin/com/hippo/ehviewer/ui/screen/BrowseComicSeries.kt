package com.hippo.ehviewer.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ehviewer.core.model.BaseGalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.library.BrowseContentMode
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseFolderSections
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.BrowseVisibility
import com.hippo.ehviewer.library.CatalogCaption
import com.hippo.ehviewer.library.ComicCandidate
import com.hippo.ehviewer.library.ComicInfo
import com.hippo.ehviewer.library.LOCAL_FOLDER_TOKEN
import com.hippo.ehviewer.library.MAX_COMIC_INFO
import com.hippo.ehviewer.library.ReaderGalleryPlaylist
import com.hippo.ehviewer.library.ReaderGalleryPlaylist.Item
import com.hippo.ehviewer.library.SMB_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.SMB_FOLDER_TOKEN
import com.hippo.ehviewer.library.WEBDAV_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.library.cbzComicInfo
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.parseComicInfo
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.BrowseFolderGalleryGridItem
import com.hippo.ehviewer.ui.main.BrowseFolderGalleryRow
import com.hippo.ehviewer.ui.main.BrowseOverflowActions
import com.hippo.ehviewer.ui.navToReader
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.child
import com.hippo.ehviewer.ui.player.discBytes
import com.hippo.ehviewer.ui.player.discTrack
import com.ramcosta.composedestinations.navigation.DestinationsNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ComicSeries(val name: String, val chapters: List<Pair<Long, Item>>, val details: String = "")

private val chapterCaptionCache = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<Pair<BrowseFolderId, String>, Pair<Long, CatalogCaption>>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<BrowseFolderId, String>, Pair<Long, CatalogCaption>>) = size > 2048
    },
)

internal fun <T : BrowseVisibility> withMetadataCaptions(
    folder: BrowseFolderId?,
    render: @Composable (T, Boolean, Boolean, Modifier) -> Unit,
): @Composable (T, Boolean, Boolean, Modifier) -> Unit = { entry, grid, fromSearch, modifier ->
    val caption = if (grid) (entry as? BrowseEntryRemote)?.caption ?: chapterCaption(folder, entry) else null
    if (caption != null && caption.music == null && !caption.musicAlbum && !caption.musicArtist) {
        androidx.compose.runtime.CompositionLocalProvider(com.hippo.ehviewer.ui.main.LocalCatalogCaption provides caption) {
            render(entry, grid, fromSearch, modifier)
        }
    } else {
        render(entry, grid, fromSearch, modifier)
    }
}

private fun chapterCaption(folder: BrowseFolderId?, entry: BrowseVisibility): CatalogCaption? {
    if (folder == null) return null
    val modified = when (entry) {
        is BrowseEntryRemote -> entry.lastModifiedMs
        is BrowseEntry -> entry.lastModifiedMs
        else -> return null
    }
    val path = when (entry) {
        is BrowseEntry.FolderGallery -> entry.relativeName
        is BrowseEntry.ArchiveGallery -> entry.path.name
        is BrowseEntryRemote.FolderGallery -> entry.relativeName
        is BrowseEntryRemote.ArchiveGallery -> entry.fileName
        else -> return null
    }
    val (stamp, caption) = chapterCaptionCache[folder to path] ?: return null
    return caption.takeIf { stamp == modified || modified == 0L }
}

private val comicMetadata = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<Pair<String, ComicCandidate>, ComicInfo>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, ComicCandidate>, ComicInfo>) = size > 2048
    },
)

private fun InternalVideoSource.readComicInfo(candidate: ComicCandidate): ComicInfo? {
    val key = identity to candidate
    if (candidate.modified > 0) comicMetadata[key]?.let { return it }
    val xml = candidate.xml
    val file = if (xml == null) this else child(xml)
    val bytes = file.discTrack().open(readahead = false).use { source ->
        if (xml == null) {
            source.cbzComicInfo() ?: return null
        } else {
            if (source.size !in 1L..MAX_COMIC_INFO.toLong()) return null
            source.discBytes(0, source.size.toInt())
        }
    }
    return parseComicInfo(bytes)?.also { if (candidate.modified > 0) comicMetadata[key] = it }
}

private fun chapter(
    folder: BrowseFolderId,
    source: InternalVideoSource,
    relative: String,
    candidate: ComicCandidate,
    info: ComicInfo,
): Pair<Long, Item> {
    val archive = candidate.xml == null
    val id = folder.sourceId
    val local = source is InternalVideoSource.Local
    val smb = source is InternalVideoSource.Smb
    val number = info.number.ifBlank { candidate.name }
    val modified = candidate.modified
    if (source is InternalVideoSource.Local && archive) {
        return stableGalleryId(0, "local-archive:${source.path}") to Item.Archive(source.path, number, modified)
    }
    val (token, prefix) = when {
        local -> LOCAL_FOLDER_TOKEN to ""
        smb && archive -> SMB_ARCHIVE_TOKEN to "smba:"
        smb -> SMB_FOLDER_TOKEN to "smb:"
        archive -> WEBDAV_ARCHIVE_TOKEN to "dava:"
        else -> WEBDAV_FOLDER_TOKEN to "webdav:"
    }
    val gid = stableGalleryId(id, prefix + relative)
    val gallery = BaseGalleryInfo(
        gid = gid,
        token = token,
        title = info.title.ifBlank { candidate.name },
        uploader = "$id\u0000$relative",
        category = when {
            local -> 0
            archive -> 1
            smb -> 2
            else -> 3
        },
    )
    val item = when (source) {
        is InternalVideoSource.Local -> Item.LocalFolder(source.path, gallery, emptyList(), number, modified)
        is InternalVideoSource.Smb -> if (archive) Item.SmbStreamArchive(id, relative, gallery, number, modified) else Item.SmbFolder(id, relative, emptyList(), gallery, number, modified)
        is InternalVideoSource.WebDav -> if (archive) Item.WebDavStreamArchive(id, relative, gallery, number, modified) else Item.WebDavFolder(id, relative, emptyList(), gallery, number, modified)
    }
    return gid to item
}

private suspend fun scanSeries(folder: BrowseFolderId, path: String, root: InternalVideoSource, candidates: List<ComicCandidate>): ComicSeries? {
    var series = ""
    val metadata = linkedMapOf<ComicCandidate, ComicInfo>()
    val chapters = candidates.map { candidate ->
        currentCoroutineContext().ensureActive()
        val source = root.child(candidate.name)
        val info = source.readComicInfo(candidate) ?: return null
        metadata[candidate] = info
        if (info.series.isNotBlank()) {
            if (series.isNotEmpty() && !series.equals(info.series, true)) return null
            series = info.series
        }
        val relative = listOf(folder.relativePath, path, candidate.name).filter { it.isNotBlank() && it != "." }.joinToString("/")
        chapter(folder, source, relative, candidate, info)
    }.sortedWith { a, b -> naturalCompare(a.second.sortName, b.second.sortName) }
    val title = series.ifBlank { path }
    val parent = folder.copy(relativePath = listOf(folder.relativePath, path).filter { it.isNotBlank() && it != "." }.joinToString("/"))
    for ((file, info) in metadata) {
        val details = listOf(info.writer, title, info.number.takeIf(String::isNotBlank)?.let { "#$it" }.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
        chapterCaptionCache[parent to file.name] = file.modified to CatalogCaption(info.title.ifBlank { file.name }, details)
    }
    val writers = metadata.values.map { it.writer }.filter(String::isNotBlank).distinct().joinToString(", ")
    val numbers = metadata.values.map { it.number }.filter(String::isNotBlank).sortedWith(::naturalCompare)
    val range = listOfNotNull(numbers.firstOrNull(), numbers.lastOrNull()).distinct().joinToString("–") { "#$it" }
    return ComicSeries(title, chapters, listOf(writers, range).filter(String::isNotBlank).joinToString(" · "))
}

@Composable
internal fun <T : BrowseVisibility> rememberComicSeries(
    entries: List<T>,
    folder: BrowseFolderId?,
    mode: BrowseContentMode,
    enabled: Boolean,
    showHidden: Boolean,
    hiddenKeys: Set<String>,
): Map<String, ComicSeries> {
    if (!enabled || folder == null || (mode != BrowseContentMode.Auto && mode != BrowseContentMode.Galleries && mode != BrowseContentMode.Media)) return emptyMap()
    var result by remember(folder, entries, showHidden, hiddenKeys) { mutableStateOf(emptyMap<String, ComicSeries>()) }
    LaunchedEffect(folder, entries, showHidden, hiddenKeys) {
        for (entry in entries) {
            if (!showHidden && entry.isHidden) continue
            val files = when (entry) {
                is BrowseEntry.Directory -> entry.comicCandidates
                is BrowseEntryRemote.Directory -> entry.comicCandidates
                else -> continue
            }
            if (files.isEmpty()) continue
            val path = entry.pathInFolder() ?: continue
            val visible = if (showHidden) files else files.filterNot { it.hidden || BrowseManualHidePersist.isHiddenUnderFolder(folder, "$path/${it.name}", hiddenKeys) }
            if (visible.isEmpty()) continue
            val relative = listOf(folder.relativePath, path).filter(String::isNotBlank).joinToString("/")
            val root = when (folder.kind) {
                BrowseFolderId.Kind.Local -> InternalVideoSource.Local((entry as BrowseEntry.Directory).path.toString())
                BrowseFolderId.Kind.Smb -> InternalVideoSource.Smb(folder.sourceId, relative)
                BrowseFolderId.Kind.WebDav -> InternalVideoSource.WebDav(folder.sourceId, relative)
            }
            val series = try {
                withContext(Dispatchers.IO) { scanSeries(folder, path, root, visible) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            } ?: continue
            result = result + (path to series)
        }
    }
    return result
}

internal fun <T : BrowseVisibility> BrowseFolderSections<T>.withComics(entries: List<T>, comics: Map<String, ComicSeries>): BrowseFolderSections<T> {
    if (comics.isEmpty()) return this
    val bundles = entries.filter { (it is BrowseEntry.Directory || it is BrowseEntryRemote.Directory) && it.pathInFolder() in comics }
    return copy(
        directories = directories - bundles.toSet(),
        galleries = galleries.filterNot {
            val path = when (it) {
                is BrowseEntry.FolderGallery -> it.relativeName
                is BrowseEntryRemote.FolderGallery -> it.relativeName
                else -> return@filterNot false
            }
            path.substringBefore('/') in comics
        } + bundles,
    )
}

@Composable
context(_: DestinationsNavigator)
internal fun ComicCell(
    series: ComicSeries,
    grid: Boolean,
    modifier: Modifier,
    cover: BrowseCover?,
    modified: Long,
    overflow: BrowseOverflowActions?,
    enter: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val open: () -> Unit = {
        scope.launch {
            val last = EhDB.lastOpened(series.chapters.map { it.first })
            val item = (series.chapters.firstOrNull { it.first == last } ?: series.chapters.first()).second
            ReaderGalleryPlaylist.set(series.chapters.map { it.second })
            navToReader(with(ReaderGalleryPlaylist) { item.toArgs() })
        }
    }
    if (grid) {
        androidx.compose.runtime.CompositionLocalProvider(com.hippo.ehviewer.ui.main.LocalCatalogCaption provides CatalogCaption(series.name, series.details)) {
            BrowseFolderGalleryGridItem(series.name, series.chapters.size, open, modifier, cover, onLongClick = enter, overflow = overflow)
        }
    } else {
        BrowseFolderGalleryRow(series.name, series.chapters.size, open, modifier, cover, onLongClick = enter, overflow = overflow, lastModifiedMs = modified, typeLabel = "Comic", showPages = false)
    }
}
