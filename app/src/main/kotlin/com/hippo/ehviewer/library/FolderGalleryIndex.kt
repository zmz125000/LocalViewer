package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_VIDEO_FILE
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.model.GalleryInfo
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okio.Path
import okio.Path.Companion.toPath

/**
 * Resolve a complete folder-gallery page list from RAM / disk index without network.
 *
 * **Read-only** — does not write. Page names live inside [NetworkFolderIndexCache] /
 * [BrowseSession] folder listings as [BrowseEntryRemote.FolderGallery.imageFileNames]
 * (same store as the folder index; no separate gallery disk cache).
 *
 * Opening from an offline browse folder already passes [BrowseEntryRemote.FolderGallery.imageFileNames].
 * History opens with an empty name list, so the reader used to live-list the directory
 * (and the parent for next-gallery) and fail on [java.util.concurrent.TimeoutException].
 * A complete cache hit opens the same way as the folder path; missing pages stay per-page errors.
 */
object FolderGalleryIndex {
    private val _localRevision = MutableStateFlow(0L)
    val localRevision = _localRevision.asStateFlow()

    /** Replace direct image rows from the successful raw listing, retaining other folder contents. */
    fun refreshedPhotoGridListing(previous: List<BrowseEntryRemote>?, title: String, children: List<RemoteChild>): List<BrowseEntryRemote> {
        val images = children.filter { !it.isDirectory && isImageFileName(it.name) }.associateBy { it.name }
        val names = images.keys.sortedWith { a, b -> naturalCompare(a, b) }
        return mergeLibraryFolderPages(previous, title, names).map { entry ->
            if (entry is BrowseEntryRemote.RegularFile) {
                images[entry.fileName]?.let { entry.copy(size = it.size, lastModifiedMs = it.lastModifiedMs, hidden = it.hidden) } ?: entry
            } else {
                entry
            }
        }
    }

    suspend fun persistPhotoGridRefresh(
        kind: ExplorerWindows.Kind,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        children: List<RemoteChild>,
        pathAlias: Path? = null,
    ): List<BrowseEntryRemote> = withContext(NonCancellable) {
        val previous = when (kind) {
            ExplorerWindows.Kind.Local -> BrowseSession.getLocalFolderCachedListing(sourceId, relativeDir)?.entries
                ?: NetworkFolderIndexCache.loadLocal(sourceId, configKey, relativeDir)
            ExplorerWindows.Kind.Smb -> BrowseSession.getSmbListing(sourceId, relativeDir)
                ?: NetworkFolderIndexCache.loadSmb(sourceId, configKey, relativeDir)
            ExplorerWindows.Kind.WebDav -> BrowseSession.getWebDavListing(sourceId, relativeDir)
                ?: NetworkFolderIndexCache.loadWebDav(sourceId, configKey, relativeDir)
        }
        val refreshed = refreshedPhotoGridListing(previous, relativeDir.substringAfterLast('/'), children)
        val sessionCurrent = when (kind) {
            ExplorerWindows.Kind.Local -> BrowseSession.getLocalFolderCachedListing(sourceId, relativeDir)?.sessionCurrent
            ExplorerWindows.Kind.Smb -> BrowseSession.getSmbCachedListing(sourceId, relativeDir)?.sessionCurrent
            ExplorerWindows.Kind.WebDav -> BrowseSession.getWebDavCachedListing(sourceId, relativeDir)?.sessionCurrent
        } == true
        persistPhotoGridListing(kind, sourceId, configKey, relativeDir, refreshed, pathAlias, sessionCurrent)
    }

