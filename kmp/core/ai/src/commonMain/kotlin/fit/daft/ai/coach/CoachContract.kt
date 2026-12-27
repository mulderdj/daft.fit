package fit.daft.ai.coach

import fit.daft.domain.coach.SecretDetectedException
import fit.daft.domain.coach.SecretGuard
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull

/**
 * Exact Kotlin port of `electron/ai-contract.cjs`: scopes, 14 tool permissions,
 * error messages, output field allowlists (`allow`), and `assertNoSecrets`.
 */
object CoachContract {
    val SCOPES: List<String> = listOf("read", "health", "plan", "notes")

    val TOOLS: Map<String, String> = mapOf(
        "get_athlete" to "read",
        "list_rides" to "read",
        "get_ride_analysis" to "read",
        "get_form" to "read",
        "get_progress" to "read",
        "get_plan" to "read",
        "list_workouts" to "read",
        "get_health" to "health",
        "plan_workout" to "plan",
        "move_planned" to "plan",
        "remove_planned" to "plan",
        "propose_plan" to "plan",
        "apply_plan" to "plan",
        "add_ride_note" to "notes",
    )

    val ERRORS: Map<String, String> = mapOf(
        "bad-request" to "DAFT.fit did not understand this request.",
        "bad-key" to "This AI access key is not valid (any more). Create one in DAFT.fit: Account, AI access.",
        "no-health" to "This key may not read health data. The rider can create a key with health data allowed in DAFT.fit: Account, AI access.",
        "no-plan" to "This key may not plan or change workouts. The rider can create a key that may change the plan in DAFT.fit: Account, AI access.",
        "no-notes" to "This key may not write notes on rides. The rider can create a key that may in DAFT.fit: Account, AI access.",
        "no-read" to "This key may not read training. The rider can create another key in DAFT.fit: Account, AI access.",
        "not-ready" to "DAFT.fit is still starting. Try again in a few seconds.",
        "other-rider" to "This key belongs to another athlete than the one open in DAFT.fit. Open that athlete in the app first.",
        "busy" to "DAFT.fit is busy with other requests. Try again in a moment.",
        "timeout" to "DAFT.fit took too long to answer. Try again, or ask for a shorter period.",
        "too-large" to "The answer is too large. Ask for a shorter period.",
        "refused" to "DAFT.fit held this answer back: it contains something that looks like a key or password.",
        "failed" to "Something went wrong in DAFT.fit.",
    )

    const val MAX_SECRET_DEPTH: Int = 12
    private val MAP_KEY_RE = Regex("""^[A-Za-z0-9][A-Za-z0-9_.: -]{0,39}$""")
    private val SECRET_KEY_NAME = Regex(
        """secret|private|privkey|nsec|ncryptsec|seed|mnemonic|password|passphrase|api[-_ ]?key|token|bearer|authorization|credential""",
        RegexOption.IGNORE_CASE,
    )
    private val SECRET_VALUE = Regex(
        """(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]{50,}|^\s*(?:nsec1|ncryptsec1)[02-9ac-hj-np-z]+\s*$|(?:^|[^a-z0-9_-])(?:bearer\s+[a-z0-9._~+/=-]{16,}|dft_[a-z0-9_-]{43})""",
        RegexOption.IGNORE_CASE,
    )

    sealed class Shape {
        data object Value : Shape()
        data class ListOf(val element: Shape) : Shape()
        data class MapOf(val value: Shape) : Shape()
        data class Health(val inner: Shape) : Shape()
        data class Obj(val fields: Map<String, Shape>) : Shape()
    }

    private fun values(names: String): Map<String, Shape> =
        names.trim().split(Regex("""\s+""")).associateWith { Shape.Value }

    private fun obj(vararg pairs: Pair<String, Shape>): Shape.Obj = Shape.Obj(linkedMapOf(*pairs))
    private fun objMap(base: Map<String, Shape>, vararg extras: Pair<String, Shape>): Shape.Obj =
        Shape.Obj(LinkedHashMap(base).apply { putAll(extras) })

    private val V = Shape.Value

