package fit.daft.feature.devices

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
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.training.history.KeyValueStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class DevMemoryKv : KeyValueStore {
    val data = LinkedHashMap<String, String>()
    override fun getString(key: String): String? = data[key]
    override fun putString(key: String, value: String) {
        data[key] = value
    }
}

private class DevFakeBleConnection(
    override val deviceId: String,
    override val deviceName: String?,
    private val services: List<BleDiscoveredService>,
    private val reads: Map<String, ByteArray> = emptyMap(),
    private val onWrite: suspend (DevFakeBleConnection, String, ByteArray) -> Unit = { _, _, _ -> },
) : BleConnection {
    val stateFlow = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected)
    override val state: StateFlow<BleConnectionState> = stateFlow
    val streams = LinkedHashMap<String, MutableSharedFlow<ByteArray>>()

    fun stream(charUuid: String): MutableSharedFlow<ByteArray> =
        streams.getOrPut(BleUuids.normalizeUuid(charUuid)) { MutableSharedFlow(extraBufferCapacity = 64) }

    fun emitNotify(charUuid: String, bytes: ByteArray) {
        stream(charUuid).tryEmit(bytes)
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
        onWrite(this, BleUuids.normalizeUuid(characteristicUuid), data)
    }

    override fun observe(serviceUuid: String, characteristicUuid: String): Flow<ByteArray> = stream(characteristicUuid)
    override suspend fun disconnect() {
        stateFlow.value = BleConnectionState.Disconnected
    }
}