    /** Keep the self index and cached ancestor gallery rows on the same refreshed page list. */
    suspend fun persistPhotoGridListing(
        kind: ExplorerWindows.Kind,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        refreshed: List<BrowseEntryRemote>,
        pathAlias: Path? = null,
        sessionCurrent: Boolean = true,
    ): List<BrowseEntryRemote> = withContext(NonCancellable) {
        fun ram(dir: String): List<BrowseEntryRemote>? = when (kind) {
            ExplorerWindows.Kind.Local -> if (ZipAsDirListing.splitZipBrowsePath(dir) != null) {
                BrowseSession.getLocalCachedListing(BrowseSession.localZipListingKey(sourceId, dir))?.entries
            } else {
                BrowseSession.getLocalFolderCachedListing(sourceId, dir)?.entries
            }
            ExplorerWindows.Kind.Smb -> BrowseSession.getSmbListing(sourceId, dir)
            ExplorerWindows.Kind.WebDav -> BrowseSession.getWebDavListing(sourceId, dir)
        }
        fun isCurrent(dir: String): Boolean = when (kind) {
            ExplorerWindows.Kind.Local -> if (ZipAsDirListing.splitZipBrowsePath(dir) != null) {
                BrowseSession.getLocalCachedListing(BrowseSession.localZipListingKey(sourceId, dir))?.sessionCurrent
            } else {
                BrowseSession.getLocalFolderCachedListing(sourceId, dir)?.sessionCurrent
            }
            ExplorerWindows.Kind.Smb -> BrowseSession.getSmbCachedListing(sourceId, dir)?.sessionCurrent
            ExplorerWindows.Kind.WebDav -> BrowseSession.getWebDavCachedListing(sourceId, dir)?.sessionCurrent
        } == true
        fun putRam(dir: String, listing: List<BrowseEntryRemote>, alias: Path?, current: Boolean) {
            when (kind) {
                ExplorerWindows.Kind.Local -> if (ZipAsDirListing.splitZipBrowsePath(dir) != null) {
                    BrowseSession.putLocalListing(BrowseSession.localZipListingKey(sourceId, dir), listing, sessionCurrent = current)
                } else {
                    BrowseSession.putLocalFolderListing(sourceId, dir, listing, sessionCurrent = current, pathAlias = alias)
                }
                ExplorerWindows.Kind.Smb -> BrowseSession.putSmbListing(sourceId, dir, listing, sessionCurrent = current)
                ExplorerWindows.Kind.WebDav -> BrowseSession.putWebDavListing(sourceId, dir, listing, sessionCurrent = current)
            }
        }
        val stored = NetworkFolderIndexCache.savePhotoGrid(kind, sourceId, configKey, relativeDir, refreshed)
        putRam(relativeDir, stored, pathAlias, sessionCurrent)
        val gallery = normalizeGalleryRelativeDir(relativeDir)
        val names = namesFromListing(gallery, stored, gallery).orEmpty()
        var ancestor = gallery
        var alias = pathAlias
        while (ancestor.isNotEmpty()) {
            ancestor = parentRelativeOfFile(ancestor)
            alias = alias?.parent
            val previous = ram(ancestor) ?: when (kind) {
                ExplorerWindows.Kind.Local -> NetworkFolderIndexCache.loadLocal(sourceId, configKey, ancestor)
                ExplorerWindows.Kind.Smb -> NetworkFolderIndexCache.loadSmb(sourceId, configKey, ancestor)
                ExplorerWindows.Kind.WebDav -> NetworkFolderIndexCache.loadWebDav(sourceId, configKey, ancestor)
            } ?: continue
            val next = refreshAncestorGalleryPages(previous, ancestor, gallery, names)
            if (next != previous) {
                val current = isCurrent(ancestor)
                val saved = NetworkFolderIndexCache.savePhotoGrid(kind, sourceId, configKey, ancestor, next)
                putRam(ancestor, saved, alias, current)
            }
        }
        if (kind == ExplorerWindows.Kind.Local) {
            LocalLibrary.refreshFolderGallery(sourceId, relativeDir, names)
            _localRevision.update { it + 1 }
        }
        stored
    }

    fun refreshAncestorGalleryPages(entries: List<BrowseEntryRemote>, listedDir: String, galleryDir: String, names: List<String>): List<BrowseEntryRemote> = entries.mapNotNull { entry ->
        if (entry !is BrowseEntryRemote.FolderGallery || join(listedDir, entry.relativeName) != galleryDir) {
            entry
        } else if (names.isEmpty()) {
            null
        } else {
            entry.copy(pageCount = names.size, pageCountCapped = false, coverFileName = names.first(), imageFileNames = names)
        }
    }

    /**
     * Page names the reader uses from a classified gallery row, or null when it would
     * live-list (capped / empty). Photo-grid open uses the same list and skips a scan.
     */
    fun completeNames(entry: BrowseEntryRemote.FolderGallery): List<String>? = entry.imageFileNames.takeIf { !entry.pageCountCapped && it.isNotEmpty() }

    /** Library DB uses `"."` for the root gallery; browse listings use `""`. */
    fun normalizeGalleryRelativeDir(dir: String): String {
        val n = BrowseSession.normalizeBrowseRelativeDir(dir)
        return if (n == ".") "" else n
    }

    /** Self-listing shape browse/photo-grid/reader all read: gallery row + image files. */
    fun listingFromImageNames(dirName: String, names: List<String>): List<BrowseEntryRemote> {
        if (names.isEmpty()) return emptyList()
        val cover = names.first()
        return buildList(names.size + 1) {
            add(
                BrowseEntryRemote.FolderGallery(
                    name = dirName.ifEmpty { "Gallery" },
                    relativeName = "",
                    pageCount = names.size,
                    pageCountCapped = false,
                    coverFileName = cover,
                    imageFileNames = names,
                ),
            )
            for (name in names) {
                add(BrowseEntryRemote.RegularFile(name = name, fileName = name))
            }
        }
    }

