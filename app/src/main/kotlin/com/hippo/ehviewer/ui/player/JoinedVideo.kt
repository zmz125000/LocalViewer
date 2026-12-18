package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.MediaSource
import com.hippo.ehviewer.provider.StreamDocumentProvider
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import java.io.IOException

internal fun Uri.discTitle(): DiscTitle? {
    val entry = StreamDocumentProvider.tokenOf(this)?.let { StreamDocumentRegistry.get(it) }
    return (entry?.openSource as? DiscOpener)?.title
}

// Each demuxer sees just its own byte range and a fresh timestamp origin.
// The public MediaItem, duration, seek position and progress row cover the whole title.
@UnstableApi
internal fun MediaItem.joinedSource(sources: DataSource.Factory, factory: (DataSource.Factory) -> MediaSource.Factory): MediaSource? {
    val uri = localConfiguration?.uri ?: return null
    if (uri.scheme != StreamDocDataSource.URI_SCHEME) return null
    val spans = uri.discTitle()?.spans ?: return null
    if (spans.isEmpty() || spans.singleOrNull()?.let { it.clipStartMs == null } == true) return null
    val joined = ConcatenatingMediaSource2.Builder().setMediaItem(this)
    for ((index, span) in spans.withIndex()) {
        val range = ResolvingDataSource.Factory(sources) { spec ->
            val available = span.length - spec.position
            if (available <= 0) throw IOException("Seek outside video segment")
            val length = if (spec.length == C.LENGTH_UNSET.toLong()) available else minOf(available, spec.length)
            spec.buildUpon().setPosition(span.offset + spec.position).setLength(length).build()
        }
        val child = buildUpon().setUri(uri.buildUpon().appendQueryParameter("span", index.toString()).build())
        span.clipStartMs?.let { start ->
            child.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(start)
                    .setEndPositionMs(start + span.durationMs)
                    .build(),
            )
        }
        joined.add(factory(range).createMediaSource(child.build()), span.durationMs)
    }
    return joined.build()
}
