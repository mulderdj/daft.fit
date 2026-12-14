// @ts-check
//
// Gated 1D / 2D Kalman filters, Rauch-Tung-Striebel (RTS) zero-phase smoothers,
// and segment-aware Hampel despiker for live and recorded GPS telemetry.
//
// Pure domain module: zero browser, Node, or Capacitor dependencies.
//

const EARTH_RADIUS_M = 6371008.8;
const DEG2RAD = Math.PI / 180;

/** @param {unknown} v @returns {v is number} */
const num = v => typeof v === 'number' && Number.isFinite(v);

/** @param {number} v @param {number} lo @param {number} hi */
const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));

/** @param {number[]} xs */
function medianOf(xs) {
    const sorted = xs.slice().sort((a, b) => a - b);
    const mid = sorted.length >> 1;
    return sorted.length % 2 === 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
}

/**
 * Project WGS-84 coordinates (deg) into a local East-North tangent plane (m).
 * @param {number} lat
 * @param {number} lon
 * @param {number} originLat
 * @param {number} originLon
 * @returns {{x: number, y: number}}
 */
function latLonToEnu(lat, lon, originLat, originLon) {
    const cosLat = Math.max(1e-6, Math.cos(originLat * DEG2RAD));
    return {
        x: (lon - originLon) * DEG2RAD * EARTH_RADIUS_M * cosLat,
        y: (lat - originLat) * DEG2RAD * EARTH_RADIUS_M,
    };
}

/**
 * Unproject local East-North coordinates (m) back to WGS-84 degrees.
 * @param {number} x
 * @param {number} y
 * @param {number} originLat
 * @param {number} originLon
 * @returns {{lat: number, lon: number}}
 */
function enuToLatLon(x, y, originLat, originLon) {
    const cosLat = Math.max(1e-6, Math.cos(originLat * DEG2RAD));
    return {
        lat: originLat + y / EARTH_RADIUS_M / DEG2RAD,
        lon: originLon + x / (EARTH_RADIUS_M * cosLat) / DEG2RAD,
    };
}

/**
 * Segment-aware Hampel outlier filter with per-segment scale capping.
 * With `halfWindow = 4` (9-sample window), 1-4 s blips are <= 4/9 of the window
 * and get replaced by the baseline, while >= 5 s real efforts are preserved.
 * Capping local MAD inflation against the segment's overall residual scale
 * prevents 2-3 s spikes from masking themselves on noisy signals.
 *
 * @param {Array<number|null|undefined>} values
 * @param {object} [opts]
 * @param {((index: number) => boolean)|null} [opts.paused]
 * @param {number} [opts.halfWindow]
 * @param {number} [opts.thresholdSigma]
 * @param {number} [opts.minDelta]
 * @returns {Array<number|null>}
 */
function despikeHampel(values, opts = {}) {
    const paused = opts.paused ?? null;
    const halfWindow = Math.max(1, Math.floor(opts.halfWindow ?? 4));
    const thresholdSigma = opts.thresholdSigma ?? 3.0;
    const minDelta = opts.minDelta ?? 0.6;
    const n = values.length;
    /** @type {Array<number|null>} */
    const out = values.map(v => (num(v) ? v : null));

    let i = 0;
    while(i < n) {
        if(!num(values[i]) || paused?.(i)) {
            i++;
            continue;
        }
        const segStart = i;
        while(i < n && num(values[i]) && !paused?.(i)) i++;
        const segEnd = i;

        /** @type {Array<{idx: number, v: number, m: number, localSigma: number}>} */
        const entries = [];
        /** @type {number[]} */
        const absRes = [];
        for(let k = segStart; k < segEnd; k++) {
            const v = /** @type {number} */ (values[k]);
            const lo = Math.max(segStart, k - halfWindow);
            const hi = Math.min(segEnd - 1, k + halfWindow);
            /** @type {number[]} */
            const xs = [];
            for(let j = lo; j <= hi; j++) xs.push(/** @type {number} */ (values[j]));
            if(xs.length < 3) continue;
            const m = medianOf(xs);
            const localSigma = 1.4826 * medianOf(xs.map(x => Math.abs(x - m)));
            entries.push({idx: k, v, m, localSigma});
            absRes.push(Math.abs(v - m));
        }

        const segSigma = absRes.length >= 9 ? 1.4826 * medianOf(absRes) : Infinity;
        for(const {idx, v, m, localSigma} of entries) {
            const sigma = Number.isFinite(segSigma)
                ? Math.min(localSigma, Math.max(segSigma * 1.5, localSigma * 0.5))
                : localSigma;
            const diff = Math.abs(v - m);
            if(diff > minDelta && diff > thresholdSigma * sigma) {
                out[idx] = m;
            }
        }
    }
    return out;
}