    /**
     * Library MediaStore pages are image-only. Overlay them onto a classified listing
     * instead of replacing it — otherwise child dirs and archives vanish and
     * [BrowseSession] marks the folder current so SAF never runs.
     */
    fun mergeLibraryFolderPages(
        previous: List<BrowseEntryRemote>?,
        dirName: String,
        names: List<String>,
    ): List<BrowseEntryRemote> {
        val knownFiles = previous.orEmpty().filterIsInstance<BrowseEntryRemote.RegularFile>().associateBy { it.fileName }
        val pages = listingFromImageNames(dirName, names).map { entry ->
            if (entry is BrowseEntryRemote.RegularFile) knownFiles[entry.fileName] ?: entry else entry
        }
        if (previous.isNullOrEmpty()) return pages
        if (shouldKeepPreviousFolderIndex(previous, pages) || !isShallowIncompleteListing(previous)) {
            val kept = previous.filter { entry ->
                when (entry) {
                    is BrowseEntryRemote.FolderGallery -> entry.relativeName.isNotEmpty()
                    is BrowseEntryRemote.RegularFile -> {
                        val path = entry.fileName.replace('\\', '/').trim('/')
                        path.isEmpty() || '/' in path || !isImageFileName(entry.name)
                    }
                    else -> true
                }
            }
            return pages + kept
        }
        return pages
    }

    /** Self-listing shape the video-folder overlay reads: playable [BrowseEntryRemote.VideoFile] rows. */
    fun listingFromVideoNames(names: List<String>): List<BrowseEntryRemote> {
        if (names.isEmpty()) return emptyList()
        return names.map { name -> BrowseEntryRemote.VideoFile(name = name, fileName = name) }
    }

    /**
     * Library MediaStore video files overlay a classified listing the same way
     * [mergeLibraryFolderPages] overlays images — keep child dirs / archives / galleries.
     */
    fun mergeLibraryFolderVideos(
        previous: List<BrowseEntryRemote>?,
        names: List<String>,
    ): List<BrowseEntryRemote> {
        val knownFiles = previous.orEmpty().filterIsInstance<BrowseEntryRemote.VideoFile>().associateBy { it.fileName }
        val videos = names.map { name -> knownFiles[name] ?: BrowseEntryRemote.VideoFile(name = name, fileName = name) }
        if (previous.isNullOrEmpty()) return videos
        if (shouldKeepPreviousFolderIndex(previous, videos) || !isShallowIncompleteListing(previous)) {
            val kept = previous.filter { entry ->
                when (entry) {
                    is BrowseEntryRemote.VideoFile -> {
                        val path = entry.fileName.replace('\\', '/').trim('/')
                        path.isEmpty() || '/' in path
                    }
                    is BrowseEntryRemote.RegularFile -> {
                        val path = entry.fileName.replace('\\', '/').trim('/')
                        path.isEmpty() || '/' in path || !isVideoFileName(entry.name)
                    }
                    else -> true
                }
            }
            return videos + kept
        }
        return videos
    }

    /**
     * Write library-scan page lists into the same folder index browse/photo-grid/reader use.
     * Zip interiors go under the zip RAM key; real folders under [BrowseSession.localFolderListingKey].
     * Only the folders in [pages] / [videos] are read and rewritten (one file per folder).
     */
    suspend fun persistLocalFolderPages(
        rootId: Long,
        configKey: String,
        rootAbs: Path,
        pages: Map<String, List<String>>,
        videos: Map<String, List<String>> = emptyMap(),
    ) {
        if (pages.isEmpty() && videos.isEmpty()) return
        val dirs = LinkedHashSet<String>(pages.size + videos.size)
        dirs.addAll(pages.keys)
        dirs.addAll(videos.keys)
        val updates = LinkedHashMap<String, List<BrowseEntryRemote>>()
        val ram = ArrayList<Triple<String, List<BrowseEntryRemote>, Boolean>>()
        for (rel in dirs) {
            val imageNames = pages[rel].orEmpty()
            val videoNames = videos[rel].orEmpty()
            val dir = normalizeGalleryRelativeDir(rel)
            val title = dir.substringAfterLast('/').ifEmpty { "Gallery" }
            val zip = ZipAsDirListing.splitZipBrowsePath(dir) != null
            val ramKey = if (zip) {
                BrowseSession.localZipListingKey(rootId, dir)
            } else {
                BrowseSession.localFolderListingKey(rootId, dir)
            }
            val previousRam = BrowseSession.getLocalCachedListing(ramKey)
            val previous = previousRam?.entries
                ?: NetworkFolderIndexCache.loadLocal(rootId, configKey, dir)
            var entries = previous
            if (rel in pages) {
                entries = mergeLibraryFolderPages(entries, title, imageNames)
            }
            if (rel in videos) {
                entries = mergeLibraryFolderVideos(entries, videoNames)
            }
            val listing = entries.orEmpty()
            val sessionCurrent = previousRam?.sessionCurrent == true &&
                !isImagePagesOnlyListing(listing)
            updates[dir] = listing
            ram += Triple(ramKey, listing, sessionCurrent)
            if (!zip) {
                val abs = if (dir.isEmpty()) rootAbs else rootAbs.resolveRelative(dir)
                ram += Triple(BrowseSession.pathKey(abs), listing, sessionCurrent)
            }
        }
        if (updates.isNotEmpty()) {
            NetworkFolderIndexCache.saveLocalAll(rootId, configKey, updates)
        }
        for ((ramKey, entries, sessionCurrent) in ram) {
            BrowseSession.putLocalListing(ramKey, entries, sessionCurrent = sessionCurrent)
        }
        _localRevision.update { it + 1 }
    }

