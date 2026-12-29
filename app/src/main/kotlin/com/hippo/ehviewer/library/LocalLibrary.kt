package com.hippo.ehviewer.library

import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.ehviewer.core.database.LocalLibraryDatabase
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA
import com.ehviewer.core.database.model.LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_FOLDER
import com.ehviewer.core.database.model.LIBRARY_ROOT_ROLE_LIBRARY
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_ARCHIVE
import com.ehviewer.core.database.model.LOCAL_GALLERY_KIND_FOLDER
import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.database.model.LocalGalleryStoragePath
import com.ehviewer.core.database.roomDb
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.toOkioPath
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.ehviewer.core.util.withNonCancellableContext
import com.hippo.ehviewer.Settings
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

private const val URI_FLAGS = FLAG_GRANT_READ_URI_PERMISSION or FLAG_GRANT_WRITE_URI_PERMISSION

/** Single Room instance for local library + SMB source metadata. */
internal val localLibraryDb by lazy { roomDb<LocalLibraryDatabase>("local_library.db") }

sealed interface AddRootResult {
    data class Created(val id: Long) : AddRootResult
    data class UpgradedToLibrary(val id: Long) : AddRootResult
    data class AlreadyExists(val id: Long, val role: Int) : AddRootResult
}

object LocalLibrary {
    private val db get() = localLibraryDb

    private val scanMutex = Mutex()
    private val _scanning = MutableStateFlow(false)
    val scanning = _scanning.asStateFlow()

    fun rootsFlow(): Flow<List<LibraryRootEntity>> = db.libraryRootDao().listFlow()

    fun libraryRootsFlow(): Flow<List<LibraryRootEntity>> = db.libraryRootDao().listByRoleFlow(LIBRARY_ROOT_ROLE_LIBRARY)

    /** True when at least one scan-enabled library source exists. */
    suspend fun hasLibraryRoots(): Boolean = db.libraryRootDao().listByRole(LIBRARY_ROOT_ROLE_LIBRARY).isNotEmpty()

    fun folderOnlyRootsFlow(): Flow<List<LibraryRootEntity>> = db.libraryRootDao().listByRoleFlow(LIBRARY_ROOT_ROLE_FOLDER)

    fun galleriesFlow(): Flow<List<LocalGalleryEntity>> = db.localGalleryDao().listFlow()

    fun galleryStoragePathsForIdsFlow(ids: List<Long>): Flow<List<LocalGalleryStoragePath>> = db.localGalleryDao().storagePathsForIdsFlow(ids)

    suspend fun loadGalleriesByIds(ids: List<Long>): List<LocalGalleryEntity> = db.localGalleryDao().loadByIds(ids)

    fun searchGalleriesFlow(keyword: String): Flow<List<LocalGalleryEntity>> = db.localGalleryDao().searchFlow(keyword)

    suspend fun loadGallery(id: Long): LocalGalleryEntity? = db.localGalleryDao().load(id)

    suspend fun loadGalleryByContentPath(path: String): LocalGalleryEntity? = db.localGalleryDao().loadByContentPath(path)

    /**
     * Video file basenames the library scan stored under [relativeDir] for [rootId].
     * Used by the video-folder overlay so a Library tap does not browse-scan.
     */
    suspend fun videoFileNamesInFolder(rootId: Long, relativeDir: String): List<String>? {
        val rows = db.localGalleryDao().listByRootId(rootId)
        return FolderGalleryIndex.videoFileNamesFromLibraryRows(relativeDir, rows)
    }

    suspend fun galleriesForRoot(rootId: Long): List<LocalGalleryEntity> = db.localGalleryDao().listByRootId(rootId)

    suspend fun updateGalleryPageAndCover(id: Long, pageCount: Int, coverPath: String?) = db.localGalleryDao().updatePageAndCover(id, pageCount, coverPath)

    suspend fun updateGalleryPageAndCoverByContentPath(
        contentPath: String,
        pageCount: Int,
        coverPath: String?,
    ) = db.localGalleryDao().updatePageAndCoverByContentPath(contentPath, pageCount, coverPath)

