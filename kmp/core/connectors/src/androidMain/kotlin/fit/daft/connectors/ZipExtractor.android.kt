package fit.daft.connectors

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

actual object ZipExtractor {
    actual fun isFitBytes(bytes: ByteArray): Boolean = isValidFitBuffer(bytes)

    actual fun extractFitPayload(bytes: ByteArray, maxBytes: Int): ByteArray? {
        if (bytes.size < 14) return null
        if (isValidFitBuffer(bytes)) {
            if (bytes.size > maxBytes) {
                throw ArchiveSizeLimitException("FIT payload exceeds limit of $maxBytes bytes")
            }
            return bytes.copyOf()
        }
        // Only try ZIP if PK magic matches
        if (bytes.size < 4 || bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) {
            return null
        }
        var totalUncompressed = 0L
        var fitResult: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                checkSafeArchiveEntryName(entry.name)
                if (!entry.isDirectory) {
                    val buf = ByteArray(8192)
                    val wantsFit = fitResult == null && entry.name.lowercase().endsWith(".fit")
                    val out = if (wantsFit) ByteArrayOutputStream() else null
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        totalUncompressed += n.toLong()
                        if (totalUncompressed > maxBytes.toLong()) {
                            throw ArchiveSizeLimitException("Archive exceeded uncompressed cap of $maxBytes bytes")
                        }
                        out?.write(buf, 0, n)
                    }
                    if (out != null) {
                        val candidate = out.toByteArray()
                        if (isValidFitBuffer(candidate)) {
                            fitResult = candidate
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return fitResult
    }

    actual fun gunzipIfNeeded(bytes: ByteArray, maxBytes: Int): ByteArray {
        if (bytes.size < 2 || bytes[0] != 0x1F.toByte() || bytes[1] != 0x8B.toByte()) {
            if (bytes.size > maxBytes) {
                throw ArchiveSizeLimitException("Payload exceeds limit of $maxBytes bytes")
            }
            return bytes
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        GZIPInputStream(ByteArrayInputStream(bytes)).use { gis ->
            while (true) {
                val n = gis.read(buf)
                if (n <= 0) break
                total += n.toLong()
                if (total > maxBytes.toLong()) {
                    throw ArchiveSizeLimitException("GZIP stream exceeded uncompressed cap of $maxBytes bytes")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }
}