    /**
     * True when the listing has no child folders/archives — library MediaStore
     * image and/or video pages only. Persist must not mark these session-current
     * or SAF never walks for dirs/archives.
     */
    fun isImagePagesOnlyListing(entries: List<BrowseEntryRemote>): Boolean {
        if (entries.isEmpty()) return true
        return entries.all { entry ->
            when (entry) {
                is BrowseEntryRemote.FolderGallery -> entry.relativeName.isEmpty()
                is BrowseEntryRemote.RegularFile -> isImageFileName(entry.name)
                is BrowseEntryRemote.VideoFile -> {
                    val path = entry.fileName.replace('\\', '/').trim('/')
                    path.isNotEmpty() && '/' !in path && isVideoFileName(entry.name)
                }
                else -> false
            }
        }
    }

    /** Image rows for a photo-grid overlay; same order as the reader page list. */
    fun photoGridRemoteFiles(
        names: List<String>,
        metadata: Map<String, FileMetadata> = emptyMap(),
    ): List<BrowseEntryRemote.RegularFile> {
        val rows = names.map { name -> BrowseEntryRemote.RegularFile(name = name.serverLabel(), fileName = name) }
        if (metadata.isEmpty()) return rows
        return stampRemoteFileMetadata(rows, metadata).filterIsInstance<BrowseEntryRemote.RegularFile>()
    }

    /** Direct image/video modified times stored on a classified listing. Nested paths are skipped. */
    fun directChildMtimes(entries: List<BrowseEntryRemote>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (entry in entries) {
            val fileName: String
            val ms: Long
            when (entry) {
                is BrowseEntryRemote.RegularFile -> {
                    fileName = entry.fileName
                    ms = entry.lastModifiedMs
                }
                is BrowseEntryRemote.VideoFile -> {
                    fileName = entry.fileName
                    ms = entry.lastModifiedMs
                }
                else -> continue
            }
            if (ms <= 0L) continue
            val path = fileName.replace('\\', '/').trim('/')
            if (path.isEmpty() || '/' in path) continue
            out.putIfAbsent(path, ms)
        }
        return out
    }

    data class FileMetadata(val size: Long = 0L, val lastModifiedMs: Long = 0L)

    fun directChildMetadata(entries: List<BrowseEntryRemote>): Map<String, FileMetadata> = buildMap {
        for (entry in entries) {
            val fileName = when (entry) {
                is BrowseEntryRemote.RegularFile -> entry.fileName
                is BrowseEntryRemote.VideoFile -> entry.fileName
                else -> continue
            }.replace('\\', '/').trim('/')
            if (fileName.isEmpty() || '/' in fileName) continue
            put(fileName, FileMetadata(entry.size, entry.lastModifiedMs))
        }
    }

    /** Names-only image/video opens must keep the metadata from the full listing. */
    fun stampLocalFileMetadata(
        entries: List<BrowseEntry>,
        metadata: Map<String, FileMetadata>,
    ): List<BrowseEntry> = entries.map { entry ->
        val info = metadata[entry.name] ?: return@map entry
        val size = info.size.takeIf { it > 0L } ?: entry.size
        val mtime = info.lastModifiedMs.takeIf { it > 0L } ?: entry.lastModifiedMs
        when (entry) {
            is BrowseEntry.RegularFile -> entry.copy(size = size, lastModifiedMs = mtime)
            is BrowseEntry.VideoFile -> entry.copy(size = size, lastModifiedMs = mtime)
            else -> entry
        }
    }