    private val RIDE = objMap(
        values(
            "id day start name sport source duration_s distance_km tss load_from if np_w avg_power_w kj avg_hr_bpm max_hr_bpm rpe ftp_w planned_workout hidden unreadable",
        ),
    )
    private val ONE_STEP_FIELDS = values("duration_s power_pct power_pct_from power_pct_to power_w slope_pct free_ride cadence_rpm all_out")
    private val ONE_STEP = Shape.Obj(ONE_STEP_FIELDS)
    private val STEPS = Shape.ListOf(objMap(ONE_STEP_FIELDS, "repeat" to V, "steps" to Shape.ListOf(ONE_STEP)))
    private val FORM_DAY = objMap(values("day tss fitness fatigue form label"))
    private val VOLUME_FIELDS = values("activities hours tss cycling_kj") + ("by_sport" to Shape.MapOf(Shape.Obj(values("activities hours tss"))))
    private val VOLUME = Shape.Obj(VOLUME_FIELDS)
    private val DURABILITY = Shape.ListOf(Shape.Obj(values("week_of watts fresh_90d_w retained_pct ride day")))
    private val AFTER = obj("best_5min" to DURABILITY, "best_20min" to DURABILITY)
    private val FINDINGS = Shape.ListOf(Shape.Obj(values("rule day week_of message")))
    private val PLAN_WEEKS = Shape.ListOf(Shape.Obj(values("week_of phase focus tss fitness_start fitness_end fitness_change")))
    private val ENTRIES = Shape.ListOf(Shape.Obj(values("entry_id day name")))

