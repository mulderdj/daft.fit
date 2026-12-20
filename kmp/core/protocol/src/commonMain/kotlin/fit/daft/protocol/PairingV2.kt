package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip01
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * `daftfit://pair` v2 handshake, X25519 + HKDF key derivation, 6-digit verification code,
 * framed AES-256-GCM `SecureChannel`, and device grant authorization.
 * Ported from `src/daft-protocol/pairing-v2.ts`.
 */
enum class PairingErrorCode(val wire: String) {
    NOT_A_PAIRING_LINK("not-a-pairing-link"),
    UNSUPPORTED_VERSION("unsupported-version"),
    BAD_LINK("bad-link"),
    EXPIRED("expired"),
    USED("used"),
    PROOF_REJECTED("proof-rejected"),
    BAD_MESSAGE("bad-message"),
    OUT_OF_ORDER("out-of-order"),
    TAMPERED("tampered"),
    CLOSED("closed"),
    NOT_ALLOWED("not-allowed"),
    UNREACHABLE("unreachable"),
    PIN_MISMATCH("pin-mismatch"),
    UNAVAILABLE("unavailable"),
    REVOKED("revoked"),
    OTHER_RIDER("other-rider"),
    BUSY("busy"),
    ;

    companion object {
        fun fromWire(code: String): PairingErrorCode? = entries.firstOrNull { it.wire == code }
    }
}

class PairingException(
    val code: PairingErrorCode,
    message: String,
) : IllegalArgumentException(message)

@Serializable
data class PairingHello(
    val type: String = "hello",
    val epk: String,
    val device: String,
    val name: String,
    val mac: String,
    val sig: String,
)

@Serializable
data class DeviceGrant(
    val id: String,
    val device: String,
    val name: String,
    val scope: String = "read",
    val scopes: List<String> = listOf("read"),
    val rider: String,
    val issuedAt: Long,
    val revokedAt: Long? = null,
)

@Serializable
data class SealedFrame(
    val seq: Long,
    val ct: String,
)

data class CertificatePin(
    val hosts: List<String>,
    val port: Int,
    val fingerprint: ByteArray,
)

data class PairingLinkV2(
    val version: Int = PairingV2.PAIRING_V2,
    val hosts: List<String>,
    val port: Int,
    val fingerprint: ByteArray,
    val phoneEphemeralPubkey: ByteArray,
    val token: ByteArray,
    val expiresAt: Long,
    val mode: String = "view",
)

data class PairingKeys(
    val computerToPhone: ByteArray,
    val phoneToComputer: ByteArray,
    val confirm: ByteArray,
    val code: String,
)

data class HelloAcceptance(
    val code: String,
    val deviceName: String,
    val device: String,
)

data class ApprovalBundle(
    val grant: DeviceGrant,
    val channel: SecureChannel,
    val frame: SealedFrame,
)

data class AcceptedApproval(
    val grant: DeviceGrant,
    val channel: SecureChannel,
    val features: List<String>,
)

sealed interface AuthResult {
    data object Ok : AuthResult
    data class Denied(val code: PairingErrorCode, val reason: String) : AuthResult
}

/** AES-256-GCM directional channel with strict monotonic sequence numbers and transcript AAD. */
class SecureChannel(
    sendKey: ByteArray,
    receiveKey: ByteArray,
    transcript: ByteArray,
) {
    private val send = sendKey.copyOf()
    private val recv = receiveKey.copyOf()
    private val th = transcript.copyOf()
    private var sendSeq: Long = 0L
    private var recvSeq: Long = 0L
    var closed: Boolean = false
        private set

    private fun nonce(seq: Long): ByteArray {
        val n = ByteArray(12)
        for (i in 0 until 8) {
            n[4 + i] = ((seq ushr (8 * (7 - i))) and 0xFFL).toByte()
        }
        return n
    }

    fun close() {
        closed = true
        send.fill(0)
        recv.fill(0)
    }

    private fun ensureOpen() {
        if (closed) throw PairingException(PairingErrorCode.CLOSED, "The connection was closed")
    }

    fun sealJson(jsonText: String): SealedFrame {
        ensureOpen()
        val seq = sendSeq++
        val n = nonce(seq)
        val aad = ByteEncoding.concatBytes(th, n)
        val ct = CryptoPrimitives.aes256GcmEncrypt(jsonText.encodeToByteArray(), send, n, aad)
        return SealedFrame(seq = seq, ct = ByteEncoding.toBase64Url(ct))
    }

    inline fun <reified T> seal(value: T): SealedFrame =
        sealJson(Nip01.json.encodeToString(value))

    fun openJson(frame: SealedFrame): String {
        ensureOpen()
        if (frame.ct.length > PairingV2.PAIRING_V2_MAX_FRAME_BYTES) {
            close()
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Malformed frame")
        }
        if (frame.seq != recvSeq) {
            close()
            throw PairingException(PairingErrorCode.OUT_OF_ORDER, "A message was replayed, lost or reordered")
        }
        val plain = try {
            val n = nonce(recvSeq)
            val aad = ByteEncoding.concatBytes(th, n)
            CryptoPrimitives.aes256GcmDecrypt(ByteEncoding.fromBase64Url(frame.ct), recv, n, aad)
        } catch (_: Throwable) {
            close()
            throw PairingException(PairingErrorCode.TAMPERED, "A message failed its integrity check")
        }
        recvSeq++
        return plain.decodeToString()
    }

    fun openElement(frame: SealedFrame): JsonElement =
        Nip01.json.parseToJsonElement(openJson(frame))
}

