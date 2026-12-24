package fit.daft.feature.social

import fit.daft.domain.model.Workout
import fit.daft.domain.workouts.RouteFileParser
import fit.daft.domain.workouts.WorkoutFormats
import fit.daft.protocol.BlockSpec
import fit.daft.protocol.Challenge
import fit.daft.protocol.ChallengeBlobRef
import fit.daft.protocol.ChallengeEmblem
import fit.daft.protocol.ChallengeJson
import fit.daft.protocol.ChallengeSpecV2
import fit.daft.protocol.ChallengeV2Input
import fit.daft.protocol.Challenges
import fit.daft.protocol.DateWindow
import fit.daft.protocol.LatLon
import fit.daft.protocol.MedalThresholds
import fit.daft.protocol.RideLimits
import fit.daft.protocol.WorkoutStepV2
import fit.daft.protocol.grading.CropSample
import fit.daft.protocol.grading.GradeAssetsV2
import fit.daft.protocol.grading.SegmentCrop
import fit.daft.protocol.grading.SegmentInput
import fit.daft.protocol.grading.SegmentMatchResult
import fit.daft.protocol.grading.SegmentMatcher
import fit.daft.protocol.grading.TrackPoint
import fit.daft.protocol.grading.TrackSample
import fit.daft.sync.social.ChallengesManager
import fit.daft.training.fit.EventRouteCodec
import fit.daft.training.fit.FitRecords
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The worm's half width: from tight to forgiving (tree cover, deep valleys), and a new segment's own. */
internal const val WORM_MIN_M = 10
internal const val WORM_MAX_M = 40
internal const val WORM_DEFAULT_M = 20

/** The shortest stretch that makes a segment. */
internal const val CROP_MIN_M = 50.0
internal const val QUEST_PARTS_MAX = 12

internal val CYCLE_EFFORTS = listOf("power_w", "power_wkg", "power_pct_ftp")
internal val RUN_EFFORTS = listOf("run_distance_s", "run_gap_pct_cs")

/** A line why the Studio can't go on, as a text key. */
data class StudioProblem(val key: String, val params: Map<String, Any> = emptyMap())

/** Thrown by reading a file, with a text the rider can act on. */
class StudioFileException(val problem: StudioProblem) : Exception(problem.key)

data class StudioSegment(
    val points: List<LatLon>,
    val polyline: String,
    val lengthM: Int,
    val startBearingDeg: Int,
    val finishBearingDeg: Int,
    val minCoveragePct: Int,
    val elevation: List<Int>? = null,
)

/** A stretch cut from one of the rider's activities, from and to in metres along it. */
data class StudioCrop(val id: String, val name: String, val track: List<TrackPoint>, val from: Double, val to: Double) {
    val total: Double get() = track.lastOrNull()?.d ?: 0.0
    val cut by lazy { SegmentCrop.cropTrack(track, from, to) }
}

data class StudioWorkout(val steps: List<WorkoutStepV2>, val scale: String, val name: String, val pace: Boolean)

/** A draft ready to test or publish, or why it isn't. */
class StudioBuilt(val spec: ChallengeSpecV2?, val asset: ByteArray?, val problem: StudioProblem?)