    val OUTPUT: Map<String, Shape> = mapOf(
        "get_athlete" to objMap(
            values("today ftp_w weight_kg wprime_typed_j threshold_pace_running_s_per_km note"),
            "threshold_hr_bpm" to Shape.Obj(values("cycling running")),
            "running_model" to obj(
                "critical_speed" to Shape.Obj(values("pace_s_per_km speed_m_s d_prime_m missing")),
                "running_cp" to Shape.Obj(values("cp_w wprime_j device runs missing")),
                "note" to V,
            ),
            "shoes" to Shape.ListOf(Shape.Obj(values("name brand km retire_km runs is_default retired warning"))),
            "bikes" to Shape.ListOf(Shape.Obj(values("name type km hours rides is_default retired service_km since_service_km warning"))),
            "rider_model" to obj(
                "fit" to Shape.Obj(values("cp_w wprime_j r2 missing")),
                "in_use" to Shape.Obj(values("cp_w wprime_j source")),
                "best_power_90_days_w" to Shape.MapOf(V),
            ),
            "power_profile" to objMap(
                values("summary table missing"),
                "rows" to Shape.ListOf(Shape.Obj(values("duration watts w_per_kg category"))),
            ),
            "readiness_from_training_load" to Shape.Obj(values("verdict form yesterday_tss")),
            "readiness_today" to Shape.Health(obj("verdict" to V, "reasons" to Shape.ListOf(V), "based_on" to V)),
        ),
        "list_rides" to objMap(values("from to count note"), "rides" to Shape.ListOf(RIDE)),
        "get_ride_analysis" to objMap(
            values("rider_notes problem ftp_used_w threshold_hr_used_bpm moving_s paused_s laps np_w avg_hr_bpm intervals_from decoupling_pct efficiency_factor"),
            "ride" to RIDE,
            "ai_notes" to Shape.ListOf(Shape.Obj(values("written text"))),
            "run" to objMap(
                values("distance_m moving_s pace_s_per_km gap_s_per_km ngp_s_per_km threshold_pace_s_per_km rtss intensity elevation_gain_m elevation_loss_m pace_hr_decoupling_pct avg_running_power_w"),
                "dynamics" to Shape.Obj(values("cadence_spm step_length_m ground_contact_ms gct_balance_left_pct vertical_oscillation_cm vertical_ratio_pct")),
                "splits" to Shape.ListOf(Shape.Obj(values("km distance_m time_s pace_s_per_km gap_s_per_km avg_hr_bpm cadence_spm gain_m loss_m"))),
            ),
            "planned_workout" to obj("name" to V, "duration_s" to V, "steps" to STEPS),
            "intervals" to Shape.ListOf(Shape.Obj(values("kind rep lap start_s duration_s target_w avg_power_w np_w pct_ftp avg_hr_bpm max_hr_bpm avg_cadence_rpm on_target_pct fade_pct hr_drift_bpm"))),
            "climbs" to Shape.ListOf(Shape.Obj(values("climb category start_s duration_s length_m gain_m avg_grade_pct max_grade_pct at_km vam_m_per_h w_per_kg avg_power_w np_w avg_hr_bpm avg_cadence_rpm fade_pct"))),
            "planned_vs_done" to Shape.ListOf(Shape.Obj(values("rep target_w done_w diff_pct planned_s ridden_s status"))),
            "efforts" to Shape.ListOf(Shape.Obj(values("n start_s duration_s avg_power_w target_w avg_hr_bpm max_hr_bpm"))),
            "hr_recovery_60s" to Shape.ListOf(Shape.Obj(values("effort hr_at_end_bpm hr_60s_later_bpm drop_bpm"))),
            "wbal" to objMap(values("lowest_j wprime_j cp_w from"), "matches_burnt" to Shape.ListOf(Shape.Obj(values("start_s duration_s cost_j")))),
            "power_zones_s" to Shape.ListOf(Shape.Obj(values("zone name seconds"))),
            "hr_zones_s" to Shape.ListOf(Shape.Obj(values("zone name seconds"))),
            "best_efforts" to Shape.ListOf(Shape.Obj(values("seconds watts record"))),
            "ride_vs_last_90_days" to Shape.ListOf(Shape.Obj(values("seconds ride_w best_90_days_w pct_of_best"))),
            "durability" to Shape.ListOf(Shape.Obj(values("after_kj best_5min_w_after best_20min_w_after best_5min_w_before best_20min_w_before"))),
        ),
        "get_form" to objMap(
            values("today explain"),
            "days" to Shape.ListOf(FORM_DAY),
            "forecast" to Shape.ListOf(FORM_DAY),
            "race_forecast" to Shape.Obj(values("goal_id day name priority days_to_goal projected_fitness projected_fatigue projected_form label taper_gain_form status guidance assumed_unplanned_weeks")),
        ),
        "get_progress" to objMap(
            values("today zones"),
            "weekly_volume" to Shape.ListOf(Shape.Obj(VOLUME_FIELDS + ("week_of" to V))),
            "this_week_vs_last" to obj("this_week_so_far" to VOLUME, "last_week_same_days" to VOLUME),
            "intensity_3_zones" to Shape.ListOf(Shape.Obj(values("week_of riding_s easy_pct middle_pct hard_pct"))),
            "power_curve_w" to Shape.ListOf(Shape.Obj(values("seconds last_42_days all_time all_time_day"))),
            "ftp_estimate_w" to Shape.ListOf(Shape.Obj(values("week_of ftp_w from"))),
            "aerobic_efficiency" to obj("explain" to V, "rides" to Shape.ListOf(Shape.Obj(values("day ef rolling_28_days name")))),
            "aerobic_decoupling" to obj("explain" to V, "rides" to Shape.ListOf(Shape.Obj(values("day decoupling_pct rolling_28_days_pct name")))),
            "durability" to obj("explain" to V, "after_1000_kj" to AFTER, "after_2000_kj" to AFTER, "after_3000_kj" to AFTER),
            "running" to obj(
                "vdot" to objMap(
                    values("explain max_hr_bpm correction"),
                    "weeks" to Shape.ListOf(objMap(values("week_of vdot"), "best_effort" to Shape.Obj(values("vdot metres time_s day")))),
                ),
                "race_predictions" to Shape.ListOf(Shape.Obj(values("race time_s trained_for_it_pct"))),
                "marathon_shape" to Shape.Obj(values("pct weekly_km_26w weekly_km_target long_runs_pct long_run_target_km explain")),
                "critical_speed" to Shape.ListOf(Shape.Obj(values("week_of pace_s_per_km d_prime_m"))),
                "best_efforts_42_days" to Shape.ListOf(Shape.Obj(values("duration_s gap_s_per_km pace_s_per_km power_w"))),
                "efficiency" to obj("explain" to V, "runs" to Shape.ListOf(Shape.Obj(values("day name ef score_pct rolling_28_days_score_pct")))),
                "load" to Shape.ListOf(Shape.Obj(values("day run_fitness run_fatigue"))),
                "distance_spikes" to objMap(
                    values("explain longest_30d_km within_10_pct_km"),
                    "runs" to Shape.ListOf(Shape.Obj(values("day name km longest_30d_km pct"))),
                ),
                "consistency" to Shape.Obj(values("weeks weeks_with_a_run runs_per_week longest_break_days_90d days_since_last_run weeks_in_a_row")),
            ),
        ),
        "get_health" to Shape.Health(
            obj(
                "note" to V,
                "days" to Shape.ListOf(
                    objMap(
                        values("day hrv_ms hrv_vs_range hrv_status resting_hr_bpm sleep_h sleep_score body_battery stress spo2_pct weight_kg vo2max sleep_deep_h sleep_rem_h sleep_light_h breathing_rpm body_fat_pct skin_temp_diff_c"),
                        "hrv_normal_range_ms" to Shape.Obj(values("low high from")),
                        "sources" to Shape.Obj(values("hrv resting_hr sleep body_battery stress weight")),
                    ),
                ),
                "resting_hr_trend" to Shape.Obj(values("last_bpm avg_30_days_bpm day")),
            ),
        ),
        "get_plan" to obj(
            "today" to V,
            "entries" to Shape.ListOf(objMap(values("id day name status ride_id from planned_tss duration_s replaced_by_readiness"), "steps" to STEPS)),
            "goal_events" to Shape.ListOf(Shape.Obj(values("id day name priority event_type event_type_label target_duration_s target_tss notes days_from_today in_range from"))),
            "phases" to Shape.ListOf(objMap(values("week_of phase label mini_taper weeks_to_goal"), "target_goal" to Shape.Obj(values("id day name")))),
        ),
        "list_workouts" to obj("workouts" to Shape.ListOf(Shape.Obj(values("id name from sport category duration_s planned_tss description")))),
        "plan_workout" to objMap(values("planned entry_id day name planned_tss note"), "findings" to FINDINGS, "weeks" to PLAN_WEEKS),
        "move_planned" to objMap(values("moved entry_id name from to note"), "findings" to FINDINGS, "weeks" to PLAN_WEEKS),
        "remove_planned" to Shape.Obj(values("removed entry_id name day note")),
        "propose_plan" to objMap(
            values("passed proposal_id goal note"),
            "findings" to FINDINGS,
            "weeks" to PLAN_WEEKS,
            "days" to Shape.ListOf(Shape.Obj(values("day name planned_tss duration_s"))),
            "replaces" to ENTRIES,
        ),
        "add_ride_note" to Shape.Obj(values("added ride_id day name note")),
        "apply_plan" to objMap(values("applied already note"), "planned" to ENTRIES, "replaced" to ENTRIES, "findings" to FINDINGS),
    )

