package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes

/**
 * Pure-Kotlin port of `src/ble/protocols/cps.js` (Cycling Power Service 0x1818 / 0x2A63).
 */
object CpsCodec {
    const val DEFAULT_WHEEL_CIRCUMFERENCE_M: Double = 2.105
    const val WHEEL_TIME_RESOLUTION: Double = 2048.0
    const val CRANK_TIME_RESOLUTION: Double = 1024.0

    data class CyclingPowerMeasurement(
        val flags: Int,
        val power: Int,
        val pedalPowerBalance: Double? = null,
        val accumulatedTorque: Double? = null,
        val wheelRevolutions: Long? = null,
        val lastWheelEventTime: Int? = null,
        val crankRevolutions: Int? = null,
        val lastCrankEventTime: Int? = null,
        val speed: Double? = null,
        val speedKmh: Double? = null,
        val cadence: Int? = null,
    )

    fun decodeCyclingPowerMeasurement(raw: ByteArray): CyclingPowerMeasurement? {
        if (raw.size < 4) return null
        val flags = BleBytes.u16Le(raw, 0)
        val power = BleBytes.s16Le(raw, 2)
        var offset = 4
        var cut = false
        fun fits(bit: Int, size: Int): Boolean {
            if (cut || (flags and (1 shl bit)) == 0) return false
            cut = offset + size > raw.size
            return !cut
        }

        var balance: Double? = null
        var torque: Double? = null
        var wheelRevs: Long? = null
        var wheelTime: Int? = null
        var crankRevs: Int? = null
        var crankTime: Int? = null

        if (fits(0, 1)) { balance = BleBytes.u8(raw, offset) * 0.5; offset += 1 }
        if (fits(2, 2)) { torque = BleBytes.u16Le(raw, offset) / 32.0; offset += 2 }
        if (fits(4, 6)) {
            wheelRevs = BleBytes.u32Le(raw, offset)
            wheelTime = BleBytes.u16Le(raw, offset + 4)
            offset += 6
        }
        if (fits(5, 4)) {
            crankRevs = BleBytes.u16Le(raw, offset)
            crankTime = BleBytes.u16Le(raw, offset + 2)
            offset += 4
        }

        return CyclingPowerMeasurement(
            flags = flags,
            power = power,
            pedalPowerBalance = balance,
            accumulatedTorque = torque,
            wheelRevolutions = wheelRevs,
            lastWheelEventTime = wheelTime,
            crankRevolutions = crankRevs,
            lastCrankEventTime = crankTime,
        )
    }
}

class CyclingPowerDecoder(
    private val wheelCircumferenceM: Double = CpsCodec.DEFAULT_WHEEL_CIRCUMFERENCE_M,
    private val staleMs: Long = 3000L,
    private val maxCoastRepeats: Int = Int.MAX_VALUE,
) {
    private var prevWheelRevs: Long? = null
    private var prevWheelTime: Int? = null
    private var wheelStaleCount: Int = 0
    private var lastWheelAdvanceAt: Long = 0L
    private var lastSpeed: Double? = null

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
        lastSpeed = null
        prevCrankRevs = null
        prevCrankTime = null
        crankStaleCount = 0
        lastCrankAdvanceAt = 0L
        lastCadence = null
    }

    fun decode(raw: ByteArray, nowMs: Long): CpsCodec.CyclingPowerMeasurement? {
        val packet = CpsCodec.decodeCyclingPowerMeasurement(raw) ?: return null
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
                    val dtSec = dTicks / CpsCodec.WHEEL_TIME_RESOLUTION
                    val speedMps = (dRevs * wheelCircumferenceM) / dtSec
                    if (speedMps in 0.0..120.0) lastSpeed = speedMps
                    wheelStaleCount = 0
                    lastWheelAdvanceAt = nowMs
                } else {
                    wheelStaleCount += 1
                    if (wheelStaleCount >= maxCoastRepeats || (lastWheelAdvanceAt > 0L && nowMs - lastWheelAdvanceAt >= staleMs)) {
                        lastSpeed = 0.0
                    }
                }
            } else {
                lastWheelAdvanceAt = nowMs
            }
            prevWheelRevs = wRevs
            prevWheelTime = wTime
            lastSpeed?.let {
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
                    val dtSec = dTicks / CpsCodec.CRANK_TIME_RESOLUTION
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
