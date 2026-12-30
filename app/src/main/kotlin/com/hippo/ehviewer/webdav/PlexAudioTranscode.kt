package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.ServerLocation
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.w3c.dom.Element

internal enum class PlexQuality(val label: String, val kbps: Int, val resolution: String) {
    Original("Original", 0, ""),
    FullHDHigh("1080p · 20 Mbps", 20000, "1920x1080"),
    FullHD("1080p · 12 Mbps", 12000, "1920x1080"),
    FullHDLow("1080p · 8 Mbps", 8000, "1920x1080"),
    HDHigh("720p · 6 Mbps", 6000, "1280x720"),
    HD("720p · 4 Mbps", 4000, "1280x720"),
    HDLow("720p · 3 Mbps", 3000, "1280x720"),
    SD("480p · 2 Mbps", 2000, "854x480"),
    Low("360p · 720 Kbps", 720, "640x360"),
}

internal class PlexAudioTranscode private constructor(
    private val route: PlexRoutes.Route,
    private val session: String,
    val url: HttpUrl,
    private val profile: String,
    val original: RemoteCatalog.PlaybackMetadata,
    val quality: PlexQuality,
    val audioTracks: List<StreamTrack>,
    val subtitleTracks: List<StreamTrack>,
    val selectedAudioId: Long?,
    val selectedSubtitleId: Long?,
) {
    data class StreamTrack(
        val id: Long,
        val label: String,
        val selected: Boolean,
        val external: Boolean = false,
        val text: Boolean = true,
    )

    val local get() = route.local
    val calls: Call.Factory = streamClient.newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            if (!plexTranscodeRequestAllowed(route.url, request.url)) throw IOException("Unexpected Plex stream URL")
            chain.proceed(request.newBuilder().plexHeaders(route, session, profile).build())
        }.build()

    fun stop() {
        val target = route.url.plexPath("video/:/transcode/universal/stop").newBuilder()
            .addQueryParameter("session", session)
            .addQueryParameter("transcodeSessionId", session)
            .build()
        val request = Request.Builder().url(target).plexHeaders(route, session, profile).build()
        plexDecisionClient.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    companion object {
        suspend fun prepare(
            route: PlexRoutes.Route,
            remotePath: String,
            quality: PlexQuality = PlexQuality.Original,
            audioStreamId: Long? = null,
            subtitleStreamId: Long? = null,
        ): PlexAudioTranscode? {
            val location = ServerLocation.parse(remotePath)?.takeIf { it.service == "p" } ?: return null
            val metadataPath = "library/metadata/${location.id}"
            val metadata = serverRequest(
                Request.Builder().url(route.url.plexPath(metadataPath))
                    .plexHeaders(route).header("Accept", "application/xml").build(),
                client = plexDecisionClient,
            )
            val root = catalogXml(metadata)
            val selection = plexTranscodePart(root, location) ?: return null
            val video = root.children("Video").single { it.getAttribute("ratingKey") == location.id }
            val media = video.children("Media").elementAt(selection.mediaIndex)
            val part = media.children("Part").elementAt(selection.partIndex)
            val isEpisode = video.getAttribute("type") == "episode"
            val original = RemoteCatalog.PlaybackMetadata(
                video.plexMetadata(media, part),
                video.getAttribute("index").toIntOrNull().takeIf { isEpisode },
                part.getAttribute("size").toLongOrNull() ?: 0L,
                video.getAttribute("parentIndex").toIntOrNull().takeIf { isEpisode },
            )
            val (audioTracks, subtitleTracks) = plexStreamTracks(part)
            val requestedSubtitle = subtitleStreamId?.takeIf { id -> id > 0L && subtitleTracks.any { it.id == id && it.text } }
            val hasSelectedSubtitle = part.children("Stream").any { it.getAttribute("streamType") == "3" && it.getAttribute("selected") == "1" }
            val requestedAudio = audioStreamId?.takeIf { id -> audioTracks.any { it.id == id } }
            // Plex universal transcode uses the part's persisted stream selection and can burn
            // a selected subtitle into transcoded video unless deselected on the part first.
            if (requestedAudio != null || requestedSubtitle != null || hasSelectedSubtitle) {
                val partUrl = route.url.plexPath("library/parts/${selection.id}").newBuilder()
                    .apply {
                        if (requestedAudio != null) addQueryParameter("audioStreamID", requestedAudio.toString())
                        addQueryParameter("subtitleStreamID", (requestedSubtitle ?: 0L).toString())
                    }
                    .build()
                val update = Request.Builder().url(partUrl).put(ByteArray(0).toRequestBody(null)).plexHeaders(route).build()
                serverRequest(update, client = plexDecisionClient)
            }
            val activeAudioId = requestedAudio ?: audioTracks.firstOrNull { it.selected }?.id ?: audioTracks.firstOrNull()?.id
            val convert = quality != PlexQuality.Original
            suspend fun requestStream(copyAudio: Set<String>): PlexAudioTranscode? {
                val remux = copyAudio.isNotEmpty()
                val profile = if (convert) plexVideoProfile(part) else hlsProfile(if (remux) copyAudio.joinToString(",") else "aac")
                val session = UUID.randomUUID().toString()
                fun endpoint(action: String) = route.url.plexPath("video/:/transcode/universal/$action").newBuilder()
                    .addQueryParameter("path", "/$metadataPath")
                    .addQueryParameter("mediaIndex", selection.mediaIndex.toString())
                    .addQueryParameter("partIndex", selection.partIndex.toString())
                    .addQueryParameter("protocol", "hls")
                    .addQueryParameter("directPlay", "0")
                    .addQueryParameter("directStream", if (convert) "0" else "1")
                    .apply {
                        if (convert) {
                            addQueryParameter("maxVideoBitrate", quality.kbps.toString())
                            addQueryParameter("videoResolution", quality.resolution)
                            addQueryParameter("videoQuality", "100")
                        }
                        if (requestedSubtitle != null) {
                            addQueryParameter("subtitles", "sidecar")
                            addQueryParameter("subtitleStreamID", requestedSubtitle.toString())
                        } else {
                            addQueryParameter("skipSubtitles", "1")
                            addQueryParameter("subtitles", "none")
                            addQueryParameter("subtitleStreamID", "0")
                        }
                    }
                    .addQueryParameter("directStreamAudio", if (remux) "1" else "0")
                    .addQueryParameter("session", session)
                    .addQueryParameter("transcodeSessionId", session)
                    .build()
                val decision = Request.Builder().url(endpoint("decision"))
                    .plexHeaders(route, session, profile).header("Accept", "application/xml").build()
                val result = catalogXml(serverRequest(decision, client = plexDecisionClient))
                if (!plexAcceptsStreamDecision(result, location.id, selection.id, copyAudio, convert)) return null
                return PlexAudioTranscode(
                    route,
                    session,
                    endpoint("start.m3u8"),
                    profile,
                    original,
                    quality,
                    audioTracks,
                    subtitleTracks,
                    activeAudioId,
                    requestedSubtitle,
                )
            }

            if (convert) return requestStream(emptySet())
            val copyAudio = plexHlsCopyAudioCodecs(::plexPlaybackSupports)
            if (copyAudio.isNotEmpty()) {
                val remux = try {
                    requestStream(copyAudio)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IOException) {
                    null
                }
                if (remux != null) return remux
            }
            return requestStream(emptySet())
        }
    }
}