    /** A successful photo-grid listing is authoritative for this folder's library count/cover. */
    suspend fun refreshFolderGallery(rootId: Long, relativeDir: String, names: List<String>) = withIOContext {
        val relative = FolderGalleryIndex.normalizeGalleryRelativeDir(relativeDir).ifEmpty { "." }
        val row = db.localGalleryDao().load(stableGalleryId(rootId, relative)) ?: return@withIOContext
        if (row.kind != LOCAL_GALLERY_KIND_FOLDER || row.rootId != rootId || row.relativePath != relative) return@withIOContext
        if (names.isEmpty()) {
            db.localGalleryDao().deleteByIds(listOf(row.id))
        } else {
            db.localGalleryDao().updatePageAndCover(row.id, names.size, (row.contentPath.toPath() / names.first()).toString())
        }
    }

    /**
     * Local archive confirmed to have no playable images:
     * mark [EmptyArchiveRegistry] (browse demotes gallery → regular file) and delete the library row.
     */
    suspend fun hideEmptyArchive(contentPath: String) {
        if (contentPath.isEmpty()) return
        EmptyArchiveRegistry.mark(contentPath)
        db.localGalleryDao().deleteByContentPath(contentPath)
        logcat("LocalLibrary") { "Removed non-image archive from library: $contentPath" }
    }

    suspend fun loadRoot(id: Long): LibraryRootEntity? = db.libraryRootDao().load(id)

    suspend fun listRoots(): List<LibraryRootEntity> = db.libraryRootDao().list()

    /**
     * Find the browse root that contains [archivePath] and the parent directory
     * relative path (for History → archive: land under parent with fromHistory).
     * Prefers the longest matching root prefix. Returns null when the file is not
     * under any configured local browse root (e.g. downloaded solid cache).
     */
    suspend fun resolveArchiveBrowseParent(archivePath: String): ArchiveBrowseParent? {
        val raw = (ZipPaths.parse(archivePath)?.first ?: archivePath).toPath()
        if (raw.toString().isEmpty()) return null
        var best: ArchiveBrowseParent? = null
        var bestRootLen = -1
        for (root in listRoots()) {
            val rp = rootPath(root) ?: continue
            val rootStr = rp.toString().trimEnd('/')
            if (rootStr.isEmpty()) continue
            // Match archive against this root's backend (SAF or MediaStore).
            val archive = resolveBrowsePath(
                raw,
                preferMediaStore = root.prefersMediaStore,
            ).toString().trimEnd('/')
            if (!archive.startsWith("$rootStr/")) continue
            if (rootStr.length < bestRootLen) continue
            val relFile = archive.removePrefix("$rootStr/").trimStart('/')
            if (relFile.isEmpty()) continue
            val parentRel = if (relFile.contains('/')) relFile.substringBeforeLast('/') else ""
            bestRootLen = rootStr.length
            best = ArchiveBrowseParent(
                rootId = root.id,
                rootDisplayName = root.displayName,
                rootPath = rp,
                parentRelativePath = parentRel,
            )
        }
        return best
    }

    /**
     * Add a SAF tree as [LIBRARY_ROOT_ROLE_LIBRARY] (scan + browse) or
     * [LIBRARY_ROOT_ROLE_FOLDER] (browse only).
     */
    suspend fun addRoot(
        treeUri: String,
        displayName: String,
        role: Int = LIBRARY_ROOT_ROLE_LIBRARY,
        accessMode: Int = LIBRARY_ROOT_ACCESS_MEDIA,
    ): AddRootResult = withNonCancellableContext {
        // NonCancellable: MediaStore whole-library scan often outlives the add screen.
        // Composition-scoped jobs (LaunchedEffect / rememberCoroutineScope) cancel on leave
        // and used to leave an empty library until manual rescan; SAF felt fine only because
        // single-folder scans usually finished while the user was still on the screen.
        withIOContext {
            val ctx = appCtx
            val media = isMediaStoreRootUri(treeUri)
            if (!media) {
                runCatching {
                    ctx.persistLibraryTreePermission(treeUri.toUri())
                }.onFailure { logcat(it) }
            }

            val existing = db.libraryRootDao().loadByTreeUri(treeUri)
            if (existing != null) {
                if (role == LIBRARY_ROOT_ROLE_LIBRARY && existing.role != LIBRARY_ROOT_ROLE_LIBRARY) {
                    db.libraryRootDao().update(
                        existing.copy(
                            role = LIBRARY_ROOT_ROLE_LIBRARY,
                            displayName = displayName.ifBlank { existing.displayName },
                        ),
                    )
                    scanRoot(existing.id)
                    MediaStoreWatch.onLibrarySourcesChanged()
                    return@withIOContext AddRootResult.UpgradedToLibrary(existing.id)
                }
                return@withIOContext AddRootResult.AlreadyExists(existing.id, existing.role)
            }

            // Folder picker (media) stores MediaStore. Folder picker (files) stores
            // file access. Device media is always MediaStore.
            val mode = when {
                media -> LIBRARY_ROOT_ACCESS_MEDIA
                accessMode == LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE -> LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
                else -> LIBRARY_ROOT_ACCESS_MEDIA
            }
            val id = db.libraryRootDao().insert(
                LibraryRootEntity(
                    treeUri = treeUri,
                    displayName = displayName,
                    addedAt = Clock.System.now().toEpochMilliseconds(),
                    role = role,
                    accessMode = mode,
                ),
            )
            if (role == LIBRARY_ROOT_ROLE_LIBRARY) {
                scanRoot(id)
                MediaStoreWatch.onLibrarySourcesChanged()
            }
            AddRootResult.Created(id)
        }
    }

