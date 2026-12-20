package fit.daft.training.analysis

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin port of `src/analysis/gps-kalman.js`.
 */
object GpsKalman {
    const val EARTH_RADIUS_M: Double = 6_371_008.8
    private const val DEG2RAD: Double = PI / 180.0
    private val SQRT2: Double = sqrt(2.0)

    private fun clamp(v: Double, lo: Double, hi: Double): Double = max(lo, min(hi, v))

    data class EnuPoint(val x: Double, val y: Double)
    data class LatLon(val lat: Double, val lon: Double)

    data class TrackInputPoint(
        val tMs: Long,
        val lat: Double,
        val lon: Double,
        val accuracy: Double? = null,
    )

    data class SmoothedTrackPoint(
        val lat: Double,
        val lon: Double,
        val speed: Double,
        val distance: Double,
    )

    data class KalmanStep(
        val value: Double,
        val rate: Double,
        val variance: Double,
        val accepted: Boolean,
        val reanchored: Boolean,
        val dt: Double,
        val gamma: Double,
        val xPred: DoubleArray,
        val pPred: DoubleArray,
        val xFilt: DoubleArray,
        val pFilt: DoubleArray,
    )

    data class KalmanState(
        val initialized: Boolean,
        val value: Double,
        val rate: Double,
        val variance: Double,
    )

    data class LiveGpsFix(
        val accuracy: Double? = null,
        val altitude: Double? = null,
        val altitudeAccuracy: Double? = null,
        val rawSpeed: Double? = null,
        val speedAccuracy: Double? = null,
        val timestamp: Long,
        val deltaM: Double = 0.0,
        val dt: Double = 0.0,
        val hasPrevFix: Boolean = false,
    )

    data class LiveGpsOutput(
        val accurate: Boolean,
        val acceptedPos: Boolean,
        val reanchorPos: Boolean,
        val speed: Double?,
        val altitude: Double?,
    )

    fun latLonToEnu(lat: Double, lon: Double, originLat: Double, originLon: Double): EnuPoint {
        val cosLat = cos(originLat * DEG2RAD)
        return EnuPoint(
            x = (lon - originLon) * DEG2RAD * EARTH_RADIUS_M * cosLat,
            y = (lat - originLat) * DEG2RAD * EARTH_RADIUS_M,
        )
    }

    fun enuToLatLon(x: Double, y: Double, originLat: Double, originLon: Double): LatLon {
        val cosLat = max(1e-6, cos(originLat * DEG2RAD))
        return LatLon(
            lat = originLat + y / EARTH_RADIUS_M / DEG2RAD,
            lon = originLon + x / (EARTH_RADIUS_M * cosLat) / DEG2RAD,
        )
    }

    private fun medianOf(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size shr 1
        return if ((sorted.size and 1) == 1) sorted[mid] else 0.5 * (sorted[mid - 1] + sorted[mid])
    }

    fun despikeHampel(
        values: List<Double?>,
        paused: ((Int) -> Boolean)? = null,
        halfWindow: Int = 4,
        thresholdSigma: Double = 3.0,
        minDelta: Double = 0.6,
    ): List<Double?> {
        val hw = max(1, halfWindow)
        val n = values.size
        val out = MutableList<Double?>(n) { i -> values[i]?.takeIf { it.isFinite() } }

        var i = 0
        while (i < n) {
            val v0 = values[i]
            if (v0 == null || !v0.isFinite() || paused?.invoke(i) == true) {
                i++
                continue
            }
            val segStart = i
            while (i < n) {
                val vk = values[i]
                if (vk == null || !vk.isFinite() || paused?.invoke(i) == true) break
                i++
            }
            val segEnd = i

            class Entry(val idx: Int, val v: Double, val m: Double, val localSigma: Double)
            val entries = ArrayList<Entry>()
            val absRes = ArrayList<Double>()

            for (k in segStart until segEnd) {
                val v = values[k]!!
                val lo = max(segStart, k - hw)
                val hi = min(segEnd - 1, k + hw)
                val xs = ArrayList<Double>(hi - lo + 1)
                for (j in lo..hi) xs.add(values[j]!!)
                if (xs.size < 3) continue
                val m = medianOf(xs)
                val localSigma = 1.4826 * medianOf(xs.map { abs(it - m) })
                entries.add(Entry(k, v, m, localSigma))
                absRes.add(abs(v - m))
            }

            val segSigma = if (absRes.size >= 9) 1.4826 * medianOf(absRes) else Double.POSITIVE_INFINITY
            for (e in entries) {
                val sigma = if (segSigma.isFinite()) {
                    min(e.localSigma, max(segSigma * 1.5, e.localSigma * 0.5))
                } else {
                    e.localSigma
                }
                val diff = abs(e.v - e.m)
                if (diff > minDelta && diff > thresholdSigma * sigma) {
                    out[e.idx] = e.m
                }
            }
        }
        return out
    }

