package com.hippo.ehviewer.library

import java.util.Locale
import kotlinx.serialization.Serializable
import okio.Path

/**
 * Why a child directory is present in the full tagged listing.
 * Content-mode filters decide which kinds are visible (see [BrowseContentMode]).
 */
enum class DirPresence {
    /** Structurally enterable; independent gallery/video tags decide filtered visibility. */
    Navigable,

    /** Image leaf — gallery mode shows [BrowseEntry.FolderGallery] only, not this dir. */
    LeafImages,

    /** Only videos (no images/archives/subdirs). */
    VideoOnly,

    /** Empty or non-media files only. */
    Empty,

    /**
     * Shallow-first name-only stub: one list done, child peek not yet. Paint as an
     * enterable folder alongside loose files; deep classify replaces with a real
     * presence. Counts as incomplete for [isShallowIncompleteListing].
     */
    Pending,

    /**
     * Remote: all promotable leaves were lifted to parent (`@S` galleries and/or video dirs).
     * Still enter-able in Folder mode; hidden in Galleries/Media/Video (promotions cover it).
     */
    PromotedShell,

    /**
     * Remote: video-bearing child leaf promoted as a virtual `@S` / `@S-leaf` directory.
     * Visible in Video/Media; hidden in Folder (real FS) and Galleries.
     * Navigation uses [BrowseEntryRemote.Directory.relativeName] (actual path), not display name.
     */
    PromotedVideoLeaf,
}

interface BrowseVisibility {
    /** Dot name / `.nomedia` dir / SMB HIDDEN — UI filters via [Settings.browseShowHiddenFiles]. */
    val hidden: Boolean

    /** Manually hidden by the user in folder view — same UI filtering as [hidden], stored separately. */
    val manualHidden: Boolean

    /** Effective hidden state for folder view filtering (filesystem or manual). */
    val isHidden: Boolean get() = hidden || manualHidden
}

/**
 * One level of a hierarchical browser: full tagged listing (dirs + galleries +
 * videos + regular files). UI filters by [BrowseContentMode] without re-scan.
 * Peeks one level into each child directory using [forEachBrowseChild]
 * (single SAF query with MIME — no per-file metadata round-trips).
 */
sealed interface BrowseEntry : BrowseVisibility {
    val name: String

    /**
     * Lazy-scanner promotion (`@S` galleries / video leaves / promoted video files).
     * UI filters via [Settings.browseShowVirtualGalleries]. Real FS names that happen to
     * start with `@` stay [virtual]=false.
     */
    val virtual: Boolean

    /**
     * End-of-file bytes from lazy list when known (0 = directory / unknown).
     * Unified for folder grid/list meta; file rows override.
     */
    val size: Long get() = 0L

    /**
     * Last-write / last-modified epoch ms from lazy list (0 = unknown).
     * Directories and file rows override when the listing supplied a stamp.
     */
    val lastModifiedMs: Long get() = 0L

    data class Directory(
        override val name: String,
        val path: Path,
        /**
         * Path under the listed directory. Multi-segment for promoted video leaves (`S/leaf`).
         * Not the virtual `@…` [name].
         */
        val relativeName: String = name,
        val hasVideo: Boolean,
        val hasGallery: Boolean,
        /** PDF/EPUB in this dir or a nested folder (Document filter; files are not promoted). */
        val hasDocument: Boolean = false,
        val presence: DirPresence,
        /**
         * Lazy-scan folder thumb: image path, else archive/PDF whose first page
         * is the cover. Null if none.
         */
        val coverPath: Path? = null,
        override val lastModifiedMs: Long = 0L,
        /** Zip-as-dir: live zip file size. 0 for real directories. */
        override val size: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        /** Number of parent rows needed to expose all contents of this folder in Auto mode. */
        val autoPromotionCount: Int = 0,
        /** True when the folder contains only DVD video files (.vob/.ifo/.bup, with at least one .vob). */
        val isDvdFolder: Boolean = false,
        val music: IndexedAlbums? = null,
        val comicCandidates: List<ComicCandidate> = emptyList(),
    ) : BrowseEntry

    data class FolderGallery(
        override val name: String,
        val path: Path,
        /**
         * Path under the listed directory (empty = images in the current dir).
         * Multi-segment for promoted leaves (`S/leaf`). Not the virtual `@…` [name].
         */
        val relativeName: String = "",
        val pageCount: Int,
        val pageCountCapped: Boolean = false,
        val coverPath: Path?,
        override val lastModifiedMs: Long = 0L,
        /** Zip-as-dir: live zip file size. 0 for real folders. */
        override val size: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        val imageFileNames: List<String> = emptyList(),
    ) : BrowseEntry

    data class ArchiveGallery(
        override val name: String,
        val path: Path,
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        /** Image pages when known (local listing/scan). 0 = not counted yet. */
        val pageCount: Int = 0,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
    ) : BrowseEntry

    /**
     * Playable video file (tag: video).
     * [name] may be a promoted virtual label (`@dir`); [path] is always the real file.
     * External open must use [path].name for MIME/title.
     */
    data class VideoFile(
        override val name: String,
        val path: Path,
        /** End-of-file size in bytes when known (0 = unknown). */
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        /** Relative path under the listed directory (`S/leaf/clip.mp4` for promoted leaves). */
        val relativeName: String = path.name,
    ) : BrowseEntry

    /**
     * Non-archive, non-video file (tag: empty/regular), including loose images
     * so Folder mode can show a true file list.
     */
    data class RegularFile(
        override val name: String,
        val path: Path,
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        val promotedMusic: PromotedMusic? = null,
    ) : BrowseEntry {
        val relativeName get() = promotedMusic?.let { "${it.folder}/$name" } ?: name
    }
}

/**
 * Local folder listing. Uses the same [classifyRemoteListingWithPeeks] pipeline as
 * SMB/WebDAV (full peeks, leaf promote, exact page counts) via [LocalFolderListing].
 *
 * Prefer [LocalFolderListing.listDirectory] from the folder UI for disk index + slim
 * quick scan. This entry keeps RAM cache / sibling navigation working.
 */
suspend fun listLocalDirectory(
    dir: Path,
    useCache: Boolean = true,
    preferMediaStore: Boolean = true,
): List<BrowseEntry> = LocalFolderListing.listDirectorySync(
    dir = dir,
    useCache = useCache,
    preferMediaStore = preferMediaStore,
)

suspend fun listLocalDirectoryUncached(
    dir: Path,
    preferMediaStore: Boolean = true,
): List<BrowseEntry> {
    val effective = resolveBrowsePath(dir, preferMediaStore = preferMediaStore)
    val remote = LocalFolderListing.listDirectoryUncachedRemote(effective, preferMediaStore)
    return materializeLocalEntries(effective, remote)
}

// ---------------------------------------------------------------------------
// SMB / remote classification
// ---------------------------------------------------------------------------

/**
 * One raw directory child from a lazy list/peek (before gallery/video classify).
 *
 * SMB fills size / date / hidden / readonly from [MS-FSCC FileAttributes](
 * https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-fscc/ca28ec38-f155-4768-81d6-4bfeb8586fc9)
 * via FileIdBothDirectoryInformation (same directory info family as MS-CIFS FIND).
 * WebDAV: size + last-modified when PROPFIND returns them; hidden/readOnly stay false.
 *
 * [path] is the path segment relative to the listed directory (same as [name] for
 * depth-1 children). Kept explicit for later UI / sort / filter use.
 */
data class RemoteChild(
    val name: String,
    val isDirectory: Boolean,
    /** Relative path under the listed dir (basename for depth-1). */
    val path: String = name,
    /** End-of-file size in bytes; 0 for directories or unknown. */
    val size: Long = 0L,
    /** Last-write / last-modified epoch ms; 0 if unknown. */
    val lastModifiedMs: Long = 0L,
    /** SMB FILE_ATTRIBUTE_HIDDEN; false when the protocol has no flag. */
    val hidden: Boolean = false,
    /** SMB FILE_ATTRIBUTE_READONLY; false when unsupported. */
    val readOnly: Boolean = false,
    /** MediaStore MIME when known; browse video tags can use video MIME without an extension. */
    val mimeType: String? = null,
    val mediaEntry: BrowseEntryRemote? = null,
    val createdAtMs: Long = 0L,
)

/**
 * Windows / NAS system junk that must not appear as browsable folders or count as
 * child dirs for dual-gallery / leaf promotion (e.g. Synology `@eaDir` next to images).
 *
 * Match Windows system names exactly so user files and folders can start with `$`.
 * Synology recycle is the exact name `#recycle` only — do **not** hide every `#…` folder
 * (user galleries may start with `#`).
 * Dot-prefixed names are handled separately by callers / [classifyRemoteListingWithPeeks].
 */
fun isProtectedSystemName(name: String): Boolean = when (name.uppercase(Locale.ROOT)) {
    // Windows volume, recycle, upgrade and recovery entries
    "\$RECYCLE.BIN",
    "\$EXTEND",
    "\$WINDOWS.~BT",
    "\$WINDOWS.~WS",
    "\$WINREAGENT",
    "\$GETCURRENT",
    "\$SYSRESET",
    "RECYCLER",
    "RECYCLED",
    "SYSTEM VOLUME INFORMATION",
    "RECOVERY",
    "CONFIG.MSI",
    // Synology DSM (exact names — not a generic `#` prefix)
    "#RECYCLE",
    "@EADIR",
    "@RECENTLY-SNAPSHOT",
    // QNAP
    "@RECYCLE",
    "@RECYCLINGBIN",
    // Linux / ext*
    "LOST+FOUND",
    -> true
    else -> false
}

fun List<RemoteChild>.withoutProtectedSystemNames(): List<RemoteChild> = filterNot { isProtectedSystemName(it.name) }

/**
 * OS / filesystem / NAS metadata and thumbnail-cache files/folders that should not
 * force a gallery or single-video folder to stay navigable alongside its promoted row.
 */
fun isOsMetadataJunkName(name: String): Boolean {
    if (name.startsWith("._")) return true
    if (name == "Icon\r") return true
    val upper = name.uppercase(Locale.ROOT)
    if (upper.startsWith(".TRASH-")) return true
    if (upper.endsWith(":ZONE.IDENTIFIER")) return true
    return when (upper) {
        // Windows Explorer / Media Center / folder metadata
        "THUMBS.DB",
        "EHTHUMBS.DB",
        "EHTHUMBS_VISTA.DB",
        "DESKTOP.INI",
        // macOS Finder / Spotlight / Time Machine / archive junk
        ".DS_STORE",
        ".LOCALIZED",
        ".APPLEDOUBLE",
        ".APPLEDB",
        ".APPLEDESKTOP",
        ".SPOTLIGHT-V100",
        ".TRASHES",
        ".FSEVENTSD",
        ".TEMPORARYITEMS",
        ".DOCUMENTREVISIONS-V100",
        ".COM.APPLE.TIMEMACHINE.DONOTPRESENT",
        ".APDISK",
        "__MACOSX",
        // Linux / KDE / GNOME / FreeDesktop
        ".DIRECTORY",
        ".HIDDEN",
        ".TRASH",
        ".THUMBNAILS",
        // Android
        ".NOMEDIA",
        // Photo manager / sync metadata caches
        ".PICASA.INI",
        "PICASA.INI",
        "ZBTHUMBNAIL.INFO",
        ".BRIDGESORT",
        ".BRIDGELABELSANDRATINGS",
        ".SYNC.FFS_DB",
        ".SYNOLOGYWORKINGDIRECTORY",
        -> true
        else -> false
    }
}

/** Size + mtime for a non-directory child basename in a peek/list (0/0 if missing). */
internal fun List<RemoteChild>.remoteFileAttrs(fileName: String): Pair<Long, Long> {
    val child = firstOrNull { !it.isDirectory && it.name == fileName } ?: return 0L to 0L
    return child.size to child.lastModifiedMs
}

