package com.hippo.ehviewer.ui.reader

import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseSortPersist
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderGalleryIndex.FileMetadata
import com.hippo.ehviewer.library.LocalFolderListing
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.ReaderImageList
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.listBrowseChildrenRaw
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.screen.BrowseSortMode
import com.hippo.ehviewer.ui.screen.FolderOrder
import com.hippo.ehviewer.ui.screen.galleryOrder
import com.hippo.ehviewer.ui.screen.sortedPhotoGridPages
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import kotlinx.coroutines.CancellationException
import okio.Path.Companion.toPath

internal suspend fun ReaderScreenArgs.galleryFolder(): BrowseFolderId? {
    val info = when (this) {
        is ReaderScreenArgs.SmbFolder -> return BrowseFolderId.smb(sourceId, remoteDir)
        is ReaderScreenArgs.WebDavFolder -> return BrowseFolderId.webDav(sourceId, remoteDir)
        is ReaderScreenArgs.LocalFolder -> info
        is ReaderScreenArgs.LocalZipFolder -> info
        else -> return null
    }
    FolderGalleryIndex.browseIdentityFromUploader(info?.uploader)?.let { (id, path) ->
        return BrowseFolderId.local(id, path)
    }
    val gallery = info?.let { LocalLibrary.loadGallery(it.gid) } ?: if (this is ReaderScreenArgs.LocalFolder) {
        LocalLibrary.loadGalleryByContentPath(path)
    } else {
        null
    }
    if (gallery == null) return null
    val path = if (this is ReaderScreenArgs.LocalFolder && gallery.contentPath != this.path) {
        gallery.relativePath.substringBeforeLast('/', "")
    } else {
        gallery.relativePath
    }
    return BrowseFolderId.local(gallery.rootId, path)
}

internal suspend fun ReaderScreenArgs.orderedGallery(folder: BrowseFolderId?, resumePage: Int?): ReaderScreenArgs {
    val base = (BrowseSortMode.fromPref(Settings.browseSortMode.value).prefValue + 1) * if (Settings.browseSortAscending.value) 1 else -1
    val lock = BrowseSortPersist.effective(folder)
    val order = FolderOrder(galleryOrder(lock, Settings.gallerySorting.value, base))
    suspend fun ordered(names: List<String>, metadata: suspend () -> Map<String, FileMetadata>): List<String> {
        val files = if (order.mode == BrowseSortMode.Name || names.size < 2) emptyMap() else metadata()
        return names.sortedPhotoGridPages(order.mode, order.ascending, { it.serverLabel() }, { files[it]?.lastModifiedMs ?: 0L }, { files[it]?.size ?: 0L })
    }

    return when (this) {
        is ReaderScreenArgs.LocalFolder -> {
            if (ZipPaths.parseGallery(path) != null || isZipArchiveFileName(path)) return this
            if (dateOrdered != null && lock == null) return this
            val dir = path.toPath()
            val local by lazy {
                dir.listBrowseChildrenRaw(lightSafMeta = false).filter { !it.isDirectory && isImageFileName(it.name) }
                    .associate { it.name to FileMetadata(it.size, it.lastModifiedMs) }
            }
            val names = imageNames.ifEmpty { FolderGalleryIndex.loadLocalForReader(info).orEmpty() }.ifEmpty { local.keys.toList() }
            val sorted = ordered(names) {
                completeMetadata(names, folder.localMetadata(), order.mode) { local }
            }
            copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
        }
        is ReaderScreenArgs.SmbFolder -> {
            if (imageNames.isNotEmpty() && order.mode == BrowseSortMode.Name) {
                val sorted = ordered(imageNames) { emptyMap() }
                return copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
            }
            val source = requireNotNull(SmbRepository.load(sourceId))
            val names = imageNames.ifEmpty { SmbGateway.listImageFileNames(source, SmbPasswordStore.get(sourceId), remoteDir) }
            val sorted = ordered(names) {
                val cached = FolderGalleryIndex.loadSmbDirectFileMetadata(sourceId, SmbGateway.sourceConfigKey(source), remoteDir)
                completeMetadata(names, cached, order.mode) { SmbGateway.imageFileMetadata(source, SmbPasswordStore.get(sourceId), remoteDir) }
            }
            copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
        }
        is ReaderScreenArgs.WebDavFolder -> {
            if (imageNames.isNotEmpty() && order.mode == BrowseSortMode.Name) {
                val sorted = ordered(imageNames) { emptyMap() }
                return copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
            }
            val source = com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(sourceId)))
            val names = imageNames.ifEmpty { WebDavGateway.listImageFileNames(source, WebDavPasswordStore.get(sourceId), remoteDir) }
            val sorted = ordered(names) {
                val cached = FolderGalleryIndex.loadWebDavDirectFileMetadata(sourceId, WebDavGateway.sourceConfigKey(source), remoteDir)
                completeMetadata(names, cached, order.mode) { WebDavGateway.imageFileMetadata(source, WebDavPasswordStore.get(sourceId), remoteDir) }
            }
            copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
        }
        is ReaderScreenArgs.LocalZipFolder -> {
            val sorted = ordered(imageNames) { folder.localMetadata() }
            copy(imageNames = sorted, page = resumePage ?: galleryStartPage(page, selectedImage, sorted))
        }
        else -> this
    }
}

