package com.hippo.ehviewer.library

import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.player.IndexedDisc
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import splitties.init.appCtx

/**
 * Persistent mirror of process-scoped browse listings (SMB / WebDAV / local folder roots).
 *
 * **Identity:** one directory per source — `{protocol}_{sourceId}/`
 * (e.g. `smb_7/`). Editing host / share / user / URL on the **same** row keeps
 * this directory. For SMB and WebDAV, stored `configKey` is only a stamp (updated on
 * save); it must **not** invalidate the index — slim quick scan marks stale dirs
 * unreachable as the user re-enters folders (descendant keys stay until a later slim
 * hit recovers them). A local stamp mismatch drops that root's index: MediaStore and
 * SAF share `local_{id}/`, and `ms=true` / `ms=false` must not reuse each other's rows.
 *
 * Each relativeDir is its own JSON listing file under that directory. Saving one
 * folder does not rewrite or re-parse sibling folders. Zip/cbz-as-dir interiors use
 * the same keys (`dir/file.zip`, `dir/file.zip/Album`). [FolderGalleryIndex] only
 * *reads* these listings (and RAM) — it does not write a separate gallery cache.
 *
 * A cache hit returns the scanner's final values; this layer never re-classifies.
 * Saves for a key run through [preferCompleteFolderGalleries] against any prior value
 * so a poorer re-list cannot wipe complete page names.
 *
 * Decoded listings stay in process RAM after the first load/save of that folder.
 * [saveAll] still batches zip interiors + parent under one lock; each key writes its
 * own file.
 *
 * Disk loads hydrate into [BrowseSession] as **non-current**. Only a successful full/slim
 * list for that exact directory marks the RAM entry current; quick scan then skips
 * current dirs and re-runs for every old dir (including subfolders).
 *
 * Local folder roots use protocol `local` with [LibraryRootEntity.id] as [sourceId]
 * (`local_{id}/` on disk). Each SAF-picked folder is its own root id — listings
 * never share a directory across local sources. [BrowseSession.localFolderListingKey]
 * uses the same `rootId` + relativeDir identity so SAF document URIs and
 * `mediastore:/…` paths cannot miss or overwrite each other.
 * Lives under [appCtx.noBackupFilesDir] so Android cache GC / [OriginDiskCache] trim
 * cannot delete it. Legacy v5 `{protocol}_{id}.json` blobs (current + [appCtx.cacheDir])
 * are split into per-folder files on first load/save.
 */
object NetworkFolderIndexCache {
    private val lock = Mutex()
    private val memory = HashMap<String, MemoryIndex>()
    private val cacheDir: File
        get() = File(appCtx.noBackupFilesDir, "network_folder_index")
    private val legacyCacheDir: File
        get() = File(appCtx.cacheDir, "network_folder_index")

    internal data class MusicFolderKey(val protocol: String, val sourceId: Long, val dir: String)

    internal suspend fun disc(folder: MusicFolderKey, name: String, update: IndexedDisc? = null): IndexedDisc? {
        if (!Settings.networkFolderIndexCache.value) return null
        return lock.withLock {
            val idx = existingMemory(folder.protocol, folder.sourceId, "") ?: return@withLock null
            val path = FolderIndexDisk.normalizeDir("${folder.dir}/$name")
            if (update == null) return@withLock idx.disk.readDisc(path)
            idx.disk.writeDisc(path, update)
            update
        }
    }

    private val musicWrites = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private class MusicRows(val entries: MutableMap<String, IndexedMusic>) {
        var pending = false
        var groups: IndexedGroups? = null
    }

    // Only out-of-folder playlist paths need a separate existence check. A changed
    // listing anywhere in the source may affect these references.
    internal suspend fun playlistTargetExists(folder: MusicFolderKey, path: String, probe: suspend () -> Boolean): Boolean {
        if (!Settings.networkFolderIndexCache.value) return probe()
        val targets = lock.withLock {
            existingMemory(folder.protocol, folder.sourceId, "")?.playlistTargets?.also {
                if (path in it) return true
            }
        }
        val exists = probe()
        if (exists && targets != null) lock.withLock { targets.add(path) }
        return exists
    }

