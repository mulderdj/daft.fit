# Phase 9b: challenges, quests and opt-in leaderboards

Status: design input from DJ, 2026-12-07; audit and batch plan added 2026-12-07 (sections 4 to 7), approved 2026-12-07, Batches 1 and 2 built (section 8). Parent: `spec-phase-9-sharing.md`, section 5.

## Community badge value, zero-authority curation and consumer UX

Open badge protocols let any keypair mint a badge definition (kind 30009) and self-issue an award (kind 8), so
unfiltered badges carry no credibility. A hardcoded "official" DAFT.fit curator would break the zero-server
design. So DAFT.fit provides only the local `.fit` evaluation engine, the proof protocol and a zero-jargon
interface; clubs, race organizers, coaches and training circles are the authorities.

### 1. No platform authority, three provenance tiers (`trust_source`)

No built-in curators and no central catalogue. Each kind 8 award is classified on the viewer's device:

| Tier | `trust_source` | Rule (evaluated locally) | Treatment |
|---|---|---|---|
| Club / Event / Coach | `curated` | The kind 30009 issuer is in the athlete's **Clubs & Organizers** list (local, optionally synced as a NIP-51 kind 30000 follow set) | Bronze / Silver / Gold / Signature framing, eligible for the public Trophy Case (kind 10008), counts toward club and event standings |
| Circle consensus | `peer_witnessed` | Not from a subscribed club, but co-signed (`witness` tag) by at least 2 peers from the athlete's circles or followed athletes | "Circle Verified" mark ("Witnessed by N peers"), visible across shared circles |
| Personal milestone | `personal` | Graded locally from `.fit` and signed only by the athlete (solo goals, adaptive quest stages) | Under **Personal Milestones**, labelled Personal if shared, never in club or circle rankings |

Trust is subjective and revocable: leaving a club downgrades its unwitnessed badges from `curated` to `personal`
locally, without deleting activities or quest progress.

### 2. Physiological guardrails and proof commitments (`proof`)

Challenge definition (kind 30009) tags:
- `["tier", "bronze" | "silver" | "gold" | "signature"]`: difficulty tier, no XP scores.
- `["sport", "cycling" | "running" | "multisport"]`.
- `["min_duration_s", "<seconds>"]` / `["min_sessions", "<count>"]`: work or consistency floor.
- `["min_compliance_pct", "85"]`, `["max_drift_pct", "5"]`: execution quality gates.
- `["unlocks", "<next-stage-workout-id>"]`: optional calibrated next-stage workout.

Award (kind 8) tags:
- `["proof", "<canonical-json-commitment>"]`, computed locally from the graded `.fit`:
  `{"v":1,"fit_sha256_prefix":"a4f9c12e8b03","completed_at":"2026-12-07T10:42:00Z","duration_s":5400,"compliance_pct":93,"cardiac_drift_pct":3.4,"min_w_bal_pct":28}`
- `["proof_sig", "<schnorr-sig-over-proof-json>"]`: by the athlete's key, so organizers and partners can check the
  summary wasn't changed after grading.
- `["witness", "<peer-pubkey>", "<witness-sig>"]`: optional, repeatable co-signatures.
- Never GPS, device serials, nsec or connector keys; `assertNoSecrets` on every outbound event.

### 3. Zero-jargon UX (en, fr, nl)

`npub`, `pubkey`, kinds, NIP numbers, `relay` and `SHA-256` stay off primary screens, behind **Clubs**,
**Training Circles**, **Challenges**, **Trophy Case** and **Invite QR**.

1. **One-scan club join:** an Invite QR or link shows a preview card (name, emblem, active challenges) and one
   **Join Club** button, which subscribes to the club's issuer key and fetches its challenge rules.
2. **3-step challenge builder** (clubs and circle organizers): pick a goal template (Distance / Climb, Pacing
   Discipline, Multi-Week Block); design the patch (title, Bronze/Silver/Gold rim, geometric emblem, thresholds
   by slider); share an Invite QR card (printable, or sent in group chats) carrying the signed definition.
3. **Automatic post-ride check-off and one-tap witnessing:** a qualifying ride shows "Challenge Completed — 93%
   target compliance"; in a circle, **Verify** on a partner's block adds a `witness` signature.
