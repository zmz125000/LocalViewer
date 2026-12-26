package com.hippo.ehviewer.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.ehviewer.core.files.metadataOrNull
import com.ehviewer.core.i18n.R
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.library.BrowseEntry
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.joinRemoteArchivePath
import com.hippo.ehviewer.library.libraryImageFileId
import com.hippo.ehviewer.library.libraryVideoFileId
import com.hippo.ehviewer.library.libraryVideoFolderId
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.stableGalleryId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class LastOpenedMode(val value: Int, val label: Int) {
    Off(0, R.string.settings_square_grid_off),
    Recents(1, R.string.browse_recent),
    Top(2, R.string.browse_last_opened_top),
}

internal fun lastOpenedPreference(server: Boolean) = if (server) Settings.serverLastOpened else Settings.browseLastOpened

internal fun lastOpenedMode(value: Int, previous: Boolean): LastOpenedMode = LastOpenedMode.entries.firstOrNull { it.value == value } ?: if (previous) LastOpenedMode.Recents else LastOpenedMode.Off

@Composable
internal fun rememberLastOpened(server: Boolean = false): LastOpenedMode {
    val mode by lastOpenedPreference(server).collectAsState()
    val previous by Settings.browseRecentOpen.collectAsState()
    return lastOpenedMode(mode, previous)
}

/**
 * Folder currently listed, for matching HISTORY gids of its direct items.
 * [zipInnerRel] null means a real directory; non-null (including "") is zip-as-dir browse.
 */
data class LocalBrowseRecentContext(
    val rootId: Long,
    val relativePath: String,
    val zipInnerRel: String?,
    val zipAsDir: Boolean,
)

/** Items in [entries] that have a history time, newest first. Does not remove them from [entries]. */
fun <T> recentBrowseEntries(
    entries: List<T>,
    historyTimeByGid: Map<Long, Long>,
    gidsOf: (T) -> List<Long>,
    nameOf: (T) -> String,
): List<T> = browseRecency(LastOpenedMode.Recents, entries, historyTimeByGid, gidsOf, nameOf).recent

internal const val RECENT_TOP_MIN_SIZE = 10
internal const val SERVER_RECENT_MIN_SIZE = 5
internal const val SERVER_ROOT_RECENT_MIN_SIZE = 15

internal class BrowseRecency<T>(val recent: List<T> = emptyList(), val times: Map<T, Long> = emptyMap()) {
    // A stable second pass preserves the folder sort for equal or missing timestamps.
    fun <E : T> order(rows: List<E>, sectionSize: Int = rows.size): List<E> = if (sectionSize <= RECENT_TOP_MIN_SIZE || times.isEmpty()) rows else rows.sortedByDescending { times[it] ?: 0L }
}

internal fun <T> browseRecency(
    mode: LastOpenedMode,
    entries: List<T>,
    historyTimeByGid: Map<Long, Long>,
    gidsOf: (T) -> List<Long>,
    nameOf: (T) -> String,
    minRecentEntries: Int = 0,
    recentSectionSize: Int? = null,
    createdAt: (T) -> Long = { 0L },
): BrowseRecency<T> {
    if (mode == LastOpenedMode.Off || entries.isEmpty()) return BrowseRecency()
    val now = System.currentTimeMillis()
    val times = buildMap {
        for (entry in entries) {
            val time = gidsOf(entry).maxOfOrNull { historyTimeByGid[it] ?: 0L } ?: 0L
            val fresh = if (mode == LastOpenedMode.Recents) createdAt(entry) else 0L
            val recent = maxOf(time, fresh.takeIf { it in (now - 86_400_000L + 1)..now } ?: 0L)
            if (recent > 0L) put(entry, recent)
        }
    }
    if (mode == LastOpenedMode.Top) return BrowseRecency(times = times)
    if ((recentSectionSize ?: times.size) <= minRecentEntries) return BrowseRecency()
    return BrowseRecency(
        recent = times.keys.sortedWith { a, b ->
            val byTime = times.getValue(b).compareTo(times.getValue(a))
            if (byTime != 0) byTime else naturalCompare(nameOf(a), nameOf(b))
        },
    )
}

@Composable
internal fun rememberLocalCreationTimes(entries: List<BrowseEntry>, enabled: Boolean): Map<BrowseEntry, Long> {
    val times by produceState(emptyMap<BrowseEntry, Long>(), entries, enabled) {
        value = if (!enabled) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                entries.filterNot { it.virtual || it is BrowseEntry.Directory || it is BrowseEntry.FolderGallery }
                    .mapNotNull { entry ->
                        val path = when (entry) {
                            is BrowseEntry.ArchiveGallery -> entry.path
                            is BrowseEntry.VideoFile -> entry.path
                            is BrowseEntry.RegularFile -> entry.path
                            else -> return@mapNotNull null
                        }
                        val created = runCatching { path.metadataOrNull()?.createdAtMillis }.getOrNull()
                        created?.takeIf { it > 0L }?.let { entry to it }
                    }.toMap()
            }
        }
    }
    return times
}