    class ScalarKalman(
        private val processNoise: Double = 0.25,
        private val defaultMeasNoise: Double = 0.35,
        private val rateDecayTau: Double = 6.0,
        private val initRateVar: Double = 0.5,
        private val gateReject: Double = 4.5,
        private val gateHuber: Double = 2.5,
        private val maxConsecutiveRejects: Int = 3,
        private val maxGapS: Double = 30.0,
        private val minValue: Double = Double.NEGATIVE_INFINITY,
        private val maxValue: Double = Double.POSITIVE_INFINITY,
        private val maxRate: Double = Double.POSITIVE_INFINITY,
    ) {
        private var initialized = false
        private var x0 = 0.0
        private var x1 = 0.0
        private var p00 = 0.0
        private var p01 = 0.0
        private var p11 = 0.0
        private var lastTs = 0L
        private var rejects = 0

        fun reset() {
            initialized = false
            x0 = 0.0
            x1 = 0.0
            p00 = 0.0
            p01 = 0.0
            p11 = 0.0
            lastTs = 0L
            rejects = 0
        }

        fun init(
            value: Double,
            timestampMs: Long,
            measNoise: Double = defaultMeasNoise,
            initRate: Double = 0.0,
        ): KalmanStep {
            val sigma = if (measNoise > 0.0) measNoise else defaultMeasNoise
            val r = sigma * sigma
            initialized = true
            x0 = clamp(value, minValue, maxValue)
            x1 = clamp(initRate, -maxRate, maxRate)
            p00 = r
            p01 = 0.0
            p11 = initRateVar
            lastTs = timestampMs
            rejects = 0
            return KalmanStep(
                value = x0,
                rate = x1,
                variance = p00,
                accepted = true,
                reanchored = true,
                dt = 0.0,
                gamma = 1.0,
                xPred = doubleArrayOf(x0, x1),
                pPred = doubleArrayOf(p00, p01, p11),
                xFilt = doubleArrayOf(x0, x1),
                pFilt = doubleArrayOf(p00, p01, p11),
            )
        }

        fun update(
            meas: Double,
            timestampMs: Long,
            measNoise: Double? = null,
            force: Boolean = false,
        ): KalmanStep {
            val sigma = if (measNoise != null && measNoise > 0.0) measNoise else defaultMeasNoise
            if (!initialized) return init(meas, timestampMs, sigma)

            val dt = (timestampMs - lastTs) / 1000.0
            if (dt < 0.0) {
                return KalmanStep(
                    value = x0,
                    rate = x1,
                    variance = p00,
                    accepted = false,
                    reanchored = false,
                    dt = 0.0,
                    gamma = 1.0,
                    xPred = doubleArrayOf(x0, x1),
                    pPred = doubleArrayOf(p00, p01, p11),
                    xFilt = doubleArrayOf(x0, x1),
                    pFilt = doubleArrayOf(p00, p01, p11),
                )
            }
            if (dt > maxGapS) return init(meas, timestampMs, sigma)

            val gamma = if (dt > 0.0 && rateDecayTau > 0.0) exp(-dt / rateDecayTau) else 1.0
            val predX0 = x0 + dt * x1
            val predX1 = gamma * x1
            val dt2 = dt * dt
            val dt3 = dt2 * dt
            val fp00 = p00 + dt * p01
            val fp01 = p01 + dt * p11
            val pp00 = fp00 + dt * fp01 + processNoise * (dt3 / 3.0)
            val pp01 = gamma * fp01 + processNoise * (dt2 / 2.0)
            val pp11 = gamma * gamma * p11 + processNoise * dt

            val r0 = sigma * sigma
            val y = meas - predX0
            val s0 = pp00 + r0
            val d = abs(y) / sqrt(max(1e-12, s0))

            if (!force && d > gateReject) {
                rejects += 1
                if (rejects >= maxConsecutiveRejects) {
                    return init(meas, timestampMs, sigma)
                }
                x0 = clamp(predX0, minValue, maxValue)
                x1 = clamp(predX1, -maxRate, maxRate)
                p00 = pp00
                p01 = pp01
                p11 = pp11
                lastTs = timestampMs
                return KalmanStep(
                    value = x0,
                    rate = x1,
                    variance = p00,
                    accepted = false,
                    reanchored = false,
                    dt = dt,
                    gamma = gamma,
                    xPred = doubleArrayOf(predX0, predX1),
                    pPred = doubleArrayOf(pp00, pp01, pp11),
                    xFilt = doubleArrayOf(x0, x1),
                    pFilt = doubleArrayOf(p00, p01, p11),
                )
            }
            rejects = 0

            val rEff = if (!force && d > gateHuber) {
                val ratio = d / gateHuber
                r0 * ratio * ratio
            } else {
                r0
            }
            val sEff = pp00 + rEff
            val k0 = pp00 / sEff
            val k1 = pp01 / sEff

            x0 = clamp(predX0 + k0 * y, minValue, maxValue)
            x1 = clamp(predX1 + k1 * y, -maxRate, maxRate)
            p00 = max(1e-12, (1.0 - k0) * pp00)
            p01 = (1.0 - k0) * pp01
            p11 = max(1e-12, pp11 - k1 * pp01)
            lastTs = timestampMs

            return KalmanStep(
                value = x0,
                rate = x1,
                variance = p00,
                accepted = true,
                reanchored = false,
                dt = dt,
                gamma = gamma,
                xPred = doubleArrayOf(predX0, predX1),
                pPred = doubleArrayOf(pp00, pp01, pp11),
                xFilt = doubleArrayOf(x0, x1),
                pFilt = doubleArrayOf(p00, p01, p11),
            )
        }

        fun state(): KalmanState = KalmanState(initialized, x0, x1, p00)
    }

