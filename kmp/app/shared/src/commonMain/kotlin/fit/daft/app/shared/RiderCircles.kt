package fit.daft.app.shared

import fit.daft.training.history.RiderModelStore
import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.social.CirclesController
import fit.daft.feature.social.CirclesHost
import fit.daft.feature.social.RideForShare
import fit.daft.fit.FitWorkoutInput
import fit.daft.fit.FitWorkoutIntervalInput
import fit.daft.fit.FitWorkoutStepInput
import fit.daft.protocol.RideToShare
import fit.daft.protocol.SampleToShare
import fit.daft.protocol.ShareLap
import fit.daft.protocol.SharedThresholds
import fit.daft.protocol.TimeSpan
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.storage.vault.VaultKeyValue
import fit.daft.sync.background.Notice
import fit.daft.sync.background.NoticeText
import fit.daft.sync.background.Notifier
import fit.daft.sync.background.NotifyKind
import fit.daft.sync.background.NotifyStore
import fit.daft.sync.social.CircleMention
import fit.daft.sync.social.CircleNote
import fit.daft.sync.social.ShareCirclesManager
import fit.daft.training.analysis.RunAnalysis
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.Gear
import fit.daft.training.history.Merge
import fit.daft.storage.db.RoomTrainingHistoryRepository
import fit.daft.training.model.GoalEventData
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSample
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** The rider's own rides, calendar and phone, for sharing. */
internal class RiderCirclesHost(
    private val rider: RiderScope,
    private val timeZone: TimeZone,
    private val nowMs: () -> Long,
) : CirclesHost {
    private suspend fun merged(): List<RideSummary> = Merge.mergeRides(rider.repo.ownSummaries(), rider.repo.externalRides())

    override suspend fun loadRide(rideId: String): RideForShare? {
        val s = merged().firstOrNull { it.id == rideId || rideId in it.mergedIds } ?: return null
        val model = RiderModelStore(rider.kvStore).inUse()
        val bytes = (listOf(rideId, s.id) + s.mergedIds).distinct().firstNotNullOfOrNull { rider.store.getActivityFitBlob(it) }
        val read = bytes?.let { runCatching { FitRecords.readRide(it) }.getOrNull() }
        val sport = s.sport.ifBlank { read?.sport ?: "cycling" }
        val at = rider.thresholdsOn(s.day)
        val ftp = s.ftp?.takeIf { it > 0 } ?: read?.ftp ?: at.ftp
        fun kv(key: String) = rider.kvStore.getString(key)?.toDoubleOrNull()
        return RideForShare(
            ride = RideToShare(
                sport = sport,
                name = s.name.orEmpty(),
                startMs = s.start.toDouble(),
                durationS = s.duration,
                distanceM = s.distance,
                elevationGainM = s.elevationGain,
                avgPowerW = s.avgPower,
                normalizedPowerW = s.np,
                avgHrBpm = s.avgHr,
                maxHrBpm = s.maxHr,
                tss = s.tss,
                notes = s.notes,
                laps = read?.laps.orEmpty().map { ShareLap(it.start.toLong(), it.end.toLong(), it.trigger) },
                pauses = read?.pauses.orEmpty().map { TimeSpan(it.start.toLong(), it.end.toLong()) },
                thresholds = SharedThresholds(
                    ftpW = ftp?.roundToInt(),
                    cpW = model?.cp?.roundToInt(),
                    wPrimeJ = (model?.wprime ?: kv(SettingsController.WPRIME_KV_KEY) ?: AnalyticsConstants.DEFAULT_WPRIME).roundToInt(),
                    lthrBpm = (if (RunAnalysis.isRunSport(sport)) at.running else at.cycling)?.roundToInt(),
                    paceSPerKm = at.runningPace?.roundToInt(),
                ),
                gear = gearOf(s, sport),
            ),
            samples = read?.samples.orEmpty().mapIndexed { t, x -> x.toShare(t) },
            workout = read?.workout?.toFitInput(),
            ftp = read?.ftp,
        )
    }

    private suspend fun gearOf(s: RideSummary, sport: String): String? =
        if (Regex("run|walk|hik").containsMatchIn(sport)) {
            Gear.shoeOf(s, rider.repo.shoes(), rider.repo.chosenGear(RoomTrainingHistoryRepository.SHOE))?.name
        } else {
            Gear.bikeOf(s, rider.repo.bikes(), rider.repo.chosenGear(RoomTrainingHistoryRepository.BIKE))?.name
        }

    private fun RideSample.toShare(t: Int) = SampleToShare(
        t = t.toDouble(), power = power, heartRate = heartRate, cadence = cadence, speed = speed,
        distance = distance, altitude = altitude, lat = lat, lon = lon,
        extras = buildMap {
            fun add(key: String, v: Double?) { if (v != null) put(key, v) }
            add("stanceTime", stanceTime); add("verticalOscillation", verticalOscillation); add("stepLength", stepLength)
            add("verticalRatio", verticalRatio); add("stanceTimeBalance", stanceTimeBalance)
            add("leftRightBalance", leftRightBalance); add("smo2", smo2); add("thb", thb)
            add("coreTemperature", coreTemperature); add("temperature", temperature); add("respirationRate", respirationRate)
        },
    )

    private fun SimpleWorkout.toFitInput() = FitWorkoutInput(
        name = meta.name,
        description = meta.description,
        intervals = intervals.map { iv ->
            FitWorkoutIntervalInput(
                duration = iv.duration,
                steps = iv.steps.map { s ->
                    FitWorkoutStepInput(
                        duration = s.duration, power = s.power, powerStart = s.powerStart, powerEnd = s.powerEnd,
                        cadence = s.cadence, ramp = s.ramp, name = s.name, text = s.text,
                    )
                },
                power = iv.power, powerStart = iv.powerStart, powerEnd = iv.powerEnd,
                cadence = iv.cadence, ramp = iv.ramp, name = iv.name,
            )
        },
    )

    override suspend fun rides(): List<Pair<String, Long>> = merged().map { it.id to it.start }.sortedByDescending { it.second }

    // --- group rides in the calendar ---

    private suspend fun entry(id: String): PlanEntry? = rider.repo.planEntries().firstOrNull { it.groupRide == id && !it.deleted }

    override suspend fun hasGroupRide(id: String): Boolean = entry(id) != null

    @OptIn(ExperimentalTime::class)
    override suspend fun putGroupRide(id: String, startAt: Long, event: GoalEventData) {
        val day = Instant.fromEpochMilliseconds(startAt).toLocalDateTime(timeZone).date.toString()
        val was = entry(id)
        rider.repo.savePlanEntry(
            was?.copy(day = day, event = event, updatedAt = nowMs(), dirty = true)
                ?: PlanEntry(id = "group-${hex(8)}", day = day, kind = "event", event = event, groupRide = id, updatedAt = nowMs(), dirty = true),
        )
        rider.plan.refresh()
        rider.feed.refresh()
    }

    override suspend fun dropGroupRide(id: String) {
        entry(id)?.let { rider.plan.deletePlanEntry(it.id) }
        rider.feed.refresh()
    }

    // --- rides that live on the phone ---

    override suspend fun isPhoneRide(rideId: String): Boolean = rider.phoneConnection?.isPhoneRide(rideId) == true
    override suspend fun canAskPhone(): Boolean = rider.phoneConnection?.canAsk("share-requests") == true
    override suspend fun askPhone(rideId: String, circle: String?, withFile: Boolean) {
        val asked = rider.phoneConnection?.ask(
            "share-requests",
            hex(16),
            JsonObject(
                buildMap {
                    put("rideId", JsonPrimitive(rideId))
                    put("audience", JsonPrimitive(if (circle == null) "public" else "circle"))
                    circle?.let { put("circle", JsonPrimitive(it)) }
                    put("withFile", JsonPrimitive(withFile))
                },
            ),
        )
        check(asked == true) { "No phone is connected" }
    }

    private fun hex(bytes: Int): String = ByteEncoding.bytesToHex(Random.nextBytes(bytes))
}

