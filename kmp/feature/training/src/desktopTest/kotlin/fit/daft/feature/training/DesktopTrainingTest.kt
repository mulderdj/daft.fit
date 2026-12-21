package fit.daft.feature.training

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test

class DesktopTrainingTest {
    private fun withTempManager(block: suspend (RiderDatabaseManager) -> Unit) = runTest {
        val dir = Files.createTempDirectory("daft-training-desktop-").toFile()
        val mgr = RiderDatabaseManager(PlatformStorageContext(dir), driver = BundledSQLiteDriver())
        try {
            block(mgr)
        } finally {
            mgr.closeAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun feedControllerOnDesktopRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runFeedControllerTest(mgr.store("default"))
    }

    @Test
    fun planControllerOnDesktopRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runPlanControllerTest(mgr.store("default"))
    }

    @Test
    fun progressControllerOnDesktopRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runProgressControllerTest(mgr.store("default"))
    }
}
