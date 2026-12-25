package fit.daft.hardware

import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.BleBytes
import fit.daft.hardware.ble.BleConnection
import fit.daft.hardware.ble.BleConnectionState
import fit.daft.hardware.ble.BleDeviceManager
import fit.daft.hardware.ble.BleDiscoveredCharacteristic
import fit.daft.hardware.ble.BleDiscoveredService
import fit.daft.hardware.ble.BleRoleFilter
import fit.daft.hardware.ble.BleSession
import fit.daft.hardware.ble.BleTransport
import fit.daft.hardware.ble.BleUuids
import fit.daft.hardware.ble.BleWriteType
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.ControlMode
import fit.daft.hardware.ble.SensorEvent
import fit.daft.hardware.ble.SensorRole
import fit.daft.hardware.ble.SensorSources
import fit.daft.hardware.ble.TrainerControl
import fit.daft.hardware.gatt.FecCodec
import fit.daft.hardware.gatt.FtmsCodec
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeBleConnection(
    override val deviceId: String,
    override val deviceName: String?,
    private val services: List<BleDiscoveredService>,
    private val reads: Map<String, ByteArray> = emptyMap(),
    private val onWrite: suspend (FakeBleConnection, String, String, ByteArray, BleWriteType) -> Unit = { _, _, _, _, _ -> },
) : BleConnection {
    val stateFlow = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected)
    override val state: StateFlow<BleConnectionState> = stateFlow

    val streams = LinkedHashMap<String, MutableSharedFlow<ByteArray>>()
    val writes = ArrayList<Triple<String, ByteArray, BleWriteType>>()

    fun stream(charUuid: String): MutableSharedFlow<ByteArray> =
        streams.getOrPut(BleUuids.normalizeUuid(charUuid)) {
            MutableSharedFlow(extraBufferCapacity = 64)
        }

    fun emitNotify(charUuid: String, hex: String) {
        stream(charUuid).tryEmit(BleBytes.fromHex(hex))
    }

    fun drop() {
        stateFlow.value = BleConnectionState.Disconnected
    }

    override suspend fun discoverServices(): List<BleDiscoveredService> = services

    override suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray =
        reads[BleUuids.normalizeUuid(characteristicUuid)] ?: ByteArray(0)

    override suspend fun write(
        serviceUuid: String,
        characteristicUuid: String,
        data: ByteArray,
        writeType: BleWriteType,
    ) {
        val norm = BleUuids.normalizeUuid(characteristicUuid)
        writes.add(Triple(norm, data.copyOf(), writeType))
        onWrite(this, BleUuids.normalizeUuid(serviceUuid), norm, data, writeType)
    }

    override fun observe(serviceUuid: String, characteristicUuid: String): Flow<ByteArray> =
        stream(characteristicUuid)

    override suspend fun disconnect() {
        stateFlow.value = BleConnectionState.Disconnected
    }
}

private class FakeBleTransport(
    private val available: Boolean = true,
    private val factory: (String, String?) -> FakeBleConnection,
) : BleTransport {
    val connections = ArrayList<FakeBleConnection>()
    override fun isAvailable(): Boolean = available
    override fun scan(filter: BleRoleFilter): Flow<BleAdvertisement> = emptyFlow()
    override suspend fun connect(deviceId: String, advertisedName: String?): BleConnection {
        val c = factory(deviceId, advertisedName)
        connections.add(c)
        return c
    }
}

private fun ftmsServices(): List<BleDiscoveredService> = listOf(
    BleDiscoveredService(
        uuid = BleUuids.Services.fitnessMachine,
        characteristics = listOf(
            BleDiscoveredCharacteristic(BleUuids.Characteristics.indoorBikeData, BleUuids.Services.fitnessMachine, canNotify = true),
            BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineControlPoint, BleUuids.Services.fitnessMachine, canWrite = true, canNotify = true),
            BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineStatus, BleUuids.Services.fitnessMachine, canNotify = true),
            BleDiscoveredCharacteristic(BleUuids.Characteristics.supportedPowerRange, BleUuids.Services.fitnessMachine, canRead = true),
        ),
    ),
    BleDiscoveredService(
        uuid = BleUuids.Services.battery,
        characteristics = listOf(
            BleDiscoveredCharacteristic(BleUuids.Characteristics.batteryLevel, BleUuids.Services.battery, canRead = true, canNotify = true),
        ),
    ),
)

@OptIn(ExperimentalCoroutinesApi::class)
class BleSessionReplayTest {

