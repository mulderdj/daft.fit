package fit.daft.hardware.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure-Kotlin port of `src/ble/enums.js` and `models.sources` routing rules.
 */
enum class ConnectionStatus(val wireName: String) {
    DISCONNECTED("disconnected"),
    CONNECTING("connecting"),
    CONNECTED("connected"),
    DISCONNECTING("disconnecting"),
}

enum class SensorRole(val key: String, val identifier: String) {
    CONTROLLABLE("controllable", "ble:controllable"),
    POWER_METER("powerMeter", "ble:powerMeter"),
    SPEED_CADENCE_SENSOR("speedCadenceSensor", "ble:speedCadenceSensor"),
    HEART_RATE_MONITOR("heartRateMonitor", "ble:heartRateMonitor"),
    SMO2("smo2", "ble:smo2"),
    CORE_TEMP("coreTemp", "ble:coreTemp"),
    OPEN_BIKE_CONTROL("openBikeControl", "ble:openBikeControl"),
    FOOT_POD("footPod", "ble:footPod"),
    ;

    companion object {
        const val ANT_HRM_ID: String = "ant:hrm"
        const val ANT_CONTROLLABLE_ID: String = "ant:controllable"
    }
}

enum class ControlMode(val wireName: String) {
    ERG("erg"),
    SIM("sim"),
    RESISTANCE("resistance"),
}

/**
 * Reactive sensor-source assignment matching `models.sources` defaults in `src/models/models.js`.
 */
class SensorSources(
    initial: Map<String, String> = DEFAULT_SOURCES,
) {
    private val _state = MutableStateFlow(initial.toMap())
    val state: StateFlow<Map<String, String>> = _state.asStateFlow()

    fun sourceOf(metric: String): String? = _state.value[metric]

    fun isSource(metric: String, expectedIdentifier: String): Boolean =
        _state.value[metric] == expectedIdentifier

    fun assign(metric: String, identifier: String) {
        _state.value = _state.value + (metric to identifier)
    }

    fun assignAll(patch: Map<String, String>) {
        _state.value = _state.value + patch
    }

    companion object {
        val DEFAULT_SOURCES: Map<String, String> = mapOf(
            "power" to SensorRole.CONTROLLABLE.identifier,
            "cadence" to SensorRole.CONTROLLABLE.identifier,
            "speed" to SensorRole.CONTROLLABLE.identifier,
            "control" to SensorRole.CONTROLLABLE.identifier,
            "heartRate" to SensorRole.HEART_RATE_MONITOR.identifier,
            "smo2" to SensorRole.SMO2.identifier,
            "thb" to SensorRole.SMO2.identifier,
            "coreBodyTemperature" to SensorRole.CORE_TEMP.identifier,
            "skinTemperature" to SensorRole.CORE_TEMP.identifier,
        )
    }
}
