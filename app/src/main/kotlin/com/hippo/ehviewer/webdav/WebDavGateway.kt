package com.hippo.ehviewer.webdav

import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.alist.usesPlainCloudListing
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenFilesPersist
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.BrowseMutationRefresh
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.ExplorerWindows
import com.hippo.ehviewer.library.FolderGalleryIndex
import com.hippo.ehviewer.library.FolderSearch
import com.hippo.ehviewer.library.NetworkFolderIndexCache
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.RemoteChild
import com.hippo.ehviewer.library.RemoteDirectorySlimPlan
import com.hippo.ehviewer.library.SMB_PROMOTE_MAX_LEAVES
import com.hippo.ehviewer.library.TransferLocation
import com.hippo.ehviewer.library.ZipAsDirListing
import com.hippo.ehviewer.library.ZipCdParse
import com.hippo.ehviewer.library.ZipCentralDirectory
import com.hippo.ehviewer.library.applySlimDirectoryHidden
import com.hippo.ehviewer.library.browseEntryFolderRoot
import com.hippo.ehviewer.library.classifyPlainCloudListing
import com.hippo.ehviewer.library.classifyRemoteListing
import com.hippo.ehviewer.library.classifyRemoteListingWithPeeks
import com.hippo.ehviewer.library.confirmedMissingRemoteDirectories
import com.hippo.ehviewer.library.directoriesNeedingDeepScanOnMtimeChange
import com.hippo.ehviewer.library.hiddenDirectoriesNeedingDeepScan
import com.hippo.ehviewer.library.isDotHiddenName
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.isPromotableLeafDirName
import com.hippo.ehviewer.library.isProtectedSystemName
import com.hippo.ehviewer.library.isShallowIncompleteListing
import com.hippo.ehviewer.library.isUntrustedSlimLiveFileListing
import com.hippo.ehviewer.library.isUntrustedSlimLiveListing
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.mergeRemoteDirectorySlimRefresh
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.peekIndicatesHiddenDir
import com.hippo.ehviewer.library.planRemoteDirectorySlimRefresh
import com.hippo.ehviewer.library.preferCompleteFolderGalleries
import com.hippo.ehviewer.library.probeNomediaDirectories
import com.hippo.ehviewer.library.replaceSlimDirectFilesFromLive
import com.hippo.ehviewer.library.selectCachedFolderListing
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.library.serverLibraryIndexPath
import com.hippo.ehviewer.library.withHiddenFlags
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Browse listing for WebDAV: PROPFIND + parallel peeks + same remote classify as SMB.
 * No TCP session pool — HTTP multiplexes; peek fan-out follows Advanced →
 * WebDAV concurrent listing ([Settings.webDavConcurrentListing]).
 */
object WebDavGateway {
    /** Deep peek/classify budget after shallow paint; keep shallow on expiry. */
    private const val DEEP_CLASSIFY_TIMEOUT_MS = 180_000L

    private const val PEEK_CONCURRENCY_MAX = 8

    /** Subfolder PROPFIND / zip-root fan-out. Advanced → WebDAV concurrent listing. */
    internal fun peekConcurrency(source: WebDavSourceEntity?): Int {
        val setting = if (source?.alistStorageId != null) Settings.alistWebDavConcurrentListing else Settings.webDavConcurrentListing
        return setting.value.coerceIn(1, PEEK_CONCURRENCY_MAX)
    }

    fun sourceConfigKey(source: WebDavSourceEntity): String {
        val prefix = if (source.isMediaServer) NetworkFolderIndexCache.SERVER_CONFIG_PREFIX else ""
        val primary = "$prefix${source.id}|${source.baseUrl}|${source.pathPrefix}|${source.username}"
        return if (source.hasAlternateMediaRoute) "$primary|${source.alternateServerUrl}|${source.mediaServerId}" else primary
    }

    fun joinRelative(parent: String, child: String): String {
        val p = parent.replace('\\', '/').trim('/')
        val c = child.replace('\\', '/').trim('/')
        return when {
            p.isEmpty() -> c
            c.isEmpty() -> p
            else -> "$p/$c"
        }
    }

    fun isListing(sourceId: Long, relativeDir: String): Boolean = isListJobActive(BrowseSession.webDavListingKey(sourceId, relativeDir))

    /** Join existing background refresh without starting or cancelling network work. */
    suspend fun awaitListing(sourceId: Long, relativeDir: String) {
        listJobs[BrowseSession.webDavListingKey(sourceId, relativeDir)]?.join()
    }

    internal fun cancelListingsForMutation(sourceId: Long, parent: String) {
        var dir = parent.replace('\\', '/').trim('/')
        while (true) {
            listJobs.remove(BrowseSession.webDavListingKey(sourceId, dir))?.cancel()
            if (dir.isEmpty()) break
            dir = dir.substringBeforeLast('/', "")
        }
    }

    private fun episodeCachePath(library: String) = "$library/@episodes"

    internal fun cachedLibraryEpisodes(sourceId: Long, library: String): List<BrowseEntryRemote.VideoFile>? = BrowseSession.getWebDavListing(sourceId, serverLibraryIndexPath(episodeCachePath(library)))?.filterIsInstance<BrowseEntryRemote.VideoFile>()

    internal suspend fun loadCachedLibraryEpisodes(source: WebDavSourceEntity, library: String): List<BrowseEntryRemote.VideoFile>? = cachedLibraryEpisodes(source.id, library) ?: NetworkFolderIndexCache.loadWebDav(source.id, sourceConfigKey(source), episodeCachePath(library))
        ?.filterIsInstance<BrowseEntryRemote.VideoFile>()

    internal suspend fun refreshLibraryEpisodes(
        source: WebDavSourceEntity,
        password: String,
        library: String,
        complete: Boolean,
        cached: List<BrowseEntryRemote.VideoFile>?,
    ): List<BrowseEntryRemote.VideoFile> {
        val full = complete || cached == null
        val fetched = remoteCatalog.libraryEpisodes(source, password, library, refresh = true, recentOnly = !full)
        val rows = if (full) {
            fetched
        } else {
            val updates = fetched.associateByTo(linkedMapOf()) { serverHistoryKey(it.fileName) }
            cached.orEmpty().map { row -> updates.remove(serverHistoryKey(row.fileName)) ?: row } + updates.values
        }
        val path = episodeCachePath(library)
        if (rows != cachedLibraryEpisodes(source.id, library)) {
            NetworkFolderIndexCache.saveServerListing(source.id, sourceConfigKey(source), path, rows)
            BrowseSession.putWebDavListing(source.id, serverLibraryIndexPath(path), rows, sessionCurrent = true)
        }
        return rows
    }

