# Challenge Studio — Research, Architecture & Slice Plan

**Date:** 2026-12-09  
**Status:** Approved design & slice plan (2026-12-09) — ready for Slice 1 implementation  
**Inputs:** `docs/superpowers/specs/2026-12-09-challenge-studio-notes.md`, `docs/superpowers/spec-phase-9-challenges-quests.md`, `docs/daft-fit/INVARIANTS.md`, and direct audit of `main` at `fed9518`.

---

## 1. Codebase Audit (Ground Truth on `main`)

### 1.1 Module-by-Module Findings

| Module | What is solid | Tight couplings & constraints that block Challenge Studio |
|---|---|---|
| `src/daft-protocol/challenges.ts` (`490` loc) | Pure, zero-I/O protocol layer. Guards against `nostr-tools` `verifyEvent` mutation caching via fresh plain copies (L95–99). Deterministic `canonicalProof()` (L211–225). Witness signs a digest decoupled from award event `id` (L230–232). Offline binary QR invites verified by Schnorr signature. | **1. Zero QR headroom:** `INVITE_LINK_MAX = 520` (L380) minus 20-char prefix = 500 base64url chars = **375 raw bytes max**. Fixed binary header is 113 bytes (`1+32+64+4+8+1+1+2`) and worst-case v1 fields sum to 262 bytes = **375/375 bytes (0 bytes left)**.<br>**2. Total tag lock-in:** `parseChallenge()` (L149, L179–180) rejects non-empty `content`, any unknown tag, or any tag order difference.<br>**3. Fixed tier & flat quests:** `tier` is hardcoded by creator (L47); `unlocks` links only one 16-hex stage (L56); `steps` capped at 16 integer `%FTP` steps (L34, L41).<br>**4. Self-signed-only `kind 8`:** `parseAward()` (L281) requires `p[0][1] === event.pubkey`, rejecting NIP-58-strict club-signed awards *(addressed in follow-up Track B)*.<br>**5. Closed `Proof` schema:** `checkProof()` (L193–207) throws on unknown keys; lacks `grader_v`, earned `medal`, segment crossings, best-effort metric, or multi-session hashes. |
| `src/daft-backend/challenge-grader.js` (`165` loc) | Pure, deterministic `gradeRide()` and `gradeBlock()`, deduplicating block rides by `fitSha256` (L141–142). Reuses `analyseRun()`, `intervalsFromSteps()`, `plannedVsActual()`, and `decouplingOf()`. | **1. No grader rule versioning:** Updating climb or interval logic would silently change past grades.<br>**2. Running compliance disabled:** Hardcodes `compliance_pct: onFoot ? null : ...` (L113); `src/analysis/intervals.js` (L47–85) and `src/analysis/ride.js` (L95–108) only handle watts/`%FTP`, even though `src/training/thresholds.js` (L25) already stores `runningPace` and `src/analysis/run.js` (L166–238) computes GAP/steady speed.<br>**3. No totals, segments, best efforts, or workout identity check:** `gradeBlock()` (L138) requires every individual ride to pass per-session goals first, so cumulative period totals (e.g. "500 km in March") cannot be expressed. Grades against whatever `ride.workout` was attached rather than verifying the challenge's prescribed workout.<br>**4. Unused metrics & missing ride-date snapshots:** Computes `min_w_bal_pct` (L57–67) with no rule gate; `climbOf()` (L78–84) sums raw 10 s altitude rises without despiking; `readRide()` (`src/training/fit-records.js`, L359–363) does not extract `sub_sport`; `summaryFromFit()` (`src/training/history.js`, L646) freezes `summary.ftp` at ingestion but does not yet freeze `summary.runningPace` or `summary.lthr`. |
| `src/daft-backend/clubs.js` (`142` loc) | Zero built-in curators. Local subjective `trustOf()` (L36–40) promotes circle leaders automatically while excluding self (L72). Instant local downgrade on unfollow. Encrypted NIP-51 `kind 30000` sync (off by default). | **1. Add-only sync bug:** `pull()` (L118–131) loops over remote entries calling `subscribe()`; unfollowing on device A never removes the club on device B *(deferred to follow-up Track B)*.<br>**2. No `club_confirmed` tier** *(Track B)* and no per-club/challenge standings opt-in *(Track C)*. |
| `src/daft-backend/challenges.js` (`226` loc) | `assertNoSecrets` on every save and outbound publish; `takeWitness()` (L175–191) republishes and sends NIP-09 `kind 5` for old copies; `stageWorkout()` (L39–46) scales `%FTP` to current FTP. | **1. No automatic post-ride grading:** Nothing subscribes to ride ingestion/sync; `completedBy()` (`src/views/challenge-actions.js`, L59) even filters *out* `minSessions` block challenges, making them unclaimable in UI.<br>**2. Flat catalog vs. joined set:** No distinction between challenges joined by the rider (with `joinedAt`) vs. browsed from a club, no local-earned vs. published-award state, and no medal-upgrade path (Bronze → Silver → Gold).<br>**3. `localStorage` persistence:** `daftfit:challenges.v1` (L24) will bloat if GPS segments or multi-step workouts are stored there instead of IndexedDB. |
| `src/daft-backend/witness.js` (`98` loc), `src/daft-backend/share-circles.js`, `src/daft-backend/share-posts.js`, `src/views/share-actions.js` | Witness decrypts and locally re-grades the circle's `.fit` before enabling Verify. `CircleRules.challenges` (`admins` \| `all`) already governs who can post challenges (`src/daft-protocol/circles.ts`, L38–41). `CIRCLE_ROUTE_MAX_BYTES = 3 MB` (L87) already supports encrypted route blobs. | **1. Running workouts stripped in redacted `.fit`:** `redactedFit()` (`share-posts.js`, L94–96) only embeds `workout` when `withPower` is true *(fixed in Slice 4)*.<br>**2. `readCircleNote` locked to v1:** `circles.ts` (L126) rejects any challenge that fails v1 `parseChallenge()` *(fixed in Slice 1)*.<br>**3. Witnessing gaps deferred to Track B:** `witness.js` (L65) rejects `claimed.sessions !== undefined`; `share-actions.js` (L71) attaches only the first award per ride; `share-circles.js` `refreshRides()` (L739) drops `payload.claim` from cached rides. |
| `src/daft-backend/sign-requests.js`, `src/daft-backend/phone-writes.js`, `src/daft-protocol/device-sync.ts`, `src/views/phone-requests.js` | Clean key isolation: desktop never holds the rider secret key; phone re-grades rides from its own store before signing. `WRITE_MAX_CONTENT = 512 KB` (`src/daft-protocol/device-relay.ts`, L46) and `PAIRING_V2_MAX_FRAME_BYTES = 4 MB` (`src/daft-protocol/pairing-v2.ts`, L34) give ample local transport headroom. | **1. Desktop blind to phone's challenges/clubs/circles:** `SYNC_COLLECTIONS` (`device-sync.ts`, L57–66) omits `challenges`, `clubs`, and `circle-directory`.<br>**2. Strict 3-type v1 gate:** `signRequest()` (`phone-writes.js`, L351–372) only accepts v1 `challenge`, single-ride `claim`, and single-post `witness` — no batch quest publishing, trophy case, or block/quest claims.<br>**3. One confirmation per event:** Publishing a 4-stage quest + circle post would prompt 5+ taps with partial-failure risk *(fixed in Slice 3)*. |
| Batch 3 UI (`src/views/challenges-panel.js`, `src/views/circle-challenges.js`, `src/views/challenge-check.js`, `src/views/training/circle-feed.js`) | Plain-language copy in `en`, `fr`, `nl`; zero emojis; SVG geometric patches (`src/views/emblem.js`); offline Invite QR scanner + printable card; progressive disclosure (`<details>`). | **1. Disconnected build vs. post:** Circle Feed's "New challenge" (`circle-feed.js`, L261–266) only selects pre-made challenges and tells the user to go build one in `You → Challenges`.<br>**2. 3 rigid templates:** No Totals over dates, Segment, Best Effort, Workout upload, Bronze/Silver/Gold sliders, Quest nesting, or dry-run preview.<br>**3. No active progress or quest stage map.**<br>**4. Ephemeral Trophy picks & hex IDs:** `_trophyPick` (`challenges-panel.js`, L370) resets on unmount; witness/author lines show raw hex prefixes (`short(pk)`, L28, L348, L407) even when circle member names (`by`) are known. |

