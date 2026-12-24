package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/csc.js` (CSC 0x1816 / 0x2A5B).
 */
object CscCodec {
    const val CSC_TIME_RESOLUTION: Double = 1024.0
    const val DEFAULT_WHEEL_CIRCUMFERENCE_M: Double = CpsCodec.DEFAULT_WHEEL_CIRCUMFERENCE_M

    data class CscMeasurement(
        val flags: Int,
        val wheelRevolutions: Long? = null,
        val lastWheelEventTime: Int? = null,
        val crankRevolutions: Int? = null,
        val lastCrankEventTime: Int? = null,
        val speed: Double? = null,
        val speedKmh: Double? = null,
        val cadence: Int? = null,
    )

    fun decodeCscMeasurement(raw: ByteArray): CscMeasurement? {
        if (raw.isEmpty()) return null
        val flags = BleBytes.u8(raw, 0)
        var offset = 1
        var wheelRevs: Long? = null
        var wheelTime: Int? = null
        var crankRevs: Int? = null
        var crankTime: Int? = null

        if ((flags and 0x01) != 0) {
            if (offset + 6 > raw.size) return CscMeasurement(flags = flags)
            wheelRevs = BleBytes.u32Le(raw, offset)
            wheelTime = BleBytes.u16Le(raw, offset + 4)
            offset += 6
        }
        if ((flags and 0x02) != 0 && offset + 4 <= raw.size) {
            crankRevs = BleBytes.u16Le(raw, offset)
            crankTime = BleBytes.u16Le(raw, offset + 2)
        }
        return CscMeasurement(
            flags = flags,
            wheelRevolutions = wheelRevs,
            lastWheelEventTime = wheelTime,
            crankRevolutions = crankRevs,
            lastCrankEventTime = crankTime,
        )
    }
}

class CscDecoder(
    private val wheelCircumferenceM: Double = CscCodec.DEFAULT_WHEEL_CIRCUMFERENCE_M,
    private val staleMs: Long = 3000L,
    private val maxCoastRepeats: Int = Int.MAX_VALUE,
) {
    private var prevWheelRevs: Long? = null
    private var prevWheelTime: Int? = null
    private var wheelStaleCount: Int = 0
    private var lastWheelAdvanceAt: Long = 0L
    private var lastSpeedMps: Double? = null

    private var prevCrankRevs: Int? = null
    private var prevCrankTime: Int? = null
    private var crankStaleCount: Int = 0
    private var lastCrankAdvanceAt: Long = 0L
    private var lastCadence: Int? = null

    fun reset() {
        prevWheelRevs = null
        prevWheelTime = null
        wheelStaleCount = 0
        lastWheelAdvanceAt = 0L
        lastSpeedMps = null
        prevCrankRevs = null
        prevCrankTime = null
        crankStaleCount = 0
        lastCrankAdvanceAt = 0L
        lastCadence = null
    }

    fun decode(raw: ByteArray, nowMs: Long): CscCodec.CscMeasurement? {
        val packet = CscCodec.decodeCscMeasurement(raw) ?: return null
        var speed: Double? = null
        var speedKmh: Double? = null
        var cadence: Int? = null

        val wRevs = packet.wheelRevolutions
        val wTime = packet.lastWheelEventTime
        if (wRevs != null && wTime != null) {
            val pwr = prevWheelRevs
            val pwt = prevWheelTime
            if (pwr != null && pwt != null) {
                val dRevs = BleBytes.unsignedDelta(wRevs, pwr, BleBytes.UINT32_MOD)
                val dTicks = BleBytes.unsignedDelta(wTime.toLong(), pwt.toLong(), BleBytes.UINT16_MOD)
                if (dRevs > 0L && dTicks > 0L) {
                    val dtSec = dTicks / CscCodec.CSC_TIME_RESOLUTION
                    val speedMps = (dRevs * wheelCircumferenceM) / dtSec
                    if (speedMps in 0.0..120.0) lastSpeedMps = speedMps
                    wheelStaleCount = 0
                    lastWheelAdvanceAt = nowMs
                } else {
                    wheelStaleCount += 1
                    if (wheelStaleCount >= maxCoastRepeats || (lastWheelAdvanceAt > 0L && nowMs - lastWheelAdvanceAt >= staleMs)) {
                        lastSpeedMps = 0.0
                    }
                }
            } else {
                lastWheelAdvanceAt = nowMs
            }
            prevWheelRevs = wRevs
            prevWheelTime = wTime
            lastSpeedMps?.let {
                speed = it
                speedKmh = it * 3.6
            }
        }

        val cRevs = packet.crankRevolutions
        val cTime = packet.lastCrankEventTime
        if (cRevs != null && cTime != null) {
            val pcr = prevCrankRevs
            val pct = prevCrankTime
            if (pcr != null && pct != null) {
                val dRevs = BleBytes.unsignedDelta(cRevs.toLong(), pcr.toLong(), BleBytes.UINT16_MOD)
                val dTicks = BleBytes.unsignedDelta(cTime.toLong(), pct.toLong(), BleBytes.UINT16_MOD)
                if (dRevs > 0L && dTicks > 0L) {
                    val dtSec = dTicks / CscCodec.CSC_TIME_RESOLUTION
                    val rpm = jsRoundInt((dRevs / dtSec) * 60.0)
                    if (rpm in 0..255) lastCadence = rpm
                    crankStaleCount = 0
                    lastCrankAdvanceAt = nowMs
                } else {
                    crankStaleCount += 1
                    if (crankStaleCount >= maxCoastRepeats || (lastCrankAdvanceAt > 0L && nowMs - lastCrankAdvanceAt >= staleMs)) {
                        lastCadence = 0
                    }
                }
            } else {
                lastCrankAdvanceAt = nowMs
            }
            prevCrankRevs = cRevs
            prevCrankTime = cTime
            cadence = lastCadence
        }

        return packet.copy(speed = speed, speedKmh = speedKmh, cadence = cadence)
    }
}
