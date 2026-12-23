package fit.daft.app.shared

import fit.daft.domain.analytics.AnalyticsConstants
import fit.daft.feature.settings.SettingsController
import fit.daft.feature.social.ChallengesHost
import fit.daft.feature.social.FileBudget
import fit.daft.feature.training.progress.ProgressController
import fit.daft.protocol.crypto.ByteEncoding
import fit.daft.protocol.crypto.CryptoPrimitives
import fit.daft.protocol.grading.GradeAthlete
import fit.daft.protocol.grading.GradePause
import fit.daft.protocol.grading.GradeRideInput
import fit.daft.protocol.grading.GradeSample
import fit.daft.protocol.grading.GradeSummaryHint
import fit.daft.storage.db.DaftStore
import fit.daft.sync.social.ChallengeAssetStore
import fit.daft.sync.social.ChallengeRide
import fit.daft.training.analysis.RideWorkout
import fit.daft.training.fit.FitRecords
import fit.daft.training.history.Merge
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlin.random.Random

/** Segment lines and long workouts of challenges, by their fingerprint. */
internal class KvChallengeAssets(private val store: DaftStore, private val nowMs: () -> Long) : ChallengeAssetStore {
    override suspend fun get(sha256: String): String? = store.kvGet(PREFIX + sha256)
    override suspend fun put(sha256: String, text: String) = store.kvPut(PREFIX + sha256, text, nowMs())

    private companion object {
        const val PREFIX = "challenge-asset:"
    }
}

/** The rider's own rides, library and phone, for the challenges. */
internal class RiderChallengesHost(private val rider: RiderScope) : ChallengesHost {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun rides(): List<RideSummary> {
        val repo = rider.repo
        val ignored = repo.ignoredExternalIds()
        val hidden = repo.hiddenRideIds()
        return Merge.mergeRides(repo.ownSummaries(), repo.externalRides().filterNot { it.id in ignored })
            .filterNot { it.hidden || it.unreadable || it.id in hidden }
    }

    private suspend fun blobOf(s: RideSummary): ByteArray? = (listOf(s.id) + s.mergedIds).distinct().firstNotNullOfOrNull { rider.store.getActivityFitBlob(it) }

    private suspend fun fileOf(s: RideSummary, budget: FileBudget?): ByteArray? {
        blobOf(s)?.let { return it }
        if (budget == null || budget.left <= 0 || s.fitStatus == "none") return null
        // the Garmin copy first, as for the activity page
        val from = (listOf(s.id) + s.mergedIds).distinct().filter { it.startsWith("garmin-") || it.startsWith("icu-") }.sortedByDescending { it.startsWith("garmin-") }
        if (from.isEmpty()) return null
        budget.left -= 1
        return if (from.any { rider.fetchActivityFile(it).first }) blobOf(s) else null
    }

