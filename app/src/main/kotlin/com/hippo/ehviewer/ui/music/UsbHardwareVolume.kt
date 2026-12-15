package com.hippo.ehviewer.ui.music

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.hippo.ehviewer.Settings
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
    private val save: (Int) -> Unit,
) {
    var current by mutableStateOf(original)
        private set
    val maxLevel get() = (max - min) / step
    val level get() = (current.coerceIn(min, max) - min) / step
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
        if (write(target)) {
            adjusted = true
            save(current)
        }
    }

    fun restore() {
        if (!adjusted && current != original && read() == current) write(original)
    }

    companion object {
        // USB streams can reopen on every track. Keep adjustments until the process exits.
        private val sessionVolumes = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Int>()

        private fun UsbDeviceConnection.volumeValue(index: Int, request: Int): Int? {
            val data = ByteArray(2)
            if (controlTransfer(0xa1, request, 0x200, index, data, 2, 200) != 2) return null
            return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        }

        fun open(usb: UsbDeviceConnection, device: UsbDevice, profile: UsbAudioProfile): UsbHardwareVolume? {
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
            val preference = Settings.musicDacVolume(device.vendorId, device.productId)
            val levels = usbVolumeLevels(min, max, step)
            if (levels.isEmpty()) return null
            val key = device.vendorId to device.productId
            val control = UsbHardwareVolume(usb, index, legacy, levels.first, levels.last, step, current) {
                sessionVolumes[key] = it
                preference.value = it
            }
            val requested = if (Settings.musicDacStartupVolume.value) {
                sessionVolumes[key] ?: (Settings.musicDacDefaultVolume.value * 256)
            } else {
                preference.value
            }
            val start = levels.startupVolume(requested)
            if (start != current) check(control.write(start)) { "DAC volume readback failed" }
            sessionVolumes[key] = start
            return control
        }
    }
}

// Keep the DAC's step alignment when clipping its range to -40..0 dB.
internal fun usbVolumeLevels(min: Int, max: Int, step: Int): IntProgression {
    val offset = (-40 * 256 - min).coerceAtLeast(0)
    val first = min + (offset + step - 1) / step * step
    return first..minOf(0, max) step step
}

internal fun IntProgression.startupVolume(saved: Int): Int = first + (saved.coerceIn(first, last) - first) / step * step
