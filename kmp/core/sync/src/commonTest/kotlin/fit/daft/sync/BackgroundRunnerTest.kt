package fit.daft.sync

import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.background.BackgroundJobRunner
import fit.daft.sync.background.BackgroundSettingsStore
import fit.daft.sync.background.BgSettings
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackgroundRunnerTest {

    @Test
    fun runnerIsolatesFailuresRespectsReasonAndLock() = runTest {
        val kv = InMemoryVaultKeyValue()
        val settings = BackgroundSettingsStore(kv)
        val executed = ArrayList<String>()

        val runner = BackgroundJobRunner(
            kv = kv,
            settingsStore = settings,
            jobs = mapOf(
                "sync" to { executed.add("sync"); throw IllegalStateException("network down") },
                "circles" to { executed.add("circles") },
                "plan" to { executed.add("plan") },
                "challenges" to { executed.add("challenges") },
                "backup" to { executed.add("backup") },
                "reminder" to { executed.add("reminder") },
                "notify" to { executed.add("notify") },
            ),
            clockMs = { 10_000L },
        )

        val rem = runner.run(reason = "reminder")
        assertTrue(rem.ran)
        assertEquals(listOf("reminder", "notify"), executed)

        executed.clear()
        val timer = runner.run(reason = "timer")
        assertTrue(timer.ran)
        assertFalse("reminder" in executed)
        assertTrue("circles" in executed)
        assertTrue("notify" in executed)
        assertFalse(timer.jobs.first { it.name == "sync" }.ok)
        assertTrue(timer.jobs.first { it.name == "circles" }.ok)

        settings.setSettings(BgSettings(on = false))
        val off = runner.run(reason = "timer")
        assertFalse(off.ran)
        assertEquals("off", off.skipped)

        settings.setSettings(BgSettings(on = true))
        kv.setItem(BackgroundJobRunner.LOCK_KEY, """{"token":"other","untilMs":999999}""")
        val busy = runner.run(reason = "timer")
        assertFalse(busy.ran)
        assertEquals("busy", busy.skipped)
    }
}
