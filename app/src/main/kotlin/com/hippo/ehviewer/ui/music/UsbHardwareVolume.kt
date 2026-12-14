package com.hippo.ehviewer.ui.music

import android.hardware.usb.UsbDeviceConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/** USB Audio Feature Unit master volume, in signed 1/256 dB units.
 * All control transfers run on the playback thread. */
internal class UsbHardwareVolume private constructor(
    private val usb: UsbDeviceConnection,
    private val index: Int,
    private val legacy: Boolean,
    private val min: Int,
    private val max: Int,
    private val step: Int,
    private val original: Int,
) {
    var current by mutableStateOf(original)
        private set
    private val pending = AtomicInteger()
    private var adjusted = false
    private var lastPoll = 0L

    fun adjust(up: Boolean) {
        pending.addAndGet(if (up) 1 else -1)
    }

    private fun read() = usb.volumeValue(index, if (legacy) 0x81 else 1)

    private fun write(value: Int): Boolean {
        val data = byteArrayOf(value.toByte(), (value shr 8).toByte())
        if (usb.controlTransfer(0x21, 1, 0x200, index, data, 2, 200) != 2) return false
        current = read() ?: return false
        return current == value
    }

    fun poll(now: Long) {
        if (now - lastPoll < 100) return
        lastPoll = now
        val clicks = pending.getAndSet(0)
        if (clicks == 0) return
        val actual = read() ?: return
        if (actual !in min..max) return
        val delta = clicks.coerceIn(-5, 5) * maxOf(1, 256 / step) * step
        val target = (actual + delta).coerceIn(min, max)
        if (target == Short.MIN_VALUE.toInt()) return
        adjusted = true
        write(target)
    }

    fun restore() {
        if (!adjusted && current != original && read() == current) write(original)
    }

    companion object {
        private fun UsbDeviceConnection.volumeValue(index: Int, request: Int): Int? {
            val data = ByteArray(2)
            if (controlTransfer(0xa1, request, 0x200, index, data, 2, 200) != 2) return null
            return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        }

        fun open(usb: UsbDeviceConnection, profile: UsbAudioProfile): UsbHardwareVolume? {
            val unit = profile.volumeUnit ?: return null
            val index = (unit shl 8) or profile.control
            val legacy = profile.legacy != null
            val limits = if (legacy) {
                (0x82..0x84).map { usb.volumeValue(index, it) ?: return null }
            } else {
                val data = ByteArray(8)
                if (usb.controlTransfer(0xa1, 2, 0x200, index, data, 8, 200) != 8) return null
                val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                if (buffer.short.toInt() != 1) return null
                List(3) { buffer.short.toInt() }
            }
            val (min, max, step) = limits
            val current = usb.volumeValue(index, if (legacy) 0x81 else 1) ?: return null
            if (min == Short.MIN_VALUE.toInt() || min >= 0 || min >= max || current !in min..max || current == Short.MIN_VALUE.toInt() || step !in 1..(max - min)) return null
            val control = UsbHardwareVolume(usb, index, legacy, min, minOf(0, max), step, current)
            val start = usbStartupVolume(min, step, current)
            if (start < current) check(control.write(start)) { "DAC volume readback failed" }
            return control
        }
    }
}

internal fun usbStartupVolume(min: Int, step: Int, current: Int): Int {
    val ceiling = maxOf(min, -40 * 256)
    return minOf(current, min + (ceiling - min) / step * step)
}
