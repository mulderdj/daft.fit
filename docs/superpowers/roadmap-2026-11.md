# Auuki Desktop roadmap: from training log to training tool

Date: 2026-11-23
Status: proposal. Each subproject gets its own spec (brainstorm, written spec, plan) when it starts.

## Where we are (updated 2026-12-05): local-first

Between 2026-12-04 and 2026-12-05 the app became local-first: everything lives on the rider's own devices, and there is no account server.

- **Phase 1: local-first storage.** The rider's data is stored on the device (`5eab5f3`); the rider's identity key is sealed at rest (`06eefc7`).
- **Phase 2: no server** (`602603e`–`d5a1cf7`). The account server is gone, and with it everything that ran through it:
  - account sync and sign-in, and the server address setting;
  - coaching and sharing (subproject 11), and ride notes;
  - the AI coach (MCP) and its access tokens;
  - the intervals.icu sync (3b) and the Garmin connection (4): rides and health data they brought in earlier stay on the device;
  - ride files kept by the server (7).

  Profile, Backup & Recover Account and the riders on this device stay.
- **Phase 3: phone pairing** (`4a4e3da`–`529bd83`). A computer gets a read-only copy of the rider's data from their phone; the rider's account key never leaves the phone.
  - Pairing v2: a QR code or link, the same 6-digit code on both screens, Allow on the phone, an encrypted channel (X25519, HKDF-SHA256, AES-256-GCM, Schnorr signatures).
  - The desktop app connects pinned to the phone's certificate (`electron/pairing-transport.cjs`).
  - Android `PhoneLink`: a WSS server with a key held in the Android Keystore, on the private Wi-Fi or hotspot address only, one computer at a time.
  - Read-only sync of rides, workouts, plan, ratings and the profile (FTP, weight, threshold heart rate), in parts, with deletions.
  - The old v1 QR login, which copied the rider's key, is removed.
- **Deferred from Phase 3:**
  - Check `ACCESS_LOCAL_NETWORK` on an Android 17 (API 37+) device before declaring it in the release manifest (it is in the debug manifest only).
  - A live pairing over the phone's own hotspot with airplane mode on.
  - Pairing from a web browser (a WebRTC prototype first): host firewalls and browsers hiding local addresses behind `.local` names block it today.
  - Optional: keep the sync position when the same phone pairs again (today every copy starts from 0: correct, but it sends everything).
- **Not built from the original Phase 3 scope:**
  - the phone hosting a Nostr relay and a local Blossom file store;
  - ride files (`.fit`) for paired computers;
  - full delegation with permissions and revocation.
- **Next:** Phases 4–8 below.

## Proposed next: Phases 4–8 (2026-12-05)

Status: proposal. Each phase gets its own spec (brainstorm, written spec, plan) when it starts.

- **Phase 4: full ride files (`.fit`) for paired computers (local Blossom).** The phone sends ride files over the existing pinned pairing v2 WSS channel, on demand or incrementally. Each file is addressed by its SHA-256 and has a size cap. A paired computer can then run the full second-by-second power, heart-rate and cadence analysis.
- **Phase 5: Bluetooth and Tacx trainer hardening (subproject 12b).** Parser unit tests for FTMS, Cycling Power and Heart Rate; a connection log; a raw Bluetooth packet recorder for replaying sessions offline while debugging; and a live workout session on the rider's Tacx trainer.
- **Phase 6: two-way sync with scoped write permission.** The phone becomes a local Nostr relay for its paired devices. Each device gets explicit permissions that the rider can revoke. A paired computer can then send structured workouts, plan changes and ride ratings back to the phone. The rider's root key (`nsec`) never leaves the phone.
- **Phase 7: running and field polish (subproject 13b, plus the deferred Phase 3 checks).** Indoor running (13b). Check `ACCESS_LOCAL_NETWORK` on Android 17 (API 37+) before the Play Store release. Run the live airplane-mode hotspot pairing. Keep the sync position when the same phone pairs again.
- **Phase 8: decentralized sharing and bring-your-own storage.** Bring back the public feed and private peer-to-peer sharing. Add connectors for the rider's own external Blossom and Nostr relays. All of it builds on the local-first encrypted identity and the sync engine.

