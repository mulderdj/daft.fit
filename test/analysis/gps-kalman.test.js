import {
    latLonToEnu,
    enuToLatLon,
    despikeHampel,
    createScalarKalman,
    smoothScalarRTS,
    smoothTrack2DKF,
    createLiveGpsFilter,
} from '../../src/analysis/gps-kalman.js';

function stddev(xs) {
    const m = xs.reduce((a, b) => a + b, 0) / xs.length;
    return Math.sqrt(xs.reduce((a, b) => a + (b - m) ** 2, 0) / xs.length);
}

// Deterministic pseudo-Gaussian generator (Box-Muller over fixed LCG) so tests never flake
function makeRng(seed = 42) {
    let s = seed >>> 0;
    const uniform = () => {
        s = (1664525 * s + 1013904223) >>> 0;
        return (s + 0.5) / 4294967296;
    };
    return () => {
        const u1 = Math.max(1e-9, uniform());
        const u2 = uniform();
        return Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    };
}

describe('latLonToEnu / enuToLatLon', () => {
    test('round-trips coordinates accurately near mid-latitudes', () => {
        const originLat = 52.3676, originLon = 4.9041;
        const enu = latLonToEnu(52.3712, 4.9105, originLat, originLon);
        expect(enu.y).toBeCloseTo(400.3, 0);
        expect(enu.x).toBeGreaterThan(400);
        const back = enuToLatLon(enu.x, enu.y, originLat, originLon);
        expect(back.lat).toBeCloseTo(52.3712, 6);
        expect(back.lon).toBeCloseTo(4.9105, 6);
    });
});

describe('despikeHampel', () => {
    test('strips 1-3 s blips while preserving 5 s+ surges at sharp edges', () => {
        const arr = new Array(40).fill(3.0);
        // 3 s GPS spike at 8..10
        arr[8] = 5.2; arr[9] = 5.4; arr[10] = 5.1;
        // 5 s real surge at 18..22
        for(let i = 18; i <= 22; i++) arr[i] = 5.0;

        const out = despikeHampel(arr);
        expect(out[8]).toBe(3.0);
        expect(out[9]).toBe(3.0);
        expect(out[10]).toBe(3.0);
        for(let i = 18; i <= 22; i++) expect(out[i]).toBe(5.0);
    });

    test('eliminates small-window MAD masking so 2 s spikes are rejected under 1 Hz noise', () => {
        const rng = makeRng(303);
        const raw = Array.from({length: 3600}, () => Math.max(0.5, 3.333 + rng() * 0.25));
        const spikeIdx = [];
        for(let k = 0; k < 5; k++) {
            const i = 200 + k * 600;
            raw[i] += 1.5;
            raw[i + 1] += 1.5;
            spikeIdx.push(i, i + 1);
        }
        const out = despikeHampel(raw);
        const rejected = spikeIdx.filter(i => out[i] < 4.2).length;
        expect(rejected / spikeIdx.length).toBeGreaterThanOrEqual(0.85);
    });

    test('never crosses null or paused boundaries', () => {
        const arr = [3.0, 3.0, 3.0, 3.0, 6.0, 6.0, 6.0, 6.0];
        const out = despikeHampel(arr, {paused: i => i >= 4 && i <= 5});
        expect(out[3]).toBe(3.0);
        expect(out[6]).toBe(6.0);
    });
});

