# daft-mcp: the AI coach, local-first

Status (2026-12-07): built for the desktop app with its own data, see [AI coach](../mcp-coach.md). Not built: reading a paired phone's copy, and planning on a paired phone (Phase 7 in the [roadmap](roadmap-2026-11.md)). Not tried yet: Windows and a real AI app. Replaces the server-era design ([2026-11-26](specs/2026-11-26-mcp-coach-design.md)).

An AI app on the rider's computer (Claude Code, Gemini CLI, LM Studio) reads the rider's training and, when allowed, plans workouts. DAFT.fit does the calculating and the checking; the AI explains and proposes. No account server, no AI key in DAFT.fit.

## 1. Audit

`server/mcp/` and `docs/mcp-coach.md` are not in the repo any more; they went with the account server in `b74ded2`. The old code is readable with `git show b74ded2~1:server/mcp/<file>` (`tools.js`, `plan.js`, `soigneur.js`, `zwo.js`, `mcp.spec.mjs`). All 19 `src/` modules it calculated with still exist and load in plain Node.

| Tool or rule | Modules today | To build |
| --- | --- | --- |
| `get_athlete` | `training/rider-model`, `training/readiness`, `training/load-sources`, profile in `db` | Shaping (old `soigneur.js`); rider model settings from the app instead of defaults |
| `list_rides` | `history.summaries()`, `training/merge` | Shaping |
| `get_ride_analysis` | `history.rideFile()`, `analysis/ride`, `run`, `ride-workout`, `insights` | Shaping; Garmin files count since Phase 5 |
| `get_form` | `training/load` (`dailyTss`, `pmc`, `forecast`, `raceForecast`) | Shaping |
| `get_progress` | `training/progress`, `training/run-progress`, `analysis/insights` | Shaping |
| `get_health` | `history.wellnessDays()`, `training/wellness` | Shaping, with the source per value (manual, Garmin, intervals.icu) |
| `get_plan` | `history.planEntries()`, `training/plan`, `training/season` | Shaping |
| `list_workouts` | `workouts/workouts`, `tests/protocols`, store `workouts` | Shaping; a `.zwo` reader without `DOMParser` (old `zwo.js`) |
| `plan_workout`, `move_planned`, `remove_planned` | `history.addPlanEntry`, `movePlanEntry`, `removePlanEntry` | Scope check, plan check, refusal of ridden and intervals.icu entries (`history` itself allows those) |
| `propose_plan`, `apply_plan` | none | Stateless handle (section 5), one transaction for the whole block |
| Plan check | `plannedTss`, `pmc`, `forecast`, `isHard`, `weeklyPhases` | Port of old `plan.js` with the changes in section 4 |
| 3 prompts | none | Port from old `tools.js` |
| Access | `pairing-v2.ts` has device grants, `read` only | Local grants (section 3), the desktop bridge (section 2) |

Not brought back for now: ride comments and goal event tools. They are not in the 13 tools asked for.

## 2. Where the data is, and how a Node process gets to it

| Route | Verdict |
| --- | --- |
| Open the desktop app's IndexedDB (Chromium LevelDB) from Node | **No.** Locked while the app runs, a private format, and the same profile folder holds the sealed `nsec` and connector keys |
| A second copy in SQLite or a file | **No.** Health data in plain text next to the sealed original, and two places to keep equal |
| The replica (`daftfit-replica`) | Not directly: it is IndexedDB in the same profile. As a source inside the app, yes |
| **A local socket to the running desktop app** | **Chosen** |
| The phone's local relay (Phase 7) | Later, as another source behind the same interface |

```
AI app --stdio--> daft-mcp (Node) --local socket--> Electron main --IPC--> app page
                  protocol only                     checks the grant       src/coach/: reads, calculates, checks, writes
```

- **`src/coach/` in the app page does all the work**, with `history` and the modules above, so the numbers are those on screen. It takes its source as an argument and has no DOM, so tests run it in Node.
- **Electron main owns the socket and the grants.** It checks every call and passes on only the 13 tool names. The page cannot widen a grant, and neither can `daft-mcp`.
- **`daft-mcp` is thin.** It holds a token and speaks MCP. Skipping it and talking to the socket directly gains nothing: the checks are behind the socket.
- **The socket** is a Unix socket in a folder only the user can open (0700, socket 0600), or on Windows a named pipe with a random name, kept in a file in the user's profile. No TCP port, so no web page or other computer can reach it. It opens only while there is at least one grant.
- **App closed:** the tools answer "Open DAFT.fit on this computer". Starting it in the background can come later.

