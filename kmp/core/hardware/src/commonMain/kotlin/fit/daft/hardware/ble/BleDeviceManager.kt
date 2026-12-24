package fit.daft.hardware.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge

/**
 * Pure-Kotlin port of `src/ble/devices.js`: manages all 8 BLE sensor roles,
 * saved-sensor IDs for auto-reconnect, and a unified [SensorEvent] stream.
 */
class BleDeviceManager(
    transport: BleTransport,
    scope: CoroutineScope,
    val sources: SensorSources = SensorSources(),
    val log: BleLog = BleLog(),
    reconnectDelaysMs: List<Long> = BleSession.DEFAULT_RECONNECT_DELAYS_MS,
    nowMs: () -> Long = { 0L },
) {
    val sessions: Map<SensorRole, BleSession> = SensorRole.entries.associateWith { role ->
        BleSession(
            role = role,
            transport = transport,
            scope = scope,
            sources = sources,
            log = log,
            reconnectDelaysMs = reconnectDelaysMs,
            nowMs = nowMs,
        )
    }

    val events: Flow<SensorEvent> = merge(*sessions.values.map { it.events }.toTypedArray())

    val controllable: BleSession get() = sessions.getValue(SensorRole.CONTROLLABLE)
    val powerMeter: BleSession get() = sessions.getValue(SensorRole.POWER_METER)
    val speedCadenceSensor: BleSession get() = sessions.getValue(SensorRole.SPEED_CADENCE_SENSOR)
    val footPod: BleSession get() = sessions.getValue(SensorRole.FOOT_POD)
    val heartRateMonitor: BleSession get() = sessions.getValue(SensorRole.HEART_RATE_MONITOR)
    val smo2: BleSession get() = sessions.getValue(SensorRole.SMO2)
    val coreTemp: BleSession get() = sessions.getValue(SensorRole.CORE_TEMP)
    val openBikeControl: BleSession get() = sessions.getValue(SensorRole.OPEN_BIKE_CONTROL)

    fun session(role: SensorRole): BleSession = sessions.getValue(role)

    suspend fun reconnectSaved(savedDeviceIds: Map<SensorRole, String>): Map<SensorRole, Boolean> {
        val results = LinkedHashMap<SensorRole, Boolean>()
        for ((role, id) in savedDeviceIds) {
            if (id.isNotBlank()) {
                results[role] = session(role).connect(id, isReconnect = true)
            }
        }
        return results
    }

    suspend fun disconnectAll() {
        for (session in sessions.values) {
            session.disconnect()
        }
    }
}
