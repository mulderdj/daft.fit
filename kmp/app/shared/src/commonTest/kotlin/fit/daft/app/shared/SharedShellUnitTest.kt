package fit.daft.app.shared

import fit.daft.storage.vault.InMemoryVaultKeyValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SharedShellUnitTest {
    @Test
    fun riderScopedVaultMatchesWebKeyLayout() {
        val base = InMemoryVaultKeyValue()
        val def = RiderScopedVaultKeyValue(base, "default")
        val r2 = RiderScopedVaultKeyValue(base, "r2")
        def.setItem("k", "d")
        r2.setItem("k", "two")
        assertEquals("d", base.getItem("k"))
        assertEquals("two", base.getItem("rider:r2:k"))
        assertEquals(listOf("k"), def.keys())
        assertEquals(listOf("k"), r2.keys())
        r2.removeItem("k")
        assertNull(r2.getItem("k"))
        assertEquals("d", def.getItem("k"))
    }

    @Test
    fun phoneDataFingerprintMatchesJs() {
        // Expected values computed with fingerprint() from src/daft-backend/phone-data.js.
        assertEquals("33niihzj4ux45", StorePhoneDataSource.fingerprint(""))
        assertEquals("147uiiadak1", StorePhoneDataSource.fingerprint("{\"a\":1}"))
        assertEquals("11rnk7rhe9c", StorePhoneDataSource.fingerprint("Rit é \uD83D\uDEB4"))
    }

    @Test
    fun riderRegistryKeepsWebShape() {
        val kv = InMemoryVaultKeyValue()
        val reg = RiderRegistry(kv)
        assertEquals("default", reg.current())
        reg.setCurrent("r2")
        assertEquals(listOf("default", "r2"), reg.ids())
        assertEquals("r2", RiderRegistry(kv).current())
    }
}