describe('createScalarKalman', () => {
    test('cuts 1 Hz white noise std by > 40%', () => {
        const rng = makeRng(101);
        const raw = Array.from({length: 120}, () => 3.5 + rng() * 0.6);
        const kf = createScalarKalman({processNoise: 0.02, measNoise: 0.6});
        const filtered = raw.map((v, i) => kf.update(v, i * 1000).value);
        expect(stddev(filtered.slice(15))).toBeLessThan(stddev(raw.slice(15)) * 0.6);
    });

    test('rejects 1-2 spikes via Mahalanobis gate and re-anchors on 3rd agreeing jump', () => {
        const kf = createScalarKalman({processNoise: 0.1, measNoise: 0.25, gateReject: 4.5});
        for(let t = 0; t < 20; t++) kf.update(3.5, t * 1000);

        const s1 = kf.update(15.5, 20000);
        expect(s1.accepted).toBe(false);
        expect(s1.value).toBeLessThan(3.7);

        const s2 = kf.update(15.6, 21000);
        expect(s2.accepted).toBe(false);
        expect(s2.value).toBeLessThan(3.7);

        // 3rd consecutive agreeing jump forces re-anchor rather than lockout
        const s3 = kf.update(15.5, 22000);
        expect(s3.accepted).toBe(true);
        expect(s3.reanchored).toBe(true);
        expect(s3.value).toBeCloseTo(15.5, 2);
    });

    test('weights lower measNoise more strongly than high measNoise', () => {
        const kfLow = createScalarKalman({processNoise: 0.25, measNoise: 0.3});
        const kfHigh = createScalarKalman({processNoise: 0.25, measNoise: 2.0});
        for(let t = 0; t < 15; t++) {
            kfLow.update(3.0, t * 1000, {measNoise: 0.3});
            kfHigh.update(3.0, t * 1000, {measNoise: 0.3});
        }
        const a = kfLow.update(4.0, 15000, {measNoise: 0.3});
        const b = kfHigh.update(4.0, 15000, {measNoise: 2.5});
        expect(a.value - 3.0).toBeGreaterThan((b.value - 3.0) * 3);
    });
});

describe('smoothScalarRTS', () => {
    test('zero phase lag and crisp peak preservation on a 15 s sprint', () => {
        const speed = new Array(90).fill(3.0);
        for(let i = 35; i < 50; i++) speed[i] = 5.0; // 15 s sprint centred at 42
        const smoothed = smoothScalarRTS(speed);
        // best 15 s mean is preserved above 4.75 m/s
        let best = 0, bestCenter = -1;
        for(let i = 0; i <= smoothed.length - 15; i++) {
            const mean = smoothed.slice(i, i + 15).reduce((a, b) => a + b, 0) / 15;
            if(mean > best) { best = mean; bestCenter = i + 7; }
        }
        expect(best).toBeGreaterThanOrEqual(4.75);
        expect(Math.abs(bestCenter - 42)).toBeLessThanOrEqual(1);
    });

    test('enforces cadence=0 ZUPT on residual GPS drift', () => {
        const speed = new Array(30).fill(3.5);
        const cadence = new Array(30).fill(85);
        for(let i = 10; i < 20; i++) {
            speed[i] = 0.7;
            cadence[i] = 0;
        }
        const smoothed = smoothScalarRTS(speed, {cadence});
        expect(smoothed[15]).toBeLessThan(0.15);
    });

    test('splits at re-anchor cliffs without smearing +60 m jumps across the edge', () => {
        const alt = new Array(60).fill(50);
        for(let i = 30; i < 60; i++) alt[i] = 110;
        const smoothed = smoothScalarRTS(alt, {
            hampel: false, processNoise: 0.04, measNoise: 1.2, rateDecayTau: 15, initRateVar: 0.25,
            gateReject: 4.5, gateHuber: 2.5, minValue: -500, maxValue: 9000, maxRate: 5,
        });
        expect(smoothed[28]).toBeCloseTo(50, 1);
        expect(smoothed[33]).toBeCloseTo(110, 1);
    });
});

