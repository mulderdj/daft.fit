package fit.daft.protocol

import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.ceil

/**
 * Chunked, content-addressed `.fit` ride-file transfer over a pairing v2 channel.
 * Ported from `src/daft-protocol/blob-sync.ts`.
 */
enum class BlobErrorCode(val wire: String) {
    NOT_FOUND("not-found"),
    HASH_MISMATCH("hash-mismatch"),
    TOO_LARGE("too-large"),
    NOT_ALLOWED("not-allowed"),
    TAMPERED("tampered"),
    OUT_OF_ORDER("out-of-order"),
    BAD_MESSAGE("bad-message"),
    RESTRICTED("restricted"),
    ERROR("error"),
    ;

    companion object {
        fun fromWire(code: String): BlobErrorCode? = entries.firstOrNull { it.wire == code }
    }
}

class BlobException(val code: BlobErrorCode, message: String) : IllegalArgumentException(message)

@Serializable
data class BlobRequest(val type: String = "blob-req", val ride: String, val sha256: String? = null)

@Serializable
data class BlobChunk(
    val type: String = "blob-chunk",
    val ride: String,
    val sha256: String,
    val size: Long,
    val index: Int,
    val data: String,
)

@Serializable
data class BlobEnd(
    val type: String = "blob-end",
    val ride: String,
    val sha256: String,
    val size: Long,
    val chunks: Int,
)

@Serializable
data class BlobErrorMessage(
    val type: String = "blob-error",
    val ride: String,
    val code: String,
)

sealed interface AssemblerStep {
    data object Pending : AssemblerStep
    data class Complete(val ride: String, val sha256: String, val bytes: ByteArray) : AssemblerStep
}

