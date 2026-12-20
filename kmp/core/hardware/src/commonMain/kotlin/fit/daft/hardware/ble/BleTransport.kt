package fit.daft.hardware.ble

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class BleAdvertisement(
    val id: String,
    val name: String?,
    val rssi: Int = 0,
    val serviceUuids: List<String> = emptyList(),
)

sealed class BleConnectionState {
    data object Disconnected : BleConnectionState()
    data object Connecting : BleConnectionState()
    data object Connected : BleConnectionState()
    data object Disconnecting : BleConnectionState()
}

data class BleDiscoveredCharacteristic(
    val uuid: String,
    val serviceUuid: String,
    val canRead: Boolean = false,
    val canWrite: Boolean = false,
    val canWriteWithoutResponse: Boolean = false,
    val canNotify: Boolean = false,
)

data class BleDiscoveredService(
    val uuid: String,
    val characteristics: List<BleDiscoveredCharacteristic>,
)

enum class BleWriteType {
    WITH_RESPONSE,
    WITHOUT_RESPONSE,
}

/**
 * Active GATT connection handle over a platform transport (Kable on Android/Desktop,
 * or `FakeBleTransport` in `commonTest`).
 */
interface BleConnection {
    val deviceId: String
    val deviceName: String?
    val state: StateFlow<BleConnectionState>

    suspend fun discoverServices(): List<BleDiscoveredService>
    suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray
    suspend fun write(
        serviceUuid: String,
        characteristicUuid: String,
        data: ByteArray,
        writeType: BleWriteType = BleWriteType.WITH_RESPONSE,
    )

    fun observe(serviceUuid: String, characteristicUuid: String): Flow<ByteArray>
    suspend fun disconnect()
}

/**
 * Platform-agnostic BLE transport boundary keeping all 10 GATT profiles, trainer
 * control queues, and sensor-role sessions 100% pure in `commonMain`.
 */
interface BleTransport {
    fun isAvailable(): Boolean
    fun scan(filter: BleRoleFilter): Flow<BleAdvertisement>
    suspend fun connect(deviceId: String, advertisedName: String? = null): BleConnection
}

expect object PlatformBleTransports {
    fun create(): BleTransport
}
