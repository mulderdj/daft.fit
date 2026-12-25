package fit.daft.storage

import fit.daft.storage.backup.RiderBackupData
import fit.daft.storage.db.DaftStorageException
import fit.daft.storage.db.DaftStore
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.ReplicaRecordEntity
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.db.RoomKeyValueStore
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.training.model.Bike
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.Shoe
import fit.daft.training.model.WellnessDay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

object StorageDatabaseSuite {
    suspend fun perRiderIsolationAndReplicaCleanDrop() {
        val env = createTempStorageEnv("isolation")
        val riders = RiderDatabaseManager(env.context, env.driver)
        val replicas = ReplicaDatabaseManager(env.context, env.driver)
        try {
            assertEquals("store.db", riders.fileNameFor("default"))
            assertEquals("store_rider-2.db", riders.fileNameFor("rider-2"))
            assertEquals("replica_phone_abc.db", replicas.fileNameFor("phone/abc"))

            val r1 = riders.store("default")
            val r2 = riders.store("rider-2")
            r1.put(DaftStore.STORE_RIDE_SUMMARIES, buildJsonObject { put("id", "ride-a"); put("day", "2026-04-01") })
            r2.put(DaftStore.STORE_RIDE_SUMMARIES, buildJsonObject { put("id", "ride-b"); put("day", "2026-04-02") })

            assertEquals(listOf("ride-a"), r1.read(DaftStore.STORE_RIDE_SUMMARIES).map { it["id"]!!.jsonPrimitive.content })
            assertEquals(listOf("ride-b"), r2.read(DaftStore.STORE_RIDE_SUMMARIES).map { it["id"]!!.jsonPrimitive.content })

            // Separate replica DB for paired phone
            val repDb = replicas.open("phone-1")
            repDb.replicaDao().putRecord(ReplicaRecordEntity(scope = "rides", recordId = "x1", seq = 1L, payloadJson = "{}"))
            assertNotNull(repDb.replicaDao().getRecord("rides", "x1"))
            assertTrue(replicas.exists("phone-1"))

            // Forgetting phone deletes its DB file cleanly without touching rider tables
            assertTrue(replicas.forget("phone-1"))
            assertFalse(replicas.exists("phone-1"))
            assertEquals(1, r1.read(DaftStore.STORE_RIDE_SUMMARIES).size)
            assertEquals(1, r2.read(DaftStore.STORE_RIDE_SUMMARIES).size)
        } finally {
            replicas.closeAll()
            riders.closeAll()
            env.cleanup()
        }
    }