class BlobAssembler(
    private val ride: String,
    private val wantedSha256: String? = null,
    maxBytes: Long = BlobSync.BLOB_MAX_BYTES,
) {
    private val cap: Long = minOf(maxBytes, BlobSync.BLOB_MAX_BYTES)
    private var declaredSha: String? = null
    private var declaredSize: Long = -1L
    private val parts = ArrayList<ByteArray>()
    var receivedBytes: Long = 0L
        private set
    var state: String = "receiving"
        private set

    init {
        if (!BlobSync.validRide(ride)) throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad ride id")
        if (wantedSha256 != null && !ProtocolValidation.isSha256Hex(wantedSha256)) {
            throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad file hash")
        }
    }

    private fun stop(code: BlobErrorCode, message: String): Nothing {
        state = "failed"
        parts.clear()
        throw BlobException(code, message)
    }

    fun accept(raw: JsonElement): AssemblerStep {
        if (state != "receiving") throw BlobException(BlobErrorCode.BAD_MESSAGE, "This file transfer is over")
        val obj = raw as? JsonObject ?: stop(BlobErrorCode.BAD_MESSAGE, "Not a message")
        BlobSync.noSecrets(obj)
        val type = (obj["type"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: stop(BlobErrorCode.BAD_MESSAGE, "Unknown message type")
        val msgRide = (obj["ride"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
        if (!BlobSync.validRide(msgRide) && !(type == "blob-error" && msgRide == "?")) {
            stop(BlobErrorCode.BAD_MESSAGE, "Bad ride id")
        }
        if (type == "blob-error") {
            val codeWire = (obj["code"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
            val code = BlobErrorCode.fromWire(codeWire) ?: stop(BlobErrorCode.BAD_MESSAGE, "Unknown error code")
            if (msgRide == ride || msgRide == "?") stop(code, "The phone could not send this ride's file ($codeWire)")
            stop(BlobErrorCode.BAD_MESSAGE, "Unexpected error message")
        }
        if (msgRide != ride) stop(BlobErrorCode.BAD_MESSAGE, "A file for a different ride")
        val sha = (obj["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
        if (!ProtocolValidation.isSha256Hex(sha)) stop(BlobErrorCode.BAD_MESSAGE, "Bad file hash")
        val size = (obj["size"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 }
            ?: stop(BlobErrorCode.BAD_MESSAGE, "Bad file size")

        if (declaredSha == null) {
            if (size > cap) stop(BlobErrorCode.TOO_LARGE, "This ride's file is too large")
            if (wantedSha256 != null && sha != wantedSha256) {
                stop(BlobErrorCode.HASH_MISMATCH, "The phone holds a different file for this ride")
            }
            declaredSha = sha
            declaredSize = size
        } else if (sha != declaredSha || size != declaredSize) {
            stop(BlobErrorCode.HASH_MISMATCH, "The file changed during the transfer")
        }

        return when (type) {
            "blob-chunk" -> {
                val index = (obj["index"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
                    ?: stop(BlobErrorCode.BAD_MESSAGE, "Bad chunk index")
                if (index != parts.size) stop(BlobErrorCode.OUT_OF_ORDER, "A part of the file is missing or out of place")
                val dataStr = (obj["data"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    ?: stop(BlobErrorCode.BAD_MESSAGE, "Bad chunk data")
                if (dataStr.length > ceil(BlobSync.BLOB_MAX_CHUNK_BYTES * 4.0 / 3.0).toInt()) {
                    stop(BlobErrorCode.TOO_LARGE, "Chunk too large")
                }
                val chunkBytes = try {
                    ByteEncoding.fromBase64Url(dataStr)
                } catch (_: Throwable) {
                    stop(BlobErrorCode.BAD_MESSAGE, "Unreadable file part")
                }
                if (chunkBytes.isEmpty() || chunkBytes.size > BlobSync.BLOB_MAX_CHUNK_BYTES) {
                    stop(BlobErrorCode.BAD_MESSAGE, "Bad file part size")
                }
                if (receivedBytes + chunkBytes.size > declaredSize) {
                    stop(BlobErrorCode.TOO_LARGE, "More data than the file's size")
                }
                parts.add(chunkBytes)
                receivedBytes += chunkBytes.size
                AssemblerStep.Pending
            }
            "blob-end" -> {
                val chunks = (obj["chunks"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
                    ?: stop(BlobErrorCode.BAD_MESSAGE, "Bad chunk count")
                if (chunks != parts.size) stop(BlobErrorCode.OUT_OF_ORDER, "Parts of the file are missing")
                if (receivedBytes != declaredSize) stop(BlobErrorCode.BAD_MESSAGE, "The file is shorter than its size")
                val out = ByteArray(receivedBytes.toInt())
                var pos = 0
                for (p in parts) {
                    p.copyInto(out, pos)
                    pos += p.size
                }
                parts.clear()
                if (BlobSync.sha256Hex(out) != declaredSha) stop(BlobErrorCode.HASH_MISMATCH, "The file doesn't match its hash")
                state = "done"
                AssemblerStep.Complete(ride = ride, sha256 = declaredSha!!, bytes = out)
            }
            else -> stop(BlobErrorCode.BAD_MESSAGE, "Unknown message type")
        }
    }
}

object BlobSync {
    const val BLOB_CHUNK_BYTES = 512 * 1024
    const val BLOB_MAX_CHUNK_BYTES = 2 * 1024 * 1024
    const val BLOB_MAX_BYTES = 16L * 1024L * 1024L

    internal fun validRide(id: String): Boolean =
        id.isNotEmpty() && id.length <= DeviceSync.SYNC_MAX_ID_LENGTH && id.none { it.code < 0x20 }

    internal fun noSecrets(value: JsonElement) {
        try {
            DeviceSync.assertNoSecrets(value)
        } catch (e: PairingException) {
            if (e.code == PairingErrorCode.NOT_ALLOWED) throw BlobException(BlobErrorCode.NOT_ALLOWED, e.message ?: "not-allowed")
            throw BlobException(BlobErrorCode.BAD_MESSAGE, e.message ?: "bad-message")
        }
    }

    fun sha256Hex(bytes: ByteArray): String = ByteEncoding.bytesToHex(CryptoPrimitives.sha256(bytes))

    fun blobRequest(msg: JsonElement): BlobRequest {
        val obj = msg as? JsonObject ?: throw BlobException(BlobErrorCode.BAD_MESSAGE, "Not a file request")
        if ((obj["type"] as? JsonPrimitive)?.contentOrNull != "blob-req") {
            throw BlobException(BlobErrorCode.BAD_MESSAGE, "Not a file request")
        }
        noSecrets(obj)
        val ride = (obj["ride"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
        if (!validRide(ride)) throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad ride id")
        val shaEl = obj["sha256"]
        val sha = if (shaEl != null) {
            val s = (shaEl as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
            if (!ProtocolValidation.isSha256Hex(s)) throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad file hash")
            s
        } else {
            null
        }
        return BlobRequest(ride = ride, sha256 = sha)
    }

    fun blobMessages(
        ride: String,
        bytes: ByteArray,
        chunkBytes: Int = BLOB_CHUNK_BYTES,
        maxBytes: Long = BLOB_MAX_BYTES,
    ): Sequence<Any> = sequence {
        if (!validRide(ride)) throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad ride id")
        if (chunkBytes !in 1..BLOB_MAX_CHUNK_BYTES) throw BlobException(BlobErrorCode.BAD_MESSAGE, "Bad chunk size")
        if (bytes.size.toLong() > minOf(maxBytes, BLOB_MAX_BYTES)) {
            throw BlobException(BlobErrorCode.TOO_LARGE, "This ride's file is too large to send")
        }
        val sha = sha256Hex(bytes)
        val size = bytes.size.toLong()
        val chunks = if (size == 0L) 0 else ((size + chunkBytes - 1) / chunkBytes).toInt()
        for (index in 0 until chunks) {
            val start = index * chunkBytes
            val end = minOf(start + chunkBytes, bytes.size)
            yield(BlobChunk(ride = ride, sha256 = sha, size = size, index = index, data = ByteEncoding.toBase64Url(bytes.copyOfRange(start, end))))
        }
        yield(BlobEnd(ride = ride, sha256 = sha, size = size, chunks = chunks))
    }

    fun blobErrorMessage(ride: String, code: BlobErrorCode): BlobErrorMessage =
        BlobErrorMessage(ride = if (validRide(ride)) ride else "?", code = code.wire)
}
