DAFT.fit roadmap: from training log to training tool

Date: 2026-11-23 (updated 2026-12-25)
Status: proposal. Each subproject gets its own spec (brainstorm, written spec, plan) when it starts.

Status at a glance (main at 62dde12, 2026-12-25)

The new Kotlin app in `kmp/` replaced the old Android and desktop apps on `main` on 2026-12-24 and carries every phase below. "Checks open" means built and tested automatically, with no record of it working in the new app on real devices.

| Phase | Status | Where |
| --- | --- | --- |
| 1: local-first storage | Done | 5eab5f3, 06eefc7 |
| 2: no server | Done | 602603e–d5a1cf7 (merge b77fdc4) |
| 3: phone pairing v2 | Done | 4a4e3da–529bd83 (merge 8b560c1) |
| 4: .fit files for paired computers | Done | 6ec4b97–54d2088 |
| 5: Garmin and intervals.icu connectors | Done | PR #3 (ad42cea), [spec](spec-phase-5-connectors.md) |
| 6: Bluetooth and trainer hardening | Done; checks open (trainer session) | PR #3 (ad42cea), [spec](spec-phase-6-ble-hardening.md) |
| 7: two-way sync with scoped permissions | Done; checks open (Wi-Fi, hotspot, Tailscale) | PR #3 (ad42cea), [spec](spec-phase-7-local-relay-sync.md) |
| daft-mcp: local AI coach | Done | PR #3 (ad42cea), [spec](spec-mcp-coach-local-first.md) |
| 8: outdoor running, shoes, field polish | Done; checks open | PR #2 (705ff76), PR #3, [spec](spec-phase-8-running-field.md) |
| 9a: decentralized sharing | Done; checks open (second rider) | PR #5 (589de93), [spec](spec-phase-9-sharing.md) |
| 9b: clubs, challenges, Trophy Case | Done | PR #6 (12290a6), [spec](spec-phase-9-challenges-quests.md) |
| Branding | Done | PR #7, [spec](spec-branding.md) |
| 8c: bike gear tracker | Done; the service reminder at ride start is not in the new app | PR #11 (c47c037), [spec](spec-cycling-gear.md) |
| 8b: indoor and outdoor running | Done (PR #102; hold Play to pick the activity, PR #103): activity selector, run recording, treadmill (FTMS), foot pods and Stryd, pace tile; not yet checked on real hardware. Missing: a run workout library, a run editor and planning. A treadmill run in the new app records no climb from its incline | [spec](spec-phase-8b-indoor-running.md) |
| 9c: Circle Live Beacon | Done (PR #104, coach mode PR #105); checked live outdoors on 2026-12-15, with the screen off still to check: encrypted live updates to one circle on the rider's relays, privacy zones, start trim and circle switches applied live; started from the Play hold menu, red badges on Play and the You pill while live; Live Now card on Feed; pin and notify per circle. Not yet: starting from a computer without the rider key | [spec](spec-live-beacon.md) |
| Notifications and background work | Done (PRs #118–#120): notifications for circles (posts, comments, mentions, changed group rides), workouts, challenges and syncs, each switchable; every ride keeps running with the screen off (ride service); sync, circles, challenge evaluation and backups run by themselves, also with the app closed (periodic background check on Android). Not built: instant push without a server of our own (UnifiedPush or ntfy) | PRs #118–#120 |
| Audit hardening | Done: CRIT-01–03, HIGH-01–10, MED-01–10, LOW-01–03 (security, storage, lifecycle, performance, strict TS and lint, multi-locale visual CI) | PRs #86–#101 (b8a512d–2edaaca) |
| Encrypted backup | Done, also restores FTP, weight and theme; restore on another device still to check | PR #21, PR #161, [spec](spec-encrypted-backup.md) |
| New app (Kotlin, Android and Linux) | On `main` since 2026-12-24; checks open | PRs #153–#165 |
| Release 0.3.0 | Files and notes ready, not published on GitHub yet; the developer guide (PR #167) merges after it | PR #165 |
| Tile editing by holding and dragging | Built, waiting for a phone test and merge | PR #168 |
| Totals, rider profiles, coach view | Built, waiting for a phone test and merge | PR #169 |
| COROS, Polar, Wahoo, Hammerhead, Health Connect | Built, waiting for a phone test and merge; not tried with real accounts | PR #170 |
| Run workouts | Plan proposed, waiting for approval | |
| Windows version of the new app | In progress since 2026-12-25 | |

Next up, in order:

1. Publish 0.3.0, then merge PR #167 and delete the merged branches.
2. Test PRs #168, #169 and #170 on a phone and merge them.
3. Run workouts: pace targets, steps by distance or time, a library, an editor, voice cues in pace, planning, and the treadmill climb fix.
4. Windows version of the new app, side by side with 3.
5. Checks on real hardware: phone, trainer, treadmill and foot pod, phone with computer, second rider, real accounts.

Later, no order agreed: the service reminder at ride start; printing a QR code, a full-screen map for segments and the whole ride drawn faintly under a cropped segment; asking for the local network permission on Android 17 for a relay or file server on the rider's own network; starting a Live Beacon from a computer without the rider key; instant push without a server of our own.

Where we are (updated 2026-12-05): local-first

Between 2026-12-04 and 2026-12-05 the app became local-first: everything lives on the rider's own devices, and there is no account server.

Phase 1: local-first storage. The rider's data is stored on the device (5eab5f3); the rider's identity key is sealed at rest (06eefc7).

Phase 2: no server (602603e–d5a1cf7). The account server is gone, and with it everything that ran through it:

account sync and sign-in, and the server address setting;

coaching and sharing (subproject 11), and ride notes;

the AI coach (MCP) and its access tokens;

the server-backed intervals.icu sync (3b) and Garmin connection (4): rides and health data they brought in earlier stay on the device (returning as client-side, zero-server connectors in Phase 5);

ride files kept by the server (7).

Profile, Backup & Recover Account and the riders on this device stay.

Phase 3: phone pairing (4a4e3da–529bd83). A computer gets a read-only copy of the rider's data from their phone; the rider's account key never leaves the phone.

Pairing v2: a QR code or link, the same 6-digit code on both screens, Allow on the phone, an encrypted channel (X25519, HKDF-SHA256, AES-256-GCM, Schnorr signatures).

The desktop app connects pinned to the phone's certificate (electron/pairing-transport.cjs).

Android PhoneLink: a WSS server with a key held in the Android Keystore, on the private Wi-Fi or hotspot address only, one computer at a time.

Read-only sync of rides, workouts, plan, ratings and the profile (FTP, weight, threshold heart rate), in parts, with deletions.

The old v1 QR login, which copied the rider's key, is removed.

Phase 4: full ride files (.fit) for paired computers (built on phase-4-fit-sync: 6ec4b97–54d2088).

The phone streams missing .fit files in 512 KiB chunks over the pinned pairing v2 WSS channel (16 MiB cap per file, verified by SHA-256).

Files are stored read-only in daftfit-replica on the computer, purged when deleted on the phone, and read by the existing second-by-second ride analysis (#ride=<id>).

Remaining follow-ups: list phone-synced rides directly on the desktop Training screen (so opening them does not rely on #ride=<id> links) and complete the live device APK check.

Deferred from Phase 3:

Check ACCESS_LOCAL_NETWORK on an Android 17 (API 37+) device (declared in every build since December 2026, but not seen working there yet).

A live pairing over the phone's own hotspot with airplane mode on.

Pairing from a web browser (a WebRTC prototype first): host firewalls and browsers hiding local addresses behind .local names block it today.

Optional: keep the sync position when the same phone pairs again (today every copy starts from 0: correct, but it sends everything).

Not built from the original Phase 3 scope:

the phone hosting a local Nostr relay (Phase 7 does this with signed changes, without a relay database);

full delegation with permissions and revocation (built in Phase 7).

Next: Phases 5–9 below.

Proposed next: Phases 5–9 (2026-12-05)

Status: proposal. Each phase gets its own spec (brainstorm, written spec, plan) when it starts.

Phase 5: local-first Garmin and intervals.icu connectors (client-side, no server). Restore the Garmin Personal API (activities, .fit files and daily wellness: HRV, resting HR, sleep, Body Battery, stress, weight) and intervals.icu (ride history, wellness and workout/plan sync) directly on the rider's device without a central account server:

API keys and tokens stay strictly on the device (native OS Keychain/Keystore on mobile, sealed local storage on desktop); no central server or operator proxy.

Reuse the 80% overlap / external-ID deduplication rule so rides from .fit files, Garmin, or intervals.icu never duplicate, and keep synced external items isolated from phone-replica deletion tombstones.

Include the Personal API terms note on personal-use keys and handle token refresh, rate limits, and missing/expired keys gracefully offline.

Phase 6: Bluetooth and Tacx trainer hardening (subproject 12b). Parser unit tests for FTMS, Cycling Power and Heart Rate; a connection log; a raw Bluetooth packet recorder for replaying sessions offline while debugging; and a live workout session on the rider's Tacx trainer.

Phase 7: two-way sync with scoped write permission. (Built 2026-12-07, live checks not done: [spec-phase-7-local-relay-sync.md](spec-phase-7-local-relay-sync.md).) The phone serves its paired computers itself, with Nostr sign-in and signed changes over the pinned connection, not a full relay database. Each device gets explicit permissions that the rider can revoke. A paired computer can then send structured workouts, plan changes and ride ratings back to the phone. The rider's root key (nsec) never leaves the phone.

daft-mcp (built 2026-12-07 for the desktop app's own data, and since Phase 7 a paired phone's): local-first AI coach MCP server. An AI app on the rider's computer reads rides, form, health and plan, and can plan workouts when the rider allows it, through a local connection to the desktop app. It shares Phase 7's scoped write permission: named grants the rider can revoke (read, with health and plan as separate options), which never reach the nsec or connector keys and can't delete rides or change FTP, settings or connections. DAFT.fit checks every plan before it is stored. Set up: [AI coach](../mcp-coach.md). Spec: [spec-mcp-coach-local-first.md](spec-mcp-coach-local-first.md).

Phase 8: outdoor running, shoes and field polish, plus the deferred Phase 3 checks. Spec: [spec-phase-8-running-field.md](spec-phase-8-running-field.md). GAP without altitude spikes, curves of pace, GAP and running power, critical speed and D′ on the upper envelope, running CP shown next to them (load stays on pace), shoe mileage synced with the phone, running splits per km or mile, and daylight contrast on the phone. Check ACCESS_LOCAL_NETWORK on an Android 17 (API 37+) device (declared in every build since December 2026, but not seen working there yet). Run the live airplane-mode hotspot pairing. Keep the sync position when the same phone pairs again.

Branding (reworked 2026-12-07 to DJ's brief; after Phase 8, before Phase 8b): logo, theme, type and icons. Spec: [spec-branding.md](spec-branding.md), source art: [daft-logos-2026-12-07.pdf](assets/branding/daft-logos-2026-12-07.pdf). Four batches: (1) SVG lockups and `df` mark from the PDF, favicons, PWA, Electron `.ico`/`.icns` and Android adaptive, themed and splash icons; (2) Lexend Deca (black, bold, medium, regular, light), Barlow Condensed with tabular figures for live and dense numbers, JetBrains Mono for codes, all bundled offline, and a default palette from the logo (`#0099CC` accent, teal, orange and red dots as good, warn and danger, on charcoal) in dark, light and outdoor modes; (3) every icon moved to Material Symbols Rounded in one offline SVG sprite; (4) visual sweep in en, fr and nl at 1280 and 412 px, Android emulator check, full test run. Done 2026-12-07 (PR #7): all four batches built with DJ's picks (other palettes kept, offline SVG sprite, manual outdoor toggle, custom trainer and treadmill glyphs). Still open: emulator check of the launcher icon, themed icon and splash.

Phase 8b: indoor running (subproject 13b), moved out of Phase 8 on 2026-12-07: treadmill FTMS control (speed and incline), Running Speed and Cadence (0x1814) foot pods, Stryd running power, and structured run workouts.

Phase 8c: bike gear tracker (proposed 2026-12-07, after Phase 8b). Spec: [spec-cycling-gear.md](spec-cycling-gear.md). Phase 8's shoe tracker extended to bikes, still with no parts inventory: name, type (road, gravel, mountain bike, indoor), start date and km already ridden, one default for outdoor and one for indoor rides, distance and moving time from merged rides (each counted once), the rider's choice of bike on any ride, one optional service interval with a one-tap Log service, and Retire bike. Synced with the phone as a Phase 7 collection; read only for the AI coach.

Phase 9: decentralized sharing and bring-your-own storage. Bring back the public feed and private peer-to-peer / small-group sharing, plus connectors for the rider's own external Blossom and Nostr relays, built on the local-first encrypted identity and sync engine. (Spec, approved 2026-12-07: [spec-phase-9-sharing.md](spec-phase-9-sharing.md); 9a sharing first, 9b challenges after.)

Encrypted-by-default sharing primitives: Pairwise and circle sharing use NIP-44 / NIP-17 encrypted envelopes and symmetric content keys wrapped per approved recipient (or MLS epochs via NIP-EE for dynamic groups), with encrypted .fit blobs on Blossom and automatic key rotation when a peer is removed.

User privacy & sharing controls: Settings toggles for default visibility (Private / Training Circle / Public Feed), a Require mutual approval gate (two-way invite handshake before adding a peer to the key-wrapping list), optional relay/Blossom allowlisting (NIP-42 / Blossom kind 24242 auth), and per-circle category switches (power/HR, GPS route, wellness/HRV, plan edits).

Phase 9c: Circle Live Beacon (proposed 2026-12-07, after 9b). Spec: [spec-live-beacon.md](spec-live-beacon.md). Live tracking for one chosen training circle with no server: NIP-44 encrypted updates from the circle's current epoch key, published to the rider's own relays as replaceable kind 30078 events every 15 to 30 s (slower on low battery or in the background), never replaying a point older than 60 s, cleared with an ended update when the ride stops. Privacy zones, start trim and the circle's GPS and power switches apply live. Share Live Beacon toggle, Live with <Circle> pill, and a Live Now map and telemetry strip for members.

Simple Challenges, Adaptive Workout Quests & Opt-In Leaderboards: Opt-in catalogue using NIP-58 badge chains (kind 30009 / kind 8 / kind 10008) where workout execution quality unlocks calibrated next-stage workouts, paired with double-opt-in circle/public leaderboards and NIP-09 withdrawal (design: [spec-phase-9-challenges-quests.md](spec-phase-9-challenges-quests.md); full spec after 9a).

Garmin: what's possible now (researched 2026-11-23, adapted for local-first)

Garmin launched a Personal API in October 2026.

Getting a key: any Garmin Connect user creates a key on Garmin Connect Web (Settings, Personal API Key). It's free, needs no approval, and is shown once. It expires after 30 days, 90 days, 180 days or a year, and there is one key per user.

How it works:

The client device swaps the key for a 24-hour access token at personal.connectapi.garmin.com via native HTTP (Capacitor/Electron). There is no OAuth consent screen and no callback URL, so it works directly on a personal device without an internet-facing server.

It is pull only: the device asks for data, nothing is pushed to it.

It is read-only: it can't send workouts to the watch.

Garmin publishes an official Python client: github.com/garmin/connect-personal-api-python.

Data, as reported by third parties and not yet seen first-hand:

daily summaries

heart rate

HRV

sleep

Body Battery

stress

SpO2

weight

hydration and nutrition logs

activities, including the original activity file

Training readiness, training status, VO2max and acute/chronic load are reportedly not available. Some reports say proprietary fields may be stripped from FIT files sent through the API.

Terms:

"Not intended for commercial applications serving multiple end users". The key "may be used only by you", with tools you develop or operate for your own use.

Garmin may throttle or revoke keys.

Reading: running directly on your own phone or computer with your own key fits personal use cleanly. Each rider uses their own device and key, and the app should state this clearly where the key is entered.

Why it matters alongside intervals.icu: intervals.icu said in October 2026 that Garmin-sourced data through its API may become empty stubs. Pulling activities directly from Garmin removes that dependency, while the 80% overlap rule deduplicates rides arriving from multiple sources.

Unofficial libraries that log in with a username and password (garth, garminconnect) break regularly and are against Garmin's terms. We don't use them.

Sources:

DC Rainmaker, Oct 2026

appsforstrava.com, the Personal API key article (updated Nov 6, 2026)

aifitnessapi.com, on personal use

the5krunner, Oct 14, 2026

the intervals.icu forum, threads 609 and 132863

Historical baseline: before the local-first turn (2026-12-01)

The summary below records features built before Phases 1–3. Any parts that depended on the removed account server (multi-user sharing, server-hosted MCP tokens, server-side sync) are superseded by Phases 1–9 above.

Merged in main (client & engine foundations):

1+2: responsive UI and style system (CSS layers, z-index tokens, strict CSP, styled in-app confirmation dialog, top-layer toasts, ? shortcuts modal).

3a & 3b: Training page (form with CTL ramp-rate guardrail, calendar, plan, progress) and intervals.icu history + two-way plan sync (client connector returning in Phase 5).

4: Garmin Personal API health data and activities, plus unified load for every workout (power, HR, RPE, estimate) (client connector returning in Phase 5).

5: Readiness (daily verdict with reasons on Training; one-tap workout adjustment on take-care/rest mornings with Undo). Later: after-ride check-in, readiness beside rides in ride analysis, morning HRV with chest strap (DAFT.fit already records beat-to-beat intervals).

6 (first parts): Rider model (best power at 21 durations, fitted CP & W′ feeding W′bal, power profile, fitted curve, and weekly durability tracking after 1,000 / 2,000 / 3,000 kJ via summary v4; DAFT.fit rides are read back from their .fit). Later: CP & W′ trend, comparing with own best.

7: Ride analysis (chart, intervals and planned vs actual, decoupling, W′bal and matches, durability, best efforts, zones; phone-synced .fit files wired in Phase 4). Later: readiness beside the ride, maps, comparing rides.

8: Season planning (A/B/C goal events, Base/Build/Peak/Taper phases on the calendar, B-goal mini-tapers, race-day form forecast with taper guidance). Goal events don't sync with intervals.icu.

9: Built-in ride tests (ramp, 3 + 12 min, 20 min, 2 × 8 min, sprint) with result screen; power match, fuelling tile and reminders, lap shortcut and audio cues; spin-down reminder per trainer after N rides (Smart Trainer card; on by default for trainers that need it). Voice coach (browser speech, English): chattiness Off / Intervals / Plus recap / Plus during, five tones (Cheerleader → Roast), voice choice with preview. Later: running the spin-down from DAFT.fit (12b), more languages, an optional cloud voice.

10: Efficiency factor, aerobic decoupling, durability, readiness against rides, intensity distribution, plan compliance, weight & W/kg trend, power curve against the prior season, and the weekly summary on Training.

12a: Branding & identity evolution (from Soigneur Studio to DAFT.fit, with upstream credit to dvmarinoff/Auuki, NOTICE file, AGPL/MIT licensing, and passing test suite).

Charts & layout: All charts unified on uPlot (Training, Ride Analysis, and lazy-loaded LiveChart on Ride); adjustable tiles and swipeable Ride screens.

11 (superseded): server-era coach/club/family sharing; returns on top of encrypted local-first identity and external relays in Phase 9.

AI coach (MCP, superseded): server-era MCP tokens and tools; any future AI integration will run locally against on-device data.

Engineering: GitHub Actions CI (typecheck, build, Jest, test:daft, test:electron, and Android testDebugUnitTest), code-split chunks, and incremental TypeScript @ts-check.

Docs: Walkthrough with screenshots and screencast (docs/walkthrough/); user and developer guides with PDFs.

Look: Abricot Siena colour palette and line navigation icons.

12 (engine, first pass): Clean-room rewrite of the engine under the MIT licence (2026-11-27): our own Web Bluetooth layer (src/ble/: FTMS, Cycling Power, CSC, Heart Rate, FE-C, CORE, Moxy, battery; managed sessions with reconnect), WebUSB ANT+, and our own FIT codec (src/fit/) instead of Garmin's SDK; licence audit of the leftovers.

13a (outdoor runs): activity page run support (pace, GAP, NGP, rTSS, splits per km, running dynamics, pace:HR decoupling, pace for intervals and climbs, chart along pace), running threshold pace (Settings, with an estimate from heart rate against GAP), pace-based load before heart rate, Running card on Progress (weekly km, best 1/5/10 km and half), and glossary entries.

Technical notes on engine & FIT (from subprojects 12–13)

12b (Phase 6) Bluetooth hardening: keep FTMS, Cycling Power, CSC, and Heart Rate as the core behind one interface (connect, stream, ERG/resistance/slope, reconnect), with FE-C over Bluetooth, Wahoo legacy, Zwift Click (obc), CORE, and Moxy as add-ons; add parser tests, a connection log, a raw Bluetooth packet recorder for fixtures, and a live session on the rider's Tacx trainer.

12c FIT codec: every exported record currently carries latitude/longitude 0,0 and zero values for absent sensors instead of FIT's "invalid" sentinel; exports are otherwise valid. Garmin's official FIT JS SDK remains ruled out due to AGPL incompatibility; our clean-room codec in src/fit/ stays.

12d ANT+: stays as-is as a backup for the rider's USB stick, with no active feature development.

13b (Phase 8b) indoor running: treadmill FTMS control (speed and incline), Running Speed and Cadence (0x1814), Stryd running power, and structured run workouts.

Open questions for the rider

Do you want Phase 5 to configure Garmin and intervals.icu keys on both phone and desktop independently, or pull on one primary device and sync via Pairing v2 / Phase 7?

Do you have a Garmin watch that records HRV overnight (e.g., Forerunner, Fenix, Epix, or Venu) ready for the Phase 5 live API spike?

Do your rides currently reach intervals.icu from Garmin, so Phase 5 should verify the 80% overlap deduplication across both sources right away?