package com.hippo.ehviewer.gallery

import arrow.autoCloseScope
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.image.ImageSource
import com.hippo.ehviewer.image.PathSource
import com.hippo.ehviewer.image.byteBufferSource
import com.hippo.ehviewer.image.hdr.HdrConvertCache
import com.hippo.ehviewer.image.hdr.NetworkCacheCompression
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.OriginDiskCache
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipCentralDirectory
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.library.openLocalArchiveByteSource
import com.hippo.ehviewer.util.FileUtils
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.tarsin.kt.install
import okio.Path
import okio.Path.Companion.toPath

/**
 * Reader pages for an image prefix inside a **network** ZIP/CBZ (SMB/WebDAV zip-as-dir).
 *
 * Each page is a [ZipCentralDirectory] range extract (local header + compressed
 * payload via [ArchiveByteSource.readAt]), not a sequential walk of the ZIP.
 * [Settings.disableReaderNetworkCache] keeps the member in RAM ([byteBufferSource]);
 * camera RAW can still be written during preload ([RawNetworkPageCache]).
 * Otherwise [ZipFolderExtractSession.ensurePage] writes `cache/zip_folder_pages/`.
 *
 * Local on-device zip galleries use mmap [useArchivePageLoader] instead (no page cache).
 *
 * Offline-first like SMB/WebDAV folder galleries: if the start page is already
 * extracted, do not open the ZIP (history must not fail with "Cannot read ZIP"
 * when the share is unreachable).
 */
suspend inline fun <T> useZipFolderPageLoader(
    zipPath: String,
    innerRel: String,
    imageNames: List<String>,
    info: GalleryInfo? = null,
    startPage: Int = 0,
    isCloudSource: Boolean = false,
    noinline openSource: () -> ArchiveByteSource = {
        openLocalArchiveByteSource(zipPath.toPath()) ?: error("Cannot open ZIP: $zipPath")
    },
    crossinline block: suspend (PageLoader) -> T,
) = autoCloseScope {
    coroutineScope {
        check(imageNames.isNotEmpty()) { "ZIP folder has no images: $zipPath!$innerRel" }
        val size = imageNames.size
        val zipKey = zipPath
        val prefix = ZipAsDirListing.normalizePrefix(innerRel)
        val start = startPage.coerceIn(0, size - 1)
        val session = install(
            { ZipFolderExtractSession(isCloudSource) { openSource() } },
            { s, _ -> s.close() },
        )
        if (!zipFolderPageCached(zipKey, prefix, imageNames[start])) {
            session.cd() ?: error("Cannot read ZIP: $zipPath")
        }

        val loader = install(
            object : PageLoader(this, info, start, size) {
                private fun cacheOff() = Settings.isReaderNetworkCacheDisabled(isCloudSource)

                override val title by lazy {
                    info?.title
                        ?: prefix.substringAfterLast('/').ifEmpty {
                            FileUtils.getNameFromFilename(File(zipPath).name) ?: "ZIP"
                        }
                }

                override fun getImageExtension(index: Int) = FileUtils.getExtensionFromFilename(imageNames[index])

                override fun getOriginalImageFileName(index: Int) = imageNames[index].substringAfterLast('/').substringAfterLast('\\')

                override fun savePage(index: Int, file: Path): Boolean = runCatching {
                    if (RawNetworkPageCache.wantsDisk(imageNames[index], cacheOff()) || !cacheOff()) {
                        val src = session.ensurePage(zipKey, prefix, imageNames, index)
                        RawNetworkPageCache.note(imageNames[index], src, cacheOff())
                        File(src.toString()).copyTo(File(file.toString()), overwrite = true)
                    } else {
                        session.copyPageTo(zipKey, prefix, imageNames, index, File(file.toString()))
                    }
                    true
                }.getOrDefault(false)

                override fun convertDestPath(index: Int): Path {
                    val member = zipFolderMember(prefix, imageNames[index])
                    return ZipMemberCover.destFile(zipKey, member).absolutePath.toPath()
                }

                override fun openSource(index: Int): ImageSource {
                    if (RawNetworkPageCache.wantsDisk(imageNames[index], cacheOff())) {
                        val path = session.ensurePage(zipKey, prefix, imageNames, index)
                        RawNetworkPageCache.note(imageNames[index], path, cacheOff())
                        return object : PathSource {
                            override val source = path
                            override val type by lazy {
                                FileUtils.getExtensionFromFilename(path.name)
                                    ?: FileUtils.getExtensionFromFilename(imageNames[index])
                                    ?: "jpg"
                            }
                            override fun close() = Unit
                        }
                    }
                    if (cacheOff()) {
                        val member = zipFolderMember(prefix, imageNames[index])
                        val dest = ZipMemberCover.destFile(zipKey, member)
                        val destPath = dest.absolutePath.toPath()
                        val resolved = HdrConvertCache.resolvePagePath(destPath)
                        val resolvedFile = File(resolved.toString())
                        if (resolvedFile.isFile && resolvedFile.length() > 0L) {
                            return object : PathSource {
                                override val source = resolved
                                override val type by lazy {
                                    FileUtils.getExtensionFromFilename(resolved.name)
                                        ?: FileUtils.getExtensionFromFilename(imageNames[index])
                                        ?: "jpg"
                                }
                                override fun close() = Unit
                            }
                        }
                        val bytes = session.pageBytes(zipKey, prefix, imageNames, index)
                        return byteBufferSource(ByteBuffer.wrap(bytes)) {}
                    }
                    val path = session.ensurePage(zipKey, prefix, imageNames, index)
                    return object : PathSource {
                        override val source = path
                        override val type by lazy {
                            FileUtils.getExtensionFromFilename(path.name)
                                ?: FileUtils.getExtensionFromFilename(imageNames[index])
                                ?: "jpg"
                        }

                        override fun close() = Unit
                    }
                }

                override fun prefetchPages(pages: List<Int>, bounds: IntRange) {
                    pages.forEach { index ->
                        if (!RawNetworkPageCache.wantsDisk(imageNames[index], cacheOff())) return@forEach
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                val path = session.ensurePage(zipKey, prefix, imageNames, index)
                                RawNetworkPageCache.note(imageNames[index], path, cacheOff())
                            }
                        }
                    }
                }

                override fun onRequest(index: Int, force: Boolean, orgImg: Boolean) = notifySourceReady(index, orgImg)

                override fun close() {
                    // Cancel decode first so a FILE_CLOSED extract cannot notifyPageFailed
                    // on the outgoing gallery. Then close the SMB/WebDAV source immediately
                    // — do not wait for composition dispose or the 2s idle drain.
                    super.close()
                    session.close()
                }
            },
        )
        block(loader)
    }
}

