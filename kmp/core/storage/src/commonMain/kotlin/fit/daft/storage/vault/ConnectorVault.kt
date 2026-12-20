package fit.daft.storage.vault

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ConnectorVaultError(val code: String, message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * Sealed credential vault for external connectors (`garmin`, `intervals`).
 * Pure-Kotlin port of `src/connectors/vault.js`: strictly fail-closed (never
 * writes plaintext credentials to storage).
 */
class ConnectorVault(
    private val storage: VaultKeyValue,
    initialSealers: List<PlatformSealer> = emptyList(),
    private val riderKey: (String) -> String = { it },
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    private var sealers: List<PlatformSealer> = initialSealers.toList()
    private val openedSecrets = LinkedHashMap<String, JsonObject>()

    val sealerKind: String get() = sealers.firstOrNull()?.kind ?: "none"

    fun useSealers(next: List<PlatformSealer>) {
        sealers = next.toList()
    }

    fun clearMemoryCache() {
        openedSecrets.clear()
    }

    private fun slot(service: String): String = riderKey("daftfit:connector:$service.v1")

    private fun sealerByKind(kind: String): PlatformSealer? = sealers.firstOrNull { it.kind == kind }

    private fun parseObject(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
    }

    private fun stripSecretFields(meta: JsonObject): JsonObject = buildJsonObject {
        for ((k, v) in meta) {
            if (k !in SECRET_FIELDS) put(k, v)
        }
    }

    fun getMeta(service: String): JsonObject? {
        val env = parseObject(storage.getItem(slot(service))) ?: return null
        val meta = env["meta"] as? JsonObject ?: buildJsonObject {}
        val sealed = env["sealed"] as? JsonObject
        val hasSecret = !sealed?.get("data")?.jsonPrimitive?.contentOrNull.isNullOrEmpty()
        val kind = sealed?.get("kind")?.jsonPrimitive?.contentOrNull
        return buildJsonObject {
            for ((k, v) in meta) put(k, v)
            put("hasSecret", hasSecret)
            if (kind != null) put("sealerKind", kind) else put("sealerKind", JsonNull)
        }
    }

    fun updateMeta(service: String, metaPatch: JsonObject): JsonObject? {
        val key = slot(service)
        val existing = parseObject(storage.getItem(key))
        val prevMeta = existing?.get("meta") as? JsonObject ?: buildJsonObject {}
        val merged = buildJsonObject {
            for ((k, v) in prevMeta) put(k, v)
            for ((k, v) in metaPatch) put(k, v)
        }
        val cleanMeta = stripSecretFields(merged)
        val nextEnv = buildJsonObject {
            put("v", VAULT_VERSION)
            put("service", service)
            put("meta", cleanMeta)
            put("sealed", existing?.get("sealed") ?: JsonNull)
        }
        assertNoPlaintextSecrets(nextEnv)
        storage.setItem(key, json.encodeToString(JsonObject.serializer(), nextEnv))
        return getMeta(service)
    }

    suspend fun saveCredentials(
        service: String,
        secrets: JsonObject,
        meta: JsonObject = buildJsonObject {},
        ifKey: String? = null,
    ): JsonObject? {
        val primary = sealers.firstOrNull()
            ?: throw ConnectorVaultError("no-sealer", "Secure credential storage is unavailable on this device.")
        val key = slot(service)
        val plain = json.encodeToString(JsonObject.serializer(), secrets)
        val cipher = primary.seal(plain)
        val roundTrip = primary.open(cipher)
        if (roundTrip != plain) {
            throw ConnectorVaultError("seal-verify-failed", "Sealed credential verification failed.")
        }
        if (ifKey != null && !holds(service, ifKey)) return getMeta(service)
        val existing = parseObject(storage.getItem(key))
        val prevMeta = existing?.get("meta") as? JsonObject ?: buildJsonObject {}
        val merged = buildJsonObject {
            for ((k, v) in prevMeta) put(k, v)
            for ((k, v) in meta) put(k, v)
        }
        val cleanMeta = stripSecretFields(merged)
        val envelope = buildJsonObject {
            put("v", VAULT_VERSION)
            put("service", service)
            put("meta", cleanMeta)
            put(
                "sealed",
                buildJsonObject {
                    put("kind", primary.kind)
                    put("data", cipher)
                },
            )
        }
        assertNoPlaintextSecrets(envelope, secrets)
        storage.setItem(key, json.encodeToString(JsonObject.serializer(), envelope))
        openedSecrets[key] = secrets
        return getMeta(service)
    }

    fun holds(service: String, apiKey: String): Boolean =
        openedSecrets[slot(service)]?.get("apiKey")?.jsonPrimitive?.contentOrNull == apiKey

    suspend fun openCredentials(service: String): JsonObject? {
        val key = slot(service)
        openedSecrets[key]?.let { return it }
        val env = parseObject(storage.getItem(key)) ?: return null
        val sealed = env["sealed"] as? JsonObject ?: return null
        val kind = sealed["kind"]?.jsonPrimitive?.contentOrNull ?: return null
        val data = sealed["data"]?.jsonPrimitive?.contentOrNull ?: return null
        val sealer = sealerByKind(kind)
            ?: throw ConnectorVaultError("locked", "No $kind sealer available to unlock $service.")
        val plain = sealer.open(data)
        val parsed = parseObject(plain) ?: return null
        openedSecrets[key] = parsed
        return parsed
    }

    fun wipeCredentials(service: String, keepMeta: JsonObject? = null) {
        val key = slot(service)
        openedSecrets.remove(key)
        if (keepMeta != null) {
            val cleanMeta = stripSecretFields(keepMeta)
            val envelope = buildJsonObject {
                put("v", VAULT_VERSION)
                put("service", service)
                put("meta", cleanMeta)
                put("sealed", JsonNull)
            }
            assertNoPlaintextSecrets(envelope)
            storage.setItem(key, json.encodeToString(JsonObject.serializer(), envelope))
        } else {
            storage.removeItem(key)
        }
    }

    companion object {
        const val VAULT_VERSION = 1
        val SECRET_FIELDS: Set<String> = setOf("apiKey", "token", "accessToken", "bearerToken", "secret")

        fun assertNoPlaintextSecrets(
            envelope: JsonObject,
            secrets: JsonObject = buildJsonObject {},
            json: Json = Json,
        ) {
            val serialized = json.encodeToString(JsonObject.serializer(), envelope)
            val meta = envelope["meta"] as? JsonObject
            for (field in SECRET_FIELDS) {
                if (field in envelope) {
                    throw ConnectorVaultError("plaintext-secret", "Refusing to store plaintext field: $field")
                }
                if (meta != null && field in meta) {
                    throw ConnectorVaultError("plaintext-secret", "Refusing to store plaintext metadata field: $field")
                }
            }
            for ((_, v) in secrets) {
                val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim() ?: continue
                if (s.length >= 8 && serialized.contains(s)) {
                    throw ConnectorVaultError("plaintext-secret", "Refusing to persist unsealed secret material")
                }
            }
        }
    }
}