---

## 2. Locked Design Decisions & Trade-offs

All product and architectural calls below were confirmed by DJ on 2026-12-09.

| Area | Decision (Locked) | Rationale & Constraints |
|---|---|---|
| **1. Definition Schema & Backward Compat** | **Dual-format (`v: 2`):** Keep v1 tags untouched; add `v: 2` definitions with summary tags + canonical JSON spec in `event.content` (< 8 KB per `INVARIANTS.md` #7) + optional `blob` hash tag for assets > 4 KB. | 100% backward-compatible with v1 parsers (v1 ignores `content !== ""`). Map v1 definitions internally into the unified v2 grader model as single-medal challenges without mutating v1 wire events. |
| **2. QR Payload Budget vs. Rich Definitions** | **Hybrid QR + Circle Posts:** `daftfit://challenge?` inline binary (v1 + simple v2 ≤ 375 B) works 100% offline; `daftfit://cp?` (~80–160 B content-pinned pointer: `pubkey + id + event_id_sha256 + optional relay hint`) covers rich specs; full rich events + encrypted assets live directly in circle posts (`CIRCLE_ROUTE_MAX_BYTES = 3 MB`). | Keeps simple invites offline, renders rich pointers as crisp QR v6–9, pins the exact content hash against tampering, respects `onlyMyHosts`, and keeps private circle challenges off public relays. |
| **3. Grader Rule Versioning** | **Pinned `grader_v`:** Every v2 definition records `grader_v: 2` and every proof records `"gv": 2`; `challenge-grader.js` dispatches pure versioned graders (`v1` frozen, `v2` Studio). | App updates (e.g., despiked climb or segment tolerance updates) never retroactively alter earned grades or break peer re-grading. |
| **4. Conditions on One Ride** | **Per-ride `limits` + `sameRide: true` on `all` quests:** Keep `block: BlockSpec` singular; attach optional per-ride `limits` (`maxAvgHrBpm`, `maxAvgHrPctLthr`, `maxDriftTenths`, `minDurationS`, `minWbalPct`) to any non-quest definition, and allow `sameRide: true` on `all` quests for multi-block combos (e.g. *workout + segment*). | Simple ride guardrails (*"segment < 12:00 with avg HR ≤ 150 bpm"*) stay a single `kind 30009` event; multi-block single-ride combos verify via shared `fit_sha256_prefix`. **`maxAvgHrPctLthr` uses frozen ride-date LTHR and fails closed when LTHR is unset.** |
| **5. Earned Medals & Per-Block `scale`** | **Bronze / Silver / Gold (or single medal); `scale` per block only:** Remove top-level `scale` from `ChallengeSpecV2`. Allow `scale: "absolute" \| "personal"` **only** on `best_effort` and `workout`. Rule out `personal` for `totals` (`tss`/`rTSS` already normalizes volume) and `segment` (elapsed time only). | Avoids fragile rolling baselines and un-witnessable personal PRs. Thresholds are frozen at ride ingestion (`summary.ftp`, `summary.runningPace`, `summary.lthr`) and evaluated at `ride.day` (`currentModel`, 56-day CS). Signed awards are never retroactively re-graded. |
| **6. Segment Stops Rule** | **Elapsed wall-clock time (`t_finish - t_start`, stops included).** | Prevents mid-climb pausing to recover; matches standard road/trail segment rules and the "stop in middle" test fixture. |
| **7. Rides Before Joining & Rolling Windows** | **`countEarlierInWindow?: boolean` (default `false`):** Only rides with `ride.start >= joinedAt` count unless creator enables `countEarlierInWindow: true` (e.g., *"500 km in March"*). For `rolling` windows (`days: N`), keep `gradeBlock`'s sliding `[ride.end - N days, ride.end]` window filtered locally by `ride.start >= joinedAt` when `false`. | Avoids surprise instant awards on join and never locks a rider out after a missed first window, while keeping `gradeBlock` pure and independent of private `joinedAt`. |
| **8. Local Auto-Awarding vs. Outbound Publishing** | **Auto-award locally; confirm on phone before publishing `kind 8`:** Grading runs automatically on every new/synced ride for joined challenges, immediately updating local completion state and the local Trophy Case / Personal Milestones. Outbound `kind 8` signing and relay publishing **always** requires explicit confirmation on the phone (both on phone directly and via `<phone-requests>` from paired desktop). | Instant gratification on ride completion with zero silent outbound relay publishing; preserves the phone-as-signer security boundary. |
| **9. Quest Scope in v1** | **`all` / `any` / `ordered` + `sameRide: true` in v1; defer branching & group totals:** Reserve optional `branches?` slot on `QuestBlock` for future compatibility; defer branching UI and collective group totals (*"together 10,000 km"*) to a follow-up spec. | Keeps v1 Studio crisp on 412 px screens without future schema breakage. |
| **10. Running Pace Targets & Compliance** | **In scope (Slice 4 / Track A):** Add `targetType: "pace"` (`%` of threshold speed / CS, or absolute `s/km`) to workouts, `.zwo`/`.mrc` parsers, `intervalsFromSteps`/`plannedVsActual`, and `challenge-grader.js` (±5 % tolerance against GAP / steady speed). Remove `withPower` gate in `redactedFit()`. | Preserves full cycling & running parity across `workout` and `best_effort`; surfaces `paceComparable()` for trail/treadmill runs. |
| **11. Phone-as-Signer & Multi-Device Sync** | **In scope (Slice 3 / Track D):** Read-only replica sync phone → desktop for `challenges`, `clubs`, and `circle-directory` (zero keys) + atomic `studio-publish` batch sign-request (one tap on phone; chunked `blob-put` for > 256 KB assets) + `trophy-case`, `block-claim`, `quest-claim`. | Desktop Studio drafts & dry-runs smoothly against synced rides and publishes multi-stage quests without confirmation fatigue. |
| **12. Delivery Order & Deferred Follow-Up Tracks** | **Thin-slice first (Slices 1–4); split out Tracks B & C:** Ship Segment + Totals + dry-run + minimal Studio in Slice 1 so real rides can be tested immediately. Split **Track B** (multi-session witnessing, opt-in clipped segment proof, clubs LWW sync, club-confirmed `kind 8`) and **Track C** (opt-in Finishers / Standings boards) into separate follow-up specs/PRs. | Fast feedback on real rides; keeps scope focused and cleanly decoupled. Both clipped segment proof (Track B) and Finishers/Standings (Track C) are **locked as opt-in only (off by default)** when built. |

---

## 3. Protocol & Schema Delta (Slices 1–4)

All changes are **strictly additive and backward-compatible** with Phase 9b v1 events on `main`. Every outbound event, replica sync message, and local record passes `assertNoSecrets()` (`src/daft-protocol/device-sync.ts`, L130).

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
    ["blob", "<64hex-sha256>", "segment"]
  ],
  "content": "<canonical JSON ChallengeSpecV2>"
}
```

- **Summary tags:** `d`, `v`, `grader_v`, `name` (≤ 32 chars / 64 B), optional `description` (≤ 240 B in v2), `block` (`totals` | `segment` | `best_effort` | `workout` | `quest`), `sport` (`cycling` | `running` | `multisport`), optional `env` (`any` | `indoor` | `outdoor`), optional `emblem`, optional `blob` (`["blob", "<sha256>", "segment" | "workout"]` when asset exceeds 4 KB inline budget — hash-only, never URLs per `INVARIANTS.md` #2).
- **`ChallengeSpecV2` JSON in `content`** (canonical key order, validated strictly on build and parse):

```ts
interface MedalThresholds {
  /** Single-medal challenges set only one entry (e.g. { bronze } or { signature }). */
  bronze?: number;
  silver?: number;
  gold?: number;
  signature?: number;
}