    override suspend fun load(ride: RideSummary, budget: FileBudget?): ChallengeRide? = try {
        fileOf(ride, budget)?.let { read(it, ride) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun read(bytes: ByteArray, s: RideSummary): ChallengeRide {
        val ride = readRideFile(s.id, bytes)
        val workout = ride.workout ?: RideWorkout.rideWorkout(s, planEntries(), ownWorkouts() + builtIns())
        return ChallengeRide(
            rideId = s.id,
            ride = ride.ride.copy(
                sport = ride.ride.sport ?: s.sport,
                subSport = ride.ride.subSport ?: s.subSport,
                workoutIntervalDurations = workout?.intervals?.map { (it.duration ?: 0.0).toInt() },
            ),
            fitBytes = bytes,
            athlete = athleteOn(s),
            summary = GradeSummaryHint(
                id = s.id, startMs = s.start, day = s.day, durationS = s.duration.toInt(), distanceM = s.distance, kj = s.kj, tss = s.tss,
                ftp = s.ftp, lthr = s.lthr?.toDouble(), weight = s.weight, runningPace = s.runningPace?.toDouble(),
                sport = s.sport, subSport = s.subSport, source = s.source,
            ),
            workout = workout,
            laps = ride.laps,
            name = s.name.orEmpty(),
        )
    }

    private fun kv(key: String) = rider.kvStore.getString(key)
    private fun wprime() = kv(SettingsController.WPRIME_KV_KEY)?.toDoubleOrNull() ?: AnalyticsConstants.DEFAULT_WPRIME

    /** CP when it is set apart from the FTP: from a test, or the model the rider accepted. */
    private fun acceptedCp(): Double? = kv(RiderScope.WBAL_CP_KV_KEY)?.toDoubleOrNull()
        ?: rider.ftp.takeIf { kv(ProgressController.ACCEPTED_CP_MODEL_KV_KEY) == "accepted" }

    /** The rider's numbers of the ride's day, so later changes never rewrite an earlier grade. */
    private fun athleteOn(s: RideSummary): GradeAthlete {
        val ftp = s.ftp?.takeIf { it > 0 } ?: rider.ftp
        return GradeAthlete(
            ftp = ftp,
            cp = acceptedCp() ?: ftp,
            wprime = wprime(),
            weight = s.weight?.takeIf { it > 0 } ?: rider.weightKg,
            lthr = s.lthr?.takeIf { it > 0 }?.toDouble(),
            runningPace = s.runningPace?.takeIf { it > 0 }?.toDouble(),
        )
    }

    private suspend fun planEntries(): List<PlanEntry> = rider.repo.planEntries()

    private suspend fun ownWorkouts(): List<SimpleWorkout> = rider.store.read(DaftStore.STORE_WORKOUTS)
        .mapNotNull { row -> runCatching { json.decodeFromJsonElement(SimpleWorkout.serializer(), row) }.getOrNull() }

    private fun builtIns(): List<SimpleWorkout> = rider.plan.builtInWorkouts()

    override suspend fun gradingKey(rides: List<RideSummary>): String {
        val all = buildString {
            append(rider.ftp).append('|').append(rider.weightKg).append('|').append(wprime()).append('|').append(acceptedCp()).append('\n')
            rides.forEach { append(it).append('\n') }
            planEntries().filter { it.rideId != null }.forEach { append(it).append('\n') }
            rider.store.read(DaftStore.STORE_WORKOUTS).forEach { append(it).append('\n') }
        }
        return ByteEncoding.bytesToHex(CryptoPrimitives.sha256(all.encodeToByteArray()))
    }

    override fun ftp(): Double = rider.ftp
    override fun today(): String = rider.todayIso()

    override suspend fun addWorkout(workout: SimpleWorkout): Boolean {
        val id = workout.id ?: return false
        if (rider.store.get(DaftStore.STORE_WORKOUTS, id) != null) return false
        rider.plan.saveSimpleWorkout(workout)
        return true
    }

    // --- a computer whose phone signs for it ---

    override fun phoneSigns(): Boolean = rider.phoneConnection?.canAsk("sign-requests") == true

    override suspend fun askPhone(data: JsonObject) {
        val phone = rider.phoneConnection
        if ((data["type"] as? JsonPrimitive)?.contentOrNull == "studio-publish" && phone?.linked()?.features?.contains("studio-sign") != true) {
            error(rider.circlesUi.text("kmp.ch.phoneOld"))
        }
        check(phone?.ask("sign-requests", ByteEncoding.bytesToHex(Random.nextBytes(16)), data) == true) { "No phone is connected" }
    }

    private suspend fun fromPhone(collection: String): List<Pair<String, JsonObject>> {
        val phone = rider.phoneConnection?.linked()?.takeIf { "challenges" in it.features } ?: return emptyList()
        return rider.replicaStore.list(phone.rider, collection).map { it.id to it.data }
    }

    override suspend fun phoneCircles(): List<Pair<String, String>>? {
        if (rider.phoneConnection?.linked()?.features?.contains("challenges") != true) return null
        return fromPhone("circle-directory")
            .filter { (_, d) -> (d["canPostChallenges"] as? JsonPrimitive)?.booleanOrNull == true }
            .map { (id, d) -> id to (d["name"] as? JsonPrimitive)?.contentOrNull.orEmpty() }
    }

    override suspend fun phoneRecords(): List<Pair<String, JsonObject>> = fromPhone("challenges")

    companion object {
        /** A ride's file as the grader reads it, without anything of the rider. */
        fun readRideFile(id: String, bytes: ByteArray): ChallengeRide {
            val ride = FitRecords.readRide(bytes)
            return ChallengeRide(
                rideId = id,
                ride = GradeRideInput(
                    startMs = ride.start ?: 0L,
                    sport = ride.sport,
                    subSport = ride.subSport,
                    ftp = ride.ftp,
                    samples = ride.samples.mapIndexed { t, s ->
                        GradeSample(
                            t = t.toDouble(), power = s.power, heartRate = s.heartRate, cadence = s.cadence, speed = s.speed,
                            distance = s.distance, altitude = s.altitude, lat = s.lat, lon = s.lon,
                        )
                    },
                    pauses = ride.pauses.map { GradePause(it.start.toDouble(), it.end.toDouble()) },
                    workoutIntervalDurations = ride.workout?.intervals?.map { (it.duration ?: 0.0).toInt() },
                    source = "daft",
                    id = id,
                ),
                fitBytes = bytes,
                workout = ride.workout,
                laps = ride.laps,
            )
        }
    }
}