    /**
     * Filters [value] strictly through [shape] and [scopes], dropping any unlisted
     * keys and hiding `health`-scoped subtrees unless `"health"` is in [scopes].
     */
    fun allow(shape: Shape?, value: JsonElement?, scopes: Collection<String>): JsonElement? {
        if (shape == null || value == null) return null
        if (shape is Shape.Health) {
            return if ("health" in scopes) allow(shape.inner, value, scopes) else null
        }
        if (value is JsonNull) return JsonNull
        return when (shape) {
            is Shape.Value -> when (value) {
                is JsonPrimitive -> {
                    when {
                        value.isString -> value
                        value.booleanOrNull != null -> value
                        value.doubleOrNull != null -> if (value.doubleOrNull!!.isFinite()) value else JsonNull
                        else -> null
                    }
                }
                else -> null
            }
            is Shape.ListOf -> {
                if (value !is JsonArray) return null
                buildJsonArray {
                    for (item in value) {
                        val filtered = allow(shape.element, item, scopes)
                        if (filtered != null) add(filtered)
                    }
                }
            }
            is Shape.MapOf -> {
                if (value !is JsonObject) return null
                buildJsonObject {
                    for ((k, v) in value) {
                        if (!MAP_KEY_RE.matches(k)) continue
                        val filtered = allow(shape.value, v, scopes)
                        if (filtered != null) put(k, filtered)
                    }
                }
            }
            is Shape.Obj -> {
                if (value !is JsonObject) return null
                buildJsonObject {
                    for ((k, fieldShape) in shape.fields) {
                        if (!value.containsKey(k)) continue
                        val filtered = allow(fieldShape, value[k], scopes)
                        if (filtered != null) put(k, filtered)
                    }
                }
            }
            is Shape.Health -> null
        }
    }

    /**
     * Checks a JSON payload (or plain string) using both `:core:domain`'s [SecretGuard]
     * and the exact `electron/ai-contract.cjs` key/value patterns (`dft_*`, `nsec1*`,
     * `ncryptsec1*`, `bearer ...`, secret key names). Throws [CoachError] with code `"refused"`.
     */
    fun assertNoSecrets(value: JsonElement?, depth: Int = 0) {
        if (value == null || value is JsonNull) return
        if (depth > MAX_SECRET_DEPTH) refuse()
        when (value) {
            is JsonPrimitive -> {
                if (value.isString) {
                    val text = value.content
                    if (SECRET_VALUE.containsMatchIn(text)) refuse()
                    try {
                        SecretGuard.assertNoSecrets(text)
                    } catch (_: SecretDetectedException) {
                        refuse()
                    }
                }
            }
            is JsonArray -> {
                for (item in value) assertNoSecrets(item, depth + 1)
            }
            is JsonObject -> {
                for ((k, v) in value) {
                    if (SECRET_KEY_NAME.containsMatchIn(k) || SECRET_VALUE.containsMatchIn(k)) refuse()
                    assertNoSecrets(v, depth + 1)
                }
            }
        }
    }

    fun assertNoSecrets(text: String?) {
        if (text == null) return
        if (SECRET_VALUE.containsMatchIn(text)) refuse()
        try {
            SecretGuard.assertNoSecrets(text)
        } catch (_: SecretDetectedException) {
            refuse()
        }
    }

    private fun refuse(): Nothing = throw CoachError(ERRORS.getValue("refused"), code = "refused")

    fun refusalJson(code: String, message: String? = null): JsonObject = buildJsonObject {
        put("ok", JsonPrimitive(false))
        put("code", JsonPrimitive(code))
        put("message", JsonPrimitive(message ?: ERRORS[code] ?: ERRORS.getValue("failed")))
    }

    fun okJson(result: JsonElement): JsonObject = buildJsonObject {
        put("ok", JsonPrimitive(true))
        put("result", result)
    }
}
