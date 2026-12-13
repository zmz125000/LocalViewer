package com.hippo.ehviewer.ui.music

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.hippo.ehviewer.ui.player.StereoMix
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class UnsupportedUsbRate(val rate: Int) : IllegalStateException("No compatible USB Audio profile for $rate Hz")

@Keep
internal object UsbIso {
    external fun speed(fd: Int): Int
    external fun start(fd: Int, rate: Int, width: Int, slot: Int, ep: Int, capacity: Int, pps: Int, fb: Int, fbSize: Int, dop: Boolean, nativeDsd: Boolean): Long
    external fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int): Int
    external fun position(handle: Long): Long
    external fun play(handle: Long, playing: Boolean)
    external fun close(handle: Long)
}

internal fun UsbManager.audioDevice(): UsbDevice? = deviceList.values.firstOrNull { device ->
    (0 until device.interfaceCount).any { index ->
        val iface = device.getInterface(index)
        iface.interfaceClass == 1 && iface.interfaceSubclass == 2 && iface.interfaceProtocol in listOf(0x20, 0x30) &&
            (0 until iface.endpointCount).any { iface.getEndpoint(it).direction == 0 && iface.getEndpoint(it).type == 1 }
    }
}

@UnstableApi
internal class UsbHostFactory(context: Context, private val device: UsbDevice, private val dop: Boolean, private val nativeDsd: Boolean) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = UsbHostSink(context, device, dop, nativeDsd)
}

