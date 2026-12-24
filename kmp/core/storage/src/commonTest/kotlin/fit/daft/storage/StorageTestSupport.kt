package fit.daft.storage

import androidx.sqlite.SQLiteDriver
import fit.daft.storage.db.PlatformStorageContext

interface TempStorageEnv {
    val context: PlatformStorageContext
    val driver: SQLiteDriver
    fun cleanup()
}

expect fun loadStorageFixtureBytes(fileName: String): ByteArray
expect fun loadStorageFixtureText(fileName: String): String
expect fun createTempStorageEnv(prefix: String): TempStorageEnv
