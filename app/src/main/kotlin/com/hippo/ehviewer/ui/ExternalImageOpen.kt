package com.hippo.ehviewer.ui

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import com.ehviewer.core.files.isDirectory
import com.ehviewer.core.files.isFile
import com.ehviewer.core.files.list
import com.ehviewer.core.files.toOkioPath
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.MEDIASTORE_PATH_ROOT
import com.hippo.ehviewer.library.MediaPermissions
import com.hippo.ehviewer.library.MediaStoreFs
import com.hippo.ehviewer.library.isImageFileName
import com.hippo.ehviewer.library.mediaStoreDirPath
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.util.ExternalStorageRoots
import com.hippo.ehviewer.util.displayName
import com.hippo.ehviewer.util.displayPath
import java.io.File

private const val MAX_NAV_ARG_IMAGE_NAMES = 500
private const val MIME_JXR = "application/vnd.ms-photo"

sealed interface ExternalImageTarget {
    data class FolderGallery(
        val dirPath: String,
        val startPage: Int,
        val imageNames: List<String> = emptyList(),
    ) : ExternalImageTarget

    data class LargeImageList(
        val paths: List<String>,
        val startPage: Int,
        val title: String,
    ) : ExternalImageTarget

    data class SingleImage(
        val path: String,
        val title: String,
    ) : ExternalImageTarget
}

internal fun isExternalImageIntent(
    displayName: String,
    lastPathSegment: String?,
    mime: String?,
): Boolean {
    if (mime != null) {
        if (mime.startsWith("image/", ignoreCase = true)) return true
        if (mime.equals(MIME_JXR, ignoreCase = true)) return true
    }
    if (isImageFileName(displayName)) return true
    if (lastPathSegment != null && isImageFileName(lastPathSegment.substringAfterLast('/'))) return true
    return false
}

/**
 * Best-effort extraction of an external storage filesystem path embedded inside a
 * third-party FileProvider URI path (e.g. `/root/storage/emulated/0/...` or
 * `/external_files/Pictures/...`). Caller MUST verify the file exists and matches.
 */
internal fun extractFsPathFromContentPath(
    uriPath: String?,
    primaryRoot: String = Environment.getExternalStorageDirectory().path,
): String? {
    if (uriPath.isNullOrBlank()) return null
    val storageIdx = uriPath.indexOf("/storage/")
    if (storageIdx >= 0) {
        return uriPath.substring(storageIdx)
    }
    for (prefix in listOf("/external_files/", "/external/", "/primary/")) {
        val idx = uriPath.indexOf(prefix)
        if (idx >= 0) {
            val rel = uriPath.substring(idx + prefix.length).trimStart('/')
            if (rel.isNotEmpty()) {
                return "${primaryRoot.trimEnd('/')}/$rel"
            }
        }
    }
    return null
}

private data class MediaStoreLocation(
    val relativeDir: String,
    val fileName: String,
    val volumeName: String?,
    val dataPath: String?,
)

private fun queryMediaStoreLocation(context: Context, uri: Uri): MediaStoreLocation? = runCatching {
    val (queryUri, selection, selectionArgs) = when (uri.authority) {
        "media" -> Triple(uri, null, null)
        "com.android.providers.media.documents" -> {
            val docId = DocumentsContract.getDocumentId(uri)
            val parts = docId.split(":", limit = 2)
            val id = parts.getOrNull(1)?.toLongOrNull() ?: return null
            Triple(
                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                null,
                null,
            )
        }
        else -> return null
    }
    val projection = arrayOf(
        MediaStore.MediaColumns.RELATIVE_PATH,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.VOLUME_NAME,
        MediaStore.MediaColumns.DATA,
    )
    context.contentResolver.query(queryUri, projection, selection, selectionArgs, null)?.use { c ->
        if (!c.moveToFirst()) return null
        val relPath = c.getString(0)?.replace('\\', '/')?.trim('/') ?: ""
        val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: return null
        val volume = c.getString(2)?.takeIf { it.isNotBlank() }
        val data = c.getString(3)?.takeIf { it.startsWith('/') }
        MediaStoreLocation(
            relativeDir = relPath,
            fileName = name,
            volumeName = volume,
            dataPath = data,
        )
    }
}.getOrNull()

private fun extractCandidateFsPath(
    uri: Uri,
    displayName: String,
    mediaStoreLoc: MediaStoreLocation?,
): String? {
    if (uri.scheme == ContentResolver.SCHEME_FILE) {
        return uri.path
    }
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    if (uri.authority == "com.android.externalstorage.documents") {
        val shown = runCatching { uri.displayPath }.getOrNull()
        if (!shown.isNullOrBlank() && shown.startsWith('/')) return shown
    }
    if (!mediaStoreLoc?.dataPath.isNullOrBlank()) {
        return mediaStoreLoc.dataPath
    }
    val derived = extractFsPathFromContentPath(uri.path) ?: return null
    val file = File(derived)
    // Only trust a FileProvider path heuristic if the filename matches the URI's display name.
    if (displayName.isNotBlank() && !file.name.equals(displayName, ignoreCase = true)) {
        return null
    }
    return derived
}

/**
 * Checks whether an externally opened image URI can be opened as a folder gallery
 * (preserving the tapped image as the starting page) via:
 * 1. Direct readable filesystem directory (`file://` or accessible storage path)
 * 2. Matching persisted SAF library/folder root (supports JXR/RAW formats not indexed by MediaStore)
 * 3. MediaStore folder listing (when media access permission is granted)
 *
 * Falls back to [ExternalImageTarget.SingleImage] when the parent folder is inaccessible
 * or contains only the single opened image.
 */
