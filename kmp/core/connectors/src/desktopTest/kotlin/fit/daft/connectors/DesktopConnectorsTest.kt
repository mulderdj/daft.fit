package fit.daft.connectors

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.DaftDatabase
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test

class DesktopConnectorsTest {

    private fun openTempDb(): DaftDatabase {
        val dir = Files.createTempDirectory("daft-conn-test-")
        val path = dir.resolve("store.db").toString()
        return Room.databaseBuilder<DaftDatabase>(name = path)
            .setDriver(BundledSQLiteDriver())
            .build()
    }

    private fun zipSingleFit(fit: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("activity.fit"))
            zos.write(fit)
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    @Test
    fun garminSyncAndSecretIsolation() = ConnectorsHttpAndRoomSuites.runGarminSyncAndSecretIsolation(
        openDb = ::openTempDb,
        wrapFitPayload = ::zipSingleFit,
    )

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
