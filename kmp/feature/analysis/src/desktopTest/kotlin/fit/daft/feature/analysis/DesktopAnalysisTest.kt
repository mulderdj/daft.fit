package fit.daft.feature.analysis

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test

class DesktopAnalysisTest {
    private fun withTempManager(block: suspend (RiderDatabaseManager) -> Unit) = runTest {
        val dir = Files.createTempDirectory("daft-analysis-desktop-").toFile()
        val mgr = RiderDatabaseManager(PlatformStorageContext(dir), driver = BundledSQLiteDriver())
        try {
            block(mgr)
        } finally {
            mgr.closeAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun cyclingAnalysisAndIntervalChoiceOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runCyclingAnalysisAndIntervalChoiceTest(mgr.store("default"))
    }

    @Test
    fun runningAnalysisOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runRunningAnalysisTest(mgr.store("default"))
    }

    @Test
    fun atomicCropOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runAtomicCropTest(mgr.store("default"))
    }

    @Test
    fun ratingsNotesAndGearOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runRatingsNotesAndGearPreserveAiNotesTest(mgr.store("default"))
    }

    @Test
    fun externalRideFileOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runExternalRideFileTest(mgr.store("default"))
    }

    @Test
    fun summaryOnlyRideOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runSummaryOnlyRideTest(mgr.store("default"))
    }

    @Test
    fun cursorSyncAndZoomClampingOnDesktopRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runCursorSyncAndZoomClampingTest(mgr.store("default"))
    }
}
