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
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.player.StereoMix
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class UnsupportedUsbRate(val rate: Int) : IllegalStateException("No compatible USB Audio profile for $rate Hz")

@Keep
internal object UsbIso {
    external fun speed(fd: Int): Int
    external fun reattach(fd: Int, iface: Int): Int
    external fun start(fd: Int, rate: Int, width: Int, slot: Int, ep: Int, capacity: Int, pps: Int, fb: Int, fbSize: Int, captureWidth: Int, dop: Boolean, nativeDsd: Boolean): Long
    external fun write(handle: Long, buffer: ByteBuffer, offset: Int, size: Int): Int
    external fun position(handle: Long): Long
    external fun stats(handle: Long): Long
    external fun drain(handle: Long)
    external fun play(handle: Long, playing: Boolean)
    external fun close(handle: Long)
}

internal fun UsbManager.audioDevice(): UsbDevice? = deviceList.values.firstOrNull { device ->
    (0 until device.interfaceCount).any { index ->
        val iface = device.getInterface(index)
        iface.interfaceClass == 1 && iface.interfaceSubclass == 2 && isUsbAudioProtocol(iface.interfaceProtocol) &&
            (0 until iface.endpointCount).any { iface.getEndpoint(it).direction == 0 && iface.getEndpoint(it).type == 1 }
    }
}

@UnstableApi
internal class UsbHostFactory(context: Context, private val device: UsbDevice, private val dop: Boolean, private val nativeDsd: Boolean, private val status: UsbOutputStatus) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink = UsbHostSink(context, device, dop, nativeDsd, status)
}

