package com.hippo.ehviewer.ui.main

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Badge
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.ShapeDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.compose.AsyncImage
import com.ehviewer.core.i18n.R
import com.ehviewer.core.ui.component.ElevatedCard
import com.ehviewer.core.util.logcat
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.coil.CoverThumb
import com.hippo.ehviewer.coil.coverThumbRequest
import com.hippo.ehviewer.collectAsState
import com.hippo.ehviewer.image.hdr.isRawStillExtension
import com.hippo.ehviewer.image.hdr.needsGeneratedPageThumb
import com.hippo.ehviewer.image.hdr.readEmbeddedRawJpeg
import com.hippo.ehviewer.library.ArchiveCoverCache
import com.hippo.ehviewer.library.BrowseSession
import com.hippo.ehviewer.library.CoverEnsureResult
import com.hippo.ehviewer.library.DocumentExtractCache
import com.hippo.ehviewer.library.EmptyArchiveRegistry
import com.hippo.ehviewer.library.LandscapeCoverMarks
import com.hippo.ehviewer.library.LocalLibrary
import com.hippo.ehviewer.library.PdfPageCounts
import com.hippo.ehviewer.library.PlexMetadata
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.library.VideoThumbnail
import com.hippo.ehviewer.library.VideoThumbnailSource
import com.hippo.ehviewer.library.ZipMemberCover
import com.hippo.ehviewer.library.ZipPaths
import com.hippo.ehviewer.library.isArchiveFileName
import com.hippo.ehviewer.library.isDocumentFileName
import com.hippo.ehviewer.library.isMobiContainerFileName
import com.hippo.ehviewer.library.isPdfFileName
import com.hippo.ehviewer.library.isSolidArchiveFileName
import com.hippo.ehviewer.library.isSvgFileName
import com.hippo.ehviewer.library.isVideoFileName
import com.hippo.ehviewer.library.isZipArchiveFileName
import com.hippo.ehviewer.library.safFolderLabel
import com.hippo.ehviewer.library.stableGalleryId
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.util.FileUtils
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.FileNotFoundException
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okio.Path

private const val BROWSE_LIST_SEP = " · "

/** Glyph in the 56.dp list leading slot when there is no cover thumb. */
val BrowseListLeadingIconSize = 28.dp

/** Placeholder glyph in grid cells when there is no cover thumb. */
val BrowseGridPlaceholderIconSize = 42.dp

/**
 * Range-read the embedded JPEG for a camera RAW browse thumb.
 * Non-RAW names skip the network. A missing preview returns null so the caller
 * can still download the container.
 */
private suspend fun embeddedRawJpegOrNull(
    relativeFile: String,
    read: suspend () -> ByteArray?,
): ByteArray? {
    val name = relativeFile.substringAfterLast('/')
    if (!isRawStillExtension(FileUtils.getExtensionFromFilename(name))) return null
    return try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

/** Uppercase extension from a basename / relative path; `"FILE"` when missing. */
fun browseFileExtensionLabel(fileName: String): String {
    val base = fileName.substringAfterLast('/').substringAfterLast('\\')
    val dot = base.lastIndexOf('.')
    if (dot <= 0 || dot >= base.length - 1) return "FILE"
    return base.substring(dot + 1).uppercase(Locale.US)
}

/**
 * Zip-as-dir row that *is* the zip/cbz file (`comic.cbz`), not an interior
 * (`comic.cbz/Album`). Null → keep Dir/Folder.
 */
fun browseZipAsDirTypeLabel(relativeName: String, name: String): String? {
    val rel = relativeName.replace('\\', '/').trim('/')
    val base = rel.ifEmpty { name }
    if ('/' in base) return null
    if (!isZipArchiveFileName(base)) return null
    return browseFileExtensionLabel(base)
}

/** Compact size for list meta (`340 KB`, `1.2 MB`); empty when unknown. */
fun browseListSizeLabel(sizeBytes: Long): String {
    if (sizeBytes <= 0L) return ""
    return when {
        sizeBytes < 1024L -> "$sizeBytes B"
        sizeBytes < 1024L * 1024L -> {
            val kb = sizeBytes / 1024.0
            if (kb < 10.0) "%.1f KB".format(Locale.US, kb) else "${kb.toInt()} KB"
        }
        else -> {
            val mb = sizeBytes / (1024.0 * 1024.0)
            if (mb < 10.0) "%.1f MB".format(Locale.US, mb) else "%.0f MB".format(Locale.US, mb)
        }
    }
}

/** `12P` / `∞P` for folder galleries; `4/12P` when [readProgress] is set. Empty when unknown. */
fun browseListPagesLabel(
    pageCount: Int,
    pageCountCapped: Boolean = false,
    readProgress: Int = 0,
): String = when {
    pageCountCapped -> "∞P"
    readProgress > 0 && pageCount > 0 -> "${readProgress + 1}/${pageCount}P"
    pageCount > 0 -> "${pageCount}P"
    else -> ""
}

/** Grid corner badge: `12`, `4/12`, or `∞`. Same text as library and history. */
fun galleryPageBadgeText(
    pageCount: Int,
    readProgress: Int = 0,
    pageCountCapped: Boolean = false,
): String = when {
    pageCountCapped -> "∞"
    readProgress > 0 && pageCount > 0 -> "${readProgress + 1}/$pageCount"
    else -> "$pageCount"
}

/**
 * List-row date: `Today 3:04 PM` / `Yesterday 3:04 PM` (localized day word + short time),
 * or locale short **date** (no time) when older. Empty when [lastModifiedMs] ≤ 0.
 */
@Composable
fun browseListDateLabel(lastModifiedMs: Long): String {
    if (lastModifiedMs <= 0L) return ""
    val time = remember(lastModifiedMs) {
        DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastModifiedMs))
    }
    val dayStart = remember {
        Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
    return when {
        lastModifiedMs >= dayStart -> "${stringResource(R.string.today)} $time"
        lastModifiedMs >= dayStart - 24L * 60L * 60L * 1000L ->
            "${stringResource(R.string.yesterday)} $time"
        else -> remember(lastModifiedMs) {
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(lastModifiedMs))
        }
    }
}

/**
 * Folder-list second line stored on a selection row: extension / Dir / Folder,
 * page count, size, and modified time.
 */
data class BrowseListLine(
    val typeLabel: String,
    val sizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val pageCountCapped: Boolean = false,
    val lastModifiedMs: Long = 0L,
    val progressGid: Long = 0L,
)

/**
 * Folder list second line: `ext|Dir|Folder|SMB|WebDAV` · xxP · size · date
 * (segments with empty values are omitted). Pages and size both show when known
 * so archive/PDF galleries keep file size next to page count.
 */
fun browseListMetaSegments(
    typeLabel: String,
    sizeBytes: Long = 0L,
    pageCount: Int = 0,
    pageCountCapped: Boolean = false,
    dateLabel: String = "",
    readProgress: Int = 0,
    durationMs: Long? = null,
): String = buildList {
    add(typeLabel)
    if (durationMs != null && durationMs > 0) add(android.text.format.DateUtils.formatElapsedTime(durationMs / 1000))
    val pages = browseListPagesLabel(pageCount, pageCountCapped, readProgress)
    if (pages.isNotEmpty()) add(pages)
    val size = browseListSizeLabel(sizeBytes)
    if (size.isNotEmpty()) add(size)
    if (dateLabel.isNotEmpty()) add(dateLabel)
}.joinToString(BROWSE_LIST_SEP)

@Composable
fun browseListSupportingLine(
    typeLabel: String,
    sizeBytes: Long = 0L,
    pageCount: Int = 0,
    pageCountCapped: Boolean = false,
    lastModifiedMs: Long = 0L,
    readProgress: Int = 0,
    durationMs: Long? = null,
    releaseDate: String? = null,
): String = browseListMetaSegments(
    typeLabel = typeLabel,
    durationMs = durationMs,
    sizeBytes = sizeBytes,
    pageCount = pageCount,
    pageCountCapped = pageCountCapped,
    dateLabel = releaseDate ?: browseListDateLabel(lastModifiedMs),
    readProgress = readProgress,
)

@Composable
private fun plexListMetadata(metadata: PlexMetadata?): String {
    if (metadata == null) return ""
    return listOfNotNull(
        metadata.resolution.takeIf { it.isNotEmpty() },
        metadata.videoCodec.takeIf { it.isNotEmpty() },
        metadata.audioCodec.takeIf { it.isNotEmpty() },
        metadata.serverFileName.takeIf { it.isNotBlank() },
    ).joinToString(BROWSE_LIST_SEP)
}

/** Same second line as a folder list row, including reading progress when known. */
@Composable
fun browseListSupportingLine(line: BrowseListLine): String {
    val readProgress = rememberGalleryReadProgress(
        if (line.pageCount > 0 && !line.pageCountCapped) line.progressGid else 0L,
    )
    return browseListSupportingLine(
        typeLabel = line.typeLabel,
        sizeBytes = line.sizeBytes,
        pageCount = line.pageCount,
        pageCountCapped = line.pageCountCapped,
        lastModifiedMs = line.lastModifiedMs,
        readProgress = readProgress,
    )
}

/** Saved reader page, or 0 when reading progress is hidden. */
@Composable
private fun rememberGalleryReadProgress(progressGid: Long): Int {
    val showProgress by Settings.showReadingProgress.collectAsState()
    if (!showProgress || progressGid == 0L) return 0
    val flow = remember(progressGid) { EhDB.getReadProgressFlow(progressGid) }
    return flow.collectAsState(0).value
}

/** Saved zero-based photo index; independent of the gallery progress badge setting. */
@Composable
internal fun rememberPhotoGridProgressIndex(progressGid: Long): Int {
    if (progressGid == 0L) return -1
    val flow = remember(progressGid) { EhDB.getReadProgressFlow(progressGid) }
    return flow.collectAsState(-1).value
}

/** Cover cache key used by [ArchiveCoverCache] PDF thumb fetch. */
internal fun pdfMetadataCountKey(cover: BrowseCover?): String? = when (cover) {
    is BrowseCover.LocalArchive -> cover.archivePath.toString()
    is BrowseCover.SmbArchive -> "smb:${cover.sourceId}:${cover.remoteRelativeFile}"
    is BrowseCover.WebDavArchive -> "webdav:${cover.sourceId}:${cover.remoteRelativeFile}"
    else -> null
}

private fun isPdfBrowseName(cover: BrowseCover?, fileName: String): Boolean {
    if (isPdfFileName(fileName)) return true
    val key = pdfMetadataCountKey(cover) ?: return false
    return isPdfFileName(key.substringAfterLast('/'))
}

/**
 * Folder page total. PDFs use catalog `/Count` noted during thumb fetch,
 * never the image-page list (that list stays for seek).
 */
@Composable
private fun rememberFolderPageCount(listed: Int, cover: BrowseCover?, fileName: String): Int {
    if (!isPdfBrowseName(cover, fileName)) return listed
    val key = pdfMetadataCountKey(cover) ?: return 0
    var count by remember(key) { mutableIntStateOf(PdfPageCounts.peek(key)) }
    LaunchedEffect(key) {
        val loaded = withIOContext { PdfPageCounts.get(key) }
        if (loaded > 0) count = loaded
        PdfPageCounts.updates.collect {
            val noted = PdfPageCounts.peek(key)
            if (noted > 0) count = noted
        }
    }
    return count
}

@Composable
private fun rememberArchiveProgressGid(cover: BrowseCover?): Long {
    val immediate = remember(cover) { archiveProgressGid(cover) }
    if (cover !is BrowseCover.LocalArchive) return immediate
    var gid by remember(cover) { mutableLongStateOf(immediate) }
    val path = cover.archivePath.toString()
    LaunchedEffect(path) {
        val libraryId = withIOContext { LocalLibrary.loadGalleryByContentPath(path)?.id }
        if (libraryId != null && libraryId != 0L) gid = libraryId
    }
    return gid
}

