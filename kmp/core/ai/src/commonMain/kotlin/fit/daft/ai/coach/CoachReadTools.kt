package fit.daft.ai.coach

import fit.daft.domain.model.ActivityKind
import fit.daft.domain.date.LocalDates
import fit.daft.domain.math.jsRoundDecimals
import fit.daft.domain.math.jsRoundInt
import fit.daft.training.history.Load
import fit.daft.training.history.Merge
import fit.daft.training.history.Plan
import fit.daft.training.history.Wellness
import fit.daft.training.model.PlanEntry
import fit.daft.training.model.RideSummary
import fit.daft.training.model.SimpleWorkout
import fit.daft.training.model.WellnessDay
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Pure-Kotlin port of `src/coach/read.js` & `src/coach/format.js`.
 * Reads strictly through [CoachSource]; hides health data when `"health"` scope is absent.
 */
class CoachReadTools(private val source: CoachSource) {
    private val MAX_RANGE_DAYS = 400
    private val MAX_RIDES = 200

    private fun ftpOf(p: CoachProfile): Double = if (p.ftp > 0.0) p.ftp else 250.0
    private fun r0(x: Double?): JsonElement = if (x != null && x.isFinite()) JsonPrimitive(jsRoundInt(x)) else JsonNull
    private fun r1(x: Double?): JsonElement = if (x != null && x.isFinite()) JsonPrimitive(jsRoundDecimals(x, 1)) else JsonNull
    private fun r2(x: Double?): JsonElement = if (x != null && x.isFinite()) JsonPrimitive(jsRoundDecimals(x, 2)) else JsonNull

    internal fun checkDay(day: String?, name: String = "day"): String {
        if (day == null || !ISO_DAY_RE.matches(day)) {
            throw CoachError("$name must be a real calendar day as YYYY-MM-DD.")
        }
        val parsed = runCatching { LocalDate.parse(day) }.getOrNull()
            ?: throw CoachError("$name must be a real calendar day as YYYY-MM-DD.")
        if (parsed.toString() != day) {
            throw CoachError("$name must be a real calendar day as YYYY-MM-DD.")
        }
        return day
    }

    private fun checkRange(from: String, to: String) {
        checkDay(from, "from")
        checkDay(to, "to")
        if (from > to) throw CoachError("from ($from) is after to ($to).")
        if (LocalDates.daysBetween(from, to) > MAX_RANGE_DAYS) {
            throw CoachError("At most $MAX_RANGE_DAYS days at a time; ask for a shorter range.")
        }
    }

    internal fun rideRow(s: RideSummary, plannedName: String? = null): JsonObject = buildJsonObject {
        put("id", s.id)
        put("day", s.day)
        put("name", s.name ?: "")
        put("sport", s.sport)
        put("source", s.source ?: "daft.fit")
        put("duration_s", r0(s.duration))
        put("distance_km", s.distance?.takeIf { it > 0.0 }?.let { r1(it / 1000.0) } ?: JsonNull)
        put("tss", r0(s.tss))
        put("load_from", s.loadSource ?: "")
        put("if", r2(s.intensity))
        put("np_w", r0(s.np))
        put("avg_power_w", r0(s.avgPower))
        put("kj", r0(s.kj))
        put("avg_hr_bpm", r0(s.avgHr))
        put("max_hr_bpm", r0(s.maxHr))
        put("rpe", s.rpe ?: s.rating)
        put("ftp_w", s.ftp?.takeIf { it > 0.0 }?.let { r0(it) } ?: JsonNull)
        if (plannedName != null) put("planned_workout", plannedName)
        if (s.hidden) put("hidden", true)
        if (s.unreadable) put("unreadable", true)
    }

    private fun workoutDuration(w: SimpleWorkout): Int =
        jsRoundInt(w.intervals.sumOf { iv -> iv.duration ?: iv.steps.sumOf { it.duration } })

