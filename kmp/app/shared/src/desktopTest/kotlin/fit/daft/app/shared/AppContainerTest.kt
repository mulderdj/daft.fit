package fit.daft.app.shared

import kotlinx.serialization.json.JsonObject
import kotlin.test.assertContentEquals
import kotlinx.serialization.json.jsonPrimitive
import fit.daft.training.fit.FitRecords
import fit.daft.domain.model.ActivityKind
import fit.daft.training.model.SimpleWorkoutMeta
import fit.daft.training.model.SimpleWorkoutInterval
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.PlanEntry
import fit.daft.sync.background.NotifyStore
import fit.daft.sync.background.NotifySettings
import fit.daft.sync.background.BackgroundJobRunner
import fit.daft.domain.powermatch.PowerMatchPrefs
import fit.daft.feature.ride.RideController
import fit.daft.feature.ride.RideIntent
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.settings.SettingsIntent
import fit.daft.protocol.Circles
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.db.DaftStore
import fit.daft.sync.deeplink.DeepLinkKind
import fit.daft.sync.deeplink.DeepLinkPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

        rider.circles.create("Crew")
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
    fun beaconStartedBeforeTheRideStaysOnWithTheCircleChosen() = runBlocking {
        val rider = container.boot()
        rider.circles.create("Crew")
        rider.circles.create("Family")
        rider.ride.handleIntent(RideIntent.RefreshBeaconChoices)
        val state = { rider.ride.state.value }
        assertEquals(setOf("Crew", "Family"), state().beaconCircles.map { it.name }.toSet())
        assertFalse(state().hasPrivateArea)

        val family = state().beaconCircles.first { it.name == "Family" }
        rider.ride.handleIntent(RideIntent.SetLiveBeacon(true, family.id))
        assertEquals("Family", state().beaconCircleName)
        rider.ride.handleIntent(RideIntent.Start)
        assertTrue(rider.liveBeacon.isActive, "the rider chose to share this ride before starting it")
        assertTrue(state().liveBeaconActive)

        rider.ride.handleIntent(RideIntent.DiscardRide)
        assertFalse(rider.liveBeacon.isActive)
        assertEquals(null, state().beaconCircleName)
    }

    @Test
    fun activityTypeIsKeptLockedWhileRidingAndSaved() = runBlocking {
        val rider = container.boot()
        rider.ride.handleIntent(RideIntent.SetActivityKind(ActivityKind.RUN_INDOOR))
        assertEquals("run-indoor", rider.kvStore.getString("activityKind"))
        rider.ride.handleIntent(RideIntent.Start)
        rider.ride.handleIntent(RideIntent.SetActivityKind(ActivityKind.RIDE_OUTDOOR))
        assertEquals(ActivityKind.RUN_INDOOR, rider.ride.state.value.activityKind, "fixed while it runs")
        repeat(3) { rider.ride.tickOneSecond() }

        val id = assertNotNull(rider.ride.finishAndSave())
        val summary = rider.store.getAll(DaftStore.STORE_RIDE_SUMMARIES).first { it["id"]?.jsonPrimitive?.content == id }
        assertEquals("running", summary["sport"]?.jsonPrimitive?.content)
        val fit = FitRecords.readRide(assertNotNull(rider.store.getActivityFitBlob(id)))
        assertEquals("running", fit.sport)
    }

    @Test
    fun routesIncomingFilesByExtension() {
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("ride.FIT"))
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("a.gpx"))
        assertEquals(ImportTarget.ACTIVITY, AppContainer.importTargetOf("a.tcx"))
        assertEquals(ImportTarget.WORKOUT, AppContainer.importTargetOf("w.zwo"))
        assertEquals(ImportTarget.WORKOUT, AppContainer.importTargetOf("w.ERG"))
        assertEquals(ImportTarget.WORKOUT, AppContainer.importTargetOf("w.mrc"))
        assertEquals(ImportTarget.WORKOUT, AppContainer.importTargetOf("intervals.txt"))
        assertEquals(ImportTarget.UNSUPPORTED, AppContainer.importTargetOf("notes.pdf"))
    }

    @Test
    fun backgroundJobsRunForActiveRider() = runBlocking {
        container.boot()
        val result = container.runBackgroundJobs("timer")
        assertTrue(result.ran, "background run: $result")
        assertTrue(result.jobs.any { it.name == "backup" })
    }

    @Test
    fun settingsPowerMatchToggleFlipsRideAndSharesOneKey() = runBlocking {
        val rider = container.boot()
        assertFalse(rider.ride.state.value.powerMatchEnabled, "off by default, as in the web app")
        assertFalse(rider.settings.state.value.rideBehaviour.powerMatchEnabled)

        val on = rider.settings.state.value.rideBehaviour.copy(powerMatchEnabled = true)
        rider.settings.handle(SettingsIntent.UpdateRideBehaviour(on))
        withTimeout(5_000) { while (!rider.ride.state.value.powerMatchEnabled) delay(10) }
        assertEquals("true", rider.kvStore.getString(PowerMatchPrefs.KV_KEY))
        assertEquals(PowerMatchPrefs.KV_KEY, SettingsController.POWER_MATCH_KV_KEY)
        assertEquals(PowerMatchPrefs.KV_KEY, RideController.POWER_MATCH_KV_KEY)

        rider.settings.handle(SettingsIntent.UpdateRideBehaviour(on.copy(powerMatchEnabled = false)))
        withTimeout(5_000) { while (rider.ride.state.value.powerMatchEnabled) delay(10) }
        assertEquals("false", rider.kvStore.getString(PowerMatchPrefs.KV_KEY))

        // A fresh rider graph (e.g. after a restart) reads the same key back on both sides.
        rider.settings.handle(SettingsIntent.UpdateRideBehaviour(on))
        val again = container.switchRider("default-reopen").let { container.switchRider("default") }
        assertTrue(again.ride.state.value.powerMatchEnabled)
        assertTrue(again.settings.state.value.rideBehaviour.powerMatchEnabled)
    }

    @Test
    fun backupPassphraseIsNeverStoredAndAutoBackupSurvivesARestart() = runBlocking {
        val rider = container.boot()
        val secret = "correct horse battery"
        assertTrue(runCatching { container.setBackupPassphrase("elevenchars") }.isFailure, "a passphrase has 12 characters or more")

        assertFalse(rider.autoBackupPassphraseSet.value)
        container.setBackupPassphrase(secret)
        assertTrue(rider.autoBackupPassphraseSet.value)
        assertNotNull(container.backupNow())
        val file = assertNotNull(services.exportedBackup)
        assertTrue(container.importBackup(file, "wrong passphrase").isFailure)
        val fit = byteArrayOf(1, 2, 3, 4)
        rider.store.put(DaftStore.STORE_ACTIVITY, JsonObject(mapOf("id" to JsonPrimitive("own-1"))), fitBlob = fit)
        rider.store.kvPut(SettingsController.FTP_KV_KEY, "287")
        assertNotNull(container.backupNow())
        val full = assertNotNull(services.exportedBackup)
        rider.store.kvPut(SettingsController.FTP_KV_KEY, "111")
        rider.store.remove(DaftStore.STORE_ACTIVITY, "own-1")
        assertEquals("Backup restored.", container.importBackup(full, secret).getOrThrow())
        assertEquals("287", container.rider.value!!.store.kvGet(SettingsController.FTP_KV_KEY), "FTP is in the backup")
        assertContentEquals(fit, container.rider.value!!.store.getActivityFitBlob("own-1"), "the .fit is in the backup")

        // The restore opened the rider again.
        val reopened = assertNotNull(container.rider.value)
        assertTrue(reopened.autoBackupPassphraseSet.value)
        val again = container.switchRider("default")
        assertTrue(again.autoBackupPassphraseSet.value, "auto backup survives a new start of the rider")
        // Never persisted: no kv value, vault entry or Room kv row holds the passphrase.
        val vault = services.vaultStorage
        assertTrue(vault.keys().none { vault.getItem(it)?.contains(secret) == true })
        assertNull(again.store.kvGet("backup.passphrase"))
        assertTrue(File(dir, "db").walk().filter { it.isFile }.none { String(it.readBytes(), Charsets.ISO_8859_1).contains(secret) })

        val next = container.switchRider("second")
        assertFalse(next.autoBackupPassphraseSet.value, "a new rider graph starts without a passphrase")
    }

    @Test
    fun allSevenBackgroundJobsAreRegisteredAndTheReminderStaysWithItsRider() = runBlocking {
        val rider = container.boot()
        val run = container.runBackgroundJobs("android")
        assertTrue(run.ran, "run: $run")
        assertEquals(BackgroundJobRunner.JOBS, run.jobs.map { it.name })
        assertEquals(emptyList(), run.jobs.filter { it.skipped == "unregistered" }.map { it.name }, "0 unregistered jobs")
        // No backup passphrase this session: the backup job skips cleanly, it doesn't error.
        assertTrue(run.jobs.first { it.name == "backup" }.ok)

        val workout = SimpleWorkout(meta = SimpleWorkoutMeta(name = "Sweet spot"), intervals = listOf(SimpleWorkoutInterval(duration = 1800.0, power = 0.9)))
        rider.repo.savePlanEntry(PlanEntry(id = "today", day = rider.todayIso(), workout = workout))
        rider.notifyStore.setSettings(NotifySettings(reminderAt = "00:00"))
        container.runBackgroundJobs("reminder")
        container.runBackgroundJobs("reminder")
        val told = services.shownNotifications.single()
        assertEquals("Today: Sweet spot", told.title, "rendered in the rider's language")
        assertEquals("30 min · 41 TSS", told.body)
        assertEquals("plan", told.open)

        // A second rider has its own plan, switches and seen ledger: nothing of the first leaks in.
        val second = container.switchRider("second")
        second.notifyStore.setSettings(NotifySettings(reminderAt = "00:00"))
        val secondRun = container.runBackgroundJobs("reminder")
        assertTrue(secondRun.ran)
        assertEquals(1, services.shownNotifications.size)
        assertNotNull(services.vaultStorage.getItem(NotifyStore.SEEN_KEY), "default rider's ledger: bare key")
        assertNull(services.vaultStorage.getItem("rider:second:${NotifyStore.SEEN_KEY}"), "second rider told nothing")
        assertNotNull(services.vaultStorage.getItem("rider:second:${NotifyStore.SETTINGS_KEY}"))
        Unit
    }

    @Test
    fun notificationTapOpensAnInAppPageOnly() {
        container.openTarget("daftfit://circle?join=1")
        assertNull(container.openRequest.value)
        container.openTarget("challenges")
        assertEquals("challenges", container.consumeOpenRequest())
        assertEquals(DaftTabs.YOU, tabForTarget("challenges"))
        assertEquals(DaftTabs.SETTINGS, tabForTarget("settings/account"))
        assertEquals(YouView.CHALLENGES, youViewForTarget("challenges"))
        assertNull(youViewForTarget("settings/account"))
        assertNull(container.openRequest.value)
    }

    /** A read still in SQLite when its database closes takes the whole process down. */
    @Test
    fun closingAnAthleteWaitsForWhatStillReads() = runBlocking {
        repeat(25) { round ->
            val rider = container.reopenRider()
            repeat(8) { n -> rider.scope.launch { while (true) rider.store.kvGet("key-$round-$n") } }
            delay(20)
        }
        assertNull(container.reopenRider().store.kvGet("missing"))
    }
}
