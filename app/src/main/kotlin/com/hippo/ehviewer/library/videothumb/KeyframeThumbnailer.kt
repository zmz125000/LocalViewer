package com.hippo.ehviewer.library.videothumb

import android.graphics.Bitmap
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import com.ehviewer.core.util.logcat
import com.hippo.ehviewer.library.ArchiveByteSource
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** Limits concurrent transfers to one host; held only while bytes are being fetched. */
interface FetchGate {
    suspend fun <T> withSlot(block: suspend () -> T): T

    object None : FetchGate {
        override suspend fun <T> withSlot(block: suspend () -> T): T = block()
    }
}

/**
 * Index-first video thumbnails: parse the container index, fetch exactly one keyframe per
 * candidate time, decode it with [KeyframeDecoder]. Fetch runs under the caller's
 * [FetchGate]; decode runs after the gate is released, so transfers and decodes overlap.
 * All buffers are charged to [budget].
 */
object KeyframeThumbnailer {
    private const val BUDGET_BYTES = 48L * 1024 * 1024
    private const val JOB_QUOTA_BYTES = 6L * 1024 * 1024
    private const val MAX_READ_BYTES = 24 * 1024 * 1024
    private const val INDEX_TIMEOUT_MS = 6_000L
    private const val FETCH_TIMEOUT_MS = 5_000L
    private const val DECODE_TIMEOUT_MS = 3_000L
    private const val MAX_DECODES = 3

    private val budget = ByteBudget(BUDGET_BYTES)

    sealed interface Result {
        class Frame(val bitmap: Bitmap) : Result

        /** Container/codec not indexed here — caller may try another extractor. */
        data object Unsupported : Result

        /** Timeout, I/O error or budget pressure — retry on a later visit. */
        data object Transient : Result

        /** Indexed and decoded nothing usable. */
        class Failed(val allowLocalFallback: Boolean = true) : Result
    }

    /**
     * Does not close [raw]. [score] rates a frame (higher = more visible content); the first
     * frame reaching [goodScore] wins, otherwise the best one seen.
     */
    suspend fun extract(
        raw: ArchiveByteSource,
        label: String,
        maxEdge: Int,
        gate: FetchGate,
        score: (Bitmap) -> Int,
        goodScore: Int,
        softwareOnly: Boolean = false,
        quickTime: Boolean = false,
    ): Result {
        if (raw.size <= 0L) return Result.Unsupported
        return budget.withLease(JOB_QUOTA_BYTES) { lease ->
            val source = ArchiveRangeSource(raw, lease, MAX_READ_BYTES)
            val cache = BlockCache(source, if (softwareOnly) 65536 else BlockCache.DEFAULT_BLOCK)
            val index = try {
                gate.withSlot { withTimeout(INDEX_TIMEOUT_MS) { VideoContainers.open(cache) } }
            } catch (_: UnsupportedVideoException) {
                null
            } catch (e: Throwable) {
                return@withLease failure(e, label, "index")
            }
            var best: Bitmap? = null
            var bestScore = -1
            var decodes = 0
            var avoidPlatform = softwareOnly
            val seen = HashSet<Long>()
            FfmpegThumbnail(cache).use { ffmpeg ->
                // A missing index or unsupported MKV track can still yield an early sync
                // packet. Never re-demux after a successful indexed decode.
                val times = index?.let { VideoContainers.candidateTimesUs(it.durationUs, raw.size) }.orEmpty().iterator()
                while (decodes < MAX_DECODES && bestScore < goodScore) {
                    // Reserve a QuickTime or TS demux attempt if the sample table yielded no decodable frame.
                    val retryDemux = (quickTime || index is TsIndex) && best == null && decodes == MAX_DECODES - 1 && FfmpegLibrary.isAvailable()
                    val indexed = times.hasNext() && !retryDemux
                    if (!indexed && ((best != null && index != null) || !FfmpegLibrary.isAvailable())) break
                    val mark = lease.mark()
                    try {
                        val keyframe = if (indexed) {
                            val timeUs = times.next()
                            gate.withSlot { withTimeout(FETCH_TIMEOUT_MS) { checkNotNull(index).keyframeNear(timeUs) } } ?: continue
                        } else {
                            if (!gate.withSlot { withTimeout(FETCH_TIMEOUT_MS) { ffmpeg.fetch(lease) } }) break
                            null
                        }
                        if (keyframe != null) {
                            if (!seen.add(keyframe.id)) continue
                            if (keyframe.track.mime == VideoMime.AVC && isHigh10Avc(null, keyframe.track.csd)) avoidPlatform = true
                        }
                        decodes++
                        val cameraAvc = keyframe?.track?.let { it.mime == VideoMime.AVC && (quickTime || it.rotationDegrees != 0) } == true
                        val bitmap = KeyframeDecoder.decode(keyframe, maxEdge, DECODE_TIMEOUT_MS, ffmpeg, avoidPlatform || cameraAvc && FfmpegLibrary.isAvailable()) ?: continue
                        val s = score(bitmap)
                        if (s > bestScore) {
                            best?.recycle()
                            best = bitmap
                            bestScore = s
                        } else {
                            bitmap.recycle()
                        }
                    } catch (e: Throwable) {
                        if (e is CancellationException && e !is TimeoutCancellationException) {
                            best?.recycle()
                            throw e
                        }
                        if (indexed && e is UnsupportedVideoException) continue
                        val result = failure(e, label, "keyframe")
                        if (best == null) return@withLease if (avoidPlatform && result != Result.Transient) Result.Failed(false) else result
                        break
                    } finally {
                        lease.resetTo(mark)
                    }
                }
                when {
                    best != null -> Result.Frame(best)
                    avoidPlatform -> Result.Failed(allowLocalFallback = false)
                    index == null -> Result.Unsupported
                    else -> Result.Failed()
                }
            }
        }
    }

    private fun failure(e: Throwable, label: String, stage: String): Result {
        if (e is CancellationException && e !is TimeoutCancellationException) throw e
        val result = when (e) {
            is TimeoutCancellationException, is IOException -> Result.Transient
            is VideoThumbBudgetException -> if (e.transient) Result.Transient else Result.Failed()
            else -> Result.Unsupported
        }
        logcat("VideoThumb") { "keyframe $stage ($label): $result ${e.javaClass.simpleName} ${e.message}" }
        return result
    }
}
