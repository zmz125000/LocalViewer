package com.hippo.ehviewer.ui.player

import android.content.Context
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.ExperimentalFfmpegVideoRenderer
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.music.UsbDirectProcessor

/** PCM modes disable encoded passthrough so the mixer actually receives decoded samples. */
@UnstableApi
internal class Media3AudioRenderersFactory(
    context: Context,
    private val mode: Int,
    private val hdrMode: Int,
    private val deinterlace: DeinterlaceMode,
    private val fieldOrder: FieldOrder,
    private val audioBoost: Media3AudioBoostProcessor?,
    private val direct: UsbDirectProcessor? = null,
) : DefaultRenderersFactory(context) {
    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(
            context,
            // Only FFmpeg provides per-frame field order and progressive/interlaced flags.
            if (deinterlace == DeinterlaceMode.AUTO || deinterlace == DeinterlaceMode.AUTO_DVD) EXTENSION_RENDERER_MODE_PREFER else extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        out.filterIsInstance<ExperimentalFfmpegVideoRenderer>().forEach { it.setDeinterlaceMode(deinterlace.nativeMode, fieldOrder.code, deinterlace.dvdOnly) }
        val videoIndex = out.indexOfFirst { it is MediaCodecVideoRenderer }
        if (videoIndex < 0) return
        if (hdrMode == Settings.MEDIA3_HDR) {
            (out[videoIndex] as? MediaCodecVideoRenderer)?.setRenderTimeLimitMs(VIDEO_RENDER_TIME_LIMIT_MS)
            return
        }
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        val sdrMode = Settings.media3SdrFallback(hdrMode)
        out[videoIndex] = Media3HdrToneMappingRenderer(
            builder,
            videoEvents = VideoRendererEventListener.EventDispatcher(eventHandler, eventListener),
            piecewiseShoulder = if (sdrMode == Settings.MEDIA3_SKIV_PIECEWISE) {
                Settings.imageConversionToneShoulder.value.coerceIn(0, 95)
            } else {
                null
            },
            wideColor = hdrMode != sdrMode,
            mpcvr = sdrMode == Settings.MEDIA3_MPCVR,
        ).apply { setRenderTimeLimitMs(VIDEO_RENDER_TIME_LIMIT_MS) }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val firstAudioRenderer = out.size
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        if (mode == Settings.MEDIA3_AUDIO_PASSTHROUGH || direct != null) return
        val audioRenderers = out.subList(firstAudioRenderer, out.size)
        val software = audioRenderers.filterIsInstance<FfmpegAudioRenderer>().firstOrNull() ?: return
        val platformIndex = audioRenderers.indexOfFirst { it is MediaCodecAudioRenderer }
        if (platformIndex < 0) return
        val platform = audioRenderers[platformIndex]
        val capabilities = platform.capabilities
        audioRenderers[platformIndex] = object : ForwardingRenderer(platform) {
            private val audioCapabilities = object : RendererCapabilities by capabilities {
                override fun supportsFormat(format: Format): Int {
                    val support = capabilities.supportsFormat(format)
                    // Prefer software for surround FLAC, which can stall in platform decoders.
                    if (format.sampleMimeType == MimeTypes.AUDIO_FLAC && format.channelCount > 2 &&
                        RendererCapabilities.getFormatSupport(support) == C.FORMAT_HANDLED &&
                        RendererCapabilities.getFormatSupport(software.capabilities.supportsFormat(format)) == C.FORMAT_HANDLED
                    ) {
                        return (support and RendererCapabilities.FORMAT_SUPPORT_MASK.inv()) or C.FORMAT_EXCEEDS_CAPABILITIES
                    }
                    return support
                }
            }

            override fun getCapabilities(): RendererCapabilities = audioCapabilities
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? {
        if (mode == Settings.MEDIA3_AUDIO_PASSTHROUGH) {
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        }

        // The no-context builder uses PCM-only capabilities. The context builder tracks
        // encoded output capabilities and can bypass PCM audio processors entirely.
        @Suppress("DEPRECATION")
        val builder = DefaultAudioSink.Builder()
            .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)

        if (direct == null && Settings.media3HoldSpeedPercent.value > 0) {
            // Already queued PCM plays at the old speed. Keep the queue short while honoring
            // AudioTrack's device-specific minimum buffer size.
            // The sink builder keeps its PCM-only capabilities when configuring the buffer here.
            @Suppress("DEPRECATION")
            builder.setAudioTrackBufferSizeProvider(
                DefaultAudioTrackBufferSizeProvider.Builder()
                    .setTargetPcmBufferDurationUs(120_000)
                    .build(),
            )
        }

        val centerGain = when (mode) {
            Settings.MEDIA3_AUDIO_STEREO_CENTER -> 1f
            Settings.MEDIA3_AUDIO_STEREO_BOOST -> 1.4142135f
            else -> null
        }
        val outputChannels = when (mode) {
            Settings.MEDIA3_AUDIO_MONO -> 1
            Settings.MEDIA3_AUDIO_STEREO, Settings.MEDIA3_AUDIO_DIALOGUE, Settings.MEDIA3_AUDIO_NIGHT,
            Settings.MEDIA3_AUDIO_STEREO_CENTER, Settings.MEDIA3_AUDIO_STEREO_BOOST,
            -> 2
            Settings.MEDIA3_AUDIO_DEVICE -> AudioCapabilities.getCapabilities(context, AudioAttributes.DEFAULT, null, emptyList())
                .maxChannelCount.coerceIn(2, 8)
            else -> 0
        }
        val processors = mutableListOf<AudioProcessor>()
        if (outputChannels > 0) {
            val mixer = Media3ChannelMixingAudioProcessor()
            for (inputChannels in 1..16) {
                val matrix = when {
                    mode == Settings.MEDIA3_AUDIO_DIALOGUE && inputChannels in 2..8 ->
                        ChannelMixingMatrix(inputChannels, 2, stereoWeights(inputChannels, dialogue = true))
                    centerGain != null && inputChannels in 3..8 ->
                        ChannelMixingMatrix(inputChannels, 2, stereoWeights(inputChannels, centerGain = centerGain))
                    inputChannels <= outputChannels -> ChannelMixingMatrix.createForConstantGain(inputChannels, inputChannels)
                    outputChannels == 1 && inputChannels <= 8 -> {
                        val stereo = stereoWeights(inputChannels)
                        ChannelMixingMatrix(inputChannels, 1, FloatArray(inputChannels) { (stereo[it * 2] + stereo[it * 2 + 1]) / 2 })
                    }
                    inputChannels in 3..5 && outputChannels == 2 ->
                        ChannelMixingMatrix.createForConstantPower(inputChannels, 2)
                    inputChannels == 6 && outputChannels == 2 -> surroundToStereo(6)
                    inputChannels == 8 && outputChannels == 2 -> surroundToStereo(8)
                    else -> fallbackMatrix(inputChannels, outputChannels)
                }
                mixer.putChannelMixingMatrix(matrix)
            }
            processors += mixer
        }
        if (mode == Settings.MEDIA3_AUDIO_NIGHT) processors += NightAudioProcessor()
        if (audioBoost != null) processors += audioBoost
        val sink = builder.setAudioProcessors(processors.toTypedArray()).build()
        return direct?.sink(context, sink) ?: sink
    }

    private fun surroundToStereo(channels: Int): ChannelMixingMatrix {
        val coefficients = FloatArray(channels * 2)
        fun channel(index: Int, left: Float, right: Float) {
            coefficients[index * 2] = left
            coefficients[index * 2 + 1] = right
        }
        // Android/FFmpeg PCM order: front L/R, center, LFE, rear L/R, side L/R.
        channel(0, 0.5f, 0f)
        channel(1, 0f, 0.5f)
        channel(2, 0.35f, 0.35f)
        channel(3, 0.15f, 0.15f)
        channel(4, if (channels == 6) 0.35f else 0.25f, 0f)
        channel(5, 0f, if (channels == 6) 0.35f else 0.25f)
        if (channels == 8) {
            channel(6, 0.25f, 0f)
            channel(7, 0f, 0.25f)
        }
        return ChannelMixingMatrix(channels, 2, coefficients)
    }

    private fun fallbackMatrix(inputChannels: Int, outputChannels: Int): ChannelMixingMatrix {
        val coefficients = FloatArray(inputChannels * outputChannels)
        val gain = outputChannels.toFloat() / inputChannels
        for (input in 0 until inputChannels) {
            coefficients[input * outputChannels + (input % outputChannels)] = gain
        }
        return ChannelMixingMatrix(inputChannels, outputChannels, coefficients)
    }

    private companion object {
        // Yield to pending stop and release messages between decoder render calls.
        const val VIDEO_RENDER_TIME_LIMIT_MS = 10L
    }
}
