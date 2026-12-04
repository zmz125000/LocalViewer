package com.hippo.ehviewer.image.hdr

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import okio.Path

/**
 * Apple HEIC gain map (`urn:com:apple:photo:2020:aux:hdrgainmap`) attached as a
 * platform [Gainmap] after the SDR base is decoded.
 *
 * Apple recovers HDR as `sdr * (1 + (headroom - 1) * g)` with `g` the Rec.709
 * EOTF of the gain-map luma. Android's gain map is `sdr * headroom^G`, so the
 * stored map is `G = log2(1 + (headroom - 1) * g) / log2(headroom)`.
 */
internal object AppleHdr {
    private const val TAG = "AppleHdr"

    fun looksLike(bytes: ByteArray, length: Int = bytes.size): Boolean {
        val n = minOf(length, bytes.size)
        if (n < HeifContainer.APPLE_GAIN_MAP_URN.length) return false
        val urn = HeifContainer.APPLE_GAIN_MAP_URN
        val first = urn[0].code.toByte()
        outer@ for (i in 0..n - urn.length) {
            if (bytes[i] != first) continue
            for (j in 1 until urn.length) {
                if (bytes[i + j] != urn[j].code.toByte()) continue@outer
            }
            return true
        }
        return false
    }

    fun looksLike(buffer: ByteBuffer): Boolean {
        val bytes = buffer.slice()
        val urn = HeifContainer.APPLE_GAIN_MAP_URN
        outer@ for (i in 0..bytes.remaining() - urn.length) {
            for (j in urn.indices) if (bytes[i + j] != urn[j].code.toByte()) continue@outer
            return true
        }
        return false
    }

    class DecodedGainmap(
        val bitmap: Bitmap,
        val headroom: Float,
    ) {
        fun recycle() {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun decodeGainmap(path: Path): DecodedGainmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return withStillInput(path) { decodeGainmap(it) }
    }

    fun decodeGainmap(input: ByteBuffer): DecodedGainmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        val heic = input.slice()
        if (!looksLike(heic)) return null
        val gain = HeifContainer.parse(heic)?.appleGainMap() ?: return null
        val gray = AppleGainMapDecode.decode(gain) ?: return null
        return DecodedGainmap(gray, gain.headroom)
    }

    /** Attach a pre-decoded gain map to [base]; takes ownership of [decoded] (recycles on failure). */
    fun attachDecoded(base: Bitmap, decoded: DecodedGainmap): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            base.isRecycled || decoded.bitmap.isRecycled
        ) {
            decoded.recycle()
            return null
        }
        return runCatching { attach(base, decoded.bitmap, decoded.headroom) }
            .onFailure {
                decoded.recycle()
                Log.e(TAG, "attach failed", it)
            }
            .getOrNull()
    }

    fun attachOrCopy(base: Bitmap, heic: ByteArray): Bitmap? = attachOrCopy(base, ByteBuffer.wrap(heic))

    fun attachOrCopy(base: Bitmap, path: Path): Bitmap? = withStillInput(path) { attachOrCopy(base, it) }

    fun attachOrCopy(base: Bitmap, input: ByteBuffer): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || base.isRecycled) return null
        val decoded = decodeGainmap(input) ?: return null
        return attachDecoded(base, decoded)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun attach(base: Bitmap, gray: Bitmap, headroom: Float): Bitmap {
        // Gain-map attachment changes metadata and accepts immutable/HARDWARE
        // bases. Avoid copying Coil's pixels or changing their precision/profile.
        val gm = Gainmap(gray)
        gm.setRatioMax(headroom, headroom, headroom)
        gm.setRatioMin(1f, 1f, 1f)
        gm.setGamma(1f, 1f, 1f)
        gm.setEpsilonSdr(0f, 0f, 0f)
        gm.setEpsilonHdr(0f, 0f, 0f)
        gm.setDisplayRatioForFullHdr(headroom)
        gm.setMinDisplayRatioForHdrTransition(1f)
        base.gainmap = gm
        Log.i(TAG, "Apple gain map ${gray.width}x${gray.height} headroom=$headroom on ${base.width}x${base.height}")
        return base
    }
}