## Before the local-first turn (2026-12-01)

The list below is from before Phases 1–3. The parts that needed the account server are gone (see above).

- **Merged in `main`:**
  - **1+2:** responsive UI and style system (CSS layers, z-index tokens, strict CSP, styled in-app confirmation dialog, top-layer toasts, `?` shortcuts modal).
  - **3a & 3b:** Training page (form with CTL ramp-rate guardrail, calendar, plan, progress) and intervals.icu history + two-way plan sync.
  - **4:** Garmin Personal API health data and activities, plus unified load for every workout (power, HR, RPE, estimate).
  - **5:** Readiness (daily verdict with reasons on Training; one-tap workout adjustment on take-care/rest mornings with Undo). Later: after-ride check-in, readiness beside rides in ride analysis, morning HRV with chest strap.
  - **6 (first parts):** Rider model (best power at 21 durations, fitted CP & W′ feeding W′bal, power profile, fitted curve, and weekly durability tracking after 1,000 / 2,000 / 3,000 kJ via summary v4). Later: CP & W′ trend, comparing with own best.
  - **7:** Ride analysis (chart, intervals and planned vs actual, decoupling, W′bal and matches, durability, best efforts, zones; files fetched and kept by the account server). Later: readiness beside the ride, maps, comparing rides.
  - **8:** Season planning (A/B/C goal events, Base/Build/Peak/Taper phases on the calendar, B-goal mini-tapers, race-day form forecast with taper guidance, coach tools for goals). Goal events don't sync with intervals.icu.
  - **9:** Built-in ride tests (ramp, 3 + 12 min, 20 min, 2 × 8 min, sprint) with result screen; power match, fuelling tile and reminders, lap shortcut and audio cues; spin-down reminder per trainer after N rides (Smart Trainer card; on by default for trainers that need it). Voice coach (browser speech, English): chattiness Off / Intervals / Plus recap / Plus during, five tones (Cheerleader → Roast), voice choice with preview. Later: running the spin-down from Soigneur (12b), more languages, an optional cloud voice.
  - **10:** Efficiency factor, aerobic decoupling, durability, readiness against rides, intensity distribution, plan compliance, weight & W/kg trend, power curve against the prior season, and the weekly summary on Training.
  - **12a:** Soigneur Studio identity (name, SS bicycle logo, icons, About, privacy, README, NOTICE, Docker names) and passing test suite.
  - **Charts & layout:** All charts unified on uPlot (Training, Ride Analysis, and lazy-loaded `LiveChart` on Ride); adjustable tiles and swipeable Ride screens.
  - **11:** Sharing for coach, club and family: an athlete shares with another account (see; health, plan and comment as permissions; accept, change, revoke), the other account switches to the athlete's Training page and ride analysis, plans for them with the AI coach's checks (labelled with their name), and both comment per day with notices. Coach accounts (a third role with no Ride page) and an athlete picker that scales to many athletes.
  - **AI coach (MCP):** Access tokens, 8 read tools, 5 plan-write tools with guardrails, 3 prompts, and setup guide (`docs/mcp-coach.md`).
  - **Engineering:** GitHub Actions CI, code-split chunks, and incremental TypeScript `@ts-check`.
  - **Docs:** Walkthrough with screenshots and screencast (`docs/walkthrough/`); user and developer guides with PDFs.
  - **Look:** Abricot Siena colour palette and line navigation icons.
  - **12 (engine, first pass):** Clean-room rewrite of the engine under the MIT licence (2026-11-27): our own Web Bluetooth layer (`src/ble/`: FTMS, Cycling Power, CSC, Heart Rate, FE-C, CORE, Moxy, battery; managed sessions with reconnect), WebUSB ANT+, and our own FIT codec (`src/fit/`) instead of Garmin's SDK; licence audit of the leftovers.
- **Next (then):** 12b hardening (see below), then 13 running.

## What a serious athlete misses today