@Serializable
data class CatalogCaption(
    val title: String,
    val details: String,
    val movie: Boolean = false,
    val poster: Boolean = false,
    val music: CatalogMusic? = null,
    val musicAlbum: Boolean = false,
    val musicArtist: Boolean = false,
    val albumCount: Int? = null,
    val trackCount: Int? = null,
    val genres: List<String> = emptyList(),
    val relations: ServerItemRelations? = null,
    val artworkPath: String? = null,
)

@Serializable
data class ServerItemRelations(
    val showId: String = "",
    val showName: String = "",
    val seasonId: String = "",
    val seasonName: String = "",
    val albumId: String = "",
    val albumName: String = "",
    val artistIds: List<String> = emptyList(),
    val artistName: String = "",
)

@Serializable
data class CatalogMusic(
    val artist: String,
    val album: String,
    val albumArtist: String,
    val number: Int?,
    val disc: Int?,
    val year: String,
    val durationMs: Long,
    val path: String,
)

@Serializable
data class PlexMetadata(
    val synopsis: String = "",
    val videoTitle: String = "",
    val lastViewedAtMs: Long = 0L,
    val addedAtMs: Long = 0L,
    val durationMs: Long = 0L,
    val viewOffsetMs: Long = 0L,
    val resolution: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val serverPath: String = "",
    val releaseDate: String = "",
    val genres: List<String> = emptyList(),
    val libraryId: String = "",
) {
    val serverFileName: String get() = serverPath.substringAfterLast('/').substringAfterLast('\\')
}

// Server paths are searchable metadata only. Never use them to construct playback URLs.
internal fun String.mediaFilePath(): String = takeUnless { "://" in it }.orEmpty()

enum class MediaLibrary { Movie, TV, Music, Video, Photo, Book }

enum class PlexKind { Movie, Show, Season, Episode, Collection, Video }

sealed interface BrowseEntryRemote : BrowseVisibility {
    val addedAtMs: Long get() = 0L
    val plexKind: PlexKind? get() = null
    val caption: CatalogCaption? get() = null
    val name: String

    /**
     * Lazy-scanner promotion (`@S` galleries / video leaves / promoted video files).
     * UI filters via [Settings.browseShowVirtualGalleries]. Real FS names that happen to
     * start with `@` stay [virtual]=false.
     */
    val virtual: Boolean

    /**
     * End-of-file bytes from lazy list/PROPFIND when known (0 = directory / unknown).
     * Unified for folder grid/list meta; file rows override.
     */
    val size: Long get() = 0L

    /**
     * Last-write / last-modified epoch ms from lazy list (0 = unknown).
     * Directories and file rows override when the listing supplied a stamp.
     */
    val lastModifiedMs: Long get() = 0L

    data class Directory(
        override val name: String,
        /**
         * Actual path relative to the listed directory (may be multi-segment for
         * [DirPresence.PromotedVideoLeaf], e.g. `S/leaf`). Defaults to [name].
         */
        val relativeName: String = name,
        val hasVideo: Boolean,
        val hasGallery: Boolean,
        /** PDF/EPUB in this dir or a nested folder (Document filter; files are not promoted). */
        val hasDocument: Boolean = false,
        val presence: DirPresence,
        /**
         * Folder thumb relative to this directory ([relativeName]): image basename,
         * else archive/PDF (`book.pdf` or `leaf/book.cbz`).
         */
        val coverFileName: String? = null,
        override val lastModifiedMs: Long = 0L,
        override val size: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        /**
         * Slim live listing did not include this direct folder. Keep classified
         * rows and descendant index keys; UI hides the folder until a later slim
         * hit recovers it (clears this flag without re-peeking).
         */
        val unreachable: Boolean = false,
        /**
         * Zip-as-dir: live zip file size/mtime no longer match this row. Interiors
         * stay until the user enters; enter then re-reads EOCD and clears the mark.
         */
        val zipStale: Boolean = false,
        /** Number of parent rows needed to expose all contents of this folder in Auto mode. */
        val autoPromotionCount: Int = 0,
        /** True when the folder contains only DVD video files (.vob/.ifo/.bup, with at least one .vob). */
        val isDvdFolder: Boolean = false,
        val music: IndexedAlbums? = null,
        val comicCandidates: List<ComicCandidate> = emptyList(),
        override val plexKind: PlexKind? = null,
        override val caption: CatalogCaption? = null,
        val plexMetadata: PlexMetadata? = null,
        override val addedAtMs: Long = plexMetadata?.addedAtMs ?: 0L,
        val library: MediaLibrary? = null,
    ) : BrowseEntryRemote

    data class FolderGallery(
        override val name: String,
        val relativeName: String,
        val pageCount: Int,
        val pageCountCapped: Boolean = false,
        val coverFileName: String?,
        val imageFileNames: List<String>,
        override val lastModifiedMs: Long = 0L,
        /** Zip-as-dir: live zip file size. 0 for real folders. */
        override val size: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        override val caption: CatalogCaption? = null,
    ) : BrowseEntryRemote

    data class ArchiveGallery(
        override val name: String,
        val fileName: String,
        val parentRelativeName: String = "",
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        /** Image pages when known (local listing/scan). 0 = not counted yet. */
        val pageCount: Int = 0,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        override val caption: CatalogCaption? = null,
        override val addedAtMs: Long = 0L,
    ) : BrowseEntryRemote

    /**
     * Playable video. [name] may be a promoted virtual label (`@S` / `@S-leaf`);
     * [fileName] is the real relative path used for open (often multi-segment).
     */
    data class VideoFile(
        override val name: String,
        val fileName: String = name,
        /** End-of-file size in bytes from lazy list/PROPFIND (0 = unknown). */
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        override val plexKind: PlexKind? = null,
        override val caption: CatalogCaption? = null,
        val plexMetadata: PlexMetadata? = null,
        override val addedAtMs: Long = plexMetadata?.addedAtMs ?: 0L,
    ) : BrowseEntryRemote

    data class RegularFile(
        override val name: String,
        val fileName: String = name,
        override val size: Long = 0L,
        override val lastModifiedMs: Long = 0L,
        override val hidden: Boolean = false,
        override val manualHidden: Boolean = false,
        override val virtual: Boolean = false,
        val promotedMusic: PromotedMusic? = null,
        override val caption: CatalogCaption? = null,
        override val addedAtMs: Long = 0L,
    ) : BrowseEntryRemote
}

/**
 * Difference between the cached folder roots and one live listing of the current
 * directory. [addedDirectories] need the normal child/leaf classification scan;
 * callers also deep-scan [directoriesNeedingDeepScanOnMtimeChange] and
 * [hiddenDirectoriesNeedingDeepScan]. Direct files are reconciled separately via
 * [replaceSlimDirectFilesFromLive].
 *
 * Slim "not in live listing" uses [unreachableDirectoryNames] (keep rows + index keys).
 * [removedDirectoryNames] still **drops** parent-listing rows (hidden/mtime reclassify).
 */
data class RemoteDirectorySlimPlan(
    val addedDirectories: List<RemoteChild>,
    val removedDirectoryNames: Set<String> = emptySet(),
    /** Newly missing direct folders — mark [BrowseEntryRemote.Directory.unreachable]. */
    val unreachableDirectoryNames: Set<String> = emptySet(),
    /** Previously unreachable folders seen again — clear the flag, keep classification. */
    val recoveredDirectoryNames: Set<String> = emptySet(),
) {
    val isUnchanged: Boolean
        get() = addedDirectories.isEmpty() &&
            removedDirectoryNames.isEmpty() &&
            unreachableDirectoryNames.isEmpty() &&
            recoveredDirectoryNames.isEmpty()
}

/** Direct (single-segment) child folder names from a classified listing. */
fun cachedDirectDirectoryNames(cachedEntries: List<BrowseEntryRemote>): Set<String> = cachedEntries.asSequence()
    .filterIsInstance<BrowseEntryRemote.Directory>()
    .map { it.relativeName.replace('\\', '/').trim('/') }
    .filter { it.isNotEmpty() && '/' !in it }
    .toSet()

/** Direct child folders already marked unreachable in the classified listing. */
fun cachedUnreachableDirectoryNames(cachedEntries: List<BrowseEntryRemote>): Set<String> = cachedEntries.asSequence()
    .filterIsInstance<BrowseEntryRemote.Directory>()
    .filter { it.unreachable }
    .map { it.relativeName.replace('\\', '/').trim('/') }
    .filter { it.isNotEmpty() && '/' !in it }
    .toSet()

/**
 * Compare direct child folders without peeking any of them. Every direct folder has
 * one real [BrowseEntryRemote.Directory] whose [BrowseEntryRemote.Directory.relativeName]
 * is a single segment; promoted virtual rows use multi-segment paths.
 *
 * Missing live names are **not** treated as deletes: they are [unreachableDirectoryNames]
 * unless already marked. A later slim hit recovers them without adding to [addedDirectories].
 */
fun planRemoteDirectorySlimRefresh(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): RemoteDirectorySlimPlan {
    val cachedDirectoryNames = cachedDirectDirectoryNames(cachedEntries)
    val alreadyUnreachable = cachedUnreachableDirectoryNames(cachedEntries)
    val liveDirectories = liveChildren.asSequence()
        .filter { it.isDirectory && !isProtectedSystemName(it.name) }
        .associateBy { it.name }
    val added = liveDirectories
        .filterKeys { it !in cachedDirectoryNames }
        .values
        .toList()
    val missing = cachedDirectoryNames - liveDirectories.keys
    return RemoteDirectorySlimPlan(
        addedDirectories = added,
        unreachableDirectoryNames = missing - alreadyUnreachable,
        recoveredDirectoryNames = alreadyUnreachable intersect liveDirectories.keys,
    )
}

/**
 * True when a slim live listing is too sparse to treat as missing folders
 * **or** as a complete file list.
 *
 * `listChildrenLenient` maps ACCESS_DENIED / PATH_NOT_FOUND to an empty list, and
 * EasyTier/VPN reconnect can PROPFIND/QUERY_DIRECTORY a share that is not ready yet.
 * Applying [RemoteDirectorySlimPlan.unreachableDirectoryNames] would then hide every
 * child folder until they reappear in a later listing.
 *
 * MediaStore / SAF cursors also stop early on large folders (cursor window ~2 MB).
 * A prefix of a 5 000-file listing must not [replaceSlimDirectFilesFromLive] the
 * complete folder index.
 *
 * Local folder slim uses [isUntrustedLocalSlimLiveListing]: an empty live list is the
 * listing (MediaStore omits a `.nomedia` directory; an empty SAF cursor is an empty
 * folder). SMB and WebDAV stay on this function.
 */
fun isUntrustedSlimLiveListing(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): Boolean {
    if (cachedEntries.isEmpty()) return false
    if (liveChildren.isEmpty()) return true
    if (isUntrustedSlimLiveFileListing(cachedEntries, liveChildren)) return true
    val cachedDirs = cachedDirectDirectoryNames(cachedEntries)
    if (cachedDirs.isEmpty()) return false
    val liveDirs = liveChildren.count { it.isDirectory && !isProtectedSystemName(it.name) }
    if (liveDirs > 0) return false
    // Zip-as-dir: cached fake folders are live zip/cbz *files*. That is not a wipe.
    val liveZipNames = liveChildren.mapNotNull { child ->
        child.name.takeIf { !child.isDirectory && isZipArchiveFileName(it) }
    }.toSet()
    if (liveZipNames.isNotEmpty() && cachedDirs.all { it in liveZipNames }) return false
    return true
}

/**
 * Local slim refresh. An empty live list replaces the cached folder. Other sparse
 * listings (truncated cursors, files-only against cached directories) stay untrusted.
 */
fun isUntrustedLocalSlimLiveListing(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): Boolean {
    if (liveChildren.isEmpty()) return false
    return isUntrustedSlimLiveListing(cachedEntries, liveChildren)
}

/** Keep a large cached file list when live looks like a truncated subset, not a real delete. */
const val UNTRUSTED_SLIM_FILE_MIN_CACHED = 64
const val UNTRUSTED_SLIM_FILE_MIN_DROPPED = 32

