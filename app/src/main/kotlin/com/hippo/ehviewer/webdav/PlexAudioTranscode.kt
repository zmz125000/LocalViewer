package com.hippo.ehviewer.webdav

import com.hippo.ehviewer.library.ServerLocation
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.w3c.dom.Element

internal class PlexAudioTranscode private constructor(
    private val route: PlexRoutes.Route,
    private val session: String,
    val url: HttpUrl,
    private val profile: String,
) {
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
        suspend fun prepare(route: PlexRoutes.Route, remotePath: String): PlexAudioTranscode? {
            val location = ServerLocation.parse(remotePath)?.takeIf { it.service == "p" } ?: return null
            val metadataPath = "library/metadata/${location.id}"
            val metadata = serverRequest(
                Request.Builder().url(route.url.plexPath(metadataPath))
                    .plexHeaders(route).header("Accept", "application/xml").build(),
                client = plexDecisionClient,
            )
            val selection = plexTranscodePart(catalogXml(metadata), location) ?: return null
            suspend fun requestStream(copyAudio: Set<String>): PlexAudioTranscode? {
                val remux = copyAudio.isNotEmpty()
                val profile = if (remux) hlsProfile(copyAudio.joinToString(",")) else hlsProfile("aac")
                val session = UUID.randomUUID().toString()
                fun endpoint(action: String) = route.url.plexPath("video/:/transcode/universal/$action").newBuilder()
                    .addQueryParameter("path", "/$metadataPath")
                    .addQueryParameter("mediaIndex", selection.mediaIndex.toString())
                    .addQueryParameter("partIndex", selection.partIndex.toString())
                    .addQueryParameter("protocol", "hls")
                    .addQueryParameter("directPlay", "0")
                    .addQueryParameter("directStream", "1")
                    .addQueryParameter("directStreamAudio", if (remux) "1" else "0")
                    .addQueryParameter("skipSubtitles", "1")
                    .addQueryParameter("subtitles", "none")
                    .addQueryParameter("subtitleStreamID", "0")
                    .addQueryParameter("session", session)
                    .addQueryParameter("transcodeSessionId", session)
                    .build()
                val decision = Request.Builder().url(endpoint("decision"))
                    .plexHeaders(route, session, profile).header("Accept", "application/xml").build()
                val result = catalogXml(serverRequest(decision, client = plexDecisionClient))
                if (!plexAcceptsStreamDecision(result, location.id, selection.id, copyAudio)) return null
                return PlexAudioTranscode(route, session, endpoint("start.m3u8"), profile)
            }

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
    OkHttpClient.Builder()
        .dns(PlexDns)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
}

internal val plexDecisionClient by lazy { streamClient.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }

internal fun HttpUrl.plexPath(path: String): HttpUrl = newBuilder().addPathSegments(path).build()

private fun hlsProfile(audioCodecs: String) =
    "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mp4&videoCodec=h264,hevc&audioCodec=$audioCodecs&replace=true)"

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

internal fun plexAcceptsStreamDecision(root: Element, ratingKey: String, partId: Long, copyAudio: Set<String> = emptySet()): Boolean {
    val video = root.children("Video").singleOrNull { it.getAttribute("ratingKey") == ratingKey } ?: return false
    val part = video.children("Media").flatMap { it.children("Part") }
        .singleOrNull { it.getAttribute("id").toLongOrNull() == partId } ?: return false
    if (part.getAttribute("protocol") != "hls") return false
    val streams = part.children("Stream").toList()
    val videoStreams = streams.filter { it.getAttribute("streamType") == "1" }
    if (videoStreams.isEmpty() || videoStreams.any { it.getAttribute("decision") != "copy" }) return false
    val audio = streams.filter { it.getAttribute("streamType") == "2" && it.getAttribute("decision") !in setOf("ignore", "none") }
    return audio.isNotEmpty() && audio.all {
        val decision = it.getAttribute("decision")
        val codec = it.getAttribute("codec")
        if (copyAudio.isEmpty()) decision == "transcode" && codec == "aac" else decision == "copy" && codec in copyAudio
    }
}
