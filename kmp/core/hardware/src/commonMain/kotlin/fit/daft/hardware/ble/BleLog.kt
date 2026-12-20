package fit.daft.hardware.ble

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class BleLogEntry(
    val t: Long,
    val id: String,
    val kind: String,
    val text: String,
)

data class BleRecordedPacket(
    val t: Long,
    val id: String,
    val characteristicUuid: String,
    val hex: String,
    val dir: String = "in",
)

data class BleRecording(
    val format: String = RECORDING_FORMAT,
    val version: Int = RECORDING_VERSION,
    val startedAtMs: Long,
    val devices: Map<String, String>,
    val dropped: Int,
    val packets: List<BleRecordedPacket>,
    val log: List<BleLogEntry>,
) {
    companion object {
        const val RECORDING_FORMAT = "daft-ble-recording"
        const val RECORDING_VERSION = 1
    }
}

private class RingBuffer<T>(private val limit: Int) {
    private val items = ArrayList<T>()
    private var start = 0

    fun push(item: T): Boolean {
        if (limit <= 0) return false
        if (items.size < limit) {
            items.add(item)
            return false
        }
        items[start] = item
        start = (start + 1) % limit
        return true
    }

    fun list(): List<T> {
        if (items.size < limit) return items.toList()
        return buildList(items.size) {
            for (i in start until items.size) add(items[i])
            for (i in 0 until start) add(items[i])
        }
    }

    fun clear() {
        items.clear()
        start = 0
    }

    fun size(): Int = items.size
}

/**
 * Pure-Kotlin port of `src/ble/ble-log.js`: ring-buffered event log and optional packet recorder.
 */
class BleLog(
    private val nowMs: () -> Long = { 0L },
    private val logLimit: Int = LOG_LIMIT,
    private val packetLimit: Int = PACKET_LIMIT,
    private val recentLimit: Int = RECENT_LIMIT,
) {
    private val entries = ArrayList<BleLogEntry>()
    private val packets = RingBuffer<BleRecordedPacket>(packetLimit)
    private val lately = LinkedHashMap<String, RingBuffer<BleRecordedPacket>>()
    private val names = LinkedHashMap<String, String>()
    private var recording = false
    private var recordingStartedAt = 0L
    private var dropped = 0

    private val _events = MutableSharedFlow<BleLogEntry>(extraBufferCapacity = 64)
    val events: SharedFlow<BleLogEntry> = _events.asSharedFlow()

    fun add(id: String, kind: String, text: String): BleLogEntry {
        val entry = BleLogEntry(t = nowMs(), id = id, kind = kind, text = text)
        entries.add(entry)
        if (entries.size > logLimit) {
            entries.subList(0, entries.size - logLimit).clear()
        }
        _events.tryEmit(entry)
        return entry
    }

    fun list(id: String? = null): List<BleLogEntry> =
        if (id != null) entries.filter { it.id == id } else entries.toList()

    fun clear() {
        entries.clear()
    }

    fun setName(id: String, name: String) {
        if (name.isNotEmpty()) names[id] = name
    }

    fun startRecording() {
        packets.clear()
        dropped = 0
        recording = true
        recordingStartedAt = nowMs()
    }

    fun stopRecording(): BleRecording {
        recording = false
        return recordingData()
    }

    fun isRecording(): Boolean = recording

    fun packetCount(): Int = packets.size()

    fun packet(id: String, charUuid: String, raw: ByteArray, dir: String = "in") {
        val t = nowMs()
        val p = BleRecordedPacket(t = t, id = id, characteristicUuid = charUuid, hex = BleBytes.toHex(raw), dir = dir)
        val ring = lately.getOrPut(id) { RingBuffer(recentLimit) }
        ring.push(p)
        if (recording && packets.push(p.copy(t = t - recordingStartedAt))) {
            dropped += 1
        }
    }

    fun recent(id: String? = null): List<BleRecordedPacket> {
        if (id != null) return lately[id]?.list().orEmpty()
        return lately.values.flatMap { it.list() }.sortedBy { it.t }
    }

    fun recordingData(): BleRecording = BleRecording(
        startedAtMs = if (recordingStartedAt > 0L) recordingStartedAt else nowMs(),
        devices = names.toMap(),
        dropped = dropped,
        packets = packets.list(),
        log = entries.filter { it.t >= recordingStartedAt },
    )

    companion object {
        const val LOG_LIMIT = 500
        const val PACKET_LIMIT = 50_000
        const val RECENT_LIMIT = 200
    }
}