/**
 * What others did in the rider's circles, as notifications: posts, comments in threads the rider is
 * in, kudos on their own posts and mentions. The first look only sets the mark.
 */
internal class CircleNews(
    private val circles: ShareCirclesManager,
    private val store: NotifyStore,
    private val notifier: Notifier,
    private val myKey: () -> String,
    private val nowMs: () -> Long,
) {
    private class Item(val id: String, val type: String, val by: String, val circle: String, val at: Long)

    private val turn = Mutex()

    private fun since(): Long? = (store.state()[SINCE] as? JsonPrimitive)?.longOrNull

    suspend fun scan() = turn.withLock {
        val now = nowMs() / 1000
        val mark = since()
        if (mark == null) {
            store.setState(mapOf(SINCE to JsonPrimitive(now)))
            return@withLock
        }
        val all = news(maxOf(mark, now - WINDOW_S))
        val fresh = all.filter { store.addSeen("circle:${it.id}") }
        all.maxOfOrNull { it.at }?.let { store.setState(mapOf(SINCE to JsonPrimitive(maxOf(mark, it)))) }
        if (fresh.isEmpty()) return@withLock
        fun nameOf(id: String) = circles.get(id)?.name.orEmpty()
        val one = fresh.singleOrNull()
        notifier.notify(
            Notice(
                kind = NotifyKind.CIRCLE,
                title = if (one != null) NoticeText("notify.circle.${one.type}", mapOf("name" to one.by.ifBlank { NoticeText("beacon.someone") })) else NoticeText("notify.circle.many", mapOf("count" to fresh.size)),
                body = NoticeText.text(fresh.map { nameOf(it.circle) }.filter { it.isNotBlank() }.distinct().joinToString(", ")),
                open = "circles",
                tag = "circle",
            ),
        )
    }

    private fun news(since: Long): List<Item> {
        val me = myKey()
        val posts = circles.rides() + circles.notes()
        val byCoord = posts.associateBy { it.coordinate }
        val comments = circles.comments()
        // Threads the rider is in: their own posts and posts they commented on.
        val mine = posts.filter(circles::isMine).map { it.coordinate }.toSet() + comments.filterValues { l -> l.any(circles::isMine) }.keys
        return buildList {
            for (p in posts) {
                if (circles.isMine(p) || p.createdAt <= since || me in (p as? CircleNote)?.mentions.orEmpty()) continue
                add(Item("post:${p.eventId}", "post", p.by, p.circle, p.createdAt))
            }
            for ((on, list) in comments) if (on in mine) {
                for (c in list) {
                    if (circles.isMine(c) || c.createdAt <= since || c.text.isBlank() || me in c.mentions) continue
                    add(Item("comment:${c.id}", "comment", c.by, byCoord[on]?.circle.orEmpty(), c.createdAt))
                }
            }
            for ((on, list) in circles.reactions()) {
                val post = byCoord[on]?.takeIf(circles::isMine) ?: continue
                for (r in list) if (r.author != me && r.createdAt > since) add(Item("kudos:$on:${r.author}:${r.createdAt}", "kudos", r.by, post.circle, r.createdAt))
            }
        }.sortedBy { it.at }
    }

    /** With the app in front its own message told it already: then it only counts as seen. */
    suspend fun mentioned(found: List<CircleMention>, inView: Boolean, titleOf: (CircleMention) -> String) {
        for (m in found) {
            val id = "mention:${m.post.coordinate}:${m.post.createdAt}:${m.by}"
            if (inView) {
                store.addSeen("circle:$id")
                continue
            }
            notifier.notify(
                Notice(
                    kind = NotifyKind.CIRCLE,
                    id = id,
                    title = NoticeText("notify.circle.mention", mapOf("name" to m.by.ifBlank { NoticeText("beacon.someone") })),
                    body = NoticeText.text(titleOf(m)),
                    open = "circles",
                    tag = "mention-${m.post.coordinate}",
                ),
            )
        }
    }

    /** Someone in a circle the rider wants to hear from went live while the app was away. */
    suspend fun wentLive(beacon: String, name: String, circle: String) {
        notifier.notify(
            Notice(NotifyKind.CIRCLE, NoticeText("beacon.banner", mapOf("name" to name, "circle" to circle)), open = "circles", tag = "live-$beacon", id = "live:$beacon"),
        )
    }

    private companion object {
        const val SINCE = "circleSince"
        const val WINDOW_S = 2L * 24 * 3600
    }
}

/** The rider's photo in their circles: sent sealed to each one, taken away again when it goes or the rider says no. */
internal class CirclePhoto(
    private val circles: ShareCirclesManager,
    private val kv: VaultKeyValue,
    private val photo: () -> String?,
) {
    private val turn = Mutex()
    var on: Boolean
        get() = kv.getItem(KEY) != "off"
        set(v) = kv.setItem(KEY, if (v) "on" else "off")

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun sync() = turn.withLock {
        val url = photo()?.takeIf { on && RiderPhoto.isValid(it) }
        circles.setProfile(url?.let { Base64.decode(it.substringAfter("base64,")) })
    }

    private companion object {
        /** The web app's key. */
        const val KEY = "circles:avatar"
    }
}
