package fit.daft.sync

import fit.daft.protocol.Circles
import fit.daft.protocol.LiveCircleInfo
import fit.daft.protocol.NostrEvent
import fit.daft.protocol.NostrEventTemplate
import fit.daft.protocol.PrivacyZone
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareEndpoints
import fit.daft.protocol.SharePrivacy
import fit.daft.protocol.crypto.Nip01
import fit.daft.storage.backup.BackupFileCodec
import fit.daft.storage.backup.BackupFolder
import fit.daft.storage.db.ReplicaDatabaseManager
import fit.daft.storage.db.RiderDatabaseManager
import fit.daft.storage.vault.InMemoryVaultKeyValue
import fit.daft.sync.background.ScheduledBackupCoordinator
import fit.daft.sync.beacon.LiveBeaconController
import fit.daft.sync.beacon.LiveBeaconSample
import fit.daft.sync.phonelink.PhoneQueue
import fit.daft.sync.phonelink.PhoneReplicaStore
import fit.daft.sync.relay.PublishResult
import fit.daft.sync.relay.RelaySocket
import fit.daft.sync.relay.RelaySocketFactory
import fit.daft.sync.relay.ShareOutbox
import fit.daft.sync.relay.SharingController
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.sync.social.SharePosts
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Shared Room/SQLite test suites invoked from both `DesktopSyncRoomTest` (BundledSQLiteDriver)
 * and `AndroidPhoneLinkTest` (Robolectric + AndroidSQLiteDriver).
 */
object SyncRoomSuites {

    private fun okSocketFactory(published: MutableList<String>): RelaySocketFactory =
        RelaySocketFactory { _, _ ->
            object : RelaySocket {
                private val inc = Channel<String>(Channel.UNLIMITED)
                override var isClosed: Boolean = false
                    private set

                override suspend fun send(text: String) {
                    val arr = Nip01.json.parseToJsonElement(text) as JsonArray
                    if ((arr[0] as JsonPrimitive).content == "EVENT") {
                        published.add(text)
                        val ev = Nip01.json.decodeFromJsonElement(NostrEvent.serializer(), arr[1])
                        inc.send("""["OK","${ev.id}",true,""]""")
                    }
                }

                override suspend fun receive(): String? = inc.receiveCatching().getOrNull()

                override suspend fun close() {
                    isClosed = true
                    inc.close()
                }
            }
        }

    suspend fun shareOutboxEnqueuesBacksOffRestsAndClearsOnSuccess() {
        val env = createTempSyncEnv("outbox")
        try {
            val dbMgr = RiderDatabaseManager(env.context, env.driver)
            val dao = dbMgr.open("default").syncOutboxDao()
            var now = 1_000_000L
            val outbox = ShareOutbox(dao = dao, clockMs = { now }, delayFn = {})
            val id = Nip01.generateIdentity()
            val ev = Nip01.finalizeEvent(
                NostrEventTemplate(kind = 1301, createdAt = 1_700_000_000L, tags = emptyList(), content = "ride"),
                id.secretKey,
            )

            outbox.enqueue(ev, listOf("wss://r1.example", "wss://r2.example"))
            // Dedup by id
            outbox.enqueue(ev, listOf("wss://r1.example", "wss://r2.example"))
            assertEquals(1, outbox.pending().size)

            // r1 rate-limits (SLOW cooldown), r2 gives final error (gaveUp)
            val first = outbox.flush { urls, _ ->
                urls.map { url ->
                    if (url == "wss://r1.example") {
                        PublishResult(url, ok = false, reason = "rate-limited: slow down")
                    } else {
                        PublishResult(url, ok = false, reason = "blocked: invalid")
                    }
                }
            }
            assertEquals(1, first.attempted)
            assertEquals(0, first.delivered)
            assertTrue(outbox.isRelayResting("wss://r1.example", now))
            assertEquals(1, outbox.pending().size)

            // Advance past cooldown + backoff and succeed on r1 -> entry cleared.
            now += ShareOutbox.SLOW_MS + ShareOutbox.BACKOFF_MS[1] + 1_000L
            val second = outbox.flush { urls, _ ->
                assertEquals(listOf("wss://r1.example"), urls)
                urls.map { PublishResult(it, ok = true) }
            }
            assertEquals(1, second.delivered)
            assertEquals(0, outbox.pending().size)
            dbMgr.closeAll()
        } finally {
            env.cleanup()
        }
    }

