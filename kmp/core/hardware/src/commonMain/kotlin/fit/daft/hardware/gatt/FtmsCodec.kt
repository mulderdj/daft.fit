package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/ble/protocols/ftms.js` (Bluetooth SIG FTMS 0x1826).
 */
object FtmsCodec {
    object OpCode {
        const val REQUEST_CONTROL = 0x00
        const val RESET = 0x01
        const val SET_TARGET_SPEED = 0x02
        const val SET_TARGET_INCLINATION = 0x03
        const val SET_TARGET_RESISTANCE_LEVEL = 0x04
        const val SET_TARGET_POWER = 0x05
        const val SET_TARGET_HEART_RATE = 0x06
        const val START_OR_RESUME = 0x07
        const val STOP_OR_PAUSE = 0x08
        const val SET_INDOOR_BIKE_SIMULATION = 0x11
        const val SPIN_DOWN_CONTROL = 0x13
        const val RESPONSE_CODE = 0x80
    }

    object ResultCode {
        const val SUCCESS = 0x01
        const val OP_CODE_NOT_SUPPORTED = 0x02
        const val INVALID_PARAMETER = 0x03
        const val OPERATION_FAILED = 0x04
        const val CONTROL_NOT_PERMITTED = 0x05
    }

    object StatusCode {
        const val RESET = 0x01
        const val STOPPED_OR_PAUSED_BY_USER = 0x02
        const val STOPPED_BY_SAFETY_KEY = 0x03
        const val STARTED_OR_RESUMED_BY_USER = 0x04
        const val TARGET_SPEED_CHANGED = 0x05
        const val TARGET_INCLINE_CHANGED = 0x06
        const val TARGET_RESISTANCE_CHANGED = 0x07
        const val TARGET_POWER_CHANGED = 0x08
        const val INDOOR_BIKE_SIMULATION_CHANGED = 0x12
        const val WHEEL_CIRCUMFERENCE_CHANGED = 0x13
        const val SPIN_DOWN_STATUS = 0x14
        const val CONTROL_PERMISSION_LOST = 0xFF
    }

    data class NumericRange(
        val min: Double,
        val max: Double,
        val increment: Double,
    )

    data class IndoorBikeData(
        val flags: Int,
        val speed: Double? = null,
        val speedKmh: Double? = null,
        val averageSpeedKmh: Double? = null,
        val cadence: Double? = null,
        val averageCadence: Double? = null,
        val totalDistance: Int? = null,
        val resistanceLevel: Int? = null,
        val power: Int? = null,
        val averagePower: Int? = null,
        val totalEnergy: Int? = null,
        val energyPerHour: Int? = null,
        val energyPerMinute: Int? = null,
        val heartRate: Int? = null,
        val metabolicEquivalent: Double? = null,
        val elapsedTime: Int? = null,
        val remainingTime: Int? = null,
    )

    data class TreadmillData(
        val flags: Int,
        val speed: Double? = null,
        val speedKmh: Double? = null,
        val averageSpeedKmh: Double? = null,
        val distance: Int? = null,
        val inclination: Double? = null,
        val rampAngle: Double? = null,
        val elevationGain: Double? = null,
        val elevationLoss: Double? = null,
        val energy: Int? = null,
        val heartRate: Int? = null,
        val elapsedTime: Int? = null,
        val remainingTime: Int? = null,
        val beltForce: Int? = null,
        val power: Int? = null,
    )

    data class ControlPointResponse(
        val responseOpCode: Int,
        val requestOpCode: Int,
        val resultCode: Int,
        val ok: Boolean,
        val spinDownTargetLowKmh: Double? = null,
        val spinDownTargetHighKmh: Double? = null,
    )

    data class FitnessMachineStatus(
        val statusCode: Int,
        val targetPower: Int? = null,
        val targetResistance: Double? = null,
        val controlLost: Boolean? = null,
        val spinDownStatus: Int? = null,
    )

    private fun clamp(min: Double, max: Double, v: Double): Double = v.coerceIn(min, max)
    private fun clampInt(min: Int, max: Int, v: Int): Int = v.coerceIn(min, max)

    fun decodeIndoorBikeData(raw: ByteArray): IndoorBikeData {
        if (raw.size < 2) return IndoorBikeData(flags = 0)
        val flags = BleBytes.u16Le(raw, 0)
        var offset = 2
        var cut = false
        fun fits(bit: Int, size: Int): Boolean {
            if (cut || (flags and (1 shl bit)) == 0) return false
            cut = offset + size > raw.size
            return !cut
        }

        var speed: Double? = null
        var speedKmh: Double? = null
        var avgSpeedKmh: Double? = null
        var cadence: Double? = null
        var avgCadence: Double? = null
        var totalDistance: Int? = null
        var resistanceLevel: Int? = null
        var power: Int? = null
        var avgPower: Int? = null
        var totalEnergy: Int? = null
        var energyPerHour: Int? = null
        var energyPerMinute: Int? = null
        var heartRate: Int? = null
        var met: Double? = null
        var elapsedTime: Int? = null
        var remainingTime: Int? = null

        val moreData = (flags and 1) != 0
        if (!moreData) {
            if (offset + 2 > raw.size) {
                cut = true
            } else {
                val sk = BleBytes.u16Le(raw, offset) * 0.01
                speedKmh = sk
                speed = sk / 3.6
                offset += 2
            }
        }
        if (fits(1, 2)) { avgSpeedKmh = BleBytes.u16Le(raw, offset) * 0.01; offset += 2 }
        if (fits(2, 2)) { cadence = BleBytes.u16Le(raw, offset) * 0.5; offset += 2 }
        if (fits(3, 2)) { avgCadence = BleBytes.u16Le(raw, offset) * 0.5; offset += 2 }
        if (fits(4, 3)) { totalDistance = BleBytes.u24Le(raw, offset); offset += 3 }
        if (fits(5, 2)) { resistanceLevel = BleBytes.s16Le(raw, offset); offset += 2 }
        if (fits(6, 2)) { power = BleBytes.s16Le(raw, offset); offset += 2 }
        if (fits(7, 2)) { avgPower = BleBytes.s16Le(raw, offset); offset += 2 }
        if (fits(8, 5)) {
            val te = BleBytes.u16Le(raw, offset)
            val eh = BleBytes.u16Le(raw, offset + 2)
            val em = BleBytes.u8(raw, offset + 4)
            if (te != 0xFFFF) totalEnergy = te
            if (eh != 0xFFFF) energyPerHour = eh
            if (em != 0xFF) energyPerMinute = em
            offset += 5
        }
        if (fits(9, 1)) { heartRate = BleBytes.u8(raw, offset); offset += 1 }
        if (fits(10, 1)) { met = BleBytes.u8(raw, offset) * 0.1; offset += 1 }
        if (fits(11, 2)) { elapsedTime = BleBytes.u16Le(raw, offset); offset += 2 }
        if (fits(12, 2)) { remainingTime = BleBytes.u16Le(raw, offset); offset += 2 }

        return IndoorBikeData(
            flags = flags,
            speed = speed,
            speedKmh = speedKmh,
            averageSpeedKmh = avgSpeedKmh,
            cadence = cadence,
            averageCadence = avgCadence,
            totalDistance = totalDistance,
            resistanceLevel = resistanceLevel,
            power = power,
            averagePower = avgPower,
            totalEnergy = totalEnergy,
            energyPerHour = energyPerHour,
            energyPerMinute = energyPerMinute,
            heartRate = heartRate,
            metabolicEquivalent = met,
            elapsedTime = elapsedTime,
            remainingTime = remainingTime,
        )
    }

    fun decodeTreadmillData(raw: ByteArray): TreadmillData {
        if (raw.size < 2) return TreadmillData(flags = 0)
        val flags = BleBytes.u16Le(raw, 0)
        var offset = 2
        var cut = false
        fun fits(bit: Int, size: Int): Boolean {
            if (cut || (flags and (1 shl bit)) == 0) return false
            cut = offset + size > raw.size
            return !cut
        }

        var speed: Double? = null
        var speedKmh: Double? = null
        var avgSpeedKmh: Double? = null
        var distance: Int? = null
        var inclination: Double? = null
        var rampAngle: Double? = null
        var elevationGain: Double? = null
        var elevationLoss: Double? = null
        var energy: Int? = null
        var heartRate: Int? = null
        var elapsedTime: Int? = null
        var remainingTime: Int? = null
        var beltForce: Int? = null
        var power: Int? = null

        if ((flags and 1) == 0) {
            if (offset + 2 > raw.size) {
                cut = true
            } else {
                val sk = BleBytes.u16Le(raw, offset) * 0.01
                speedKmh = sk
                speed = sk / 3.6
                offset += 2
            }
        }
        if (fits(1, 2)) { avgSpeedKmh = BleBytes.u16Le(raw, offset) * 0.01; offset += 2 }
        if (fits(2, 3)) { distance = BleBytes.u24Le(raw, offset); offset += 3 }
        if (fits(3, 4)) {
            val inc = BleBytes.s16Le(raw, offset)
            val ramp = BleBytes.s16Le(raw, offset + 2)
            if (inc != 0x7FFF) inclination = inc * 0.1
            if (ramp != 0x7FFF) rampAngle = ramp * 0.1
            offset += 4
        }
        if (fits(4, 4)) {
            elevationGain = BleBytes.u16Le(raw, offset) * 0.1
            elevationLoss = BleBytes.u16Le(raw, offset + 2) * 0.1
            offset += 4
        }
        if (fits(5, 1)) offset += 1
        if (fits(6, 1)) offset += 1
        if (fits(7, 5)) {
            val te = BleBytes.u16Le(raw, offset)
            if (te != 0xFFFF) energy = te
            offset += 5
        }
        if (fits(8, 1)) { heartRate = BleBytes.u8(raw, offset); offset += 1 }
        if (fits(9, 1)) offset += 1
        if (fits(10, 2)) { elapsedTime = BleBytes.u16Le(raw, offset); offset += 2 }
        if (fits(11, 2)) { remainingTime = BleBytes.u16Le(raw, offset); offset += 2 }
        if (fits(12, 4)) {
            beltForce = BleBytes.s16Le(raw, offset)
            val w = BleBytes.s16Le(raw, offset + 2)
            if (w != 0x7FFF && w >= 0) power = w
            offset += 4
        }

        return TreadmillData(
            flags = flags,
            speed = speed,
            speedKmh = speedKmh,
            averageSpeedKmh = avgSpeedKmh,
            distance = distance,
            inclination = inclination,
            rampAngle = rampAngle,
            elevationGain = elevationGain,
            elevationLoss = elevationLoss,
            energy = energy,
            heartRate = heartRate,
            elapsedTime = elapsedTime,
            remainingTime = remainingTime,
            beltForce = beltForce,
            power = power,
        )
    }

    fun encodeRequestControl(): ByteArray = byteArrayOf(OpCode.REQUEST_CONTROL.toByte())

    fun encodeReset(): ByteArray = byteArrayOf(OpCode.RESET.toByte())

    fun encodeStartOrResume(): ByteArray = byteArrayOf(OpCode.START_OR_RESUME.toByte())

    fun encodeStopOrPause(action: String = "stop"): ByteArray =
        byteArrayOf(OpCode.STOP_OR_PAUSE.toByte(), if (action == "pause") 0x02 else 0x01)

    /**
     * FTMS 4.16.2.19 Spin Down Control (0x13): 0x01 = Start, 0x02 = Ignore.
     */
    fun encodeSpinDownControl(start: Boolean): ByteArray =
        byteArrayOf(OpCode.SPIN_DOWN_CONTROL.toByte(), if (start) 0x01 else 0x02)

    fun encodeTargetResistance(
        level: Double,
        signed16: Boolean = false,
        min: Double? = null,
        max: Double? = null,
    ): ByteArray {
        val clean = if (level.isFinite()) level else 0.0
        if (signed16) {
            val lo = min ?: -3276.8
            val hi = max ?: 3276.7
            val raw = clampInt(-32768, 32767, jsRoundInt(clamp(lo, hi, clean) * 10.0))
            val out = ByteArray(3)
            out[0] = OpCode.SET_TARGET_RESISTANCE_LEVEL.toByte()
            BleBytes.writeS16Le(out, 1, raw)
            return out
        }
        val lo = min ?: 0.0
        val hi = max ?: 25.5
        val raw = clampInt(0, 255, jsRoundInt(clamp(lo, hi, clean) * 10.0))
        return byteArrayOf(OpCode.SET_TARGET_RESISTANCE_LEVEL.toByte(), raw.toByte())
    }

    fun encodeResistancePercent(percent: Double, range: NumericRange? = null): ByteArray {
        val pct = clamp(0.0, 100.0, max(0.0, if (percent.isFinite()) percent else 0.0))
        if (range != null && range.min.isFinite() && range.max.isFinite() && range.max > range.min) {
            val mapped = range.min + (pct / 100.0) * (range.max - range.min)
            val needsSigned16 = range.min < 0.0 || range.max > 25.5
            return encodeTargetResistance(mapped, signed16 = needsSigned16, min = range.min, max = range.max)
        }
        return encodeTargetResistance((pct / 100.0) * 20.0, signed16 = false, min = 0.0, max = 25.5)
    }

    fun encodeTargetPower(watts: Double, range: NumericRange? = null): ByteArray {
        val min = range?.min ?: 0.0
        val max = range?.max ?: 4000.0
        val clean = if (watts.isFinite()) watts else 0.0
        val clamped = clampInt(-32768, 32767, jsRoundInt(clamp(min, max, clean)))
        val out = ByteArray(3)
        out[0] = OpCode.SET_TARGET_POWER.toByte()
        BleBytes.writeS16Le(out, 1, clamped)
        return out
    }

    fun encodeIndoorBikeSimulation(
        windSpeed: Double = 0.0,
        grade: Double = 0.0,
        crr: Double = 0.004,
        cw: Double = 0.51,
    ): ByteArray {
        val ws = if (windSpeed.isFinite()) windSpeed else 0.0
        val gr = if (grade.isFinite()) grade else 0.0
        val cr = if (crr.isFinite()) crr else 0.004
        val coeff = if (cw.isFinite()) cw else 0.51

        val rawWind = clampInt(-32768, 32767, jsRoundInt(ws * 1000.0))
        val rawGrade = clampInt(-32768, 32767, jsRoundInt(gr * 100.0))
        val rawCrr = clampInt(0, 255, jsRoundInt(cr * 10000.0))
        val rawCw = clampInt(0, 255, jsRoundInt(coeff * 100.0))

        val out = ByteArray(7)
        out[0] = OpCode.SET_INDOOR_BIKE_SIMULATION.toByte()
        BleBytes.writeS16Le(out, 1, rawWind)
        BleBytes.writeS16Le(out, 3, rawGrade)
        out[5] = rawCrr.toByte()
        out[6] = rawCw.toByte()
        return out
    }

    fun encodeTargetSpeed(mps: Double, range: NumericRange? = null): ByteArray {
        val kmh = if (mps.isFinite()) mps * 3.6 else 0.0
        val min = range?.min ?: 0.0
        val max = range?.max ?: 25.0
        val raw = clampInt(0, 65535, jsRoundInt(clamp(min, max, kmh) * 100.0))
        val out = ByteArray(3)
        out[0] = OpCode.SET_TARGET_SPEED.toByte()
        BleBytes.writeU16Le(out, 1, raw)
        return out
    }

    fun encodeTargetInclination(percent: Double, range: NumericRange? = null): ByteArray {
        val clean = if (percent.isFinite()) percent else 0.0
        val min = range?.min ?: -3.0
        val max = range?.max ?: 15.0
        val raw = clampInt(-32768, 32767, jsRoundInt(clamp(min, max, clean) * 10.0))
        val out = ByteArray(3)
        out[0] = OpCode.SET_TARGET_INCLINATION.toByte()
        BleBytes.writeS16Le(out, 1, raw)
        return out
    }

    fun decodeControlPointResponse(raw: ByteArray): ControlPointResponse? {
        if (raw.size < 3) return null
        val respOp = BleBytes.u8(raw, 0)
        if (respOp != OpCode.RESPONSE_CODE) return null
        val reqOp = BleBytes.u8(raw, 1)
        val resCode = BleBytes.u8(raw, 2)
        val lowKmh = if (reqOp == OpCode.SPIN_DOWN_CONTROL && raw.size >= 7) {
            BleBytes.u16Le(raw, 3) * 0.01
        } else {
            null
        }
        val highKmh = if (reqOp == OpCode.SPIN_DOWN_CONTROL && raw.size >= 7) {
            BleBytes.u16Le(raw, 5) * 0.01
        } else {
            null
        }
        return ControlPointResponse(
            responseOpCode = respOp,
            requestOpCode = reqOp,
            resultCode = resCode,
            ok = resCode == ResultCode.SUCCESS,
            spinDownTargetLowKmh = lowKmh,
            spinDownTargetHighKmh = highKmh,
        )
    }

    fun decodeFitnessMachineStatus(raw: ByteArray): FitnessMachineStatus? {
        if (raw.isEmpty()) return null
        val code = BleBytes.u8(raw, 0)
        return when {
            code == StatusCode.TARGET_POWER_CHANGED && raw.size >= 3 ->
                FitnessMachineStatus(code, targetPower = BleBytes.s16Le(raw, 1))
            code == StatusCode.TARGET_RESISTANCE_CHANGED && raw.size >= 2 ->
                FitnessMachineStatus(
                    code,
                    targetResistance = if (raw.size >= 3) BleBytes.s16Le(raw, 1) * 0.1 else BleBytes.u8(raw, 1) * 0.1,
                )
            code == StatusCode.SPIN_DOWN_STATUS && raw.size >= 2 ->
                FitnessMachineStatus(code, spinDownStatus = BleBytes.u8(raw, 1))
            code == StatusCode.CONTROL_PERMISSION_LOST ->
                FitnessMachineStatus(code, controlLost = true)
            else -> FitnessMachineStatus(code)
        }
    }

    fun decodeSupportedPowerRange(raw: ByteArray): NumericRange? {
        if (raw.size < 6) return null
        return NumericRange(
            min = BleBytes.s16Le(raw, 0).toDouble(),
            max = BleBytes.s16Le(raw, 2).toDouble(),
            increment = BleBytes.u16Le(raw, 4).toDouble(),
        )
    }

    fun decodeSupportedResistanceRange(raw: ByteArray): NumericRange? {
        if (raw.size < 6) return null
        return NumericRange(
            min = BleBytes.s16Le(raw, 0) * 0.1,
            max = BleBytes.s16Le(raw, 2) * 0.1,
            increment = BleBytes.u16Le(raw, 4) * 0.1,
        )
    }

    fun decodeSupportedSpeedRange(raw: ByteArray): NumericRange? {
        if (raw.size < 6) return null
        return NumericRange(
            min = BleBytes.u16Le(raw, 0) * 0.01,
            max = BleBytes.u16Le(raw, 2) * 0.01,
            increment = BleBytes.u16Le(raw, 4) * 0.01,
        )
    }

    fun decodeSupportedInclinationRange(raw: ByteArray): NumericRange? {
        if (raw.size < 6) return null
        return NumericRange(
            min = BleBytes.s16Le(raw, 0) * 0.1,
            max = BleBytes.s16Le(raw, 2) * 0.1,
            increment = BleBytes.u16Le(raw, 4) * 0.1,
        )
    }
}
