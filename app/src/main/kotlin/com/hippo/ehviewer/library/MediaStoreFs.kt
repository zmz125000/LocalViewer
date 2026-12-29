package com.hippo.ehviewer.library

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.ehviewer.core.files.EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY
import com.ehviewer.core.files.isExternalStorageDocumentPath
import com.ehviewer.core.files.mediaStoreParentRelativeDir
import com.ehviewer.core.files.resolveMediaStorePathToContentUri
import com.ehviewer.core.files.toUri
import java.io.IOException
import okio.Path
import okio.Path.Companion.toPath
import splitties.init.appCtx

/**
 * Synthetic root for device images + videos via [READ_MEDIA_IMAGES] /
 * [READ_MEDIA_VIDEO]. Stored as [LibraryRootEntity.treeUri]; not a SAF tree.
 *
 * Subfolder roots: `mediastore://external/Pictures/Comics`
 */
const val MEDIASTORE_ROOT_URI = "mediastore://external"
const val DEVICE_MUSIC_URI = "mediastore://audio"
const val DEVICE_MUSIC_PATH = MediaStorePathQuery.AUDIO_ROOT

/** Okio path root for MediaStore-backed virtual folders. */
const val MEDIASTORE_PATH_ROOT = "mediastore:/"

fun isMediaStoreRootUri(treeUri: String): Boolean = treeUri == MEDIASTORE_ROOT_URI ||
    treeUri.startsWith("mediastore://") ||
    treeUri.startsWith("mediastore:/")

fun Path.isMediaStorePath(): Boolean = toString().startsWith("mediastore:")

/**
 * Build a stored tree identity for a MediaStore-relative folder.
 * Empty [relativeDir] → whole device media root.
 */
fun mediaStoreTreeUriFromRelative(relativeDir: String): String {
    val rel = relativeDir.replace('\\', '/').trim('/')
    return if (rel.isEmpty()) MEDIASTORE_ROOT_URI else "$MEDIASTORE_ROOT_URI/$rel"
}

/** Okio path for a stored MediaStore treeUri (root or subfolder). */
fun mediaStoreTreeUriToPath(treeUri: String): Path {
    if (treeUri == DEVICE_MUSIC_URI) return DEVICE_MUSIC_PATH.toPath()
    val rel = when {
        treeUri == MEDIASTORE_ROOT_URI || treeUri == "mediastore://" || treeUri == "mediastore:/" ->
            ""
        treeUri.startsWith("$MEDIASTORE_ROOT_URI/") ->
            treeUri.removePrefix("$MEDIASTORE_ROOT_URI/").trim('/')
        treeUri.startsWith("mediastore://") ->
            treeUri.removePrefix("mediastore://").removePrefix("external/").trim('/')
        treeUri.startsWith("mediastore:/") ->
            treeUri.removePrefix("mediastore:/").trim('/')
        else -> ""
    }
    return mediaStoreDirPath(rel)
}

/**
 * Map a SAF tree URI to a MediaStore tree identity when possible.
 * ExternalStorageProvider document ids look like `primary:Pictures/Comics`.
 */
fun tryMediaStoreTreeUriFromSaf(treeUri: Uri): String? {
    if (treeUri.authority != EXTERNAL_STORAGE_DOCUMENTS_AUTHORITY || !MediaPermissions.hasMediaAccess()) return null
    val docId = runCatching {
        DocumentsContract.getTreeDocumentId(treeUri)
    }.getOrNull() ?: return null
    val colon = docId.indexOf(':')
    if (colon <= 0) return null
    if (!isPrimaryExternalDocument(docId)) return null
    val relative = docId.substring(colon + 1).replace('\\', '/').trim('/')
    return mediaStoreTreeUriFromRelative(relative)
}

/**
 * Prefer a MediaStore virtual path when [preferMediaStore] is true, media
 * permission is granted, and the path maps to external storage.
 * Otherwise returns the original path (SAF / file access — archives visible).
 *
 * Default is MediaStore-on. Per-source browse/scan passes the root's
 * [com.ehviewer.core.database.model.LibraryRootEntity.prefersMediaStore]
 * (false for media+archive mode on Manage Sources).
 */
