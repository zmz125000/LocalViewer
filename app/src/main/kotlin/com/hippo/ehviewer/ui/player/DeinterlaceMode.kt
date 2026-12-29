package com.hippo.ehviewer.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FieldTiming
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.hippo.ehviewer.R

internal enum class FieldOrder(val label: Int, val code: Int) {
    AUTO(R.string.video_field_order_auto, 0),
    TOP(R.string.video_field_order_top, 1),
    BOTTOM(R.string.video_field_order_bottom, 2),
}

@UnstableApi
internal enum class DeinterlaceMode(val prefValue: String, val label: Int, val nativeMode: Int, val dvdOnly: Boolean = false) {
    OFF("off", R.string.video_audio_boost_off, FieldTiming.OFF),
    SINGLE("single", R.string.video_field_single, FieldTiming.SINGLE),
    AUTO("auto", R.string.video_field_auto, FieldTiming.AUTO),
    FORCE("force", R.string.video_field_force, FieldTiming.FORCE),
    SINGLE_DVD("single_dvd", R.string.video_field_single_dvd, FieldTiming.SINGLE, true),
    AUTO_DVD("auto_dvd", R.string.video_field_auto_dvd, FieldTiming.AUTO, true),
    FORCE_DVD("force_dvd", R.string.video_field_force_dvd, FieldTiming.FORCE, true),
    ;

    companion object {
        fun fromPref(value: String): DeinterlaceMode = entries.firstOrNull { it.prefValue == value } ?: AUTO_DVD
    }

    // Hardware surfaces lack per-picture scan flags. Never bob unknown frames in Auto.
    fun effects(frameRate: Float, order: FieldOrder): List<GlEffect> = when (nativeMode) {
        FieldTiming.SINGLE, FieldTiming.FORCE -> listOf(FieldEffect(nativeMode == FieldTiming.FORCE, frameRate, order == FieldOrder.BOTTOM, dvdOnly))
        else -> emptyList()
    }
}

@UnstableApi
private class FieldEffect(
    val doubleRate: Boolean,
    val frameRate: Float,
    val bottomFirst: Boolean,
    val dvdOnly: Boolean,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean) = glCall {
        object : BaseGlShaderProgram(useHdr, if (doubleRate) 2 else 1) {
            private val timing = FieldTiming(frameRate)
            private var second = false
            private var outputSecondField = false
            private var active = true
            private var available = 0

            // Reserve two output textures per input and return the input only after both draws.
            override fun setInputListener(listener: GlShaderProgram.InputListener) {
                if (!doubleRate) return super.setInputListener(listener)
                super.setInputListener(object : GlShaderProgram.InputListener {
                    override fun onReadyToAcceptInputFrame() {
                        if (++available == 2) {
                            listener.onReadyToAcceptInputFrame()
                        }
                    }

                    override fun onInputFrameProcessed(inputTexture: GlTextureInfo) {
                        if (!outputSecondField || second) listener.onInputFrameProcessed(inputTexture)
                    }

                    override fun onFlush() {
                        available = 0
                        timing.reset()
                        listener.onFlush()
                    }
                })
            }

            override fun queueInputFrame(provider: GlObjectsProvider, texture: GlTextureInfo, presentationTimeUs: Long) {
                active = !dvdOnly || FieldTiming.isDvdResolution(texture.width, texture.height)
                outputSecondField = doubleRate && active
                if (doubleRate) available -= if (outputSecondField) 2 else 1
                second = false
                super.queueInputFrame(provider, texture, presentationTimeUs)
                if (outputSecondField) {
                    second = true
                    super.queueInputFrame(provider, texture, timing.secondFieldUs(presentationTimeUs))
                }
            }

            private val program = GlProgram(VERTEX, FRAGMENT).apply {
                setBufferAttribute("position", floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f), 2)
            }

            override fun configure(inputWidth: Int, inputHeight: Int): Size {
                program.setFloatUniform("height", inputHeight.toFloat())
                return Size(inputWidth, inputHeight)
            }

            override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) = glCall {
                program.use()
                val field = when {
                    !active -> -1f
                    second != bottomFirst -> 1f
                    else -> 0f
                }
                program.setFloatUniform("field", field)
                program.setSamplerTexIdUniform("imageTex", inputTexId, 0)
                program.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            }

            override fun release() {
                try {
                    glCall { program.delete() }
                } finally {
                    super.release()
                }
            }
        }
    }

    private inline fun <T> glCall(block: () -> T): T = try {
        block()
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
}

private const val VERTEX = """
attribute vec2 position;
varying vec2 uv;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    uv = position * 0.5 + 0.5;
}
"""

private const val FRAGMENT = """
precision highp float;
uniform sampler2D imageTex;
uniform float height;
uniform float field;
varying vec2 uv;
void main() {
    float row = height - 1.0 - floor(gl_FragCoord.y);
    if (field < 0.0 || mod(row, 2.0) == field || height < 2.0) {
        gl_FragColor = texture2D(imageTex, uv);
    } else {
        vec2 line = vec2(0.0, 1.0 / height);
        vec2 above = row == 0.0 ? uv - line : uv + line;
        vec2 below = row == height - 1.0 ? above : uv - line;
        gl_FragColor = 0.5 * (texture2D(imageTex, above) + texture2D(imageTex, below));
    }
}
"""
