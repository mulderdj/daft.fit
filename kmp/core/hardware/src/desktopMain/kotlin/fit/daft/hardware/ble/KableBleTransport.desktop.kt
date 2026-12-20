package fit.daft.hardware.ble

import com.juul.kable.Bluetooth
import com.juul.kable.ExperimentalApi
import com.juul.kable.Peripheral
import com.juul.kable.Scanner
import com.juul.kable.State
import com.juul.kable.WriteType
import com.juul.kable.characteristicOf
import com.juul.kable.notify
import com.juul.kable.read
import com.juul.kable.toIdentifier
import com.juul.kable.write
import com.juul.kable.writeWithoutResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class, ExperimentalApi::class)
private class KableDesktopConnection(
    override val deviceId: String,
    override val deviceName: String?,
    private val peripheral: Peripheral,
    private val scope: CoroutineScope,
) : BleConnection {
    private val writeMutex = Mutex()

    override val state: StateFlow<BleConnectionState> = peripheral.state
        .map { st ->
            when (st) {
                is State.Connected -> BleConnectionState.Connected
                is State.Connecting -> BleConnectionState.Connecting
                is State.Disconnecting -> BleConnectionState.Disconnecting
                is State.Disconnected -> BleConnectionState.Disconnected
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, BleConnectionState.Connecting)

    override suspend fun discoverServices(): List<BleDiscoveredService> {
        val list = peripheral.services.value.orEmpty()
        return list.map { svc ->
            BleDiscoveredService(
                uuid = svc.serviceUuid.toString().lowercase(),
                characteristics = svc.characteristics.map { ch ->
                    BleDiscoveredCharacteristic(
                        uuid = ch.characteristicUuid.toString().lowercase(),
                        serviceUuid = svc.serviceUuid.toString().lowercase(),
                        canRead = ch.properties.read,
                        canWrite = ch.properties.write,
                        canWriteWithoutResponse = ch.properties.writeWithoutResponse,
                        canNotify = ch.properties.notify,
                    )
                },
            )
        }
    }

    override suspend fun read(serviceUuid: String, characteristicUuid: String): ByteArray {
        val ch = characteristicOf(Uuid.parse(serviceUuid), Uuid.parse(characteristicUuid))
        return writeMutex.withLock { peripheral.read(ch) }
    }

    override suspend fun write(
        serviceUuid: String,
        characteristicUuid: String,
        data: ByteArray,
        writeType: BleWriteType,
    ) {
        val ch = characteristicOf(Uuid.parse(serviceUuid), Uuid.parse(characteristicUuid))
        val kableType = if (writeType == BleWriteType.WITHOUT_RESPONSE) {
            WriteType.WithoutResponse
        } else {
            WriteType.WithResponse
        }
        writeMutex.withLock { peripheral.write(ch, data, kableType) }
    }

    override fun observe(serviceUuid: String, characteristicUuid: String): Flow<ByteArray> {
        val ch = characteristicOf(Uuid.parse(serviceUuid), Uuid.parse(characteristicUuid))
        return peripheral.observe(ch)
    }

    override suspend fun disconnect() {
        runCatching { peripheral.disconnect() }
        runCatching { peripheral.close() }
    }
}

/**
 * Desktop JVM BLE transport backed by Kable `0.43.0` (`kable-btleplug-ffi`:
 * Linux BlueZ / Windows WinRT / macOS CoreBluetooth). Degrades cleanly when no
 * Bluetooth adapter or BlueZ D-Bus daemon is available.
 */
@OptIn(ExperimentalUuidApi::class, ExperimentalApi::class)
class KableDesktopBleTransport : BleTransport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun isAvailable(): Boolean = runCatching {
        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(1_000L) { Bluetooth.isSupported() } ?: false
        }
    }.getOrDefault(false)

    override fun scan(filter: BleRoleFilter): Flow<BleAdvertisement> {
        if (!isAvailable()) return emptyFlow()
        return runCatching {
            val scanner = Scanner {
                filters {
                    for (svc in filter.requiredServices) {
                        match { services = listOf(Uuid.parse(svc)) }
                    }
                }
            }
            scanner.advertisements
                .map { adv ->
                    BleAdvertisement(
                        id = adv.identifier.toString(),
                        name = adv.name,
                        rssi = adv.rssi,
                        serviceUuids = adv.uuids.map { it.toString().lowercase() },
                    )
                }
                .catch { /* degrade cleanly when adapter/BlueZ drops */ }
        }.getOrDefault(emptyFlow())
    }

    override suspend fun connect(deviceId: String, advertisedName: String?): BleConnection {
        val peripheral = Peripheral(deviceId.toIdentifier())
        peripheral.connect()
        return KableDesktopConnection(
            deviceId = deviceId,
            deviceName = advertisedName ?: runCatching { peripheral.name }.getOrNull(),
            peripheral = peripheral,
            scope = scope,
        )
    }
}

actual object PlatformBleTransports {
    actual fun create(): BleTransport = KableDesktopBleTransport()
}