1. **Analysis of a single ride:** intervals, executed against planned, decoupling, durability.
2. **A model of the rider:** the full power curve, CP and W′ fitted from it (W′bal still runs on a typed-in 20 kJ), the power profile, and durability (best power after a given amount of work).
3. **Readiness:** HRV, resting heart rate, sleep, and how each session felt, feeding back into the plan.
4. **Planning towards an event:** goal events, phases, ramp-rate guardrails, form on race day.
5. **In-ride tools:** power match, fuelling reminders, lap button, audio cues, built-in tests.
6. **Longer-term insight:** intensity distribution, compliance, trends, a weekly summary.
7. **Working with a coach.**

## Garmin: what's possible now (researched 2026-11-23)

Garmin launched a **Personal API** in October 2026.

- **Getting a key:** any Garmin Connect user creates a key on Garmin Connect Web (Settings, Personal API Key). It's free, needs no approval, and is shown once. It expires after 30 days, 90 days, 180 days or a year, and there is one key per user.
- **How it works:**
  - The server swaps the key for a 24-hour access token at `personal.connectapi.garmin.com`. There is no OAuth consent screen and no callback URL, so it works on a home server that isn't reachable from the internet.
  - It is pull only: the server asks for data, nothing is pushed to it.
  - It is read-only: it can't send workouts to the watch.
  - Garmin publishes an official Python client: `github.com/garmin/connect-personal-api-python`.
- **Data, as reported by third parties and not yet seen first-hand:**
  - daily summaries
  - heart rate
  - HRV
  - sleep
  - Body Battery
  - stress
  - SpO2
  - weight
  - hydration and nutrition logs
  - activities, including the original activity file

  Training readiness, training status, VO2max and acute/chronic load are reportedly *not* available. Some reports say proprietary fields may be stripped from FIT files sent through the API.
- **Terms:**
  - "Not intended for commercial applications serving multiple end users". The key "may be used only by you", with tools you develop or operate for your own use.
  - Garmin may throttle or revoke keys.
  - **Reading:** a self-hosted server that you run, with your own key, fits. A family member's key on the same server is a grey zone. Their key, their decision, and the app should say so where the key is entered.
- **Why it matters for 3b:** intervals.icu said in October that Garmin-sourced data through its API will likely become empty stubs, with nothing final as of 26 October. Getting activities from Garmin directly removes that risk. The 3b duplicate rule (overlap of at least 80 %) already handles one ride arriving from two sources.
- **Unofficial libraries** that log in with a username and password (garth, garminconnect) break regularly and are against Garmin's terms. We don't use them.

Sources:
- DC Rainmaker, Oct 2026
- appsforstrava.com, the Personal API key article (updated Nov 6, 2026)
- aifitnessapi.com, on personal use
- the5krunner, Oct 14, 2026
- the intervals.icu forum, threads 609 and 132863

## Subprojects, in the proposed order

### 3b-finish: intervals.icu live check and merge
- **Steps:** a read-only sync with the rider's key, then confirm the field shapes, then try the two-way plan on one test event. After that, the final review and the merge.
- **Needs:** the rider at the app with their key.

