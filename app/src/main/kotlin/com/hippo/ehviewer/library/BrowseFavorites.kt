package com.hippo.ehviewer.library

import com.ehviewer.core.database.model.LibraryRootEntity
import com.ehviewer.core.database.model.LocalGalleryEntity
import com.ehviewer.core.database.model.SmbSourceEntity
import com.ehviewer.core.database.model.WebDavSourceEntity
import com.ehviewer.core.database.model.isLibraryGalleryKind
import com.hippo.ehviewer.Settings

/**
 * Pins for the Library favourites strip.
 *
 * Keys in [Settings.favoriteBrowseSources]:
 * - `local:{rootId}` / `smb:{id}` / `webdav:{id}` — whole browse source
 * - `gallery:{galleryId}` — library gallery (stays in main gallery list)
 * - `lf:{rootId}:{relativePath}` — local browse folder
 * - `sf:{sourceId}:{relativePath}` — SMB browse folder
 * - `wf:{sourceId}:{relativePath}` — WebDAV browse folder
 *
 * Optional cover keys in [Settings.favoriteBrowseThumbs] (same cache-key idea as History):
 * local absolute cover path, or [HistoryThumbKey.smb] / [HistoryThumbKey.webdav].
 * Library paints gallery-style cells only when [HistoryThumbKey.resolveReadablePath] hits.
 */
object BrowseFavorites {
    private const val THUMB_SEP = '\u0001'

    fun localKey(rootId: Long): String = "local:$rootId"
    fun smbKey(sourceId: Long): String = "smb:$sourceId"
    fun webDavKey(sourceId: Long): String = "webdav:$sourceId"
    fun galleryKey(galleryId: Long): String = "gallery:$galleryId"
    fun localFolderKey(rootId: Long, relativePath: String): String = "lf:$rootId:${normalizeRel(relativePath)}"
    fun smbFolderKey(sourceId: Long, relativePath: String): String = "sf:$sourceId:${normalizeRel(relativePath)}"
    fun webDavFolderKey(sourceId: Long, relativePath: String): String = "wf:$sourceId:${normalizeRel(relativePath)}"

    fun isLocalFavorite(rootId: Long): Boolean = localKey(rootId) in Settings.favoriteBrowseSources.value
    fun isSmbFavorite(sourceId: Long): Boolean = smbKey(sourceId) in Settings.favoriteBrowseSources.value
    fun isWebDavFavorite(sourceId: Long): Boolean = webDavKey(sourceId) in Settings.favoriteBrowseSources.value
    fun isGalleryFavorite(galleryId: Long): Boolean = galleryKey(galleryId) in Settings.favoriteBrowseSources.value
    fun isLocalFolderFavorite(rootId: Long, relativePath: String): Boolean = localFolderKey(rootId, relativePath) in Settings.favoriteBrowseSources.value
    fun isSmbFolderFavorite(sourceId: Long, relativePath: String): Boolean = smbFolderKey(sourceId, relativePath) in Settings.favoriteBrowseSources.value
    internal fun savedWebDavKey(sourceId: Long, relativePath: String, keys: Set<String>): String? {
        val key = webDavFolderKey(sourceId, relativePath)
        if (key in keys) return key
        val identity = ServerLocation.parse(relativePath)?.identity ?: return null
        return keys.firstOrNull { it.startsWith("wf:$sourceId:") && ServerLocation.parse(it.removePrefix("wf:$sourceId:"))?.identity == identity }
    }

    fun isWebDavFolderFavorite(sourceId: Long, relativePath: String): Boolean = savedWebDavKey(sourceId, relativePath, Settings.favoriteBrowseSources.value) != null

    fun addLocal(rootId: Long) = add(localKey(rootId))
    fun addSmb(sourceId: Long) = add(smbKey(sourceId))
    fun addWebDav(sourceId: Long) = add(webDavKey(sourceId))

    fun toggleLocal(rootId: Long): Boolean = toggle(localKey(rootId))
    fun toggleSmb(sourceId: Long): Boolean = toggle(smbKey(sourceId))
    fun toggleWebDav(sourceId: Long): Boolean = toggle(webDavKey(sourceId))
    fun toggleGallery(galleryId: Long): Boolean = toggle(galleryKey(galleryId))
    fun toggleLocalFolder(rootId: Long, relativePath: String, thumbKey: String? = null): Boolean = toggle(localFolderKey(rootId, relativePath), thumbKey)
    fun toggleSmbFolder(sourceId: Long, relativePath: String, thumbKey: String? = null): Boolean = toggle(smbFolderKey(sourceId, relativePath), thumbKey)
    fun toggleWebDavFolder(sourceId: Long, relativePath: String, thumbKey: String? = null): Boolean = toggle(savedWebDavKey(sourceId, relativePath, Settings.favoriteBrowseSources.value) ?: webDavFolderKey(sourceId, relativePath), thumbKey)

