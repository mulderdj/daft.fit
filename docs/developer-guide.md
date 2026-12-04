# Soigneur Studio: developer guide

This guide is for people who work on Soigneur Studio's code. It explains how the app is built, where things live, how data flows, and how to build, test and deploy it. For what the app does from a rider's point of view, see the [user guide](user-guide.md).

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
11. [Account server](#11-account-server)
12. [REST API](#12-rest-api)
13. [Authentication, tokens and sharing](#13-authentication-tokens-and-sharing)
14. [Connected services](#14-connected-services)
15. [MCP server](#15-mcp-server)
16. [Offline and the service worker](#16-offline-and-the-service-worker)
17. [Testing](#17-testing)
18. [Build and deployment](#18-build-and-deployment)
19. [Conventions](#19-conventions)
20. [Recipes](#20-recipes)

---

## 1. Overview

```
 Browser (Chrome/Edge, PWA)                     Docker host
 ┌────────────────────────────────┐   HTTPS    ┌──────────────────────────────┐
 │ Vite-built app (vanilla JS,    │──────────▶│ web: Caddy :8080 / :8443      │
 │ custom elements, uPlot)        │  /api/*    │  serves dist/, local CA certs │
 │                                │           │        │ reverse proxy /api    │
 │ Web Bluetooth ─ trainer, HR,   │           │        ▼                      │
 │ power, Moxy, CORE              │           │ api: Node 22 :3000            │
 │ WebUSB ─ ANT+ stick            │           │  node:sqlite → /data/soigneur.db│
 │ Geolocation ─ outdoor GPS      │           │  Garmin / intervals.icu sync  │
 │ IndexedDB + localStorage       │           │  Strava / intervals uploads   │
 │ Service worker (offline)       │           └──────────────────────────────┘
 └────────────────────────────────┘                    ▲ HTTPS + sst_ token
                                                       │
                                 AI app ── stdio ── server/mcp/index.mjs
```

![The Ride page: tiles from tiles.js, the live chart and the workout graph](img/ride-desktop.png)
*The Ride page: tiles from tiles.js, the live chart and the workout graph*

- **Frontend.** Plain JavaScript (ES modules, partly `// @ts-check`) with custom elements. There is no framework. Charts use [uPlot](https://github.com/leeoniya/uPlot). Vite 8 (rolldown) builds it.
- **Account server.** A Node 22 HTTP server with a small router of its own and `node:sqlite`. It has no runtime npm dependencies (`server/Dockerfile` copies only `*.js`).
- **MCP server.** A stdio server (`@modelcontextprotocol/sdk`, `zod`) that talks to the account server over its REST API using an access token.
- The project began as a fork of [Auuki](https://github.com/dvmarinoff/Auuki). Some names still say `auuki` (localStorage keys, the default rider, the `auukiRideId` field, the old `auuki.db`). Keep them: changing them would orphan existing data.

## 2. Getting started

Requirements: Node ≥ 22.18, and Chrome or Edge for Web Bluetooth.

```sh
npm install
npm start               # Vite dev server on http://localhost:1234 (proxies /api → :3000)
npm run server          # account server on :3000, data in server/data/soigneur.db
```

| Command | Does |
|---|---|
| `npm start` | Vite dev server, port 1234 |
| `npm run starttls` | The same over HTTPS (`VITE_HTTPS=1`), for testing Bluetooth from another device |
| `npm run build` | Production build into `dist/` (also emits `sw.js` and the manifest) |
| `npm run preview` | Serves `dist/` |
| `npm run server` | Account server (`server/index.js`) |
| `npm test` | Jest (frontend and shared logic) |
| `npm run test:server` | `node --test` over the server and MCP specs |
| `npm run typecheck` | `tsc --noEmit` over the files listed in `tsconfig.json` |
| `npm run check:visual` | Playwright check of every page at phone, tablet and desktop sizes, in both themes |

**Development flags** (dev server only; they are never in production builds):

- `?simulate`: a simulated rider feeds power, cadence, speed and heart rate. It follows the ERG target (`src/dev/simulator.js`).
- `?simulate&history`: also seeds 4 months of generated rides, intervals.icu activities and a plan (`src/dev/history-seed.js`).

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
  account/               REST client (api.js) and account sync (sync.js)
  coach/                 sharing: viewing an athlete, their data and actions, comments
  layout/                tiles and screen layouts (tiles.js) and their store
  views/                 custom elements (pages, tiles, cards, dialogs, charts)
  voice-coach/           spoken coaching: rules, phrases, speech synthesis
  storage/               IndexedDB and localStorage wrappers
  tests/                 built-in fitness tests (Ramp, 3 + 12, …) and their results
  dev/                   simulator and history seed (dev server only)
  css/                   design tokens, base, components, one file per page
  sw.js                  service worker (template; filled in at build time)
server/
  index.js               entry: env → createApp, starts syncs
  app.js                 router, schema, auth, sharing, comments, profile, plan, rides
  connections.js         Strava OAuth, intervals.icu and Garmin keys, upload queue
  intervals.js  intervals-sync.js   intervals.icu client and 15-minute sync
  garmin.js  garmin-sync.js         Garmin Personal API client and sync
  ride-files.js          fetches Garmin/intervals .fit files for analysis
  zip.js  durations.js   helpers
  mcp/                   MCP server: index.mjs (stdio), server.js, tools.js, soigneur.js
  *.spec.mjs             node:test specs
test/                    Jest tests, mirroring src/; test/visual/ is the Playwright check
docs/                    these guides, the walkthrough, the MCP guide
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
- Domain events, such as `workout:started`, `ride:open`, `layouts:changed`, `account:sync`, `coach:viewing` and `shares:changed`.

### State: `db.js` and `models/`

`db.js` holds the live state: telemetry, the virtual physics state, targets, mode, the watch, the workout, the session and settings. It registers the `xf.reg` handlers that turn device and UI events into state changes.

`models/models.js` defines one model per value. A model has a default, validation, persistence (localStorage or IndexedDB) and helpers. Examples are `power`, `heartRate`, `ftp`, `weight`, `sources` (the device's settings) and `workout`. The models also encode the finished ride into a FIT file (see [section 6](#6-recording-a-ride-and-the-fit-codec)).

### Riders

`src/riders.js` keeps a registry of riders on the device. Each rider has their own localStorage keys and their own IndexedDB database. The first rider, `default`, uses Auuki's original keys. A rider can be linked to a server account (account id, username, session token). Switching riders reloads the page so that every model starts from that rider's data.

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
- **Where it goes:** the device keeps the `.fit` in the `activity` store (last 7) and a summary in `rideSummaries`. `account/sync.js` uploads both.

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
- Imported workouts are stored per rider and synced both ways (`PUT/DELETE /api/me/workouts/:id`).

## 8. Training data and history

`src/training/` holds all the long-term logic. Most modules are pure, take plain data and are tested in `test/training/`.

| Module | Role |
|---|---|
| `history.js` | IndexedDB stores `rideSummaries`, `plan`, `externalRides`, `hiddenRides`; backfill from `.fit`; sync with the account |
| `summary.js` | One ride's summary (TSS, IF, NP, zones, decoupling, durability, …) |
| `merge.js` | Own rides plus external ones without duplicates. An outside ride is dropped if it is our own upload (`auukiRideId`) or overlaps a kept ride by ≥ 80 %. Preference: own, Garmin, imported `.fit`, intervals.icu |
| `load.js`, `load-sources.js` | TSS per activity: power → HR (per-sport LTHR) → RPE → estimate |
| `progress.js` | Weekly volume, power curve (`bests`, `envelope`), FTP estimate, zones |
| `rider-model.js` | `meanMaximal`, CP/W′ fit from 2–20 min efforts (90 days), power profile |
| `readiness.js`, `readiness-source.js` | Daily *ready / take-care / rest* from wellness and form; easier/swap/move helpers |
| `plan.js`, `season.js` | Plan entries, goal events, phases (base, build, peak, taper) |
| `wellness.js` | Garmin health series |
| `ride-preview.js` | Down-sampled plot (power, else altitude, else HR, else speed) and track for feed thumbnails |
| `fit-import.js` | The *Import .fit files* flow |
| `wiring.js` | Connects all of the above to `xf` and the views |

**Ride summaries are never trimmed**, unlike `.fit` files on the device. External rides (Garmin, intervals.icu) arrive through `GET /api/me/external-rides`, and their files are fetched by the server on demand.

## 9. Ride analysis

`<ride-page>` (`src/views/analysis/ride-page.js`) opens a ride in these steps:

1. **Summary.** `RidePage.source.summary(id)` (`ride-source.js`; it can be replaced in tests) returns the summary, and the header is drawn at once.
2. **File and context.** `source.ride(id)` and `source.context(summary)` load the file (from the device, `/api/me/activities/:id/fit`, or `/api/me/rides/:id/file` for Garmin and intervals.icu rides) and the context (FTP, weight, W′, LTHR, all summaries, and the workout followed).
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

![ride-chart.js: power with the workout target, heart rate and W′bal](img/analysis-chart.png)
*ride-chart.js: power with the workout target, heart rate and W′bal*

![interval-table.js: compact rows, one opened](img/analysis-intervals.png)
*interval-table.js: compact rows, one opened*

## 10. Layouts, tiles and pages

`src/layout/tiles.js` declares:

- **Ride tiles.** Each has an `id`, `category`, `name`, `description`, allowed sizes and the `db:*` event it shows. Examples: `power`, `power-3s`, `ind-power3s`, `chart`, `workout`, `map`.
- **Training cards.** `readiness`, `form`, `curve`, `model`, `zones`, `ftp`, `durability`, …
- **Default screens.** `ride`, `big`, `chart`.

`src/layout/store.js` keeps the current rider's layouts, one per screen class (phone or larger). It dispatches:

- `layouts:changed`, which re-renders the pages;
- `layouts:saved`, which pushes the profile to the account.

Each page saves only its own section. A layout that arrives from the account while an edit is open waits until the edit ends. The editor is `views/layout-editor.js`.

![Edit layout (training-layout.js) on the Progress page](img/progress-edit.png)
*Edit layout (training-layout.js) on the Progress page*

Ride indicators (`views/ride-indicator.js`) are zone bars and gauges with a `category` (`power`, `power3s`, `hr`, `cadence`, `speed`, `wbal`, `grade`), each subscribed to its own `db:*` event.

## 11. Account server

`server/app.js` exports `createApp({dbPath, allowSignup, connections, intervals})`. It:

- opens SQLite (`node:sqlite`, WAL);
- runs the schema migrations at startup (`CREATE TABLE IF NOT EXISTS` plus `ALTER TABLE … ADD COLUMN` guarded by a column check);
- registers routes with `route(method, path, handler, {auth})`.

Handlers get `{auth, body, params, url, req}` and return JSON, or throw an HTTP error. Bodies are limited to 1 MB, or 25 MB for ride uploads. Logins are rate limited (10 failures per user and 30 per IP in 10 minutes).

**Tables:**

| Table | Holds |
|---|---|
| `users`, `sessions` | Accounts (scrypt passwords; role `admin`, `rider` or `coach`), 90-day session tokens |
| `access_tokens` | AI access keys (`sst_…`, stored SHA-256 hashed), scope `read` or `plan`, at most 20 per user |
| `profiles` | FTP, weight, W′, layouts and other synced settings (newest change wins) |
| `workouts` | Imported workouts |
| `plan` | Plan entries |
| `activities` | Uploaded rides: `.fit` plus summary |
| `ride_ratings`, `hidden_rides` | RPE ratings, hidden rides |
| `shares` | Athlete → viewer, with `health`, `plan` and `comment` permissions |
| `comments`, `comment_reads` | Day and ride comments (`day`, optional `ride_id`, `source` = `ai` for AI notes), and read markers |
| `connections`, `oauth_states`, `uploads` | Service credentials, Strava OAuth state, upload queue |
| `external_rides` | Summaries from Garmin and intervals.icu |
| `intervals_sync`, `intervals_skipped`, `garmin_sync`, `wellness` | Sync state, skipped activities, Garmin health data |
| `ride_files`, `ride_file_checked` | Cached external `.fit` files |

The server stores its data in `DATA_DIR/soigneur.db`. An old `auuki.db` is renamed on first start.

**Environment:**

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `3000` | Listen port |
| `DATA_DIR` | `./server/data` (`/data` in Docker) | Where `soigneur.db` lives |
| `ALLOW_SIGNUP` | `false` | `true` lets anyone register; otherwise only the first account (the admin) can |
| `PUBLIC_URL` | — | The address riders use; needed for the Strava OAuth callback |
| `STRAVA_CLIENT_ID`, `STRAVA_CLIENT_SECRET` | — | Enable *Connect with Strava* |
| `INTERVALS_READ_ONLY` | `false` | Bring intervals.icu data in, never write back |

## 12. REST API

All routes are under `/api` and use JSON. Send `Authorization: Bearer <session token or sst_ key>`. In the *Auth* column:

- **session** means a signed-in session only.
- **token** means an AI access key also works.
- **share** means a viewer may call the route with the `x-soigneur-athlete` header, subject to the permission in brackets.

See [section 13](#13-authentication-tokens-and-sharing).

| Method and path | Auth | Purpose |
|---|---|---|
| `GET /health` | none | Health check (the Docker healthcheck uses it) |
| `GET /setup` | none | `{needsSetup, signup}` |
| `POST /auth/register`, `POST /auth/login`, `POST /auth/logout` | none / session | Accounts |
| `GET /me` | token, share | The current user |
| `PATCH /me` | session | Display name, password, avatar |
| `GET/POST /me/tokens`, `DELETE /me/tokens/:id` | session | AI access keys |
| `GET/POST /me/shares`, `PATCH/DELETE /me/shares/:id`, `POST /me/shares/:id/accept` | session | Sharing |
| `GET /me/comments[?ride=id]`, `POST /me/comments` | token, share (comment) | Comments; `POST {day, text, rideId?}`. AI keys must send `rideId` |
| `DELETE /me/comments/:id` | session, share (comment) | Delete your own comment |
| `GET /me/comments/unread`, `POST /me/comments/read` | session | Unread counts per athlete, mark as read |
| `GET/PUT /me/profile` | session; `GET` also token and share | FTP, weight, W′, layouts, … |
| `GET /me/workouts`, `PUT/DELETE /me/workouts/:id` | session; `GET` also token and share | Imported workouts |
| `GET /me/plan`, `PUT/DELETE /me/plan/:id`, `POST /me/plan/batch` | token and share to read; writes need the `plan` scope or the share's plan permission | The plan |
| `GET /me/ride-ratings`, `PUT/DELETE /me/ride-ratings/:id` | session; `GET` also token and share | RPE |
| `GET /me/hidden-rides`, `PUT/DELETE /me/hidden-rides/:id` | session; `GET` also token and share | Hidden rides |
| `GET /me/activities`, `POST /me/activities` | session; `GET` also token and share | Uploaded rides (summary list; `POST` = upload `.fit` as base64 plus summary) |
| `GET /me/activities/:id/fit`, `DELETE /me/activities/:id`, `PATCH /me/activities/:id/summary` | session; `GET` also token and share | One ride |
| `GET /me/rides/:id/file` | token, share | A Garmin or intervals.icu ride's `.fit`, fetched by the server |
| `GET /me/external-rides` | token, share | External summaries |
| `GET /me/wellness`, `GET /me/thresholds` | token, share (health) | Garmin health data, threshold HR |
| `GET /me/connections`, `PUT /me/connections/intervals`, `PATCH/DELETE /me/connections/:service` | session | Connected services |
| `POST /me/connections/strava/start`, `GET /connect/strava/callback` | session / none | Strava OAuth |
| `POST /me/activities/:id/upload/:service` | session | Send a ride to a service again |
| `GET/POST /users`, `PATCH/DELETE /users/:id` | admin session | User management |

## 13. Authentication, tokens and sharing

- **Sessions.** `POST /auth/login` returns a token that is valid for 90 days. The app stores it with the rider (`riders.js`) and `account/api.js` sends it.
- **Roles.** Each account has one role: `admin`, `rider` or `coach`. A coach account follows its athletes.
  - **Server:** the routes in `RIDER_ONLY` (`server/app.js`) refuse a coach with 403. These are ride uploads, service connections, AI keys and sharing your own training.
  - **Older databases:** their `users` table only allows `admin`/`rider`. `allowCoachRole()` rebuilds it once at startup, after saving a copy (`soigneur.db.before-coach-role`). Foreign keys are off during the rebuild so nothing cascades.
  - **Client:** `src/coach/role.js` (`isCoach()`, `startRole()`, `applyRole()`) sets `body.role-coach`, which CSS uses to hide the Ride page, ride controls and device settings. It sends a coach from the Ride page to the Feed, and moves `<rider-menu>` into the visible Training page's `[data-rider-slot]`. It also refreshes the role from `GET /me` at startup.
- **Riders and accounts on a device.** A rider remembers the first account linked to it (`owner`). `riders.placeAccount()` makes sure another account never takes over that rider's data, even after the owner signs out.
- **Access tokens** (AI access).
  - **Format and storage:** keys look like `sst_…` and are stored hashed.
  - **What they reach:** only the routes in `TOKEN_ROUTES` (`server/app.js`):
    - `read`: all read routes.
    - `plan`: adds plan writes.
    - `comment`: `GET` and `POST /me/comments`, for both scopes.
  - **AI notes:** a token's comment is saved with `source = 'ai'`, must name a `rideId`, and doesn't mark the thread as read. That way the athlete sees it as unread.
- **Sharing.** A signed-in viewer calls the same `/me/*` routes with the header `x-soigneur-athlete: <athlete id>`. The share must be active. The viewer can use:
  - the token read routes; health routes need the `health` permission;
  - plan writes, with the `plan` permission;
  - comment routes (including delete), with the `comment` permission.

  An AI key can't use the header.
- **In the frontend:** `coach/viewing.js` tracks whose training is shown (`coach:viewing`). It can be one athlete (`open`), all of them at once (`openTeam`; the Feed merges their summaries, each tagged with `athlete`), or one athlete opened from the team (`peek`; the team comes back on the next Training page). `<coach-bar>` is the athlete picker (search, sorted by unread notes then last ride; `orderAthletes()`). `athlete-source.js` and `athlete-actions.js` read and act through the header. `comments.js` (`createCommenter`) does the same for comments.

## 14. Connected services

`server/connections.js` stores the credentials for each user and runs the upload queue (retries after 30 s, 5 min and 30 min).

| Service | Mechanism |
|---|---|
| **Strava** | OAuth (one server app). New rides are uploaded |
| **intervals.icu** | Personal API key. `intervals.js` is the client. `intervals-sync.js` imports activities (2 years back, then every 15 min) and syncs planned workouts both ways (the newer change wins). Uploads rides unless `INTERVALS_READ_ONLY` is set |
| **Garmin** | Personal API key, read-only. `garmin.js` is the client. `garmin-sync.js` brings in wellness data (90 days back, then every 15 min) and activities (backfill of `ACTIVITY_FIRST_DAYS` = 1461 days, tracked in `garmin_sync.backfill_done`). It warns a week before the key expires |

`ride-files.js` fetches and caches external `.fit` files when a ride is opened for analysis. It reports reasons such as `not-connected`, `strava`, `refused` and `not-found`, which `ride-page.js` turns into messages.

## 15. MCP server

`server/mcp/`:

| File | Role |
|---|---|
| `index.mjs` | stdio entry. Reads `SOIGNEUR_URL` and `SOIGNEUR_TOKEN` (and `NODE_EXTRA_CA_CERTS` for the local CA) |
| `server.js` | Builds the `McpServer`, apart from its transport (the tests use an in-memory pair) |
| `soigneur.js` | Client and domain layer over the REST API. Reuses the app's pure modules (`analyseRide`, `rideWorkout`, form, progress) so the numbers match the app |
| `tools.js` | Tools and prompts |
| `plan.js` | Plan guardrails: CTL ramp ≤ 8 per week, rest days, recovery weeks, hard days, base-phase intensity, readiness |
| `zwo.js` | Workout conversion |

- **Read tools:** `get_athlete`, `list_rides`, `get_ride_analysis`, `get_form`, `get_progress`, `get_health`, `get_plan`, `list_workouts`, `list_ride_comments`.
- **Write tools:**
  - `add_ride_comment` (either scope);
  - `plan_workout`, `move_planned`, `remove_planned`, `set_goal_event`, `remove_goal_event`, `propose_plan` and `apply_plan` (`plan` scope only).
- **Prompts:** `ride_debrief`, `weekly_review`, `training_plan`.

![An AI note saved through add_ride_comment, shown by ride-notes.js](img/analysis-notes.png)
*An AI note saved through add_ride_comment, shown by ride-notes.js*

The `.dockerignore` must keep `server/mcp/plan.js` and `server/mcp/zwo.js`, because the frontend build imports them. There's more in [mcp-coach.md](mcp-coach.md).

## 16. Offline and the service worker

`vite.config.js` contains a small plugin, `soigneur-pwa`. At build time it:

- emits the manifest and icons;
- hashes the bundle into a version;
- fills `src/sw.js`'s `__SOIGNEUR_MANIFEST__` and `__SOIGNEUR_VERSION__` placeholders.

The service worker:

- caches the build's files under that version;
- serves page navigations network-first, falling back to the cache after a timeout;
- serves assets cache-first;
- takes over at once (`skipWaiting`).

The dev server unregisters any service worker.

Offline writes (rides, plan changes, ratings, settings) are marked `dirty` in IndexedDB. `account/sync.js` and `training/history.js` push them when the connection returns.

## 17. Testing

- **Jest** (`npm test`, config in `jest.config.js`).
  - Tests live in `test/`, mirroring `src/`.
  - Babel turns the ES modules into CommonJS.
  - DOM tests start with `/** @jest-environment jsdom */`.
  - `fake-indexeddb` stands in for IndexedDB.
  - Run one file while you work: `npx jest test/analysis/interval-table.test.js`.
- **Server** (`npm run test:server`): `node --test` over `server/*.spec.mjs` and `server/mcp/mcp.spec.mjs`. Each spec creates an app on a temporary database. The combined command can hang in `connections.spec`; run the specs one by one (`node --test server/shares.spec.mjs`).
- **Typecheck** (`npm run typecheck`): only the files listed in `tsconfig.json` (`// @ts-check` modules).
- **Visual check** (`npm run check:visual`). Start the dev server first. It opens every page at phone, tablet and desktop sizes in both themes, and fails on:
  - sideways scrolling;
  - tap targets under 44 px on phones;
  - text overflowing its tile;
  - console errors.

  Screenshots go to `test/visual/out/`. Set `CHROME_PATH` if Playwright's own Chromium isn't installed, and use `--pages` / `--url` to narrow the run.

Write tests next to the code you change, and run only those during work. Run the full suites at the end.

## 18. Build and deployment

- **Images.** The `Dockerfile` builds the app with `node:22-slim` (`npm ci`, `npm run build`) and serves `dist/` with `caddy:2-alpine`. `server/Dockerfile` copies `server/*.js` into `node:22-slim`, runs as `node` and has a healthcheck on `/api/health`.
- **Compose.** `docker-compose.yml` defines `web` (`soigneur-studio`, ports 8080 and 8443, volume `caddy-data`) and `api` (`soigneur-studio-api`, volume `api-data`). Both use `no-new-privileges`, and the API also drops all capabilities.
- **Caddy** (`Caddyfile`).
  - **Certificates:** a local CA (`local_certs`, intermediate certificate valid 30 days), and `default_sni` set to `SOIGNEUR_HOST` so that a bare IP address works.
  - **Headers:** security headers, including a strict CSP.
  - **Routes:** `/soigneur-root.crt` downloads the public root certificate, and `/api` is proxied to `api:3000`.

Deploy after merging to `main`:

```sh
docker compose build
docker compose up -d --force-recreate    # if port 8443 is reported in use, run it once more
```

After a rebuild the container sometimes ends up with no published ports. Recreating it fixes that. Data stays in the `soigneur-studio_api-data` and `soigneur-studio_caddy-data` volumes.

## 19. Conventions

- **Language.** British-leaning plain English in the UI. User-facing text says what happens ("Reading the ride…"), not technical states.
- **Comments.** Each module starts with a header comment saying what it is and how it is used. Keep these up to date.
- **Pure logic.** Analysis, training and summary code take plain data and return plain data, with no DOM and no `xf`. That keeps them shared with the MCP server and easy to test.
- **Escaping.** Always pass user or remote text through `esc()` before putting it in `innerHTML`.
- **Units and formats.** Samples are 1 per second, and `null` means missing. Days are `YYYY-MM-DD` in local time. Power is in W, energy in kJ, W′ in J.
- **Small diffs.** No drive-by refactors. Keep the old `auuki` names that existing data depends on.
- **Git.** Bug fixes go straight to `main` and are deployed. Features go on a branch and are merged on request.

## 20. Recipes

**Add a Ride tile.**

1. Make sure a `db:<name>` event exists for the value (`db.js` / `models.js`).
2. Add an entry to the tile list in `src/layout/tiles.js` (id, category, name, description, sizes, element and event).
3. If it needs a new element, add it in `src/views/` and import it from `views/views.js`.
4. Add a test in `test/layout/`, and run the visual check.

**Add a Progress card.**

1. Write the computation as a pure function in `src/training/`, with a test.
2. Add the card element in `src/views/training/` (see `progress-cards.js` and `insight-cards.js`).
3. Add it to `PROGRESS_CARDS` (with topics) in `training-page.js` and to the card list in `tiles.js`.

**Add an API route.**

1. Add `route('GET', '/api/me/…', handler, {auth: true})` in `server/app.js`.
2. If an AI key or a share should reach it, add it to `TOKEN_ROUTES` (and to `HEALTH_ROUTES` or `COMMENT_ROUTES` if it needs that permission).
3. Add a spec to the matching `server/*.spec.mjs`.

**Add a database column.** Add a guarded `ALTER TABLE … ADD COLUMN` in the migration block, next to the existing ones. Never edit a `CREATE TABLE` in a way that existing databases won't get.

**Add an MCP tool.**

1. Add the data access in `server/mcp/soigneur.js`.
2. Register the tool in `tools.js`, with a zod schema and annotations (`readOnlyHint` or a write hint).
3. Make sure the token scope allows the routes it uses.
4. Update the tool list and stdio count in `mcp.spec.mjs`, and the tables in `docs/mcp-coach.md`.

**Add a built-in workout.** Add a ZWO block to `src/workouts/workouts.js` in its category's place. Give it a pastry name and an adjective, and a `<category>`. Update the count range in `test/workouts/workouts.test.js` if needed.
