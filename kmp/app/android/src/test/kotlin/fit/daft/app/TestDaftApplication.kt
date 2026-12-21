package fit.daft.app

import androidx.sqlite.driver.AndroidSQLiteDriver
import fit.daft.storage.vault.PlatformSealer
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Reversible stand-in for the Android Keystore sealer (Robolectric has no Keystore). */
@OptIn(ExperimentalEncodingApi::class)
class HostTestSealer : PlatformSealer {
    override val kind: String = "host-test"
    override suspend fun isAvailable(): Boolean = true
    override suspend fun seal(plaintext: String): String {
        val raw = plaintext.encodeToByteArray()
        return "T:" + Base64.encode(ByteArray(raw.size) { i -> (raw[i].toInt() xor 0x33).toByte() })
    }
    override suspend fun open(data: String): String {
        val d = Base64.decode(data.removePrefix("T:"))
        return ByteArray(d.size) { i -> (d[i].toInt() xor 0x33).toByte() }.decodeToString()
    }
}

/**
 * Robolectric runs Android AARs on the host JVM; sqlite-bundled's AAR only ships bionic .so files,
 * so host tests use AndroidSQLiteDriver. Everything else is the real Android shell.
 */
class TestDaftApplication : DaftApplication() {
    override fun createServices(): AndroidPlatformServices = AndroidPlatformServices(
        context = this,
        sqliteDriver = AndroidSQLiteDriver(),
        sealerProvider = { listOf(HostTestSealer()) },
    )
}
