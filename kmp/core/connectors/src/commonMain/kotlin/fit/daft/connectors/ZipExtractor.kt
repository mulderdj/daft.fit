package fit.daft.connectors

/** Thrown when an archive contains an unsafe entry path (e.g., `../`, absolute path, backslash traversal). */
class UnsafeArchiveException(message: String) : SecurityException(message)

/** Thrown when an archive or compressed stream exceeds the configured uncompressed byte cap. */
class ArchiveSizeLimitException(message: String) : IllegalStateException(message)

/**
 * Safe extractor for Garmin/intervals.icu `.zip`, `.gz`, and raw `.fit` payloads.
 * Rejects path traversal entries and enforces a strict cumulative uncompressed byte cap.
 */
expect object ZipExtractor {
    fun isFitBytes(bytes: ByteArray): Boolean

    fun extractFitPayload(
        bytes: ByteArray,
        maxBytes: Int = DEFAULT_MAX_FIT_BYTES,
    ): ByteArray?

    fun gunzipIfNeeded(
        bytes: ByteArray,
        maxBytes: Int = DEFAULT_MAX_FIT_BYTES,
    ): ByteArray
}

const val DEFAULT_MAX_FIT_BYTES: Int = 32 * 1024 * 1024

internal fun checkSafeArchiveEntryName(rawName: String) {
    val name = rawName.replace('\\', '/')
    if (name.startsWith("/") || name.contains("\u0000")) {
        throw UnsafeArchiveException("Unsafe archive entry path: $rawName")
    }
    // Reject Windows drive prefix like "C:/" or "C:"
    if (name.length >= 2 && name[0].isLetter() && name[1] == ':') {
        throw UnsafeArchiveException("Unsafe archive entry path: $rawName")
    }
    val segments = name.split('/')
    for (seg in segments) {
        if (seg == "..") {
            throw UnsafeArchiveException("Archive entry escapes root directory: $rawName")
        }
    }
}

internal fun isValidFitBuffer(bytes: ByteArray): Boolean {
    if (bytes.size < 14) return false
    if (bytes[8] != 0x2E.toByte() || bytes[9] != 0x46.toByte() || bytes[10] != 0x49.toByte() || bytes[11] != 0x54.toByte()) {
        return false
    }
    val headerSize = bytes[0].toInt() and 0xFF
    if (headerSize < 12) return false
    val dataSize = ((bytes[4].toInt() and 0xFF)) or
        ((bytes[5].toInt() and 0xFF) shl 8) or
        ((bytes[6].toInt() and 0xFF) shl 16) or
        ((bytes[7].toInt() and 0xFF) shl 24)
    if (dataSize < 0) return false
    return headerSize.toLong() + dataSize.toLong() + 2L <= bytes.size.toLong()
}