describe('smoothTrack2DKF', () => {
    const t0 = Date.UTC(2026, 10, 18, 8, 0, 0);

    test('clean linear track matches true distance and velocity within < 0.5%', () => {
        const pts = Array.from({length: 120}, (_, i) => ({
            tMs: t0 + i * 1000,
            lat: 45.2 + i * 0.00007,
            lon: 5.7,
        }));
        const smoothed = smoothTrack2DKF(pts);
        const expectedDist = latLonToEnu(45.2 + 119 * 0.00007, 5.7, 45.2, 5.7).y;
        const actualDist = smoothed[smoothed.length - 1].distance;
        expect(Math.abs(actualDist - expectedDist) / expectedDist).toBeLessThan(0.005);
        expect(smoothed[60].speed).toBeCloseTo(expectedDist / 119, 1);
    });

    test('rejects a single 80 m multipath teleport without inflating distance or speed', () => {
        const pts = Array.from({length: 60}, (_, i) => ({
            tMs: t0 + i * 1000,
            lat: 45.2 + i * 0.00005,
            lon: 5.7,
        }));
        const trueDist = latLonToEnu(45.2 + 59 * 0.00005, 5.7, 45.2, 5.7).y;
        // Single 80 m eastward spike at index 30
        pts[30].lon += 0.00105;
        const smoothed = smoothTrack2DKF(pts);
        expect(Math.abs(smoothed[59].distance - trueDist) / trueDist).toBeLessThan(0.02);
        expect(Math.max(...smoothed.map(p => p.speed))).toBeLessThan(12);
    });

    test('cuts speed RMSE by > 50% on Gaussian-noisy 1 Hz GPS coordinates', () => {
        const rng = makeRng(2026);
        const trueStepLat = 0.00003; // ~3.33 m/s north
        const mPerDegLon = (6371008.8 * Math.PI / 180) * Math.cos(45.2 * Math.PI / 180);
        const mPerDegLat = 6371008.8 * Math.PI / 180;
        const pts = Array.from({length: 120}, (_, i) => ({
            tMs: t0 + i * 1000,
            lat: 45.2 + i * trueStepLat + (rng() * 3.5) / mPerDegLat,
            lon: 5.7 + (rng() * 3.5) / mPerDegLon,
        }));
        const trueSpeed = trueStepLat * mPerDegLat;
        const rawSpeeds = pts.slice(1).map((p, idx) => {
            const q = pts[idx];
            const enu = latLonToEnu(p.lat, p.lon, q.lat, q.lon);
            return Math.hypot(enu.x, enu.y);
        });
        const smoothed = smoothTrack2DKF(pts);
        const rawRmse = Math.sqrt(rawSpeeds.slice(10, 110).reduce((a, v) => a + (v - trueSpeed) ** 2, 0) / 100);
        const kfRmse = Math.sqrt(smoothed.slice(10, 110).reduce((a, p) => a + (p.speed - trueSpeed) ** 2, 0) / 100);
        expect(kfRmse).toBeLessThan(rawRmse * 0.5);
    });
});

describe('createLiveGpsFilter', () => {
    test('initializes on exact first fix, gates poor accuracy and teleports, dampens noise', () => {
        const f = createLiveGpsFilter();
        const t0 = 1700000000000;
        const r0 = f.update({
            accuracy: 5, altitude: 25, rawSpeed: 4.0, timestamp: t0, deltaM: 0, dt: 0, hasPrevFix: false,
        });
        expect(r0).toMatchObject({accurate: true, acceptedPos: true, speed: 4.0, altitude: 25});

        // Poor accuracy rejected completely
        const badAcc = f.update({
            accuracy: 90, altitude: 400, rawSpeed: 30, timestamp: t0 + 1000, deltaM: 100, dt: 1, hasPrevFix: true,
        });
        expect(badAcc).toEqual({accurate: false, acceptedPos: false, reanchorPos: false, speed: null, altitude: null});

        // Teleport > 40 m/s rejected
        const tp = f.update({
            accuracy: 5, altitude: 25, rawSpeed: 4.0, timestamp: t0 + 2000, deltaM: 200, dt: 1, hasPrevFix: true,
        });
        expect(tp.acceptedPos).toBe(false);
        expect(tp.speed).toBeNull();

        // Noisy 1 Hz speed and altitude damped cleanly
        const rng = makeRng(77);
        const rawAlts = [], filtAlts = [];
        const rawSpeeds = [], filtSpeeds = [];
        for(let i = 1; i <= 40; i++) {
            const s = 4.0 + rng() * 0.8;
            const a = 25 + rng() * 2.0;
            rawSpeeds.push(s);
            rawAlts.push(a);
            const r = f.update({
                accuracy: 5, altitude: a, rawSpeed: s, timestamp: t0 + (i + 2) * 1000, deltaM: s, dt: 1, hasPrevFix: true,
            });
            filtSpeeds.push(r.speed);
            filtAlts.push(r.altitude);
        }
        expect(stddev(filtSpeeds.slice(10))).toBeLessThan(stddev(rawSpeeds.slice(10)) * 0.75);
        expect(stddev(filtAlts.slice(10))).toBeLessThan(stddev(rawAlts.slice(10)) * 0.6);
    });
});