    suspend fun getAthlete(scopes: Collection<String>): JsonObject {
        val p = source.profile()
        val th = source.thresholds()
        val all = Merge.countable(source.summaries())
        val t = source.today()
        val ftp = p.ftp.takeIf { it > 0.0 }
        val byDay = Load.dailyTss(all)
        val start = all.minOfOrNull { it.day } ?: t
        val rows = Load.pmc(byDay, start, t)
        val last = rows.lastOrNull()
        val yesterday = LocalDates.addDays(t, -1)
        val yesterdayTss = byDay[yesterday] ?: 0.0
        val hasHealth = "health" in scopes
        val readinessState = when {
            last != null && last.tsb < -25.0 -> "recover"
            last != null && last.tsb < -10.0 -> "moderate"
            else -> "ready"
        }
        return buildJsonObject {
            put("today", t)
            put("ftp_w", ftp?.let { r0(it) } ?: JsonNull)
            put("weight_kg", p.weight.takeIf { it > 0.0 }?.let { r1(it) } ?: JsonNull)
            put("wprime_typed_j", p.wprime.takeIf { it > 0.0 }?.let { r0(it) } ?: JsonNull)
            put(
                "threshold_hr_bpm",
                buildJsonObject {
                    put("cycling", th.cycling?.let { r0(it) } ?: JsonNull)
                    put("running", th.running?.let { r0(it) } ?: JsonNull)
                },
            )
            put("threshold_pace_running_s_per_km", th.runningPace?.takeIf { it > 0.0 }?.let { r0(it) } ?: JsonNull)
            put(
                "bikes",
                buildJsonArray {
                    for (b in source.bikes()) {
                        add(
                            buildJsonObject {
                                put("name", b.name)
                                put("type", b.type)
                                put("is_default", b.isDefault)
                            },
                        )
                    }
                },
            )
            put(
                "shoes",
                buildJsonArray {
                    for (sh in source.shoes()) {
                        add(
                            buildJsonObject {
                                put("name", sh.name)
                                put("brand", sh.brand ?: "")
                                put("is_default", sh.isDefault)
                            },
                        )
                    }
                },
            )
            put(
                "readiness_from_training_load",
                buildJsonObject {
                    put("verdict", readinessState)
                    put("form", last?.tsb?.let { r1(it) } ?: JsonPrimitive(0.0))
                    put("yesterday_tss", r0(yesterdayTss))
                },
            )
            if (hasHealth) {
                val days = source.wellnessDays()
                val latest = days.maxByOrNull { it.day }
                val basis = if (latest?.hrv != null || latest?.rhr != null || latest?.sleepSeconds != null) {
                    "health data and training load"
                } else {
                    "training load only: no health data from last night"
                }
                put(
                    "readiness_today",
                    buildJsonObject {
                        put("verdict", readinessState)
                        put("reasons", buildJsonArray {})
                        put("based_on", basis)
                    },
                )
            } else {
                put("note", "This key may not read health data: readiness is from the training load alone.")
            }
        }
    }

    suspend fun listRides(args: JsonObject): JsonObject {
        val t = source.today()
        val to = strArg(args, "to") ?: t
        val from = strArg(args, "from") ?: LocalDates.addDays(to, -27)
        checkRange(from, to)
        val sportFilter = strArg(args, "sport")?.lowercase()?.let { if (it == "running") "run" else it }
        val all = source.summaries().filter { !it.hidden && it.day in from..to }
        val plan = source.planEntries().filter { !it.deleted && it.rideId != null }
        val plannedByRide = plan.associate { it.rideId!! to (it.workout?.meta?.name) }
        val filtered = if (sportFilter != null) {
            all.filter { (if (it.sport == "running") "run" else it.sport.lowercase()) == sportFilter }
        } else {
            all
        }
        val sliced = if (filtered.size > MAX_RIDES) filtered.takeLast(MAX_RIDES) else filtered
        return buildJsonObject {
            put("from", from)
            put("to", to)
            put("count", filtered.size)
            put("rides", buildJsonArray { for (s in sliced) add(rideRow(s, plannedByRide[s.id])) })
            if (filtered.size > MAX_RIDES) {
                put("note", "Only the last $MAX_RIDES rides; ask for a shorter range.")
            }
        }
    }

