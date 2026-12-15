package com.ehviewer.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.ehviewer.core.database.model.LibraryTrackEntity

@Dao
interface LibraryTrackDao {
    @Query("SELECT * FROM LIBRARY_TRACKS ORDER BY rowid")
    suspend fun list(): List<LibraryTrackEntity>

    @Query("DELETE FROM LIBRARY_TRACKS")
    suspend fun clear()

    @Insert
    suspend fun insert(rows: List<LibraryTrackEntity>)

    @Transaction
    suspend fun replace(rows: List<LibraryTrackEntity>) {
        clear()
        insert(rows)
    }
}