/**
 * 1D constant-velocity Kalman filter with exponential rate damping,
 * Mahalanobis outlier gating, Huber variance inflation, and auto re-anchor.
 *
 * State vector: `[value, rate]` with 2x2 symmetric covariance.
 *
 * @param {object} [opts]
 * @param {number} [opts.processNoise] Continuous white-noise acceleration spectral density `q`
 * @param {number} [opts.measNoise] Default measurement 1-sigma std dev
 * @param {number} [opts.rateDecayTau] Exponential decay time constant (s) for rate; <= 0 disables
 * @param {number} [opts.initRateVar] Initial variance of the rate state
 * @param {number} [opts.gateReject] Mahalanobis z-score threshold to reject single spikes
 * @param {number} [opts.gateHuber] Mahalanobis z-score threshold to down-weight via Huber R scaling
 * @param {number} [opts.maxConsecutiveRejects] Agreeing rejects before re-anchoring filter
 * @param {number} [opts.maxGapS] Re-anchor automatically if dt exceeds this (s)
 * @param {number} [opts.minValue]
 * @param {number} [opts.maxValue]
 * @param {number} [opts.maxRate]
 */
function createScalarKalman(opts = {}) {
    const q = opts.processNoise ?? 0.25;
    const defaultMeasNoise = opts.measNoise ?? 0.35;
    const rateDecayTau = opts.rateDecayTau ?? 6;
    const initRateVar = opts.initRateVar ?? 0.5;
    const gateReject = opts.gateReject ?? 4.5;
    const gateHuber = opts.gateHuber ?? 2.5;
    const maxConsecutiveRejects = opts.maxConsecutiveRejects ?? 3;
    const maxGapS = opts.maxGapS ?? 30;
    const minValue = opts.minValue ?? -Infinity;
    const maxValue = opts.maxValue ?? Infinity;
    const maxRate = opts.maxRate ?? Infinity;

    let initialized = false;
    let x0 = 0;
    let x1 = 0;
    let p00 = 0;
    let p01 = 0;
    let p11 = 0;
    let lastTs = 0;
    let rejects = 0;

    function reset() {
        initialized = false;
        x0 = 0;
        x1 = 0;
        p00 = 0;
        p01 = 0;
        p11 = 0;
        lastTs = 0;
        rejects = 0;
    }

    /**
     * @param {number} value
     * @param {number} timestampMs
     * @param {number} [measNoise]
     * @param {number} [initRate]
     */
    function init(value, timestampMs, measNoise = defaultMeasNoise, initRate = 0) {
        const sigma = measNoise > 0 ? measNoise : defaultMeasNoise;
        const r = sigma * sigma;
        initialized = true;
        x0 = clamp(value, minValue, maxValue);
        x1 = clamp(initRate, -maxRate, maxRate);
        p00 = r;
        p01 = 0;
        p11 = initRateVar;
        lastTs = timestampMs;
        rejects = 0;
        return {
            value: x0,
            rate: x1,
            variance: p00,
            accepted: true,
            reanchored: true,
            dt: 0,
            gamma: 1,
            /** @type {[number, number]} */
            xPred: [x0, x1],
            /** @type {[number, number, number]} */
            pPred: [p00, p01, p11],
            /** @type {[number, number]} */
            xFilt: [x0, x1],
            /** @type {[number, number, number]} */
            pFilt: [p00, p01, p11],
        };
    }

    /**
     * @param {number} meas
     * @param {number} timestampMs
     * @param {{measNoise?: number, force?: boolean}} [stepOpts]
     */
    function update(meas, timestampMs, stepOpts = {}) {
        const sigma = stepOpts.measNoise && stepOpts.measNoise > 0 ? stepOpts.measNoise : defaultMeasNoise;
        if(!initialized) return init(meas, timestampMs, sigma);

        const dt = (timestampMs - lastTs) / 1000;
        if(dt < 0) {
            return {
                value: x0,
                rate: x1,
                variance: p00,
                accepted: false,
                reanchored: false,
                dt: 0,
                gamma: 1,
                /** @type {[number, number]} */
                xPred: [x0, x1],
                /** @type {[number, number, number]} */
                pPred: [p00, p01, p11],
                /** @type {[number, number]} */
                xFilt: [x0, x1],
                /** @type {[number, number, number]} */
                pFilt: [p00, p01, p11],
            };
        }
        if(dt > maxGapS) return init(meas, timestampMs, sigma);

        const gamma = dt > 0 && rateDecayTau > 0 ? Math.exp(-dt / rateDecayTau) : 1;
        const predX0 = x0 + dt * x1;
        const predX1 = gamma * x1;
        // F = [[1, dt], [0, gamma]], Q = q * [[dt^3/3, dt^2/2], [dt^2/2, dt]]
        const dt2 = dt * dt;
        const dt3 = dt2 * dt;
        const fp00 = p00 + dt * p01;
        const fp01 = p01 + dt * p11;
        const pp00 = fp00 + dt * fp01 + q * (dt3 / 3);
        const pp01 = gamma * fp01 + q * (dt2 / 2);
        const pp11 = gamma * gamma * p11 + q * dt;

        const r0 = sigma * sigma;
        const y = meas - predX0;
        const s0 = pp00 + r0;
        const d = Math.abs(y) / Math.sqrt(Math.max(1e-12, s0));

        if(!stepOpts.force && d > gateReject) {
            rejects += 1;
            if(rejects >= maxConsecutiveRejects) {
                return init(meas, timestampMs, sigma);
            }
            x0 = clamp(predX0, minValue, maxValue);
            x1 = clamp(predX1, -maxRate, maxRate);
            p00 = pp00;
            p01 = pp01;
            p11 = pp11;
            lastTs = timestampMs;
            return {
                value: x0,
                rate: x1,
                variance: p00,
                accepted: false,
                reanchored: false,
                dt,
                gamma,
                /** @type {[number, number]} */
                xPred: [predX0, predX1],
                /** @type {[number, number, number]} */
                pPred: [pp00, pp01, pp11],
                /** @type {[number, number]} */
                xFilt: [x0, x1],
                /** @type {[number, number, number]} */
                pFilt: [p00, p01, p11],
            };
        }
        rejects = 0;

        const rEff = !stepOpts.force && d > gateHuber ? r0 * (d / gateHuber) ** 2 : r0;
        const sEff = pp00 + rEff;
        const k0 = pp00 / sEff;
        const k1 = pp01 / sEff;

        x0 = clamp(predX0 + k0 * y, minValue, maxValue);
        x1 = clamp(predX1 + k1 * y, -maxRate, maxRate);
        p00 = Math.max(1e-12, (1 - k0) * pp00);
        p01 = (1 - k0) * pp01;
        p11 = Math.max(1e-12, pp11 - k1 * pp01);
        lastTs = timestampMs;

        return {
            value: x0,
            rate: x1,
            variance: p00,
            accepted: true,
            reanchored: false,
            dt,
            gamma,
            /** @type {[number, number]} */
            xPred: [predX0, predX1],
            /** @type {[number, number, number]} */
            pPred: [pp00, pp01, pp11],
            /** @type {[number, number]} */
            xFilt: [x0, x1],
            /** @type {[number, number, number]} */
            pFilt: [p00, p01, p11],
        };
    }

    function state() {
        return {initialized, value: x0, rate: x1, variance: p00};
    }

    return {reset, init, update, state};
}

