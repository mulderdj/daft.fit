package fit.daft.storage.backup

import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.crypto.Nip49
import fit.daft.protocol.crypto.Nip49ErrorCode
import fit.daft.protocol.crypto.Nip49Exception
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class BackupError(val code: String, message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

data class BackupHeader(
    val pubkey: String,
    val riderName: String,
    val createdAt: String,
    val app: String,
    val ncryptsec: String,
    val compressed: String = "gzip",
    val salt: String = "",
    val iv: String = "",
)

data class WrittenBackup(
    val bytes: ByteArray,
    val header: BackupHeader,
) {
    override fun equals(other: Any?): Boolean =
        other is WrittenBackup && bytes.contentEquals(other.bytes) && header == other.header

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + header.hashCode()
}

data class OpenedBackup(
    val secretKey: ByteArray,
    val pubkey: String,
    val ncryptsec: String,
    val header: BackupHeader,
    val payload: JsonObject,
) {
    override fun equals(other: Any?): Boolean =
        other is OpenedBackup &&
            secretKey.contentEquals(other.secretKey) &&
            pubkey == other.pubkey &&
            ncryptsec == other.ncryptsec &&
            header == other.header &&
            payload == other.payload

    override fun hashCode(): Int = secretKey.contentHashCode()
}

/**
 * Wire-compatible Kotlin port of `src/backup/backup-file.js` (`.daftbackup` v1):
 * - Header: single-line UTF-8 JSON ending with `0x0A`
 * - Data key: `HKDF-SHA256(ikm = secretKey32, salt = salt16, info = "daft.fit backup v1", length = 32)`
 * - Body: AES-256-GCM ciphertext + 16B tag of (optionally gzipped) tagged JSON payload,
 *   with `AAD` = exact header bytes including trailing `0x0A`.
 * - Passphrase opens the header's NIP-49 `ncryptsec1...` key.
 */
@OptIn(ExperimentalEncodingApi::class)
object BackupFileCodec {
    const val FILE_VERSION: Int = 1
    const val CIPHER: String = "aes-256-gcm"
    const val KDF: String = "hkdf-sha256"
    const val HKDF_INFO: String = "daft.fit backup v1"
    const val SALT_BYTES: Int = 16
    const val IV_BYTES: Int = 12
    const val NEWLINE: Byte = 0x0A
    const val MIN_PASSPHRASE_LENGTH: Int = 12

    val BACKUP_NAME: Regex =
        Regex("^daft-[a-z0-9-]+-[0-9a-f]{8}-\\d{4}-\\d{2}-\\d{2}-\\d{6}(-before-restore)?\\.daftbackup$")

    private val json = Json { ignoreUnknownKeys = true }

    private fun deriveDataKey(secretKey: ByteArray, salt: ByteArray): ByteArray =
        CryptoPrimitives.hkdfSha256(
            ikm = secretKey,
            salt = salt,
            info = HKDF_INFO.encodeToByteArray(),
            length = 32,
        )

    fun makeNcryptsec(
        secretKey: ByteArray,
        passphrase: String,
        logN: Int = Nip49.DEFAULT_LOG_N,
    ): String {
        val codePoints = countCodePoints(passphrase)
        if (codePoints < MIN_PASSPHRASE_LENGTH) {
            throw BackupError("weak-passphrase", "Use a passphrase of at least $MIN_PASSPHRASE_LENGTH characters.")
        }
        return Nip49.encryptSecretKey(secretKey, passphrase, logN = logN)
    }

    private fun countCodePoints(s: String): Int {
        var count = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            i += if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
            count++
        }
        return count
    }

    fun writeBackupFile(
        secretKey: ByteArray,
        pubkey: String,
        ncryptsec: String,
        payload: JsonObject,
        riderName: String = "",
        app: String = "",
        nowIso: String = "1970-01-01T00:00:00.000Z",
        compress: Boolean = true,
        salt16: ByteArray = CryptoPrimitives.randomBytes(SALT_BYTES),
        iv12: ByteArray = CryptoPrimitives.randomBytes(IV_BYTES),
    ): WrittenBackup {
        require(secretKey.size == 32) { "Secret key must be 32 bytes" }
        require(salt16.size == SALT_BYTES) { "Expected $SALT_BYTES-byte salt" }
        require(iv12.size == IV_BYTES) { "Expected $IV_BYTES-byte IV" }

        BackupTaggedJson.validateTree(payload)
        val raw = json.encodeToString(JsonObject.serializer(), payload).encodeToByteArray()
        val compression = if (compress) "gzip" else "none"
        val plain = if (compress) CryptoPrimitives.gzipCompress(raw) else raw

        val saltB64 = Base64.encode(salt16)
        val ivB64 = Base64.encode(iv12)
        val headerObj = buildJsonObject {
            put("daftBackup", FILE_VERSION)
            put("createdAt", nowIso)
            put("app", app)
            put("pubkey", pubkey)
            put("rider", buildJsonObject { put("name", riderName) })
            put("ncryptsec", ncryptsec)
            put("cipher", CIPHER)
            put("kdf", KDF)
            put("compressed", compression)
            put("salt", saltB64)
            put("iv", ivB64)
        }
        val headBytes = (json.encodeToString(JsonObject.serializer(), headerObj) + "\n").encodeToByteArray()
        val dataKey = deriveDataKey(secretKey, salt16)
        val body = try {
            CryptoPrimitives.aes256GcmEncrypt(
                plaintext = plain,
                key32 = dataKey,
                nonce12 = iv12,
                aad = headBytes,
            )
        } finally {
            dataKey.fill(0)
        }
        val out = ByteArray(headBytes.size + body.size)
        headBytes.copyInto(out, 0)
        body.copyInto(out, headBytes.size)
        return WrittenBackup(
            bytes = out,
            header = BackupHeader(
                pubkey = pubkey,
                riderName = riderName,
                createdAt = nowIso,
                app = app,
                ncryptsec = ncryptsec,
                compressed = compression,
                salt = saltB64,
                iv = ivB64,
            ),
        )
    }

    private data class SplitBackup(
        val header: BackupHeader,
        val headWithNewline: ByteArray,
        val body: ByteArray,
    )

    private fun splitFile(bytes: ByteArray): SplitBackup {
        val nl = bytes.indexOf(NEWLINE)
        if (nl < 0) throw BackupError("not-a-backup", "This is not a DAFT.fit backup file.")
        val headerText = try {
            bytes.copyOfRange(0, nl).decodeToString(throwOnInvalidSequence = true)
        } catch (t: Throwable) {
            throw BackupError("not-a-backup", "This is not a DAFT.fit backup file.", t)
        }
        val obj = try {
            json.parseToJsonElement(headerText).jsonObject
        } catch (t: Throwable) {
            throw BackupError("not-a-backup", "This is not a DAFT.fit backup file.", t)
        }
        if ("daftBackup" !in obj) {
            throw BackupError("not-a-backup", "This is not a DAFT.fit backup file.")
        }
        val ver = obj["daftBackup"]?.jsonPrimitive?.intOrNull
        val cipher = obj["cipher"]?.jsonPrimitive?.contentOrNull
        val kdf = obj["kdf"]?.jsonPrimitive?.contentOrNull
        val compressed = obj["compressed"]?.jsonPrimitive?.contentOrNull
        if (ver != FILE_VERSION || cipher != CIPHER || kdf != KDF || (compressed != "gzip" && compressed != "none")) {
            throw BackupError("unsupported", "This backup was made by a newer DAFT.fit. Update the app to restore it.")
        }
        val ncryptsec = obj["ncryptsec"]?.jsonPrimitive?.contentOrNull
        val salt = obj["salt"]?.jsonPrimitive?.contentOrNull
        val iv = obj["iv"]?.jsonPrimitive?.contentOrNull
        val pubkey = obj["pubkey"]?.jsonPrimitive?.contentOrNull
        if (ncryptsec == null || salt == null || iv == null || pubkey == null) {
            throw BackupError("damaged", "This backup file is damaged.")
        }
        val riderName = (obj["rider"] as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull ?: ""
        val createdAt = obj["createdAt"]?.jsonPrimitive?.contentOrNull ?: ""
        val app = obj["app"]?.jsonPrimitive?.contentOrNull ?: ""
        return SplitBackup(
            header = BackupHeader(
                pubkey = pubkey,
                riderName = riderName,
                createdAt = createdAt,
                app = app,
                ncryptsec = ncryptsec,
                compressed = compressed,
                salt = salt,
                iv = iv,
            ),
            headWithNewline = bytes.copyOfRange(0, nl + 1),
            body = bytes.copyOfRange(nl + 1, bytes.size),
        )
    }

    fun readBackupHeader(bytes: ByteArray): BackupHeader = splitFile(bytes).header

    fun openBackupFile(
        bytes: ByteArray,
        passphrase: String,
        maxLogN: Int = Nip49.MAX_LOG_N,
    ): OpenedBackup {
        val split = splitFile(bytes)
        val id = try {
            Nip49.decryptSecretKey(split.header.ncryptsec, passphrase, maxLogN = maxLogN)
        } catch (err: Nip49Exception) {
            if (err.code == Nip49ErrorCode.UNSUPPORTED_LOG_N) {
                throw BackupError("unsupported", err.message ?: "Unsupported NIP-49 logN", err)
            }
            throw BackupError("wrong-passphrase", "That passphrase does not open this backup.", err)
        } catch (err: Throwable) {
            throw BackupError("wrong-passphrase", "That passphrase does not open this backup.", err)
        }
        if (id.pubkey != split.header.pubkey) {
            id.secretKey.fill(0)
            throw BackupError("damaged", "This backup file is damaged.")
        }
        val key = try {
            deriveDataKey(id.secretKey, Base64.decode(split.header.salt))
        } catch (t: Throwable) {
            id.secretKey.fill(0)
            throw BackupError("damaged", "This backup file is damaged.", t)
        }
        val plain = try {
            CryptoPrimitives.aes256GcmDecrypt(
                ciphertextWithTag = split.body,
                key32 = key,
                nonce12 = Base64.decode(split.header.iv),
                aad = split.headWithNewline,
            )
        } catch (t: Throwable) {
            id.secretKey.fill(0)
            throw BackupError("damaged", "This backup file is damaged.", t)
        } finally {
            key.fill(0)
        }
        val raw = try {
            if (split.header.compressed == "gzip") CryptoPrimitives.gzipDecompress(plain) else plain
        } catch (t: Throwable) {
            id.secretKey.fill(0)
            throw BackupError("damaged", "This backup file is damaged.", t)
        }
        val payload = try {
            json.parseToJsonElement(raw.decodeToString(throwOnInvalidSequence = true)).jsonObject
        } catch (t: Throwable) {
            id.secretKey.fill(0)
            throw BackupError("damaged", "This backup file is damaged.", t)
        }
        BackupTaggedJson.validateTree(payload)
        return OpenedBackup(
            secretKey = id.secretKey,
            pubkey = id.pubkey,
            ncryptsec = split.header.ncryptsec,
            header = split.header,
            payload = payload,
        )
    }

    fun backupFileName(
        riderName: String,
        pubkey: String,
        epochMs: Long,
        timeZone: TimeZone = TimeZone.UTC,
        suffix: String = "",
    ): String {
        val slug = slugifyRiderName(riderName)
        val dt = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(timeZone)
        fun p(n: Int) = n.toString().padStart(2, '0')
        val stamp = "${dt.year}-${p(dt.monthNumber)}-${p(dt.dayOfMonth)}-${p(dt.hour)}${p(dt.minute)}${p(dt.second)}"
        val sfx = if (suffix.isNotEmpty()) "-$suffix" else ""
        return "daft-$slug-${pubkey.take(8)}-$stamp$sfx.daftbackup"
    }

    private fun slugifyRiderName(name: String): String {
        val sb = StringBuilder()
        var lastDash = false
        for (ch in name.lowercase()) {
            when {
                ch in 'a'..'z' || ch in '0'..'9' -> {
                    sb.append(ch)
                    lastDash = false
                }
                !lastDash && sb.isNotEmpty() -> {
                    sb.append('-')
                    lastDash = true
                }
            }
        }
        val cleaned = sb.toString().trim('-').take(24).trimEnd('-')
        return cleaned.ifEmpty { "rider" }
    }
}
