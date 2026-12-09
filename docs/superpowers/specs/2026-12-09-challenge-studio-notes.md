# Challenge Studio: brainstorm notes

Date: 2026-12-09
Status: notes, not yet a design. Open questions are at the bottom.
Builds on: Phase 9b challenges (`src/daft-protocol/challenges.ts`, `src/daft-backend/challenge-grader.js`, `witness.js`), circles (`circles.ts`, `share-circles.js`), and the earlier proposal `docs/superpowers/daft_fit_challenges_quests_spec.md`.

## Intent

Whoever creates a challenge gets a lot of freedom. A **Challenge Studio** lets them build richer challenges than today's single goal:

- a GPS segment, like a Strava segment;
- an uploaded workout to complete;
- nested challenges (quests);
- bronze, silver and gold earned by how well someone did.

Awarding is **automatic and testable**. Every kind of challenge has a precise measurement and a pass rule, and both are pinned by test rides.

## Settled so far

- **Who builds:** anyone. A challenge is posted in a circle; the circle's existing rule decides whether every member may post challenges or only admins (`CircleRules.challenges`: `all` | `admins`, default `all`).
- **Awarding is automatic:** the rider's device grades each new or synced ride against the challenges they joined, and signs the award without asking.

## How it works today (for reference)

- A definition (kind 30009) is a fixed set of tags:
  - goals: duration, distance, climb, sessions in a window, compliance %, cardiac drift;
  - an optional workout of up to 16 steps;
  - an `unlocks` link to one next stage.
- It must fit in an invite QR code (~520 bytes), so it rebuilds exactly from a compact binary form.
- The **tier is fixed by the creator** (bronze, silver, gold or signature), not earned by effort.
- Quests are a single chain of `unlocks`, with no branching or nesting.
- The award (kind 8) is signed by the athlete, with a proof:
  - a 48-bit fingerprint of the file, the end time, and the measured numbers;
  - no position, device or key.
- The viewer's device decides how much to trust it:
  - **curated:** the definition is from a club the viewer follows;
  - **peer witnessed:** two known peers re-graded the shared ride and co-signed it;
  - **personal:** neither.

## Proposal: building blocks

| Kind | What's measured | Pass and medals | Test rides |
|---|---|---|---|
| **Totals** (distance, time, climb, kJ, TSS, sessions, streak) in a date range | Sum over the period | Threshold per medal, e.g. 300/500/800 km | Made-up lists of activities |
| **Segment** (GPS) | Time from start-line crossing to finish-line crossing | Time limit per medal, e.g. gold < 12:00 | Real and made-up tracks (below) |
| **Best effort** (best 5/20 min power, W/kg, fastest 5 km) | Best value over that duration | Threshold per medal | Made-up power/pace streams |
| **Workout** (uploaded `.zwo`/`.mrc`/JSON, more than 16 steps) | Interval compliance (existing), share completed, drift, W'bal floor | e.g. compliance 80/90/95 % | Rides following it well, badly, stopping early |
| **Quest** (nested) | The awards earned in its parts | All of / any N of / in order; medal = lowest of the parts; a result can open a harder or easier next part | State-machine checks fed with award sequences |

Possible modifiers on any block:
- sport;
- indoor or outdoor only;
- date window;
- absolute medals ("under 12:00") or personal ones ("5 % above your own FTP"), chosen by the creator.

### Segment matching (proposal)

1. The ride passes within about 25 m of the start and crosses the start line in the segment's direction.
2. It follows the segment in order, staying within about 40 m of the line for at least 90 % of the segment's points.
3. It crosses the finish line.

The time runs between the two crossing moments, interpolated between GPS points. If the segment is ridden more than once, the best pass counts.

Test rides:
- a clean pass;
- the wrong direction;
- a shortcut;
- GPS noise and drift;
- a stop in the middle;
- two passes (the best one counts);
- quitting halfway;
- a start or finish near the beginning or end of the file.

### Grading and tests

- One pure grading function per block: the same file and settings always give the same result and the same proof.
- Test fixtures for each block: real `.fit` files plus made-up streams, with the expected result for each.
- Each definition records the **version of the grading rules** it was made with, so an app update can't change a result someone already earned.
- The proof carries the measured numbers per block, for example the segment time and the moments of the start and finish crossings.

### Where definitions live

- **Simple challenges** keep the QR invite.
- **Rich ones** (segment, long workout, quest) live in the circle post, which already carries routes up to a size limit (`CIRCLE_ROUTE_MAX_BYTES`). The QR or link points to them, so the studio isn't limited by QR size.

### Studio interface (to sketch later)

- Start from a template or a blank page.
- Add blocks, each with its own settings and medal thresholds.
- Nest blocks in a quest.
- Preview against your own past rides: "you'd have earned silver on 3 June".
- Post to one or more circles.

## Open questions

1. **Segment proof and privacy.** A partner can only re-check a segment time with the GPS track. The proposal is to attach only the segment's stretch of the track to the award, even when the rider's sharing settings hide the route. The alternative: a segment award stays unchecked (personal) when the route isn't shared.
2. **What a medal means in the circle:** friendly encouragement, or a ranking people compete on. This decides how strict checking must be, and whether there is a leaderboard.
3. **Medals:** are absolute and personal both wanted, or only one?
4. **Quest branching:** do harder or easier next steps (from the earlier spec) belong in the first version?
5. **Group goals:** a circle total, e.g. "together 10,000 km in March". Not discussed yet.
6. **Existing challenges:** they have a fixed tier. Should they become a "Totals" block with one medal, or stay as they are?
