package fit.daft.domain.physics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

data class PhysicsFeatures(
    val spokeDrag: Boolean = false,
    val bearingLoss: Boolean = false,
    val wheelInertia: Boolean = false,
    val dynamicCrr: Boolean = false,
)

data class PhysicsOptions(
    val mass: Double = 85.0,
    val slope: Double = 0.0,
    val wheelCircumference: Double = 2105.0,
    val drivetrainLoss: Double = 0.02,
    val crr: Double = 0.004,
    val windSpeed: Double = 0.0,
    val rho: Double = 1.225,
    val cda: Double = 0.4,
    val draftingFactor: Double = 1.0,
    val use: PhysicsFeatures = PhysicsFeatures(),
)

data class VirtualSpeedResult(
    val acceleration: Double,
    val speed: Double,
    val distance: Double,
    val altitude: Double,
)

data class VirtualSpeedCFResult(
    val acceleration: Double,
    val speed: Double,
    val distance: Double,
    val altitude: Double,
    val ascent: Double,
)

data class TrainerSpeedResult(
    val acceleration: Double,
    val distance: Double,
    val altitude: Double,
    val ascent: Double,
)

data class GradeTrig(val cosGrade: Double, val sinGrade: Double)

/**
 * Road cycling power-to-speed physics solver ported from `src/physics.js`.
 */
class PhysicsModel(private val options: PhysicsOptions = PhysicsOptions()) {
    companion object {
        const val GRAVITY: Double = 9.80665
        const val WHEEL_INERTIA_KG_M2: Double = 0.14
        const val SPOKE_DRAG_AREA: Double = 0.0044
        const val BEARING_LOSS_LINEAR: Double = 0.091
        const val BEARING_LOSS_QUAD: Double = 0.0087
        const val DYNAMIC_CRR_COEFF: Double = 0.1

        fun gradeTrig(slope: Double): GradeTrig {
            val cosGrade = 1.0 / hypot(1.0, slope)
            return GradeTrig(cosGrade = cosGrade, sinGrade = slope * cosGrade)
        }

        private fun newtonRefineCubic(a: Double, b: Double, c: Double, d: Double, initialGuess: Double): Double {
            var x = initialGuess
            for (iter in 0 until 32) {
                val fx = ((a * x + b) * x + c) * x + d
                if (abs(fx) < 1e-13) break
                val dfx = (3.0 * a * x + 2.0 * b) * x + c
                if (abs(dfx) < 1e-14) break
                val step = fx / dfx
                x -= step
                if (abs(step) < 1e-13) break
            }
            return x
        }

        internal fun solveVelocityCubic(a: Double, b: Double, c: Double, d: Double): Double {
            val roots = ArrayList<Double>(3)

            if (abs(a) < 1e-10) {
                if (abs(b) < 1e-10) {
                    if (abs(c) >= 1e-10) roots.add(-d / c)
                } else {
                    val disc = c * c - 4.0 * b * d
                    if (abs(disc) < 1e-12) {
                        roots.add(-c / (2.0 * b))
                    } else if (disc > 0.0) {
                        val sqrtDisc = sqrt(disc)
                        roots.add((-c + sqrtDisc) / (2.0 * b))
                        roots.add((-c - sqrtDisc) / (2.0 * b))
                    }
                }
            } else {
                val xInf = -b / (3.0 * a)
                val fInf = ((a * xInf + b) * xInf + c) * xInf + d
                val scale = max(1.0, abs(d / a).pow(1.0 / 3.0) + abs(xInf) + sqrt(abs(c / a)))
                val direction = (if (a > 0.0) 1.0 else -1.0) * (if (fInf <= 0.0) 1.0 else -1.0)
                val x0 = newtonRefineCubic(a, b, c, d, xInf + direction * scale)
                roots.add(x0)

                val q1 = b + a * x0
                val q0 = c + q1 * x0
                val disc = q1 * q1 - 4.0 * a * q0
                if (abs(disc) < 1e-10) {
                    roots.add(newtonRefineCubic(a, b, c, d, -q1 / (2.0 * a)))
                } else if (disc > 0.0) {
                    val sqrtDisc = sqrt(disc)
                    val r1 = (-q1 + sqrtDisc) / (2.0 * a)
                    val r2 = (-q1 - sqrtDisc) / (2.0 * a)
                    roots.add(newtonRefineCubic(a, b, c, d, r1))
                    roots.add(newtonRefineCubic(a, b, c, d, r2))
                }
            }

            if (roots.isEmpty()) return 0.0

            var selected = roots[0]
            for (i in 1 until roots.size) {
                val candidate = roots[i]
                if (selected > 0.0) {
                    if (candidate > 0.0 && candidate < selected) selected = candidate
                } else if (candidate > selected) {
                    selected = candidate
                }
            }
            return selected
        }
    }

    private val wheelRadiusM = options.wheelCircumference / (2000.0 * PI)
    private val wheelInertiaMass = if (options.use.wheelInertia) WHEEL_INERTIA_KG_M2 / (wheelRadiusM * wheelRadiusM) else 0.0
    private val spokeDrag = if (options.use.spokeDrag) SPOKE_DRAG_AREA else 0.0
    private val bearingLinear = if (options.use.bearingLoss) BEARING_LOSS_LINEAR else 0.0
    private val bearingQuad = if (options.use.bearingLoss) BEARING_LOSS_QUAD else 0.0
    private val dynamicCrr = if (options.use.dynamicCrr) DYNAMIC_CRR_COEFF else 0.0
    private val effectiveArea = options.cda + spokeDrag

