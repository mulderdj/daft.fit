package fit.daft.feature.devices

import fit.daft.hardware.ble.SensorRole

sealed interface DevicesIntent {
    data class StartScan(val role: SensorRole) : DevicesIntent
    data object StopScan : DevicesIntent
    data class ConnectDevice(val role: SensorRole, val deviceId: String, val name: String?) : DevicesIntent
    data class DisconnectRole(val role: SensorRole) : DevicesIntent
    data class ForgetRole(val role: SensorRole) : DevicesIntent
    data class SetAutoReconnect(val enabled: Boolean) : DevicesIntent
    data object ReconnectSaved : DevicesIntent
    data class SetPowerMatchEnabled(val enabled: Boolean) : DevicesIntent
    data object OpenSpinDown : DevicesIntent
    data object CloseSpinDown : DevicesIntent
    data object StartSpinDown : DevicesIntent
    data object CancelSpinDown : DevicesIntent
    data object MarkSpinDownDone : DevicesIntent
    data object CycleSpinDownReminder : DevicesIntent
    /** Spin-down reminder every [every] rides (one of `SpinDown.STEPS`; 0 = off). */
    data class SetSpinDownReminder(val every: Int) : DevicesIntent
    /** Lets [identifier] count for [metric] (power, cadence, speed or heartRate). */
    data class ChooseSource(val metric: String, val identifier: String) : DevicesIntent
    data object DismissError : DevicesIntent
}
