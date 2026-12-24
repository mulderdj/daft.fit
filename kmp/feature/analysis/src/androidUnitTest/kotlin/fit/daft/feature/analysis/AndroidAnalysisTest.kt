package fit.daft.feature.analysis

import android.content.Context
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidAnalysisTest {
    private fun withTempManager(block: suspend (RiderDatabaseManager) -> Unit) = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = RiderDatabaseManager(PlatformStorageContext(ctx), driver = AndroidSQLiteDriver())
        try {
            block(mgr)
        } finally {
            mgr.closeAll()
            mgr.deleteRider("default")
        }
    }

    @Test
    fun cyclingAnalysisAndIntervalChoiceOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runCyclingAnalysisAndIntervalChoiceTest(mgr.store("default"))
    }

    @Test
    fun runningAnalysisOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runRunningAnalysisTest(mgr.store("default"))
    }

    @Test
    fun atomicCropOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runAtomicCropTest(mgr.store("default"))
    }

    @Test
    fun ratingsNotesAndGearOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runRatingsNotesAndGearPreserveAiNotesTest(mgr.store("default"))
    }

    @Test
    fun externalRideFileOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runExternalRideFileTest(mgr.store("default"))
    }

    @Test
    fun summaryOnlyRideOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runSummaryOnlyRideTest(mgr.store("default"))
    }

    @Test
    fun cursorSyncAndZoomClampingOnAndroidRoom() = withTempManager { mgr ->
        AnalysisControllerSuites.runCursorSyncAndZoomClampingTest(mgr.store("default"))
    }
}
