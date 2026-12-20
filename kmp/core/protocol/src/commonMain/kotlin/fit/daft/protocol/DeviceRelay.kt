package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Paired-device NIP-42 sign-in (`kind 22242`), NIP-78 write events (`kind 30078`),
 * and Blossom upload auth (`kind 24242`).
 * Ported from `src/daft-protocol/device-relay.ts`.
 */
enum class WriteCode(val wire: String) {
    RESTRICTED("restricted"),
    CONFLICT("conflict"),
    DELETED("deleted"),
    INVALID("invalid"),
    REVOKED("revoked"),
    ERROR("error"),
    ;

    companion object {
        fun fromWire(code: String): WriteCode? = entries.firstOrNull { it.wire == code }
    }
}

@Serializable
data class WelcomeGrant(
    val id: String,
    val device: String,
    val name: String,
    val rider: String,
    val scopes: List<String>,
)

@Serializable
data class Welcome(
    val type: String = "welcome",
    val grant: WelcomeGrant,
    val hosts: List<String>,
    val port: Int,
    val features: List<String> = emptyList(),
)

data class DeviceWrite(
    val eventId: String,
    val device: String,
    val grant: String,
    val collection: String,
    val id: String,
    val op: String, // "put" | "delete"
    val base: String,
    val sha256: String?,
    val data: JsonObject?,
)

@Serializable
data class BlobPut(
    val type: String = "blob-put",
    val ride: String,
    val sha256: String,
    val size: Long,
    val auth: NostrEvent,
)

data class ParsedBlobPut(
    val ride: String,
    val sha256: String,
    val size: Long,
    val device: String,
    val grant: String,
)

data class ParsedOk(
    val eventId: String,
    val ok: Boolean,
    val code: WriteCode?,
)

data class SignInResult(
    val grant: DeviceGrant,
    val channel: SecureChannel,
)

data class ComputerWelcomeResult(
    val welcome: Welcome,
    val channel: SecureChannel,
)

class PhoneSignIn internal constructor(
    private val fingerprint: ByteArray,
    private val challenge: ByteArray,
    private val secret: ByteArray,
    private val phoneKey: ByteArray,
) {
    val challengeHex: String = ByteEncoding.bytesToHex(challenge)
    val phoneKeyHex: String = ByteEncoding.bytesToHex(phoneKey)
    val message: List<String> = listOf("AUTH", challengeHex, phoneKeyHex)
    private var used: Boolean = false

    fun accept(
        authEvent: JsonElement,
        findGrant: (String) -> DeviceGrant?,
        rider: String?,
    ): SignInResult {
        if (used) throw PairingException(PairingErrorCode.USED, "This sign-in was already tried")
        used = true
        try {
            val event = DeviceRelay.checkedEvent(authEvent, DeviceRelay.SIGN_IN_KIND)
            val tags = if (event != null && event.content.isEmpty()) {
                DeviceRelay.tagsOf(event, listOf("challenge", "relay", "grant", "phone", "key"))
            } else {
                null
            }
            if (event == null || tags == null ||
                tags["challenge"] != challengeHex ||
                tags["phone"] != phoneKeyHex ||
                tags["relay"] != DeviceRelay.relayName(fingerprint) ||
                !ProtocolValidation.isHex32(tags["grant"]) ||
                !ProtocolValidation.isPubkeyHex(tags["key"])
            ) {
                throw PairingException(PairingErrorCode.PROOF_REJECTED, "Sign-in rejected")
            }
            val grant = findGrant(tags["grant"]!!)
            if (grant == null || grant.device != event.pubkey) {
                throw PairingException(PairingErrorCode.NOT_ALLOWED, "Unknown computer")
            }
            if (grant.revokedAt != null) {
                throw PairingException(PairingErrorCode.REVOKED, "This computer's access was taken away")
            }
            if (grant.rider != rider) {
                throw PairingException(PairingErrorCode.OTHER_RIDER, "Another rider is using this phone")
            }
            val computerKey = ByteEncoding.hexToBytes(tags["key"]!!)
            val shared = try {
                CryptoPrimitives.x25519SharedSecret(secret, computerKey)
            } catch (_: Throwable) {
                throw PairingException(PairingErrorCode.PROOF_REJECTED, "Sign-in rejected")
            }
            val transcript = DeviceRelay.signInTranscript(fingerprint, challenge, phoneKey, computerKey, event.pubkey, grant.id)
            val keys = PairingV2.derivePairingKeys(shared, challenge, transcript)
            shared.fill(0)
            val channel = SecureChannel(keys.phoneToComputer, keys.computerToPhone, transcript)
            keys.phoneToComputer.fill(0)
            keys.computerToPhone.fill(0)
            keys.confirm.fill(0)
            return SignInResult(grant, channel)
        } finally {
            secret.fill(0)
        }
    }
}

