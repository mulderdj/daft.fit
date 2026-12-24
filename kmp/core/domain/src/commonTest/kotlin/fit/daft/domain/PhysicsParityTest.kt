package fit.daft.domain

import fit.daft.domain.physics.PhysicsFeatures
import fit.daft.domain.physics.PhysicsModel
import fit.daft.domain.physics.PhysicsOptions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class PhysicsParityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun assertClose(expected: Double, actual: Double, label: String, tol: Double = 1e-9) {
        assertTrue(
            abs(expected - actual) <= tol,
            "$label: expected=$expected actual=$actual diff=${abs(expected - actual)} tol=$tol",
        )
    }

    @Test
    fun matchesGoldenPhysicsFixture() {
        val root = json.parseToJsonElement(loadFixtureText("physics.json")).jsonObject
        val opt = root["modelOptions"]!!.jsonObject
        val use = opt["use"]!!.jsonObject

        val model = PhysicsModel(
            PhysicsOptions(
                mass = opt["mass"]!!.jsonPrimitive.double,
                wheelCircumference = opt["wheelCircumference"]!!.jsonPrimitive.double,
                drivetrainLoss = opt["drivetrainLoss"]!!.jsonPrimitive.double,
                crr = opt["crr"]!!.jsonPrimitive.double,
                rho = opt["rho"]!!.jsonPrimitive.double,
                cda = opt["CdA"]!!.jsonPrimitive.double,
                use = PhysicsFeatures(
                    spokeDrag = use["spokeDrag"]!!.jsonPrimitive.boolean,
                    bearingLoss = use["bearingLoss"]!!.jsonPrimitive.boolean,
                    wheelInertia = use["wheelInertia"]!!.jsonPrimitive.boolean,
                    dynamicCrr = use["dynamicCrr"]!!.jsonPrimitive.boolean,
                ),
            ),
        )

        val cases = root["cases"]!!.jsonArray
        assertTrue(cases.isNotEmpty())
        for (el in cases) {
            val c = el.jsonObject
            val input = c["input"]!!.jsonObject
            val expected = c["expected"]!!.jsonObject
            val name = input["name"]!!.jsonPrimitive.content
            val power = input["power"]!!.jsonPrimitive.double
            val slope = input["slope"]!!.jsonPrimitive.double
            val speed = input["speed"]!!.jsonPrimitive.double
            val windSpeed = input["windSpeed"]!!.jsonPrimitive.double
            val mass = input["mass"]!!.jsonPrimitive.double

            assertClose(
                expected["powerToMaxSpeed"]!!.jsonPrimitive.double,
                model.powerToMaxSpeed(power = power, slope = slope, mass = mass, windSpeed = windSpeed),
                "$name.powerToMaxSpeed",
            )

            val expVs = expected["virtualSpeed"]!!.jsonObject
            val actVs = model.virtualSpeed(power = power, slope = slope, mass = mass, windSpeed = windSpeed, speed = speed)
            assertClose(expVs["acceleration"]!!.jsonPrimitive.double, actVs.acceleration, "$name.vs.acceleration")
            assertClose(expVs["speed"]!!.jsonPrimitive.double, actVs.speed, "$name.vs.speed")
            assertClose(expVs["distance"]!!.jsonPrimitive.double, actVs.distance, "$name.vs.distance")
            assertClose(expVs["altitude"]!!.jsonPrimitive.double, actVs.altitude, "$name.vs.altitude")

            val expCf = expected["virtualSpeedCF"]!!.jsonObject
            val actCf = model.virtualSpeedCF(power = power, slope = slope, mass = mass, windSpeed = windSpeed, speed = speed)
            assertClose(expCf["acceleration"]!!.jsonPrimitive.double, actCf.acceleration, "$name.cf.acceleration")
            assertClose(expCf["speed"]!!.jsonPrimitive.double, actCf.speed, "$name.cf.speed")
            assertClose(expCf["distance"]!!.jsonPrimitive.double, actCf.distance, "$name.cf.distance")
            assertClose(expCf["altitude"]!!.jsonPrimitive.double, actCf.altitude, "$name.cf.altitude")
            assertClose(expCf["ascent"]!!.jsonPrimitive.double, actCf.ascent, "$name.cf.ascent")

            val expTr = expected["trainerSpeed"]!!.jsonObject
            val actTr = model.trainerSpeed(slope = slope, speed = speed)
            assertClose(expTr["acceleration"]!!.jsonPrimitive.double, actTr.acceleration, "$name.tr.acceleration")
            assertClose(expTr["distance"]!!.jsonPrimitive.double, actTr.distance, "$name.tr.distance")
            assertClose(expTr["altitude"]!!.jsonPrimitive.double, actTr.altitude, "$name.tr.altitude")
            assertClose(expTr["ascent"]!!.jsonPrimitive.double, actTr.ascent, "$name.tr.ascent")
        }
    }
}