    internal suspend fun musicGroups(folder: MusicFolderKey, files: List<MusicStamp>, update: List<List<Int>>? = null, allowReorder: Boolean = false): List<List<Int>>? {
        if (!Settings.networkFolderIndexCache.value) return null
        return lock.withLock {
            val idx = existingMemory(folder.protocol, folder.sourceId, "") ?: return@withLock null
            val dir = FolderIndexDisk.normalizeDir(folder.dir)
            val rows = idx.music.getOrPut(dir) { MusicRows(idx.disk.readMusic(dir)) }
            // Never save a provisional grouping after a failed or cancelled tag probe.
            if (files.any { file ->
                    val row = rows.entries[file.name]
                    row == null || row.modified != file.modified || row.size != file.size
                }
            ) {
                return@withLock null
            }
            if (update != null) {
                val grouped = IndexedGroups(files, update)
                rows.groups = grouped
                idx.disk.writeGroups(dir, grouped)
                return@withLock update
            }
            val saved = rows.groups ?: idx.disk.readGroups(dir)?.also { rows.groups = it }
            saved?.groupsFor(files, allowReorder)
        }
    }

    // Catalog albums arrive as a complete, ordered set. Replace stale tracks together.
    internal suspend fun serverAlbum(
        folder: MusicFolderKey,
        configKey: String,
        update: Map<String, IndexedMusic>? = null,
    ): Map<String, IndexedMusic>? {
        if (!Settings.networkFolderIndexCache.value) return null
        return lock.withLock {
            val idx = if (update == null) {
                existingMemory(folder.protocol, folder.sourceId, configKey)?.takeIf { it.configKey == configKey } ?: return@withLock null
            } else {
                writableMemory(folder.protocol, folder.sourceId, configKey)
            }
            val dir = FolderIndexDisk.normalizeDir(serverHistoryKey(folder.dir))
            val rows = idx.music.getOrPut(dir) { MusicRows(idx.disk.readMusic(dir)) }
            val saved = rows.groups ?: idx.disk.readGroups(dir)?.also { rows.groups = it }
            if (update == null) return@withLock saved?.orderedAlbum(rows.entries)
            val files = update.map { (name, row) -> MusicStamp(name, row.size, row.modified) }
            val groups = IndexedGroups(files, if (files.isEmpty()) emptyList() else listOf(files.indices.toList()))
            if (rows.entries != update) {
                rows.entries.clear()
                rows.entries.putAll(update)
                idx.disk.writeMusic(dir, rows.entries)
            }
            if (saved != groups) {
                rows.groups = groups
                idx.disk.writeGroups(dir, groups)
            }
            update
        }
    }

    // Called from the tag probe dispatcher. Coalesce the writes for tracks scanned together.
    internal suspend fun musicTags(folder: MusicFolderKey, name: String, update: IndexedMusic? = null): IndexedMusic? {
        if (!Settings.networkFolderIndexCache.value) return null
        return lock.withLock {
            val idx = existingMemory(folder.protocol, folder.sourceId, "") ?: return@withLock null
            val dir = FolderIndexDisk.normalizeDir(folder.dir)
            val rows = idx.music.getOrPut(dir) { MusicRows(idx.disk.readMusic(dir)) }
            if (update == null) {
                return@withLock rows.entries[name]?.takeUnless { row ->
                    name.endsWith(".iso", true) && !row.dvdAudioRangesVerified &&
                        row.tags.cue.orEmpty().any { it.dvdAudio.isNotEmpty() }
                }
            }
            rows.entries[name] = update
            if (!rows.pending) {
                rows.pending = true
                musicWrites.launch {
                    delay(500)
                    lock.withLock {
                        rows.pending = false
                        if (memory[memoryKey(folder.protocol, folder.sourceId)] === idx && idx.music[dir] === rows) {
                            // A promoted file can be newer than its child directory's last listing.
                            // Prune on listing writes, never against a stale snapshot here.
                            idx.disk.writeMusic(dir, rows.entries)
                        }
                    }
                }
            }
            update
        }
    }