    /**
     * Toggle MediaStore vs file access for a SAF library/folder source.
     * Device-media roots stay [LIBRARY_ROOT_ACCESS_MEDIA] (no archives).
     * Drops that source's folder index (same as delete-source) because listing
     * keys / children differ between backends. Rescans library-role roots so
     * the gallery set matches the new backend.
     */
    suspend fun setRootAccessMode(rootId: Long, accessMode: Int) = withNonCancellableContext {
        // Same as addRoot: Manage Sources' launchIO is cancelled on back, which used to
        // finish the walk then skip replaceForRoot (Room suspend after a blocking scan).
        withIOContext {
            val root = db.libraryRootDao().load(rootId) ?: return@withIOContext
            val mode = when {
                isMediaStoreRootUri(root.treeUri) -> LIBRARY_ROOT_ACCESS_MEDIA
                accessMode == LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE -> LIBRARY_ROOT_ACCESS_MEDIA_ARCHIVE
                else -> LIBRARY_ROOT_ACCESS_MEDIA
            }
            if (root.accessMode == mode) return@withIOContext
            db.libraryRootDao().updateAccessMode(rootId, mode)
            LocalFolderListing.cancelListingJobs(rootId)
            NetworkFolderIndexCache.deleteLocal(rootId)
            MediaStoreIndexStamp.clear(rootId)
            BrowseSession.invalidateLocalListing()
            // Drop in-memory stack if this root is open — paths may switch SAF ↔ MediaStore.
            if (BrowseSession.localStack.any { it.rootId == rootId }) {
                BrowseSession.localStack = emptyList()
            }
            if (root.role == LIBRARY_ROOT_ROLE_LIBRARY) {
                scanRoot(rootId)
            }
        }
    }

    /**
     * Add the whole device media library via [READ_MEDIA_IMAGES] /
     * [READ_MEDIA_VIDEO] (Aves-style), not SAF.
     * One root per role; reuses [MEDIASTORE_ROOT_URI] as the tree identity.
     */
    suspend fun addMediaStoreRoot(
        displayName: String,
        role: Int = LIBRARY_ROOT_ROLE_LIBRARY,
        music: Boolean = false,
    ): AddRootResult = addRoot(if (music) DEVICE_MUSIC_URI else MEDIASTORE_ROOT_URI, displayName, role)

