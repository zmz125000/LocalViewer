package com.hippo.ehviewer.library

import android.content.Context
import com.ehviewer.core.model.GalleryInfo
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.smb.SmbArchiveByteSource
import com.hippo.ehviewer.smb.SmbCache
import com.hippo.ehviewer.smb.SmbGateway
import com.hippo.ehviewer.smb.SmbPasswordStore
import com.hippo.ehviewer.smb.SmbRepository
import com.hippo.ehviewer.ui.player.InternalVideoSource
import com.hippo.ehviewer.ui.player.isHiddenForFrameGrab
import com.hippo.ehviewer.util.LocalNetworkPermission
import com.hippo.ehviewer.webdav.WebDavArchiveByteSource
import com.hippo.ehviewer.webdav.WebDavCache
import com.hippo.ehviewer.webdav.WebDavClient
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

private val historySlots = Semaphore(2)
private val attempted = HashSet<String>()

internal class NetworkHistoryCover(
    private val id: Long,
    private val smb: Boolean,
    private val path: String,
    private val member: String? = null,
    private val video: Boolean = false,
    private val archive: String? = null,
) {
    suspend fun resolve(context: Context, info: GalleryInfo, key: String): String? {
        HistoryThumbKey.resolveReadablePath(key)?.let { return it }
        val owned = if (smb) historyOwnedBySmbSource(info, id) else historyOwnedByWebDavSource(info, id)
        if (!owned || !LocalNetworkPermission.isGranted()) return null
        val allowed = when {
            video -> Settings.downloadNetworkVideoThumbs.value
            archive != null -> Settings.downloadNetworkArchiveThumbs.value
            else -> isThumbnailImageFileName(member ?: path) && Settings.downloadRemoteThumbs.value
        }
        if (!allowed) return null
        val file = if (smb) InternalVideoSource.Smb(id, path) else InternalVideoSource.WebDav(id, path)
        if (file.isHiddenForFrameGrab() || EhDB.isHistoryHidden(info.gid)) return null
        try {
            withTimeoutOrNull(10_000) {
                historySlots.withPermit {
                    if (!Settings.fetchNetworkHistoryCovers.value || !Settings.saveHistory.value) return@withPermit
                    if (!synchronized(attempted) { attempted.size < 1024 && attempted.add(key) }) return@withPermit
                    fetch(context)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // An offline source should leave the history placeholder in place.
        }
        return HistoryThumbKey.resolveReadablePath(key)
    }

    private suspend fun fetch(context: Context) {
        val lan = if (smb) SmbRepository.load(id) ?: return else null
        val dav = if (!smb) WebDavRepository.load(id)?.takeUnless { it.isCatalog } ?: return else null
        if (video) {
            VideoThumbnail.getOrCreate(context, if (smb) VideoThumbnailSource.Smb(id, path) else VideoThumbnailSource.WebDav(id, path))
            return
        }
        val password = if (smb) SmbPasswordStore.get(id) else WebDavPasswordStore.get(id)
        val solid = isSolidArchiveFileName(path)
        fun open(): ArchiveByteSource = if (lan != null) {
            SmbArchiveByteSource(lan, password, path, preferSequential = solid, pipeline = false, yieldable = true)
        } else {
            WebDavArchiveByteSource(requireNotNull(dav), password, path, preferSequential = solid, pipeline = false)
        }
        when {
            archive != null && solid -> ArchiveCoverCache.ensureSolidStreamCover(archive) { open() }
            archive != null -> ArchiveCoverCache.ensureStreamCover(archive) { open() }
            member != null -> {
                val zip = if (smb) "smb:$id:$path" else "webdav:$id:$path"
                val remote = ZipMemberCover.thumbRemote(path, member)
                val dest = if (smb) SmbCache.thumbCachePath(id, remote) else WebDavCache.thumbCachePath(id, remote)
                ZipMemberCover.ensureBrowseThumb(zip, member, dest.toFile(), cacheOriginal = false) { open() }
            }
            lan != null -> SmbCache.ensureBrowseThumb(id, path) { SmbGateway.downloadFile(lan, password, path, it, yieldable = true) }
            dav != null -> WebDavCache.ensureBrowseThumb(id, path) { WebDavClient.downloadFile(dav, password, path, it) }
        }
    }
}