4. **Progressive disclosure:** Trophy Case cards stay clean, without emoji; **Verification Details** shows the
   `.fit` summary, issuer signature status and witness list.

## Open points for the 9b spec

1. **Who signs a club's kind 8.** NIP-58 counts an award only when its author is the definition's author. The
   athlete's device grades the ride, but can't sign as the club. Options: the athlete publishes a signed claim
   (proof + `proof_sig`) and the club's own device issues kind 8 after checking it; or awards are athlete-signed
   claims that DAFT.fit reads as `curated` when they cite a subscribed club's definition (not NIP-58 compliant
   for other clients).
2. **`proof_sig` beside the event signature.** When the athlete signs the event that carries `proof`, the event
   signature already covers it; a separate `proof_sig` matters only when someone else (the club) issues the
   event. Settles with point 1.
3. **What a witness signs:** the proof JSON, the claim event id, or both; and whether 2 witnesses is per circle.
4. **`fit_sha256_prefix`** (48 bits) lets the athlete later prove which file was graded without publishing it;
   the full hash would let anyone holding the file confirm it. Prefix is the privacy-friendly default.

## 4. Audit (2026-12-07, against PR 5 at 82ac389)

| Needed by 9b | Already there | Missing |
|---|---|---|
| Signing, publishing, offline queue | `sharing.js` (relays with NIP-42, Blossom, outbox), `relay-client.js`, `assertNoSecrets` on outbox saves | kinds 8, 30009, 10008, 30000; a check on every outbound event, not only outbox saves |
| Circles as witness pool | `share-circles.js`: members, encrypted posts with the redacted `.fit` and its key | witness request and reply messages; quorum logic |
| Phone signs for computer | `share` scope, `share-requests` collection, phone confirms then signs (Batch 4) | request types for claim, witness, challenge and club list |
| Grading inputs | `analyseRide` (intervals with targets, `plannedVsActual`, W'bal min, decoupling), `summary.decoupling`, `readRide` | one deterministic grader over a `.fit`; a single compliance % (none exists per ride; `planCompliance` is weekly) |
| QR and links | `qr-code.js` (versions 1 to 10, level L, 271 bytes max), `daftfit://pair` and `daftfit://circle` links | a signed definition does not fit as JSON (about 600 bytes) |
| Workouts for quest stages | workout library with `toZwo`, plan collection | stage workouts as %FTP steps, added on unlock |
| Platform curator keys | none: no 64-hex constants, no "official" keys anywhere in `src/` | keep it so (test) |

French ride page, 412 px: `.rp-body` is a grid with an implicit `auto` column, so its width is the widest
child's min-content. The interval table header ("Intervalles · Afficher les récupérations (7) · Modifier") is
413 px wide in French. Fix: `grid-template-columns: minmax(0, 1fr)` on `.rp-body` and let that header wrap.

## 5. Proposals for the open points

1. **Who signs a club's award: the athlete.** The athlete's kind 8 cites the club's definition (`a` tag) and
   carries `proof`; DAFT.fit reads it as `curated` when the definition's issuer is in the viewer's Clubs list.
   Other Nostr clients will show it as self-issued (not NIP-58 strict). Club-issued kind 8 needs the club's
   device online for every award; it can be added later as "confirmed by the club" without changing this.
2. **Drop `proof_sig`.** The athlete signs the event that carries `proof`, so the event signature covers it.
3. **Witnesses sign the proof, not the event id.** Adding a witness tag changes the event id, so a witness
   signs `sha256("daft.fit:witness:v1" | athlete | definition coordinate | canonical proof JSON)`. The witness's
   phone re-grades the circle's encrypted `.fit` before it signs, so a witness checks the ride, not only the
   summary. A witness counts when the viewer shares a circle with them or follows them (trust is local); 2
   distinct witnesses promote `personal` to `peer_witnessed`. The athlete's phone adds the tags, publishes the
   award again and deletes the older copy (NIP-09).
4. **48-bit `fit_sha256_prefix`** as written.
5. **A club is the organizer's own key** in 9b (no second key in the KeyVault); a club card (name, emblem) is a
   replaceable kind 30078 `daft.fit:club:<id>`. The Clubs list is NIP-51 kind 30000 with its entries encrypted to
   self, and sync is off by default, so which clubs a rider follows stays private.
6. **QR payload is a compact binary form of the signed event**, base64url in `daftfit://c?…`, rebuilt into the
   exact event and checked by signature on scan. Titles up to 32 characters; the QR encoder grows to version 15
   (520 bytes) for headroom. Works offline: scanning needs no relay.
7. **Computers ask, phones sign**, using the existing `share` scope (one permission: "ask my phone to share and
   sign"), with the phone confirming each request.

## 6. Batches

**Batch 1: clubs list, challenge engine, proofs** (no UI)
- `daft-protocol/challenges.ts`: build and parse kind 30009 (tags in section 2, ranges checked), kind 8 with
  `proof`, kind 10008, witness digest, canonical proof JSON, compact binary form.
- `daft-backend/challenge-grader.js`: a pure function over a parsed `.fit` and the definition. Compliance is the
  time-weighted share of work intervals within ±5 % of target (power, or pace for runs); drift is decoupling;
  W'bal floor from the ride's W' and CP; multi-session blocks count qualifying rides in the window. The same
  input always gives the same proof.
- `daft-backend/clubs.js`: subscribe, unsubscribe, optional encrypted kind 30000 sync; `trustOf(award)` gives
  `curated`, `peer_witnessed` or `personal`. Unsubscribing downgrades right away; no ride or progress is deleted.
- Quests: `unlocks` names the next stage's `d`; an unlocked stage's %FTP steps go into the library at the
  rider's current FTP.
- Accept: thresholds pass and fail at their edges; a changed proof fails its check; unsubscribe downgrade;
  no GPS, serial or key in any event (`assertNoSecrets` on every outbound event); no curator keys in `src/`.

**Batch 2: QR invites, witnessing, phone signing**
- Club and challenge invites: encode, decode, signature check, QR up to version 15.
- Witness request and reply inside circles; quorum promotion; republish with tags and delete the old copy.
- Phone request types `claim`, `witness`, `challenge`, `clubs`, queued from the computer and confirmed on the phone.
- Accept: QR round trip byte-exact and tamper rejected; 1 witness stays `personal`, 2 promote, an unknown
  witness doesn't count; a desktop request reaches the phone, waits while it is offline, and is signed only by
  the phone; a computer without the scope is refused.

**Batch 3: screens, overflow fix, full verification**
- Clubs and Challenges hub with the one-scan join card; 3-step builder (template, patch with
  Bronze/Silver/Gold rim and emblem, Invite QR card that prints); post-ride check-off card; Verify in circle
  posts; Trophy Case with a Verification Details drawer. en, fr, nl; no emoji; none of the words in section 3.
- French ride page overflow fix (section 4).
- Accept: screens in en/fr/nl at desktop and 412 px with no clipping or sideways scroll; typecheck, build,
  Jest, test:daft, visual check, test:electron, Android (CI).

## 7. Test matrix

| Area | Test file | Cases |
|---|---|---|
| Definitions, proofs, compact form | `test/daft-challenges.spec.mjs` | build and parse, bad ranges, canonical JSON, changed proof, binary round trip |
| Grader | `test/daft-challenge-grader.spec.mjs` | compliance and drift edges, W'bal floor, runs by pace, multi-session window, same input same proof |
| Clubs and trust | `test/daft-clubs.spec.mjs` | three tiers, unsubscribe downgrade, encrypted list, no curator constants |
| Witnessing | `test/daft-witness.spec.mjs` | quorum 1 and 2, unknown witness, re-grade mismatch refused, republish and delete |
| Phone signing | `test/daft-phone-sync.spec.mjs` | each new request type, offline queue, scope refused |
| Secrets | every spec above | `assertNoSecrets` on each outbound event and stored record |
| Screens | `test/views/*.test.js`, visual check | render, no emoji or listed words, 412 px |

## 8. Built

Approved by DJ 2026-12-07 with all seven proposals. Witness note from DJ: offer Verify only when the circle post
carries the encrypted `.fit` and it passes the witness's own re-grade (Batch 2).

**Batch 1 (2026-12-07).** `daft-protocol/challenges.ts` (definitions in one fixed tag order, awards with
`proof` and `witness` tags, canonical proof JSON, witness digest and signatures, Trophy Case, compact binary
form), `daft-backend/challenge-grader.js` (compliance, drift, W'bal floor, blocks), `daft-backend/clubs.js`
(list, three trust levels, encrypted sync off by default), `daft-backend/challenges.js` (keep, create, claim,
awards with their trust worked out live, quest stages, Trophy Case, fetch a club's challenges). `sharing.js` now
checks every outbound event for secrets. Tests: `test/daft-challenges.spec.mjs`,
`test/daft-challenge-grader.spec.mjs`, `test/daft-clubs.spec.mjs`.

Found while building:
- Definition tags beyond section 2, so a QR code can carry a whole challenge: `name`, `description`,
  `window_days` (the window for `min_sessions`), `emblem` (shape, colour) and `step` (a stage workout, %FTP).
  A definition with any other tag isn't read, because the compact form must rebuild the exact event.
- Runs have no compliance yet: the app's workouts carry power targets only. A running challenge can use
  duration, sessions and drift.
- `verifyEvent` (nostr-tools) remembers its answer on the object it checked, so a copy changed afterwards still
  passed. Challenge and award parsing now checks a fresh copy. 9a's parsers read events fresh from relays.
- Pulling the clubs list from another device adds clubs; it doesn't remove ones dropped elsewhere.

**Batch 2 (2026-12-07).**
- **QR codes:** `qr-code.js` now goes up to version 15 (520 bytes); every length up to 520 bytes scans back
  exactly (jsQR) at 3 and 6 px per module.
- **Invites:** `challenges.ts` adds club cards (kind 30078, name and emblem) and invite links
  (`daftfit://challenge?`, `daftfit://club?`) holding the signed event, checked on a fresh copy. Joining works
  offline; a club's challenges are fetched once the rider's servers answer.
- **Witnessing:**
  - `share-circles.js` lets a circle post carry the athlete's claim, and puts the workout steps and FTP into the
    circle's `.fit` when it has power.
  - The new `witness` circle message is taken only from a current member of that circle.
  - `witness.js` offers Verify only after this device decrypts the circle's `.fit`, re-grades it and gets a pass
    that matches the claim. It answers `no-file` without the file.
  - The athlete's phone adds each witness, publishes the award again and deletes the older copy.
- **Sign requests:** a new `sign-requests` collection under the `share` scope, with phone feature `sign`, carries
  `challenge`, `claim` and `witness` requests. `sign-requests.js` carries them out on the phone after the rider
  confirms, grading its own copy.
- **Tests:** `test/daft-witness.spec.mjs`, sign requests in `test/daft-phone-sync.spec.mjs`.

Found while building:
- The circle copy is the redacted file, so a witness can't match the 48-bit fingerprint or recompute the W'bal
  floor (it needs the athlete's CP and W'). A witness checks that the challenge passes on the copy, and that
  duration (±2 % or 60 s), compliance (±2), drift (±0.5) and end time (±2 min) match the claim.
- A block of sessions can't be witnessed from one post.
- Descriptions are capped at 120 bytes, so a challenge with every field at its limit still fits the Invite QR.

### Batch 3: screens (en, fr, nl)

- Rider menu gets a Challenges tab: join a club or add a challenge from an Invite QR (camera) or link, with
  an offline preview and one Join Club button; your clubs, with an Invite QR for a club you run; challenges
  with their Invite QR; Verify in Training Circles; the Trophy Case.
- 3-step builder: goal template (Distance / Climb, Pacing Discipline, Multi-Week Block), patch designer
  (rim, emblem, colour, sliders, live preview), then the Invite QR. Names are capped at 32 characters.
- New goals: minimum distance (1–1000 km) and minimum climbing (50–20 000 m), carried in the proof only
  when asked for, and matched by witnesses within ±2 % or 100 m and ±10 % or 20 m.
- The ride page shows a completion card with Claim when a ride meets a challenge the rider holds.
- Verify shows only when the circle post carries the ride file and the local re-grade passes; otherwise the
  reason in plain words. Circle Verified shows once 2 known witnesses have signed.
- Trophy Case: club awards (up to 4 shown on the profile), Circle Verified and Personal Milestones apart,
  each with a Verification Details drawer. A challenge you made yourself counts as Personal unless you
  follow its issuer as a club.
- A computer that can ask its phone to sign sends challenge, claim and witness requests there.
- French ride page at 412 px: `.rp-body` now uses `minmax(0, 1fr)` and the interval header wraps, so the
  page no longer scrolls sideways.
