package com.hippo.ehviewer.ui.music

internal data class UsbPowerDomain(val id: Int, val recoverD1: Int, val recoverD2: Int)

internal data class UsbCaptureClock(val stream: Int, val alternate: Int, val endpoint: Int, val capacity: Int, val frameBytes: Int, val cluster: Int)

internal data class UsbLegacyRates(val rates: List<Int>, val continuous: Boolean, val programmable: Boolean) {
    fun accepts(rate: Int) = if (continuous) rate in rates.first()..rates.last() else rate in rates
}

/** PCM Type I alternate setting. UAC3 stores the channel count in a separate cluster. */
internal data class UsbAudioProfile(
    val control: Int,
    val stream: Int,
    val alternate: Int,
    val clock: Int,
    val selectors: Map<Int, List<Int>>,
    val cluster: Int,
    val slot: Int,
    val bits: Int,
    val endpoint: Int,
    val interval: Int,
    val capacity: Int,
    val feedback: Int,
    val feedbackSize: Int,
    val power: UsbPowerDomain?,
    val basic: Boolean,
    val rawDsd: Boolean,
    val legacy: UsbLegacyRates? = null,
    val validity: Set<Int> = emptySet(),
    val volumeUnit: Int? = null,
    val implicit: UsbCaptureClock? = null,
)

internal fun isUsbAudioProtocol(protocol: Int) = protocol == 0 || protocol == 0x20 || protocol == 0x30