fun resolveBrowsePath(path: Path, preferMediaStore: Boolean = true): Path {
    if (path.isMediaStorePath()) return path
    if (!preferMediaStore) return path
    return tryConvertSafPathToMediaStore(path) ?: path
}

/**
 * Convert a SAF / DocumentsProvider [Path] to `mediastore:/…` when possible.
 * Keeps non-external or unmappable paths as-is (caller falls back to SAF).
 * Requires media permission; callers gate with [preferMediaStore] / root access mode.
 */
fun tryConvertSafPathToMediaStore(path: Path): Path? {
    if (!path.isExternalStorageDocumentPath() || !MediaPermissions.hasMediaAccess()) return null
    return runCatching {
        val uri = path.toUri()
        val docId = runCatching {
            DocumentsContract.getDocumentId(uri)
        }.getOrNull() ?: runCatching {
            DocumentsContract.getTreeDocumentId(uri)
        }.getOrNull() ?: return null
        // Only the emulated primary volume shares MediaStore RELATIVE_PATH.
        // A USB tree (`ABCD-1234:Album`) would otherwise become `mediastore:/Album`
        // and the folder walk would see internal files, not the stick's subfolders.
        if (!isPrimaryExternalDocument(docId)) return null
        val colon = docId.indexOf(':')
        val relative = docId.substring(colon + 1).replace('\\', '/').trim('/')
        mediaStoreDirPath(relative)
    }.getOrNull()
}

fun displayNameForMediaStoreTree(treeUri: String): String {
    if (treeUri == DEVICE_MUSIC_URI) return "Device music"
    val rel = mediaStoreTreeUriToPath(treeUri).mediaStoreRelativeDir()
    if (rel.isEmpty()) return "Device media"
    return rel.substringAfterLast('/').ifEmpty { rel }
}

/**
 * Relative folder under the MediaStore virtual root.
 * `mediastore:/` → `""`
 * `mediastore:/Pictures/Comics` → `"Pictures/Comics"`
 */
fun Path.mediaStoreRelativeDir(): String {
    val s = toString()
    if (!s.startsWith("mediastore:")) return ""
    return s.removePrefix("mediastore:")
        .trimStart('/')
        .trimEnd('/')
}

fun mediaStoreDirPath(relativeDir: String): Path {
    val rel = relativeDir.trim('/').trim()
    return if (rel.isEmpty()) {
        MEDIASTORE_PATH_ROOT.toPath()
    } else {
        "$MEDIASTORE_PATH_ROOT$rel".toPath()
    }
}

fun mediaStoreFilePath(relativeDir: String, fileName: String): Path {
    val dir = relativeDir.trim('/').trim()
    return if (dir.isEmpty()) {
        "$MEDIASTORE_PATH_ROOT$fileName".toPath()
    } else {
        "$MEDIASTORE_PATH_ROOT$dir/$fileName".toPath()
    }
}

object MediaPermissions {
    val required: Array<String>
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    /**
     * Any visual media access (images and/or videos, full or user-selected partial).
     * Used to keep MediaStore roots alive when permission is only partly granted.
     */
    fun hasMediaAccess(context: Context = appCtx): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (isGranted(context, Manifest.permission.READ_MEDIA_IMAGES)) return true
        if (isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    }

    /**
     * Enough access to skip the runtime permission prompt: either partial selection,
     * or both image and video grants. Users who only granted images (pre-video
     * support) are re-prompted for video.
     */
    fun hasCompleteMediaAccess(context: Context = appCtx): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        ) {
            return true
        }
        return isGranted(context, Manifest.permission.READ_MEDIA_IMAGES) &&
            isGranted(context, Manifest.permission.READ_MEDIA_VIDEO)
    }

    /** @see hasMediaAccess */
    fun hasImageAccess(context: Context = appCtx): Boolean = hasMediaAccess(context)

    fun hasImagePermission(context: Context = appCtx): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return isGranted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
            (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                )
    }

    val audioPermission: String
        get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasAudioAccess(context: Context = appCtx) = isGranted(context, audioPermission)

    fun hasVideoPermission(context: Context = appCtx): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return isGranted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return isGranted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
            (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    isGranted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                )
    }

    private fun isGranted(context: Context, permission: String): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

