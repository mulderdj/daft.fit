# Phase 9b: challenges, quests and opt-in leaderboards

Status: design input from DJ, 2026-12-07. 9b's full spec (batches, tests) is written after 9a ships; this file
holds the agreed direction so 9a doesn't build against it. Parent: `spec-phase-9-sharing.md`, section 5.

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
