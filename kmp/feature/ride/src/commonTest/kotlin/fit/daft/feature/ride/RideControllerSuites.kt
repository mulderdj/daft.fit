package fit.daft.feature.ride

import fit.daft.fit.doubleOrNull
import fit.daft.domain.model.ControlMode
import fit.daft.domain.model.TimerStatus
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.fit.FitCodec
import fit.daft.fit.FitCrc
import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.BleBytes
import fit.daft.hardware.ble.BleConnection
import fit.daft.hardware.ble.BleConnectionState
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.BleDiscoveredCharacteristic
import fit.daft.hardware.ble.BleDiscoveredService
import fit.daft.hardware.ble.BleRoleFilter
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.ble.BleUuids
import fit.daft.hardware.ble.BleWriteType
import fit.daft.hardware.ble.SensorRole
import fit.daft.hardware.ble.SensorSources
import fit.daft.hardware.tts.TtsEngine
import fit.daft.hardware.tts.TtsSpeakOptions
import fit.daft.hardware.tts.TtsVoice
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.RoomKeyValueStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RideFakeBleConnection(
    override val deviceId: String,
    override val deviceName: String?,
    private val services: List<BleDiscoveredService>,
    private val onWrite: suspend (RideFakeBleConnection, String, ByteArray) -> Unit = { _, _, _ -> },
) : BleConnection {
    val stateFlow = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected)
    override val state: StateFlow<BleConnectionState> = stateFlow
    val streams = LinkedHashMap<String, MutableSharedFlow<ByteArray>>()

    fun stream(charUuid: String): MutableSharedFlow<ByteArray> =
        streams.getOrPut(BleUuids.normalizeUuid(charUuid)) { MutableSharedFlow(extraBufferCapacity = 64) }

    fun emitNotify(charUuid: String, bytes: ByteArray) {
        stream(charUuid).tryEmit(bytes)
    }

    override suspend fun discoverServices(): List<BleDiscoveredService> = services
    override suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray = ByteArray(0)
    override suspend fun write(
        serviceUuid: String,
        characteristicUuid: String,
        data: ByteArray,
        writeType: BleWriteType,
    ) {
        val norm = BleUuids.normalizeUuid(characteristicUuid)
        onWrite(this, norm, data)
    }

    override fun observe(serviceUuid: String, characteristicUuid: String): Flow<ByteArray> = stream(characteristicUuid)
    override suspend fun disconnect() {
        stateFlow.value = BleConnectionState.Disconnected
    }
}

private class RideFakeBleTransport(
    private val connectionsById: Map<String, RideFakeBleConnection>,
) : BleTransport {
    override fun isAvailable(): Boolean = true
    override fun scan(filter: BleRoleFilter): Flow<BleAdvertisement> = emptyFlow()
    override suspend fun connect(deviceId: String, advertisedName: String?): BleConnection =
        connectionsById.getValue(deviceId)
}

private fun ftmsTrainerConnection(): RideFakeBleConnection {
    val services = listOf(
        BleDiscoveredService(
            uuid = BleUuids.Services.fitnessMachine,
            characteristics = listOf(
                BleDiscoveredCharacteristic(BleUuids.Characteristics.indoorBikeData, BleUuids.Services.fitnessMachine, canNotify = true),
                BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineControlPoint, BleUuids.Services.fitnessMachine, canWrite = true, canNotify = true),
                BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineStatus, BleUuids.Services.fitnessMachine, canNotify = true),
            ),
        ),
    )
    return RideFakeBleConnection("trainer-1", "Kickr Core", services) { conn, charUuid, data ->
        if (charUuid == BleUuids.Characteristics.fitnessMachineControlPoint && data.isNotEmpty()) {
            val reqOp = BleBytes.u8(data, 0)
            conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), reqOp.toByte(), 0x01))
        }
    }
}

private fun powerMeterConnection(): RideFakeBleConnection = RideFakeBleConnection(
    deviceId = "pm-1",
    deviceName = "Assioma Duo",
    services = listOf(
        BleDiscoveredService(
            uuid = BleUuids.Services.cyclingPower,
            characteristics = listOf(
                BleDiscoveredCharacteristic(BleUuids.Characteristics.cyclingPowerMeasurement, BleUuids.Services.cyclingPower, canNotify = true),
            ),
        ),
    ),
)

