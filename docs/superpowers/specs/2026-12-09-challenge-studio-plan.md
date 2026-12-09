# Challenge Studio — Research, Architecture & Batch Plan

**Date:** 2026-12-09  
**Status:** Design & batch plan for review (no implementation code written yet)  
**Inputs:** `docs/superpowers/specs/2026-12-09-challenge-studio-notes.md`, `docs/superpowers/spec-phase-9-challenges-quests.md`, `docs/daft-fit/INVARIANTS.md`, and direct audit of `main` at `fed9518`.

---

## 1. Codebase Audit (Ground Truth on `main`)

### 1.1 Module-by-Module Findings

| Module | What is solid | Tight couplings & constraints that block Challenge Studio |
|---|---|---|
| `src/daft-protocol/challenges.ts` (`490` loc) | Pure, zero-I/O protocol layer. Guards against `nostr-tools` `verifyEvent` mutation caching via fresh plain copies (L95–99). Deterministic `canonicalProof()` (L211–225). Witness signs a digest decoupled from award event `id` (L230–232). Offline binary QR invites verified by Schnorr signature. | **1. Zero QR headroom:** `INVITE_LINK_MAX = 520` (L380) minus 20-char prefix = 500 base64url chars = **375 raw bytes max**. Fixed binary header is 113 bytes (`1+32+64+4+8+1+1+2`) and worst-case v1 fields sum to 262 bytes = **375/375 bytes (0 bytes left)**.<br>**2. Total tag lock-in:** `parseChallenge()` (L149, L179–180) rejects non-empty `content`, any unknown tag, or any tag order difference.<br>**3. Fixed tier & flat quests:** `tier` is hardcoded by creator (L47); `unlocks` links only one 16-hex stage (L56); `steps` capped at 16 integer `%FTP` steps (L34, L41).<br>**4. Self-signed-only `kind 8`:** `parseAward()` (L281) requires `p[0][1] === event.pubkey`, rejecting NIP-58-strict club-signed awards.<br>**5. Closed `Proof` schema:** `checkProof()` (L193–207) throws on unknown keys; lacks `grader_v`, earned `medal`, segment crossings, best-effort metric, or multi-session hashes. |
| `src/daft-backend/challenge-grader.js` (`165` loc) | Pure, deterministic `gradeRide()` and `gradeBlock()`, deduplicating block rides by `fitSha256` (L141–142). Reuses `analyseRun()`, `intervalsFromSteps()`, `plannedVsActual()`, and `decouplingOf()`. | **1. No grader rule versioning:** Updating climb or interval logic would silently change past grades.<br>**2. Running compliance disabled:** Hardcodes `compliance_pct: onFoot ? null : ...` (L113); `src/analysis/intervals.js` (L47–85) and `src/analysis/ride.js` (L95–108) only handle watts/`%FTP`, even though `src/training/thresholds.js` (L25) already stores `runningPace` and `src/analysis/run.js` (L166–238) computes GAP/steady speed.<br>**3. No totals, segments, best efforts, or workout identity check:** `gradeBlock()` (L138) requires every individual ride to pass per-session goals first, so cumulative period totals (e.g. "500 km in March") cannot be expressed. Grades against whatever `ride.workout` was attached rather than verifying the challenge's prescribed workout.<br>**4. Unused metrics & inconsistencies:** Computes `min_w_bal_pct` (L57–67) with no rule gate; `climbOf()` (L78–84) sums raw 10 s altitude rises without despiking; `readRide()` (`src/training/fit-records.js`, L359–363) does not extract `sub_sport` needed for indoor/outdoor filtering. |
| `src/daft-backend/clubs.js` (`142` loc) | Zero built-in curators. Local subjective `trustOf()` (L36–40) promotes circle leaders automatically while excluding self (L72). Instant local downgrade on unfollow. Encrypted NIP-51 `kind 30000` sync (off by default). | **1. Add-only sync bug:** `pull()` (L118–131) loops over remote entries calling `subscribe()`; unfollowing on device A never removes the club on device B.<br>**2. No `club_confirmed` tier** and no per-club / per-challenge standings opt-in preference.<br>**3. No auto-push** or paired-desktop sign-request for club list changes. |
| `src/daft-backend/challenges.js` (`226` loc) | `assertNoSecrets` on every save and outbound publish; `takeWitness()` (L175–191) republishes and sends NIP-09 `kind 5` for old copies; `stageWorkout()` (L39–46) scales `%FTP` to current FTP. | **1. No automatic post-ride grading:** Nothing subscribes to ride ingestion/sync; `completedBy()` (`src/views/challenge-actions.js`, L59) even filters *out* `minSessions` block challenges, making them unclaimable in UI.<br>**2. Flat catalog vs. joined set:** No distinction between challenges joined by the rider vs. browsed from a club, and no medal-upgrade path (Bronze → Silver → Gold).<br>**3. `localStorage` persistence:** `daftfit:challenges.v1` (L24) will bloat if GPS segments or multi-step workouts are stored there instead of IndexedDB. |
| `src/daft-backend/witness.js` (`98` loc), `src/daft-backend/share-circles.js`, `src/daft-backend/share-posts.js`, `src/views/share-actions.js` | Witness decrypts and locally re-grades the circle's `.fit` before enabling Verify. `CircleRules.challenges` (`admins` \| `all`) already governs who can post challenges (`src/daft-protocol/circles.ts`, L38–41). `CIRCLE_ROUTE_MAX_BYTES = 3 MB` (L87) already supports encrypted route blobs. | **1. Blocks un-witnessable:** `witness.js` (L65) rejects `claimed.sessions !== undefined`.<br>**2. One claim per ride post:** `share-actions.js` (L71) uses `.find()` — completing two challenges on one ride drops the second claim.<br>**3. Cached circle rides drop `claim`:** `refreshRides()` (`share-circles.js`, L739) strips `payload.claim`, forcing live relay queries to check witnessable posts.<br>**4. Running workouts stripped in redacted `.fit`:** `redactedFit()` (`share-posts.js`, L94–96) only embeds `workout` when `withPower` is true.<br>**5. `readCircleNote` locked to v1:** `circles.ts` (L126) rejects any challenge that fails v1 `parseChallenge()`.<br>**6. Cross-member Blossom fetch:** `fetchFile()` (`share-circles.js`, L805–807) queries only the viewer's own Blossom servers (`onlyMyHosts` respected — circle members share a Blossom host or toggle `onlyMyHosts`). |
| `src/daft-backend/sign-requests.js`, `src/daft-backend/phone-writes.js`, `src/daft-protocol/device-sync.ts`, `src/views/phone-requests.js` | Clean key isolation: desktop never holds the rider secret key; phone re-grades rides from its own store before signing. `WRITE_MAX_CONTENT = 512 KB` (`src/daft-protocol/device-relay.ts`, L46) and `PAIRING_V2_MAX_FRAME_BYTES = 4 MB` (`src/daft-protocol/pairing-v2.ts`, L34) give ample local transport headroom. | **1. Desktop blind to phone's challenges/clubs/circles:** `SYNC_COLLECTIONS` (`device-sync.ts`, L57–66) omits `challenges`, `clubs`, and `circle-directory`.<br>**2. Strict 3-type v1 gate:** `signRequest()` (`phone-writes.js`, L351–372) only accepts v1 `challenge`, single-ride `claim`, and single-post `witness` — no batch quest publishing, club sync, trophy case, block claims, or club confirmations.<br>**3. One confirmation per event:** Publishing a 4-stage quest + circle post would prompt 5+ taps with partial-failure risk. |
| Batch 3 UI (`src/views/challenges-panel.js`, `src/views/circle-challenges.js`, `src/views/challenge-check.js`, `src/views/training/circle-feed.js`) | Plain-language copy in `en`, `fr`, `nl`; zero emojis; SVG geometric patches (`src/views/emblem.js`); offline Invite QR scanner + printable card; progressive disclosure (`<details>`). | **1. Disconnected build vs. post:** Circle Feed's "New challenge" (`circle-feed.js`, L261–266) only selects pre-made challenges and tells the user to go build one in `You → Challenges`.<br>**2. 3 rigid templates:** No Totals over dates, Segment, Best Effort, Workout upload, Bronze/Silver/Gold sliders, Quest nesting, or dry-run preview.<br>**3. No active progress, quest map, or standings view.**<br>**4. Buried Verify & ephemeral picks:** Verify lives behind a manual button in `You → Circles` (`challenges-panel.js`, L345) instead of inline on circle rides; `_trophyPick` (L370) resets on unmount; witness/author lines show raw hex prefixes (`short(pk)`, L28, L348, L407) even when circle member names (`by`) are known. |

