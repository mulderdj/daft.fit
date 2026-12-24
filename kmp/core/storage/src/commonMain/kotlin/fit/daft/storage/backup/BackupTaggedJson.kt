package fit.daft.storage.backup

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Typed representation of JS tagged JSON values (`$t`: `date`, `u8`, `ab`, `blob`)
 * inside `.daftbackup` payloads.
 */
sealed class TaggedValue {
    data class DateMs(val ms: Long) : TaggedValue()
    data class U8(val bytes: ByteArray) : TaggedValue() {
        override fun equals(other: Any?): Boolean = other is U8 && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data class ArrayBuf(val bytes: ByteArray) : TaggedValue() {
        override fun equals(other: Any?): Boolean = other is ArrayBuf && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }

    data class BlobValue(val type: String, val bytes: ByteArray) : TaggedValue() {
        override fun equals(other: Any?): Boolean =
            other is BlobValue && type == other.type && bytes.contentEquals(other.bytes)

        override fun hashCode(): Int = 31 * type.hashCode() + bytes.contentHashCode()
    }
}

/**
 * Encodes, validates, and decodes `.daftbackup` v1 `$t` tagged JSON values.
 * Rejects any unknown `$t` tag with `BackupError("bad-value", ...)`.
 */
@OptIn(ExperimentalEncodingApi::class)
object BackupTaggedJson {
    val KNOWN_TAGS: Set<String> = setOf("date", "u8", "ab", "blob")

    fun encodeTag(value: TaggedValue): JsonObject = when (value) {
        is TaggedValue.DateMs -> buildJsonObject {
            put("\$t", "date")
            put("ms", value.ms)
        }
        is TaggedValue.U8 -> buildJsonObject {
            put("\$t", "u8")
            put("b64", Base64.encode(value.bytes))
        }
        is TaggedValue.ArrayBuf -> buildJsonObject {
            put("\$t", "ab")
            put("b64", Base64.encode(value.bytes))
        }
        is TaggedValue.BlobValue -> buildJsonObject {
            put("\$t", "blob")
            put("type", value.type)
            put("b64", Base64.encode(value.bytes))
        }
    }

    fun decodeTagOrNull(obj: JsonObject): TaggedValue? {
        val tagEl = obj["\$t"] ?: return null
        val tag = (tagEl as? JsonPrimitive)?.contentOrNull
            ?: throw BackupError("bad-value", "Invalid \$t tag in backup")
        return when (tag) {
            "date" -> {
                val ms = obj["ms"]?.jsonPrimitive?.longOrNull
                    ?: throw BackupError("bad-value", "Invalid date value in backup")
                TaggedValue.DateMs(ms)
            }
            "u8" -> {
                val b64 = obj["b64"]?.jsonPrimitive?.contentOrNull
                    ?: throw BackupError("bad-value", "Invalid u8 value in backup")
                TaggedValue.U8(Base64.decode(b64))
            }
            "ab" -> {
                val b64 = obj["b64"]?.jsonPrimitive?.contentOrNull
                    ?: throw BackupError("bad-value", "Invalid ab value in backup")
                TaggedValue.ArrayBuf(Base64.decode(b64))
            }
            "blob" -> {
                val b64 = obj["b64"]?.jsonPrimitive?.contentOrNull
                    ?: throw BackupError("bad-value", "Invalid blob value in backup")
                val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: ""
                TaggedValue.BlobValue(type, Base64.decode(b64))
            }
            else -> throw BackupError("bad-value", "Unknown value type in backup: $tag")
        }
    }

    /**
     * Recursively validates all `$t` tagged values inside a decoded backup JSON tree.
     * Throws [BackupError] (`bad-value`) if an unknown `$t` tag or malformed binary/date tag is found.
     */
    fun validateTree(element: JsonElement) {
        when (element) {
            is JsonNull, is JsonPrimitive -> Unit
            is JsonArray -> element.forEach { validateTree(it) }
            is JsonObject -> {
                if ("\$t" in element) {
                    decodeTagOrNull(element)
                } else {
                    element.values.forEach { validateTree(it) }
                }
            }
        }
    }
}
