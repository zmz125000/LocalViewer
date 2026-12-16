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

    fun restoreDop() {
        if (original != 0) restoreDopVolume(original, ::read, ::write)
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

        // Attenuating the PCM carrier can destroy the DoP markers before detection.
        // Temporary unity gain leaves the saved PCM volume unchanged.
        fun openDop(usb: UsbDeviceConnection, profile: UsbAudioProfile): UsbHardwareVolume? {
            val unit = profile.volumeUnit ?: return null
            val volume = checkNotNull(connect(usb, profile, unit) {}) { "Cannot read DoP master volume" }
            check(volume.max == 0) { "DAC cannot provide 0 dB for DoP" }
            establishDopUnity(volume.original, volume::read, volume::write, Thread::sleep)
            return volume
        }

        fun open(usb: UsbDeviceConnection, device: UsbDevice, profile: UsbAudioProfile): UsbHardwareVolume? {
            val unit = profile.volumeUnit ?: return null
            val key = device.vendorId to device.productId
            val preference = Settings.musicDacVolume(device.vendorId, device.productId)
            val reset = Settings.musicDacStartupVolume.value
            if (!reset) sessionVolumes.remove(key)
            val session = sessionVolumes[key]
            val firstReset = reset && session == null
            val requested = if (reset) session ?: (Settings.musicDacDefaultVolume.value * 256) else preference.value

            // Some devices expose the Feature Unit only after the streaming interface settles.
            // Keep the first audio buffer out of the DAC until the reset is confirmed.
            var control: UsbHardwareVolume? = null
            val start = establishUsbVolume(firstReset, Thread::sleep) { verifying ->
                val volume = control ?: connect(usb, profile, unit) {
                    if (reset) sessionVolumes[key] = it
                    preference.value = it
                }?.also { control = it } ?: return@establishUsbVolume null
                val target = (volume.min..volume.max step volume.step).startupVolume(requested)
                val actual = volume.read() ?: return@establishUsbVolume null
                if (actual == target) {
                    volume.current = actual
                } else if (!volume.write(target) || verifying) {
                    return@establishUsbVolume null
                }
                target
            }
            if (start == null) {
                check(control == null && !reset) { "DAC startup volume unavailable or readback failed" }
                return null
            }
            if (reset) sessionVolumes[key] = start
            return control
        }

        private fun connect(usb: UsbDeviceConnection, profile: UsbAudioProfile, unit: Int, save: (Int) -> Unit): UsbHardwareVolume? {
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
            val levels = usbVolumeLevels(min, max, step)
            if (levels.isEmpty()) return null
            return UsbHardwareVolume(usb, index, legacy, levels.first, levels.last, step, current, save)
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

// Require a second successful read after the first reset, since DAC startup can overwrite SET_CUR.
internal fun establishUsbVolume(firstReset: Boolean, waitMs: (Long) -> Unit, apply: (verifying: Boolean) -> Int?): Int? {
    var previous: Int? = null
    repeat(if (firstReset) 6 else 3) { attempt ->
        if (attempt > 0) waitMs(if (firstReset) 100L else 40L)
        val volume = apply(previous != null)
        if (volume != null && (!firstReset || previous == volume)) return volume
        previous = volume
    }
    return null
}

internal fun establishDopUnity(original: Int, read: () -> Int?, write: (Int) -> Boolean, waitMs: (Long) -> Unit) {
    try {
        if (original != 0) check(write(0)) { "Cannot set DoP master volume" }
        waitMs(100)
        check(read() == 0) { "DoP requires a stable 0 dB carrier" }
    } catch (e: Exception) {
        if (original != 0) runCatching { write(original) }
        throw e
    }
}

// Do not overwrite a level changed independently at the DAC during playback.
internal fun restoreDopVolume(original: Int, read: () -> Int?, write: (Int) -> Boolean) {
    repeat(3) {
        val level = read() ?: return@repeat
        if (level != 0 || write(original)) return
    }
    error("Cannot verify restoration of USB master volume")
}
