package fit.daft.storage

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import java.io.File
import java.nio.file.Files

private fun findFixturesDir(): File {
    val cwd = File(System.getProperty("user.dir"))
    return generateSequence(cwd) { it.parentFile }
        .map { File(it, "test-fixtures") }
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate kmp/test-fixtures/ starting from $cwd")
}

actual fun loadStorageFixtureBytes(fileName: String): ByteArray =
    File(findFixturesDir(), fileName).readBytes()

actual fun loadStorageFixtureText(fileName: String): String =
    File(findFixturesDir(), fileName).readText(Charsets.UTF_8)

actual fun createTempStorageEnv(prefix: String): TempStorageEnv {
    val dir = Files.createTempDirectory("daft-storage-$prefix-").toFile()
    return object : TempStorageEnv {
        override val context: PlatformStorageContext = PlatformStorageContext(dir)
        override val driver: SQLiteDriver = BundledSQLiteDriver()
        override fun cleanup() {
            dir.deleteRecursively()
        }
    }
}