type DateWindow =
  | { kind: "dates"; from: string; to: string; countEarlierInWindow?: boolean }   // YYYY-MM-DD (local ride day); default false
  | { kind: "rolling"; days: number; countEarlierInWindow?: boolean };            // 1..365; default false

/** Optional per-ride guardrails on any non-quest challenge (evaluated on each qualifying ride). */
interface RideLimits {
  minDurationS?: number;            // active seconds
  maxAvgHrBpm?: number;             // absolute bpm cap
  maxAvgHrPctLthr?: number;         // % of ride-date frozen LTHR; fails closed if LTHR is unset
  maxDriftTenths?: number;          // tenths of a percent (45 = 4.5 %)
  minWbalPct?: number;              // 0..100 (cycling only)
}

type BlockSpec =
  | {
      kind: "totals";               // always absolute (tss/rTSS already normalizes volume to athlete threshold)
      metric: "distance_m" | "duration_s" | "climb_m" | "work_kj" | "tss" | "sessions" | "streak_days";
      medals: MedalThresholds;
      minSessionS?: number;         // optional per-session floor (e.g. 1800s for streak/sessions)
    }
  | {
      kind: "segment";              // always absolute elapsed wall-clock time (stops included)
      /** Compact delta-encoded polyline (1e-5 deg ≈ 1.1 m) when ≤ 4 KB; else omitted & fetched via `blob` tag. */
      polyline?: string;
      lengthM: number;
      startBearingDeg: number;      // 0..359
      finishBearingDeg: number;     // 0..359
      gateM: number;                // default 25 (15..50)
      corridorM: number;            // default 40 (20..80)
      minCoveragePct: number;       // default 90 (80..100)
      medals: MedalThresholds;      // elapsed_s (lower is better)
    }
  | {
      kind: "best_effort";
      scale: "absolute" | "personal";
      metric: "power_w" | "power_wkg" | "power_pct_ftp" | "run_distance_s" | "run_gap_pct_cs";
      targetWindow: number;         // seconds (power/gap) or metres (run_distance_s)
      medals: MedalThresholds;
    }
  | {
      kind: "workout";
      scale: "absolute" | "personal";
      targetType: "power" | "pace"; // power in Slice 2; pace added in Slice 4
      /** Compact step list (supports >16 steps & ramps); large workouts spill to `blob` tag. */
      steps?: Array<{ d: number; from: number; to?: number; unit?: "pct" | "w" | "spk" }>;
      workoutSha256: string;        // 64 hex of canonical steps JSON (binds ride grading to this workout)
      medals: MedalThresholds;      // min compliance_pct per medal (e.g. 80/90/95)
      minCompletedPct?: number;     // default 85
    }
  | {
      kind: "quest";
      mode: "all" | "any" | "ordered";
      /** Only valid with mode === "all": every part award must share the same fit_sha256_prefix. */
      sameRide?: boolean;
      minParts?: number;            // required when mode === "any"
      parts: string[];              // 2..12 child 30009 coordinates
      medalRule: "lowest" | "fixed";
      fixedTier?: Tier;
      /** Reserved for follow-up branching spec (not evaluated in v2.0). */
      branches?: Array<{ after: string; when: Tier[]; unlocks: string }>;
    };

interface ChallengeSpecV2 {
  v: 2;
  gv: 2;                            // grader rule version
  env?: "any" | "indoor" | "outdoor";
  window?: DateWindow;
  limits?: RideLimits;              // allowed on non-quest blocks only
  block: BlockSpec;
}
```

### 3.2 Dual Invite QR Format

```text
1. Simple offline invite (existing v1 + simple v2 ≤ 375 B raw):
   daftfit://challenge?<base64url(version_byte | compact_binary)>
   - version = 0x01: frozen Phase 9b format (unchanged)
   - version = 0x02: simple v2 Totals / Best Effort / single-goal with B/S/G medals + window + env + limits (fits ~160–260 B)

2. Rich content-pinned pointer invite (segments, >16-step workouts, quests):
   daftfit://cp?<base64url(pointer_binary)>
   Layout: version(1=0x01) | pubkey(32) | id(8) | event_id_sha256(32) | flags(1)
           | [relay_hint_len(1) + utf8] | [title_preview(rest, ≤32 chars)]
   Total: 74–160 raw bytes → 100–215 base64url chars → crisp QR v6–v9