    suspend fun loadLocalDirectFileMetadata(
        rootId: Long,
        configKey: String,
        folderDir: String,
        rootAbs: Path? = null,
    ): Map<String, FileMetadata> {
        val folder = normalizeGalleryRelativeDir(folderDir)
        val entries = localListing(rootId, configKey, folder, rootAbs) ?: return emptyMap()
        return directChildMetadata(entries)
    }

    fun stampRemoteFileMetadata(
        entries: List<BrowseEntryRemote>,
        metadata: Map<String, FileMetadata>,
    ): List<BrowseEntryRemote> = entries.map { entry ->
        val name = when (entry) {
            is BrowseEntryRemote.RegularFile -> entry.fileName
            is BrowseEntryRemote.VideoFile -> entry.fileName
            else -> return@map entry
        }
        val info = metadata[name] ?: return@map entry
        val size = info.size.takeIf { it > 0 } ?: entry.size
        val date = info.lastModifiedMs.takeIf { it > 0 } ?: entry.lastModifiedMs
        when (entry) {
            is BrowseEntryRemote.RegularFile -> entry.copy(size = size, lastModifiedMs = date)
            is BrowseEntryRemote.VideoFile -> entry.copy(size = size, lastModifiedMs = date)
        }
    }

    internal fun mergeFileMetadata(
        saved: Map<String, FileMetadata>,
        live: Map<String, FileMetadata>,
    ): Map<String, FileMetadata> {
        val result = saved.toMutableMap()
        for ((name, info) in live) {
            val previous = result[name]
            result[name] = FileMetadata(
                info.size.takeIf { it > 0 } ?: previous?.size ?: 0L,
                info.lastModifiedMs.takeIf { it > 0 } ?: previous?.lastModifiedMs ?: 0L,
            )
        }
        return result
    }

    fun stampRemoteMtimes(
        entries: List<BrowseEntryRemote>,
        mtimes: Map<String, Long>,
    ): List<BrowseEntryRemote> {
        if (mtimes.isEmpty()) return entries
        return entries.map { entry ->
            when (entry) {
                is BrowseEntryRemote.RegularFile -> {
                    val ms = mtimes[entry.name] ?: return@map entry
                    if (ms > 0L) entry.copy(lastModifiedMs = ms) else entry
                }
                is BrowseEntryRemote.VideoFile -> {
                    val ms = mtimes[entry.name] ?: return@map entry
                    if (ms > 0L) entry.copy(lastModifiedMs = ms) else entry
                }
                else -> entry
            }
        }
    }

    /** Modified times from the cached listing of [folderDir], if that listing is already stored. */
    suspend fun loadLocalDirectMtimes(
        rootId: Long,
        configKey: String,
        folderDir: String,
        rootAbs: Path? = null,
    ): Map<String, Long> {
        val folder = normalizeGalleryRelativeDir(folderDir)
        val entries = localListing(rootId, configKey, folder, rootAbs) ?: return emptyMap()
        return directChildMtimes(entries)
    }

    /**
     * Local photo-grid files. [zipInnerRel] non-null means [dirPath] is the zip/cbz and
     * names are members under that prefix (`zipfile:` paths).
     */
    fun photoGridLocalFiles(
        dirPath: String,
        zipInnerRel: String?,
        names: List<String>,
    ): List<BrowseEntry.RegularFile> = names.map { name ->
        val path = if (zipInnerRel != null) {
            ZipPaths.encodePath(dirPath, ZipAsDirListing.joinPrefix(zipInnerRel, name))
        } else {
            dirPath.toPath() / name
        }
        BrowseEntry.RegularFile(name = name, path = path)
    }

    /** Video rows for a library video-folder overlay; same order as [listingFromVideoNames]. */
    fun videoFolderLocalFiles(dirPath: String, names: List<String>): List<BrowseEntry.VideoFile> = names.map { name -> BrowseEntry.VideoFile(name = name, path = dirPath.toPath() / name) }

    /**
     * Direct video basenames from a classified listing of [folderDir].
     * Promoted multi-segment rows are skipped — the overlay is this folder's files.
     */
    fun videoNamesFromListing(
        listedDir: String,
        entries: List<BrowseEntryRemote>,
        folderDir: String,
    ): List<String>? {
        val listed = BrowseSession.normalizeBrowseRelativeDir(listedDir)
        val folder = BrowseSession.normalizeBrowseRelativeDir(folderDir)
        if (listed != folder) return null
        val fromFiles = entries.mapNotNull { entry ->
            val video = entry as? BrowseEntryRemote.VideoFile ?: return@mapNotNull null
            val path = video.fileName.replace('\\', '/').trim('/')
            if (path.isEmpty() || '/' in path) return@mapNotNull null
            path.takeIf { isVideoFileName(it) }
        }
        return fromFiles.takeIf { it.isNotEmpty() }?.sortedWith { a, b -> naturalCompare(a, b) }
    }