    @Test
    fun ftmsRequestControlErgTargetDisconnectAndReconnectReRequestsControl() = runTest {
        val transport = FakeBleTransport { id, name ->
            FakeBleConnection(
                deviceId = id,
                deviceName = name ?: "Kickr Core",
                services = ftmsServices(),
                reads = mapOf(
                    BleUuids.Characteristics.supportedPowerRange to BleBytes.fromHex("000008070100"),
                    BleUuids.Characteristics.batteryLevel to BleBytes.fromHex("55"),
                ),
                onWrite = { conn, _, charUuid, data, _ ->
                    if (charUuid == BleUuids.Characteristics.fitnessMachineControlPoint && data.isNotEmpty()) {
                        val reqOp = BleBytes.u8(data, 0)
                        conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), reqOp.toByte(), 0x01))
                    }
                },
            )
        }

        val session = BleSession(
            role = SensorRole.CONTROLLABLE,
            transport = transport,
            scope = backgroundScope,
            reconnectDelaysMs = listOf(100L),
            lostAfterMs = 5000L,
            nowMs = { testScheduler.currentTime },
        )
        val received = ArrayList<SensorEvent>()
        val collectJob = backgroundScope.launch { session.events.collect { received.add(it) } }
        runCurrent()

        assertTrue(session.connect("trainer-1"))
        runCurrent()
        assertEquals(ConnectionStatus.CONNECTED, session.status.value)

        val firstConn = transport.connections[0]
        assertEquals(
            listOf("00", "07", "050000"),
            firstConn.writes.map { BleBytes.toHex(it.second) },
        )

        // Battery read should have emitted 85%
        assertTrue(received.any { it is SensorEvent.Battery && it.percent == 85 })

        // ERG target write (250 W)
        session.setPowerTarget(250.0)
        runCurrent()
        advanceUntilIdle()
        assertEquals("05fa00", BleBytes.toHex(firstConn.writes.last().second))

        // Unexpected disconnect triggers auto-reconnect + re-requests control + re-applies target
        firstConn.drop()
        advanceTimeBy(150L)
        advanceUntilIdle()

        assertEquals(2, transport.connections.size)
        val secondConn = transport.connections[1]
        assertEquals(
            listOf("00", "07", "05fa00"),
            secondConn.writes.map { BleBytes.toHex(it.second) },
        )

        // Disconnect sends release resistance
        session.disconnect()
        assertEquals(ConnectionStatus.DISCONNECTED, session.status.value)
        assertEquals("0400", BleBytes.toHex(secondConn.writes.last().second))
        collectJob.cancel()
    }

    /** The app never starts a belt: a workout's speed waits until the runner has it moving, and through a pause. */
    @Test
    fun treadmillGetsASpeedOnlyWhileItsBeltMoves() = runTest {
        val services = listOf(
            BleDiscoveredService(
                uuid = BleUuids.Services.fitnessMachine,
                characteristics = listOf(
                    BleDiscoveredCharacteristic(BleUuids.Characteristics.treadmillData, BleUuids.Services.fitnessMachine, canNotify = true),
                    BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineControlPoint, BleUuids.Services.fitnessMachine, canWrite = true, canNotify = true),
                ),
            ),
        )
        val transport = FakeBleTransport { id, name ->
            FakeBleConnection(id, name ?: "Belt", services, onWrite = { conn, _, charUuid, data, _ ->
                if (data.isNotEmpty()) conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), data[0], 0x01))
            })
        }
        val session = BleSession(role = SensorRole.CONTROLLABLE, transport = transport, scope = backgroundScope, nowMs = { testScheduler.currentTime })
        assertTrue(session.connect("belt"))
        runCurrent()
        val conn = transport.connections.single()
        fun speeds() = conn.writes.map { BleBytes.toHex(it.second) }.filter { it.startsWith("02") }
        fun belt(kmh: String) = conn.emitNotify(BleUuids.Characteristics.treadmillData, "0000$kmh")

        session.setTreadmillTargets(3.0, 1.0)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(emptyList(), speeds(), "standing still")

        belt("2003") // 8 km/h
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(emptyList(), speeds(), "just started")
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf("023804"), speeds()) // 10.8 km/h

        session.holdTreadmill(true)
        session.setTreadmillTargets(4.0, 1.0)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, speeds().size, "paused")
        session.holdTreadmill(false)
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals("02a005", speeds().last()) // 14.4 km/h

        val sent = speeds().size
        belt("0000")
        runCurrent()
        session.setTreadmillTargets(3.5, 1.0)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(sent, speeds().size, "stopped by the runner")
        assertFalse(conn.writes.any { BleBytes.toHex(it.second).take(2) in listOf("07", "08") }, "the belt is never started or stopped")
    }

    @Test
    fun trainerControlHandlesNotSupportedFallbackNotPermittedRetryAndDedupe() = runTest {
        val sent = ArrayList<String>()
        var failNotPermittedOnce = true
        lateinit var tc: TrainerControl

        tc = TrainerControl(
            scope = backgroundScope,
            replies = true,
            timeoutMs = 500L,
            retryMs = 0L,
            write = { bytes ->
                val hex = BleBytes.toHex(bytes)
                sent.add(hex)
                val op = BleBytes.u8(bytes, 0)
                when {
                    // Release resistance unsupported -> fallback to level road sim
                    op == FtmsCodec.OpCode.SET_TARGET_RESISTANCE_LEVEL ->
                        tc.onReply(FtmsCodec.ControlPointResponse(0x80, op, FtmsCodec.ResultCode.OP_CODE_NOT_SUPPORTED, false))
                    // First target power fails with CONTROL_NOT_PERMITTED -> auto RequestControl then retry
                    op == FtmsCodec.OpCode.SET_TARGET_POWER && failNotPermittedOnce -> {
                        failNotPermittedOnce = false
                        tc.onReply(FtmsCodec.ControlPointResponse(0x80, op, FtmsCodec.ResultCode.CONTROL_NOT_PERMITTED, false))
                    }
                    else ->
                        tc.onReply(FtmsCodec.ControlPointResponse(0x80, op, FtmsCodec.ResultCode.SUCCESS, true))
                }
            },
        )

        // 1. Target power with CONTROL_NOT_PERMITTED -> RequestControl -> retry
        assertTrue(tc.target(TrainerControl.Command(FtmsCodec.encodeTargetPower(200.0), "ERG 200 W")))
        assertEquals(listOf("05c800", "00", "05c800"), sent)

        // 2. Confirmed-hex dedupe skips identical target
        assertTrue(tc.target(TrainerControl.Command(FtmsCodec.encodeTargetPower(200.0), "ERG 200 W")))
        assertEquals(listOf("05c800", "00", "05c800"), sent)

        // 3. OP_CODE_NOT_SUPPORTED falls back to level road simulation
        val fallback = TrainerControl.Command(FtmsCodec.encodeIndoorBikeSimulation(grade = 0.0), "Level road")
        assertTrue(tc.target(TrainerControl.Command(FtmsCodec.encodeResistancePercent(0.0), "Release", fallback = fallback)))
        assertEquals(listOf("05c800", "00", "05c800", "0400", "11000000002833"), sent)
        tc.close()
    }

    @Test
    fun ftmsControlPermissionLostRegainsWithPauseGuard() = runTest {
        var now = 10_000L
        val transport = FakeBleTransport { id, name ->
            FakeBleConnection(
                deviceId = id,
                deviceName = name ?: "Trainer",
                services = ftmsServices(),
                onWrite = { conn, _, charUuid, data, _ ->
                    if (charUuid == BleUuids.Characteristics.fitnessMachineControlPoint && data.isNotEmpty()) {
                        conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), data[0], 0x01))
                    }
                },
            )
        }
        val session = BleSession(
            role = SensorRole.CONTROLLABLE,
            transport = transport,
            scope = backgroundScope,
            nowMs = { now },
        )
        assertTrue(session.connect("t-lost"))
        runCurrent()
        advanceUntilIdle()
        val conn = transport.connections[0]
        session.setPowerTarget(220.0)
        runCurrent()
        advanceUntilIdle()
        val countBefore = conn.writes.size

        // First controlPermissionLost regains control + resends target
        conn.emitNotify(BleUuids.Characteristics.fitnessMachineStatus, "ff")
        runCurrent()
        advanceUntilIdle()
        val afterFirst = conn.writes.drop(countBefore).map { BleBytes.toHex(it.second) }
        assertEquals(listOf("00", "05dc00"), afterFirst)

        // Second within REGAIN_PAUSE_MS (5000 ms) does NOT storm RequestControl
        now += 1000L
        conn.emitNotify(BleUuids.Characteristics.fitnessMachineStatus, "ff")
        runCurrent()
        advanceUntilIdle()
        assertEquals(countBefore + 2, conn.writes.size)

        // After REGAIN_PAUSE_MS it regains again
        now += BleSession.REGAIN_PAUSE_MS
        conn.emitNotify(BleUuids.Characteristics.fitnessMachineStatus, "ff")
        runCurrent()
        advanceUntilIdle()
        assertEquals(countBefore + 4, conn.writes.size)
        session.disconnect()
    }

    @Test
    fun fecMultiPageStreamAndControlWritesWithoutResponse() = runTest {
        val fecServices = listOf(
            BleDiscoveredService(
                uuid = BleUuids.Services.fec,
                characteristics = listOf(
                    BleDiscoveredCharacteristic(BleUuids.Characteristics.fecNotify, BleUuids.Services.fec, canNotify = true),
                    BleDiscoveredCharacteristic(BleUuids.Characteristics.fecWrite, BleUuids.Services.fec, canWriteWithoutResponse = true),
                ),
            ),
        )
        val transport = FakeBleTransport { id, name -> FakeBleConnection(id, name ?: "Tacx Neo", fecServices) }
        val session = BleSession(role = SensorRole.CONTROLLABLE, transport = transport, scope = backgroundScope)
        val events = ArrayList<SensorEvent>()
        val job = backgroundScope.launch { session.events.collect { events.add(it) } }
        runCurrent()

        assertTrue(session.connect("tacx-1"))
        runCurrent()
        val conn = transport.connections[0]

        // Page 16 (speed 8.5, HR 148) + Page 25 (power 298, cadence 92) + bad checksum (ignored)
        conn.emitNotify(BleUuids.Characteristics.fecNotify, "a4094e051019782d342194003b")
        conn.emitNotify(BleUuids.Characteristics.fecNotify, "a4094e05192a5c204e2a3100fc")
        conn.emitNotify(BleUuids.Characteristics.fecNotify, "a4094e05192a5c204e2a310003")
        runCurrent()

        assertTrue(events.any { it is SensorEvent.Power && it.watts == 298 })
        assertTrue(events.any { it is SensorEvent.Cadence && it.rpm == 92 })
        assertTrue(events.any { it is SensorEvent.Speed && kotlin.math.abs(it.mps - 8.5) < 1e-9 })

        // Control writes use FE-C framing + WITHOUT_RESPONSE
        session.setPowerTarget(250.0)
        runCurrent()
        advanceUntilIdle()
        val w = conn.writes.last()
        assertEquals(BleWriteType.WITHOUT_RESPONSE, w.third)
        assertEquals(BleBytes.toHex(FecCodec.encodeFecTargetPower(250.0)), BleBytes.toHex(w.second))

        session.setControlMode(ControlMode.SIM)
        session.setSlopeTarget(6.5)
        runCurrent()
        advanceUntilIdle()
        assertEquals(
            BleBytes.toHex(FecCodec.encodeFecTrackResistance(grade = 6.5, crr = 0.004)),
            BleBytes.toHex(conn.writes.last().second),
        )
        session.disconnect()
        job.cancel()
    }

    @Test
    fun powerMatchIsolationAndSensorSourcesPriorityRouting() = runTest {
        val sources = SensorSources()
        val transport = FakeBleTransport { id, name ->
            FakeBleConnection(
                deviceId = id,
                deviceName = name ?: id,
                services = ftmsServices(),
                onWrite = { conn, _, charUuid, data, _ ->
                    if (charUuid == BleUuids.Characteristics.fitnessMachineControlPoint && data.isNotEmpty()) {
                        conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), data[0], 0x01))
                    }
                },
            )
        }
        val manager = BleDeviceManager(transport, backgroundScope, sources = sources)
        val events = ArrayList<SensorEvent>()
        val job = backgroundScope.launch { manager.events.collect { events.add(it) } }
        runCurrent()

        assertTrue(manager.controllable.connect("kickr"))
        runCurrent()

        // Power Match adds offset to ERG command without mutating powerTarget
        manager.controllable.setPowerTarget(250.0)
        manager.controllable.updatePowerMatchOffset(offset = -12.0, active = true)
        runCurrent()
        advanceUntilIdle()
        assertEquals(250.0, manager.controllable.powerTarget)
        assertEquals(238, manager.controllable.effectiveErgWatts())
        assertEquals(
            BleBytes.toHex(FtmsCodec.encodeTargetPower(238.0)),
            BleBytes.toHex(transport.connections[0].writes.last().second),
        )

        // When ANT+ holds control, BLE controllable yields control
        sources.assign("control", SensorRole.ANT_CONTROLLABLE_ID)
        assertFalse(manager.controllable.canControlTrainer())

        // Secondary power meter emits power with isPrimary=false until assigned
        val pmConn = FakeBleConnection(
            deviceId = "pm-1",
            deviceName = "Assioma",
            services = listOf(
                BleDiscoveredService(
                    uuid = BleUuids.Services.cyclingPower,
                    characteristics = listOf(
                        BleDiscoveredCharacteristic(BleUuids.Characteristics.cyclingPowerMeasurement, BleUuids.Services.cyclingPower, canNotify = true),
                    ),
                ),
            ),
        )
        val pmTransport = FakeBleTransport { _, _ -> pmConn }
        val pmSession = BleSession(SensorRole.POWER_METER, pmTransport, backgroundScope, sources = sources)
        val pmEvents = ArrayList<SensorEvent>()
        val pmJob = backgroundScope.launch { pmSession.events.collect { pmEvents.add(it) } }
        runCurrent()
        assertTrue(pmSession.connect("pm-1"))
        runCurrent()

        pmConn.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, "00000901")
        runCurrent()
        assertTrue(pmEvents.any { it is SensorEvent.Power && it.watts == 265 && !it.isPrimary })

        sources.assign("power", SensorRole.POWER_METER.identifier)
        pmConn.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, "00002c01")
        runCurrent()
        assertTrue(pmEvents.any { it is SensorEvent.Power && it.watts == 300 && it.isPrimary })

        // Disconnect all cleanly
        sources.assign("control", SensorRole.CONTROLLABLE.identifier)
        manager.disconnectAll()
        pmSession.disconnect()
        job.cancel()
        pmJob.cancel()
    }

    @Test
    fun multiProfileSessionRoutesHrsMoxyCoreRscAndObc() = runTest {
        val services = listOf(
            BleDiscoveredService(
                BleUuids.Services.heartRate,
                listOf(BleDiscoveredCharacteristic(BleUuids.Characteristics.heartRateMeasurement, BleUuids.Services.heartRate, canNotify = true)),
            ),
            BleDiscoveredService(
                BleUuids.Services.smo2,
                listOf(BleDiscoveredCharacteristic(BleUuids.Characteristics.smo2Measurement, BleUuids.Services.smo2, canNotify = true)),
            ),
            BleDiscoveredService(
                BleUuids.Services.coreTemp,
                listOf(BleDiscoveredCharacteristic(BleUuids.Characteristics.coreTempMeasurement, BleUuids.Services.coreTemp, canNotify = true)),
            ),
            BleDiscoveredService(
                BleUuids.Services.runningSpeedCadence,
                listOf(BleDiscoveredCharacteristic(BleUuids.Characteristics.rscMeasurement, BleUuids.Services.runningSpeedCadence, canNotify = true)),
            ),
            BleDiscoveredService(
                BleUuids.Services.openBikeControl,
                listOf(BleDiscoveredCharacteristic(BleUuids.Characteristics.openBikeControlButtonState, BleUuids.Services.openBikeControl, canNotify = true)),
            ),
        )
        val transport = FakeBleTransport { id, name -> FakeBleConnection(id, name ?: "Combo", services) }
        val session = BleSession(SensorRole.HEART_RATE_MONITOR, transport, backgroundScope)
        val events = ArrayList<SensorEvent>()
        val job = backgroundScope.launch { session.events.collect { events.add(it) } }
        runCurrent()

        assertTrue(session.connect("combo-1"))
        runCurrent()
        val conn = transport.connections[0]

        conn.emitNotify(BleUuids.Characteristics.heartRateMeasurement, "1e9cc2010c032503")
        conn.emitNotify(BleUuids.Characteristics.smo2Measurement, "01451a181add04")
        conn.emitNotify(BleUuids.Characteristics.coreTempMeasurement, "17e40ed40d000005a5")
        conn.emitNotify(BleUuids.Characteristics.rscMeasurement, "078003b2760079cc0000")
        conn.emitNotify(BleUuids.Characteristics.openBikeControlButtonState, "013501")
        runCurrent()

        assertTrue(events.any { it is SensorEvent.HeartRate && it.bpm == 156 && it.isPrimary })
        assertTrue(events.any { it is SensorEvent.RrIntervals && it.intervalsSec == listOf(0.762, 0.786) })
        assertTrue(events.any { it is SensorEvent.Metric && it.name == "smo2" && it.value == 67.25 })
        assertTrue(events.any { it is SensorEvent.Metric && it.name == "thb" && it.value == 12.45 })
        assertTrue(events.any { it is SensorEvent.Metric && it.name == "coreBodyTemperature" && it.value == 38.12 })
        assertTrue(events.any { it is SensorEvent.Speed && it.mps == 3.5 })
        assertTrue(events.any { it is SensorEvent.ObcButtons && it.messages.single().action == "lap" })

        session.disconnect()
        job.cancel()
    }
}