/**
 * Run Rauch-Tung-Striebel backward pass on a contiguous sub-segment of forward KF states.
 * @param {Array<{dt: number, gamma: number, xPred: [number, number], pPred: [number, number, number], xFilt: [number, number], pFilt: [number, number, number]}>} steps
 * @returns {Array<[number, number]>}
 */
function rtsBackward2D(steps) {
    const m = steps.length;
    /** @type {Array<[number, number]>} */
    const xs = new Array(m);
    if(m === 0) return xs;
    xs[m - 1] = [steps[m - 1].xFilt[0], steps[m - 1].xFilt[1]];
    for(let k = m - 2; k >= 0; k--) {
        const next = steps[k + 1];
        const cur = steps[k];
        const [pp00, pp01, pp11] = next.pPred;
        const det = pp00 * pp11 - pp01 * pp01;
        if(Math.abs(det) <= 1e-18) {
            xs[k] = [cur.xFilt[0], cur.xFilt[1]];
            continue;
        }
        const inv00 = pp11 / det;
        const inv01 = -pp01 / det;
        const inv11 = pp00 / det;

        // C = P_filt[k] * F_T * inv(P_pred[k+1]), where F_T = [[1, 0], [dt, gamma]]
        const [pf00, pf01, pf11] = cur.pFilt;
        const dt = next.dt;
        const gamma = next.gamma;
        const a00 = pf00 + dt * pf01;
        const a01 = gamma * pf01;
        const a10 = pf01 + dt * pf11;
        const a11 = gamma * pf11;

        const c00 = a00 * inv00 + a01 * inv01;
        const c01 = a00 * inv01 + a01 * inv11;
        const c10 = a10 * inv00 + a11 * inv01;
        const c11 = a10 * inv01 + a11 * inv11;

        const dx0 = xs[k + 1][0] - next.xPred[0];
        const dx1 = xs[k + 1][1] - next.xPred[1];
        xs[k] = [
            cur.xFilt[0] + c00 * dx0 + c01 * dx1,
            cur.xFilt[1] + c10 * dx0 + c11 * dx1,
        ];
    }
    return xs;
}

