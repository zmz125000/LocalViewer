package com.hippo.ehviewer.library

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okio.Path
import okio.Path.Companion.toPath

/**
 * Legacy cap constant (kept for call sites / docs). Local folder browse now uses the
 * same full-peek [classifyRemoteListingWithPeeks] path as SMB/WebDAV (exact page counts,
 * leaf promote) via [LocalFolderListing] — this value is no longer an early-exit budget.
 */
const val BROWSE_IMAGE_SCAN_CAP = 128

/**
 * In-memory browse state for the app process.
 * Survives navigating to the reader (unlike [androidx.compose.runtime.remember]).
 */
object BrowseSession {
    internal val mutationRefresh = BrowseMutationRefresh()
    private val _localMutations = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val localMutations = _localMutations.asSharedFlow()

    fun notifyLocalMutation(parents: List<String>) {
        mutationRefresh.changed(parents.map { TransferLocation(ExplorerWindows.Kind.Local, 0, it) })
        LocalFolderListing.cancelMutatedListingJobs()
        parents.forEach { invalidateLocalRawChildren(it) }
        _localMutations.tryEmit(Unit)
    }

    private val _smbMutations = MutableSharedFlow<Pair<Long, String>>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val smbMutations = _smbMutations.asSharedFlow()

    fun notifySmbMutation(sourceId: Long, parent: String) {
        com.hippo.ehviewer.smb.SmbGateway.cancelListingsForMutation(sourceId, parent)
        mutationRefresh.changed(listOf(TransferLocation(ExplorerWindows.Kind.Smb, sourceId, parent)))
        invalidateSmbRawChildren(sourceId, parent)
        _smbMutations.tryEmit(sourceId to parent.trim('/'))
    }

    private val _webDavMutations = MutableSharedFlow<Pair<Long, String>>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val webDavMutations = _webDavMutations.asSharedFlow()