fun isUntrustedSlimLiveFileListing(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): Boolean {
    val cachedFiles = cachedDirectFileNames(cachedEntries)
    if (cachedFiles.size < UNTRUSTED_SLIM_FILE_MIN_CACHED) return false
    val liveFiles = liveDirectFileNames(liveChildren)
    if (liveFiles.isEmpty()) return true
    if (liveFiles.size >= cachedFiles.size) return false
    val retained = liveFiles.count { it in cachedFiles }
    val added = liveFiles.size - retained
    val dropped = cachedFiles.size - retained
    if (dropped < UNTRUSTED_SLIM_FILE_MIN_DROPPED) return false
    return added * 2 < dropped && liveFiles.size * 2 < cachedFiles.size
}

/**
 * Disk-save last line of defence: a poorer re-list must not replace a complete folder
 * index (Empty/Pending shells, or a listing that dropped every child folder).
 *
 * [trustEmpty] is local listings. An empty result replaces the stored index. SMB and
 * WebDAV leave it false so a failed PROPFIND cannot wipe the cache.
 * [trustMissingDirectories] also permits a local folder to become files-only:
 * local refresh already verifies deleted folders before reaching the writer.
 */
fun shouldKeepPreviousFolderIndex(
    previous: List<BrowseEntryRemote>,
    next: List<BrowseEntryRemote>,
    zipAsDir: Boolean = true,
    trustEmpty: Boolean = false,
    trustMissingDirectories: Boolean = false,
): Boolean {
    if (previous.isEmpty()) return false
    if (next.isEmpty()) return !trustEmpty
    if (isShallowIncompleteListing(next) && !isShallowIncompleteListing(previous)) return true
    val prevDirs = indexKeepDirectoryNames(previous, zipAsDir)
    val nextDirs = indexKeepDirectoryNames(next, zipAsDir)
    return !trustMissingDirectories && prevDirs.isNotEmpty() && nextDirs.isEmpty()
}

/**
 * Directories that count for [shouldKeepPreviousFolderIndex]. Zip/cbz fake folders
 * are omitted when zip-as-dir is off so a refresh can replace them with ArchiveGallery.
 */
fun indexKeepDirectoryNames(entries: List<BrowseEntryRemote>, zipAsDir: Boolean): Set<String> {
    val names = cachedDirectDirectoryNames(entries)
    if (zipAsDir) return names
    return names.filterNotTo(HashSet()) { isZipArchiveFileName(it) }
}

/**
 * RAM shallow stubs (cancelled deep classify / force-refresh paint) must not hide a
 * complete disk index — otherwise the next visit full-rescans and may persist Empty
 * shells over the real tree.
 */
fun selectCachedFolderListing(
    ramEntries: List<BrowseEntryRemote>?,
    ramSessionCurrent: Boolean,
    diskEntries: List<BrowseEntryRemote>?,
): Pair<List<BrowseEntryRemote>, Boolean>? {
    // This process already finished a full/slim list — slim must not replace it
    // with a disk hydrate that has not been parsed yet.
    if (ramEntries != null && ramSessionCurrent && !isShallowIncompleteListing(ramEntries)) {
        return ramEntries to true
    }
    // Non-current RAM (overlay / library stub / previous-process hydrate) can look
    // complete while JSON is still unread. Prefer the disk listing so slim waits
    // for parse and cannot wipe a richer index.
    if (diskEntries != null && !isShallowIncompleteListing(diskEntries)) {
        return diskEntries to false
    }
    if (ramEntries != null && !isShallowIncompleteListing(ramEntries)) {
        return ramEntries to ramSessionCurrent
    }
    if (diskEntries != null) return diskEntries to false
    if (ramEntries != null) return ramEntries to ramSessionCurrent
    return null
}

/**
 * Basename set of live non-directory children (skips protected names).
 * Dot / protocol-hidden files stay in the set so slim refresh can retag them
 * instead of treating them as absent.
 */
fun liveDirectFileNames(liveChildren: List<RemoteChild>): Set<String> = liveChildren.asSequence()
    .filter { !it.isDirectory && !isProtectedSystemName(it.name) }
    .map { it.name }
    .toSet()

/**
 * Basename set of cached **direct** file rows (not promoted multi-segment paths).
 * Current-dir [BrowseEntryRemote.FolderGallery] (`relativeName` empty) contributes its
 * [BrowseEntryRemote.FolderGallery.imageFileNames].
 */
fun cachedDirectFileNames(cachedEntries: List<BrowseEntryRemote>): Set<String> {
    fun norm(path: String) = path.replace('\\', '/').trim('/')
    val names = HashSet<String>()
    for (entry in cachedEntries) {
        when (entry) {
            is BrowseEntryRemote.ArchiveGallery -> {
                if (entry.parentRelativeName.isEmpty()) names += entry.fileName
            }
            is BrowseEntryRemote.VideoFile -> {
                val path = norm(entry.fileName)
                if (path.isNotEmpty() && '/' !in path) names += path
            }
            is BrowseEntryRemote.RegularFile -> {
                val path = norm(entry.fileName)
                if (path.isNotEmpty() && '/' !in path) names += path
            }
            is BrowseEntryRemote.FolderGallery -> {
                if (norm(entry.relativeName).isEmpty()) {
                    names.addAll(entry.imageFileNames)
                }
            }
            is BrowseEntryRemote.Directory -> Unit
        }
    }
    return names
}

/**
 * Direct folders that need a `.nomedia` peek before [applySlimDirectoryHidden].
 *
 * Protocol / dot hidden is already on the live row, so those folders are not
 * returned. A cached hidden folder whose live row is not protocol-hidden still
 * needs a peek before the tag is cleared (it may be `.nomedia`). A known mtime
 * change means a child was added or removed. [recheckUnknownMtime] covers SAF
 * listings that never supply a directory mtime.
 */
fun directoriesNeedingNomediaRecheck(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
    recheckUnknownMtime: Boolean = false,
): List<RemoteChild> {
    val cachedDirs = HashMap<String, BrowseEntryRemote.Directory>()
    for (entry in cachedEntries) {
        if (entry !is BrowseEntryRemote.Directory) continue
        val path = entry.relativeName.replace('\\', '/').trim('/')
        if (path.isEmpty() || '/' in path) continue
        if (isZipArchiveFileName(path)) continue
        cachedDirs[path] = entry
    }
    if (cachedDirs.isEmpty()) return emptyList()
    val out = ArrayList<RemoteChild>()
    for (child in liveChildren) {
        if (!child.isDirectory || isProtectedSystemName(child.name) || isDotHiddenName(child.name)) continue
        if (isZipArchiveFileName(child.name) || child.hidden) continue
        val cached = cachedDirs[child.name] ?: continue
        val cachedMtime = cached.lastModifiedMs
        val liveMtime = child.lastModifiedMs
        val mtimeChanged = cachedMtime > 0L && liveMtime > 0L && cachedMtime != liveMtime
        // Cached mtime was never stored (older SAF index). One probe learns `.nomedia`.
        val learnedMtime = cachedMtime == 0L && liveMtime > 0L && !cached.hidden
        val unknownMtime = recheckUnknownMtime &&
            cachedMtime == 0L &&
            liveMtime == 0L &&
            !cached.hidden
        if (cached.hidden || mtimeChanged || learnedMtime || unknownMtime) out += child
    }
    return out
}

/**
 * Peek [directoriesNeedingNomediaRecheck] and return (probed names, names that
 * contain `.nomedia`). Listing is the caller's (SMB / WebDAV child list).
 */
suspend fun probeNomediaDirectories(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
    recheckUnknownMtime: Boolean = false,
    listChildren: suspend (String) -> List<RemoteChild>,
): Pair<Set<String>, Set<String>> {
    val candidates = directoriesNeedingNomediaRecheck(
        cachedEntries,
        liveChildren,
        recheckUnknownMtime,
    )
    if (candidates.isEmpty()) return emptySet<String>() to emptySet()
    val probed = HashSet<String>(candidates.size)
    val hits = HashSet<String>()
    for (child in candidates) {
        probed += child.name
        val listed = listChildren(child.name)
        if (listed.any { !it.isDirectory && it.name == NOMEDIA_NAME }) hits += child.name
    }
    return probed to hits
}

/**
 * Copy live hidden tags onto an existing slim listing.
 *
 * [nomediaProbed] are folders just checked for `.nomedia`. Names in
 * [nomediaHit] contain that file. Folders outside the probe keep a cached
 * `.nomedia` tag when the live row is not itself protocol-hidden.
 * Promoted rows under a retagged folder follow the folder. Dot names stay hidden.
 */
fun applySlimDirectoryHidden(
    entries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
    nomediaProbed: Set<String> = emptySet(),
    nomediaHit: Set<String> = emptySet(),
): List<BrowseEntryRemote> {
    val liveDirs = HashMap<String, RemoteChild>()
    for (child in liveChildren) {
        if (!child.isDirectory || isProtectedSystemName(child.name)) continue
        if (isZipArchiveFileName(child.name)) continue
        liveDirs[child.name] = child
    }
    if (liveDirs.isEmpty()) return entries
    return entries.map { entry ->
        val root = browseEntryFolderRoot(entry) ?: return@map entry
        val live = liveDirs[root] ?: return@map entry
        val protocol = live.hidden || isDotHiddenName(root)
        val folderHidden = when {
            protocol -> true
            root in nomediaProbed -> root in nomediaHit
            else -> null
        }
        val directDir = entry is BrowseEntryRemote.Directory &&
            entry.relativeName.replace('\\', '/').trim('/').let { it.isNotEmpty() && '/' !in it && it == root }
        if (directDir) {
            val hidden = folderHidden ?: entry.hidden
            val mtime = live.lastModifiedMs.takeIf { it > 0L } ?: entry.lastModifiedMs
            if (hidden == entry.hidden && mtime == entry.lastModifiedMs) {
                entry
            } else {
                entry.copy(hidden = hidden, lastModifiedMs = mtime)
            }
        } else if (folderHidden == null) {
            entry
        } else {
            val hidden = folderHidden || rowKeepsOwnHidden(entry)
            if (hidden == entry.hidden) entry else entry.withHidden(hidden)
        }
    }
}

/** Dot-named rows stay hidden when their parent folder is unhidden. */
private fun rowKeepsOwnHidden(entry: BrowseEntryRemote): Boolean {
    if (isDotHiddenName(entry.name)) return true
    val path = when (entry) {
        is BrowseEntryRemote.Directory -> entry.relativeName
        is BrowseEntryRemote.FolderGallery -> entry.relativeName
        is BrowseEntryRemote.ArchiveGallery -> entry.fileName
        is BrowseEntryRemote.VideoFile -> entry.fileName
        is BrowseEntryRemote.RegularFile -> entry.fileName
    }
    val base = path.replace('\\', '/').substringAfterLast('/')
    return isDotHiddenName(base)
}

private fun BrowseEntryRemote.withHidden(hidden: Boolean): BrowseEntryRemote = when (this) {
    is BrowseEntryRemote.Directory -> copy(hidden = hidden)
    is BrowseEntryRemote.FolderGallery -> copy(hidden = hidden)
    is BrowseEntryRemote.ArchiveGallery -> copy(hidden = hidden)
    is BrowseEntryRemote.VideoFile -> copy(hidden = hidden)
    is BrowseEntryRemote.RegularFile -> copy(hidden = hidden)
}

/** True when direct file basenames match (no add/remove). Metadata is patched separately. */
fun slimDirectFilesUnchanged(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): Boolean = cachedDirectFileNames(cachedEntries) == liveDirectFileNames(liveChildren)

/**
 * Hidden directories that were only shallow-tagged ([DirPresence.Empty] + [BrowseEntryRemote.hidden])
 * need a full classify pass when the user turns **Hidden files** on.
 * Includes dot-named folders (`.Trash`) so the hidden-files toggle can show them.
 */
