// Challenge Studio Slice 1: pure GPS segment matcher — all 8 edge-case fixtures
// from 2026-12-09-challenge-studio-notes.md plus binary .fit round-trip.
import test from 'node:test';
import assert from 'node:assert/strict';
import { matchSegment, segmentFromTrack } from '../src/daft-backend/segment-matcher.js';
import { localActivity } from '../src/fit/local-activity.js';
import { readRide } from '../src/training/fit-records.js';

const BASE_LAT = 45.09;
const BASE_LON = 6.07;
const DEG_PER_M_LAT = 1 / 111_195;
const DEG_PER_M_LON = 1 / (111_195 * Math.cos((BASE_LAT * Math.PI) / 180));

function enuToLatLon(eastM, northM) {
  return {
    lat: BASE_LAT + northM * DEG_PER_M_LAT,
    lon: BASE_LON + eastM * DEG_PER_M_LON,
  };
}

// A 1,000 m northbound straight climb: y = 0 -> 1,000 m
function straightClimbSegment(lenM = 1000) {
  const pts = [];
  for (let y = 0; y <= lenM; y += 25) pts.push(enuToLatLon(0, y));
  return segmentFromTrack(pts);
}

// A 1,200 m switchback climb: east 400 m -> north 60 m -> west 400 m -> north 60 m -> east 400 m
function hairpinSegment() {
  const pts = [];
  for (let x = 0; x <= 400; x += 20) pts.push(enuToLatLon(x, 0));
  for (let y = 15; y <= 150; y += 15) pts.push(enuToLatLon(400, y));
  for (let x = 380; x >= 0; x -= 20) pts.push(enuToLatLon(x, 150));
  for (let y = 165; y <= 300; y += 15) pts.push(enuToLatLon(0, y));
  for (let x = 20; x <= 400; x += 20) pts.push(enuToLatLon(x, 300));
  return segmentFromTrack(pts);
}

test('1. clean pass: crosses start and finish with sub-second linear interpolation', () => {
  const seg = straightClimbSegment(1000);
  // Rider starts at y = -45 m and rides north at 10 m/s:
  // t=4 -> y=-5, t=5 -> y=+5 => crosses start at t = 4.5 s
  // t=104 -> y=995, t=105 -> y=1005 => crosses finish at t = 104.5 s => elapsed = 100.0 s
  const samples = [];
  for (let t = 0; t <= 112; t++) {
    const p = enuToLatLon(2, -45 + t * 10);
    samples.push({ t, ...p });
  }
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  assert.equal(res.best.startOffsetS, 4.5);
  assert.equal(res.best.finishOffsetS, 104.5);
  assert.equal(res.best.elapsedS, 100);
  assert.equal(res.best.coveragePct, 100);
});

test('2. wrong direction: riding finish to start is rejected', () => {
  const seg = straightClimbSegment(1000);
  const samples = [];
  for (let t = 0; t <= 120; t++) {
    samples.push({ t, ...enuToLatLon(0, 1060 - t * 10) });
  }
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, false);
  assert.equal(res.best, null);
});

test('3. shortcut across a hairpin: skipping intermediate switchbacks is rejected', () => {
  const seg = hairpinSegment();
  // Clean pass along all 3 legs passes:
  const clean = [];
  let t = 0;
  for (let x = -30; x <= 400; x += 8) clean.push({ t: t++, ...enuToLatLon(x, 0) });
  for (let y = 10; y <= 150; y += 8) clean.push({ t: t++, ...enuToLatLon(400, y) });
  for (let x = 392; x >= 0; x -= 8) clean.push({ t: t++, ...enuToLatLon(x, 150) });
  for (let y = 158; y <= 300; y += 8) clean.push({ t: t++, ...enuToLatLon(0, y) });
  for (let x = 8; x <= 430; x += 8) clean.push({ t: t++, ...enuToLatLon(x, 300) });
  assert.equal(matchSegment(seg, clean).matched, true);

  // Shortcut: ride leg 1 to x=200, then cut straight north to (200, 300) and finish east to 430
  const shortcut = [];
  t = 0;
  for (let x = -30; x <= 200; x += 8) shortcut.push({ t: t++, ...enuToLatLon(x, 0) });
  for (let y = 10; y <= 300; y += 8) shortcut.push({ t: t++, ...enuToLatLon(200, y) });
  for (let x = 208; x <= 430; x += 8) shortcut.push({ t: t++, ...enuToLatLon(x, 300) });
  const res = matchSegment(seg, shortcut);
  assert.equal(res.matched, false);
  assert.equal(res.best, null);
});