    private class MemoryIndex(
        val disk: FolderIndexDisk,
        var configKey: String,
        val decoded: HashMap<String, List<BrowseEntryRemote>> = HashMap(),
    ) {
        val music = HashMap<String, MusicRows>()
        var playlistTargets = mutableSetOf<String>()
        fun dropDecodedUnder(prefix: String) {
            music.keys.removeAll { it == prefix || it.startsWith("$prefix/") }
            if (prefix.isEmpty()) return
            val stale = decoded.keys.filter { it == prefix || it.startsWith("$prefix/") }
            stale.forEach { decoded.remove(it) }
        }
    }

    suspend fun loadSmb(
        sourceId: Long,
        configKey: String,
        relativeDir: String,
    ): List<BrowseEntryRemote>? = load("smb", sourceId, configKey, relativeDir)

    /** @return entries actually stored (may retain prior complete gallery page lists). */
    suspend fun saveSmb(
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        removedChildDirs: Set<String> = emptySet(),
    ): List<BrowseEntryRemote> = save("smb", sourceId, configKey, relativeDir, entries, removedChildDirs)

    /**
     * Apply many SMB folder listings. Each key writes its own file; other folders
     * are left unchanged.
     */
    suspend fun saveSmbAll(
        sourceId: Long,
        configKey: String,
        folders: Map<String, List<BrowseEntryRemote>>,
    ): Map<String, List<BrowseEntryRemote>> = saveAll("smb", sourceId, configKey, folders)

    // Keep the two representations apart. A plain listing must never become the
    // scanned baseline for slim refresh or overwrite promoted galleries on disk.
    suspend fun loadCloudPlain(sourceId: Long, configKey: String, relativeDir: String): List<BrowseEntryRemote>? = load("cloud", sourceId, configKey, relativeDir)

    suspend fun saveCloudPlain(sourceId: Long, configKey: String, relativeDir: String, entries: List<BrowseEntryRemote>) = save("cloud", sourceId, configKey, relativeDir, entries, authoritative = true)

    suspend fun loadWebDav(
        sourceId: Long,
        configKey: String,
        relativeDir: String,
    ): List<BrowseEntryRemote>? {
        val key = serverLibraryIndexPath(relativeDir)
        return load("webdav", sourceId, configKey, key)
            ?: if (key != relativeDir) load("webdav", sourceId, configKey, relativeDir) else null
    }

    /** @return entries actually stored (may retain prior complete gallery page lists). */
    suspend fun saveWebDav(
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        removedChildDirs: Set<String> = emptySet(),
    ): List<BrowseEntryRemote> = save("webdav", sourceId, configKey, relativeDir, entries, removedChildDirs)

    /**
     * Apply many WebDAV folder listings. Each key writes its own file; other folders
     * are left unchanged.
     */
    internal suspend fun saveServerListing(sourceId: Long, configKey: String, dir: String, entries: List<BrowseEntryRemote>) {
        save("webdav", sourceId, configKey, serverLibraryIndexPath(dir), entries, authoritative = true)
    }

    suspend fun saveWebDavAll(
        sourceId: Long,
        configKey: String,
        folders: Map<String, List<BrowseEntryRemote>>,
    ): Map<String, List<BrowseEntryRemote>> = saveAll("webdav", sourceId, configKey, folders)

    suspend fun loadLocal(
        rootId: Long,
        configKey: String,
        relativeDir: String,
    ): List<BrowseEntryRemote>? = load("local", rootId, configKey, relativeDir)

    /** @return entries actually stored (may retain prior complete gallery page lists). */
    suspend fun saveLocal(
        rootId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        removedChildDirs: Set<String> = emptySet(),
    ): List<BrowseEntryRemote> = save("local", rootId, configKey, relativeDir, entries, removedChildDirs)

    /** All folder keys currently stored for a local root (walks per-folder files). */
    suspend fun loadLocalFolders(
        rootId: Long,
        configKey: String,
    ): Map<String, List<BrowseEntryRemote>> = loadAllFolders("local", rootId, configKey)