    suspend fun removeRoot(root: LibraryRootEntity) = withNonCancellableContext {
        // NonCancellable: Manage Sources' launchIO is cancelled on back. A startup
        // scan can hold scanMutex for a long time; without this the delete never runs.
        withIOContext {
            // Serialize with scanRoot: otherwise a long MediaStore scan can finish after
            // delete and replaceForRoot() → SQLITE_CONSTRAINT_FOREIGNKEY (orphan ROOT_ID).
            scanMutex.withLock {
                // Resolve paths before the tree permission is released.
                val deletedPath = rootPath(root)?.toString()
                val otherRoots = db.libraryRootDao().list()
                    .filter { it.id != root.id }
                    .mapNotNull { other -> rootPath(other)?.toString()?.let { other.id to it } }
                val galleryRootByGid = db.localGalleryDao().listByRootId(root.id)
                    .associate { it.id to root.id }
                runCatching {
                    LocalHistory.deleteHistoryForLocalRoot(
                        rootId = root.id,
                        rootPath = deletedPath,
                        galleryRootByGid = galleryRootByGid,
                        otherRoots = otherRoots,
                    )
                }.onFailure { logcat(it) }
                if (!isMediaStoreRootUri(root.treeUri)) {
                    runCatching {
                        val uri = root.treeUri.toUri()
                        val permission = appCtx.contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri }
                        if (permission != null) {
                            val flags = (if (permission.isReadPermission) FLAG_GRANT_READ_URI_PERMISSION else 0) or
                                (if (permission.isWritePermission) FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                            appCtx.contentResolver.releasePersistableUriPermission(uri, flags)
                        }
                    }.onFailure { logcat(it) }
                }
                // CASCADE also clears galleries; explicit delete keeps behavior obvious if FK is off.
                db.localGalleryDao().deleteByRootId(root.id)
                db.libraryRootDao().delete(root)
                LocalFolderListing.cancelListingJobs(root.id)
                BrowseSession.invalidateLocalListing()
                NetworkFolderIndexCache.deleteLocal(root.id)
                MediaStoreIndexStamp.clear(root.id)
                if (root.role == LIBRARY_ROOT_ROLE_LIBRARY) {
                    MediaStoreWatch.onLibrarySourcesChanged()
                }
            }
        }
    }

    suspend fun rescanAll() = withNonCancellableContext {
        withIOContext {
            scanMutex.withLock {
                _scanning.value = true
                try {
                    val roots = db.libraryRootDao().listByRole(LIBRARY_ROOT_ROLE_LIBRARY)
                    for (root in roots) {
                        // Root may have been deleted while we scanned an earlier root.
                        if (db.libraryRootDao().load(root.id) == null) continue
                        scanRootLocked(root)
                    }
                } finally {
                    _scanning.value = false
                }
            }
        }
    }

    /**
     * App-startup library maintenance (background, non-blocking for UI):
     * - **Media mode**: skip the Images dump when MediaStore generation (API 30+)
     *   or a cheap [_ID, DATE_MODIFIED] fingerprint matches the last scan.
     * - **Archive / SAF mode**: no tree walk. Refresh folder galleries from MediaStore
     *   when that index changed; otherwise keep last folders and prune missing archives.
     */
    suspend fun startupMaintenance(forceMediaDump: Boolean = false) = withIOContext {
        scanMutex.withLock {
            _scanning.value = true
            try {
                val roots = db.libraryRootDao().listByRole(LIBRARY_ROOT_ROLE_LIBRARY)
                for (root in roots) {
                    if (db.libraryRootDao().load(root.id) == null) continue
                    val skip = !forceMediaDump
                    if (root.includesArchives) {
                        scanRootLocked(root, reuseKnownArchives = true, skipIfUnchanged = skip, maintenance = true, mediaOnlyRefresh = forceMediaDump)
                    } else {
                        scanRootLocked(root, skipIfUnchanged = skip, maintenance = true, mediaOnlyRefresh = forceMediaDump)
                    }
                }
            } finally {
                _scanning.value = false
            }
        }
    }

    suspend fun scanRoot(rootId: Long) = withNonCancellableContext {
        // NonCancellable: Privacy / Library / Manage Sources jobs die on back. The tree
        // walk is blocking so it still finishes, but the following Room write is suspend
        // and used to be skipped — library unchanged unless you stayed until the scan ended.
        withIOContext {
            scanMutex.withLock {
                _scanning.value = true
                try {
                    val root = db.libraryRootDao().load(rootId) ?: return@withLock
                    if (root.role != LIBRARY_ROOT_ROLE_LIBRARY) {
                        // Folder-only roots must never contribute library galleries.
                        clearRootGalleries(root.id)
                        return@withLock
                    }
                    scanRootLocked(root)
                } finally {
                    _scanning.value = false
                }
            }
        }
    }