    private fun rtsBackward2D(steps: List<KalmanStep>): List<DoubleArray> {
        val m = steps.size
        if (m == 0) return emptyList()
        val xs = Array(m) { DoubleArray(2) }
        xs[m - 1][0] = steps[m - 1].xFilt[0]
        xs[m - 1][1] = steps[m - 1].xFilt[1]
        for (k in m - 2 downTo 0) {
            val next = steps[k + 1]
            val cur = steps[k]
            val pp00 = next.pPred[0]
            val pp01 = next.pPred[1]
            val pp11 = next.pPred[2]
            val det = pp00 * pp11 - pp01 * pp01
            if (abs(det) <= 1e-18) {
                xs[k][0] = cur.xFilt[0]
                xs[k][1] = cur.xFilt[1]
                continue
            }
            val inv00 = pp11 / det
            val inv01 = -pp01 / det
            val inv11 = pp00 / det

            val pf00 = cur.pFilt[0]
            val pf01 = cur.pFilt[1]
            val pf11 = cur.pFilt[2]
            val dt = next.dt
            val gamma = next.gamma
            val a00 = pf00 + dt * pf01
            val a01 = gamma * pf01
            val a10 = pf01 + dt * pf11
            val a11 = gamma * pf11

            val c00 = a00 * inv00 + a01 * inv01
            val c01 = a00 * inv01 + a01 * inv11
            val c10 = a10 * inv00 + a11 * inv01
            val c11 = a10 * inv01 + a11 * inv11

            val dx0 = xs[k + 1][0] - next.xPred[0]
            val dx1 = xs[k + 1][1] - next.xPred[1]
            xs[k][0] = cur.xFilt[0] + c00 * dx0 + c01 * dx1
            xs[k][1] = cur.xFilt[1] + c10 * dx0 + c11 * dx1
        }
        return xs.toList()
    }