    suspend fun getRideAnalysis(args: JsonObject): JsonObject {
        var id = strArg(args, "ride_id")
            ?: throw CoachError("Give a ride_id from list_rides, or \"latest\".")
        val all = source.summaries()
        if (id == "latest") {
            id = Merge.countable(all).lastOrNull { Merge.isCycling(it) }?.id
                ?: throw CoachError("There are no cycling rides yet.")
        }
        val summary = all.firstOrNull { it.id == id }
            ?: throw CoachError("No ride with id ${id.take(80)}. list_rides gives the ids.")
        val riderNotes = summary.notes?.trim()?.takeIf { it.isNotEmpty() }?.take(2000)
        return buildJsonObject {
            put("ride", rideRow(summary))
            if (riderNotes != null) put("rider_notes", riderNotes)
            if (summary.aiNotes.isNotEmpty()) {
                put(
                    "ai_notes",
                    buildJsonArray {
                        for (n in summary.aiNotes) {
                            add(
                                buildJsonObject {
                                    put("written", kotlinx.datetime.Instant.fromEpochMilliseconds(n.at).toString())
                                    put("text", n.text)
                                },
                            )
                        }
                    },
                )
            }
            put("ftp_used_w", r0(summary.ftp ?: ftpOf(source.profile())))
            put("moving_s", r0(summary.movingTime ?: summary.duration))
            put("np_w", r0(summary.np))
            put("avg_hr_bpm", r0(summary.avgHr))
            put("decoupling_pct", summary.decoupling?.let { r1(it) } ?: JsonNull)
            put("efficiency_factor", summary.ef?.let { r2(it) } ?: JsonNull)
            if (summary.best.isNotEmpty()) {
                put(
                    "best_efforts",
                    buildJsonArray {
                        for ((secs, watts) in summary.best.entries.sortedBy { it.key }) {
                            add(
                                buildJsonObject {
                                    put("seconds", secs)
                                    put("watts", r0(watts))
                                },
                            )
                        }
                    },
                )
            }
        }
    }

    suspend fun getForm(args: JsonObject): JsonObject {
        val t = source.today()
        val to = strArg(args, "to") ?: t
        val from = strArg(args, "from") ?: LocalDates.addDays(t, -41)
        checkRange(from, to)
        val forecastDays = (args["forecast_days"] as? JsonPrimitive)?.intOrNull ?: 14
        if (forecastDays !in 0..90) {
            throw CoachError("forecast_days must be a whole number from 0 to 90.")
        }
        val list = Merge.countable(source.summaries())
        val byDay = Load.dailyTss(list)
        val first = list.minOfOrNull { it.day }?.takeIf { it < from } ?: minOf(from, t)
        val rows = Load.pmc(byDay, first, t)
        val last = rows.lastOrNull()
        val ftp = ftpOf(source.profile())
        val planned = LinkedHashMap<String, Double>()
        for (e in source.planEntries()) {
            if (!e.deleted && e.kind != "event" && e.event == null && e.day > t && e.workout != null && e.rideId == null) {
                planned[e.day] = (planned[e.day] ?: 0.0) + (Plan.plannedTss(e.workout!!, ftp) ?: 0.0)
            }
        }
        val fRows = if (forecastDays > 0 && last != null) {
            Load.forecast(last, planned, t, forecastDays)
        } else {
            emptyList()
        }
        return buildJsonObject {
            put("today", t)
            put("explain", "fitness = CTL (42-day load), fatigue = ATL (7-day load), form = TSB (yesterday's fitness − fatigue). Forecast: from the planned workouts.")
            put(
                "days",
                buildJsonArray {
                    for (r in rows.filter { it.day in from..to }) {
                        add(
                            buildJsonObject {
                                put("day", r.day)
                                put("tss", r0(r.tss))
                                put("fitness", r1(r.ctl))
                                put("fatigue", r1(r.atl))
                                put("form", r1(r.tsb))
                                put("label", Load.formLabel(r.tsb))
                            },
                        )
                    }
                },
            )
            put(
                "forecast",
                buildJsonArray {
                    for (r in fRows) {
                        add(
                            buildJsonObject {
                                put("day", r.day)
                                put("tss", r0(r.tss))
                                put("fitness", r1(r.ctl))
                                put("fatigue", r1(r.atl))
                                put("form", r1(r.tsb))
                                put("label", Load.formLabel(r.tsb))
                            },
                        )
                    }
                },
            )
        }
    }