private val streamClient by lazy {
    WebDavClient.plexHomeClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

internal val plexDecisionClient by lazy { streamClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }

internal fun HttpUrl.plexPath(path: String): HttpUrl = newBuilder().addPathSegments(path).build()

internal fun plexVideoProfile(part: Element): String {
    val video = part.children("Stream").firstOrNull { it.getAttribute("streamType") == "1" }
    val transfer = video?.getAttribute("colorTrc").orEmpty().lowercase()
    val hdr = transfer in setOf("smpte2084", "arib-std-b67", "pq", "hlg") ||
        video?.getAttribute("DOVIPresent") == "1" || video?.getAttribute("displayTitle").orEmpty().contains("HDR", ignoreCase = true)
    val target = hlsProfile("aac", "hevc,h264")
    if (!hdr) return target
    val scope = "scope=videoTranscodeTarget&scopeName=hevc&scopeType=videoCodec&context=streaming&protocol=hls"
    return target +
        "+add-limitation($scope&type=match&name=video.bitDepth&list=10&isRequired=false)" +
        "+add-limitation($scope&type=match&name=video.colorTrc&list=smpte2084|arib-std-b67&isRequired=false)"
}

private fun hlsProfile(audioCodecs: String, videoCodecs: String = "h264,hevc") = "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mp4&videoCodec=$videoCodecs&audioCodec=$audioCodecs&replace=true)"

internal fun Request.Builder.plexHeaders(route: PlexRoutes.Route, session: String? = null, profile: String = hlsProfile("aac")) = apply {
    header("X-Plex-Token", route.token)
    header("X-Plex-Client-Identifier", route.clientId)
    plexClientHeaders.forEach { (name, value) -> header(name, value) }
    if (session != null) {
        header("X-Plex-Session-Identifier", session)
        header("X-Plex-Client-Profile-Extra", profile)
    }
}

internal fun plexTranscodeRequestAllowed(origin: HttpUrl, url: HttpUrl) = origin.isHttps && url.isHttps && url.host == origin.host && url.port == origin.port &&
    url.username.isEmpty() && url.password.isEmpty() &&
    url.encodedPath.startsWith(origin.encodedPath.trimEnd('/') + "/video/:/transcode/universal/")

internal data class PlexTranscodePart(val mediaIndex: Int, val partIndex: Int, val id: Long)

internal fun plexTranscodePart(root: Element, location: ServerLocation): PlexTranscodePart? {
    val video = root.children("Video").singleOrNull { it.getAttribute("ratingKey") == location.id } ?: return null
    for ((mediaIndex, media) in video.children("Media").withIndex()) {
        val parts = media.children("Part").toList()
        for ((partIndex, part) in parts.withIndex()) {
            val id = part.getAttribute("id").toLongOrNull()?.takeIf { it > 0 } ?: continue
            if (location.partId == id || location.partId == null && partIndex == location.part && part.getAttribute("key").isNotBlank()) {
                return PlexTranscodePart(mediaIndex, partIndex, id)
            }
        }
        if (location.partId == null && parts.any { it.getAttribute("key").isNotBlank() }) return null
    }
    return null
}

internal fun plexStreamTracks(part: Element): Pair<List<PlexAudioTranscode.StreamTrack>, List<PlexAudioTranscode.StreamTrack>> {
    val audio = mutableListOf<PlexAudioTranscode.StreamTrack>()
    val subtitles = mutableListOf<PlexAudioTranscode.StreamTrack>()
    for (stream in part.children("Stream")) {
        val type = stream.getAttribute("streamType")
        if (type != "2" && type != "3") continue
        val id = stream.getAttribute("id").toLongOrNull()?.takeIf { it > 0 } ?: continue
        val codec = stream.getAttribute("codec").lowercase()
        val label = stream.getAttribute("extendedDisplayTitle")
            .ifBlank { stream.getAttribute("displayTitle") }
            .ifBlank {
                listOf(
                    stream.getAttribute("title"),
                    stream.getAttribute("language"),
                    codec.uppercase(),
                ).filter(String::isNotBlank).joinToString(" · ")
            }
            .ifBlank { if (type == "2") "Audio" else "Subtitle" }
        val selected = stream.getAttribute("selected") == "1"
        if (type == "2") {
            audio += PlexAudioTranscode.StreamTrack(id, label, selected)
        } else {
            val external = stream.getAttribute("key").isNotBlank()
            val text = codec in setOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "ttml", "tx3g", "mov_text")
            if (text) {
                subtitles += PlexAudioTranscode.StreamTrack(id, label, selected, external = external, text = true)
            }
        }
    }
    return audio to subtitles
}

