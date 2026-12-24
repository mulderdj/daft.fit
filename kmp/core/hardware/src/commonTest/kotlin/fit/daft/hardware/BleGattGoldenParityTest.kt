package fit.daft.hardware

import fit.daft.hardware.ble.BleBytes
import fit.daft.hardware.ble.BleUuids
import fit.daft.hardware.gatt.BatteryCodec
import fit.daft.hardware.gatt.CoreTempCodec
import fit.daft.hardware.gatt.CpsCodec
import fit.daft.hardware.gatt.CscCodec
import fit.daft.hardware.gatt.CyclingPowerDecoder
import fit.daft.hardware.gatt.CscDecoder
import fit.daft.hardware.gatt.FecCodec
import fit.daft.hardware.gatt.FtmsCodec
import fit.daft.hardware.gatt.HeartRateCodec
import fit.daft.hardware.gatt.MoxyCodec
import fit.daft.hardware.gatt.OpenBikeControlCodec
import fit.daft.hardware.gatt.RscCodec
import fit.daft.hardware.tts.GeminiTts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BleGattGoldenParityTest {
    private val root: JsonObject by lazy {
        Json.parseToJsonElement(loadHardwareFixtureText("ble-gatt.json")).jsonObject
    }

    private fun assertDoubleClose(expected: Double?, actual: Double?, label: String, tol: Double = 1e-12) {
        if (expected == null) {
            assertNull(actual, "$label expected null but got $actual")
        } else {
            assertTrue(actual != null && abs(expected - actual) <= tol, "$label expected $expected but got $actual")
        }
    }

    private fun JsonObject.optInt(key: String): Int? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int

    private fun JsonObject.optLong(key: String): Long? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.long

    private fun JsonObject.optDouble(key: String): Double? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double

    private fun JsonObject.optBoolean(key: String): Boolean? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.boolean

    private fun JsonObject.optString(key: String): String? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun JsonElement.isNull(): Boolean = this is JsonNull

    @Test
    fun uuidsMatchGoldenFixture() {
        val u = root.getValue("uuids").jsonObject
        assertEquals(u.optString("bleUuidNum"), BleUuids.bleUuid(0x1826))
        assertEquals(u.optString("bleUuidStrHex"), BleUuids.bleUuid("2ad2"))
        assertEquals(u.optString("bleUuidFull"), BleUuids.bleUuid("6E40FEC1-B5A3-F393-E0A9-E50E24DCCA9E"))
        assertEquals(u.optString("normalizeShort"), BleUuids.normalizeUuid(0x2a37))

        val svc = u.getValue("services").jsonObject
        assertEquals(svc.optString("genericAccess"), BleUuids.Services.genericAccess)
        assertEquals(svc.optString("genericAttribute"), BleUuids.Services.genericAttribute)
        assertEquals(svc.optString("deviceInformation"), BleUuids.Services.deviceInformation)
        assertEquals(svc.optString("heartRate"), BleUuids.Services.heartRate)
        assertEquals(svc.optString("battery"), BleUuids.Services.battery)
        assertEquals(svc.optString("cyclingSpeedCadence"), BleUuids.Services.cyclingSpeedCadence)
        assertEquals(svc.optString("cyclingPower"), BleUuids.Services.cyclingPower)
        assertEquals(svc.optString("runningSpeedCadence"), BleUuids.Services.runningSpeedCadence)
        assertEquals(svc.optString("userData"), BleUuids.Services.userData)
        assertEquals(svc.optString("fitnessMachine"), BleUuids.Services.fitnessMachine)
        assertEquals(svc.optString("fec"), BleUuids.Services.fec)
        assertEquals(svc.optString("smo2"), BleUuids.Services.smo2)
        assertEquals(svc.optString("coreTemp"), BleUuids.Services.coreTemp)
        assertEquals(svc.optString("openBikeControl"), BleUuids.Services.openBikeControl)

        val ch = u.getValue("characteristics").jsonObject
        assertEquals(ch.optString("deviceName"), BleUuids.Characteristics.deviceName)
        assertEquals(ch.optString("batteryLevel"), BleUuids.Characteristics.batteryLevel)
        assertEquals(ch.optString("modelNumber"), BleUuids.Characteristics.modelNumber)
        assertEquals(ch.optString("serialNumber"), BleUuids.Characteristics.serialNumber)
        assertEquals(ch.optString("firmwareRevision"), BleUuids.Characteristics.firmwareRevision)
        assertEquals(ch.optString("hardwareRevision"), BleUuids.Characteristics.hardwareRevision)
        assertEquals(ch.optString("manufacturerName"), BleUuids.Characteristics.manufacturerName)
        assertEquals(ch.optString("heartRateMeasurement"), BleUuids.Characteristics.heartRateMeasurement)
        assertEquals(ch.optString("bodySensorLocation"), BleUuids.Characteristics.bodySensorLocation)
        assertEquals(ch.optString("cscMeasurement"), BleUuids.Characteristics.cscMeasurement)
        assertEquals(ch.optString("cscFeature"), BleUuids.Characteristics.cscFeature)
        assertEquals(ch.optString("cyclingPowerMeasurement"), BleUuids.Characteristics.cyclingPowerMeasurement)
        assertEquals(ch.optString("cyclingPowerFeature"), BleUuids.Characteristics.cyclingPowerFeature)
        assertEquals(ch.optString("cyclingPowerControlPoint"), BleUuids.Characteristics.cyclingPowerControlPoint)
        assertEquals(ch.optString("rscMeasurement"), BleUuids.Characteristics.rscMeasurement)
        assertEquals(ch.optString("rscFeature"), BleUuids.Characteristics.rscFeature)
        assertEquals(ch.optString("fitnessMachineFeature"), BleUuids.Characteristics.fitnessMachineFeature)
        assertEquals(ch.optString("treadmillData"), BleUuids.Characteristics.treadmillData)
        assertEquals(ch.optString("indoorBikeData"), BleUuids.Characteristics.indoorBikeData)
        assertEquals(ch.optString("supportedSpeedRange"), BleUuids.Characteristics.supportedSpeedRange)
        assertEquals(ch.optString("supportedInclinationRange"), BleUuids.Characteristics.supportedInclinationRange)
        assertEquals(ch.optString("supportedResistanceLevelRange"), BleUuids.Characteristics.supportedResistanceLevelRange)
        assertEquals(ch.optString("supportedPowerRange"), BleUuids.Characteristics.supportedPowerRange)
        assertEquals(ch.optString("fitnessMachineControlPoint"), BleUuids.Characteristics.fitnessMachineControlPoint)
        assertEquals(ch.optString("fitnessMachineStatus"), BleUuids.Characteristics.fitnessMachineStatus)
        assertEquals(ch.optString("fecNotify"), BleUuids.Characteristics.fecNotify)
        assertEquals(ch.optString("fecWrite"), BleUuids.Characteristics.fecWrite)
        assertEquals(ch.optString("smo2Measurement"), BleUuids.Characteristics.smo2Measurement)
        assertEquals(ch.optString("coreTempMeasurement"), BleUuids.Characteristics.coreTempMeasurement)
        assertEquals(ch.optString("openBikeControlButtonState"), BleUuids.Characteristics.openBikeControlButtonState)
        assertEquals(ch.optString("openBikeControlAppState"), BleUuids.Characteristics.openBikeControlAppState)

        val names = u.getValue("names").jsonObject
        assertEquals(names.optString("ftms"), BleUuids.uuidToName(0x1826))
        assertEquals(names.optString("indoorBikeData"), BleUuids.uuidToName(BleUuids.Characteristics.indoorBikeData))
        assertEquals(names.optString("fec"), BleUuids.uuidToName(BleUuids.Services.fec))
        assertEquals(names.optString("unknown"), BleUuids.uuidToName("12345678-0000-1000-8000-00805f9b34fb"))
    }

    @Test
    fun ftmsDecodeAndEncodeMatchGoldenFixture() {
        val ftms = root.getValue("ftms").jsonObject

        for (el in ftms.getValue("indoorBikeDecodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val exp = obj.getValue("expected").jsonObject
            val got = FtmsCodec.decodeIndoorBikeData(BleBytes.fromHex(obj.optString("hex")!!))
            assertEquals(exp.optInt("flags"), got.flags, "ftms.bike.$name.flags")
            assertDoubleClose(exp.optDouble("speedKmh"), got.speedKmh, "ftms.bike.$name.speedKmh")
            assertDoubleClose(exp.optDouble("speed"), got.speed, "ftms.bike.$name.speed")
            assertDoubleClose(exp.optDouble("averageSpeedKmh"), got.averageSpeedKmh, "ftms.bike.$name.avgSpeedKmh")
            assertDoubleClose(exp.optDouble("cadence"), got.cadence, "ftms.bike.$name.cadence")
            assertDoubleClose(exp.optDouble("averageCadence"), got.averageCadence, "ftms.bike.$name.avgCadence")
            assertEquals(exp.optInt("totalDistance"), got.totalDistance, "ftms.bike.$name.totalDistance")
            assertEquals(exp.optInt("resistanceLevel"), got.resistanceLevel, "ftms.bike.$name.resistanceLevel")
            assertEquals(exp.optInt("power"), got.power, "ftms.bike.$name.power")
            assertEquals(exp.optInt("averagePower"), got.averagePower, "ftms.bike.$name.avgPower")
            assertEquals(exp.optInt("totalEnergy"), got.totalEnergy, "ftms.bike.$name.totalEnergy")
            assertEquals(exp.optInt("energyPerHour"), got.energyPerHour, "ftms.bike.$name.energyPerHour")
            assertEquals(exp.optInt("energyPerMinute"), got.energyPerMinute, "ftms.bike.$name.energyPerMinute")
            assertEquals(exp.optInt("heartRate"), got.heartRate, "ftms.bike.$name.heartRate")
            assertDoubleClose(exp.optDouble("metabolicEquivalent"), got.metabolicEquivalent, "ftms.bike.$name.met")
            assertEquals(exp.optInt("elapsedTime"), got.elapsedTime, "ftms.bike.$name.elapsedTime")
            assertEquals(exp.optInt("remainingTime"), got.remainingTime, "ftms.bike.$name.remainingTime")
        }

        for (el in ftms.getValue("treadmillDecodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val exp = obj.getValue("expected").jsonObject
            val got = FtmsCodec.decodeTreadmillData(BleBytes.fromHex(obj.optString("hex")!!))
            assertEquals(exp.optInt("flags"), got.flags, "ftms.tm.$name.flags")
            assertDoubleClose(exp.optDouble("speedKmh"), got.speedKmh, "ftms.tm.$name.speedKmh")
            assertDoubleClose(exp.optDouble("speed"), got.speed, "ftms.tm.$name.speed")
            assertDoubleClose(exp.optDouble("averageSpeedKmh"), got.averageSpeedKmh, "ftms.tm.$name.avgSpeedKmh")
            assertEquals(exp.optInt("distance"), got.distance, "ftms.tm.$name.distance")
            assertDoubleClose(exp.optDouble("inclination"), got.inclination, "ftms.tm.$name.inclination")
            assertDoubleClose(exp.optDouble("rampAngle"), got.rampAngle, "ftms.tm.$name.rampAngle")
            assertDoubleClose(exp.optDouble("elevationGain"), got.elevationGain, "ftms.tm.$name.elevationGain")
            assertDoubleClose(exp.optDouble("elevationLoss"), got.elevationLoss, "ftms.tm.$name.elevationLoss")
            assertEquals(exp.optInt("energy"), got.energy, "ftms.tm.$name.energy")
            assertEquals(exp.optInt("heartRate"), got.heartRate, "ftms.tm.$name.heartRate")
            assertEquals(exp.optInt("elapsedTime"), got.elapsedTime, "ftms.tm.$name.elapsedTime")
            assertEquals(exp.optInt("remainingTime"), got.remainingTime, "ftms.tm.$name.remainingTime")
            assertEquals(exp.optInt("beltForce"), got.beltForce, "ftms.tm.$name.beltForce")
            assertEquals(exp.optInt("power"), got.power, "ftms.tm.$name.power")
        }

        val ranges = ftms.getValue("ranges").jsonObject
        fun checkRange(key: String, decoder: (ByteArray) -> FtmsCodec.NumericRange?) {
            val r = ranges.getValue(key).jsonObject
            val exp = r.getValue("expected").jsonObject
            val got = decoder(BleBytes.fromHex(r.optString("hex")!!))!!
            assertDoubleClose(exp.optDouble("min"), got.min, "ftms.range.$key.min")
            assertDoubleClose(exp.optDouble("max"), got.max, "ftms.range.$key.max")
            assertDoubleClose(exp.optDouble("increment"), got.increment, "ftms.range.$key.increment")
        }
        checkRange("power", FtmsCodec::decodeSupportedPowerRange)
        checkRange("resistance", FtmsCodec::decodeSupportedResistanceRange)
        checkRange("speed", FtmsCodec::decodeSupportedSpeedRange)
        checkRange("inclination", FtmsCodec::decodeSupportedInclinationRange)

        for (el in ftms.getValue("controlResponses").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = FtmsCodec.decodeControlPointResponse(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "ftms.ctrl.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("responseOpCode"), got!!.responseOpCode, "ftms.ctrl.$name.resp")
                assertEquals(exp.optInt("requestOpCode"), got.requestOpCode, "ftms.ctrl.$name.req")
                assertEquals(exp.optInt("resultCode"), got.resultCode, "ftms.ctrl.$name.res")
                assertEquals(exp.optBoolean("ok"), got.ok, "ftms.ctrl.$name.ok")
            }
        }

        for (el in ftms.getValue("statuses").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val exp = obj.getValue("expected").jsonObject
            val got = FtmsCodec.decodeFitnessMachineStatus(BleBytes.fromHex(obj.optString("hex")!!))!!
            assertEquals(exp.optInt("statusCode"), got.statusCode, "ftms.status.$name.code")
            assertEquals(exp.optInt("targetPower"), got.targetPower, "ftms.status.$name.targetPower")
            assertDoubleClose(exp.optDouble("targetResistance"), got.targetResistance, "ftms.status.$name.targetResistance")
            assertEquals(exp.optBoolean("controlLost"), got.controlLost, "ftms.status.$name.controlLost")
        }

        val enc = ftms.getValue("encodes").jsonObject
        assertEquals(enc.optString("requestControl"), BleBytes.toHex(FtmsCodec.encodeRequestControl()))
        assertEquals(enc.optString("reset"), BleBytes.toHex(FtmsCodec.encodeReset()))
        assertEquals(enc.optString("startOrResume"), BleBytes.toHex(FtmsCodec.encodeStartOrResume()))
        assertEquals(enc.optString("stop"), BleBytes.toHex(FtmsCodec.encodeStopOrPause("stop")))
        assertEquals(enc.optString("pause"), BleBytes.toHex(FtmsCodec.encodeStopOrPause("pause")))
        assertEquals(enc.optString("targetPower250"), BleBytes.toHex(FtmsCodec.encodeTargetPower(250.0)))
        assertEquals(
            enc.optString("targetPowerClampedHigh"),
            BleBytes.toHex(FtmsCodec.encodeTargetPower(1500.0, FtmsCodec.NumericRange(0.0, 1200.0, 1.0))),
        )
        assertEquals(enc.optString("targetPowerNegativeClamped"), BleBytes.toHex(FtmsCodec.encodeTargetPower(-10.0)))
        assertEquals(enc.optString("targetResistanceU8"), BleBytes.toHex(FtmsCodec.encodeTargetResistance(12.5)))
        assertEquals(
            enc.optString("targetResistanceSigned16"),
            BleBytes.toHex(FtmsCodec.encodeTargetResistance(-5.5, signed16 = true)),
        )
        assertEquals(enc.optString("resistancePercent50Default"), BleBytes.toHex(FtmsCodec.encodeResistancePercent(50.0)))
        assertEquals(
            enc.optString("resistancePercent75Ranged"),
            BleBytes.toHex(FtmsCodec.encodeResistancePercent(75.0, FtmsCodec.NumericRange(-10.0, 30.0, 0.5))),
        )
        assertEquals(enc.optString("indoorBikeSimDefault"), BleBytes.toHex(FtmsCodec.encodeIndoorBikeSimulation(grade = 5.25)))
        assertEquals(
            enc.optString("indoorBikeSimFull"),
            BleBytes.toHex(FtmsCodec.encodeIndoorBikeSimulation(windSpeed = -2.5, grade = -4.1, crr = 0.0033, cw = 0.48)),
        )
        assertEquals(enc.optString("targetSpeed350"), BleBytes.toHex(FtmsCodec.encodeTargetSpeed(3.5)))
        assertEquals(enc.optString("targetInclinationNeg2"), BleBytes.toHex(FtmsCodec.encodeTargetInclination(-2.0)))

        // Spin-down control addition (FTMS 4.16.2.19)
        assertEquals("1301", BleBytes.toHex(FtmsCodec.encodeSpinDownControl(true)))
        assertEquals("1302", BleBytes.toHex(FtmsCodec.encodeSpinDownControl(false)))
    }

    @Test
    fun fecDecodeEncodeAndUserConfigMatchGoldenFixture() {
        val fec = root.getValue("fec").jsonObject
        for (el in fec.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = FecCodec.decodeFecFrame(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "fec.decode.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("page"), got!!.page, "fec.$name.page")
                assertEquals(exp.optInt("channel"), got.channel, "fec.$name.channel")
                assertEquals(exp.optInt("msgId"), got.msgId, "fec.$name.msgId")
                assertDoubleClose(exp.optDouble("elapsedTime"), got.elapsedTime, "fec.$name.elapsedTime")
                assertEquals(exp.optInt("distance"), got.distance, "fec.$name.distance")
                assertDoubleClose(exp.optDouble("speed"), got.speed, "fec.$name.speed")
                assertDoubleClose(exp.optDouble("speedKmh"), got.speedKmh, "fec.$name.speedKmh")
                assertEquals(exp.optInt("heartRate"), got.heartRate, "fec.$name.heartRate")
                assertEquals(exp.optInt("eventCount"), got.eventCount, "fec.$name.eventCount")
                assertEquals(exp.optInt("accumulatedPower"), got.accumulatedPower, "fec.$name.accumulatedPower")
                assertEquals(exp.optInt("cadence"), got.cadence, "fec.$name.cadence")
                assertEquals(exp.optInt("power"), got.power, "fec.$name.power")
            }
        }

        val enc = fec.getValue("encodes").jsonObject
        assertEquals(enc.optString("basicResistance50"), BleBytes.toHex(FecCodec.encodeFecBasicResistance(50.0)))
        assertEquals(enc.optString("basicResistanceClamped"), BleBytes.toHex(FecCodec.encodeFecBasicResistance(140.0)))
        assertEquals(enc.optString("targetPower250"), BleBytes.toHex(FecCodec.encodeFecTargetPower(250.0)))
        assertEquals(enc.optString("targetPower250Quarter"), BleBytes.toHex(FecCodec.encodeFecTargetPower(250.25)))
        assertEquals(enc.optString("trackResistanceGrade6"), BleBytes.toHex(FecCodec.encodeFecTrackResistance(grade = 6.5)))
        assertEquals(enc.optString("trackResistanceNeg4"), BleBytes.toHex(FecCodec.encodeFecTrackResistance(grade = -4.25, crr = 0.004)))

        val cs = fec.getValue("checksumSample").jsonObject
        assertEquals(cs.optInt("checksum"), FecCodec.computeFecChecksum(BleBytes.fromHex(cs.optString("hex")!!)))

        // FE-C Page 55 (0x37) User Config frame structure & XOR checksum
        val cfg = FecCodec.encodeFecUserConfig(
            userWeightKg = 72.5,
            bikeWeightKg = 8.25,
            wheelDiameterM = 0.70,
            wheelDiameterOffsetMm = 5,
            gearRatio = 3.0,
        )
        assertEquals(13, cfg.size)
        assertEquals(0xA4, BleBytes.u8(cfg, 0))
        assertEquals(0x09, BleBytes.u8(cfg, 1))
        assertEquals(0x4F, BleBytes.u8(cfg, 2))
        assertEquals(0x05, BleBytes.u8(cfg, 3))
        assertEquals(0x37, BleBytes.u8(cfg, 4))
        assertEquals(7250, BleBytes.u16Le(cfg, 5))
        assertEquals(FecCodec.computeFecChecksum(cfg, 12), BleBytes.u8(cfg, 12))
    }

    @Test
    fun cpsRawAndSequenceMatchGoldenFixture() {
        val cps = root.getValue("cps").jsonObject
        for (el in cps.getValue("rawDecodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = CpsCodec.decodeCyclingPowerMeasurement(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "cps.raw.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("flags"), got!!.flags, "cps.raw.$name.flags")
                assertEquals(exp.optInt("power"), got.power, "cps.raw.$name.power")
                assertDoubleClose(exp.optDouble("pedalPowerBalance"), got.pedalPowerBalance, "cps.raw.$name.balance")
                assertDoubleClose(exp.optDouble("accumulatedTorque"), got.accumulatedTorque, "cps.raw.$name.torque")
                assertEquals(exp.optLong("wheelRevolutions"), got.wheelRevolutions, "cps.raw.$name.wheelRevs")
                assertEquals(exp.optInt("lastWheelEventTime"), got.lastWheelEventTime, "cps.raw.$name.wheelTime")
                assertEquals(exp.optInt("crankRevolutions"), got.crankRevolutions, "cps.raw.$name.crankRevs")
                assertEquals(exp.optInt("lastCrankEventTime"), got.lastCrankEventTime, "cps.raw.$name.crankTime")
            }
        }

        val decoder = CyclingPowerDecoder()
        for ((idx, el) in cps.getValue("sequence").jsonArray.withIndex()) {
            val obj = el.jsonObject
            val exp = obj.getValue("expected").jsonObject
            val got = decoder.decode(BleBytes.fromHex(obj.optString("hex")!!), obj.optLong("nowMs")!!)!!
            assertEquals(exp.optInt("power"), got.power, "cps.seq[$idx].power")
            assertEquals(exp.optLong("wheelRevolutions"), got.wheelRevolutions, "cps.seq[$idx].wheelRevs")
            assertEquals(exp.optInt("lastWheelEventTime"), got.lastWheelEventTime, "cps.seq[$idx].wheelTime")
            assertEquals(exp.optInt("crankRevolutions"), got.crankRevolutions, "cps.seq[$idx].crankRevs")
            assertEquals(exp.optInt("lastCrankEventTime"), got.lastCrankEventTime, "cps.seq[$idx].crankTime")
            assertDoubleClose(exp.optDouble("speed"), got.speed, "cps.seq[$idx].speed")
            assertDoubleClose(exp.optDouble("speedKmh"), got.speedKmh, "cps.seq[$idx].speedKmh")
            assertEquals(exp.optInt("cadence"), got.cadence, "cps.seq[$idx].cadence")
        }
    }

    @Test
    fun cscRawAndSequenceMatchGoldenFixture() {
        val csc = root.getValue("csc").jsonObject
        for (el in csc.getValue("rawDecodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val exp = obj.getValue("expected").jsonObject
            val got = CscCodec.decodeCscMeasurement(BleBytes.fromHex(obj.optString("hex")!!))!!
            assertEquals(exp.optInt("flags"), got.flags, "csc.raw.$name.flags")
            assertEquals(exp.optLong("wheelRevolutions"), got.wheelRevolutions, "csc.raw.$name.wheelRevs")
            assertEquals(exp.optInt("lastWheelEventTime"), got.lastWheelEventTime, "csc.raw.$name.wheelTime")
            assertEquals(exp.optInt("crankRevolutions"), got.crankRevolutions, "csc.raw.$name.crankRevs")
            assertEquals(exp.optInt("lastCrankEventTime"), got.lastCrankEventTime, "csc.raw.$name.crankTime")
        }

        val decoder = CscDecoder()
        for ((idx, el) in csc.getValue("sequence").jsonArray.withIndex()) {
            val obj = el.jsonObject
            val exp = obj.getValue("expected").jsonObject
            val got = decoder.decode(BleBytes.fromHex(obj.optString("hex")!!), obj.optLong("nowMs")!!)!!
            assertEquals(exp.optLong("wheelRevolutions"), got.wheelRevolutions, "csc.seq[$idx].wheelRevs")
            assertEquals(exp.optInt("lastWheelEventTime"), got.lastWheelEventTime, "csc.seq[$idx].wheelTime")
            assertEquals(exp.optInt("crankRevolutions"), got.crankRevolutions, "csc.seq[$idx].crankRevs")
            assertEquals(exp.optInt("lastCrankEventTime"), got.lastCrankEventTime, "csc.seq[$idx].crankTime")
            assertDoubleClose(exp.optDouble("speed"), got.speed, "csc.seq[$idx].speed")
            assertDoubleClose(exp.optDouble("speedKmh"), got.speedKmh, "csc.seq[$idx].speedKmh")
            assertEquals(exp.optInt("cadence"), got.cadence, "csc.seq[$idx].cadence")
        }
    }

    @Test
    fun rscHeartRateBatteryMoxyCoreTempObcAndGeminiWavMatchGoldenFixture() {
        // RSC
        for (el in root.getValue("rsc").jsonObject.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = RscCodec.decodeRscMeasurement(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "rsc.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertDoubleClose(exp.optDouble("speed"), got!!.speed, "rsc.$name.speed")
                assertEquals(exp.optInt("cadence"), got.cadence, "rsc.$name.cadence")
                assertEquals(exp.optBoolean("running"), got.running, "rsc.$name.running")
                assertDoubleClose(exp.optDouble("strideLength"), got.strideLength, "rsc.$name.strideLength")
                assertDoubleClose(exp.optDouble("distance"), got.distance, "rsc.$name.distance")
            }
        }

        // Heart Rate
        for (el in root.getValue("heartRate").jsonObject.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = HeartRateCodec.decodeHeartRateMeasurement(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "hr.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("flags"), got!!.flags, "hr.$name.flags")
                assertEquals(exp.optInt("heartRate"), got.heartRate, "hr.$name.heartRate")
                assertEquals(exp.optBoolean("contactDetected"), got.contactDetected, "hr.$name.contactDetected")
                assertEquals(exp.optInt("energyExpended"), got.energyExpended, "hr.$name.energyExpended")
                val expRr = exp["rrIntervals"]?.jsonArray?.map { it.jsonPrimitive.double } ?: emptyList()
                assertEquals(expRr, got.rrIntervals, "hr.$name.rrIntervals")
            }
        }

        // Battery
        for (el in root.getValue("battery").jsonObject.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = BatteryCodec.decodeBatteryLevel(BleBytes.fromHex(obj.optString("hex")!!))
            assertEquals(obj.optInt("expected"), got, "battery.$name")
        }

        // Moxy
        for (el in root.getValue("moxy").jsonObject.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = MoxyCodec.decodeMoxyMeasurement(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "moxy.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertDoubleClose(exp.optDouble("smo2"), got!!.smo2, "moxy.$name.smo2")
                assertDoubleClose(exp.optDouble("previousSmo2"), got.previousSmo2, "moxy.$name.previousSmo2")
                assertDoubleClose(exp.optDouble("thb"), got.thb, "moxy.$name.thb")
            }
        }

        // CORE Temp & IEEE-11073
        val core = root.getValue("coreTemp").jsonObject
        for (el in core.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = CoreTempCodec.decodeCoreTemperature(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "core.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("flags"), got!!.flags, "core.$name.flags")
                assertDoubleClose(exp.optDouble("coreBodyTemperature"), got.coreBodyTemperature, "core.$name.core")
                assertDoubleClose(exp.optDouble("skinTemperature"), got.skinTemperature, "core.$name.skin")
                assertEquals(exp.optInt("quality"), got.quality, "core.$name.quality")
                assertEquals(exp.optInt("heartRate"), got.heartRate, "core.$name.hr")
            }
        }
        for (el in core.getValue("healthThermometer").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = CoreTempCodec.decodeHealthThermometer(BleBytes.fromHex(obj.optString("hex")!!))
            if (obj.getValue("expected").isNull()) {
                assertNull(got, "ht.$name")
            } else {
                val exp = obj.getValue("expected").jsonObject
                assertEquals(exp.optInt("flags"), got!!.flags, "ht.$name.flags")
                assertDoubleClose(exp.optDouble("coreBodyTemperature"), got.coreBodyTemperature, "ht.$name.core")
            }
        }
        assertDoubleClose(
            core.optDouble("ieeeSample"),
            CoreTempCodec.decodeIeee11073Float(BleBytes.fromHex("a60e00fe")),
            "core.ieeeSample",
        )

        // OpenBikeControl
        for (el in root.getValue("openBikeControl").jsonObject.getValue("decodes").jsonArray) {
            val obj = el.jsonObject
            val name = obj.optString("name")!!
            val got = OpenBikeControlCodec.decodeOpenBikeControlButtonState(BleBytes.fromHex(obj.optString("hex")!!))
            val expArr = obj.getValue("expected").jsonArray
            assertEquals(expArr.size, got.size, "obc.$name.size")
            for (i in expArr.indices) {
                val e = expArr[i].jsonObject
                val g = got[i]
                assertEquals(e.optInt("id"), g.id, "obc.$name[$i].id")
                assertEquals(e.optString("action"), g.action, "obc.$name[$i].action")
                assertEquals(e.optString("state"), g.state, "obc.$name[$i].state")
                assertEquals(e.optInt("value"), g.value, "obc.$name[$i].value")
            }
        }

        // Gemini WAV header
        val gw = root.getValue("geminiWav").jsonObject
        val wav = GeminiTts.pcm16ToWav(BleBytes.fromHex(gw.optString("pcmHex")!!), gw.optInt("sampleRate")!!)
        assertEquals(gw.optString("wavHex"), BleBytes.toHex(wav), "geminiWav")
    }
}
