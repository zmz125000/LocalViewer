package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo.Companion.NOT_FAVORITED
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.reader.ReaderScreenArgs
import com.hippo.ehviewer.ui.screen.BrowseSortMode
import com.hippo.ehviewer.ui.screen.sortedForBrowseFolderUi
import kotlin.random.Random

/**
 * Sibling gallery sort order for reader prev/next and slideshow gallery hopping.
 */
enum class ReaderGallerySortMode(val prefValue: Int) {
    NAME(0),
    DATE(1),
    RANDOM(2),
    FOLDER_LISTING(3),
    ;

    val hasDirection: Boolean
        get() = this == NAME || this == DATE

    companion object {
        fun fromPref(value: Int): ReaderGallerySortMode = entries.firstOrNull { it.prefValue == value } ?: NAME
    }
}

/**
 * Sort sibling galleries according to [mode] and [ascending].
 *
 * - [ReaderGallerySortMode.FOLDER_LISTING]: keeps the collected folder/library listing order
 *   when [hasFolderListing] is true; otherwise falls back to ascending natural name order.
 * - [ReaderGallerySortMode.NAME]: natural name order (ascending or descending).
 * - [ReaderGallerySortMode.DATE]: modified timestamp order with natural name tie-break.
 * - [ReaderGallerySortMode.RANDOM]: deterministic shuffle using [randomSeed] so prev/next
 *   walks a consistent random sequence during a session.
 */
internal fun <T> sortGallerySiblings(
    items: List<T>,
    mode: ReaderGallerySortMode,
    ascending: Boolean,
    nameOf: (T) -> String,
    dateOf: (T) -> Long,
    randomSeed: Long,
    hasFolderListing: Boolean,
): List<T> {
    if (items.size < 2) return items
    return when (mode) {
        ReaderGallerySortMode.FOLDER_LISTING -> {
            if (hasFolderListing) {
                items
            } else {
                items.sortedWith { a, b -> naturalCompare(nameOf(a), nameOf(b)) }
            }
        }
        ReaderGallerySortMode.NAME -> {
            val cmp = Comparator<T> { a, b -> naturalCompare(nameOf(a), nameOf(b)) }
            items.sortedWith(if (ascending) cmp else cmp.reversed())
        }
        ReaderGallerySortMode.DATE -> {
            val cmp = Comparator<T> { a, b ->
                val byDate = dateOf(a).compareTo(dateOf(b))
                if (byDate != 0) byDate else naturalCompare(nameOf(a), nameOf(b))
            }
            items.sortedWith(if (ascending) cmp else cmp.reversed())
        }
        ReaderGallerySortMode.RANDOM -> items.shuffled(Random(randomSeed))
    }
}

/**
 * Ordered gallery list for double-tap prev/next in the reader.
 *
 * Filesystem parent siblings often fail when Library shows a flat scan of many
 * galleries under different paths, or Browse shows many lazy galleries that are
 * not the only child of the same parent folder. Call [set] when opening a reader
 * from a list UI so navigation matches what the user saw.
 */
object ReaderGalleryPlaylist {
    sealed interface Item {
        val sortName: String
        val lastModifiedMs: Long

