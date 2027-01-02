package com.hippo.ehviewer.ui.player

import com.ehviewer.core.database.model.ProgressInfo
import com.ehviewer.core.model.BaseGalleryInfo
import com.ehviewer.core.util.withIOContext
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.library.BrowseEntryRemote
import com.hippo.ehviewer.library.BrowseFolderId
import com.hippo.ehviewer.library.BrowseHiddenFilesPersist
import com.hippo.ehviewer.library.BrowseManualHidePersist
import com.hippo.ehviewer.library.HistoryHidePersist
import com.hippo.ehviewer.library.HistoryThumbKey
import com.hippo.ehviewer.library.LocalHistory
import com.hippo.ehviewer.library.PlexKind
import com.hippo.ehviewer.library.WEBDAV_FILE_TOKEN
import com.hippo.ehviewer.library.naturalCompare
import com.hippo.ehviewer.library.serverHistoryKey
import com.hippo.ehviewer.library.serverLabel
import com.hippo.ehviewer.webdav.WebDavGateway
import com.hippo.ehviewer.webdav.WebDavPasswordStore
import com.hippo.ehviewer.webdav.WebDavRepository
import com.hippo.ehviewer.webdav.isMediaServer
import com.hippo.ehviewer.webdav.remoteCatalog

internal const val PLEX_SEASON_TAG = "video:plex-season"

internal class PlexSeason(
    val folder: InternalVideoSource.WebDav,
    val episodes: List<InternalVideoSource.WebDav>,
    val current: InternalVideoSource.WebDav,
    val labels: List<String>,
    val title: String,
)

internal fun InternalVideoSource.WebDav.seasonHistoryTitle(seasonName: String = displayName): String {
    val show = remotePath.substringBeforeLast('/', "").substringAfterLast('/').serverLabel()
    return listOf(show, seasonName).filter(String::isNotBlank).joinToString(" · ")
}

internal suspend fun markSeasonPlaying(
    folder: InternalVideoSource.WebDav,
    episode: InternalVideoSource.WebDav,
    bundleTitle: String?,
) {
    val title = bundleTitle ?: folder.seasonHistoryTitle()
    val folderId = BrowseFolderId.webDav(folder.sourceId, folder.remotePath)
    val info = LocalHistory.webDavFileInfo(episode.sourceId, episode.remotePath, episode.displayName, null, isVideo = true)
    if (LocalHistory.isHistoryWriteAllowed(info) && !HistoryHidePersist.blocksWrite(info) &&
        !BrowseManualHidePersist.isDirectlyHidden(folderId, episode.remotePath.substringAfterLast('/'))
    ) {
        // Direct opens already record the episode when the stream is prepared.
        if (bundleTitle != null) {
            LocalHistory.recordWebDavFile(
                episode.sourceId,
                episode.remotePath,
                episode.displayName,
                HistoryThumbKey.plexPoster(episode.sourceId, episode.remotePath),
                confirmedVideo = true,
            )
        }
        val poster = HistoryThumbKey.plexPoster(folder.sourceId, folder.remotePath)
        LocalHistory.recordWebDavFile(folder.sourceId, folder.remotePath, title, poster, confirmedVideo = true, plexSeason = true)
    }
    val gid = folder.progressGid()
    LocalHistory.ensureGalleryForProgress(
        BaseGalleryInfo(gid = gid, token = WEBDAV_FILE_TOKEN, title = title, uploader = "${folder.sourceId}\u0000${folder.remotePath}"),
    )
    // Keep a single pointer. Episode positions stay under their own file identities.
    val saved = EhDB.getVideoProgress(gid)
    val pointer = ProgressInfo(gid, 0).mergeTitle(episode.remotePath, null)
    EhDB.putVideoProgress(ProgressInfo(gid, 0, saved?.audioTrack, saved?.subtitleTrack, pointer.discTitles))
}

internal suspend fun InternalVideoSource.WebDav.plexSeason(): PlexSeason = withIOContext {
    val source = com.hippo.ehviewer.webdav.MediaAccess.grant(requireNotNull(WebDavRepository.load(sourceId)))
    require(source.isMediaServer)
    val password = WebDavPasswordStore.get(sourceId)
    val season = remoteCatalog.item(source, password, remotePath)
    require(season.plexKind == PlexKind.Season)
    val folder = BrowseFolderId.webDav(sourceId, remotePath)
    val showHidden = BrowseHiddenFilesPersist.effective(folder)
    val hidden = Settings.browseManualHiddenItems.value
    val entries = WebDavGateway.listDirectory(source, password, remotePath)
        .filterIsInstance<BrowseEntryRemote.VideoFile>()
        .filter {
            it.plexKind == PlexKind.Episode &&
                (showHidden || !BrowseManualHidePersist.isHiddenUnderFolder(folder, it.fileName, hidden))
        }
        .sortedWith { a, b -> naturalCompare(a.name, b.name) }
    require(entries.isNotEmpty())
    val episodes = entries.map { copy(remotePath = WebDavGateway.joinRelative(remotePath, it.fileName)) }
    val folderGid = progressGid()
    val recent = EhDB.lastOpened(episodes.map { it.progressGid() } + folderGid)
    val lastEpisode = EhDB.getVideoProgress(folderGid)?.lastDiscTitle()
    val current = episodes.firstOrNull { it.progressGid() == recent }
        ?: episodes.firstOrNull { lastEpisode != null && serverHistoryKey(it.remotePath) == serverHistoryKey(lastEpisode) }
        ?: episodes.first()
    val title = seasonHistoryTitle(season.name)
    PlexSeason(this@plexSeason, episodes, current, entries.map { it.caption?.title ?: it.name }, title)
}
