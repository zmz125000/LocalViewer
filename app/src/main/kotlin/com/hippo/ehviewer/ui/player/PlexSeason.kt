package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenFilesPersist
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.webdav.POSTER
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isPlex
import com.hippo.ehviewer.webdav.remoteCatalog

internal const val PLEX_SEASON_TAG = "video:plex-season"

internal class PlexSeason(
    val folder: InternalVideoSource.WebDav,
    val episodes: List<InternalVideoSource.WebDav>,
    val current: InternalVideoSource.WebDav,
    val labels: List<String>,
    val title: String,
) {
    suspend fun markPlaying(episode: InternalVideoSource.WebDav) {
        val folderId = BrowseFolderId.webDav(folder.sourceId, folder.remotePath)
        if (!BrowseManualHidePersist.isDirectlyHidden(folderId, episode.displayName)) {
            val poster = HistoryThumbKey.webdav(folder.sourceId, "${folder.remotePath}/$POSTER")
            LocalHistory.recordWebDavFile(folder.sourceId, folder.remotePath, title, poster, confirmedVideo = true, plexSeason = true)
        }
        val gid = folder.progressGid()
        LocalHistory.ensureGalleryForProgress(
            BaseGalleryInfo(gid = gid, token = WEBDAV_FILE_TOKEN, title = title, uploader = "${folder.sourceId}\u0000${folder.remotePath}"),
        )
        // Keep a single pointer. Episode positions stay under their own file identities.
        EhDB.putVideoProgress(ProgressInfo(gid, 0).mergeTitle(episode.remotePath, null))
    }
}

internal suspend fun InternalVideoSource.WebDav.plexSeason(): PlexSeason = withIOContext {
    val source = requireNotNull(WebDavRepository.load(sourceId))
    require(source.isPlex)
    val password = WebDavPasswordStore.get(sourceId)
    val parent = remotePath.substringBeforeLast('/', "")
    val season = remoteCatalog.list(source, password, parent, false)
        .firstOrNull { it.name == displayName && it.plexKind == PlexKind.Season }
    requireNotNull(season)
    val folder = BrowseFolderId.webDav(sourceId, remotePath)
    val showHidden = BrowseHiddenFilesPersist.effective(folder)
    val hidden = Settings.browseManualHiddenItems.value
    val entries = remoteCatalog.list(source, password, remotePath, false)
        .filter {
            !it.folder && it.plexKind == PlexKind.Episode &&
                (showHidden || !BrowseManualHidePersist.isHiddenUnderFolder(folder, it.name, hidden))
        }
        .sortedWith { a, b -> naturalCompare(a.name, b.name) }
    require(entries.isNotEmpty())
    val episodes = entries.map { copy(remotePath = WebDavGateway.joinRelative(remotePath, it.name)) }
    val folderGid = progressGid()
    val recent = EhDB.lastOpened(episodes.map { it.progressGid() } + folderGid)
    val lastEpisode = EhDB.getVideoProgress(folderGid)?.lastDiscTitle()
    val current = episodes.firstOrNull { it.progressGid() == recent }
        ?: episodes.firstOrNull { it.remotePath == lastEpisode }
        ?: episodes.first()
    val title = parent.substringAfterLast('/').let { if (it.isBlank()) displayName else "$it · $displayName" }
    PlexSeason(this@plexSeason, episodes, current, entries.map { it.caption?.title ?: it.name }, title)
}
