package fit.daft.protocol.crypto

import fit.daft.protocol.ActivityManifestV1
import fit.daft.protocol.ManifestSizeException
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolErrorCode
import fit.daft.protocol.ProtocolKinds
import fit.daft.protocol.ProtocolValidation
import fit.daft.protocol.ProtocolValidationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class CryptoErrorCode {
    CRYPTO_UNAVAILABLE,
    INVALID_KEY,
    INVALID_NONCE,
    INVALID_CIPHERTEXT,
    DECRYPT_FAILED,
    KEY_MISMATCH,
    NO_MATCHING_KEY,
}

class CryptoEnvelopeException(val code: CryptoErrorCode, message: String) : IllegalArgumentException(message)

@Serializable
data class EncryptedActivityEnvelopeV1(
    val type: String = ProtocolKinds.ENCRYPTED_ACTIVITY_TYPE,
    val scheme: String = ProtocolKinds.BLOB_ENCRYPTION_SCHEME_V1,
    val audience: String = "followers",
    @SerialName("key_wrap") val keyWrap: JsonObject,
    @SerialName("manifest_nonce_b64") val manifestNonceB64: String,
    @SerialName("manifest_ciphertext_b64") val manifestCiphertextB64: String,
)

sealed interface DekWrapTarget {
    data class Epoch(val epochId: String, val epochKey: ByteArray) : DekWrapTarget
    data class DirectNip44(val recipientPubkeys: List<String>) : DekWrapTarget
}

sealed interface VerifyEncryptedEnvelopeResult {
    data class Ok(
        val event: NostrEvent,
        val envelope: EncryptedActivityEnvelopeV1,
        val blobHash: String,
        val epochId: String?,
    ) : VerifyEncryptedEnvelopeResult
    data class Err(val error: ProtocolValidationException) : VerifyEncryptedEnvelopeResult
}

data class DecryptedActivityResult(val manifest: ActivityManifestV1, val dek: ByteArray)

class EnvelopeDecryptionResolver(
    val recipientSecretKey: ByteArray,
    val recipientPubkey: String,
    val getRideDek: (suspend (eventId: String) -> ByteArray?)? = null,
    val getEpochKey: (suspend (authorPubkey: String, epochId: String) -> ByteArray?)? = null,
)

/**
 * AES-256-GCM telemetry blob & `activity.enc.v1` envelope encryption ported from
 * `src/daft-protocol/crypto.ts`.
 */
object ActivityCrypto {
    const val AES_256_KEY_BYTES: Int = 32
    const val AES_GCM_NONCE_BYTES: Int = 12
    const val AES_GCM_TAG_BYTES: Int = 16
    const val BLOB_CIPHER_VERSION_V1: Byte = 0x01
    const val EPOCH_WRAP_SCHEME_V1: String = "epoch-aes-256-gcm.v1"
    const val DIRECT_NIP44_WRAP_SCHEME_V2: String = "nip44-direct.v2"

    private val AAD_BLOB_V1 = "activity.blob.v1".encodeToByteArray()
    private val AAD_MANIFEST_V1 = "activity.manifest.v1".encodeToByteArray()

    private fun epochDekAad(epochId: String): ByteArray = "activity.dek.v1:$epochId".encodeToByteArray()

    fun generateAes256Key(): ByteArray = CryptoPrimitives.randomBytes(AES_256_KEY_BYTES)
    fun generateAesGcmNonce(): ByteArray = CryptoPrimitives.randomBytes(AES_GCM_NONCE_BYTES)

    fun aesGcmEncrypt(
        plaintext: ByteArray,
        key: ByteArray,
        aad: ByteArray? = null,
        nonce: ByteArray = generateAesGcmNonce(),
    ): Pair<ByteArray, ByteArray> {
        if (key.size != AES_256_KEY_BYTES) throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Expected 32-byte key")
        if (nonce.size != AES_GCM_NONCE_BYTES) throw CryptoEnvelopeException(CryptoErrorCode.INVALID_NONCE, "Expected 12-byte nonce")
        val ct = CryptoPrimitives.aes256GcmEncrypt(plaintext, key, nonce, aad)
        return nonce.copyOf() to ct
    }

