// A segment cropped from an activity: the track measured along the way, and a stretch cut out.
import test from 'node:test';
import assert from 'node:assert/strict';
import { trackOf, cropTrack, elevationSamples } from '../src/daft-backend/segment-crop.js';
import { segmentFromTrack, matchSegment } from '../src/daft-backend/segment-matcher.js';

const LAT0 = 45.2, LON0 = 5.7, M_LAT = 1 / 111_195;
/** 3 km due north at 5 m/s, climbing 100 m over the middle km; a few fixes without GPS */
const samples = Array.from({ length: 601 }, (_, t) => ({
  t, lat: t === 50 ? undefined : LAT0 + t * 5 * M_LAT, lon: LON0,
  altitude: 200 + Math.max(0, Math.min(100, (t * 5 - 1000) / 10)) + (t % 2) * 0.8,
}));

test('the track: GPS fixes only, distance from the fixes themselves', () => {
  const tr = trackOf(samples);
  assert.equal(tr.length, 600);
  assert.ok(Math.abs(tr.at(-1).d - 3000) < 2, String(tr.at(-1).d));
  assert.deepEqual(trackOf([{ lat: 0, lon: 0 }, {}]), []);
});

test('cropping: length, climb (noise left out) and the time taken; clamped to the track', () => {
  const tr = trackOf(samples);
  const mid = cropTrack(tr, 1000, 2000);
  assert.ok(Math.abs(mid.lengthM - 1000) <= 5, String(mid.lengthM));
  assert.ok(Math.abs(mid.climbM - 100) <= 2, String(mid.climbM));
  assert.ok(Math.abs(mid.elapsedS - 200) <= 1, String(mid.elapsedS));
  const flat = cropTrack(tr, 0, 900);
  assert.ok(flat.climbM < 3, 'a flat stretch with a jittery altimeter has no climb');
  assert.equal(cropTrack(tr, 2500, 9000).lengthM <= 500, true);
  assert.equal(cropTrack(tr, 2000, 1000).points.length <= 1, true, 'finish before start: nothing');
});

test('a cropped stretch makes a segment the same activity matches, in about the time it took', () => {
  const crop = cropTrack(trackOf(samples), 1000, 2000);
  const m = matchSegment(segmentFromTrack(crop.points), samples);
  assert.equal(m.matched, true, m.reason);
  assert.ok(Math.abs(m.best.elapsedS - crop.elapsedS) <= 5, String(m.best.elapsedS));
});

test('a stretch\'s profile: whole metres at even steps; none without an altimeter', () => {
  const crop = cropTrack(trackOf(samples), 1000, 2000);
  const e = elevationSamples(crop.points, 11);
  assert.equal(e.length, 11);
  assert.ok(Math.abs(e[0] - 200) <= 1 && Math.abs(e[10] - 300) <= 1 && Math.abs(e[5] - 250) <= 1, e.join());
  assert.equal(elevationSamples(trackOf(samples.map(({ altitude, ...x }) => x))), null);
});
