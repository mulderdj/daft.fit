# Phase 8: running and field polish

Status: approved 2026-12-07 with the five proposals in section 5 (indoor running moved to Phase 8b; GAP on screen;
running CP shown, load on pace; a default shoe counts from its start day, older runs only when asked; shoes only).
Batches 1 to 3 built (Android emulator check not done: no emulator in the cloud session). A phone names the collections it knows beyond Phase 7 (`features: ["shoes"]`) when pairing and signing in; a computer asks an older phone for none of them.
The research behind the running numbers is in `research/2026-11-24-running-metrics.md`.

## 1. Audit

Most of the running maths exists since subproject 13a. Phase 8 fixes and extends it; it doesn't start over.

| Part | There now | Missing |
|---|---|---|
| Pace and GAP (`analysis/run.js`) | Speed as an 11 s median, gradient over 50 m, Minetti cost with the gradient held to -25 to +15 % and the downhill gain to 20 %, NGP, rTSS | Rejecting altitude spikes: a moving mean spreads a spike, it doesn't remove it. The file's header still says +45 % |
| Best efforts (`run.js`, `run-progress.js`) | Best GAP speed for 14 durations (1 min to 2 h), 6 weeks against all time; best times over distances | A curve of plain pace, and of running power. Best GAP joins the moving seconds on both sides of a stop, so intervals with standing rest look like one long effort |
| Threshold (`run-progress.js`, `run-threshold.js`) | Critical speed (CS) and D' from 3 to 20 min with a weekly trend; threshold pace estimated from heart rate against GAP; VDOT | CS uses a plain line through all points, without the upper-envelope step cycling has in `fitCp`. No running CP or W' |
| Load (`load-sources.js`) | A source's own TSS, then pace (rTSS), heart rate, RPE, estimate. Readiness uses the total | Nothing needed for pace. rTSS needs a threshold pace the rider set |
| Run fields on a summary (`connectors/garmin-files.js`) | `gapSpeed`, `ngp`, `bestGap`, `bestEfforts`, `runDecoupling` from a run's file | Merging (`merge.js`) passes on TSS, heart rate and best power from a dropped copy, but none of these run fields |
| AI tools (`coach/read.js`) | `get_athlete`: threshold pace and heart rate. `get_progress`: a `running` part. Ride analysis: pace, GAP, NGP, rTSS, splits | CS, D' and running CP in `get_athlete`; curves of pace and power |
| Shoes | Nothing. "Gear" in the app means the virtual gears of a trainer | Everything |
| Sync (`daft-protocol`, `phone-records.js`) | Writes for plan, workouts, rides, ratings, wellness. `ratings` holds `rpe` and `notes` | A collection for shoes, and the shoe of a run |
| Activity page (`views/analysis/run-cards.js`) | Pace, GAP, dynamics, and splits per km with heart rate, cadence and climb. Intervals can be cut per km or mile | Splits per mile, gradient per split, pace in min/mi |
| Outdoors | Connected computers fits at 412 px with 48 px tap targets | On Android 15 the status bar is white with white icons. No daylight check was done on the other screens |

Still to check at the start of the batch concerned: the full path of imported `.fit` and intervals.icu runs
to the run fields (Batch 1), the collection rules in `device-sync.ts` (Batch 2), and the pace charts (Batch 3).

## 2. Maths

**Altitude.** Before resampling, replace an altitude that is more than 8 m from the median of the 15 s around it
by that median. Then the existing 50 m smoothing. A gradient beyond 45 % over 50 m counts as unknown (factor 1).
Both limits are first guesses, to be checked on real runs.

**rPace is GAP.** One calculation and one stored value. Keep the present formula:
`C(i) = 155.4i^5 - 30.4i^4 - 43.3i^3 + 46.3i^2 + 19.5i + 3.6`, factor `max(0.8, C(i) / 3.6)`, `i` from -0.25 to 0.15.

**Best efforts.** A window never crosses a pause or a stop of more than 10 s. Plain pace (`bestPace`) and running
power (`bestRunPower`) are stored next to `bestGap`, for the same durations. Stored runs get a version number, so
they are worked out again once.

**Critical speed.** `d = CS * t + D'` from best GAP of 3 to 20 min, on the upper envelope, with the present limits
(at least three efforts, D' 30 to 600 m). Too few hard efforts give no number and say what is missing.

**Running power.** `P = CP + W' / t`, only from runs, never mixed with cycling power. Power from different devices
doesn't compare, so a fit uses one device's runs. Shown, not used for load.

**rTSS.** `moving hours * (NGP / threshold speed)^2 * 100`, as now. The rider's own threshold pace wins. CS is
offered as a new threshold, as the FTP card does; it never changes the setting by itself.

## 3. Data

```
shoe   { id, name, brand, startMeters, retireMeters, isDefault, retiredAt, addedAt, updatedAt }
rating { rpe, notes, shoeId }     shoeId: an id, 'none', or null for automatic
```

- A shoe's distance is never stored. It is `startMeters` plus the runs that count for it, worked out after merging.
  A run from Garmin, a `.fit` and intervals.icu therefore counts once, and hiding a run takes its distance off.
- The override belongs to the run, under any of its `mergedIds`, so it survives another source taking over.
- Changing the default shoe must not move old runs: each default has a start day, and a run takes the default of
  its day.
- Warnings at 80 % and 100 % of `retireMeters` (700 km unless the rider changes it). A retired shoe keeps its runs.
- Sync: a new collection `shoes`, read with `read`, written with `write:rides`. The phone's version wins and
  deletions are final, as in Phase 7. An older app that doesn't know the collection must keep syncing the rest.
- AI apps may read shoes, not change them. `assertNoSecrets` covers the new records.

## 4. Batches

1. **Numbers.** Altitude spikes, efforts that don't cross stops, pace and power curves, the CS envelope, running CP,
   run fields through merging, AI read tools. Tests: flat and hilly runs, noisy altitude, stops, known CS and D', rTSS.
2. **Shoes.** Store, default per day, override, distance after merging, warnings, sync both ways. Tests: one run
   from three sources, changing the default, retirement, sync with an older app.
3. **Screens (en, fr, nl).** Pace against GAP, splits per km or mile with gradient and climb, CS and zones, the Shoes
   panel, status bar and contrast outdoors (at least 4.5:1 for text), pauses shown as gaps. Then the full suite and
   the emulator.

## 5. Questions

1. The roadmap calls Phase 8 **indoor running** (treadmill control, foot pods, Stryd, run workouts). This brief is
   about outdoor runs and shoes. Proposal: do this brief now, move indoor running to its own phase.
2. Name on screen: keep **GAP**, which the app and Strava use, instead of rPace? Proposal: keep GAP.
3. Running CP: show it, but keep load on pace? Proposal: yes.
4. Default shoe: from its start day on only, or also for older runs without a shoe? Proposal: from its start day,
   with a choice to include older runs when adding a shoe.
5. Shoes only, or bikes and parts too? Proposal: shoes only.
