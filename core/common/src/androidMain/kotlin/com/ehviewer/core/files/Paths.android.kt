package com.ehviewer.core.files

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.LruCache
import androidx.core.net.toUri
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import okio.FileNotFoundException
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

fun Path.openFileDescriptor(mode: String) = PlatformSystemFileSystem.openFileDescriptor(this, mode)

actual inline fun <T> Path.read(f: Source.() -> T) = PlatformSystemFileSystem.rawSource(this).buffered().use(f)

actual inline fun <T> Path.write(f: Sink.() -> T) = PlatformSystemFileSystem.rawSink(this).buffered().use(f)

fun Path.toUri(): Uri {
    val str = toString()
    if (str.startsWith('/')) {
        return toFile().toUri()
    }

    // Virtual MediaStore file → real content:// for Coil / openers.
    // May hit ContentResolver; prefer calling from a background thread (e.g. Coil fetcher).
    if (str.startsWith("mediastore:")) {
        return resolveMediaStorePathToContentUri(str)
            ?: str.replaceFirst("mediastore:", "content://mediastore").toUri()
    }

    val parts = str.split('/', limit = 7)
    if (parts.size != 7 || parts[2] != "tree" || parts[4] != "document") {
        return str.replaceFirst("content:/", "content://").toUri()
    }

    val base = parts.take(6).joinToString("/").replaceFirst("content:/", "content://").toUri()
    val relative = parts[6]
    if (base.authority == EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
        val id = DocumentsContract.getDocumentId(base)
        val prefix = if (id.endsWith(':')) id else "$id/"
        return DocumentsContract.buildDocumentUriUsingTree(base, prefix + relative)
    }

    // Other providers own the document IDs. A child name cannot be appended to its parent's ID.
    safChildUris.get(str)?.let { return it }
    var parent = parts.take(6).joinToString("/").toPath()
    var uri = base
    for (name in relative.split('/')) {
        val child = parent / name
        uri = safChildUris.get(child.toString()) ?: run {
            val children = uri.safChildrenUri()
            val id = appCtx.contentResolver.query(
                children,
                arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Document.COLUMN_DOCUMENT_ID).takeIf { it >= 0 } ?: 0
                val nameIdx = cursor.getColumnIndex(Document.COLUMN_DISPLAY_NAME).takeIf { it >= 0 } ?: 1
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameIdx) == name) return@use cursor.getString(idIdx)
                }
                null
            } ?: throw FileNotFoundException("Document not found: $child")
            DocumentsContract.buildDocumentUriUsingTree(uri, id).also { safChildUris.put(child.toString(), it) }
        }
        parent = child
    }
    return uri
}

const val EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

fun Path.isExternalStorageDocumentPath(): Boolean = toString().startsWith("content:/$EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY/")

private val safChildUris = LruCache<String, Uri>(8192)

fun Uri.safChildrenUri(): Uri {
    val id = DocumentsContract.getDocumentId(this)
    val childrenId = if (authority == "com.wa2c.android.cifsdocumentsprovider.documents" && !id.endsWith('/')) "$id/" else id
    return DocumentsContract.buildChildDocumentsUriUsingTree(this, childrenId)
}

/** Keep the browse path name-based and remember the provider's real ID for opening it. */
fun Path.safChildPath(parentUri: Uri, name: String, id: String): Path {
    val child = this / name
    if (parentUri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY) {
        safChildUris.put(child.toString(), DocumentsContract.buildDocumentUriUsingTree(parentUri, id))
    }
    return child
}

/** Avoid re-querying MediaStore for the same virtual path (covers on tab switch / scroll). */
private val mediaStoreContentUriCache = java.util.concurrent.ConcurrentHashMap<String, Uri>()

/** Shared by file openers, readers and thumbnail loaders, including removable volumes. */
fun resolveMediaStorePathToContentUri(pathStr: String): Uri? {
    mediaStoreContentUriCache[pathStr]?.let { return it }
    val projection = arrayOf(MediaStore.MediaColumns._ID)
    val resolved = MediaStorePathQuery.resolveFile(pathStr) { volume, selection, args ->
        val collections = if (MediaStorePathQuery.isAudioPath(pathStr)) {
            listOf(MediaStore.Audio.Media.getContentUri(volume))
        } else {
            listOf(
                MediaStore.Images.Media.getContentUri(volume),
                MediaStore.Video.Media.getContentUri(volume),
                MediaStore.Files.getContentUri(volume),
            )
        }
        for (collection in collections) {
            val uri = runCatching {
                appCtx.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
                    if (c.moveToFirst()) {
                        collection.buildUpon().appendPath(c.getLong(0).toString()).build()
                    } else {
                        null
                    }
                }
            }.getOrNull()
            if (uri != null) return@resolveFile uri
        }
        null
    }
    if (resolved != null) {
        // Bound growth: drop oldest-ish entries if huge (simple size cap).
        if (mediaStoreContentUriCache.size > 4000) {
            mediaStoreContentUriCache.clear()
        }
        mediaStoreContentUriCache[pathStr] = resolved
    }
    return resolved
}

fun Uri.toOkioPath() = if (scheme == ContentResolver.SCHEME_FILE) {
    requireNotNull(path) { "Invalid URI: $this" }
} else {
    toString()
}.toPath()
