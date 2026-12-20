package fit.daft.app

import android.content.Context
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidSmokeUnitTest {
    @Test
    fun allAndroidSmokeChecksPassOnHost() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Robolectric runs Android AARs on the host JVM; sqlite-bundled's Android AAR ships
        // Android bionic .so files only, so host unit tests use AndroidSQLiteDriver.
        // BundledSQLiteDriver is verified on Desktop JVM and packaged into the release APK.
        val results = runAndroidSmokeChecks(
            context = context,
            driver = AndroidSQLiteDriver(),
            driverLabel = "AndroidSQLiteDriver (Robolectric host)",
        )
        val summary = results.joinToString("\n") { "[${if (it.passed) "PASS" else "FAIL"}] ${it.name}: ${it.detail}" }
        println(summary)
        assertTrue("Expected all Android smoke checks to pass:\n$summary", results.isNotEmpty() && results.all { it.passed })
    }
}