internal fun remoteCreationTime(entry: BrowseEntryRemote): Long = if (entry.virtual || entry is BrowseEntryRemote.Directory || entry is BrowseEntryRemote.FolderGallery) 0L else entry.addedAtMs

fun localBrowseHistoryGids(entry: BrowseEntry, ctx: LocalBrowseRecentContext): List<Long> {
    val rootId = ctx.rootId
    return when (entry) {
        is BrowseEntry.Directory -> localDirectoryHistoryGids(entry, ctx)
        is BrowseEntry.FolderGallery -> localFolderGalleryHistoryGids(entry, ctx)
        is BrowseEntry.ArchiveGallery -> {
            val abs = entry.path.toString()
            val rel = localChildRel(ctx, entry.name)
            listOf(
                stableGalleryId(rootId, rel.ifEmpty { entry.name }),
                stableGalleryId(0L, "local-archive:$abs"),
                stableGalleryId(0L, "local-file:$abs"),
            )
        }
        is BrowseEntry.VideoFile -> localMediaFileHistoryGids(ctx, entry.path.toString(), video = true)
        is BrowseEntry.RegularFile ->
            localMediaFileHistoryGids(ctx, entry.path.toString(), video = isVideoFileName(entry.name))
    }.distinct()
}

fun remoteBrowseHistoryGids(
    entry: BrowseEntryRemote,
    sourceId: Long,
    relativeDir: String,
    smb: Boolean,
): List<Long> {
    val browse = if (smb) "smb-browse:" else "webdav-browse:"
    val gallery = if (smb) "smb:" else "webdav:"
    val archive = if (smb) "smba:" else "dava:"
    val file = if (smb) "smbf:" else "davf:"
    fun gid(key: String) = stableGalleryId(sourceId, key)
    fun rel(child: String) = browseHistoryRel(joinBrowseRel(relativeDir, child))
    return when (entry) {
        is BrowseEntryRemote.Directory -> {
            val r = rel(entry.relativeName.ifEmpty { entry.name })
            val album = if (!smb && entry.caption?.musicAlbum == true) ServerLocation.parse(r) else null
            listOfNotNull(
                gid(browse + r),
                gid(gallery + r),
                album?.let { gid("server-album:${it.service}:${it.id}") },
                if (entry.plexKind == PlexKind.Season) gid(file + r) else null,
            )
        }
        is BrowseEntryRemote.FolderGallery -> {
            val r = if (entry.relativeName.isEmpty()) {
                browseHistoryRel(relativeDir)
            } else {
                rel(entry.relativeName)
            }
            listOf(gid(gallery + r), gid(browse + r))
        }
        is BrowseEntryRemote.ArchiveGallery -> {
            val r = browseHistoryRel(
                joinRemoteArchivePath(relativeDir, entry.parentRelativeName, entry.fileName),
            )
            listOf(gid(archive + r), gid(file + r))
        }
        is BrowseEntryRemote.VideoFile -> listOf(gid(file + rel(entry.fileName)))
        is BrowseEntryRemote.RegularFile -> {
            val r = rel(entry.fileName)
            listOf(gid(file + r), gid(archive + r))
        }
    }
}

/**
 * History times, or null until the first read finishes.
 * Folder lists wait on this so the Recent section does not insert after scroll.
 */
@Composable
fun rememberHistoryTimeByGid(includeMusic: Boolean = false, includeHidden: Boolean = true): Map<Long, Long>? {
    val times by produceState<Map<Long, Long>?>(null, includeMusic, includeHidden) {
        EhDB.historyTimeListFlow.collect { rows ->
            value = withContext(Dispatchers.Default) {
                val times = rows.asSequence().filter { includeHidden || !it.hidden }.associateTo(HashMap()) { it.gid to it.time }
                // Album history stores the last played file as its target. Alias it for
                // individual track rows and for the group containing that track.
                if (includeMusic && times.isNotEmpty()) {
                    for ((album, _) in EhDB.musicHistory(-1, 0)) {
                        val time = times[album.gid] ?: continue
                        val file = when (val target = LocalHistory.parse(album)) {
                            is LocalHistoryTarget.LocalFile -> stableGalleryId(0L, "local-file:${target.path}")
                            is LocalHistoryTarget.SmbFile -> stableGalleryId(target.sourceId, "smbf:${target.remotePath}")
                            is LocalHistoryTarget.WebDavFile -> stableGalleryId(target.sourceId, "davf:${target.remotePath}")
                            else -> continue
                        }
                        times[file] = maxOf(time, times[file] ?: 0L)
                    }
                }
                times
            }
        }
    }
    return times
}

