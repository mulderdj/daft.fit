package fit.daft.storage

import android.content.Context
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.PlatformStorageContext

actual fun loadStorageFixtureBytes(fileName: String): ByteArray {
    val cwd = java.io.File(System.getProperty("user.dir") ?: ".")
    val dir = generateSequence(cwd) { it.parentFile }
        .map { java.io.File(it, "test-fixtures") }
        .firstOrNull { it.isDirectory }
        ?: error("Could not locate kmp/test-fixtures/ starting from $cwd")
    return java.io.File(dir, fileName).readBytes()
}

actual fun loadStorageFixtureText(fileName: String): String =
    loadStorageFixtureBytes(fileName).decodeToString()

actual fun createTempStorageEnv(prefix: String): TempStorageEnv {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val dbDir = ctx.getDatabasePath("placeholder.db").parentFile
    return object : TempStorageEnv {
        override val context: PlatformStorageContext = PlatformStorageContext(ctx)
        override val driver: SQLiteDriver = AndroidSQLiteDriver()
        override fun cleanup() {
            dbDir?.listFiles()?.forEach { f ->
                if (f.name.startsWith("store") || f.name.startsWith("replica")) f.delete()
            }
        }
    }
}
