package fit.daft.sync

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import fit.daft.sync.phonelink.KeystoreIdentity
import fit.daft.sync.phonelink.LocalNetworkAccess
import fit.daft.sync.phonelink.PrivateNetwork
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPhoneLinkTest {

    @Test
    fun privateNetworkValidatesRangesAndChooseLimit() {
        assertTrue(PrivateNetwork.isPrivateIPv4("10.0.0.5"))
        assertTrue(PrivateNetwork.isPrivateIPv4("172.16.4.1"))
        assertTrue(PrivateNetwork.isPrivateIPv4("192.168.1.42"))
        assertFalse(PrivateNetwork.isPrivateIPv4("127.0.0.1"))
        assertFalse(PrivateNetwork.isPrivateIPv4("8.8.8.8"))
        assertFalse(PrivateNetwork.isPrivateIPv4("192.168.01.1"))

        assertTrue(PrivateNetwork.isTailnetIPv4("100.64.0.1"))
        assertTrue(PrivateNetwork.isTailnetIPv4("100.127.255.254"))
        assertFalse(PrivateNetwork.isTailnetIPv4("100.63.0.1"))
        assertFalse(PrivateNetwork.isTailnetIPv4("100.128.0.1"))

        assertEquals(
            listOf("192.168.1.10", "100.64.1.2"),
            PrivateNetwork.choose(listOf("192.168.1.10", "10.0.0.2"), listOf("100.64.1.2", "100.64.1.3")),
        )
        assertEquals(
            listOf("192.168.1.10", "10.0.0.2"),
            PrivateNetwork.choose(listOf("192.168.1.10", "10.0.0.2", "172.16.0.5"), emptyList()),
        )
    }

    @Test
    fun localNetworkAccessGatingMatrixMatchesApi37Rules() {
        assertEquals(
            LocalNetworkAccess.Need.NOTHING,
            LocalNetworkAccess.need(deviceSdk = 35, targetSdk = 35, requestedPermissions = null, granted = false),
        )
        assertEquals(
            LocalNetworkAccess.Need.NOTHING,
            LocalNetworkAccess.need(deviceSdk = 37, targetSdk = 36, requestedPermissions = null, granted = false),
        )
        assertEquals(
            LocalNetworkAccess.Need.UNDECLARED,
            LocalNetworkAccess.need(deviceSdk = 37, targetSdk = 37, requestedPermissions = emptyArray(), granted = false),
        )
        assertEquals(
            LocalNetworkAccess.Need.ASK,
            LocalNetworkAccess.need(
                deviceSdk = 37,
                targetSdk = 37,
                requestedPermissions = arrayOf(LocalNetworkAccess.PERMISSION),
                granted = false,
            ),
        )
        assertEquals(
            LocalNetworkAccess.Need.NOTHING,
            LocalNetworkAccess.need(
                deviceSdk = 37,
                targetSdk = 37,
                requestedPermissions = arrayOf(LocalNetworkAccess.PERMISSION),
                granted = true,
            ),
        )
    }

    @Test
    fun keystoreAliasMatchesLegacyJavaClass() {
        assertEquals("daftfit.phonelink.tls.v1", KeystoreIdentity.ALIAS)
        assertEquals("AndroidKeyStore", KeystoreIdentity.KEYSTORE)
    }

    @Test
    fun shareOutboxEnqueuesBacksOffRestsAndClearsOnSuccess() = runTest {
        SyncRoomSuites.shareOutboxEnqueuesBacksOffRestsAndClearsOnSuccess()
    }

    @Test
    fun sharePostsAndCirclesRedactBeforePublish() = runTest {
        SyncRoomSuites.sharePostsAndCirclesRedactBeforePublish()
    }

    @Test
    fun liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd() = runTest {
        // the relay client reads on its own threads: real time, or its answer always comes "too late"
        withContext(Dispatchers.Default) { SyncRoomSuites.liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd() }
    }

    @Test
    fun replicaConflictDetectionAndForgetLeaveRiderDbIntact() = runTest {
        SyncRoomSuites.replicaConflictDetectionAndForgetLeaveRiderDbIntact()
    }

    @Test
    fun scheduledBackupCoordinatorWritesDecryptableDaftbackup() = runTest {
        SyncRoomSuites.scheduledBackupCoordinatorWritesDecryptableDaftbackup()
    }
}