    fun powerToMaxSpeed(
        power: Double,
        slope: Double = options.slope,
        mass: Double = options.mass,
        windSpeed: Double = options.windSpeed,
        acceleration: Double = 0.0,
        drivetrainLoss: Double = options.drivetrainLoss,
        draftingFactor: Double = options.draftingFactor,
    ): Double {
        val (cosGrade, sinGrade) = gradeTrig(slope)
        val aeroFactor = 0.5 * effectiveArea * options.rho * draftingFactor
        val c3 = aeroFactor
        val c2 = 2.0 * aeroFactor * windSpeed + bearingQuad + dynamicCrr * cosGrade
        val c1 = GRAVITY * mass * sinGrade +
            GRAVITY * mass * options.crr * cosGrade +
            aeroFactor * windSpeed * windSpeed +
            bearingLinear +
            (mass + wheelInertiaMass) * acceleration
        val c0 = -power * (1.0 - drivetrainLoss)
        return solveVelocityCubic(c3, c2, c1, c0)
    }

    fun virtualSpeed(
        power: Double,
        slope: Double = options.slope,
        mass: Double = options.mass,
        windSpeed: Double = 0.0,
        drivetrainLoss: Double = options.drivetrainLoss,
        draftingFactor: Double = options.draftingFactor,
        dt: Double = 1.0,
        speed: Double = 0.0,
        distance: Double = 0.0,
        altitude: Double = 0.0,
    ): VirtualSpeedResult {
        val (cosGrade, sinGrade) = gradeTrig(slope)
        val airSpeed = speed + windSpeed
        val fGravity = GRAVITY * mass * sinGrade
        val fRolling = GRAVITY * mass * cosGrade * options.crr + speed * dynamicCrr * cosGrade
        val fAero = 0.5 * options.rho * effectiveArea * abs(airSpeed) * airSpeed * draftingFactor
        val fBearing = if (options.use.bearingLoss) BEARING_LOSS_LINEAR + BEARING_LOSS_QUAD * speed else 0.0

        val steadyPower = (fGravity + fRolling + fAero + fBearing) * speed
        val kineticPower = power * (1.0 - drivetrainLoss) - steadyPower
        val nextSpeedSq = speed * speed + (2.0 * kineticPower * dt) / (mass + wheelInertiaMass)
        val nextSpeed = if (nextSpeedSq > 0.0 && nextSpeedSq.isFinite()) sqrt(nextSpeedSq) else 0.0
        val acceleration = (nextSpeed - speed) / dt
        val deltaDist = nextSpeed * dt
        val deltaAlt = deltaDist * sinGrade

        return VirtualSpeedResult(
            acceleration = acceleration,
            speed = nextSpeed,
            distance = distance + deltaDist,
            altitude = max(0.0, altitude + deltaAlt),
        )
    }

    fun virtualSpeedCF(
        power: Double,
        slope: Double = options.slope,
        mass: Double = options.mass,
        windSpeed: Double = 0.0,
        drivetrainLoss: Double = options.drivetrainLoss,
        draftingFactor: Double = options.draftingFactor,
        dt: Double = 1.0,
        speed: Double = 0.0,
        distance: Double = 0.0,
        altitude: Double = 0.0,
        ascent: Double = 0.0,
    ): VirtualSpeedCFResult {
        val (cosGrade, sinGrade) = gradeTrig(slope)
        val aeroFactor = 0.5 * effectiveArea * options.rho * draftingFactor
        val effectiveMass = mass + wheelInertiaMass

        val c3 = aeroFactor
        val c2 = 2.0 * aeroFactor * windSpeed + bearingQuad + dynamicCrr * cosGrade + (0.5 * effectiveMass) / dt
        val c1 = GRAVITY * mass * sinGrade +
            GRAVITY * mass * options.crr * cosGrade +
            aeroFactor * windSpeed * windSpeed +
            bearingLinear
        val c0 = -power * (1.0 - drivetrainLoss) - (0.5 * effectiveMass * speed * speed) / dt

        var nextSpeed = solveVelocityCubic(c3, c2, c1, c0)
        if (nextSpeed < 0.1 || nextSpeed.isNaN()) nextSpeed = 0.0

        val acceleration = (nextSpeed - speed) / dt
        val deltaDist = nextSpeed * dt
        val deltaAlt = deltaDist * sinGrade

        return VirtualSpeedCFResult(
            acceleration = acceleration,
            speed = nextSpeed,
            distance = distance + deltaDist,
            altitude = max(0.0, altitude + deltaAlt),
            ascent = if (deltaAlt > 0.0) ascent + deltaAlt else ascent,
        )
    }

    fun trainerSpeed(
        slope: Double = options.slope,
        dt: Double = 1.0,
        speedPrev: Double = 0.0,
        speed: Double = 0.0,
        distance: Double = 0.0,
        altitude: Double = 0.0,
        ascent: Double = 0.0,
    ): TrainerSpeedResult {
        val (_, sinGrade) = gradeTrig(slope)
        val acceleration = (speed - speedPrev) / dt
        val deltaDist = speed * dt
        val deltaAlt = deltaDist * sinGrade

        return TrainerSpeedResult(
            acceleration = acceleration,
            distance = distance + deltaDist,
            altitude = max(0.0, altitude + deltaAlt),
            ascent = if (deltaAlt > 0.0) ascent + deltaAlt else ascent,
        )
    }
}
