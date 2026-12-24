package fit.daft.domain

import fit.daft.domain.coach.PlanCheck
import fit.daft.domain.coach.PlanCheckChange
import fit.daft.domain.coach.PlanCheckContext
import fit.daft.domain.coach.PlanEntryRef
import fit.daft.domain.coach.PlannedAdd
import fit.daft.domain.coach.SecretDetectedException
import fit.daft.domain.coach.SecretGuard
import fit.daft.domain.model.Workout
import fit.daft.domain.model.WorkoutInterval
import fit.daft.domain.model.WorkoutMeta
import fit.daft.domain.model.WorkoutStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlanCheckAndSecretsParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun workout(name: String, durationS: Double, pctFtp: Double): Workout {
        val ratio = pctFtp / 100.0
        return Workout(
            meta = WorkoutMeta(name = name, sportType = "bike", duration = durationS),
            intervals = listOf(
                WorkoutInterval(
                    duration = durationS,
                    steps = listOf(WorkoutStep(duration = durationS, power = ratio)),
                ),
            ),
        )
    }

    private fun assertResultMatches(expected: kotlinx.serialization.json.JsonObject, actual: fit.daft.domain.coach.PlanCheckResult, label: String) {
        assertEquals(expected["passed"]!!.jsonPrimitive.boolean, actual.passed, "$label.passed")
        val expFindings = expected["findings"]!!.jsonArray
        assertEquals(expFindings.size, actual.findings.size, "$label.findings.size: ${actual.findings}")
        for (i in expFindings.indices) {
            val ef = expFindings[i].jsonObject
            val af = actual.findings[i]
            assertEquals(ef["rule"]!!.jsonPrimitive.content, af.rule, "$label.findings[$i].rule")
            assertEquals(ef["message"]!!.jsonPrimitive.content, af.message, "$label.findings[$i].message")
            assertEquals(ef["day"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content, af.day, "$label.findings[$i].day")
        }
        val expWeeks = expected["weeks"]!!.jsonArray
        assertEquals(expWeeks.size, actual.weeks.size, "$label.weeks.size")
        for (i in expWeeks.indices) {
            val ew = expWeeks[i].jsonObject
            val aw = actual.weeks[i]
            assertEquals(ew["week_of"]!!.jsonPrimitive.content, aw.weekOf, "$label.weeks[$i].weekOf")
            assertEquals(ew["phase"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content, aw.phase, "$label.weeks[$i].phase")
            assertEquals(ew["tss"]!!.jsonPrimitive.long, aw.tss, "$label.weeks[$i].tss")
            assertTrue(abs(ew["fitness_start"]!!.jsonPrimitive.double - aw.fitnessStart) <= 1e-9, "$label.weeks[$i].fitnessStart")
            assertTrue(abs(ew["fitness_end"]!!.jsonPrimitive.double - aw.fitnessEnd) <= 1e-9, "$label.weeks[$i].fitnessEnd")
            assertTrue(abs(ew["fitness_change"]!!.jsonPrimitive.double - aw.fitnessChange) <= 1e-9, "$label.weeks[$i].fitnessChange")
        }
    }

    @Test
    fun matchesGoldenCoachPlanCheckFixture() {
        val root = json.parseToJsonElement(loadFixtureText("coach-plan-check.json")).jsonObject
        assertEquals(root["rulesVersion"]!!.jsonPrimitive.int, PlanCheck.RULES_VERSION)
        val lim = root["limits"]!!.jsonObject
        assertEquals(lim["minPct"]!!.jsonPrimitive.int, PlanCheck.LIMITS.minPct)
        assertEquals(lim["maxPct"]!!.jsonPrimitive.int, PlanCheck.LIMITS.maxPct)
        assertEquals(lim["maxDayS"]!!.jsonPrimitive.int, PlanCheck.LIMITS.maxDayS)
        assertEquals(lim["aheadDays"]!!.jsonPrimitive.int, PlanCheck.LIMITS.aheadDays)
        assertEquals(lim["rampPerWeek"]!!.jsonPrimitive.int, PlanCheck.LIMITS.rampPerWeek)
        assertEquals(lim["hardDayTss"]!!.jsonPrimitive.int, PlanCheck.LIMITS.hardDayTss)
        assertEquals(lim["baseEasyShare"]!!.jsonPrimitive.double, PlanCheck.LIMITS.baseEasyShare)
        assertEquals(lim["easyPct"]!!.jsonPrimitive.int, PlanCheck.LIMITS.easyPct)
        assertEquals(lim["recoveryEvery"]!!.jsonPrimitive.int, PlanCheck.LIMITS.recoveryEvery)
        assertEquals(lim["recoveryShare"]!!.jsonPrimitive.double, PlanCheck.LIMITS.recoveryShare)

        val today = root["today"]!!.jsonPrimitive.content
        val ftp = root["ftp"]!!.jsonPrimitive.double
        val enduranceWorkout = workout("Easy Endurance", 3600.0, 65.0)
        val baseCtx = PlanCheckContext(
            today = today,
            ftp = ftp,
            entries = listOf(
                PlanEntryRef(
                    id = "p-icu",
                    day = "2026-06-05",
                    origin = "intervals",
                    workout = enduranceWorkout,
                ),
            ),
        )
        val cases = root["cases"]!!.jsonObject

        // valid
        val valid = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2026-06-03", enduranceWorkout))))
        assertResultMatches(cases["valid"]!!.jsonObject, valid, "valid")

        // pastDay
        val pastDay = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2026-05-31", enduranceWorkout))))
        assertResultMatches(cases["pastDay"]!!.jsonObject, pastDay, "pastDay")

        // farFuture
        val farFuture = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2027-07-15", enduranceWorkout))))
        assertResultMatches(cases["farFuture"]!!.jsonObject, farFuture, "farFuture")

        // stepAbove200Pct
        val above200 = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2026-06-03", workout("Out of Range", 600.0, 250.0)))))
        assertResultMatches(cases["stepAbove200Pct"]!!.jsonObject, above200, "stepAbove200Pct")

        // overwriteIntervalsIcu
        val overwrite = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2026-06-05", enduranceWorkout))))
        assertResultMatches(cases["overwriteIntervalsIcu"]!!.jsonObject, overwrite, "overwriteIntervalsIcu")

        // exceedsSixHours
        val over6h = PlanCheck.checkPlan(baseCtx, PlanCheckChange(add = listOf(PlannedAdd("2026-06-04", workout("Seven Hours", 7 * 3600.0, 60.0)))))
        assertResultMatches(cases["exceedsSixHours"]!!.jsonObject, over6h, "exceedsSixHours")
    }

    @Test
    fun rejectsUnreadyContextAndBackToBackHardDays() {
        val hard = workout("Hard", 3600.0, 100.0) // TSS = 100 > 90
        val unready = PlanCheck.checkPlan(
            PlanCheckContext(today = "2026-06-01", ftp = 250.0, ready = false),
            PlanCheckChange(add = listOf(PlannedAdd("2026-06-01", hard))),
        )
        assertFalse(unready.passed)
        assertEquals("readiness", unready.findings.first().rule)

        val res = PlanCheck.checkPlan(
            PlanCheckContext(today = "2026-06-01", ftp = 250.0),
            PlanCheckChange(
                add = listOf(
                    PlannedAdd("2026-06-02", hard),
                    PlannedAdd("2026-06-03", hard),
                ),
            ),
        )
        assertFalse(res.passed)
        assertTrue(res.findings.any { it.rule == "hard-days" })
    }

    @Test
    fun secretGuardRejectsTokensAndPrivateKeysAndAllowsSafeData() {
        SecretGuard.assertNoSecrets(mapOf("name" to "Easy Ride", "ftp" to 250, "notes" to "Steady Z2"))

        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("apiKey" to "sk-1234567890"))
        }
        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("nested" to mapOf("secret" to "nsec1abcdefghijkl")))
        }
        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("key" to "ncryptsec1xyz"))
        }
        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("msg" to "Authorization: Bearer abcdefghijklmnop1234"))
        }
        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("msg" to ("dft_" + "a".repeat(43))))
        }
        assertFailsWith<SecretDetectedException> {
            SecretGuard.assertNoSecrets(mapOf("privateKey" to "anything"))
        }
        var deeplyNested: Any = "leaf"
        repeat(18) { deeplyNested = mapOf("child" to deeplyNested) }
        assertFailsWith<IllegalArgumentException> {
            SecretGuard.assertNoSecrets(deeplyNested)
        }
    }
}