    /** Cover key stored when the folder was favourited (may be stale / uncached). */
    fun thumbKeyFor(favKey: String): String? {
        val prefix = "$favKey$THUMB_SEP"
        return Settings.favoriteBrowseThumbs.value
            .firstOrNull { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            ?.takeIf { it.isNotBlank() }
    }

    private fun add(key: String) {
        val cur = Settings.favoriteBrowseSources.value
        if (key !in cur) {
            Settings.favoriteBrowseSources.value = cur + key
        }
    }

    /** @return true if now favourited, false if removed. */
    private fun toggle(key: String, thumbKey: String? = null): Boolean {
        val cur = Settings.favoriteBrowseSources.value
        return if (key in cur) {
            Settings.favoriteBrowseSources.value = cur - key
            clearThumb(key)
            false
        } else {
            Settings.favoriteBrowseSources.value = cur + key
            if (!thumbKey.isNullOrBlank()) {
                putThumb(key, thumbKey)
            } else {
                clearThumb(key)
            }
            true
        }
    }

    private fun putThumb(favKey: String, thumbKey: String) {
        val prefix = "$favKey$THUMB_SEP"
        val without = Settings.favoriteBrowseThumbs.value.filterNot { it.startsWith(prefix) }.toSet()
        Settings.favoriteBrowseThumbs.value = without + "$prefix$thumbKey"
    }

    private fun clearThumb(favKey: String) {
        val prefix = "$favKey$THUMB_SEP"
        val next = Settings.favoriteBrowseThumbs.value.filterNot { it.startsWith(prefix) }.toSet()
        if (next.size != Settings.favoriteBrowseThumbs.value.size) {
            Settings.favoriteBrowseThumbs.value = next
        }
    }

    fun normalizeRel(relativePath: String): String = relativePath.trim('/').let { if (it == "." || it.isEmpty()) "" else it }

    fun parseLocalFolder(key: String): Pair<Long, String>? = parseFolderKey(key, "lf:")
    fun parseSmbFolder(key: String): Pair<Long, String>? = parseFolderKey(key, "sf:")
    fun parseWebDavFolder(key: String): Pair<Long, String>? = parseFolderKey(key, "wf:")

    private fun parseFolderKey(key: String, prefix: String): Pair<Long, String>? {
        if (!key.startsWith(prefix)) return null
        val rest = key.removePrefix(prefix)
        val sep = rest.indexOf(':')
        if (sep <= 0) return null
        val id = rest.substring(0, sep).toLongOrNull() ?: return null
        val rel = normalizeRel(rest.substring(sep + 1))
        return id to rel
    }

    fun parseGalleryId(key: String): Long? = if (key.startsWith("gallery:")) key.removePrefix("gallery:").toLongOrNull() else null

    fun folderDisplayName(relativePath: String, fallback: String): String {
        val rel = normalizeRel(relativePath)
        return rel.substringAfterLast('/').ifEmpty { fallback }.safFolderLabel()
    }
}

/** Favourited item for Library top strip / open handlers. */
sealed class FavoriteBrowseSource {
    abstract val key: String
    abstract val displayName: String

    data class Local(val root: LibraryRootEntity) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.localKey(root.id)
        override val displayName: String get() = root.displayName.safFolderLabel()
    }

    data class Smb(val source: SmbSourceEntity) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.smbKey(source.id)
        override val displayName: String get() = source.displayName
    }

    data class WebDav(val source: WebDavSourceEntity) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.webDavKey(source.id)
        override val displayName: String get() = source.displayName
    }

    data class Gallery(val gallery: LocalGalleryEntity) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.galleryKey(gallery.id)
        override val displayName: String get() = gallery.title.safFolderLabel()
    }

    data class LocalFolder(
        val root: LibraryRootEntity,
        val relativePath: String,
        /** Local path or null; Library shows gallery cell only on cache/path hit. */
        val thumbKey: String? = null,
    ) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.localFolderKey(root.id, relativePath)
        override val displayName: String
            get() = BrowseFavorites.folderDisplayName(relativePath, root.displayName)
    }

    data class SmbFolder(
        val source: SmbSourceEntity,
        val relativePath: String,
        /** [HistoryThumbKey.smb] or null. */
        val thumbKey: String? = null,
    ) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.smbFolderKey(source.id, relativePath)
        override val displayName: String
            get() = BrowseFavorites.folderDisplayName(relativePath, source.displayName)
    }

    data class WebDavFolder(
        val source: WebDavSourceEntity,
        val relativePath: String,
        /** [HistoryThumbKey.webdav] or null. */
        val thumbKey: String? = null,
    ) : FavoriteBrowseSource() {
        override val key: String get() = BrowseFavorites.webDavFolderKey(source.id, relativePath)
        override val displayName: String
            get() = BrowseFavorites.folderDisplayName(relativePath.serverDisplayPath(), source.displayName)
    }

    /**
     * Mounted removable volume. [root] is the saved SAF tree for [UsbVolume.uuid]
     * when one exists; its id is the folder-index source id.
     */
    data class Usb(
        val volume: UsbVolume,
        val root: LibraryRootEntity?,
    ) : FavoriteBrowseSource() {
        override val key: String get() = "usb:${volume.uuid}"
        override val displayName: String
            get() = volume.label.ifBlank { root?.displayName?.safFolderLabel() ?: volume.uuid }
    }
}