private fun archiveProgressGid(cover: BrowseCover?): Long = when (cover) {
    is BrowseCover.SmbArchive ->
        stableGalleryId(cover.sourceId, "smba:${cover.remoteRelativeFile.trim('/')}")
    is BrowseCover.WebDavArchive ->
        stableGalleryId(cover.sourceId, "dava:${cover.remoteRelativeFile.trim('/')}")
    is BrowseCover.LocalArchive ->
        stableGalleryId(0L, "local-archive:${cover.archivePath}")
    else -> 0L
}

@Composable
private fun GalleryPagesBadge(
    pageCount: Int,
    pageCountCapped: Boolean,
    progressGid: Long,
    modifier: Modifier = Modifier,
) {
    if (pageCount <= 0 && !pageCountCapped) return
    val readProgress = rememberGalleryReadProgress(if (pageCountCapped) 0L else progressGid)
    GridCountBadge(galleryPageBadgeText(pageCount, readProgress, pageCountCapped), modifier)
}

@Composable
internal fun GridCountBadge(text: String, modifier: Modifier = Modifier) {
    val cards = Settings.gridCards
    if (cards) {
        Badge(modifier = modifier.widthIn(min = 32.dp).height(24.dp)) {
            Text(text = text)
        }
    } else {
        CaptionBelowPageBadge(text, modifier)
    }
}

/**
 * List-row supporting content: optional type icon (same idea as favourite / history
 * grid caption badges) then the [browseListSupportingLine] text.
 */
@Composable
fun BrowseListSupportingContent(
    text: String,
    typeIcon: ImageVector? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    if (typeIcon == null) {
        Text(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val iconSize = with(LocalDensity.current) {
        MaterialTheme.typography.bodyMedium.fontSize.toDp()
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = typeIcon,
            contentDescription = null,
            modifier = Modifier
                .padding(end = 4.dp)
                .size(iconSize),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** Cover source for browse list rows (local path or lazy remote download). */
sealed class BrowseCover {
    data class Local(val path: Path) : BrowseCover()

    /** Local archive or document — first page via [ArchiveCoverCache] (ZIP/TAR, solid RAR/7z, PDF/EPUB). */
    data class LocalArchive(val archivePath: Path) : BrowseCover()
    data class Smb(val sourceId: Long, val remoteRelativeFile: String) : BrowseCover()
    data class WebDav(
        val sourceId: Long,
        val remoteRelativeFile: String,
        val browserSource: com.ehviewer.core.database.model.WebDavSourceEntity? = null,
    ) : BrowseCover()

    /** Remote archive/document cover (ZIP/TAR stream, solid sequential page 0, or PDF/EPUB extract). */
    data class SmbArchive(val sourceId: Long, val remoteRelativeFile: String) : BrowseCover()
    data class WebDavArchive(
        val sourceId: Long,
        val remoteRelativeFile: String,
        val browserSource: com.ehviewer.core.database.model.WebDavSourceEntity? = null,
    ) : BrowseCover()

    /** Named member inside a remote ZIP/CBZ (zip-as-dir folder thumb). */
    data class SmbZipMember(
        val sourceId: Long,
        val zipRelativeFile: String,
        val memberRel: String,
    ) : BrowseCover()

    data class WebDavZipMember(
        val sourceId: Long,
        val zipRelativeFile: String,
        val memberRel: String,
    ) : BrowseCover()

    /** Extracted PDF/EPUB page in [com.hippo.ehviewer.library.DocumentExtractCache]. */
    data class DocumentPage(val cacheKey: String, val index: Int) : BrowseCover()
}

internal fun BrowseCover.isSvgThumbnail(): Boolean = when (this) {
    is BrowseCover.Local -> isSvgFileName(ZipPaths.memberLeafName(path.toString()) ?: path.name)
    is BrowseCover.Smb -> isSvgFileName(remoteRelativeFile)
    is BrowseCover.WebDav -> isSvgFileName(remoteRelativeFile)
    is BrowseCover.SmbZipMember -> isSvgFileName(memberRel)
    is BrowseCover.WebDavZipMember -> isSvgFileName(memberRel)
    else -> false
}

/**
 * Folder thumb: loose image, video frame, or archive/PDF first page.
 * Zip-member videos are not covers.
 */
fun directoryBrowseCover(path: Path): BrowseCover? {
    val raw = path.toString()
    val leaf = ZipPaths.memberLeafName(raw) ?: path.name
    if (isSvgFileName(leaf)) return null
    if (isVideoFileName(leaf)) {
        if (ZipPaths.isZipPath(raw)) return null
        return BrowseCover.Local(path)
    }
    return if (isArchiveFileName(path.name) || isMobiContainerFileName(path.name)) {
        BrowseCover.LocalArchive(path)
    } else {
        BrowseCover.Local(path)
    }
}

/** Loose video file chosen as a folder cover. Zip members stay on the image/archive path. */
fun BrowseCover.folderVideoThumbSource(knownSizeBytes: Long = 0L): VideoThumbnailSource? = when (this) {
    is BrowseCover.Local -> {
        val raw = path.toString()
        val leaf = ZipPaths.memberLeafName(raw) ?: path.name
        if (ZipPaths.isZipPath(raw) || !isVideoFileName(leaf)) {
            null
        } else {
            VideoThumbnailSource.Local(raw, knownSizeBytes)
        }
    }
    is BrowseCover.Smb -> {
        val leaf = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\')
        if (!isVideoFileName(leaf)) {
            null
        } else {
            VideoThumbnailSource.Smb(sourceId, remoteRelativeFile, knownSizeBytes)
        }
    }
    is BrowseCover.WebDav -> {
        val leaf = remoteRelativeFile.substringAfterLast('/').substringAfterLast('\\')
        if (!isVideoFileName(leaf)) {
            null
        } else {
            VideoThumbnailSource.WebDav(sourceId, remoteRelativeFile, knownSizeBytes)
        }
    }
    else -> null
}

/**
 * Folder-thumb paint cover. Listing may still store a video path; when
 * [Settings.videoFolderCover] is off, treat that cover as absent so
 * [BrowseVideoThumbnail] / [BrowseCoverThumb] effects do not start.
 */
@Composable
fun BrowseCover?.folderThumbDisplayCover(): BrowseCover? {
    val videoFolderCover by Settings.videoFolderCover.collectAsState()
    val cover = this ?: return null
    return remember(cover, videoFolderCover) {
        if (!videoFolderCover && cover.folderVideoThumbSource() != null) null else cover
    }
}

/** Stable identity for [ReaderPageThumb] (reader photo-grid thumbs written after decode). */
fun browseCoverThumbIdentity(cover: BrowseCover?): String? = when (cover) {
    is BrowseCover.Local -> "local:${cover.path}"
    is BrowseCover.DocumentPage -> "doc:${cover.cacheKey}:${cover.index}"
    is BrowseCover.Smb -> "smb:${cover.sourceId}:${cover.remoteRelativeFile}"
    is BrowseCover.WebDav -> "dav:${cover.sourceId}:${cover.remoteRelativeFile}"
    is BrowseCover.SmbZipMember ->
        "smbz:${cover.sourceId}:${cover.zipRelativeFile}!${cover.memberRel}"
    is BrowseCover.WebDavZipMember ->
        "davz:${cover.sourceId}:${cover.zipRelativeFile}!${cover.memberRel}"
    is BrowseCover.LocalArchive,
    is BrowseCover.SmbArchive,
    is BrowseCover.WebDavArchive,
    null,
    -> null
}

/**
 * Title with an inline favourite star after the name.
 * Same placement as Browse source list ([BrowseScreen] source rows).
 */
@Composable
fun BrowseFavoriteTitle(
    name: String,
    favorited: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    // Inline star so PlaceholderVerticalAlign.TextCenter lines up with the
    // glyph center (not the taller line box that Row+CenterVertically uses).
    if (!favorited) {
        Text(name, modifier = modifier, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis, onTextLayout = onTextLayout)
        return
    }
    val starId = "fav"
    val starTint = MaterialTheme.colorScheme.primary
    val starCd = stringResource(R.string.favourite)
    val text = buildAnnotatedString {
        append(name)
        append('\u00A0') // thin gap before star; stays with the last word
        appendInlineContent(starId, "[★]")
    }
    val inline = mapOf(
        starId to InlineTextContent(
            Placeholder(
                width = 18.sp,
                height = 18.sp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            ),
        ) {
            Icon(
                Icons.Default.Star,
                contentDescription = starCd,
                modifier = Modifier.fillMaxSize(),
                tint = starTint,
            )
        },
    )
    Text(
        text = text,
        modifier = modifier,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        inlineContent = inline,
        style = style,
        onTextLayout = onTextLayout,
    )
}

/**
 * Folder-view list row. Matches M3 [ListItem] inset (16.dp / 8.dp) so dir and
 * non-dir rows share padding. Dirs keep centered leading/trailing; unbounded
 * names top-align the thumb and title, with overflow centered on the thumb.
 */
@Composable
internal fun BrowseFolderListItem(
    headlineContent: @Composable () -> Unit,
    supportingContent: @Composable () -> Unit,
    leadingContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable () -> Unit)? = null,
    verticalAlignment: Alignment.Vertical,
    leadHeight: Dp = GalleryGridDefaults.listLeadWidth(),
    captionModifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = leadHeight)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = verticalAlignment,
    ) {
        Box(
            Modifier.padding(end = 16.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, ShapeDefaults.Medium),
            contentAlignment = Alignment.Center,
        ) {
            leadingContent()
        }
        Column(Modifier.weight(1f).then(captionModifier)) {
            ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                headlineContent()
            }
            ProvideTextStyle(
                MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                supportingContent()
            }
        }
        if (trailingContent != null) {
            // Top-aligned rows: pin overflow to the thumb height, not the full name height.
            val trailingMod = if (verticalAlignment == Alignment.Top) {
                Modifier.padding(start = 16.dp).height(leadHeight)
            } else {
                Modifier.padding(start = 16.dp)
            }
            Box(trailingMod, contentAlignment = Alignment.Center) {
                trailingContent()
            }
        }
    }
}

private class FolderSelectTap(
    val selected: Boolean,
    val toggle: () -> Unit,
)

@Composable
private fun folderSelectTap(overflow: BrowseOverflowActions?): FolderSelectTap? {
    val state = FolderSelectHost.current ?: return null
    if (!state.selecting) return null
    val key = overflow?.selectKey ?: return null
    val selected = state.isSelected(key)
    return FolderSelectTap(selected) {
        overflow.toPick()?.let { state.toggle(it) }
    }
}

@Composable
private fun folderSelectedCardColors() = CardDefaults.elevatedCardColors(
    containerColor = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
)

@Composable
internal fun Modifier.hiddenBadge(hidden: Boolean, grid: Boolean): Modifier {
    if (!hidden) return this
    val description = stringResource(R.string.browse_menu_hidden_files)
    val described = semantics { stateDescription = description }
    if (Settings.hiddenIndicator.collectAsState().value == Settings.HIDDEN_INDICATOR_OFF) return described
    val icon = rememberVectorPainter(Icons.Default.VisibilityOff)
    val selecting = grid && FolderSelectHost.current?.selecting == true
    return described.drawWithContent {
        drawContent()
        val diameter = 20.dp.toPx()
        val inset = if (grid) 4.dp.toPx() else 16.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset - diameter
        val y = when {
            selecting -> 32.dp
            grid -> 4.dp
            else -> 8.dp
        }
        translate(x, y.toPx()) {
            drawCircle(Color.Black.copy(alpha = 0.42f), diameter / 2, Offset(diameter / 2, diameter / 2))
            translate(3.dp.toPx(), 3.dp.toPx()) {
                with(icon) { draw(Size(14.dp.toPx(), 14.dp.toPx()), colorFilter = ColorFilter.tint(GridCoverCaptionColor)) }
            }
        }
    }
}

