package fit.daft.feature.ride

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
class AndroidRideTest {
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
    fun fullRideLifecycleOnAndroidRoom() = withTempManager { mgr ->
        RideControllerSuites.runFullRideLifecycleTest(mgr.store("default"))
    }

    @Test
    fun crashRecoveryParityOnAndroidRoom() = withTempManager { mgr ->
        RideControllerSuites.runCrashRecoveryParityTest(mgr.store("default"))
    }
}