/**
 * List / resolve MediaStore-backed virtual paths for browse, scan, and reader.
 *
 * Path model:
 * - Directory: `mediastore:/Pictures/Comics`
 * - File: `mediastore:/Pictures/Comics/001.jpg` (DISPLAY_NAME; resolved to content:// on open)
 * - Removable volume: `mediastore:/@volume-abcd-1234/Pictures` (stable UUID, displayed as device name)
 *
 * Archives (cbz/zip) are **not** visible — MediaStore only indexes images and videos.
 */
object MediaStoreFs {
    data class Child(
        val name: String,
        val isDirectory: Boolean,
        val path: Path,
        val size: Long = 0L,
        val lastModifiedMs: Long = 0L,
        val mimeType: String? = null,
    )

    /** Device media scans stay on internal storage; an explicitly selected volume keeps its own URI. */
    private fun libraryVolume(relativeDir: String): String = MediaStoreVolumePath.volume(relativeDir) ?: MediaStore.VOLUME_EXTERNAL_PRIMARY

    fun volumeLabel(relative: String): String? {
        val id = MediaStoreVolumePath.volume(relative) ?: return null
        if (MediaStoreVolumePath.local(relative).isNotEmpty()) return null
        return UsbVolumes.mounted.value.firstOrNull { it.uuid.equals(id, ignoreCase = true) }?.label ?: id
    }

