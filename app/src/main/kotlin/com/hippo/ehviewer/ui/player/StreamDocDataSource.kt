package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.hippo.ehviewer.library.ArchiveByteSource
import com.hippo.ehviewer.library.VideoBackendHolder
import com.hippo.ehviewer.library.VideoDirectLinkByteSource
import com.hippo.ehviewer.provider.StreamDocumentRegistry
import com.hippo.ehviewer.provider.httpRangeIsPlaybackSeek
import com.hippo.ehviewer.smb.SmbGateway
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal fun VideoDirectLinkByteSource.beginNetworkRead(openEndedMkv: Boolean, streaming: Boolean, previous: Long, position: Long) {
    if (openEndedMkv || (streaming && httpRangeIsPlaybackSeek(previous, position))) {
        noteSeek(System.currentTimeMillis() + VideoDirectLinkByteSource.SEEK_STARTUP_MS)
    }
}

/**
 * Media3 [DataSource] that reads network stream-doc tokens **directly** via
 * [VideoDirectLinkByteSource] (RAM sliding window, one sticky lane).
 *
 * Seek reuses the token backend. A long open away from the playhead arms the same
 * 256 KiB startup window as external HTTP; short header reads do not.
 * [close] detaches only — SMB stays up for the next open. A new token
 * [SmbGateway.beginVideoPlay]s (evicts previous). 60s with no read drops the lane.
 *
 * Skips AppFuse [android.os.storage.StorageManager.openProxyFileDescriptor] — that path
 * is for external players only. In-app ExoPlayer should not go through FUSE: small
 * proxy reads + FuseAppLoop timeouts break SMB/WebDAV seeking and buffering.
 */