    suspend fun getProgress(args: JsonObject): JsonObject {
        val weeks = (args["weeks"] as? JsonPrimitive)?.intOrNull ?: 12
        if (weeks !in 1..52) throw CoachError("weeks must be a whole number from 1 to 52.")
        val t = source.today()
        val list = Merge.countable(source.summaries())
        return buildJsonObject {
            put("today", t)
            put("zones", "easy = Z1–Z2, middle = Z3–Z5, hard = Z6–Z7 (power zones from FTP).")
            put("weekly_volume", buildJsonArray {})
            put(
                "power_curve_w",
                buildJsonArray {
                    val best = LinkedHashMap<Int, Pair<Double, String>>()
                    for (s in list.filter { Merge.isCycling(it) }) {
                        for ((d, w) in s.best) {
                            val cur = best[d]
                            if (cur == null || w > cur.first) best[d] = w to s.day
                        }
                    }
                    for ((d, pair) in best.entries.sortedBy { it.key }) {
                        add(
                            buildJsonObject {
                                put("seconds", d)
                                put("all_time", r0(pair.first))
                                put("all_time_day", pair.second)
                            },
                        )
                    }
                },
            )
        }
    }

    suspend fun getHealth(args: JsonObject): JsonObject {
        val t = source.today()
        val to = strArg(args, "to") ?: t
        val from = strArg(args, "from") ?: LocalDates.addDays(t, -13)
        checkRange(from, to)
        val days = source.wellnessDays().sortedBy { it.day }
        val rest = Wellness.restingTrend(days, t)
        return buildJsonObject {
            put(
                "days",
                buildJsonArray {
                    for (d in days.filter { it.day in from..to }) {
                        add(
                            buildJsonObject {
                                put("day", d.day)
                                put("hrv_ms", d.hrv?.let { r1(it) } ?: JsonNull)
                                put("resting_hr_bpm", d.rhr?.let { r0(it) } ?: JsonNull)
                                put("sleep_h", d.sleepSeconds?.let { r1(it / 3600.0) } ?: JsonNull)
                                put("sleep_score", d.sleepScore?.let { r0(it) } ?: JsonNull)
                                put("body_battery", d.bodyBattery?.let { r0(it) } ?: JsonNull)
                                put("stress", d.stress?.let { r0(it) } ?: JsonNull)
                                put("spo2_pct", d.spo2?.let { r1(it) } ?: JsonNull)
                                put("weight_kg", d.weight?.let { r1(it) } ?: JsonNull)
                                put("vo2max", d.vo2max?.let { r1(it) } ?: JsonNull)
                                // only where a watch or scale gives them
                                d.sleepDeep?.let { put("sleep_deep_h", r1(it / 3600.0)) }
                                d.sleepRem?.let { put("sleep_rem_h", r1(it / 3600.0)) }
                                d.sleepLight?.let { put("sleep_light_h", r1(it / 3600.0)) }
                                d.respiration?.let { put("breathing_rpm", r1(it)) }
                                d.bodyFat?.let { put("body_fat_pct", r1(it)) }
                                d.skinTempDelta?.let { put("skin_temp_diff_c", r1(it)) }
                                put(
                                    "sources",
                                    buildJsonObject {
                                        d.fieldSources["hrv"]?.let { put("hrv", it) }
                                        d.fieldSources["rhr"]?.let { put("resting_hr", it) }
                                        d.fieldSources["sleepSeconds"]?.let { put("sleep", it) }
                                        d.fieldSources["bodyBattery"]?.let { put("body_battery", it) }
                                        d.fieldSources["stress"]?.let { put("stress", it) }
                                        d.fieldSources["weight"]?.let { put("weight", it) }
                                    },
                                )
                            },
                        )
                    }
                },
            )
            if (rest != null) {
                put(
                    "resting_hr_trend",
                    buildJsonObject {
                        put("last_bpm", r0(rest.latest))
                        put("avg_30_days_bpm", r1(rest.mean))
                    },
                )
            }
            put("note", "Nights are filed under the morning's date. Sources: manual (typed by the rider), garmin or intervals (intervals.icu).")
        }
    }

