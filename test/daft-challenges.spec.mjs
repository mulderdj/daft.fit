// Phase 9b Batch 1: challenge definitions, awards, proofs, witnesses and the
// compact form for QR codes.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import {
  buildAwardTemplate, buildChallengeTemplate, canonicalProof, checkRules, decodeChallenge, encodeChallenge,
  parseAward, parseChallenge, parseProof, signWitness, verifyWitness,
} from '../src/daft-protocol/challenges.js';

const T = 1_796_000_000;
const RULES = {
  id: '0123456789abcdef', title: 'Col de la Croix-de-Fer — 90 min', description: 'Stay steady and on target.',
  tier: 'gold', sport: 'cycling', minDurationS: 5400, minCompliancePct: 85, maxDriftTenths: 50,
  unlocks: 'fedcba9876543210', emblem: { shape: 'hexagon', color: '#d4a017' },
  steps: [{ durationS: 600, pct: 60 }, { durationS: 1200, pct: 90 }, { durationS: 300, pct: 50 }],
};
const PROOF = { v: 1, fit_sha256_prefix: 'a4f9c12e8b03', completed_at: '2026-12-07T10:42:00Z', duration_s: 5400, compliance_pct: 93, cardiac_drift_pct: 3.4, min_w_bal_pct: 28 };

const club = generateSecretKey();
const signed = (rules = RULES, sk = club) => finalizeEvent(buildChallengeTemplate(rules, T), sk);

test('definitions: built in one order, read back, and refused when off', () => {
  const ev = signed();
  const c = parseChallenge(ev);
  assert.equal(c.issuer, getPublicKey(club));
  assert.equal(c.coordinate, `30009:${getPublicKey(club)}:daft.fit:challenge:0123456789abcdef`);
  assert.deepEqual(c.rules, RULES);
  assert.deepEqual(ev.tags.find((t) => t[0] === 'max_drift_pct'), ['max_drift_pct', '5']);
  assert.deepEqual(parseChallenge(signed({ ...RULES, maxDriftTenths: 45 })).rules.maxDriftTenths, 45);

  for (const bad of [{ tier: 'platinum' }, { sport: 'swimming' }, { minCompliancePct: 120 }, { minDurationS: 10 }, { title: '' },
    { title: 'x'.repeat(65) }, { title: 'x'.repeat(33) }, { minDistanceM: 500 }, { minSessions: 3 }, { unlocks: RULES.id }, { emblem: { shape: 'heart', color: '#ffffff' } },
    { steps: [{ durationS: 5, pct: 90 }] }]) {
    assert.throws(() => checkRules({ ...RULES, ...bad }), undefined, JSON.stringify(bad));
  }
  assert.throws(() => checkRules({ id: RULES.id, title: 'Nothing', tier: 'bronze', sport: 'running' }), /at least one goal/);

  // a changed tag breaks the signature; an extra tag isn't ours
  assert.equal(parseChallenge({ ...ev, tags: ev.tags.map((t) => (t[0] === 'min_compliance_pct' ? [t[0], '50'] : t)) }), null);
  const extra = finalizeEvent({ ...buildChallengeTemplate(RULES, T), tags: [...ev.tags, ['image', 'https://x.test/a.png']] }, club);
  assert.equal(parseChallenge(extra), null);
});

test('proofs: one exact string; anything else is refused', () => {
  const json = canonicalProof({ min_w_bal_pct: 28, v: 1, cardiac_drift_pct: 3.4, compliance_pct: 93, duration_s: 5400, completed_at: '2026-12-07T10:42:00Z', fit_sha256_prefix: 'a4f9c12e8b03' });
  assert.equal(json, '{"v":1,"fit_sha256_prefix":"a4f9c12e8b03","completed_at":"2026-12-07T10:42:00Z","duration_s":5400,"compliance_pct":93,"cardiac_drift_pct":3.4,"min_w_bal_pct":28}');
  assert.deepEqual(parseProof(json), PROOF);
  assert.equal(parseProof(json.replace('93', '93.0')), null);
  assert.equal(parseProof(json.replace('{"v":1,', '{"v":1, ')), null);
  for (const bad of [{ fit_sha256_prefix: 'a4f9' }, { compliance_pct: 101 }, { cardiac_drift_pct: 3.45 }, { lat: 45.1 }, { completed_at: '2026-12-07' }]) {
    assert.throws(() => canonicalProof({ ...PROOF, ...bad }), undefined, JSON.stringify(bad));
  }
});

