package fit.daft.feature.devices

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import fit.daft.domain.spindown.SpinDownEntry
import fit.daft.hardware.ble.BleAdvertisement
import fit.daft.hardware.ble.ConnectionStatus
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftTheme
import fit.daft.ui.designsystem.DaftThemeMode
import org.junit.Assert.assertEquals
import org.junit.Test

class DevicesRenderSmokeTest {

    private fun render(
        width: Int = 800,
        height: Int = 900,
        mode: DaftThemeMode = DaftThemeMode.DARK,
        content: @Composable () -> Unit,
    ) {
        val scene = ImageComposeScene(width = width, height = height) {
            DaftTheme(mode = mode) { content() }
        }
        try {
            val img = scene.render(nanoTime = 1_000_000L)
            assertEquals(width, img.width)
            assertEquals(height, img.height)
        } finally {
            scene.close()
        }
    }

    private fun sampleState(scanning: Boolean = false, dropout: Boolean = false): DevicesUiState {
        val roles = SensorRole.entries.associateWith { role ->
            when (role) {
                SensorRole.CONTROLLABLE -> SensorRoleUiState(
                    role = role,
                    status = if (dropout) ConnectionStatus.CONNECTING else ConnectionStatus.CONNECTED,
                    deviceId = "trn-1",
                    deviceName = "Kickr Core",
                    savedDeviceId = "trn-1",
                    savedDeviceName = "Kickr Core",
                    batteryPercent = 85,
                    liveValueText = "218 W",
                    isDroppedOut = dropout,
                    supportsSpinDown = !dropout,
                )
                SensorRole.HEART_RATE_MONITOR -> SensorRoleUiState(
                    role = role,
                    status = ConnectionStatus.CONNECTED,
                    deviceId = "hrm-1",
                    deviceName = "Polar H10",
                    batteryPercent = 64,
                    liveValueText = "151 bpm",
                )
                else -> SensorRoleUiState(role = role)
            }
        }
        return DevicesUiState(
            bleAvailable = true,
            scanning = scanning,
            scanRole = if (scanning) SensorRole.POWER_METER else null,
            discoveredDevices = if (scanning) {
                listOf(BleAdvertisement("pm-1", "Assioma Duo", rssi = -60))
            } else emptyList(),
            roles = roles,
            powerMatchEnabled = true,
            powerMatchEligible = true,
            powerMatchStatusText = "Active in ERG mode",
            dropoutRoles = if (dropout) listOf(SensorRole.CONTROLLABLE) else emptyList(),
            spinDown = SpinDownUiState(
                phase = SpinDownPhase.PEDAL_UP,
                targetSpeedLowKmh = 36.0,
                targetSpeedHighKmh = 38.0,
                currentSpeedKmh = 31.4,
                reminderDue = true,
                reminderEntry = SpinDownEntry(name = "Kickr Core", every = 10, rides = 10),
            ),
        )
    }

    @Test
    fun devicesScreenPillBarAndSpinDownDialogRender() {
        render(width = 800, height = 960, mode = DaftThemeMode.DARK) {
            DevicesScreen(state = sampleState(scanning = true, dropout = true), onIntent = {})
        }
        render(width = 480, height = 64, mode = DaftThemeMode.DARK) {
            SensorStatusPillBar(state = sampleState(dropout = true), onOpenDevices = {})
        }
        for (phase in SpinDownPhase.entries) {
            render(width = 600, height = 600, mode = DaftThemeMode.DARK) {
                SpinDownDialog(
                    state = sampleState().spinDown.copy(phase = phase),
                    onStart = {},
                    onCancel = {},
                    onDismiss = {},
                )
            }
        }
    }
}
