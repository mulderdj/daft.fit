package fit.daft.app.shared

import fit.daft.feature.ride.RideIntent
import fit.daft.protocol.Circles
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.DaftStore
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Boots the real AppContainer over Room KMP + BundledSQLiteDriver (no fakes below the platform edge). */
class AppContainerTest {
    private lateinit var dir: File
    private lateinit var services: TestPlatformServices
    private lateinit var container: AppContainer

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("daft-app-shared-").toFile()
        services = TestPlatformServices(dir)
        container = AppContainer(services)
    }

    @After
    fun tearDown() {
        container.close()
        dir.deleteRecursively()
    }

    private fun planEntry(id: String) = buildJsonObject {
        put("id", JsonPrimitive(id))
        put("date", JsonPrimitive("2026-12-21"))
        put("name", JsonPrimitive("Probe $id"))
    }

    @Test
    fun bootsDefaultRiderOverRoomWithSealedIdentity() = runBlocking {
        val rider = container.boot()
        assertEquals("default", rider.riderId)
        assertTrue(File(dir, "db/store.db").exists(), "default rider uses legacy store.db")
        val pubkey = assertNotNull(rider.identity.publicKey(), "identity created on first boot")
        assertTrue(pubkey.matches(Regex("^[0-9a-f]{64}$")))
        // The stored identity record is sealed, never a plaintext secret.
        val raw = assertNotNull(services.vaultStorage.getItem("daftfit:nostr:identity.v1"))
        val hex = rider.identity.ensureIdentity().secretKeyHex
        assertFalse(raw.contains(hex), "identity must be sealed at rest")
        assertSame(rider, container.rider.value)
        assertEquals("default", container.riders.current())
    }

    @Test
    fun switchingRidersSwapsDatabasesWithZeroDataBleed() = runBlocking {
        val first = container.boot()
        first.store.kvPut("probe", "default-only")
        first.store.put(DaftStore.STORE_PLAN, planEntry("p-default"))
        first.vault.setItem("share:probe", "default-vault")
        val defaultPk = assertNotNull(first.identity.publicKey())

        val second = container.switchRider("r2")
        assertEquals("r2", second.riderId)
        assertFalse(first.scope.isActive, "previous rider graph is closed")
        assertTrue(File(dir, "db/store_r2.db").exists())
        assertNull(second.store.kvGet("probe"))
        assertTrue(second.store.getAll(DaftStore.STORE_PLAN).isEmpty())
        assertNull(second.vault.getItem("share:probe"))
        val secondPk = assertNotNull(second.identity.publicKey())
        assertNotEquals(defaultPk, secondPk, "each rider has its own identity")
        assertTrue(services.vaultStorage.keys().any { it.startsWith("rider:r2:") })

        second.store.kvPut("probe", "r2-only")
        second.store.put(DaftStore.STORE_PLAN, planEntry("p-r2"))
        second.vault.setItem("share:probe", "r2-vault")

        val back = container.switchRider("default")
        assertEquals("default-only", back.store.kvGet("probe"))
        assertEquals(listOf("p-default"), back.store.getAll(DaftStore.STORE_PLAN).map { (it["id"] as JsonPrimitive).content })
        assertEquals("default-vault", back.vault.getItem("share:probe"))
        assertEquals(defaultPk, back.identity.publicKey())
        // The default rider never sees prefixed keys of other riders.
        assertTrue(back.vault.keys().none { it.startsWith("rider:") })
        assertEquals(listOf("default", "r2"), container.riders.ids())
    }

    @Test
    fun deepLinkOpensPreviewWithoutMutatingStores() = runBlocking {
        val rider = container.boot()
        val owner = Nip01.generateIdentity()
        val link = Circles.circleInviteUrl(
            circle = "1234567890abcdef1234567890abcdef",
            owner = owner.pubkey,
            name = "Summit Crew",
            code = "abcdef1234567890abcdef1234567890",
            mutual = true,
            relays = listOf("wss://relay.example"),
        )
        val kvBefore = rider.store.kvAll()
        val vaultBefore = services.vaultStorage.keys().associateWith { services.vaultStorage.getItem(it) }

        container.handleDeepLink(link)

        assertTrue(rider.social.state.value.pendingDeepLink is DeepLinkPreview.Circle)
        assertNotNull(container.pendingDeepLinks.peek(DeepLinkKind.CIRCLE))
        assertTrue(rider.circles.list().isEmpty(), "no circle joined without confirmation")
        assertEquals(kvBefore, rider.store.kvAll())
        assertEquals(vaultBefore, services.vaultStorage.keys().associateWith { services.vaultStorage.getItem(it) })
    }

    @Test
    fun rideBeaconStartsOffAndStopsWhenRideEnds() = runBlocking {
        val rider = container.boot()
        assertFalse(rider.ride.state.value.liveBeaconActive)
        assertFalse(rider.beaconBridge.active.value)
        assertFalse(rider.liveBeacon.isActive)

        rider.circles.createCircle("Crew")
        rider.ride.handleIntent(RideIntent.Start)
        assertFalse(rider.beaconBridge.active.value, "beacon stays OFF when a ride starts")
        rider.ride.handleIntent(RideIntent.SetLiveBeacon(true))
        assertTrue(rider.beaconBridge.active.value)
        assertTrue(rider.liveBeacon.isActive)

        rider.ride.handleIntent(RideIntent.DiscardRide)
        withTimeout(5_000) { while (rider.beaconBridge.active.value) delay(10) }
        assertFalse(rider.liveBeacon.isActive, "beacon auto-stops at ride end")

        // Next ride starts OFF again.
        rider.ride.handleIntent(RideIntent.Start)
        assertFalse(rider.beaconBridge.active.value)
        rider.ride.handleIntent(RideIntent.DiscardRide)
    }

    @Test
    fun routesIncomingFilesByExtension() {
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("ride.FIT"))
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("a.gpx"))
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("a.tcx"))
        assertEquals(ImportTarget.WORKOUT, AppContainer.importTargetOf("w.zwo"))
        assertEquals(ImportTarget.UNSUPPORTED, AppContainer.importTargetOf("notes.txt"))
    }

    @Test
    fun backgroundJobsRunForActiveRider() = runBlocking {
        container.boot()
        val result = container.runBackgroundJobs("timer")
        assertTrue(result.ran, "background run: $result")
        assertTrue(result.jobs.any { it.name == "backup" })
    }
}