private fun hrmConnection(): RideFakeBleConnection = RideFakeBleConnection(
    deviceId = "hrm-1",
    deviceName = "Polar H10",
    services = listOf(
        BleDiscoveredService(
            uuid = BleUuids.Services.heartRate,
            characteristics = listOf(
                BleDiscoveredCharacteristic(BleUuids.Characteristics.heartRateMeasurement, BleUuids.Services.heartRate, canNotify = true),
            ),
        ),
    ),
)

private fun encodeFtmsBikeData(powerWatts: Int, cadenceRpm: Int): ByteArray {
    // flags: bit 2 = instantaneous cadence (0x0004), bit 6 = instantaneous power (0x0040)
    // bit 0 = 0 means speed present (2 bytes)
    val out = ByteArray(8)
    BleBytes.writeU16Le(out, 0, 0x0044)
    BleBytes.writeU16Le(out, 2, 3000) // 30.00 km/h
    BleBytes.writeU16Le(out, 4, cadenceRpm * 2)
    BleBytes.writeS16Le(out, 6, powerWatts)
    return out
}

private fun encodeCpsPower(watts: Int): ByteArray {
    val out = ByteArray(4)
    BleBytes.writeU16Le(out, 0, 0)
    BleBytes.writeS16Le(out, 2, watts)
    return out
}

private fun encodeHr(bpm: Int): ByteArray = byteArrayOf(0x00, bpm.toByte())

@OptIn(ExperimentalCoroutinesApi::class)
object RideControllerSuites {