    private suspend fun scanRootLocked(
        root: LibraryRootEntity,
        reuseKnownArchives: Boolean = false,
        skipIfUnchanged: Boolean = false,
        maintenance: Boolean = false,
        mediaOnlyRefresh: Boolean = false,
    ) {
        if (root.treeUri == DEVICE_MUSIC_URI) return
        if (root.role != LIBRARY_ROOT_ROLE_LIBRARY) {
            clearRootGalleries(root.id)
            return
        }
        val path = rootPath(root) ?: run {
            logcat("LocalLibrary") { "Library root not accessible: ${root.treeUri}" }
            if (db.libraryRootDao().load(root.id) != null) {
                clearRootGalleries(root.id)
            }
            return
        }
        // MediaStore virtual root is always a directory tree; skip FileSystem metadata check
        // which can mis-classify synthetic paths.
        if (!isMediaStoreRootUri(root.treeUri) && !path.isDirectory) {
            logcat("LocalLibrary") { "Library root is not a directory: $path" }
            if (db.libraryRootDao().load(root.id) != null) {
                clearRootGalleries(root.id)
            }
            return
        }
        if (isMediaStoreRootUri(root.treeUri) && !MediaPermissions.hasMediaAccess()) {
            logcat("LocalLibrary") { "Device media library root without media permission" }
            if (db.libraryRootDao().load(root.id) != null) {
                clearRootGalleries(root.id)
            }
            return
        }
        val previous = db.localGalleryDao().listByRootId(root.id)
        val msRoot = when {
            path.isMediaStorePath() -> path
            else -> tryConvertSafPathToMediaStore(path)
        }
        val canMs = msRoot != null && MediaPermissions.hasMediaAccess()
        // A media notification says nothing about archives or non-MediaStore providers.
        if (mediaOnlyRefresh && !canMs) return
        val mediaRelative = msRoot?.mediaStoreRelativeDir().orEmpty()
        var pendingStamp: MediaStoreIndexStamp? = null
        var skipMediaDump = false
        if (skipIfUnchanged && previous.isNotEmpty() && canMs) {
            val stored = MediaStoreIndexStamp.load(root.id)
            val generation = MediaStoreFs.libraryVolumeGeneration(mediaRelative)
            if (stored != null && stored.generationUnchanged(generation)) {
                skipMediaDump = true
            } else if (stored != null) {
                val stamp = MediaStoreFs.imageIndexStamp(mediaRelative)
                pendingStamp = stamp
                if (MediaStoreIndexStamp.shouldSkip(stored, stamp, hasGalleries = true)) {
                    MediaStoreIndexStamp.remember(root.id, stamp)
                    skipMediaDump = true
                }
            }
        }
        if (maintenance && previous.isNotEmpty() && (root.includesArchives || !canMs)) {
            // SAF / archive-mode startup: prune missing zips, keep last folder galleries.
            // No tree walk — new archives appear on a manual full rescan.
            if (skipMediaDump || !canMs) {
                writePrunedStartup(root, previous)
                return
            }
        }
        if (skipMediaDump && !root.includesArchives) {
            logcat("LocalLibrary") { "Skip unchanged MediaStore root ${root.id}" }
            return
        }
        val knownArchives = if (!mediaOnlyRefresh && (reuseKnownArchives || (skipIfUnchanged && root.includesArchives))) {
            LibraryScanner.groupKnownArchives(previous)
        } else {
            emptyMap()
        }
        val scanned = LibraryScanner.scan(
            root.id,
            path,
            rootDisplayName = root.displayName,
            includeArchives = root.includesArchives && !mediaOnlyRefresh,
            knownArchives = knownArchives,
            // A forced live MediaStore dump must not turn into a recursive SAF/archive scan.
            walkDirectories = !mediaOnlyRefresh && (!maintenance || previous.isEmpty()),
        )
        // Drop results if the root was removed while scanning (belt-and-suspenders with mutex).
        if (db.libraryRootDao().load(root.id) == null) {
            logcat("LocalLibrary") { "Skip scan write for deleted root ${root.id}" }
            return
        }
        val refreshed = if (mediaOnlyRefresh) {
            LibraryScanner.mergeMediaRefresh(previous, scanned.galleries)
        } else {
            scanned.galleries
        }
        val toWrite = preserveArchivePageCountsIfDisabled(previous, refreshed)
        // MediaStore scans throw on failed queries. A successful empty index is
        // authoritative, even if the fingerprint counts unsupported media names.
        if (toWrite.isEmpty() && previous.isNotEmpty() && !canMs) {
            logcat("LocalLibrary") {
                "Ignore empty scan without MediaStore for root ${root.id} (had ${previous.size} galleries)"
            }
            return
        }
        logcat("LocalLibrary") { "Scanned root ${root.id} (${root.displayName}): ${toWrite.size} galleries" }
        val wrote = writeRootGalleries(root.id, previous, toWrite)
        runCatching {
            FolderGalleryIndex.persistLocalFolderPages(
                rootId = root.id,
                configKey = LocalFolderListing.rootConfigKey(path, root.prefersMediaStore),
                rootAbs = path,
                pages = previous.filter { it.kind == LOCAL_GALLERY_KIND_FOLDER }
                    .associate { FolderGalleryIndex.normalizeGalleryRelativeDir(it.relativePath) to emptyList<String>() } + scanned.folderPages,
                videos = scanned.folderVideos,
            )
        }.onFailure {
            logcat(it)
        }
        if (canMs && wrote) {
            val stamp = pendingStamp ?: MediaStoreFs.imageIndexStamp(mediaRelative)
            MediaStoreIndexStamp.remember(root.id, stamp)
        }
    }