| Setup | Works |
| --- | --- |
| Desktop app with the rider's own data | All tools |
| Desktop app paired with a phone (not built yet) | Read tools on the replica: it has rides, workouts, plan, ratings and profile, **no health data and no Garmin or intervals.icu rides**. `get_health` says so, and form and progress say that rides may be missing. Writing needs Phase 7 |
| Browser tab or phone alone | Not supported: no local socket |

## 3. Grants

Settings, **AI access**: name, scope, rider, created, last used, **Remove**. Removing works at once, also for a running connection.

- The token is `dft_` and 32 random bytes, shown once. Main keeps only its SHA-256, in its own file outside the page's storage. A plain hash is enough for 256 random bits; compare in constant time.
- A grant belongs to one rider. The rider is taken from the grant, never from an argument. When another rider is open in the app, the answer says so; nothing switches.
- The AI app passes the token in `DAFT_MCP_TOKEN`. It is never logged, and never an argument on the command line.

| | `read` (always) | `health` | `plan` |
| --- | --- | --- | --- |
| 7 read tools | yes | | |
| `get_health`, `readiness_today` in `get_athlete` | | yes | |
| `plan_workout`, `move_planned`, `remove_planned`, `propose_plan`, `apply_plan` | | | yes |
| Delete or change rides, ratings, FTP, settings, connections, grants | no such call | no such call | no such call |
| `nsec`, device key, Garmin and intervals.icu keys | no such call | no such call | no such call |

`propose_plan` stores nothing, but is part of planning, so it needs `plan` (decided 2026-12-07). With `plan` and without `health`, the check can say that a hard workout today is not allowed, but not why.

**Keeping secrets out:**

- `src/coach/` may not import `storage/key-vault`, `connectors/` (other than the wellness store, through `history`) or `daft-backend/`. A test walks the import graph. `history` is passed in, not imported.
- Every answer is built from named fields; no stored record is passed on whole.
- `assertNoSecrets` (`daft-protocol/device-sync.ts`) checks each answer as a second net. It knew `nsec` and names like `secret` and `password`; it now also knows `apiKey`, `token`, `bearer` and `authorization`. Main has its own copy and a list of the fields each tool may return (`electron/ai-contract.cjs`).

**Two things to tell the rider in Settings:** what the tools return goes to the AI provider they chose (or stays home with a local model), and with intervals.icu connected, planned changes go there at the next sync.

Ride names, notes and workout descriptions are text from elsewhere. They are returned as data, and the prompts say not to follow instructions in them. The grant is the real limit on what such text can cause.

## 4. Plan check

`src/coach/plan-check.js`: the same input gives the same findings. No clock and no randomness inside; today, FTP, rides, plan and readiness come in. Findings name the rule, the day or week, and what to change. Used by every write and by `propose_plan`.

| Rule | Limit | Against the old `plan.js` |
| --- | --- | --- |
| Steps | 30–200 % FTP, duration above 0; free riding without a target is allowed | Same |
| Day | At most 6 h | Now over everything planned that day, not only the new workouts |
| Days | Not in the past, not over a year ahead | Same |
| Ramp | Fitness (CTL) at most +8 a week in the forecast | Now also in the weeks after the last change that still have a plan |
| Recovery | At least every 4th build week is easier (at most 75 % of the hardest of the 3 before it) | Now counts the weeks already ridden or planned before the block, and single workouts too |
| Rest | At least 1 day a week without training | Same |
| Hard days | No two days in a row above 90 TSS, unless `allow_back_to_back_hard_days` | Same; the override is in the proposal and in its handle |
| Base | At least 75 % of the time in Z1–Z2 (under 75 % FTP) | The phase now comes from `weeklyPhases`; before, the AI could skip the rule by not calling a week "base" |
| Ownership | Never over a ridden day, a ridden entry or an `intervals.icu` entry; those are not moved or removed either | Same |
| Readiness | No hard workout today unless today is `ready` | Same (extra to the brief) |

No FTP set: refuse to plan and say so. The old code assumed 250 W.

## 5. `propose_plan` and `apply_plan` without memory

The `2026-07-28` MCP spec has no handshake and no sessions, so the server keeps nothing between two calls (the old one kept proposals in memory and lost them on a restart).