/**
 * Offline zero-phase Hampel despiker + forward Gated Kalman Filter +
 * backward Rauch-Tung-Striebel smoother.
 * Splits cleanly across pauses/gaps and re-anchor boundaries (cliffs).
 *
 * @param {Array<number|null|undefined>} values
 * @param {object} [opts]
 * @param {number} [opts.dt]
 * @param {((index: number) => boolean)|null} [opts.paused]
 * @param {boolean} [opts.hampel]
 * @param {number} [opts.hampelHalf]
 * @param {number} [opts.hampelMinDelta]
 * @param {number} [opts.hampelSigma]
 * @param {number} [opts.processNoise]
 * @param {number} [opts.measNoise]
 * @param {number} [opts.rateDecayTau]
 * @param {number} [opts.initRateVar]
 * @param {number} [opts.gateReject]
 * @param {number} [opts.gateHuber]
 * @param {number} [opts.minValue]
 * @param {number} [opts.maxValue]
 * @param {number} [opts.maxRate]
 * @param {Array<number|null|undefined>|null} [opts.cadence]
 * @param {number} [opts.zuptSpeedMax]
 * @returns {Array<number|null>}
 */
function smoothScalarRTS(values, opts = {}) {
    const dt = opts.dt ?? 1;
    const paused = opts.paused ?? null;
    const useHampel = opts.hampel !== false;
    const minValue = opts.minValue ?? 0;
    const maxValue = opts.maxValue ?? 15;
    const cadence = opts.cadence ?? null;
    const zuptSpeedMax = opts.zuptSpeedMax ?? 1.2;
    const hasCadence = Array.isArray(cadence) && cadence.some(c => num(c) && c > 0);
    const n = values.length;

    const prepared = useHampel
        ? despikeHampel(values, {
            paused,
            halfWindow: opts.hampelHalf ?? 4,
            minDelta: opts.hampelMinDelta ?? 0.6,
            thresholdSigma: opts.hampelSigma ?? 3.0,
        })
        : values.map(v => (num(v) ? v : null));

    /** @type {Array<number|null>} */
    const out = new Array(n).fill(null);
    let i = 0;
    while(i < n) {
        if(!num(prepared[i]) || paused?.(i)) {
            i++;
            continue;
        }
        const start = i;
        while(i < n && num(prepared[i]) && !paused?.(i)) i++;
        const end = i;

        const kf = createScalarKalman({
            processNoise: opts.processNoise ?? 0.25,
            measNoise: opts.measNoise ?? 0.35,
            rateDecayTau: opts.rateDecayTau ?? 6,
            initRateVar: opts.initRateVar ?? 0.5,
            gateReject: opts.gateReject ?? 4.5,
            gateHuber: opts.gateHuber ?? 2.5,
            maxGapS: Math.max(30, dt * 5),
            minValue,
            maxValue,
            maxRate: opts.maxRate ?? 6,
        });

        /** @type {Array<{indices: number[], steps: any[]}>} */
        const subs = [];
        /** @type {number[]} */
        let curIndices = [];
        /** @type {any[]} */
        let curSteps = [];

        for(let k = start; k < end; k++) {
            let val = /** @type {number} */ (prepared[k]);
            let force = false;
            let stepNoise = opts.measNoise ?? 0.35;
            if(hasCadence && cadence?.[k] === 0 && val < zuptSpeedMax) {
                val = 0;
                force = true;
                stepNoise = 0.05;
            }
            const step = kf.update(val, (k - start) * dt * 1000, {measNoise: stepNoise, force});
            if(step.reanchored && curSteps.length > 0) {
                subs.push({indices: curIndices, steps: curSteps});
                curIndices = [];
                curSteps = [];
            }
            curIndices.push(k);
            curSteps.push(step);
        }
        if(curSteps.length > 0) subs.push({indices: curIndices, steps: curSteps});

        for(const sub of subs) {
            const smoothed = rtsBackward2D(sub.steps);
            for(let j = 0; j < sub.indices.length; j++) {
                out[sub.indices[j]] = clamp(smoothed[j][0], minValue, maxValue);
            }
        }
    }
    return out;
}

