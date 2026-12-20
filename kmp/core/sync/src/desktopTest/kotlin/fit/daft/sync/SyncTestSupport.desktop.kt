package fit.daft.sync

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import java.nio.file.Files

actual fun createTempSyncEnv(prefix: String): TempSyncEnv {
    val dir = Files.createTempDirectory("daft-sync-$prefix-").toFile()
    return object : TempSyncEnv {
        override val context: PlatformStorageContext = PlatformStorageContext(dir)
        override val driver: SQLiteDriver = BundledSQLiteDriver()
        override fun cleanup() {
            dir.deleteRecursively()
        }
    }
}