fun hiddenDirectoriesNeedingDeepScan(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): List<RemoteChild> {
    val shallowHidden = cachedEntries.asSequence()
        .filterIsInstance<BrowseEntryRemote.Directory>()
        .filter {
            it.hidden &&
                it.presence == DirPresence.Empty &&
                '/' !in it.relativeName.replace('\\', '/')
        }
        .map { it.relativeName.substringAfterLast('/').ifEmpty { it.name } }
        .toSet()
    if (shallowHidden.isEmpty()) return emptyList()
    return liveChildren.filter {
        it.isDirectory &&
            !isProtectedSystemName(it.name) &&
            it.name in shallowHidden
    }
}

/**
 * Existing direct folders whose live mtime differs from the cached listing.
 *
 * Slim already deep-classifies [RemoteDirectorySlimPlan.addedDirectories]. A known
 * mtime change means children were added or removed under that folder, so it needs
 * the same classify pass. Zip-as-dir rows are excluded (zip file size/mtime is
 * handled via [BrowseEntryRemote.Directory.zipStale]).
 */
fun directoriesNeedingDeepScanOnMtimeChange(
    cachedEntries: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
): List<RemoteChild> {
    val cachedMtimes = HashMap<String, Long>()
    for (entry in cachedEntries) {
        if (entry !is BrowseEntryRemote.Directory) continue
        val path = entry.relativeName.replace('\\', '/').trim('/')
        if (path.isEmpty() || '/' in path) continue
        if (isZipArchiveFileName(path)) continue
        cachedMtimes[path] = entry.lastModifiedMs
    }
    if (cachedMtimes.isEmpty()) return emptyList()
    val out = ArrayList<RemoteChild>()
    for (child in liveChildren) {
        if (!child.isDirectory || isProtectedSystemName(child.name)) continue
        if (isZipArchiveFileName(child.name)) continue
        val cachedMtime = cachedMtimes[child.name] ?: continue
        val liveMtime = child.lastModifiedMs
        if (cachedMtime > 0L && liveMtime > 0L && cachedMtime != liveMtime) {
            out += child
        }
    }
    return out
}

/**
 * Keep complete folder-gallery page lists when a newer listing regresses them
 * (empty / [BrowseEntryRemote.FolderGallery.pageCountCapped]). Identity is
 * normalized [BrowseEntryRemote.FolderGallery.relativeName].
 *
 * Protects History sibling / full re-list / slim reclassify from wiping names that
 * [FolderGalleryIndex] and the reader already relied on.
 */
fun preferCompleteFolderGalleries(
    previous: List<BrowseEntryRemote>,
    next: List<BrowseEntryRemote>,
): List<BrowseEntryRemote> {
    fun norm(path: String) = path.replace('\\', '/').trim('/')
    val prevComplete = previous.asSequence()
        .filterIsInstance<BrowseEntryRemote.FolderGallery>()
        .filter { !it.pageCountCapped && it.imageFileNames.isNotEmpty() }
        .associateBy { norm(it.relativeName) }
    if (prevComplete.isEmpty()) return preferKnownArchivePageCounts(previous, next)
    val folders = next.map { entry ->
        if (entry !is BrowseEntryRemote.FolderGallery) return@map entry
        val old = prevComplete[norm(entry.relativeName)] ?: return@map entry
        val newPoor = entry.pageCountCapped || entry.imageFileNames.isEmpty()
        if (!newPoor) return@map entry
        entry.copy(
            pageCount = old.pageCount,
            pageCountCapped = false,
            coverFileName = entry.coverFileName ?: old.coverFileName,
            imageFileNames = old.imageFileNames,
        )
    }
    return preferKnownArchivePageCounts(previous, folders)
}

/**
 * Keep a previously counted archive page total when a newer listing has 0
 * (slim / shallow / failed recount) and the file size still matches.
 */
fun preferKnownArchivePageCounts(
    previous: List<BrowseEntryRemote>,
    next: List<BrowseEntryRemote>,
): List<BrowseEntryRemote> {
    val prevKnown = previous.asSequence()
        .filterIsInstance<BrowseEntryRemote.ArchiveGallery>()
        .filter { it.pageCount > 0 }
        .associateBy { archiveGalleryKey(it) }
    if (prevKnown.isEmpty()) return next
    return next.map { entry ->
        if (entry !is BrowseEntryRemote.ArchiveGallery || entry.pageCount > 0) return@map entry
        val old = prevKnown[archiveGalleryKey(entry)] ?: return@map entry
        if (entry.size > 0L && old.size > 0L && entry.size != old.size) return@map entry
        entry.copy(pageCount = old.pageCount)
    }
}

private fun archiveGalleryKey(entry: BrowseEntryRemote.ArchiveGallery): String {
    val parent = entry.parentRelativeName.replace('\\', '/').trim('/')
    val file = entry.fileName.replace('\\', '/').trim('/')
    return if (parent.isEmpty()) file else "$parent/$file"
}

/**
 * Drop rows for [RemoteDirectorySlimPlan.removedDirectoryNames] (reclassify), mark
 * [RemoteDirectorySlimPlan.unreachableDirectoryNames] without dropping them or their
 * promotions, and recover [RemoteDirectorySlimPlan.recoveredDirectoryNames] in place.
 * Existing folders keep their cached metadata; direct files are refreshed afterward
 * by [replaceSlimDirectFilesFromLive].
 */
fun mergeRemoteDirectorySlimRefresh(
    cachedEntries: List<BrowseEntryRemote>,
    plan: RemoteDirectorySlimPlan,
    addedEntries: List<BrowseEntryRemote>,
): List<BrowseEntryRemote> {
    val addedDirectoryNames = plan.addedDirectories.mapTo(HashSet()) { it.name }
    fun normalizedPath(path: String): String = path.replace('\\', '/').trim('/')

    fun folderRoot(entry: BrowseEntryRemote): String? {
        val path = when (entry) {
            is BrowseEntryRemote.Directory -> entry.relativeName
            is BrowseEntryRemote.FolderGallery -> entry.relativeName
            is BrowseEntryRemote.ArchiveGallery -> entry.parentRelativeName
            is BrowseEntryRemote.VideoFile -> entry.fileName.takeIf { '/' in normalizedPath(it) }
            is BrowseEntryRemote.RegularFile -> entry.fileName.takeIf { '/' in normalizedPath(it) }
        } ?: return null
        return normalizedPath(path).takeIf { it.isNotEmpty() }?.substringBefore('/')
    }

    // A same-name direct file may have been replaced by the newly added folder.
    fun directFileName(entry: BrowseEntryRemote): String? {
        val path = when (entry) {
            is BrowseEntryRemote.ArchiveGallery ->
                entry.fileName.takeIf { entry.parentRelativeName.isEmpty() }
            is BrowseEntryRemote.VideoFile -> entry.fileName
            is BrowseEntryRemote.RegularFile -> entry.fileName
            else -> null
        } ?: return null
        return normalizedPath(path).takeIf { it.isNotEmpty() && '/' !in it }
    }

    fun applyUnreachableFlags(entry: BrowseEntryRemote): BrowseEntryRemote {
        if (entry !is BrowseEntryRemote.Directory) return entry
        val path = normalizedPath(entry.relativeName)
        if (path.isEmpty() || '/' in path) return entry
        return when (path) {
            in plan.unreachableDirectoryNames -> entry.copy(unreachable = true)
            in plan.recoveredDirectoryNames -> entry.copy(unreachable = false)
            else -> entry
        }
    }

    val merged = buildList(cachedEntries.size + addedEntries.size) {
        cachedEntries.mapNotNullTo(this) { entry ->
            val root = folderRoot(entry)
            val directFile = directFileName(entry)
            if (root != null && root in plan.removedDirectoryNames) return@mapNotNullTo null
            if (directFile != null && directFile in addedDirectoryNames) return@mapNotNullTo null
            applyUnreachableFlags(entry)
        }
        addAll(addedEntries)
    }
    val sorted = buildList(merged.size) {
        addAll(merged.filterIsInstance<BrowseEntryRemote.Directory>().sortedWith { a, b -> naturalCompare(a.name, b.name) })
        addAll(merged.filterIsInstance<BrowseEntryRemote.FolderGallery>().sortedWith { a, b -> naturalCompare(a.name, b.name) })
        addAll(merged.filterIsInstance<BrowseEntryRemote.ArchiveGallery>().sortedWith { a, b -> naturalCompare(a.name, b.name) })
        addAll(merged.filterIsInstance<BrowseEntryRemote.VideoFile>().sortedWith { a, b -> naturalCompare(a.name, b.name) })
        addAll(merged.filterIsInstance<BrowseEntryRemote.RegularFile>().sortedWith { a, b -> naturalCompare(a.name, b.name) })
    }
    // Reclassified dirs may return capped/empty galleries; keep prior complete page lists.
    return preferCompleteFolderGalleries(cachedEntries, sorted)
}

/** Direct-folder root of a classified row (`Videos` from `Videos/leaf`). */
fun browseEntryFolderRoot(entry: BrowseEntryRemote): String? {
    fun normalizedPath(path: String): String = path.replace('\\', '/').trim('/')
    val path = when (entry) {
        is BrowseEntryRemote.Directory -> entry.relativeName
        is BrowseEntryRemote.FolderGallery -> entry.relativeName
        is BrowseEntryRemote.ArchiveGallery -> entry.parentRelativeName
        is BrowseEntryRemote.VideoFile -> entry.fileName.takeIf { '/' in normalizedPath(it) }
        is BrowseEntryRemote.RegularFile -> entry.fileName.takeIf { '/' in normalizedPath(it) }
    } ?: return null
    return normalizedPath(path).takeIf { it.isNotEmpty() }?.substringBefore('/')
}

/** True when this row is an unreachable folder or a promotion under one. */
fun BrowseEntryRemote.isUnderUnreachableFolder(unreachableRoots: Set<String>): Boolean {
    if (this is BrowseEntryRemote.Directory && unreachable) return true
    if (unreachableRoots.isEmpty()) return false
    val root = browseEntryFolderRoot(this) ?: return false
    return root in unreachableRoots
}

/**
 * Reconcile **direct** files against the live parent listing while keeping the composed
 * cache shape:
 * - surviving archive/video/regular rows (including loose images and dot files): **patch size/mtime/hidden**
 * - zip-as-dir Directory rows: patch live zip size/mtime and set [BrowseEntryRemote.Directory.zipStale]
 * - missing direct files: drop
 * - new non-image files: classify only the delta
 * - new images: RegularFile rows (Folder mode) + current-dir FolderGallery (Photo mode)
 * - current-dir image gallery (`relativeName` ""): rebuild name list from live images
 * - promoted multi-segment rows / child galleries: keep
 */