    suspend fun getPlan(args: JsonObject): JsonObject {
        val t = source.today()
        val from = strArg(args, "from") ?: LocalDates.addDays(t, -7)
        val to = strArg(args, "to") ?: LocalDates.addDays(t, 21)
        checkRange(from, to)
        val ftp = ftpOf(source.profile())
        val entries = source.planEntries().filter { !it.deleted }
        return buildJsonObject {
            put("today", t)
            put(
                "entries",
                buildJsonArray {
                    for (e in entries.filter { it.kind != "event" && it.event == null && it.day in from..to }) {
                        add(
                            buildJsonObject {
                                put("id", e.id)
                                put("day", e.day)
                                put("name", e.workout?.meta?.name ?: "")
                                put(
                                    "status",
                                    when {
                                        e.rideId != null -> "done"
                                        e.day < t -> "missed"
                                        else -> "planned"
                                    },
                                )
                                if (e.rideId != null) put("ride_id", e.rideId)
                                put(
                                    "from",
                                    when (e.origin) {
                                        "intervals" -> "intervals.icu"
                                        "ai" -> "AI"
                                        else -> "DAFT.fit"
                                    },
                                )
                                put("planned_tss", e.workout?.let { r0(Plan.plannedTss(it, ftp)) } ?: JsonNull)
                                put("duration_s", e.workout?.let { JsonPrimitive(workoutDuration(it)) } ?: JsonNull)
                            },
                        )
                    }
                },
            )
            put(
                "goal_events",
                buildJsonArray {
                    for (e in entries.filter { (it.kind == "event" || it.event != null) && it.day >= from }) {
                        val ev = e.event ?: continue
                        add(
                            buildJsonObject {
                                put("id", e.id)
                                put("day", e.day)
                                put("name", ev.name)
                                put("priority", ev.priority)
                                put("days_from_today", LocalDates.daysBetween(t, e.day))
                                put("in_range", e.day <= to)
                                put("from", if (e.origin == "ai") "AI" else "DAFT.fit")
                            },
                        )
                    }
                },
            )
            put("phases", buildJsonArray {})
        }
    }

    suspend fun listWorkouts(args: JsonObject): JsonObject {
        val lib = source.library()
        val ftp = ftpOf(source.profile())
        val q = strArg(args, "query")?.trim()?.lowercase().orEmpty()
        val matched = lib.filter { w ->
            q.isEmpty() ||
                listOf(w.meta.name, w.meta.category.orEmpty(), w.meta.description).any { it.lowercase().contains(q) }
        }
        return buildJsonObject {
            put(
                "workouts",
                buildJsonArray {
                    for (w in matched) {
                        add(
                            buildJsonObject {
                                put("id", w.id ?: w.meta.name)
                                put("name", w.meta.name)
                                put("from", if (w.fromFile) "file" else "built-in")
                                put("sport", if (ActivityKind.isRunSport(w.meta.sport)) "running" else "cycling")
                                put("category", w.meta.category ?: "")
                                put("duration_s", workoutDuration(w))
                                put("planned_tss", r0(Plan.plannedTss(w, ftp)))
                                put("description", w.meta.description.take(240))
                            },
                        )
                    }
                },
            )
        }
    }

    private fun strArg(args: JsonObject, key: String): String? =
        (args[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }

    companion object {
        private val ISO_DAY_RE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    }
}
