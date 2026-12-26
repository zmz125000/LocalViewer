package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/** The HLS transport is scoped to this session; existing subtitle sources keep their normal transport. */
@UnstableApi
internal class PlexPlaybackDataSource(
    private val media: DataSource,
    private val subtitles: DataSource,
    private val subtitleUris: Set<Uri>,
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        media.addTransferListener(transferListener)
        subtitles.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = when {
            dataSpec.uri.scheme == "https" -> media
            dataSpec.uri in subtitleUris -> subtitles
            else -> throw IOException("Unexpected Plex playback URI")
        }
        active = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(active).read(buffer, offset, length)
    override fun getUri(): Uri? = active?.uri
    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        val source = active
        active = null
        source?.close()
    }
}
