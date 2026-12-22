package fit.daft.feature.settings

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import fit.daft.ai.bridge.AiGrants
import fit.daft.storage.db.PlatformStorageContext
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.RiderDatabaseManager
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertNull

class DesktopSettingsTest {
    private fun withTempStorage(block: suspend (RiderDatabaseManager, ReplicaDatabaseManager, java.io.File) -> Unit) = runTest {
        val dir = Files.createTempDirectory("daft-settings-desktop-").toFile()
        val ctx = PlatformStorageContext(dir)
        val driver = BundledSQLiteDriver()
        val riderMgr = RiderDatabaseManager(ctx, driver = driver)
        val replicaMgr = ReplicaDatabaseManager(ctx, driver = driver)
        try {
            block(riderMgr, replicaMgr, dir)
        } finally {
            replicaMgr.closeAll()
            riderMgr.closeAll()
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoverAccountAndQuarantine() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runRecoverAccountAndQuarantineTest(rm.store("default"), rep)
    }

    @Test
    fun forgetPhoneDeletesReplicaOnly() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runForgetPhoneDeletesReplicaOnlyTest(rm.store("default"), rep)
    }

    @Test
    fun signRequestRejectsTamperedClaim() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runSignRequestRejectsTamperedClaimTest(rm.store("default"), rep)
    }

    @Test
    fun connectorCredentialsNoPlaintextLeak() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runConnectorCredentialsNoPlaintextLeakTest(rm.store("default"), rep)
    }

    @Test
    fun aiGrantOneTimeRevealAndRevokeRealDisk() = withTempStorage { rm, rep, dir ->
        val grantsFile = dir.toPath().resolve("ai-access.json")
        val realGrants = AiGrants(grantsFile)
        val adapter = DesktopAiAccessGrantStore(realGrants)
        SettingsControllerSuites.runAiGrantOneTimeRevealAndRevokeTest(rm.store("default"), rep, adapter)
        assertNull(realGrants.check("dft_invalid_token_after_revoke"))
    }

    @Test
    fun gearCrudAndLocaleSwitch() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runGearCrudAndLocaleSwitchTest(rm.store("default"), rep)
    }

    @Test
    fun mapSettingsPersist() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runMapSettingsPersistTest(rm.store("default"), rep)
    }

    @Test
    fun syncOutlivesScreenScope() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runSyncOutlivesScreenScopeTest(rm.store("default"), rep)
    }

    @Test
    fun syncNowSavesTypedKeyFirst() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runSyncNowSavesTypedKeyFirstTest(rm.store("default"), rep)
    }

    @Test
    fun voiceCoachAndPowerMatchLink() = withTempStorage { rm, rep, _ ->
        SettingsControllerSuites.runVoiceCoachAndPowerMatchLinkTest(rm.store("default"), rep)
    }
}
