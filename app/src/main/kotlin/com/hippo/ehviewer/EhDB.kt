/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer

import androidx.room.deferredTransaction
import androidx.room.execSQL
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import arrow.fx.coroutines.resource
import arrow.fx.coroutines.resourceScope
import com.ehviewer.core.data.model.asEntity
import com.ehviewer.core.database.EhDatabase
import com.ehviewer.core.database.Schema17to18
import com.ehviewer.core.database.model.DownloadArtist
import com.ehviewer.core.database.model.DownloadDirname
import com.ehviewer.core.database.model.DownloadInfo
import com.ehviewer.core.database.model.DownloadLabel
import com.ehviewer.core.database.model.Filter
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.HistoryInfo
import com.ehviewer.core.database.model.LocalFavoriteInfo
import com.ehviewer.core.database.model.PageProgress
import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.database.model.QuickSearch
import com.ehviewer.core.database.roomDb
import com.ehviewer.core.files.sendTo
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.model.GalleryInfo
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.backup.saveBackupLocation
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_VIDEO
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LOCAL_BROWSE_TOKEN
import com.hippo.ehviewer.library.LOCAL_FILE_TOKEN
import com.hippo.ehviewer.library.LOCAL_GALLERY_TOKEN
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.RemovableHistory
import com.hippo.ehviewer.library.SMB_BROWSE_TOKEN
import com.hippo.ehviewer.library.SMB_FILE_TOKEN
import com.hippo.ehviewer.library.ServerLocation
import com.hippo.ehviewer.library.WEBDAV_ARCHIVE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_BROWSE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.library.historyOwnedByWebDavSource
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.ui.player.mergeTitle
import com.hippo.ehviewer.webdav.ServerAlbumProgress
import com.hippo.ehviewer.webdav.mediaSyncEnabled
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okio.Path
import okio.Path.Companion.toOkioPath
import splitties.init.appCtx

object EhDB {
    private const val DB_NAME = "eh.db"
    private val db = roomDb<EhDatabase>(DB_NAME) {
        addMigrations(Schema17to18())
    }

    suspend fun putGalleryInfo(galleryInfo: GalleryEntity) {
        db.galleryDao().upsert(galleryInfo)
    }

    private suspend fun deleteGalleryInfo(galleryInfo: GalleryEntity) {
        runCatching { db.galleryDao().delete(galleryInfo) }
    }

    suspend fun updateGalleryInfo(galleryInfoList: List<GalleryEntity>) {
        db.galleryDao().update(galleryInfoList)
    }

    fun getReadProgressFlow(gid: Long) = db.progressDao().getPageFlow(gid)
    suspend fun getReadProgress(gid: Long) = db.progressDao().getPage(gid)

    suspend fun getVideoProgress(gid: Long) = db.progressDao().get(gid)

    suspend fun putVideoProgress(progress: ProgressInfo) = db.progressDao().upsert(progress)