    suspend fun runFullRideLifecycleTest(store: DaftStore) = runTest {
        var nowMs = 1_750_000_000_000L
        val trainer = ftmsTrainerConnection()
        val pm = powerMeterConnection()
        val hrm = hrmConnection()
        val transport = RideFakeBleTransport(
            mapOf("trainer-1" to trainer, "pm-1" to pm, "hrm-1" to hrm),
        )
        val sources = SensorSources().apply {
            assign("power", SensorRole.POWER_METER.identifier)
            assign("cadence", SensorRole.CONTROLLABLE.identifier)
        }
        val ble = BleDeviceManager(transport, backgroundScope, sources = sources, nowMs = { nowMs })
        val kv = RoomKeyValueStore(store, clockMs = { nowMs })
        val beacon = NoOpRideBeaconBridge()

        val controller = RideController(
            scope = backgroundScope,
            bleManager = ble,
            store = store,
            kvStore = kv,
            beaconBridge = beacon,
            ftp = 250.0,
            weightKg = 75.0,
            timeZone = TimeZone.UTC,
            clockMs = { nowMs },
        )

        assertTrue(ble.controllable.connect("trainer-1"))
        assertTrue(ble.powerMeter.connect("pm-1"))
        assertTrue(ble.heartRateMonitor.connect("hrm-1"))
        runCurrent()

        // Enable Power Match & select a short 2-step workout (10 s @ 200 W, 10 s @ 250 W)
        controller.handleIntent(RideIntent.SetPowerMatchEnabled(true))
        val testWorkout = Workout(
            meta = WorkoutMeta(name = "Parity Test", description = "2-step"),
            intervals = listOf(
                WorkoutInterval(duration = 10.0, steps = listOf(WorkoutStep(duration = 10.0, power = 200.0))),
                WorkoutInterval(duration = 10.0, steps = listOf(WorkoutStep(duration = 10.0, power = 250.0))),
            ),
        )
        controller.handleIntent(RideIntent.SelectWorkout(testWorkout))
        controller.handleIntent(RideIntent.Start)
        runCurrent()

        // Invariant: Live Beacon is OFF by default every ride
        assertFalse(controller.state.value.liveBeaconActive)
        assertFalse(beacon.active.value)

        // Turn beacon ON mid-ride
        controller.handleIntent(RideIntent.SetLiveBeacon(true))
        assertTrue(controller.state.value.liveBeaconActive)
        assertTrue(beacon.active.value)

        // Drive 12 ticks: trainer reads +15 W higher than external PM -> Power Match computes negative offset
        // without EVER mutating powerTarget (stays 200 W during step 1, advances to 250 W on step 2).
        for (sec in 1..12) {
            nowMs += 1_000L
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = 215, cadenceRpm = 90))
            pm.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, encodeCpsPower(200))
            hrm.emitNotify(BleUuids.Characteristics.heartRateMeasurement, encodeHr(148))
            runCurrent()
            controller.tickOneSecond()
            runCurrent()
        }

        val midState = controller.state.value
        assertTrue(
            midState.powerMatchActive,
            "Power Match should be active: enabled=${midState.powerMatchEnabled}, mode=${midState.controlMode}, " +
                "target=${midState.powerTarget}, power=${midState.power}, ctrl=${ble.controllable.status.value}, " +
                "pm=${ble.powerMeter.status.value}, powerSrc=${ble.sources.sourceOf("power")}, " +
                "ctrlId=${ble.controllable.connectedDeviceId}, pmId=${ble.powerMeter.connectedDeviceId}, " +
                "watch=${midState.watchStatus}, workout=${midState.workoutStatus}, iv=${midState.intervalIndex}, " +
                "step=${midState.stepIndex}, stepTime=${midState.stepTimeSec}, elapsed=${midState.elapsedSec}",
        )
        assertTrue(midState.powerMatchOffset != 0, "Expected non-zero Power Match offset, got ${midState.powerMatchOffset}")
        // Workout step 1 -> step 2 occurred at t=10s; target must remain exact workout target (250.0 W), never mutated
        assertEquals(250.0, midState.powerTarget)
        assertEquals(250.0, ble.controllable.powerTarget)
        assertTrue(ble.controllable.effectiveErgWatts() != 250, "Trainer effective watts should include offset")
        assertTrue(midState.workoutRan)
        assertTrue(beacon.publishedTicks.isNotEmpty())

        // Verify auto-pause triggers on zero cadence/power and auto-resumes on pedaling
        for (sec in 1..8) {
            nowMs += 1_000L
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = 0, cadenceRpm = 0))
            pm.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, encodeCpsPower(0))
            runCurrent()
            controller.tickOneSecond()
            runCurrent()
        }
        assertEquals(TimerStatus.PAUSED, controller.state.value.watchStatus, "Should auto-pause when stopped")

        // Resume pedaling
        for (sec in 1..3) {
            nowMs += 1_000L
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = 180, cadenceRpm = 88))
            pm.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, encodeCpsPower(180))
            runCurrent()
            controller.tickOneSecond()
            runCurrent()
        }
        assertEquals(TimerStatus.STARTED, controller.state.value.watchStatus, "Should auto-resume when pedaling")

        // Finish & Save
        val savedId = controller.finishAndSave("Slice 9a Test Ride")
        assertNotNull(savedId)
        assertFalse(controller.state.value.liveBeaconActive, "Beacon must auto-stop on ride end")
        assertFalse(beacon.active.value, "Beacon bridge must auto-stop on ride end")
        assertEquals(TimerStatus.STOPPED, controller.state.value.watchStatus)

        // Verify session_samples cleared atomically
        assertTrue(store.getAll(DaftStore.STORE_SESSION).isEmpty(), "session_samples must be cleared after save")

        // Verify valid .fit blob saved with workout messages (workoutRan == true)
        val fitBytes = store.getActivityFitBlob(savedId)
        assertNotNull(fitBytes)
        assertTrue(FitCrc.checkIntegrity(fitBytes), "Saved FIT file must pass CRC integrity check")
        val decoded = FitCodec.decodeFit(fitBytes)
        assertTrue(decoded.any { it.name == "workout" }, "FIT file must include workout message when workoutRan == true")
        assertTrue(decoded.any { it.name == "workout_step" }, "FIT file must include workout_step messages")

        // Verify RideSummary saved in Room
        val summaries = store.getAll(DaftStore.STORE_RIDE_SUMMARIES)
        assertEquals(1, summaries.size)
        assertEquals(savedId, summaries.first()["id"]?.jsonPrimitive?.content)

        controller.dispose()
    }

    /** A ramp from intervals.icu has only its ends: the trainer still gets watts. The coach has a last word. */
    suspend fun runRampAndClosingLineTest(store: DaftStore) = runTest {
        var nowMs = 1_750_000_000_000L
        val said = ArrayList<String>()
        val tts = object : TtsEngine {
            override fun isAvailable() = true
            override fun voices() = emptyList<TtsVoice>()
            override suspend fun say(text: String, options: TtsSpeakOptions): Boolean = said.add(text)
            override fun cancel() = Unit
        }
        val ble = BleDeviceManager(RideFakeBleTransport(emptyMap()), backgroundScope, nowMs = { nowMs })
        val controller = RideController(
            scope = backgroundScope, bleManager = ble, store = store, kvStore = RoomKeyValueStore(store, clockMs = { nowMs }),
            ttsEngine = tts, ftp = 200.0, timeZone = TimeZone.UTC, clockMs = { nowMs },
        )
        controller.applyRideBehaviour(chattiness = 1, tone = 3, voiceId = "", autoPause = "off")
        controller.handleIntent(RideIntent.SelectWorkout(Workout(
            meta = WorkoutMeta(name = "Ramp"),
            intervals = listOf(WorkoutInterval(duration = 20.0, steps = listOf(WorkoutStep(duration = 20.0, powerStart = 0.5, powerEnd = 1.0, ramp = true)))),
        )))
        controller.handleIntent(RideIntent.Start)
        assertEquals(100.0, controller.state.value.powerTarget)
        repeat(12) { nowMs += 1_000L; controller.tickOneSecond() }
        assertEquals(200.0, controller.state.value.powerTarget)
        val before = said.size
        repeat(12) { nowMs += 1_000L; controller.tickOneSecond() }
        assertEquals(TimerStatus.DONE, controller.state.value.workoutStatus)
        assertEquals(before + 1, said.size, "$said")
        controller.dispose()
    }

    /** The first watts start the ride, as a tap on Start does; a run's step sets its pace. */
    suspend fun runAutoStartTest(store: DaftStore) = runTest {
        var nowMs = 1_750_000_000_000L
        val trainer = ftmsTrainerConnection()
        val ble = BleDeviceManager(RideFakeBleTransport(mapOf("trainer-1" to trainer)), backgroundScope, nowMs = { nowMs })
        val controller = RideController(
            scope = backgroundScope, bleManager = ble, store = store, kvStore = RoomKeyValueStore(store, clockMs = { nowMs }),
            beaconBridge = NoOpRideBeaconBridge(), ftp = 250.0, weightKg = 75.0, timeZone = TimeZone.UTC, clockMs = { nowMs },
        )
        assertTrue(ble.controllable.connect("trainer-1"))
        controller.applyStartAndSpeed(autoStart = true, autoPauseKmh = 3.0, sensorSpeed = false)
        for (sec in 1..8) {
            nowMs += 1_000L
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = 180, cadenceRpm = 88))
            runCurrent()
            controller.tickOneSecond()
        }
        assertEquals(TimerStatus.STARTED, controller.state.value.watchStatus)
        assertTrue(controller.state.value.elapsedSec in 3..6, "${controller.state.value.elapsedSec}")
        assertEquals(180.0, controller.state.value.power)
        ble.controllable.disconnect()
        runCurrent()
        nowMs += 1_000L
        controller.tickOneSecond()
        assertEquals(null, controller.state.value.power, "a trainer that is gone gives no watts")
        val fit = FitCodec.decodeFit(assertNotNull(store.getActivityFitBlob(assertNotNull(controller.finishAndSave("Auto")))))
        assertTrue(fit.any { it.name == "event" }, "timer events are in the file")

        controller.thresholdPace = { 300.0 }
        controller.handleIntent(RideIntent.SelectWorkout(Workout(
            meta = WorkoutMeta(name = "Run", sportType = "run"),
            intervals = listOf(WorkoutInterval(duration = 10.0, steps = listOf(WorkoutStep(duration = 10.0, power = 1.0)))),
        )))
        assertTrue(ble.controllable.connect("trainer-1"))
        controller.handleIntent(RideIntent.Start)
        assertEquals(1000.0 / 300.0, assertNotNull(controller.state.value.speedTargetMps), 1e-9)
        // Steps a minute while running, strides in the file, as FIT keeps them.
        for (sec in 1..5) {
            nowMs += 1_000L
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = 180, cadenceRpm = 170))
            runCurrent()
            controller.tickOneSecond()
        }
        assertEquals(170.0, controller.state.value.cadence)
        val run = FitCodec.decodeFit(assertNotNull(store.getActivityFitBlob(assertNotNull(controller.finishAndSave("Run")))))
        assertEquals(setOf<Double?>(85.0), run.filter { it.name == "record" }.map { it.fields.doubleOrNull("cadence") }.toSet())
        controller.dispose()
    }

    suspend fun runCrashRecoveryParityTest(store: DaftStore) = runTest {
        var nowMs = 1_750_001_000_000L
        val trainer = ftmsTrainerConnection()
        val hrm = hrmConnection()
        val transport = RideFakeBleTransport(mapOf("trainer-1" to trainer, "hrm-1" to hrm))
        val ble = BleDeviceManager(transport, backgroundScope, nowMs = { nowMs })
        val kv = RoomKeyValueStore(store, clockMs = { nowMs })

        val controller1 = RideController(
            scope = backgroundScope,
            bleManager = ble,
            store = store,
            kvStore = kv,
            ftp = 250.0,
            weightKg = 75.0,
            timeZone = TimeZone.UTC,
            clockMs = { nowMs },
        )
        assertTrue(ble.controllable.connect("trainer-1"))
        assertTrue(ble.heartRateMonitor.connect("hrm-1"))
        runCurrent()
        controller1.handleIntent(RideIntent.SetControlMode(ControlMode.ERG))
        controller1.handleIntent(RideIntent.SetPowerTarget(210.0))
        controller1.handleIntent(RideIntent.Start)
        runCurrent()

        // 25 ticks; omit HR on ticks 1..10, emit 150 bpm on ticks 11..25 so null-means-missing is verified
        for (sec in 1..25) {
            nowMs += 1_000L
            val power = if (sec % 2 == 0) 220 else 200
            trainer.emitNotify(BleUuids.Characteristics.indoorBikeData, encodeFtmsBikeData(powerWatts = power, cadenceRpm = 90))
            if (sec > 10) {
                hrm.emitNotify(BleUuids.Characteristics.heartRateMeasurement, encodeHr(150))
            }
            runCurrent()
            controller1.tickOneSecond()
            runCurrent()
        }

        val preCrash = assertNotNull(controller1.state.value.summary)
        assertEquals(25, preCrash.seconds)
        assertTrue(abs(preCrash.avgHR - 150.0) <= 1e-9, "Null HR ticks 1..10 must not dilute avgHR; got ${preCrash.avgHR}")
        controller1.dispose()

        // Instantiate a fresh controller against the SAME Room DaftStore and recover
        val controller2 = RideController(
            scope = backgroundScope,
            bleManager = ble,
            store = store,
            kvStore = kv,
            ftp = 250.0,
            weightKg = 75.0,
            timeZone = TimeZone.UTC,
            clockMs = { nowMs },
        )
        assertTrue(controller2.recoverActiveSession())
        val recovered = assertNotNull(controller2.state.value.summary)

        assertEquals(TimerStatus.PAUSED, controller2.state.value.watchStatus)
        assertEquals(preCrash.seconds, recovered.seconds)
        assertTrue(abs(preCrash.avgPower - recovered.avgPower) <= 1e-9)
        assertTrue(abs(preCrash.np - recovered.np) <= 1e-9)
        assertTrue(abs(preCrash.kj - recovered.kj) <= 1e-9)
        assertTrue(abs(preCrash.avgHR - recovered.avgHR) <= 1e-9)
        controller2.dispose()
    }
}
