package fit.daft.domain

import fit.daft.domain.math.jsRound
import fit.daft.domain.math.jsRoundInt
import fit.daft.domain.model.ControlMode
import fit.daft.domain.powermatch.PowerMatchActivationState
import fit.daft.domain.powermatch.PowerMatchConstants
import fit.daft.domain.powermatch.PowerMatchDispatchGate
import fit.daft.domain.powermatch.PowerMatchSample
import fit.daft.domain.powermatch.PowerMatcher
import fit.daft.domain.powermatch.isExternalPowerActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PowerMatchParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun matchesGoldenPowerMatchTrace() {
        val root = json.parseToJsonElement(loadFixtureText("power-match.json")).jsonObject
        val defaults = root["defaults"]!!.jsonObject

        assertEquals(defaults["tauSec"]!!.jsonPrimitive.double, PowerMatchConstants.DEFAULT_TAU_SEC)
        assertEquals(defaults["deadbandWatts"]!!.jsonPrimitive.double, PowerMatchConstants.DEFAULT_DEADBAND_WATTS)
        assertEquals(defaults["maxOffsetWatts"]!!.jsonPrimitive.double, PowerMatchConstants.DEFAULT_MAX_OFFSET_WATTS)
        assertEquals(defaults["minPowerWatts"]!!.jsonPrimitive.double, PowerMatchConstants.DEFAULT_MIN_POWER_WATTS)
        assertEquals(defaults["targetJumpWatts"]!!.jsonPrimitive.double, PowerMatchConstants.DEFAULT_TARGET_JUMP_WATTS)

        val matcher = PowerMatcher()
        val trace = root["trace"]!!.jsonArray
        assertTrue(trace.isNotEmpty())
        for (el in trace) {
            val row = el.jsonObject
            val step = row["step"]!!.jsonPrimitive.int
            val inp = row["input"]!!.jsonObject
            val exp = row["expected"]!!.jsonObject

            val target = inp["target"]!!.jsonPrimitive.double
            val sample = PowerMatchSample(
                target = target,
                meterPower = inp["meterPower"]!!.jsonPrimitive.double,
                trainerPower = inp["trainerPower"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double,
                cadence = inp["cadence"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double,
                dt = inp["dt"]!!.jsonPrimitive.double,
                active = inp["active"]!!.jsonPrimitive.boolean,
            )
            val actual = matcher.update(sample)
            assertEquals(exp["offset"]!!.jsonPrimitive.int, actual.offset, "step[$step].offset")
            assertTrue(
                abs(exp["ewma"]!!.jsonPrimitive.double - actual.ewma) <= 1e-9,
                "step[$step].ewma: exp=${exp["ewma"]} act=${actual.ewma}",
            )
            assertEquals(exp["setpoint"]!!.jsonPrimitive.int, actual.setpoint, "step[$step].setpoint")
            assertEquals(exp["active"]!!.jsonPrimitive.boolean, actual.active, "step[$step].active")
            assertEquals(exp["paused"]!!.jsonPrimitive.boolean, actual.paused, "step[$step].paused")
            // Target passed in must never be mutated
            assertEquals(inp["target"]!!.jsonPrimitive.double, sample.target)
        }
    }

    @Test
    fun jsRoundMatchesJavaScriptSemanticsForNegatives() {
        assertEquals(-2.0, jsRound(-2.5).toDouble())
        assertEquals(-2, jsRoundInt(-2.5))
        assertEquals(3.0, jsRound(2.5).toDouble())
        assertEquals(3, jsRoundInt(2.5))
        assertEquals(-3, jsRoundInt(-2.6))
        assertEquals(0, jsRoundInt(-0.4))
    }

    @Test
    fun enforcesAllSixExternalPowerGuardsAndDispatchGate() {
        val base = PowerMatchActivationState(
            enabled = true,
            mode = ControlMode.ERG,
            target = 250.0,
            controllableConnected = true,
            powerMeterConnected = true,
            powerSource = "ble:powerMeter",
            controllableId = "trainer-1",
            powerMeterId = "pm-1",
        )
        assertTrue(isExternalPowerActive(base))
        assertFalse(isExternalPowerActive(base.copy(enabled = false)))
        assertFalse(isExternalPowerActive(base.copy(mode = ControlMode.SIM)))
        assertFalse(isExternalPowerActive(base.copy(target = 0.0)))
        assertFalse(isExternalPowerActive(base.copy(controllableConnected = false)))
        assertFalse(isExternalPowerActive(base.copy(powerMeterConnected = false)))
        assertFalse(isExternalPowerActive(base.copy(powerSource = "ble:controllable")))
        assertFalse(isExternalPowerActive(base.copy(powerSource = "ant:controllable")))
        assertFalse(isExternalPowerActive(base.copy(powerMeterId = "trainer-1")))

        assertFalse(PowerMatchDispatchGate.isTrainerPowerFresh(null, 10_000L))
        assertTrue(PowerMatchDispatchGate.isTrainerPowerFresh(6_500L, 10_000L))
        assertFalse(PowerMatchDispatchGate.isTrainerPowerFresh(6_499L, 10_000L))

        assertTrue(PowerMatchDispatchGate.shouldDispatch(null, 2, 0L, 100L))
        assertFalse(PowerMatchDispatchGate.shouldDispatch(2, 2, 0L, 5_000L))
        assertFalse(PowerMatchDispatchGate.shouldDispatch(2, 3, 1_000L, 2_499L))
        assertTrue(PowerMatchDispatchGate.shouldDispatch(2, 3, 1_000L, 2_500L))
        assertTrue(PowerMatchDispatchGate.shouldDispatch(2, 2, 1_000L, 1_000L, force = true))
    }
}
