package fit.daft.feature.training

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
class AndroidTrainingTest {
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
    fun feedControllerOnAndroidRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runFeedControllerTest(mgr.store("default"))
    }

    @Test
    fun planControllerOnAndroidRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runPlanControllerTest(mgr.store("default"))
    }

    @Test
    fun progressControllerOnAndroidRoom() = withTempManager { mgr ->
        TrainingControllerSuites.runProgressControllerTest(mgr.store("default"))
    }
}