    internal suspend fun saveSeasonTracks(
        season: com.hippo.ehviewer.ui.player.InternalVideoSource.WebDav,
        episode: ProgressInfo,
    ) {
        val info = LocalHistory.webDavFileInfo(season.sourceId, season.remotePath, season.displayName, null, isVideo = true, plexSeason = true)
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                if (db.galleryDao().load(info.gid) == null) putGalleryInfo(info.asEntity())
                val saved = getVideoProgress(info.gid)
                if (saved == null || saved.audioTrack != episode.audioTrack || saved.subtitleTrack != episode.subtitleTrack) {
                    putVideoProgress(ProgressInfo(info.gid, saved?.page ?: 0, episode.audioTrack, episode.subtitleTrack, saved?.discTitles))
                }
            }
        }
    }

    /**
     * Progress rows have a FK to GALLERIES. Upsert is a no-op (logged) if the gallery
     * entity is missing — can happen when local/SMB galleries were never written to history.
     */
    suspend fun putReadProgress(gid: Long, page: Int) {
        runCatching {
            db.progressDao().upsertPage(PageProgress(gid, page))
        }.onFailure {
            // FK missing gallery — try once after ensuring a stub is not always possible here
            // without full GalleryInfo; swallow to avoid crashing reader teardown.
            logcat(it)
        }
    }

    /**
     * Upsert progress. Inserts a GALLERIES stub only when missing so reader teardown
     * does **not** overwrite History identity ([token] / [uploader] / [thumbKey]) with the
     * ephemeral reader [BaseGalleryInfo] (`token=local`, empty path).
     */
    suspend fun putReadProgress(galleryInfo: GalleryInfo, page: Int) {
        if (db.galleryDao().load(galleryInfo.gid) == null) {
            putGalleryInfo(galleryInfo.asEntity())
        }
        db.progressDao().upsertPage(PageProgress(galleryInfo.gid, page))
    }
    suspend fun clearProgressInfo() = db.progressDao().deleteAll()

    suspend fun getAllDownloadInfo() = db.downloadsDao().joinList().onEach {
        if (it.state == DownloadInfo.STATE_WAIT || it.state == DownloadInfo.STATE_DOWNLOAD) {
            it.state = DownloadInfo.STATE_NONE
        }
    }

    suspend fun updateDownloadInfo(downloadInfo: Collection<DownloadInfo>) {
        val dao = db.downloadsDao()
        dao.update(downloadInfo.map(DownloadInfo::downloadInfo))
    }

    suspend fun putDownloadInfo(downloadInfo: DownloadInfo) {
        putGalleryInfo(downloadInfo.galleryInfo)
        db.downloadsDao().upsert(downloadInfo.downloadInfo)
    }

    suspend fun removeDownloadInfo(downloadInfo: DownloadInfo) {
        val dao = db.downloadsDao()
        dao.delete(downloadInfo.downloadInfo)
        deleteGalleryInfo(downloadInfo.galleryInfo)
    }

    suspend fun randomLocalFav() = db.localFavoritesDao().random()

    suspend fun removeDownloadInfo(downloadInfo: List<DownloadInfo>) {
        val dao = db.downloadsDao()
        downloadInfo.forEach {
            dao.delete(it.downloadInfo)
            deleteGalleryInfo(it.galleryInfo)
        }
    }

    suspend fun getDownloadDirname(gid: Long): String? {
        val dao = db.downloadDirnameDao()
        val raw = dao.load(gid)
        return raw?.dirname
    }

    suspend fun putDownloadDirname(gid: Long, dirname: String) {
        val dao = db.downloadDirnameDao()
        dao.upsert(DownloadDirname(gid, dirname))
    }

    suspend fun removeDownloadDirname(gid: Long) {
        val dao = db.downloadDirnameDao()
        dao.deleteByKey(gid)
    }

    private suspend fun importDownloadDirname(downloadDirnameList: List<DownloadDirname>) {
        val dao = db.downloadDirnameDao()
        dao.insertOrIgnore(downloadDirnameList)
    }

    val downloadsCountByLabel
        get() = db.downloadsDao().countByLabel()

    val downloadsCountByArtist
        get() = db.downloadsDao().countByArtist()

    suspend fun getAllDownloadLabelList() = db.downloadLabelDao().list()

    suspend fun addDownloadLabel(raw: DownloadLabel): DownloadLabel {
        // Reset id
        raw.id = null
        val dao = db.downloadLabelDao()
        raw.id = dao.insert(raw)
        return raw
    }

    suspend fun updateDownloadLabel(raw: DownloadLabel) {
        val dao = db.downloadLabelDao()
        dao.update(raw)
    }

    suspend fun updateDownloadLabel(downloadLabels: List<DownloadLabel>) {
        val dao = db.downloadLabelDao()
        dao.update(downloadLabels)
    }

    suspend fun removeDownloadLabel(raw: DownloadLabel) {
        val dao = db.downloadLabelDao()
        dao.delete(raw)
        dao.fill(raw.position)
    }

    suspend fun searchDownloadLabel(keyword: String, limit: Int) = db.downloadLabelDao().search("%$keyword%", limit)

    suspend fun putDownloadArtist(gid: Long, artists: List<DownloadArtist>) {
        if (artists.isNotEmpty()) {
            val dao = db.downloadArtistDao()
            dao.deleteByGid(gid)
            dao.insertOrIgnore(artists)
        }
    }

    suspend fun removeLocalFavorites(galleryInfo: GalleryInfo) {
        db.localFavoritesDao().deleteByKey(galleryInfo.gid)
        deleteGalleryInfo(galleryInfo.asEntity())
    }

    suspend fun removeLocalFavorites(galleryInfoList: Collection<GalleryInfo>) {
        galleryInfoList.forEach {
            removeLocalFavorites(it)
        }
    }

    suspend fun containLocalFavorites(gid: Long): Boolean {
        val dao = db.localFavoritesDao()
        return dao.contains(gid)
    }

    suspend fun putLocalFavorites(galleryInfo: GalleryInfo) {
        putGalleryInfo(galleryInfo.asEntity())
        db.localFavoritesDao().upsert(LocalFavoriteInfo(galleryInfo.gid))
    }

    suspend fun putLocalFavorites(galleryInfoList: Collection<GalleryInfo>) {
        galleryInfoList.forEach {
            putLocalFavorites(it)
        }
    }

    private suspend fun importLocalFavorites(localFavorites: List<LocalFavoriteInfo>) {
        db.localFavoritesDao().insertOrIgnore(localFavorites)
    }

    suspend fun getAllQuickSearch() = db.quickSearchDao().list()

    suspend fun insertQuickSearch(quickSearch: QuickSearch) {
        val dao = db.quickSearchDao()
        quickSearch.id = dao.insert(quickSearch)
    }

    private suspend fun importQuickSearch(quickSearchList: List<QuickSearch>) {
        val dao = db.quickSearchDao()
        dao.insert(quickSearchList)
    }

    suspend fun deleteQuickSearch(quickSearch: QuickSearch) {
        val dao = db.quickSearchDao()
        dao.delete(quickSearch)
        dao.fill(quickSearch.position)
    }

    suspend fun updateQuickSearch(quickSearchList: List<QuickSearch>) {
        val dao = db.quickSearchDao()
        dao.update(quickSearchList)
    }

    val historyLazyList
        get() = db.historyDao().joinListLazy()

    private val folderTokens = listOf(LOCAL_BROWSE_TOKEN, SMB_BROWSE_TOKEN, WEBDAV_BROWSE_TOKEN)

    internal val historyChanges
        get() = db.invalidationTracker.createFlow("HISTORY", "GALLERIES")

    internal val historyFolderPins
        get() = db.historyDao().folderPins(folderTokens)

    internal suspend fun historyFiles(limit: Int, offset: Int) = db.historyDao().historyFiles(folderTokens, limit, offset)

    private val fileTokens = listOf(LOCAL_FILE_TOKEN, SMB_FILE_TOKEN, WEBDAV_FILE_TOKEN)

    internal suspend fun musicHistory(limit: Int, offset: Int) = db.historyDao().taggedFiles(HISTORY_FILE_CATEGORY_MUSIC, fileTokens, limit, offset)

    internal fun sourceVideoHistory(
        sourceId: Long,
        limit: Int,
        includeHidden: Boolean,
        libraryPrefix: String = "",
    ) = db.historyDao().sourceVideoHistory(
        HISTORY_FILE_CATEGORY_VIDEO,
        WEBDAV_FILE_TOKEN,
        (LocalHistory.webDavHistoryPrefix(sourceId) + libraryPrefix).encodeToByteArray(),
        limit,
        includeHidden,
    )

    internal fun videoHistoryPage(beforeTime: Long, beforeGid: Long, pageSize: Int, includeHidden: Boolean) = db.historyDao().filePage(HISTORY_FILE_CATEGORY_VIDEO, fileTokens, beforeTime, beforeGid, pageSize, includeHidden)

    internal suspend fun lastOpened(ids: List<Long>): Long? = ids.chunked(500)
        .mapNotNull { db.historyDao().lastOpened(it) }
        .maxByOrNull { it.time }?.gid

    internal suspend fun isHistoryHidden(gid: Long) = db.historyDao().isHidden(gid)

    val historyListFlow
        get() = db.invalidationTracker.createFlow("HISTORY", "GALLERIES").map { readHistorySnapshot(db) }

    private suspend fun readHistorySnapshot(database: EhDatabase): List<GalleryEntity> = database.useReaderConnection { connection ->
        connection.deferredTransaction {
            // Read one snapshot in smaller windows while cleanup can invalidate both tables.
            val rows = mutableListOf<GalleryEntity>()
            val pageSize = 128
            do {
                val page = database.historyDao().joinedPage(pageSize, rows.size)
                rows.addAll(page)
            } while (page.size == pageSize)
            rows
        }
    }

    /** Raw HISTORY rows (gid + time) for sorting other lists by recency. */
    val historyTimeListFlow
        get() = db.historyDao().listFlow()

    /** GIDs of HISTORY rows flagged as hidden items. */
    val hiddenHistoryGidsFlow: Flow<Set<Long>>
        get() = db.historyDao().hiddenGidsFlow().map { it.toHashSet() }

    fun searchHistory(keyword: String) = db.historyDao().joinListLazy("*$keyword*")

    val localFavLazyList
        get() = db.localFavoritesDao().joinListLazy()

    val localFavCount: Flow<Int>
        get() = db.localFavoritesDao().count()

    fun searchLocalFav(keyword: String) = db.localFavoritesDao().joinListLazy("*$keyword*")

    /**
     * Record / re-open history for [GalleryInfo.gid]:
     * 1. Update GALLERIES metadata (preserve thumb/pages/title if new values are empty).
     * 2. Fast match HISTORY by primary key GID → bump TIME; insert only if missing.
     * Re-opening the same gallery never creates a second history row.
     */
    suspend fun putHistoryInfo(galleryInfo: GalleryInfo) {
        tryPutHistoryInfo(galleryInfo)
    }

    suspend fun tryPutHistoryInfo(galleryInfo: GalleryInfo): Boolean {
        // Master, file-type and removable-storage privacy gates also control recency updates.
        if (!LocalHistory.isHistoryWriteAllowed(galleryInfo)) return false
        if (RemovableHistory.blocksWrite(galleryInfo)) return false
        if (HistoryHidePersist.blocksWrite(galleryInfo)) return false
        val hiddenItem = com.hippo.ehviewer.library.BrowseManualHidePersist.isHistoryItemHiddenOnWrite(galleryInfo)
        if (hiddenItem && Settings.hiddenFileHistoryMode.value == Settings.HIDDEN_FILE_HISTORY_OFF) return false
        val entity = galleryInfo.asEntity()
        // Keep sparse re-records from wiping cover / page count.
        db.galleryDao().load(entity.gid)?.let { prev ->
            if (entity.thumbKey.isNullOrBlank()) entity.thumbKey = prev.thumbKey
            if (entity.pages <= 0 && prev.pages > 0) entity.pages = prev.pages
            if (entity.title.isNullOrBlank()) entity.title = prev.title
        }
        putGalleryInfo(entity)
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val dao = db.historyDao()
        // Fast path: PK update. Insert only when no HISTORY row exists for this gid.
        if (dao.bumpTime(entity.gid, now, hiddenItem) == 0) {
            dao.insertOrIgnore(HistoryInfo(entity.gid, now, hiddenItem))
            // Concurrent insert won the race — still force TIME/HIDDEN to latest.
            dao.bumpTime(entity.gid, now, hiddenItem)
        }
        // Content opens (gallery/file/archive) also promote the parent browse-dir pin.
        // Browse-dir tokens no-op inside [LocalHistory.bumpParentBrowseDirectory].
        LocalHistory.bumpParentBrowseDirectory(galleryInfo)
        return true
    }

    // Keep local paths and timestamps when a server history row supplies a less specific hub path.
    internal suspend fun importServerHistory(sourceId: Long, rows: List<com.hippo.ehviewer.library.BrowseEntryRemote.VideoFile>, fromListing: Boolean = false) {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val history = db.historyDao()
                for ((index, row) in rows.withIndex()) {
                    if (!mediaSyncEnabled) break
                    val poster = HistoryThumbKey.plexPoster(sourceId, row.fileName)
                    val info = LocalHistory.webDavFileInfo(sourceId, row.fileName, row.name, poster, isVideo = true)
                    val gid = info.gid
                    val previous = history.lastOpened(listOf(gid))
                    if (previous?.hidden == true) continue
                    val viewed = row.plexMetadata?.lastViewedAtMs ?: 0L
                    val existing = db.galleryDao().load(gid)?.takeIf { it.token == WEBDAV_FILE_TOKEN }
                    val previousPath = LocalHistory.webDavHistoryPath(sourceId, existing?.uploader)
                    val addLibrary = existing != null &&
                        previousPath?.startsWith("${com.hippo.ehviewer.webdav.PLEX_CONTINUE_WATCHING}/") == true &&
                        com.hippo.ehviewer.library.serverLibraryIdentity(row.fileName) != null
                    val target = if (addLibrary) info else existing ?: info
                    if (!LocalHistory.isHistoryWriteAllowed(target) || HistoryHidePersist.blocksWrite(target)) continue
                    if (com.hippo.ehviewer.library.BrowseManualHidePersist.isHistoryItemHiddenOnWrite(target)) continue
                    if (addLibrary) {
                        existing.uploader = info.uploader
                        putGalleryInfo(existing)
                    }
                    if (previous != null && previous.time > viewed) continue
                    if (existing == null) putGalleryInfo(info.asEntity())
                    val time = if (viewed > 0) minOf(viewed, now) else now - index
                    if ((viewed > 0 || !fromListing) && previous?.time != time) history.upsert(HistoryInfo(gid, time))
                    val offset = (row.plexMetadata?.viewOffsetMs ?: 0L).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    val saved = getVideoProgress(gid)
                    if (saved?.page != offset && (viewed > 0 || saved == null)) {
                        db.progressDao().upsertPage(PageProgress(gid, offset))
                    }
                    if (row.plexKind != PlexKind.Episode || viewed <= 0) continue
                    val seasonPath = row.fileName.substringBeforeLast('/', "")
                    val season = ServerLocation.parse(seasonPath) ?: continue
                    val relations = row.caption?.relations ?: continue
                    if (season.id != relations.seasonId) continue
                    val title = listOf(relations.showName, seasonPath.substringAfterLast('/').serverLabel()).filter(String::isNotBlank).joinToString(" · ")
                    val cover = HistoryThumbKey.plexPoster(sourceId, seasonPath)
                    val bundle = LocalHistory.webDavFileInfo(sourceId, seasonPath, title, cover, isVideo = true, plexSeason = true)
                    val last = history.lastOpened(listOf(bundle.gid))
                    if (last?.hidden == true || (last?.time ?: 0) >= time || HistoryHidePersist.blocksWrite(bundle)) continue
                    if (com.hippo.ehviewer.library.BrowseManualHidePersist.isHistoryItemHiddenOnWrite(bundle)) continue
                    if (db.galleryDao().load(bundle.gid) == null) putGalleryInfo(bundle.asEntity())
                    val savedBundle = getVideoProgress(bundle.gid)
                    val pointer = ProgressInfo(bundle.gid, 0).mergeTitle(row.fileName, null)
                    putVideoProgress(ProgressInfo(bundle.gid, 0, savedBundle?.audioTrack, savedBundle?.subtitleTrack, pointer.discTitles))
                    history.upsert(HistoryInfo(bundle.gid, time))
                }
            }
        }
    }

    internal suspend fun importServerMusicHistory(rows: List<ServerAlbumProgress>) {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val history = db.historyDao()
                for ((info, playedAt, trackKey, position) in rows) {
                    if (!com.hippo.ehviewer.webdav.musicSyncEnabled) break
                    val time = minOf(playedAt, now)
                    val previous = history.lastOpened(listOf(info.gid))
                    if (previous?.hidden == true || previous != null && previous.time > time) continue
                    val existing = db.galleryDao().load(info.gid)
                    val target = existing ?: info
                    if (!LocalHistory.isHistoryWriteAllowed(target) || HistoryHidePersist.blocksWrite(target)) continue
                    if (com.hippo.ehviewer.library.BrowseManualHidePersist.isHistoryItemHiddenOnWrite(info) ||
                        com.hippo.ehviewer.library.BrowseManualHidePersist.isHistoryItemHiddenOnWrite(target)
                    ) {
                        continue
                    }
                    if (existing == null) putGalleryInfo(info.asEntity())
                    if (time > 0 && previous?.time != time) history.upsert(HistoryInfo(info.gid, time))
                    val saved = getVideoProgress(info.gid)
                    if (trackKey == null || time <= 0 && saved != null) continue
                    val offset = when {
                        position > 0 -> position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        saved?.audioTrack == trackKey -> saved.page
                        else -> 0
                    }
                    if (saved?.audioTrack != trackKey || saved.page != offset) {
                        putVideoProgress(ProgressInfo(info.gid, offset, trackKey))
                    }
                }
            }
        }
    }

    /** Existing GALLERIES row, if any (used to preserve thumbKey on re-record). */
    suspend fun loadGalleryInfo(gid: Long): GalleryEntity? = db.galleryDao().load(gid)

    suspend fun updateFavoriteSlot(gid: Long, slot: Int) {
        val dao = db.galleryDao()
        dao.load(gid)?.let {
            it.favoriteSlot = slot
            dao.update(it)
        }
    }

    private suspend fun importHistoryInfo(historyInfoList: List<HistoryInfo>) {
        val dao = db.historyDao()
        dao.insertOrIgnore(historyInfoList)
    }

    suspend fun deleteHistoryInfo(galleryInfo: GalleryEntity) {
        val dao = db.historyDao()
        dao.deleteByKey(galleryInfo.gid)
        deleteGalleryInfo(galleryInfo)
    }

    internal suspend fun deleteWebDavHistory(sourceId: Long) {
        val dao = db.historyDao()
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val rows = dao.sourceRows(
                    tokens = listOf(WEBDAV_BROWSE_TOKEN, WEBDAV_FOLDER_TOKEN, WEBDAV_ARCHIVE_TOKEN, WEBDAV_FILE_TOKEN),
                    sourcePrefix = LocalHistory.webDavHistoryPrefix(sourceId).encodeToByteArray(),
                    folderToken = WEBDAV_FOLDER_TOKEN,
                    thumbPrefix = "dav-thumb:$sourceId:",
                )
                for (row in rows) {
                    val info = BaseGalleryInfo(gid = row.gid, token = row.token, uploader = row.uploader, thumbKey = row.thumbKey)
                    if (historyOwnedByWebDavSource(info, sourceId)) {
                        dao.deleteByKey(row.gid)
                        // Gallery metadata can still be referenced by a favorite or download.
                        runCatching { db.galleryDao().deleteByKey(row.gid) }
                    }
                }
            }
        }
    }

    suspend fun clearHistoryInfo() {
        val dao = db.historyDao()
        val historyList = dao.list()
        dao.deleteAll()
        historyList.forEach { runCatching { db.galleryDao().deleteByKey(it.gid) } }
    }

    /**
     * Delete all history rows flagged as hidden items (`HISTORY.HIDDEN = 1`) as well as
     * rows currently covered by manual-hide marks (called when switching hidden-file history to Show).
     */
    suspend fun clearHiddenHistoryInfo() {
        val deleted = HashSet<Long>()
        db.historyDao().listHidden().forEach {
            if (deleted.add(it.gid)) deleteHistoryInfo(it)
        }
        val manualHidden = Settings.browseManualHiddenItems.value
        if (manualHidden.isNotEmpty()) {
            val remaining = historyListFlow.first().filterNot { it.gid in deleted }
            HistoryHidePersist.rowsHiddenByManualMarks(remaining, manualHidden).forEach {
                if (deleted.add(it.gid)) deleteHistoryInfo(it)
            }
        }
    }

    /**
     * Delete history rows covered by the hide-from-history folder marks, then clear those marks.
     * Rows the marks do not cover stay.
     */
    suspend fun clearHistoryHiddenByFolderMarks() {
        val stored = Settings.historyHideFolders.value
        if (stored.isNotEmpty()) {
            HistoryHidePersist.rowsHiddenOnScreen(historyListFlow.first(), stored)
                .forEach { deleteHistoryInfo(it) }
        }
        HistoryHidePersist.clearAll()
    }

    suspend fun getAllFilter() = db.filterDao().list()

    suspend fun addFilter(filter: Filter): Boolean {
        val existFilter = runCatching { db.filterDao().load(filter.text, filter.mode.field) }.getOrNull()
        return if (existFilter == null) {
            filter.id = null
            filter.id = db.filterDao().insert(filter)
            true
        } else {
            false
        }
    }

    suspend fun deleteFilter(filter: Filter) {
        db.filterDao().delete(filter)
    }

    suspend fun updateFilter(filter: Filter) {
        db.filterDao().update(filter)
    }

    /** Filter a consistent snapshot. Never remove records from the live library during backup. */
    private suspend fun exportVisibleHistory(file: File) {
        val snapshot = File(file.parentFile, "history-snapshot.db")
        db.useWriterConnection { it.execSQL("VACUUM INTO '${snapshot.absolutePath.replace("'", "''")}'") }
        val copy = roomDb<EhDatabase>(snapshot.absolutePath) {}
        try {
            val history = copy.historyDao()
            val rows = readHistorySnapshot(copy)
            val hidden = history.hiddenGidsFlow().first().toHashSet()
            val visible = HistoryHidePersist.withoutHiddenFolders(
                rows.filterNot { it.gid in hidden },
                Settings.historyHideFolders.value,
                Settings.browseManualHiddenItems.value,
            ).mapTo(hashSetOf()) { it.gid }
            copy.useWriterConnection { connection ->
                // Keep gallery metadata required by independent downloads and favorites.
                for (batch in rows.filterNot { it.gid in visible }.chunked(500)) {
                    val ids = batch.joinToString(",") { it.gid.toString() }
                    connection.execSQL("DELETE FROM HISTORY WHERE GID IN ($ids)")
                    connection.execSQL("DELETE FROM PROGRESS WHERE GID IN ($ids)")
                    connection.execSQL(
                        "DELETE FROM GALLERIES WHERE GID IN ($ids) " +
                            "AND GID NOT IN (SELECT GID FROM LOCAL_FAVORITES) AND GID NOT IN (SELECT GID FROM DOWNLOADS)",
                    )
                }
            }
            // Resolve source IDs with no writer connection held on the snapshot. Room DAO
            // calls can acquire their own connections, and the library is a separate database.
            for (batch in copy.galleryDao().list().filter { it.token == LOCAL_GALLERY_TOKEN }.chunked(500)) {
                val locations = LocalLibrary.loadGalleriesByIds(batch.map { it.gid }).associateBy { it.id }
                val withLocations = batch.filter { row ->
                    locations[row.gid]?.let { row.saveBackupLocation(it) } != null
                }
                if (withLocations.isNotEmpty()) copy.galleryDao().update(withLocations)
            }
            copy.useWriterConnection { connection ->
                // A fresh file also excludes deleted records in free pages and the WAL.
                connection.execSQL("VACUUM INTO '${file.absolutePath.replace("'", "''")}'")
            }
        } finally {
            copy.close()
        }
    }

    suspend fun exportDB(file: Path) {
        val dir = Files.createTempDirectory(appCtx.noBackupFilesDir.toPath(), "history-").toFile()
        try {
            val filtered = File(dir, "history.db")
            exportVisibleHistory(filtered)
            filtered.toOkioPath() sendTo file
        } finally {
            dir.deleteRecursively()
        }
    }

    suspend fun importDB(file: Path, remap: (GalleryEntity) -> Boolean) = resourceScope {
        // Room may migrate this copy. Keep its journal and WAL in private backup staging.
        val backupDb = file.toString()
        val oldDB = resource {
            roomDb<EhDatabase>(backupDb) {
                addMigrations(Schema17to18())
            }
        } release { it.close() }

        val gids = mutableMapOf<Long, Long>()
        val galleries = oldDB.galleryDao().list().filter { row ->
            val oldId = row.gid
            remap(row).also { if (it) gids[oldId] = row.gid }
        }
        val progress = oldDB.progressDao().list().mapNotNull { row ->
            gids[row.gid]?.let { ProgressInfo(it, row.page, row.audioTrack, row.subtitleTrack, row.discTitles) }
        }
        val historyRows = oldDB.historyDao().list()
        val history = historyRows.mapNotNull { row ->
            gids[row.gid]?.let { HistoryInfo(it, row.time, row.hidden) }
        }
        val favorites = oldDB.localFavoritesDao().list().mapNotNull { row ->
            gids[row.gid]?.let { LocalFavoriteInfo(it, row.time) }
        }
        val directories = oldDB.downloadDirnameDao().list().mapNotNull { row ->
            gids[row.gid]?.let { row.copy(gid = it) }
        }
        val filters = oldDB.filterDao().list()

        val quickSearchList = oldDB.quickSearchDao().list()
        db.useWriterConnection { connection ->
            connection.immediateTransaction {
                db.galleryDao().insertOrIgnore(galleries)
                db.progressDao().insertOrIgnore(progress)
                importDownloadDirname(directories)
                importHistoryInfo(history)
                val current = db.quickSearchDao().list()
                val searches = quickSearchList.filter { imported -> current.none { it.name == imported.name } }
                searches.forEachIndexed { index, search ->
                    search.id = null
                    search.position = current.size + index
                }
                importQuickSearch(searches)
                importLocalFavorites(favorites)
                filters.forEach { addFilter(it) }
            }
        }
        historyRows.size - history.size
    }
}