    internal suspend fun seasonEpisodePaths(source: WebDavSourceEntity, password: String, episode: String): List<String> {
        val selected = serverHistoryKey(episode)
        suspend fun cached(dir: String) = BrowseSession.getWebDavListing(source.id, dir)
            ?: NetworkFolderIndexCache.loadWebDav(source.id, sourceConfigKey(source), dir)
        fun playlist(dir: String, rows: List<BrowseEntryRemote>?): List<String> {
            val episodes = rows.orEmpty().filterIsInstance<BrowseEntryRemote.VideoFile>().filter { it.plexKind == PlexKind.Episode }
            if (episodes.none { serverHistoryKey(it.fileName) == selected }) return emptyList()
            val folder = BrowseFolderId.webDav(source.id, dir)
            val showHidden = BrowseHiddenFilesPersist.effective(folder)
            val hidden = Settings.browseManualHiddenItems.value
            return episodes.filter {
                showHidden || serverHistoryKey(it.fileName) == selected ||
                    (!it.isHidden && !BrowseManualHidePersist.isHiddenUnderFolder(folder, it.fileName, hidden))
            }.sortedWith { a, b -> naturalCompare(a.name, b.name) }
                .map { joinRelative(dir, it.fileName) }
        }

        val parent = episode.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            playlist(parent, cached(parent)).takeIf { it.isNotEmpty() }?.let { return it }
        }
        val season = remoteCatalog.seasonPathForEpisode(source, password, episode) ?: return emptyList()
        if (season != parent) {
            playlist(season, cached(season)).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return playlist(season, listDirectory(source, password, season))
    }

    private val refreshedSeriesLibraries = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()
    private val seriesRefreshLocks = Array(16) { Mutex() }

    internal suspend fun refreshColdLibrarySeries(
        source: WebDavSourceEntity,
        password: String,
        library: String,
        cached: List<BrowseEntryRemote>?,
    ): List<BrowseEntryRemote> {
        val config = sourceConfigKey(source)
        val key = config to serverLibraryIndexPath(library)
        return seriesRefreshLocks[key.hashCode() and 15].withLock {
            val current = BrowseSession.getWebDavListing(source.id, library) ?: cached
            if (current != null && key in refreshedSeriesLibraries) return@withLock current
            if (current == null) {
                return@withLock listDirectory(source, password, library).also { refreshedSeriesLibraries.add(key) }
            }
            val updates = remoteCatalog.recentLibrarySeries(source, password, library).filterIsInstance<BrowseEntryRemote.Directory>()
                .associateByTo(linkedMapOf()) { serverHistoryKey(it.relativeName) }
            val rows = current.map { row ->
                if (row is BrowseEntryRemote.Directory) updates.remove(serverHistoryKey(row.relativeName)) ?: row else row
            } + updates.values
            if (rows != current) NetworkFolderIndexCache.saveServerListing(source.id, config, library, rows)
            BrowseSession.putWebDavListing(source.id, library, rows, sessionCurrent = true)
            refreshedSeriesLibraries.add(key)
            rows
        }
    }

