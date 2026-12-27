package fit.daft.feature.ride

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test

class DesktopRideTest {
    private fun withTempManager(block: suspend (RiderDatabaseManager) -> Unit) = runTest {
        val dir = Files.createTempDirectory("daft-ride-desktop-").toFile()
        val mgr = RiderDatabaseManager(PlatformStorageContext(dir), driver = BundledSQLiteDriver())
        try {
            block(mgr)
        } finally {
            mgr.closeAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun fullRideLifecycleOnDesktopRoom() = withTempManager { mgr ->
        RideControllerSuites.runFullRideLifecycleTest(mgr.store("default"))
    }

    @Test
    fun theFirstWattsStartARide() = withTempManager { mgr ->
        RideControllerSuites.runAutoStartTest(mgr.store("default"))
    }

    @Test
    fun rampsHaveWattsAndTheCoachCloses() = withTempManager { mgr ->
        RideControllerSuites.runRampAndClosingLineTest(mgr.store("default"))
    }

    @Test
    fun crashRecoveryParityOnDesktopRoom() = withTempManager { mgr ->
        RideControllerSuites.runCrashRecoveryParityTest(mgr.store("default"))
    }
}
