package fit.daft.fit

import kotlin.math.max
import kotlin.math.min

/**
 * Typed FIT field value decoded from or encoded into a binary FIT file.
 */
sealed interface FitValue {
    data class IntVal(val value: Long) : FitValue
    data class FloatVal(val value: Double) : FitValue
    data class StrVal(val value: String) : FitValue
    data class ListVal(val values: List<FitValue?>) : FitValue
}

fun FitValue.asLongOrNull(): Long? = when (this) {
    is FitValue.IntVal -> value
    is FitValue.FloatVal -> if (value.isFinite()) value.toLong() else null
    else -> null
}

fun FitValue.asDoubleOrNull(): Double? = when (this) {
    is FitValue.FloatVal -> value
    is FitValue.IntVal -> value.toDouble()
    else -> null
}

fun FitValue.asStringOrNull(): String? = (this as? FitValue.StrVal)?.value
fun FitValue.asListOrNull(): List<FitValue?>? = (this as? FitValue.ListVal)?.values

fun Map<String, FitValue>.longOrNull(key: String): Long? = this[key]?.asLongOrNull()
fun Map<String, FitValue>.intOrNull(key: String): Int? = this[key]?.asLongOrNull()?.toInt()
fun Map<String, FitValue>.doubleOrNull(key: String): Double? = this[key]?.asDoubleOrNull()
fun Map<String, FitValue>.stringOrNull(key: String): String? = this[key]?.asStringOrNull()
fun Map<String, FitValue>.listOrNull(key: String): List<FitValue?>? = this[key]?.asListOrNull()

data class FitMessage(
    val name: String,
    val mesgNum: Int,
    val fields: Map<String, FitValue>,
    val developerFields: Map<String, FitValue> = emptyMap(),
    val developerFieldsByKey: Map<String, FitValue> = emptyMap(),
)

/**
 * Pure-Kotlin FIT binary reader ported 1:1 from `src/fit/codec.js` & `src/fit/decoder.js`.
 * Never throws on damaged or truncated input: returns all valid messages decoded prior to failure.
 */
object FitCodec {
    private val UNSAFE_DEV_NAMES = setOf("__proto__", "constructor", "prototype")
    private val WHITESPACE_RUN = Regex("""\s+""")

    private data class FieldSlot(val num: Int, val size: Int, val base: FitBaseType)
    private data class DevSlot(val num: Int, val size: Int, val index: Int)
    private data class LocalDef(
        val mesgNum: Int,
        val little: Boolean,
        val fields: List<FieldSlot>,
        val dev: List<DevSlot>,
        val size: Int,
    )

    private data class DecodedRecord(val message: FitMessage, val rawTimestamp: Long?)