1. `propose_plan(proposal)` checks and returns the findings, the weeks and, when it passes, a handle: `p1.<input>.<basis>`.
   - `input` = SHA-256 of the proposal as canonical JSON (sorted keys, defaults filled in, library workouts by the content they had).
   - `basis` = SHA-256 of what it was checked against: rule version, rider, today, FTP, the rides and plan entries the rules look at, and the readiness verdict.
2. The AI shows the plan to the rider.
3. `apply_plan(proposal, proposal_id)` gets **the whole proposal again**. In this order:
   - Other `input`: "This is not the plan that was proposed."
   - Already stored under this handle: answer `applied: true, already: true`. A repeated call changes nothing.
   - Other `basis`: "Your rides or plan changed. Propose again."
   - Run the plan check again, then write everything in one IndexedDB transaction, or nothing.

Entry ids come from the handle and the day, so a retry cannot make doubles. The check, the comparison and the write happen under one lock in the page.

**What the handle is not:** a signature or the rider's consent. Anyone can compute a SHA-256. It shows that the plan is the one that was checked; safety comes from running the check again and from the grant. Consent is the AI app's own confirmation, which `apply_plan` asks for through its annotations.

## 6. SDK and transport

- `@modelcontextprotocol/server` v2 (2.4.0 on npm on 2026-12-07, Node 20 or newer, brings Zod 4), pinned. It replaces `@modelcontextprotocol/sdk` v1.
- `serveStdio(factory)` from `@modelcontextprotocol/server/stdio`. It serves `2026-07-28` clients and, by default, older ones that still open with `initialize`, so AI apps that are behind keep working.
- stdout carries the protocol only; logs go to stderr, without tokens or training data.
- Zod schemas for input and output. Units in the key names (`_s`, `_w`, `_bpm`, `_pct`), days as `YYYY-MM-DD` in the rider's time zone, no per-second data.

| Tools | `readOnlyHint` | `destructiveHint` | `idempotentHint` | `openWorldHint` |
| --- | --- | --- | --- | --- |
| 8 read tools, `propose_plan` | true | false | true | false |
| `plan_workout` | false | false | false | true |
| `move_planned` | false | true | true | true |
| `remove_planned`, `apply_plan` | false | true | true | true |

`openWorldHint` is true for writes because they can reach intervals.icu. `apply_plan` is destructive because it can replace planned workouts. Hints are for the AI app; the limits are in section 3.

**Later, not now:** Streamable HTTP (needs sign-in, and a reason to leave the computer) and MCP Apps (`ui://`), for example a plan shown as a calendar before `apply_plan`. The tool functions know nothing of the transport, so both can be added beside stdio.

## 7. Prompts

`ride_debrief` (`ride?`), `weekly_review` (`week?`) and `training_plan` (`goal`, `date?`, `days_per_week?`, `hours_per_week?`). Shared rules:

- Only numbers from the tools, with their units; say when something is missing.
- Not a doctor: with chest pain, fainting, unusual breathlessness, palpitations, illness or injury, stop training and see one.
- Follow today's readiness; never argue for a hard day against it.
- `training_plan` proposes until the check passes, shows the plan week by week, and applies only after a clear yes.

## 8. Batches as planned

Built in another order: access first, then the read tools, then planning.

1. **Coach core, read only.** `src/coach/` with the 8 read tools and the source interface (own data, replica); the plan check with a test per rule at, under and over its limit; the wider `assertNoSecrets`; the import test.
2. **Access and transport.** Grants and socket in `electron/`, AI access in Settings (en, fr, nl), `server/mcp/index.mjs` with the read tools and 3 prompts. Tests: wrong, removed and other-rider tokens; a call outside the 13; only protocol on stdout; a real AI app on Linux and Windows.
3. **Planning.** The 5 planning tools with the handle, the single transaction and the retry; tests for a changed plan, a changed proposal and two calls at once; intervals.icu entries left alone; `docs/mcp-coach.md`; packaging `daft-mcp` with the desktop app.

Batch 1 and 2 don't need Phase 7. Batch 3 on the computer's own data doesn't either; planning on a paired phone does, with the same `plan` scope in `DeviceGrant`.

## 9. Decided (2026-12-07)

1. The desktop app must be open.
2. Health data is its own scope on a key.

Sources: [MCP 2026-07-28 changes](https://modelcontextprotocol.io/specification/2026-07-28/changelog), [TypeScript SDK v2](https://ts.sdk.modelcontextprotocol.io/v2/) and the published package's own types.