@Serializable
private data class ApprovedMessage(
    val type: String = "approved",
    val grant: DeviceGrant,
    val features: List<String> = emptyList(),
)

class PhonePairing internal constructor(
    val link: PairingLinkV2,
    val uri: String,
    private val riderPubkey: String,
    private val ephemeralSecret: ByteArray,
) {
    var state: String = "open"
        private set
    private var bad: Int = 0
    private var pending: Pending? = null

    private data class Pending(
        val keys: PairingKeys,
        val transcript: ByteArray,
        val device: String,
        val deviceName: String,
    )

    private fun wipe() {
        ephemeralSecret.fill(0)
        link.token.fill(0)
        pending?.let {
            it.keys.computerToPhone.fill(0)
            it.keys.phoneToComputer.fill(0)
            it.keys.confirm.fill(0)
        }
    }

    private fun closeAll() {
        state = "closed"
        wipe()
    }

    fun receiveHello(hello: PairingHello, now: Long = CryptoPrimitives.currentEpochSeconds()): HelloAcceptance {
        if (state != "open") throw PairingException(PairingErrorCode.USED, "This pairing code was already used")
        if (now >= link.expiresAt) {
            closeAll()
            throw PairingException(PairingErrorCode.EXPIRED, "This pairing code has expired")
        }
        fun reject(code: PairingErrorCode, msg: String): Nothing {
            if (++bad >= PairingV2.PAIRING_V2_MAX_BAD_ATTEMPTS) closeAll()
            throw PairingException(code, msg)
        }
        val epk: ByteArray
        val devicePub: ByteArray
        val mac: ByteArray
        val sig: ByteArray
        try {
            if (hello.type != "hello") reject(PairingErrorCode.BAD_MESSAGE, "Not a hello")
            epk = PairingV2.hexField(hello.epk, 32)
            devicePub = PairingV2.hexField(hello.device, 32)
            mac = PairingV2.hexField(hello.mac, 32)
            sig = PairingV2.hexField(hello.sig, 64)
        } catch (e: PairingException) {
            reject(PairingErrorCode.BAD_MESSAGE, e.message ?: "Malformed hello")
        }
        val deviceName = PairingV2.cleanName(hello.name)
        if (deviceName != hello.name) reject(PairingErrorCode.BAD_MESSAGE, "Device name not in canonical form")
        val shared = try {
            CryptoPrimitives.x25519SharedSecret(ephemeralSecret, epk)
        } catch (_: Throwable) {
            reject(PairingErrorCode.PROOF_REJECTED, "Pairing proof rejected")
        }
        val transcript = PairingV2.pairingTranscriptHash(link, epk, devicePub, deviceName)
        val keys = PairingV2.derivePairingKeys(shared, link.token, transcript)
        shared.fill(0)
        var ok = ByteEncoding.constantTimeEquals(PairingV2.helloMac(keys.confirm, transcript), mac)
        ok = runCatching { CryptoPrimitives.secp256k1VerifySchnorr(sig, transcript, devicePub) }.getOrDefault(false) && ok
        if (!ok) {
            keys.computerToPhone.fill(0)
            keys.phoneToComputer.fill(0)
            keys.confirm.fill(0)
            reject(PairingErrorCode.PROOF_REJECTED, "Pairing proof rejected")
        }
        state = "awaiting-approval"
        pending = Pending(keys, transcript, ByteEncoding.bytesToHex(devicePub), deviceName)
        return HelloAcceptance(code = keys.code, deviceName = deviceName, device = pending!!.device)
    }

    fun approve(
        now: Long = CryptoPrimitives.currentEpochSeconds(),
        features: List<String> = PairingV2.PHONE_FEATURES,
    ): ApprovalBundle {
        val p = pending
        if (state != "awaiting-approval" || p == null) {
            throw PairingException(PairingErrorCode.USED, "Nothing waiting for approval")
        }
        val grant = DeviceGrant(
            id = ByteEncoding.bytesToHex(CryptoPrimitives.randomBytes(16)),
            device = p.device,
            name = p.deviceName,
            scope = "read",
            scopes = listOf("read"),
            rider = riderPubkey,
            issuedAt = now,
        )
        val channel = SecureChannel(p.keys.phoneToComputer, p.keys.computerToPhone, p.transcript)
        val frame = channel.seal(ApprovedMessage(grant = grant, features = features))
        state = "enrolled"
        wipe()
        pending = null
        return ApprovalBundle(grant, channel, frame)
    }

    fun deny() {
        closeAll()
        pending = null
    }
}

