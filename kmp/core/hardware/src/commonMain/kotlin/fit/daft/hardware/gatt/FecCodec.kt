package fit.daft.hardware.gatt

import fit.daft.domain.math.jsRoundInt
import fit.daft.hardware.ble.BleBytes
import kotlin.math.max

/**
 * Pure-Kotlin port of `src/ble/protocols/fec.js` (Tacx ANT+ FE-C over BLE `6e40fec1-...`).
 */
object FecCodec {
    const val FEC_SYNC = 0xA4
    const val FEC_PAYLOAD_LENGTH = 0x09
    const val FEC_MSG_BROADCAST = 0x4E
    const val FEC_MSG_ACKNOWLEDGED = 0x4F
    const val FEC_DEFAULT_CHANNEL = 0x05

    object DataPage {
        const val GENERAL_FE_DATA = 0x10
        const val SPECIFIC_TRAINER_DATA = 0x19
        const val BASIC_RESISTANCE = 0x30
        const val TARGET_POWER = 0x31
        const val WIND_RESISTANCE = 0x32
        const val TRACK_RESISTANCE = 0x33
        const val USER_CONFIG = 0x37
    }

    data class FecFrame(
        val page: Int,
        val channel: Int,
        val msgId: Int,
        val speed: Double? = null,
        val speedKmh: Double? = null,
        val heartRate: Int? = null,
        val distance: Int? = null,
        val elapsedTime: Double? = null,
        val cadence: Int? = null,
        val power: Int? = null,
        val accumulatedPower: Int? = null,
        val eventCount: Int? = null,
    )

    fun computeFecChecksum(data: ByteArray, endExclusive: Int = data.size): Int {
        var xorSum = 0
        for (i in 0 until endExclusive) {
            xorSum = xorSum xor (data[i].toInt() and 0xFF)
        }
        return xorSum and 0xFF
    }

    fun wrapFecFrame(
        pageBytes: ByteArray,
        msgId: Int = FEC_MSG_ACKNOWLEDGED,
        channel: Int = FEC_DEFAULT_CHANNEL,
    ): ByteArray {
        val frame = ByteArray(13)
        frame[0] = FEC_SYNC.toByte()
        frame[1] = FEC_PAYLOAD_LENGTH.toByte()
        frame[2] = (msgId and 0xFF).toByte()
        frame[3] = (channel and 0xFF).toByte()
        for (i in 0 until 8) {
            frame[4 + i] = if (i < pageBytes.size) pageBytes[i] else 0xFF.toByte()
        }
        frame[12] = computeFecChecksum(frame, 12).toByte()
        return frame
    }

    fun decodeFecFrame(raw: ByteArray): FecFrame? {
        val pageOffset: Int
        val channel: Int
        val msgId: Int

        if (raw.size >= 13 && BleBytes.u8(raw, 0) == FEC_SYNC) {
            if (BleBytes.u8(raw, 1) != FEC_PAYLOAD_LENGTH) return null
            msgId = BleBytes.u8(raw, 2)
            channel = BleBytes.u8(raw, 3)
            if (computeFecChecksum(raw, 12) != BleBytes.u8(raw, 12)) return null
            pageOffset = 4
        } else if (raw.size == 8) {
            pageOffset = 0
            channel = FEC_DEFAULT_CHANNEL
            msgId = FEC_MSG_BROADCAST
        } else {
            return null
        }

        if (pageOffset + 8 > raw.size) return null
        val page = BleBytes.u8(raw, pageOffset)

        return when (page) {
            DataPage.GENERAL_FE_DATA -> {
                val elapsed = BleBytes.u8(raw, pageOffset + 2) * 0.25
                val dist = BleBytes.u8(raw, pageOffset + 3)
                val speedRaw = BleBytes.u16Le(raw, pageOffset + 4)
                val hrRaw = BleBytes.u8(raw, pageOffset + 6)
                val speedMps = if (speedRaw != 0xFFFF) speedRaw * 0.001 else null
                FecFrame(
                    page = page,
                    channel = channel,
                    msgId = msgId,
                    elapsedTime = elapsed,
                    distance = dist,
                    speed = speedMps,
                    speedKmh = speedMps?.let { it * 3.6 },
                    heartRate = if (hrRaw != 0xFF) hrRaw else null,
                )
            }
            DataPage.SPECIFIC_TRAINER_DATA -> {
                val eventCount = BleBytes.u8(raw, pageOffset + 1)
                val cadenceRaw = BleBytes.u8(raw, pageOffset + 2)
                val accPower = BleBytes.u16Le(raw, pageOffset + 3)
                val powerLsb = BleBytes.u8(raw, pageOffset + 5)
                val powerMsbAndStatus = BleBytes.u8(raw, pageOffset + 6)
                val instPower = powerLsb or ((powerMsbAndStatus and 0x0F) shl 8)
                FecFrame(
                    page = page,
                    channel = channel,
                    msgId = msgId,
                    eventCount = eventCount,
                    accumulatedPower = accPower,
                    cadence = if (cadenceRaw != 0xFF) cadenceRaw else null,
                    power = if (instPower != 0xFFF) instPower else null,
                )
            }
            else -> FecFrame(page = page, channel = channel, msgId = msgId)
        }
    }