@PublishedApi
internal fun zipFolderMember(prefix: String, fileName: String): String = if (prefix.isEmpty()) fileName else "$prefix/$fileName"

@PublishedApi
internal fun zipFolderPageCached(zipKey: String, prefix: String, fileName: String): Boolean {
    val dest = ZipMemberCover.destFile(zipKey, zipFolderMember(prefix, fileName))
    return HdrConvertCache.pageCacheCandidates(dest.absolutePath.toPath()).any { cand ->
        val f = File(cand.toString())
        f.isFile && f.length() > 0L
    }
}

@PublishedApi
internal class ZipFolderExtractSession(
    private val isCloudSource: Boolean = false,
    private val openSource: () -> ArchiveByteSource,
) : AutoCloseable {
    private val lock = Any()
    private var source: ArchiveByteSource? = null
    private var directory: ZipCentralDirectory? = null
    private var closed = false

    fun cd(): ZipCentralDirectory? {
        synchronized(lock) {
            if (closed) return null
            directory?.let { return it }
        }
        val src = synchronized(lock) {
            if (closed) return null
            directory?.let { return it }
            source ?: runCatching { openSource() }.getOrNull()?.also { source = it }
        } ?: return null
        val opened = ZipCentralDirectory.open(src)
        synchronized(lock) {
            if (closed) return null
            if (opened == null) {
                source = null
                runCatching { src.close() }
                return null
            }
            directory = opened
            return opened
        }
    }

    fun ensurePage(
        zipKey: String,
        prefix: String,
        imageNames: List<String>,
        index: Int,
    ): Path {
        val member = zipFolderMember(prefix, imageNames[index])
        val dest = ZipMemberCover.destFile(zipKey, member)
        val destPath = dest.absolutePath.toPath()
        val existing = HdrConvertCache.resolvePagePath(destPath)
        val existingFile = File(existing.toString())
        if (existingFile.isFile && existingFile.length() > 0L) return existing
        val cd = cd() ?: error("Cannot read ZIP: $zipKey")
        val entry = cd.find(member) ?: error("Missing ZIP member: $member")
        if (ZipMemberCover.rejectIfTooLarge(entry, notify = true)) {
            error("ZIP member too large")
        }
        check(cd.extractToFile(entry, dest, maxBytes = ZipMemberCover.MAX_CACHE_BYTES)) {
            "Extract failed: $member"
        }
        val finalPath = if (!Settings.isReaderNetworkCacheDisabled(isCloudSource) && NetworkCacheCompression.isActiveForName(member)) {
            runBlocking {
                NetworkCacheCompression.compressFileIfNeeded(dest, destPath, member)
            } ?: destPath
        } else {
            destPath
        }
        OriginDiskCache.scheduleTrim()
        return finalPath
    }

    fun copyPageTo(zipKey: String, prefix: String, imageNames: List<String>, index: Int, destination: File) {
        val member = zipFolderMember(prefix, imageNames[index])
        val cached = ZipMemberCover.destFile(zipKey, member)
        if (cached.isFile && cached.length() > 0L) {
            if (cached.absolutePath != destination.absolutePath) cached.copyTo(destination, overwrite = true)
            return
        }
        val cd = cd() ?: error("Cannot read ZIP: $zipKey")
        val entry = cd.find(member) ?: error("Missing ZIP member: $member")
        check(!ZipMemberCover.rejectIfTooLarge(entry, notify = true)) { "ZIP member too large" }
        check(cd.extractToFile(entry, destination, ZipMemberCover.MAX_CACHE_BYTES)) { "Extract failed: $member" }
    }

    fun pageBytes(
        zipKey: String,
        prefix: String,
        imageNames: List<String>,
        index: Int,
    ): ByteArray {
        val member = zipFolderMember(prefix, imageNames[index])
        val dest = ZipMemberCover.destFile(zipKey, member)
        if (dest.isFile && dest.length() > 0L) return dest.readBytes()
        val cd = cd() ?: error("Cannot read ZIP: $zipKey")
        val entry = cd.find(member) ?: error("Missing ZIP member: $member")
        if (ZipMemberCover.rejectIfTooLarge(entry, notify = true)) {
            error("ZIP member too large")
        }
        return cd.extract(entry, maxBytes = ZipMemberCover.MAX_CACHE_BYTES)
            ?: error("Extract failed: $member")
    }

    override fun close() {
        val src = synchronized(lock) {
            closed = true
            directory = null
            source.also { source = null }
        }
        if (src != null) runCatching { src.close() }
    }
}