suspend fun resolveExternalImageTarget(
    context: Context,
    uri: Uri,
    displayName: String,
): ExternalImageTarget {
    val fallback = ExternalImageTarget.SingleImage(
        path = uri.toOkioPath().toString(),
        title = displayName,
    )
    val mediaStoreLoc = queryMediaStoreLocation(context, uri)
    val candidateFsPath = extractCandidateFsPath(uri, displayName, mediaStoreLoc)
    val fileName = mediaStoreLoc?.fileName
        ?: candidateFsPath?.let { File(it).name }
        ?: displayName

    // 1. Direct readable filesystem directory.
    if (candidateFsPath != null) {
        val file = File(candidateFsPath)
        val parent = file.parentFile
        if (file.isFile && file.canRead() && parent != null && parent.isDirectory && parent.canRead()) {
            val names = parent.listFiles()
                ?.mapNotNull { child -> child.name.takeIf { child.isFile && isImageFileName(it) } }
                ?.sortedWith { a, b -> naturalCompare(a, b) }
                .orEmpty()
            val index = names.indexOfFirst { it.equals(file.name, ignoreCase = true) }
            if (index >= 0 && names.size >= 2 && names.any { !it.equals(file.name, ignoreCase = true) && File(parent, it).canRead() }) {
                return ExternalImageTarget.FolderGallery(
                    dirPath = parent.absolutePath,
                    startPage = index,
                )
            }
        }
    }

    // 2. Persisted SAF root covering the parent folder (handles JXR/JXL/RAW even without MediaStore).
    if (candidateFsPath != null) {
        val parentFsPath = File(candidateFsPath).parent?.trimEnd('/')
        if (!parentFsPath.isNullOrBlank()) {
            val matched = runCatching {
                LocalLibrary.listRoots().mapNotNull { root ->
                    if (root.treeUri.startsWith(MEDIASTORE_PATH_ROOT)) return@mapNotNull null
                    val rootFs = root.treeUri.toUri().displayPath?.trimEnd('/') ?: return@mapNotNull null
                    if (!rootFs.startsWith('/')) return@mapNotNull null
                    if (parentFsPath != rootFs && !parentFsPath.startsWith("$rootFs/")) return@mapNotNull null
                    val rel = parentFsPath.removePrefix(rootFs).trim('/')
                    Triple(root, rootFs.length, rel)
                }.maxByOrNull { it.second }
            }.getOrNull()
            if (matched != null) {
                val (root, _, relDir) = matched
                val safTarget = runCatching {
                    val treeUri = root.treeUri.toUri()
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        DocumentsContract.getTreeDocumentId(treeUri),
                    )
                    var dirPath = docUri.toOkioPath()
                    if (relDir.isNotEmpty()) {
                        for (segment in relDir.split('/')) {
                            if (segment.isNotEmpty()) dirPath = dirPath / segment
                        }
                    }
                    if (!dirPath.isDirectory) return@runCatching null
                    val children = dirPath.list()
                        .filter { it.isFile && isImageFileName(it.name) }
                        .sortedWith { a, b -> naturalCompare(a.name, b.name) }
                    val index = children.indexOfFirst { it.name.equals(fileName, ignoreCase = true) }
                    if (index < 0 || children.size < 2) return@runCatching null
                    if (children.size <= MAX_NAV_ARG_IMAGE_NAMES) {
                        ExternalImageTarget.FolderGallery(
                            dirPath = dirPath.toString(),
                            startPage = index,
                            imageNames = children.map { it.name },
                        )
                    } else {
                        ExternalImageTarget.LargeImageList(
                            paths = children.map { it.toString() },
                            startPage = index,
                            title = dirPath.displayName,
                        )
                    }
                }.getOrNull()
                if (safTarget != null) return safTarget
            }
        }
    }

    // 3. MediaStore folder listing (when media access permission is granted).
    if (MediaPermissions.hasMediaAccess()) {
        val (relDir, msVolume) = when {
            mediaStoreLoc != null -> mediaStoreLoc.relativeDir to mediaStoreLoc.volumeName
            candidateFsPath != null -> {
                val primary = ExternalStorageRoots.resolve("primary", "").trimEnd('/')
                val parentFs = File(candidateFsPath).parent?.trimEnd('/')
                if (parentFs != null && (parentFs == primary || parentFs.startsWith("$primary/"))) {
                    parentFs.removePrefix(primary).trim('/') to null
                } else {
                    null to null
                }
            }
            else -> null to null
        }
        if (relDir != null) {
            val msRelative = if (msVolume != null && msVolume != MediaStore.VOLUME_EXTERNAL_PRIMARY) {
                if (relDir.isEmpty()) "@volume-$msVolume" else "@volume-$msVolume/$relDir"
            } else {
                relDir
            }
            val msDir = mediaStoreDirPath(msRelative)
            val names = MediaStoreFs.imageFileNames(msDir).orEmpty()
            val index = names.indexOfFirst { it.equals(fileName, ignoreCase = true) }
            if (index >= 0 && names.size >= 2) {
                return ExternalImageTarget.FolderGallery(
                    dirPath = msDir.toString(),
                    startPage = index,
                )
            }
        }
    }

    return fallback
}
