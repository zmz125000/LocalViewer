package com.ehviewer.core.database.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "WEBDAV_SOURCES", indices = [Index(value = ["ALIST_STORAGE_ID"], unique = true)])
data class WebDavSourceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "ID")
    val id: Long = 0,

    @ColumnInfo(name = "DISPLAY_NAME")
    val displayName: String,

    /**
     * Base WebDAV URL ending with `/`, e.g.
     * `https://cloud.example/remote.php/dav/files/user/`.
     */
    @ColumnInfo(name = "BASE_URL")
    val baseUrl: String,

    /**
     * Optional EasyTier virtual IP/hostname swapped into [baseUrl] only while EasyTier
     * is connected. Empty = always use [baseUrl] host. Cache keys stay on [baseUrl].
     */
    @ColumnInfo(name = "EASYTIER_HOST", defaultValue = "")
    val easytierHost: String = "",

    /** Optional subpath under [baseUrl], no leading slash. */
    @ColumnInfo(name = "PATH_PREFIX")
    val pathPrefix: String = "",

    @ColumnInfo(name = "USERNAME")
    val username: String = "",

    @ColumnInfo(name = "ADDED_AT")
    val addedAt: Long,

    @ColumnInfo(name = "LAST_OK_AT")
    val lastOkAt: Long? = null,

    @ColumnInfo(name = "LAST_ERROR")
    val lastError: String? = null,

    @ColumnInfo(name = "ALIST_STORAGE_ID")
    val alistStorageId: Long? = null,

    @ColumnInfo(name = "ALIST_DISABLED", defaultValue = "0")
    val alistDisabled: Boolean = false,
    @ColumnInfo(name = "ALTERNATE_SERVER_URL", defaultValue = "")
    val alternateServerUrl: String = "",

    @ColumnInfo(name = "MEDIA_SERVER_ID", defaultValue = "")
    val mediaServerId: String = "",
)