```

On scan of `daftfit://cp?...`: check local cache / circle posts first (instant offline if already present); else query rider's relays for `authors: [pubkey], '#d': ['daft.fit:challenge:' + id]` (only querying a relay hint if `onlyMyHosts === false` or user confirms), then verify `event.id === event_id_sha256` and Schnorr signature before accepting.

### 3.3 Local Completions, Awards (`kind 8`) & Proofs v2

- **Two explicit award states:**
  1. **Local earned completion (automatic, never published without consent):** Computed automatically on every new/synced ride for joined challenges. Stored locally in IndexedDB (`earned-awards` store: `{ coordinate, medal, proof, rideIds, earnedAt, publishedEventId: string | null }`). Immediately visible on the Ride Page strip, Active progress, and local Trophy Case / Personal Milestones.
  2. **Published Nostr award (`kind 8`, explicit phone confirmation):** Created only when the rider taps **Sign & publish** on the phone (or confirms a desktop `claim` / `block-claim` / `quest-claim` request in `<phone-requests>`). Upgrading a previously published medal (e.g. Bronze → Gold) publishes the new `kind 8` and sends NIP-09 `kind 5` for the superseded event upon confirmation.
- **Proof v2 (`canonicalProof`):** Accepts `v: 1` (frozen) or `v: 2`. New optional fields in fixed canonical order:
  - `gv`: grader version (`2`)
  - `medal`: `"bronze" | "silver" | "gold" | "signature"`
  - `segment_time_s`: number (tenths of a second, elapsed wall-clock including stops), `start_offset_s`, `finish_offset_s`, `coverage_pct` (**never lat/lon**)
  - `best_value`: number (best effort value, block-unit-normalized)
  - `total_value`: number (cumulative totals value)
  - `completed_pct`: integer `0..100` (workout completion share)
  - `avg_hr_bpm`: integer (present only when `limits.maxAvgHrBpm` or `limits.maxAvgHrPctLthr` is set)
  - `session_hashes`: `string[]` (up to 60 12-hex prefixes for multi-session blocks)

### 3.4 Circle Challenge Posts & Ride Threshold Freezing

- **`CircleNote` (`kind 30078`, `src/daft-protocol/circles.ts`, L77):** `type: "challenge"` accepts both v1 and v2 signed `kind 30009` events, plus optional `asset?: CirclePostFile` (encrypted segment GPX/polyline or `.zwo` workout blob up to `CIRCLE_ROUTE_MAX_BYTES = 3 MB`, hash-matched to the `kind 30009` `blob` tag).
- **Frozen ride-date thresholds (`src/training/history.js` & `src/training/fit-records.js`):**
  - `readRide()` extracts `subSport` from `session.sub_sport` (used by `isWhere()` for `env: "indoor" | "outdoor"`).
  - `summaryFromFit()` snapshots `lthr` (sport-matched from `thresholds.effective()`) and `runningPace` (for runs) alongside existing `summary.ftp`, preserving existing values on backfill so historical rides never drift when settings change later.
  - Grading resolves thresholds as of `ride.day`:
    - Cycling FTP: `fit.session.threshold_power` → `summary.ftp` → current `db.ftp`
    - Cycling CP / W': `currentModel({ summaries, today: ride.day, ftp: rideFtp, ... })`
    - LTHR: `summary.lthr` (for `maxAvgHrPctLthr`, **fail closed** if null/unset)
    - Running threshold speed: `summary.runningPace` → 56-day CS ending at `ride.day` (`run-progress.js`) → current `thresholds.effective().runningPace`

### 3.5 Phone-as-Signer & Multi-Device Sync Delta (Slice 3)

- **New phone features (`PHONE_FEATURES` in `src/daft-protocol/pairing-v2.ts`):**
  - `challenges`: read-only replica sync phone → desktop of `challenges` (definitions, joined IDs + `joinedAt`, published awards), `clubs` (followed list), and `circle-directory` (`{ id, name, canPostChallenges }` — **never epoch keys**).
  - `studio-sign`: v2 `sign-requests` types under existing `share` scope:
    - `studio-publish`: `{ bundleId, definitions: ChallengeSpecV2[], postToCircles?: string[], noteText?: string, assets?: Array<{ sha256, kind, blobId? | inlineBase64? }> }` (assets > 256 KB staged via existing chunked `blob-put`)
    - `trophy-case`: `{ awardIds: string[] }`
    - `block-claim`: `{ coordinate, rideIds: string[] }` (phone re-grades constituent rides from its own store and confirms before signing `kind 8`)
    - `quest-claim`: `{ coordinate, partAwardIds: string[] }`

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

### 3.6 Reserved Hooks for Follow-Up Specs (Out of Scope for Slices 1–4)

- **Track B (Phase 9b Protocol & Witnessing Hardening):** `CirclePostPayload.claims[]` (multi-claim rides), `claim.posts[]` / redacted proof bundle for multi-session witnessing, opt-in clipped segment track (`[start-5s, finish+5s]`, off by default, PrivacyZone-guarded), encrypted LWW-Element-Set `kind 30000` clubs sync with tombstones (`clubs-sync`), NIP-58-strict club-confirmed `kind 8` (`proof_sig`, `club_confirmed` trust tier, organizer confirmations queue), and inline Verify on circle ride cards.
- **Track C (Zero-Server Opt-In Finishers & Standings):** Optional `["board", "finishers" | "standings"]` tag on `kind 30009`, opt-in `["standings", "opt-in"]` tag on `kind 8` (off by default), encrypted circle standings (`kind 1305` / `kind 30078`), local `trust_source` filtering, deterministic non-XP ranking, and offline freshness footer.
- **Track E (Advanced Quests & Group Goals):** Conditional `branches` UI on `QuestBlock` (schema slot reserved in Slice 2) and collective circle `group_totals` challenges.

---

## 4. UX Flow & Screen Map (Desktop + 412 px Mobile)

### 4.1 Information Architecture & Navigation

```mermaid
flowchart TD
    YOU["You tab (#you)"] --> HUB["Challenges & Trophies (#you/challenges)"]
    CF["Circle Feed"] -->|"New challenge"| STUDIO["Challenge Studio (#you/challenges/studio)"]
    CF -->|"Tap challenge card"| DETAIL["Challenge Detail & Progress"]

    HUB --> T1["Tab: Active (Joined challenges & Quests)"]
    HUB --> T2["Tab: Trophies (Organiser / Circle / Personal)"]
    HUB --> T3["Tab: Organisers & Join (Scan QR / Follow)"]
    HUB -->|"New challenge"| STUDIO

    T1 --> DETAIL
    T1 -->|"Quest stage workout"| RIDE["Ride page (loaded workout)"]
    T2 --> VDRAW["Verification Details drawer"]

    STUDIO --> S1["Step 1: Pick block or template"]
    S1 --> S2["Step 2: Rules, limits, medals & stages"]
    S2 --> S3["Step 3: Test on your rides + Patch"]
    S3 --> S4["Step 4: Publish to circles & Invite QR"]

    RP["Ride Page"] --> AUTO["Auto-awarded strip (Local medal + Publish / Share)"]
    AUTO -->|"Publish award (desktop)"| PREQ["Phone <phone-requests> confirmation"]
```

