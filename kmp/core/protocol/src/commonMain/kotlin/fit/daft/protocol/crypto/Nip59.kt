package fit.daft.protocol.crypto

import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.ProtocolKinds
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class Nip59Rumor(
    val id: String,
    val pubkey: String,
    @kotlinx.serialization.SerialName("created_at") val createdAt: Long,
    val kind: Int,
    val tags: List<List<String>>,
    val content: String,
)

/**
 * Pure-Kotlin NIP-59 gift wrap: Rumor (unsigned) -> Seal (kind 13) -> Gift Wrap (kind 1059).
 */
object Nip59 {
    private const val TWO_DAYS_S: Long = 2L * 24L * 3600L

    private fun randomPastTimestamp(nowS: Long): Long {
        val bytes = CryptoPrimitives.randomBytes(4)
        val raw = ByteEncoding.readUInt32BE(bytes, 0)
        return nowS - (raw % TWO_DAYS_S)
    }

    fun wrapEvent(
        rumorTemplate: NostrEventTemplate,
        senderSecretKey: ByteArray,
        recipientPubkey: String,
        nowS: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        val senderPubkey = Nip01.derivePublicKey(senderSecretKey)
        val rumorId = Nip01.getEventHash(
            pubkey = senderPubkey,
            createdAt = rumorTemplate.createdAt,
            kind = rumorTemplate.kind,
            tags = rumorTemplate.tags,
            content = rumorTemplate.content,
        )
        val rumor = Nip59Rumor(
            id = rumorId,
            pubkey = senderPubkey,
            createdAt = rumorTemplate.createdAt,
            kind = rumorTemplate.kind,
            tags = rumorTemplate.tags.map { it.toList() },
            content = rumorTemplate.content,
        )
        val rumorJson = Nip01.json.encodeToString(rumor)
        val senderToRecipientKey = Nip44.getConversationKey(senderSecretKey, recipientPubkey)
        val seal = try {
            val sealContent = Nip44.encrypt(rumorJson, senderToRecipientKey)
            Nip01.finalizeEvent(
                NostrEventTemplate(
                    kind = ProtocolKinds.SEAL_EVENT_KIND,
                    createdAt = randomPastTimestamp(nowS),
                    tags = emptyList(),
                    content = sealContent,
                ),
                senderSecretKey,
            )
        } finally {
            senderToRecipientKey.fill(0)
        }

        val ephemeral = Nip01.generateIdentity()
        val ephToRecipientKey = Nip44.getConversationKey(ephemeral.secretKey, recipientPubkey)
        return try {
            val wrapContent = Nip44.encrypt(Nip01.json.encodeToString(seal), ephToRecipientKey)
            Nip01.finalizeEvent(
                NostrEventTemplate(
                    kind = ProtocolKinds.GIFT_WRAP_EVENT_KIND,
                    createdAt = randomPastTimestamp(nowS),
                    tags = listOf(listOf("p", recipientPubkey.lowercase())),
                    content = wrapContent,
                ),
                ephemeral.secretKey,
            )
        } finally {
            ephemeral.secretKey.fill(0)
            ephToRecipientKey.fill(0)
        }
    }

    fun unwrapEvent(wrapEvent: NostrEvent, recipientSecretKey: ByteArray): Nip59Rumor {
        require(wrapEvent.kind == ProtocolKinds.GIFT_WRAP_EVENT_KIND) { "Expected kind 1059 gift wrap" }
        require(Nip01.verifyEvent(wrapEvent)) { "Invalid gift wrap signature" }

        val wrapConvKey = Nip44.getConversationKey(recipientSecretKey, wrapEvent.pubkey)
        val seal = try {
            val sealJson = Nip44.decrypt(wrapEvent.content, wrapConvKey)
            Nip01.json.decodeFromString(NostrEvent.serializer(), sealJson)
        } finally {
            wrapConvKey.fill(0)
        }
        require(seal.kind == ProtocolKinds.SEAL_EVENT_KIND) { "Expected kind 13 seal" }
        require(Nip01.verifyEvent(seal)) { "Invalid seal signature" }

        val sealConvKey = Nip44.getConversationKey(recipientSecretKey, seal.pubkey)
        val rumor = try {
            val rumorJson = Nip44.decrypt(seal.content, sealConvKey)
            Nip01.json.decodeFromString(Nip59Rumor.serializer(), rumorJson)
        } finally {
            sealConvKey.fill(0)
        }
        require(rumor.pubkey == seal.pubkey) { "Rumor pubkey does not match seal pubkey" }
        return rumor
    }
}