internal fun plexAcceptsStreamDecision(root: Element, ratingKey: String, partId: Long, copyAudio: Set<String> = emptySet(), convert: Boolean = false): Boolean {
    val video = root.children("Video").singleOrNull { it.getAttribute("ratingKey") == ratingKey } ?: return false
    val part = video.children("Media").flatMap { it.children("Part") }
        .singleOrNull { it.getAttribute("id").toLongOrNull() == partId } ?: return false
    if (part.getAttribute("protocol") != "hls") return false
    val streams = part.children("Stream").toList()
    if (streams.any { it.getAttribute("streamType") == "3" && it.getAttribute("decision") == "burn" }) return false
    val videoStreams = streams.filter { it.getAttribute("streamType") == "1" }
    val expected = if (convert) "transcode" else "copy"
    if (videoStreams.isEmpty() || videoStreams.any { it.getAttribute("decision") != expected }) return false
    if (convert && videoStreams.any { it.getAttribute("codec") !in setOf("hevc", "h264") }) return false
    val audio = streams.filter { it.getAttribute("streamType") == "2" && it.getAttribute("decision") !in setOf("ignore", "none") }
    return (audio.isNotEmpty() || convert) && audio.all {
        val decision = it.getAttribute("decision")
        val codec = it.getAttribute("codec")
        if (copyAudio.isEmpty()) decision == "transcode" && codec == "aac" else decision == "copy" && codec in copyAudio
    }
}