    /**
     * Startup for SAF / archive-mode roots when MediaStore is unchanged or unavailable:
     * drop missing archives, keep last folder galleries, no directory walk.
     */
    private suspend fun writePrunedStartup(
        root: LibraryRootEntity,
        previous: List<LocalGalleryEntity>,
    ) {
        val known = LibraryScanner.groupKnownArchives(previous)
        val keptArchives = LibraryScanner.keepExistingArchives(known)
        val folders = previous.filter { LibraryScanner.archiveFilePath(it) == null }
        val toWrite = preserveArchivePageCountsIfDisabled(previous, folders + keptArchives)
        if (toWrite.size == previous.size &&
            toWrite.map { it.id }.toSet() == previous.map { it.id }.toSet()
        ) {
            logcat("LocalLibrary") { "Skip unchanged SAF/archive root ${root.id} (prune)" }
            return
        }
        logcat("LocalLibrary") {
            "Pruned missing archives for root ${root.id}: ${previous.size} → ${toWrite.size}"
        }
        writeRootGalleries(root.id, previous, toWrite)
    }

    /**
     * Replace one root's gallery rows and drop history for ids / paths that disappeared
     * (startup scan and live-update reconcile).
     */
    private suspend fun writeRootGalleries(
        rootId: Long,
        previous: List<LocalGalleryEntity>,
        toWrite: List<LocalGalleryEntity>,
    ): Boolean {
        val keptIds = toWrite.mapTo(HashSet(toWrite.size)) { it.id }
        val removed = previous.filter { it.id !in keptIds }
        val wrote = runCatching {
            db.localGalleryDao().replaceForRoot(rootId, toWrite)
        }.onFailure {
            logcat(it)
        }.isSuccess
        if (wrote) purgeHistoryForRemovedGalleries(removed)
        return wrote
    }

    /** Wipe every gallery for [rootId] and matching history (inaccessible / demoted root). */
    private suspend fun clearRootGalleries(rootId: Long) {
        val previous = db.localGalleryDao().listByRootId(rootId)
        db.localGalleryDao().deleteByRootId(rootId)
        purgeHistoryForRemovedGalleries(previous)
    }

    private suspend fun purgeHistoryForRemovedGalleries(removed: List<LocalGalleryEntity>) {
        if (removed.isEmpty()) return
        runCatching {
            LocalHistory.deleteHistoryForRemovedGalleries(removed)
        }.onFailure { logcat(it) }
    }