fun replaceSlimDirectFilesFromLive(
    merged: List<BrowseEntryRemote>,
    liveChildren: List<RemoteChild>,
    currentDirName: String,
): List<BrowseEntryRemote> {
    fun norm(path: String) = path.replace('\\', '/').trim('/')

    val liveFiles = liveChildren.filter {
        !it.isDirectory && !isProtectedSystemName(it.name)
    }
    val liveByName = liveFiles.associateBy { it.name }

    val dirs = ArrayList<BrowseEntryRemote.Directory>()
    val promotedGalleries = ArrayList<BrowseEntryRemote.FolderGallery>()
    val archives = ArrayList<BrowseEntryRemote.ArchiveGallery>()
    val videos = ArrayList<BrowseEntryRemote.VideoFile>()
    val regularFiles = ArrayList<BrowseEntryRemote.RegularFile>()
    val seenDirectNames = HashSet<String>()

    for (entry in merged) {
        when (entry) {
            is BrowseEntryRemote.Directory -> {
                val zipName = ZipAsDirListing.zipFileSegment(
                    entry.relativeName.ifEmpty { entry.name },
                    entry.name,
                )
                val live = zipName?.let { liveByName[it] }
                if (live != null) {
                    seenDirectNames += zipName
                    val size = live.size.takeIf { it > 0L } ?: entry.size
                    val mtime = live.lastModifiedMs.takeIf { it > 0L } ?: entry.lastModifiedMs
                    val changed =
                        (live.size > 0L && entry.size > 0L && live.size != entry.size) ||
                            (
                                live.lastModifiedMs > 0L &&
                                    entry.lastModifiedMs > 0L &&
                                    live.lastModifiedMs != entry.lastModifiedMs
                                )
                    dirs += entry.copy(
                        size = size,
                        lastModifiedMs = mtime,
                        zipStale = entry.zipStale || changed,
                    )
                } else {
                    dirs += entry
                }
            }
            is BrowseEntryRemote.FolderGallery -> {
                val rel = norm(entry.relativeName)
                if (rel.isNotEmpty()) {
                    val zipName = ZipAsDirListing.zipFileSegment(rel, entry.name)
                        ?.takeIf { '/' !in rel }
                    val live = zipName?.let { liveByName[it] }
                    if (live != null) {
                        seenDirectNames += zipName
                        promotedGalleries += entry.copy(
                            size = live.size.takeIf { it > 0L } ?: entry.size,
                            lastModifiedMs = live.lastModifiedMs.takeIf { it > 0L }
                                ?: entry.lastModifiedMs,
                        )
                    } else {
                        promotedGalleries += entry
                    }
                }
                // relativeName "" rebuilt from live images below.
            }
            is BrowseEntryRemote.ArchiveGallery -> {
                if (entry.parentRelativeName.isNotEmpty()) {
                    archives += entry
                } else {
                    val live = liveByName[entry.fileName]
                    if (live != null) {
                        seenDirectNames += entry.fileName
                        archives += entry.copy(
                            size = live.size,
                            lastModifiedMs = live.lastModifiedMs,
                            addedAtMs = live.createdAtMs.takeIf { it > 0 } ?: entry.addedAtMs,
                            hidden = live.hidden || isDotHiddenName(entry.fileName),
                            pageCount = if (live.size == entry.size) {
                                entry.pageCount
                            } else {
                                0
                            },
                        )
                    }
                }
            }
            is BrowseEntryRemote.VideoFile -> {
                val path = norm(entry.fileName)
                if ('/' in path) {
                    videos += entry
                } else {
                    val live = liveByName[path]
                    if (live != null) {
                        seenDirectNames += path
                        videos += entry.copy(
                            size = live.size,
                            lastModifiedMs = live.lastModifiedMs,
                            addedAtMs = live.createdAtMs.takeIf { it > 0 } ?: entry.addedAtMs,
                            hidden = live.hidden || isDotHiddenName(path),
                        )
                    }
                }
            }
            is BrowseEntryRemote.RegularFile -> {
                val path = norm(entry.fileName)
                if ('/' in path) {
                    regularFiles += entry
                } else {
                    val live = liveByName[path]
                    if (live != null) {
                        seenDirectNames += path
                        regularFiles += entry.copy(
                            size = live.size,
                            lastModifiedMs = live.lastModifiedMs,
                            addedAtMs = live.createdAtMs.takeIf { it > 0 } ?: entry.addedAtMs,
                            hidden = live.hidden || isDotHiddenName(path),
                        )
                    }
                }
            }
        }
    }

    // Classify only brand-new non-image files (archives / videos / other).
    val newFiles = liveFiles.filter { it.name !in seenDirectNames }
    val newNonImage = newFiles.filter { !isImageFileName(it.name) }
    if (newNonImage.isNotEmpty()) {
        val added = classifyRemoteListingWithPeeks(
            currentDirName = currentDirName.ifEmpty { "Gallery" },
            entries = newNonImage,
            childPeeks = emptyMap(),
            grandPeeks = emptyMap(),
        )
        for (entry in added) {
            when (entry) {
                is BrowseEntryRemote.ArchiveGallery -> archives += entry
                is BrowseEntryRemote.VideoFile -> videos += entry
                is BrowseEntryRemote.RegularFile -> regularFiles += entry
                else -> Unit
            }
        }
    }
    for (img in newFiles) {
        if (!isImageFileName(img.name)) continue
        regularFiles += BrowseEntryRemote.RegularFile(
            name = img.name,
            size = img.size,
            lastModifiedMs = img.lastModifiedMs,
            addedAtMs = img.createdAtMs,
            hidden = img.hidden || isDotHiddenName(img.name),
        )
    }

    // Current-dir gallery from live image basenames (no per-file reclassify).
    val imageNames = liveFiles.asSequence()
        .filter { isImageFileName(it.name) && !(it.hidden || isDotHiddenName(it.name)) }
        .map { it.name }
        .sortedWith(::naturalCompareDisplayName)
        .toList()
    val currentDirGallery = if (imageNames.isNotEmpty()) {
        BrowseEntryRemote.FolderGallery(
            name = currentDirName.ifEmpty { "Gallery" },
            relativeName = "",
            pageCount = imageNames.size,
            pageCountCapped = false,
            coverFileName = imageNames.firstOrNull { isThumbnailImageFileName(it) },
            imageFileNames = imageNames,
        )
    } else {
        null
    }

    return buildList(
        dirs.size + promotedGalleries.size + (if (currentDirGallery != null) 1 else 0) +
            archives.size + videos.size + regularFiles.size,
    ) {
        addAll(dirs)
        addAll(promotedGalleries)
        if (currentDirGallery != null) add(currentDirGallery)
        addAll(archives)
        addAll(videos)
        addAll(regularFiles)
    }
}

/**
 * Max immediate child directories of a subfolder for which we also peek leaves and
 * may promote leaf galleries onto the parent listing.
 */
const val SMB_PROMOTE_MAX_LEAVES = 3

/** Display name for gallery S after leaf promotion (`@S` sorts first). */
fun promotedSubGalleryName(subName: String) = "@$subName"

/**
 * Child directory that counts for structure / grand-peek promote.
 * [isSampleDirName] folders are ignored so a single-video dir that only has a
 * `sample/` preview leaf still classifies as VideoOnly and can promote the file.
 */
fun isPromotableLeafDirName(name: String): Boolean = !name.startsWith('.') &&
    !isProtectedSystemName(name) &&
    !isOsMetadataJunkName(name) &&
    !isSampleDirName(name)

/**
 * Classify an SMB (or other remote) directory listing.
 *
 * Unlike local SAF, remote [share.list] already returns every child name, so the
 * local [BROWSE_IMAGE_SCAN_CAP] early-exit does not save network work — we keep full
 * image lists and exact page counts here.
 *
 * [grandPeeks] keys are `SubName/LeafName` (relative to the listed dir).
 * Promote fills all leaves when count is 1..[SMB_PROMOTE_MAX_LEAVES]; when more,
 * gateways may still supply the first leaf for folder-thumb cover only (not promote).
 *
 * Scan order (by design): **S is listed first** (to discover leaves), then each leaf.
 * Dual gallery for images **in S** reuses the first peek of S — no third scan of S.
 * Peeks are stored on [BrowseSession] under the child path so entering S does not
 * list S (or its already-peeked leaves) again.
 */
