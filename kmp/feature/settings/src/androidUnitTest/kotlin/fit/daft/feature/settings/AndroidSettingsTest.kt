package fit.daft.feature.settings

import android.content.Context
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidSettingsTest {
    private fun withTempStorage(block: suspend (RiderDatabaseManager, ReplicaDatabaseManager) -> Unit) = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val storageCtx = PlatformStorageContext(ctx)
        val driver = AndroidSQLiteDriver()
        val riderMgr = RiderDatabaseManager(storageCtx, driver = driver)
        val replicaMgr = ReplicaDatabaseManager(storageCtx, driver = driver)
        try {
            block(riderMgr, replicaMgr)
        } finally {
            replicaMgr.closeAll()
            riderMgr.closeAll()
            riderMgr.deleteRider("default")
        }
    }

    private class InMemoryAiGrantStore : AiAccessGrantStore {
        override val isAvailable: Boolean = true
        private val items = LinkedHashMap<String, AiAccessGrant>()
        override fun list(rider: String): List<AiAccessGrant> = items.values.toList()
        override fun create(name: String, scopes: List<String>, rider: String): CreatedAiAccessGrant {
            val g = AiAccessGrant(id = "g_${items.size + 1}", name = name, scopes = scopes, createdAt = 1000L)
            items[g.id] = g
            return CreatedAiAccessGrant(grant = g, oneTimeToken = "dft_android_test_token_${g.id}")
        }
        override fun revoke(id: String, rider: String): Boolean = items.remove(id) != null
    }

    @Test
    fun recoverAccountAndQuarantine() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runRecoverAccountAndQuarantineTest(rm.store("default"), rep)
    }

    @Test
    fun forgetPhoneDeletesReplicaOnly() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runForgetPhoneDeletesReplicaOnlyTest(rm.store("default"), rep)
    }

    @Test
    fun signRequestRejectsTamperedClaim() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runSignRequestRejectsTamperedClaimTest(rm.store("default"), rep)
    }

    @Test
    fun connectorCredentialsNoPlaintextLeak() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runConnectorCredentialsNoPlaintextLeakTest(rm.store("default"), rep)
    }

    @Test
    fun aiGrantOneTimeRevealAndRevoke() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runAiGrantOneTimeRevealAndRevokeTest(rm.store("default"), rep, InMemoryAiGrantStore())
    }

    @Test
    fun gearCrudAndLocaleSwitch() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runGearCrudAndLocaleSwitchTest(rm.store("default"), rep)
    }

    @Test
    fun mapSettingsPersist() = withTempStorage { rm, rep ->
        SettingsControllerSuites.runMapSettingsPersistTest(rm.store("default"), rep)
    }
}
