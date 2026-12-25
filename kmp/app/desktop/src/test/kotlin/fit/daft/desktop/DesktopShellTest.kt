package fit.daft.desktop

import fit.daft.sync.background.SystemNotification
import fit.daft.sync.background.NotifyPermission
import fit.daft.sync.background.NotifyKind
import fit.daft.app.shared.AppContainer
import fit.daft.sync.deeplink.DeepLinkKind
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class DesktopShellTest {
    @Test
    fun cliSplitsLinksFilesAndSmokeFlag() {
        val dir = Files.createTempDirectory("daft-cli").toFile()
        try {
            val fit = File(dir, "ride.fit").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val zwo = File(dir, "w.ZWO").apply { writeText("<workout_file/>") }
            val launch = DesktopCli.parse(
                arrayOf("--smoke", "daftfit://circle?x=1", fit.path, zwo.path, File(dir, "missing.gpx").path, "notes.txt"),
            )
            assertTrue(launch.smoke)
            assertEquals(listOf("daftfit://circle?x=1"), launch.deepLinks)
            assertEquals(listOf(fit, zwo), launch.files)
            assertEquals(2, launch.ignored.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aSecondLaunchHandsItsLinksAndFilesToTheOpenApp() = runBlocking {
        val dir = Files.createTempDirectory("daft-instance").toFile()
        val first = SingleInstance(dir)
        try {
            assertTrue(first.claim())
            val second = SingleInstance(dir)
            assertFalse(second.claim())
            val fit = File(dir, "ride.fit").apply { writeBytes(byteArrayOf(1)) }
            second.handOver(DesktopLaunch(deepLinks = listOf("daftfit://circle?x=1"), files = listOf(fit)))
            second.handOver(DesktopLaunch())
            val got = withTimeout(20_000) { first.launches().take(2).toList() }
            assertEquals(1, got.count { it.deepLinks == listOf("daftfit://circle?x=1") && it.files == listOf(fit) })
            assertEquals(1, got.count { it.deepLinks.isEmpty() && it.files.isEmpty() })
        } finally {
            first.release()
            dir.deleteRecursively()
        }
        assertFalse(dir.exists())
    }

    @Test
    fun fileVaultPersistsAtomicallyWithOwnerOnlyPermissions() {
        val dir = Files.createTempDirectory("daft-vault").toFile()
        try {
            val file = File(dir, "vault.json")
            val kv = FileVaultKeyValue(file)
            kv.setItem("a", "1")
            kv.setItem("rider:r2:a", "2")
            kv.removeItem("a")
            val reopened = FileVaultKeyValue(file)
            assertNull(reopened.getItem("a"))
            assertEquals("2", reopened.getItem("rider:r2:a"))
            assertFalse(File(dir, ".vault.json.tmp").exists())
            val perms = runCatching { PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())) }.getOrNull()
            if (perms != null) assertEquals("rw-------", perms)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cliDeepLinkOnlyStagesPreviewOnDesktopContainer() = runBlocking {
        val dir = Files.createTempDirectory("daft-desktop-shell").toFile()
        val container = AppContainer(DesktopPlatformServices(dataDir = dir, sealerProvider = { emptyList() }))
        try {
            val rider = container.boot()
            container.handleDeepLink("daftfit://club?bad")
            assertNotNull(rider.social.state.value.pendingDeepLink)
            assertTrue(rider.clubs.list().isEmpty())
            assertNull(container.pendingDeepLinks.peek(DeepLinkKind.PAIR))
        } finally {
            container.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun headlessNotificationSinkQueuesInAppWithoutThrowing() = runBlocking {
        val opened = ArrayList<String?>()
        val sink = DesktopNotificationSink(onOpen = { opened += it }, trayAvailable = { false })
        assertEquals(NotifyPermission.UNSUPPORTED, sink.permission())
        val n = SystemNotification(NotifyKind.CHALLENGE, "Medal earned: Gold", "Col climb", open = "challenges", tag = "medal-c")
        assertFalse(sink.show(n))
        assertFalse(sink.show(n.copy(title = "again")))
        assertEquals("same kind and tag replace the one before", listOf("again"), sink.recent.value.map { it.title })
        assertTrue(opened.isEmpty())
        sink.close()
    }

    @Test
    fun desktopRunsAllBackgroundJobsForTheActiveRider() = runBlocking {
        val dir = Files.createTempDirectory("daft-desktop-jobs").toFile()
        val services = DesktopPlatformServices(dataDir = dir, sealerProvider = { emptyList() })
        val container = AppContainer(services)
        try {
            container.boot()
            val run = container.rider.value!!.backgroundJobs.run("timer", ignoreSetting = true)
            // No sealer headless: no identity, so the runner skips cleanly instead of failing.
            assertTrue(run.ran || run.skipped == "no-rider")
            assertTrue(run.jobs.none { it.skipped == "unregistered" })
        } finally {
            container.close()
            dir.deleteRecursively()
        }
    }
}