    fun smoothScalarRTS(
        values: List<Double?>,
        dt: Double = 1.0,
        paused: ((Int) -> Boolean)? = null,
        hampel: Boolean = true,
        hampelHalf: Int = 4,
        hampelMinDelta: Double = 0.6,
        hampelSigma: Double = 3.0,
        processNoise: Double = 0.25,
        measNoise: Double = 0.35,
        rateDecayTau: Double = 6.0,
        initRateVar: Double = 0.5,
        gateReject: Double = 4.5,
        gateHuber: Double = 2.5,
        minValue: Double = 0.0,
        maxValue: Double = 15.0,
        maxRate: Double = 6.0,
        cadence: List<Double?>? = null,
        zuptSpeedMax: Double = 1.2,
    ): List<Double?> {
        val hasCadence = cadence != null && cadence.any { it != null && it.isFinite() && it > 0.0 }
        val n = values.size

        val prepared = if (hampel) {
            despikeHampel(
                values = values,
                paused = paused,
                halfWindow = hampelHalf,
                thresholdSigma = hampelSigma,
                minDelta = hampelMinDelta,
            )
        } else {
            values.map { it?.takeIf { v -> v.isFinite() } }
        }

        val out = MutableList<Double?>(n) { null }
        var i = 0
        while (i < n) {
            val pi = prepared[i]
            if (pi == null || !pi.isFinite() || paused?.invoke(i) == true) {
                i++
                continue
            }
            val start = i
            while (i < n) {
                val pk = prepared[i]
                if (pk == null || !pk.isFinite() || paused?.invoke(i) == true) break
                i++
            }
            val end = i

            val kf = ScalarKalman(
                processNoise = processNoise,
                defaultMeasNoise = measNoise,
                rateDecayTau = rateDecayTau,
                initRateVar = initRateVar,
                gateReject = gateReject,
                gateHuber = gateHuber,
                maxGapS = max(30.0, dt * 5.0),
                minValue = minValue,
                maxValue = maxValue,
                maxRate = maxRate,
            )

            val subs = ArrayList<Pair<List<Int>, List<KalmanStep>>>()
            var curIndices = ArrayList<Int>()
            var curSteps = ArrayList<KalmanStep>()

            for (k in start until end) {
                var value = prepared[k]!!
                var force = false
                var stepNoise = measNoise
                if (hasCadence && cadence.getOrNull(k) == 0.0 && value < zuptSpeedMax) {
                    value = 0.0
                    force = true
                    stepNoise = 0.05
                }
                val tsMs = floor((k - start) * dt * 1000.0).toLong()
                val step = kf.update(value, tsMs, measNoise = stepNoise, force = force)
                if (step.reanchored && curSteps.isNotEmpty()) {
                    subs.add(curIndices to curSteps)
                    curIndices = ArrayList()
                    curSteps = ArrayList()
                }
                curIndices.add(k)
                curSteps.add(step)
            }
            if (curSteps.isNotEmpty()) subs.add(curIndices to curSteps)

            for ((indices, steps) in subs) {
                val smoothed = rtsBackward2D(steps)
                for (j in indices.indices) {
                    out[indices[j]] = clamp(smoothed[j][0], minValue, maxValue)
                }
            }
        }
        return out
    }

