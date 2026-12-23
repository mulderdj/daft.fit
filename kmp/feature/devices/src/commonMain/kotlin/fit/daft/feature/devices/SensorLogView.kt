package fit.daft.feature.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fit.daft.hardware.ble.BleLog
import fit.daft.hardware.ble.BleRecordedPacket
import fit.daft.hardware.ble.SensorRole
import fit.daft.ui.designsystem.DaftNumericStyles
import fit.daft.ui.designsystem.DaftThemeTokens
import fit.daft.ui.designsystem.i18n.daftString
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

private const val SHOWN = 60
private const val EVERY_MS = 500L

/** A sensor's connection log, newest first, with its packets and the packet recorder (Capacitor sensor panel, Log). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SensorLogView(log: BleLog, role: SensorRole, onSaveFile: (name: String, json: String) -> Unit) {
    val colors = DaftThemeTokens.colors
    var packets by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(log.isRecording()) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var count by remember { mutableStateOf(0) }
    LaunchedEffect(role, packets, recording) {
        while (true) {
            lines = if (packets) {
                log.recent(role.identifier).takeLast(SHOWN).reversed().map { "${clock(it.t)} ${if (it.dir == "out") ">" else "<"} ${it.characteristicUuid.take(8)} ${it.hex}" }
            } else {
                log.list(role.identifier).takeLast(SHOWN).reversed().map { "${clock(it.t)} ${it.text}" }
            }
            count = log.packetCount()
            delay(EVERY_MS)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (lines.isEmpty()) Text(daftString("sensor.logEmpty"), style = MaterialTheme.typography.bodySmall, color = colors.muted)
            for (line in lines) Text(line, style = DaftNumericStyles.monoValue(DaftThemeTokens.monoFont), color = colors.ink)
        }
        FlowRow {
            TextButton(onClick = { packets = !packets }) { Text(daftString("ride.packets"), color = if (packets) colors.accent else colors.ink) }
            TextButton(onClick = {
                if (recording) {
                    val rec = log.stopRecording()
                    onSaveFile(
                        "daft-ble.json",
                        buildJsonObject {
                            put("format", rec.format)
                            put("version", rec.version)
                            put("startedAt", rec.startedAtMs)
                            put("devices", JsonObject(rec.devices.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
                            put("dropped", rec.dropped)
                            put("packets", JsonArray(rec.packets.map(::packetJson)))
                            put("log", logJson(log))
                        }.toString(),
                    )
                } else {
                    log.startRecording()
                }
                recording = log.isRecording()
            }) { Text(daftString(if (recording) "sensor.stopRecording" else "sensor.record", mapOf("n" to count)), color = if (recording) colors.danger else colors.ink) }
            TextButton(onClick = {
                onSaveFile("daft-ble-log.json", buildJsonObject { put("log", logJson(log)); put("packets", JsonArray(log.recent().map(::packetJson))) }.toString())
            }) { Text(daftString("ride.saveLog"), color = colors.ink) }
        }
    }
}

private fun packetJson(p: BleRecordedPacket): JsonObject = buildJsonObject {
    put("t", p.t)
    put("id", p.id)
    put("char", p.characteristicUuid)
    put("hex", p.hex)
    put("dir", p.dir)
}

private fun logJson(log: BleLog): JsonArray = JsonArray(
    log.list().map { e -> buildJsonObject { put("t", e.t); put("id", e.id); put("kind", e.kind); put("text", e.text) } },
)

private fun clock(ms: Long): String {
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
    return listOf(t.hour, t.minute, t.second).joinToString(":") { it.toString().padStart(2, '0') }
}
