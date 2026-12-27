package fit.daft.ai.coach

import fit.daft.domain.coach.PlanCheck
import fit.daft.domain.coach.PlanCheckChange
import fit.daft.domain.coach.PlanCheckContext
import fit.daft.domain.coach.PlanCheckResult
import fit.daft.domain.coach.PlanEntryRef
import fit.daft.domain.coach.PlannedAdd
import fit.daft.domain.coach.RideSummaryRef
import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.SimpleWorkout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Pure-Kotlin port of `src/coach/write.js`.
 *
 * Hard invariants:
 * - Serializes writes behind a [Mutex] and commits atomically via [CoachSource.changePlan]
 *   with optimistic revision checking (zero partial writes).
 * - Never modifies or deletes ridden entries (`rideId != null`), `origin == "intervals"`
 *   entries, or season goal events.
 * - Validates every addition/move/cycle through `:core:domain`'s [PlanCheck].
 * - `propose_plan` / `apply_plan` compute a deterministic `p1.<inputHash>.<basisHash>`
 *   handle; re-applying the same handle is idempotent.
 */
class CoachWriteTools(
    private val source: CoachSource,
    private val readTools: CoachReadTools = CoachReadTools(source),
) {
    private val mutex = Mutex()

    private fun isGoal(e: PlanEntry): Boolean = e.kind == "event" || e.event != null
    private fun ftpOf(p: CoachProfile): Double = if (p.ftp > 0.0) p.ftp else 250.0
    private fun r0(x: Double): Int = jsRoundInt(x)

    private fun requireChangeable(entry: PlanEntry?, id: String): PlanEntry {
        if (entry == null || entry.deleted || isGoal(entry)) {
            throw CoachError("No planned workout with id ${id.take(80)}. get_plan gives the ids.")
        }
        if (entry.rideId != null) {
            throw CoachError("That workout has already been ridden; ridden days stay as they are.")
        }
        if (entry.origin == "intervals") {
            throw CoachError("That workout came from intervals.icu; change it there.")
        }
        return entry
    }

    private fun toDomainWorkout(w: SimpleWorkout): Workout = Workout(
        meta = WorkoutMeta(
            name = w.meta.name,
            author = w.meta.author.orEmpty(),
            category = w.meta.category.orEmpty(),
            description = w.meta.description,
            sportType = w.meta.sport ?: "bike",
        ),
        intervals = w.intervals.map { iv ->
            val steps = iv.steps.ifEmpty {
                listOf(
                    fit.daft.training.model.SimpleWorkoutStep(
                        duration = iv.duration ?: 0.0,
                        power = iv.power,
                        cadence = iv.cadence,
                        ramp = iv.ramp,
                    ),
                )
            }
            WorkoutInterval(
                duration = iv.duration ?: steps.sumOf { it.duration },
                steps = steps.map { st ->
                    WorkoutStep(
                        duration = st.duration,
                        power = st.power ?: st.powerStart ?: 0.0,
                        cadence = st.cadence,
                    )
                },
            )
        },
    )

    private suspend fun runCheck(
        entries: List<PlanEntry>,
        change: PlanCheckChange,
    ): PlanCheckResult {
        val p = source.profile()
        val summaries = Merge.countable(source.summaries()).map { s ->
            RideSummaryRef(
                day = s.day,
                tss = s.tss ?: 0.0,
                sport = s.sport,
                hidden = s.hidden,
                zoneSeconds = s.zoneSeconds.takeIf { it.isNotEmpty() },
            )
        }
        val refs = entries.map { e ->
            PlanEntryRef(
                id = e.id,
                day = e.day,
                origin = e.origin,
                rideId = e.rideId,
                deleted = e.deleted,
                kind = e.kind,
                priority = e.event?.priority,
                workout = e.workout?.let { toDomainWorkout(it) },
                name = e.workout?.meta?.name ?: e.event?.name,
            )
        }
        return PlanCheck.checkPlan(
            PlanCheckContext(
                today = source.today(),
                ftp = ftpOf(p),
                ready = true,
                summaries = summaries,
                entries = refs,
            ),
            change,
        )
    }

    private fun findingsJson(result: PlanCheckResult): JsonArray = buildJsonArray {
        for (f in result.findings) {
            add(
                buildJsonObject {
                    put("rule", f.rule)
                    f.day?.let { put("day", it) }
                    f.weekOf?.let { put("week_of", it) }
                    put("message", f.message)
                },
            )
        }
    }

    private fun weeksJson(result: PlanCheckResult): JsonArray = buildJsonArray {
        for (w in result.weeks) {
            add(
                buildJsonObject {
                    put("week_of", w.weekOf)
                    w.phase?.let { put("phase", it) }
                    put("tss", w.tss)
                    put("fitness_start", w.fitnessStart)
                    put("fitness_end", w.fitnessEnd)
                    put("fitness_change", w.fitnessChange)
                },
            )
        }
    }

    private fun proposalHandle(days: List<Triple<String, SimpleWorkout, Pair<String?, String?>>>, basis: String): String {
        val inputCanonical = buildJsonArray {
            for ((day, workout, meta) in days) {
                add(
                    buildJsonObject {
                        put("day", day)
                        put("name", workout.meta.name)
                        put("intervals", workout.intervals.size)
                        put("duration", workout.intervals.sumOf { it.duration ?: 0.0 })
                        meta.first?.let { put("week_of", it) }
                        meta.second?.let { put("focus", it) }
                    },
                )
            }
        }.toString()
        val inputHash = aiSha256Hex(inputCanonical.encodeToByteArray()).take(32)
        val basisHash = aiSha256Hex(basis.encodeToByteArray()).take(32)
        return "p1.$inputHash.$basisHash"
    }

    private fun planBasis(entries: List<PlanEntry>, ftp: Double, today: String): String {
        val active = entries.filter { !it.deleted && it.day >= today }.sortedWith(compareBy({ it.day }, { it.id }))
        return buildString {
            append(today).append('|').append(r0(ftp)).append('|')
            for (e in active) {
                append(e.id).append(':').append(e.day).append(':').append(e.updatedAt).append(':')
                    .append(e.rideId.orEmpty()).append(';')
            }
        }
    }

    suspend fun planWorkout(args: JsonObject): JsonObject = mutex.withLock {
        val day = readTools.checkDay(strArg(args, "day"))
        val workout = WorkoutDescriber.resolveWorkout(args, source.library(), source.thresholds().runningPace)
        val checkResult = run {
            val entries = source.planEntries()
            runCheck(entries, PlanCheckChange(add = listOf(PlannedAdd(day, toDomainWorkout(workout)))))
        }
        if (!checkResult.passed) {
            return@withLock buildJsonObject {
                put("planned", false)
                put("findings", findingsJson(checkResult))
                put("weeks", weeksJson(checkResult))
                put("note", "Not added: fix the problems above and try again.")
            }
        }
        val rev = source.planRevision()
        val ftp = ftpOf(source.profile())
        val entryId = "ai-${aiSha256Hex("${source.nowMs()}:$day:${workout.meta.name}".encodeToByteArray()).take(16)}"
        val entry = PlanEntry(
            id = entryId,
            day = day,
            origin = "ai",
            workout = workout,
            updatedAt = source.nowMs(),
            deleted = false,
            dirty = true,
        )
        source.changePlan(expectedRevision = rev) { current ->
            current + entry
        }
        buildJsonObject {
            put("planned", true)
            put("entry_id", entryId)
            put("day", day)
            put("name", workout.meta.name)
            put("planned_tss", r0(Plan.plannedTss(workout, ftp) ?: 0.0))
            put("findings", findingsJson(checkResult))
            put("weeks", weeksJson(checkResult))
        }
    }

    suspend fun movePlanned(args: JsonObject): JsonObject = mutex.withLock {
        val id = strArg(args, "entry_id") ?: throw CoachError("Give entry_id from get_plan.")
        val to = readTools.checkDay(strArg(args, "to"), "to")
        val rev = source.planRevision()
        val entries = source.planEntries()
        val target = requireChangeable(entries.firstOrNull { it.id == id }, id)
        val from = target.day
        if (from == to) {
            return@withLock buildJsonObject {
                put("moved", true)
                put("entry_id", id)
                put("name", target.workout?.meta?.name ?: "")
                put("from", from)
                put("to", to)
                put("note", "Already on $to.")
            }
        }
        val checkResult = runCheck(entries, PlanCheckChange(move = mapOf(id to to)))
        if (!checkResult.passed) {
            return@withLock buildJsonObject {
                put("moved", false)
                put("entry_id", id)
                put("from", from)
                put("to", to)
                put("findings", findingsJson(checkResult))
                put("weeks", weeksJson(checkResult))
                put("note", "Not moved: fix the problems above and try again.")
            }
        }
        source.changePlan(expectedRevision = rev) { current ->
            val checked = requireChangeable(current.firstOrNull { it.id == id }, id)
            current.map { e ->
                if (e.id == checked.id) e.copy(day = to, updatedAt = source.nowMs(), dirty = true) else e
            }
        }
        buildJsonObject {
            put("moved", true)
            put("entry_id", id)
            put("name", target.workout?.meta?.name ?: "")
            put("from", from)
            put("to", to)
            put("findings", findingsJson(checkResult))
            put("weeks", weeksJson(checkResult))
        }
    }

    suspend fun removePlanned(args: JsonObject): JsonObject = mutex.withLock {
        val id = strArg(args, "entry_id") ?: throw CoachError("Give entry_id from get_plan.")
        val rev = source.planRevision()
        val entries = source.planEntries()
        val target = requireChangeable(entries.firstOrNull { it.id == id }, id)
        source.changePlan(expectedRevision = rev) { current ->
            val checked = requireChangeable(current.firstOrNull { it.id == id }, id)
            current.map { e ->
                if (e.id == checked.id) e.copy(deleted = true, updatedAt = source.nowMs(), dirty = true) else e
            }
        }
        buildJsonObject {
            put("removed", true)
            put("entry_id", id)
            put("name", target.workout?.meta?.name ?: "")
            put("day", target.day)
        }
    }

    private suspend fun parseProposalDays(args: JsonObject): List<Triple<String, SimpleWorkout, Pair<String?, String?>>> {
        val daysArr = args["days"] as? JsonArray
            ?: throw CoachError("Give days: [{day, workout_id | workout}, ...].")
        if (daysArr.isEmpty() || daysArr.size > 200) {
            throw CoachError("A plan proposal needs 1 to 200 days.")
        }
        val lib = source.library()
        val pace = source.thresholds().runningPace
        return daysArr.map { el ->
            val obj = el as? JsonObject ?: throw CoachError("Each day must be an object with day and workout.")
            val day = readTools.checkDay(strArg(obj, "day"))
            val workout = WorkoutDescriber.resolveWorkout(obj, lib, pace)
            val weekOf = strArg(obj, "week_of")
            val focus = strArg(obj, "focus")
            Triple(day, workout, weekOf to focus)
        }
    }

    suspend fun proposePlan(args: JsonObject): JsonObject = mutex.withLock {
        val parsedDays = parseProposalDays(args)
        val entries = source.planEntries()
        val ftp = ftpOf(source.profile())
        val checkResult = runCheck(
            entries,
            PlanCheckChange(add = parsedDays.map { (d, w, m) -> PlannedAdd(d, toDomainWorkout(w), m.first, m.second) }),
        )
        val basis = planBasis(entries, ftp, source.today())
        val handle = proposalHandle(parsedDays, basis)
        val replaceDays = parsedDays.map { it.first }.toSet()
        val replaces = entries.filter { !it.deleted && !isGoal(it) && it.rideId == null && it.origin != "intervals" && it.day in replaceDays }
        buildJsonObject {
            put("passed", checkResult.passed)
            if (checkResult.passed) put("proposal_id", handle)
            strArg(args, "goal")?.let { put("goal", it) }
            put("findings", findingsJson(checkResult))
            put("weeks", weeksJson(checkResult))
            put(
                "days",
                buildJsonArray {
                    for ((d, w, _) in parsedDays) {
                        add(
                            buildJsonObject {
                                put("day", d)
                                put("name", w.meta.name)
                                put("planned_tss", r0(Plan.plannedTss(w, ftp) ?: 0.0))
                                put("duration_s", jsRoundInt(w.intervals.sumOf { it.duration ?: 0.0 }))
                            },
                        )
                    }
                },
            )
            put(
                "replaces",
                buildJsonArray {
                    for (r in replaces) {
                        add(
                            buildJsonObject {
                                put("entry_id", r.id)
                                put("day", r.day)
                                put("name", r.workout?.meta?.name ?: "")
                            },
                        )
                    }
                },
            )
        }
    }

    suspend fun applyPlan(args: JsonObject): JsonObject = mutex.withLock {
        val expectedHandle = strArg(args, "proposal_id")
            ?: throw CoachError("Give the proposal_id returned by propose_plan.")
        val parsedDays = parseProposalDays(args)
        val rev = source.planRevision()
        val entries = source.planEntries()
        val ftp = ftpOf(source.profile())
        val handleClean = expectedHandle.replace(Regex("""[^A-Za-z0-9]"""), "").take(64)

        // Idempotent check: already applied?
        val already = entries.filter { !it.deleted && it.id.startsWith("ai-$handleClean-") }
        if (already.size == parsedDays.size && already.isNotEmpty()) {
            return@withLock buildJsonObject {
                put("applied", true)
                put("already", true)
                put(
                    "planned",
                    buildJsonArray {
                        for (e in already) {
                            add(
                                buildJsonObject {
                                    put("entry_id", e.id)
                                    put("day", e.day)
                                    put("name", e.workout?.meta?.name ?: "")
                                },
                            )
                        }
                    },
                )
                put("replaced", buildJsonArray {})
                put("findings", buildJsonArray {})
            }
        }

        val basis = planBasis(entries, ftp, source.today())
        val recomputed = proposalHandle(parsedDays, basis)
        if (recomputed != expectedHandle) {
            throw CoachError(
                "The plan changed since propose_plan ($expectedHandle != $recomputed). Call propose_plan again.",
                code = "conflict",
            )
        }

        val checkResult = runCheck(
            entries,
            PlanCheckChange(add = parsedDays.map { (d, w, m) -> PlannedAdd(d, toDomainWorkout(w), m.first, m.second) }),
        )
        if (!checkResult.passed) {
            return@withLock buildJsonObject {
                put("applied", false)
                put("already", false)
                put("planned", buildJsonArray {})
                put("replaced", buildJsonArray {})
                put("findings", findingsJson(checkResult))
                put("note", "Plan check no longer passes; nothing was written.")
            }
        }

        val nowMs = source.nowMs()
        val replaceDays = parsedDays.map { it.first }.toSet()
        val plannedCreated = ArrayList<PlanEntry>()
        val replacedRows = ArrayList<PlanEntry>()

        source.changePlan(expectedRevision = rev) { current ->
            val next = ArrayList<PlanEntry>(current.size + parsedDays.size)
            for (e in current) {
                if (!e.deleted && !isGoal(e) && e.day in replaceDays) {
                    if (e.rideId != null) {
                        throw CoachError("Cannot overwrite ridden workout on ${e.day}.", code = "conflict")
                    }
                    if (e.origin == "intervals") {
                        throw CoachError("Cannot overwrite intervals.icu workout on ${e.day}.", code = "conflict")
                    }
                    val tomb = e.copy(deleted = true, updatedAt = nowMs, dirty = true)
                    next += tomb
                    replacedRows += tomb
                } else {
                    next += e
                }
            }
            parsedDays.forEachIndexed { idx, (day, workout, _) ->
                val suffix = if (parsedDays.count { it.first == day } > 1) "-$idx" else ""
                val entry = PlanEntry(
                    id = "ai-$handleClean-$day$suffix",
                    day = day,
                    origin = "ai",
                    workout = workout,
                    updatedAt = nowMs,
                    deleted = false,
                    dirty = true,
                )
                next += entry
                plannedCreated += entry
            }
            next
        }

        buildJsonObject {
            put("applied", true)
            put("already", false)
            put(
                "planned",
                buildJsonArray {
                    for (e in plannedCreated) {
                        add(
                            buildJsonObject {
                                put("entry_id", e.id)
                                put("day", e.day)
                                put("name", e.workout?.meta?.name ?: "")
                            },
                        )
                    }
                },
            )
            put(
                "replaced",
                buildJsonArray {
                    for (e in replacedRows) {
                        add(
                            buildJsonObject {
                                put("entry_id", e.id)
                                put("day", e.day)
                                put("name", e.workout?.meta?.name ?: "")
                            },
                        )
                    }
                },
            )
            put("findings", findingsJson(checkResult))
        }
    }

    private fun strArg(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }
}