fun classifyRemoteListingWithPeeks(
    currentDirName: String,
    entries: List<RemoteChild>,
    childPeeks: Map<String, List<RemoteChild>>,
    grandPeeks: Map<String, List<RemoteChild>> = emptyMap(),
    /**
     * Zip/cbz files are enterable folders. Tag dirs that contain them so Document
     * mode can reach documents inside zip-as-dir (same idea as [sawArchive] for Galleries).
     */
    zipAsDir: Boolean = false,
    /**
     * Zip interior listings. Video members are not folder covers there.
     * A zip file shown as a directory skips videos even when this is false.
     */
    skipVideoCovers: Boolean = false,
    plain: Boolean = false,
): List<BrowseEntryRemote> {
    // Zip interiors pass skipVideoCovers = true. The General “Video folder cover”
    // pref only gates paint / extract, not cover-path discovery here.
    val dirs = ArrayList<BrowseEntryRemote.Directory>()
    val leafGalleries = ArrayList<BrowseEntryRemote.FolderGallery>()
    var coverFileName: String? = null
    val imageNames = ArrayList<String>()
    val archives = ArrayList<BrowseEntryRemote.ArchiveGallery>()
    val videos = ArrayList<BrowseEntryRemote.VideoFile>()
    val regularFiles = ArrayList<BrowseEntryRemote.RegularFile>()

    for (e in entries) {
        if (isProtectedSystemName(e.name)) continue
        when {
            e.isDirectory -> {
                // No peek key → either cold shallow (paint now) or intentionally skipped
                // (dot / known-hidden when Hidden off). Only unknown dirs become Pending.
                if (!childPeeks.containsKey(e.name)) {
                    val dot = isDotHiddenName(e.name)
                    val hidden = e.hidden || dot
                    dirs += BrowseEntryRemote.Directory(
                        name = e.name,
                        hasVideo = false,
                        hasGallery = false,
                        presence = when {
                            plain -> DirPresence.Navigable
                            hidden -> DirPresence.Empty
                            else -> DirPresence.Pending
                        },
                        lastModifiedMs = e.lastModifiedMs,
                        size = e.size,
                        hidden = hidden,
                    )
                    continue
                }
                val peek = childPeeks.getValue(e.name)
                val entryHidden = peekIndicatesHiddenDir(e.name, peek, e.hidden)
                // Deep peek skipped (browse hidden off): keep a tagged Directory shell only.
                if (entryHidden && peek.isEmpty()) {
                    dirs += BrowseEntryRemote.Directory(
                        name = e.name,
                        hasVideo = false,
                        hasGallery = false,
                        presence = DirPresence.Empty,
                        lastModifiedMs = e.lastModifiedMs,
                        size = e.size,
                        hidden = true,
                    )
                    continue
                }
                val sHasVideo = peek.any {
                    !it.isDirectory && !it.name.startsWith('.') &&
                        !isProtectedSystemName(it.name) && (it.name.endsWith(".iso", true) || isBrowseVideoEntry(it.name, it.mimeType))
                }
                // Exclude sample/ so 1 real leaf + sample still promotes; sample never grand-peeked.
                val leaves = peek.filter { it.isDirectory && isPromotableLeafDirName(it.name) }
                // Only classify/promote from the shared second scan when every requested
                // leaf has a result. A grand peek belonging to another sibling must not
                // make a missing leaf look empty and hide its real directory.
                val hasAllGrandPeeks = leaves.all { leaf ->
                    grandPeeks.containsKey("${e.name}/${leaf.name}")
                }
                val canPromote = leaves.size in 1..SMB_PROMOTE_MAX_LEAVES && hasAllGrandPeeks

                if (canPromote) {
                    // Promote image leaves as @ galleries and every video-bearing leaf as @ dirs
                    // (or single-video file rows). Never promote archives / navigable deeper leaves.
                    // Sample leaves and sample-* files are excluded from video promote/tag.
                    data class PromotedGalleryLeaf(
                        val leafName: String,
                        val relativeName: String,
                        val kind: RemoteChildKind.LeafGallery,
                    )
                    data class PromotedVideoLeaf(
                        val leafName: String,
                        val relativeName: String,
                        val lastModifiedMs: Long = 0L,
                        /** Video basename under [relativeName]. */
                        val coverFileName: String? = null,
                    )

                    /** Single video file lifted to parent Videos section (`@S-leaf` display). */
                    data class PromotedVideoFile(
                        val leafName: String,
                        val relativeFile: String,
                        val size: Long = 0L,
                        val lastModifiedMs: Long = 0L,
                    )
                    val galleryLeaves = ArrayList<PromotedGalleryLeaf>()
                    val videoLeaves = ArrayList<PromotedVideoLeaf>()
                    val videoFiles = ArrayList<PromotedVideoFile>()
                    // Navigable leaf = has subdirs and/or archives (must enter to open archives).
                    var hasNavigableLeaf = false
                    var leafHasVideo = false
                    var leafHasGallery = false
                    var leafHasDocument = false
                    // Folder-thumb cover for real dir S (image, else video, else archive/PDF).
                    val sCoverFileName = remoteDirCoverFileName(
                        peek,
                        e.name,
                        leaves,
                        grandPeeks,
                        skipVideoCovers = skipVideoCovers || (zipAsDir && isZipArchiveFileName(e.name)),
                    )
                    val sHasImages = peek.any {
                        !it.isDirectory && !it.name.startsWith('.') &&
                            !isProtectedSystemName(it.name) && isImageFileName(it.name)
                    }
                    // Archives and packaged ebooks in S → keep dir S (never promote them to parent).
                    val sHasArchives = peek.any {
                        !it.isDirectory && !it.name.startsWith('.') &&
                            !isProtectedSystemName(it.name) && isBrowsePhotoGalleryFileName(it.name)
                    }
                    val sHasDocuments = peek.any {
                        !it.isDirectory && !it.name.startsWith('.') &&
                            !isProtectedSystemName(it.name) &&
                            (
                                isBrowseDocumentFileName(it.name) ||
                                    (zipAsDir && isZipArchiveFileName(it.name))
                                )
                    }
                    for (leaf in leaves) {
                        val key = "${e.name}/${leaf.name}"
                        val leafPeek = grandPeeks[key].orEmpty()
                        val sampleLeaf = isSampleDirName(leaf.name)
                        val leafKind = classifyRemoteChild(leaf.name, leafPeek, zipAsDir)
                        if (leafKind.hasDocument) leafHasDocument = true
                        when (leafKind) {
                            is RemoteChildKind.LeafGallery -> {
                                galleryLeaves += PromotedGalleryLeaf(leaf.name, key, leafKind)
                                // Sample folder: gallery promote only, never video tag/dir.
                                // One browse video (+ images/nfo/other non-video) → file promote,
                                // not a virtual video dir.
                                if (!sampleLeaf && leafKind.hasVideo) {
                                    val single = leafKind.videoFileNames.singleOrNull()
                                    if (single != null) {
                                        val (sz, mod) = leafPeek.remoteFileAttrs(single)
                                        videoFiles += PromotedVideoFile(
                                            leafName = leaf.name,
                                            relativeFile = "$key/$single",
                                            size = sz,
                                            lastModifiedMs = mod,
                                        )
                                    } else {
                                        videoLeaves += PromotedVideoLeaf(
                                            leafName = leaf.name,
                                            relativeName = key,
                                            lastModifiedMs = leaf.lastModifiedMs,
                                            coverFileName = promotedVideoCoverName(
                                                leafPeek,
                                                e.name,
                                                zipAsDir,
                                                skipVideoCovers,
                                            ),
                                        )
                                    }
                                    leafHasVideo = true
                                }
                            }
                            is RemoteChildKind.Navigable -> {
                                hasNavigableLeaf = true
                                if (!sampleLeaf && leafKind.hasVideo) leafHasVideo = true
                                if (leafKind.hasGallery) leafHasGallery = true
                                // One video beside an archive lifts to the parent. The
                                // archive stays a photo route and does not tag video.
                                val single = if (sampleLeaf) {
                                    null
                                } else {
                                    leafKind.videoFileNames.singleOrNull()
                                }
                                if (single != null) {
                                    val (sz, mod) = leafPeek.remoteFileAttrs(single)
                                    videoFiles += PromotedVideoFile(
                                        leafName = leaf.name,
                                        relativeFile = "$key/$single",
                                        size = sz,
                                        lastModifiedMs = mod,
                                    )
                                }
                            }
                            is RemoteChildKind.VideoOnly -> {
                                if (sampleLeaf) {
                                    // Skip video promote/tag for Sample leaves.
                                } else {
                                    // One video (+ any non-video junk) → file promote; else video dir.
                                    val single = leafKind.videoFileNames.singleOrNull()
                                    if (single != null) {
                                        val (sz, mod) = leafPeek.remoteFileAttrs(single)
                                        videoFiles += PromotedVideoFile(
                                            leafName = leaf.name,
                                            relativeFile = "$key/$single",
                                            size = sz,
                                            lastModifiedMs = mod,
                                        )
                                        leafHasVideo = true
                                    } else {
                                        videoLeaves += PromotedVideoLeaf(
                                            leafName = leaf.name,
                                            relativeName = key,
                                            lastModifiedMs = leaf.lastModifiedMs,
                                            coverFileName = promotedVideoCoverName(
                                                leafPeek,
                                                e.name,
                                                zipAsDir,
                                                skipVideoCovers,
                                            ),
                                        )
                                        leafHasVideo = true
                                    }
                                }
                            }
                            is RemoteChildKind.Empty -> Unit
                        }
                    }
                    val sHasVideoFlag = sHasVideo || leafHasVideo
                    val sHasDocumentFlag = sHasDocuments || leafHasDocument
                    // Gallery leaves and direct images already have promoted/dual gallery rows.
                    // The real S directory is gallery-related only when unpromoted content still
                    // requires entering it (an archive or a navigable deeper leaf).
                    val sHasGalleryFlag = sHasArchives || leafHasGallery
                    // After promoting video-bearing leaves, only keep S when photo/video
                    // still needs enter (navigable leaf, archives, or direct videos).
                    // A document file is [hasDocument] only — it does not make S navigable.
                    val keepDirS = hasNavigableLeaf || sHasArchives || sHasVideo
                    val promotedAnything =
                        galleryLeaves.isNotEmpty() || videoLeaves.isNotEmpty() || videoFiles.isNotEmpty()

                    if (promotedAnything) {
                        // Prefer @S when a single real gallery leaf is promoted and S has no dual.
                        // Empty sibling leaves are ignored for this naming.
                        val useBareAtSGallery = galleryLeaves.size == 1 && !sHasImages
                        for (g in galleryLeaves) {
                            val display = if (useBareAtSGallery) {
                                promotedSubGalleryName(e.name)
                            } else {
                                "@${e.name}-${g.leafName}"
                            }
                            leafGalleries += BrowseEntryRemote.FolderGallery(
                                name = display,
                                relativeName = g.relativeName,
                                pageCount = g.kind.pageCount,
                                pageCountCapped = false,
                                coverFileName = g.kind.coverFileName,
                                imageFileNames = g.kind.imageFileNames,
                                hidden = entryHidden,
                                virtual = true,
                            )
                        }
                        // Dual gallery for images directly in S (from first peek of S — not re-scanned).
                        // Named @S so it sorts to the top of the gallery list with promotions.
                        if (sHasImages && galleryLeaves.isNotEmpty()) {
                            imagesInPeekAsGallery(
                                relativeName = e.name,
                                peek = peek,
                                displayName = promotedSubGalleryName(e.name),
                                hidden = entryHidden,
                                virtual = true,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                            )?.let { leafGalleries += it }
                        } else if (sHasImages && galleryLeaves.isEmpty()) {
                            // Video-only promote under S that also has direct images: list dual gallery
                            // under real S name (no gallery leaf bare @S claim).
                            imagesInPeekAsGallery(
                                relativeName = e.name,
                                peek = peek,
                                displayName = e.name,
                                hidden = entryHidden,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                            )?.let { leafGalleries += it }
                        }

                        // Virtual @ dirs for multi-video leaves (actual path = relativeName).
                        // Bare @S only when single video leaf/file and no name clash with gallery dual / @S.
                        val useBareAtSVideo = videoLeaves.size + videoFiles.size == 1 &&
                            galleryLeaves.isEmpty() &&
                            !sHasImages &&
                            !sHasVideo
                        for (v in videoLeaves) {
                            val display = if (useBareAtSVideo) {
                                promotedSubGalleryName(e.name)
                            } else {
                                "@${e.name}-${v.leafName}"
                            }
                            dirs += BrowseEntryRemote.Directory(
                                name = display,
                                relativeName = v.relativeName,
                                hasVideo = true,
                                hasGallery = false,
                                presence = DirPresence.PromotedVideoLeaf,
                                coverFileName = v.coverFileName,
                                lastModifiedMs = v.lastModifiedMs,
                                hidden = entryHidden,
                                virtual = true,
                            )
                        }
                        // Single-video leaves → parent Videos section (file open), not a dir row.
                        for (v in videoFiles) {
                            val display = if (useBareAtSVideo) {
                                promotedSubGalleryName(e.name)
                            } else {
                                "@${e.name}-${v.leafName}"
                            }
                            videos += BrowseEntryRemote.VideoFile(
                                name = display,
                                fileName = v.relativeFile,
                                size = v.size,
                                lastModifiedMs = v.lastModifiedMs,
                                hidden = entryHidden,
                                virtual = true,
                            )
                        }

                        // Always keep S in the full list: Navigable when still needed for enter;
                        // PromotedShell when only promoted leaves remain (Folder mode shows real S).
                        // If keepDirS and S has only images (no gallery leaves), dual already emitted.
                        val presence = when {
                            keepDirS -> DirPresence.Navigable
                            else -> DirPresence.PromotedShell
                        }
                        dirs += BrowseEntryRemote.Directory(
                            name = e.name,
                            relativeName = e.name,
                            hasVideo = sHasVideoFlag,
                            hasGallery = sHasGalleryFlag,
                            hasDocument = sHasDocumentFlag,
                            presence = presence,
                            coverFileName = sCoverFileName,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                            hidden = entryHidden,
                        )
                        continue
                    }

                    // No leaf was promotable (gallery or video-bearing).
                    // If nothing needs enter → still emit for Folder mode; content filters hide rows.
                    if (!keepDirS) {
                        if (sHasImages) {
                            imagesInPeekAsGallery(
                                relativeName = e.name,
                                peek = peek,
                                displayName = e.name,
                                hidden = entryHidden,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                            )?.let { leafGalleries += it }
                            dirs += BrowseEntryRemote.Directory(
                                name = e.name,
                                relativeName = e.name,
                                hasVideo = sHasVideoFlag,
                                hasGallery = true,
                                hasDocument = sHasDocumentFlag,
                                presence = DirPresence.LeafImages,
                                coverFileName = sCoverFileName,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                                hidden = entryHidden,
                            )
                        } else if (sHasVideoFlag) {
                            dirs += BrowseEntryRemote.Directory(
                                name = e.name,
                                relativeName = e.name,
                                hasVideo = true,
                                hasGallery = false,
                                hasDocument = sHasDocumentFlag,
                                presence = DirPresence.VideoOnly,
                                coverFileName = sCoverFileName,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                                hidden = entryHidden,
                            )
                        } else {
                            dirs += BrowseEntryRemote.Directory(
                                name = e.name,
                                relativeName = e.name,
                                hasVideo = false,
                                hasGallery = false,
                                hasDocument = sHasDocumentFlag,
                                presence = DirPresence.Empty,
                                coverFileName = sCoverFileName,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                                hidden = entryHidden,
                            )
                        }
                        continue
                    }

                    // The shared second wave completed but nothing was promotable. Classify S
                    // from that result instead of falling back to the one-level "has subdir =
                    // gallery navigation" assumption. This is the important empty/unrelated-dir
                    // fix for Galleries, while Video can still retain S via its independent tag.
                    if (sHasImages) {
                        imagesInPeekAsGallery(
                            relativeName = e.name,
                            peek = peek,
                            displayName = e.name,
                            hidden = entryHidden,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                        )?.let { leafGalleries += it }
                    }
                    dirs += BrowseEntryRemote.Directory(
                        name = e.name,
                        relativeName = e.name,
                        hasVideo = sHasVideoFlag,
                        hasGallery = sHasGalleryFlag,
                        hasDocument = sHasDocumentFlag,
                        presence = DirPresence.Navigable,
                        coverFileName = sCoverFileName,
                        lastModifiedMs = e.lastModifiedMs,
                        size = e.size,
                        hidden = entryHidden,
                    )
                    continue
                }

                when (val kind = classifyRemoteChild(e.name, peek, zipAsDir)) {
                    is RemoteChildKind.Navigable -> {
                        // One video next to an archive: photo stays navigable, the
                        // file is promoted. Archives are not a video route.
                        val singleVideo = kind.videoFileNames.singleOrNull()
                            ?.takeUnless { isSampleDirName(e.name) }
                        if (singleVideo != null) {
                            val (sz, mod) = peek.remoteFileAttrs(singleVideo)
                            videos += BrowseEntryRemote.VideoFile(
                                name = promotedSubGalleryName(e.name),
                                fileName = "${e.name}/$singleVideo",
                                size = sz,
                                lastModifiedMs = mod,
                                hidden = entryHidden,
                                virtual = true,
                            )
                        }
                        // Direct image, else leaf image, else video, else archive/PDF.
                        val navCover = remoteDirCoverFileName(
                            peek,
                            e.name,
                            leaves,
                            grandPeeks,
                            skipVideoCovers = skipVideoCovers || (zipAsDir && isZipArchiveFileName(e.name)),
                        )
                        dirs += BrowseEntryRemote.Directory(
                            name = e.name,
                            hasVideo = kind.hasVideo,
                            hasGallery = kind.hasGallery,
                            hasDocument = kind.hasDocument,
                            presence = DirPresence.Navigable,
                            coverFileName = navCover,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                            hidden = entryHidden,
                        )
                        // Mixed folder: also list as gallery for direct images.
                        kind.gallery?.let { g ->
                            leafGalleries += BrowseEntryRemote.FolderGallery(
                                name = e.name,
                                relativeName = e.name,
                                pageCount = g.pageCount,
                                pageCountCapped = false,
                                coverFileName = g.coverFileName,
                                imageFileNames = g.imageFileNames,
                                lastModifiedMs = e.lastModifiedMs,
                                size = e.size,
                                hidden = entryHidden,
                            )
                        }
                    }
                    is RemoteChildKind.LeafGallery -> {
                        // One browse video + images/other non-video files → promote video file.
                        val singleVideo = kind.videoFileNames.singleOrNull()
                            ?.takeUnless { isSampleDirName(e.name) }
                        if (singleVideo != null) {
                            val (sz, mod) = peek.remoteFileAttrs(singleVideo)
                            videos += BrowseEntryRemote.VideoFile(
                                name = promotedSubGalleryName(e.name),
                                fileName = "${e.name}/$singleVideo",
                                size = sz,
                                lastModifiedMs = mod,
                                hidden = entryHidden,
                                virtual = true,
                            )
                        }
                        dirs += BrowseEntryRemote.Directory(
                            name = e.name,
                            hasVideo = kind.hasVideo && singleVideo == null,
                            hasGallery = true,
                            hasDocument = kind.hasDocument,
                            presence = DirPresence.LeafImages,
                            coverFileName = kind.coverFileName,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                            hidden = entryHidden,
                        )
                        leafGalleries += BrowseEntryRemote.FolderGallery(
                            name = e.name,
                            relativeName = e.name,
                            pageCount = kind.pageCount,
                            pageCountCapped = false,
                            coverFileName = kind.coverFileName,
                            imageFileNames = kind.imageFileNames,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                            hidden = entryHidden,
                        )
                    }
                    is RemoteChildKind.VideoOnly -> {
                        val single = kind.videoFileNames.singleOrNull()
                        val videoCover = if (
                            skipVideoCovers || (zipAsDir && isZipArchiveFileName(e.name))
                        ) {
                            null
                        } else {
                            firstVideoCoverNameInPeek(peek)
                        }
                        when {
                            isSampleDirName(e.name) ->
                                dirs += BrowseEntryRemote.Directory(
                                    name = e.name,
                                    hasVideo = false,
                                    hasGallery = false,
                                    presence = DirPresence.Empty,
                                    lastModifiedMs = e.lastModifiedMs,
                                    size = e.size,
                                    hidden = entryHidden,
                                )
                            single != null -> {
                                // One video (+ nfo/srt/other non-video junk) → parent Videos.
                                val (sz, mod) = peek.remoteFileAttrs(single)
                                videos += BrowseEntryRemote.VideoFile(
                                    name = promotedSubGalleryName(e.name),
                                    fileName = "${e.name}/$single",
                                    size = sz,
                                    lastModifiedMs = mod,
                                    hidden = entryHidden,
                                    virtual = true,
                                )
                                dirs += BrowseEntryRemote.Directory(
                                    name = e.name,
                                    hasVideo = false,
                                    hasGallery = false,
                                    hasDocument = kind.hasDocument,
                                    presence = DirPresence.PromotedShell,
                                    coverFileName = videoCover,
                                    lastModifiedMs = e.lastModifiedMs,
                                    size = e.size,
                                    hidden = entryHidden,
                                )
                            }
                            else ->
                                dirs += BrowseEntryRemote.Directory(
                                    name = e.name,
                                    hasVideo = true,
                                    hasGallery = false,
                                    hasDocument = kind.hasDocument,
                                    presence = DirPresence.VideoOnly,
                                    coverFileName = videoCover,
                                    lastModifiedMs = e.lastModifiedMs,
                                    size = e.size,
                                    hidden = entryHidden,
                                )
                        }
                    }
                    is RemoteChildKind.Empty ->
                        dirs += BrowseEntryRemote.Directory(
                            name = e.name,
                            hasVideo = false,
                            hasGallery = false,
                            hasDocument = kind.hasDocument,
                            presence = DirPresence.Empty,
                            lastModifiedMs = e.lastModifiedMs,
                            size = e.size,
                            hidden = entryHidden,
                        )
                }
            }
            isImageFileName(e.name) -> {
                val fileHidden = e.hidden || isDotHiddenName(e.name)
                if (!fileHidden && !plain) {
                    imageNames += e.name
                }
                // Loose images for Folder mode (hidden tagged when dot / protocol).
                regularFiles += BrowseEntryRemote.RegularFile(
                    name = e.name,
                    size = e.size,
                    lastModifiedMs = e.lastModifiedMs,
                    addedAtMs = e.createdAtMs,
                    hidden = fileHidden,
                )
            }
            isBrowsePhotoGalleryFileName(e.name) ->
                archives += BrowseEntryRemote.ArchiveGallery(
                    name = e.name,
                    fileName = e.name,
                    size = e.size,
                    lastModifiedMs = e.lastModifiedMs,
                    addedAtMs = e.createdAtMs,
                    hidden = e.hidden || isDotHiddenName(e.name),
                )
            e.name.endsWith(".iso", true) || (if (plain) isVideoFileName(e.name) else isBrowseVideoEntry(e.name, e.mimeType)) ->
                videos += BrowseEntryRemote.VideoFile(
                    name = e.name,
                    size = e.size,
                    lastModifiedMs = e.lastModifiedMs,
                    addedAtMs = e.createdAtMs,
                    hidden = e.hidden || isDotHiddenName(e.name),
                )
            isVideoFileName(e.name) ->
                // sample-* preview clips stay in Files, not Videos.
                regularFiles += BrowseEntryRemote.RegularFile(
                    name = e.name,
                    size = e.size,
                    lastModifiedMs = e.lastModifiedMs,
                    addedAtMs = e.createdAtMs,
                    hidden = e.hidden || isDotHiddenName(e.name),
                )
            else ->
                regularFiles += BrowseEntryRemote.RegularFile(
                    name = e.name,
                    size = e.size,
                    lastModifiedMs = e.lastModifiedMs,
                    addedAtMs = e.createdAtMs,
                    hidden = e.hidden || isDotHiddenName(e.name),
                )
        }
    }

    val childSizeByName = HashMap<String, Long>(entries.size)
    for (e in entries) {
        if (e.size > 0L) childSizeByName[e.name] = e.size
    }
    if (childSizeByName.isNotEmpty()) {
        for (i in dirs.indices) {
            val sz = childSizeByName[dirs[i].name] ?: continue
            if (dirs[i].size != sz) dirs[i] = dirs[i].copy(size = sz)
        }
    }
    for (i in dirs.indices) {
        val directory = dirs[i]
        if (directory.virtual) continue
        val children = childPeeks[directory.relativeName] ?: continue
        dirs[i] = directory.copy(
            music = indexAlbums(children, directory.relativeName, grandPeeks),
            comicCandidates = comicCandidates(children, directory.relativeName, grandPeeks),
        )
    }
    markFullyPromotedFolders(dirs, leafGalleries, videos, childPeeks, grandPeeks)
    markDvdFolders(dirs, childPeeks, grandPeeks)
    dirs.sortWith { a, b -> naturalCompare(a.name, b.name) }
    leafGalleries.sortWith { a, b -> naturalCompare(a.name, b.name) }
    archives.sortWith { a, b -> naturalCompare(a.name, b.name) }
    videos.sortWith { a, b -> naturalCompare(a.name, b.name) }
    regularFiles.sortWith { a, b -> naturalCompare(a.name, b.name) }
    // Keep reader pages in natural order; choose the first thumbnail-capable image.
    imageNames.sortWith(::naturalCompareDisplayName)
    if (imageNames.isNotEmpty()) coverFileName = imageNames.firstOrNull { isThumbnailImageFileName(it) }

    val result = ArrayList<BrowseEntryRemote>(
        dirs.size + leafGalleries.size + archives.size + videos.size + regularFiles.size + 1,
    )
    result += dirs
    result += leafGalleries
    if (imageNames.isNotEmpty()) {
        result += BrowseEntryRemote.FolderGallery(
            name = currentDirName.ifEmpty { "Gallery" },
            relativeName = "",
            pageCount = imageNames.size,
            pageCountCapped = false,
            coverFileName = coverFileName,
            imageFileNames = imageNames,
        )
    }
    result += archives
    result += videos
    result += regularFiles
    return result
}