private fun localDirectoryHistoryGids(
    entry: BrowseEntry.Directory,
    ctx: LocalBrowseRecentContext,
): List<Long> {
    val child = entry.relativeName.ifEmpty { entry.name }
    if (ctx.zipInnerRel != null) {
        val inner = ZipAsDirListing.joinPrefix(ctx.zipInnerRel, child)
        val browseRel = browseHistoryRel(ZipAsDirListing.virtualRelativeDir(ctx.relativePath, inner))
        val galleryRel = ZipAsDirListing.historyGalleryRelative(ctx.relativePath, inner)
        return listOf(
            stableGalleryId(ctx.rootId, "browse:$browseRel"),
            stableGalleryId(ctx.rootId, "zip:$galleryRel"),
            stableGalleryId(ctx.rootId, browseRel.ifEmpty { "." }),
        )
    }
    val split = if (ctx.zipAsDir) ZipAsDirListing.splitZipBrowsePath(child) else null
    if (split != null) {
        val (zipRel, inner) = split
        val fullZip = browseHistoryRel(joinBrowseRel(ctx.relativePath, zipRel))
        val browseRel = browseHistoryRel(ZipAsDirListing.virtualRelativeDir(fullZip, inner))
        val galleryRel = ZipAsDirListing.historyGalleryRelative(fullZip, inner)
        return listOf(
            stableGalleryId(ctx.rootId, "browse:$browseRel"),
            stableGalleryId(ctx.rootId, "zip:$galleryRel"),
        )
    }
    val rel = browseHistoryRel(joinBrowseRel(ctx.relativePath, child))
    val folderKey = rel.ifEmpty { "." }
    return listOf(
        stableGalleryId(ctx.rootId, "browse:$rel"),
        stableGalleryId(ctx.rootId, folderKey),
        libraryVideoFolderId(ctx.rootId, folderKey),
    )
}

private fun localFolderGalleryHistoryGids(
    entry: BrowseEntry.FolderGallery,
    ctx: LocalBrowseRecentContext,
): List<Long> {
    if (ctx.zipInnerRel != null) {
        val inner = entry.relativeName.replace('\\', '/').trim('/')
        val histRel = ZipAsDirListing.historyGalleryRelative(ctx.relativePath, inner)
        val browseRel = browseHistoryRel(ZipAsDirListing.virtualRelativeDir(ctx.relativePath, inner))
        return listOf(
            stableGalleryId(ctx.rootId, "zip:$histRel"),
            stableGalleryId(ctx.rootId, "browse:$browseRel"),
            LocalHistory.folderGalleryGid(ctx.rootId, histRel),
        )
    }
    val child = entry.relativeName.replace('\\', '/').trim('/')
    val rel = browseHistoryRel(joinBrowseRel(ctx.relativePath, child))
    val gids = mutableListOf(
        stableGalleryId(ctx.rootId, rel.ifEmpty { "." }),
        stableGalleryId(ctx.rootId, "browse:$rel"),
        libraryVideoFolderId(ctx.rootId, rel.ifEmpty { "." }),
    )
    if (ctx.zipAsDir) {
        val zipSeg = ZipAsDirListing.zipFileSegment(entry.relativeName, entry.path.name)
        if (zipSeg != null) {
            val inner = ZipAsDirListing.zipInnerPrefix(entry.relativeName)
            val zipRel = browseHistoryRel(joinBrowseRel(ctx.relativePath, zipSeg))
            val histRel = ZipAsDirListing.historyGalleryRelative(zipRel, inner)
            gids += stableGalleryId(ctx.rootId, "zip:$histRel")
            gids += LocalHistory.folderGalleryGid(ctx.rootId, histRel)
        }
    }
    return gids
}

private fun localMediaFileHistoryGids(
    ctx: LocalBrowseRecentContext,
    absolutePath: String,
    video: Boolean,
): List<Long> {
    val name = absolutePath.replace('\\', '/').trimEnd('/').substringAfterLast('/')
    val rel = localChildRel(ctx, name)
    return buildList {
        add(stableGalleryId(0L, "local-file:$absolutePath"))
        // Ebook hop records the reader archive id. TXT is a regular file, so the
        // folder row must see that id too (PDF/FB2/MOBI already do, as archives).
        add(stableGalleryId(0L, "local-archive:$absolutePath"))
        if (video || isVideoFileName(name)) add(libraryVideoFileId(ctx.rootId, rel))
        if (isImageFileName(name)) add(libraryImageFileId(ctx.rootId, rel))
    }
}

private fun localChildRel(ctx: LocalBrowseRecentContext, child: String): String {
    if (ctx.zipInnerRel != null) {
        val inner = ZipAsDirListing.joinPrefix(ctx.zipInnerRel, child)
        return browseHistoryRel(ZipAsDirListing.virtualRelativeDir(ctx.relativePath, inner))
    }
    return browseHistoryRel(joinBrowseRel(ctx.relativePath, child))
}

private fun joinBrowseRel(parent: String, child: String): String {
    val p = parent.replace('\\', '/').trim('/')
    val c = child.replace('\\', '/').trim('/')
    return when {
        c.isEmpty() -> p
        p.isEmpty() -> c
        else -> "$p/$c"
    }
}

/** Same trim as [LocalHistory] browse relative paths (`""` / `"."` → empty). */
private fun browseHistoryRel(path: String): String = path.replace('\\', '/').trim('/').let { if (it == "." || it.isEmpty()) "" else it }