/** The fields of the Challenge Studio. Ported from the web app's `challenge-studio.js`. */
data class StudioState(
    val step: Int = 1,
    /** `totals`, `segment`, `best_effort`, `workout` or `quest` */
    val kind: String = "totals",
    val id: String,
    val title: String = "",
    val description: String = "",
    val sport: String = "cycling",
    val env: String = "any",
    val emblem: ChallengeEmblem = PLAIN,
    val metric: String = "distance_m",
    val medals: Map<String, String> = TOTALS_MEDALS,
    val minSessionMin: String = "",
    val effortMetric: String = CYCLE_EFFORTS[0],
    val effortWindow: String = "5",
    val workout: StudioWorkout? = null,
    val minCompletedPct: String = "85",
    val questMode: String = "all",
    val questParts: List<String> = emptyList(),
    val questSameRide: Boolean = false,
    val questMinParts: String = "1",
    /** the medal a quest always gives; null: the lowest of its stages */
    val questFixed: String? = null,
    /** `none`, `dates` or `rolling` */
    val windowMode: String = "dates",
    val windowFrom: String,
    val windowTo: String,
    val windowDays: String = "28",
    // rides inside the window from before joining count, unless the organiser says otherwise
    val countEarlier: Boolean = true,
    val minDurationMin: String = "",
    val maxAvgHrBpm: String = "",
    val maxAvgHrPctLthr: String = "",
    val maxDriftPct: String = "",
    val minWbalPct: String = "",
    val segment: StudioSegment? = null,
    val wormM: Int = WORM_DEFAULT_M,
    val crop: StudioCrop? = null,
    /** an uploaded file's track, when it has heights */
    val uploadTrack: List<TrackPoint>? = null,
    /** the rider's own challenge being edited */
    val editing: String? = null,
) {
    val efforts: List<String> get() = effortsOf(sport)

    /** A time: lower is better, and medals read as minutes:seconds. */
    val timed: Boolean get() = kind == "segment" || (kind == "best_effort" && effortMetric == "run_distance_s")

    /** A running best: treadmill and trail runs don't count. */
    val paceGoal: Boolean get() = kind == "best_effort" && effortMetric in RUN_EFFORTS

    /** The segment as it is now, on the map and in the tests. */
    val line: List<LatLon> get() = crop?.cut?.points?.map { LatLon(it.lat, it.lon) } ?: segment?.points.orEmpty()

    fun pick(kind: String): StudioState = copy(
        kind = kind,
        step = 2,
        medals = when (kind) {
            "segment" -> mapOf("bronze" to "15:00", "silver" to "13:30", "gold" to "12:00")
            "best_effort" -> effortMedals(efforts[0])
            "workout" -> mapOf("bronze" to "70", "silver" to "85", "gold" to "95")
            else -> TOTALS_MEDALS
        },
        effortMetric = if (kind == "best_effort") efforts[0] else effortMetric,
        effortWindow = if (kind == "best_effort") "5" else effortWindow,
        windowMode = if (kind == "totals") "dates" else "none",
    )

    fun ofSport(sport: String): StudioState {
        val keep = kind != "best_effort" || effortMetric in effortsOf(sport)
        val effort = if (keep) effortMetric else effortsOf(sport)[0]
        return copy(
            sport = sport,
            // a power file is no run, and back
            workout = workout?.takeIf { it.pace == (sport == "running") },
            effortMetric = effort,
            medals = if (keep) medals else effortMedals(effort),
        )
    }

    /** Takes over the sport of the activity a segment is cut from; one for both sports stays so. */
    fun ofActivity(sport: String): StudioState = if (this.sport == "multisport") this else ofSport(sport)

    fun ofEffort(metric: String): StudioState = copy(effortMetric = metric, effortWindow = "5", medals = effortMedals(metric))

    /** Moves an end of the cropped stretch, never closer than the shortest segment. */
    fun cropTo(from: Double? = null, to: Double? = null): StudioState {
        val c = crop ?: return this
        var a = from ?: c.from
        var b = to ?: c.to
        if (from != null && b < a + CROP_MIN_M) b = a + CROP_MIN_M
        if (to != null && a > b - CROP_MIN_M) a = maxOf(0.0, b - CROP_MIN_M)
        return withCrop(c.copy(from = a.coerceAtMost(maxOf(0.0, c.total - CROP_MIN_M)), to = b.coerceAtMost(c.total)))
    }

    fun withCrop(c: StudioCrop?): StudioState {
        val seg = c?.let { runCatching { segmentOf(it.cut.points.map { p -> LatLon(p.lat, p.lon) }, SegmentCrop.elevationSamples(it.cut.points)) }.getOrNull() }
        // the activity's name as a first title, unless the rider typed one of their own
        val first = c?.name?.take(Challenges.TITLE_MAX_CHARS).orEmpty()
        val own = title.isNotBlank() && title != crop?.name?.take(Challenges.TITLE_MAX_CHARS)
        return copy(crop = c, segment = seg, uploadTrack = null, title = if (own || first.isEmpty() || seg == null) title else first)
    }

    /** The medals in the units of the rules; null when a number is wrong or none is filled in. */
    fun parsedMedals(): MedalThresholds? {
        val out = HashMap<String, Double>()
        for (k in MEDALS) {
            val raw = medals[k].orEmpty().trim()
            if (raw.isEmpty()) continue
            out[k] = when {
                timed -> parseElapsedInput(raw)?.takeIf { it.isFinite() } ?: return null
                kind == "workout" -> number(raw)?.roundToInt()?.takeIf { it in 1..100 }?.toDouble() ?: return null
                kind == "best_effort" -> {
                    val unit = if (effortMetric == "power_wkg") 100.0 else 10.0
                    number(raw)?.let { (it * unit).roundToLong() / unit } ?: return null
                }
                else -> number(raw)?.let { (it * totalUnit(metric)).roundToLong().toDouble() } ?: return null
            }
        }
        return if (out.isEmpty()) null else MedalThresholds(out["bronze"], out["silver"], out["gold"])
    }

    /** The rules this draft makes, checked. */
    fun build(): StudioBuilt {
        fun no(key: String) = StudioBuilt(null, null, StudioProblem(key))
        val medals = parsedMedals() ?: if (kind == "quest") MedalThresholds() else return no("ch.studio.badMedals")
        var asset: ByteArray? = null
        var blob: ChallengeBlobRef? = null
        val block: BlockSpec = when (kind) {
            "segment" -> {
                val s = segment ?: return no("ch.studio.segmentNeedFile")
                val bytes = s.polyline.encodeToByteArray()
                val inline = bytes.size <= Challenges.INLINE_ASSET_MAX_BYTES
                if (!inline) {
                    asset = bytes
                    blob = ChallengeBlobRef(ANY_HASH, "segment")
                }
                BlockSpec.Segment(
                    polyline = s.polyline.takeIf { inline }, lengthM = s.lengthM, startBearingDeg = s.startBearingDeg, finishBearingDeg = s.finishBearingDeg,
                    // the start and finish lines as wide as the worm: one shape
                    gateM = wormM, corridorM = wormM, minCoveragePct = s.minCoveragePct, elevation = s.elevation, medals = medals,
                )
            }
            "best_effort" -> {
                val n = number(effortWindow) ?: return no("ch.studio.effortBadWindow")
                BlockSpec.BestEffort(
                    scale = if (effortMetric == "power_pct_ftp" || effortMetric == "run_gap_pct_cs") "personal" else "absolute",
                    metric = effortMetric, targetWindow = (if (effortMetric == "run_distance_s") n * 1000 else n * 60).roundToInt(), medals = medals,
                )
            }
            "workout" -> {
                val w = workout ?: return no("ch.studio.workoutNeedFile")
                val bytes = Challenges.workoutStepsJson(w.steps).encodeToByteArray()
                val inline = bytes.size <= Challenges.INLINE_ASSET_MAX_BYTES
                if (!inline) {
                    asset = bytes
                    blob = ChallengeBlobRef(ANY_HASH, "workout")
                }
                BlockSpec.Workout(
                    scale = w.scale, targetType = if (w.pace) "pace" else "power", steps = w.steps.takeIf { inline },
                    workoutSha256 = Challenges.workoutStepsSha256(w.steps), medals = medals, minCompletedPct = number(minCompletedPct)?.roundToInt(),
                )
            }
            "quest" -> {
                if (questParts.size < 2) return no("ch.studio.questNeedParts")
                BlockSpec.Quest(
                    mode = questMode, sameRide = questMode == "all" && questSameRide,
                    minParts = if (questMode == "any") (number(questMinParts)?.roundToInt() ?: 1).coerceIn(1, questParts.size) else null,
                    parts = questParts, medalRule = if (questFixed == null) "lowest" else "fixed", fixedTier = questFixed,
                )
            }
            else -> BlockSpec.Totals(metric, medals, number(minSessionMin)?.let { (it * 60).roundToInt() })
        }
        val limits = RideLimits(
            minDurationS = number(minDurationMin)?.let { (it * 60).roundToInt() },
            maxAvgHrBpm = number(maxAvgHrBpm)?.roundToInt(),
            maxAvgHrPctLthr = number(maxAvgHrPctLthr)?.roundToInt(),
            maxDriftTenths = maxDriftPct.trim().replace(',', '.').toDoubleOrNull()?.let { (it * 10).roundToInt() },
            minWbalPct = if (sport == "running") null else number(minWbalPct)?.roundToInt(),
        )
        val quest = kind == "quest"
        val spec = ChallengeSpecV2(
            env = env.takeIf { !quest && it != "any" },
            window = if (quest) {
                null
            } else {
                when (windowMode) {
                    "dates" -> DateWindow.Dates(windowFrom, windowTo, countEarlier)
                    "rolling" -> DateWindow.Rolling(number(windowDays)?.roundToInt() ?: 0, countEarlier)
                    else -> null
                }
            },
            limits = limits.takeIf { !quest && it != RideLimits() },
            block = block,
        )
        return runCatching { StudioBuilt(Challenges.checkSpecV2(spec, blob), asset, null) }.getOrElse { no("ch.studio.badMedals") }
    }

    /** What keeps the challenge from being published; null when nothing does. */
    fun problem(): StudioProblem? {
        val name = title.trim()
        return when {
            name.isEmpty() -> StudioProblem("ch.build.needName")
            tooLong(name) -> StudioProblem("ch.build.nameTooLong", mapOf("n" to Challenges.TITLE_MAX_CHARS))
            description.trim().encodeToByteArray().size > Challenges.DESCRIPTION_V2_MAX_BYTES -> StudioProblem("ch.build.descTooLong")
            else -> build().problem
        }
    }

    fun input(spec: ChallengeSpecV2) = ChallengeV2Input(
        id = id, title = title.trim(), description = description.trim().ifEmpty { null }, sport = sport, emblem = emblem, spec = spec,
    )

    /** The files a test on earlier rides needs. */
    fun assets(): GradeAssetsV2 = when (kind) {
        "segment" -> GradeAssetsV2(segmentPolyline = segment?.polyline, segmentPoints = segment?.points)
        "workout" -> GradeAssetsV2(workoutSteps = workout?.steps)
        else -> GradeAssetsV2()
    }

    /** Tries one ride against the segment with the worm as it is now. */
    fun match(samples: List<TrackSample>): SegmentMatchResult? = segment?.let {
        SegmentMatcher.matchSegment(SegmentInput(it.points, it.polyline, it.startBearingDeg, it.finishBearingDeg, wormM, wormM, it.minCoveragePct), samples)
    }

    companion object {
        /** Stands in for a file's hash until it is published. */
        private val ANY_HASH = "0".repeat(64)
        internal val PLAIN = ChallengeEmblem("hexagon", EMBLEM_COLORS[0])
        private val TOTALS_MEDALS = mapOf("bronze" to "100", "silver" to "250", "gold" to "500")

        fun new(today: String, sport: String): StudioState = StudioState(
            id = ChallengesManager.newId(), sport = sport, windowFrom = today, windowTo = LocalDate.parse(today).plus(29, DateTimeUnit.DAY).toString(),
        )

        private fun effortsOf(sport: String) = when (sport) {
            "cycling" -> CYCLE_EFFORTS
            "running" -> RUN_EFFORTS
            else -> CYCLE_EFFORTS + RUN_EFFORTS
        }

        private fun effortMedals(metric: String) = when (metric) {
            "run_distance_s" -> mapOf("bronze" to "25:00", "silver" to "22:30", "gold" to "20:00")
            "power_wkg" -> mapOf("bronze" to "3", "silver" to "3.5", "gold" to "4")
            "power_w" -> mapOf("bronze" to "250", "silver" to "300", "gold" to "350")
            else -> mapOf("bronze" to "100", "silver" to "105", "gold" to "110")
        }

        private fun totalUnit(metric: String) = when (metric) {
            "distance_m" -> 1000.0
            "duration_s" -> 60.0
            else -> 1.0
        }

        private fun number(raw: String): Double? = raw.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }

        fun tooLong(title: String): Boolean =
            title.count { !it.isLowSurrogate() } > Challenges.TITLE_MAX_CHARS || title.encodeToByteArray().size > Challenges.TITLE_MAX_BYTES

        /** The rider's own challenge back in the Studio's fields; null when its file isn't here. */
        fun of(c: Challenge, asset: String?, today: String): StudioState? {
            val spec = c.spec ?: return null
            val b = spec.block
            fun num(v: Int?, unit: Double = 1.0) = v?.let { decimals(it / unit, 1) }.orEmpty()
            val lim = spec.limits
            val w = spec.window
            val base = new(today, c.rules.sport).let { s ->
                s.copy(
                    step = 2, editing = c.coordinate, id = c.rules.id, title = c.rules.title, description = c.rules.description.orEmpty(),
                    emblem = c.rules.emblem ?: s.emblem, env = spec.env ?: "any", kind = b.kind,
                    windowMode = when (w) {
                        is DateWindow.Dates -> "dates"
                        is DateWindow.Rolling -> "rolling"
                        null -> "none"
                    },
                    windowFrom = (w as? DateWindow.Dates)?.from ?: s.windowFrom, windowTo = (w as? DateWindow.Dates)?.to ?: s.windowTo,
                    windowDays = (w as? DateWindow.Rolling)?.days?.toString() ?: s.windowDays, countEarlier = w?.countEarlierInWindow == true,
                    minDurationMin = num(lim?.minDurationS, 60.0), maxAvgHrBpm = num(lim?.maxAvgHrBpm), maxAvgHrPctLthr = num(lim?.maxAvgHrPctLthr),
                    maxDriftPct = num(lim?.maxDriftTenths, 10.0), minWbalPct = num(lim?.minWbalPct),
                )
            }
            val kept = ChallengesManager.medalsOf(b)
            fun medals(text: (Double) -> String) = MEDALS.associateWith { k -> kept?.get(k)?.let(text).orEmpty() }
            return when (b) {
                is BlockSpec.Totals ->
                    base.copy(metric = b.metric, minSessionMin = num(b.minSessionS, 60.0), medals = medals { decimals(it / totalUnit(b.metric), 3) })
                is BlockSpec.Segment -> {
                    val line = b.polyline ?: asset ?: return null
                    base.copy(
                        wormM = b.corridorM, medals = medals(::formatElapsedS),
                        segment = StudioSegment(Challenges.decodePolyline(line), line, b.lengthM, b.startBearingDeg, b.finishBearingDeg, b.minCoveragePct, b.elevation),
                    )
                }
                is BlockSpec.BestEffort -> {
                    val distance = b.metric == "run_distance_s"
                    base.copy(
                        effortMetric = b.metric, effortWindow = if (distance) decimals(b.targetWindow / 1000.0, 3) else decimals(b.targetWindow / 60.0, 2),
                        medals = medals { if (distance) formatElapsedS(it) else decimals(it, 3) },
                    )
                }
                is BlockSpec.Workout -> {
                    val steps = b.steps ?: asset?.let(ChallengeJson::stepsFromJson) ?: return null
                    base.copy(
                        workout = StudioWorkout(steps, b.scale, c.rules.title, b.targetType == "pace"), minCompletedPct = num(b.minCompletedPct),
                        medals = medals { decimals(it, 0) },
                    )
                }
                is BlockSpec.Quest -> base.copy(
                    questMode = b.mode, questParts = b.parts, questSameRide = b.sameRide, questMinParts = (b.minParts ?: 1).toString(),
                    questFixed = if (b.medalRule == "fixed") b.fixedTier ?: "gold" else null,
                )
            }
        }
    }
}