    fun smoothTrack2DKF(
        points: List<TrackInputPoint>,
        maxSpeedMps: Double = 40.0,
        maxGapS: Double = 30.0,
        processNoise: Double = 2.25,
        defaultPosSigmaM: Double = 3.5,
        gateReject: Double = 4.5,
        gateHuber: Double = 2.5,
    ): List<SmoothedTrackPoint> {
        val n = points.size
        if (n == 0) return emptyList()
        if (n == 1) {
            return listOf(SmoothedTrackPoint(points[0].lat, points[0].lon, 0.0, 0.0))
        }

        val gamma = 1.0
        val out = arrayOfNulls<SmoothedTrackPoint>(n)
        var cumDist = 0.0

        var segStart = 0
        while (segStart < n) {
            var segEnd = segStart + 1
            while (segEnd < n) {
                val dt = (points[segEnd].tMs - points[segEnd - 1].tMs) / 1000.0
                if (!(dt > 0.0 && dt <= maxGapS)) break
                segEnd++
            }

            val originLat = points[segStart].lat
            val originLon = points[segStart].lon
            val segLen = segEnd - segStart

            if (segLen == 1) {
                out[segStart] = SmoothedTrackPoint(originLat, originLon, 0.0, cumDist)
                segStart = segEnd
                continue
            }

            data class EnuTimed(val tMs: Long, val x: Double, val y: Double, val sigma: Double)
            val enuPts = ArrayList<EnuTimed>(segLen)
            for (k in segStart until segEnd) {
                val p = points[k]
                val enu = latLonToEnu(p.lat, p.lon, originLat, originLon)
                val acc = p.accuracy
                val sigma = if (acc != null && acc.isFinite() && acc > 0.0) {
                    max(1.5, acc / SQRT2)
                } else {
                    defaultPosSigmaM
                }
                enuPts.add(EnuTimed(p.tMs, enu.x, enu.y, sigma))
            }

            val sigma0 = enuPts[0].sigma
            val dt1 = (enuPts[1].tMs - enuPts[0].tMs) / 1000.0
            val disp0 = hypot(enuPts[1].x - enuPts[0].x, enuPts[1].y - enuPts[0].y)
            val initVx = if (dt1 > 0.0 && disp0 / dt1 <= maxSpeedMps) (enuPts[1].x - enuPts[0].x) / dt1 else 0.0
            val initVy = if (dt1 > 0.0 && disp0 / dt1 <= maxSpeedMps) (enuPts[1].y - enuPts[0].y) / dt1 else 0.0

            class Sub(
                val idxStart: Int,
                var xe0: Double,
                var xe1: Double,
                var pe00: Double,
                var pe01: Double,
                var pe11: Double,
                var xn0: Double,
                var xn1: Double,
                var pn00: Double,
                var pn01: Double,
                var pn11: Double,
                var lastTs: Long,
                var rejects: Int,
                val east: ArrayList<KalmanStep>,
                val north: ArrayList<KalmanStep>,
            )

            fun makeSub(localIdx: Int, vx: Double, vy: Double, r: Double): Sub = Sub(
                idxStart = localIdx,
                xe0 = enuPts[localIdx].x, xe1 = vx, pe00 = r, pe01 = 0.0, pe11 = 4.0,
                xn0 = enuPts[localIdx].y, xn1 = vy, pn00 = r, pn01 = 0.0, pn11 = 4.0,
                lastTs = enuPts[localIdx].tMs,
                rejects = 0,
                east = arrayListOf(
                    KalmanStep(
                        enuPts[localIdx].x, vx, r, true, true, 0.0, 1.0,
                        doubleArrayOf(enuPts[localIdx].x, vx), doubleArrayOf(r, 0.0, 4.0),
                        doubleArrayOf(enuPts[localIdx].x, vx), doubleArrayOf(r, 0.0, 4.0),
                    ),
                ),
                north = arrayListOf(
                    KalmanStep(
                        enuPts[localIdx].y, vy, r, true, true, 0.0, 1.0,
                        doubleArrayOf(enuPts[localIdx].y, vy), doubleArrayOf(r, 0.0, 4.0),
                        doubleArrayOf(enuPts[localIdx].y, vy), doubleArrayOf(r, 0.0, 4.0),
                    ),
                ),
            )

            val subs = ArrayList<Sub>()
            var state = makeSub(0, initVx, initVy, sigma0 * sigma0)

            for (j in 1 until segLen) {
                val pt = enuPts[j]
                val dt = (pt.tMs - state.lastTs) / 1000.0
                val dt2 = dt * dt
                val dt3 = dt2 * dt

                val pxe0 = state.xe0 + dt * state.xe1
                val pxe1 = state.xe1
                val fpe00 = state.pe00 + dt * state.pe01
                val fpe01 = state.pe01 + dt * state.pe11
                val ppe00 = fpe00 + dt * fpe01 + processNoise * (dt3 / 3.0)
                val ppe01 = fpe01 + processNoise * (dt2 / 2.0)
                val ppe11 = state.pe11 + processNoise * dt

                val pxn0 = state.xn0 + dt * state.xn1
                val pxn1 = state.xn1
                val fpn00 = state.pn00 + dt * state.pn01
                val fpn01 = state.pn01 + dt * state.pn11
                val ppn00 = fpn00 + dt * fpn01 + processNoise * (dt3 / 3.0)
                val ppn01 = fpn01 + processNoise * (dt2 / 2.0)
                val ppn11 = state.pn11 + processNoise * dt

                val r0 = pt.sigma * pt.sigma
                val ye = pt.x - pxe0
                val yn = pt.y - pxn0
                val se0 = ppe00 + r0
                val sn0 = ppn00 + r0
                val d2d = hypot(ye / sqrt(max(1e-12, se0)), yn / sqrt(max(1e-12, sn0)))
                val speedJump = dt > 0.0 && hypot(ye, yn) / dt > maxSpeedMps * 1.5

                if (d2d > gateReject || speedJump) {
                    state.rejects += 1
                    if (state.rejects >= 3) {
                        subs.add(state)
                        state = makeSub(j, 0.0, 0.0, r0)
                        continue
                    }
                    state.xe0 = pxe0; state.xe1 = pxe1; state.pe00 = ppe00; state.pe01 = ppe01; state.pe11 = ppe11
                    state.xn0 = pxn0; state.xn1 = pxn1; state.pn00 = ppn00; state.pn01 = ppn01; state.pn11 = ppn11
                    state.lastTs = pt.tMs
                    state.east.add(
                        KalmanStep(
                            pxe0, pxe1, ppe00, false, false, dt, gamma,
                            doubleArrayOf(pxe0, pxe1), doubleArrayOf(ppe00, ppe01, ppe11),
                            doubleArrayOf(pxe0, pxe1), doubleArrayOf(ppe00, ppe01, ppe11),
                        ),
                    )
                    state.north.add(
                        KalmanStep(
                            pxn0, pxn1, ppn00, false, false, dt, gamma,
                            doubleArrayOf(pxn0, pxn1), doubleArrayOf(ppn00, ppn01, ppn11),
                            doubleArrayOf(pxn0, pxn1), doubleArrayOf(ppn00, ppn01, ppn11),
                        ),
                    )
                    continue
                }

                state.rejects = 0
                val rEff = if (d2d > gateHuber) {
                    val ratio = d2d / gateHuber
                    r0 * ratio * ratio
                } else {
                    r0
                }
                val se = ppe00 + rEff
                val ke0 = ppe00 / se
                val ke1 = ppe01 / se
                state.xe0 = pxe0 + ke0 * ye
                state.xe1 = clamp(pxe1 + ke1 * ye, -maxSpeedMps, maxSpeedMps)
                state.pe00 = max(1e-12, (1.0 - ke0) * ppe00)
                state.pe01 = (1.0 - ke0) * ppe01
                state.pe11 = max(1e-12, ppe11 - ke1 * ppe01)

                val sn = ppn00 + rEff
                val kn0 = ppn00 / sn
                val kn1 = ppn01 / sn
                state.xn0 = pxn0 + kn0 * yn
                state.xn1 = clamp(pxn1 + kn1 * yn, -maxSpeedMps, maxSpeedMps)
                state.pn00 = max(1e-12, (1.0 - kn0) * ppn00)
                state.pn01 = (1.0 - kn0) * ppn01
                state.pn11 = max(1e-12, ppn11 - kn1 * ppn01)

                state.lastTs = pt.tMs
                state.east.add(
                    KalmanStep(
                        state.xe0, state.xe1, state.pe00, true, false, dt, gamma,
                        doubleArrayOf(pxe0, pxe1), doubleArrayOf(ppe00, ppe01, ppe11),
                        doubleArrayOf(state.xe0, state.xe1), doubleArrayOf(state.pe00, state.pe01, state.pe11),
                    ),
                )
                state.north.add(
                    KalmanStep(
                        state.xn0, state.xn1, state.pn00, true, false, dt, gamma,
                        doubleArrayOf(pxn0, pxn1), doubleArrayOf(ppn00, ppn01, ppn11),
                        doubleArrayOf(state.xn0, state.xn1), doubleArrayOf(state.pn00, state.pn01, state.pn11),
                    ),
                )
            }
            subs.add(state)

            for (sub in subs) {
                val se = rtsBackward2D(sub.east)
                val sn = rtsBackward2D(sub.north)
                for (m in se.indices) {
                    val origIdx = segStart + sub.idxStart + m
                    if (m > 0) {
                        cumDist += hypot(se[m][0] - se[m - 1][0], sn[m][0] - sn[m - 1][0])
                    }
                    val ll = enuToLatLon(se[m][0], sn[m][0], originLat, originLon)
                    val speed = min(maxSpeedMps, hypot(se[m][1], sn[m][1]))
                    out[origIdx] = SmoothedTrackPoint(ll.lat, ll.lon, speed, cumDist)
                }
            }

            segStart = segEnd
        }

        return out.map { it!! }
    }