    suspend fun strictReadThrowsWhenClosed() {
        val env = createTempStorageEnv("strict-read")
        val riders = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = riders.store("default")
            store.close()
            assertFailsWith<DaftStorageException> {
                store.read(DaftStore.STORE_RIDE_SUMMARIES)
            }
        } finally {
            riders.closeAll()
            env.cleanup()
        }
    }

    suspend fun atomicRestoreRollsBackOnMidTransactionFailure() {
        val env = createTempStorageEnv("rollback")
        val riders = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = riders.store("default")
            val kv = InMemoryVaultKeyValue()
            kv.setItem("auuki", "original-settings")
            store.put(DaftStore.STORE_RIDE_SUMMARIES, buildJsonObject { put("id", "keep-me"); put("day", "2026-04-01") })

            val incoming = buildJsonObject {
                put("v", 1)
                put("local", buildJsonObject { put("auuki", "new-settings") })
                put(
                    "idb",
                    buildJsonObject {
                        put(
                            DaftStore.STORE_RIDE_SUMMARIES,
                            kotlinx.serialization.json.buildJsonArray {
                                add(buildJsonObject { put("id", "replaced"); put("day", "2026-04-09") })
                            },
                        )
                    },
                )
            }

            assertFailsWith<IllegalStateException> {
                RiderBackupData.applyRider(
                    payload = incoming,
                    local = kv,
                    store = store,
                    riderId = "default",
                    onBeforeCommit = { throw IllegalStateException("simulated crash mid-transaction") },
                )
            }

            // Both DB and local KV remain completely intact
            val rows = store.read(DaftStore.STORE_RIDE_SUMMARIES)
            assertEquals(1, rows.size)
            assertEquals("keep-me", rows[0]["id"]!!.jsonPrimitive.content)
            assertEquals("original-settings", kv.getItem("auuki"))
        } finally {
            riders.closeAll()
            env.cleanup()
        }
    }

    suspend fun trimActivityBlobsPreservesRideSummaries() {
        val env = createTempStorageEnv("trim")
        val riders = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = riders.store("default")
            for (i in 1..4) {
                store.put(
                    DaftStore.STORE_ACTIVITY,
                    buildJsonObject {
                        put("id", "r$i")
                        put("createdAt", i * 1000L)
                    },
                    fitBlob = ByteArray(16) { i.toByte() },
                )
                store.put(
                    DaftStore.STORE_RIDE_SUMMARIES,
                    buildJsonObject {
                        put("id", "r$i")
                        put("day", "2026-04-0$i")
                    },
                )
            }

            // Files from Garmin don't count and are never dropped.
            store.put(DaftStore.STORE_ACTIVITY, buildJsonObject { put("id", "garmin-1"); put("source", "garmin-fit"); put("createdAt", 1L) }, fitBlob = ByteArray(8))
            assertEquals(DaftStore.FileUsage(recorded = 4, recordedBytes = 64, downloaded = 1, downloadedBytes = 8), store.fileUsage())

            val dropped = store.trimActivityBlobs(keepLatest = 2)
            assertEquals(2, dropped)
            assertEquals(setOf("r3", "r4", "garmin-1"), store.read(DaftStore.STORE_ACTIVITY).map { it["id"]!!.jsonPrimitive.content }.toSet())
            // Summaries are NEVER trimmed
            assertEquals(setOf("r1", "r2", "r3", "r4"), store.read(DaftStore.STORE_RIDE_SUMMARIES).map { it["id"]!!.jsonPrimitive.content }.toSet())
        } finally {
            riders.closeAll()
            env.cleanup()
        }
    }

    suspend fun trainingHistoryRepositoryAndKvAdaptersRoundTrip() {
        val env = createTempStorageEnv("adapters")
        val riders = RiderDatabaseManager(env.context, env.driver)
        try {
            val store = riders.store("default")
            val repo = RoomTrainingHistoryRepository(store)
            val kv = RoomKeyValueStore(store) { 1234L }

            repo.saveSummary(RideSummary(id = "sum-1", day = "2026-04-10", duration = 1800.0, tss = 45.0))
            repo.saveExternalRide(RideSummary(id = "ext-1", day = "2026-04-11", source = "garmin"))
            repo.ignoreExternalId("ext-ignored")
            repo.setRideHidden("sum-1", true)
            repo.savePlanEntry(PlanEntry(id = "p-1", day = "2026-04-12"))
            repo.upsertWellnessDay(WellnessDay(day = "2026-04-10", rhr = 50.0, hrv = 65.0))
            repo.saveBike(Bike(id = "b-1", name = "Road"))
            repo.saveShoe(Shoe(id = "s-1", name = "Daily"))

            assertEquals(1, repo.ownSummaries().size)
            assertEquals(1, repo.externalRides().size)
            assertEquals(setOf("ext-ignored"), repo.ignoredExternalIds())
            assertEquals(setOf("sum-1"), repo.hiddenRideIds())
            assertEquals(1, repo.planEntries().size)
            assertEquals(1, repo.wellnessDays().size)
            assertEquals(1, repo.bikes().size)
            assertEquals(1, repo.shoes().size)

            repo.setRideHidden("sum-1", false)
            assertTrue(repo.hiddenRideIds().isEmpty())

            // a small activity is hidden until the rider shows it, also after the next sync stores it again
            val small = RideSummary(id = "healthconnect-1", day = "2026-04-11", source = "healthconnect", duration = 900.0, distance = 300.0)
            suspend fun hidden() = repo.externalRides().first { it.id == small.id }.hidden
            repo.saveExternalRide(small)
            assertTrue(hidden())
            repo.setRideHidden(small.id, false)
            repo.saveExternalRide(small)
            assertTrue(!hidden())
            repo.setRideHidden(small.id, true)
            assertTrue(hidden())

            kv.putString("auuki", """{"ftp":260}""")
            assertEquals("""{"ftp":260}""", kv.getString("auuki"))
            kv.remove("auuki")
            assertNull(kv.getString("auuki"))
        } finally {
            riders.closeAll()
            env.cleanup()
        }
    }
}