class ComputerPairing internal constructor(
    val link: PairingLinkV2,
    val pin: CertificatePin,
    val code: String,
    val hello: PairingHello,
    private val keys: PairingKeys,
    private val transcript: ByteArray,
) {
    private var used: Boolean = false

    private fun wipe() {
        keys.computerToPhone.fill(0)
        keys.phoneToComputer.fill(0)
        keys.confirm.fill(0)
        link.token.fill(0)
    }

    fun acceptApproval(frame: SealedFrame): AcceptedApproval {
        if (used) throw PairingException(PairingErrorCode.USED, "Already paired with this code")
        used = true
        val channel = SecureChannel(keys.computerToPhone, keys.phoneToComputer, transcript)
        wipe()
        val raw = channel.openJson(frame)
        val msg = try {
            Nip01.json.decodeFromString(ApprovedMessage.serializer(), raw)
        } catch (_: Throwable) {
            channel.close()
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected approval")
        }
        val g = msg.grant
        if (msg.type != "approved" || g.device != hello.device || g.scope != "read" || !ProtocolValidation.isPubkeyHex(g.rider)) {
            channel.close()
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Unexpected approval")
        }
        return AcceptedApproval(grant = g, channel = channel, features = PairingV2.featuresOf(msg.features))
    }

    fun cancel() {
        used = true
        wipe()
    }
}

object PairingV2 {
    const val PAIRING_SCHEME = "daftfit://pair"
    const val PAIRING_V2 = 2
    const val PAIRING_V2_TTL_SECONDS = 180L
    const val PAIRING_V2_MAX_TTL_SECONDS = 600L
    const val PAIRING_V2_MAX_BAD_ATTEMPTS = 5
    const val PAIRING_V2_MAX_FRAME_BYTES = 4 * 1024 * 1024
    private const val DEVICE_NAME_MAX = 60

    private val LINK_PARAMS = listOf("v", "h", "p", "fp", "pk", "t", "exp", "m")
    private val IPV4_RE = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val PORT_RE = Regex("""^[1-9]\d{3,4}$""")
    private val EXP_RE = Regex("""^\d{10}$""")
    private val LOWER_HEX_RE = Regex("""^[0-9a-f]+$""")
    private val CTRL_RE = Regex("""[\u0000-\u001f\u007f]""")

    val PHONE_FEATURES: List<String> = listOf("shoes", "share", "sign", "bikes", "notes", "challenges", "studio-sign")
    val GRANT_SCOPES: List<String> = listOf("read", "write:rides", "write:plan", "write:wellness", "share")

    private val READ_VERBS = setOf("REQ", "CLOSE", "COUNT", "BLOB_GET")
    private val WRITE_SCOPES = mapOf(
        "rides" to "write:rides",
        "ratings" to "write:rides",
        "plan" to "write:plan",
        "workouts" to "write:plan",
        "wellness" to "write:wellness",
        "shoes" to "write:rides",
        "bikes" to "write:rides",
        "share-requests" to "share",
        "sign-requests" to "share",
    )
    private val DELETABLE = setOf("plan", "workouts")

    private val KEY_LABEL = "daftfit pair v2 keys".encodeToByteArray()
    private val HELLO_LABEL = "daftfit pair v2 hello".encodeToByteArray()

