package com.ehviewer.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.TypeConverters
import androidx.room.Upsert
import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.HistoryInfo
import com.ehviewer.core.database.util.SimpleTagsConverter
import kotlinx.coroutines.flow.Flow

@TypeConverters(SimpleTagsConverter::class)
data class FileHistoryRow(
    val gid: Long,
    val time: Long,
    val hidden: Boolean,
    val token: String,
    val uploader: String?,
    val title: String?,
    val simpleTags: List<String>?,
)

data class HistorySourceRow(val gid: Long, val token: String, val uploader: String?, val thumbKey: String?)

data class TaggedHistoryRow(@Embedded val gallery: GalleryEntity, val hidden: Boolean)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM HISTORY WHERE GID IN (:ids) ORDER BY TIME DESC LIMIT 1")
    suspend fun lastOpened(ids: List<Long>): HistoryInfo?

    @Query("SELECT HISTORY.* FROM HISTORY JOIN GALLERIES USING(GID) ORDER BY TIME")
    suspend fun list(): List<HistoryInfo>

    /** History rows (gid + time) for recency sorts (e.g. Library list). */
    @Query("SELECT * FROM HISTORY")
    fun listFlow(): Flow<List<HistoryInfo>>

    /** GIDs of history rows tagged as hidden items. */
    @Query("SELECT GID FROM HISTORY WHERE HIDDEN = 1")
    fun hiddenGidsFlow(): Flow<List<Long>>

    /** History rows tagged as hidden items (cleared when switching hidden-file history to Show). */
    @Query("SELECT GALLERIES.* FROM HISTORY JOIN GALLERIES USING(GID) WHERE HISTORY.HIDDEN = 1")
    suspend fun listHidden(): List<GalleryEntity>

    @Query("SELECT GALLERIES.* FROM HISTORY JOIN GALLERIES USING(GID) ORDER BY TIME DESC")
    fun joinListLazy(): PagingSource<Int, GalleryEntity>

    @Query(
        """SELECT h.GID AS gid, h.TIME AS time, h.HIDDEN AS hidden, g.TOKEN AS token, g.UPLOADER AS uploader,
                  g.TITLE AS title, g.SIMPLE_TAGS AS simpleTags
           FROM HISTORY h JOIN GALLERIES g ON h.GID = g.GID
           WHERE g.CATEGORY = :category AND g.TOKEN IN (:tokens)
             AND (:includeHidden OR h.HIDDEN = 0)
             AND (h.TIME < :beforeTime OR (h.TIME = :beforeTime AND h.GID < :beforeGid))
           ORDER BY h.TIME DESC, h.GID DESC LIMIT :pageSize""",
    )
    fun filePage(
        category: Int,
        tokens: List<String>,
        beforeTime: Long,
        beforeGid: Long,
        pageSize: Int,
        includeHidden: Boolean,
    ): Flow<List<FileHistoryRow>>

    @Query(
        """SELECT h.GID AS gid, h.TIME AS time, h.HIDDEN AS hidden, g.TOKEN AS token, g.UPLOADER AS uploader,
                  g.TITLE AS title, g.SIMPLE_TAGS AS simpleTags
           FROM HISTORY h JOIN GALLERIES g ON h.GID = g.GID
           WHERE g.CATEGORY = :category AND g.TOKEN = :token
             AND substr(CAST(g.UPLOADER AS BLOB), 1, length(:sourcePrefix)) = :sourcePrefix
             AND (:includeHidden OR h.HIDDEN = 0)
           ORDER BY h.TIME DESC, h.GID DESC LIMIT :pageSize""",
    )
    fun sourceVideoHistory(category: Int, token: String, sourcePrefix: ByteArray, pageSize: Int, includeHidden: Boolean): Flow<List<FileHistoryRow>>

    @Query(
        """SELECT g.*, h.HIDDEN AS hidden FROM HISTORY h JOIN GALLERIES g ON h.GID = g.GID
           WHERE g.CATEGORY = :category AND g.TOKEN IN (:tokens)
           ORDER BY h.TIME DESC, h.GID DESC LIMIT :limit OFFSET :offset""",
    )
    suspend fun taggedFiles(category: Int, tokens: List<String>, limit: Int, offset: Int): List<TaggedHistoryRow>

    @Query("SELECT EXISTS(SELECT 1 FROM HISTORY WHERE GID = :gid AND HIDDEN = 1)")
    suspend fun isHidden(gid: Long): Boolean

    @Query(
        """SELECT g.* FROM HISTORY h JOIN GALLERIES g USING(GID)
           WHERE g.TOKEN IN (:folders) ORDER BY h.TIME DESC, h.GID DESC LIMIT 500""",
    )
    fun folderPins(folders: List<String>): Flow<List<GalleryEntity>>

    @Query(
        """SELECT g.* FROM HISTORY h JOIN GALLERIES g USING(GID)
           WHERE g.TOKEN NOT IN (:folders) ORDER BY h.TIME DESC, h.GID DESC LIMIT :limit OFFSET :offset""",
    )
    suspend fun historyFiles(folders: List<String>, limit: Int, offset: Int): List<GalleryEntity>

    @Query(
        """SELECT g.* FROM HISTORY h JOIN GALLERIES g USING(GID)
           ORDER BY h.TIME DESC, h.GID DESC LIMIT :limit OFFSET :offset""",
    )
    suspend fun joinedPage(limit: Int, offset: Int): List<GalleryEntity>

    @Query(
        """SELECT g.GID AS gid, g.TOKEN AS token, g.UPLOADER AS uploader, g.THUMB AS thumbKey
           FROM HISTORY h JOIN GALLERIES g USING(GID)
           WHERE g.TOKEN IN (:tokens)
             AND (substr(CAST(g.UPLOADER AS BLOB), 1, length(:sourcePrefix)) = :sourcePrefix
               OR (g.TOKEN = :folderToken AND substr(g.THUMB, 1, length(:thumbPrefix)) = :thumbPrefix))""",
    )
    suspend fun sourceRows(tokens: List<String>, sourcePrefix: ByteArray, folderToken: String, thumbPrefix: String): List<HistorySourceRow>

    @Query(
        """SELECT GALLERIES.* FROM HISTORY JOIN GALLERIES USING(GID)
        JOIN GALLERIES_FTS ON GALLERIES.rowid = docid WHERE GALLERIES_FTS MATCH :title ORDER BY TIME DESC""",
    )
    fun joinListLazy(title: String): PagingSource<Int, GalleryEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(historyInfoList: List<HistoryInfo>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOrIgnore(historyInfo: HistoryInfo)

    /**
     * Bump recency and hidden flag for an existing history row.
     * @return number of rows updated (0 = no history row for [gid]).
     */
    @Query("UPDATE HISTORY SET TIME = :time, HIDDEN = :hidden WHERE GID = :gid")
    suspend fun bumpTime(gid: Long, time: Long, hidden: Boolean = false): Int

    @Upsert
    suspend fun upsert(historyInfo: HistoryInfo)

    @Query("DELETE FROM HISTORY WHERE GID = :gid")
    suspend fun deleteByKey(gid: Long)

    @Query("DELETE FROM HISTORY")
    suspend fun deleteAll()
}