/**
 * A gallery covers its listed pages, a promoted video covers one file, and a promoted
 * directory remains enterable. Keep the real folder if any scanned child has no such route.
 */
private fun markFullyPromotedFolders(
    directories: MutableList<BrowseEntryRemote.Directory>,
    galleries: List<BrowseEntryRemote.FolderGallery>,
    videos: List<BrowseEntryRemote.VideoFile>,
    childPeeks: Map<String, List<RemoteChild>>,
    grandPeeks: Map<String, List<RemoteChild>>,
) {
    val promotedDirectories = directories.filter { it.presence == DirPresence.PromotedVideoLeaf }.mapTo(HashSet()) { it.relativeName }
    val promotedVideos = videos.filter { it.virtual }.mapTo(HashSet()) { it.fileName }
    val galleryPages = galleries.groupBy({ it.relativeName }, { it.imageFileNames })
        .mapValues { (_, pages) -> pages.flatten().toHashSet() }
    val rowCounts = (promotedDirectories.toList() + promotedVideos + galleryPages.keys).groupingBy { it.substringBefore('/') }.eachCount()
    for (i in directories.indices) {
        val directory = directories[i]
        if (directory.virtual) continue
        val path = directory.relativeName
        val requiredRows = rowCounts[path] ?: continue
        val children = childPeeks[path] ?: continue
        fun coveredFile(parent: String, name: String): Boolean = name in galleryPages[parent].orEmpty() || "$parent/$name" in promotedVideos

        val fullyCovered = children.all { child ->
            when {
                isProtectedSystemName(child.name) || isOsMetadataJunkName(child.name) -> true
                !child.isDirectory -> coveredFile(path, child.name)
                else -> {
                    val childPath = "$path/${child.name}"
                    childPath in promotedDirectories || grandPeeks[childPath]?.let { leafChildren ->
                        leafChildren.isNotEmpty() && leafChildren.all {
                            isProtectedSystemName(it.name) ||
                                isOsMetadataJunkName(it.name) ||
                                (!it.isDirectory && coveredFile(childPath, it.name))
                        }
                    } == true
                }
            }
        }
        if (fullyCovered) directories[i] = directory.copy(autoPromotionCount = requiredRows)
    }
}

internal fun isDvdVideoFileName(name: String): Boolean {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return false
    return when (name.substring(dot + 1).lowercase(Locale.ROOT)) {
        "vob", "ifo", "bup" -> true
        else -> false
    }
}

internal fun isDvdVideoOnlyChildren(children: List<RemoteChild>): Boolean {
    var hasVob = false
    for (child in children) {
        if (isProtectedSystemName(child.name) || isOsMetadataJunkName(child.name)) continue
        if (child.isDirectory) {
            if (isPromotableLeafDirName(child.name)) return false
            continue
        }
        if (isDvdVideoFileName(child.name)) {
            if (child.name.endsWith(".vob", ignoreCase = true)) hasVob = true
            continue
        }
        if (isBrowseVideoEntry(child.name, child.mimeType)) return false
    }
    return hasVob
}

