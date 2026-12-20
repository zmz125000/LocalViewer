package com.hippo.ehviewer.backup

import com.ehviewer.core.database.model.GalleryEntity
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.hippo.ehviewer.library.HISTORY_FILE_CATEGORY_MUSIC
import com.hippo.ehviewer.library.LOCAL_BROWSE_TOKEN
import com.hippo.ehviewer.library.LOCAL_FOLDER_TOKEN
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.LocalHistoryTarget
import com.hippo.ehviewer.library.SMB_FOLDER_TOKEN
import com.hippo.ehviewer.library.WEBDAV_FOLDER_TOKEN
import com.hippo.ehviewer.library.stableGalleryId
import java.util.Base64

internal const val RESTORED_MUSIC_ALBUM = "restored-music-album"
private const val MUSIC_ALBUM_KEY_PREFIX = "music-album-key:"
private const val LIBRARY_LOCATION = "backup-library:"

internal fun musicAlbumKeyTag(key: String): String = MUSIC_ALBUM_KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(key.encodeToByteArray())

internal fun GalleryEntity.saveBackupLocation(local: LocalGalleryEntity) {
    uploader = "$LIBRARY_LOCATION${local.rootId}\u0000${local.kind}\u0000${local.relativePath}"
}

internal class HistorySourceMap(
    private val local: Map<Long, Long>,
    private val smb: Map<Long, Long>,
    private val dav: Map<Long, Long>,
) {
    fun remap(row: GalleryEntity): Boolean {
        val location = row.uploader
        if (location?.startsWith(LIBRARY_LOCATION) == true) {
            val parts = location.removePrefix(LIBRARY_LOCATION).split('\u0000', limit = 3)
            val root = local[parts.getOrNull(0)?.toLongOrNull()] ?: return false
            val path = parts.getOrNull(2) ?: return false
            val suffix = when (parts[1]) {
                "0", "1" -> path
                "2" -> "v:$path"
                "3" -> "vf:$path"
                "4" -> "if:$path"
                else -> return false
            }
            row.gid = stableGalleryId(root, suffix)
            row.uploader = null
            return true
        }
        return when (val target = LocalHistory.parse(row)) {
            is LocalHistoryTarget.LocalBrowseFolder -> row.move(local[target.rootId], target.relativePath, "browse:", LOCAL_BROWSE_TOKEN)
            is LocalHistoryTarget.LocalFolderGallery -> row.move(local[target.rootId], target.relativePath, "", LOCAL_FOLDER_TOKEN)
            is LocalHistoryTarget.SmbBrowseFolder -> row.move(smb[target.sourceId], target.relativePath, "smb-browse:")
            is LocalHistoryTarget.SmbFolderGallery -> row.move(smb[target.sourceId], target.remoteDir, "smb:", SMB_FOLDER_TOKEN)
            is LocalHistoryTarget.SmbStreamArchive -> row.move(smb[target.sourceId], target.remotePath, "smba:")
            is LocalHistoryTarget.SmbFile -> row.move(smb[target.sourceId], target.remotePath, "smbf:")
            is LocalHistoryTarget.WebDavBrowseFolder -> row.move(dav[target.sourceId], target.relativePath, "webdav-browse:")
            is LocalHistoryTarget.WebDavFolderGallery -> row.move(dav[target.sourceId], target.remoteDir, "webdav:", WEBDAV_FOLDER_TOKEN)
            is LocalHistoryTarget.WebDavStreamArchive -> row.move(dav[target.sourceId], target.remotePath, "dava:")
            is LocalHistoryTarget.WebDavFile -> row.move(dav[target.sourceId], target.remotePath, "davf:")
            // Legacy scanned galleries do not contain a source ID or a relative path.
            is LocalHistoryTarget.LibraryGallery -> false
            else -> row.token !in SOURCE_TOKENS
        }
    }

    private fun GalleryEntity.move(id: Long?, path: String, prefix: String, newToken: String = token): Boolean {
        if (id == null) return false
        token = newToken
        uploader = "$id\u0000$path"
        thumbKey = thumbKey?.let { key ->
            val thumbPrefix = key.substringBefore(':')
            val tail = key.substringAfter(':')
            if (thumbPrefix in REMOTE_THUMBS) "$thumbPrefix:$id:${tail.substringAfter(':')}" else key
        }
        gid = when {
            category == HISTORY_FILE_CATEGORY_MUSIC -> {
                val albumKey = simpleTags.orEmpty().firstOrNull { it.startsWith(MUSIC_ALBUM_KEY_PREFIX) }
                    ?.removePrefix(MUSIC_ALBUM_KEY_PREFIX)
                    ?.let { runCatching { Base64.getUrlDecoder().decode(it).decodeToString() }.getOrNull() }
                if (albumKey != null) {
                    val target = LocalHistory.parse(this)
                    LocalHistory.musicAlbumInfo(target, title.orEmpty(), albumKey).gid
                } else {
                    simpleTags = (simpleTags.orEmpty() + RESTORED_MUSIC_ALBUM).distinct()
                    stableGalleryId(id, "restored:$token:$gid")
                }
            }
            newToken == LOCAL_FOLDER_TOKEN -> LocalHistory.folderGalleryGid(id, path)
            else -> stableGalleryId(id, "$prefix$path")
        }
        return true
    }

    private companion object {
        val SOURCE_TOKENS = setOf(
            "local", "local_browse", "local_folder",
            "smb_browse", "smb_folder", "smb_archive", "smb_file",
            "webdav_browse", "webdav_folder", "webdav_archive", "webdav_file",
        )
        val REMOTE_THUMBS = setOf("smb-thumb", "dav-thumb", "smb-arch", "dav-arch", "smb-zip", "dav-zip", "vid-smb", "vid-dav")
    }
}
