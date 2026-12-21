package fit.daft.desktop

import fit.daft.app.shared.AppContainer
import fit.daft.sync.deeplink.DeepLinkKind
import kotlinx.coroutines.runBlocking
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
}