test('4. GPS noise and brief tree drift (<10% outside corridor) still matches cleanly', () => {
  const seg = straightClimbSegment(1000);
  const samples = [];
  for (let t = 0; t <= 220; t++) {
    const y = -40 + t * 5;
    // Deterministic lateral jitter ±12 m, plus a 120 m tree-canopy drift (52 m east) around y=440..560 (~95% coverage)
    const treeDrift = y >= 440 && y <= 560 ? 52 : Math.sin(t * 1.7) * 12;
    samples.push({ t, ...enuToLatLon(treeDrift, y) });
  }
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  assert.ok(res.best.coveragePct >= 90 && res.best.coveragePct < 100);
  assert.ok(Math.abs(res.best.elapsedS - 200) <= 1);
});

test('5. stop in the middle: elapsed wall-clock time includes stationary and paused time', () => {
  const seg = straightClimbSegment(1000);
  const samples = [];
  // First 500 m at 10 m/s (t = 0..55, crosses start at t = 5.0 s -> reaches y = 500 m at t = 55 s)
  for (let t = 0; t <= 55; t++) samples.push({ t, ...enuToLatLon(0, -50 + t * 10) });
  // Paused / stopped for 90 seconds at y = 500 m (no GPS fixes during timer pause, t jumps from 55 to 145)
  for (let t = 56; t < 145; t++) samples.push({ t, lat: null, lon: null });
  // Remaining 500 m + runout at 10 m/s (t = 145..200, crosses finish y = 1000 at t = 195.0 s)
  for (let k = 0; k <= 55; k++) samples.push({ t: 145 + k, ...enuToLatLon(0, 500 + k * 10) });

  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  // Moving time was 100 s, stop was 90 s -> elapsed segment time MUST be 190 s!
  assert.equal(res.best.elapsedS, 190);
});

test('6. two passes in one ride: fastest pass wins', () => {
  const seg = straightClimbSegment(1000);
  const samples = [];
  let t = 0;
  // Pass 1 at 5 m/s -> 200 s
  for (let y = -40; y <= 1040; y += 5) samples.push({ t: t++, ...enuToLatLon(0, y) });
  // Loop back 150 m east (outside corridor & reverse direction)
  for (let y = 1040; y >= -40; y -= 10) samples.push({ t: t++, ...enuToLatLon(150, y) });
  // Pass 2 at 10 m/s -> 100 s
  for (let y = -40; y <= 1040; y += 10) samples.push({ t: t++, ...enuToLatLon(0, y) });

  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  assert.equal(res.passes.length, 2);
  assert.equal(res.best.elapsedS, 100);
});

test('7. quitting halfway and U-turning back across start is rejected', () => {
  const seg = straightClimbSegment(1000);
  const samples = [];
  let t = 0;
  for (let y = -40; y <= 520; y += 8) samples.push({ t: t++, ...enuToLatLon(0, y) });
  for (let y = 512; y >= -50; y -= 8) samples.push({ t: t++, ...enuToLatLon(5, y) });
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, false);
  assert.equal(res.best, null);
});

test('8. start and finish right near the beginning and end of the .fit file', () => {
  const seg = straightClimbSegment(1000);
  // Rider hits Record 8 m AFTER start line (y = +8 m) and hits Stop 8 m BEFORE finish line (y = 992 m) at 8 m/s
  // True 1000 m distance at 8 m/s = 125.0 s
  const records = [];
  const startMs = Date.UTC(2026, 5, 3, 8, 0, 0);
  for (let i = 0; i <= 123; i++) {
    const p = enuToLatLon(0, 8 + i * 8);
    records.push({ timestamp: startMs + i * 1000, lat: p.lat, lon: p.lon, speed: 8, power: 260, heartRate: 158 });
  }
  const encoded = localActivity.encode({ records, sport: 'cycling' });
  const parsed = readRide(encoded);
  const res = matchSegment(seg, parsed.samples);
  assert.equal(res.matched, true);
  assert.ok(Math.abs(res.best.elapsedS - 125) <= 0.5, `expected ~125s, got ${res.best.elapsedS}`);
});

// A tight, winding 1.2 km road: it swings 40 m each way every 60 m
function windingSegment(corridorM) {
  const pts = [];
  for (let y = 0; y <= 1200; y += 4) pts.push(enuToLatLon(Math.sin((y / 60) * Math.PI) * 40, y));
  return { ...segmentFromTrack(pts), corridorM };
}
const onWinding = (y) => enuToLatLon(Math.sin((y / 60) * Math.PI) * 40, y);

