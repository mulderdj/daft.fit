package fit.daft.sync

import android.content.Context
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.PlatformStorageContext

actual fun createTempSyncEnv(prefix: String): TempSyncEnv {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    val dbDir = ctx.getDatabasePath("placeholder.db").parentFile
    return object : TempSyncEnv {
        override val context: PlatformStorageContext = PlatformStorageContext(ctx)
        override val driver: SQLiteDriver = AndroidSQLiteDriver()
        override fun cleanup() {
            dbDir?.listFiles()?.forEach { f ->
                if (f.name.startsWith("store") || f.name.startsWith("replica")) f.delete()
            }
        }
    }
}
