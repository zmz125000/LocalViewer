package com.ehviewer.core.database.model

import androidx.room.Entity
import androidx.room.ForeignKey

/** One physical audio file or playlist. Embedded tracks are stored in cueEntries. */
@Entity(
    tableName = "LIBRARY_TRACKS",
    primaryKeys = ["rootId", "path"],
    foreignKeys = [
        ForeignKey(
            entity = LibraryRootEntity::class,
            parentColumns = ["ID"],
            childColumns = ["rootId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LibraryTrackEntity(
    val rootId: Long,
    val path: String,
    val directory: String,
    val name: String,
    val size: Long,
    val modified: Long,
    val cover: String?,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val trackNumber: Int?,
    val disc: Int?,
    val year: String?,
    val rate: Int?,
    val durationMs: Long?,
    val artwork: String?,
    val reusedArt: Boolean,
    val cueEntries: String?,
    val catalogKey: String,
)