test('9. a long drift out of the worm: found again further along, not stuck (a narrow 20 m worm)', () => {
  const seg = { ...straightClimbSegment(3000), corridorM: 20 };
  const samples = [];
  for (let t = 0; t <= 320; t++) {
    const y = -40 + t * 10;
    // 240 m out by 45 m (8 % of the segment): before, the matcher lost the ride for good
    samples.push({ t, ...enuToLatLon(y >= 1200 && y <= 1440 ? 45 : 0, y) });
  }
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  assert.ok(res.best.coveragePct >= 90 && res.best.coveragePct < 95, String(res.best.coveragePct));
});

test('10. a watch recording every 5 s on a tight, winding road: the bends between points are not held against it', () => {
  const seg = windingSegment(20);
  const samples = [];
  // a point every 5 s, 50 m up the road: the straight line between two points leaves the worm on every bend
  for (let t = 0; t <= 130; t += 5) samples.push({ t, ...onWinding(-40 + t * 10) });
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, true);
  assert.ok(res.best.coveragePct >= 95, String(res.best.coveragePct));
});

test('11. sparse points are no shortcut: a gap too far for the time between is not ridden', () => {
  const seg = hairpinSegment();
  // leg 1, then (one point 6 s later) on leg 3: 800 m along the worm in 6 s
  const samples = [];
  let t = 0;
  for (let x = -30; x <= 200; x += 8) samples.push({ t: t++, ...enuToLatLon(x, 0) });
  t += 6;
  for (let x = 200; x <= 430; x += 8) samples.push({ t: t++, ...enuToLatLon(x, 300) });
  assert.equal(matchSegment({ ...seg, corridorM: 20 }, samples).matched, false);
});

test('12. off course: how much of the worm the ride stayed in, and where it first left it', () => {
  const seg = { ...straightClimbSegment(1000), corridorM: 20 };
  const samples = [];
  for (let t = 0; t <= 110; t++) {
    const y = -40 + t * 10;
    samples.push({ t, ...enuToLatLon(y >= 400 && y <= 700 ? 60 : 0, y) });
  }
  const res = matchSegment(seg, samples);
  assert.equal(res.matched, false);
  assert.equal(res.reason, 'off-course');
  assert.ok(res.coveragePct >= 60 && res.coveragePct < 80, String(res.coveragePct));
  assert.ok(res.leftAtM >= 400 && res.leftAtM <= 440, String(res.leftAtM));
});

// switchbacks closer together than the worm is wide: 300 m legs, 30 m apart
function switchbacks() {
  const pts = [];
  for (let leg = 0; leg < 6; leg++) {
    for (let i = 0; i <= 30; i++) pts.push(enuToLatLon(leg % 2 ? 300 - i * 10 : i * 10, leg * 30));
  }
  return pts;
}

test('13. tight switchbacks: a wide worm passes the ride a narrow one does (it jumped to the next leg near each turn); a cut across still fails', () => {
  const pts = switchbacks();
  const ride = [{ t: 0, ...enuToLatLon(-30, 0) }, { t: 1, ...enuToLatLon(-10, 0) }];
  let t = 2;
  for (let i = 0; i < pts.length - 1; i++) for (const f of [0, 0.5]) ride.push({ t: t++, lat: pts[i].lat + (pts[i + 1].lat - pts[i].lat) * f, lon: pts[i].lon + (pts[i + 1].lon - pts[i].lon) * f });
  ride.push({ t: t++, ...enuToLatLon(-20, 150) }, { t: t++, ...enuToLatLon(-40, 150) });
  for (const w of [10, 20, 30, 40]) {
    const res = matchSegment({ ...segmentFromTrack(pts), corridorM: w, gateM: Math.max(10, w) }, ride);
    assert.equal(res.matched, true, `${w} m`);
    assert.equal(res.best.coveragePct, 100, `${w} m`);
  }
  // up the middle of the switchbacks instead: start, then straight across the legs to the finish
  const cut = [{ t: 0, ...enuToLatLon(-30, 0) }, { t: 1, ...enuToLatLon(-10, 0) }];
  t = 2;
  for (let x = 0; x <= 150; x += 5) cut.push({ t: t++, ...enuToLatLon(x, 0) });
  for (let y = 5; y <= 150; y += 5) cut.push({ t: t++, ...enuToLatLon(150, y) });
  for (let x = 145; x >= -40; x -= 5) cut.push({ t: t++, ...enuToLatLon(x, 150) });
  assert.equal(matchSegment({ ...segmentFromTrack(pts), corridorM: 40, gateM: 40 }, cut).matched, false);
});