    /**
     * Resolve the browse/scan root path.
     * SAF trees are upgraded to MediaStore when the root's [LibraryRootEntity.prefersMediaStore]
     * is set, media permission is granted, and the path maps to external storage.
     * Media+archive mode keeps the SAF path so local archives remain visible.
     * Stored [LibraryRootEntity.treeUri] is always the SAF backup for non-device roots.
     */
    fun rootPath(root: LibraryRootEntity): Path? {
        if (isMediaStoreRootUri(root.treeUri)) {
            return mediaStoreTreeUriToPath(root.treeUri)
        }
        val safPath = runCatching {
            val treeUri = root.treeUri.toUri()
            DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri),
            ).toOkioPath()
        }.getOrElse {
            logcat(it)
            null
        } ?: return null
        return resolveBrowsePath(safPath, preferMediaStore = root.prefersMediaStore)
    }

    /**
     * Apply MediaStore rows that changed since the last scan. One folder row and
     * one file row per matching library root — no descendant dump. A new file
     * appends its name to the folder index only when that index is already a
     * complete page list. An open reader keeps the page list it opened with.
     *
     * @return whether a retained folder cover has disappeared and needs reconciliation
     */
    internal suspend fun applyObservedMedia(files: List<MediaStoreLiveFile>): Boolean = withIOContext {
        scanMutex.withLock {
            val includeHidden = Settings.scanHiddenFiles.value
            val manualHidden = if (includeHidden) emptySet() else Settings.browseManualHiddenItems.value
            val roots = db.libraryRootDao().listByRole(LIBRARY_ROOT_ROLE_LIBRARY)
            var applied = 0
            var missingCover = false
            val checkedCovers = HashSet<Triple<String, String, Boolean>>()
            for (root in roots) {
                if (db.libraryRootDao().load(root.id) == null) continue
                if (root.treeUri == DEVICE_MUSIC_URI) continue
                val path = rootPath(root) ?: continue
                val msRoot = when {
                    path.isMediaStorePath() -> path
                    else -> tryConvertSafPathToMediaStore(path)
                } ?: continue
                if (!MediaPermissions.hasMediaAccess()) continue
                val mediaRelative = msRoot.mediaStoreRelativeDir()
                val configKey = LocalFolderListing.rootConfigKey(path, root.prefersMediaStore)
                for (file in files) {
                    if (MediaStoreVolumePath.volume(mediaRelative) == null &&
                        MediaStoreVolumePath.volume(file.parentRelative) != null
                    ) {
                        continue
                    }
                    val folderRel = SafMediaStoreListing.relativeUnderRoot(
                        mediaRelative,
                        file.parentRelative,
                    ) ?: continue
                    val folderKey = folderRel.ifEmpty { "." }
                    val fileRel = if (folderRel.isEmpty()) file.name else "$folderRel/${file.name}"
                    if (!includeHidden && (
                            BrowseManualHidePersist.isPathHidden(BrowseFolderId.local(root.id, fileRel), manualHidden) ||
                                (!file.video && "${BrowseFolderId.local(root.id, folderRel).key}/." in manualHidden)
                            )
                    ) {
                        continue
                    }
                    val folderId = if (file.video) {
                        libraryVideoFolderId(root.id, folderKey)
                    } else {
                        stableGalleryId(root.id, folderKey)
                    }
                    val fileId = if (file.video) {
                        libraryVideoFileId(root.id, fileRel)
                    } else {
                        libraryImageFileId(root.id, fileRel)
                    }
                    val existingFolder = db.localGalleryDao().load(folderId)
                    val existingFile = db.localGalleryDao().load(fileId)
                    val planned = MediaStoreLiveUpdate.plan(
                        rootId = root.id,
                        rootDisplayName = root.displayName,
                        safRoot = path,
                        folderRelative = folderRel,
                        file = file,
                        existingFolder = existingFolder,
                        existingFile = existingFile,
                        includeHidden = includeHidden,
                    ) ?: continue
                    val coverName = existingFolder?.coverPath?.takeIf {
                        it == planned.folder.coverPath && it != planned.file.contentPath
                    }?.toPath()?.name
                    if (!missingCover && coverName != null && checkedCovers.add(Triple(file.parentRelative, coverName, file.video))) {
                        // A provider can report only the new item when it replaces several files.
                        // Verify the retained cover in MediaStore before trusting the incremental update.
                        missingCover = runCatching {
                            !MediaStoreFs.containsCover(file.parentRelative, coverName, file.video)
                        }.onFailure { logcat(it) }.getOrDefault(false)
                    }
                    db.localGalleryDao().upsertAll(listOf(planned.folder, planned.file))
                    applied++
                    if (planned.insertedNewFile) {
                        appendObservedFolderIndex(
                            rootId = root.id,
                            configKey = configKey,
                            rootAbs = path,
                            planned = planned,
                            previousPageCount = existingFolder?.pageCount ?: 0,
                        )
                    }
                }
            }
            if (applied > 0) {
                logcat("LocalLibrary") { "MediaStore live update: $applied" }
            }
            missingCover
        }
    }

    private suspend fun appendObservedFolderIndex(
        rootId: Long,
        configKey: String,
        rootAbs: Path,
        planned: PlannedMediaRow,
        previousPageCount: Int,
    ) {
        val previous = if (planned.video) {
            FolderGalleryIndex.loadLocalVideos(rootId, configKey, planned.folderDir, rootAbs)
        } else {
            FolderGalleryIndex.loadLocal(rootId, configKey, planned.folderDir, rootAbs)
        }
        if (!MediaStoreLiveUpdate.indexIsComplete(previous, previousPageCount)) return
        val next = MediaStoreLiveUpdate.appendSortedName(previous.orEmpty(), planned.file.title)
        if (next == previous) return
        if (planned.video) {
            FolderGalleryIndex.persistLocalFolderPages(
                rootId = rootId,
                configKey = configKey,
                rootAbs = rootAbs,
                pages = emptyMap(),
                videos = mapOf(planned.folderDir to next),
            )
        } else {
            FolderGalleryIndex.persistLocalFolderPages(
                rootId = rootId,
                configKey = configKey,
                rootAbs = rootAbs,
                pages = mapOf(planned.folderDir to next),
            )
        }
    }

    /**
     * Prefer MediaStore for gallery open when the gallery path was stored as SAF and
     * the owning root wants media mode; otherwise keep the stored path (archives stay SAF).
     */
    fun contentPath(gallery: LocalGalleryEntity): Path {
        val path = gallery.contentPath.toPath()
        if (path.isMediaStorePath()) return path
        // Archives are never in MediaStore — keep file access path.
        if (isArchiveFileName(path.name)) return path
        return resolveBrowsePath(path)
    }
}

