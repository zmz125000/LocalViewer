package com.hippo.ehviewer.ui.player

import android.net.Uri
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.MpegAudioUtil
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleTranscodingExtractorOutput
import com.hippo.ehviewer.library.videothumb.AVI_HEADER_BYTES
import com.hippo.ehviewer.library.videothumb.TsIndex
import com.hippo.ehviewer.library.videothumb.deferAviIndex
import com.hippo.ehviewer.library.videothumb.isHigh10Avc
import java.io.IOException
import java.nio.ByteBuffer

internal fun hasLegacyVideoHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 12) return false
    val header = ByteBuffer.wrap(bytes)
    return when (val magic = header.int) {
        0x52494646 -> header.getInt(8) == 0x41564920 // RIFF AVI
        0x2e524d46, // .RMF
        0x3026b275, // ASF
        0x000001ba, // MPEG program stream
        0x4f676753, // Ogg
        -> true
        else -> magic ushr 8 == 0x464c56 // FLV
    }
}

// RealMedia timestamps the first packet of each deinterleaved Cook group.
// With zero packet duration the JNI fallback repeats that timestamp for the rest.
internal class CookPacketClock private constructor(private val rate: Int, private val samples: Int) {
    private var anchorUs = Long.MIN_VALUE
    private var frames = 0L

    fun reset() {
        frames = 0
    }

    fun timestamp(timeUs: Long): Long {
        if (frames == 0L || timeUs != anchorUs) {
            anchorUs = timeUs
            frames = 0
        }
        val offsetUs = frames * samples * 1_000_000L / rate
        frames++
        return anchorUs + offsetUs
    }

    companion object {
        fun create(rate: Int, channels: Int, extra: ByteArray): CookPacketClock? {
            // JNI adds 8 bytes before the Cook version and big-endian sample count.
            if (rate <= 0 || channels !in 1..2 || extra.size < 14) return null
            val total = ((extra[12].toInt() and 255) shl 8) or (extra[13].toInt() and 255)
            val samples = total / channels
            if (samples * channels != total || samples !in setOf(256, 512, 1024)) return null
            return CookPacketClock(rate, samples)
        }
    }
}

// DTS-HD MA can temporarily decode as its lower-channel core after a random
// seek. Start on a core + XLL access unit when available in the TS preroll.
// Never wait past the target, even if the disc mislabels a core-only track.
internal class DtsHdSeekSync {
    private var targetUs = Long.MIN_VALUE
    private var remaining = 0

    fun seek(timeUs: Long) {
        targetUs = timeUs
        remaining = if (timeUs > 0) 128 else 0
    }

    fun accept(timeUs: Long, packet: ByteArray): Boolean {
        if (remaining == 0) return true
        if (timeUs < targetUs && --remaining > 0) {
            val data = ByteBuffer.wrap(packet)
            if (packet.size < 8 || data.getInt(0) != 0x7ffe8001) return false
            if ((4..packet.size - 4).none { data.getInt(it) == 0x41a29547 }) return false
        }
        remaining = 0
        return true
    }
}

// AVI CBR chunks can start mid-frame, especially after a seek. FFmpeg's MP3
// parser may return the leftover bytes and the first complete frame together.
internal fun mp3FrameOffset(packet: ByteArray): Int {
    val data = ByteBuffer.wrap(packet)
    for (offset in 0..packet.size - 4) {
        val header = data.getInt(offset)
        if (header and 0xffe60000.toInt() != 0xffe20000.toInt()) continue
        val size = MpegAudioUtil.getFrameSize(header)
        if (size > 0 && (size == packet.size - offset || offset == 0 && size < packet.size)) return offset
    }
    return -1
}

internal fun hasMovieBox(bytes: ByteArray): Boolean = bytes.size >= 8 && when (String(bytes, 4, 4, Charsets.US_ASCII)) {
    "ftyp", "wide", "mdat", "moov", "free", "skip" -> true
    else -> false
}