    /**
     * Direct video files the library scan stored as [LOCAL_GALLERY_KIND_VIDEO_FILE]
     * rows under [relativeDir] (`""` / `"."` = root).
     */
    fun videoFileNamesFromLibraryRows(
        relativeDir: String,
        rows: List<LocalGalleryEntity>,
    ): List<String>? {
        val folder = normalizeGalleryRelativeDir(relativeDir)
        val names = ArrayList<String>()
        for (row in rows) {
            if (row.kind != LOCAL_GALLERY_KIND_VIDEO_FILE) continue
            val rel = normalizeGalleryRelativeDir(row.relativePath)
            if (parentRelativeOfFile(rel) != folder) continue
            val name = rel.substringAfterLast('/').ifEmpty { row.title }
            if (isVideoFileName(name) && !isSampleVideoFileName(name)) names += name
        }
        if (names.isEmpty()) return null
        names.sortWith { a, b -> naturalCompare(a, b) }
        return names
    }

    /**
     * Names from the parent folder's RAM listing — same source photo-grid open uses.
     * [zipInnerRel] non-null means [parentPath] is a zip/cbz browse frame.
     */
    fun namesFromLocalParent(
        rootId: Long,
        parentPath: String,
        parentRelative: String,
        galleryDir: String,
        zipInnerRel: String? = null,
    ): List<String>? {
        val listedDir = if (zipInnerRel != null) {
            ZipAsDirListing.virtualRelativeDir(parentRelative, zipInnerRel)
        } else {
            parentRelative
        }
        val ramKey = if (zipInnerRel != null) {
            BrowseSession.localZipListingKey(rootId, listedDir)
        } else {
            BrowseSession.localFolderListingKey(rootId, listedDir)
        }
        val remote = BrowseSession.getLocalCachedListing(ramKey)?.entries ?: return null
        return namesFromListing(listedDir, remote, galleryDir)
    }

    /** Browse folder-gallery identity stored on [GalleryInfo.uploader]: rootId, NUL, relativeDir. */
    fun browseIdentityFromUploader(uploader: String?): Pair<Long, String>? {
        val u = uploader ?: return null
        val sep = u.indexOf('\u0000')
        if (sep <= 0) return null
        val rootId = u.substring(0, sep).toLongOrNull() ?: return null
        return rootId to u.substring(sep + 1)
    }

    /**
     * Complete page names for a local folder reader when the nav args did not pass them.
     * Walks RAM (zip + SAF/FS path key) then the disk folder index — never lists SAF.
     */
    suspend fun loadLocalForReader(info: GalleryInfo?): List<String>? {
        browseIdentityFromUploader(info?.uploader)?.let { (rootId, rel) ->
            loadLocalFromRoot(rootId, rel)?.let { return it }
        }
        val gid = info?.gid ?: return null
        val lib = LocalLibrary.loadGallery(gid) ?: return null
        if (lib.kind == LOCAL_GALLERY_KIND_ARCHIVE) return null
        return loadLocalFromRoot(lib.rootId, lib.relativePath)
    }

    /**
     * Names from a complete [BrowseEntryRemote.FolderGallery] in [entries] whose resolved
     * path equals [galleryDir]. If this listing **is** the gallery directory, image
     * [BrowseEntryRemote.RegularFile] rows are used when no complete gallery row exists.
     */
    fun namesFromListing(
        listedDir: String,
        entries: List<BrowseEntryRemote>,
        galleryDir: String,
    ): List<String>? {
        val listed = BrowseSession.normalizeBrowseRelativeDir(listedDir)
        val gallery = BrowseSession.normalizeBrowseRelativeDir(galleryDir)
        for (entry in entries) {
            if (entry !is BrowseEntryRemote.FolderGallery) continue
            if (entry.pageCountCapped || entry.imageFileNames.isEmpty()) continue
            if (join(listed, entry.relativeName) == gallery) {
                return entry.imageFileNames
            }
        }
        if (listed == gallery) {
            val fromFiles = entries.mapNotNull { entry ->
                val name = (entry as? BrowseEntryRemote.RegularFile)?.fileName?.substringAfterLast('/')
                    ?: return@mapNotNull null
                name.takeIf { isImageFileName(it) }
            }
            if (fromFiles.isNotEmpty()) {
                return fromFiles.sortedWith { a, b -> naturalCompare(a, b) }
            }
        }
        return null
    }