### 4.2 Screen Layouts (Desktop vs. 412 px Mobile)

| Screen | Desktop layout (`≥ 900 px`) | Mobile layout (`412 px`, `minmax(0, 1fr)`) | Zero-jargon & privacy guards |
|---|---|---|---|
| **Athlete Hub — Active** *(Slice 1 minimal → Slice 2 full)* | 2-column grid of joined challenges & quests with progress bars, Bronze/Silver/Gold ticks, and quest stage steppers. Shows local earned medal + **"Publish award"** button when not yet published. | Single-column stacked cards (`min-width: 0`); compact 3-tab bar (`Active` \| `Trophies` \| `Organisers`) sized for French labels (`Actifs` \| `Trophées` \| `Organisateurs`). | No emojis; SVG medal rims only. Plain copy: *"Checked automatically on this device; nothing is published until you confirm."* |
| **Challenge Studio (4 Steps)** *(Slice 1: Segment + Totals → Slice 2: all 5 blocks)* | Split pane on Steps 2–3: left column form (block editor, optional per-ride limits, stacked Bronze/Silver/Gold inputs, modifiers, *"Count earlier rides in dates"* toggle); right column sticky live patch preview + **"Test on your rides"** calibration card + offline SVG segment map / workout profile. | Full-width single column; compact 4-step indicator; collapsible live preview & dry-run card above Continue; vertical quest stage cards with ↑/↓ touch reorder buttons. | Segment preview renders pure local SVG (zero map tile requests, respects `onlyMyHosts`). Zero jargon (`kind`, `NIP`, `pubkey`, `relay`, `SHA-256`, `LTHR` → plain terms). |
| **Studio Step 4 (Publish)** | Multi-circle checkboxes (filtered by `shareCircles.may(id, me, 'challenges')`), optional public organiser challenge, automatic Invite QR (printable + copy link) with offline/online note, or **"Send to phone to publish"** on paired desktop. | Single column; QR sized `min(260px, 100%)` with crisp integer module sizing. | Plain status: *"Sent to your phone — confirm there to publish"*. |
| **Ride Page Auto-Award Strip** *(Slice 1 → Slice 2)* | Compact banner below ride header listing locally earned medals (including *"Upgraded from Silver to Gold"*) with explicit **"Publish award"** button (phone: confirm & sign; desktop: send to phone) and **"Share to circle"** shortcut. | Stacked single-row cards; wraps cleanly at 412 px. | Clear distinction between *"Earned on this device"* (local) and *"Published"* (signed `kind 8`). |
| **Trophy Case & Verification Details** *(Slice 2)* | Grouped by Organiser Awards (persisted 4-pick selection), Circle Verified, and Personal Milestones (including local unpublished completions). Uses circle member display names (`by`) instead of raw hex IDs. | Single-column cards; expandable `<details>` Verification Details drawer. | Never exposes GPS, device serials, or keys. |
| **Phone Requests (`<phone-requests>`)** *(Slice 3)* | N/A (hidden off phone). | One consolidated card per `studio-publish` bundle (*"Publish 'Spring Classics' (4 stages) to Sunday Club"* + `<details>` breakdown) and explicit confirmation cards for `claim` / `block-claim` / `quest-claim` before signing outbound `kind 8`. | Plain consumer copy only; zero event JSON or crypto terms. |

---

## 5. Phased Implementation Slices & Test Matrix

Ordered as vertical slices so **real rides can be tested immediately after Slice 1**, followed by full Studio blocks, Phone-as-Signer, and Running Pace Compliance.

### 5.1 Active Project Slices (Slices 1–4)

#### Slice 1 — Vertical Thin Slice: Protocol v2, Segment + Totals, Dry-Run & Minimal Studio *(testable on real rides)*
- **Protocol (`src/daft-protocol/challenges.ts`, `src/daft-protocol/circles.ts`):**
  - `ChallengeSpecV2` (`v: 2`, `grader_v: 2`, `env`, `window` with `countEarlierInWindow`, per-ride `limits`, `totals` and `segment` blocks), canonical JSON `content` (< 8 KB) + `blob` hash tag.
  - Dual QR: `daftfit://challenge?` (v1 frozen + simple v2 ≤ 375 B) and `daftfit://cp?` (content-pinned pointer, hash-verified on fetch, respecting `onlyMyHosts`).
  - v2 `Proof` (`gv`, `medal`, `segment_time_s`, `start_offset_s`, `finish_offset_s`, `coverage_pct`, `total_value`, `avg_hr_bpm`, `session_hashes`).
  - `circles.ts`: `readCircleNote` accepts v2 `kind 30009` challenge posts + optional encrypted `asset` (`CIRCLE_ROUTE_MAX_BYTES = 3 MB`).
- **Grader, Segment Matcher & Ride Ingestion (`src/daft-backend/segment-matcher.js`, `src/daft-backend/challenge-grader.js`, `src/training/fit-records.js`, `src/training/history.js`):**
  - Pure ENU segment matcher: 25 m directional start/finish gates, 40 m ordered corridor (≥ 90 % coverage + anti-shortcut max-gap check), linear crossing interpolation, **elapsed time with stops included**, multi-pass best selection.
  - Version-dispatched `challenge-grader.js` (`gv = 1` frozen, `gv = 2` new): `totals` (distance, duration, despiked climb, kJ, TSS/rTSS, sessions, streak; date windows & sliding rolling windows with local `ride.start >= joinedAt`), `segment`, and per-ride `limits` (`maxAvgHrBpm`, `maxAvgHrPctLthr` failing closed when LTHR is unset, `maxDriftTenths`, `minDurationS`, `minWbalPct`).
  - Extract `subSport` in `readRide()`; freeze `summary.lthr` and `summary.runningPace` at ride ingestion in `summaryFromFit()`.
- **Store, Local Auto-Awarding & Dry-Run (`src/daft-backend/challenges.js`):**
  - IndexedDB store for rich v2 specs, segment/workout assets, joined set (`joinedAt`), and local earned completions (`publishedEventId: null` until explicitly confirmed & signed on the phone).
  - Automatic local post-ride grading hook on ride save/sync + explicit `publishAward()` action (with NIP-09 `kind 5` on medal upgrades).
  - `dryRunChallenge()` with summary pre-filter + cached `.fit` decode.
- **Minimal UI (`src/views/challenge-studio.js`, `src/views/challenges-panel.js`, `src/views/circle-challenges.js`, `src/views/challenge-check.js`):**
  - Minimal Studio supporting **Segment** (`.gpx`/`.tcx`/`.fit` upload + offline SVG track preview + start/finish arrow) and **Totals**, optional per-ride limits, Bronze/Silver/Gold rows, **"Test on your rides"** dry-run panel, Post to circle(s) + Invite QR.
  - Active progress cards in Athlete Hub + Ride Page local auto-award strip with explicit **Publish award** button. `en`/`fr`/`nl`, 412 px clean.