@UnstableApi
class StreamDocDataSource(
    private val fixedToken: String? = null,
    private val sidecars: Map<String, () -> ArchiveByteSource> = emptyMap(),
    private val openIndependentSource: (() -> ArchiveByteSource)? = null,
) : BaseDataSource(true) { // isNetwork
    private var source: ArchiveByteSource? = null
    private var uri: Uri? = null
    private var readPosition = 0L
    private var bytesRemaining = 0L
    private var opened = false
    private var retainedToken: String? = null
    private var independent = false

    /** Latest long open. Short probes must not move this or arm the seek window. */
    private val playhead = AtomicLong(Long.MIN_VALUE)
    private var playheadToken: String? = null

    private fun networkSource(token: String): ArchiveByteSource {
        val entry = StreamDocumentRegistry.get(token)
            ?: throw IOException("stream token expired or unknown")
        val openLane = entry.openSource
            ?: throw IOException("stream token is not a network source")
        CurrentNetworkVideoPlay.ensureRegistered()
        return CurrentNetworkVideoPlay.acquire(token) {
            VideoDirectLinkByteSource.open(openLane = openLane, knownSize = entry.sizeBytes)
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        if (opened || retainedToken != null) close()
        val token = fixedToken ?: tokenFrom(dataSpec.uri)
        val open = openIndependentSource ?: sidecars[token]
        independent = open != null
        val video = try {
            open?.invoke() ?: networkSource(token)
        } catch (e: Throwable) {
            throw IOException("open network video failed: ${e.message}", e)
        }
        source = video
        uri = dataSpec.uri
        val size = video.size.coerceAtLeast(0L)
        if (size < 1L) {
            if (independent) video.close() else CurrentNetworkVideoPlay.evictIfToken(token)
            source = null
            throw IOException("empty network video")
        }
        if (!independent) StreamDocumentRegistry.get(token)?.videoSizeBytes = size
        if (dataSpec.position < 0L || dataSpec.position > size) {
            if (independent) video.close()
            source = null
            throw IOException("position ${dataSpec.position} out of range (size=$size)")
        }
        readPosition = dataSpec.position
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length.coerceAtMost(size - dataSpec.position)
        } else {
            size - dataSpec.position
        }
        if (playheadToken != token) {
            playhead.set(Long.MIN_VALUE)
            playheadToken = token
        }
        // Same rule as external HTTP: only a long / open-ended read is playback.
        // A short DataSpec is a header or moov probe.
        val streaming = bytesRemaining > VideoDirectLinkByteSource.VIDEO_BLOCK
        if (video is VideoDirectLinkByteSource) {
            // Matroska may jump from the header past attachments, then to a short
            // cues table near EOF. Buffer each open-ended leg before warm() starts
            // the normal multi-range prefetch. Keep explicit short probes exact.
            val mkv = dataSpec.length == C.LENGTH_UNSET.toLong() &&
                StreamDocumentRegistry.get(token)?.displayName?.endsWith(".mkv", true) == true
            val previous = if (streaming || mkv) playhead.getAndSet(readPosition) else Long.MIN_VALUE
            video.beginNetworkRead(mkv, streaming, previous, readPosition)
        }
        if (!independent) CurrentNetworkVideoPlay.touch()
        if (video is VideoDirectLinkByteSource && !video.isBuffered(readPosition)) {
            runCatching {
                video.warm(
                    offset = readPosition,
                    length = VideoDirectLinkByteSource.VIDEO_BLOCK,
                )
            }.onFailure { if (playbackServerError(it) != null) throw it }
        }
        // Direct Media3 playback must count as an open network stream too. Otherwise the
        // limited keep-alive policy can prune this live token after 20 minutes.
        if (!independent) {
            StreamDocumentRegistry.retain(token)
            retainedToken = token
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        var src = source ?: return C.RESULT_END_OF_INPUT
        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        val n = try {
            // Media3 can resume a buffered stream without another DataSource.open.
            retainedToken?.let { token ->
                CurrentNetworkVideoPlay.touch()
                if (CurrentNetworkVideoPlay.cachedSource(token) !== src) {
                    src = networkSource(token)
                    source = src
                }
            }
            src.readAt(readPosition, buffer, offset, toRead)
        } catch (e: Throwable) {
            throw IOException("readAt failed at $readPosition: ${e.message}", e)
        }
        return when {
            n < 0 -> throw IOException("readAt error at offset=$readPosition")
            n == 0 -> C.RESULT_END_OF_INPUT
            else -> {
                readPosition += n
                bytesRemaining -= n
                bytesTransferred(n)
                n
            }
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        try {
            if (opened) {
                opened = false
                transferEnded()
            }
        } finally {
            val token = retainedToken
            retainedToken = null
            val previousSource = source
            // Playback detaches from its shared backend. Frame capture owns its source.
            source = null
            uri = null
            readPosition = 0L
            bytesRemaining = 0L
            if (independent) previousSource?.close()
            token?.let { StreamDocumentRegistry.release(it) }
        }
    }

    class Factory(
        private val fixedToken: String? = null,
        private val sidecars: Map<String, () -> ArchiveByteSource> = emptyMap(),
        private val openIndependentSource: (() -> ArchiveByteSource)? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = StreamDocDataSource(fixedToken, sidecars, openIndependentSource)
    }

    companion object {
        /** Synthetic scheme for MediaItem when not using content:// FUSE. */
        const val URI_SCHEME = "localviewer-stream"
        private const val URI_AUTHORITY = "streamdoc"

        fun uriFor(token: String): Uri = Uri.Builder()
            .scheme(URI_SCHEME)
            .authority(URI_AUTHORITY)
            .appendPath(token)
            .build()

        internal fun tokenFrom(uri: Uri): String {
            if (uri.scheme != URI_SCHEME || uri.authority != URI_AUTHORITY) {
                throw IOException("invalid network stream URI: $uri")
            }
            return uri.pathSegments.singleOrNull()?.takeIf(String::isNotBlank)
                ?: throw IOException("network stream URI has no token")
        }
    }
}

/**
 * One in-app network play at a time. Seek reuses the backend. [SmbGateway.beginVideoPlay]
 * (new token) evicts immediately. 60s idle drops the lane.
 */
internal object CurrentNetworkVideoPlay {
    private val registered = AtomicBoolean(false)
    internal val holder = VideoBackendHolder(
        beginPlay = { reason -> SmbGateway.beginVideoPlay(reason) },
    )

    fun ensureRegistered() {
        if (registered.compareAndSet(false, true)) {
            SmbGateway.addVideoPlayListener { holder.evict("video-play") }
            StreamDocumentRegistry.onTokenRemoved = { holder.evictIfToken(it) }
        }
    }

    fun acquire(token: String, open: () -> ArchiveByteSource): ArchiveByteSource = holder.acquire(token, reason = "streamdoc:$token", open = open)

    fun cachedSource(token: String): VideoDirectLinkByteSource? = holder.currentSource(token) as? VideoDirectLinkByteSource

    fun touch() = holder.touch()

    fun evictIfToken(token: String) = holder.evictIfToken(token)
}