// The delegate supplies Media3's configuration plumbing only. No audio buffers go to AudioTrack.
@UnstableApi
private class UsbHostSink(context: Context, private val device: UsbDevice, private val dop: Boolean, private val nativeDsd: Boolean, private val status: UsbOutputStatus) :
    ForwardingAudioSink(DefaultAudioSink.Builder(context).build()) {
    private val manager = context.getSystemService(UsbManager::class.java)
    private var connection: UsbDeviceConnection? = null
    private val claimed = mutableListOf<UsbInterface>()
    private val powerStates = mutableMapOf<Int, Byte>()
    private var dopVolume: UsbHardwareVolume? = null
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
    private var feedbackLabel = ""
    private var lastStats = 0L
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
        profile.legacy?.let { legacy ->
            if (!legacy.accepts(format.sampleRate)) return false
            if (!legacy.programmable) return legacy.rates.singleOrNull() == format.sampleRate
            val rate = format.sampleRate
            val data = byteArrayOf(rate.toByte(), (rate shr 8).toByte(), (rate shr 16).toByte())
            val readback = ByteArray(3)
            fun matches() = controlTransfer(0xa2, 0x81, 0x100, profile.endpoint, readback, 3, 300) == 3 && data.contentEquals(readback)
            return matches() || (controlTransfer(0x22, 1, 0x100, profile.endpoint, data, 3, 300) == 3 && matches())
        }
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
        if (!matches()) {
            rate.putInt(0, format.sampleRate)
            if (controlTransfer(0x21, 1, 0x100, index, bytes, 4, 300) != 4) return false
        }
        // A PLL can take time to settle after switching rate families.
        val valid = ByteArray(1)
        val slowLock = device.vendorId == 0x07fd && device.productId in listOf(4, 5)
        repeat(if (slowLock) 50 else 6) {
            if (matches() && (
                    source !in profile.validity ||
                        (controlTransfer(0xa1, 1, 0x200, index, valid, 1, 200) == 1 && valid[0].toInt() == 1)
                    )
            ) {
                return true
            }
            Thread.sleep(10)
        }
        return false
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
            if (profile.legacy?.accepts(format.sampleRate) == false) continue
            val pps = ticks shr (profile.interval - 1)
            if ((format.sampleRate + pps - 1) / pps * profile.slot * 2 > profile.capacity) continue
            val capture = profile.implicit
            if (capture != null && (format.sampleRate + pps - 1) / pps * capture.frameBytes > capture.capacity) continue
            val control = iface(profile.control, 0)
            val alt = iface(profile.stream, profile.alternate)
            for (i in listOfNotNull(control, alt, capture?.let { iface(it.stream, it.alternate) })) {
                if (claimed.none { it.id == i.id }) {
                    check(usb.claimInterface(i, true)) { "USB audio interface busy" }
                    claimed += i
                }
            }
            if (!usb.wake(profile)) continue
            fun stereo(id: Int): Boolean {
                if (id == 0) return true
                val cluster = ByteArray(7)
                return usb.controlTransfer(0xa1, 6, id, profile.control, cluster, 7, 300) == 7 && cluster[6].toInt() == 2
            }
            if (!stereo(profile.cluster) || !stereo(capture?.cluster ?: 0)) continue
            if (!usb.setInterface(iface(profile.stream, 0))) continue
            if (profile.legacy == null && !usb.setRate(profile)) continue
            if (!usb.setInterface(alt)) continue
            if (profile.legacy != null && !usb.setRate(profile)) {
                usb.setInterface(iface(profile.stream, 0))
                continue
            }
            if (capture != null && !usb.setInterface(iface(capture.stream, capture.alternate))) {
                usb.setInterface(iface(profile.stream, 0))
                continue
            }
            outputWidth = minOf(bytes, (profile.bits + 7) / 8)
            mixer = if (format.channelCount == 2 && bytes == outputWidth) null else StereoMix(format.channelCount, bytes, outputWidth)
            handle = UsbIso.start(
                fd, format.sampleRate, outputWidth, profile.slot, profile.endpoint, profile.capacity, pps, capture?.endpoint ?: profile.feedback, capture?.capacity ?: profile.feedbackSize,
                capture?.frameBytes ?: 0, dop, nativeDsd,
            )
            if (handle != 0L) {
                Log.i("UsbHost", "Streaming ${format.sampleRate} Hz, DoP=$dop, native=$nativeDsd, $profile")
                val kind = when {
                    nativeDsd -> "DSD"
                    dop -> "DoP"
                    mixer != null -> "PCM (${format.channelCount} ch / ${bytes * 8} bit → 2 ch / ${profile.bits} bit)"
                    else -> "PCM ${profile.bits} bit"
                }
                feedbackLabel = when {
                    capture != null -> "IN 0x${capture.endpoint.toString(16)}"
                    profile.feedback != 0 -> "FB 0x${profile.feedback.toString(16)}"
                    else -> ""
                }
                val clock = when {
                    profile.basic -> "BADD"
                    profile.legacy != null -> "UAC1"
                    else -> "CLK #${profile.clock}"
                }
                status.description = "${device.productName} · $kind · ${format.sampleRate} Hz · $clock"
                if (dop && !Settings.musicDopVolume.value) {
                    dopVolume = UsbHardwareVolume.openDop(usb, profile)
                    if (dopVolume != null) status.description += " · 0 dB"
                } else {
                    status.volume = UsbHardwareVolume.open(usb, device, profile)
                }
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
        val now = android.os.SystemClock.elapsedRealtime()
        status.volume?.poll(now)
        if (now - lastStats >= 500) {
            lastStats = now
            val stats = UsbIso.stats(handle)
            status.underruns = (stats ushr 32).toInt()
            status.feedback = if (feedbackLabel.isEmpty()) "" else "$feedbackLabel · " + (stats.toInt().takeIf { it > 0 }?.let { "$it Hz" } ?: "—")
        }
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
        UsbIso.drain(handle)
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
            // Restore before deactivating the streaming interface, while controls are available.
            runCatching { dopVolume?.restoreDop() }.onFailure { Log.w("UsbHost", "DoP volume restore failed", it) }
            dopVolume = null
            for (i in claimed.asReversed()) {
                if (i.alternateSetting != 0) {
                    (0 until device.interfaceCount).map(device::getInterface).firstOrNull { it.id == i.id && it.alternateSetting == 0 }?.let(usb::setInterface)
                }
                if (i.interfaceSubclass == 1) {
                    runCatching { status.volume?.restore() }
                    status.volume = null
                    for ((index, state) in powerStates) {
                        if ((index and 255) == i.id) usb.controlTransfer(0x21, 1, 0x200, index, byteArrayOf(state), 1, 300)
                    }
                }
                usb.releaseInterface(i)
                // Re-attach the kernel snd-usb-audio driver detached by claimInterface(i, true)
                // so Android AudioManager / USB Direct can use the DAC without replugging.
                runCatching { UsbIso.reattach(usb.fileDescriptor, i.id) }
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