internal fun usbAudioProfiles(raw: ByteArray): List<UsbAudioProfile> {
    val descriptors = mutableListOf<ByteArray>()
    var offset = 0
    fun ByteArray.u(i: Int) = this[i].toInt() and 255
    fun ByteArray.word(i: Int) = u(i) or (u(i + 1) shl 8)
    while (offset < raw.size) {
        val size = raw.u(offset)
        if (size < 2 || size > raw.size - offset) return emptyList()
        if (raw.u(offset + 1) == 2 && descriptors.any { it.u(1) == 2 }) break
        descriptors += raw.copyOfRange(offset, offset + size)
        offset += size
    }
    val profiles = mutableListOf<UsbAudioProfile>()
    val basicControls = descriptors.filter {
        it.size >= 8 && it.u(1) == 11 && it.u(4) == 1 && it.u(5) in 0x20..0x26 && it.u(6) == 0x30
    }.map { it.u(2) }
    val domains = mutableMapOf<Int, UsbPowerDomain>()
    val clocks = mutableMapOf<Int, Int>()
    var selectors = emptyMap<Int, List<Int>>()
    var control = -1
    var protocol = -1
    var validity = emptySet<Int>()
    var volumeUnits = emptyMap<Int, Int>()
    val captures = mutableListOf<Pair<UsbAudioProfile, Boolean>>()
    val async = mutableMapOf<UsbAudioProfile, Int>()
    val interfaces = descriptors.indices.filter { descriptors[it].u(1) == 4 } + descriptors.size
    for ((start, end) in interfaces.zipWithNext()) {
        val iface = descriptors[start]
        if (iface.size < 9 || iface.u(5) != 1 || !isUsbAudioProtocol(iface.u(7))) continue
        val v1 = iface.u(7) == 0
        val v3 = iface.u(7) == 0x30
        val body = descriptors.subList(start + 1, end)
        val cs = body.filter { it.u(1) == 0x24 && it.size >= 4 }
        if (iface.u(6) == 1) {
            control = iface.u(2)
            protocol = iface.u(7)
            // Only a writable master volume directly connected to the playback terminal.
            volumeUnits = cs.mapNotNull { unit ->
                if (unit.u(2) != 6 || unit.size < 8) return@mapNotNull null
                val writable = when {
                    v1 -> unit.u(5) > 0 && unit.u(6) and 2 != 0
                    v3 -> unit.size >= 11 && unit.u(5) and 12 == 12
                    else -> unit.size >= 10 && unit.u(5) and 12 == 12
                }
                if (writable) unit.u(4) to unit.u(3) else null
            }.toMap()
            validity = cs.filter { !v1 && it.u(2) == (if (v3) 11 else 10) && it.size >= 8 && it.u(5) and 4 != 0 }
                .map { it.u(3) }.toSet()
            clocks.clear()
            domains.clear()
            selectors = cs.mapNotNull { desc ->
                if (desc.u(2) != (if (v3) 12 else 11) || desc.size < 6) return@mapNotNull null
                val pins = desc.u(4)
                if (pins !in 1..(desc.size - 5)) return@mapNotNull null
                desc.u(3) to List(pins) { desc.u(5 + it) }
            }.toMap()
            for (desc in cs) {
                if (v3 && desc.u(2) == 16 && desc.size >= 11 && desc.u(8) <= desc.size - 11) {
                    val power = UsbPowerDomain(desc.u(3), desc.word(4), desc.word(6))
                    repeat(desc.u(8)) { domains[desc.u(9 + it)] = power }
                }
                if (desc.u(2) == 2 && desc.size >= 8) clocks[desc.u(3)] = desc.u(7)
                if (desc.u(2) == 3 && desc.size >= 9) clocks[desc.u(3)] = desc.u(8)
            }
            continue
        }
        if (control < 0 || protocol != iface.u(7) || iface.u(6) != 2 || iface.u(3) == 0) continue
        val endpoints = body.filter { it.u(1) == 5 && it.size >= 7 && it.u(3) and 3 == 1 }
        val playback = endpoints.firstOrNull { it.u(2) in 1..15 && it.u(3) and 0x30 == 0 }
        val out = playback ?: endpoints.firstOrNull { it.u(2) in 129..143 && it.u(3) and 0x30 in listOf(0, 0x20) } ?: continue
        val sync = if (out.size >= 9) out.u(8) else 0
        val feedback = endpoints.firstOrNull {
            it.u(2) in 129..143 && (it.u(3) and 0x30 == 0x10 || (v1 && it.u(2) == sync && it.word(4) in 3..4))
        }
        if (feedback != null && feedback.word(4) !in 3..4) continue
        if (out.u(6) !in 1..4 || out.word(4) !in 1..1024) continue
        val basic = v3 && control in basicControls
        val header = cs.firstOrNull { it.u(2) == 1 }
        val terminal = header?.u(3)
        val clock = if (basic) {
            9
        } else if (v1) {
            0
        } else {
            clocks[terminal] ?: continue
        }
        val power = if (basic) UsbPowerDomain(10, 600, 6000) else domains[terminal]
        val cluster: Int
        val slot: Int
        val bits: Int
        var rawDsd = false
        var legacy: UsbLegacyRates? = null
        if (basic) {
            // UAC3 Basic Audio Device Definition uses fixed 48 kHz packet sizes.
            slot = when (out.word(4)) {
                192, 196 -> 2
                288, 294 -> 3
                else -> continue
            }
            bits = slot * 8
            cluster = 0
        } else if (header == null) {
            continue
        } else if (v1) {
            if (header.size < 7 || header.word(5) != 1 || playback == null) continue
            val fmt = cs.firstOrNull { it.u(2) == 2 && it.size >= 11 && it.u(3) == 1 && it.u(4) == 2 } ?: continue
            val count = fmt.u(7)
            val entries = if (count == 0) 2 else count
            if (fmt.size < 8 + entries * 3) continue
            val rates = List(entries) { fmt.word(8 + it * 3) or (fmt.u(10 + it * 3) shl 16) }
            val programmable = body.any { it.size >= 4 && it.u(1) == 0x25 && it.u(2) == 1 && it.u(3) and 1 != 0 }
            legacy = UsbLegacyRates(rates, count == 0, programmable)
            cluster = 0
            slot = fmt.u(5)
            bits = fmt.u(6)
        } else if (v3) {
            if (header.size < 23 || header.u(10) and 1 == 0) continue
            cluster = header.word(8)
            if (cluster == 0) continue
            slot = header.u(18)
            bits = header.u(19)
        } else {
            if (header.size < 16 || header.u(5) != 1 || header.u(10) != 2) continue
            // UAC2 Type I RAW_DATA alone does not specify the wire format.
            rawDsd = header.word(6) == 0 && header.word(8) == 0x8000
            if (!rawDsd && header.u(6) and 1 == 0) continue
            val fmt = cs.firstOrNull { it.u(2) == 2 && it.size >= 6 && it.u(3) == 1 } ?: continue
            cluster = 0
            slot = fmt.u(4)
            bits = fmt.u(5)
        }
        if (slot !in 2..4 || bits !in 16..slot * 8) continue
        val profile = UsbAudioProfile(
            control, iface.u(2), iface.u(3), clock, selectors, cluster, slot, bits,
            out.u(2), out.u(6), out.word(4), feedback?.u(2) ?: 0, feedback?.word(4) ?: 0, power, basic, rawDsd, legacy, validity, volumeUnits[terminal],
        )
        if (playback == null) {
            if (!rawDsd && clock != 0) captures += profile to (out.u(3) and 0x30 == 0x20)
        } else {
            profiles += profile
            if (out.u(3) and 12 == 4 && feedback == null) async[profile] = sync
        }
    }
    return profiles.mapNotNull { profile ->
        val sync = async[profile] ?: return@mapNotNull profile
        // Never infer a clock from an arbitrary microphone. Require a declared
        // sync endpoint or implicit-feedback usage and the same clock domain.
        val capture = captures.filter { (other, implicit) ->
            other.control == profile.control && other.stream != profile.stream && other.clock == profile.clock &&
                other.interval == profile.interval && (if (sync != 0) other.endpoint == sync else implicit)
        }.minByOrNull { it.first.slot }?.first ?: return@mapNotNull null
        profile.copy(implicit = UsbCaptureClock(capture.stream, capture.alternate, capture.endpoint, capture.capacity, capture.slot * 2, capture.cluster))
    }
}