    internal fun containsCover(relativeDir: String, name: String, video: Boolean): Boolean {
        val path = mediaStoreFilePath(relativeDir, name)
        return MediaStorePathQuery.resolveFile(path.toString()) { volume, selection, args ->
            val collection = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
            val projection = arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.IS_PENDING)
            val cursor = appCtx.contentResolver.query(collection, projection, selection, args, null)
                ?: throw IOException("Could not query MediaStore cover")
            cursor.use {
                while (it.moveToNext()) {
                    if (MediaStoreLiveUpdate.isReadyMediaRow(it.getInt(1) != 0, if (it.isNull(0)) null else it.getLong(0))) {
                        return@resolveFile true
                    }
                }
                null
            }
        } == true
    }

    fun listChildren(dir: Path): List<Child> {
        if (!dir.isMediaStorePath()) return emptyList()
        if (MediaStorePathQuery.isAudioPath(dir.toString())) {
            if (!MediaPermissions.hasAudioAccess()) return emptyList()
            return listChildrenRelative(dir.toString().removePrefix(DEVICE_MUSIC_PATH).trim('/'), audio = true)
        }
        if (!MediaPermissions.hasMediaAccess()) return emptyList()
        return listChildrenRelative(dir.mediaStoreRelativeDir())
    }

    fun listImagePaths(dir: Path): List<Path> = listChildren(dir)
        .filter { !it.isDirectory && isImageFileName(it.name) }
        .map { it.path }

    /**
     * Direct image basenames from MediaStore (no SAF children query).
     * Maps a SAF tree path when possible so library/SAF-mode galleries reuse the
     * same file list the library scanner already indexed.
     */
    fun imageFileNames(dir: Path): List<String>? {
        val ms = when {
            dir.isMediaStorePath() -> dir
            else -> tryConvertSafPathToMediaStore(dir)
        } ?: return null
        val names = listChildren(ms)
            .mapNotNull { child ->
                child.name.takeIf { !child.isDirectory && isImageFileName(it) }
            }
            .sortedWith { a, b -> naturalCompare(a, b) }
        return names.takeIf { it.isNotEmpty() }
    }

    /** Direct image modified times (DATE_MODIFIED). Null when MediaStore has no images. */
    fun imageFileMtimes(dir: Path): Map<String, Long>? = mediaChildMtimes(dir) { name -> isImageFileName(name) }

    /** Direct video modified times (DATE_MODIFIED). Null when MediaStore has no videos. */
    fun videoFileMtimes(dir: Path): Map<String, Long>? = mediaChildMtimes(dir) { name ->
        isVideoFileName(name) && !isSampleVideoFileName(name)
    }

    private fun mediaChildMtimes(dir: Path, include: (String) -> Boolean): Map<String, Long>? {
        val ms = when {
            dir.isMediaStorePath() -> dir
            else -> tryConvertSafPathToMediaStore(dir)
        } ?: return null
        val map = HashMap<String, Long>()
        for (child in listChildren(ms)) {
            if (child.isDirectory || child.lastModifiedMs <= 0L || !include(child.name)) continue
            map.putIfAbsent(child.name, child.lastModifiedMs)
        }
        return map.takeIf { it.isNotEmpty() }
    }

    /**
     * Direct video basenames from MediaStore (no SAF children query).
     * Same path mapping as [imageFileNames] so library/SAF-mode video folders
     * reuse the index the scanner already built.
     */
    fun videoFileNames(dir: Path): List<String>? {
        val ms = when {
            dir.isMediaStorePath() -> dir
            else -> tryConvertSafPathToMediaStore(dir)
        } ?: return null
        val names = listChildren(ms)
            .mapNotNull { child ->
                child.name.takeIf {
                    !child.isDirectory && isVideoFileName(it) && !isSampleVideoFileName(it)
                }
            }
            .sortedWith { a, b -> naturalCompare(a, b) }
        return names.takeIf { it.isNotEmpty() }
    }

    /**
     * Direct image files under [relativeDir] and every descendant folder.
     * Includes [SafMediaStoreListing.ImageFile.lastModifiedMs] from DATE_MODIFIED.
     *
     * Listing uses RELATIVE_PATH only. OEM rows with an empty relative path are
     * filled from a second query that projects DATA (not an unindexed LIKE).
     */
    fun listDescendantImageFiles(relativeDir: String): List<SafMediaStoreListing.ImageFile> {
        if (!MediaPermissions.hasImagePermission()) return emptyList()
        val root = relativeDir.replace('\\', '/').trim('/')
        val out = ArrayList<SafMediaStoreListing.ImageFile>()
        val seen = HashSet<String>()
        val collection = MediaStore.Images.Media.getContentUri(libraryVolume(root))
        val pathFilter = MediaStorePathQuery.libraryDescendantSelection(root)
        absorbImageFiles(
            collection = collection,
            projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.SIZE,
            ),
            selection = pathFilter?.first,
            selectionArgs = pathFilter?.second,
            includeData = false,
            root = root,
            out = out,
            seen = seen,
        )
        absorbImageFiles(
            collection = collection,
            projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.SIZE,
            ),
            selection = MediaStorePathQuery.emptyRelativePathSelection(),
            selectionArgs = null,
            includeData = true,
            root = root,
            out = out,
            seen = seen,
        )
        return out
    }

    /**
     * Direct video files under [relativeDir] and every descendant folder.
     * Same RELATIVE_PATH + empty-path DATA fill as [listDescendantImageFiles].
     */
    fun listDescendantVideoFiles(relativeDir: String): List<SafMediaStoreListing.ImageFile> {
        if (!MediaPermissions.hasVideoPermission()) return emptyList()
        val root = relativeDir.replace('\\', '/').trim('/')
        val out = ArrayList<SafMediaStoreListing.ImageFile>()
        val seen = HashSet<String>()
        val pathFilter = MediaStorePathQuery.libraryDescendantSelection(root)
        val collection = MediaStore.Video.Media.getContentUri(libraryVolume(root))
        absorbImageFiles(
            collection = collection,
            projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.SIZE,
            ),
            selection = pathFilter?.first,
            selectionArgs = pathFilter?.second,
            includeData = false,
            root = root,
            out = out,
            seen = seen,
        )
        absorbImageFiles(
            collection = collection,
            projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.SIZE,
            ),
            selection = MediaStorePathQuery.emptyRelativePathSelection(),
            selectionArgs = null,
            includeData = true,
            root = root,
            out = out,
            seen = seen,
        )
        return out
    }

    /**
     * Cheap Images+Video fingerprint for startup skip: [_ID, DATE_MODIFIED] with the
     * same RELATIVE_PATH prefix as [listDescendantImageFiles] (no DATA).
     */
    fun imageIndexStamp(relativeDir: String): MediaStoreIndexStamp {
        val generation = libraryVolumeGeneration(relativeDir)
        val hasImages = MediaPermissions.hasImagePermission()
        val hasVideos = MediaPermissions.hasVideoPermission()
        if (!hasImages && !hasVideos) {
            return MediaStoreIndexStamp(generation, 0, 0L, 0L)
        }
        val root = relativeDir.replace('\\', '/').trim('/')
        val pathFilter = MediaStorePathQuery.libraryDescendantSelection(root)
        val volume = libraryVolume(root)
        var count = 0
        var maxDate = 0L
        var idXor = 0L
        fun absorbStamp(collection: Uri) {
            val seenIds = HashSet<Long>()
            queryMediaPaged(
                collection = collection,
                projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED),
                selection = pathFilter?.first,
                selectionArgs = pathFilter?.second,
                sortOrder = "${MediaStore.MediaColumns._ID} ASC",
            ) { c ->
                val id = c.getLong(0)
                if (!seenIds.add(id)) return@queryMediaPaged false
                count++
                idXor = idXor xor id
                if (!c.isNull(1)) {
                    val date = c.getLong(1).coerceAtLeast(0L)
                    if (date > maxDate) maxDate = date
                }
                true
            }
        }
        if (hasImages) {
            absorbStamp(MediaStore.Images.Media.getContentUri(volume))
        }
        if (hasVideos) {
            absorbStamp(MediaStore.Video.Media.getContentUri(volume))
        }
        return MediaStoreIndexStamp(generation, count, maxDate, idXor)
    }

    /** Only changes on the source's physical volume invalidate a library stamp. */
    fun libraryVolumeGeneration(relativeDir: String): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return MediaStoreIndexStamp.GENERATION_UNKNOWN
        val volume = libraryVolume(relativeDir)
        return runCatching {
            MediaStoreIndexStamp.volumeGenerationToken(
                listOf(Triple(volume, MediaStore.getVersion(appCtx, volume), MediaStore.getGeneration(appCtx, volume))),
            )
        }.getOrDefault(MediaStoreIndexStamp.GENERATION_UNKNOWN)
    }

    /** Equality token for all concrete external volumes; the merged `external` volume has no generation. */
    fun volumeGeneration(): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return MediaStoreIndexStamp.GENERATION_UNKNOWN
        }
        return runCatching {
            val volumes = MediaStore.getExternalVolumeNames(appCtx)
            MediaStoreIndexStamp.volumeGenerationToken(
                volumes.map { volume ->
                    Triple(volume, MediaStore.getVersion(appCtx, volume), MediaStore.getGeneration(appCtx, volume))
                },
            )
        }.getOrDefault(MediaStoreIndexStamp.GENERATION_UNKNOWN)
    }

    private fun absorbImageFiles(
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        includeData: Boolean,
        root: String,
        out: MutableList<SafMediaStoreListing.ImageFile>,
        seen: MutableSet<String>,
        collection: Uri = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
    ) {
        queryMediaPaged(
            collection = collection,
            projection = projection + MediaStore.MediaColumns._ID,
            selection = selection,
            selectionArgs = selectionArgs,
            sortOrder = "${MediaStore.MediaColumns._ID} ASC",
            requireSuccess = true,
        ) { c ->
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val pathIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
            val dataIdx = if (includeData) c.getColumnIndex(MediaStore.MediaColumns.DATA) else -1
            val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val name = c.getString(nameIdx) ?: return@queryMediaPaged false
            val relCol = c.getString(pathIdx)
            if (!includeData && relCol.isNullOrBlank()) return@queryMediaPaged false
            val relPath = MediaStoreVolumePath.parent(
                c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)),
                mediaStoreParentRelativeDir(
                    relCol,
                    if (dataIdx < 0) null else c.getString(dataIdx),
                ),
            )
            if (SafMediaStoreListing.relativeUnderRoot(root, relPath) == null) return@queryMediaPaged false
            val key = "$relPath/$name"
            if (!seen.add(key)) return@queryMediaPaged false
            val lastMod = if (modIdx < 0 || c.isNull(modIdx)) {
                0L
            } else {
                c.getLong(modIdx).coerceAtLeast(0L) * 1000L
            }
            out += SafMediaStoreListing.ImageFile(
                parentRelativePath = relPath,
                name = name,
                lastModifiedMs = lastMod,
                size = if (sizeIdx < 0 || c.isNull(sizeIdx)) 0L else c.getLong(sizeIdx).coerceAtLeast(0L),
            )
            true
        }
    }

    /**
     * Resolve a virtual file path to a MediaStore content URI for open/decode.
     */
    fun resolveContentUri(path: Path): Uri? = if (path.isMediaStorePath()) {
        resolveMediaStorePathToContentUri(path.toString())
    } else {
        null
    }

    fun deviceMusic(): List<Child> = if (MediaPermissions.hasAudioAccess()) {
        listChildrenRelative("", audio = true, recursive = true)
    } else {
        emptyList()
    }

    private fun listChildrenRelative(relativeDir: String, audio: Boolean = false, recursive: Boolean = false): List<Child> {
        fun path(relative: String) = if (audio) "$DEVICE_MUSIC_PATH/$relative".trimEnd('/').toPath() else mediaStoreDirPath(relative)
        val dirs = linkedMapOf<String, Path>()
        // Deduplicate files that appear under both collections (unlikely) or same name.
        val files = linkedMapOf<String, Child>()
        val prefix = if (relativeDir.isEmpty()) "" else "$relativeDir/"
        val pathFilter = MediaStorePathQuery.descendantRelativePathSelection(relativeDir)

        fun placeChild(
            displayName: String,
            relPath: String,
            size: Long,
            lastMod: Long,
            mime: String?,
        ) {
            if (recursive || relPath == relativeDir) {
                val file = path(relPath) / displayName
                files.putIfAbsent(file.toString(), Child(displayName, false, file, size, lastMod, mime))
            } else if (relPath.startsWith(prefix)) {
                val child = relPath.removePrefix(prefix).substringBefore('/')
                if (child.isNotEmpty()) dirs.putIfAbsent(child, path(prefix + child))
            }
        }

        fun absorbCollection(
            collection: Uri,
            extraSelection: String? = null,
            pathSelection: String?,
            pathArgs: Array<String>?,
            includeData: Boolean,
        ) {
            val projection = if (includeData) {
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DATA,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.MIME_TYPE,
                )
            } else {
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.MIME_TYPE,
                )
            }
            val selection = when {
                pathSelection != null && extraSelection != null -> "($pathSelection) AND ($extraSelection)"
                pathSelection != null -> pathSelection
                extraSelection != null -> extraSelection
                else -> null
            }
            val seen = HashSet<String>()
            queryMediaPaged(
                collection = collection,
                projection = projection,
                selection = selection,
                selectionArgs = pathArgs,
                sortOrder = "${MediaStore.MediaColumns.DISPLAY_NAME} ASC",
            ) { c ->
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val pathIdx = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val dataIdx = if (includeData) c.getColumnIndex(MediaStore.MediaColumns.DATA) else -1
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeIdx = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val displayName = c.getString(nameIdx) ?: return@queryMediaPaged false
                val relCol = c.getString(pathIdx)
                if (!includeData && relCol.isNullOrBlank()) return@queryMediaPaged false
                val relPath = MediaStoreVolumePath.parent(
                    c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME)),
                    mediaStoreParentRelativeDir(
                        relCol,
                        if (dataIdx < 0) null else c.getString(dataIdx),
                    ),
                )
                val key = "$relPath/$displayName"
                if (!seen.add(key)) return@queryMediaPaged false
                val size = if (sizeIdx < 0 || c.isNull(sizeIdx)) 0L else c.getLong(sizeIdx).coerceAtLeast(0L)
                val lastMod = if (modIdx < 0 || c.isNull(modIdx)) {
                    0L
                } else {
                    (c.getLong(modIdx) * 1000L).coerceAtLeast(0L)
                }
                val mime = if (mimeIdx < 0) null else c.getString(mimeIdx)
                placeChild(displayName, relPath, size, lastMod, mime)
                true
            }
        }

        fun absorbAll(pathSelection: String?, pathArgs: Array<String>?, includeData: Boolean) {
            if (audio) {
                absorbCollection(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    extraSelection = "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                    pathSelection = pathSelection,
                    pathArgs = pathArgs,
                    includeData = includeData,
                )
                return
            }
            if (MediaPermissions.hasImagePermission()) {
                absorbCollection(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    pathSelection = pathSelection,
                    pathArgs = pathArgs,
                    includeData = includeData,
                )
            }
            if (MediaPermissions.hasVideoPermission()) {
                absorbCollection(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    pathSelection = pathSelection,
                    pathArgs = pathArgs,
                    includeData = includeData,
                )
            }
            // Do not also query Files (IMAGE|VIDEO): that re-reads the same rows
            // library scan already gets from Images + Video.
        }

        // RELATIVE_PATH prefix only (no DATA LIKE). Fill empty-path OEM rows only
        // at device/volume roots; placement keeps each row in its physical volume.
        absorbAll(pathFilter?.first, pathFilter?.second, includeData = false)
        if (MediaStoreVolumePath.local(relativeDir).isEmpty()) {
            absorbAll(
                MediaStorePathQuery.emptyRelativePathSelection(),
                pathArgs = null,
                includeData = true,
            )
        }

        val dirChildren = dirs.map { (name, path) -> Child(name, true, path) }
            .sortedWith { a, b -> naturalCompare(a.name, b.name) }
        val fileChildren = files.values.toMutableList()
            .also { it.sortWith { a, b -> naturalCompare(a.name, b.name) } }
        return dirChildren + fileChildren
    }

    /**
     * Page through MediaStore so a folder with thousands of files is not truncated
     * by the ~2 MB cursor window. Concrete-volume scans deduplicate numeric ids;
     * merged-volume browsing also includes the volume in each row key.
     * Stops when a page is short, empty of new rows (OEM ignored OFFSET), or
     * the provider returned more than [MEDIA_QUERY_PAGE] (LIMIT ignored).
     * Library scans require successful, complete queries; filtered rows still
     * advance pagination, and provider errors must not look like deleted files.
     */
    private fun queryMediaPaged(
        collection: Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        sortOrder: String?,
        requireSuccess: Boolean = false,
        onRow: (Cursor) -> Boolean,
    ) {
        var offset = 0
        val mergedVolume = collection.pathSegments.firstOrNull() == MediaStore.VOLUME_EXTERNAL
        val seenConcreteIds = if (mergedVolume) null else HashSet<Long>()
        val seenMergedIds = if (mergedVolume) HashSet<String>() else null
        val rowProjection = (projection + MediaStore.MediaColumns.VOLUME_NAME + MediaStore.MediaColumns._ID)
            .distinct().toTypedArray()
        while (offset < MEDIA_QUERY_MAX_ROWS) {
            val extras = Bundle().apply {
                if (selection != null) {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                    if (selectionArgs != null) {
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                    }
                }
                if (sortOrder != null) {
                    putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                }
                putInt(ContentResolver.QUERY_ARG_LIMIT, MEDIA_QUERY_PAGE)
                putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            }
            var pageRows = 0
            var newRows = 0
            runCatching {
                val cursor = appCtx.contentResolver.query(collection, rowProjection, extras, null)
                if (cursor == null && requireSuccess) {
                    throw IOException("MediaStore query returned no cursor: $collection")
                }
                cursor?.use { c ->
                    val idIndex = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    while (c.moveToNext()) {
                        pageRows++
                        val id = c.getLong(idIndex)
                        val newId = if (mergedVolume) {
                            val volume = c.getString(c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME))
                            seenMergedIds!!.add("$volume:$id")
                        } else {
                            seenConcreteIds!!.add(id)
                        }
                        if (!newId) continue
                        newRows++
                        onRow(c)
                    }
                }
            }.getOrElse { if (requireSuccess) throw it }
            if (requireSuccess && pageRows > 0 && newRows == 0) {
                throw IOException("MediaStore query did not advance: $collection")
            }
            if (pageRows == 0 || newRows == 0) break
            if (pageRows < MEDIA_QUERY_PAGE) break
            if (pageRows > MEDIA_QUERY_PAGE) break
            offset += pageRows
        }
        if (requireSuccess && offset >= MEDIA_QUERY_MAX_ROWS) {
            throw IOException("MediaStore query exceeded row limit: $collection")
        }
    }
}

/** Rows per MediaStore page — stays under the cursor-window size for wide projections. */
private const val MEDIA_QUERY_PAGE = 800
private const val MEDIA_QUERY_MAX_ROWS = 500_000