// Media3 discards samples until the first sync frame. Some camera files omit
// sync flags. Only trust the baseline H.263 picture header, never PLUSPTYPE.
internal fun isH263Intra(data: ByteArray): Boolean {
    if (data.size < 5 || ByteBuffer.wrap(data).int and 0xfffffc03.toInt() != 0x8002) return false
    val type = data[4].toInt()
    return (type shr 2 and 7) in 1..5 && type and 2 == 0
}

private val movPath = listOf("moov", "trak", "mdia", "minf", "stbl", "stsd")
private val legacyMovTags = setOf(
    "h263", "H263", "s263",
    "mjpb", "mjpa", "jpeg", "dmb1", "AVDJ", "AVRn",
    "dvcp", "dvc ", "dvlp", "dvl ", "dvpp", "dv5p", "dv5n", "AVdv", "AVd1",
    "dvhq", "dvhp", "dvh1", "dvh2", "dvh3", "dvh4", "dvh5", "dvh6",
)

// Follow box sizes to skip mdat, including when the sample description is at EOF.
internal fun legacyMovVideo(length: Long, read: (Long, Int) -> ByteArray?): Boolean {
    var remaining = 128
    fun scan(start: Long, end: Long, depth: Int): Boolean? {
        var offset = start
        while (end - offset >= 8 && remaining-- > 0) {
            val bytes = read(offset, minOf(32L, end - offset).toInt()) ?: return false
            val header = ByteBuffer.wrap(bytes)
            val type = String(bytes, 4, 4, Charsets.US_ASCII)
            val size = header.int.toLong() and 0xffffffffL
            val prefix = if (size == 1L) 16 else 8
            if (bytes.size < prefix) return false
            val span = when (size) {
                0L -> end - offset
                1L -> header.getLong(8)
                else -> size
            }
            if (span < prefix || span > end - offset) return false
            if (type == movPath[depth]) {
                if (type == "stsd") {
                    if (span < prefix + 16 || header.getInt(prefix + 4) <= 0) return false
                    val tag = String(bytes, prefix + 12, 4, Charsets.US_ASCII)
                    // Stop on common video entries, but keep searching past audio tracks.
                    return when {
                        tag == "avc1" || tag == "avc3" || tag == "hvc1" || tag == "hev1" ||
                            tag == "mp4v" || tag == "vp09" || tag == "av01" -> false
                        tag in legacyMovTags || legacyVideoDecoder(tag) != null -> true
                        else -> null
                    }
                }
                scan(offset + prefix, offset + span, depth + 1)?.let { return it }
            }
            offset += span
        }
        return null
    }
    return scan(0, length, 0) == true
}

// Transport streams carry Annex B parameter sets, often only in the first key packet.
// MediaCodec needs separate, four-byte-prefixed SPS and PPS buffers after a flush.
internal fun avchdInitializationData(data: ByteArray): List<ByteArray>? {
    var sps: ByteArray? = null
    var pps: ByteArray? = null
    val prefixFlags = BooleanArray(3)
    var start = NalUnitUtil.findNalUnit(data, 0, data.size, prefixFlags)
    while (start + 3 < data.size) {
        val type = NalUnitUtil.getNalUnitType(data, start)
        if (type == NalUnitUtil.H264_NAL_UNIT_TYPE_IDR || type == NalUnitUtil.H264_NAL_UNIT_TYPE_NON_IDR) break
        val next = NalUnitUtil.findNalUnit(data, start + 3, data.size, prefixFlags)
        if (type == NalUnitUtil.H264_NAL_UNIT_TYPE_SPS || type == NalUnitUtil.H264_NAL_UNIT_TYPE_PPS) {
            var end = next
            while (end > start + 3 && data[end - 1] == 0.toByte()) end--
            val unit = byteArrayOf(0) + data.copyOfRange(start, end)
            if (type == NalUnitUtil.H264_NAL_UNIT_TYPE_SPS) sps = unit else pps = unit
            if (sps != null && pps != null) return listOf(sps, pps)
        }
        start = next
    }
    return null
}