    class LiveGpsFilter(
        private val maxAccuracyM: Double = 50.0,
        private val maxSpeedMps: Double = 40.0,
        private val minDistanceM: Double = 2.0,
        private val maxDeltaTimeS: Double = 30.0,
        speedProcessNoise: Double = 0.18,
        altProcessNoise: Double = 0.12,
    ) {
        private val speedKf = ScalarKalman(
            processNoise = speedProcessNoise,
            defaultMeasNoise = 0.6,
            rateDecayTau = 5.0,
            initRateVar = 2.0,
            gateReject = 4.5,
            gateHuber = 2.5,
            maxGapS = maxDeltaTimeS,
            minValue = 0.0,
            maxValue = maxSpeedMps,
            maxRate = 8.0,
        )

        private val altKf = ScalarKalman(
            processNoise = altProcessNoise,
            defaultMeasNoise = 3.0,
            rateDecayTau = 15.0,
            initRateVar = 0.16,
            gateReject = 4.0,
            gateHuber = 2.5,
            maxGapS = maxDeltaTimeS,
            minValue = -500.0,
            maxValue = 9000.0,
            maxRate = 5.0,
        )

        private var consecutiveTeleports = 0

        fun reset() {
            speedKf.reset()
            altKf.reset()
            consecutiveTeleports = 0
        }

        fun update(fix: LiveGpsFix): LiveGpsOutput {
            val accuracy = fix.accuracy
            val accurate = accuracy == null || accuracy <= maxAccuracyM
            if (!accurate) {
                return LiveGpsOutput(false, false, false, null, null)
            }

            if (fix.hasPrevFix && fix.dt > 0.0 && fix.dt <= maxDeltaTimeS && fix.deltaM / fix.dt > maxSpeedMps) {
                consecutiveTeleports += 1
                if (consecutiveTeleports < 3) {
                    return LiveGpsOutput(true, false, false, null, null)
                }
                consecutiveTeleports = 0
                return LiveGpsOutput(true, false, true, null, null)
            }
            consecutiveTeleports = 0

            val speed: Double? = if (fix.rawSpeed != null && fix.rawSpeed.isFinite() && fix.rawSpeed >= 0.0) {
                val meas = min(fix.rawSpeed, maxSpeedMps)
                val sigma = if (fix.speedAccuracy != null && fix.speedAccuracy.isFinite() && fix.speedAccuracy > 0.0) {
                    max(0.25, fix.speedAccuracy)
                } else {
                    when {
                        accuracy == null -> 0.6
                        accuracy <= 10.0 -> 0.6
                        accuracy <= 25.0 -> 1.0
                        else -> 1.8
                    }
                }
                speedKf.update(meas, fix.timestamp, measNoise = sigma).value
            } else if (fix.hasPrevFix && fix.dt > 0.0 && fix.dt <= maxDeltaTimeS) {
                val stationary = fix.deltaM < minDistanceM
                val posSpeed = if (stationary) 0.0 else min(fix.deltaM / fix.dt, maxSpeedMps)
                val sigma = if (stationary) 0.25 else max(0.35, SQRT2 * max(2.0, accuracy ?: 5.0) / fix.dt)
                speedKf.update(posSpeed, fix.timestamp, measNoise = sigma, force = stationary).value
            } else {
                null
            }

            val filteredAlt: Double? = if (fix.altitude != null && fix.altitude.isFinite()) {
                val sigmaAlt = if (fix.altitudeAccuracy != null && fix.altitudeAccuracy.isFinite() && fix.altitudeAccuracy > 0.0) {
                    max(1.5, fix.altitudeAccuracy)
                } else {
                    max(1.5, (accuracy ?: 5.0) * 0.6)
                }
                altKf.update(fix.altitude, fix.timestamp, measNoise = sigmaAlt).value
            } else {
                null
            }

            return LiveGpsOutput(true, true, false, speed, filteredAlt)
        }
    }
}
