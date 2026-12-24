package fit.daft.connectors

import fit.daft.fit.FitCrc
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZipExtractorTest {

    private fun writeU16Le(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeU32Le(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun makeMinimalFit(payloadSize: Int = 4): ByteArray {
        val total = 14 + payloadSize + 2
        val bytes = ByteArray(total)
        bytes[0] = 14
        bytes[1] = 0x20
        bytes[2] = 0x00
        bytes[3] = 0x08
        writeU32Le(bytes, 4, payloadSize)
        bytes[8] = '.'.code.toByte()
        bytes[9] = 'F'.code.toByte()
        bytes[10] = 'I'.code.toByte()
        bytes[11] = 'T'.code.toByte()
        val hdrCrc = FitCrc.crc16(bytes, 0, 12)
        writeU16Le(bytes, 12, hdrCrc)
        val fileCrc = FitCrc.crc16(bytes, 0, total - 2)
        writeU16Le(bytes, total - 2, fileCrc)
        return bytes
    }

    private fun zipEntries(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun extractsRawFitAndValidZip() {
        val fit = makeMinimalFit(16)
        assertTrue(ZipExtractor.isFitBytes(fit))
        assertContentEquals(fit, ZipExtractor.extractFitPayload(fit))

        val zipped = zipEntries("notes.txt" to "hello".encodeToByteArray(), "ride_123.FIT" to fit)
        val extracted = ZipExtractor.extractFitPayload(zipped)
        assertNotNull(extracted)
        assertContentEquals(fit, extracted)
    }

    @Test
    fun rejectsZipBombBeyondUncompressedCap() {
        val huge = ByteArray(1024 * 64) { 0x41 }
        val zipped = zipEntries("bomb.fit" to huge)
        assertFailsWith<ArchiveSizeLimitException> {
            ZipExtractor.extractFitPayload(zipped, maxBytes = 8 * 1024)
        }
    }

    @Test
    fun rejectsPathTraversalEntries() {
        val fit = makeMinimalFit()
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("../evil.fit" to fit))
        }
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("sub/../../evil.fit" to fit))
        }
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("/etc/passwd.fit" to fit))
        }
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("..\\evil.fit" to fit))
        }
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("C:\\evil.fit" to fit))
        }
    }

    @Test
    fun gunzipEnforcesSizeCapAndPassesPlainBytes() {
        val plain = "hello world".encodeToByteArray()
        assertContentEquals(plain, ZipExtractor.gunzipIfNeeded(plain))

        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(ByteArray(4096) { 0x58 }) }
        val gz = baos.toByteArray()
        assertEqualsSize(4096, ZipExtractor.gunzipIfNeeded(gz, maxBytes = 8192))
        assertFailsWith<ArchiveSizeLimitException> {
            ZipExtractor.gunzipIfNeeded(gz, maxBytes = 512)
        }
        assertNull(ZipExtractor.extractFitPayload(byteArrayOf(1, 2, 3)))
    }

    private fun assertEqualsSize(expected: Int, actual: ByteArray) {
        assertTrue(actual.size == expected, "Expected $expected bytes, got ${actual.size}")
    }
}
