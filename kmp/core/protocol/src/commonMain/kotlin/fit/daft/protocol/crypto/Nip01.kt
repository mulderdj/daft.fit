package fit.daft.protocol.crypto

import fit.daft.protocol.ActivityManifestV1
import fit.daft.protocol.ManifestSizeException
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolErrorCode
import fit.daft.protocol.ProtocolKinds
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.ProtocolValidationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

data class NostrIdentity(
    val secretKey: ByteArray,
    val pubkey: String,
)

sealed interface VerifyActivityEventResult {
    data class Ok(val event: NostrEvent, val manifest: ActivityManifestV1) : VerifyActivityEventResult
    data class Err(val error: ProtocolValidationException) : VerifyActivityEventResult
}

/**
 * Pure-Kotlin NIP-01 canonical JSON hashing, Schnorr signing, strict fresh-copy verification,
 * and `kind 1301` activity event creation/verification ported from `src/daft-protocol/nostr.ts`.
 */
object Nip01 {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    fun utf8ByteLength(value: String): Int = value.encodeToByteArray().size

    fun generateIdentity(): NostrIdentity {
        var secret: ByteArray
        do {
            secret = CryptoPrimitives.randomBytes(32)
        } while (!CryptoPrimitives.secp256k1SecKeyVerify(secret))
        return NostrIdentity(secretKey = secret, pubkey = derivePublicKey(secret))
    }

    fun derivePublicKey(secretKey: ByteArray): String =
        ByteEncoding.bytesToHex(CryptoPrimitives.secp256k1PubkeyXOnly(secretKey))

    /** Exact NIP-01 JSON string escaping (`\"`, `\\`, `\n`, `\r`, `\t`, `\b`, `\f`, control chars). */
    fun escapeJsonString(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c.code < 0x20) {
                    val hex = c.code.toString(16).padStart(4, '0')
                    sb.append("\\u").append(hex)
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun serializeForId(
        pubkey: String,
        createdAt: Long,
        kind: Int,
        tags: List<List<String>>,
        content: String,
    ): String = buildString {
        append("[0,")
        append(escapeJsonString(pubkey))
        append(',').append(createdAt)
        append(',').append(kind)
        append(",[")
        tags.forEachIndexed { ti, tag ->
            if (ti > 0) append(',')
            append('[')
            tag.forEachIndexed { vi, v ->
                if (vi > 0) append(',')
                append(escapeJsonString(v))
            }
            append(']')
        }
        append("],")
        append(escapeJsonString(content))
        append(']')
    }

    fun getEventHash(
        pubkey: String,
        createdAt: Long,
        kind: Int,
        tags: List<List<String>>,
        content: String,
    ): String {
        val serialized = serializeForId(pubkey, createdAt, kind, tags, content)
        return ByteEncoding.bytesToHex(CryptoPrimitives.sha256(serialized.encodeToByteArray()))
    }

    fun getEventHash(event: NostrEvent): String =
        getEventHash(event.pubkey, event.createdAt, event.kind, event.tags, event.content)

    fun finalizeEvent(
        template: NostrEventTemplate,
        secretKey: ByteArray,
        auxRand32: ByteArray? = null,
    ): NostrEvent {
        val pubkey = derivePublicKey(secretKey)
        val idHex = getEventHash(pubkey, template.createdAt, template.kind, template.tags, template.content)
        val sig = CryptoPrimitives.secp256k1SignSchnorr(ByteEncoding.hexToBytes(idHex), secretKey, auxRand32)
        return NostrEvent(
            id = idHex,
            pubkey = pubkey,
            createdAt = template.createdAt,
            kind = template.kind,
            tags = template.tags.map { it.toList() },
            content = template.content,
            sig = ByteEncoding.bytesToHex(sig),
        )
    }

    /** Always constructs a fresh 7-field copy and runs real BIP-340 Schnorr verification. */
    fun verifyEvent(event: NostrEvent): Boolean {
        return try {
            val clean = NostrEvent(
                id = event.id,
                pubkey = event.pubkey,
                createdAt = event.createdAt,
                kind = event.kind,
                tags = event.tags.map { it.toList() },
                content = event.content,
                sig = event.sig,
            )
            ProtocolValidation.assertValidNostrEventShape(clean)
            val expectedId = getEventHash(clean)
            if (expectedId != clean.id) return false
            CryptoPrimitives.secp256k1VerifySchnorr(
                sig64 = ByteEncoding.hexToBytes(clean.sig),
                msg32 = ByteEncoding.hexToBytes(clean.id),
                pubkeyXOnly32 = ByteEncoding.hexToBytes(clean.pubkey),
            )
        } catch (_: Throwable) {
            false
        }
    }

    fun verifySignedEvent(event: NostrEvent?): NostrEvent? {
        if (event == null) return null
        val clean = NostrEvent(
            id = event.id,
            pubkey = event.pubkey,
            createdAt = event.createdAt,
            kind = event.kind,
            tags = event.tags.map { it.toList() },
            content = event.content,
            sig = event.sig,
        )
        return if (verifyEvent(clean)) clean else null
    }

    fun verifySignedEvent(raw: JsonElement?): NostrEvent? {
        if (raw == null) return null
        return try {
            val ev = ProtocolValidation.assertValidNostrEventShape(raw)
            if (verifyEvent(ev)) ev else null
        } catch (_: Throwable) {
            null
        }
    }

    fun createActivityEvent(
        manifest: ActivityManifestV1,
        secretKey: ByteArray,
        createdAt: Long? = null,
    ): NostrEvent {
        ProtocolValidation.assertValidActivityManifest(manifest)
        if (manifest.privacy.mode != "public" || manifest.blob.encryption != null) {
            throw ProtocolValidationException(
                ProtocolErrorCode.INVALID_VALUE,
                "Refusing to publish non-public manifest as plaintext kind 1301",
            )
        }
        val content = json.encodeToString(manifest)
        val byteLen = utf8ByteLength(content)
        if (byteLen > ProtocolKinds.MANIFEST_MAX_BYTES) {
            throw ManifestSizeException(byteLen, ProtocolKinds.MANIFEST_MAX_BYTES)
        }
        val ts = createdAt ?: CryptoPrimitives.currentEpochSeconds()
        return finalizeEvent(
            NostrEventTemplate(
                kind = ProtocolKinds.ACTIVITY_EVENT_KIND,
                createdAt = ts,
                tags = listOf(
                    listOf("t", ProtocolKinds.ACTIVITY_MANIFEST_TYPE),
                    listOf("sport", manifest.sport),
                    listOf("x", manifest.blob.hash),
                ),
                content = content,
            ),
            secretKey,
        )
    }

    fun verifyActivityEvent(raw: JsonElement): VerifyActivityEventResult {
        return try {
            val event = ProtocolValidation.assertValidNostrEventShape(raw)
            verifyActivityEvent(event)
        } catch (e: ProtocolValidationException) {
            VerifyActivityEventResult.Err(e)
        } catch (e: Throwable) {
            VerifyActivityEventResult.Err(ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, e.message ?: "Invalid event"))
        }
    }

