package fit.daft.connectors

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.DaftDatabase
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import fit.daft.fit.FitCrc
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidConnectorsTest {

    private fun openTempDb(): DaftDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = ctx.getDatabasePath("conn_${UUID.randomUUID()}.db")
        dbFile.parentFile?.mkdirs()
        return Room.databaseBuilder<DaftDatabase>(ctx, dbFile.absolutePath)
            .setDriver(AndroidSQLiteDriver())
            .build()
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
        writeU16Le(bytes, 12, FitCrc.crc16(bytes, 0, 12))
        writeU16Le(bytes, total - 2, FitCrc.crc16(bytes, 0, total - 2))
        return bytes
    }

    @Test
    fun garminSyncAndSecretIsolation() = ConnectorsHttpAndRoomSuites.runGarminSyncAndSecretIsolation(
        openDb = ::openTempDb,
        wrapFitPayload = { fit -> zipEntries("activity.fit" to fit) },
    )

    @Test
    fun zipExtractorValidBombAndTraversal() {
        val fit = makeMinimalFit(12)
        val extracted = ZipExtractor.extractFitPayload(zipEntries("ride.fit" to fit))
        assertNotNull(extracted)
        assertContentEquals(fit, extracted)

        assertFailsWith<ArchiveSizeLimitException> {
            ZipExtractor.extractFitPayload(zipEntries("bomb.fit" to ByteArray(64 * 1024) { 0x41 }), maxBytes = 8 * 1024)
        }
        assertFailsWith<UnsafeArchiveException> {
            ZipExtractor.extractFitPayload(zipEntries("../escape.fit" to fit))
        }
    }

    @Test
    fun garminHistoryBackfill() = ConnectorsHttpAndRoomSuites.runGarminHistoryBackfill(::openTempDb)

    @Test
    fun intervalsActivityFiles() = ConnectorsHttpAndRoomSuites.runIntervalsActivityFiles(::openTempDb)

    @Test
    fun garminFilePacing() = ConnectorsHttpAndRoomSuites.runGarminFilePacing(::openTempDb)

    @Test
    fun garminFilesForOldActivities() = ConnectorsHttpAndRoomSuites.runGarminFilesForOldActivities(::openTempDb)

    @Test
    fun intervalsTwoWayPlanAndRetryAfterHttpDate() = ConnectorsHttpAndRoomSuites.runIntervalsTwoWayPlanAndRetryAfterHttpDate(::openTempDb)

    @Test
    fun wellnessPrecedenceInRoom() = ConnectorsHttpAndRoomSuites.runWellnessPrecedenceInRoom(::openTempDb)
}