private fun segmentOf(points: List<LatLon>, elevation: List<Int>?): StudioSegment =
    SegmentMatcher.segmentFromTrack(points).let { StudioSegment(it.points, it.polyline, it.lengthM, it.startBearingDeg, it.finishBearingDeg, it.minCoveragePct, elevation) }

/** Reads a segment from a .gpx, .tcx or .fit: its line, and its track when it has heights. */
internal fun segmentFromFile(state: StudioState, name: String, bytes: ByteArray): StudioState {
    fun bad(): Nothing = throw StudioFileException(StudioProblem("ch.studio.segmentNeedFile"))
    val read: Pair<String, List<CropSample>> = runCatching {
        if (name.endsWith(".fit", ignoreCase = true)) {
            val title = name.dropLast(4)
            val ridden = runCatching { FitRecords.readRide(bytes).samples }.getOrDefault(emptyList())
                .filter { s -> s.lat != null && s.lon != null && !(s.lat == 0.0 && s.lon == 0.0) }.map { CropSample(null, it.lat, it.lon, it.altitude) }
            if (ridden.size >= 2) {
                title to ridden
            } else {
                val route = EventRouteCodec.routeFromFile(bytes, name)
                route.name.ifBlank { title } to EventRouteCodec.eventRoutePoints(route).map { CropSample(null, it.lat, it.lon, it.altitude) }
            }
        } else {
            val course = RouteFileParser.parse(bytes.decodeToString(), name)
            course.meta.name to course.points.filter { it.positionLat != null && it.positionLon != null }.map { CropSample(null, it.positionLat, it.positionLon, it.y) }
        }
    }.getOrElse { bad() }
    val samples = read.second
    val heights = samples.mapNotNull { it.altitude?.takeIf(Double::isFinite) }
    // a file without heights reads as flat: that is no profile
    val track = SegmentCrop.trackOf(samples).takeIf { heights.any { h -> h != heights.first() } }
    val elevation = track?.let { SegmentCrop.elevationSamples(it) }
    val segment = runCatching { segmentOf(samples.map { LatLon(it.lat!!, it.lon!!) }, elevation) }.getOrElse { bad() }
    return state.copy(
        crop = null, segment = segment, uploadTrack = track.takeIf { elevation != null },
        title = state.title.ifBlank { read.first.take(Challenges.TITLE_MAX_CHARS) },
    )
}