    fun encodeFecBasicResistance(resistancePercent: Double, channel: Int = FEC_DEFAULT_CHANNEL): ByteArray {
        val pct = max(0.0, if (resistancePercent.isFinite()) resistancePercent else 0.0).coerceIn(0.0, 100.0)
        val raw = jsRoundInt(pct * 2.0).coerceIn(0, 200)
        return wrapFecFrame(
            byteArrayOf(
                DataPage.BASIC_RESISTANCE.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                raw.toByte(),
            ),
            channel = channel,
        )
    }

    fun encodeFecTargetPower(watts: Double, channel: Int = FEC_DEFAULT_CHANNEL): ByteArray {
        val clean = (if (watts.isFinite()) watts else 0.0).coerceIn(0.0, 4000.0)
        val raw = jsRoundInt(clean * 4.0).coerceIn(0, 16000)
        return wrapFecFrame(
            byteArrayOf(
                DataPage.TARGET_POWER.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                (raw and 0xFF).toByte(),
                ((raw ushr 8) and 0xFF).toByte(),
            ),
            channel = channel,
        )
    }

    fun encodeFecTrackResistance(
        grade: Double = 0.0,
        crr: Double? = null,
        channel: Int = FEC_DEFAULT_CHANNEL,
    ): ByteArray {
        val g = (if (grade.isFinite()) grade else 0.0).coerceIn(-200.0, 200.0)
        val rawGrade = jsRoundInt((g + 200.0) * 100.0).coerceIn(0, 40000)
        val rawCrr = if (crr != null && crr.isFinite()) {
            jsRoundInt(crr * 20000.0).coerceIn(0, 254)
        } else {
            80
        }
        return wrapFecFrame(
            byteArrayOf(
                DataPage.TRACK_RESISTANCE.toByte(),
                0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
                (rawGrade and 0xFF).toByte(),
                ((rawGrade ushr 8) and 0xFF).toByte(),
                rawCrr.toByte(),
            ),
            channel = channel,
        )
    }

    /**
     * ANT+ FE-C Page 55 (0x37) User Configuration:
     * - userWeightKg: uint16 LE (0.01 kg)
     * - wheelDiameterOffsetMm: 0..10 mm (low nibble of byte 4)
     * - bicycleWeightKg: 12-bit (0.05 kg; high nibble byte 4 + byte 5)
     * - wheelDiameterM: uint8 (0.01 m)
     * - gearRatio: uint8 (0.03, 0x00 = invalid)
     */
    fun encodeFecUserConfig(
        userWeightKg: Double = 75.0,
        bikeWeightKg: Double = 8.0,
        wheelDiameterM: Double = 0.70,
        wheelDiameterOffsetMm: Int = 0,
        gearRatio: Double = 0.0,
        channel: Int = FEC_DEFAULT_CHANNEL,
    ): ByteArray {
        val uRaw = jsRoundInt(userWeightKg.coerceIn(0.0, 655.34) * 100.0).coerceIn(0, 0xFFFE)
        val bRaw = jsRoundInt(bikeWeightKg.coerceIn(0.0, 50.0) * 20.0).coerceIn(0, 0x0FFE)
        val offMm = wheelDiameterOffsetMm.coerceIn(0, 0x0F)
        val diamRaw = jsRoundInt(wheelDiameterM.coerceIn(0.0, 2.54) * 100.0).coerceIn(0, 0xFE)
        val gearRaw = if (gearRatio > 0.0) jsRoundInt(gearRatio / 0.03).coerceIn(1, 0xFF) else 0
        return wrapFecFrame(
            byteArrayOf(
                DataPage.USER_CONFIG.toByte(),
                (uRaw and 0xFF).toByte(),
                ((uRaw ushr 8) and 0xFF).toByte(),
                0xFF.toByte(),
                (((bRaw and 0x0F) shl 4) or (offMm and 0x0F)).toByte(),
                ((bRaw ushr 4) and 0xFF).toByte(),
                diamRaw.toByte(),
                gearRaw.toByte(),
            ),
            channel = channel,
        )
    }
}
