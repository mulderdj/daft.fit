package fit.daft.feature.devices

import fit.daft.domain.spindown.SpinDownEntry
import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import kotlinx.serialization.Serializable

@Serializable
data class SavedSensorRecord(
    val roleKey: String,
    val deviceId: String,
    val name: String,
)

data class SensorRoleUiState(
    val role: SensorRole,
    val status: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val savedDeviceId: String? = null,
    val savedDeviceName: String? = null,
    val batteryPercent: Int? = null,
    val liveValueText: String? = null,
    val isDroppedOut: Boolean = false,
    val supportsSpinDown: Boolean = false,
)

enum class SpinDownPhase {
    IDLE,
    REQUESTING,
    PEDAL_UP,
    COASTING,
    SUCCESS,
    ERROR,
}

data class SpinDownUiState(
    val phase: SpinDownPhase = SpinDownPhase.IDLE,
    val targetSpeedLowKmh: Double? = null,
    val targetSpeedHighKmh: Double? = null,
    val currentSpeedKmh: Double? = null,
    val reminderDue: Boolean = false,
    val reminderEntry: SpinDownEntry? = null,
    val message: String? = null,
)

data class DevicesUiState(
    val bleAvailable: Boolean = true,
    val scanning: Boolean = false,
    val scanRole: SensorRole? = null,
    val discoveredDevices: List<BleAdvertisement> = emptyList(),
    val roles: Map<SensorRole, SensorRoleUiState> = SensorRole.entries.associateWith { SensorRoleUiState(role = it) },
    val autoReconnectEnabled: Boolean = true,
    val powerMatchEnabled: Boolean = false,
    val powerMatchEligible: Boolean = false,
    val powerMatchStatusText: String = "Connect trainer and separate power meter",
    val dropoutRoles: List<SensorRole> = emptyList(),
    /** What each connected sensor gives: its last value, by measurement and by the sensor's identifier. */
    val provided: Map<String, Map<String, Double>> = emptyMap(),
    /** The sensor that counts for each measurement. */
    val sources: Map<String, String> = emptyMap(),
    val spinDown: SpinDownUiState = SpinDownUiState(),
    val showSpinDownDialog: Boolean = false,
    val errorMessage: String? = null,
)