    fun decodeFit(bytes: ByteArray?): List<FitMessage> {
        if (bytes == null) return emptyList()
        return try {
            readFit(bytes)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun readFit(bytes: ByteArray): List<FitMessage> {
        if (!FitCrc.isFit(bytes)) return emptyList()
        val out = ArrayList<FitMessage>()
        val devFields = HashMap<String, Map<String, FitValue>>()
        var pos = 0
        // Chained FIT files: one header after another
        while (pos + 12 <= bytes.size && FitCrc.isFit(bytes, pos)) {
            val headerSize = bytes[pos].toInt() and 0xFF
            val dataSize = FitBinary.readUInt32(bytes, pos + 4, little = true)
            val start = pos + headerSize
            if (start > bytes.size) break
            val end = if (dataSize > 0L && start.toLong() + dataSize <= bytes.size.toLong()) {
                (start.toLong() + dataSize).toInt()
            } else {
                bytes.size
            }
            readRecords(bytes, start, end, out, devFields)
            if (dataSize == 0L || start.toLong() + dataSize + 2L > bytes.size.toLong()) break
            pos = (start.toLong() + dataSize + 2L).toInt()
        }
        return out
    }

    private fun readRecords(
        bytes: ByteArray,
        start: Int,
        end: Int,
        out: MutableList<FitMessage>,
        devFields: MutableMap<String, Map<String, FitValue>>,
    ) {
        val defs = arrayOfNulls<LocalDef>(16)
        var lastTimestamp: Long? = null
        var at = start
        try {
            while (at < end) {
                val header = FitBinary.readUInt8(bytes, at++)
                if ((header and 0x80) != 0) {
                    // Compressed timestamp header: local type in bits 5-6, seconds offset in bits 0-4
                    val def = defs[(header ushr 5) and 0x03] ?: break
                    if (at + def.size > end) break
                    val offset = (header and 0x1F).toLong()
                    val prev = lastTimestamp
                    if (prev != null) {
                        var ts = (prev and 0x1FL.inv()) + offset
                        if (offset < (prev and 0x1FL)) ts += 0x20L
                        lastTimestamp = ts
                    }
                    val rec = readData(bytes, at, def, devFields)
                    at += def.size
                    val msg = if (lastTimestamp != null) {
                        val updated = rec.message.fields.toMutableMap()
                        updated["timestamp"] = FitValue.IntVal(lastTimestamp * 1000L + FitProfile.FIT_EPOCH_MS)
                        rec.message.copy(fields = updated)
                    } else {
                        rec.message
                    }
                    out.add(msg)
                    continue
                }
                val local = header and 0x0F
                if ((header and 0x40) != 0) {
                    // Definition message
                    if (at + 5 > end) break
                    val little = FitBinary.readUInt8(bytes, at + 1) == 0
                    val mesgNum = FitBinary.readUInt16(bytes, at + 2, little)
                    val count = FitBinary.readUInt8(bytes, at + 4)
                    at += 5
                    if (at + count * 3 > end) break
                    val fields = ArrayList<FieldSlot>(count)
                    var totalSize = 0
                    for (i in 0 until count) {
                        val fNum = FitBinary.readUInt8(bytes, at)
                        val fSize = FitBinary.readUInt8(bytes, at + 1)
                        val baseId = FitBinary.readUInt8(bytes, at + 2) and 0x1F
                        val base = FitProfile.BASE_BY_ID[baseId] ?: FitBaseType.BYTE
                        fields.add(FieldSlot(fNum, fSize, base))
                        totalSize += fSize
                        at += 3
                    }
                    val dev = ArrayList<DevSlot>()
                    if ((header and 0x20) != 0) {
                        if (at + 1 > end) break
                        val n = FitBinary.readUInt8(bytes, at++)
                        if (at + n * 3 > end) break
                        for (i in 0 until n) {
                            val dNum = FitBinary.readUInt8(bytes, at)
                            val dSize = FitBinary.readUInt8(bytes, at + 1)
                            val dIndex = FitBinary.readUInt8(bytes, at + 2)
                            dev.add(DevSlot(dNum, dSize, dIndex))
                            totalSize += dSize
                            at += 3
                        }
                    }
                    defs[local] = LocalDef(mesgNum, little, fields, dev, totalSize)
                    continue
                }
                val def = defs[local] ?: break
                if (at + def.size > end) break
                val rec = readData(bytes, at, def, devFields)
                at += def.size
                if (rec.rawTimestamp != null) lastTimestamp = rec.rawTimestamp
                out.add(rec.message)
            }
        } catch (_: Throwable) {
            // Damaged or truncated: keep everything read so far
        }
    }

    private fun readData(
        bytes: ByteArray,
        startAt: Int,
        def: LocalDef,
        devFields: MutableMap<String, Map<String, FitValue>>,
    ): DecodedRecord {
        var at = startAt
        val prof = FitProfile.MESG_BY_NUM[def.mesgNum]
        val fields = LinkedHashMap<String, FitValue>()
        var rawTimestamp: Long? = null

        for (slot in def.fields) {
            val pdef = prof?.byNum?.get(slot.num)
            val base = if (pdef != null &&
                pdef.base.size <= slot.size &&
                slot.size % pdef.base.size == 0 &&
                (pdef.base == FitBaseType.STRING) == (slot.base == FitBaseType.STRING)
            ) {
                pdef.base
            } else {
                slot.base
            }
            val raw = readField(bytes, at, slot.size, base, def.little)
            at += slot.size
            if (slot.num == 253 && raw is FitValue.IntVal) {
                rawTimestamp = raw.value
            }
            val value = if (pdef != null) toValue(raw, pdef) else raw
            if (value != null) {
                fields[pdef?.name ?: "field_${slot.num}"] = value
            }
        }

        // Record (20): backfill enhanced_speed / enhanced_altitude from short fields
        if (def.mesgNum == FitMesgNum.RECORD) {
            if (!fields.containsKey("enhanced_speed")) {
                fields["speed"]?.let { fields["enhanced_speed"] = it }
            }
            if (!fields.containsKey("enhanced_altitude")) {
                fields["altitude"]?.let { fields["enhanced_altitude"] = it }
            }
        }

        val namedDev = LinkedHashMap<String, FitValue>()
        val indexedDev = LinkedHashMap<String, FitValue>()
        if (def.dev.isNotEmpty()) {
            for (d in def.dev) {
                val key = "${d.index}_${d.num}"
                val desc = devFields[key]
                val baseTypeId = (desc?.intOrNull("fit_base_type_id") ?: 0x0D) and 0x1F
                val base = FitProfile.BASE_BY_ID[baseTypeId] ?: FitBaseType.BYTE
                var v = readField(bytes, at, d.size, base, def.little)
                at += d.size
                if (v == null) continue

                val descScale = desc?.doubleOrNull("scale")?.takeIf { it.isFinite() && it != 0.0 } ?: 1.0
                val descOffset = desc?.doubleOrNull("offset")?.takeIf { it.isFinite() } ?: 0.0
                if (descScale != 1.0 || descOffset != 0.0) {
                    v = scaleDevValue(v, descScale, descOffset)
                }
                indexedDev[key] = v
                val fieldName = desc?.stringOrNull("field_name")?.trim().orEmpty()
                if (fieldName.isNotEmpty()) {
                    val n = FitBinary.snake(fieldName.replace(WHITESPACE_RUN, "_"))
                    if (n in UNSAFE_DEV_NAMES) continue
                    namedDev[n] = v
                    if (!fields.containsKey(n)) fields[n] = v
                }
            }
        }

        if (def.mesgNum == FitMesgNum.FIELD_DESCRIPTION) {
            val devIdx = fields.intOrNull("developer_data_index")
            val fieldNum = fields.intOrNull("field_definition_number")
            if (devIdx != null && fieldNum != null) {
                devFields["${devIdx}_${fieldNum}"] = fields.toMap()
            }
        }

        val msgName = prof?.name ?: "message_${def.mesgNum}"
        return DecodedRecord(
            message = FitMessage(
                name = msgName,
                mesgNum = def.mesgNum,
                fields = fields,
                developerFields = namedDev,
                developerFieldsByKey = indexedDev,
            ),
            rawTimestamp = rawTimestamp,
        )
    }

    private fun scaleDevValue(v: FitValue, scale: Double, offset: Double): FitValue = when (v) {
        is FitValue.IntVal -> FitValue.FloatVal(v.value.toDouble() / scale - offset)
        is FitValue.FloatVal -> FitValue.FloatVal(v.value / scale - offset)
        is FitValue.ListVal -> FitValue.ListVal(v.values.map { item -> if (item != null) scaleDevValue(item, scale, offset) else null })
        is FitValue.StrVal -> v
    }

    private fun readOne(bytes: ByteArray, at: Int, base: FitBaseType, little: Boolean): FitValue? = when (base) {
        FitBaseType.SINT8 -> {
            val v = FitBinary.readInt8(bytes, at).toLong()
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.SINT16 -> {
            val v = FitBinary.readInt16(bytes, at, little).toLong()
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.UINT16, FitBaseType.UINT16Z -> {
            val v = FitBinary.readUInt16(bytes, at, little).toLong()
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.SINT32 -> {
            val v = FitBinary.readInt32(bytes, at, little).toLong()
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.UINT32, FitBaseType.UINT32Z -> {
            val v = FitBinary.readUInt32(bytes, at, little)
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.FLOAT32 -> {
            if (FitBinary.readUInt32(bytes, at, little) == 0xFFFF_FFFFL) null
            else FitValue.FloatVal(FitBinary.readFloat32(bytes, at, little).toDouble())
        }
        FitBaseType.FLOAT64 -> {
            val lo = FitBinary.readUInt32(bytes, at, little = true)
            val hi = FitBinary.readUInt32(bytes, at + 4, little = true)
            if (lo == 0xFFFF_FFFFL && hi == 0xFFFF_FFFFL) null
            else FitValue.FloatVal(FitBinary.readFloat64(bytes, at, little))
        }
        FitBaseType.SINT64 -> {
            val v = FitBinary.readInt64(bytes, at, little)
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.UINT64, FitBaseType.UINT64Z -> {
            val v = FitBinary.readUInt64(bytes, at, little)
            if (v == base.invalidULong) null else FitValue.IntVal(v.toLong())
        }
        FitBaseType.ENUM, FitBaseType.UINT8, FitBaseType.UINT8Z, FitBaseType.BYTE -> {
            val v = FitBinary.readUInt8(bytes, at).toLong()
            if (v == base.invalidLong) null else FitValue.IntVal(v)
        }
        FitBaseType.STRING -> null
    }

    private fun readField(bytes: ByteArray, at: Int, size: Int, base: FitBaseType, little: Boolean): FitValue? {
        if (size <= 0) return null
        if (base == FitBaseType.STRING) {
            var end = size
            for (i in 0 until size) {
                if (bytes[at + i].toInt() == 0) {
                    end = i
                    break
                }
            }
            if (end == 0) return null
            return FitValue.StrVal(bytes.decodeToString(startIndex = at, endIndex = at + end))
        }
        val one = base.size
        if (size == one) return readOne(bytes, at, base, little)
        if (size % one != 0) return null
        val out = ArrayList<FitValue?>(size / one)
        var anyValid = false
        var offset = 0
        while (offset < size) {
            val item = readOne(bytes, at + offset, base, little)
            if (item != null) anyValid = true
            out.add(item)
            offset += one
        }
        return if (anyValid) FitValue.ListVal(out) else null
    }

    private fun toValue(raw: FitValue?, def: FitFieldDef): FitValue? {
        if (raw == null) return null
        if (raw is FitValue.StrVal) return raw
        return when (raw) {
            is FitValue.ListVal -> FitValue.ListVal(raw.values.map { item -> if (item != null) convertScalar(item, def) else null })
            else -> convertScalar(raw, def)
        }
    }

    private fun convertScalar(item: FitValue, def: FitFieldDef): FitValue {
        val rawNum = item.asDoubleOrNull() ?: return item
        val rawLong = item.asLongOrNull()
        if (def.isDate && rawLong != null) {
            return FitValue.IntVal(rawLong * 1000L + FitProfile.FIT_EPOCH_MS)
        }
        if (def.enumType != null && rawLong != null) {
            val name = FitProfile.TYPES[def.enumType]?.values?.get(rawLong.toInt())
            return if (name != null) FitValue.StrVal(name) else item
        }
        if (def.scale != 1.0 || def.offset != 0.0) {
            return FitValue.FloatVal(rawNum / def.scale - def.offset)
        }
        return item
    }
}

/**
 * Pure-Kotlin FIT 2.0 binary writer ported 1:1 from `src/fit/codec.js`.
 */
class FitWriter {
    private val chunks = ArrayList<ByteArray>()
    private var totalLength: Int = 0
    private val locals = HashMap<String, Int>()
    private val byLocal = arrayOfNulls<String>(16)
    private var nextLocal: Int = 0

    private data class EncodedField(val num: Int, val size: Int, val base: FitBaseType, val bytes: ByteArray)

    private fun push(chunk: ByteArray) {
        chunks.add(chunk)
        totalLength += chunk.size
    }

    fun onMesg(mesgNum: Int, values: Map<String, Any?>) {
        val prof = FitProfile.MESG_BY_NUM[mesgNum]
            ?: throw IllegalArgumentException("FIT: message $mesgNum isn't in the profile")
        val fields = ArrayList<EncodedField>()
        for ((key, value) in values) {
            if (value == null) continue
            val def = prof.byName[FitBinary.snake(key)] ?: continue
            val enc = encodeField(def, value) ?: continue
            fields.add(enc)
        }
        if (fields.isEmpty()) return
        fields.sortBy { it.num }
        val defKey = "$mesgNum:${fields.joinToString(",") { "${it.num}/${it.size}/${it.base.name.lowercase()}" }}"
        var local = locals[defKey]
        if (local == null) {
            local = nextLocal
            nextLocal = (nextLocal + 1) % 16
            val old = byLocal[local]
            if (old != null) locals.remove(old)
            byLocal[local] = defKey
            locals[defKey] = local

            val defBytes = ByteArray(6 + fields.size * 3)
            defBytes[0] = (0x40 or local).toByte()
            defBytes[1] = 0
            defBytes[2] = 0 // little-endian
            defBytes[3] = (mesgNum and 0xFF).toByte()
            defBytes[4] = ((mesgNum ushr 8) and 0xFF).toByte()
            defBytes[5] = fields.size.toByte()
            fields.forEachIndexed { idx, f ->
                defBytes[6 + idx * 3] = (f.num and 0xFF).toByte()
                defBytes[7 + idx * 3] = (f.size and 0xFF).toByte()
                defBytes[8 + idx * 3] = (f.base.id and 0xFF).toByte()
            }
            push(defBytes)
        }
        val payloadSize = fields.sumOf { it.size }
        val rec = ByteArray(1 + payloadSize)
        rec[0] = local.toByte()
        var at = 1
        for (f in fields) {
            f.bytes.copyInto(rec, destinationOffset = at)
            at += f.size
        }
        push(rec)
    }

    fun close(): ByteArray {
        val out = ByteArray(14 + totalLength + 2)
        out[0] = 14
        out[1] = 0x20 // FIT protocol 2.0
        FitBinary.writeUInt16LE(out, 2, 2100) // profile 21.00
        FitBinary.writeUInt32LE(out, 4, totalLength.toLong())
        out[8] = 0x2E
        out[9] = 0x46
        out[10] = 0x49
        out[11] = 0x54
        FitBinary.writeUInt16LE(out, 12, FitCrc.crc16(out, 0, 12))
        var at = 14
        for (chunk in chunks) {
            chunk.copyInto(out, destinationOffset = at)
            at += chunk.size
        }
        FitBinary.writeUInt16LE(out, at, FitCrc.crc16(out, 0, at))
        return out
    }

    private fun encodeField(def: FitFieldDef, value: Any): EncodedField? {
        if (def.base == FitBaseType.STRING) {
            val s = when (value) {
                is FitValue.StrVal -> value.value
                else -> value.toString()
            }
            val utf = s.encodeToByteArray()
            val copyLen = min(utf.size, 254)
            val bytes = ByteArray(copyLen + 1)
            utf.copyInto(bytes, startIndex = 0, endIndex = copyLen)
            return EncodedField(def.num, bytes.size, def.base, bytes)
        }
        val items: List<Any?> = when (value) {
            is List<*> -> value
            is FitValue.ListVal -> value.values
            else -> listOf(value)
        }
        val raws = items.map { rawValue(def, it) }
        if (raws.all { it == null }) return null
        val bytes = ByteArray(def.base.size * raws.size)
        raws.forEachIndexed { idx, rv ->
            writeOne(bytes, idx * def.base.size, def.base, rv)
        }
        return EncodedField(def.num, bytes.size, def.base, bytes)
    }

    private fun rawValue(def: FitFieldDef, v: Any?): Double? {
        val raw = rawOf(def, v) ?: return null
        val base = def.base
        if (base.isFloat || base.is64Bit) return raw
        val (minVal, maxVal) = when (base) {
            FitBaseType.SINT8 -> -128.0 to 127.0
            FitBaseType.UINT8, FitBaseType.UINT8Z, FitBaseType.ENUM, FitBaseType.BYTE -> 0.0 to 255.0
            FitBaseType.SINT16 -> -32768.0 to 32767.0
            FitBaseType.UINT16, FitBaseType.UINT16Z -> 0.0 to 65535.0
            FitBaseType.SINT32 -> -2147483648.0 to 2147483647.0
            FitBaseType.UINT32, FitBaseType.UINT32Z -> 0.0 to 4294967295.0
            else -> return raw
        }
        val invalid = base.invalidLong?.toDouble()
        return if (raw < minVal || raw > maxVal || (invalid != null && raw == invalid)) null else raw
    }

    private fun rawOf(def: FitFieldDef, v: Any?): Double? {
        if (v == null) return null
        if (def.isDate) {
            val ms = when (v) {
                is Number -> v.toDouble()
                is FitValue.IntVal -> v.value.toDouble()
                is FitValue.FloatVal -> v.value
                else -> return null
            }
            if (!ms.isFinite()) return null
            val sec = if (ms >= 1e10) (ms - FitProfile.FIT_EPOCH_MS.toDouble()) / 1000.0 else ms
            return max(0L, FitBinary.jsRound(sec)).toDouble()
        }
        if (def.enumType != null) {
            val str = when (v) {
                is String -> v
                is FitValue.StrVal -> v.value
                else -> null
            }
            if (str != null) {
                return FitProfile.ENUM_VALUE[def.enumType]?.get(FitBinary.snake(str))?.toDouble()
            }
        }
        val n = when (v) {
            is Number -> v.toDouble()
            is FitValue.IntVal -> v.value.toDouble()
            is FitValue.FloatVal -> v.value
            else -> return null
        }
        if (!n.isFinite()) return null
        val scaled = (n + def.offset) * def.scale
        return if (def.base.isFloat) scaled else FitBinary.jsRound(scaled).toDouble()
    }

    private fun writeOne(bytes: ByteArray, at: Int, base: FitBaseType, v: Double?) {
        if (v == null) {
            if (base.isFloat) {
                for (i in 0 until base.size) bytes[at + i] = 0xFF.toByte()
                return
            }
            when (base) {
                FitBaseType.UINT64 -> FitBinary.writeUInt64LE(bytes, at, ULong.MAX_VALUE)
                FitBaseType.UINT64Z -> FitBinary.writeUInt64LE(bytes, at, 0uL)
                FitBaseType.SINT64 -> FitBinary.writeInt64LE(bytes, at, Long.MAX_VALUE)
                FitBaseType.SINT32, FitBaseType.UINT32, FitBaseType.UINT32Z ->
                    FitBinary.writeUInt32LE(bytes, at, base.invalidLong ?: 0L)
                FitBaseType.SINT16, FitBaseType.UINT16, FitBaseType.UINT16Z ->
                    FitBinary.writeUInt16LE(bytes, at, (base.invalidLong ?: 0L).toInt())
                else -> FitBinary.writeUInt8(bytes, at, (base.invalidLong ?: 0L).toInt())
            }
            return
        }
        when (base) {
            FitBaseType.SINT8 -> FitBinary.writeInt8(bytes, at, v.toInt())
            FitBaseType.SINT16 -> FitBinary.writeInt16LE(bytes, at, v.toInt())
            FitBaseType.UINT16, FitBaseType.UINT16Z -> FitBinary.writeUInt16LE(bytes, at, v.toLong().toInt())
            FitBaseType.SINT32 -> FitBinary.writeInt32LE(bytes, at, v.toLong().toInt())
            FitBaseType.UINT32, FitBaseType.UINT32Z -> FitBinary.writeUInt32LE(bytes, at, v.toLong())
            FitBaseType.FLOAT32 -> FitBinary.writeFloat32LE(bytes, at, v.toFloat())
            FitBaseType.FLOAT64 -> FitBinary.writeFloat64LE(bytes, at, v)
            FitBaseType.SINT64 -> FitBinary.writeInt64LE(bytes, at, FitBinary.jsRound(v))
            FitBaseType.UINT64, FitBaseType.UINT64Z -> FitBinary.writeUInt64LE(bytes, at, FitBinary.jsRound(v).toULong())
            else -> FitBinary.writeUInt8(bytes, at, v.toInt())
        }
    }
}