### 4. Garmin connection and health data
- **Spike first (about an hour, with the rider's key):** call the Personal API, see the real endpoints, field names, date-range limits and rate limits, and whether FIT files come through complete.
- **Server:**
  - A per-rider Garmin card in the rider menu, where the rider pastes their own key, with the terms note.
  - The token is refreshed daily.
  - A daily pull of wellness data: HRV (nightly), resting heart rate, sleep (duration and score), Body Battery, stress and weight. It goes into a `wellness` table with one row per rider per day.
  - Activities are pulled with their original files and become ride summaries like the intervals.icu ones (sport, overlap rule, Hide). That makes Garmin a second history source, alongside intervals.icu or instead of it.
  - A warning when the key is about to expire, using its expiry date.
- **Fallbacks:** wellness from intervals.icu (`/athlete/0/wellness`) for riders whose data lives there, and manual entry.
- **Tests:** a fake Garmin API in the style of the intervals.icu fake, covering token expiry, a revoked key and date-range paging.

### 5. Readiness
- **Training page card:**
  - HRV against the rider's own baseline (7-day average against the 60-day normal range)
  - resting heart rate trend
  - sleep
  - a clear state for today: *ready*, *take care* or *rest*, with the reason
- **After each ride:** effort (RPE, 1–10), how it felt, and soreness, as one tap each. Stored with the ride summary.
- **The plan reacts:** on a *take care* or *rest* day, today's hard workout gets a one-tap swap for an easier one, or a move to another day. Nothing changes without the rider.
- **Later:** a 2-minute morning HRV measurement with the chest strap. Auuki already records beat-to-beat intervals.

### 6. The model of the rider
Status (2026-11-27): merged in `main`: best power at 21 durations (1 s to 2 h), fitted CP and W′ (Ask me / Automatically for W′bal), the power profile, the fitted curve on the power curve, and durability over time (best 5 and 20 min after 1,000 / 2,000 / 3,000 kJ in summary v4, tracked weekly on Training). Still to come: the CP and W′ trend, the rider comparing with their own best.

- **Summary v2:** best power at about 20 durations from 1 s to 2 h, plus best 5 and 20 min after 1,000, 2,000 and 3,000 kJ (durability). Auuki rides are read back from their `.fit`; intervals.icu rides use their power curve; Garmin rides use their file.
- **Fitted CP and W′** (critical-power model over 2–20 min efforts, recent 90 days). They feed the W′bal panel, which asks first before replacing the typed-in value.
- **Power profile:** strengths and limiters compared with the rider's own best and with standard tables.
- **Progress cards:** the full curve (log time axis), CP and W′ trend, and durability.

### 7. Ride analysis (was 3c)
- **Open any ride** from the calendar.
- **Intervals:** found automatically or from the workout. Each rep shows average power, NP, time on target, fade and heart-rate drift.
- **Planned against actual**, per rep.
- **Endurance rides:** aerobic decoupling and efficiency factor.
- **W′bal over the ride**, with each match marked.
- **Durability for that ride.**
- **Readiness on that day** (from 5) beside the ride.

### 8. Season planning
Status (2026-11-30): merged in `main` (all items below).

- **Goal events** with a priority (A, B or C) and a date.
- **Phases** (base, build, peak, taper) shown on the calendar.
- ~~**A ramp-rate warning** when fitness climbs more than about 5–8 points a week.~~ Done (on the Form card).
- **The form forecast aimed at race day**, with the taper's effect.

### 9. Ride page tools
- **Power match:** ERG steered by the pedal or crank power meter instead of the trainer's reading.
- **Fuelling:** grams of carbohydrate per hour estimated from the work done, with reminders at a set interval.
- **During the ride:** a lap button, and audio cues before interval changes.
- **Built-in tests:** ~~ramp, 3 + 12 min and sprint~~ done 2026-11-24 (with 20 min and 2 × 8 min): a result screen offers the CP and W′ or FTP; zones follow the FTP.
- ~~**Trainer calibration reminders.**~~ Done 2026-11-30: per trainer, count rides since the last spin-down, remind on connect (default on for Flux, Flow, Vortex, KICKR…; off for self-calibrating ones like the Neo).

### 10. Insights
Status (2026-11-30): merged in `main` (all items below).

- **Intensity distribution:** low, threshold and high intensity per block.
- **Compliance:** sessions done, and done as prescribed.
- **Trends:** weight and W/kg, efficiency factor, the power curve season against season.
- **A weekly summary** of what changed.

### 11. Coach
Status (2026-12-01): merged in `main`, as sharing that each athlete controls, plus coach accounts (no Ride page; the server refuses rides, connections, AI keys and sharing from them) with an athlete picker (works alone, for families, clubs and paid coaches on the same server). Comments are one thread per day. Not included: linking separate Soigneur servers.

- A coach role on the account server. Coaches see their athletes' calendars and rides, plan sessions for them, and comment on rides.

### 12. Independence: identity and our own engine
Status (2026-12-01): 12a done; the engine was rewritten clean-room under the MIT licence on 2026-11-27 (Bluetooth, ANT+ over WebUSB, own FIT codec), so the upstream measurements below are history. What is left of 12b is hardening: parser tests for each service (only 5 Bluetooth tests today), a connection log, the packet recorder for fixtures, Wahoo legacy and Zwift Click as add-ons, and the session on the rider's own Tacx trainer.


Measured on 2026-11-23 against upstream (dvmarinoff/Auuki, last commit 2026-11-07):

- **Overall:** 74 % of the code lines are still upstream's. Nearly all of that is the engine:
  - the FIT format (11,851 lines, 100 %)
  - Bluetooth trainers and sensors (99 %)
  - ANT+ (100 %)
  - models and storage (97 %)
- **Ours:** the interface, the styles (0 % upstream), the account server (0 %) and the Training page.
- **The 50 failing tests** are upstream's own engine tests (Bluetooth, FIT, storage, helpers).
- **There is no git link to upstream:** the history starts with one import commit.

The rider rides a **Tacx trainer with Garmin sensors** and has an ANT+ stick, but prefers Bluetooth.

- **12a: Identity.**
  - The new name is **Soigneur Studio** (chosen by the rider on 2026-11-23; technical name `soigneur-studio`, short name "Soigneur"). "Studio" is the same word in English, French, Dutch, German and Italian; the rider lives in France and wanted an international name.
  - The manifest, icon, About and privacy pages carry the new name.
  - The README rewritten as this project's own, with a "based on Auuki by dvmarinoff" credit and a NOTICE file.
  - The AGPL licence and upstream's copyright notice stay.
  - The 50 failing engine tests are fixed or removed.
  - A git host for the repository, at the rider's choice.
- **12b: Our own Bluetooth layer**, behind one interface: connect, stream power, cadence and heart rate, set ERG, resistance or slope, reconnect.
  - **Services:** FTMS, which Tacx smart trainers support; heart rate, power and speed/cadence, which Garmin sensors use.
  - **Fallback:** upstream's FE-C over Bluetooth stays as the fallback for older Tacx firmware.
  - **Stability is the goal:** reconnecting after dropouts, and a connection log.
  - **Testing:** a packet recorder turns the rider's real devices into test fixtures; the final check is a session on the rider's own trainer.
  - **Tests to write:** upstream's power and speed/cadence parser tests were removed in 12a (written for an older API); 12b writes new ones for those services.
- **Device coverage, checked against the code (2026-11-24),** from the rider's list of devices, protocols and developer docs:

  | Device / protocol | In Soigneur today | In 12b |
  |---|---|---|
  | Bluetooth standard: FTMS (trainer control), Cycling Power, CSC, Heart Rate (+ Battery, Device Info) | all, incl. ERG and resistance through FTMS | the core: rebuilt first |
  | Tacx (the rider's trainer) | FTMS, and FE-C over Bluetooth | FTMS in the core; FE-C over Bluetooth as an add-on |
  | Garmin HR strap (the rider's) | standard HR over Bluetooth | core (HR carries RR intervals, for a morning HRV measurement later) |
  | Elite, Saris, Wattbike, Magene…; power meters (Quarq, Assioma, Stages, 4iiii, Rotor) | through FTMS and Cycling Power | core |
  | Wahoo legacy trainer protocol | yes | add-on |
  | Zwift Click / Ride (proprietary shifting) | code present (`obc`), untested | add-on, tested with a device first |
  | CORE body temperature, Moxy SmO2 | yes, over Bluetooth | add-ons |
  | ANT+ (USB stick) | FE-C and HR only; no Bike Power or Speed & Cadence | stays upstream's (12d); power and speed/cadence only if the rider rides with the stick |
  | Polar PMD (raw ECG / HRV) | no | not needed: standard HR gives RR intervals |
  | Running: foot pods and Stryd (RSC 0x1814; Stryd's power through the Cycling Power service), treadmills (FTMS Treadmill Data, speed and incline control) | no | not in 12b; the layer is built so these fit as services later (subproject 13) |

  Note on the list: "Garmin cloud APIs need a business partner application" is true of the partner Health API; the Personal API (since October 2026, own key, personal use) is what Soigneur uses.
- **12c: FIT.** Noted in 12a: every exported record carries latitude/longitude 0,0 and zero values for absent sensors (altitude, grade, Moxy, core temperature) instead of FIT's "invalid" value; some apps may place the ride off the coast of Africa. Exports are otherwise valid (checked with an independent decoder). Garmin's official FIT JavaScript SDK (reads and writes FIT) is **ruled out**. Its FIT Protocol License §2(d) forbids distributing it under a licence that requires source disclosure or the right to modify, which AGPL does. MIT alternatives (fit-file-parser) carry Garmin's profile tables too. So upstream's FIT code stays for now, later trimmed to the messages we use.
- **12d: ANT+ stays upstream's,** as a backup for the rider's stick, with no development. Garmin's ANT+ terms limit sharing the network key.

After 12b, upstream's share drops to roughly 30–35 %.

Other projects looked at:
- **Browser apps:** Bfree, workin, dundring trainer, Flux. They mostly speak FTMS only.
- **Native apps:** Ewoc, IndoorCyclingApp, QZ (GPL-3, a bridge app), Incyclist.
- **Libraries:**
  - `incyclist-devices` lists no licence and is Node/Electron-only.
  - `incyclist-ant-plus` is MIT but Node-only.
  - `pycycling` is Python.

None is a better browser engine than the current one.

### 13. Running
Status (2026-12-01): **13a (outdoor runs) merged in `main`:** the activity page knows a run (pace, GAP, NGP, rTSS, splits per km, running dynamics, pace:HR decoupling, pace for intervals and climbs, chart along pace), a running threshold pace (Settings, with an estimate from heart rate against GAP), pace-based load before heart rate, a Running card on Progress (weekly km, best 1/5/10 km and half), glossary entries and the AI coach's run block. Still to come: 13b indoor running (treadmill FTMS, foot pods, Stryd, run workouts), only if the rider runs indoors.

- **Why:** the rider also runs; Garmin already brings the runs in, and load, readiness and heart-rate zones (with the running threshold) already count them.
- **Outdoor runs, analysed:** pace and grade-adjusted pace, cadence, stride length, ground contact time and vertical oscillation (where the watch or HRM-Pro records them), running power (Stryd or Garmin), heart-rate zones from the running threshold, splits per km and laps, decoupling of pace against heart rate. The ride page (subproject 7) becomes an activity page that knows the sport.
- **Running load:** pace-based load (rTSS from threshold pace) next to the heart-rate load already used; a running threshold pace and power in the rider model (6).
- **Indoor treadmill running:** a Run page like the Ride page: speed, pace, incline, distance, heart rate, cadence and running power; structured run workouts that set the treadmill's speed and incline.
- **Sensors (on the 12b layer):**
  - treadmills through **FTMS** (Treadmill Data; the control point sets target speed and incline);
  - foot pods through **Running Speed and Cadence** (RSC, 0x1814): speed, cadence, stride, distance;
  - **Stryd**: RSC plus running power (through the Cycling Power service, with Stryd's extensions);
  - heart-rate straps as today (Garmin HRM-Pro running dynamics are ANT+ only; over Bluetooth it gives heart rate, and pace/cadence where it offers RSC).
- **Order:** after 12b (the Bluetooth layer); outdoor run analysis can come earlier, since Garmin's files already hold the data.

## Why this order

- **3b first:** it's built and only needs the live check.
- **Garmin next:** it secures the history source that intervals.icu is likely to lose, and brings in the health data readiness needs. Its spike needs the rider's key, like the intervals.icu check, so both can happen in one session.
- **Readiness right after Garmin:** it's mostly presentation on top of 4's data, and it's what you notice every morning.
- **The model before ride analysis:** ride analysis is much better with fitted CP and W′ behind it.
- **The rest by value:** season planning builds on the form forecast. Ride-page tools and insights are independent and can move up whenever wanted. Coach is last; it only matters once someone else uses the app.

## Open questions for the rider

- Do you have a Garmin watch that records HRV overnight? Most recent Forerunner, Fenix, Epix and Venu models do.
- Is the server for you alone, or also for family members with their own Garmin accounts? This matters for the terms note.
- Do your rides reach intervals.icu from Garmin today? If so, 4 replaces that path.