    /** True when [entries] at [listedDir] contain [remote] as a gallery or archive row. */
    fun containsRemote(
        listedDir: String,
        entries: List<BrowseEntryRemote>,
        remote: String,
    ): Boolean {
        val listed = BrowseSession.normalizeBrowseRelativeDir(listedDir)
        val target = BrowseSession.normalizeBrowseRelativeDir(remote)
        for (entry in entries) {
            when (entry) {
                is BrowseEntryRemote.FolderGallery ->
                    if (join(listed, entry.relativeName) == target) return true
                is BrowseEntryRemote.ArchiveGallery -> {
                    val path = joinRemoteArchivePath(listed, entry.parentRelativeName, entry.fileName)
                    if (BrowseSession.normalizeBrowseRelativeDir(path) == target) return true
                }
                else -> Unit
            }
        }
        return false
    }

    /**
     * Walk [galleryDir] then each parent listing until a complete gallery index is found.
     * Covers self-listings (`relativeName=""`), parent child-galleries, file rows in the
     * gallery dir, and promoted `@S/leaf` rows stored on a grandparent listing.
     */
    suspend fun namesWalkingParents(
        galleryDir: String,
        authoritativeDirect: Boolean = false,
        listingFor: suspend (listedDir: String) -> List<BrowseEntryRemote>?,
    ): List<String>? {
        val gallery = normalizeGalleryRelativeDir(galleryDir)
        var listed = gallery
        while (true) {
            listingFor(listed)?.let { entries ->
                namesFromListing(listed, entries, gallery)?.let { return it }
                // A successful direct listing confirms deletions. Callers with only
                // partial indexes can still use the parent fallback.
                if (authoritativeDirect && listed == gallery &&
                    entries.none { it is BrowseEntryRemote.FolderGallery && it.relativeName.isEmpty() }
                ) {
                    return emptyList()
                }
            }
            if (listed.isEmpty()) break
            listed = parentRelativeOfFile(listed)
        }
        return null
    }

    /**
     * Cached parent listing that contains [remote] (folder gallery or archive).
     * Starts at the path parent so promoted `S/leaf` rows resolve from the grandparent
     * listing the folder view actually cached — never live-lists.
     */
    suspend fun siblingListingWalkingParents(
        remote: String,
        listingFor: suspend (listedDir: String) -> List<BrowseEntryRemote>?,
    ): Pair<String, List<BrowseEntryRemote>>? {
        val target = BrowseSession.normalizeBrowseRelativeDir(remote)
        var listed = parentRelativeOfFile(target)
        while (true) {
            listingFor(listed)?.let { entries ->
                if (containsRemote(listed, entries, target)) return listed to entries
            }
            if (listed.isEmpty()) break
            listed = parentRelativeOfFile(listed)
        }
        return null
    }

    suspend fun loadSmb(
        sourceId: Long,
        configKey: String,
        galleryDir: String,
    ): List<String>? = namesWalkingParents(galleryDir, authoritativeDirect = true) { dir ->
        smbListing(sourceId, configKey, dir)
    }

    suspend fun loadWebDav(
        sourceId: Long,
        configKey: String,
        galleryDir: String,
    ): List<String>? = namesWalkingParents(galleryDir, authoritativeDirect = true) { dir ->
        webDavListing(sourceId, configKey, dir)
    }

    /**
     * Local folder / zip-as-dir gallery names from RAM zip listings and the disk
     * folder index (parent dirs and zip interiors share the same relativeDir keys).
     */
    suspend fun loadLocal(
        rootId: Long,
        configKey: String,
        galleryDir: String,
        rootAbs: Path? = null,
    ): List<String>? = namesWalkingParents(galleryDir, authoritativeDirect = true) { dir ->
        localListing(rootId, configKey, dir, rootAbs)
    }

    /**
     * Direct video names from RAM / disk folder index for a library video-folder overlay.
     * Self-listing [BrowseEntryRemote.VideoFile] rows — never lists SAF.
     */
    suspend fun loadLocalVideos(
        rootId: Long,
        configKey: String,
        folderDir: String,
        rootAbs: Path? = null,
    ): List<String>? {
        val folder = normalizeGalleryRelativeDir(folderDir)
        var listed = folder
        while (true) {
            localListing(rootId, configKey, listed, rootAbs)?.let { entries ->
                videoNamesFromListing(listed, entries, folder)?.let { return it }
            }
            if (listed.isEmpty()) break
            listed = parentRelativeOfFile(listed)
        }
        return null
    }

    private suspend fun loadLocalFromRoot(rootId: Long, galleryDir: String): List<String>? {
        val root = LocalLibrary.loadRoot(rootId) ?: return null
        val rootPath = LocalLibrary.rootPath(root) ?: return null
        return loadLocal(
            rootId,
            LocalFolderListing.rootConfigKey(rootPath, root.prefersMediaStore),
            galleryDir,
            rootAbs = rootPath,
        )
    }

