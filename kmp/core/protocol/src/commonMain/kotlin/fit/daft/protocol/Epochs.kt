package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoEnvelopeException
import fit.daft.protocol.crypto.CryptoErrorCode
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import fit.daft.protocol.crypto.Nip44
import fit.daft.protocol.crypto.Nip59
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

object EpochGrantTypes {
    const val EPOCH_KEY_GRANT_TYPE = "epoch-key.v1"
    const val RIDE_DEK_GRANT_TYPE = "ride-dek.v1"
    private const val AES_256_KEY_BYTES = 32
}

data class EpochDescriptor(
    val epochId: String,
    val ownerPubkey: String,
    val version: Int,
    val keyBytes: ByteArray,
    val memberPubkeys: List<String>,
    val createdAt: Long,
)

@Serializable
data class EpochKeyGrantPayloadV1(
    val type: String = EpochGrantTypes.EPOCH_KEY_GRANT_TYPE,
    @SerialName("epoch_id") val epochId: String,
    val version: Int,
    @SerialName("key_b64") val keyB64: String,
    @SerialName("created_at") val createdAt: Long,
)

@Serializable
data class RideDekGrantPayloadV1(
    val type: String = EpochGrantTypes.RIDE_DEK_GRANT_TYPE,
    @SerialName("event_id") val eventId: String,
    @SerialName("blob_hash") val blobHash: String,
    @SerialName("dek_b64") val dekB64: String,
    @SerialName("created_at") val createdAt: Long,
)

sealed interface DecryptedKeyGrant {
    val grantEventId: String
    val ownerPubkey: String
    val createdAt: Long

    data class Epoch(
        override val grantEventId: String,
        override val ownerPubkey: String,
        val epochId: String,
        val version: Int,
        val keyBytes: ByteArray,
        override val createdAt: Long,
    ) : DecryptedKeyGrant

    data class RideDek(
        override val grantEventId: String,
        override val ownerPubkey: String,
        val targetEventId: String,
        val blobHash: String,
        val dekBytes: ByteArray,
        override val createdAt: Long,
    ) : DecryptedKeyGrant
}

/**
 * Follower epoch key generation and NIP-44 / NIP-59 key-grant envelopes.
 * Ported from `src/daft-protocol/epochs.ts`.
 */
object Epochs {
    private const val AES_256_KEY_BYTES = 32