    suspend fun sharePostsAndCirclesRedactBeforePublish() {
        val env = createTempSyncEnv("social")
        try {
            val dbMgr = RiderDatabaseManager(env.context, env.driver)
            val dao = dbMgr.open("default").syncOutboxDao()
            val kv = InMemoryVaultKeyValue()
            val outbox = ShareOutbox(dao, delayFn = {})
            val id = Nip01.generateIdentity()
            val published = ArrayList<String>()

            val sharing = SharingController(
                storage = kv,
                outbox = outbox,
                getSecretKey = { id.secretKey.copyOf() },
                socketFactory = okSocketFactory(published),
            )
            sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example")))

            val base = SharePrivacy.defaultShareSettings()
            val publicCats = base.categories.public.copy(gps = false, hr = false, power = true)
            val circleCats = base.categories.circle.copy(gps = true, hr = true, power = true)
            val homeZone = PrivacyZone(lat = 48.8566, lon = 2.3522, radiusM = 500.0)
            val settings = base.copy(
                defaultAudience = "public",
                categories = base.categories.copy(public = publicCats, circle = circleCats),
                zones = listOf(homeZone),
                trimM = 300,
            )

            val ride = RideToShare(
                sport = "cycling",
                name = "Morning Loop",
                startMs = 1_700_000_000_000.0,
                durationS = 60.0,
                avgPowerW = 220.0,
                avgHrBpm = 148.0,
            )
            val samples = listOf(
                SampleToShare(t = 0.0, power = 200.0, heartRate = 140.0, lat = 48.8566, lon = 2.3522, distance = 10.0),
                SampleToShare(t = 1.0, power = 240.0, heartRate = 156.0, lat = 48.9000, lon = 2.4000, distance = 1500.0),
                SampleToShare(t = 2.0, power = 230.0, heartRate = 152.0, lat = 48.9100, lon = 2.4100, distance = 2500.0),
                SampleToShare(t = 3.0, power = 210.0, heartRate = 148.0, lat = 48.9200, lon = 2.4200, distance = 3500.0),
            )

            // Public post strips GPS and HR.
            val posts = SharePosts(sharing, kv)

            // Every part of the settings survives a restart (audience, all category switches, zones, trim).
            val saved = posts.setSettings(settings)
            val reread = SharePosts(sharing, kv).getSettings()
            assertEquals(saved, reread)
            assertEquals(true, reread.categories.circle.gps)
            assertEquals(listOf(homeZone), reread.zones)
            val pubOutcome = posts.sharePublic("r1", ride, samples)
            assertNotNull(pubOutcome)
            assertNull(pubOutcome.redacted.summary.avgHrBpm)
            assertTrue(pubOutcome.redacted.samples.all { it["lat"] == null && it["lon"] == null && it["heartRate"] == null })

            // Circle post keeps interior points outside privacy zone & trims, strips start (inside Home zone) and end.
            val circles = ShareCirclesManager(sharing, kv, { id.secretKey.copyOf() }, { id.pubkey }, { settings })
            val circle = circles.create("Morning Club")
            val redacted = circles.preview(circle.id, ride, samples)
            assertNotNull(redacted)
            assertNull(redacted.samples[0]["lat"])
            assertEquals(48.9, redacted.samples[1]["lat"])
            assertEquals(48.91, redacted.samples[2]["lat"])
            assertNull(redacted.samples[3]["lat"])
            circles.share(circle.id, "r1", ride, samples)

            assertEquals(2, published.size)
            sharing.close()
            dbMgr.closeAll()
        } finally {
            env.cleanup()
        }
    }

