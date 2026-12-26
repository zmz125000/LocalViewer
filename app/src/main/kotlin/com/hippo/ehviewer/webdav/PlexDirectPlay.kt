package com.hippo.ehviewer.webdav

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.hippo.ehviewer.library.ServerLocation
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import org.w3c.dom.Element

/** One decision per verified route for this playback source, shared by size and range reads. */
internal class PlexDirectPlay(private val location: ServerLocation) {
    data class Session(val id: String, val profile: String)

    private val lock = Mutex()
    private var lastRoute: PlexRoutes.Route? = null
    private var session: Session? = null

    suspend fun sessionFor(route: PlexRoutes.Route, partUrl: HttpUrl, timeoutMs: Long): Session? = lock.withLock {
        if (lastRoute === route) return@withLock session
        session = try {
            withTimeoutOrNull(timeoutMs.coerceAtMost(6_000L)) { negotiate(route, partUrl) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        lastRoute = route
        session
    }

    private suspend fun negotiate(route: PlexRoutes.Route, partUrl: HttpUrl): Session? {
        val metadataPath = "library/metadata/${location.id}"
        val metadata = Request.Builder().url(route.url.plexPath(metadataPath))
            .plexHeaders(route).header("Accept", "application/xml").build()
        val root = catalogXml(serverRequest(metadata, client = plexDecisionClient))
        val selection = plexTranscodePart(root, location) ?: return null
        if (!partUrl.encodedPath.startsWith("/library/parts/${selection.id}/")) return null
        val media = root.children("Video").single { it.getAttribute("ratingKey") == location.id }
            .children("Media").elementAt(selection.mediaIndex)
        val profile = plexDirectPlayProfile(media.getAttribute("container"), ::plexPlaybackSupports) ?: return null
        val clientCanDecide = plexCanDirectPlayCodecs(
            media.getAttribute("videoCodec"),
            media.getAttribute("audioCodec"),
            ::plexPlaybackSupports,
        )
        val endpoint = route.url.plexPath("video/:/transcode/universal/decision").newBuilder()
            .addQueryParameter("path", "/$metadataPath")
            .addQueryParameter("mediaIndex", selection.mediaIndex.toString())
            .addQueryParameter("partIndex", selection.partIndex.toString())
            .addQueryParameter("protocol", "http")
            .addQueryParameter("directPlay", "1")
            .addQueryParameter("directStream", "1")
            .addQueryParameter("directStreamAudio", "1")
            .addQueryParameter("mediaBufferSize", "20000")
            .apply {
                if (clientCanDecide) {
                    // Media3 selects embedded tracks from the original bytes.
                    addQueryParameter("hasMDE", "1")
                    addQueryParameter("subtitles", "none")
                    addQueryParameter("subtitleStreamID", "0")
                }
            }
            .build()
        val attempts = if (clientCanDecide) 2 else 1
        repeat(attempts) {
            val id = UUID.randomUUID().toString()
            val decision = endpoint.newBuilder().addQueryParameter("session", id).build()
            val request = Request.Builder().url(decision).plexHeaders(route, id, profile)
                .header("Accept", "application/xml").build()
            val result = catalogXml(serverRequest(request, client = plexDecisionClient))
            if (plexApprovesDirectPlay(result, location.id, selection.id)) return Session(id, profile)
            // Some Plex servers return an initial client-profile rejection before honoring hasMDE.
            if (result.getAttribute("directPlayDecisionCode") != "3000") return null
        }
        return null
    }
}

private val plexVideoDecoders = mapOf(
    "h264" to "video/avc",
    "hevc" to "video/hevc",
    "vp8" to "video/x-vnd.on2.vp8",
    "vp9" to "video/x-vnd.on2.vp9",
    "av1" to "video/av01",
    "mpeg2video" to "video/mpeg2",
)

private val plexAudioDecoders = mapOf(
    "aac" to "audio/mp4a-latm",
    "opus" to "audio/opus",
    "ac3" to "audio/ac3",
    "eac3" to "audio/eac3",
    "flac" to "audio/flac",
    "mp3" to "audio/mpeg",
    "vorbis" to "audio/vorbis",
    "truehd" to "audio/true-hd",
    "dca" to "audio/vnd.dts",
)

@androidx.annotation.OptIn(UnstableApi::class)
internal fun plexPlaybackSupports(mime: String): Boolean = runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false).isNotEmpty() }.getOrDefault(false) ||
    mime.startsWith("audio/") && FfmpegLibrary.supportsFormat(mime)

internal fun plexDirectPlayProfile(container: String, supported: (String) -> Boolean): String? {
    val containers = when (container.lowercase()) {
        "mkv", "matroska" -> "mkv,matroska"
        "mp4", "mov", "m4v" -> container.lowercase()
        "webm" -> "webm"
        else -> return null
    }
    val video = plexVideoDecoders.filterValues(supported).keys.joinToString(",").ifEmpty { return null }
    val audio = plexAudioDecoders.filterValues(supported).keys.joinToString(",").ifEmpty { return null }
    return "add-direct-play-profile(type=videoProfile&container=$containers&videoCodec=$video&audioCodec=$audio&subtitleCodec=ass,ssa,srt,subrip,webvtt)"
}

internal fun plexHlsCopyAudioCodecs(supported: (String) -> Boolean): Set<String> =
    plexAudioDecoders.filterValues(supported).keys - "vorbis"

internal fun plexCanDirectPlayCodecs(videoCodec: String, audioCodec: String, supported: (String) -> Boolean): Boolean = plexVideoDecoders[videoCodec.lowercase()]?.let(supported) == true &&
    plexAudioDecoders[audioCodec.lowercase()]?.let(supported) == true

internal fun plexApprovesDirectPlay(root: Element, ratingKey: String, partId: Long): Boolean {
    val code = root.getAttribute("directPlayDecisionCode")
    if (code.isNotEmpty() && code != "1000") return false
    val details = root.children("Video").toList()
    if (details.isEmpty()) return code == "1000"
    val video = details.singleOrNull { it.getAttribute("ratingKey") == ratingKey } ?: return false
    val part = video.children("Media").flatMap { it.children("Part") }
        .singleOrNull { it.getAttribute("id").toLongOrNull() == partId } ?: return false
    val decision = part.getAttribute("decision")
    return decision == "directplay" || code == "1000" && decision.isEmpty()
}