        data class LocalFolder(
            val path: String,
            val info: BaseGalleryInfo? = null,
            val imageNames: List<String> = emptyList(),
            override val sortName: String = info?.title ?: path.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item

        data class SmbFolder(
            val sourceId: Long,
            val remoteDir: String,
            val imageNames: List<String>,
            val info: BaseGalleryInfo? = null,
            override val sortName: String = info?.title ?: remoteDir.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item

        data class WebDavFolder(
            val sourceId: Long,
            val remoteDir: String,
            val imageNames: List<String>,
            val info: BaseGalleryInfo? = null,
            override val sortName: String = info?.title ?: remoteDir.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item

        data class Archive(
            val path: String,
            override val sortName: String = path.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item

        /** On-device zip/cbz opened as a gallery (zip-as-dir). */
        data class LocalZipFolder(
            val zipPath: String,
            val innerRel: String,
            val imageNames: List<String>,
            val info: BaseGalleryInfo? = null,
            override val sortName: String = info?.title ?: innerRel.substringAfterLast('/').ifEmpty { zipPath.substringAfterLast('/') },
            override val lastModifiedMs: Long = 0L,
        ) : Item

        /** SMB archive or document (ZIP/TAR stream, solid RAR/7z, PDF/EPUB). */
        data class SmbStreamArchive(
            val sourceId: Long,
            val remotePath: String,
            val info: BaseGalleryInfo? = null,
            override val sortName: String = info?.title ?: remotePath.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item

        /** WebDAV archive or document (ZIP/TAR stream, solid RAR/7z, PDF/EPUB). */
        data class WebDavStreamArchive(
            val sourceId: Long,
            val remotePath: String,
            val info: BaseGalleryInfo? = null,
            override val sortName: String = info?.title ?: remotePath.substringAfterLast('/'),
            override val lastModifiedMs: Long = 0L,
        ) : Item
    }

    @Volatile
    private var items: List<Item> = emptyList()

    @Volatile
    internal var randomSeed: Long = Random.nextLong()
        private set

    fun reshuffleRandom() {
        randomSeed = Random.nextLong()
    }

    fun clear() {
        items = emptyList()
    }

    fun set(list: List<Item>) {
        items = list
        reshuffleRandom()
    }

    fun setFromLibrary(galleries: List<LocalGalleryEntity>) {
        items = galleries.map { g ->
            if (g.kind == LOCAL_GALLERY_KIND_ARCHIVE) {
                Item.Archive(g.contentPath, sortName = g.title, lastModifiedMs = g.mtime)
            } else {
                val zip = ZipPaths.parseGallery(g.contentPath)
                if (zip != null) {
                    val (zipAbs, inner) = zip
                    Item.LocalZipFolder(zipAbs, inner, emptyList(), g.toBaseGalleryInfo(), sortName = g.title, lastModifiedMs = g.mtime)
                } else {
                    Item.LocalFolder(g.contentPath, g.toBaseGalleryInfo(), sortName = g.title, lastModifiedMs = g.mtime)
                }
            }
        }
        reshuffleRandom()
    }

    fun setFromLocalBrowse(
        rootId: Long,
        parentPath: String,
        parentRelative: String,
        entries: List<BrowseEntry>,
    ) {
        val sortedEntries = entries.sortedForBrowseFolderUi(
            mode = BrowseSortMode.fromPref(Settings.browseSortMode.value),
            ascending = Settings.browseSortAscending.value,
            nameOf = { it.name },
            dateOf = { it.lastModifiedMs },
            sizeOf = { it.size },
            pinToFront = { it is BrowseEntry.FolderGallery && it.path.toString() == parentPath },
        )
        items = sortedEntries.mapNotNull { e ->
            when (e) {
                is BrowseEntry.FolderGallery -> {
                    zipAsDirPlaylistItem(rootId, parentRelative, e)
                        ?: run {
                            val rel = when {
                                parentRelative.isEmpty() && e.path.toString() == parentPath -> ""
                                parentRelative.isEmpty() -> e.name
                                e.path.toString() == parentPath -> parentRelative
                                else -> "$parentRelative/${e.name}"
                            }
                            val normRel = rel.trim('/').let { if (it == "." || it.isEmpty()) "" else it }
                            // Same identity as FolderBrowser openFolderGallery / history record.
                            val info = BaseGalleryInfo(
                                gid = stableGalleryId(rootId, rel.ifEmpty { "." }),
                                token = LOCAL_FOLDER_TOKEN,
                                title = e.name,
                                pages = if (e.pageCountCapped) 0 else e.pageCount,
                                favoriteSlot = NOT_FAVORITED,
                                rating = -1f,
                                thumbKey = e.coverPath?.toString(),
                                uploader = "$rootId\u0000$normRel",
                                category = 0,
                            )
                            val names = if (e.pageCountCapped) {
                                emptyList()
                            } else {
                                FolderGalleryIndex.namesFromLocalParent(
                                    rootId = rootId,
                                    parentPath = parentPath,
                                    parentRelative = parentRelative,
                                    galleryDir = normRel,
                                ).orEmpty()
                            }
                            Item.LocalFolder(e.path.toString(), info, names, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                        }
                }
                is BrowseEntry.ArchiveGallery -> Item.Archive(e.path.toString(), sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                is BrowseEntry.RegularFile -> {
                    if (!isEbookFileName(e.name) && !isEbookFileName(e.path.name)) {
                        return@mapNotNull null
                    }
                    Item.Archive(e.path.toString(), sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntry.Directory,
                is BrowseEntry.VideoFile,
                -> null
            }
        }
        reshuffleRandom()
    }

    fun setFromSmbBrowse(
        sourceId: Long,
        parentRelative: String,
        entries: List<BrowseEntryRemote>,
    ) {
        val sortedEntries = entries.sortedForBrowseFolderUi(
            mode = BrowseSortMode.fromPref(Settings.browseSortMode.value),
            ascending = Settings.browseSortAscending.value,
            nameOf = { it.name },
            dateOf = { it.lastModifiedMs },
            sizeOf = { it.size },
            pinToFront = { it is BrowseEntryRemote.FolderGallery && it.relativeName.isEmpty() },
        )
        items = sortedEntries.mapNotNull { e ->
            when (e) {
                is BrowseEntryRemote.FolderGallery -> {
                    val remote = if (e.relativeName.isEmpty()) {
                        parentRelative
                    } else if (parentRelative.isEmpty()) {
                        e.relativeName
                    } else {
                        "$parentRelative/${e.relativeName}"
                    }.trim('/')
                    val coverKey = LocalHistory.zipOrRemoteThumbKey(
                        sourceId = sourceId,
                        listedDir = parentRelative,
                        relativeName = e.relativeName,
                        coverFileName = e.coverFileName,
                        smb = true,
                    )
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "smb:$remote"),
                        token = SMB_FOLDER_TOKEN,
                        title = e.name,
                        pages = if (e.pageCountCapped) 0 else e.pageCount,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = coverKey,
                        uploader = "$sourceId\u0000$remote",
                        category = 2,
                    )
                    val names = if (e.pageCountCapped) emptyList() else e.imageFileNames
                    Item.SmbFolder(sourceId, remote, names, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.ArchiveGallery -> {
                    // Stream ZIP/TAR, solid RAR/7z, PDF/EPUB, and every ebook
                    // (mobi/azw/azw3/fb2 are galleries; txt stays a regular file).
                    if (!isSiblingHopArchive(e.fileName, e.name)) {
                        return@mapNotNull null
                    }
                    val remote = joinRemoteArchivePath(
                        parentRelative,
                        e.parentRelativeName,
                        e.fileName,
                    ).trim('/')
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "smba:$remote"),
                        token = SMB_ARCHIVE_TOKEN,
                        title = e.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = HistoryThumbKey.smbArchive(sourceId, remote),
                        uploader = "$sourceId\u0000$remote",
                        category = 1,
                    )
                    Item.SmbStreamArchive(sourceId, remote, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.RegularFile -> {
                    if (!isEbookFileName(e.fileName) && !isEbookFileName(e.name)) {
                        return@mapNotNull null
                    }
                    val remote = joinRemoteArchivePath(parentRelative, "", e.fileName).trim('/')
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "smba:$remote"),
                        token = SMB_ARCHIVE_TOKEN,
                        title = e.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = HistoryThumbKey.smbArchive(sourceId, remote),
                        uploader = "$sourceId\u0000$remote",
                        category = 1,
                    )
                    Item.SmbStreamArchive(sourceId, remote, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.Directory,
                is BrowseEntryRemote.VideoFile,
                -> null
            }
        }
        reshuffleRandom()
    }

    fun setFromWebDavBrowse(
        sourceId: Long,
        parentRelative: String,
        entries: List<BrowseEntryRemote>,
    ) {
        val sortedEntries = entries.sortedForBrowseFolderUi(
            mode = BrowseSortMode.fromPref(Settings.browseSortMode.value),
            ascending = Settings.browseSortAscending.value,
            nameOf = { it.name },
            dateOf = { it.lastModifiedMs },
            sizeOf = { it.size },
            pinToFront = { it is BrowseEntryRemote.FolderGallery && it.relativeName.isEmpty() },
        )
        items = sortedEntries.mapNotNull { e ->
            when (e) {
                is BrowseEntryRemote.FolderGallery -> {
                    val remote = if (e.relativeName.isEmpty()) {
                        parentRelative
                    } else if (parentRelative.isEmpty()) {
                        e.relativeName
                    } else {
                        "$parentRelative/${e.relativeName}"
                    }.trim('/')
                    val coverKey = LocalHistory.zipOrRemoteThumbKey(
                        sourceId = sourceId,
                        listedDir = parentRelative,
                        relativeName = e.relativeName,
                        coverFileName = e.coverFileName,
                        smb = false,
                    )
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "webdav:$remote"),
                        token = WEBDAV_FOLDER_TOKEN,
                        title = e.name,
                        pages = if (e.pageCountCapped) 0 else e.pageCount,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = coverKey,
                        uploader = "$sourceId\u0000$remote",
                        category = 3,
                    )
                    val names = if (e.pageCountCapped) emptyList() else e.imageFileNames
                    Item.WebDavFolder(sourceId, remote, names, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.ArchiveGallery -> {
                    if (!isSiblingHopArchive(e.fileName, e.name)) {
                        return@mapNotNull null
                    }
                    val remote = joinRemoteArchivePath(
                        parentRelative,
                        e.parentRelativeName,
                        e.fileName,
                    ).trim('/')
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "dava:$remote"),
                        token = WEBDAV_ARCHIVE_TOKEN,
                        title = e.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = HistoryThumbKey.webdavArchive(sourceId, remote),
                        uploader = "$sourceId\u0000$remote",
                        category = 1,
                    )
                    Item.WebDavStreamArchive(sourceId, remote, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.RegularFile -> {
                    if (!isEbookFileName(e.fileName) && !isEbookFileName(e.name)) {
                        return@mapNotNull null
                    }
                    val remote = joinRemoteArchivePath(parentRelative, "", e.fileName).trim('/')
                    val info = BaseGalleryInfo(
                        gid = stableGalleryId(sourceId, "dava:$remote"),
                        token = WEBDAV_ARCHIVE_TOKEN,
                        title = e.name,
                        pages = 0,
                        favoriteSlot = NOT_FAVORITED,
                        rating = -1f,
                        thumbKey = HistoryThumbKey.webdavArchive(sourceId, remote),
                        uploader = "$sourceId\u0000$remote",
                        category = 1,
                    )
                    Item.WebDavStreamArchive(sourceId, remote, info, sortName = e.name, lastModifiedMs = e.lastModifiedMs)
                }
                is BrowseEntryRemote.Directory,
                is BrowseEntryRemote.VideoFile,
                -> null
            }
        }
        reshuffleRandom()
    }

    fun keyOf(args: ReaderScreenArgs): String? = when (args) {
        is ReaderScreenArgs.LocalFolder -> "local:${args.path}"
        is ReaderScreenArgs.LocalZipFolder ->
            "zip:${args.zipPath}|${args.innerRel.trim('/')}"
        is ReaderScreenArgs.SmbFolder -> "smb:${args.sourceId}:${args.remoteDir.trim('/')}"
        is ReaderScreenArgs.WebDavFolder -> "webdav:${args.sourceId}:${args.remoteDir.trim('/')}"
        is ReaderScreenArgs.Archive -> "archive:${args.path}"
        is ReaderScreenArgs.SmbStreamArchive -> "smba:${args.sourceId}:${args.remotePath.trim('/')}"
        is ReaderScreenArgs.WebDavStreamArchive -> "dava:${args.sourceId}:${args.remotePath.trim('/')}"
        is ReaderScreenArgs.LocalImageList -> null
    }

    private fun keyOf(item: Item): String = when (item) {
        is Item.LocalFolder -> "local:${item.path}"
        is Item.LocalZipFolder -> "zip:${item.zipPath}|${item.innerRel.trim('/')}"
        is Item.SmbFolder -> "smb:${item.sourceId}:${item.remoteDir.trim('/')}"
        is Item.WebDavFolder -> "webdav:${item.sourceId}:${item.remoteDir.trim('/')}"
        is Item.Archive -> "archive:${item.path}"
        is Item.SmbStreamArchive -> "smba:${item.sourceId}:${item.remotePath.trim('/')}"
        is Item.WebDavStreamArchive -> "dava:${item.sourceId}:${item.remotePath.trim('/')}"
    }

    internal fun Item.toArgs(): ReaderScreenArgs = when (this) {
        is Item.LocalFolder -> ReaderScreenArgs.LocalFolder(
            path,
            page = -1,
            info = info,
            imageNames = imageNames,
        )
        is Item.LocalZipFolder -> ReaderScreenArgs.LocalZipFolder(
            zipPath,
            innerRel,
            imageNames,
            page = -1,
            info = info,
        )
        is Item.SmbFolder -> ReaderScreenArgs.SmbFolder(sourceId, remoteDir, imageNames, page = -1, info = info)
        is Item.WebDavFolder -> ReaderScreenArgs.WebDavFolder(sourceId, remoteDir, imageNames, page = -1, info = info)
        is Item.Archive -> ReaderScreenArgs.Archive(path, page = -1, info = null)
        is Item.SmbStreamArchive -> ReaderScreenArgs.SmbStreamArchive(sourceId, remotePath, page = -1, info = info)
        is Item.WebDavStreamArchive -> ReaderScreenArgs.WebDavStreamArchive(sourceId, remotePath, page = -1, info = info)
    }

    private fun zipAsDirPlaylistItem(
        rootId: Long,
        parentRelative: String,
        e: BrowseEntry.FolderGallery,
    ): Item.LocalZipFolder? {
        if (!Settings.browseZipAsDir.value || !isZipArchiveFileName(e.path.name)) return null
        val zipSeg = ZipAsDirListing.zipFileSegment(e.relativeName, e.path.name) ?: e.path.name
        val inner = ZipAsDirListing.zipInnerPrefix(e.relativeName)
        val zipRel = when {
            parentRelative.isEmpty() -> zipSeg
            else -> "${parentRelative.trimEnd('/')}/$zipSeg"
        }
        val histRel = if (inner.isEmpty()) zipRel else "$zipRel|$inner"
        val info = BaseGalleryInfo(
            gid = stableGalleryId(rootId, "zip:$histRel"),
            token = LOCAL_FOLDER_TOKEN,
            title = e.name,
            pages = if (e.pageCountCapped) 0 else e.pageCount,
            favoriteSlot = NOT_FAVORITED,
            rating = -1f,
            thumbKey = e.coverPath?.toString(),
            uploader = "$rootId\u0000$histRel",
            category = 0,
        )
        return Item.LocalZipFolder(
            e.path.toString(),
            inner,
            emptyList(),
            info,
            sortName = e.name,
            lastModifiedMs = e.lastModifiedMs,
        )
    }

    private fun orderedItems(): List<Item> = sortGallerySiblings(
        items = items,
        mode = ReaderGallerySortMode.fromPref(Settings.readerGallerySortMode.value),
        ascending = Settings.readerGallerySortAscending.value,
        nameOf = { it.sortName },
        dateOf = { it.lastModifiedMs },
        randomSeed = randomSeed,
        hasFolderListing = true,
    )

    /**
     * Adjacent item in the playlist, or null if no playlist / only one entry / unknown current.
     */
    fun sibling(args: ReaderScreenArgs, next: Boolean): ReaderScreenArgs? {
        val list = orderedItems()
        if (list.size < 2) return null
        val key = keyOf(args) ?: return null
        val idx = list.indexOfFirst { keyOf(it) == key }
        if (idx < 0) return null
        val target = list.getOrNull(if (next) idx + 1 else idx - 1) ?: return null
        return target.toArgs()
    }

    /**
     * Slideshow next gallery inside this playlist.
     * Ebooks are skipped. The list wraps when more than one gallery remains.
     * [SlideshowHop.RepeatSelf] when this gallery is the only one left.
     * [SlideshowHop.Unresolved] when the playlist does not contain [args].
     */
    internal fun slideshowHop(args: ReaderScreenArgs): SlideshowHop {
        val list = orderedItems()
        if (list.isEmpty()) return SlideshowHop.Unresolved
        val key = keyOf(args) ?: return SlideshowHop.Unresolved
        val idx = list.indexOfFirst { keyOf(it) == key }
        if (idx < 0) return SlideshowHop.Unresolved
        val target = pickSlideshowSiblingIndex(list.size, idx, next = true) { isSlideshowEbook(list[it]) }
            ?: return SlideshowHop.RepeatSelf
        return SlideshowHop.Open(list[target].toArgs().startingAtFirstPage())
    }

    private fun isSlideshowEbook(item: Item): Boolean = when (item) {
        is Item.Archive -> isEbookFileName(item.path)
        is Item.SmbStreamArchive -> isEbookFileName(item.remotePath)
        is Item.WebDavStreamArchive -> isEbookFileName(item.remotePath)
        else -> false
    }
}

internal sealed interface SlideshowHop {
    data class Open(val args: ReaderScreenArgs) : SlideshowHop
    data object RepeatSelf : SlideshowHop
    data object Unresolved : SlideshowHop
}