    fun notifyWebDavMutation(sourceId: Long, parent: String) {
        com.hippo.ehviewer.webdav.WebDavGateway.cancelListingsForMutation(sourceId, parent)
        mutationRefresh.changed(listOf(TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, parent)))
        invalidateWebDavRawChildren(sourceId, parent)
        _webDavMutations.tryEmit(sourceId to parent.trim('/'))
    }

    // --- Local folder path stack ---
    data class LocalFrame(
        val rootId: Long,
        val path: String,
        val title: String,
        val relativePath: String,
        /**
         * When true, SAF paths may be rewritten to MediaStore for this root.
         * When false, keep file access so archives remain visible.
         */
        val preferMediaStore: Boolean = true,
        /**
         * Virtual image-only view of a folder gallery (long-press). Forces grid of
         * direct image files; does not change global list/content mode.
         */
        val photoGrid: Boolean = false,
        /**
         * Virtual video-folder overlay (Library video folder tap). Locks Video
         * content filter for this frame; does not change global list/content mode.
         */
        val videoFolder: Boolean = false,
        /**
         * When non-null, [path] is a ZIP/CBZ file and this frame browses inside it.
         * `""` = zip root; `"Album"` / `"S/leaf"` = prefix inside the archive.
         * Null = normal filesystem folder.
         */
        val zipInnerRel: String? = null,
        /** Initial photo-grid sort requested when opening this frame. */
        val photoGridStartsWithDateSort: Boolean? = null,
    ) {
        val isZipBrowse: Boolean get() = zipInnerRel != null
    }

    @Volatile
    var localStack: List<LocalFrame> = emptyList()

    // --- SMB path segments per source ---
    // Empty list means "at share root" and is distinct from "never opened" (null / missing key).
    private val smbSegments = ConcurrentHashMap<Long, List<String>>()

    fun smbSegments(sourceId: Long): List<String> = smbSegments[sourceId].orEmpty()

    /** Null if this source has not been opened in this process yet. */
    fun smbSegmentsOrNull(sourceId: Long): List<String>? = smbSegments[sourceId]

    fun setSmbSegments(sourceId: Long, segments: List<String>) {
        smbSegments[sourceId] = segments
    }

    /**
     * When true, the next [com.hippo.ehviewer.ui.screen.SmbBrowserScreen] goUp leaves
     * the browser (opened from History/Library/Fav with
     * [com.hippo.ehviewer.Settings.alwaysExitToDir] off). Cleared on enterDir or after use.
     */
    private val smbExitToOrigin = ConcurrentHashMap<Long, Boolean>()

    fun smbExitToOrigin(sourceId: Long): Boolean = smbExitToOrigin[sourceId] == true

    fun setSmbExitToOrigin(sourceId: Long, value: Boolean) {
        if (value) smbExitToOrigin[sourceId] = true else smbExitToOrigin.remove(sourceId)
    }

    /** Drop path stack for a source (e.g. share/pathPrefix edited). */
    fun clearSmbSegments(sourceId: Long) {
        smbSegments[sourceId] = emptyList()
        smbPhotoGridState.remove(sourceId)
        smbExitToOrigin.remove(sourceId)
    }

    /**
     * When non-null, the SMB browser shows a photo-grid (image-only) overlay for that
     * relative directory path (process lifetime; survives reader navigation).
     * [enteredFromParent] true when open entered a child path — back should leave that
     * directory and return to the parent listing, not stay inside the gallery folder.
     * [exitToOrigin] true when opened from History/Library with
     * [com.hippo.ehviewer.Settings.alwaysExitToDir] off — back leaves the browser
     * (same idea as reader → History/Library).
     */
    data class PhotoGridOverlay(
        val dir: String,
        val enteredFromParent: Boolean,
        val exitToOrigin: Boolean = false,
    )

    private val smbPhotoGridState = ConcurrentHashMap<Long, PhotoGridOverlay>()

    fun smbPhotoGrid(sourceId: Long): PhotoGridOverlay? = smbPhotoGridState[sourceId]

    fun smbPhotoGridDir(sourceId: Long): String? = smbPhotoGridState[sourceId]?.dir

    fun setSmbPhotoGrid(
        sourceId: Long,
        relativeDir: String?,
        enteredFromParent: Boolean = false,
        exitToOrigin: Boolean = false,
    ) {
        if (relativeDir == null) {
            smbPhotoGridState.remove(sourceId)
        } else {
            smbPhotoGridState[sourceId] =
                PhotoGridOverlay(relativeDir, enteredFromParent, exitToOrigin)
        }
    }

    fun isSmbPhotoGrid(sourceId: Long, relativeDir: String): Boolean = smbPhotoGridState[sourceId]?.dir == relativeDir

    // --- Listing cache (session) ---
    private val localListings = ConcurrentHashMap<String, CachedLocalListing>()
    private val smbListings = ConcurrentHashMap<String, CachedRemoteListing>()

    /** Raw child rows from a list/peek of that exact directory (process lifetime). */
    private val localRawChildren = ConcurrentHashMap<String, List<RemoteChild>>()
    private val smbRawChildren = ConcurrentHashMap<String, List<RemoteChild>>()
    private val webDavRawChildren = ConcurrentHashMap<String, List<RemoteChild>>()

    /** Whether this process completed a media scan, a plain list, or only has a provisional listing. */
    enum class RemoteListingState { NeedsScan, ScanComplete, PlainComplete }

    data class CachedRemoteListing(
        val entries: List<BrowseEntryRemote>,
        val state: RemoteListingState,
    ) {
        constructor(entries: List<BrowseEntryRemote>, sessionCurrent: Boolean) :
            this(entries, if (sessionCurrent) RemoteListingState.ScanComplete else RemoteListingState.NeedsScan)

        val sessionCurrent get() = state != RemoteListingState.NeedsScan
    }

    /** Same generation flag as [CachedRemoteListing], for local SAF/FS folder browse. */
    data class CachedLocalListing(
        val entries: List<BrowseEntryRemote>,
        val sessionCurrent: Boolean,
    )

    fun getLocalCachedListing(pathKey: String): CachedLocalListing? = localListings[pathKey]

    fun getLocalListing(pathKey: String): List<BrowseEntry>? {
        val cached = localListings[pathKey] ?: return null
        return materializeLocalEntries(pathKey.toPath(), cached.entries)
    }

    fun isLocalListingSessionCurrent(pathKey: String): Boolean = localListings[pathKey]?.sessionCurrent == true

    /**
     * @param sessionCurrent true after a successful full/slim list in this process for [pathKey].
     *   Disk-hydrated listings must use false.
     */
    fun putLocalListing(
        pathKey: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
    ) {
        localListings[pathKey] = CachedLocalListing(entries = entries, sessionCurrent = sessionCurrent)
    }

    fun getLocalFolderCachedListing(rootId: Long, relativeDir: String): CachedLocalListing? = getLocalCachedListing(localFolderListingKey(rootId, relativeDir))

    fun isLocalFolderListingSessionCurrent(rootId: Long, relativeDir: String): Boolean = isLocalListingSessionCurrent(localFolderListingKey(rootId, relativeDir))

    /**
     * Write the per-source folder listing. [pathAlias] is an optional absolute-path
     * mirror for callers that only have a Path (siblings / [LocalFolderListing.listDirectorySync]).
     */
    fun putLocalFolderListing(
        rootId: Long,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
        pathAlias: Path? = null,
    ) {
        putLocalListing(localFolderListingKey(rootId, relativeDir), entries, sessionCurrent)
        if (pathAlias != null) {
            putLocalListing(pathKey(pathAlias), entries, sessionCurrent)
        }
    }

    fun invalidateLocalListing(pathKey: String? = null) {
        if (pathKey == null) {
            localListings.clear()
            localRawChildren.clear()
        } else {
            localListings.remove(pathKey)
            invalidatePrefixed(localRawChildren, pathKey, "$pathKey/")
        }
    }

    fun invalidateLocalFolderListing(rootId: Long, relativeDir: String, pathAlias: Path? = null) {
        invalidateLocalListing(localFolderListingKey(rootId, relativeDir))
        if (pathAlias != null) invalidateLocalListing(pathKey(pathAlias))
    }

    /** A confirmed deletion removes the folder, descendants and path-based aliases. */
    fun invalidateLocalFolderListingsUnder(rootId: Long, relativeDir: String, pathAlias: Path) {
        val exact = localFolderListingKey(rootId, relativeDir)
        invalidatePrefixed(localListings, exact, "$exact/")
        invalidateLocalZipListingsUnder(rootId, relativeDir)
        val alias = pathKey(pathAlias)
        invalidatePrefixed(localListings, alias, "$alias/")
        invalidateLocalRawChildren(alias)
    }

    /**
     * Demote a known-empty archive gallery to a regular file in every cached listing
     * so the row stays visible without the gallery tag (process lifetime).
     *
     * [archiveKey] is a local content path, or `smb:id:rel` / `webdav:id:rel`.
     */
    fun demoteArchiveInListings(archiveKey: String) {
        if (archiveKey.isEmpty()) return
        if (!archiveKey.startsWith("smb:") && !archiveKey.startsWith("webdav:")) {
            for ((k, cached) in localListings) {
                val base = k.toPath()
                var changed = false
                val next = cached.entries.map { e ->
                    if (e is BrowseEntryRemote.ArchiveGallery) {
                        val parent = if (e.parentRelativeName.isEmpty()) {
                            base
                        } else {
                            base.resolveRelative(e.parentRelativeName)
                        }
                        val path = parent / e.fileName
                        if (path.toString() == archiveKey) {
                            changed = true
                            e.toRegularFile()
                        } else {
                            e
                        }
                    } else {
                        e
                    }
                }
                if (changed) localListings[k] = cached.copy(entries = next)
            }
            return
        }
        val remoteRel = when {
            archiveKey.startsWith("smb:") ->
                archiveKey.removePrefix("smb:").substringAfter(':', missingDelimiterValue = "")
            archiveKey.startsWith("webdav:") ->
                archiveKey.removePrefix("webdav:").substringAfter(':', missingDelimiterValue = "")
            else -> null
        }
        if (remoteRel.isNullOrEmpty()) return
        fun demoteRemote(map: ConcurrentHashMap<String, CachedRemoteListing>) {
            for ((k, cached) in map) {
                val dir = k.substringAfterLast('|')
                var changed = false
                val next = cached.entries.map { e ->
                    if (e is BrowseEntryRemote.ArchiveGallery &&
                        joinRemoteArchivePath(dir, e.parentRelativeName, e.fileName) == remoteRel
                    ) {
                        changed = true
                        e.toRegularFile()
                    } else {
                        e
                    }
                }
                if (changed) map[k] = cached.copy(entries = next)
            }
        }
        demoteRemote(smbListings)
        demoteRemote(webDavListings)
    }

    fun smbListingKey(sourceId: Long, relativeDir: String) = "$sourceId|$relativeDir"

    fun getSmbListing(sourceId: Long, relativeDir: String): List<BrowseEntryRemote>? = smbListings[smbListingKey(sourceId, relativeDir)]?.entries

    fun getSmbCachedListing(sourceId: Long, relativeDir: String): CachedRemoteListing? = smbListings[smbListingKey(sourceId, relativeDir)]

    fun isSmbListingSessionCurrent(sourceId: Long, relativeDir: String): Boolean = smbListings[smbListingKey(sourceId, relativeDir)]?.sessionCurrent == true

    /**
     * @param sessionCurrent true after a successful full/slim list in this process for [relativeDir].
     *   Disk-hydrated listings must use false.
     */
    fun putSmbListing(
        sourceId: Long,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
    ) {
        smbListings[smbListingKey(sourceId, relativeDir)] =
            CachedRemoteListing(entries = entries, sessionCurrent = sessionCurrent)
    }

    fun invalidateSmbListing(sourceId: Long, relativeDir: String? = null) {
        if (relativeDir == null) {
            val prefix = "$sourceId|"
            smbListings.keys.filter { it.startsWith(prefix) }.forEach { smbListings.remove(it) }
            smbRawChildren.keys.filter { it.startsWith(prefix) }.forEach { smbRawChildren.remove(it) }
        } else {
            smbListings.remove(smbListingKey(sourceId, relativeDir))
            invalidateSmbRawChildren(sourceId, relativeDir)
        }
    }

    /** Drop [relativeDir] and every nested zip-as-dir interior (`dir/file.zip`, `dir/file.zip/Album`). */
    fun invalidateSmbListingsUnder(sourceId: Long, relativeDir: String) {
        val exact = smbListingKey(sourceId, relativeDir)
        val nested = "$exact/"
        smbListings.keys.filter { it == exact || it.startsWith(nested) }.forEach { smbListings.remove(it) }
        smbRawChildren.keys.filter { it == exact || it.startsWith(nested) }.forEach { smbRawChildren.remove(it) }
    }

    fun invalidateAllSmbListings() {
        smbListings.clear()
        smbRawChildren.clear()
    }

    // --- WebDAV path segments / listings (mirror SMB session keys) ---
    private val webDavSegments = ConcurrentHashMap<Long, List<String>>()
    private val webDavListings = ConcurrentHashMap<String, CachedRemoteListing>()
    private val webDavPlainListings = ConcurrentHashMap<String, CachedRemoteListing>()

    fun getWebDavPlainListing(sourceId: Long, relativeDir: String): CachedRemoteListing? = webDavPlainListings[webDavListingKey(sourceId, relativeDir)]

    fun putWebDavPlainListing(sourceId: Long, relativeDir: String, entries: List<BrowseEntryRemote>) {
        webDavPlainListings[webDavListingKey(sourceId, relativeDir)] =
            CachedRemoteListing(entries, RemoteListingState.PlainComplete)
    }

    fun webDavSegmentsOrNull(sourceId: Long): List<String>? = webDavSegments[sourceId]

    fun setWebDavSegments(sourceId: Long, segments: List<String>) {
        webDavSegments[sourceId] = segments
    }

    /** Same as [smbExitToOrigin] for WebDAV browser. */
    private val webDavExitToOrigin = ConcurrentHashMap<Long, Boolean>()

    fun webDavExitToOrigin(sourceId: Long): Boolean = webDavExitToOrigin[sourceId] == true

    fun setWebDavExitToOrigin(sourceId: Long, value: Boolean) {
        if (value) webDavExitToOrigin[sourceId] = true else webDavExitToOrigin.remove(sourceId)
    }

    fun clearWebDavSegments(sourceId: Long) {
        webDavSegments[sourceId] = emptyList()
        webDavPhotoGridState.remove(sourceId)
        webDavExitToOrigin.remove(sourceId)
    }

    private val webDavPhotoGridState = ConcurrentHashMap<Long, PhotoGridOverlay>()

    fun webDavPhotoGrid(sourceId: Long): PhotoGridOverlay? = webDavPhotoGridState[sourceId]

    fun webDavPhotoGridDir(sourceId: Long): String? = webDavPhotoGridState[sourceId]?.dir

    fun setWebDavPhotoGrid(
        sourceId: Long,
        relativeDir: String?,
        enteredFromParent: Boolean = false,
        exitToOrigin: Boolean = false,
    ) {
        if (relativeDir == null) {
            webDavPhotoGridState.remove(sourceId)
        } else {
            webDavPhotoGridState[sourceId] =
                PhotoGridOverlay(relativeDir, enteredFromParent, exitToOrigin)
        }
    }

    fun isWebDavPhotoGrid(sourceId: Long, relativeDir: String): Boolean = webDavPhotoGridState[sourceId]?.dir == relativeDir

    fun webDavListingKey(sourceId: Long, relativeDir: String) = "dav:$sourceId|$relativeDir"

    fun getWebDavListing(sourceId: Long, relativeDir: String): List<BrowseEntryRemote>? = webDavListings[webDavListingKey(sourceId, relativeDir)]?.entries

    fun getWebDavCachedListing(sourceId: Long, relativeDir: String): CachedRemoteListing? = webDavListings[webDavListingKey(sourceId, relativeDir)]

    fun isWebDavListingSessionCurrent(sourceId: Long, relativeDir: String): Boolean = webDavListings[webDavListingKey(sourceId, relativeDir)]?.sessionCurrent == true

    fun putWebDavListing(
        sourceId: Long,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
    ) {
        webDavListings[webDavListingKey(sourceId, relativeDir)] =
            CachedRemoteListing(entries = entries, sessionCurrent = sessionCurrent)
    }

    fun invalidateWebDavListing(sourceId: Long, relativeDir: String? = null) {
        if (relativeDir == null) {
            val prefix = "dav:$sourceId|"
            webDavListings.keys.filter { it.startsWith(prefix) }.forEach { webDavListings.remove(it) }
            webDavPlainListings.keys.removeAll { it.startsWith(prefix) }
            webDavRawChildren.keys.filter { it.startsWith(prefix) }.forEach { webDavRawChildren.remove(it) }
        } else {
            webDavListings.remove(webDavListingKey(sourceId, relativeDir))
            webDavPlainListings.remove(webDavListingKey(sourceId, relativeDir))
            invalidateWebDavRawChildren(sourceId, relativeDir)
        }
    }

    fun invalidateWebDavListingsUnder(sourceId: Long, relativeDir: String) {
        val exact = webDavListingKey(sourceId, relativeDir)
        val nested = "$exact/"
        webDavListings.keys.filter { it == exact || it.startsWith(nested) }.forEach { webDavListings.remove(it) }
        webDavPlainListings.keys.removeAll { it == exact || it.startsWith(nested) }
        webDavRawChildren.keys.filter { it == exact || it.startsWith(nested) }.forEach { webDavRawChildren.remove(it) }
    }

    /** Drop all WebDAV listing cache (network path change / app background). */
    fun invalidateAllWebDavListings() {
        webDavListings.keys.filter { it.startsWith("dav:") }.forEach { webDavListings.remove(it) }
        webDavPlainListings.clear()
        webDavRawChildren.keys.filter { it.startsWith("dav:") }.forEach { webDavRawChildren.remove(it) }
    }

    fun pathKey(path: Path): String = path.toString()

    /**
     * RAM key for a real local folder listing. Same identity as disk
     * (`local_{rootId}` + relativeDir) — not the SAF / MediaStore absolute path.
     * SAF document URIs and `mediastore:/…` for the same folder must not miss
     * each other, and two library roots must not share one listing.
     */
    fun localFolderListingKey(rootId: Long, relativeDir: String): String = "local:$rootId|${normalizeLocalRelativeDir(relativeDir)}"

    /**
     * RAM key for a local zip/cbz virtual directory listing. Not a filesystem path —
     * use [getLocalCachedListing], never [getLocalListing] (that materializes via [Path]).
     */
    fun localZipListingKey(rootId: Long, relativeDir: String): String = "zipasdir:$rootId|${normalizeLocalRelativeDir(relativeDir)}"

    /** Drop [relativeDir] and nested zip-as-dir interiors (`dir/file.zip`, `dir/file.zip/Album`). */
    fun invalidateLocalZipListingsUnder(rootId: Long, relativeDir: String) {
        val dir = normalizeBrowseRelativeDir(relativeDir)
        if (dir.isEmpty()) return
        val exact = localZipListingKey(rootId, dir)
        val nested = "$exact/"
        localListings.keys.filter { it == exact || it.startsWith(nested) }.forEach { localListings.remove(it) }
    }

    fun normalizeBrowseRelativeDir(relativeDir: String): String = relativeDir.replace('\\', '/').trim('/')

    /** Library DB uses `"."` for the source root; browse / disk listings use `""`. */
    fun normalizeLocalRelativeDir(relativeDir: String): String {
        val n = normalizeBrowseRelativeDir(relativeDir)
        return if (n == ".") "" else n
    }

    /**
     * Reuse a parent-folder peek when entering that child. [load] runs only on miss.
     * Protected system names are stripped so peek and enter-dir listings match.
     */
    fun rememberLocalRawChildren(pathKey: String, load: () -> List<RemoteChild>): List<RemoteChild> {
        localRawChildren[pathKey]?.let { return it }
        val started = networkSourceGuard.listingStarted()
        val children = load().withoutProtectedSystemNames()
        networkSourceGuard.listed(TransferLocation(ExplorerWindows.Kind.Local, 0, pathKey), children.map { it.name }, started)
        return localRawChildren.putIfAbsent(pathKey, children) ?: children
    }

    fun peekLocalRawChildren(pathKey: String): List<RemoteChild>? = localRawChildren[pathKey]

    suspend fun rememberSmbRawChildren(
        sourceId: Long,
        relativeDir: String,
        load: suspend () -> List<RemoteChild>,
    ): List<RemoteChild> {
        val key = smbListingKey(sourceId, normalizeBrowseRelativeDir(relativeDir))
        smbRawChildren[key]?.let { return it }
        val started = networkSourceGuard.listingStarted()
        val children = load().withoutProtectedSystemNames()
        networkSourceGuard.listed(TransferLocation(ExplorerWindows.Kind.Smb, sourceId, relativeDir), children.map { it.name }, started)
        return smbRawChildren.putIfAbsent(key, children) ?: children
    }

    fun peekSmbRawChildren(sourceId: Long, relativeDir: String): List<RemoteChild>? {
        val key = smbListingKey(sourceId, normalizeBrowseRelativeDir(relativeDir))
        return smbRawChildren[key]
    }

    suspend fun rememberWebDavRawChildren(
        sourceId: Long,
        relativeDir: String,
        load: suspend () -> List<RemoteChild>,
    ): List<RemoteChild> {
        val key = webDavListingKey(sourceId, normalizeBrowseRelativeDir(relativeDir))
        webDavRawChildren[key]?.let { return it }
        val started = networkSourceGuard.listingStarted()
        val children = load().withoutProtectedSystemNames()
        networkSourceGuard.listed(TransferLocation(ExplorerWindows.Kind.WebDav, sourceId, relativeDir), children.map { it.name }, started)
        return webDavRawChildren.putIfAbsent(key, children) ?: children
    }

    fun peekWebDavRawChildren(sourceId: Long, relativeDir: String): List<RemoteChild>? {
        val key = webDavListingKey(sourceId, normalizeBrowseRelativeDir(relativeDir))
        return webDavRawChildren[key]
    }

    fun invalidateSmbRawChildren(sourceId: Long, relativeDir: String) {
        val dir = normalizeBrowseRelativeDir(relativeDir)
        val exact = smbListingKey(sourceId, dir)
        val descendantPrefix = if (dir.isEmpty()) "$sourceId|" else "$exact/"
        invalidatePrefixed(smbRawChildren, exact, descendantPrefix)
    }

    fun invalidateWebDavRawChildren(sourceId: Long, relativeDir: String) {
        val dir = normalizeBrowseRelativeDir(relativeDir)
        val exact = webDavListingKey(sourceId, dir)
        val descendantPrefix = if (dir.isEmpty()) "dav:$sourceId|" else "$exact/"
        invalidatePrefixed(webDavRawChildren, exact, descendantPrefix)
    }

    fun invalidateLocalRawChildren(pathKey: String) {
        invalidatePrefixed(localRawChildren, pathKey, "$pathKey/")
    }

    private fun invalidatePrefixed(
        map: ConcurrentHashMap<String, *>,
        exact: String,
        descendantPrefix: String,
    ) {
        val stale = buildList {
            if (map.containsKey(exact)) add(exact)
            map.keys.forEach { key -> if (key.startsWith(descendantPrefix)) add(key) }
        }
        stale.forEach { map.remove(it) }
    }

    // --- Folder search filter (per directory; process lifetime) ---
    // Survives reader navigation and restores when climbing back to a parent folder.
    data class FolderSearchUi(
        val active: Boolean = false,
        val keyword: String = "",
        /** Last IME Search query for the Search section (independent of [keyword]). */
        val submittedKeyword: String = "",
        val submitGeneration: Int = 0,
    ) {
        val isEmpty: Boolean get() = !active && keyword.isEmpty() && submittedKeyword.isEmpty()
    }

    /**
     * Completed deep-search hits for a folder. Same lifetime as [FolderSearchUi];
     * returning from the reader must not re-walk the tree.
     */
    data class FolderSearchHits(
        val submittedKeyword: String,
        val submitGeneration: Int,
        val includeHidden: Boolean,
        val hits: List<Any>,
    )

    private val folderSearch = ConcurrentHashMap<String, FolderSearchUi>()
    private val folderSearchHits = ConcurrentHashMap<String, FolderSearchHits>()

    fun localFolderSearchKey(path: String) = "local:$path"

    fun smbFolderSearchKey(sourceId: Long, relativeDir: String) = "smb:$sourceId|$relativeDir"

    fun webDavFolderSearchKey(sourceId: Long, relativeDir: String) = "dav:$sourceId|$relativeDir"

    fun getFolderSearch(key: String): FolderSearchUi = folderSearch[key] ?: FolderSearchUi()

    fun putFolderSearch(key: String, ui: FolderSearchUi) {
        if (key.isEmpty()) return
        if (ui.isEmpty) {
            folderSearch.remove(key)
            folderSearchHits.remove(key)
        } else {
            folderSearch[key] = ui
            if (ui.submittedKeyword.isEmpty()) folderSearchHits.remove(key)
        }
    }

    fun putFolderSearchHits(key: String, hits: FolderSearchHits) {
        if (key.isEmpty() || hits.submittedKeyword.isEmpty()) {
            folderSearchHits.remove(key)
            return
        }
        folderSearchHits[key] = hits
    }

    fun clearFolderSearchHits(key: String) {
        if (key.isNotEmpty()) folderSearchHits.remove(key)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> peekFolderSearchHits(key: String): List<T> {
        if (key.isEmpty()) return emptyList()
        return folderSearchHits[key]?.hits as? List<T> ?: emptyList()
    }

    /**
     * Hits that match this submit. Null means the Search section should run again.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T> cachedFolderSearchHits(
        key: String,
        submittedKeyword: String,
        submitGeneration: Int,
        includeHidden: Boolean,
    ): List<T>? {
        if (key.isEmpty() || submittedKeyword.isEmpty()) return null
        val rec = folderSearchHits[key] ?: return null
        if (rec.submittedKeyword != submittedKeyword ||
            rec.submitGeneration != submitGeneration ||
            rec.includeHidden != includeHidden
        ) {
            return null
        }
        return rec.hits as List<T>
    }

    // --- Browse list scroll (per directory; process lifetime) ---
    data class ListScrollPosition(val index: Int, val offset: Int = 0)

    private val localScroll = ConcurrentHashMap<String, ListScrollPosition>()
    private val smbScroll = ConcurrentHashMap<String, ListScrollPosition>()

    /** Child folder name to reveal when no exact scroll is stored (explorer-style). */
    private val localAnchor = ConcurrentHashMap<String, String>()
    private val smbAnchor = ConcurrentHashMap<String, String>()

    /** Scroll map key: path + list/grid mode so switching mode keeps separate positions. */
    fun scrollModeKey(pathKey: String, listMode: Int): String = "$pathKey#m$listMode"

    fun saveLocalScroll(pathKey: String, index: Int, offset: Int, listMode: Int = 0) {
        if (pathKey.isEmpty()) return
        localScroll[scrollModeKey(pathKey, listMode)] =
            ListScrollPosition(index, offset.coerceAtLeast(0))
    }

    fun localScroll(pathKey: String, listMode: Int = 0): ListScrollPosition? = localScroll[scrollModeKey(pathKey, listMode)]

    fun setLocalScrollAnchor(pathKey: String, childName: String) {
        if (pathKey.isEmpty() || childName.isEmpty()) return
        localAnchor[pathKey] = childName
    }

    fun takeLocalScrollAnchor(pathKey: String): String? = localAnchor.remove(pathKey)

    fun saveSmbScroll(sourceId: Long, relativeDir: String, index: Int, offset: Int, listMode: Int = 0) {
        smbScroll[scrollModeKey(smbListingKey(sourceId, relativeDir), listMode)] =
            ListScrollPosition(index, offset.coerceAtLeast(0))
    }

    fun smbScroll(sourceId: Long, relativeDir: String, listMode: Int = 0): ListScrollPosition? = smbScroll[scrollModeKey(smbListingKey(sourceId, relativeDir), listMode)]

    fun setSmbScrollAnchor(sourceId: Long, relativeDir: String, childName: String) {
        if (childName.isEmpty()) return
        smbAnchor[smbListingKey(sourceId, relativeDir)] = childName
    }

    fun takeSmbScrollAnchor(sourceId: Long, relativeDir: String): String? = smbAnchor.remove(smbListingKey(sourceId, relativeDir))

    // --- Folder-view section collapse (per directory; process lifetime) ---

    /**
     * Collapsed section names ([com.hippo.ehviewer.ui.main.BrowseFolderSection]) keyed by
     * folder path (`pathKey` / `smb:id|dir` / `dav:…`). Hide in one folder does not affect
     * another. Not written to disk.
     */
    private val collapsedBrowseSectionsByFolder = ConcurrentHashMap<String, Set<String>>()

    fun collapsedBrowseSections(folderKey: String): Set<String> {
        if (folderKey.isEmpty()) return emptySet()
        return collapsedBrowseSectionsByFolder[folderKey].orEmpty()
    }

    fun setCollapsedBrowseSections(folderKey: String, names: Set<String>) {
        if (folderKey.isEmpty()) return
        if (names.isEmpty()) {
            collapsedBrowseSectionsByFolder.remove(folderKey)
        } else {
            collapsedBrowseSectionsByFolder[folderKey] = names
        }
    }

    /**
     * Sections the user has tapped in this folder. Untouched sections follow
     * [defaultCollapsed] (Recent lock/tick); touched sections follow [collapsedBrowseSections].
     */
    private val collapsedBrowseTouchedByFolder = ConcurrentHashMap<String, Set<String>>()

    fun collapsedBrowseTouched(folderKey: String): Set<String> {
        if (folderKey.isEmpty()) return emptySet()
        return collapsedBrowseTouchedByFolder[folderKey].orEmpty()
    }

    fun setCollapsedBrowseTouched(folderKey: String, names: Set<String>) {
        if (folderKey.isEmpty()) return
        if (names.isEmpty()) {
            collapsedBrowseTouchedByFolder.remove(folderKey)
        } else {
            collapsedBrowseTouchedByFolder[folderKey] = names
        }
    }

    /**
     * Recent strip full-list vs the preview rows, per folder. Null means the user has not
     * chosen, so the Last opened lock is the default. Same lifetime as section collapse.
     */
    private val recentStripExpandedByFolder = ConcurrentHashMap<String, Boolean>()

    fun recentStripExpanded(folderKey: String): Boolean? {
        if (folderKey.isEmpty()) return null
        return if (recentStripExpandedByFolder.containsKey(folderKey)) {
            recentStripExpandedByFolder[folderKey]
        } else {
            null
        }
    }

    fun setRecentStripExpanded(folderKey: String, expanded: Boolean) {
        if (folderKey.isEmpty()) return
        recentStripExpandedByFolder[folderKey] = expanded
    }
}