    /**
     * Apply many local folder listings. Each key writes its own file; other folders
     * are left unchanged.
     */
    suspend fun saveLocalAll(
        rootId: Long,
        configKey: String,
        folders: Map<String, List<BrowseEntryRemote>>,
    ): Map<String, List<BrowseEntryRemote>> = saveAll("local", rootId, configKey, folders)

    suspend fun deleteSmb(sourceId: Long) = delete("smb", sourceId)

    suspend fun deleteWebDav(sourceId: Long) {
        delete("webdav", sourceId)
        delete("server", sourceId)
        delete("cloud", sourceId)
    }

    suspend fun deleteLocal(rootId: Long) = delete("local", rootId)

    suspend fun removeSmbUnder(sourceId: Long, relativeDir: String) = removeUnder("smb", sourceId, relativeDir)

    suspend fun removeWebDavUnder(sourceId: Long, relativeDir: String) {
        removeUnder("webdav", sourceId, relativeDir)
        removeUnder("cloud", sourceId, relativeDir)
    }

    suspend fun removeLocalUnder(rootId: Long, relativeDir: String) = removeUnder("local", rootId, relativeDir)

    /** Drop every protocol file (current + legacy cacheDir) and process RAM listings. */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        lock.withLock {
            memory.clear()
            deleteDirContents(cacheDir)
            deleteDirContents(legacyCacheDir)
        }
        LocalFolderListing.cancelListingJobs()
        BrowseSession.invalidateLocalListing()
        BrowseSession.invalidateAllSmbListings()
        BrowseSession.invalidateAllWebDavListings()
    }

    private suspend fun load(
        protocol: String,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
    ): List<BrowseEntryRemote>? = withContext(Dispatchers.IO) {
        if (!Settings.networkFolderIndexCache.value) return@withContext null
        lock.withLock {
            val idx = existingMemory(protocol, sourceId, configKey) ?: return@withLock null
            val key = FolderIndexDisk.normalizeDir(relativeDir)
            idx.decoded[key]?.let { return@withLock it }
            val decoded = idx.disk.readListing(key) ?: return@withLock null
            idx.decoded[key] = decoded
            decoded
        }
    }

    private suspend fun loadAllFolders(
        protocol: String,
        sourceId: Long,
        configKey: String,
    ): Map<String, List<BrowseEntryRemote>> = withContext(Dispatchers.IO) {
        if (!Settings.networkFolderIndexCache.value) return@withContext emptyMap()
        lock.withLock {
            val idx = existingMemory(protocol, sourceId, configKey) ?: return@withLock emptyMap()
            val disk = idx.disk.loadAllListings()
            idx.decoded.putAll(disk)
            disk
        }
    }

    /** A successful mutation refresh confirms the resulting listing, including an empty set. */
    internal suspend fun saveMutationRefresh(
        kind: ExplorerWindows.Kind,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
    ): List<BrowseEntryRemote> = savePhotoGrid(kind, sourceId, configKey, relativeDir, entries)

    /** A successful photo-grid refresh confirms direct images, including an empty set. */
    suspend fun savePhotoGrid(
        kind: ExplorerWindows.Kind,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
    ): List<BrowseEntryRemote> = save(
        when (kind) {
            ExplorerWindows.Kind.Local -> "local"
            ExplorerWindows.Kind.Smb -> "smb"
            ExplorerWindows.Kind.WebDav -> "webdav"
        },
        sourceId,
        configKey,
        relativeDir,
        entries,
        authoritative = true,
    )

    private suspend fun save(
        protocol: String,
        sourceId: Long,
        configKey: String,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        removedChildDirs: Set<String> = emptySet(),
        authoritative: Boolean = false,
    ): List<BrowseEntryRemote> = withContext(Dispatchers.IO) {
        if (!Settings.networkFolderIndexCache.value) return@withContext entries
        lock.withLock {
            val idx = writableMemory(protocol, sourceId, configKey)
            persistFolder(
                idx,
                relativeDir,
                entries,
                removedChildDirs,
                Settings.browseZipAsDir.value,
                logKeep = "$protocol/$sourceId",
                protocol = protocol,
                authoritative = authoritative,
            )
        }
    }

    private suspend fun saveAll(
        protocol: String,
        sourceId: Long,
        configKey: String,
        updates: Map<String, List<BrowseEntryRemote>>,
    ): Map<String, List<BrowseEntryRemote>> = withContext(Dispatchers.IO) {
        if (updates.isEmpty()) return@withContext emptyMap()
        if (!Settings.networkFolderIndexCache.value) return@withContext updates
        lock.withLock {
            val idx = writableMemory(protocol, sourceId, configKey)
            val zipAsDir = Settings.browseZipAsDir.value
            val stored = LinkedHashMap<String, List<BrowseEntryRemote>>(updates.size)
            for ((relativeDir, entries) in updates) {
                stored[FolderIndexDisk.normalizeDir(relativeDir)] = persistFolder(
                    idx,
                    relativeDir,
                    entries,
                    removedChildDirs = emptySet(),
                    zipAsDir = zipAsDir,
                    logKeep = "$protocol/$sourceId",
                    protocol = protocol,
                )
            }
            stored
        }
    }

    internal const val SERVER_CONFIG_PREFIX = "media-server|"

    private fun indexProtocol(protocol: String, configKey: String): String = if (protocol == "webdav" && configKey.startsWith(SERVER_CONFIG_PREFIX)) "server" else protocol

    private fun memoryKey(protocol: String, sourceId: Long) = "$protocol:$sourceId"

    private fun dropMemory(protocol: String, sourceId: Long) {
        memory.remove(memoryKey(protocol, sourceId))
    }

    private fun logConfigKeyMismatch(
        protocol: String,
        sourceId: Long,
        storedKey: String,
        configKey: String,
    ) {
        if (storedKey.isNotEmpty() && storedKey != configKey) {
            logcat("FolderIndex") {
                "Keeping $protocol/$sourceId index after source edit (configKey stamp differs)"
            }
        }
    }

    /**
     * Local MediaStore and SAF share one directory per root id. The stamp includes
     * `ms=`, so a mismatch is the other access mode and must not be returned or
     * rewritten in place. SMB and WebDAV host edits keep the index.
     * An empty requested key (subtree delete) does not reject.
     */
    internal fun rejectsStamp(protocol: String, storedKey: String, configKey: String): Boolean = (protocol == "local" || protocol == "cloud") &&
        storedKey.isNotEmpty() &&
        configKey.isNotEmpty() &&
        storedKey != configKey

    private fun dropRejectedLocalIndex(protocol: String, sourceId: Long, disk: FolderIndexDisk) {
        dropMemory(protocol, sourceId)
        disk.deleteSource()
        logcat("FolderIndex") {
            "Dropping $protocol/$sourceId index (configKey stamp differs)"
        }
    }

    /** Source already on disk (v6 dir or migrated v5 blob). Null when nothing stored. */
    private fun existingMemory(
        sourceProtocol: String,
        sourceId: Long,
        configKey: String,
    ): MemoryIndex? {
        val protocol = indexProtocol(sourceProtocol, configKey)
        val key = memoryKey(protocol, sourceId)
        memory[key]?.let { idx ->
            if (rejectsStamp(protocol, idx.configKey, configKey)) {
                dropRejectedLocalIndex(protocol, sourceId, idx.disk)
                return null
            }
            return idx
        }
        val disk = openDisk(protocol, sourceId, create = false) ?: return null
        val meta = disk.readMeta() ?: return null
        if (rejectsStamp(protocol, meta.configKey, configKey)) {
            dropRejectedLocalIndex(protocol, sourceId, disk)
            return null
        }
        logConfigKeyMismatch(protocol, sourceId, meta.configKey, configKey)
        val idx = MemoryIndex(disk, meta.configKey)
        memory[key] = idx
        return idx
    }

    /** Source directory, creating it (and migrating a v5 blob) when missing. */
    private fun writableMemory(
        sourceProtocol: String,
        sourceId: Long,
        configKey: String,
    ): MemoryIndex {
        val protocol = indexProtocol(sourceProtocol, configKey)
        val key = memoryKey(protocol, sourceId)
        val held = memory[key]
        if (held != null && rejectsStamp(protocol, held.configKey, configKey)) {
            dropRejectedLocalIndex(protocol, sourceId, held.disk)
        } else if (held != null) {
            if (held.configKey != configKey) {
                held.disk.writeMeta(configKey)
                held.configKey = configKey
            }
            return held
        }
        var disk = openDisk(protocol, sourceId, create = true)!!
        var meta = disk.readMeta()
        if (meta != null && rejectsStamp(protocol, meta.configKey, configKey)) {
            dropRejectedLocalIndex(protocol, sourceId, disk)
            disk = openDisk(protocol, sourceId, create = true)!!
            meta = null
        }
        logConfigKeyMismatch(protocol, sourceId, meta?.configKey.orEmpty(), configKey)
        val blobPending = meta == null && legacyBlobFile(protocol, sourceId) != null
        if (!blobPending && (meta == null || meta.configKey != configKey)) {
            disk.writeMeta(configKey)
        }
        val idx = MemoryIndex(disk, configKey)
        memory[key] = idx
        return idx
    }

    private data class FolderMerge(
        val stored: List<BrowseEntryRemote>,
        val keepPrevious: Boolean,
        val unchanged: Boolean,
    )

    private fun persistFolder(
        idx: MemoryIndex,
        relativeDir: String,
        entries: List<BrowseEntryRemote>,
        removedChildDirs: Set<String>,
        zipAsDir: Boolean,
        logKeep: String,
        protocol: String,
        authoritative: Boolean = false,
    ): List<BrowseEntryRemote> {
        val key = FolderIndexDisk.normalizeDir(relativeDir)
        val previous = idx.decoded[key] ?: idx.disk.readListing(key)
        if (previous != null) idx.decoded[key] = previous
        // Confirmed deletions must not be resurrected by the sparse-listing
        // safeguard, even when the last folder disappeared. Unconfirmed rows
        // retain the existing offline/partial-list protection.
        val previousForMerge = if (removedChildDirs.isEmpty()) {
            previous
        } else {
            previous?.filter {
                browseEntryFolderRoot(it) !in removedChildDirs
            }
        }
        val merge = mergeFolderEntry(previousForMerge, entries, zipAsDir, logKeep, key, protocol, authoritative).let {
            // Compare with the actual disk snapshot, not the filtered one, so a
            // deletion-only update still writes the corrected parent listing.
            it.copy(unchanged = previous != null && it.stored == previous)
        }
        if (removedChildDirs.isNotEmpty()) {
            val parent = key
            for (child in removedChildDirs) {
                val prefix = listOf(parent, FolderIndexDisk.normalizeDir(child))
                    .filter { it.isNotEmpty() }
                    .joinToString("/")
                if (prefix.isEmpty()) continue
                idx.disk.removeUnder(prefix)
                idx.dropDecodedUnder(prefix)
            }
        }
        if (!merge.unchanged) {
            idx.playlistTargets = mutableSetOf()
            idx.music[key]?.entries?.retainCurrentMusic(merge.stored)
            if (!idx.disk.writeListing(key, merge.stored)) {
                // Keep RAM so a large-folder write failure does not drop the listing
                // we just merged. Disk stays at the previous file (if any).
                idx.decoded[key] = merge.stored
                return merge.stored
            }
        }
        idx.decoded[key] = merge.stored
        return merge.stored
    }

    private fun mergeFolderEntry(
        previous: List<BrowseEntryRemote>?,
        entries: List<BrowseEntryRemote>,
        zipAsDir: Boolean,
        logKeep: String,
        key: String,
        protocol: String,
        authoritative: Boolean = false,
    ): FolderMerge {
        val keepPrevious = !authoritative && previous != null &&
            shouldKeepPreviousFolderIndex(
                previous,
                entries,
                zipAsDir,
                trustEmpty = protocol == "local",
                trustMissingDirectories = protocol == "local",
            )
        val toStore = if (keepPrevious) {
            logcat("FolderIndex") {
                "Keeping $logKeep dir=$key index " +
                    "(new listing empty/shallow or dropped every folder)"
            }
            checkNotNull(previous)
        } else if (!authoritative && previous != null) {
            preferCompleteFolderGalleries(previous, entries)
        } else {
            entries
        }
        val unchanged = previous != null && toStore == previous
        return FolderMerge(toStore, keepPrevious, unchanged)
    }

    /**
     * Drop [relativeDir] and nested keys (`dir/file.zip`, `dir/file.zip/Album`).
     * Empty [relativeDir] is ignored so a whole source index is never wiped.
     */
    private suspend fun removeUnder(
        protocol: String,
        sourceId: Long,
        relativeDir: String,
    ) = withContext(Dispatchers.IO) {
        val prefix = FolderIndexDisk.normalizeDir(relativeDir)
        if (prefix.isEmpty()) return@withContext
        if (!Settings.networkFolderIndexCache.value) return@withContext
        lock.withLock {
            val idx = existingMemory(protocol, sourceId, configKey = "") ?: return@withLock
            idx.disk.removeUnder(prefix)
            idx.dropDecodedUnder(prefix)
        }
    }

    private suspend fun delete(protocol: String, sourceId: Long) = withContext(Dispatchers.IO) {
        lock.withLock {
            dropMemory(protocol, sourceId)
            FolderIndexDisk(sourceDir(protocol, sourceId)).deleteSource()
            deleteLegacyBlobs(protocol, sourceId)
        }
    }

    private fun openDisk(protocol: String, sourceId: Long, create: Boolean): FolderIndexDisk? {
        cacheDir.mkdirs()
        val dir = sourceDir(protocol, sourceId)
        val disk = FolderIndexDisk(
            dir,
            if (protocol == "server") FolderIndexDisk.SERVER_LAYOUT_VERSION else FolderIndexDisk.BROWSE_LAYOUT_VERSION,
        )
        val meta = disk.readMeta()
        if (meta != null) {
            deleteLegacyBlobs(protocol, sourceId)
            return disk
        }
        if (protocol == "server") {
            if (!create) return null
            // Sidecars share the source layout version stored in meta.json.
            disk.deleteSource()
            dir.mkdirs()
            return disk
        }
        val blob = legacyBlobFile(protocol, sourceId)
        if (blob != null) {
            if (FolderIndexDisk.parseV5Blob(blob) == null) {
                deleteLegacyBlobs(protocol, sourceId)
            } else if (FolderIndexDisk.migrateFromV5Blob(blob, dir) && disk.readMeta() != null) {
                deleteLegacyBlobs(protocol, sourceId)
                return disk
            } else if (!create) {
                return null
            } else {
                return disk
            }
        }
        if (!create) return null
        dir.mkdirs()
        return disk
    }

    private fun sourceDir(protocol: String, sourceId: Long) = File(cacheDir, FolderIndexDisk.sourceDirName(protocol, sourceId))

    private fun legacyBlobFile(protocol: String, sourceId: Long): File? {
        val name = FolderIndexDisk.legacyBlobName(protocol, sourceId)
        val current = File(cacheDir, name)
        if (current.isFile && current.length() > 0L) return current
        val legacy = File(legacyCacheDir, name)
        if (legacy.isFile && legacy.length() > 0L) return legacy
        return null
    }

    private fun deleteLegacyBlobs(protocol: String, sourceId: Long) {
        val name = FolderIndexDisk.legacyBlobName(protocol, sourceId)
        File(cacheDir, name).delete()
        File(legacyCacheDir, name).delete()
        deleteTmpFiles(cacheDir, name)
        deleteTmpFiles(legacyCacheDir, name)
    }

    private fun deleteDirContents(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory) f.deleteRecursively() else f.delete()
        }
    }

    private fun deleteTmpFiles(dir: File, jsonName: String) {
        if (!dir.isDirectory) return
        val prefix = "$jsonName.tmp."
        dir.listFiles()?.forEach { f ->
            if (f.name.startsWith(prefix)) f.delete()
        }
    }
}