    fun featuresOf(values: List<String>?): List<String> =
        (values ?: emptyList()).filter { it in PHONE_FEATURES }.distinct()

    fun normalizeScopes(values: List<String>?): List<String> {
        val asked = (values ?: emptyList()).toSet()
        return GRANT_SCOPES.filter { it == "read" || it in asked }
    }

    internal fun hexField(value: String, bytes: Int): ByteArray {
        if (value.length != bytes * 2 || !LOWER_HEX_RE.matches(value)) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Expected $bytes bytes of lowercase hex")
        }
        return ByteEncoding.hexToBytes(value)
    }

    internal fun cleanName(name: String?): String =
        (name ?: "").replace(CTRL_RE, "").trim().take(DEVICE_NAME_MAX).ifEmpty { "Computer" }

    fun isTailnet(ip: String): Boolean {
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        return a == 100 && b in 64..127
    }

    fun isPrivateIPv4(ip: String): Boolean {
        val m = IPV4_RE.matchEntire(ip) ?: return false
        val octets = (1..4).map { i ->
            val raw = m.groupValues[i]
            val n = raw.toIntOrNull() ?: return false
            if (n > 255 || n.toString() != raw) return false
            n
        }
        val o0 = octets[0]
        val o1 = octets[1]
        return o0 == 10 || (o0 == 172 && o1 in 16..31) || (o0 == 192 && o1 == 168) || isTailnet(ip)
    }

    fun pairingLinkVersion(input: String?): Int? {
        val raw = (input ?: "").trim()
        if (!raw.startsWith("$PAIRING_SCHEME?")) return null
        val v = ByteEncoding.parseQueryParams(raw.removePrefix("$PAIRING_SCHEME?"))
            .filter { it.first == "v" }
            .map { it.second }
        return if (v.size == 1 && (v[0] == "1" || v[0] == "2")) v[0].toInt() else null
    }

    fun encodePairingLinkV2(link: PairingLinkV2): String =
        "$PAIRING_SCHEME?" + ByteEncoding.encodeQueryParams(
            listOf(
                "v" to PAIRING_V2.toString(),
                "h" to link.hosts.joinToString(","),
                "p" to link.port.toString(),
                "fp" to ByteEncoding.toBase64Url(link.fingerprint),
                "pk" to ByteEncoding.toBase64Url(link.phoneEphemeralPubkey),
                "t" to ByteEncoding.toBase64Url(link.token),
                "exp" to link.expiresAt.toString(),
                "m" to link.mode,
            ),
        )

    fun parsePairingLinkV2(input: String?, now: Long = CryptoPrimitives.currentEpochSeconds()): PairingLinkV2 {
        val raw = (input ?: "").trim()
        if (!raw.startsWith("$PAIRING_SCHEME?")) {
            throw PairingException(PairingErrorCode.NOT_A_PAIRING_LINK, "Not a daft.fit pairing link")
        }
        val query = raw.removePrefix("$PAIRING_SCHEME?")
        if (query.contains('#')) throw PairingException(PairingErrorCode.BAD_LINK, "Unexpected fragment")
        val pairs = ByteEncoding.parseQueryParams(query)
        val versions = pairs.filter { it.first == "v" }.map { it.second }
        if (versions.size == 1 && versions[0] != PAIRING_V2.toString()) {
            throw PairingException(PairingErrorCode.UNSUPPORTED_VERSION, "Unsupported pairing version")
        }
        val map = LinkedHashMap<String, String>()
        for ((k, v) in pairs) {
            if (k !in LINK_PARAMS) throw PairingException(PairingErrorCode.BAD_LINK, "Unexpected parameter: $k")
            if (k in map) throw PairingException(PairingErrorCode.BAD_LINK, "Duplicate parameter: $k")
            map[k] = v
        }
        if (map["v"] != PAIRING_V2.toString()) {
            throw PairingException(
                if ("v" in map) PairingErrorCode.UNSUPPORTED_VERSION else PairingErrorCode.BAD_LINK,
                "Unsupported pairing version",
            )
        }
        for (k in LINK_PARAMS) {
            if (k !in map) throw PairingException(PairingErrorCode.BAD_LINK, "Missing parameter: $k")
        }
        val hosts = map["h"]!!.split(',')
        if (hosts.size !in 1..2 || hosts.toSet().size != hosts.size || !hosts.all(::isPrivateIPv4)) {
            throw PairingException(PairingErrorCode.BAD_LINK, "The phone's address must be one or two private IPv4 addresses")
        }
        val portText = map["p"]!!
        val port = portText.toIntOrNull() ?: -1
        if (!PORT_RE.matches(portText) || port !in 1024..65535) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Bad port")
        }
        val expText = map["exp"]!!
        if (!EXP_RE.matches(expText)) throw PairingException(PairingErrorCode.BAD_LINK, "Bad expiry")
        val expiresAt = expText.toLong()
        if (expiresAt <= now) throw PairingException(PairingErrorCode.EXPIRED, "This pairing code has expired")
        if (expiresAt > now + PAIRING_V2_MAX_TTL_SECONDS) throw PairingException(PairingErrorCode.BAD_LINK, "Expiry too far ahead")
        if (map["m"] != "view") throw PairingException(PairingErrorCode.BAD_LINK, "Unsupported access mode")

        fun decodeParam(name: String, expectedLen: Int): ByteArray = try {
            ByteEncoding.fromBase64Url(map[name]!!, expectedLen)
        } catch (e: IllegalArgumentException) {
            throw PairingException(PairingErrorCode.BAD_LINK, e.message ?: "Bad $name")
        }

        return PairingLinkV2(
            version = PAIRING_V2,
            hosts = hosts,
            port = port,
            fingerprint = decodeParam("fp", 32),
            phoneEphemeralPubkey = decodeParam("pk", 32),
            token = decodeParam("t", 16),
            expiresAt = expiresAt,
            mode = "view",
        )
    }

    internal fun lengthPrefixedField(b: ByteArray): ByteArray {
        val len = ByteArray(2)
        len[0] = ((b.size ushr 8) and 0xFF).toByte()
        len[1] = (b.size and 0xFF).toByte()
        return ByteEncoding.concatBytes(len, b)
    }

    private fun lengthPrefixedText(s: String): ByteArray = lengthPrefixedField(s.encodeToByteArray())

    fun pairingTranscriptHash(
        link: PairingLinkV2,
        computerEphemeralPubkey: ByteArray,
        devicePubkey: ByteArray,
        deviceName: String,
    ): ByteArray = CryptoPrimitives.sha256(
        ByteEncoding.concatBytes(
            lengthPrefixedText("daftfit-pair-v2"),
            lengthPrefixedText(link.version.toString()),
            lengthPrefixedField(link.fingerprint),
            lengthPrefixedField(link.phoneEphemeralPubkey),
            lengthPrefixedField(computerEphemeralPubkey),
            lengthPrefixedField(CryptoPrimitives.sha256(link.token)),
            lengthPrefixedField(devicePubkey),
            lengthPrefixedText(deviceName),
            lengthPrefixedText(link.mode),
            lengthPrefixedText(link.expiresAt.toString()),
            lengthPrefixedText(link.hosts.joinToString(",")),
            lengthPrefixedText(link.port.toString()),
        ),
    )

    fun derivePairingKeys(sharedSecret: ByteArray, token: ByteArray, transcript: ByteArray): PairingKeys {
        val okm = CryptoPrimitives.hkdfSha256(
            ikm = sharedSecret,
            salt = token,
            info = ByteEncoding.concatBytes(KEY_LABEL, transcript),
            length = 100,
        )
        return try {
            val codeNum = ByteEncoding.readUInt32BE(okm, 96) % 1_000_000L
            PairingKeys(
                computerToPhone = okm.copyOfRange(0, 32),
                phoneToComputer = okm.copyOfRange(32, 64),
                confirm = okm.copyOfRange(64, 96),
                code = codeNum.toString().padStart(6, '0'),
            )
        } finally {
            okm.fill(0)
        }
    }

    internal fun helloMac(confirm: ByteArray, transcript: ByteArray): ByteArray =
        CryptoPrimitives.hmacSha256(confirm, ByteEncoding.concatBytes(HELLO_LABEL, transcript))

    fun createPhonePairing(
        certificateFingerprint: ByteArray,
        hosts: List<String>,
        port: Int,
        riderPubkey: String,
        now: Long = CryptoPrimitives.currentEpochSeconds(),
        ttlSeconds: Long = PAIRING_V2_TTL_SECONDS,
        ephemeralSecretOverride: ByteArray? = null,
        tokenOverride: ByteArray? = null,
    ): PhonePairing {
        if (certificateFingerprint.size != 32) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Certificate fingerprint must be 32 bytes")
        }
        if (!ProtocolValidation.isPubkeyHex(riderPubkey)) {
            throw PairingException(PairingErrorCode.BAD_MESSAGE, "Rider pubkey must be 64 lowercase hex")
        }
        if (ttlSeconds !in 1..PAIRING_V2_MAX_TTL_SECONDS) {
            throw PairingException(PairingErrorCode.BAD_LINK, "Bad lifetime")
        }
        val ephSecret = ephemeralSecretOverride?.copyOf() ?: CryptoPrimitives.x25519GeneratePrivateKey()
        val link = PairingLinkV2(
            version = PAIRING_V2,
            hosts = hosts.toList(),
            port = port,
            fingerprint = certificateFingerprint.copyOf(),
            phoneEphemeralPubkey = CryptoPrimitives.x25519PublicKey(ephSecret),
            token = tokenOverride?.copyOf() ?: CryptoPrimitives.randomBytes(16),
            expiresAt = now + ttlSeconds,
            mode = "view",
        )
        val uri = encodePairingLinkV2(link)
        parsePairingLinkV2(uri, now)
        return PhonePairing(link = link, uri = uri, riderPubkey = riderPubkey, ephemeralSecret = ephSecret)
    }

    fun createComputerPairing(
        uri: String,
        deviceSecretKey: ByteArray,
        deviceName: String,
        now: Long = CryptoPrimitives.currentEpochSeconds(),
        ephemeralSecretOverride: ByteArray? = null,
    ): ComputerPairing {
        val link = parsePairingLinkV2(uri, now)
        val name = cleanName(deviceName)
        val ephSecret = ephemeralSecretOverride?.copyOf() ?: CryptoPrimitives.x25519GeneratePrivateKey()
        val epk = CryptoPrimitives.x25519PublicKey(ephSecret)
        val devicePub = CryptoPrimitives.secp256k1PubkeyXOnly(deviceSecretKey)
        val transcript = pairingTranscriptHash(link, epk, devicePub, name)
        val shared = CryptoPrimitives.x25519SharedSecret(ephSecret, link.phoneEphemeralPubkey)
        val keys = derivePairingKeys(shared, link.token, transcript)
        shared.fill(0)
        ephSecret.fill(0)

        val hello = PairingHello(
            type = "hello",
            epk = ByteEncoding.bytesToHex(epk),
            device = ByteEncoding.bytesToHex(devicePub),
            name = name,
            mac = ByteEncoding.bytesToHex(helloMac(keys.confirm, transcript)),
            sig = ByteEncoding.bytesToHex(CryptoPrimitives.secp256k1SignSchnorr(transcript, deviceSecretKey)),
        )
        keys.confirm.fill(0)
        return ComputerPairing(
            link = link,
            pin = CertificatePin(link.hosts.toList(), link.port, link.fingerprint.copyOf()),
            code = keys.code,
            hello = hello,
            keys = keys,
            transcript = transcript,
        )
    }

    fun authorizeDevice(
        grants: Map<String, DeviceGrant>,
        devicePubkeyHex: String,
        verb: String,
        collection: String? = null,
        op: String = "put",
    ): AuthResult {
        val g = grants[devicePubkeyHex]
            ?: return AuthResult.Denied(PairingErrorCode.NOT_ALLOWED, "auth-required: unknown device")
        if (g.revokedAt != null) {
            return AuthResult.Denied(PairingErrorCode.REVOKED, "revoked: this computer's access was taken away")
        }
        val scopes = normalizeScopes(g.scopes)
        fun restricted(why: String) = AuthResult.Denied(PairingErrorCode.NOT_ALLOWED, "restricted: $why")
        if (verb == "AUTH") return AuthResult.Ok
        if (verb in READ_VERBS) {
            return if (collection != "wellness" || "write:wellness" in scopes) AuthResult.Ok
            else restricted("no access to health data")
        }
        if (verb == "EVENT" || verb == "BLOB_PUT") {
            val needs = WRITE_SCOPES[if (verb == "BLOB_PUT") "rides" else collection]
            return if (needs != null && needs in scopes && (op == "put" || (verb == "EVENT" && collection in DELETABLE))) {
                AuthResult.Ok
            } else {
                restricted(if (needs != null && needs in scopes) "a computer can't delete this" else "not allowed on the phone")
            }
        }
        return restricted("not possible from a computer")
    }
}