// Android expects one Annex B buffer containing VPS, SPS and PPS, even when
// the demuxer reports no dimensions until the first video access unit.
@UnstableApi
internal fun Format.Builder.configureHevc(data: ByteArray): Boolean {
    val units = arrayOfNulls<ByteArray>(3)
    val flags = BooleanArray(3)
    var start = NalUnitUtil.findNalUnit(data, 0, data.size, flags)
    while (start + 4 < data.size) {
        val type = NalUnitUtil.getH265NalUnitType(data, start)
        if (type < 32) break
        val next = NalUnitUtil.findNalUnit(data, start + 3, data.size, flags)
        if (type in 32..34) {
            var end = next
            while (end > start + 4 && data[end - 1] == 0.toByte()) end--
            units[type - 32] = byteArrayOf(0) + data.copyOfRange(start, end)
        }
        start = next
    }
    val vps = units[0] ?: return false
    val sps = units[1] ?: return false
    val pps = units[2] ?: return false
    val info = try {
        NalUnitUtil.parseH265SpsNalUnit(sps, 4, sps.size, null)
    } catch (_: RuntimeException) {
        return false
    }
    setWidth(info.width).setHeight(info.height).setPixelWidthHeightRatio(info.pixelWidthHeightRatio)
    setInitializationData(listOf(vps + sps + pps))
    setColorInfo(ColorInfo.Builder().setColorSpace(info.colorSpace).setColorRange(info.colorRange).setColorTransfer(info.colorTransfer).build())
    return true
}