class ComputerSignIn internal constructor(
    val replyEvent: NostrEvent,
    private val grantId: String,
    private val rider: String,
    private val channel: SecureChannel,
) {
    fun open(frame: SealedFrame): ComputerWelcomeResult {
        val raw = channel.openElement(frame)
        val obj = raw as? JsonObject ?: run {
            channel.close()
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected answer to the sign-in")
        }
        val g = obj["grant"] as? JsonObject
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
        val gId = (g?.get("id") as? JsonPrimitive)?.contentOrNull
        val gDev = (g?.get("device") as? JsonPrimitive)?.contentOrNull
        val gRider = (g?.get("rider") as? JsonPrimitive)?.contentOrNull
        val hosts = obj["hosts"] as? JsonArray
        val port = (obj["port"] as? JsonPrimitive)?.intOrNull
        if (type != "welcome" || g == null || gId != grantId || gDev != replyEvent.pubkey || gRider != rider || hosts == null || port == null) {
            channel.close()
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected answer to the sign-in")
        }
        DeviceSync.assertNoSecrets(obj)
        val name = (g["name"] as? JsonPrimitive)?.contentOrNull ?: ""
        val scopes = PairingV2.normalizeScopes((g["scopes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        val features = PairingV2.featuresOf((obj["features"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        return ComputerWelcomeResult(
            welcome = Welcome(
                grant = WelcomeGrant(gId, gDev, name, gRider, scopes),
                hosts = hosts.mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                port = port,
                features = features,
            ),
            channel = channel,
        )
    }

    fun cancel() = channel.close()
}

object DeviceRelay {
    const val SIGN_IN_KIND = 22242
    const val WRITE_KIND = 30078
    const val UPLOAD_KIND = 24242
    const val WRITE_MAX_CONTENT = 512 * 1024

    val WRITE_COLLECTIONS: List<String> = listOf(
        "plan", "workouts", "rides", "ratings", "wellness", "shoes", "bikes", "share-requests", "sign-requests",
    )

    private val D_TAG_RE = Regex("""^daftfit:([a-z-]+):([\s\S]+)$""")
    private val CLOSED_CODES = mapOf(
        "revoked" to PairingErrorCode.REVOKED,
        "other-rider" to PairingErrorCode.OTHER_RIDER,
        "busy" to PairingErrorCode.BUSY,
        "restricted" to PairingErrorCode.NOT_ALLOWED,
    )

    internal fun relayName(fingerprint: ByteArray): String = "daftfit:${ByteEncoding.toBase64Url(fingerprint)}"

    internal fun checkedEvent(value: JsonElement, kind: Int): NostrEvent? {
        val obj = value as? JsonObject ?: return null
        val ev = try {
            ProtocolValidation.assertValidNostrEventShape(obj)
        } catch (_: Throwable) {
            return null
        }
        if (ev.kind != kind) return null
        if (ev.tags.size > 12 || ev.tags.any { it.size !in 1..2 }) return null
        return Nip01.verifySignedEvent(ev)
    }

    internal fun tagsOf(event: NostrEvent, required: List<String>, optional: List<String> = emptyList()): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (tag in event.tags) {
            val name = tag.firstOrNull() ?: return null
            if (name in out || (name !in required && name !in optional)) return null
            out[name] = tag.getOrElse(1) { "" }
        }
        return if (required.all { it in out }) out else null
    }

    internal fun signInTranscript(
        fingerprint: ByteArray,
        challenge: ByteArray,
        phoneKey: ByteArray,
        computerKey: ByteArray,
        device: String,
        grant: String,
    ): ByteArray = CryptoPrimitives.sha256(
        ByteEncoding.concatBytes(
            PairingV2.lengthPrefixedField("daftfit-sign-in-v1".encodeToByteArray()),
            PairingV2.lengthPrefixedField(fingerprint),
            PairingV2.lengthPrefixedField(challenge),
            PairingV2.lengthPrefixedField(phoneKey),
            PairingV2.lengthPrefixedField(computerKey),
            PairingV2.lengthPrefixedField(ByteEncoding.hexToBytes(device)),
            PairingV2.lengthPrefixedField(ByteEncoding.hexToBytes(grant)),
        ),
    )

    fun createPhoneSignIn(fingerprint: ByteArray): PhoneSignIn {
        val challenge = CryptoPrimitives.randomBytes(32)
        val secret = CryptoPrimitives.x25519GeneratePrivateKey()
        val phoneKey = CryptoPrimitives.x25519PublicKey(secret)
        return PhoneSignIn(fingerprint.copyOf(), challenge, secret, phoneKey)
    }

    fun welcomeMessage(
        grant: DeviceGrant,
        hosts: List<String>,
        port: Int,
        features: List<String> = PairingV2.PHONE_FEATURES,
    ): Welcome {
        val w = Welcome(
            grant = WelcomeGrant(
                id = grant.id,
                device = grant.device,
                name = grant.name,
                rider = grant.rider,
                scopes = PairingV2.normalizeScopes(grant.scopes),
            ),
            hosts = hosts.toList(),
            port = port,
            features = features.toList(),
        )
        DeviceSync.assertNoSecrets(Nip01.json.parseToJsonElement(Nip01.json.encodeToString(w)))
        return w
    }

    fun createComputerSignIn(
        challengeHex: String,
        phoneKeyHex: String,
        fingerprint: ByteArray,
        grantId: String,
        rider: String,
        deviceSecretKey: ByteArray,
        nowS: Long = CryptoPrimitives.currentEpochSeconds(),
    ): ComputerSignIn {
        if (!ProtocolValidation.isSha256Hex(challengeHex) || !ProtocolValidation.isPubkeyHex(phoneKeyHex)) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Not a sign-in challenge")
        }
        val challenge = ByteEncoding.hexToBytes(challengeHex)
        val phoneKey = ByteEncoding.hexToBytes(phoneKeyHex)
        val secret = CryptoPrimitives.x25519GeneratePrivateKey()
        val computerKey = CryptoPrimitives.x25519PublicKey(secret)
        val event = Nip01.finalizeEvent(
            NostrEventTemplate(
                kind = SIGN_IN_KIND,
                createdAt = nowS,
                tags = listOf(
                    listOf("challenge", challengeHex),
                    listOf("relay", relayName(fingerprint)),
                    listOf("grant", grantId),
                    listOf("phone", phoneKeyHex),
                    listOf("key", ByteEncoding.bytesToHex(computerKey)),
                ),
                content = "",
            ),
            deviceSecretKey,
        )
        val transcript = signInTranscript(fingerprint, challenge, phoneKey, computerKey, event.pubkey, grantId)
        val shared = CryptoPrimitives.x25519SharedSecret(secret, phoneKey)
        val keys = PairingV2.derivePairingKeys(shared, challenge, transcript)
        shared.fill(0)
        secret.fill(0)
        val channel = SecureChannel(keys.computerToPhone, keys.phoneToComputer, transcript)
        keys.computerToPhone.fill(0)
        keys.phoneToComputer.fill(0)
        keys.confirm.fill(0)
        return ComputerSignIn(event, grantId, rider, channel)
    }

    fun closedMessage(err: Throwable?): List<String> {
        val code = (err as? PairingException)?.code
        val msg = when (code) {
            PairingErrorCode.REVOKED -> "revoked: this computer's access was taken away"
            PairingErrorCode.OTHER_RIDER -> "other-rider: another rider is using this phone"
            PairingErrorCode.BUSY -> "busy: the phone is talking to another computer"
            else -> "restricted: unknown computer"
        }
        return listOf("CLOSED", msg)
    }

    fun closedError(msg: JsonElement): PairingException? {
        val arr = msg as? JsonArray ?: return null
        if (arr.size < 2 || (arr[0] as? JsonPrimitive)?.contentOrNull != "CLOSED") return null
        val prefix = ((arr[1] as? JsonPrimitive)?.contentOrNull ?: "").substringBefore(':')
        return PairingException(CLOSED_CODES[prefix] ?: PairingErrorCode.NOT_ALLOWED, "The phone refused this computer")
    }

    private fun validId(id: String): Boolean = id.isNotEmpty() && id.length <= DeviceSync.SYNC_MAX_ID_LENGTH && id.none { it.code < 0x20 }

    fun createWriteEvent(
        collection: String,
        id: String,
        op: String = "put",
        base: String = "none",
        sha256: String? = null,
        data: JsonObject? = null,
        grantId: String,
        deviceSecretKey: ByteArray,
        nowS: Long = CryptoPrimitives.currentEpochSeconds(),
    ): NostrEvent {
        if (data != null) DeviceSync.assertNoSecrets(data)
        val tags = ArrayList<List<String>>()
        tags.add(listOf("d", "daftfit:$collection:$id"))
        tags.add(listOf("grant", grantId))
        tags.add(listOf("op", op))
        tags.add(listOf("base", base))
        if (sha256 != null) tags.add(listOf("x", sha256))
        tags.add(listOf("-"))
        return Nip01.finalizeEvent(
            NostrEventTemplate(
                kind = WRITE_KIND,
                createdAt = nowS,
                tags = tags,
                content = if (op == "put") (data ?: JsonObject(emptyMap())).toString() else "",
            ),
            deviceSecretKey,
        )
    }

    fun readWriteEvent(value: JsonElement): DeviceWrite? {
        val obj = value as? JsonObject ?: return null
        val content = (obj["content"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (content.length > WRITE_MAX_CONTENT) return null
        val event = checkedEvent(value, WRITE_KIND) ?: return null
        val tags = tagsOf(event, listOf("d", "grant", "op", "base", "-"), listOf("x")) ?: return null
        val m = D_TAG_RE.matchEntire(tags["d"]!!) ?: return null
        val collection = m.groupValues[1]
        val id = m.groupValues[2]
        val op = tags["op"]!!
        val base = tags["base"]!!
        val grant = tags["grant"]!!
        val file = tags["x"]
        if (collection !in WRITE_COLLECTIONS || !validId(id)) return null
        if ((op != "put" && op != "delete") || !ProtocolValidation.isHex32(grant)) return null
        if (base != "none" && !ProtocolValidation.isSha256Hex(base)) return null
        if (file != null && (collection != "rides" || !ProtocolValidation.isSha256Hex(file))) return null
        val data = if (op == "put") {
            try {
                Nip01.json.parseToJsonElement(event.content) as? JsonObject ?: return null
            } catch (_: Throwable) {
                return null
            }
        } else {
            if (event.content.isNotEmpty()) return null
            null
        }
        return DeviceWrite(event.id, event.pubkey, grant, collection, id, op, base, file, data)
    }

    fun okMessageJson(eventId: String, code: WriteCode? = null, reason: String = ""): String {
        val ok = code == null
        val msg = if (ok) "" else "${code.wire}: $reason"
        return """["OK",${Nip01.escapeJsonString(eventId)},$ok,${Nip01.escapeJsonString(msg)}]"""
    }

    fun readOk(msg: JsonElement): ParsedOk? {
        val arr = msg as? JsonArray ?: return null
        if (arr.size < 3 || (arr[0] as? JsonPrimitive)?.contentOrNull != "OK") return null
        val id = (arr[1] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        if (!ProtocolValidation.isSha256Hex(id)) return null
        val ok = (arr[2] as? JsonPrimitive)?.booleanOrNull ?: return null
        if (ok) return ParsedOk(id, true, null)
        val rawReason = (arr.getOrNull(3) as? JsonPrimitive)?.contentOrNull ?: ""
        val prefix = rawReason.substringBefore(':')
        return ParsedOk(id, false, WriteCode.fromWire(prefix) ?: WriteCode.ERROR)
    }

    fun createBlobPut(
        ride: String,
        sha256: String,
        size: Long,
        grantId: String,
        deviceSecretKey: ByteArray,
        nowS: Long = CryptoPrimitives.currentEpochSeconds(),
    ): BlobPut {
        val auth = Nip01.finalizeEvent(
            NostrEventTemplate(
                kind = UPLOAD_KIND,
                createdAt = nowS,
                tags = listOf(listOf("t", "upload"), listOf("x", sha256), listOf("grant", grantId)),
                content = "",
            ),
            deviceSecretKey,
        )
        return BlobPut(ride = ride, sha256 = sha256, size = size, auth = auth)
    }

    fun readBlobPut(value: JsonElement): ParsedBlobPut? {
        val obj = value as? JsonObject ?: return null
        if ((obj["type"] as? JsonPrimitive)?.contentOrNull != "blob-put") return null
        val ride = (obj["ride"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf(::validId) ?: return null
        val sha = (obj["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { ProtocolValidation.isSha256Hex(it) } ?: return null
        val size = (obj["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it > 0 } ?: return null
        val authEl = obj["auth"] ?: return null
        val event = checkedEvent(authEl, UPLOAD_KIND) ?: return null
        val tags = if (event.content.isEmpty()) tagsOf(event, listOf("t", "x", "grant")) else null
        if (tags == null || tags["t"] != "upload" || tags["x"] != sha) return null
        return ParsedBlobPut(ride, sha, size, event.pubkey, tags["grant"]!!)
    }
}