---

## 2. Design Decisions & Trade-offs

| Area / Open Question | Options Considered | Trade-offs | Recommendation |
|---|---|---|---|
| **1. Definition Schema & Backward Compatibility** | **A.** Keep extending v1 tags.<br>**B.** Dual-format: keep v1 tags untouched; add `v: 2` definitions with summary tags + canonical JSON spec in `event.content` (< 8 KB per `INVARIANTS.md` #7) + optional `blob_sha256` for assets > 4 KB. | **A** hits the 375-byte QR cap immediately and cannot express nested quests, polylines, or >16 workout steps.<br>**B** stays 100% readable by existing v1 parsers (v1 rejects `content !== ""` cleanly), supports all 5 building blocks, and aligns with `INVARIANTS.md` #2, #4, and #7. | **Option B.** Map v1 definitions internally into the unified v2 grader model as single-tier challenges without mutating v1 wire events. |
| **2. QR Payload Budget vs. Rich Definitions** | **A.** Raise QR version past v15 (e.g., v25–40).<br>**B.** Always use online pointer links.<br>**C.** **Hybrid:** `daftfit://challenge?` inline binary (v1 + simple v2 ≤ 375 B) for 100% offline scanning; `daftfit://cp?` (~80–160 B content-pinned pointer: `pubkey + id + event_id_sha256 + optional relay hint`) for rich specs; full rich events embedded directly in circle posts. | **A** becomes unscannable on phone cameras and print.<br>**B** breaks offline club-table scanning for simple challenges.<br>**C** keeps simple invites offline, makes rich QRs crisp (QR v6–9), pins the exact content hash against relay tampering, and works privately inside circles without public relays. | **Option C.** Show a plain-language hint in Studio ("Works offline" vs. "Needs internet when scanned outside a circle"). Respect `onlyMyHosts` on pointer fetches. |
| **3. Grader Rule Versioning** | **A.** Always grade with latest app logic.<br>**B.** Record `grader_v` (int) on every definition and `"gv"` in every proof; dispatch pure versioned graders (`v1` frozen, `v2` Studio). | **A** causes app updates (e.g., despiked climb or segment tolerance tweaks) to break peer re-grading across app versions.<br>**B** guarantees determinism across upgrades at a small maintenance cost (pure functions + fixture tests). | **Option B.** Pin `grader_v = 2` on Studio definitions; keep `v1` grading path frozen for existing Phase 9b challenges. |
| **4. Earned Medals & Absolute vs. Personal Scales** | **A.** Fixed tier set by creator (Phase 9b).<br>**B.** Earned Bronze / Silver / Gold thresholds (with single-threshold degenerate case = fixed tier); support both `absolute` and `personal` scales. | **A** cannot reward effort levels.<br>**B** satisfies every building block, keeps single-badge parity, and supports both competitive ("< 12:00") and inclusive ("105% FTP") challenges. Never mix `personal` and `absolute` on the same ordered leaderboard. | **Option B.** Automatic medal upgrades supersede lower medals via NIP-09 `kind 5` + new `kind 8`. |
| **5. Running Pace Compliance** | **A.** Keep running limited to duration/sessions/drift.<br>**B.** Add `targetType: "pace"` (`%` of threshold speed / CS, or absolute s/km) to workout steps, `.zwo`/`.mrc`/JSON parsers, and `intervalsFromSteps`/`plannedVsActual`, grading against GAP (outdoor) or steady speed (flat/treadmill) within ±5 %. | **A** leaves runners as second-class citizens in Workout challenges.<br>**B** reuses existing `thresholds.runningPace`, `criticalSpeed`, and `analyseRun()` GAP/steady streams; requires removing the `withPower` guard in `redactedFit()` so peers can witness running workouts. | **Option B.** Flag trail/treadmill pace comparability clearly using existing `paceComparable()` (`src/training/sports.js`, L57). |
| **6. Segment Proof & GPS Privacy** | **A.** Never attach GPS when `gps: false` (segment awards stay `personal`).<br>**B.** Always attach clipped segment track.<br>**C.** **Opt-in clipped segment track** (samples strictly inside `[start-5s, finish+5s]`, shifted to `t=0`, refused if segment intersects any `PrivacyZone`); falls back to `personal` if declined. | **A** forces riders to expose their entire ride route just to get a segment verified.<br>**B** violates DAFT.fit's strict consent-first privacy contract.<br>**C** leaks nothing outside the already-known segment corridor, guards home zones, and puts consent in the athlete's hands. | **Option C** (confirm with DJ in Section 6). |
| **7. Zero-Server Leaderboards & Opt-In** | **A.** Always show every `kind 8` on a public ranked board.<br>**B.** **Dual-scope opt-in:** Encrypted circle boards (per-challenge opt-in; **Finishers** view default, **Standings** ranked toggle); public club/event boards require signed `["standings", "opt-in"]` tag on `kind 8`, filtered locally by `trust_source`, ranked by medal → block metric → `completed_at` (zero XP). | **A** leaks participation without consent and turns casual circles into competitive scoreboards.<br>**B** requires zero servers, protects private circles from relay metadata leakage, separates friendly encouragement from competition, and degrades honestly when offline or with partial relay coverage. | **Option B.** |
| **8. Multi-Session Block Witnessing** | **A.** Leave blocks unwitnessable.<br>**B.** Reference existing circle posts (`claim.posts[]`, zero duplicate uploads) + optional redacted proof bundle blob when individual rides weren't posted to the circle. | **A** leaves Totals and Multi-Week Blocks stuck as `personal`.<br>**B** reuses already-uploaded encrypted `.fit` files first and avoids circle feed spam via optional bundle fallback. | **Option B.** Also upgrade `CirclePostPayload.claim` → `claims[]` (keeping `claim` fallback) so one ride can get multiple awards witnessed. |
| **9. Optional Club-Confirmed `kind 8`** | **A.** Athlete-signed `kind 8` only.<br>**B.** Keep offline athlete-signed `kind 8` as baseline (`curated`), add optional NIP-58-strict organizer-signed `kind 8` (`club_confirmed`) carrying `proof_sig` from athlete. | **A** is non-standard for external NIP-58 clients and offers no organizer verification stamp.<br>**B** stays 100% offline-first for athletes, upgrades seamlessly when the organizer is online, prevents club forgery via `proof_sig`, and is ignored cleanly by older clients. | **Option B.** |
| **10. Clubs List Sync (`kind 30000`)** | **A.** Replace local list with newest remote snapshot.<br>**B.** Encrypted v2 LWW-Element-Set with 180-day tombstones (`{ v: 2, clubs: [{p,n,at}], removed: [{p,at}] }`). | **A** loses offline additions made on device B before sync.<br>**B** merges offline edits across devices cleanly and propagates unfollows deterministically while staying readable from v1 arrays. | **Option B.** |
| **11. Phone-as-Signer for Studio** | **A.** Send one `sign-request` per stage/post.<br>**B.** Read-only `challenges`/`clubs`/`circle-directory` sync phone → desktop + atomic `studio-publish` batch request (one review card, one tap on phone; chunked `blob-put` for assets > 256 KB). | **A** causes confirmation fatigue and half-published quests.<br>**B** gives desktop full Studio + dry-run UX while keeping the rider key strictly on the phone. | **Option B.** |
| **12. Quest Branching in v1** | **A.** Build full branching DAG editor in v1.<br>**B.** Reserve `branches?` in the v2 schema now; ship linear + nested (`all` / `any N` / `ordered`) in v1 Studio UI, defer conditional harder/easier branching UI to follow-up. | **A** significantly expands Studio UI complexity on 412 px screens before real quest patterns are validated.<br>**B** avoids any future protocol break while keeping v1 Studio crisp and fast. | **Option B** (confirm with DJ in Section 6). |

---

## 3. Protocol & Schema Delta

All changes are **strictly additive and backward-compatible** with Phase 9b v1 events on `main`. Every outbound event and local persistence record passes `assertNoSecrets()` (`src/daft-protocol/device-sync.ts`, L130).

### 3.1 Challenge Definition (`kind 30009`) — v2 Rich Spec

Existing v1 events (`content === ""`, fixed tag order) continue parsing via the frozen v1 path. Studio v2 events set `["v", "2"]` and carry a deterministic canonical JSON spec in `content` (target `< 4 KB`, hard cap `< 8 KB` per `INVARIANTS.md` #7).

```json
{
  "kind": 30009,
  "created_at": 1765280000,
  "tags": [
    ["d", "daft.fit:challenge:<16hex>"],
    ["v", "2"],
    ["grader_v", "2"],
    ["name", "Spring Hill Climb"],
    ["block", "segment"],
    ["sport", "cycling"],
    ["emblem", "chevron", "#e4572e"],
    ["board", "finishers"],
    ["blob", "<64hex-sha256>", "segment"]
  ],
  "content": "<canonical JSON ChallengeSpecV2>"
}
```

- **Summary tags (indexed & previewable without parsing large assets):** `d`, `v`, `grader_v`, `name` (≤ 32 chars / 64 B), optional `description` (≤ 240 B in v2), `block` (`totals` | `segment` | `best_effort` | `workout` | `quest`), `sport` (`cycling` | `running` | `multisport`), optional `env` (`any` | `indoor` | `outdoor`), optional `emblem`, optional `board` (`finishers` | `standings`), optional `blob` (`["blob", "<sha256>", "segment" | "workout"]` when asset exceeds 4 KB inline budget — hash-only, never URLs per `INVARIANTS.md` #2).
- **`ChallengeSpecV2` JSON in `content`** (canonical key order, validated strictly on both build and parse):

```ts
interface MedalThresholds {
  /** Single-medal challenges set only one entry (e.g. { bronze } or { signature }). */
  bronze?: number;
  silver?: number;
  gold?: number;
  signature?: number;
}

type DateWindow =
  | { kind: "dates"; from: string; to: string }   // YYYY-MM-DD (local ride day)
  | { kind: "rolling"; days: number };            // 1..365

type BlockSpec =
  | {
      kind: "totals";
      metric: "distance_m" | "duration_s" | "climb_m" | "work_kj" | "tss" | "sessions" | "streak_days";
      medals: MedalThresholds;
      minSessionS?: number;                       // floor per qualifying session (e.g. 1800s for streak/sessions)
      minCompliancePct?: number;
      maxDriftTenths?: number;
    }
  | {
      kind: "segment";
      /** Compact delta-encoded polyline (1e-5 deg ≈ 1.1 m) when ≤ 4 KB; else omitted & fetched via `blob` tag. */
      polyline?: string;
      lengthM: number;
      startBearingDeg: number;                    // 0..359
      finishBearingDeg: number;                   // 0..359
      gateM: number;                              // default 25 (15..50)
      corridorM: number;                          // default 40 (20..80)
      minCoveragePct: number;                     // default 90 (80..100)
      medals: MedalThresholds;                    // elapsed_s (lower is better)
    }
  | {
      kind: "best_effort";
      metric: "power_w" | "power_wkg" | "power_pct_ftp" | "run_distance_s" | "run_gap_pct_cs";
      targetWindow: number;                       // seconds (power/gap) or metres (run_distance_s)
      scale: "absolute" | "personal";
      medals: MedalThresholds;
    }
  | {
      kind: "workout";
      targetType: "power" | "pace";               // %FTP or %thresholdSpeed (CS)
      scale: "absolute" | "personal";
      /** Compact step list (supports >16 steps & ramps); large workouts spill to `blob` tag. */
      steps?: Array<{ d: number; from: number; to?: number; unit?: "pct" | "w" | "spk" }>;
      workoutSha256: string;                      // 64 hex of canonical steps JSON (binds ride grading to this workout)
      medals: MedalThresholds;                    // min compliance_pct per medal (e.g. 80/90/95)
      minCompletedPct?: number;                   // default 85
      maxDriftTenths?: number;
      minWbalPct?: number;                        // 0..100 (cycling only)
    }
  | {
      kind: "quest";
      mode: "all" | "any" | "ordered";
      minParts?: number;                          // required when mode === "any"
      parts: string[];                            // 2..12 child 30009 coordinates
      medalRule: "lowest" | "fixed";
      fixedTier?: Tier;
      /** Reserved for v2.1 branching UI: map earned medal on part[i] -> unlocked coordinate. */
      branches?: Array<{ after: string; when: Tier[]; unlocks: string }>;
    };

interface ChallengeSpecV2 {
  v: 2;
  gv: 2;                                          // grader rule version
  scale: "absolute" | "personal";
  env?: "any" | "indoor" | "outdoor";
  window?: DateWindow;
  block: BlockSpec;
}
```

### 3.2 Dual Invite QR Format

```text
1. Simple offline invite (existing v1 + simple v2 ≤ 375 B raw):
   daftfit://challenge?<base64url(version_byte | compact_binary)>
   - version = 0x01: frozen Phase 9b format (unchanged)
   - version = 0x02: simple v2 Totals / Best Effort / single-goal with B/S/G medals + window + env (fits ~160–240 B)

2. Rich content-pinned pointer invite (segments, >16-step workouts, quests):
   daftfit://cp?<base64url(pointer_binary)>
   Layout: version(1=0x01) | pubkey(32) | id(8) | event_id_sha256(32) | flags(1)
           | [relay_hint_len(1) + utf8] | [title_preview(rest, ≤32 chars)]
   Total: 74–160 raw bytes → 100–215 base64url chars → crisp QR v6–v9
```

On scan of `daftfit://cp?...`: check local cache / circle posts first (instant offline if already present); else query rider's relays for `authors: [pubkey], '#d': ['daft.fit:challenge:' + id]` (only querying a relay hint if `onlyMyHosts === false` or user confirms), then verify `event.id === event_id_sha256` and Schnorr signature before accepting.

### 3.3 Awards (`kind 8`), Proofs v2 & Optional Club Confirmation

- **Proof v2 (`canonicalProof`):** Accepts `v: 1` (frozen) or `v: 2`. New optional fields in fixed canonical order:
  - `gv`: grader version (`2`)
  - `medal`: `"bronze" | "silver" | "gold" | "signature"`
  - `segment_time_s`: number (tenths of a second, e.g. `714.3`), `start_offset_s`, `finish_offset_s`, `coverage_pct` (segment block only — **never lat/lon**)
  - `best_value`: number (best effort value, block-unit-normalized)
  - `total_value`: number (cumulative totals value, e.g. metres / kJ / TSS / streak days)
  - `completed_pct`: integer `0..100` (workout completion share)
  - `session_hashes`: `string[]` (up to 60 12-hex prefixes for multi-session block witnessing)
- **Athlete-signed award (existing + opt-in standings):**
  - `pubkey = athlete`, tags: `["a", coord]`, `["p", athlete]`, `["proof", proofJson]`, optional `["standings", "opt-in"]`, optional `["witness", peerPk, peerSig]*`.
- **Club-confirmed award (new, NIP-58 strict):**
  - `pubkey = issuer` (club/organizer), tags: `["a", coord]`, `["p", athlete]`, `["proof", proofJson]`, `["proof_sig", athleteSig]`, optional `["e", athleteClaimEventId]`, optional `["standings", "opt-in"]`.
  - `proof_sig` is athlete's Schnorr signature over `sha256("daft.fit:claim:v2\n" + athlete + "\n" + coord + "\n" + proofJson)` — proves the athlete submitted the proof so a club cannot fabricate telemetry on an athlete's behalf.
  - `parseAward()` accepts `event.pubkey === athlete` (`issuerSigned: false`) OR `event.pubkey === at.issuer && verifyClaimSig(...)` (`issuerSigned: true`).
  - `trustOf()` returns `'club_confirmed' | 'curated' | 'peer_witnessed' | 'personal'`.
- **Upgrades:** Earning a higher medal or improved ranked metric republishes `kind 8` and sends NIP-09 `kind 5` for the superseded award id.

### 3.4 Circle Posts, Multi-Session Witnessing & Segment Proof Blobs

- **`CircleNote` (`kind 30078`, `src/daft-protocol/circles.ts`, L77):** `type: "challenge"` carries either a v1 or v2 signed `kind 30009` event, plus optional `asset?: CirclePostFile` (encrypted segment GPX/polyline or `.zwo` workout blob up to `CIRCLE_ROUTE_MAX_BYTES = 3 MB`, matching `blob` SHA-256 on the `kind 30009`).
- **`CirclePostPayload` (`src/daft-protocol/circles.ts`, L81):**
  - Add `claims?: CirclePostClaim[]` (up to 8 per post; keep legacy `claim?` populated with `claims[0]` for older readers).
  - Extend `CirclePostClaim`:
    ```ts
    interface CirclePostClaim {
      coordinate: string;
      proof: string;
      /** Multi-session block: coordinates of constituent circle ride posts already shared. */
      posts?: Array<{ post: string; sha256: string }>;
      /** Optional encrypted bundle of redacted session .fits (when rides weren't posted individually). */
      bundle?: CirclePostFile;
      /** Opt-in clipped segment-only track (relative timestamps, guarded against PrivacyZones). */
      segmentTrack?: CirclePostFile;
    }
    ```
  - Persist `claims` on cached `CircleRide` records inside `share-circles.js` `refreshRides()` so Witness checks don't require extra relay round-trips.
- **Encrypted Circle Standings:** Opted-in members publish a lightweight encrypted `kind 1305` (or `kind 30078` `daft.fit:standing:<circle>:<challengeId>`) carrying `{ v: 2, standing: { coordinate, proof, awardId, medal, witnesses, optIn: true } }` encrypted with the circle epoch key — zero relay leakage.
- **Circle `witness` control message:** Bump `v.proof.length` limit in `readCircleMessage()` (`circles.ts`, L176) from `1000` to `2400` bytes to accommodate v2 block proofs with `session_hashes`.

### 3.5 Clubs List Sync (`kind 30000`) — LWW-Element-Set with Tombstones

Inside the existing NIP-44 `sealForSelf` payload of `kind 30000` (`d: "daft.fit:clubs"`):

```json
{
  "v": 2,
  "clubs":   [{ "p": "<64hex>", "n": "Sunday CC", "at": 1765280000000 }],
  "removed": [{ "p": "<64hex>", "at": 1765285000000 }]
}
```

- **Merge rule (`pull`):** Per `pubkey`, compare newest `at` across local + remote `clubs` and `removed`. If `removed.at >= clubs.at`, club is unfollowed locally and tombstone kept (pruned after 180 days, capped at 200 active + 200 tombstones).
- **Backward compat:** If remote content decrypts to a v1 `Array` of `['p', pk, name]`, import with `at = event.created_at * 1000` and empty `removed`.

### 3.6 Phone-as-Signer & Multi-Device Sync Delta

- **New phone features (`PHONE_FEATURES` in `src/daft-protocol/pairing-v2.ts`):**
  - `challenges`: enables read-only replica sync phone → desktop of `challenges` (definitions, joined IDs, awards), `clubs` (followed list), and `circle-directory` (`{ id, name, canPostChallenges }` — **never epoch keys**).
  - `studio-sign`: enables v2 `sign-requests` types under existing `share` scope:
    - `studio-publish`: `{ bundleId, definitions: ChallengeSpecV2[], postToCircles?: string[], noteText?: string, assets?: Array<{ sha256, kind, blobId? | inlineBase64? }> }` (assets > 256 KB staged first via existing chunked `blob-put`)
    - `clubs-sync`: `{ action: "subscribe" | "unsubscribe", pubkey, name? }`
    - `trophy-case`: `{ awardIds: string[] }`
    - `block-claim`: `{ coordinate, rideIds: string[] }`
    - `club-confirm`: `{ claims: Array<{ athlete, coordinate, proof, eventId? }> }`
    - `standings-opt`: `{ coordinate, awardId, optIn: boolean, scope: "public" | "circle", circle?: string }`

```mermaid
sequenceDiagram
    participant D as "Desktop Studio (no secret key)"
    participant P as "Paired Phone (KeyVault)"
    participant R as "Nostr Relays & Blossom"

    D->>D: "Edit multi-stage Quest + Dry-run on synced rides"
    opt "Asset > 256 KB (segment GPX / long workout)"
        D->>P: "blob-put (chunked over pinned pairing-v2)"
    end
    D->>P: "sign-request: studio-publish (1 atomic bundle)"
    P->>P: "Show 1 summary card: Publish 4-stage quest to Sunday Club?"
    Note over P: "Rider taps Confirm once"
    P->>P: "Sign child 30009s -> Sign parent Quest 30009 -> Build circle post"
    P->>R: "Upload encrypted blobs + publish signed events"
    P-->>D: "Replica sync updates desktop challenges + clears Waiting badge"
```

---

## 4. UX Flow & Screen Map (Desktop + 412 px Mobile)

### 4.1 Information Architecture & Navigation

```mermaid
flowchart TD
    YOU["You tab (#you)"] --> HUB["Challenges & Trophies (#you/challenges)"]
    CF["Circle Feed"] -->|"New challenge"| STUDIO["Challenge Studio (#you/challenges/studio)"]
    CF -->|"Inline Verify on ride card"| VER["Re-grade & Verify"]
    CF -->|"Tap challenge card"| DETAIL["Challenge Detail & Finishers/Standings"]

    HUB --> T1["Tab: Active (Joined challenges & Quests)"]
    HUB --> T2["Tab: Trophies (Organiser / Circle / Personal)"]
    HUB --> T3["Tab: Organisers & Join (Scan QR / Follow / Confirmations)"]
    HUB -->|"New challenge"| STUDIO

    T1 --> DETAIL
    T1 -->|"Quest stage workout"| RIDE["Ride page (loaded workout)"]
    T2 --> VDRAW["Verification Details drawer"]
    T3 --> CONF["Organiser Confirmations queue"]

    STUDIO --> S1["Step 1: Pick block or template"]
    S1 --> S2["Step 2: Rules, medals & stages"]
    S2 --> S3["Step 3: Test on your rides + Patch"]
    S3 --> S4["Step 4: Publish to circles & Invite QR"]

    RP["Ride Page"] --> AUTO["Auto-awarded strip (Gold earned / Share to circle)"]
```

### 4.2 Screen Layouts (Desktop vs. 412 px Mobile)

| Screen | Desktop layout (`≥ 900 px`) | Mobile layout (`412 px`, `minmax(0, 1fr)`) | Zero-jargon & privacy guards |
|---|---|---|---|
| **Athlete Hub — Active** | 2-column grid of active challenge & quest cards with progress bars, medal markers (B/S/G ticks), and quest stage steppers. Clicking opens detail drawer with Finishers/Standings. | Single-column stacked cards (`min-width: 0`); compact 3-tab bar (`Active` \| `Trophies` \| `Organisers`) tested for French label widths (`Actifs` \| `Trophées` \| `Organisateurs`). | No emojis; SVG medal rims only. Shows *"Auto-checked after each ride"*. |
| **Challenge Detail & Standings** | Header with SVG patch, rules summary, medal bars, **"Leave challenge"** button, opt-in toggle (*"Appear on this board"*), and **Finishers** (grouped Gold / Silver / Bronze) or **Standings** (ordered table with trust filter: *All verified* / *Organiser confirmed*). | Vertical stack; Finishers groups collapse cleanly; Standings rows use 2-line flex (name + trust chip left; medal + metric right — never a wide horizontal table). | Footer: *"From your connected servers · updated 4 min ago"* (or *"Offline — last saved"*). Never claims global completeness. |
| **Challenge Studio (4 Steps)** | Split pane on Steps 2–3: left column form (block editor, Bronze/Silver/Gold stacked inputs, modifiers), right column sticky live patch preview + **"Test on your rides"** calibration card (e.g., *"Silver on 3 Jun — 12:18; 2 Gold, 5 Silver in last 12 months"*) + offline SVG segment map / workout profile. | Full-width single column; compact 4-step indicator; collapsible live preview & dry-run card pinned above the Continue button; vertical quest stage cards with ↑/↓ touch reorder buttons (no fragile drag-and-drop). | Segment preview renders pure local SVG (zero map tile requests, respects `onlyMyHosts`). No `kind`, `NIP`, `pubkey`, `relay`, `SHA-256`. |
| **Studio Step 4 (Publish)** | Multi-circle checkboxes (only circles where rider passes `may(..., 'challenges')`), optional public club toggle, automatic Invite QR card (printable + copy link) with offline/online badge, or **"Send to phone to publish"** on paired desktop. | Single column; QR sized to `min(260px, 100%)` with crisp integer module sizing. | Plain status: *"Sent to your phone — confirm there to publish"*. |
| **Ride Page Auto-Award Strip** | Compact banner below ride header listing newly auto-awarded medals (including *"Upgraded from Silver to Gold"*) with one-click **"Share to circle for verification"**. | Stacked single-row cards; wraps cleanly at 412 px. | If segment award lacks shared track: *"Saved as Personal — share segment stretch to circle to get verified"*. |
| **Circle Feed (Inline Verify)** | Ride cards with witnessable claims show a quiet **"Verify"** chip once local background re-grade passes (or plain reason on expand). Challenge posts show medal range, who joined, **Join**, and **Finishers**. | Same compact card footer; buttons wrap cleanly without sideways scroll. | Displays circle member names (`by`), never raw hex when name is present. |
| **Phone Requests (`<phone-requests>`)** | N/A (hidden off phone). | One consolidated card per `studio-publish` bundle (*"Publish 'Spring Classics' (4 stages) to Sunday Club"* + `<details>` breakdown) with **Confirm** / **Decline**. | Never shows event JSON or cryptographic fields. |

---

## 5. Phased Implementation Batches & Test Matrix

Matches the incremental Batch 1–3 cadence of `docs/superpowers/spec-phase-9-challenges-quests.md`.

### Batch 1 — Protocol v2, Grader Engine, Running Compliance & Clubs LWW Sync *(no UI)*
- `src/daft-protocol/challenges.ts`: v2 `kind 30009` (`ChallengeSpecV2`, canonical `content` < 8 KB, `blob` hash tag), dual QR (`daftfit://challenge?` v1/v2 inline + `daftfit://cp?` content-pinned pointer), v2 `Proof` (`gv`, `medal`, block fields), `parseAward` supporting NIP-58 club-confirmed `kind 8` + `proof_sig` + `standings` tag.
- `src/daft-backend/segment-matcher.js`: Pure ENU segment matcher (25 m directional gates, 40 m corridor ≥ 90 %, anti-shortcut max-gap check, linear crossing interpolation, multi-pass best selection).
- `src/daft-backend/challenge-grader.js`: Version-dispatched graders (`gv = 1` frozen, `gv = 2` new) for `totals`, `segment`, `best_effort`, `workout` (bound to `workoutSha256`, cycling `%FTP` + running `%CS` pace compliance, `min_w_bal_pct`), and `quest` (`all` / `any` / `ordered`, lowest-medal rollup). Expose `subSport` in `src/training/fit-records.js`.
- `src/analysis/intervals.js`, `src/analysis/ride.js`, `src/workouts/zwo.js`, `src/workouts/formats.js`: Pace-target steps (`%CS` / s/km) graded against GAP / steady speed (±5 %). Remove `withPower` gate on workout embedding in `src/daft-backend/share-posts.js`.
- `src/daft-backend/clubs.js`: Encrypted v2 LWW-Element-Set sync (`kind 30000`) with tombstones; `club_confirmed` trust tier; per-challenge/club standings opt-in state.
- `src/daft-backend/challenges.js`: Joined-challenge tracking, automatic post-ride grading + medal upgrade (`kind 5` + new `kind 8`), `dryRunChallenge()` with summary pre-filter + cached decode, unlocked stage workout auto-add, IndexedDB storage for rich specs/assets.
- **Accept:** All v1 Phase 9b tests pass untouched; all 8 segment edge-case fixtures pass; running pace compliance passes/fails at ±5 % edges; clubs unsubscribe syncs across two simulated devices; `assertNoSecrets` on every event/record; zero hardcoded curator keys.

### Batch 2 — Multi-Session Witnessing, Segment Privacy, Club Confirmations & Standings Engine *(no UI)*
- `src/daft-protocol/circles.ts`, `src/daft-backend/share-circles.js`, `src/daft-backend/witness.js`, `src/views/share-actions.js`: v2 circle challenge posts with optional encrypted assets; `claims[]` array persisted in cached circle rides; multi-session block witnessing (via referenced circle posts + optional bundle blob); opt-in clipped segment track with `PrivacyZone` guard; witness re-grading for segments & running workouts; bumped `witness` proof limit to 2400 B.
- `src/daft-backend/challenges.js`: Organizer incoming-claims query, local verification, and NIP-58-strict club confirmation publishing.
- `src/daft-backend/standings.js`: Zero-server aggregator for encrypted circle boards + opt-in public club boards (`standings: opt-in`), local trust filtering, non-XP deterministic ranking/tie-breaking, offline cache with relay-coverage metadata.
- **Accept:** Multi-session Totals block verified by 2 peers promotes to `peer_witnessed`; clipped segment track never leaks outside `[start-5s, finish+5s]` and refuses when overlapping a `PrivacyZone`; club-confirmed `kind 8` upgrades trust without breaking athlete-signed fallback; opt-out removes athlete from local standings cleanly.

### Batch 3 — Phone-as-Signer & Multi-Device Sync
- `src/daft-protocol/device-sync.ts`, `src/daft-protocol/device-relay.ts`, `src/daft-protocol/pairing-v2.ts`: Features `challenges` and `studio-sign`; read-only replica sync of `challenges`, `clubs`, and `circle-directory` (zero keys).
- `src/daft-backend/phone-writes.js`, `src/daft-backend/phone-layer.js`, `src/daft-backend/sign-requests.js`, `src/views/phone-requests.js`: Atomic `studio-publish` batch request (+ chunked `blob-put` for > 256 KB assets), `clubs-sync`, `trophy-case`, `block-claim`, `club-confirm`, `standings-opt`; single-card phone review UI; phone auto-grading on desktop-synced rides.
- **Accept:** 4-stage quest + segment asset drafted on desktop publishes in 1 phone confirmation; declining signs nothing; offline desktop queue delivers cleanly on reconnect; no secret or epoch key ever enters replica sync (`assertNoSecrets`).

### Batch 4 — Athlete Hub, Auto-Award Strip, Inline Verify & Standings UI *(en, fr, nl)*
- Evolve `src/views/challenges-panel.js` into tabbed Athlete Hub (`Active`, `Trophies`, `Organisers & Join`) with progress bars, quest stage steppers, persisted Trophy Case selection, "Confirmed by {name}" badges, organizer confirmations queue, and Finishers / Standings drawers.
- Evolve `src/views/challenge-check.js` into automatic post-ride completion/upgrade banner.
- Evolve `src/views/circle-challenges.js` & `src/views/training/circle-feed.js` with v2 cards, inline Verify on circle rides, and member display names.
- **Accept:** `en`, `fr`, `nl` render cleanly at desktop and 412 px with zero overflow, zero emojis, zero forbidden jargon terms.

### Batch 5 — Challenge Studio UI, Dry-Run Calibration & Full Verification *(en, fr, nl)*
- New `src/views/challenge-studio.js` (4-step Studio launched from both Athlete Hub and Circle Feed): all 5 block editors, GPX/TCX/FIT segment importer with offline SVG track preview, `.zwo`/`.mrc` workout importer with profile preview, nested quest composer, Bronze/Silver/Gold threshold rows, live **"Test on your rides"** dry-run panel, emblem/board configurator, multi-circle + dual QR publisher, and desktop draft-save / phone-signing handoff.
- **Accept:** Full verification suite — typecheck, build, Jest, `test:daft`, visual check (`en`/`fr`/`nl` at desktop + 412 px), `test:electron`, Android CI.

### Test Matrix

| Area | Test File | Required Cases |
|---|---|---|
| Protocol v2, dual QR, club-confirmed `kind 8` | `test/daft-challenges.spec.mjs` | v1 regression, v2 canonical spec build/parse, > 8 KB rejected, inline v2 QR + `daftfit://cp?` pointer hash pin & tamper reject, NIP-58 club-confirmed `kind 8` + `proof_sig` forgery reject, `standings: opt-in` tag |
| Segment matcher | `test/daft-segment-matcher.spec.mjs` | All 8 fixtures from notes: clean pass, wrong direction, shortcut across hairpin, GPS noise/drift, stop in middle (elapsed time), two passes (best wins), quitting halfway, start/finish near file edge; plus real `.fit` fixtures |
| Grader v2 & dry-run | `test/daft-challenge-grader.spec.mjs` | Totals (distance/time/climb/kJ/TSS/sessions/streak + date windows), best effort (W, W/kg, `%FTP`, 5 km, GAP `%CS`), workout (>16 steps, `workoutSha256` mismatch, running pace compliance ±5 % edges, W'bal floor, early stop), quest state machine (`all`/`any`/`ordered` + medal rollup), `grader_v` isolation, indoor/outdoor filter, `dryRunChallenge` accuracy & speed |
| Clubs LWW sync & trust | `test/daft-clubs.spec.mjs` | Subscribe + unsubscribe propagation across 2 devices, offline add vs. remote remove LWW merge, v1 array upgrade, 4-tier `trustOf` (`club_confirmed` / `curated` / `peer_witnessed` / `personal`), no curator constants |
| Multi-session & segment witnessing | `test/daft-witness.spec.mjs` | Block witnessing via circle posts & bundle blob, multi-claim ride post, clipped segment track privacy boundary (`[start-5s, finish+5s]`, `PrivacyZone` refusal), running workout re-grade |
| Zero-server standings | `test/daft-standings.spec.mjs` | Encrypted circle board vs. public opt-in club board, opt-out deletion handling, trust filtering, deterministic non-XP ranking & tie-breaking, partial relay / offline cache state |
| Multi-device & batch signing | `test/daft-phone-sync.spec.mjs` | `challenges`/`clubs`/`circle-directory` replica sync (no keys), atomic `studio-publish` batch confirm & decline, > 256 KB `blob-put` asset handoff, `clubs-sync` / `trophy-case` / `club-confirm` / `block-claim`, scope revocation |
| Secrets guard | Every spec above | `assertNoSecrets` on every outbound Nostr event, circle payload, replica message, and storage write |
| UI & 412 px responsive | `test/views/challenge-studio.test.js`, `test/views/challenges-panel.test.js`, visual check | Studio 4-step flow, dry-run render, Athlete Hub tabs, Finishers/Standings, inline Verify, zero emojis, zero jargon words, no horizontal scroll at 412 px in `en`/`fr`/`nl` |

---

## 6. Open Questions for DJ

Only the product decisions that genuinely need your call before Batch 1 starts (recommended defaults are noted):

1. **Segment proof & GPS privacy** *(notes Q1)*: Should a rider be able to opt in to attaching **only the clipped segment stretch** (`[start-5s, finish+5s]`, blocked if inside any Privacy Zone) so circle peers can witness segment medals without sharing their full route — or should segment awards stay `personal` whenever the full route switch (`gps`) is off? *(Recommended: opt-in clipped stretch with Privacy Zone guard.)*
2. **Circle board default tone** *(notes Q2)*: In circles, should challenges default to **Finishers** (grouped cleanly by Gold / Silver / Bronze without rank numbers) with an organizer switch for **Standings** (ordered ranking table), or default to ordered Standings? *(Recommended: Finishers default + organizer toggle for Standings.)*
3. **Absolute vs. personal medal scales** *(notes Q3)*: Include **both** absolute ("under 12:00", "500 km") and personal ("105% of your FTP", "90% compliance") in Studio v1, or keep v1 to absolute + workout compliance? *(Recommended: both, clearly tagged and never mixed on ordered boards.)*
4. **Quest branching & group totals scope** *(notes Q4 & Q5)*: Confirm keeping **conditional quest branching UI** (harder/easier next stage) and **group collective goals** (e.g. *"together 10,000 km in March"*) out of Batches 1–5 (with the schema hooks reserved for a clean Batch 6), or should either move into v1? *(Recommended: reserve schema hooks now, ship UI in Batch 6.)*
5. **Paired-desktop silent auto-awarding on phone**: When a ride recorded on a paired desktop syncs to the phone, should the phone **silently auto-sign** earned awards for already-joined challenges (matching *"signs the award without asking"*), while keeping explicit phone confirmation for publishing challenges, witnessing peers, club confirmations, and opting into public standings? *(Recommended: yes — joining the challenge is the consent.)*

### 6.1 Gaps found in review (against the notes)

6. **Conditions on the same ride:** `ChallengeSpecV2` holds exactly one `block`, so one challenge can't combine conditions that must hold on **one ride**:
   - "this segment under 12:00 with average HR under 150 bpm";
   - "this workout, outdoors, on this segment".
   
   The modifiers (sport, `env`, `window`) cover some cases. A `quest` with `mode: "all"` joins blocks, but its parts may be met on **different** rides. The brainstorm spoke of creators "combining building blocks", so decide one of:
   - **(a)** allow a list of blocks that must all pass on the same ride (`block: BlockSpec[]` or `sameRide: true` on an `all` quest);
   - **(b)** accept one block per challenge and say so in the Studio.
   
   *(Suggested: (a), as `sameRide: true` on quests, so the schema stays one block per definition.)*
7. **What "personal" means, per block:**
   - `scale` appears both on `ChallengeSpecV2` and inside `best_effort` and `workout`. Keep one place, either top level or per block.
   - Define personal for every block, or rule it out where it has no meaning:
     - `totals`: relative to what? Your own average over the past N weeks?
     - `segment`: your own best time on it?
   - Define which threshold personal medals use and when it is read: FTP, CP or threshold pace, taken at the ride's date (not today's), so the result stays fixed.
8. **Rides before joining:** with automatic awarding, decide whether rides inside the challenge's dates but from **before** the rider joined count. Options:
   - **(a)** only rides after joining;
   - **(b)** every ride in the window, so joining late can award gold at once;
   - **(c)** the creator chooses.
   
   For `rolling` windows, also define when the window starts: at joining, or a sliding window ending at each ride. *(Suggested: (a) by default, with (c) as a Studio option.)*

### 6.2 Calls this plan makes that need confirming

- **Stops on a segment count as time:** the segment time runs from start crossing to finish crossing, stops included (elapsed, not moving time), as the "stop in middle (elapsed time)" fixture implies. This is the usual segment rule; confirm it's wanted.
- **Scope beyond the notes:** the plan adds club-confirmed awards, the clubs-list sync fix (LWW), running pace targets, zero-server standings, and phone-as-signer publishing. Each is sound, but together they grow the project well past the brainstorm. Decide which belong in this project and which become their own.
- **Order of batches:** all UI lands in Batches 4–5, so nothing can be seen or tried until the end. Consider an earlier thin slice: protocol v2 plus the segment matcher plus medals, with a minimal Studio for segment and totals only, to try on real rides before building the rest.