/**
 * When archive page-count scanning is off, [LibraryScanner] writes 0 instead of
 * opening archives. Keep reader-updated DB totals so a rescan does not wipe them.
 */
private fun preserveArchivePageCountsIfDisabled(
    previous: List<LocalGalleryEntity>,
    scanned: List<LocalGalleryEntity>,
): List<LocalGalleryEntity> {
    if (Settings.browseArchivePageCount.value) return scanned
    val prev = previous.asSequence()
        .filter { it.kind == LOCAL_GALLERY_KIND_ARCHIVE && it.pageCount > 0 }
        .associateBy { it.contentPath }
    if (prev.isEmpty()) return scanned
    var changed = false
    val out = scanned.map { gallery ->
        if (gallery.kind != LOCAL_GALLERY_KIND_ARCHIVE || gallery.pageCount > 0) {
            gallery
        } else {
            val old = prev[gallery.contentPath] ?: return@map gallery
            changed = true
            gallery.copy(pageCount = old.pageCount)
        }
    }
    return if (changed) out else scanned
}

/** Parent browse folder for a local archive under a configured root. */
data class ArchiveBrowseParent(
    val rootId: Long,
    val rootDisplayName: String,
    val rootPath: Path,
    /** Relative path from root to the archive's parent dir; empty = root. */
    val parentRelativePath: String,
)

internal fun Context.persistLibraryTreePermission(treeUri: Uri) {
    try {
        contentResolver.takePersistableUriPermission(treeUri, URI_FLAGS)
    } catch (_: SecurityException) {
        // A picker can grant a persistable read-only tree.
        contentResolver.takePersistableUriPermission(treeUri, FLAG_GRANT_READ_URI_PERMISSION)
    }
}

fun Context.displayNameForTreeUri(treeUri: String): String {
    if (isMediaStoreRootUri(treeUri)) return displayNameForMediaStoreTree(treeUri)
    val uri = treeUri.toUri()
    return (
        runCatching {
            val document = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            contentResolver.query(document, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
            ?: runCatching {
                DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':')
                    .substringAfterLast('/')
                    .ifEmpty { null }
            }.getOrNull()
            ?: uri.lastPathSegment
            ?: "Library"
        ).safFolderLabel()
}