- **Accept:** Upload a real local climb `.gpx`, dry-run against historical rides, post to a circle, join, and verify automatic local medal grading on a real ride `.fit`; all 8 segment fixtures pass; all Phase 9b v1 tests pass untouched; `assertNoSecrets` everywhere.

#### Slice 2 — Full Core Studio: `best_effort`, `workout`, Nested `quest` & Athlete Hub Polish
- **Grader & Protocol (`challenges.ts`, `challenge-grader.js`, `challenges.js`):**
  - `best_effort` block (`scale: "absolute" | "personal"`: cycling W, W/kg, `%FTP`; running fastest distance, GAP `%CS` using frozen ride-date thresholds / 56-day CS).
  - `workout` block (>16 steps `.zwo`/`.mrc`/JSON, bound via `workoutSha256`, cycling `%FTP` and absolute watts, completion share, drift, `minWbalPct`).
  - Nested `quest` block (`all` / `any` / `ordered` + `sameRide: true` via matching `fit_sha256_prefix`, lowest-medal rollup, auto-install unlocked stage workouts into library, reserved `branches?` schema slot).
- **UI (`challenge-studio.js`, `challenges-panel.js`, `circle-feed.js`):**
  - Full 4-step Studio with all 5 block editors, workout profile preview, vertical touch-friendly quest stage composer, and direct launch from **Circle Feed → New challenge**.
  - Tabbed Athlete Hub (`Active`, `Trophies`, `Organisers & Join`), persisted 4-award Trophy Case selection, member display names (`by`) replacing raw hex IDs in Verification Details.
- **Accept:** Multi-stage quest + `sameRide` combo + >16-step `.zwo` workout grade accurately in unit tests and dry-run; full `en`/`fr`/`nl` zero-jargon & 412 px layout verification.

#### Slice 3 — Track D: Phone-as-Signer & Multi-Device Studio Sync
- **Protocol (`device-sync.ts`, `device-relay.ts`, `pairing-v2.ts`):**
  - Phone features `challenges` and `studio-sign`; read-only replica sync phone → desktop of `challenges`, `clubs`, and `circle-directory` (zero keys, `assertNoSecrets`).
- **Backend & Phone UI (`phone-writes.js`, `phone-layer.js`, `sign-requests.js`, `phone-requests.js`, `challenge-actions.js`):**
  - Atomic `studio-publish` batch sign-request (with chunked `blob-put` for > 256 KB assets), plus `trophy-case`, `block-claim`, and `quest-claim`.
  - Single consolidated confirmation card on phone in `<phone-requests>` (*"Publish 'Spring Classics' (4 stages) to Sunday Club"*).
  - Desktop local auto-grading shows earned medal immediately and queues an explicit confirmation request on the phone before any outbound `kind 8` is signed or published.
- **Accept:** 4-stage quest + segment asset drafted on desktop publishes in 1 phone confirmation; declining signs nothing; offline queue delivers on reconnect; zero secret or epoch keys ever cross sync (`assertNoSecrets`).

#### Slice 4 — Track A: Running Pace Targets, Compliance & Full Verification
- **Workouts & Analysis (`src/workouts/zwo.js`, `src/workouts/formats.js`, `src/analysis/intervals.js`, `src/analysis/ride.js`, `src/daft-backend/challenge-grader.js`):**
  - Pace-target workout steps (`targetType: "pace"`, `%thresholdSpeed`/`%CS` or absolute `s/km`) graded against GAP (outdoor) or steady speed (flat/treadmill) within ±5 % tolerance.
  - Surface `paceComparable()` guidance for trail/treadmill runs in Studio & Verification Details.
  - Remove `withPower` gate on workout embedding in `redactedFit()` (`src/daft-backend/share-posts.js`, L94–96) so running workouts travel with circle posts.
- **Full Verification:** Typecheck, production build, Jest, `test:daft`, visual check (`en`/`fr`/`nl` at desktop + 412 px), `test:electron`, Android CI.

### 5.2 Separate Follow-Up Specs (Explicitly Split Out)

| Follow-up Track | Scope | Locked Constraints Carried Forward |
|---|---|---|
| **Track B — Phase 9b Protocol & Witnessing Hardening** | Multi-session block witnessing (`claim.posts[]` + optional redacted bundle), clipped segment track proof, multi-claim `claims[]` + cached circle claims, inline Verify on circle rides, clubs list LWW-Element-Set sync (`kind 30000` tombstones + `clubs-sync`), NIP-58-strict club-confirmed `kind 8` (`proof_sig`, organizer queue). | Clipped segment track is **opt-in only (off by default)**, strictly bounded to `[start-5s, finish+5s]`, and blocked whenever intersecting any `PrivacyZone`. |
| **Track C — Zero-Server Finishers & Standings Boards** | Encrypted circle Finishers / Standings boards, opt-in public club standings (`["standings", "opt-in"]` on `kind 8`), local `trust_source` filtering, deterministic non-XP ranking/tie-breaking, offline cache with relay-coverage footer. | Both circle and club boards are **opt-in only (off by default)**; zero XP scores; zero central servers. |
| **Track E — Quest Branching & Group Totals** | Conditional harder/easier quest branching UI (`branches?` slot reserved in Slice 2) and collective circle `group_totals` goals. | Pure local evaluation over circle-shared totals. |

### 5.3 Test Matrix (Slices 1–4)