    private fun randomHexSuffix(byteCount: Int = 4): String =
        ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(byteCount))

    fun createFollowerEpoch(
        ownerPubkey: String,
        version: Int,
        memberPubkeys: List<String>,
        nowSeconds: Long = CryptoPrimitives.currentEpochSeconds(),
    ): EpochDescriptor {
        val normalizedOwner = ownerPubkey.trim().lowercase()
        if (!ProtocolValidation.isPubkeyHex(normalizedOwner)) {
            throw ProtocolValidationException(
                ProtocolErrorCode.INVALID_VALUE,
                "Invalid owner pubkey for epoch: \"$ownerPubkey\"",
            )
        }
        if (version < 1) {
            throw ProtocolValidationException(
                ProtocolErrorCode.INVALID_VALUE,
                "Epoch version must be a positive integer, got $version",
            )
        }
        val members = memberPubkeys
            .map { it.trim().lowercase() }
            .filter { it != normalizedOwner }
            .distinct()
        for (pk in members) {
            if (!ProtocolValidation.isPubkeyHex(pk)) {
                throw ProtocolValidationException(
                    ProtocolErrorCode.INVALID_VALUE,
                    "Invalid member pubkey in epoch: \"$pk\"",
                )
            }
        }
        return EpochDescriptor(
            epochId = "ep_v${version}_${randomHexSuffix(4)}",
            ownerPubkey = normalizedOwner,
            version = version,
            keyBytes = CryptoPrimitives.randomBytes(AES_256_KEY_BYTES),
            memberPubkeys = members,
            createdAt = nowSeconds,
        )
    }

    fun createEpochKeyGrantEvent(
        epochId: String,
        version: Int,
        keyBytes: ByteArray,
        epochCreatedAt: Long,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        val normalizedRecipient = recipientPubkey.trim().lowercase()
        if (!ProtocolValidation.isPubkeyHex(normalizedRecipient)) {
            throw ProtocolValidationException(
                ProtocolErrorCode.INVALID_VALUE,
                "Invalid recipient pubkey for epoch grant: \"$recipientPubkey\"",
            )
        }
        if (keyBytes.size != AES_256_KEY_BYTES) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Epoch key must be $AES_256_KEY_BYTES bytes")
        }
        val payload = EpochKeyGrantPayloadV1(
            epochId = epochId,
            version = version,
            keyB64 = ByteEncoding.bytesToBase64(keyBytes),
            createdAt = epochCreatedAt,
        )
        val convKey = Nip44.getConversationKey(authorSecretKey, normalizedRecipient)
        return try {
            val content = Nip44.encrypt(Nip01.json.encodeToString(payload), convKey)
            Nip01.finalizeEvent(
                NostrEventTemplate(
                    kind = ProtocolKinds.KEY_GRANT_EVENT_KIND,
                    createdAt = createdAt,
                    tags = listOf(
                        listOf("t", EpochGrantTypes.EPOCH_KEY_GRANT_TYPE),
                        listOf("p", normalizedRecipient),
                        listOf("epoch", epochId),
                    ),
                    content = content,
                ),
                authorSecretKey,
            )
        } finally {
            convKey.fill(0)
        }
    }

    fun createEpochKeyGrantEvent(
        epoch: EpochDescriptor,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent = createEpochKeyGrantEvent(
        epochId = epoch.epochId,
        version = epoch.version,
        keyBytes = epoch.keyBytes,
        epochCreatedAt = epoch.createdAt,
        recipientPubkey = recipientPubkey,
        authorSecretKey = authorSecretKey,
        createdAt = createdAt,
    )

    fun createRideDekGrantEvent(
        targetEventId: String,
        blobHash: String,
        dekBytes: ByteArray,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        val normalizedRecipient = recipientPubkey.trim().lowercase()
        if (!ProtocolValidation.isSha256Hex(targetEventId)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid target eventId for ride DEK grant: \"$targetEventId\"")
        }
        if (!ProtocolValidation.isSha256Hex(blobHash)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid blobHash for ride DEK grant: \"$blobHash\"")
        }
        if (!ProtocolValidation.isPubkeyHex(normalizedRecipient)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid recipient pubkey for ride DEK grant: \"$recipientPubkey\"")
        }
        if (dekBytes.size != AES_256_KEY_BYTES) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Ride DEK must be $AES_256_KEY_BYTES bytes")
        }
        val payload = RideDekGrantPayloadV1(
            eventId = targetEventId,
            blobHash = blobHash,
            dekB64 = ByteEncoding.bytesToBase64(dekBytes),
            createdAt = createdAt,
        )
        val convKey = Nip44.getConversationKey(authorSecretKey, normalizedRecipient)
        return try {
            val content = Nip44.encrypt(Nip01.json.encodeToString(payload), convKey)
            Nip01.finalizeEvent(
                NostrEventTemplate(
                    kind = ProtocolKinds.KEY_GRANT_EVENT_KIND,
                    createdAt = createdAt,
                    tags = listOf(
                        listOf("t", EpochGrantTypes.RIDE_DEK_GRANT_TYPE),
                        listOf("p", normalizedRecipient),
                        listOf("e", targetEventId),
                    ),
                    content = content,
                ),
                authorSecretKey,
            )
        } finally {
            convKey.fill(0)
        }
    }

    fun createGiftWrappedEpochKeyGrant(
        epochId: String,
        version: Int,
        keyBytes: ByteArray,
        epochCreatedAt: Long,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        val normalizedRecipient = recipientPubkey.trim().lowercase()
        if (!ProtocolValidation.isPubkeyHex(normalizedRecipient)) {
            throw ProtocolValidationException(
                ProtocolErrorCode.INVALID_VALUE,
                "Invalid recipient pubkey for gift-wrapped epoch grant: \"$recipientPubkey\"",
            )
        }
        if (keyBytes.size != AES_256_KEY_BYTES) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Epoch key must be $AES_256_KEY_BYTES bytes")
        }
        val payload = EpochKeyGrantPayloadV1(
            epochId = epochId,
            version = version,
            keyB64 = ByteEncoding.bytesToBase64(keyBytes),
            createdAt = epochCreatedAt,
        )
        return Nip59.wrapEvent(
            rumorTemplate = NostrEventTemplate(
                kind = ProtocolKinds.KEY_GRANT_EVENT_KIND,
                createdAt = createdAt,
                tags = listOf(
                    listOf("t", EpochGrantTypes.EPOCH_KEY_GRANT_TYPE),
                    listOf("p", normalizedRecipient),
                    listOf("epoch", epochId),
                ),
                content = Nip01.json.encodeToString(payload),
            ),
            senderSecretKey = authorSecretKey,
            recipientPubkey = normalizedRecipient,
            nowS = createdAt,
        )
    }

    fun createGiftWrappedEpochKeyGrant(
        epoch: EpochDescriptor,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent = createGiftWrappedEpochKeyGrant(
        epochId = epoch.epochId,
        version = epoch.version,
        keyBytes = epoch.keyBytes,
        epochCreatedAt = epoch.createdAt,
        recipientPubkey = recipientPubkey,
        authorSecretKey = authorSecretKey,
        createdAt = createdAt,
    )

    fun createGiftWrappedRideDekGrant(
        targetEventId: String,
        blobHash: String,
        dekBytes: ByteArray,
        recipientPubkey: String,
        authorSecretKey: ByteArray,
        createdAt: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        val normalizedRecipient = recipientPubkey.trim().lowercase()
        if (!ProtocolValidation.isSha256Hex(targetEventId)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid target eventId for gift-wrapped ride DEK grant")
        }
        if (!ProtocolValidation.isSha256Hex(blobHash)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid blobHash for gift-wrapped ride DEK grant")
        }
        if (!ProtocolValidation.isPubkeyHex(normalizedRecipient)) {
            throw ProtocolValidationException(ProtocolErrorCode.INVALID_VALUE, "Invalid recipient pubkey for gift-wrapped ride DEK grant")
        }
        if (dekBytes.size != AES_256_KEY_BYTES) {
            throw CryptoEnvelopeException(CryptoErrorCode.INVALID_KEY, "Ride DEK must be $AES_256_KEY_BYTES bytes")
        }
        val payload = RideDekGrantPayloadV1(
            eventId = targetEventId,
            blobHash = blobHash,
            dekB64 = ByteEncoding.bytesToBase64(dekBytes),
            createdAt = createdAt,
        )
        return Nip59.wrapEvent(
            rumorTemplate = NostrEventTemplate(
                kind = ProtocolKinds.KEY_GRANT_EVENT_KIND,
                createdAt = createdAt,
                tags = listOf(
                    listOf("t", EpochGrantTypes.RIDE_DEK_GRANT_TYPE),
                    listOf("p", normalizedRecipient),
                    listOf("e", targetEventId),
                ),
                content = Nip01.json.encodeToString(payload),
            ),
            senderSecretKey = authorSecretKey,
            recipientPubkey = normalizedRecipient,
            nowS = createdAt,
        )
    }

    private fun parseGrantPayloadFromRumor(
        grantEventId: String,
        ownerPubkey: String,
        tags: List<List<String>>,
        jsonText: String,
    ): DecryptedKeyGrant? {
        val obj = Nip01.json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        return when (type) {
            EpochGrantTypes.EPOCH_KEY_GRANT_TYPE -> {
                val epochId = (obj["epoch_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
                val versionNum = (obj["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
                if (versionNum % 1.0 != 0.0 || versionNum < 1.0 || versionNum > Int.MAX_VALUE) return null
                val keyB64 = (obj["key_b64"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
                val createdAtNum = (obj["created_at"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
                if (tags.none { it.size >= 2 && it[0] == "epoch" && it[1] == epochId }) return null
                val keyBytes = ByteEncoding.base64ToBytes(keyB64)
                if (keyBytes.size != AES_256_KEY_BYTES) return null
                DecryptedKeyGrant.Epoch(
                    grantEventId = grantEventId,
                    ownerPubkey = ownerPubkey,
                    epochId = epochId,
                    version = versionNum.toInt(),
                    keyBytes = keyBytes,
                    createdAt = kotlin.math.floor(createdAtNum).toLong(),
                )
            }

            EpochGrantTypes.RIDE_DEK_GRANT_TYPE -> {
                val eventId = (obj["event_id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
                val blobHash = (obj["blob_hash"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
                if (!ProtocolValidation.isSha256Hex(eventId) || !ProtocolValidation.isSha256Hex(blobHash)) return null
                val dekB64 = (obj["dek_b64"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
                val createdAtNum = (obj["created_at"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
                if (tags.none { it.size >= 2 && it[0] == "e" && it[1] == eventId }) return null
                val dekBytes = ByteEncoding.base64ToBytes(dekB64)
                if (dekBytes.size != AES_256_KEY_BYTES) return null
                DecryptedKeyGrant.RideDek(
                    grantEventId = grantEventId,
                    ownerPubkey = ownerPubkey,
                    targetEventId = eventId,
                    blobHash = blobHash,
                    dekBytes = dekBytes,
                    createdAt = kotlin.math.floor(createdAtNum).toLong(),
                )
            }

            else -> null
        }
    }

    fun verifyAndDecryptKeyGrantEvent(
        rawEvent: NostrEvent,
        recipientSecretKey: ByteArray,
        recipientPubkey: String,
    ): DecryptedKeyGrant? {
        return try {
            ProtocolValidation.assertValidNostrEventShape(rawEvent)
            if (rawEvent.kind != ProtocolKinds.KEY_GRANT_EVENT_KIND) return null
            val verified = Nip01.verifySignedEvent(rawEvent) ?: return null
            if (verified.tags.none { it.size >= 2 && it[0] == "p" && it[1] == recipientPubkey }) return null
            val convKey = Nip44.getConversationKey(recipientSecretKey, verified.pubkey)
            val decrypted = try {
                Nip44.decrypt(verified.content, convKey)
            } finally {
                convKey.fill(0)
            }
            parseGrantPayloadFromRumor(verified.id, verified.pubkey, verified.tags, decrypted)
        } catch (_: Throwable) {
            null
        }
    }

    fun verifyAndUnwrapKeyGrant(
        rawEvent: NostrEvent,
        recipientSecretKey: ByteArray,
        recipientPubkey: String,
    ): DecryptedKeyGrant? {
        return try {
            ProtocolValidation.assertValidNostrEventShape(rawEvent)
            if (rawEvent.kind == ProtocolKinds.KEY_GRANT_EVENT_KIND) {
                return verifyAndDecryptKeyGrantEvent(rawEvent, recipientSecretKey, recipientPubkey)
            }
            if (rawEvent.kind != ProtocolKinds.GIFT_WRAP_EVENT_KIND) return null
            val verifiedWrap = Nip01.verifySignedEvent(rawEvent) ?: return null
            if (verifiedWrap.tags.none { it.size >= 2 && it[0] == "p" && it[1] == recipientPubkey }) return null
            val rumor = Nip59.unwrapEvent(verifiedWrap, recipientSecretKey)
            if (rumor.kind != ProtocolKinds.KEY_GRANT_EVENT_KIND || !ProtocolValidation.isPubkeyHex(rumor.pubkey)) {
                return null
            }
            parseGrantPayloadFromRumor(
                grantEventId = rumor.id.ifEmpty { verifiedWrap.id },
                ownerPubkey = rumor.pubkey,
                tags = rumor.tags,
                jsonText = rumor.content,
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun verifyAndUnwrapKeyGrant(
        raw: JsonElement,
        recipientSecretKey: ByteArray,
        recipientPubkey: String,
    ): DecryptedKeyGrant? = try {
        verifyAndUnwrapKeyGrant(ProtocolValidation.assertValidNostrEventShape(raw), recipientSecretKey, recipientPubkey)
    } catch (_: Throwable) {
        null
    }
}