private suspend fun BrowseFolderId?.localMetadata(): Map<String, FileMetadata> {
    if (this == null) return emptyMap()
    val root = LocalLibrary.loadRoot(sourceId) ?: return emptyMap()
    val path = LocalLibrary.rootPath(root) ?: return emptyMap()
    return FolderGalleryIndex.loadLocalDirectFileMetadata(sourceId, LocalFolderListing.rootConfigKey(path, root.prefersMediaStore), relativePath, path)
}

private suspend fun completeMetadata(
    names: List<String>,
    cached: Map<String, FileMetadata>,
    mode: BrowseSortMode,
    list: suspend () -> Map<String, FileMetadata>,
): Map<String, FileMetadata> {
    if (names.all { name -> cached[name]?.let { if (mode == BrowseSortMode.Date) it.lastModifiedMs > 0 else it.size > 0 } == true }) return cached
    return try {
        FolderGalleryIndex.mergeFileMetadata(cached, list())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        cached
    }
}

// Only a direct image tap follows a filename through sorting. Progress and slideshow starts are positional.
internal fun galleryStartPage(page: Int, selectedImage: String?, sorted: List<String>): Int = selectedImage?.let { sorted.indexOf(it) }?.takeIf { it >= 0 } ?: page

internal fun isReaderPhotoGridDateSorted(args: ReaderScreenArgs, folder: BrowseFolderId?): Boolean {
    if (args is ReaderScreenArgs.LocalImageList) return true
    val lock = BrowseSortPersist.effective(folder)
    if (args is ReaderScreenArgs.LocalFolder && args.dateOrdered != null && lock == null) {
        return args.dateOrdered
    }
    val base = (BrowseSortMode.fromPref(Settings.browseSortMode.value).prefValue + 1) * if (Settings.browseSortAscending.value) 1 else -1
    return FolderOrder(galleryOrder(lock, Settings.gallerySorting.value, base)).mode == BrowseSortMode.Date
}

internal suspend fun loadReaderPhotoGridDates(args: ReaderScreenArgs, folder: BrowseFolderId?): Map<String, Long> = when (args) {
    is ReaderScreenArgs.LocalImageList -> {
        val paths = args.paths.ifEmpty { ReaderImageList.paths }
        paths.associate { p ->
            val file = java.io.File(p)
            file.name to file.lastModified()
        }
    }
    is ReaderScreenArgs.LocalFolder -> {
        val cached = folder.localMetadata().mapValues { it.value.lastModifiedMs }
        if (cached.isNotEmpty() && (args.imageNames.isEmpty() || args.imageNames.all { (cached[it] ?: 0L) > 0L })) {
            cached
        } else {
            val dir = args.path.toPath()
            runCatching {
                dir.listBrowseChildrenRaw(lightSafMeta = false)
                    .filter { !it.isDirectory && isImageFileName(it.name) }
                    .associate { it.name to it.lastModifiedMs }
            }.getOrDefault(cached)
        }
    }
    is ReaderScreenArgs.LocalZipFolder -> folder.localMetadata().mapValues { it.value.lastModifiedMs }
    is ReaderScreenArgs.SmbFolder -> {
        val source = SmbRepository.load(args.sourceId) ?: return emptyMap()
        FolderGalleryIndex.loadSmbDirectFileMetadata(args.sourceId, SmbGateway.sourceConfigKey(source), args.remoteDir)
            .mapValues { it.value.lastModifiedMs }
    }
    is ReaderScreenArgs.WebDavFolder -> {
        val source = WebDavRepository.load(args.sourceId) ?: return emptyMap()
        FolderGalleryIndex.loadWebDavDirectFileMetadata(args.sourceId, WebDavGateway.sourceConfigKey(source), args.remoteDir)
            .mapValues { it.value.lastModifiedMs }
    }
    else -> emptyMap()
}
