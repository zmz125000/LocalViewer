package com.hippo.ehviewer.backup

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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
    fun remapSettings(values: Preferences): Preferences {
        val restored = values.toMutablePreferences()
        for (name in FOLDER_PREFERENCES) {
            val key = stringSetPreferencesKey(name)
            val entries = restored[key] ?: continue
            val mapped = entries.mapNotNullTo(linkedSetOf()) { entry ->
                if (name == "favorite_browse_thumbs") {
                    val folder = remapSourceKey(entry.substringBefore('\u0001'))
                    val thumb = rewriteThumbSource(entry.substringAfter('\u0001', ""))
                    if (folder != null && !thumb.isNullOrEmpty()) "$folder\u0001$thumb" else null
                } else {
                    remapSourceKey(entry)
                }
            }
            if (mapped.isEmpty()) restored.remove(key) else restored[key] = mapped
        }

        val paths = stringPreferencesKey("saved_explorer_paths")
        restored[paths]?.let { entries ->
            val mapped = entries.lineSequence().filter(String::isNotBlank).mapNotNull(::remapSourceKey).distinct().toList()
            if (mapped.isEmpty()) restored.remove(paths) else restored[paths] = mapped.joinToString("\n")
        }
        val sorts = stringSetPreferencesKey("server_library_sorts")
        restored[sorts]?.let { entries ->
            val mapped = entries.mapNotNullTo(linkedSetOf()) { entry ->
                val oldId = entry.substringBefore('/').toLongOrNull() ?: return@mapNotNullTo null
                val id = dav[oldId] ?: return@mapNotNullTo null
                "$id/${entry.substringAfter('/')}"
            }
            if (mapped.isEmpty()) restored.remove(sorts) else restored[sorts] = mapped
        }
        return restored
    }

    private fun remapSourceKey(entry: String): String? {
        val prefix = entry.substringBefore(':')
        val ids = when (prefix) {
            "local", "lf" -> local
            "smb", "sf" -> smb
            "webdav", "wf" -> dav
            else -> return entry
        }
        return replaceSourceId(entry, ids)
    }

    private fun rewriteThumbSource(entry: String): String? {
        val prefix = entry.substringBefore(':')
        if (prefix !in REMOTE_THUMBS) return entry
        return replaceSourceId(entry, if (prefix in SMB_THUMBS) smb else dav)
    }

    private fun replaceSourceId(entry: String, ids: Map<Long, Long>): String? {
        val tail = entry.substringAfter(':')
        val oldId = tail.substringBefore(':').toLongOrNull() ?: return null
        val id = ids[oldId] ?: return null
        val suffix = tail.substringAfter(':', "")
        return entry.substringBefore(':') + ":" + id + if (':' in tail) ":$suffix" else ""
    }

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
        thumbKey = thumbKey?.let(::rewriteThumbSource)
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
        val SMB_THUMBS = setOf("smb-thumb", "smb-arch", "smb-zip", "vid-smb")
        val REMOTE_THUMBS = SMB_THUMBS + setOf("dav-thumb", "dav-arch", "dav-zip", "vid-dav")
        val FOLDER_PREFERENCES = setOf(
            "favorite_browse_sources", "favorite_browse_thumbs", "browse_manual_hidden_items", "history_hide_folders",
            "persist_browse_modes", "persist_browse_sorts", "persist_browse_layouts", "persist_hidden_files",
            "persist_virtual_galleries", "persist_square_grid",
        )
    }
}