test('awards: signed by the athlete; a changed proof fails; witnesses sign the proof, not the event', () => {
  const athlete = generateSecretKey(), a = getPublicKey(athlete);
  const coordinate = parseChallenge(signed()).coordinate;
  const proofJson = canonicalProof(PROOF);
  const w1 = generateSecretKey(), w2 = generateSecretKey();
  const witnesses = [w1, w2].map((sk) => ({ pubkey: getPublicKey(sk), sig: signWitness(sk, a, coordinate, proofJson) }));
  const ev = finalizeEvent(buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, witnesses, createdAt: T }), athlete);
  const award = parseAward(ev);
  assert.equal(award.athlete, a);
  assert.equal(award.witnesses.length, 2);
  assert.ok(!ev.tags.some((t) => t[0] === 'proof_sig'), 'no proof_sig: the event signature covers the proof');

  // the same witness signatures still hold when the award is published again without them, or with them added later
  const bare = parseAward(finalizeEvent(buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, createdAt: T }), athlete));
  assert.ok(witnesses.every((w) => verifyWitness(w, a, coordinate, bare.proofJson)));

  // a changed proof: the event no longer verifies, and the witnesses don't cover it
  const changed = { ...ev, tags: ev.tags.map((t) => (t[0] === 'proof' ? [t[0], t[1].replace('"compliance_pct":93', '"compliance_pct":99')] : t)) };
  assert.equal(parseAward(changed), null);
  assert.equal(verifyWitness(witnesses[0], a, coordinate, changed.tags.find((t) => t[0] === 'proof')[1]), false);

  // a witness can't be the athlete; a bad witness tag is dropped, not fatal
  assert.equal(verifyWitness({ pubkey: a, sig: signWitness(athlete, a, coordinate, proofJson) }, a, coordinate, proofJson), false);
  const t = buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, createdAt: T });
  t.tags.push(['witness', getPublicKey(w1), '00'.repeat(64)]);
  assert.equal(parseAward(finalizeEvent(t, athlete)).witnesses.length, 0);
  assert.throws(() => buildAwardTemplate({ athlete: a, coordinate, proof: PROOF, witnesses: [{ pubkey: getPublicKey(w1), sig: '00'.repeat(64) }], createdAt: T }), /Bad witness/);

  // an award claiming someone else
  const other = finalizeEvent(buildAwardTemplate({ athlete: getPublicKey(w1), coordinate, proof: PROOF, createdAt: T }), athlete);
  assert.equal(parseAward(other), null);
});

test('compact form: rebuilds the exact signed definition, small enough for a QR code, tamper refused', () => {
  const ev = signed();
  const data = encodeChallenge(ev);
  const back = decodeChallenge(data);
  assert.equal(back.event.id, ev.id);
  assert.equal(back.event.sig, ev.sig);
  assert.deepEqual(back.rules, RULES);
  const link = `daftfit://c?${Buffer.from(data).toString('base64url')}`;
  assert.ok(link.length <= 520, `link is ${link.length} bytes`);

  for (const i of [5, 40, 101, 110, data.length - 1]) {
    const t = Uint8Array.from(data);
    t[i] ^= 1;
    assert.equal(decodeChallenge(t), null, `byte ${i}`);
  }
  assert.equal(decodeChallenge(data.subarray(0, 50)), null);

  const minimal = signed({ id: 'aaaaaaaaaaaaaaaa', title: 'Steady hour', tier: 'bronze', sport: 'running', minDurationS: 3600 });
  assert.equal(decodeChallenge(encodeChallenge(minimal)).event.id, minimal.id);
});

test('no built-in curator or club keys anywhere in the app', () => {
  const hits = [];
  const walk = (dir) => {
    for (const name of readdirSync(dir)) {
      const p = join(dir, name);
      if (statSync(p).isDirectory()) walk(p);
      else if (/\.(js|ts|mjs)$/.test(name) && /['"`][0-9a-f]{64}['"`]/.test(readFileSync(p, 'utf8'))) hits.push(p);
    }
  };
  walk('src');
  assert.deepEqual(hits, []);
});
