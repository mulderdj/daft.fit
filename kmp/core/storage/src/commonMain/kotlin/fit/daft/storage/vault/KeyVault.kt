package fit.daft.storage.vault

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class KeyVaultError(val code: String, message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

enum class KeyVaultOpenResult {
    NONE,
    OPENED,
    SEALED,
    UNSEALED,
    LOCKED,
}

/**
 * Pure-Kotlin port of `src/storage/key-vault.js`.
 *
 * Preserves the never-lose-the-key protocol:
 * - New keys are written as `{v: 2, pubkey, createdAt, sealed: {kind, data}}` ONLY after
 *   round-trip unseal verifies exact equality with the input record.
 * - Direct `setItem` on secret keys throws [KeyVaultError] (`plain-write-forbidden`).
 * - Replacing an unopened sealed record quarantines it to `<key>.unopened.<ts>`.
 * - Replacing a different opened/legacy key archives it (sealed) to `<key>.replaced.<ts>`.
 * - Legacy plaintext records found on `open()` stay readable in memory and are sealed in
 *   place when a sealer is available; if sealing fails, `open()` returns [KeyVaultOpenResult.UNSEALED]
 *   leaving the plaintext intact so the rider can never lose their key.
 * - Legacy plaintext `<key>.replaced.*` entries are swept and sealed on `open()`.
 */
class KeyVault(
    private val base: VaultKeyValue,
    private val isSecret: (String) -> Boolean,
    initialSealers: List<PlatformSealer> = emptyList(),
    private val clockMs: () -> Long = { 0L },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private val opened = LinkedHashMap<String, String>()
    private var sealers: List<PlatformSealer> = initialSealers.toList()

    val kind: String get() = sealers.firstOrNull()?.kind ?: "none"

    fun useSealers(next: List<PlatformSealer>) {
        sealers = next.toList()
    }

    private fun sealerByKind(kind: String): PlatformSealer? =
        sealers.firstOrNull { it.kind == kind }

    private fun parseObject(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
    }

    fun getItem(key: String): String? =
        if (!isSecret(key)) base.getItem(key) else opened[key]

    fun isLocked(key: String): Boolean {
        if (!isSecret(key) || opened.containsKey(key)) return false
        val rec = parseObject(base.getItem(key)) ?: return false
        return rec["sealed"] is JsonObject
    }

    fun setItem(key: String, value: String) {
        if (isSecret(key)) {
            throw KeyVaultError(
                code = "plain-write-forbidden",
                message = "Secret records must be sealed asynchronously via setSecret()",
            )
        }
        base.setItem(key, value)
    }

    fun removeItem(key: String) {
        opened.remove(key)
        base.removeItem(key)
    }

    private suspend fun sealEnvelope(sealer: PlatformSealer, rec: JsonObject, text: String): String {
        val data = try {
            val sealed = sealer.seal(text)
            val reopened = sealer.open(sealed)
            if (reopened != text) {
                throw IllegalStateException("sealed key does not open to the same key")
            }
            sealed
        } catch (t: Throwable) {
            throw KeyVaultError("seal-failed", "Could not seal key in secure storage", t)
        }
        val envelopeObj = buildJsonObject {
            put("v", 2)
            rec["pubkey"]?.let { put("pubkey", it) }
            rec["createdAt"]?.let { put("createdAt", it) }
            put(
                "sealed",
                buildJsonObject {
                    put("kind", sealer.kind)
                    put("data", data)
                },
            )
        }
        val envelope = json.encodeToString(JsonObject.serializer(), envelopeObj)
        val hex = rec["secretKeyHex"]?.jsonPrimitive?.contentOrNull
        if (hex != null && hex.length >= 16 && envelope.contains(hex)) {
            throw KeyVaultError("seal-failed", "Refusing to persist unsealed secret material")
        }
        return envelope
    }

    /**
     * Seals [value] before replacing the stored record.
     *
     * When [writePlaintextFirst] is true (optional crash-safe enrollment flow),
     * writes the plaintext record before sealing and only overwrites it with the
     * v2 envelope once round-trip verification passes — leaving plaintext intact
     * if sealing fails. By default (false, matching current `src/storage/key-vault.js`),
     * fails closed without touching storage if sealing fails.
     */
    suspend fun setSecret(key: String, value: String, writePlaintextFirst: Boolean = false) {
        if (!isSecret(key)) {
            base.setItem(key, value)
            return
        }
        val sealer = sealers.firstOrNull()
            ?: throw KeyVaultError("no-sealer", "Secure key storage is unavailable on this device")
        val rec = parseObject(value)
        val secretHex = rec?.get("secretKeyHex")?.jsonPrimitive?.contentOrNull
        if (rec == null || secretHex.isNullOrEmpty()) {
            throw KeyVaultError("bad-record", "Secret record is missing secretKeyHex")
        }

        val rawBefore = base.getItem(key)
        val existing = parseObject(rawBefore)
        val now = clockMs()

        val envelope = if (writePlaintextFirst) {
            base.setItem(key, value)
            sealEnvelope(sealer, rec, value)
        } else {
            sealEnvelope(sealer, rec, value)
        }

        // Quarantine unopened sealed record OR archive replaced key before overwriting.
        if (existing?.get("sealed") is JsonObject && !opened.containsKey(key)) {
            base.setItem("$key.unopened.$now", json.encodeToString(JsonObject.serializer(), existing))
        } else {
            val prevText = opened[key] ?: rawBefore
            val before = parseObject(prevText)
            val prevHex = before?.get("secretKeyHex")?.jsonPrimitive?.contentOrNull
            if (prevText != null && before != null && !prevHex.isNullOrEmpty() && prevHex != secretHex) {
                val aside = if (existing?.get("sealed") is JsonObject && rawBefore != null) {
                    rawBefore
                } else {
                    sealEnvelope(sealer, before, prevText)
                }
                base.setItem("$key.replaced.$now", aside)
            }
        }

        opened[key] = value
        base.setItem(key, envelope)
    }

    private suspend fun sealLegacyReplaced(key: String) {
        val sealer = sealers.firstOrNull() ?: return
        val prefix = "$key.replaced."
        for (rk in base.keys()) {
            if (!rk.startsWith(prefix)) continue
            val rawRk = base.getItem(rk) ?: continue
            val recRk = parseObject(rawRk) ?: continue
            if (recRk["sealed"] is JsonObject) continue
            val hex = recRk["secretKeyHex"]?.jsonPrimitive?.contentOrNull
            if (hex.isNullOrEmpty()) continue
            runCatching {
                base.setItem(rk, sealEnvelope(sealer, recRk, rawRk))
            }
        }
    }

    suspend fun open(key: String): KeyVaultOpenResult {
        sealLegacyReplaced(key)
        val raw = base.getItem(key)
        val rec = parseObject(raw)
        if (raw == null || rec == null) return KeyVaultOpenResult.NONE
        val sealedObj = rec["sealed"] as? JsonObject
        if (sealedObj != null) {
            val kind = sealedObj["kind"]?.jsonPrimitive?.contentOrNull ?: return KeyVaultOpenResult.LOCKED
            val data = sealedObj["data"]?.jsonPrimitive?.contentOrNull ?: return KeyVaultOpenResult.LOCKED
            val sealer = sealerByKind(kind) ?: return KeyVaultOpenResult.LOCKED
            return try {
                opened[key] = sealer.open(data)
                KeyVaultOpenResult.OPENED
            } catch (_: Throwable) {
                KeyVaultOpenResult.LOCKED
            }
        }
        val hex = (rec["secretKeyHex"] as? JsonPrimitive)?.contentOrNull
        if (hex.isNullOrEmpty()) return KeyVaultOpenResult.NONE
        // Legacy v1 plaintext migration: keep readable in memory and seal in place if possible.
        opened[key] = raw
        val sealer = sealers.firstOrNull() ?: return KeyVaultOpenResult.UNSEALED
        return try {
            val envelope = sealEnvelope(sealer, rec, raw)
            if (opened[key] == raw) {
                base.setItem(key, envelope)
            }
            KeyVaultOpenResult.SEALED
        } catch (_: Throwable) {
            KeyVaultOpenResult.UNSEALED
        }
    }
}