/**
 * Offline 2D local-ENU constant-velocity Kalman filter + RTS smoother for
 * raw GPS tracks (e.g. GPX/TCX imports lacking watch-computed speed).
 *
 * @param {Array<{tMs: number, lat: number, lon: number, accuracy?: number|null}>} points
 * @param {object} [opts]
 * @param {number} [opts.maxSpeedMps]
 * @param {number} [opts.maxGapS]
 * @param {number} [opts.processNoise]
 * @param {number} [opts.defaultPosSigmaM]
 * @param {number} [opts.gateReject]
 * @param {number} [opts.gateHuber]
 * @returns {Array<{lat: number, lon: number, speed: number, distance: number}>}
 */
function smoothTrack2DKF(points, opts = {}) {
    const n = points.length;
    if(n === 0) return [];
    const maxSpeedMps = opts.maxSpeedMps ?? 40;
    const maxGapS = opts.maxGapS ?? 30;
    const q = opts.processNoise ?? 2.25;
    const defaultPosSigmaM = opts.defaultPosSigmaM ?? 3.5;
    const gateReject = opts.gateReject ?? 4.5;
    const gateHuber = opts.gateHuber ?? 2.5;
    const gamma = 1;

    if(n === 1) {
        return [{lat: points[0].lat, lon: points[0].lon, speed: 0, distance: 0}];
    }

    /** @type {Array<{lat: number, lon: number, speed: number, distance: number}>} */
    const out = new Array(n);
    let cumDist = 0;

    // Partition into time-contiguous segments (dt > 0 && dt <= maxGapS)
    let segStart = 0;
    while(segStart < n) {
        let segEnd = segStart + 1;
        while(segEnd < n) {
            const dt = (points[segEnd].tMs - points[segEnd - 1].tMs) / 1000;
            if(!(dt > 0 && dt <= maxGapS)) break;
            segEnd++;
        }

        const originLat = points[segStart].lat;
        const originLon = points[segStart].lon;
        const segLen = segEnd - segStart;

        if(segLen === 1) {
            out[segStart] = {lat: originLat, lon: originLon, speed: 0, distance: cumDist};
            segStart = segEnd;
            continue;
        }

        const enuPts = [];
        for(let k = segStart; k < segEnd; k++) {
            const p = points[k];
            const enu = latLonToEnu(p.lat, p.lon, originLat, originLon);
            const acc = p.accuracy;
            const sigma = num(acc) && acc > 0 ? Math.max(1.5, acc / Math.SQRT2) : defaultPosSigmaM;
            enuPts.push({tMs: p.tMs, x: enu.x, y: enu.y, sigma});
        }

        const sigma0 = enuPts[0].sigma;
        const dt1 = (enuPts[1].tMs - enuPts[0].tMs) / 1000;
        const disp0 = Math.hypot(enuPts[1].x - enuPts[0].x, enuPts[1].y - enuPts[0].y);
        const initVx = dt1 > 0 && disp0 / dt1 <= maxSpeedMps ? (enuPts[1].x - enuPts[0].x) / dt1 : 0;
        const initVy = dt1 > 0 && disp0 / dt1 <= maxSpeedMps ? (enuPts[1].y - enuPts[0].y) / dt1 : 0;

        /** @type {Array<{idxStart: number, east: any[], north: any[]}>} */
        const subs = [];

        const makeSub = (/** @type {number} */ localIdx, /** @type {number} */ vx, /** @type {number} */ vy, /** @type {number} */ r) => ({
            idxStart: localIdx,
            xe0: enuPts[localIdx].x, xe1: vx, pe00: r, pe01: 0, pe11: 4,
            xn0: enuPts[localIdx].y, xn1: vy, pn00: r, pn01: 0, pn11: 4,
            lastTs: enuPts[localIdx].tMs,
            rejects: 0,
            east: [/** @type {any} */ ({
                dt: 0, gamma: 1,
                xPred: [enuPts[localIdx].x, vx], pPred: [r, 0, 4],
                xFilt: [enuPts[localIdx].x, vx], pFilt: [r, 0, 4],
            })],
            north: [/** @type {any} */ ({
                dt: 0, gamma: 1,
                xPred: [enuPts[localIdx].y, vy], pPred: [r, 0, 4],
                xFilt: [enuPts[localIdx].y, vy], pFilt: [r, 0, 4],
            })],
        });

        let state = makeSub(0, initVx, initVy, sigma0 * sigma0);

        for(let j = 1; j < segLen; j++) {
            const pt = enuPts[j];
            const dt = (pt.tMs - state.lastTs) / 1000;
            const dt2 = dt * dt;
            const dt3 = dt2 * dt;

            const pxe0 = state.xe0 + dt * state.xe1;
            const pxe1 = state.xe1;
            const fpe00 = state.pe00 + dt * state.pe01;
            const fpe01 = state.pe01 + dt * state.pe11;
            const ppe00 = fpe00 + dt * fpe01 + q * (dt3 / 3);
            const ppe01 = fpe01 + q * (dt2 / 2);
            const ppe11 = state.pe11 + q * dt;

            const pxn0 = state.xn0 + dt * state.xn1;
            const pxn1 = state.xn1;
            const fpn00 = state.pn00 + dt * state.pn01;
            const fpn01 = state.pn01 + dt * state.pn11;
            const ppn00 = fpn00 + dt * fpn01 + q * (dt3 / 3);
            const ppn01 = fpn01 + q * (dt2 / 2);
            const ppn11 = state.pn11 + q * dt;

            const r0 = pt.sigma * pt.sigma;
            const ye = pt.x - pxe0;
            const yn = pt.y - pxn0;
            const se0 = ppe00 + r0;
            const sn0 = ppn00 + r0;
            const d2d = Math.hypot(ye / Math.sqrt(Math.max(1e-12, se0)), yn / Math.sqrt(Math.max(1e-12, sn0)));
            const speedJump = dt > 0 && Math.hypot(ye, yn) / dt > maxSpeedMps * 1.5;

            if(d2d > gateReject || speedJump) {
                state.rejects += 1;
                if(state.rejects >= 3) {
                    subs.push({idxStart: state.idxStart, east: state.east, north: state.north});
                    state = makeSub(j, 0, 0, r0);
                    continue;
                }
                state.xe0 = pxe0; state.xe1 = pxe1; state.pe00 = ppe00; state.pe01 = ppe01; state.pe11 = ppe11;
                state.xn0 = pxn0; state.xn1 = pxn1; state.pn00 = ppn00; state.pn01 = ppn01; state.pn11 = ppn11;
                state.lastTs = pt.tMs;
                state.east.push({dt, gamma, xPred: [pxe0, pxe1], pPred: [ppe00, ppe01, ppe11], xFilt: [pxe0, pxe1], pFilt: [ppe00, ppe01, ppe11]});
                state.north.push({dt, gamma, xPred: [pxn0, pxn1], pPred: [ppn00, ppn01, ppn11], xFilt: [pxn0, pxn1], pFilt: [ppn00, ppn01, ppn11]});
                continue;
            }

            state.rejects = 0;
            const rEff = d2d > gateHuber ? r0 * (d2d / gateHuber) ** 2 : r0;
            const se = ppe00 + rEff;
            const ke0 = ppe00 / se;
            const ke1 = ppe01 / se;
            state.xe0 = pxe0 + ke0 * ye;
            state.xe1 = clamp(pxe1 + ke1 * ye, -maxSpeedMps, maxSpeedMps);
            state.pe00 = Math.max(1e-12, (1 - ke0) * ppe00);
            state.pe01 = (1 - ke0) * ppe01;
            state.pe11 = Math.max(1e-12, ppe11 - ke1 * ppe01);

            const sn = ppn00 + rEff;
            const kn0 = ppn00 / sn;
            const kn1 = ppn01 / sn;
            state.xn0 = pxn0 + kn0 * yn;
            state.xn1 = clamp(pxn1 + kn1 * yn, -maxSpeedMps, maxSpeedMps);
            state.pn00 = Math.max(1e-12, (1 - kn0) * ppn00);
            state.pn01 = (1 - kn0) * ppn01;
            state.pn11 = Math.max(1e-12, ppn11 - kn1 * ppn01);

            state.lastTs = pt.tMs;
            state.east.push({
                dt, gamma,
                xPred: [pxe0, pxe1], pPred: [ppe00, ppe01, ppe11],
                xFilt: [state.xe0, state.xe1], pFilt: [state.pe00, state.pe01, state.pe11],
            });
            state.north.push({
                dt, gamma,
                xPred: [pxn0, pxn1], pPred: [ppn00, ppn01, ppn11],
                xFilt: [state.xn0, state.xn1], pFilt: [state.pn00, state.pn01, state.pn11],
            });
        }
        subs.push({idxStart: state.idxStart, east: state.east, north: state.north});

        for(const sub of subs) {
            const se = rtsBackward2D(sub.east);
            const sn = rtsBackward2D(sub.north);
            for(let m = 0; m < se.length; m++) {
                const origIdx = segStart + sub.idxStart + m;
                if(m > 0) {
                    cumDist += Math.hypot(se[m][0] - se[m - 1][0], sn[m][0] - sn[m - 1][0]);
                }
                const {lat, lon} = enuToLatLon(se[m][0], sn[m][0], originLat, originLon);
                const speed = Math.min(maxSpeedMps, Math.hypot(se[m][1], sn[m][1]));
                out[origIdx] = {lat, lon, speed, distance: cumDist};
            }
        }

        segStart = segEnd;
    }

    return out;
}