@Composable
private fun BoxScope.FolderGridSelectionTick(selected: Boolean) {
    androidx.compose.animation.AnimatedVisibility(
        visible = selected,
        modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
        enter = fadeIn() + scaleIn(),
        exit = fadeOut() + scaleOut(),
    ) {
        Box(
            modifier = Modifier.size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

/** In select mode the row toggles selection and does not open. */
@Composable
private fun Modifier.folderSelectClicks(
    overflow: BrowseOverflowActions?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
): Modifier {
    val tap = folderSelectTap(overflow)
    val haptic = LocalHapticFeedback.current
    val click = tap?.toggle ?: onClick
    val long = tap?.toggle ?: onLongClick
    return this
        .background(if (tap?.selected == true) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .then(
            if (long != null) {
                Modifier.combinedClickable(
                    onClick = click,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        long()
                    },
                )
            } else {
                Modifier.clickable(onClick = click)
            },
        )
}

@Composable
private fun BoxScope.FolderFavoriteBadge(favorite: Boolean) {
    if (!favorite) return
    Icon(
        Icons.Default.Star,
        contentDescription = null,
        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(18.dp),
        tint = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun BrowseDirectoryRow(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    cover: BrowseCover? = null,
    showFolderThumb: Boolean = false,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    lastModifiedMs: Long = 0L,
    sizeBytes: Long = 0L,
    /** Zip-as-dir uses ZIP/CBZ; real folders stay `Dir`. */
    typeLabel: String = "Dir",
    overflow: BrowseOverflowActions? = null,
    /** Inline star after the name — same as Browse source list. */
    showFavoriteStar: Boolean = false,
    plexMetadata: PlexMetadata? = null,
    folderIcon: ImageVector = Icons.Default.Folder,
    musicDetails: String? = null,
) {
    val name = name.safFolderLabel()
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = false)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = false)
    BrowseFolderListItem(
        headlineContent = { BrowseFavoriteTitle(name = name, favorited = showFavoriteStar) },
        supportingContent = {
            if (!musicDetails.isNullOrBlank()) Text(musicDetails)
            Text(
                browseListSupportingLine(
                    typeLabel = typeLabel,
                    sizeBytes = sizeBytes,
                    lastModifiedMs = lastModifiedMs,
                    durationMs = plexMetadata?.durationMs,
                    releaseDate = plexMetadata?.releaseDate,
                ),
            )
            val metadata = plexListMetadata(plexMetadata)
            if (metadata.isNotEmpty()) Text(metadata)
        },
        // Same 56dp leading width as [BrowseFolderGalleryRow]. Thumbs off: folder icon only,
        // so [BrowseCoverThumb]'s fetch effect is not started.
        leadingContent = {
            val displayCover = cover.folderThumbDisplayCover()
            val videoSource = if (showFolderThumb) displayCover?.folderVideoThumbSource() else null
            if (videoSource != null) {
                BrowseVideoThumbnail(
                    source = videoSource,
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                    iconSize = BrowseListLeadingIconSize,
                    allowRemoteFetch = allowRemoteFetch,
                    decodeSizePx = CoverThumb.listDecodePx(),
                )
            } else if (showFolderThumb && displayCover != null) {
                BrowseCoverThumb(
                    cover = displayCover,
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                    decodeSizePx = CoverThumb.listDecodePx(),
                    retryKey = thumbRetryKey,
                    allowRemoteFetch = allowRemoteFetch,
                    placeholderIcon = folderIcon,
                )
            } else {
                Box(
                    modifier = leadMod,
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        folderIcon,
                        contentDescription = null,
                        modifier = Modifier.size(BrowseListLeadingIconSize),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        trailingContent = overflow?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing)
            }
        },
        verticalAlignment = Alignment.CenterVertically,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .folderSelectClicks(overflow, onClick, onLongClick),
    )
}

@Composable
fun BrowseFolderGalleryRow(
    name: String,
    pageCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: BrowseCover? = null,
    /** @deprecated Prefer [cover]. */
    coverPath: Path? = null,
    pageCountCapped: Boolean = false,
    /** See [BrowseCoverThumb.retryKey] (SMB pull-to-refresh / parent bump). */
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    showPages: Boolean = true,
    /** Long-press → photo-grid virtual folder; null keeps click-only. */
    onLongClick: (() -> Unit)? = null,
    lastModifiedMs: Long = 0L,
    sizeBytes: Long = 0L,
    /** Zip-as-dir uses ZIP/CBZ; real folders stay `Folder`. */
    typeLabel: String = "Folder",
    overflow: BrowseOverflowActions? = null,
    progressGid: Long = 0L,
) {
    val resolvedCover = cover ?: coverPath?.let { BrowseCover.Local(it) }
    val label = name.safFolderLabel()
    val shownPages = if (showPages) pageCount else 0
    val readProgress = rememberGalleryReadProgress(if (shownPages > 0 && !pageCountCapped) progressGid else 0L)
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = true)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = true)
    BrowseFolderListItem(
        headlineContent = { Text(label) },
        supportingContent = {
            Text(
                browseListSupportingLine(
                    typeLabel = typeLabel,
                    sizeBytes = sizeBytes,
                    pageCount = shownPages,
                    pageCountCapped = showPages && pageCountCapped,
                    lastModifiedMs = lastModifiedMs,
                    readProgress = readProgress,
                ),
            )
        },
        leadingContent = {
            BrowseCoverThumb(
                cover = resolvedCover,
                modifier = leadMod.clip(ShapeDefaults.Medium),
                decodeSizePx = CoverThumb.listDecodePx(),
                retryKey = thumbRetryKey,
                allowRemoteFetch = allowRemoteFetch,
                progressGid = progressGid,
            )
        },
        trailingContent = overflow?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing)
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .folderSelectClicks(overflow, onClick, onLongClick),
    )
}

@Composable
fun BrowseArchiveGalleryRow(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: BrowseCover? = null,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    /** e.g. PDF long-press → open in external app; null keeps click-only. */
    onLongClick: (() -> Unit)? = null,
    /** Real archive basename / relative path for extension meta (defaults to [name]). */
    fileName: String = name,
    sizeBytes: Long = 0L,
    lastModifiedMs: Long = 0L,
    pageCount: Int = 0,
    showPages: Boolean = true,
    overflow: BrowseOverflowActions? = null,
) {
    val resolvedPages = rememberFolderPageCount(pageCount, cover, fileName)
    val shownPages = if (showPages) resolvedPages else 0
    val progressGid = rememberArchiveProgressGid(cover)
    val readProgress = rememberGalleryReadProgress(if (shownPages > 0) progressGid else 0L)
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = true)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = true)
    BrowseFolderListItem(
        headlineContent = { Text(name) },
        supportingContent = {
            Text(
                browseListSupportingLine(
                    typeLabel = browseFileExtensionLabel(fileName),
                    sizeBytes = sizeBytes,
                    pageCount = shownPages,
                    lastModifiedMs = lastModifiedMs,
                    readProgress = readProgress,
                ),
            )
        },
        leadingContent = {
            BrowseCoverThumb(
                cover = cover,
                modifier = leadMod.clip(ShapeDefaults.Medium),
                decodeSizePx = CoverThumb.listDecodePx(),
                retryKey = thumbRetryKey,
                allowRemoteFetch = allowRemoteFetch,
                placeholderIcon = Icons.AutoMirrored.Filled.InsertDriveFile,
                progressGid = progressGid,
            )
        },
        trailingContent = overflow?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing)
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .folderSelectClicks(overflow, onClick, onLongClick),
    )
}

@Composable
fun BrowseVideoRow(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailSource: VideoThumbnailSource? = null,
    /**
     * When false, only show an on-disk thumb (old/offline listing). No extract.
     */
    allowRemoteFetch: Boolean = true,
    /** Long-press → open in external app; null keeps click-only. */
    onLongClick: (() -> Unit)? = null,
    /** Real video basename / relative path for extension meta (defaults to [name]). */
    fileName: String = name,
    sizeBytes: Long = 0L,
    lastModifiedMs: Long = 0L,
    overflow: BrowseOverflowActions? = null,
    folderCover: BrowseCover? = null,
    thumbRetryKey: Any? = null,
    typeLabel: String = browseFileExtensionLabel(fileName),
    showFileName: Boolean = false,
    onCaptionClick: (() -> Unit)? = null,
    plexMetadata: PlexMetadata? = null,
) {
    val menu = if (onCaptionClick != null && overflow != null && folderSelectTap(overflow) == null) remember { mutableStateOf(false) } else null
    val openMenu: (() -> Unit)? = menu?.let { { it.value = true } }
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = false)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = false)
    BrowseFolderListItem(
        headlineContent = { Text(name) },
        supportingContent = {
            if (showFileName && fileName != name) Text(fileName)
            Text(
                browseListSupportingLine(
                    typeLabel = typeLabel,
                    sizeBytes = sizeBytes,
                    lastModifiedMs = lastModifiedMs,
                    durationMs = plexMetadata?.durationMs,
                    releaseDate = plexMetadata?.releaseDate,
                ),
            )
            val metadata = plexListMetadata(plexMetadata)
            if (metadata.isNotEmpty()) Text(metadata)
        },
        leadingContent = {
            BrowseVideoThumbnail(
                source = thumbnailSource,
                modifier = leadMod.clip(ShapeDefaults.Medium),
                iconSize = BrowseListLeadingIconSize,
                allowRemoteFetch = allowRemoteFetch,
                decodeSizePx = if (folderCover != null) CoverThumb.listDecodePx() else null,
                folderCover = folderCover,
                thumbRetryKey = thumbRetryKey,
            )
        },
        trailingContent = overflow?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing, expandedState = menu)
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        captionModifier = if (menu == null) {
            Modifier
        } else {
            Modifier.fillMaxWidth().combinedClickable(
                interactionSource = null,
                indication = null,
                onClick = requireNotNull(onCaptionClick),
                onLongClick = openMenu,
            )
        },
        modifier = modifier
            .fillMaxWidth()
            .folderSelectClicks(overflow, onClick, onLongClick ?: openMenu),
    )
}

/** Null outside Library, where folder and music caption preferences apply. */
internal val LocalLibraryCaptionTap = compositionLocalOf<Boolean?> { null }

@Composable
private fun LibraryFileCaption(
    actions: BrowseOverflowActions,
    placement: BrowseOverflowPlacement,
    tapToOpen: Boolean,
    onClick: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    BrowseItemOverflowButton(
        actions = actions,
        placement = placement,
        modifier = Modifier.fillMaxWidth(),
        triggerTapInsteadOfMenu = if (tapToOpen) null else onClick,
        triggerMenuOnLongClick = true,
        triggerContent = { content(it.fillMaxWidth()) },
    )
}