/** Sequential packets come from Media3. Only synchronous libavformat index probes need a second range. */
@Keep
@UnstableApi
internal class LegacyVideoExtractor(
    private val uri: Uri,
    private val sources: DataSource.Factory,
    private val softwareAvchd: Boolean = false,
    private val audioDemuxer: String? = null,
    private val audioDurationUs: Long? = null,
) : Extractor {
    private val pendingAvchd = mutableMapOf<Int, Format>()
    private lateinit var output: SubtitleTranscodingExtractorOutput
    private val bitmapTracks = mutableMapOf<Int, BitmapPackets>()
    private var clipLanguages = emptyMap<Int, String>()
    private var pgsCount = 0
    private var dvd: DvdSubtitles? = null
    private var dvdDurationUs: Long? = null
    private var dvdHeight = 480
    private val tracks = mutableMapOf<Int, TrackOutput>()
    private val h263Tracks = mutableSetOf<Int>()
    private val dtsHdTracks = mutableMapOf<Int, DtsHdSeekSync>()
    private val cookClocks = mutableMapOf<Int, CookPacketClock>()
    private val mp3Tracks = mutableSetOf<Int>()
    private var handle = 0L
    private var avchd = false
    private var avi = false
    private var deferredIndex = false
    private var seekUs = -1L
    private var input: ExtractorInput? = null
    private var probe: DataSource? = null
    private var probePosition = -1L

    override fun sniff(input: ExtractorInput): Boolean {
        if (audioDemuxer != null) return FfmpegLibrary.isAvailable()
        val bytes = ByteArray(if (input.length >= AVI_HEADER_BYTES) AVI_HEADER_BYTES else 12)
        if (!input.peekFully(bytes, 0, bytes.size, true)) return false
        if (!FfmpegLibrary.isAvailable()) return false
        if (hasLegacyVideoHeader(bytes)) {
            avi = ByteBuffer.wrap(bytes).int == 0x52494646
            deferredIndex = deferAviIndex(bytes)
            return true
        }
        if ((bytes[4] == 0x47.toByte() || bytes[0] == 0x47.toByte()) && input.length >= 5 * 188) {
            val head = ByteArray(minOf(input.length, 512L * 192).toInt())
            input.resetPeekPosition()
            input.peekFully(head, 0, head.size)
            input.resetPeekPosition()
            // Blu-ray PMTs can span multiple packets and use a separate PCR PID.
            avchd = if (uri.discTitle() != null) TsIndex.detectStride(head) == 192 else TsIndex.isClockedAvchd(head)
            if (avchd) return true
        }
        // The URI can be opaque and the container brand does not identify its codec.
        if (!hasMovieBox(bytes) && uri.lastPathSegment?.endsWith(".mov", true) != true) return false
        return sniffMov(input)
    }

    private fun sniffMov(input: ExtractorInput): Boolean {
        // Reuse the peek buffer near the head and cap remote probes for tail metadata.
        var base = -1L
        var block = ByteArray(0)
        var reads = 0
        return try {
            legacyMovVideo(input.length) { offset, count ->
                if (offset < base || offset - base > block.size - count) {
                    if (++reads > 5) return@legacyMovVideo null
                    base = offset
                    val size = minOf(32768L, input.length - offset).toInt()
                    block = if (offset == 0L) {
                        input.resetPeekPosition()
                        ByteArray(size).also { input.peekFully(it, 0, size) }
                    } else {
                        val source = sources.createDataSource()
                        try {
                            source.open(DataSpec.Builder().setUri(uri).setPosition(offset).setLength(size.toLong()).build())
                            DataSourceUtil.readExactly(source, size)
                        } finally {
                            source.close()
                        }
                    }
                }
                val index = (offset - base).toInt()
                block.copyOfRange(index, index + count)
            }
        } catch (_: IOException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    override fun init(output: ExtractorOutput) {
        this.output = SubtitleTranscodingExtractorOutput(output, Media3SubtitleParserFactory())
        val title = uri.discTitle()
        clipLanguages = title?.languages.orEmpty()
        dvd = title?.subtitles
        if (title != null && title.name.endsWith(".vob", true)) {
            val index = uri.getQueryParameter("span")?.toIntOrNull()
            dvdDurationUs = (index?.let { title.spans.getOrNull(it)?.durationMs } ?: title.durationMs).takeIf { it > 0 }?.times(1000)
        }
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        this.input = input
        val position = try {
            if (handle == 0L) {
                // Media3 skips sniff() when this is the only extractor, as for AOB and MLP.
                if (!FfmpegLibrary.isAvailable()) throw IOException("FFmpeg demuxer is unavailable")
                val info = LongArray(2)
                handle = open(if (deferredIndex && seekUs < 0) C.LENGTH_UNSET.toLong() else input.length, info, audioDemuxer)
                if (seekUs >= 0) deferredIndex = false
                if (handle == 0L) throw IOException(if (audioDemuxer != null) "No supported audio stream" else "No supported video stream")
                val duration = audioDurationUs?.takeIf { it > 0 } ?: dvdDurationUs ?: info[0].takeIf { it > 0 } ?: C.TIME_UNSET
                val canSeek = input.length > 0 && duration > 0
                output.seekMap(object : SeekMap {
                    override fun isSeekable() = canSeek
                    override fun getDurationUs() = duration

                    // FFmpeg resolves the time against its own index on the loader thread.
                    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0))
                })
                dvd?.languages?.forEach { (stream, language) ->
                    track(0x100 + stream, false, "vobsub", 0, 0, byteArrayOf(), language, 1f)
                }
                output.endTracks()
                info[1]
            } else {
                if (deferredIndex && seekUs >= 0) {
                    val indexed = open(input.length, LongArray(2), null)
                    if (indexed == 0L) throw IOException("Cannot open AVI index")
                    close(handle)
                    handle = indexed
                    deferredIndex = false
                }
                readPacket(handle, seekUs).also { seekUs = -1 }
            }
        } catch (error: UnsatisfiedLinkError) {
            throw IOException("FFmpeg demuxer JNI is unavailable", error)
        } finally {
            this.input = null
            closeProbe()
        }
        return when {
            position == -1L -> Extractor.RESULT_END_OF_INPUT
            position < 0 -> throw IOException("FFmpeg demux or seek failed")
            position != input.position && position != input.length -> {
                seekPosition.position = position
                Extractor.RESULT_SEEK
            }
            else -> Extractor.RESULT_CONTINUE
        }
    }

    override fun seek(position: Long, timeUs: Long) {
        cookClocks.values.forEach { it.reset() }
        dtsHdTracks.values.forEach { it.seek(timeUs) }
        bitmapTracks.values.forEach { it.reset() }
        output.resetSubtitleParsers()
        seekUs = when {
            handle == 0L && timeUs == 0L -> -1L
            avchd -> (timeUs - TS_PREROLL_US).coerceAtLeast(0)
            else -> timeUs
        }
    }

    override fun release() {
        if (handle == 0L) return
        val opened = handle
        handle = 0
        close(opened)
    }

    private fun closeProbe() {
        val source = probe
        probe = null
        probePosition = -1
        source?.close()
    }

    private fun readAt(position: Long, data: ByteArray): Int {
        val current = checkNotNull(input)
        if (position == current.position) return current.read(data, 0, data.size)
        if (position != probePosition) {
            closeProbe()
            val source = sources.createDataSource()
            probe = source
            source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            probePosition = position
        }
        return checkNotNull(probe).read(data, 0, data.size).also { if (it > 0) probePosition += it }
    }

    private fun track(id: Int, video: Boolean, codec: String, first: Int, second: Int, extra: ByteArray, language: String, aspect: Float, pid: Int = -1) {
        if (id in tracks) return // Reopening with the AVI index keeps the same tracks.
        val langCode = language.takeUnless { it.isBlank() || it == "und" } ?: clipLanguages[pid]
        val format = Format.Builder().setId(id).setLanguage(langCode)
        if (codec == "pgs" || codec == "vobsub") {
            val pgs = codec == "pgs"
            if (pgs) {
                pgsCount++
                if (langCode == null) format.setLabel("PGS #$pgsCount")
                format.setSampleMimeType(MimeTypes.APPLICATION_PGS)
            } else {
                val lang = dvd?.languages?.get(id - 0x100).orEmpty().ifEmpty { language }
                // Standalone VOBs lack the IFO palette. Supply a high contrast fallback.
                val idx = dvd?.idx ?: "size: 720x$dvdHeight\npalette: " + List(4) { "000000, ffffff, 000000, bbbbbb" }.joinToString(", ")
                format.setSampleMimeType(MimeTypes.APPLICATION_VOBSUB).setLanguage(lang.ifEmpty { null }).setInitializationData(listOf(idx.toByteArray()))
            }
            val text = output.track(id, C.TRACK_TYPE_TEXT)
            text.format(format.build())
            bitmapTracks[id] = text.bitmapPackets(pgs)
            tracks[id] = text
            return
        }
        // AVI stores MPEGLAYER3WAVEFORMAT fields here, not MP3 codec initialization data.
        if (extra.isNotEmpty() && codec != "mp3") format.setInitializationData(listOf(extra))
        if (video) {
            if (second == 576) dvdHeight = 576
            if (avi) format.setContainerMimeType(MimeTypes.VIDEO_AVI)
            if (codec == "h263") h263Tracks.add(id)
            format.setSampleMimeType("video/x-lv-$codec").setWidth(first).setHeight(second).setPixelWidthHeightRatio(aspect)
        } else {
            val mime = when (codec) {
                "ac3" -> MimeTypes.AUDIO_AC3
                "eac3" -> MimeTypes.AUDIO_E_AC3
                "dca" -> MimeTypes.AUDIO_DTS
                "dtsl", "dtsh" -> {
                    if (avchd && codec == "dtsl") dtsHdTracks[id] = DtsHdSeekSync()
                    format.setCodecs(codec)
                    MimeTypes.AUDIO_DTS_HD
                }
                "truehd" -> MimeTypes.AUDIO_TRUEHD
                "pcm_bluray" -> "audio/x-lv-pcm_bluray"
                "pcm_mulaw" -> MimeTypes.AUDIO_MLAW
                "pcm_alaw" -> MimeTypes.AUDIO_ALAW
                "pcm_s16le" -> {
                    format.setPcmEncoding(C.ENCODING_PCM_16BIT)
                    MimeTypes.AUDIO_RAW
                }
                "mp3" -> {
                    mp3Tracks.add(id)
                    MimeTypes.AUDIO_MPEG
                }
                "aac" -> MimeTypes.AUDIO_AAC
                "cook" -> {
                    CookPacketClock.create(first, second, extra)?.let { cookClocks[id] = it }
                    "audio/x-lv-cook"
                }
                "wmav1", "wmav2", "wmapro", "wmalossless", "mp2", "pcm_dvd", "pcm_dvda", "mlp", "vorbis" -> "audio/x-lv-$codec"
                else -> return
            }
            format.setSampleMimeType(mime).setSampleRate(first).setChannelCount(second)
        }
        val track = output.track(id, if (video) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO)
        tracks[id] = track
        if (video && avchd && codec == "hevc") {
            format.setSampleMimeType(MimeTypes.VIDEO_H265)
            if (!format.configureHevc(extra)) {
                pendingAvchd[id] = format.build()
                return
            }
        }
        if (video && avchd && codec == "h264" && !softwareAvchd) {
            val initialization = avchdInitializationData(extra)
            if (initialization == null) {
                pendingAvchd[id] = format.build()
                return
            }
            if (!allowsAvcFields(initialization) && !isHigh10Avc(null, initialization)) format.setId("avchd-$id").setSampleMimeType(MimeTypes.VIDEO_H264).setInitializationData(initialization)
        }
        track.format(format.build())
    }

    private fun sample(id: Int, timeUs: Long, key: Boolean, bytes: ByteArray) {
        bitmapTracks[id]?.let { return it.append(timeUs, bytes) }
        val track = tracks[id] ?: return
        pendingAvchd[id]?.let { fallback ->
            if (!key) return
            pendingAvchd.remove(id)
            if (fallback.sampleMimeType == MimeTypes.VIDEO_H265) {
                val format = fallback.buildUpon()
                if (!format.configureHevc(bytes)) throw IOException("Missing HEVC parameter sets")
                track.format(format.build())
            } else {
                val initialization = avchdInitializationData(bytes)
                track.format(
                    if (initialization == null || allowsAvcFields(initialization) || isHigh10Avc(null, initialization)) {
                        fallback
                    } else {
                        fallback.buildUpon()
                            .setId("avchd-$id")
                            .setSampleMimeType(MimeTypes.VIDEO_H264)
                            .setInitializationData(initialization)
                            .build()
                    },
                )
            }
        }
        if (dtsHdTracks[id]?.accept(timeUs, bytes) == false) return
        val offset = if (id in mp3Tracks) mp3FrameOffset(bytes) else 0
        if (offset < 0) return
        val size = bytes.size - offset
        track.sampleData(ParsableByteArray(bytes).apply { setPosition(offset) }, size)
        val sync = key || id in h263Tracks && isH263Intra(bytes)
        val sampleUs = cookClocks[id]?.timestamp(timeUs) ?: timeUs
        track.sampleMetadata(sampleUs, if (sync) C.BUFFER_FLAG_KEY_FRAME else 0, size, 0, null)
    }

    private external fun open(size: Long, info: LongArray, demuxer: String?): Long
    private external fun readPacket(handle: Long, timeUs: Long): Long
    private external fun close(handle: Long)
}