/** Reads a workout from a .zwo, .erg, .mrc or .txt: its targets as steps. */
internal fun workoutFromFile(state: StudioState, name: String, bytes: ByteArray): StudioState {
    val pace = state.sport == "running"
    val parsed = runCatching { WorkoutFormats.parseToWorkout(bytes.decodeToString(), name) }
        .getOrElse { throw StudioFileException(StudioProblem("ch.studio.workoutNoPower")) }
    val (steps, scale) = stepsFromWorkout(parsed, pace)
    val title = parsed.meta.name.trim().takeIf { it.isNotEmpty() && it != "Workout" } ?: name.substringBeforeLast('.')
    return state.copy(workout = StudioWorkout(steps, scale, title, pace), title = state.title.ifBlank { title.take(Challenges.TITLE_MAX_CHARS) })
}

/** A workout's targets, each interval one step; as shares of threshold (`personal`) or in watts (`absolute`). */
internal fun stepsFromWorkout(w: Workout, pace: Boolean): Pair<List<WorkoutStepV2>, String> {
    val intervals = w.intervals.filter { (it.duration ?: 0.0) > 0 }.map { iv -> iv.duration!! to iv.steps.mapNotNull { s -> s.power?.takeIf { it.isFinite() && it > 0 } } }
    val top = intervals.flatMap { it.second }.maxOrNull() ?: throw StudioFileException(StudioProblem("ch.studio.workoutNoPower"))
    val watts = top > 5
    // a run's workout has shares of threshold pace; a run in watts has no pace to follow
    if (pace && watts) throw StudioFileException(StudioProblem("ch.studio.workoutNoPace"))
    fun target(v: Double) = (if (watts) v else v * 100).roundToInt().toDouble()
    val steps = ArrayList<WorkoutStepV2>()
    for ((duration, powers) in intervals) {
        if (powers.isEmpty()) continue
        val d = duration.roundToInt()
        if (d < 5 && steps.isNotEmpty()) {
            steps[steps.lastIndex] = steps.last().let { it.copy(d = it.d + d) }
            continue
        }
        val from = target(powers.first())
        steps += WorkoutStepV2(maxOf(5, d), from, target(powers.last()).takeIf { it != from }, if (watts) "w" else "pct")
    }
    if (steps.isEmpty()) throw StudioFileException(StudioProblem("ch.studio.workoutNoPower"))
    return steps to if (watts) "absolute" else "personal"
}