| Area | Slice | Test File | Required Cases |
|---|---|---|---|
| Protocol v2 & dual QR | 1, 2 | `test/daft-challenges.spec.mjs` | v1 regression, v2 canonical spec build/parse, > 8 KB rejected, per-block `scale` validation (`personal` rejected on `totals`/`segment`), `limits` & `sameRide` validation, inline v2 QR + `daftfit://cp?` pointer hash pin & tamper reject, `CircleNote` v2 challenge + asset |
| Segment matcher | 1 | `test/daft-segment-matcher.spec.mjs` | All 8 fixtures from notes: clean pass, wrong direction, shortcut across hairpin, GPS noise/drift, stop in middle (**elapsed time**), two passes (best wins), quitting halfway, start/finish near file edge; plus real `.fit` fixtures |
| Grader v2, thresholds & dry-run | 1, 2, 4 | `test/daft-challenge-grader.spec.mjs` | Totals (distance/time/despiked climb/kJ/TSS/sessions/streak, date windows, `countEarlierInWindow` true/false, sliding rolling window filtered by `joinedAt`), `limits` (`maxAvgHrPctLthr` fails closed when LTHR unset), best effort (W, W/kg, `%FTP`, 5 km, GAP `%CS`), workout (>16 steps, `workoutSha256` mismatch, cycling `%FTP`, running pace ±5 % edges in Slice 4), quest (`all`/`any`/`ordered`/`sameRide` + medal rollup), `grader_v` isolation, frozen ride-date thresholds never drift, `dryRunChallenge` accuracy |
| Local auto-awarding & explicit publish | 1, 2 | `test/daft-challenges.spec.mjs` | Ride save/sync triggers local completion without publishing `kind 8`; explicit confirm signs & publishes `kind 8`; medal upgrade publishes new `kind 8` + NIP-09 `kind 5` on confirm |
| Multi-device & batch signing | 3 | `test/daft-phone-sync.spec.mjs` | `challenges`/`clubs`/`circle-directory` replica sync (no keys), atomic `studio-publish` batch confirm & decline, > 256 KB `blob-put` asset handoff, `trophy-case` / `block-claim` / `quest-claim` explicit phone confirmation, scope revocation |
| Running workout redaction | 4 | `test/daft-share-posts.spec.mjs` | `redactedFit()` preserves pace-target running workouts without power stream |
| Secrets guard | 1–4 | Every spec above | `assertNoSecrets` on every outbound Nostr event, circle payload, replica message, and storage write |
| UI & 412 px responsive | 1, 2, 4 | `test/views/challenge-studio.test.js`, `test/views/challenges-panel.test.js`, visual check | Minimal Studio (Slice 1) → full 4-step Studio (Slice 2), dry-run render, Athlete Hub tabs, Ride Page auto-award strip, zero emojis, zero jargon words, no horizontal scroll at 412 px in `en`/`fr`/`nl` |

---

## 6. Built (2026-12-09)

Slices 1–4 shipped on `feat/challenge-studio`, one commit per slice plus verification fixes:

| Commit | What |
|---|---|
| `5fe0fd2` | Slice 1: segment and totals grading, dry run, minimal Studio, dual QR, local auto-award |
| `8f4948a` | Slice 2: best effort, workout, quest; full Studio; Athlete Hub tabs; Circle Feed → New challenge |
| `cf3ccc4` | Slice 3: phone signs for the computer's Studio; read-only challenge sync |
| `5d00b7c` | Slice 4: running pace targets; `withPower` gate removed |
| `f0672e2` | Pace workouts count on a treadmill (aligns Slice 4 with §5.1) |

### What shipped

- **Grader (gv 2)** `src/daft-backend/challenge-grader.js`:
  - `gradeRideV2`: segment, best effort, workout.
  - `gradeTotalsV2`.
  - `gradeQuestV2`: all / any / ordered, `sameRide`, lowest or fixed medal.
  - Best effort covers W, W/kg, % FTP at the ride's FTP, fastest distance on foot, and flat-adjusted pace against threshold pace.
  - Workouts are scored against the challenge's own steps, of any length and bound by `workoutSha256`, with a completed share.
  - Pace workouts use flat-adjusted pace within ±5 % on the harder steps.
- **Backend** `src/daft-backend/challenges.js`:
  - Joining a quest joins its stages.
  - Stages are graded before the quest, and the quest rolls up from their medals.
  - The next workout stage goes into the workout library (`installQuestStages`).
  - `gradeChallenge` holds the per-challenge grading, shared by auto-grading and the phone.
  - `claimRegraded` is the phone grading again from its own rides before it signs.
- **Studio** `src/views/challenge-studio.js`:
  - Editors for all five kinds.
  - Workout file import (`.zwo`, `.mrc`, `.erg`, `.txt`) with a profile preview; with running chosen, the file becomes pace targets.
  - Quest stages with up and down buttons, and a medal rule.
  - A dry run for each kind, including a quest's current stage medals.
- **Athlete Hub** `src/views/challenges-panel.js`:
  - Tabs: Active, Trophies, Organisers & join.
  - Quest stage map.
  - Trophy pick kept across visits.
  - Witnesses shown by the name they post under in circles.
- **Circle Feed:** New challenge opens the Studio in place, with that circle chosen.
- **Phone as signer:**
  - Features `challenges` and `studio-sign`.
  - Read-only sync of `challenges`, `clubs` and `circle-directory`.
  - Requests `studio-publish`, `trophy-case`, `block-claim` and `quest-claim`, with one card on the phone per bundle.
  - The computer routes publishing, claims and the Trophy Case to the phone, and takes in the phone's records.
- **Sharing:** a shared run keeps its workout and FTP.
- **i18n:** every new string in en, fr and nl, with no emojis and no jargon. Tests check en/fr/nl for the Studio, the Hub and the phone card.

### Verification

- **Gate 1 (after Slice 1)** passed:
  - Typecheck 0, build 0.
  - Jest: 1384 passed, 2 skipped.
  - `test:daft`: 312 passed, 0 failed.
  - Electron and Android unit tests.
  - The visual check overlapped with Slice 2 edits. The Slice 2 tab issues it flagged (tap target, string keys mid-edit) were rechecked at Gate 2.
- **Gate 2 (after Slice 4)** passed:
  - Typecheck 0, build 0.
  - Jest: 1392 passed, 2 skipped.
  - `test:daft`: 334 passed, 0 failed.
  - Electron (12/12) and Android unit tests.
  - Visual check of you-challenges, training, workouts and settings in en, fr and nl, at every size (including 412 px) and in every theme: no problems.
- **Flaky test:** `daft-phone-grants` "a connection that never signs in makes way" depends on timing. It fails when run on its own, with or without these changes, and passes as part of its file.

### Deviations (safest default taken)

- **Storage:** challenge records stay in the rider's key-vault storage, like circles and posts (definitions capped at 8 KB × 500). Only assets (segment lines, long workout steps) are in IndexedDB (`daftfit-challenge-assets`). That store is not scoped per rider. Its contents are public, content-addressed and hash-checked on read.
- **Large files to the phone:** Studio bundles carry their files inline, up to 256 KB in total, and anything larger is refused with a message. There is no chunked `blob-put` path. Segment lines are simplified and workout steps are capped at 200, so real files stay far below that limit.
- **Read-only sync is one way and additive:**
  - Leaving a challenge on the phone doesn't leave it on the computer.
  - Phone tombstones aren't applied to kept definitions.
  - A medal the phone published stops waiting on the computer when the proofs match.
- **Quests in the Studio** are built from challenges already kept on the device. A bundle can carry up to 13 definitions, but the Studio sends one.
- **Quests have no window, place or limits of their own.** Their stages carry those.
- **Pace:**
  - Pace workouts are laid over the run from its first moving second rather than matched to a watch workout file.
  - Only the harder steps count: those above the easiest target, or all steps when every target is the same.
  - Running bests leave out treadmill and trail runs (`paceComparable`).
  - The Studio shows this. Verification Details don't yet.
  - `intervals.js` and `ride.js` are unchanged: pace scoring lives in the grader.
