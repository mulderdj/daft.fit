package fit.daft.ai

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.DaftDatabase
import java.nio.file.Files
import kotlin.test.Test

class DesktopAiTest {

    private fun openTempDb(): DaftDatabase {
        val dir = Files.createTempDirectory("daft-ai-test-")
        return Room.databaseBuilder<DaftDatabase>(name = dir.resolve("store.db").toString())
            .setDriver(BundledSQLiteDriver())
            .build()
    }

    @Test
    fun contractAllowlistAndSecrets() = CoachCoreSuites.runContractAllowlistAndSecrets()

    @Test
    fun readWriteAndNotesSuites() = CoachCoreSuites.runReadWriteAndNotesSuites(::openTempDb)
}