// The delegate supplies Media3's configuration plumbing only. No audio buffers go to AudioTrack.
@UnstableApi
private class UsbHostSink(context: Context, private val device: UsbDevice, private val dop: Boolean, private val nativeDsd: Boolean) :
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private val manager = context.getSystemService(UsbManager::class.java)
    private var connection: UsbDeviceConnection? = null
    private val claimed = mutableListOf<UsbInterface>()
    private val powerStates = mutableMapOf<Int, Byte>()
    private var handle = 0L
    private lateinit var format: Format
    private var listener: AudioSink.Listener? = null
    private var playing = false
    private var advanced = false
    private var baseUs = C.TIME_UNSET
    private var outputWidth = 0
    private var mixer: StereoMix? = null
    private var mixed: ByteBuffer? = null
    private var written = 0L
    private var discontinuity = false

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    private fun width(encoding: Int) = when (encoding) {
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT -> 3
        C.ENCODING_PCM_32BIT -> 4
        else -> 0
    }

    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW && width(format.pcmEncoding) != 0
    override fun getFormatSupport(format: Format) = if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val next = audioSinkConfig.format
        if (!supportsFormat(next) || next.channelCount !in 1..8 || ((dop || nativeDsd) && next.channelCount != 2) || next.sampleRate !in 8000..768000 ||
            (nativeDsd && (width(next.pcmEncoding) != 4 || next.sampleRate !in listOf(88200, 176400, 352800, 705600))) ||
            (dop && (width(next.pcmEncoding) != 2 || next.sampleRate !in listOf(176400, 352800, 705600)))
        ) {
            throw AudioSink.ConfigurationException("Unsupported USB stereo format", next)
        }
        if (::format.isInitialized && (next.channelCount != format.channelCount || next.sampleRate != format.sampleRate || next.pcmEncoding != format.pcmEncoding)) flush()
        format = next
    }

    private fun UsbDeviceConnection.wake(profile: UsbAudioProfile): Boolean {
        val domain = profile.power ?: return true
        val index = (domain.id shl 8) or profile.control
        val state = ByteArray(1)
        if (controlTransfer(0xa1, 1, 0x200, index, state, 1, 300) != 1) return false
        val recovery = when (state[0].toInt()) {
            0 -> return true
            1 -> domain.recoverD1
            2 -> domain.recoverD2
            else -> return false
        }
        if (controlTransfer(0x21, 1, 0x200, index, byteArrayOf(0), 1, 300) != 1) return false
        powerStates[index] = state[0]
        // UAC3 recovery times are in units of 50 microseconds.
        Thread.sleep((recovery + 19L) / 20)
        return true
    }

    private fun UsbDeviceConnection.setRate(profile: UsbAudioProfile): Boolean {
        if (profile.basic) return format.sampleRate == 48000
        var source = profile.clock
        val visited = mutableSetOf<Int>()
        while (source in profile.selectors) {
            if (!visited.add(source)) return false
            val pins = profile.selectors.getValue(source)
            val current = ByteArray(1)
            val selector = (source shl 8) or profile.control
            source = if (pins.size == 1) {
                pins.single()
            } else {
                if (controlTransfer(0xa1, 1, 0x100, selector, current, 1, 300) != 1) return false
                pins.getOrNull((current[0].toInt() and 255) - 1) ?: return false
            }
        }
        if (source == 0) return false
        val index = (source shl 8) or profile.control
        val bytes = ByteArray(4)
        val rate = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun matches() = controlTransfer(0xa1, 1, 0x100, index, bytes, 4, 300) == 4 && rate.getInt(0) == format.sampleRate
        if (matches()) return true
        rate.putInt(0, format.sampleRate)
        return controlTransfer(0x21, 1, 0x100, index, bytes, 4, 300) == 4 && matches()
    }

    private fun open() {
        val usb = checkNotNull(manager.openDevice(device))
        connection = usb
        val fd = usb.fileDescriptor
        val ticks = when (UsbIso.speed(fd)) {
            2 -> 1000
            3, 4, 5, 6 -> 8000
            else -> error("Unsupported USB speed")
        }
        val bytes = width(format.pcmEncoding)
        val profiles = usbAudioProfiles(usb.rawDescriptors).filter {
            // Limit native playback to U32_BE RAW_DATA families identified by Linux snd-usb-audio.
            if (nativeDsd) {
                it.rawDsd && it.slot == 4 && it.bits == 32 && device.vendorId in listOf(0x152a, 0x20b1, 0x292b, 0x2972)
            } else {
                !it.rawDsd && (!dop || it.bits >= 24)
            }
        }.sortedWith(compareByDescending<UsbAudioProfile> { minOf(bytes * 8, it.bits) }.thenBy { it.slot })
        fun iface(id: Int, alt: Int) = (0 until device.interfaceCount).map(device::getInterface)
            .first { it.id == id && it.alternateSetting == alt }
        for (profile in profiles) {
            val pps = ticks shr (profile.interval - 1)
            if ((format.sampleRate + pps - 1) / pps * profile.slot * 2 > profile.capacity) continue
            val control = iface(profile.control, 0)
            val alt = iface(profile.stream, profile.alternate)
            for (i in listOf(control, alt)) {
                if (claimed.none { it.id == i.id }) {
                    check(usb.claimInterface(i, true)) { "USB audio interface busy" }
                    claimed += i
                }
            }
            if (!usb.wake(profile)) continue
            if (profile.cluster != 0) {
                val cluster = ByteArray(7)
                if (usb.controlTransfer(0xa1, 6, profile.cluster, profile.control, cluster, 7, 300) != 7 || cluster[6].toInt() != 2) continue
            }
            if (!usb.setInterface(iface(profile.stream, 0)) || !usb.setRate(profile) || !usb.setInterface(alt)) continue
            outputWidth = minOf(bytes, (profile.bits + 7) / 8)
            mixer = if (format.channelCount == 2 && bytes == outputWidth) null else StereoMix(format.channelCount, bytes, outputWidth)
            handle = UsbIso.start(fd, format.sampleRate, outputWidth, profile.slot, profile.endpoint, profile.capacity, pps, profile.feedback, profile.feedbackSize, dop, nativeDsd)
            if (handle != 0L) {
                Log.i("UsbHost", "Streaming ${format.sampleRate} Hz, DoP=$dop, native=$nativeDsd, $profile")
                UsbIso.play(handle, playing)
                return
            }
        }
        throw UnsupportedUsbRate(format.sampleRate)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (!buffer.hasRemaining()) return true
        if (handle == 0L) {
            try {
                open()
            } catch (e: Exception) {
                flush()
                Log.w("UsbHost", "Unable to start USB audio", e)
                throw AudioSink.InitializationException("USB audio initialization failed", 0, format, false, e)
            }
        }
        if (baseUs == C.TIME_UNSET || discontinuity) {
            baseUs = presentationTimeUs - written * 1000000L / format.sampleRate
            discontinuity = false
        }
        val bytes = width(format.pcmEncoding)
        if (buffer.remaining() % (bytes * format.channelCount) != 0) throw AudioSink.WriteException(-22, format, false)
        val output = mixed ?: mixer?.convert(buffer)?.also { mixed = it } ?: buffer
        val count = UsbIso.write(handle, output, output.position(), output.remaining())
        if (count < 0) throw AudioSink.WriteException(count, format, false)
        val frames = count / (outputWidth * 2)
        if (output !== buffer) {
            output.position(output.position() + count)
            if (!output.hasRemaining()) mixed = null
        }
        buffer.position(buffer.position() + frames * bytes * format.channelCount)
        written += frames
        return !buffer.hasRemaining()
    }

    override fun handleDiscontinuity() {
        discontinuity = true
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (handle == 0L || baseUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val frames = UsbIso.position(handle).coerceAtLeast(0)
        if (frames > 0 && !advanced) {
            advanced = true
            listener?.onPositionAdvancing(System.currentTimeMillis())
        }
        return baseUs + frames * 1000000L / format.sampleRate
    }

    override fun hasPendingData() = handle != 0L && UsbIso.position(handle) in 0 until written
    override fun isEnded() = !hasPendingData()
    override fun playToEndOfStream() {
        if (handle == 0L) return
        val frames = UsbIso.position(handle)
        if (frames < 0) throw AudioSink.WriteException(frames.toInt(), format, false)
        if (frames >= written) UsbIso.play(handle, false)
    }

    override fun play() {
        playing = true
        if (handle != 0L) UsbIso.play(handle, true)
    }

    override fun pause() {
        playing = false
        if (handle != 0L) UsbIso.play(handle, false)
    }

    override fun flush() {
        if (handle != 0L) UsbIso.close(handle)
        handle = 0
        connection?.let { usb ->
            for (i in claimed.asReversed()) {
                if (i.alternateSetting != 0) {
                    (0 until device.interfaceCount).map(device::getInterface).firstOrNull { it.id == i.id && it.alternateSetting == 0 }?.let(usb::setInterface)
                }
                if (i.interfaceSubclass == 1) {
                    for ((index, state) in powerStates) {
                        if ((index and 255) == i.id) usb.controlTransfer(0x21, 1, 0x200, index, byteArrayOf(state), 1, 300)
                    }
                }
                usb.releaseInterface(i)
            }
            usb.close()
        }
        powerStates.clear()
        claimed.clear()
        connection = null
        advanced = false
        baseUs = C.TIME_UNSET
        mixed = null
        written = 0
    }

    override fun reset() {
        pause()
        flush()
        super.reset()
    }

    override fun release() {
        flush()
        super.release()
    }
}