- **Quest stage auto-install** covers power workouts only, because the library format is power-based. Pace stages aren't installed.
- **Member names** come from the name each member posts under in shared circles, since circles hold no names of their own. Otherwise the organiser's name is used, then a short code.
- **Formatting:** the progress commit had re-indented `circle-challenges.js`. Its 4-space style was restored, with behaviour unchanged.
- **Correction:** during Slice 1 a failing circle-feed test ("climb undefined m") was reported as a real bug. It was a stale test mock (the card now passes the whole challenge). Only the mock was fixed.

### Edge cases covered by tests

- **Segments:** wrong direction, hairpin shortcut, GPS noise, a stop counted in elapsed time, best of two passes, quitting halfway, start or finish at the file edge.
- **Workouts:**
  - More than 16 steps.
  - A different workout ridden.
  - Stopping halfway falls short of the completed share.
  - Reps 10 % under target.
- **Best effort:**
  - % FTP uses the ride-date FTP.
  - W/kg without a weight fails closed.
- **Running pace:**
  - Threshold pace missing fails closed.
  - A treadmill best is refused.
  - A ride is not a run.
- **Quests:** out of order, not on the same ride, missing a stage, best N of "any".
- **Phone:**
  - Declining signs nothing.
  - A changed file is refused.
  - An older phone app gets nothing new and a clear "update the app" message.
  - The phone's copy is adopted once.
  - Circle keys never cross the sync.
  - A block claim is graded again from the phone's own rides.

### Real-ride check (2026-12-09)

Segment grading was checked against 11 of the rider's own outdoor Garmin activities (7 rides, 4 runs on repeated routes), read from the phone and kept out of the repo:

- 1.5 km and 2 km segments were cut from each activity and matched against all the others (44 segments).
- The five rides on the same 28 km route all found every segment cut from each other. A ride's time agreed within 2–5 s whichever ride the segment came from.
- Different routes matched only where they share the road.
- No segment matched when ridden the opposite way.
- The runs never matched each other. Both near misses, checked by hand, were right:
  - one leaves the route for about 200 m (up to 120 m off), so it is off course;
  - the other passes the start line the other way and joins partway, so it never starts the segment.

### Follow-ups

- Pace guidance in Verification Details.
- Chunked asset transfer for bundles over 256 KB, if ever needed.
- Two-way sync of joined and left challenges between phone and computer.
- Tracks B, C and E as split out in §5.2.

---

## 7. Next: a segment cropped from an activity (2026-12-09)

**Why:** organisers make segments from roads they ride. Today the Studio only takes a whole `.gpx`, `.tcx` or `.fit` track, so a stretch has to be trimmed in another tool first.

**What:**
1. **Pick the activity:** in the segment step, "From one of my activities" sits next to the file upload. It lists this device's rides and runs that have GPS, newest first.
2. **Crop:**
   - Two sliders set start and finish, in km along the activity.
   - Below them: the stretch's length, its climb, and the time the rider took on it.
3. **Preview:**
   - The whole track is drawn faintly, the chosen stretch in the accent colour, with start and finish markers.
   - Offline, no map tiles, as now.
4. **Build:**
   - The cropped points go through `segmentFromTrack`, exactly as an uploaded file does.
   - The dry run then shows how the rider's other activities do on it.
5. **Rules:**
   - At least 50 m (the matcher's own minimum), and the finish after the start.
   - en/fr/nl, clean at 412 px, sliders reachable by keyboard.
   - Nothing leaves the device until the rider publishes.

**Out of scope:** dragging on a map, and joining stretches from several activities.

Branch `feat/segment-crop`, stacked on `feat/challenge-studio` (PR #53).

## 8. Rider feedback after the first try (2026-12-09)

1. **Segment maker: a zoomable map and an elevation profile.**
   - The ride page's `<route-map>` is reused in the Studio: pinch and zoom, streets or terrain behind the track when online, a plain grid offline.
   - This is the rider's choice over the offline-only drawing: the map provider sees which area is viewed.
   - Below the map, an elevation profile of the whole activity, with the chosen stretch in the accent colour.
2. **A details page for every challenge.** Tapping a challenge (Active tab, circle card) opens what it is about:
   - the segment's map and elevation profile, or the workout's steps;
   - the medal thresholds, the dates, and the rules (outdoor only, heart rate, limits);
   - a quest's stages;
   - the organiser, and who joined.
3. **Withdraw and remove.**
   - The organiser can withdraw their own challenge, with a yes: a deletion is published and the circle post removed.
   - Members keep the medals they already earned.
   - A challenge kept but never joined can be removed from this device.
4. **Leaderboard, circle only.** Built only from the medals members chose to publish, and shown only inside the circle where the challenge was posted.
   - Each row: rank, name (as they post in the circle), medal, and their time or value.
   - Best first: the fastest time for a segment, the highest value otherwise.
   - Nobody outside the circle sees it.

Same branch and PR as §7, one commit per step.

### Built (§7 and §8, 2026-12-09)

PR #54, stacked on #53, one commit per step:

| Commit | What |
|---|---|
| `9103662` | Crop a track out of an activity (`segment-crop.js`: track by distance, length, climb, time) |
| `f7984bf` | Studio: pick one of your activities, set start and finish with sliders |
| `c56fb08` | Only activities with a GPS track are listed |
| `38fdaab` | Segment maker on the ride page's zoomable map, with an elevation profile |
| `3310e7d` | Details view for every challenge; a cropped segment carries its elevation |
| `437ede0` | Withdraw your own challenge; remove someone else's |
| `21e7248` | Leaderboard inside each circle |

**Choices and limits:**
- **Map:** backgrounds load from the map provider when online, the rider's choice; it falls back to a plain grid offline. Zoom is in full screen, as on the ride page.
- **Elevation:** segments gained an optional `elevation` field, up to 120 whole metres. This is safe because v2 is not released yet. Uploaded files carry no profile, only cropped activities do.
- **Withdraw:**
  - Publishes a deletion and takes back the organiser's own circle posts. Members keep their medals.
  - Members who already kept the challenge keep it until they leave it.
  - On a paired computer the phone signs. The computer lets go of its copy at once and gets it back from the phone if the rider says no there.
- **Leaderboard:**
  - Only medals members published, only the circle's current members.
  - Ranked by medal, then by time (fastest first) or value, then by who finished first.
  - Not shown outside the circle.
- **Activity list:** reading each candidate's file once, to know whether it has GPS, costs a moment on first use (the newest 40 outdoor rides and runs).

**Checks:**
- Each step has its own tests.
- The full local matrix passes: typecheck, build, jest, daft (342), Electron, Android.
- At 412 px in en/fr/nl with a real 42 km ride: no overflow, no errors.
- On the rider's own activities, the cropped length matches the watch within 0.04 km. A cropped stretch is matched back within 4 s of the time it took. A slider move costs under 1 ms.