private class DevFakeTransport(
    private val ads: List<BleAdvertisement>,
    private val factory: (String, String?) -> DevFakeBleConnection,
) : BleTransport {
    val created = LinkedHashMap<String, DevFakeBleConnection>()
    override fun isAvailable(): Boolean = true
    override fun scan(filter: BleRoleFilter): Flow<BleAdvertisement> = flowOf(*ads.toTypedArray())
    override suspend fun connect(deviceId: String, advertisedName: String?): BleConnection {
        val c = factory(deviceId, advertisedName)
        created[deviceId] = c
        return c
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DevicesControllerTest {

    @Test
    fun scanPairDropoutReconnectPowerMatchAndSpinDownFlow() = runTest {
        val ads = listOf(
            BleAdvertisement("trn-1", "Wahoo Kickr", rssi = -55, serviceUuids = listOf(BleUuids.Services.fitnessMachine)),
            BleAdvertisement("pm-1", "Assioma Duo", rssi = -62, serviceUuids = listOf(BleUuids.Services.cyclingPower)),
            BleAdvertisement("hrm-1", "Polar H10", rssi = -58, serviceUuids = listOf(BleUuids.Services.heartRate)),
        )
        val transport = DevFakeTransport(ads) { id, name ->
            when (id) {
                "trn-1" -> DevFakeBleConnection(
                    deviceId = id,
                    deviceName = name,
                    services = listOf(
                        BleDiscoveredService(
                            uuid = BleUuids.Services.fitnessMachine,
                            characteristics = listOf(
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.indoorBikeData, BleUuids.Services.fitnessMachine, canNotify = true),
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineControlPoint, BleUuids.Services.fitnessMachine, canWrite = true, canNotify = true),
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.fitnessMachineStatus, BleUuids.Services.fitnessMachine, canNotify = true),
                            ),
                        ),
                        BleDiscoveredService(
                            uuid = BleUuids.Services.battery,
                            characteristics = listOf(
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.batteryLevel, BleUuids.Services.battery, canRead = true),
                            ),
                        ),
                    ),
                    reads = mapOf(BleUuids.Characteristics.batteryLevel to byteArrayOf(82)),
                    onWrite = { conn, charUuid, data ->
                        if (charUuid == BleUuids.Characteristics.fitnessMachineControlPoint && data.isNotEmpty()) {
                            val op = BleBytes.u8(data, 0)
                            if (op == 0x13 && data.size >= 2 && data[1].toInt() == 0x01) {
                                // Spin-down start response with target speeds 36.00..38.00 km/h
                                val resp = ByteArray(7)
                                resp[0] = 0x80.toByte()
                                resp[1] = 0x13
                                resp[2] = 0x01
                                BleBytes.writeU16Le(resp, 3, 3600)
                                BleBytes.writeU16Le(resp, 5, 3800)
                                conn.stream(charUuid).tryEmit(resp)
                            } else {
                                conn.stream(charUuid).tryEmit(byteArrayOf(0x80.toByte(), op.toByte(), 0x01))
                            }
                        }
                    },
                )
                "pm-1" -> DevFakeBleConnection(
                    deviceId = id,
                    deviceName = name,
                    services = listOf(
                        BleDiscoveredService(
                            uuid = BleUuids.Services.cyclingPower,
                            characteristics = listOf(
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.cyclingPowerMeasurement, BleUuids.Services.cyclingPower, canNotify = true),
                            ),
                        ),
                    ),
                )
                else -> DevFakeBleConnection(
                    deviceId = id,
                    deviceName = name,
                    services = listOf(
                        BleDiscoveredService(
                            uuid = BleUuids.Services.heartRate,
                            characteristics = listOf(
                                BleDiscoveredCharacteristic(BleUuids.Characteristics.heartRateMeasurement, BleUuids.Services.heartRate, canNotify = true),
                            ),
                        ),
                    ),
                )
            }
        }

        val kv = DevMemoryKv()
        val ble = BleDeviceManager(transport, backgroundScope, reconnectDelaysMs = listOf(10_000L), nowMs = { testScheduler.currentTime })
        var pmCallbackValue: Boolean? = null
        val controller = DevicesController(
            scope = backgroundScope,
            bleManager = ble,
            transport = transport,
            kvStore = kv,
            onPowerMatchChanged = { pmCallbackValue = it },
            todayLocalIso = { "2026-12-20" },
        )

        // 1. Scan finds peripherals
        controller.startScan(SensorRole.CONTROLLABLE)
        runCurrent()
        assertEquals(3, controller.state.value.discoveredDevices.size)

        // 2. Pair all three roles
        assertTrue(controller.connectDevice(SensorRole.CONTROLLABLE, "trn-1", "Wahoo Kickr"))
        assertTrue(controller.connectDevice(SensorRole.POWER_METER, "pm-1", "Assioma Duo"))
        assertTrue(controller.connectDevice(SensorRole.HEART_RATE_MONITOR, "hrm-1", "Polar H10"))
        runCurrent()

        val afterPair = controller.state.value
        assertEquals(ConnectionStatus.CONNECTED, afterPair.roles.getValue(SensorRole.CONTROLLABLE).status)
        assertEquals(82, afterPair.roles.getValue(SensorRole.CONTROLLABLE).batteryPercent)
        assertTrue(afterPair.roles.getValue(SensorRole.CONTROLLABLE).supportsSpinDown)
        assertTrue(afterPair.powerMatchEligible, "Separate PM + trainer should make Power Match eligible")

        // Enable Power Match
        controller.handleIntent(DevicesIntent.SetPowerMatchEnabled(true))
        assertTrue(controller.state.value.powerMatchEnabled)
        assertEquals(true, pmCallbackValue)

        // 3. Verify live telemetry preview
        val pmConn = transport.created.getValue("pm-1")
        val pwrBytes = ByteArray(4).also {
            BleBytes.writeU16Le(it, 0, 0)
            BleBytes.writeS16Le(it, 2, 235)
        }
        pmConn.emitNotify(BleUuids.Characteristics.cyclingPowerMeasurement, pwrBytes)
        runCurrent()
        assertEquals("235 W", controller.state.value.roles.getValue(SensorRole.POWER_METER).liveValueText)

        // 4. Unexpected trainer dropout sets dropoutRoles -> reconnect clears it
        val trnConn = transport.created.getValue("trn-1")
        trnConn.drop()
        advanceTimeBy(3_500L) // > LOST_AFTER_MS (3000ms)
        runCurrent()
        assertTrue(SensorRole.CONTROLLABLE in controller.state.value.dropoutRoles)

        assertTrue(controller.connectDevice(SensorRole.CONTROLLABLE, "trn-1", "Wahoo Kickr"))
        runCurrent()
        assertFalse(SensorRole.CONTROLLABLE in controller.state.value.dropoutRoles)

        // 5. FTMS Spin-Down state machine: IDLE -> REQUESTING -> PEDAL_UP -> COASTING -> SUCCESS
        assertTrue(controller.startSpinDown())
        runCurrent()
        assertEquals(SpinDownPhase.PEDAL_UP, controller.state.value.spinDown.phase)
        assertEquals(36.0, controller.state.value.spinDown.targetSpeedLowKmh)
        assertEquals(38.0, controller.state.value.spinDown.targetSpeedHighKmh)

        val reconnectedTrainer = transport.created.getValue("trn-1")
        reconnectedTrainer.emitNotify(BleUuids.Characteristics.fitnessMachineStatus, byteArrayOf(0x14, 0x04))
        runCurrent()
        assertEquals(SpinDownPhase.COASTING, controller.state.value.spinDown.phase)

        reconnectedTrainer.emitNotify(BleUuids.Characteristics.fitnessMachineStatus, byteArrayOf(0x14, 0x02))
        runCurrent()
        val done = controller.state.value.spinDown
        assertEquals(SpinDownPhase.SUCCESS, done.phase)
        assertEquals(0, assertNotNull(done.reminderEntry).rides)
        assertEquals("2026-12-20", done.reminderEntry.at)
        assertFalse(done.reminderDue)

        // 6. Ten counted rides bring the reminder at the next connect; short rides don't count
        val said = mutableListOf<String>()
        controller.onMessage = { said += it }
        controller.rideSaved(300.0)
        repeat(10) { controller.rideSaved(3600.0) }
        assertEquals(10, controller.state.value.spinDown.reminderEntry?.rides)
        assertTrue(controller.state.value.spinDown.reminderDue)
        assertTrue(controller.connectDevice(SensorRole.CONTROLLABLE, "trn-1", "Wahoo Kickr"))
        assertTrue(said.single().startsWith("10 rides since"), said.toString())
        // marked as done in the maker's app
        controller.handleIntent(DevicesIntent.MarkSpinDownDone)
        assertEquals(0, controller.state.value.spinDown.reminderEntry?.rides)

        controller.dispose()
    }
}
