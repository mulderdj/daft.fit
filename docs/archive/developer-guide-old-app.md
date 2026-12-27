<!-- Archived 2026-12-24: describes the old app in src/, electron/ and android/, last released as 0.2.3. -->
# DAFT.fit: developer guide

> **Archived.** This describes the old web, Electron and Capacitor app, last released as 0.2.3. For the current app, see the [developer guide](../developer-guide.md).

This guide is for people who work on DAFT.fit's code. It explains how the app is built, where things live, how data flows, and how to build, test and deploy it. For what the app does from a rider's point of view, see the [user guide](https://github.com/mulderdj/daft.fit/blob/b678e99e97509558165f3fbc3a346ec7c02a6e01/docs/user-guide.md).

**Contents**

1. [Overview](#1-overview)
2. [Getting started](#2-getting-started)
3. [Repository layout](#3-repository-layout)
4. [Frontend architecture](#4-frontend-architecture)
5. [Devices: Bluetooth, ANT+ and GPS](#5-devices-bluetooth-ant-and-gps)
6. [Recording a ride and the FIT codec](#6-recording-a-ride-and-the-fit-codec)
7. [Workouts](#7-workouts)
8. [Training data and history](#8-training-data-and-history)
9. [Ride analysis](#9-ride-analysis)
10. [Layouts, tiles and pages](#10-layouts-tiles-and-pages)
11. [Storage and the rider's key](#11-storage-and-the-riders-key)
12. [Offline and the service worker](#12-offline-and-the-service-worker)
13. [Testing](#13-testing)
14. [Build and deployment](#14-build-and-deployment)
15. [Conventions](#15-conventions)
16. [Recipes](#16-recipes)

---

## 1. Overview

```
 Browser (Chrome/Edge, PWA), Android app (Capacitor), desktop app (Electron)
 ┌──────────────────────────────────────────┐
 │ Vite-built app (vanilla JS, custom        │        optional, per rider
 │ elements, uPlot)                          │      ┌──────────────────────┐
 │ Web Bluetooth ─ trainer, HR, power, …     │ wss: │ Nostr relays         │
 │ WebUSB ─ ANT+ stick                       │─────▶│ Blossom servers      │
 │ Geolocation ─ outdoor GPS                 │ https└──────────────────────┘
 │ IndexedDB + localStorage (+ Preferences)  │
 │ the rider's key: Keystore / safeStorage / │
 │   WebCrypto-sealed                        │
 │ Service worker (offline)                  │
 └──────────────────────────────────────────┘
 Docker (optional): Caddy serves dist/ over HTTPS, no rider data
```

![The Ride page: tiles from tiles.js, the live chart and the workout graph](../img/old-app/ride-desktop.png)
*The Ride page: tiles from tiles.js, the live chart and the workout graph*

- **Frontend.** Plain JavaScript (ES modules, partly `// @ts-check`) with custom elements. There is no framework. Charts use [uPlot](https://github.com/leeoniya/uPlot). Vite 8 (rolldown) builds it.
- **Local-first.** The device is the only source of truth. There is no account server: a rider's account is a Nostr key kept on the device (`src/daft-backend/`), backed up and recovered as NIP-49 `ncryptsec1…` text.
- The project began as a fork of [Auuki](https://github.com/dvmarinoff/Auuki). Some names still say `auuki` (localStorage keys, the default rider, the `auukiRideId` field, the old `auuki.db`). Keep them: changing them would orphan existing data.

## 2. Getting started

Requirements: Node ≥ 22.18, and Chrome or Edge for Web Bluetooth.

```sh
npm install
npm start               # Vite dev server on http://localhost:1234
```

| Command | Does |
|---|---|
| `npm start` | Vite dev server, port 1234 |
| `npm run starttls` | The same over HTTPS (`VITE_HTTPS=1`), for testing Bluetooth from another device |
| `npm run build` | Production build into `dist/` (also emits `sw.js` and the manifest) |
| `npm run preview` | Serves `dist/` |
| `npm test` | Jest (frontend and shared logic) |
| `npm run test:daft` | `node --test` (via tsx) over the daft.fit backend spec |
| `npm run typecheck` | `tsc --noEmit` over the files listed in `tsconfig.json` |
| `npm run check:visual` | Playwright check of every page at phone, tablet and desktop sizes, in both themes |

**Development flags** (dev server only; they are never in production builds):

- `?simulate`: a simulated rider feeds power, cadence, speed and heart rate. It follows the ERG target (`src/dev/simulator.js`).
- `?simulate&history`: also seeds 4 months of generated rides, runs and a plan (`src/dev/history-seed.js`).

## 3. Repository layout

```
src/                     the app (Vite root)
  index.html             every page's markup; custom elements fill it in
  index.js               boot: imports db, views, devices, starts subsystems
  db.js                  the central state and its xf handlers
  functions.js           xf event bus and small helpers
  models/                state models: validation, defaults, persistence, FIT encode
  ble/  ant/  gps.js     devices: Web Bluetooth, WebUSB ANT+, geolocation
  watch.js               the ride clock, laps, workout stepping
  fit/                   our own FIT codec (encode/decode, activity, course)
  workouts/              built-in library (workouts.js), parsers (formats.js, zwo.js)
  analytics.js           live session statistics (zones, NP, W′bal, best efforts)
  analysis/              whole-ride analysis: intervals, planned vs actual, insights
  training/              history, summaries, load, form, plan, readiness, rider model
  daft-backend/          the rider's daft.fit account: Nostr key, backup, relays, Blossom
  daft-protocol/  daft-adapters/   the daft.fit protocol and its storage/network adapters
  platform/              web / Android / desktop patches (Bluetooth, Preferences, …)
  layout/                tiles and screen layouts (tiles.js) and their store
  views/                 custom elements (pages, tiles, cards, dialogs, charts)
  voice-coach/           spoken coaching: rules, phrases, speech synthesis
  storage/               IndexedDB and localStorage wrappers, durable.js, key-vault.js
  tests/                 built-in fitness tests (Ramp, 3 + 12, …) and their results
  dev/                   simulator and history seed (dev server only)
  css/                   design tokens, base, components, one file per page
  sw.js                  service worker (template; filled in at build time)
android/  electron/        the Capacitor app (KeyVaultPlugin.java) and the Electron app
test/                    Jest tests, mirroring src/; test/visual/ is the Playwright check
docs/                    these guides
Dockerfile  Caddyfile  docker-compose.yml  .dockerignore
```

## 4. Frontend architecture

### Boot

`src/index.js` imports `db.js` (state), `views/views.js` (registers every custom element), the device modules, `watch.js` and `course.js`. It then starts the background subsystems (`startPowerMatch`, `startFuelling`, `startSpinDown`, `startVoiceCoach`), registers the service worker (production only; on the dev server it unregisters any old one), and dispatches `app:start`.

### The xf event bus

Everything talks through `xf` (`src/functions.js`, `createEventBus`). It is a thin wrapper around `CustomEvent` on a shared `EventTarget`:

| Call | Use |
|---|---|
| `xf.dispatch(type, payload)` | Fire an event |
| `xf.sub(type, handler, {signal})` | Subscribe; the handler gets the payload. Pass an `AbortSignal` to unsubscribe |
| `xf.reg(type, (payload, db) => …)` | Register a handler that changes state in `db` |
| `xf.create(obj)` | Wrap a state object so that setting `obj.key` dispatches `db:key` |

The naming scheme is:

- `ui:*` for user intent (`ui:mode-set`, `ui:watchStart`, `ui:page-set`).
- Device events, such as power and heart-rate readings.
- `db:*` for state changes that views subscribe to (`db:power`, `db:power3s`, `db:page`).
- Domain events, such as `workout:started`, `ride:open`, `layouts:changed` and `training:changed`.

### State: `db.js` and `models/`

`db.js` holds the live state: telemetry, the virtual physics state, targets, mode, the watch, the workout, the session and settings. It registers the `xf.reg` handlers that turn device and UI events into state changes.

`models/models.js` defines one model per value. A model has a default, validation, persistence (localStorage or IndexedDB) and helpers. Examples are `power`, `heartRate`, `ftp`, `weight`, `sources` (the device's settings) and `workout`. The models also encode the finished ride into a FIT file (see [section 6](#6-recording-a-ride-and-the-fit-codec)).

### Riders

`src/riders.js` keeps a registry of riders on the device. Each rider has their own localStorage keys and their own IndexedDB database. The first rider, `default`, uses Auuki's original keys. Each rider has their own daft.fit key (see [section 11](#11-storage-and-the-riders-key)). Switching riders reloads the page so that every model starts from that rider's data.

### Views

Every UI part is a custom element in `src/views/`:

- **Elements.** Each one renders with `innerHTML` and template strings, escapes user text with `esc()` from `views/training/format.js`, and subscribes in `connectedCallback` with an `AbortController` that it aborts in `disconnectedCallback`.
- **Data in.** Elements take data through a `data` setter (`el.data = {…}`).
- **Events out.** They report through DOM `CustomEvent`s (for example `interval-zoom` and `ride-chart:pick`) or through `xf`.
- **Pages.** These are `div.page[page=…]` blocks in `index.html`, switched by `ui:page-set`. The Feed, Plan and Progress views are all `<training-page view="feed|plan|progress">`. Ride analysis is `<ride-page>` (page `analysis`, link `#ride=<id>`).

### CSS

`src/css/`:

- `tokens.css`: every colour, size and font, for dark and light.
- `base.css`: the page shell and bottom bar.
- `components.css`: buttons, cards, tiles, tabs, fields, dialogs and the workout graph.
- One file per page: `ride.css`, `training.css`, `analysis.css`, `workouts.css`, `settings.css`, `rider-menu.css`.

Page files only arrange components and use tokens. Tiles size their text with container query units (`cqi`/`cqb`). The Material You palette comes from `@material/material-color-utilities`.

## 5. Devices: Bluetooth, ANT+ and GPS

- `src/ble/web-ble.js` wraps Web Bluetooth.
- `src/ble/devices.js` manages connections per role (trainer, power meter, heart rate, speed/cadence, Moxy, CORE).
- `src/ble/protocols/` has one parser and control module per GATT service: `ftms.js` (Fitness Machine), `fec.js` (Tacx FE-C over BLE), `cps.js` (cycling power), `csc.js` (speed/cadence), `heart-rate.js`, `moxy.js`, `core-temp.js`, `battery.js`.
- `src/ble/obc/` handles OpenBikeControl buttons.
- `src/ant/devices.js` provides ANT+ FE-C and sensors through `web-ant-plus` over WebUSB.
- `src/gps.js` records position for outdoor rides. `src/physics.js` computes virtual speed and distance from power and slope.

**Control modes** (`ControlMode` in `ble/enums.js`) are ERG, resistance and sim (slope). `power-match.js` corrects the trainer's ERG target so that an external power meter reads the target. It does this without changing `db.powerTarget`.

**Saved sensors.** Each rider's saved sensors are stored per rider. They reconnect at startup when Chrome's persistent permissions backend is enabled.

## 6. Recording a ride and the FIT codec

`src/watch.js` runs the ride clock. It handles laps, steps through the workout's intervals, auto start and auto pause, and dispatches `workout:started` (which sets `db.workoutRan`). Each second the samples go into the session (persisted in IndexedDB, so a reload restores it) and into `analytics.js` `SessionStats` for the live statistics.

On save, `models.js` encodes the ride with `localActivity.encode()` (`src/fit/local-activity.js`):

- **What's written:** the records, laps, session and activity messages.
- **The workout:** written only if a workout actually ran (`workout: dbState.workoutRan ? dbState.workout : null`), as `workout` and `workout_step` messages.
  - Power targets are stored as `custom_target_value = watts + 1000`.
  - A ramp interval becomes one step with a start and an end power. Its intensity is `warmup` if the power rises and `cooldown` if it falls, which encodes the ramp's direction.
- **Where it goes:** the device keeps the `.fit` in the `activity` store and a summary in `rideSummaries`.

**The codec** (`src/fit/`) is our own, written from the FIT protocol:

| File | Role |
|---|---|
| `codec.js` | Low level: CRC16, integrity check, `readFit`, `FitWriter` |
| `profile.js` | Message numbers, field definitions, FIT epoch |
| `decoder.js` | `FITjs.decode` / `decodeFit` into plain objects |
| `local-activity.js` | Writes a recorded ride |
| `local-course.js` | Reads `.fit` courses (routes with gradient) |

`src/training/fit-records.js` (`readRide`) turns a decoded file into 1-second samples (`null` = missing), pauses, laps and the ridden workout. For the workout, `workoutOf()` rebuilds the intervals and slices ramps into 10-second steps. `test/fit/codec.test.js` covers the round trip.

## 7. Workouts

- `src/workouts/workouts.js` is the built-in library: about 22 ZWO-style workouts named after French pastries, sorted by category (Recovery, Endurance, Sweet Spot, Threshold, Over-Unders, VO2max, Anaerobic, Sprint, Strength). Targets are a fraction of FTP. `test/workouts/workouts.test.js` checks the count and categories.
- `src/workouts/zwo.js` parses ZWO into the internal workout `{id, meta: {name, category, description}, intervals: [{duration, steps: [{duration, power, …}]}]}`.
- `src/workouts/formats.js` parses `.erg`, `.mrc` and intervals.icu text. It dispatches on the file extension.
- `src/tests/` holds the built-in fitness tests (3 + 12 min, Ramp, 20 min, 2 × 8 min, Sprint), their wiring and the result logic (CP/W′ fit, FTP).
- Imported workouts are stored per rider on the device.

## 8. Training data and history

`src/training/` holds all the long-term logic. Most modules are pure, take plain data and are tested in `test/training/`.

| Module | Role |
|---|---|
| `history.js` | IndexedDB stores `rideSummaries`, `plan`, `externalRides`, `hiddenRides`, `rideRatings`; backfill from `.fit` |
| `summary.js` | One ride's summary (TSS, IF, NP, zones, decoupling, durability, …) |
| `merge.js` | Own rides plus external ones without duplicates. An outside ride is dropped if it is our own upload (`auukiRideId`) or overlaps a kept ride by ≥ 80 %. Preference: own, Garmin, imported `.fit`, intervals.icu |
| `load.js`, `load-sources.js` | TSS per activity: power → HR (per-sport LTHR) → RPE → estimate |
| `progress.js` | Weekly volume, power curve (`bests`, `envelope`), FTP estimate, zones |
| `rider-model.js` | `meanMaximal`, CP/W′ fit from 2–20 min efforts (90 days), power profile |
| `readiness.js`, `readiness-source.js` | Daily *ready / take-care / rest* from wellness and form; easier/swap/move helpers |
| `plan.js`, `season.js` | Plan entries, goal events, phases (base, build, peak, taper) |
| `wellness.js` | Health series (brought in from Garmin by earlier versions) |
| `ride-preview.js` | Down-sampled plot (power, else altitude, else HR, else speed) and track for feed thumbnails |
| `fit-import.js` | The *Import .fit files* flow |
| `wiring.js` | Connects all of the above to `xf` and the views |

**Ride summaries are never trimmed**, unlike `.fit` files on the device. External rides are imported `.fit` files (`saveImported`), plus whatever an earlier version brought in from Garmin or intervals.icu; only rides with a `.fit` on the device can be opened in full.

## 9. Ride analysis

`<ride-page>` (`src/views/analysis/ride-page.js`) opens a ride in these steps:

1. **Summary.** `RidePage.source.summary(id)` (`ride-source.js`; it can be replaced in tests) returns the summary, and the header is drawn at once.
2. **File and context.** `source.ride(id)` and `source.context(summary)` load the file (from the device; `{reason: 'not-on-device'}` when it isn't there) and the context (FTP, weight, W′, LTHR, all summaries, and the workout followed).
3. **Which workout.** The workout stored in the file wins (`ride.workout`). Otherwise `rideWorkout()` (`analysis/ride-workout.js`) chooses: the plan entry linked to the ride if it matches what was ridden, else the library workout with the same id or name.
4. **Analysis.** `analyseRide()` (`analysis/ride.js`) is pure. It takes the samples, pauses, laps, workout, FTP, W′ and summaries.
   - **Intervals,** in order of preference:
     - from the workout's steps, aligned to the laps (`intervalsFromSteps`, using `lapOffset`);
     - from the laps;
     - detected from power (`pickIntervals`).
   - **Per interval:** planned against actual, with status *on target*, *cut short* or *skipped*.
   - **Whole ride:** W′bal and matches, zones, best efforts, decoupling, efficiency and durability, from the same `SessionStats` as the live ride, so the Ride page and the analysis agree.
5. **Rendering.** These parts draw the result:
   - `ride-chart.js` (uPlot): emits `ride-chart:cursor` and `ride-chart:pick`.
   - `interval-table.js`: compact rows with an accordion; `openAt(index)`; emits `interval-zoom`.
   - `route-map.js`.
   - `ride-notes.js`.
   - `ride-insights.js` and `ride-cards.js`.

![ride-chart.js: power with the workout target, heart rate and W′bal](../img/old-app/analysis-chart.png)
*ride-chart.js: power with the workout target, heart rate and W′bal*

![interval-table.js: compact rows, one opened](../img/old-app/analysis-intervals.png)
*interval-table.js: compact rows, one opened*

## 10. Layouts, tiles and pages

`src/layout/tiles.js` declares:

- **Ride tiles.** Each has an `id`, `category`, `name`, `description`, allowed sizes and the `db:*` event it shows. Examples: `power`, `power-3s`, `ind-power3s`, `chart`, `workout`, `map`.
- **Training cards.** `readiness`, `form`, `curve`, `model`, `zones`, `ftp`, `durability`, …
- **Default screens.** `ride`, `big`, `chart`.

`src/layout/store.js` keeps the current rider's layouts, one per screen class (phone or larger). It dispatches:

- `layouts:changed`, which re-renders the pages;
- `layouts:saved`, the rider saved an edit.

Each page saves only its own section. The editor is `views/layout-editor.js`.

![Edit layout (training-layout.js) on the Progress page](../img/old-app/progress-edit.png)
*Edit layout (training-layout.js) on the Progress page*

Ride indicators (`views/ride-indicator.js`) are zone bars and gauges with a `category` (`power`, `power3s`, `hr`, `cadence`, `speed`, `wbal`, `grade`), each subscribed to its own `db:*` event.

## 11. Storage and the rider's key

- **Working copy and mirror.** `src/storage/durable.js` wraps localStorage. On Android every write is mirrored to `@capacitor/preferences`, and `restore()` brings back keys the WebView lost. `navigator.storage.persist()` is asked for at start.
- **IndexedDB per rider.** `riders.dbName('store')` gives `store` or `store@<id>`; localStorage keys go through `riders.key()`.
- **The key vault** (`src/storage/key-vault.js`). The rider's Nostr secret (`daftfit:nostr:identity.v1`) is stored as `{v: 2, pubkey, createdAt, sealed: {kind, data}}`, sealed by the first sealer that works on the platform:
  - Android: `KeyVaultPlugin.java`, AES-256-GCM under an Android Keystore key (`daftfit.identity.wrap.v1`);
  - desktop: Electron `safeStorage` over IPC (`keyvault:*`, only for the app's own page; Linux's `basic_text` backend counts as none);
  - browser (and fallback): a non-extractable WebCrypto AES-GCM key kept in IndexedDB (`daftfit-keys`).
- **Never losing a key.** A new key is written in plain text first and replaced by its sealed record only once that record opens back to the same key. A sealed record that can't be opened is set aside as `<key>.unopened.<time>`, and a key replaced by Recover Account as `<key>.replaced.<time>`. `unlockDaftIdentity()` opens the key before the app starts, so the identity API stays synchronous.
- **Backup and Recover Account** use NIP-49 (`ncryptsec1…`, scrypt `logN` 16–20) through `daftBackend.identity`.

## 12. Offline and the service worker

`vite.config.js` contains a small plugin, `daft-pwa`. At build time it:

- emits the manifest and icons;
- hashes the bundle into a version;
- fills `src/sw.js`'s `__DAFT_MANIFEST__` and `__DAFT_VERSION__` placeholders.

The service worker:

- caches the build's files under that version;
- serves page navigations network-first, falling back to the cache after a timeout;
- serves assets cache-first;
- takes over at once (`skipWaiting`).

The dev server unregisters any service worker.

Everything the rider keeps is on the device, so nothing waits for a connection.

## 13. Testing

- **Jest** (`npm test`, config in `jest.config.js`).
  - Tests live in `test/`, mirroring `src/`.
  - Babel turns the ES modules into CommonJS.
  - DOM tests start with `/** @jest-environment jsdom */`.
  - `fake-indexeddb` stands in for IndexedDB.
  - Run one file while you work: `npx jest test/analysis/interval-table.test.js`.
- **daft.fit backend** (`npm run test:daft`): `node --test` through tsx over `test/daft-backend.spec.mjs`.
- **Typecheck** (`npm run typecheck`): only the files listed in `tsconfig.json` (`// @ts-check` modules).
- **Visual check** (`npm run check:visual`). Start the dev server first. It opens every page at phone, tablet and desktop sizes in both themes, and fails on:
  - sideways scrolling;
  - tap targets under 44 px on phones;
  - text overflowing its tile;
  - console errors.

  Screenshots go to `test/visual/out/`. Set `CHROME_PATH` if Playwright's own Chromium isn't installed, and use `--pages` / `--url` to narrow the run.

Write tests next to the code you change, and run only those during work. Run the full suites at the end.

## 14. Build and deployment

- **Images.** The `Dockerfile` builds the app with `node:22-slim` (`npm ci`, `npm run build`) and serves `dist/` with `caddy:2-alpine`.
- **Compose.** `docker-compose.yml` defines `web` (`daft-fit`, ports 8080 and 8443, volume `caddy-data`, `no-new-privileges`).
- **Caddy** (`Caddyfile`).
  - **Certificates:** a local CA (`local_certs`, intermediate certificate valid 30 days), and `default_sni` set to `DAFT_HOST` so that a bare IP address works.
  - **Headers:** security headers, including a CSP whose `connect-src` allows `https:` and `wss:` for relays and Blossom.
  - **Routes:** `/daft-root.crt` downloads the public root certificate; everything else is the app.

Deploy after merging to `main`:

```sh
docker compose build
docker compose up -d --force-recreate    # if port 8443 is reported in use, run it once more
```

After a rebuild the container sometimes ends up with no published ports. Recreating it fixes that. The certificate stays in the `daft-fit_caddy-data` volume.

## 15. Conventions

- **Language.** British-leaning plain English in the UI. User-facing text says what happens ("Reading the ride…"), not technical states.
- **Comments.** Each module starts with a header comment saying what it is and how it is used. Keep these up to date.
- **Pure logic.** Analysis, training and summary code take plain data and return plain data, with no DOM and no `xf`. That keeps them easy to test.
- **Escaping.** Always pass user or remote text through `esc()` before putting it in `innerHTML`.
- **Units and formats.** Samples are 1 per second, and `null` means missing. Days are `YYYY-MM-DD` in local time. Power is in W, energy in kJ, W′ in J.
- **Small diffs.** No drive-by refactors. Keep the old `auuki` names that existing data depends on.
- **Git.** Bug fixes go straight to `main` and are deployed. Features go on a branch and are merged on request.

## 16. Recipes

**Add a Ride tile.**

1. Make sure a `db:<name>` event exists for the value (`db.js` / `models.js`).
2. Add an entry to the tile list in `src/layout/tiles.js` (id, category, name, description, sizes, element and event).
3. If it needs a new element, add it in `src/views/` and import it from `views/views.js`.
4. Add a test in `test/layout/`, and run the visual check.

**Add a Progress card.**

1. Write the computation as a pure function in `src/training/`, with a test.
2. Add the card element in `src/views/training/` (see `progress-cards.js` and `insight-cards.js`).
3. Add it to `PROGRESS_CARDS` (with topics) in `training-page.js` and to the card list in `tiles.js`.

**Add a built-in workout.** Add a ZWO block to `src/workouts/workouts.js` in its category's place. Give it a pastry name and an adjective, and a `<category>`. Update the count range in `test/workouts/workouts.test.js` if needed.