private const val M_PER_DEG = 111_195.0

/** For each point, whether it is further than [radiusM] from [line]. */
internal fun outOfWorm(points: List<TrackSample>, line: List<LatLon>, radiusM: Double): List<Boolean> {
    val o = line.firstOrNull()
    if (o == null || line.size < 2) return points.map { true }
    val k = cos(o.lat * PI / 180)
    fun x(lon: Double) = (lon - o.lon) * M_PER_DEG * k
    fun y(lat: Double) = (lat - o.lat) * M_PER_DEG
    return points.map { p ->
        val qx = x(p.lon!!)
        val qy = y(p.lat!!)
        (1 until line.size).none { i ->
            val ax = x(line[i - 1].lon)
            val ay = y(line[i - 1].lat)
            val dx = x(line[i].lon) - ax
            val dy = y(line[i].lat) - ay
            val len2 = (dx * dx + dy * dy).takeIf { it > 0 } ?: 1.0
            val f = (((qx - ax) * dx + (qy - ay) * dy) / len2).coerceIn(0.0, 1.0)
            hypot(qx - (ax + f * dx), qy - (ay + f * dy)) <= radiusM
        }
    }
}

/** A ride's stretch along a segment: from where it comes nearest the start to nearest the finish. */
internal fun stretchNear(samples: List<TrackSample>, line: List<LatLon>): List<TrackSample> {
    if (samples.isEmpty() || line.isEmpty()) return emptyList()
    val k = cos(line.first().lat * PI / 180)
    fun nearest(q: LatLon, from: Int) = (from..samples.lastIndex).minBy { i ->
        hypot((samples[i].lat!! - q.lat) * M_PER_DEG, (samples[i].lon!! - q.lon) * M_PER_DEG * k)
    }
    val i = nearest(line.first(), 0)
    return samples.subList(i, nearest(line.last(), i) + 1)
}