/**
 * Live GPS speed & altitude Kalman filter with accuracy gating and multipath rejection.
 *
 * @param {object} [opts]
 * @param {number} [opts.maxAccuracyM]
 * @param {number} [opts.maxSpeedMps]
 * @param {number} [opts.minDistanceM]
 * @param {number} [opts.maxDeltaTimeS]
 * @param {number} [opts.speedProcessNoise]
 * @param {number} [opts.altProcessNoise]
 */
function createLiveGpsFilter(opts = {}) {
    const maxAccuracyM = opts.maxAccuracyM ?? 50;
    const maxSpeedMps = opts.maxSpeedMps ?? 40;
    const minDistanceM = opts.minDistanceM ?? 2;
    const maxDeltaTimeS = opts.maxDeltaTimeS ?? 30;
    const speedProcessNoise = opts.speedProcessNoise ?? 0.18;
    const altProcessNoise = opts.altProcessNoise ?? 0.12;

    const speedKf = createScalarKalman({
        processNoise: speedProcessNoise,
        measNoise: 0.6,
        rateDecayTau: 5,
        initRateVar: 2.0,
        gateReject: 4.5,
        gateHuber: 2.5,
        maxGapS: maxDeltaTimeS,
        minValue: 0,
        maxValue: maxSpeedMps,
        maxRate: 8,
    });

    const altKf = createScalarKalman({
        processNoise: altProcessNoise,
        measNoise: 3.0,
        rateDecayTau: 15,
        initRateVar: 0.16,
        gateReject: 4.0,
        gateHuber: 2.5,
        maxGapS: maxDeltaTimeS,
        minValue: -500,
        maxValue: 9000,
        maxRate: 5,
    });

    let consecutiveTeleports = 0;

    function reset() {
        speedKf.reset();
        altKf.reset();
        consecutiveTeleports = 0;
    }

    /**
     * @param {object} fix
     * @param {number|null} fix.accuracy
     * @param {number|null} fix.altitude
     * @param {number|null} [fix.altitudeAccuracy]
     * @param {number|null} fix.rawSpeed
     * @param {number|null} [fix.speedAccuracy]
     * @param {number} fix.timestamp
     * @param {number} fix.deltaM
     * @param {number} fix.dt
     * @param {boolean} fix.hasPrevFix
     * @returns {{accurate: boolean, acceptedPos: boolean, reanchorPos: boolean, speed: number|null, altitude: number|null}}
     */
    function update(fix) {
        const {
            accuracy,
            altitude,
            altitudeAccuracy = null,
            rawSpeed,
            speedAccuracy = null,
            timestamp,
            deltaM,
            dt,
            hasPrevFix,
        } = fix;

        const accurate = accuracy === null || accuracy <= maxAccuracyM;
        if(!accurate) {
            return {accurate: false, acceptedPos: false, reanchorPos: false, speed: null, altitude: null};
        }

        if(hasPrevFix && dt > 0 && dt <= maxDeltaTimeS && deltaM / dt > maxSpeedMps) {
            consecutiveTeleports += 1;
            if(consecutiveTeleports < 3) {
                return {accurate: true, acceptedPos: false, reanchorPos: false, speed: null, altitude: null};
            }
            consecutiveTeleports = 0;
            return {accurate: true, acceptedPos: false, reanchorPos: true, speed: null, altitude: null};
        }
        consecutiveTeleports = 0;

        /** @type {number|null} */
        let speed = null;
        if(num(rawSpeed) && rawSpeed >= 0) {
            const meas = Math.min(rawSpeed, maxSpeedMps);
            const sigma = num(speedAccuracy) && speedAccuracy > 0
                ? Math.max(0.25, speedAccuracy)
                : accuracy === null
                    ? 0.6
                    : accuracy <= 10
                        ? 0.6
                        : accuracy <= 25
                            ? 1.0
                            : 1.8;
            speed = speedKf.update(meas, timestamp, {measNoise: sigma}).value;
        } else if(hasPrevFix && dt > 0 && dt <= maxDeltaTimeS) {
            const stationary = deltaM < minDistanceM;
            const posSpeed = stationary ? 0 : Math.min(deltaM / dt, maxSpeedMps);
            const sigma = stationary ? 0.25 : Math.max(0.35, Math.SQRT2 * Math.max(2, accuracy ?? 5) / dt);
            speed = speedKf.update(posSpeed, timestamp, {measNoise: sigma, force: stationary}).value;
        }

        /** @type {number|null} */
        let filteredAlt = null;
        if(num(altitude)) {
            const sigmaAlt = num(altitudeAccuracy) && altitudeAccuracy > 0
                ? Math.max(1.5, altitudeAccuracy)
                : Math.max(1.5, (accuracy ?? 5) * 0.6);
            filteredAlt = altKf.update(altitude, timestamp, {measNoise: sigmaAlt}).value;
        }

        return {accurate: true, acceptedPos: true, reanchorPos: false, speed, altitude: filteredAlt};
    }

    return {reset, update};
}

export {
    EARTH_RADIUS_M,
    latLonToEnu,
    enuToLatLon,
    despikeHampel,
    createScalarKalman,
    smoothScalarRTS,
    smoothTrack2DKF,
    createLiveGpsFilter,
};