    suspend fun liveBeaconDefaultsOffPublishesDirectlyAndStopsOnRideEnd() {
        val env = createTempSyncEnv("beacon")
        try {
            val dbMgr = RiderDatabaseManager(env.context, env.driver)
            val dao = dbMgr.open("default").syncOutboxDao()
            val kv = InMemoryVaultKeyValue()
            val outbox = ShareOutbox(dao, delayFn = {})
            val id = Nip01.generateIdentity()
            val published = ArrayList<String>()

            val sharing = SharingController(
                storage = kv,
                outbox = outbox,
                getSecretKey = { id.secretKey.copyOf() },
                socketFactory = okSocketFactory(published),
            )
            sharing.setEndpoints(ShareEndpoints(relays = listOf("wss://relay.example")))

            var now = 1_700_000_000_000L
            val circleInfo = LiveCircleInfo(
                circle = Circles.newCircleId(),
                epoch = Circles.newEpochId(),
                key = Circles.newEpochKey(),
                members = listOf(id.pubkey),
            )
            val beacon = LiveBeaconController(
                sharing = sharing,
                getSecretKey = { id.secretKey.copyOf() },
                getSettings = { SharePrivacy.defaultShareSettings() },
                keyOf = { circleInfo.takeIf { c -> c.circle == it } },
                categoriesOf = { SharePrivacy.defaultShareSettings().categories.circle },
                nowMs = { now },
            )

            // Mandatory invariant: off by default.
            assertFalse(beacon.isActive)
            beacon.push(LiveBeaconSample(tMs = now.toDouble(), power = 250.0))
            assertFalse(beacon.tick(now = now, force = true))
            assertEquals(0, published.size)

            beacon.start(circleInfo.circle)
            assertTrue(beacon.isActive)

            beacon.push(LiveBeaconSample(tMs = now.toDouble(), power = 260.0, hr = 152.0))
            assertTrue(beacon.tick(now = now, force = true))
            assertEquals(1, published.size)
            assertTrue(outbox.pending().isEmpty())

            now += 5_000L
            beacon.onRideEnd(now = now)
            assertFalse(beacon.isActive)
            assertEquals(2, published.size)
            assertTrue(outbox.pending().isEmpty())

            sharing.close()
            dbMgr.closeAll()
        } finally {
            env.cleanup()
        }
    }

    suspend fun replicaConflictDetectionAndForgetLeaveRiderDbIntact() {
        val env = createTempSyncEnv("replica")
        try {
            val riderMgr = RiderDatabaseManager(env.context, env.driver)
            val riderStore = riderMgr.store("default")
            riderStore.put("workouts", buildJsonObject { put("id", "local-wo-1"); put("name", "Keep Me") })

            val replicaMgr = ReplicaDatabaseManager(env.context, env.driver)
            val replica = PhoneReplicaStore(replicaMgr)
            val phoneId = "phone-alpha"
            val riderPk = Nip01.generateIdentity().pubkey

            val v1 = buildJsonObject {
                put("type", "snapshot")
                put("rider", riderPk)
                put("cursor", 1L)
                put("collections", buildJsonObject {
                    put("plan", buildJsonObject {
                        put("records", buildJsonArray {
                            add(buildJsonObject {
                                put("id", "p1")
                                put("updatedAt", 10L)
                                put("data", buildJsonObject { put("date", "2026-12-20"); put("name", "Tempo") })
                            })
                        })
                        put("tombstones", buildJsonArray {})
                    })
                })
            }
            replica.apply(phoneId, riderPk, v1)
            assertTrue(replicaMgr.exists(phoneId))

            val queue = PhoneQueue(InMemoryVaultKeyValue(), replica)
            queue.put(
                rider = phoneId,
                collection = "plan",
                id = "p1",
                data = buildJsonObject { put("date", "2026-12-20"); put("name", "Desktop Edit") },
            )

            val v2 = buildJsonObject {
                put("type", "changes")
                put("rider", riderPk)
                put("cursor", 2L)
                put("collections", buildJsonObject {
                    put("plan", buildJsonObject {
                        put("records", buildJsonArray {
                            add(buildJsonObject {
                                put("id", "p1")
                                put("updatedAt", 20L)
                                put("data", buildJsonObject { put("date", "2026-12-20"); put("name", "Phone Edit") })
                            })
                        })
                        put("tombstones", buildJsonArray {})
                    })
                })
            }
            replica.apply(phoneId, riderPk, v2)

            val notices = queue.reconcile(phoneId)
            assertEquals(1, notices.size)
            assertEquals("conflict", notices.first().reason)
            assertTrue(queue.items(phoneId).isEmpty())
            val winner = replica.get(phoneId, "plan", "p1")
            assertEquals("Phone Edit", winner?.data?.get("name")?.toString()?.trim('"'))

            assertTrue(replica.forget(phoneId))
            assertFalse(replicaMgr.exists(phoneId))
            assertEquals(1, riderStore.getAll("workouts").size)
            riderMgr.closeAll()
            replicaMgr.closeAll()
        } finally {
            env.cleanup()
        }
    }

