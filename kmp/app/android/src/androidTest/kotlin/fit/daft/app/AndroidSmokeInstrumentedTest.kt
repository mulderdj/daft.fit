package fit.daft.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidSmokeInstrumentedTest {
    @Test
    fun onDeviceSmokeChecksPass() = runTest {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val results = runAndroidSmokeChecks(context)
        val summary = results.joinToString("\n") { "[${if (it.passed) "PASS" else "FAIL"}] ${it.name}: ${it.detail}" }
        assertTrue("Expected all on-device smoke checks to pass:\n$summary", results.isNotEmpty() && results.all { it.passed })
    }
}
