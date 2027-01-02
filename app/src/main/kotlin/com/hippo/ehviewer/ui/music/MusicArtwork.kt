package com.hippo.ehviewer.ui.music

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.ReaderPageThumb
import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.main.BrowseCover
import com.hippo.ehviewer.ui.main.browseCoverThumbIdentity
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path

// Share the folder thumbnail caches, including SAF and MediaStore paths.
private suspend fun BrowseCover.artworkFile(): Path? {
    val identity = browseCoverThumbIdentity(this) ?: return null
    ReaderPageThumb.find(identity)?.let { return it }
    val download = Settings.downloadRemoteThumbs.value
    val cacheOriginal = Settings.saveThumbOriginalCache.value
    return when (this) {
        is BrowseCover.Local -> ReaderPageThumb.ensureFromFile(identity, path) ?: path
        is BrowseCover.Smb -> {
            if (!download) return SmbCache.cachedThumbIfPresent(sourceId, remoteRelativeFile)
            SmbCache.ensureBrowseThumb(sourceId, remoteRelativeFile, cacheOriginal) { out ->
                val source = requireNotNull(SmbRepository.load(sourceId))
                SmbGateway.downloadFile(source, SmbPasswordStore.get(sourceId), remoteRelativeFile, out, yieldable = true)
            }
        }
        is BrowseCover.WebDav -> {
            if (!download) return WebDavCache.cachedThumbIfPresent(sourceId, remoteRelativeFile)
            WebDavCache.ensureBrowseThumb(sourceId, remoteRelativeFile, cacheOriginal) { out ->
                val source = com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(sourceId)))
                WebDavClient.downloadFile(source, WebDavPasswordStore.get(sourceId), remoteRelativeFile, out)
            }
        }
        else -> null
    }
}

private fun decodeArtwork(path: String): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val size = maxOf(info.size.width, info.size.height)
        if (size > 384) decoder.setTargetSampleSize((size + 383) / 384)
    }
}.getOrNull()

internal suspend fun MusicTrack.systemArtwork(tags: MusicTags): Bitmap? = withContext(Dispatchers.IO) {
    tags.art?.let(::decodeArtwork) ?: runCatching { cover?.artworkFile() }.getOrNull()?.let { decodeArtwork(it.toString()) }
}