    fun aesGcmDecrypt(
        ciphertext: ByteArray,
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray? = null,
    ): ByteArray {
        if (key.size != AES_256_KEY_BYTES) throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Expected 32-byte key")
        if (nonce.size != AES_GCM_NONCE_BYTES) throw CryptoEnvelopeException(CryptoErrorCode.INVALID_NONCE, "Expected 12-byte nonce")
        if (ciphertext.size < AES_GCM_TAG_BYTES) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_CIPHERTEXT, "Ciphertext shorter than GCM tag")
        }
        return try {
            CryptoPrimitives.aes256GcmDecrypt(ciphertext, key, nonce, aad)
        } catch (_: Throwable) {
            throw CryptoEnvelopeException(CryptoErrorCode.DECRYPT_FAILED, "AES-256-GCM decryption failed")
        }
    }

    fun encryptTelemetryBlob(
        gzippedTelemetryBytes: ByteArray,
        dek: ByteArray,
        nonce: ByteArray = generateAesGcmNonce(),
    ): ByteArray {
        val (usedNonce, ct) = aesGcmEncrypt(gzippedTelemetryBytes, dek, AAD_BLOB_V1, nonce)
        val wire = ByteArray(1 + usedNonce.size + ct.size)
        wire[0] = BLOB_CIPHER_VERSION_V1
        usedNonce.copyInto(wire, 1)
        ct.copyInto(wire, 1 + usedNonce.size)
        return wire
    }

    fun decryptTelemetryBlob(encryptedBlobBytes: ByteArray, dek: ByteArray): ByteArray {
        val minLen = 1 + AES_GCM_NONCE_BYTES + AES_GCM_TAG_BYTES
        if (encryptedBlobBytes.size < minLen) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_CIPHERTEXT, "Encrypted telemetry blob is truncated")
        }
        if (encryptedBlobBytes[0] != BLOB_CIPHER_VERSION_V1) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_CIPHERTEXT, "Unsupported blob version byte: ${encryptedBlobBytes[0]}")
        }
        val nonce = encryptedBlobBytes.copyOfRange(1, 1 + AES_GCM_NONCE_BYTES)
        val ct = encryptedBlobBytes.copyOfRange(1 + AES_GCM_NONCE_BYTES, encryptedBlobBytes.size)
        return aesGcmDecrypt(ct, dek, nonce, AAD_BLOB_V1)
    }

    fun isEncryptedActivityEvent(event: NostrEvent): Boolean =
        event.kind == ProtocolKinds.ACTIVITY_EVENT_KIND &&
            event.tags.any { it.size >= 2 && it[0] == "t" && it[1] == ProtocolKinds.ENCRYPTED_ACTIVITY_TYPE }

    fun createEncryptedActivityEvent(
        manifest: ActivityManifestV1,
        dek: ByteArray,
        authorSecretKey: ByteArray,
        wrapTarget: DekWrapTarget,
        createdAt: Long? = null,
    ): NostrEvent {
        ProtocolValidation.assertValidActivityManifest(manifest)
        if (manifest.privacy.mode != "followers" || manifest.blob.encryption == null) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Encrypted event requires followers mode & encryption")
        }
        val dekB64 = ByteEncoding.bytesToBase64(dek)
        if (manifest.blob.encryption.dekB64 != dekB64) {
            throw CryptoEnvelopeException(CryptoErrorCode.KEY_MISMATCH, "DEK mismatch with manifest.blob.encryption.dek_b64")
        }

        val manifestBytes = Nip01.json.encodeToString(manifest).encodeToByteArray()
        val (mNonce, mCt) = aesGcmEncrypt(manifestBytes, dek, AAD_MANIFEST_V1)
        val tags = mutableListOf(
            listOf("t", ProtocolKinds.ENCRYPTED_ACTIVITY_TYPE),
            listOf("x", manifest.blob.hash),
        )
        val keyWrap: JsonObject = when (wrapTarget) {
            is DekWrapTarget.Epoch -> {
                if (wrapTarget.epochId.trim().isEmpty()) {
                    throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "epochId must be non-empty")
                }
                val (wNonce, wCt) = aesGcmEncrypt(dek, wrapTarget.epochKey, epochDekAad(wrapTarget.epochId))
                tags.add(listOf("epoch", wrapTarget.epochId))
                JsonObject(
                    mapOf(
                        "scheme" to JsonPrimitive(EPOCH_WRAP_SCHEME_V1),
                        "epoch_id" to JsonPrimitive(wrapTarget.epochId),
                        "nonce_b64" to JsonPrimitive(ByteEncoding.bytesToBase64(wNonce)),
                        "wrapped_dek_b64" to JsonPrimitive(ByteEncoding.bytesToBase64(wCt)),
                    ),
                )
            }
            is DekWrapTarget.DirectNip44 -> {
                val recipients = LinkedHashMap<String, JsonElement>()
                for (rawPk in wrapTarget.recipientPubkeys) {
                    val pk = rawPk.trim().lowercase()
                    if (!ProtocolValidation.isPubkeyHex(pk)) {
                        throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid recipient pubkey: $rawPk")
                    }
                    val convKey = Nip44.getConversationKey(authorSecretKey, pk)
                    try {
                        recipients[pk] = JsonPrimitive(Nip44.encrypt(dekB64, convKey))
                    } finally {
                        convKey.fill(0)
                    }
                }
                if (recipients.isEmpty()) {
                    throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Direct NIP-44 wrap requires >=1 recipient")
                }
                JsonObject(
                    mapOf(
                        "scheme" to JsonPrimitive(DIRECT_NIP44_WRAP_SCHEME_V2),
                        "recipients" to JsonObject(recipients),
                    ),
                )
            }
        }

        val envelope = EncryptedActivityEnvelopeV1(
            keyWrap = keyWrap,
            manifestNonceB64 = ByteEncoding.bytesToBase64(mNonce),
            manifestCiphertextB64 = ByteEncoding.bytesToBase64(mCt),
        )
        val content = Nip01.json.encodeToString(envelope)
        val byteLen = Nip01.utf8ByteLength(content)
        if (byteLen > ProtocolKinds.MANIFEST_MAX_BYTES) {
            throw ManifestSizeException(byteLen, ProtocolKinds.MANIFEST_MAX_BYTES)
        }
        val ts = createdAt ?: CryptoPrimitives.currentEpochSeconds()
        return Nip01.finalizeEvent(
            NostrEventTemplate(kind = ProtocolKinds.ACTIVITY_EVENT_KIND, createdAt = ts, tags = tags, content = content),
            authorSecretKey,
        )
    }

    fun verifyEncryptedActivityEnvelope(raw: JsonElement): VerifyEncryptedEnvelopeResult {
        return try {
            verifyEncryptedActivityEnvelope(ProtocolValidation.assertValidNostrEventShape(raw))
        } catch (e: ProtocolValidationException) {
            VerifyEncryptedEnvelopeResult.Err(e)
        } catch (e: Throwable) {
            VerifyEncryptedEnvelopeResult.Err(ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, e.message ?: "Invalid"))
        }
    }

    fun verifyEncryptedActivityEnvelope(event: NostrEvent): VerifyEncryptedEnvelopeResult {
        return try {
            ProtocolValidation.assertValidNostrEventShape(event)
            if (event.kind != ProtocolKinds.ACTIVITY_EVENT_KIND) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.INVALID_KIND, "Expected kind 1301"),
                )
            }
            val contentBytes = Nip01.utf8ByteLength(event.content)
            if (contentBytes > ProtocolKinds.MANIFEST_MAX_BYTES) {
                return VerifyEncryptedEnvelopeResult.Err(ManifestSizeException(contentBytes, ProtocolKinds.MANIFEST_MAX_BYTES))
            }
            if (!Nip01.verifyEvent(event)) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.INVALID_SIGNATURE, "Signature verification failed"),
                )
            }
            val env = try {
                Nip01.json.decodeFromString(EncryptedActivityEnvelopeV1.serializer(), event.content)
            } catch (e: Throwable) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.INVALID_JSON, "Invalid encrypted envelope JSON: ${e.message}"),
                )
            }
            if (env.type != ProtocolKinds.ENCRYPTED_ACTIVITY_TYPE ||
                env.scheme != ProtocolKinds.BLOB_ENCRYPTION_SCHEME_V1 ||
                env.audience != "followers"
            ) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported encrypted envelope header"),
                )
            }
            if (event.tags.none { it.size >= 2 && it[0] == "t" && it[1] == ProtocolKinds.ENCRYPTED_ACTIVITY_TYPE }) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "Missing t=activity.enc.v1 tag"),
                )
            }
            val xTags = event.tags.filter { it.size >= 2 && it[0] == "x" }
            if (xTags.size != 1 || !ProtocolValidation.isSha256Hex(xTags[0][1])) {
                return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "Missing or invalid x tag"),
                )
            }
            val scheme = (env.keyWrap["scheme"] as? JsonPrimitive)?.contentOrNull
            val epochId: String? = when (scheme) {
                EPOCH_WRAP_SCHEME_V1 -> {
                    val eid = (env.keyWrap["epoch_id"] as? JsonPrimitive)?.contentOrNull
                    if (eid.isNullOrBlank()) {
                        return VerifyEncryptedEnvelopeResult.Err(
                            ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Missing epoch_id"),
                        )
                    }
                    val epochTags = event.tags.filter { it.size >= 2 && it[0] == "epoch" }
                    if (epochTags.size != 1 || epochTags[0][1] != eid) {
                        return VerifyEncryptedEnvelopeResult.Err(
                            ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "epoch tag mismatch"),
                        )
                    }
                    eid
                }
                DIRECT_NIP44_WRAP_SCHEME_V2 -> {
                    if (env.keyWrap["recipients"] !is JsonObject) {
                        return VerifyEncryptedEnvelopeResult.Err(
                            ProtocolValidationException(ProtocolErrorCode.INVALID_TYPE, "recipients must be object"),
                        )
                    }
                    null
                }
                else -> return VerifyEncryptedEnvelopeResult.Err(
                    ProtocolValidationException(ProtocolErrorCode.UNKNOWN_VERSION, "Unsupported key_wrap scheme: $scheme"),
                )
            }
            VerifyEncryptedEnvelopeResult.Ok(event, env, xTags[0][1], epochId)
        } catch (e: ProtocolValidationException) {
            VerifyEncryptedEnvelopeResult.Err(e)
        } catch (e: Throwable) {
            VerifyEncryptedEnvelopeResult.Err(ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, e.message ?: "Invalid"))
        }
    }

    suspend fun decryptActivityEnvelope(
        event: NostrEvent,
        envelope: EncryptedActivityEnvelopeV1,
        outerBlobHash: String,
        resolver: EnvelopeDecryptionResolver,
    ): DecryptedActivityResult {
        var dek: ByteArray? = resolver.getRideDek?.invoke(event.id)
        val scheme = (envelope.keyWrap["scheme"] as? JsonPrimitive)?.contentOrNull

        if (dek == null && scheme == EPOCH_WRAP_SCHEME_V1) {
            val epochId = (envelope.keyWrap["epoch_id"] as? JsonPrimitive)?.contentOrNull ?: ""
            val epochKey = resolver.getEpochKey?.invoke(event.pubkey, epochId)
            if (epochKey != null) {
                val nonce = ByteEncoding.base64ToBytes((envelope.keyWrap["nonce_b64"] as JsonPrimitive).content)
                val wrapped = ByteEncoding.base64ToBytes((envelope.keyWrap["wrapped_dek_b64"] as JsonPrimitive).content)
                dek = aesGcmDecrypt(wrapped, epochKey, nonce, epochDekAad(epochId))
            }
        }

        if (dek == null && scheme == DIRECT_NIP44_WRAP_SCHEME_V2) {
            val recipients = envelope.keyWrap["recipients"] as? JsonObject
            val ct = (recipients?.get(resolver.recipientPubkey) as? JsonPrimitive)?.contentOrNull
            if (ct != null) {
                val convKey = Nip44.getConversationKey(resolver.recipientSecretKey, event.pubkey)
                try {
                    dek = ByteEncoding.base64ToBytes(Nip44.decrypt(ct, convKey))
                } catch (_: Throwable) {
                    throw CryptoEnvelopeException(CryptoErrorCode.DECRYPT_FAILED, "Failed to unwrap direct NIP-44 DEK")
                } finally {
                    convKey.fill(0)
                }
            }
        }

        val resolvedDek = dek ?: throw CryptoEnvelopeException(CryptoErrorCode.NO_MATCHING_KEY, "No authorized key for ${event.id}")
        val mNonce = ByteEncoding.base64ToBytes(envelope.manifestNonceB64)
        val mCt = ByteEncoding.base64ToBytes(envelope.manifestCiphertextB64)
        val manifestBytes = aesGcmDecrypt(mCt, resolvedDek, mNonce, AAD_MANIFEST_V1)
        val parsedJson = Nip01.json.parseToJsonElement(manifestBytes.decodeToString())
        ProtocolValidation.assertValidManifestJson(parsedJson)
        val manifest = Nip01.json.decodeFromJsonElement(ActivityManifestV1.serializer(), parsedJson)
        if (manifest.blob.hash != outerBlobHash) {
            throw ProtocolValidationException(ProtocolErrorCode.TAG_MISMATCH, "Inner blob hash != outer x tag")
        }
        if (manifest.privacy.mode != "followers" ||
            manifest.blob.encryption?.dekB64 != ByteEncoding.bytesToBase64(resolvedDek)
        ) {
            throw CryptoEnvelopeException(CryptoErrorCode.KEY_MISMATCH, "Decrypted manifest DEK mismatch")
        }
        return DecryptedActivityResult(manifest = manifest, dek = resolvedDek)
    }
}