private fun markDvdFolders(
    directories: MutableList<BrowseEntryRemote.Directory>,
    childPeeks: Map<String, List<RemoteChild>>,
    grandPeeks: Map<String, List<RemoteChild>>,
) {
    for (i in directories.indices) {
        val dir = directories[i]
        val peek = childPeeks[dir.relativeName] ?: grandPeeks[dir.relativeName] ?: continue
        if (isDvdVideoOnlyChildren(peek)) {
            directories[i] = dir.copy(isDvdFolder = true)
        }
    }
}

/** Build a FolderGallery from images found in a one-level peek, or null if none. */
private fun imagesInPeekAsGallery(
    relativeName: String,
    peek: List<RemoteChild>,
    displayName: String,
    hidden: Boolean = false,
    virtual: Boolean = false,
    lastModifiedMs: Long = 0L,
    size: Long = 0L,
): BrowseEntryRemote.FolderGallery? {
    val images = ArrayList<String>()
    for (c in peek) {
        if (c.name.startsWith('.') || c.isDirectory) continue
        if (isImageFileName(c.name)) images += c.name
    }
    if (images.isEmpty()) return null
    // Same natural order the reader uses from [imageFileNames].
    images.sortWith(::naturalCompareDisplayName)
    return BrowseEntryRemote.FolderGallery(
        name = displayName,
        relativeName = relativeName,
        pageCount = images.size,
        pageCountCapped = false,
        coverFileName = images.firstOrNull { isThumbnailImageFileName(it) },
        imageFileNames = images,
        lastModifiedMs = lastModifiedMs,
        size = size,
        hidden = hidden,
        virtual = virtual,
    )
}

/** Natural-first image basename in a one-level peek (folder-thumb direct cover). */
private fun firstImageNameInPeek(peek: List<RemoteChild>): String? {
    var best: String? = null
    for (c in peek) {
        if (c.isDirectory || c.name.startsWith('.') || isProtectedSystemName(c.name)) continue
        if (!isThumbnailImageFileName(c.name)) continue
        val name = c.name
        if (best == null || naturalCompareDisplayName(name, best) < 0) best = name
    }
    return best
}

/**
 * Cover for a promoted `@` video folder. Relative to the leaf, so the row can
 * use the same video thumb as a real video directory. Zip interiors
 * stay without a video cover.
 */
private fun promotedVideoCoverName(
    peek: List<RemoteChild>,
    parentName: String,
    zipAsDir: Boolean,
    skipVideoCovers: Boolean,
): String? {
    if (skipVideoCovers || (zipAsDir && isZipArchiveFileName(parentName))) return null
    return firstVideoCoverNameInPeek(peek)
}

/**
 * Natural-first video basename, including formats handled by FFmpeg.
 */
private fun firstVideoCoverNameInPeek(peek: List<RemoteChild>): String? {
    var best: String? = null
    for (c in peek) {
        if (c.isDirectory || c.name.startsWith('.') || isProtectedSystemName(c.name)) continue
        if (!isVideoFileName(c.name)) continue
        val name = c.name
        if (best == null || naturalCompareDisplayName(name, best) < 0) best = name
    }
    return best
}

/** Natural-first archive/PDF basename. Used only when the peek has no image or video cover. */
private fun firstArchiveCoverNameInPeek(peek: List<RemoteChild>): String? {
    var best: String? = null
    for (c in peek) {
        if (c.isDirectory || c.name.startsWith('.') || isProtectedSystemName(c.name)) continue
        if (!isArchiveFileName(c.name) && !isMobiContainerFileName(c.name)) continue
        val name = c.name
        if (best == null || naturalCompareDisplayName(name, best) < 0) best = name
    }
    return best
}

/**
 * Folder-thumb cover relative to dir S.
 * Image, then a platform video thumb, then archive/PDF. Each step checks direct
 * children, then the subfolders already peeked (at most [SMB_PROMOTE_MAX_LEAVES]).
 * No extra list.
 *
 * [skipVideoCovers] is set for a zip shown as a folder and for folders inside that zip.
 * When there are more leaves than the peek limit, only the first was peeked.
 */
private fun remoteDirCoverFileName(
    peek: List<RemoteChild>,
    parentName: String,
    leaves: List<RemoteChild>,
    grandPeeks: Map<String, List<RemoteChild>>,
    skipVideoCovers: Boolean = false,
): String? {
    val sortedLeaves = if (leaves.size > 1) {
        leaves.sortedWith { a, b -> naturalCompareDisplayName(a.name, b.name) }
    } else {
        leaves
    }
    val leavesToCheck = when {
        sortedLeaves.isEmpty() -> emptyList()
        sortedLeaves.size in 1..SMB_PROMOTE_MAX_LEAVES -> sortedLeaves
        else -> listOf(sortedLeaves.first())
    }
    fun leafPeek(leaf: RemoteChild): List<RemoteChild> = grandPeeks["$parentName/${leaf.name}"].orEmpty()

    firstImageNameInPeek(peek)?.let { return it }
    for (leaf in leavesToCheck) {
        firstImageNameInPeek(leafPeek(leaf))?.let { return "${leaf.name}/$it" }
    }
    if (!skipVideoCovers) {
        firstVideoCoverNameInPeek(peek)?.let { return it }
        for (leaf in leavesToCheck) {
            firstVideoCoverNameInPeek(leafPeek(leaf))?.let { return "${leaf.name}/$it" }
        }
    }
    firstArchiveCoverNameInPeek(peek)?.let { return it }
    for (leaf in leavesToCheck) {
        firstArchiveCoverNameInPeek(leafPeek(leaf))?.let { return "${leaf.name}/$it" }
    }
    return null
}

private sealed interface RemoteChildKind {
    val hasVideo: Boolean
    val hasGallery: Boolean
    val hasDocument: Boolean

    /**
     * Photo route: subdirs and/or archives. Archives are not a video route.
     * [videoFileNames] is set only when there is no subdir, so one video beside
     * an archive can still be promoted.
     */
    data class Navigable(
        val gallery: LeafGallery? = null,
        val videoFileNames: List<String> = emptyList(),
        override val hasVideo: Boolean = false,
        override val hasGallery: Boolean = true,
        override val hasDocument: Boolean = false,
    ) : RemoteChildKind
    data class LeafGallery(
        val pageCount: Int,
        val coverFileName: String?,
        val imageFileNames: List<String>,
        /** Browse video basenames (excludes sample-*); single entry → file promote. */
        val videoFileNames: List<String> = emptyList(),
        override val hasVideo: Boolean = false,
        override val hasDocument: Boolean = false,
    ) : RemoteChildKind {
        override val hasGallery: Boolean = true
    }
    data class VideoOnly(
        /** Browse video basenames (excludes sample-*); used for single-file promote. */
        val videoFileNames: List<String> = emptyList(),
        override val hasVideo: Boolean = true,
        override val hasDocument: Boolean = false,
    ) : RemoteChildKind {
        override val hasGallery: Boolean = false
    }
    data class Empty(
        override val hasVideo: Boolean = false,
        override val hasDocument: Boolean = false,
    ) : RemoteChildKind {
        override val hasGallery: Boolean = false
    }
}

private fun classifyRemoteChild(
    dirName: String,
    peek: List<RemoteChild>,
    zipAsDir: Boolean = false,
): RemoteChildKind {
    val imageNames = ArrayList<String>()
    val videoFileNames = ArrayList<String>()
    var sawSubdir = false
    var sawArchive = false
    var sawDocument = false

    for (e in peek) {
        if (e.name.startsWith('.') || isProtectedSystemName(e.name) || isOsMetadataJunkName(e.name)) continue
        if (e.isDirectory) {
            // Ignore sample/ so `movie.mp4` + `sample/` still classifies as VideoOnly.
            if (isPromotableLeafDirName(e.name)) sawSubdir = true
            continue
        }
        when {
            isImageFileName(e.name) -> imageNames += e.name
            isBrowsePhotoGalleryFileName(e.name) -> {
                // PDF/EPUB/archives and packaged ebooks (mobi/azw/azw3/fb2) are a photo route.
                // txt / markdown / html stay documents and do not change presence.
                sawArchive = true
                if (isBrowseDocumentFileName(e.name)) sawDocument = true
                // Zip-as-dir: the archive is a folder that may hold documents.
                if (zipAsDir && isZipArchiveFileName(e.name)) sawDocument = true
            }
            // Promote ISO candidates like videos until the disc scanner classifies them.
            e.name.endsWith(".iso", true) || isBrowseVideoEntry(e.name, e.mimeType) -> videoFileNames += e.name
            isBrowseDocumentFileName(e.name) -> sawDocument = true
        }
    }

    // Sample leaf folders never contribute video tags (preview packs stay out of Video mode).
    val sawVideo = videoFileNames.isNotEmpty() && !isSampleDirName(dirName)
    if (sawVideo) videoFileNames.sortWith(::naturalCompareDisplayName)
    val videos = if (sawVideo) videoFileNames.toList() else emptyList()

    val gallery = if (imageNames.isNotEmpty()) {
        // Reader page list is natural-sorted here — cover = page 0, not first-meet.
        imageNames.sortWith(::naturalCompareDisplayName)
        RemoteChildKind.LeafGallery(
            pageCount = imageNames.size,
            coverFileName = imageNames.firstOrNull { isThumbnailImageFileName(it) },
            imageFileNames = imageNames,
            videoFileNames = videos,
            hasVideo = sawVideo,
        )
    } else {
        null
    }

    // Photo route: subdirs, or archives that can hold pictures.
    // Video route: subdirs, or the video files themselves. An archive is not a
    // video route — one video beside a zip/pdf still promotes.
    // Document route: [hasDocument] only. A txt/html/docx never changes presence.
    // Other non-video files (nfo/srt/…) never block single-video file promote.
    if (sawSubdir || sawArchive) {
        val singleVideoBesideArchive = !sawSubdir && videos.size == 1
        return RemoteChildKind.Navigable(
            gallery = gallery,
            videoFileNames = if (sawSubdir) emptyList() else videos,
            // Deep folders are a video route. Several videos are too. One video
            // next to an archive is a file, not a video directory.
            hasVideo = sawSubdir || (sawVideo && !singleVideoBesideArchive),
            hasGallery = gallery != null || sawArchive || sawSubdir,
            hasDocument = sawDocument || sawSubdir,
        )
    }
    if (gallery != null) return gallery.copy(hasDocument = sawDocument)
    if (sawVideo) return RemoteChildKind.VideoOnly(videoFileNames = videos, hasDocument = sawDocument)
    return RemoteChildKind.Empty(hasDocument = sawDocument)
}

fun classifyRemoteListing(
    currentDirName: String,
    entries: List<RemoteChild>,
): List<BrowseEntryRemote> = classifyRemoteListingWithPeeks(currentDirName, entries, emptyMap())

/** Classify immediate cloud children by name without creating synthetic media groups. */
internal fun classifyPlainCloudListing(dirName: String, children: List<RemoteChild>): List<BrowseEntryRemote> = classifyRemoteListingWithPeeks(dirName, children.withHiddenFlags(), childPeeks = emptyMap(), plain = true)

/**
 * True when [entries] look like a **shallow-first** stub (every directory still
 * [DirPresence.Pending] / [DirPresence.Empty]) rather than a finished peek/classify.
 * Used so quick-scan slim does not treat an in-progress cold list as complete and
 * skip deep peeks.
 *
 * A tree that is genuinely all-empty will re-peek once — cheap compared to skipping
 * classify on a huge comic library stuck as Empty shells.
 */
fun isShallowIncompleteListing(entries: List<BrowseEntryRemote>): Boolean {
    val dirs = entries.filterIsInstance<BrowseEntryRemote.Directory>().filterNot { it.unreachable }
    if (dirs.isEmpty()) return false
    return dirs.all {
        it.presence == DirPresence.Pending || it.presence == DirPresence.Empty
    }
}
