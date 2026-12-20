package fit.daft.sync

import androidx.sqlite.SQLiteDriver
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.vault.PlatformSealer

interface TempSyncEnv {
    val context: PlatformStorageContext
    val driver: SQLiteDriver
    fun cleanup()
}

expect fun createTempSyncEnv(prefix: String): TempSyncEnv

internal class FakeTestSealer(override val kind: String = "test-sealer") : PlatformSealer {
    var shouldFailSeal = false
    var shouldFailOpen = false
    var corruptRoundTrip = false

    override suspend fun isAvailable(): Boolean = true

    override suspend fun seal(plaintext: String): String {
        if (shouldFailSeal) throw IllegalStateException("seal failed")
        if (corruptRoundTrip) return "corrupted"
        return fit.daft.protocol.crypto.ByteEncoding.bytesToBase64(plaintext.encodeToByteArray())
    }

    override suspend fun open(data: String): String {
        if (shouldFailOpen) throw IllegalStateException("open failed")
        return fit.daft.protocol.crypto.ByteEncoding.base64ToBytes(data).decodeToString()
    }
}