@Composable
fun BrowseFileRow(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Long-press → system "Open with"; defaults to [onClick]. */
    onLongClick: (() -> Unit)? = null,
    /**
     * Image file in Folder mode: same [BrowseCover] key as photo grid; fetch gated by
     * [Settings.downloadNetworkPhotoGridThumb] / [Settings.saveThumbOriginalCache].
     */
    cover: BrowseCover? = null,
    showPhotoThumb: Boolean = false,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    /** Real file basename / relative path for extension meta (defaults to [name]). */
    fileName: String = name,
    sizeBytes: Long = 0L,
    lastModifiedMs: Long = 0L,
    overflow: BrowseOverflowActions? = null,
    musicDetails: String? = null,
    typeLabel: String = browseFileExtensionLabel(fileName),
    showFileName: Boolean = true,
    durationMs: Long? = null,
    artwork: (@Composable (Modifier) -> Unit)? = null,
) {
    val libraryTap = LocalLibraryCaptionTap.current
    val longClick = onLongClick ?: onClick
    val usePhotoThumb = showPhotoThumb && cover != null
    val leadMod = GalleryGridDefaults.listLeadModifier(isGallery = false)
    val leadHeight = GalleryGridDefaults.listLeadHeight(isGallery = false)
    BrowseFolderListItem(
        headlineContent = {
            if (libraryTap != null && overflow != null) {
                LibraryFileCaption(overflow, BrowseOverflowPlacement.ListTrailing, libraryTap, onClick) { Text(name, it) }
            } else {
                Text(name)
            }
        },
        supportingContent = {
            if (!musicDetails.isNullOrBlank()) Text(musicDetails)
            if (musicDetails != null && showFileName && fileName != name) Text(fileName)
            Text(
                browseListSupportingLine(
                    typeLabel = typeLabel,
                    durationMs = durationMs,
                    sizeBytes = sizeBytes,
                    lastModifiedMs = lastModifiedMs,
                ),
            )
        },
        leadingContent = {
            if (artwork != null) {
                artwork(leadMod.clip(ShapeDefaults.Medium))
            } else {
                BrowseCoverThumb(
                    cover = cover.takeIf { usePhotoThumb },
                    modifier = leadMod.clip(ShapeDefaults.Medium),
                    decodeSizePx = CoverThumb.listDecodePx(),
                    retryKey = thumbRetryKey,
                    allowRemoteFetch = allowRemoteFetch,
                    photoGridThumb = usePhotoThumb,
                    placeholderIcon = browseFileIcon(fileName),
                )
            }
        },
        trailingContent = overflow?.takeIf { libraryTap == null }?.let { actions ->
            {
                BrowseItemOverflowButton(actions, BrowseOverflowPlacement.ListTrailing)
            }
        },
        verticalAlignment = Alignment.Top,
        leadHeight = leadHeight,
        modifier = modifier
            .fillMaxWidth()
            .folderSelectClicks(overflow, onClick, longClick),
    )
}

// --- Grid (3-column thumb mode) ---

@Composable
fun BrowseDirectoryGridItem(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** Top-end star badge when this dir path is favourited (O(1) set lookup — no dir scan). */
    showFavoriteStar: Boolean = false,
    /**
     * Lazy-scan cover for folder thumbs. When [showFolderThumb] and [cover] is non-null,
     * cell uses library favourite-gallery style (full-bleed cover + bottom label scrim).
     * No cover always keeps the classic icon + caption layout.
     */
    cover: BrowseCover? = null,
    showFolderThumb: Boolean = false,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    overflow: BrowseOverflowActions? = null,
    folderIcon: ImageVector = Icons.Default.Folder,
    captionBelow: Boolean = false,
    musicDetails: String? = null,
    itemCount: Int? = null,
) {
    val name = name.safFolderLabel()
    if (captionBelow) {
        BrowseGridCell(
            name = name,
            modifier = modifier,
            onClick = onClick,
            onLongClick = onLongClick,
            overflow = overflow,
            musicDetails = musicDetails,
            thumb = {
                Box(Modifier.fillMaxSize()) {
                    BrowseCoverThumb(
                        cover = if (showFolderThumb) cover else null,
                        modifier = Modifier.fillMaxSize(),
                        placeholderSize = BrowseGridPlaceholderIconSize,
                        decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                        retryKey = thumbRetryKey,
                        allowRemoteFetch = allowRemoteFetch,
                        placeholderIcon = folderIcon,
                    )
                    FolderFavoriteBadge(showFavoriteStar)
                    if (itemCount != null) {
                        GridCountBadge(itemCount.toString(), Modifier.align(if (showFavoriteStar) Alignment.TopStart else Alignment.TopEnd))
                    }
                }
            },
        )
        return
    }
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    val displayCover = cover.folderThumbDisplayCover()
    // A server status update can replace browserSource without changing the poster.
    // Coil keeps that image and won't emit a second success for the same request.
    val coverKey = browseCoverThumbIdentity(displayCover) ?: displayCover
    val coverLoaded = remember(coverKey, showFolderThumb) { mutableStateOf(false) }
    val useThumbStyle = coverLoaded.value
    val tap = folderSelectTap(overflow)
    val useCardStyle = Settings.gridCards
    val aspectRatio = GalleryGridDefaults.cellAspectRatio(isGallery = false)
    val captionLines = LocalBrowseCoverAspectRatio.current?.let(::fixedCaptionLines) ?: 2
    ElevatedCard(
        onClick = tap?.toggle ?: onClick,
        onLongClick = tap?.toggle ?: (onLongClick ?: onClick),
        modifier = modifier.fillMaxWidth().aspectRatio(aspectRatio),
        colors = if (tap?.selected == true && useCardStyle && !useThumbStyle) {
            folderSelectedCardColors()
        } else {
            GalleryGridDefaults.cardColors()
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            if (showFolderThumb && displayCover != null) {
                // Same as Library [FavoriteSourceGridCell] gallery: cover fills cell; label on scrim.
                Box(Modifier.fillMaxSize().clip(ShapeDefaults.Medium)) {
                    val videoSource = displayCover.folderVideoThumbSource()
                    if (videoSource != null) {
                        BrowseVideoThumbnail(
                            source = videoSource,
                            modifier = Modifier.fillMaxSize(),
                            loaded = coverLoaded,
                            iconSize = BrowseGridPlaceholderIconSize,
                            allowRemoteFetch = allowRemoteFetch,
                            decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                        )
                    } else {
                        BrowseCoverThumb(
                            cover = displayCover,
                            modifier = Modifier.fillMaxSize(),
                            loaded = coverLoaded,
                            placeholderSize = BrowseGridPlaceholderIconSize,
                            decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                            retryKey = thumbRetryKey,
                            allowRemoteFetch = allowRemoteFetch,
                            placeholderIcon = folderIcon,
                        )
                    }
                }
            }
            if (useThumbStyle) {
                val selected = tap?.selected == true && useCardStyle
                val captionColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else GridCoverCaptionColor
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .then(
                            if (selected) {
                                Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
                            } else {
                                Modifier.coverCaptionScrim()
                            },
                        )
                        .padding(horizontal = namePadH)
                        .padding(top = 4.dp, bottom = namePadBottom),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = name,
                        color = captionColor,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = captionLines,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.weight(1f),
                    )
                    overflow?.let { actions ->
                        BrowseItemOverflowButton(
                            actions = actions,
                            placement = BrowseOverflowPlacement.GridBottomEnd,
                            iconTint = captionColor,
                        )
                    }
                }
            } else {
                // A cache hit can draw before the success callback recomposes the caption.
                Column(Modifier.fillMaxSize().zIndex(-1f)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clip(ShapeDefaults.Medium),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            folderIcon,
                            contentDescription = null,
                            modifier = Modifier.size(BrowseGridPlaceholderIconSize),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = namePadH)
                            .padding(bottom = namePadBottom),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = captionLines,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Start,
                            modifier = Modifier.weight(1f),
                        )
                        overflow?.let { actions ->
                            BrowseItemOverflowButton(
                                actions = actions,
                                placement = BrowseOverflowPlacement.GridBottomEnd,
                            )
                        }
                    }
                }
            }
            FolderFavoriteBadge(showFavoriteStar)
            if (!useCardStyle) FolderGridSelectionTick(tap?.selected == true)
        }
    }
}