    suspend fun loadSmbDirectFileMetadata(
        sourceId: Long,
        configKey: String,
        folderDir: String,
    ): Map<String, FileMetadata> {
        val folder = BrowseSession.normalizeBrowseRelativeDir(folderDir)
        val saved = NetworkFolderIndexCache.loadSmb(sourceId, configKey, folder).orEmpty()
        val live = BrowseSession.getSmbListing(sourceId, folder).orEmpty()
        val children = BrowseSession.peekSmbRawChildren(sourceId, folder).orEmpty()
            .filter { !it.isDirectory }
            .associate { it.name to FileMetadata(it.size, it.lastModifiedMs) }
        return mergeFileMetadata(mergeFileMetadata(directChildMetadata(saved), children), directChildMetadata(live))
    }

    suspend fun loadSmbDirectMtimes(
        sourceId: Long,
        configKey: String,
        folderDir: String,
    ): Map<String, Long> = loadSmbDirectFileMetadata(sourceId, configKey, folderDir)
        .mapValues { it.value.lastModifiedMs }.filterValues { it > 0 }

    suspend fun loadWebDavDirectFileMetadata(
        sourceId: Long,
        configKey: String,
        folderDir: String,
    ): Map<String, FileMetadata> {
        val folder = BrowseSession.normalizeBrowseRelativeDir(folderDir)
        val saved = NetworkFolderIndexCache.loadWebDav(sourceId, configKey, folder).orEmpty()
        val live = BrowseSession.getWebDavListing(sourceId, folder).orEmpty()
        val children = BrowseSession.peekWebDavRawChildren(sourceId, folder).orEmpty()
            .filter { !it.isDirectory }
            .associate { it.name to FileMetadata(it.size, it.lastModifiedMs) }
        return mergeFileMetadata(mergeFileMetadata(directChildMetadata(saved), children), directChildMetadata(live))
    }

    suspend fun loadWebDavDirectMtimes(
        sourceId: Long,
        configKey: String,
        folderDir: String,
    ): Map<String, Long> = loadWebDavDirectFileMetadata(sourceId, configKey, folderDir)
        .mapValues { it.value.lastModifiedMs }.filterValues { it > 0 }

    suspend fun siblingListingSmb(
        sourceId: Long,
        configKey: String,
        remote: String,
    ): Pair<String, List<BrowseEntryRemote>>? = siblingListingWalkingParents(remote) { dir ->
        smbListing(sourceId, configKey, dir)
    }

    suspend fun siblingListingWebDav(
        sourceId: Long,
        configKey: String,
        remote: String,
    ): Pair<String, List<BrowseEntryRemote>>? = siblingListingWalkingParents(remote) { dir ->
        webDavListing(sourceId, configKey, dir)
    }

    private suspend fun smbListing(
        sourceId: Long,
        configKey: String,
        dir: String,
    ): List<BrowseEntryRemote>? {
        val normalized = BrowseSession.normalizeBrowseRelativeDir(dir)
        return BrowseSession.getSmbListing(sourceId, normalized)
            ?: BrowseSession.getSmbListing(sourceId, dir)
            ?: NetworkFolderIndexCache.loadSmb(sourceId, configKey, normalized)
    }

    private suspend fun webDavListing(
        sourceId: Long,
        configKey: String,
        dir: String,
    ): List<BrowseEntryRemote>? {
        val normalized = BrowseSession.normalizeBrowseRelativeDir(dir)
        return BrowseSession.getWebDavListing(sourceId, normalized)
            ?: BrowseSession.getWebDavListing(sourceId, dir)
            ?: NetworkFolderIndexCache.loadWebDav(sourceId, configKey, normalized)
    }

    private suspend fun localListing(
        rootId: Long,
        configKey: String,
        dir: String,
        rootAbs: Path? = null,
    ): List<BrowseEntryRemote>? {
        val normalized = BrowseSession.normalizeLocalRelativeDir(dir)
        BrowseSession.getLocalCachedListing(
            BrowseSession.localZipListingKey(rootId, normalized),
        )?.entries?.let { return it }
        BrowseSession.getLocalFolderCachedListing(rootId, normalized)?.entries?.let { return it }
        if (rootAbs != null) {
            val abs = if (normalized.isEmpty()) rootAbs else rootAbs.resolveRelative(normalized)
            BrowseSession.getLocalCachedListing(BrowseSession.pathKey(abs))?.entries?.let { return it }
        }
        return NetworkFolderIndexCache.loadLocal(rootId, configKey, normalized)
    }

    private fun join(parent: String, child: String): String {
        val p = BrowseSession.normalizeBrowseRelativeDir(parent)
        val c = BrowseSession.normalizeBrowseRelativeDir(child)
        return when {
            p.isEmpty() -> c
            c.isEmpty() -> p
            else -> "$p/$c"
        }
    }
}