    suspend fun scheduledBackupCoordinatorWritesDecryptableDaftbackup() {
        val env = createTempSyncEnv("bg-backup")
        try {
            val dbMgr = RiderDatabaseManager(env.context, env.driver)
            val store = dbMgr.store("default")
            store.put("workouts", buildJsonObject { put("id", "wo-bg"); put("name", "BG Workout") })

            val kv = InMemoryVaultKeyValue()
            kv.setItem("auuki:ftp", "265")
            val files = LinkedHashMap<String, ByteArray>()
            var full = false
            val folder = object : BackupFolder {
                override val kind: String = "mem"
                override suspend fun label(): String = "mem"
                override suspend fun ready(): Boolean = true
                override suspend fun write(name: String, bytes: ByteArray) {
                    BackupFolder.requireValidName(name)
                    check(!full) { "disk full" }
                    files[name] = bytes
                }
                override suspend fun list(): List<String> = files.keys.toList()
                override suspend fun remove(name: String) { files.remove(name) }
            }

            val id = Nip01.generateIdentity()
            val ncryptsec = BackupFileCodec.makeNcryptsec(id.secretKey, "backup-passphrase-123", 16)
            var now = 1_700_000_000_000L
            var interval: Long? = 24L * 3_600_000L
            val coordinator = ScheduledBackupCoordinator(
                localKv = kv,
                store = store,
                folder = folder,
                getSecretKey = { id.secretKey.copyOf() },
                getNcryptsec = { ncryptsec },
                getRiderName = { "Alice" },
                nowMs = { now },
                intervalMs = { interval },
            )

            val fileName = coordinator.runIfDue()
            assertNotNull(fileName)
            assertTrue(fileName.endsWith(".daftbackup"))
            val bytes = files[fileName]!!
            val opened = BackupFileCodec.openBackupFile(bytes, "backup-passphrase-123", maxLogN = 16)
            assertEquals(id.pubkey, opened.pubkey)

            // Not due yet, also not after a restart (the time is kept in the store); off means off.
            now += 3_600_000L
            assertNull(coordinator.runIfDue())
            now += 24L * 3_600_000L
            interval = null
            assertNull(coordinator.runIfDue())
            interval = 24L * 3_600_000L
            // The newest seven stay; another rider's file is never touched.
            files["daft-bob-00000000-2020-01-01-000000.daftbackup"] = ByteArray(1)
            repeat(8) {
                assertNotNull(coordinator.runIfDue())
                now += 25L * 3_600_000L
            }
            assertEquals(ScheduledBackupCoordinator.KEEP, files.keys.count { "-${id.pubkey.take(8)}-" in it })
            assertTrue(fileName !in files.keys)
            assertTrue("daft-bob-00000000-2020-01-01-000000.daftbackup" in files.keys)
            // The size and a failure are remembered for Settings; a good one clears the failure.
            assertEquals(files.getValue(files.keys.last()).size.toString(), store.kvGet(ScheduledBackupCoordinator.LAST_SIZE_KV_KEY))
            full = true
            assertTrue(runCatching { coordinator.writeNow() }.isFailure)
            assertEquals("disk full", store.kvGet(ScheduledBackupCoordinator.LAST_ERROR_KV_KEY))
            full = false
            now += 1_000L
            coordinator.writeNow()
            assertNull(store.kvGet(ScheduledBackupCoordinator.LAST_ERROR_KV_KEY))
            assertTrue("before-restore" in assertNotNull(coordinator.keepBeforeRestore()))
            dbMgr.closeAll()
        } finally {
            env.cleanup()
        }
    }
}