@Composable
fun BrowseFolderGalleryGridItem(
    name: String,
    pageCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: BrowseCover? = null,
    pageCountCapped: Boolean = false,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    showPages: Boolean = true,
    /** Long-press → photo-grid virtual folder; defaults to [onClick] when null. */
    onLongClick: (() -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    progressGid: Long = 0L,
) {
    BrowseGridCell(
        name = name.safFolderLabel(),
        onClick = onClick,
        modifier = modifier,
        onLongClick = onLongClick,
        overflow = overflow,
        isGallery = true,
        thumb = {
            Box(Modifier.fillMaxSize()) {
                BrowseCoverThumb(
                    cover = cover,
                    modifier = Modifier.fillMaxSize().clip(ShapeDefaults.Medium),
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                    retryKey = thumbRetryKey,
                    allowRemoteFetch = allowRemoteFetch,
                    progressGid = progressGid,
                )
                if (showPages) {
                    GalleryPagesBadge(
                        pageCount = pageCount,
                        pageCountCapped = pageCountCapped,
                        progressGid = progressGid,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
        },
    )
}

/**
 * Image cell for photo-grid virtual folder **and** Folder-mode image files.
 * Uses the same [BrowseCover] path keys and [photoGridThumb] download prefs as photo grid.
 * When [showPhotoThumb] and [cover] are set, shows a cover thumb; otherwise a file icon.
 */
@Composable
fun BrowsePhotoGridImageItem(
    name: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: BrowseCover? = null,
    showPhotoThumb: Boolean = true,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    overflow: BrowseOverflowActions? = null,
    highlighted: Boolean = false,
    dateLabel: String? = null,
) {
    if (showPhotoThumb && cover != null) {
        BrowseGridCell(
            name = name,
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier,
            overflow = overflow,
            highlighted = highlighted,
            subtitle = dateLabel,
            thumb = {
                BrowseCoverThumb(
                    cover = cover,
                    modifier = Modifier.fillMaxSize().clip(ShapeDefaults.Medium),
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                    retryKey = thumbRetryKey,
                    allowRemoteFetch = allowRemoteFetch,
                    photoGridThumb = true,
                    placeholderIcon = Icons.Default.PhotoLibrary,
                )
            },
        )
    } else {
        BrowseFileGridItem(
            name = name,
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier,
            overflow = overflow,
            highlighted = highlighted,
            subtitle = dateLabel,
        )
    }
}

@Composable
fun BrowseArchiveGridItem(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: BrowseCover? = null,
    thumbRetryKey: Any? = null,
    allowRemoteFetch: Boolean = true,
    /** e.g. PDF long-press → open in external app. */
    onLongClick: (() -> Unit)? = null,
    pageCount: Int = 0,
    showPages: Boolean = true,
    overflow: BrowseOverflowActions? = null,
) {
    BrowseGridCell(
        name = name,
        onClick = onClick,
        modifier = modifier,
        onLongClick = onLongClick ?: onClick,
        overflow = overflow,
        isGallery = true,
        thumb = {
            Box(Modifier.fillMaxSize()) {
                BrowseCoverThumb(
                    cover = cover,
                    modifier = Modifier.fillMaxSize().clip(ShapeDefaults.Medium),
                    placeholderSize = BrowseGridPlaceholderIconSize,
                    decodeSizePx = GalleryGridDefaults.gridDecodePx(),
                    retryKey = thumbRetryKey,
                    allowRemoteFetch = allowRemoteFetch,
                    placeholderIcon = Icons.AutoMirrored.Filled.InsertDriveFile,
                )
                val archivePages = rememberFolderPageCount(pageCount, cover, name)
                val archiveProgressGid = rememberArchiveProgressGid(cover)
                if (showPages) {
                    GalleryPagesBadge(
                        pageCount = archivePages,
                        pageCountCapped = false,
                        progressGid = archiveProgressGid,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
        },
    )
}

@Composable
fun BrowseVideoGridItem(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnailSource: VideoThumbnailSource? = null,
    /**
     * When false, only show an on-disk thumb (old/offline listing). No extract.
     */
    allowRemoteFetch: Boolean = true,
    /** Long-press → open in external app; defaults to [onClick]. */
    onLongClick: (() -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    folderCover: BrowseCover? = null,
    thumbRetryKey: Any? = null,
    onCaptionClick: (() -> Unit)? = null,
    dateLabel: String? = null,
    badge: (@Composable BoxScope.() -> Unit)? = null,
) {
    BrowseGridCell(
        name = name,
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = modifier,
        overflow = overflow,
        onCaptionClick = onCaptionClick,
        subtitle = dateLabel,
        thumb = {
            BrowseVideoThumbnail(
                thumbnailSource,
                Modifier.fillMaxSize(),
                BrowseGridPlaceholderIconSize,
                allowRemoteFetch,
                folderCover = folderCover,
                thumbRetryKey = thumbRetryKey,
            )
            if (badge != null) Box(Modifier.fillMaxSize(), content = badge)
        },
    )
}

@Composable
internal fun BrowseVideoThumbnail(
    source: VideoThumbnailSource?,
    modifier: Modifier,
    iconSize: Dp,
    allowRemoteFetch: Boolean = true,
    decodeSizePx: Int? = null,
    loaded: MutableState<Boolean>? = null,
    folderCover: BrowseCover? = null,
    thumbRetryKey: Any? = null,
) {
    if (folderCover != null) {
        BrowseCoverThumb(
            cover = folderCover,
            modifier = modifier,
            placeholderSize = iconSize,
            decodeSizePx = decodeSizePx ?: GalleryGridDefaults.gridDecodePx(),
            retryKey = thumbRetryKey,
            allowRemoteFetch = allowRemoteFetch,
            placeholderIcon = Icons.Default.Movie,
        )
        return
    }
    val context = LocalContext.current
    val downloadNetworkVideoThumbs by Settings.downloadNetworkVideoThumbs.collectAsState()
    val extractEnabled by VideoThumbnail.extractEnabled.collectAsState()
    val sizePx = decodeSizePx ?: CoverThumb.listDecodePx()
    var thumbnail by remember(source) {
        mutableStateOf(source?.let { VideoThumbnail.cachedPathIfKnown(it) })
    }
    // Disk first (same as gallery covers). Extract only while the app is foreground
    // and (for network) when video thumbs are enabled. extractEnabled is the ON_STOP
    // cancel: leaving Recents must not keep starting local library MMR.
    // A tablet / small-grid screen can compose ~50 video cells at once. Cache hits
    // stay unbounded; only getOrCreate holds [VideoThumbnail.withComposeExtractJob].
    LaunchedEffect(source, downloadNetworkVideoThumbs, allowRemoteFetch, extractEnabled) {
        val src = source ?: run {
            thumbnail = null
            return@LaunchedEffect
        }
        val cached = withIOContext { VideoThumbnail.cachedJpegIfPresent(src)?.absolutePath }
        if (cached != null) {
            thumbnail = cached
            return@LaunchedEffect
        }
        if (!allowRemoteFetch || !extractEnabled) return@LaunchedEffect
        repeat(2) {
            val ready = VideoThumbnail.withComposeExtractJob {
                if (!VideoThumbnail.extractEnabled.value) return@withComposeExtractJob null
                withIOContext { VideoThumbnail.getOrCreate(context, src)?.absolutePath }
            }
            // Release admission before publishing this cell; never wait for its peers.
            if (ready != null) {
                thumbnail = ready
                return@LaunchedEffect
            }
            if (!VideoThumbnail.extractEnabled.value) return@LaunchedEffect
        }
    }
    val request = remember(source, thumbnail, sizePx) {
        val path = thumbnail ?: return@remember null
        val src = source ?: return@remember null
        with(context) {
            coverThumbRequest(
                path = path,
                sizePx = sizePx,
                memoryKey = src.cacheIdentity,
            )
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (loaded == null) {
            Icon(
                Icons.Default.Movie,
                contentDescription = null,
                modifier = Modifier.size(iconSize),
                // Match [BrowseCoverThumb] list placeholder tint.
                tint = MaterialTheme.colorScheme.secondary,
            )
        } else if (request == null) {
            LaunchedEffect(loaded) { loaded.value = false }
        }
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { loaded?.value = true },
                onError = { loaded?.value = false },
            )
        }
    }
}

internal fun browseFileIcon(name: String): ImageVector = when (name.substringAfterLast('.', "").lowercase()) {
    "apk", "apks", "aab", "xapk", "apkm" -> Icons.Default.Android
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}

@Composable
fun BrowseFileGridItem(
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Long-press → system "Open with"; defaults to [onClick]. */
    onLongClick: (() -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    highlighted: Boolean = false,
    artwork: (@Composable () -> Unit)? = null,
    musicDetails: String? = null,
    subtitle: String? = null,
    onCaptionLongClick: (() -> Unit)? = null,
) {
    BrowseGridCell(
        name = name,
        musicDetails = musicDetails,
        subtitle = subtitle,
        onCaptionLongClick = onCaptionLongClick,
        onClick = onClick,
        onLongClick = onLongClick ?: onClick,
        modifier = modifier,
        overflow = overflow,
        highlighted = highlighted,
        thumb = artwork ?: {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    browseFileIcon(name),
                    contentDescription = null,
                    modifier = Modifier.size(BrowseGridPlaceholderIconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun BrowseGridCell(
    name: String,
    onClick: () -> Unit,
    thumb: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    highlighted: Boolean = false,
    isGallery: Boolean = false,
    musicDetails: String? = null,
    subtitle: String? = null,
    onCaptionLongClick: (() -> Unit)? = null,
    onCaptionClick: (() -> Unit)? = null,
) {
    if (Settings.gridCards) {
        BrowseGridCellCard(
            name, onClick, thumb, modifier, onLongClick, overflow, highlighted, isGallery, musicDetails, subtitle, onCaptionLongClick, onCaptionClick,
        )
        return
    }
    val tap = folderSelectTap(overflow)
    val menu = if (overflow != null && onCaptionClick != null && tap == null) remember { mutableStateOf(false) } else null
    val longClick = onLongClick ?: menu?.let { { it.value = true } } ?: onClick
    // Same caption metrics as Library grid (GalleryGridDefaults).
    val namePadH = GalleryGridDefaults.namePaddingH()
    val captionGap = 6.dp
    val aspectRatio = GalleryGridDefaults.cellAspectRatio(isGallery = isGallery)
    val nameHeight = captionBelowNameHeight()
    CaptionBelowGridFrame(
        onClick = tap?.toggle ?: onClick,
        onLongClick = tap?.toggle ?: longClick,
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .clip(captionBelowGridShape(aspectRatio))
                .background(
                    if (highlighted) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ),
        ) {
            thumb()
            FolderGridSelectionTick(tap?.selected == true)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = nameHeight + captionGap)
                .padding(top = captionGap)
                .padding(horizontal = namePadH),
        ) {
            val libraryTap = LocalLibraryCaptionTap.current
            if (overflow != null && menu != null) {
                BrowseItemOverflowButton(
                    actions = overflow,
                    placement = BrowseOverflowPlacement.GridBottomEnd,
                    modifier = Modifier.fillMaxWidth(),
                    triggerTapInsteadOfMenu = requireNotNull(onCaptionClick),
                    expandedState = menu,
                    triggerContent = { trigger ->
                        GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Center, trigger.fillMaxWidth())
                    },
                )
            } else if (overflow != null && tap == null && libraryTap != null) {
                LibraryFileCaption(overflow, BrowseOverflowPlacement.GridBottomEnd, libraryTap, onClick) {
                    GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Center, it)
                }
            } else if (overflow != null && tap == null) {
                val mode by (if (musicDetails == null) Settings.folderOverflowMenu else Settings.musicOverflowMenu).collectAsState()
                var longCaption by remember(mode) { mutableStateOf(false) }
                val measure = if (mode == 1) {
                    // Measure just the text, excluding the thumbnail gap and minimum caption band.
                    val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.labelMedium.lineHeight.toPx() }
                    Modifier.onSizeChanged { longCaption = it.height >= 3.5f * lineHeight }
                } else {
                    Modifier
                }
                BrowseItemOverflowButton(
                    triggerTapInsteadOfMenu = if (mode == 0 || (mode == 1 && longCaption)) onClick else null,
                    actions = overflow,
                    placement = BrowseOverflowPlacement.GridBottomEnd,
                    modifier = Modifier.fillMaxWidth(),
                    triggerLongClick = onCaptionLongClick ?: if (overflow.selectKey != null) {
                        { FolderSelectHost.current?.enter(overflow.toPick()) }
                    } else {
                        null
                    },
                    triggerContent = { trigger ->
                        GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Center, trigger.fillMaxWidth().then(measure))
                    },
                )
            } else {
                GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Center, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun BrowseCoverThumb(
    cover: BrowseCover?,
    modifier: Modifier = Modifier
        .size(GalleryGridDefaults.listLeadWidth())
        .clip(ShapeDefaults.Medium),
    placeholderSize: Dp = BrowseListLeadingIconSize,
    decodeSizePx: Int? = null,
    /**
     * Bumped by parent (e.g. SMB browse [refreshToken]) to clear sticky fail and re-fetch
     * **only when disk cache is missing**. Cache hits never re-download.
     */
    retryKey: Any? = null,
    /**
     * When false, only probe local disk for network/archive covers (old index-cache listing).
     * Skips remote download / stream extract so offline cached rows stay quiet.
     */
    allowRemoteFetch: Boolean = true,
    /**
     * Photo image cells (photo-grid virtual folder **or** Folder-mode image files):
     * gate network fetch with [Settings.downloadNetworkPhotoGridThumb]. Original page-cache
     * write uses [Settings.saveThumbOriginalCache] for these cells **and** gallery covers
     * (including zip-as-dir members). Thumbs always land in `*_thumb_cache`.
     */
    photoGridThumb: Boolean = false,
    placeholderIcon: ImageVector = Icons.Default.PhotoLibrary,
    /** Read-progress gid for this cover. 0 = derive from an archive cover, or skip. */
    progressGid: Long = 0L,
    loaded: MutableState<Boolean>? = null,
) {
    // Also reject SVG covers from cached listings, before disk/network probes or Coil.
    val cover = cover?.takeUnless { it.isSvgThumbnail() }
    val resolvedDecodePx = decodeSizePx ?: CoverThumb.listDecodePx()
    val context = LocalContext.current
    val downloadRemoteThumbs by Settings.downloadRemoteThumbs.collectAsState()
    val downloadNetworkArchiveThumbs by Settings.downloadNetworkArchiveThumbs.collectAsState()
    val downloadNetworkPhotoGridThumb by Settings.downloadNetworkPhotoGridThumb.collectAsState()
    val saveThumbOriginalCache by Settings.saveThumbOriginalCache.collectAsState()
    val allowNetworkImageDownload = if (photoGridThumb) downloadNetworkPhotoGridThumb else downloadRemoteThumbs
    val cacheThumbOriginal = saveThumbOriginalCache
    // Stable keys: BrowseCover is a new instance per list paint; identity by fields.
    val remoteKey = when (cover) {
        is BrowseCover.Smb -> "smb\u0000${cover.sourceId}\u0000${cover.remoteRelativeFile}"
        is BrowseCover.WebDav -> "dav\u0000${cover.sourceId}\u0000${cover.remoteRelativeFile}"
        is BrowseCover.SmbArchive -> "smba\u0000${cover.sourceId}\u0000${cover.remoteRelativeFile}"
        is BrowseCover.WebDavArchive -> "dava\u0000${cover.sourceId}\u0000${cover.remoteRelativeFile}"
        is BrowseCover.SmbZipMember ->
            "smbz\u0000${cover.sourceId}\u0000${cover.zipRelativeFile}\u0000${cover.memberRel}"
        is BrowseCover.WebDavZipMember ->
            "davz\u0000${cover.sourceId}\u0000${cover.zipRelativeFile}\u0000${cover.memberRel}"
        is BrowseCover.LocalArchive -> "arch\u0000${cover.archivePath}"
        is BrowseCover.Local -> "local\u0000${cover.path}"
        is BrowseCover.DocumentPage -> "doc\u0000${cover.cacheKey}\u0000${cover.index}"
        null -> null
    }
    val pageThumbId = remember(remoteKey) { browseCoverThumbIdentity(cover) }
    val isGeneratedLocalThumb = remember(remoteKey) {
        cover is BrowseCover.Local &&
            !ZipPaths.isZipPath(cover.path.toString()) &&
            needsGeneratedPageThumb(FileUtils.getExtensionFromFilename(cover.path.name))
    }
    // Local image paths: bind cached thumb immediately when known; for generated
    // formats (JXL/JXR/AVIF/HEIC/JP2), wait for LaunchedEffect so 40+ tablet grid
    // cells don't stampede Coil / Dispatchers.Default before thumbs exist on disk.
    var localPath by remember(remoteKey) {
        mutableStateOf(
            when (cover) {
                is BrowseCover.Local -> {
                    val known = pageThumbId?.let { ReaderPageThumb.findIfKnown(it) }
                    when {
                        known != null -> known
                        isGeneratedLocalThumb -> null
                        allowRemoteFetch -> cover.path
                        else -> null
                    }
                }
                is BrowseCover.Smb -> SmbCache.peekCachedThumb(cover.sourceId, cover.remoteRelativeFile)
                is BrowseCover.WebDav -> WebDavCache.peekCachedThumb(cover.sourceId, cover.remoteRelativeFile)
                is BrowseCover.LocalArchive,
                is BrowseCover.SmbArchive,
                is BrowseCover.WebDavArchive,
                is BrowseCover.SmbZipMember,
                is BrowseCover.WebDavZipMember,
                is BrowseCover.DocumentPage,
                null,
                -> null
            },
        )
    }
    var fetchFailed by remember(remoteKey) { mutableStateOf(false) }
    // Internal resume counter + external retryKey both re-run the download effect.
    var resumeEpoch by remember(remoteKey) { mutableIntStateOf(0) }
    var retryMissingPageThumb by remember(remoteKey, retryKey, resumeEpoch) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, remoteKey) {
        if (cover !is BrowseCover.Smb && cover !is BrowseCover.WebDav &&
            cover !is BrowseCover.LocalArchive && cover !is BrowseCover.SmbArchive &&
            cover !is BrowseCover.WebDavArchive &&
            cover !is BrowseCover.SmbZipMember &&
            cover !is BrowseCover.WebDavZipMember &&
            cover !is BrowseCover.DocumentPage
        ) {
            return@DisposableEffect onDispose { }
        }
        var paused = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> paused = true
                Lifecycle.Event.ON_RESUME -> if (paused) {
                    paused = false
                    // Disk probe / re-download is owned by LaunchedEffect (IO).
                    fetchFailed = false
                    resumeEpoch++
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Lazy: only runs when this row is composed (in LazyColumn viewport).
    // Always probe disk on IO first so cached thumbs show even when download is off.
    // Folder image covers use [downloadRemoteThumbs] (or photo-grid prefs);
    // original page-cache write uses [saveThumbOriginalCache] for gallery covers too
    // (zip-as-dir members write `zip_folder_pages` only when that toggle is on);
    // archive first-page uses [downloadNetworkArchiveThumbs].
    LaunchedEffect(
        remoteKey,
        retryKey,
        resumeEpoch,
        retryMissingPageThumb,
        allowNetworkImageDownload,
        cacheThumbOriginal,
        downloadNetworkArchiveThumbs,
        allowRemoteFetch,
    ) {
        if (pageThumbId != null) {
            val cached = withIOContext { ReaderPageThumb.find(pageThumbId) }
            if (cached != null) {
                if (localPath != cached) localPath = cached
                fetchFailed = false
                return@LaunchedEffect
            }
            if (localPath?.let(ReaderPageThumb::isThumbPath) == true) localPath = null
        }
        when (cover) {
            is BrowseCover.Local -> {
                if (!allowRemoteFetch) return@LaunchedEffect
                if (isGeneratedLocalThumb && pageThumbId != null) {
                    // Brief settle lets fast-flung cells cancel before starting a
                    // non-cancellable native decode, and caps queued cells like video thumbs.
                    delay(60)
                    val ready = ReaderPageThumb.withComposeGenerateJob {
                        ReaderPageThumb.ensureFromFile(pageThumbId, cover.path, cover.path.name)
                    }
                    localPath = ready ?: cover.path
                } else if (localPath == null) {
                    localPath = cover.path
                }
                return@LaunchedEffect
            }
            is BrowseCover.DocumentPage -> {
                suspend fun probe(): Path? = withIOContext {
                    val thumbId = browseCoverThumbIdentity(cover)
                    if (thumbId != null) {
                        ReaderPageThumb.find(thumbId)?.let { return@withIOContext it }
                    }
                    DocumentExtractCache.findCachedPage(cover.cacheKey, cover.index)
                }
                val hit = probe()
                if (hit != null) {
                    localPath = hit
                    fetchFailed = false
                    return@LaunchedEffect
                }
                if (!allowRemoteFetch) return@LaunchedEffect
                // Extract is requested by the reader photo grid; poll while this
                // cell is composed (cancelled when it leaves the viewport).
                while (true) {
                    delay(250)
                    val next = probe() ?: continue
                    localPath = next
                    fetchFailed = false
                    return@LaunchedEffect
                }
            }
            is BrowseCover.LocalArchive -> {
                // ZIP/TAR mmap page 0; RAR/CBR/7z first-page (same open as local reader).
                when (val result = withIOContext { ArchiveCoverCache.ensureCover(cover.archivePath) }) {
                    is CoverEnsureResult.Hit -> {
                        localPath = result.path
                        fetchFailed = false
                    }
                    CoverEnsureResult.NoImages -> {
                        // Native "Found 0 images" — library row removed; browse demotes to file.
                        withIOContext {
                            LocalLibrary.hideEmptyArchive(cover.archivePath.toString())
                        }
                    }
                    CoverEnsureResult.Skip -> {
                        // Leave placeholder; ON_RESUME retries (ArchiveAccess busy while reader open).
                        fetchFailed = localPath == null
                    }
                }
            }
            is BrowseCover.SmbArchive -> {
                val key = "smb:${cover.sourceId}:${cover.remoteRelativeFile}"
                val name = cover.remoteRelativeFile.substringAfterLast('/')
                    .substringAfterLast('\\')
                val solid = isSolidArchiveFileName(name)
                // Always probe disk (thumb JPEG or solid extract page 0) even if download is off.
                val diskOnly = withIOContext { ArchiveCoverCache.tryDiskCover(key) }
                if (diskOnly != null) {
                    localPath = diskOnly
                    fetchFailed = false
                    return@LaunchedEffect
                }
                if (!allowRemoteFetch || !downloadNetworkArchiveThumbs) return@LaunchedEffect
                val result = withIOContext {
                    if (solid) {
                        ArchiveCoverCache.ensureSolidStreamCover(key) {
                            val source = SmbRepository.load(cover.sourceId)
                                ?: error("SMB source missing")
                            val password = SmbPasswordStore.get(cover.sourceId)
                            SmbArchiveByteSource(
                                source,
                                password,
                                cover.remoteRelativeFile,
                                preferSequential = true,
                                pipeline = false,
                                sequentialWindow =
                                com.hippo.ehviewer.library.ReadAheadArchiveByteSource.COVER_WINDOW,
                                yieldable = true,
                            )
                        }
                    } else {
                        ArchiveCoverCache.ensureStreamCover(key) {
                            val source = SmbRepository.load(cover.sourceId)
                                ?: error("SMB source missing")
                            val password = SmbPasswordStore.get(cover.sourceId)
                            SmbArchiveByteSource(
                                source,
                                password,
                                cover.remoteRelativeFile,
                                pipeline = !isDocumentFileName(name) && !isMobiContainerFileName(name),
                                yieldable = true,
                                readahead = !isPdfFileName(name),
                            )
                        }
                    }
                }
                when (result) {
                    is CoverEnsureResult.Hit -> {
                        localPath = result.path
                        fetchFailed = false
                    }
                    CoverEnsureResult.NoImages -> EmptyArchiveRegistry.mark(key)
                    CoverEnsureResult.Skip -> Unit
                }
            }
            is BrowseCover.WebDavArchive -> {
                val key = "webdav:${cover.sourceId}:${cover.remoteRelativeFile}"
                val name = cover.remoteRelativeFile.substringAfterLast('/')
                    .substringAfterLast('\\')
                val solid = isSolidArchiveFileName(name)
                val diskOnly = withIOContext { ArchiveCoverCache.tryDiskCover(key) }
                if (diskOnly != null) {
                    localPath = diskOnly
                    fetchFailed = false
                    return@LaunchedEffect
                }
                if (!allowRemoteFetch || !downloadNetworkArchiveThumbs) return@LaunchedEffect
                val result = withIOContext {
                    if (solid) {
                        ArchiveCoverCache.ensureSolidStreamCover(key) {
                            val source = cover.browserSource ?: WebDavRepository.load(cover.sourceId)
                                ?: error("WebDAV source missing")
                            val password = WebDavPasswordStore.get(cover.sourceId)
                            WebDavArchiveByteSource(
                                source,
                                password,
                                cover.remoteRelativeFile,
                                preferSequential = true,
                                pipeline = false,
                                sequentialWindow =
                                com.hippo.ehviewer.library.ReadAheadArchiveByteSource.COVER_WINDOW,
                            )
                        }
                    } else {
                        ArchiveCoverCache.ensureStreamCover(key) {
                            val source = cover.browserSource ?: WebDavRepository.load(cover.sourceId)
                                ?: error("WebDAV source missing")
                            val password = WebDavPasswordStore.get(cover.sourceId)
                            WebDavArchiveByteSource(
                                source,
                                password,
                                cover.remoteRelativeFile,
                                pipeline = !isDocumentFileName(name) && !isMobiContainerFileName(name),
                                readahead = !isPdfFileName(name),
                            )
                        }
                    }
                }
                when (result) {
                    is CoverEnsureResult.Hit -> {
                        localPath = result.path
                        fetchFailed = false
                    }
                    CoverEnsureResult.NoImages -> EmptyArchiveRegistry.mark(key)
                    CoverEnsureResult.Skip -> Unit
                }
            }
            is BrowseCover.Smb -> {
                if (localPath != null && !retryMissingPageThumb && resumeEpoch == 0) {
                    fetchFailed = false
                    return@LaunchedEffect
                }
                val cached = withIOContext {
                    SmbCache.cachedThumbIfPresent(cover.sourceId, cover.remoteRelativeFile)
                }
                if (cached != null) {
                    localPath = cached
                    fetchFailed = false
                    return@LaunchedEffect
                }
                if (!allowRemoteFetch || !allowNetworkImageDownload) {
                    // No network; placeholder only when nothing cached.
                    fetchFailed = false
                    return@LaunchedEffect
                }
                fetchFailed = false
                var lastError: Throwable? = null
                repeat(3) { attempt ->
                    try {
                        // Password decrypt runBlocks if called on Main. Keep the whole
                        // fetch on IO so scrolling is not stalled per image row.
                        localPath = withIOContext {
                            val source = SmbRepository.load(cover.sourceId) ?: error("SMB source missing")
                            val password = SmbPasswordStore.get(cover.sourceId)
                            SmbCache.ensureBrowseThumb(
                                cover.sourceId,
                                cover.remoteRelativeFile,
                                cacheOriginal = cacheThumbOriginal,
                                readEmbeddedJpeg = {
                                    embeddedRawJpegOrNull(cover.remoteRelativeFile) {
                                        SmbGateway.withFileRangeRead(
                                            source,
                                            password,
                                            cover.remoteRelativeFile,
                                        ) { size, readAt ->
                                            readEmbeddedRawJpeg(size, readAt)
                                        }
                                    }
                                },
                            ) { out ->
                                SmbGateway.downloadFile(
                                    source,
                                    password,
                                    cover.remoteRelativeFile,
                                    out,
                                    yieldable = true,
                                )
                            }
                        }
                        fetchFailed = false
                        return@LaunchedEffect
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        lastError = e
                        if (attempt < 2) kotlinx.coroutines.delay(150L * (attempt + 1))
                    }
                }
                lastError?.let { logcat(it) }
                fetchFailed = true
            }
            is BrowseCover.WebDav -> {
                if (localPath != null && !retryMissingPageThumb && resumeEpoch == 0) {
                    fetchFailed = false
                    return@LaunchedEffect
                }
                val cached = withIOContext {
                    WebDavCache.cachedThumbIfPresent(cover.sourceId, cover.remoteRelativeFile)
                }
                if (cached != null) {
                    localPath = cached
                    fetchFailed = false
                    return@LaunchedEffect
                }
                if (!allowRemoteFetch || !allowNetworkImageDownload) {
                    fetchFailed = false
                    return@LaunchedEffect
                }
                fetchFailed = false
                var lastError: Throwable? = null
                repeat(3) { attempt ->
                    try {
                        localPath = withIOContext {
                            val source = cover.browserSource ?: WebDavRepository.load(cover.sourceId) ?: error("WebDAV source missing")
                            val password = WebDavPasswordStore.get(cover.sourceId)
                            WebDavCache.ensureBrowseThumb(
                                cover.sourceId,
                                cover.remoteRelativeFile,
                                cacheOriginal = cacheThumbOriginal,
                                readEmbeddedJpeg = {
                                    embeddedRawJpegOrNull(cover.remoteRelativeFile) {
                                        val size = WebDavClient.fileSizeOrNull(
                                            source,
                                            password,
                                            cover.remoteRelativeFile,
                                        ) ?: return@embeddedRawJpegOrNull null
                                        readEmbeddedRawJpeg(size) { off, len ->
                                            val buf = ByteArray(len)
                                            val n = WebDavClient.readRange(
                                                source,
                                                password,
                                                cover.remoteRelativeFile,
                                                off,
                                                buf,
                                                0,
                                                len,
                                            )
                                            when {
                                                n <= 0 -> null
                                                n == len -> buf
                                                else -> buf.copyOf(n)
                                            }
                                        }
                                    }
                                },
                            ) { out ->
                                WebDavClient.downloadFile(source, password, cover.remoteRelativeFile, out)
                            }
                        }
                        fetchFailed = false
                        return@LaunchedEffect
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        lastError = e
                        if (attempt < 2) kotlinx.coroutines.delay(150L * (attempt + 1))
                    }
                }
                lastError?.let { logcat(it) }
                fetchFailed = true
            }
            is BrowseCover.SmbZipMember -> {
                val key = "smb:${cover.sourceId}:${cover.zipRelativeFile}"
                val thumbPath = SmbCache.thumbCachePath(
                    cover.sourceId,
                    ZipMemberCover.thumbRemote(cover.zipRelativeFile, cover.memberRel),
                )
                val cached = withIOContext {
                    SmbCache.cachedThumbIfPresent(
                        cover.sourceId,
                        ZipMemberCover.thumbRemote(cover.zipRelativeFile, cover.memberRel),
                    )
                }
                if (cached != null) {
                    localPath = cached
                    fetchFailed = false
                    return@LaunchedEffect
                }
                val originOnDisk = withIOContext {
                    ZipMemberCover.destFile(key, cover.memberRel).let { f ->
                        f.isFile && f.length() > 0L
                    }
                }
                if (!originOnDisk && (!allowRemoteFetch || !allowNetworkImageDownload)) {
                    return@LaunchedEffect
                }
                val extracted = withIOContext {
                    SmbCache.withBrowseThumbFetchSlot {
                        val source = SmbRepository.load(cover.sourceId)
                        val password = source?.let { SmbPasswordStore.get(it.id) }
                        ZipMemberCover.ensureBrowseThumb(
                            zipKey = key,
                            memberRel = cover.memberRel,
                            destJpeg = java.io.File(thumbPath.toString()),
                            cacheOriginal = cacheThumbOriginal,
                            notifyTooLarge = false,
                            openSource = {
                                if (source == null || password == null) {
                                    null
                                } else {
                                    SmbArchiveByteSource(
                                        source,
                                        password,
                                        cover.zipRelativeFile,
                                        pipeline = false,
                                        yieldable = true,
                                    )
                                }
                            },
                        )
                    }
                }
                if (extracted != null) {
                    SmbCache.markPresent(extracted)
                    localPath = extracted
                    fetchFailed = false
                } else {
                    fetchFailed = localPath == null
                }
            }
            is BrowseCover.WebDavZipMember -> {
                val key = "webdav:${cover.sourceId}:${cover.zipRelativeFile}"
                val thumbPath = WebDavCache.thumbCachePath(
                    cover.sourceId,
                    ZipMemberCover.thumbRemote(cover.zipRelativeFile, cover.memberRel),
                )
                val cached = withIOContext {
                    WebDavCache.cachedThumbIfPresent(
                        cover.sourceId,
                        ZipMemberCover.thumbRemote(cover.zipRelativeFile, cover.memberRel),
                    )
                }
                if (cached != null) {
                    localPath = cached
                    fetchFailed = false
                    return@LaunchedEffect
                }
                val originOnDisk = withIOContext {
                    ZipMemberCover.destFile(key, cover.memberRel).let { f ->
                        f.isFile && f.length() > 0L
                    }
                }
                if (!originOnDisk && (!allowRemoteFetch || !allowNetworkImageDownload)) {
                    return@LaunchedEffect
                }
                val extracted = withIOContext {
                    WebDavCache.withBrowseThumbFetchSlot {
                        val source = WebDavRepository.load(cover.sourceId)
                        val password = source?.let { WebDavPasswordStore.get(it.id) }
                        ZipMemberCover.ensureBrowseThumb(
                            zipKey = key,
                            memberRel = cover.memberRel,
                            destJpeg = java.io.File(thumbPath.toString()),
                            cacheOriginal = cacheThumbOriginal,
                            notifyTooLarge = false,
                            openSource = {
                                if (source == null || password == null) {
                                    null
                                } else {
                                    WebDavArchiveByteSource(
                                        source,
                                        password,
                                        cover.zipRelativeFile,
                                        pipeline = false,
                                    )
                                }
                            },
                        )
                    }
                }
                if (extracted != null) {
                    WebDavCache.markPresent(extracted)
                    localPath = extracted
                    fetchFailed = false
                } else {
                    fetchFailed = localPath == null
                }
            }
            else -> return@LaunchedEffect
        }
    }

    // Disk thumbs are already ~768px JPEG (OriginDiskCache.THUMB_EDGE); Coil is a light second pass.
    val requestPath = localPath
    val request = remember(cover, requestPath, resolvedDecodePx) {
        requestPath?.let { path ->
            val cacheKey = if (ReaderPageThumb.isThumbPath(path)) {
                "pgt:${browseCoverThumbIdentity(cover) ?: path}@$resolvedDecodePx"
            } else {
                when (cover) {
                    is BrowseCover.Smb ->
                        "smb-thumb:${cover.sourceId}:${cover.remoteRelativeFile}@${SmbCache.THUMB_DISK_EDGE}"
                    is BrowseCover.WebDav ->
                        "dav-thumb:${cover.sourceId}:${cover.remoteRelativeFile}@${WebDavCache.THUMB_DISK_EDGE}"
                    is BrowseCover.SmbArchive ->
                        "smba-thumb:${cover.sourceId}:${cover.remoteRelativeFile}@${ArchiveCoverCache.THUMB_EDGE}"
                    is BrowseCover.WebDavArchive ->
                        "dava-thumb:${cover.sourceId}:${cover.remoteRelativeFile}@${ArchiveCoverCache.THUMB_EDGE}"
                    is BrowseCover.LocalArchive ->
                        "arch-thumb:${cover.archivePath}@${ArchiveCoverCache.THUMB_EDGE}"
                    is BrowseCover.SmbZipMember ->
                        "smbz-thumb:${cover.sourceId}:${cover.zipRelativeFile}!${cover.memberRel}@${SmbCache.THUMB_DISK_EDGE}"
                    is BrowseCover.WebDavZipMember ->
                        "davz-thumb:${cover.sourceId}:${cover.zipRelativeFile}!${cover.memberRel}@${WebDavCache.THUMB_DISK_EDGE}"
                    is BrowseCover.DocumentPage ->
                        "doc-page:${cover.cacheKey}:${cover.index}@$resolvedDecodePx"
                    is BrowseCover.Local -> cover.path.toString()
                    null -> path.toString()
                }
            }
            with(context) {
                coverThumbRequest(
                    path = path.toString(),
                    sizePx = resolvedDecodePx,
                    memoryKey = cacheKey,
                )
            }
        }
    }

    val boundGid = when {
        progressGid != 0L -> progressGid
        cover is BrowseCover.SmbArchive ->
            stableGalleryId(cover.sourceId, "smba:${cover.remoteRelativeFile.trim('/')}")
        cover is BrowseCover.WebDavArchive ->
            stableGalleryId(cover.sourceId, "dava:${cover.remoteRelativeFile.trim('/')}")
        else -> 0L
    }
    if (boundGid != 0L) {
        localPath?.let { LandscapeCoverMarks.bindPath(it.toString(), boundGid) }
        if (cover is BrowseCover.Local) LandscapeCoverMarks.bindPath(cover.path.toString(), boundGid)
    }
    // Icon under AsyncImage: first load shows placeholder; cache hits paint immediately
    // without Success-only gating (which flashed on every LazyList recycle).
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        if (loaded == null) {
            Icon(
                placeholderIcon,
                contentDescription = null,
                modifier = Modifier.size(placeholderSize),
                tint = MaterialTheme.colorScheme.secondary,
            )
        } else if (request == null) {
            LaunchedEffect(loaded) { loaded.value = false }
        }
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { loaded?.value = true },
                onError = { state ->
                    loaded?.value = false
                    // The file can also be trimmed between the disk probe and Coil opening it.
                    if (requestPath != null && localPath == requestPath &&
                        state.result.throwable is FileNotFoundException
                    ) {
                        if (ReaderPageThumb.isThumbPath(requestPath)) {
                            retryMissingPageThumb = true
                        } else if (cover is BrowseCover.WebDav) {
                            WebDavCache.markAbsent(requestPath)
                            localPath = null
                            retryMissingPageThumb = true
                        } else if (cover is BrowseCover.Smb) {
                            SmbCache.markAbsent(requestPath)
                            localPath = null
                            retryMissingPageThumb = true
                        }
                    }
                },
            )
        }
    }
}

/** Horizontal inset for section titles in list mode, matching the grid margin. */
val LocalBrowseListHeaderInset = compositionLocalOf { 0.dp }

/**
 * Section label for folder browse lists (Directories / Galleries / …).
 * Optional [onClick] / [onLongClick] (e.g. collapse, library flatten) uses **no ripple**
 * (`indication = null`).
 * When clickable, the hit target is the full header row (text + trailing space),
 * same in list and grid — not only the label glyphs.
 */
@Composable
fun BrowseSectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    section: BrowseFolderSection? = null,
    compactTop: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val haptic = LocalHapticFeedback.current
    val listInset = LocalBrowseListHeaderInset.current
    val host = FolderSelectHost.current
    val count = section?.let { host?.count(it) }
    val label = if (count != null) "$text (${count.first}/${count.second})" else text
    // Recent/Favorites keep their collapse gesture. Other folder sections select
    // their rows, including when select mode is still off.
    val selectTarget = section?.takeIf {
        it != BrowseFolderSection.Recent &&
            it != BrowseFolderSection.Favorites &&
            host != null
    }
    val longClick = onLongClick ?: selectTarget?.let { target ->
        { host?.selectSection(target) }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        color = color,
        modifier = modifier
            .padding(horizontal = listInset)
            .then(
                if (onClick != null || longClick != null) {
                    // fillMaxWidth so list matches grid: tap anywhere on the header band.
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onClick = { onClick?.invoke() },
                            onLongClick = longClick?.let { action ->
                                {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    action()
                                }
                            },
                        )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp)
            .padding(top = if (compactTop) 0.dp else 8.dp, bottom = 8.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseSearchSectionHeader(
    searching: Boolean,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val listInset = LocalBrowseListHeaderInset.current
    val host = FolderSelectHost.current
    val count = host?.count(BrowseFolderSection.Search)
    val title = stringResource(R.string.browse_search)
    val label = if (count != null) "$title (${count.first}/${count.second})" else title
    val selectAll = host != null
    Row(
        modifier = Modifier
            .padding(horizontal = listInset)
            .fillMaxWidth()
            .then(
                if (selectAll) {
                    Modifier.combinedClickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onClick,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            host.selectSection(BrowseFolderSection.Search)
                        },
                    )
                } else {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onClick,
                    )
                },
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (searching) {
            CircularWavyProgressIndicator(modifier = Modifier.size(18.dp))
        }
    }
}

/** In-memory collapse keys for folder-view section headers (not disk-persisted). */
enum class BrowseFolderSection {
    Recent,
    Favorites,
    Search,
    Directories,
    Galleries,
    Documents,
    Videos,
    Music,
    Files,
    Playlists,
    Series,
    Artists,
    Albums,
}

/** Collapsed folder Recent strip: one grid row, two list rows. */
const val BROWSE_RECENT_PREVIEW_GRID_ROWS = 1
const val BROWSE_RECENT_PREVIEW_LIST_ROWS = 2

/** Item cap for the collapsed Recent strip (preview rows × the current column count). */
fun browseRecentPreviewLimit(grid: Boolean, gridColumnCount: Int, listColumnCount: Int): Int {
    val columns = (if (grid) gridColumnCount else listColumnCount).coerceAtLeast(1)
    val rows = if (grid) BROWSE_RECENT_PREVIEW_GRID_ROWS else BROWSE_RECENT_PREVIEW_LIST_ROWS
    return columns * rows
}

/**
 * Preview rows vs full strip for one folder (Recent/Favorites).
 * [defaultExpanded] is the persisted lock: used until the header is tapped
 * (in-session override in [BrowseSession]). Changing the lock updates the
 * strip only while there is no override yet — it does not rewrite session state.
 */
@Composable
fun rememberRecentStripExpanded(
    folderKey: Any?,
    defaultExpanded: Boolean,
): Pair<Boolean, (Boolean) -> Unit> {
    val key = folderKey?.toString().orEmpty()
    var expanded by remember(key) {
        mutableStateOf(BrowseSession.recentStripExpanded(key) ?: defaultExpanded)
    }
    var lastDefault by remember(key) { mutableStateOf(defaultExpanded) }
    LaunchedEffect(key, defaultExpanded) {
        if (lastDefault != defaultExpanded) {
            lastDefault = defaultExpanded
            expanded = defaultExpanded
            BrowseSession.setRecentStripExpanded(key, defaultExpanded)
        } else if (BrowseSession.recentStripExpanded(key) == null) {
            expanded = defaultExpanded
        }
    }
    val setExpanded: (Boolean) -> Unit = { value ->
        expanded = value
        BrowseSession.setRecentStripExpanded(key, value)
    }
    return expanded to setExpanded
}

/**
 * Header gestures for Recent/Favorites strips. A fully collapsed section opens on
 * tap or long-press. Otherwise tap switches the preview rows / full list, and
 * long-press collapses the section.
 */
fun onRecentHeaderGesture(
    collapsed: Boolean,
    longPress: Boolean,
    setCollapsed: (Boolean) -> Unit,
    expanded: Boolean,
    setExpanded: (Boolean) -> Unit,
    entryCount: Int,
    previewLimit: Int,
) {
    if (collapsed) {
        setCollapsed(false)
        return
    }
    if (longPress) {
        setCollapsed(true)
        return
    }
    if (entryCount > previewLimit) setExpanded(!expanded)
}

/**
 * Section collapse for **one folder** ([folderKey] = path / SMB-WebDAV dir key).
 * Hide Videos here does not collapse Videos in other directories. Process memory only
 * (return to the same folder restores; process death clears).
 *
 * [defaultCollapsed] applies only to sections the user has not tapped in this folder.
 */
@Composable
fun rememberBrowseSectionCollapse(
    folderKey: Any? = null,
    defaultCollapsed: Set<BrowseFolderSection> = emptySet(),
): Triple<Set<BrowseFolderSection>, (BrowseFolderSection) -> Unit, (BrowseFolderSection, Boolean) -> Unit> {
    val key = folderKey?.toString().orEmpty()
    var stored by remember(key) {
        mutableStateOf(BrowseSession.collapsedBrowseSections(key))
    }
    var touched by remember(key) {
        mutableStateOf(BrowseSession.collapsedBrowseTouched(key))
    }
    val collapsed = remember(stored, touched, defaultCollapsed) {
        buildSet {
            for (section in BrowseFolderSection.entries) {
                val isCollapsed = if (section.name in touched) {
                    section.name in stored
                } else {
                    section in defaultCollapsed
                }
                if (isCollapsed) add(section)
            }
        }
    }
    val apply: (BrowseFolderSection, Boolean) -> Unit = { section, wantCollapsed ->
        val next = stored.toMutableSet()
        if (wantCollapsed) next.add(section.name) else next.remove(section.name)
        val nextTouched = touched + section.name
        stored = next
        touched = nextTouched
        BrowseSession.setCollapsedBrowseSections(key, next)
        BrowseSession.setCollapsedBrowseTouched(key, nextTouched)
    }
    val toggle: (BrowseFolderSection) -> Unit = { section ->
        apply(section, section !in collapsed)
    }
    return Triple(collapsed, toggle, apply)
}

@Composable
fun BrowseEmptyHint(text: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.padding(24.dp)) {
        Text(text = text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun BrowseGridCellCard(
    name: String,
    onClick: () -> Unit,
    thumb: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    overflow: BrowseOverflowActions? = null,
    highlighted: Boolean = false,
    isGallery: Boolean = false,
    musicDetails: String? = null,
    subtitle: String? = null,
    onCaptionLongClick: (() -> Unit)? = null,
    onCaptionClick: (() -> Unit)? = null,
) {
    val tap = folderSelectTap(overflow)
    val menu = if (overflow != null && onCaptionClick != null && tap == null) remember { mutableStateOf(false) } else null
    val longClick = onLongClick ?: menu?.let { { it.value = true } } ?: onClick
    // Same caption metrics as Library grid (GalleryGridDefaults).
    val aspectRatio = GalleryGridDefaults.cellAspectRatio(isGallery = isGallery)
    val nameHeight = GalleryGridDefaults.nameHeight()
    val namePadH = GalleryGridDefaults.namePaddingH()
    val namePadBottom = GalleryGridDefaults.namePaddingBottom()
    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        onClick = tap?.toggle ?: onClick,
        onLongClick = tap?.toggle ?: longClick,
        colors = if (tap?.selected ?: highlighted) folderSelectedCardColors() else GalleryGridDefaults.cardColors(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .clip(ShapeDefaults.Medium),
            ) {
                thumb()
            }
            // Min 2-line band so 1-line and 2-line rows stay compact; expands to 3 lines when needed.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = nameHeight)
                    .padding(horizontal = namePadH),
                contentAlignment = Alignment.BottomStart,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = namePadBottom),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val libraryTap = LocalLibraryCaptionTap.current
                    if (overflow != null && menu != null) {
                        BrowseItemOverflowButton(
                            actions = overflow,
                            placement = BrowseOverflowPlacement.GridBottomEnd,
                            modifier = Modifier.weight(1f),
                            triggerTapInsteadOfMenu = requireNotNull(onCaptionClick),
                            expandedState = menu,
                            triggerContent = { trigger ->
                                GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Start, trigger.fillMaxWidth())
                            },
                        )
                        return@Row
                    }
                    if (overflow != null && tap == null && libraryTap != null) {
                        LibraryFileCaption(overflow, BrowseOverflowPlacement.GridBottomEnd, libraryTap, onClick) {
                            GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Start, it)
                        }
                        return@Row
                    }
                    val caption = if (tap == null && onCaptionLongClick != null) {
                        Modifier.weight(1f).combinedClickable(
                            interactionSource = null,
                            indication = null,
                            onClick = onClick,
                            onLongClick = onCaptionLongClick,
                        )
                    } else {
                        Modifier.weight(1f)
                    }
                    GridCaption(name, musicDetails, subtitle, isGallery, aspectRatio, TextAlign.Start, caption)
                    overflow?.let { actions ->
                        BrowseItemOverflowButton(
                            actions = actions,
                            placement = BrowseOverflowPlacement.GridBottomEnd,
                        )
                    }
                }
            }
        }
    }
}

internal val LocalCatalogCaption = androidx.compose.runtime.compositionLocalOf<com.hippo.ehviewer.library.CatalogCaption?> { null }

@Composable
private fun GridCaption(
    name: String,
    details: String?,
    subtitle: String?,
    isGallery: Boolean,
    aspectRatio: Float,
    align: TextAlign,
    modifier: Modifier,
) {
    val catalog = LocalCatalogCaption.current
    if (catalog != null) {
        val preference = if (catalog.movie) Settings.movieCaptionMode else Settings.ebookCaptionMode
        MusicGridCaption(catalog.title, catalog.details, align, modifier, MusicCaptionMode.fromPref(preference.collectAsState().value))
        return
    }
    val style = MaterialTheme.typography.labelMedium
    if (details == null) {
        val lines = if (LocalBrowseCoverAspectRatio.current != null && aspectRatio < 1f) 3 else gridCaptionMaxLines(name, isGallery, aspectRatio)
        if (!subtitle.isNullOrBlank()) {
            Column(modifier) {
                Text(name, Modifier.fillMaxWidth(), style = style, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)
                Text(
                    subtitle,
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = align,
                )
            }
            return
        }
        Text(name, modifier, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)
        return
    }
    MusicGridCaption(name, details, align, modifier)
}

@Composable
internal fun MusicGridCaption(
    name: String,
    details: String,
    align: TextAlign,
    modifier: Modifier,
    mode: MusicCaptionMode = MusicCaptionMode.fromPref(Settings.musicCaptionMode.collectAsState().value),
) {
    val style = MaterialTheme.typography.labelMedium
    val fixed = Modifier.fillMaxWidth()
    val scrolling = fixed.basicMarquee(iterations = Int.MAX_VALUE)
    Column(modifier) {
        Text(
            name,
            if (mode.titleLines == 1) scrolling else fixed,
            style = style,
            maxLines = mode.titleLines,
            overflow = if (mode.titleLines == 1) TextOverflow.Clip else TextOverflow.Ellipsis,
            textAlign = align,
        )
        if (details.isNotBlank()) {
            Text(
                details,
                if (mode == MusicCaptionMode.FullTitle) scrolling else fixed,
                style = style,
                maxLines = mode.artistLines,
                textAlign = align,
                overflow = if (mode == MusicCaptionMode.FullTitle) TextOverflow.Clip else TextOverflow.Ellipsis,
            )
        }
    }
}