    suspend fun listDirectory(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        useCache: Boolean = true,
        onCached: ((List<BrowseEntryRemote>) -> Unit)? = null,
        onRefreshDone: (() -> Unit)? = null,
    ): List<BrowseEntryRemote> {
        val plexPhotoDir = source.isVideoServer && relativeDir.isNotEmpty() &&
            remoteCatalog.isPhotoLibraryDir(source, password, relativeDir)
        if (source.isCatalog && !plexPhotoDir) {
            if (source.isNavidrome && useCache) {
                BrowseSession.getWebDavCachedListing(source.id, relativeDir)
                    ?.takeIf { it.sessionCurrent }
                    ?.let { return it.entries }
            }
            return withIOContext {
                remoteCatalog.list(source, password, relativeDir, !useCache || (source.isMediaServer && relativeDir == PLEX_CONTINUE_WATCHING)).map { it.entry(opds = source.isOpds) }.also {
                    if (source.isMediaServer) NetworkFolderIndexCache.saveServerListing(source.id, sourceConfigKey(source), relativeDir, it)
                    BrowseSession.putWebDavListing(source.id, relativeDir, it, sessionCurrent = true)
                }
            }
        }
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return listZipVirtualDirectory(
                    source,
                    password,
                    relativeDir,
                    zipRel,
                    inner,
                    useCache,
                    onCached,
                )
            }
        }
        if (source.usesPlainCloudListing) return listCloudPlain(source, password, relativeDir, useCache, onCached)
        val mutation = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.WebDav, source.id, relativeDir))
        val configKey = sourceConfigKey(source)
        val jobKey = BrowseSession.webDavListingKey(source.id, relativeDir)
        if (useCache && isListJobActive(jobKey)) {
            BrowseSession.getWebDavCachedListing(source.id, relativeDir)?.let { ram ->
                val painted = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    ram.entries,
                    ram.sessionCurrent,
                )
                publishCachedOnMain(painted, onCached)
                if (!isShallowIncompleteListing(ram.entries)) {
                    return painted
                }
            }
            return awaitListJob(jobKey) {
                error("joined in-flight WebDAV list job")
            }
        }
        if (useCache) {
            val ram = BrowseSession.getWebDavCachedListing(source.id, relativeDir)
            val needDisk = ram == null ||
                !ram.sessionCurrent ||
                isShallowIncompleteListing(ram.entries)
            val disk = if (needDisk) {
                NetworkFolderIndexCache.loadWebDav(source.id, configKey, relativeDir)
            } else {
                null
            }
            val selected = selectCachedFolderListing(
                ramEntries = ram?.entries,
                ramSessionCurrent = ram?.sessionCurrent == true,
                diskEntries = disk,
            )
            val cached = selected?.let { (entries, sessionCurrent) ->
                if (ram == null || ram.entries !== entries || ram.sessionCurrent != sessionCurrent) {
                    BrowseSession.putWebDavListing(
                        source.id,
                        relativeDir,
                        entries,
                        sessionCurrent = sessionCurrent,
                    )
                }
                BrowseSession.CachedRemoteListing(entries = entries, sessionCurrent = sessionCurrent)
            }
            if (cached != null) {
                val presented = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    cached.entries,
                    cached.sessionCurrent,
                ).decorateServerPhotoEntries(source)
                publishCachedOnMain(presented, onCached)
                val shouldQuickScan =
                    mutation.pending || (Settings.networkFolderIndexQuickScan.value && !cached.sessionCurrent)
                if (!shouldQuickScan) return presented
                if (isShallowIncompleteListing(cached.entries)) {
                    return listDirectoryShallowThenDeep(
                        source,
                        password,
                        relativeDir,
                        configKey,
                        onCached,
                    )
                }
                startListJob(jobKey) {
                    try {
                        val refresh = listDirectorySlim(
                            source,
                            password,
                            relativeDir,
                            cached.entries,
                            configKey,
                            mutation,
                        )
                        if (!refresh.persist) {
                            logcat("FolderIndex") {
                                "WebDAV slim ignored untrusted listing for source=${source.id} " +
                                    "dir=$relativeDir; keeping cache"
                            }
                            return@startListJob presented
                        }
                        removeDeletedDirectoryCaches(source.id, relativeDir, refresh.removedDirectoryNames)
                        val toKeep = if (!mutation.pending && refresh.persist &&
                            (refresh.entries != cached.entries || refresh.zipInteriors.isNotEmpty())
                        ) {
                            persistParentAndZipInteriors(
                                source,
                                configKey,
                                relativeDir,
                                refresh.entries,
                                refresh.zipInteriors,
                                refresh.removedDirectoryNames,
                            )
                        } else {
                            refresh.entries
                        }
                        val refreshedEntries = if (mutation.pending) {
                            NetworkFolderIndexCache.saveMutationRefresh(ExplorerWindows.Kind.WebDav, source.id, configKey, relativeDir, refresh.entries)
                            persistParentAndZipInteriors(source, configKey, relativeDir, refresh.entries, refresh.zipInteriors, refresh.removedDirectoryNames)
                        } else {
                            toKeep
                        }
                        val slimmed = presentListingForZipAsDirToggle(
                            source,
                            configKey,
                            relativeDir,
                            refreshedEntries,
                            sessionCurrent = true,
                            previousForZipNames = cached.entries,
                        )
                        BrowseSession.mutationRefresh.complete(mutation)
                        publishCachedOnMain(slimmed, onCached)
                        slimmed
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Leave non-current so a later visit can retry quick scan.
                        presented
                    } finally {
                        publishRefreshDoneOnMain(onRefreshDone)
                    }
                }
                return presented
            }
        } else {
            listJobs.remove(jobKey)?.cancel()
            BrowseSession.invalidateWebDavListing(source.id, relativeDir)
            if (source.isCatalog) remoteCatalog.invalidateDir(source, relativeDir)
        }
        // Cold miss: shallow-first (one PROPFIND → paint), then deferred peeks.
        return listDirectoryShallowThenDeep(source, password, relativeDir, configKey, onCached)
    }

    internal fun stopCloudMediaScans(sourceId: Long) {
        val prefix = BrowseSession.webDavListingKey(sourceId, "")
        listJobs.forEach { (key, job) ->
            if (key.startsWith(prefix) && listJobs.remove(key, job)) job.cancel()
        }
    }

    private suspend fun listCloudPlain(
        source: WebDavSourceEntity,
        password: String,
        dir: String,
        useCache: Boolean,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ): List<BrowseEntryRemote> {
        val config = sourceConfigKey(source)
        val mutation = BrowseSession.mutationRefresh.snapshot(TransferLocation(ExplorerWindows.Kind.WebDav, source.id, dir))
        val ram = BrowseSession.getWebDavPlainListing(source.id, dir)
        if (useCache && !mutation.pending && ram != null) return ram.entries
        val disk = if (useCache) NetworkFolderIndexCache.loadCloudPlain(source.id, config, dir) else null
        if (disk != null && !mutation.pending && !Settings.networkFolderIndexQuickScan.value) return disk
        disk?.let { publishCachedOnMain(it, onCached) }
        if (!useCache || mutation.pending) BrowseSession.invalidateWebDavRawChildren(source.id, dir)
        return try {
            val listed = withIOContext {
                val children = listChildrenForRelativeDir(source, password, dir)
                classifyPlainCloudListing(dir.substringAfterLast('/').ifEmpty { source.displayName }, children)
            }
            coroutineContext.ensureActive()
            NetworkFolderIndexCache.saveCloudPlain(source.id, config, dir, listed)
            BrowseSession.putWebDavPlainListing(source.id, dir, listed)
            if (mutation.pending || !useCache) {
                BrowseSession.getWebDavCachedListing(source.id, dir)?.let { scanned ->
                    BrowseSession.putWebDavListing(source.id, dir, scanned.entries, sessionCurrent = false)
                }
            }
            BrowseSession.mutationRefresh.complete(mutation)
            listed
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ram?.entries ?: disk ?: throw e
        }
    }

    private val listingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listJobs = ConcurrentHashMap<String, Deferred<List<BrowseEntryRemote>>>()

    private fun isListJobActive(key: String): Boolean = listJobs[key]?.isActive == true

    private fun startListJob(
        key: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ) {
        ensureListJob(key, loader)
    }

    private suspend fun awaitListJob(
        key: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ): List<BrowseEntryRemote> {
        val deferred = ensureListJob(key, loader)
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            coroutineContext.ensureActive()
            throw e
        }
    }

    private fun ensureListJob(
        key: String,
        loader: suspend () -> List<BrowseEntryRemote>,
    ): Deferred<List<BrowseEntryRemote>> = listJobs.compute(key) { _, existing ->
        if (existing != null && existing.isActive) {
            existing
        } else {
            existing?.cancel()
            listingScope.async { loader() }.also { job ->
                job.invokeOnCompletion { listJobs.remove(key, job) }
            }
        }
    }!!

    private suspend fun publishCachedOnMain(
        entries: List<BrowseEntryRemote>,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ) {
        if (onCached == null) return
        withContext(Dispatchers.Main.immediate) {
            onCached(entries)
        }
    }

    private suspend fun publishRefreshDoneOnMain(onRefreshDone: (() -> Unit)?) {
        if (onRefreshDone == null) return
        withContext(Dispatchers.Main.immediate) {
            onRefreshDone()
        }
    }

    /**
     * Cold list: publish name-only shallow rows immediately, then peek/classify.
     * Deep failure / timeout / cancel keeps shallow (`sessionCurrent=false`).
     */
    private suspend fun listDirectoryShallowThenDeep(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        configKey: String,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ): List<BrowseEntryRemote> {
        val previous = BrowseSession.getWebDavListing(source.id, relativeDir)
            ?: NetworkFolderIndexCache.loadWebDav(source.id, configKey, relativeDir)
        val t0 = System.nanoTime()
        val children = withIOContext {
            listChildrenForRelativeDir(source, password, relativeDir)
        }
        val deleted = confirmedMissingRemoteDirectories(previous.orEmpty(), children, peekConcurrency(source)) { name ->
            WebDavClient.pathIsMissing(source, password, joinRelative(relativeDir, name))
        }
        val retained = previous?.filter { browseEntryFolderRoot(it) !in deleted }
        val dirName = relativeDir.substringAfterLast('/').ifEmpty { source.displayName }.let {
            if (source.isMediaServer) it.serverLabel() else it
        }
        val shallowChildren = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.zipFilesAsPendingDirectories(children)
        } else {
            children
        }
        val shallow = classifyRemoteListing(dirName, shallowChildren.withHiddenFlags())
            .decorateServerPhotoEntries(source, children)
        val shallowMerged = if (retained != null) {
            preferCompleteFolderGalleries(retained, shallow)
        } else {
            shallow
        }
        // RAM-only until deep succeeds (same reason as SMB — avoid slim false-complete).
        BrowseSession.putWebDavListing(
            source.id,
            relativeDir,
            shallowMerged,
            sessionCurrent = false,
        )
        logcat("FolderIndex") {
            "WebDAV shallow list source=${source.id} dir=$relativeDir " +
                "children=${children.size} entries=${shallowMerged.size} " +
                "ms=${(System.nanoTime() - t0) / 1_000_000}"
        }
        publishCachedOnMain(shallowMerged, onCached)

        BrowseSession.getWebDavCachedListing(source.id, relativeDir)?.let { cached ->
            if (cached.sessionCurrent) return cached.entries
        }

        return try {
            withTimeout(DEEP_CLASSIFY_TIMEOUT_MS) {
                coroutineContext.ensureActive()
                val t1 = System.nanoTime()
                val zipInteriors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
                val deep = withIOContext {
                    classifyDirectoryChildren(
                        source,
                        password,
                        relativeDir,
                        children,
                        zipInteriors,
                        onPartial = { partial ->
                            val merged = preferCompleteFolderGalleries(shallowMerged, partial)
                            BrowseSession.putWebDavListing(
                                source.id,
                                relativeDir,
                                merged,
                                sessionCurrent = false,
                            )
                            onCached?.invoke(merged)
                        },
                    )
                }
                val fromRam = preferCompleteFolderGalleries(shallowMerged, deep)
                if (deleted.isNotEmpty()) {
                    removeDeletedDirectoryCaches(source.id, relativeDir, deleted)
                    NetworkFolderIndexCache.saveWebDav(source.id, configKey, relativeDir, fromRam, deleted)
                }
                val zipOn = Settings.browseZipAsDir.value
                val presented = presentListingForZipAsDirToggle(
                    source,
                    configKey,
                    relativeDir,
                    fromRam,
                    sessionCurrent = true,
                    previousForZipNames = shallowMerged,
                    persist = !zipOn,
                )
                val stored = if (zipOn) {
                    val kept = persistParentAndZipInteriors(
                        source,
                        configKey,
                        relativeDir,
                        presented,
                        zipInteriors,
                    )
                    BrowseSession.putWebDavListing(
                        source.id,
                        relativeDir,
                        kept,
                        sessionCurrent = true,
                    )
                    kept
                } else {
                    presented
                }
                logcat("FolderIndex") {
                    "WebDAV deep classify source=${source.id} dir=$relativeDir " +
                        "entries=${stored.size} ms=${(System.nanoTime() - t1) / 1_000_000}"
                }
                stored
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TimeoutCancellationException) {
            logcat("FolderIndex") {
                "WebDAV deep classify timed out source=${source.id} dir=$relativeDir; keeping shallow"
            }
            shallowMerged
        } catch (e: Throwable) {
            logcat("FolderIndex") {
                "WebDAV deep classify failed source=${source.id} dir=$relativeDir " +
                    "(${e.message}); keeping shallow"
            }
            shallowMerged
        }
    }

    private data class SlimDirectoryRefresh(
        val entries: List<BrowseEntryRemote>,
        val removedDirectoryNames: Set<String>,
        val persist: Boolean = true,
        val zipInteriors: Map<String, List<BrowseEntryRemote>> = emptyMap(),
    )

    private suspend fun listDirectoryUncached(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<BrowseEntryRemote> {
        val children = listChildrenForRelativeDir(source, password, relativeDir)
        return classifyDirectoryChildren(source, password, relativeDir, children)
    }

    /**
     * Flat non-directory child basenames (one PROPFIND, no classify / peeks).
     * Used by HTTP access-dir so folder playlists match the real remote directory.
     */
    suspend fun listChildFileNames(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<String> = listChildFiles(source, password, relativeDir).map { it.name }

    suspend fun listChildFiles(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        includeDirectories: Boolean = false,
    ): List<RemoteChild> = withIOContext {
        if (ZipAsDirListing.splitZipBrowsePath(relativeDir) != null) return@withIOContext emptyList()
        WebDavClient.listChildren(source, password, relativeDir)
            .asSequence()
            .filterNot { (!includeDirectories && it.isDirectory) || it.name.startsWith('.') || isProtectedSystemName(it.name) }
            .toList()
    }

    /**
     * Flat child files and directories (one PROPFIND, no classify / peeks).
     * Used by HTML loopback HTTP to serve a folder tree.
     */
    suspend fun listChildFilesAndDirs(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): Pair<List<String>, List<String>> {
        val (dirs, files) = listChildFiles(source, password, relativeDir, includeDirectories = true).partition { it.isDirectory }
        return files.map { it.name }.sorted() to dirs.map { it.name }.sorted()
    }

    /**
     * Cache-hit refresh: one PROPFIND for the current directory. New child folders
     * and existing folders whose mtime changed run the child/leaf peek classifier.
     * Direct files are reconciled (drop stale / add new) from the live listing.
     */
    private suspend fun listDirectorySlim(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        cached: List<BrowseEntryRemote>,
        configKey: String,
        mutation: BrowseMutationRefresh.Snapshot,
    ): SlimDirectoryRefresh {
        BrowseSession.invalidateWebDavRawChildren(source.id, relativeDir)
        if (source.isCatalog) remoteCatalog.invalidateDir(source, relativeDir)
        val children = listChildrenForRelativeDir(source, password, relativeDir)
        val deleted = confirmedMissingRemoteDirectories(cached, children, peekConcurrency(source)) { name ->
            WebDavClient.pathIsMissing(source, password, joinRelative(relativeDir, name))
        }
        val retained = if (deleted.isEmpty()) cached else cached.filter { browseEntryFolderRoot(it) !in deleted }
        val plan = planRemoteDirectorySlimRefresh(retained, children)
        val preserveCachedFiles = !mutation.currentChanged && isUntrustedSlimLiveFileListing(retained, children) &&
            plan.addedDirectories.isNotEmpty()
        if (!mutation.currentChanged && isUntrustedSlimLiveListing(retained, children) && !preserveCachedFiles) {
            return SlimDirectoryRefresh(retained, deleted, persist = deleted.isNotEmpty())
        }
        if (preserveCachedFiles) {
            logcat("FolderIndex") {
                "WebDAV slim classifying ${plan.addedDirectories.size} new folder(s) from sparse file listing " +
                    "source=${source.id} dir=$relativeDir; retaining cached files"
            }
        }
        val (nomediaProbed, nomediaHit) = probeNomediaDirectories(retained, children) { name ->
            listChildrenForRelativeDir(source, password, joinRelative(relativeDir, name))
        }
        val zipFileNames = if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.zipFileNames(children)
        } else {
            emptySet()
        }
        val deepHidden = if (com.hippo.ehviewer.library.BrowseHiddenFilesPersist.effective(com.hippo.ehviewer.library.BrowseFolderId.webDav(source.id, relativeDir))) {
            hiddenDirectoriesNeedingDeepScan(retained, children)
        } else {
            emptyList()
        }
        val mtimeChanged = (
            directoriesNeedingDeepScanOnMtimeChange(retained, children) +
                mutation.changedChildren(children)
            ).distinctBy { it.name }
        val reclassifyNames = (deepHidden.asSequence() + mtimeChanged.asSequence())
            .mapTo(HashSet()) { it.name }
        val cachedZipAsDir = if (zipFileNames.isEmpty()) {
            emptySet()
        } else {
            ZipAsDirListing.cachedDirectZipAsDirNames(retained)
        }
        val newZips = if (zipFileNames.isEmpty()) {
            emptyList()
        } else {
            children.filter { it.name in zipFileNames && it.name !in cachedZipAsDir }
        }
        val toClassify = (plan.addedDirectories + deepHidden + mtimeChanged + newZips)
            .distinctBy { it.name }
        val dirName = relativeDir.substringAfterLast('/').ifEmpty { source.displayName }.let {
            if (source.isMediaServer) it.serverLabel() else it
        }
        val zipAdjustedUnreachable = plan.unreachableDirectoryNames - zipFileNames
        val recovered = plan.recoveredDirectoryNames
        val dirsUnchanged = plan.addedDirectories.isEmpty() &&
            zipAdjustedUnreachable.isEmpty() &&
            recovered.isEmpty()
        if (dirsUnchanged && deepHidden.isEmpty() && mtimeChanged.isEmpty() && newZips.isEmpty()) {
            return SlimDirectoryRefresh(
                entries = applySlimDirectoryHidden(
                    replaceSlimDirectFilesFromLive(retained, children, dirName).decorateServerPhotoEntries(source, children),
                    children,
                    nomediaProbed,
                    nomediaHit,
                ),
                removedDirectoryNames = deleted,
            )
        }
        val effectivePlan = RemoteDirectorySlimPlan(
            addedDirectories = toClassify,
            removedDirectoryNames = reclassifyNames,
            unreachableDirectoryNames = zipAdjustedUnreachable,
            recoveredDirectoryNames = recovered,
        )
        val zipInteriors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
        val addedEntries = if (toClassify.isEmpty()) {
            emptyList()
        } else {
            classifyDirectoryChildren(source, password, relativeDir, toClassify, zipInteriors)
        }
        val merged = mergeRemoteDirectorySlimRefresh(retained, effectivePlan, addedEntries)
        val reconciled = if (preserveCachedFiles) {
            merged
        } else {
            replaceSlimDirectFilesFromLive(merged, children, dirName).decorateServerPhotoEntries(source, children)
        }
        return SlimDirectoryRefresh(
            entries = applySlimDirectoryHidden(reconciled, children, nomediaProbed, nomediaHit),
            removedDirectoryNames = deleted,
            zipInteriors = zipInteriors,
        )
    }

    private suspend fun classifyDirectoryChildren(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        children: List<RemoteChild>,
        zipInteriors: MutableMap<String, List<BrowseEntryRemote>>? = null,
        onPartial: (suspend (List<BrowseEntryRemote>) -> Unit)? = null,
    ): List<BrowseEntryRemote> {
        val deepScanHidden = com.hippo.ehviewer.library.BrowseHiddenFilesPersist.effective(com.hippo.ehviewer.library.BrowseFolderId.webDav(source.id, relativeDir))
        // Dot folders stay tag-only while Hidden files is off. The toggle peeks them
        // so a `.folder` (and its subdirs) get a real classify, not an Empty shell.
        val dirsToPeek = children.filter { c ->
            c.isDirectory &&
                !isProtectedSystemName(c.name) &&
                (deepScanHidden || !isDotHiddenName(c.name)) &&
                (deepScanHidden || !c.hidden)
        }
        val peeks = ConcurrentHashMap<String, List<RemoteChild>>()
        val gate = Semaphore(peekConcurrency(source))
        if (dirsToPeek.isNotEmpty()) {
            coroutineScope {
                dirsToPeek.map { c ->
                    async {
                        gate.withPermit {
                            val childRel = joinRelative(relativeDir, c.name)
                            peeks[c.name] = runCatching {
                                listChildrenForRelativeDir(source, password, childRel)
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }
        }

        val grandPeeks = ConcurrentHashMap<String, List<RemoteChild>>()
        val leavesToPeek = ArrayList<Pair<String, String>>()
        for ((subName, peek) in peeks) {
            // First peek already ran (needed for `.nomedia` detection). Skip grandchild
            // scans into hidden dirs when Hidden files is off.
            if (!deepScanHidden && peekIndicatesHiddenDir(subName, peek)) continue
            // sample/ does not count toward the 1..3 leaf budget or grand-peek work.
            val leaves = peek.filter { it.isDirectory && isPromotableLeafDirName(it.name) }
            if (leaves.size in 1..SMB_PROMOTE_MAX_LEAVES) {
                for (leaf in leaves) {
                    leavesToPeek += subName to leaf.name
                }
            } else if (leaves.isNotEmpty()) {
                // Cover-only: first leaf when promote budget exceeded.
                leavesToPeek += subName to leaves.first().name
            }
        }
        if (leavesToPeek.isNotEmpty()) {
            coroutineScope {
                leavesToPeek.map { (subName, leafName) ->
                    async {
                        gate.withPermit {
                            val leafRel = joinRelative(joinRelative(relativeDir, subName), leafName)
                            grandPeeks["$subName/$leafName"] = runCatching {
                                listChildrenForRelativeDir(source, password, leafRel)
                            }.getOrDefault(emptyList())
                        }
                    }
                }.awaitAll()
            }
        }

        val dirName = relativeDir.substringAfterLast('/').ifEmpty { source.displayName }.let {
            if (source.isMediaServer) it.serverLabel() else it
        }
        val zipListings = if (Settings.browseZipAsDir.value &&
            children.any { !it.isDirectory && isZipArchiveFileName(it.name) }
        ) {
            if (onPartial != null) {
                val nonZip = children.filter { it.isDirectory || !isZipArchiveFileName(it.name) }
                val partial = classifyRemoteListingWithPeeks(
                    dirName,
                    nonZip,
                    peeks,
                    grandPeeks,
                ).decorateServerPhotoEntries(source, children) + ZipAsDirListing.pendingZipDirectoryRows(children)
                onPartial(partial)
            }
            zipRootListings(source, password, relativeDir, children, zipInteriors)
        } else {
            emptyMap()
        }
        return ZipAsDirListing.classifyListingWithZipAsDirs(
            currentDirName = dirName,
            children = children,
            childPeeks = peeks,
            grandPeeks = grandPeeks,
        ) { zipListings[it] }.decorateServerPhotoEntries(source, children)
    }

    private fun List<BrowseEntryRemote>.decorateServerPhotoEntries(
        source: WebDavSourceEntity,
        children: List<RemoteChild> = emptyList(),
    ): List<BrowseEntryRemote> {
        if (!source.isMediaServer) return this
        val mediaVideos = children.mapNotNull { it.mediaEntry as? BrowseEntryRemote.VideoFile }
            .associateBy { it.fileName }
        return map { entry ->
            when (entry) {
                is BrowseEntryRemote.Directory -> entry.copy(name = entry.name.serverLabel())
                is BrowseEntryRemote.FolderGallery -> entry.copy(name = entry.name.serverLabel())
                is BrowseEntryRemote.ArchiveGallery -> entry.copy(name = entry.name.serverLabel())
                is BrowseEntryRemote.RegularFile -> entry.copy(name = entry.name.serverLabel())
                is BrowseEntryRemote.VideoFile -> {
                    val meta = mediaVideos[entry.fileName]
                    if (meta != null) {
                        entry.copy(
                            name = meta.name,
                            plexKind = meta.plexKind,
                            caption = meta.caption,
                            plexMetadata = meta.plexMetadata,
                            addedAtMs = meta.addedAtMs,
                        )
                    } else {
                        entry.copy(name = entry.name.serverLabel())
                    }
                }
            }
        }
    }

    private suspend fun listZipVirtualDirectory(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        zipRel: String,
        inner: String,
        useCache: Boolean,
        onCached: ((List<BrowseEntryRemote>) -> Unit)?,
    ): List<BrowseEntryRemote> {
        val configKey = sourceConfigKey(source)
        val zipName = zipRel.substringAfterLast('/')
        val parentRel = ZipAsDirListing.parentRelative(zipRel)
        val parentEntries = BrowseSession.getWebDavListing(source.id, parentRel)
            ?: NetworkFolderIndexCache.loadWebDav(source.id, configKey, parentRel)
        val stale = ZipAsDirListing.isZipAsDirStale(parentEntries, zipName)
        if (useCache && !stale) {
            val cached = BrowseSession.getWebDavListing(source.id, relativeDir)
                ?: NetworkFolderIndexCache.loadWebDav(source.id, configKey, relativeDir)
            if (cached != null) {
                // EOCD listings are complete; there is no slim scan of a virtual zip path.
                BrowseSession.putWebDavListing(source.id, relativeDir, cached, sessionCurrent = true)
                onCached?.invoke(cached)
                return cached
            }
        } else if (!useCache) {
            BrowseSession.invalidateWebDavListing(source.id, relativeDir)
        }
        if (stale) {
            BrowseSession.invalidateWebDavListingsUnder(source.id, zipRel)
            NetworkFolderIndexCache.removeWebDavUnder(source.id, zipRel)
        }
        val title = inner.substringAfterLast('/').ifEmpty {
            zipName.ifEmpty { source.displayName }
        }
        val entries = withIOContext {
            try {
                WebDavArchiveByteSource(
                    source,
                    password,
                    zipRel,
                    pipeline = false,
                    readahead = false,
                ).use { src ->
                    val cd = ZipCentralDirectory.open(src, ZipCdParse.Enter) ?: run {
                        if (!useCache) error("Cannot read ZIP central directory")
                        return@use emptyList()
                    }
                    val clearedParent = if (stale && parentEntries != null) {
                        ZipAsDirListing.clearZipAsDirStale(parentEntries, zipName)
                    } else {
                        null
                    }
                    persistZipVirtualFolderTree(
                        source,
                        configKey,
                        zipRel,
                        cd,
                        parentEntries = clearedParent?.takeIf { it !== parentEntries },
                    )
                    if (clearedParent != null && clearedParent !== parentEntries) {
                        BrowseSession.putWebDavListing(
                            source.id,
                            ZipAsDirListing.parentRelative(zipRel),
                            clearedParent,
                            sessionCurrent = true,
                        )
                    }
                    if (!useCache) {
                        val fresh = ZipAsDirListing.listingAt(cd, inner, title)
                        val stored = FolderGalleryIndex.persistPhotoGridListing(ExplorerWindows.Kind.WebDav, source.id, configKey, relativeDir, fresh)
                        BrowseSession.putWebDavListing(source.id, relativeDir, stored, sessionCurrent = true)
                        stored
                    } else {
                        BrowseSession.getWebDavListing(source.id, relativeDir)
                            ?: ZipAsDirListing.listingAt(cd, inner, title)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (!useCache) throw e
                emptyList()
            }
        }
        onCached?.invoke(entries)
        return entries
    }

    private suspend fun zipRootListings(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        children: List<RemoteChild>,
        zipInteriors: MutableMap<String, List<BrowseEntryRemote>>?,
    ): Map<String, ZipAsDirListing.ZipRootListing> {
        if (!Settings.browseZipAsDir.value) return emptyMap()
        val zips = children.filter { !it.isDirectory && isZipArchiveFileName(it.name) }
        if (zips.isEmpty()) return emptyMap()
        val out = ConcurrentHashMap<String, ZipAsDirListing.ZipRootListing>()
        val interiors = ConcurrentHashMap<String, List<BrowseEntryRemote>>()
        val t0 = System.nanoTime()
        val gate = Semaphore(peekConcurrency(source))
        coroutineScope {
            zips.map { child ->
                async {
                    gate.withPermit {
                        val zipRel = joinRelative(relativeDir, child.name)
                        runCatching {
                            WebDavArchiveByteSource(
                                source,
                                password,
                                zipRel,
                                pipeline = false,
                                knownSize = child.size,
                                readahead = false,
                            ).use { src ->
                                val cd = ZipCentralDirectory.open(src, ZipCdParse.Parent) ?: return@use
                                val listing = ZipAsDirListing.zipRootListingFromCd(cd) ?: return@use
                                out[child.name] = listing
                                val added = ZipAsDirListing.parentListingInteriors(cd, child.name)
                                interiors.putAll(added)
                                for ((rel, entries) in added) {
                                    BrowseSession.putWebDavListing(
                                        source.id,
                                        ZipAsDirListing.joinPrefix(relativeDir, rel),
                                        entries,
                                        sessionCurrent = true,
                                    )
                                }
                            }
                        }
                    }
                }
            }.awaitAll()
        }
        zipInteriors?.putAll(interiors)
        logcat("FolderIndex") {
            "WebDAV zip-as-dir EOCD source=${source.id} dir=$relativeDir " +
                "zips=${zips.size} ok=${out.size} interiors=${interiors.size} " +
                "ms=${(System.nanoTime() - t0) / 1_000_000}"
        }
        return out
    }

    private suspend fun persistZipVirtualFolderTree(
        source: WebDavSourceEntity,
        configKey: String,
        zipRel: String,
        cd: ZipCentralDirectory,
        parentEntries: List<BrowseEntryRemote>? = null,
    ) {
        val zipName = zipRel.substringAfterLast('/')
        persistZipVirtualInteriors(
            source,
            configKey,
            ZipAsDirListing.parentRelative(zipRel),
            ZipAsDirListing.virtualFolderTree(cd, zipName),
            parentEntries = parentEntries,
        )
    }

    private suspend fun persistZipVirtualInteriors(
        source: WebDavSourceEntity,
        configKey: String,
        parentRelativeDir: String,
        interiors: Map<String, List<BrowseEntryRemote>>,
        parentEntries: List<BrowseEntryRemote>? = null,
    ) {
        if (interiors.isEmpty() && parentEntries == null) return
        ZipAsDirListing.persistFolderIndexes(
            parentRelativeDir = parentRelativeDir,
            interiors = interiors,
            saveAll = { folders ->
                NetworkFolderIndexCache.saveWebDavAll(source.id, configKey, folders)
            },
            putRam = { dir, entries ->
                BrowseSession.putWebDavListing(source.id, dir, entries, sessionCurrent = true)
            },
            parentEntries = parentEntries,
        )
    }

    private suspend fun removeDeletedDirectoryCaches(sourceId: Long, relativeDir: String, names: Set<String>) {
        for (name in names) {
            val childDir = joinRelative(relativeDir, name)
            val childKey = BrowseSession.webDavListingKey(sourceId, childDir)
            for ((key, job) in listJobs.entries.toList()) {
                if ((key == childKey || key.startsWith("$childKey/")) && listJobs.remove(key, job)) {
                    job.cancelAndJoin()
                }
            }
            BrowseSession.invalidateWebDavListingsUnder(sourceId, childDir)
        }
    }

    private suspend fun persistParentAndZipInteriors(
        source: WebDavSourceEntity,
        configKey: String,
        relativeDir: String,
        parentEntries: List<BrowseEntryRemote>,
        interiors: Map<String, List<BrowseEntryRemote>>,
        removedChildDirs: Set<String> = emptySet(),
    ): List<BrowseEntryRemote> {
        val parent = if (removedChildDirs.isNotEmpty()) {
            NetworkFolderIndexCache.saveWebDav(source.id, configKey, relativeDir, parentEntries, removedChildDirs)
        } else {
            parentEntries
        }
        if (interiors.isEmpty()) {
            if (removedChildDirs.isNotEmpty()) return parent
            return NetworkFolderIndexCache.saveWebDav(source.id, configKey, relativeDir, parentEntries)
        }
        val stored = ZipAsDirListing.persistFolderIndexes(
            parentRelativeDir = relativeDir,
            interiors = interiors,
            saveAll = { folders ->
                NetworkFolderIndexCache.saveWebDavAll(source.id, configKey, folders)
            },
            putRam = { dir, entries ->
                BrowseSession.putWebDavListing(source.id, dir, entries, sessionCurrent = true)
            },
            parentEntries = parent,
        )
        return stored[relativeDir.replace('\\', '/').trim('/')] ?: parent
    }

    /**
     * Shape a listing for the current zip-as-dir toggle and land it in RAM.
     *
     * On: keep zip Directory/FolderGallery rows. [persist] writes the parent index
     * (deep classify). Slim/cache hits only [BrowseSession.putWebDavListing] so
     * session-current can allow folder thumbs.
     *
     * Off: demote zip rows to ArchiveGallery, persist that, and drop interior keys.
     */
    private suspend fun presentListingForZipAsDirToggle(
        source: WebDavSourceEntity,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        sessionCurrent: Boolean,
        previousForZipNames: List<BrowseEntryRemote>? = null,
        persist: Boolean = false,
    ): List<BrowseEntryRemote> {
        if (Settings.browseZipAsDir.value) {
            val stored = if (persist) {
                NetworkFolderIndexCache.saveWebDav(source.id, configKey, relativeDir, entries)
            } else {
                entries
            }
            BrowseSession.putWebDavListing(source.id, relativeDir, stored, sessionCurrent = sessionCurrent)
            return stored
        }
        var zips = ZipAsDirListing.cachedDirectZipAsDirNames(previousForZipNames ?: entries)
        if (zips.isEmpty()) {
            zips = ZipAsDirListing.cachedDirectZipAsDirNames(
                NetworkFolderIndexCache.loadWebDav(source.id, configKey, relativeDir).orEmpty(),
            )
        }
        val presented = ZipAsDirListing.demoteZipFoldersToArchives(entries)
        if (zips.isEmpty() && presented == entries && !persist) {
            BrowseSession.putWebDavListing(source.id, relativeDir, entries, sessionCurrent = sessionCurrent)
            return entries
        }
        val stored = NetworkFolderIndexCache.saveWebDav(
            source.id,
            configKey,
            relativeDir,
            presented,
            zips,
        )
        BrowseSession.putWebDavListing(source.id, relativeDir, stored, sessionCurrent = sessionCurrent)
        for (name in zips) {
            BrowseSession.invalidateWebDavListingsUnder(source.id, joinRelative(relativeDir, name))
        }
        return stored
    }

    /**
     * Folder-bar submit search. WebDAV has no SEARCH we rely on; walk PROPFIND
     * ourselves and abort on coroutine cancel (in-flight HTTP is cancelled).
     */
    suspend fun searchDirectory(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
        query: String,
        includeHidden: Boolean = false,
        onHits: suspend (List<BrowseEntryRemote>) -> Unit = {},
    ): List<BrowseEntryRemote> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return withIOContext {
                    WebDavArchiveByteSource(source, password, zipRel, pipeline = false).use { src ->
                        val cd = ZipCentralDirectory.open(src, ZipCdParse.Enter)
                            ?: return@use emptyList()
                        FolderSearch.searchZipCentralDirectory(
                            cd,
                            inner,
                            q,
                            includeHidden,
                            onHits,
                        )
                    }
                }
            }
        }
        val zipAsDir = Settings.browseZipAsDir.value
        return FolderSearch.deepSearch(
            searchRoot = relativeDir,
            query = q,
            includeHidden = includeHidden,
            zipAsDir = zipAsDir,
            parallelism = peekConcurrency(source),
            listChildren = { dir ->
                try {
                    listChildrenForRelativeDir(source, password, dir)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat { "WebDavGateway: search skip dir=$dir ${e.message}" }
                    emptyList()
                }
            },
            onHits = onHits,
        )
    }

    /** One PROPFIND, reused when a parent peek already listed this relative path. */
    private suspend fun listChildrenForRelativeDir(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<RemoteChild> = BrowseSession.rememberWebDavRawChildren(source.id, relativeDir) {
        WebDavClient.listChildren(source, password, relativeDir)
    }

    /** One unclassified folder listing; preserves source size/date without opening each image. */
    suspend fun imageFileMetadata(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): Map<String, FolderGalleryIndex.FileMetadata> = withIOContext {
        if (ZipAsDirListing.splitZipBrowsePath(relativeDir) != null) return@withIOContext emptyMap()
        listChildrenForRelativeDir(source, password, relativeDir)
            .filter { !it.isDirectory && isImageFileName(it.name) }
            .associate { it.name to FolderGalleryIndex.FileMetadata(it.size, it.lastModifiedMs) }
    }

    suspend fun listImageFileNames(
        source: WebDavSourceEntity,
        password: String,
        relativeDir: String,
    ): List<String> {
        if (source.isOpds && relativeDir.isNotEmpty()) return withIOContext { remoteCatalog.pages(source, password, relativeDir) }
        // Complete index → no PROPFIND. Miss → live list like before (stateless HTTP).
        FolderGalleryIndex.loadWebDav(source.id, sourceConfigKey(source), relativeDir)?.let { return it }
        if (Settings.browseZipAsDir.value) {
            ZipAsDirListing.splitZipBrowsePath(relativeDir)?.let { (zipRel, inner) ->
                return withIOContext {
                    runCatching {
                        WebDavArchiveByteSource(source, password, zipRel, pipeline = false).use { src ->
                            val cd = ZipCentralDirectory.open(src) ?: return@use emptyList()
                            ZipAsDirListing.directImageNames(cd, inner)
                        }
                    }.getOrDefault(emptyList())
                }
            }
        }
        return WebDavClient.listImageFileNames(source, password, relativeDir)
    }
}