/**
 * Resolve favourited items that still exist.
 *
 * Sort order matches Browse hub sections (network before local folder), and never
 * interleaves subtypes by name alone:
 * 1. Network sources (SMB, then WebDAV)
 * 2. Local/folder roots
 * 3. Network folders (SMB, then WebDAV)
 * 4. Local folders
 * 5. Library galleries
 * Within each subtype group, by display name (case-insensitive).
 *
 * [galleries] is used to resolve `gallery:{id}` keys (missing rows are skipped).
 */
fun resolveFavoriteBrowseSources(
    roots: List<LibraryRootEntity>,
    smb: List<SmbSourceEntity>,
    webDav: List<WebDavSourceEntity>,
    galleries: List<LocalGalleryEntity>,
    favoriteKeys: Set<String>,
): List<FavoriteBrowseSource> {
    if (favoriteKeys.isEmpty()) return emptyList()
    val out = ArrayList<FavoriteBrowseSource>()
    val rootById = roots.associateBy { it.id }
    val smbById = smb.associateBy { it.id }
    val webDavById = webDav.associateBy { it.id }
    // Gallery favourites are rare. Do not index every library row unless one is pinned.
    val galleryById = if (favoriteKeys.any { it.startsWith("gallery:") }) {
        galleries.associateBy { it.id }
    } else {
        emptyMap()
    }

    for (root in roots) {
        if (BrowseFavorites.localKey(root.id) in favoriteKeys) {
            out += FavoriteBrowseSource.Local(root)
        }
    }
    for (s in smb) {
        if (BrowseFavorites.smbKey(s.id) in favoriteKeys) {
            out += FavoriteBrowseSource.Smb(s)
        }
    }
    for (w in webDav) {
        if (BrowseFavorites.webDavKey(w.id) in favoriteKeys) {
            out += FavoriteBrowseSource.WebDav(w)
        }
    }
    for (key in favoriteKeys) {
        BrowseFavorites.parseGalleryId(key)?.let { id ->
            galleryById[id]?.takeIf { isLibraryGalleryKind(it.kind) }?.let {
                out += FavoriteBrowseSource.Gallery(it)
            }
        }
        BrowseFavorites.parseLocalFolder(key)?.let { (rootId, rel) ->
            rootById[rootId]?.let {
                out += FavoriteBrowseSource.LocalFolder(it, rel, BrowseFavorites.thumbKeyFor(key))
            }
        }
        BrowseFavorites.parseSmbFolder(key)?.let { (sourceId, rel) ->
            smbById[sourceId]?.let {
                out += FavoriteBrowseSource.SmbFolder(it, rel, BrowseFavorites.thumbKeyFor(key))
            }
        }
        BrowseFavorites.parseWebDavFolder(key)?.let { (sourceId, rel) ->
            webDavById[sourceId]?.let {
                out += FavoriteBrowseSource.WebDavFolder(it, rel, BrowseFavorites.thumbKeyFor(key))
            }
        }
    }
    out.sortWith { a, b ->
        val byGroup = a.sortGroup.compareTo(b.sortGroup)
        if (byGroup != 0) byGroup else naturalCompare(a.displayName, b.displayName)
    }
    return out
}

/**
 * Subtype bands so network and folder kinds never mix alphabetically.
 * Order mirrors Browse: Network (SMB → WebDAV) → Folder roots → nested folders → galleries.
 */
private val FavoriteBrowseSource.sortGroup: Int
    get() = when (this) {
        is FavoriteBrowseSource.Usb -> -1
        is FavoriteBrowseSource.Smb -> 0
        is FavoriteBrowseSource.WebDav -> 1
        is FavoriteBrowseSource.Local -> 2
        is FavoriteBrowseSource.SmbFolder -> 3
        is FavoriteBrowseSource.WebDavFolder -> 4
        is FavoriteBrowseSource.LocalFolder -> 5
        is FavoriteBrowseSource.Gallery -> 6
    }