    fun verifyActivityEvent(event: NostrEvent): VerifyActivityEventResult {
        return try {
            ProtocolValidation.assertValidNostrEventShape(event)
            if (event.kind != ProtocolKinds.ACTIVITY_EVENT_KIND) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(
                        ProtocolErrorCode.INVALID_KIND,
                        "Expected kind ${ProtocolKinds.ACTIVITY_EVENT_KIND}, got ${event.kind}",
                    ),
                )
            }
            val contentBytes = utf8ByteLength(event.content)
            if (contentBytes > ProtocolKinds.MANIFEST_MAX_BYTES) {
                return VerifyActivityEventResult.Err(ManifestSizeException(contentBytes, ProtocolKinds.MANIFEST_MAX_BYTES))
            }
            if (!verifyEvent(event)) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(
                        ProtocolErrorCode.INVALID_SIGNATURE,
                        "Nostr event ID or BIP-340 Schnorr signature verification failed",
                    ),
                )
            }
            val parsedJson = try {
                json.parseToJsonElement(event.content)
            } catch (e: Throwable) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.INVALID_JSON, "Failed to parse manifest JSON: ${e.message}"),
                )
            }
            ProtocolValidation.assertValidManifestJson(parsedJson)
            val manifest = json.decodeFromJsonElement(ActivityManifestV1.serializer(), parsedJson)
            if (manifest.privacy.mode != "public" || manifest.blob.encryption != null) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(
                        ProtocolErrorCode.INVALID_VALUE,
                        "Plaintext activity.v1 must declare public mode and null encryption",
                    ),
                )
            }
            if (event.tags.none { it.size >= 2 && it[0] == "t" && it[1] == ProtocolKinds.ACTIVITY_MANIFEST_TYPE }) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "Missing required [\"t\", \"activity.v1\"] tag"),
                )
            }
            val sportTags = event.tags.filter { it.size >= 2 && it[0] == "sport" }
            if (sportTags.none { it[1] == manifest.sport }) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "sport tag does not match manifest.sport"),
                )
            }
            val xTags = event.tags.filter { it.size >= 2 && it[0] == "x" }
            if (xTags.size != 1 || xTags[0][1] != manifest.blob.hash) {
                return VerifyActivityEventResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "x tag must appear once and match manifest.blob.hash"),
                )
            }
            VerifyActivityEventResult.Ok(event = event, manifest = manifest)
        } catch (e: ProtocolValidationException) {
            VerifyActivityEventResult.Err(e)
        } catch (e: Throwable) {
            VerifyActivityEventResult.Err(ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, e.message ?: "Invalid event"))
        }
    }
}
