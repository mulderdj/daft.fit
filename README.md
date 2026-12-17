<picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/images/logo/lockup-dark.svg">
  <img src="src/images/logo/lockup-light.svg" alt="DAFT.fit" width="240">
</picture>

# DAFT.fit

Indoor and outdoor cycling and training, kept on your own device. Ride structured workouts on a smart trainer in the browser over Bluetooth or WebUSB ANT+, record outdoor GPS rides with interactive maps, and keep your training, health data and plan together. Nothing needs a sign-up or a server: your data stays on the device, and your account is a key you back up yourself. One interface for every screen (phone, portrait or on the handlebars in landscape, tablet, laptop, PC and TV), in dark, light, and Material You themes.

**Documentation**: the [user guide](docs/user-guide.md) (everything the app does, set-up and troubleshooting) and the [developer guide](docs/developer-guide.md) (architecture, storage, testing, deployment).

**Walkthrough**: [a tour of every page with screenshots](docs/walkthrough/README.md) and a [44-second screencast](docs/walkthrough/walkthrough.mp4).

<a href="docs/walkthrough/README.md"><img src="docs/walkthrough/img/walkthrough.gif" alt="Riding a workout, then the training pages: form, calendar, planning, progress" width="560"></a>

**The Ride page**
* **One layout from phone to TV**: power as a large tile that takes the colour of your current power zone (with zone name and live W/kg), the other metrics in a grid of tiles, connections in a slim header and one bottom bar for the ride controls and the pages (Ride, Feed, Plan, Progress; Settings behind the ⚙ in each page header).
  * *Screens*: swipe between Ride screens (dots and ← → too); you choose the tiles, their order and size in Edit layout (see *Your own layout* below).
  * *Phone, portrait*: the statistics panels are swiped one at a time. While a ride runs, the bottom bar shows only the ride controls; the pages are behind the menu button.
  * *Phone, landscape* (on the handlebars; replaces the old dock mode): the tiles of the screen that fit, and the ERG / resistance / slope controls; swipe for the next screen.
  * *Tablet, desktop and TV*: more columns, statistics side by side, scaled up on large screens.
* **Live ride chart**: power coloured by zone, target power, heart rate and cadence, with 5 min, 20 min or whole-ride views, a hover read-out and series toggles. Your choices are remembered.
* **Live training statistics**:
  * *This interval*: average power against target, the share of time within 5 % of target, and pacing cues ("Above target by 20 W — ease off", low cadence under load, heart-rate drift)
  * *Training load*: TSS, intensity factor, normalized power, work (kJ)
  * *Power*: average, max, average W/kg, variability index
  * *Heart*: average, max, efficiency factor (NP/HR), power:HR decoupling
  * *Time in zone*: the app's 7 zones (Recovery to Anaerobic), using your FTP
  * *Best efforts*: 5 s, 1 min, 5 min and 20 min in W and W/kg
* **GoldenCheetah metrics** (same formulas as GoldenCheetah):
  * *Anaerobic reserve*: live W′bal (Skiba differential model), time until W′ is empty at the current power, matches burned (efforts above FTP costing ≥ 2 kJ), lowest W′bal, work above FTP. W′ is editable in the panel (default 20 kJ, as in GoldenCheetah); FTP is used as CP, or the rider model's CP and W′ when you choose them.
  * *Training load*: BikeScore and xPower next to TSS and NP, plus the aerobic / anaerobic split from Skiba's TISS.
  * W′bal line on the ride chart, and peak power for 5 s, 30 s, 1, 5, 10, 20 and 60 min.
* Light and dark theme, 4K / TV scaling, and statistics rebuilt from the recorded session after a page reload.
* **Works offline**: once opened over HTTPS (or `http://localhost:8080`), the app is kept on the device and starts without a connection. Rides, plan changes, ratings and settings live on the device: there is nothing to sync and nothing waiting. Online you always get the newest build.

* **Readiness**: every morning *Ready*, *Take care* or *Rest*, with the reasons (form, and HRV, resting heart rate, sleep and Body Battery where the device has them). Before a hard planned workout on a bad morning the Ride page offers to ride it easier, swap it for a recovery spin, or move it, with Undo.
* **Rider model**: CP and W′ fitted from your best 2–20 minute efforts of the last 90 days, drawn over the power curve, and used for W′bal when you say so (or automatically); a power profile (5 s, 1 min, 5 min, FTP in W/kg) with a category for each. FTP is never changed by the model.
* **Built-in tests**: *3 + 12 min* (CP and W′), *Ramp*, *20 min* and *2 × 8 min* (FTP), and *Sprint* (peak and 5 s power) in the workout library (Plan → Library). All-out efforts run in sim mode at 1 %, so the power is yours; the Ramp ends by itself when you can't hold the target. When the test ends a result screen offers *Use for W′bal* or *Use as FTP*: nothing changes without a tap. The CP and W′ card offers the 3 + 12 min test when an effort is missing.
* **Ride analysis**: open any ride (DAFT.fit, or an imported `.fit` from Garmin, intervals.icu or another app) on its own page: the whole ride on an interactive chart, its intervals with planned against actual per rep, decoupling and efficiency, W′bal with each match, durability, best efforts and time in zones.
* **Your own layout**: several Ride screens to swipe between (Ride, Big numbers, Chart to start), and an Edit layout mode on Ride and Progress to move, size, add and remove tiles and cards. Separate layouts for phones and larger screens.

**Feed, Plan and Progress.** Your riding at a glance, on every screen size:
* *Feed*: today's readiness, what's next on your plan, and your rides as cards (route map with the power line, or the height profile without power; zones). A card opens the ride's analysis.
* *Form*: fitness (42-day), fatigue (7-day) and form, over 3 months, a year or all your history, and a 4-week forecast from your plan.
* *Interactive charts* (on [uPlot](https://github.com/leeoniya/uPlot)): hover or touch for a read-out (values, and the ride or effort behind them), drag to zoom, click a day to open it. Form and health share their cursor.
* *Plan → Calendar*: your rides and planned workouts per week (phone) or month. Tap a day to see its rides, plan a workout from your library, or move or remove a planned one. Planned workouts show as planned, done (planned vs. actual TSS) or missed.
* *Riding the plan*: on a day with a planned workout, the Ride page selects it when the app opens (not over a workout you picked yourself that day, and never during a ride). A saved ride is matched to that day's plan.
* *Progress* (cards filtered by Fitness, Power, Health or Plan): form, weekly volume (hours, TSS, kJ), power curve from 1 s to 2 h (last 6 weeks vs. all time, W or W/kg), FTP trend (estimated from your best 20 and 60 minutes, with a button to update your FTP when it's more than 5 % off) and time in zones per week or month.
* Every saved ride keeps a small summary, also when the device trims old `.fit` files. Rides from before this version are read back from their `.fit` the first time you open the Feed.
* *Health card*: last night's HRV against your normal range, resting heart rate against its 30-day average, sleep and Body Battery, with 60 days of HRV and resting heart rate, for the health data on this device (brought in from Garmin by earlier versions).
* *A load for every workout*: power when there is power; otherwise heart rate against your threshold heart rate for the sport (set it under Settings); otherwise how hard you said it was (tap 1–10 in the day dialog); otherwise an estimate from the sport and duration. The calendar marks loads that aren't from power with **HR**, **RPE** or **est.** Missed one? *Hide this ride* in the day dialog (undo with *Show*) on any ride.
* *Rides from other apps*: *Import .fit files* on the Feed adds rides and runs from Garmin Connect, intervals.icu, Strava or a head unit, from their `.fit` files (several at once; files already there are skipped). All sports count for form and weekly volume; power curve, FTP and zones use cycling only. A ride imported and also recorded in DAFT.fit counts once.
* Development: `?simulate&history` on `npm start` fills a rider with 4 months of generated rides, runs and a plan.

**More workout files.** Load several at once from Plan → Library:
* `.zwo` Zwift workouts (also when saved as `.xml`)
* `.erg` (watts) and `.mrc` (percent of FTP) from TrainerRoad, GoldenCheetah, PerfPRO and others, including `[COURSE TEXT]` cues
* `.txt` intervals.icu workout text: `- 10m ramp 50-75% 85rpm`, `Main set 5x`, `200w`, `Z2`, `1m30s`, cues as free text
* `.fit` courses (as before)

Extensions are case-insensitive. Files that can't be read are listed in an error message, and the other files still load.

New files: `src/analytics.js` (the statistics, tested in `test/analytics.test.js`), `src/workouts/formats.js` (workout formats, tested in `test/workout-formats.test.js`), `src/views/training-dashboard.js` (chart and statistics panels).

**Design system** (`src/css/`): `tokens.css` (every colour, size and font, dark and light), `base.css` (page shell, bottom bar), `components.css` (buttons, cards, tiles, tabs, fields, dialogs, the workout graph) and one layout file per page: `ride.css`, `training.css`, `workouts.css`, `settings.css`, `rider-menu.css`. Page files only arrange components and use tokens. `npm run check:visual` (with `npm start` running; set `CHROME_PATH` if Playwright's own Chromium isn't installed) opens every page at phone, tablet and desktop sizes in both themes and fails on sideways scrolling, tap targets under 44 px on phones, text overflowing its tile and console errors; screenshots go to `test/visual/out/`.

Run it locally with `npm install` then `npm start`, and open the printed address in Chrome or Edge. Web Bluetooth needs `localhost` or HTTPS.

No trainer at hand? Open the dev server with `?simulate` (e.g. `http://localhost:1234/?simulate`) and a simulated rider feeds power, cadence, speed and heart rate into the app. It follows the ERG target, a badge shows it is on, and it only exists on `npm start`, never in production builds or Docker. Don't share rides recorded this way.

**Riders, your account and saved sensors.** The rider pill at the top left of the home screen opens a panel with:
* *Profile*: FTP, weight, W′ and threshold heart rates, and a photo.
* *Account*: each rider's daft.fit account is a key made on this device, sealed by the Android Keystore, the desktop's keychain (Electron `safeStorage`) or a non-extractable WebCrypto key in the browser. **Backup** gives the key protected by a passphrase you choose (an `ncryptsec1…` text, NIP-49); **Recover Account** (also on the welcome screen) brings it back on another device. Relays and Blossom servers are optional, also here.
* *Users*: several riders on one device, each with their own FTP, weight, W′, workouts, rides and saved sensors. Switching reloads the app with that rider's data.
* *Sensors*: the last trainer, heart-rate strap, power meter and other sensors per rider. With Chrome's persistent Bluetooth permissions (`chrome://flags/#enable-web-bluetooth-new-permissions-backend`) they reconnect when the app opens, without the device list.

## Builds: web app, Android, Linux and Windows

One code base for every platform: the web app is the app, and each platform adds only a thin patch.

* `src/platform/index.js` tells the web, the Android app and the desktop app apart and loads only that platform's patch; the rest of the app asks `platform.native` / `platform.android`.
* **Android** (Capacitor, `android/`, patch in `src/platform/android/`: native Bluetooth, GPS in the background, the camera hole, the screen kept on, and the Keystore that seals the rider's key, `KeyVaultPlugin.java`). `npm run android:apk` builds a debug APK.
* **Linux and Windows** (Electron, `electron/main.cjs`): the same build served as `app://daft`, Web Bluetooth with a device chooser, and the OS keychain for the rider's key. `npm run desktop` runs it; `npm run desktop:dist` builds an AppImage and `npm run desktop:win` a portable `.exe` and a zip, in `release/`.
* **Everything at once:** `npm run release` builds all four from the version in `package.json` into `release/<version>/` (the Docker image saved as `.tar.gz`, the APK, AppImage, Windows `.exe` and zip, `SHA256SUMS`, `BUILD.txt`); `npm run release -- --only android,linux` builds some. These are dev builds: a debug APK and unsigned desktop apps.

## Run with Docker

The container only serves the web page. Bluetooth and ANT+ still run in Chrome or Edge on the computer you ride with, so Docker does not affect them. Your trainer, heart-rate strap and ANT+ USB stick connect to that computer, not to the Docker host. The browser only allows Bluetooth and USB on a secure page: `https://…` or `http://localhost`.

```sh
docker compose up -d --build
```

This starts one container, `daft-fit` (Caddy serving the app; compose service `web`). Everything the riders keep stays in their own browsers and apps; the container holds no rider data.

* **Riding on the same machine:** open `http://localhost:8080`. No certificate needed.
* **Riding on another device** (Docker on a notebook or NAS, riding on a PC or Android phone): start it with the address the other devices use, then open `https://<that address>:8443` there.

  ```sh
  echo DAFT_HOST=192.168.1.20 >> .env
  docker compose up -d --build
  ```

  Put the address in a file named `.env` next to `docker-compose.yml` (`DAFT_HOST=192.168.1.20`), so later rebuilds keep it; without it the certificate is made for `localhost` only and other devices get *ERR_SSL_PROTOCOL_ERROR*. Use that same address in the browser.

  Then make each riding device trust Caddy's root certificate. Without it the browser shows the address as not secure, the app can't be installed and Bluetooth doesn't work. You do this once per device: the certificate stays in the `caddy-data` volume across rebuilds and lasts 10 years.

  **Android phone or tablet:**
  1. In Chrome, open `http://<that address>:8080/daft-root.crt` (note: `http` and port 8080). This downloads `daft-root.crt`.
  2. *Settings → Security → Encryption & credentials → Install a certificate →* **CA certificate** (the menu names differ a little per brand; search Settings for "certificate"). Confirm *Install anyway* and pick the file. Not *VPN & app user certificate* or *Wi-Fi certificate*: Chrome ignores those.
  3. Check: *Encryption & credentials → Trusted credentials →* tab **User** lists *Caddy Local Authority - 2026 ECC Root*.
  4. *Settings → Apps → Chrome →* **Force stop**: Chrome reads trusted certificates only when it starts. Then open `https://<that address>:8443`; the address is no longer red, and the Chrome menu offers *Install app*.

  **Windows:** download the file the same way (or copy it with `docker compose cp web:/data/caddy/pki/authorities/local/root.crt ./daft-root.crt`), double-click it, *Install Certificate → Local Machine →* place it in **Trusted Root Certification Authorities**, and restart the browser.

  To check you have the right certificate: its name is *Caddy Local Authority - …*, and its SHA-256 fingerprint matches `openssl x509 -in daft-root.crt -noout -fingerprint -sha256` on the Docker machine. Only the public certificate is offered for download; its private key never leaves the container.
* **Quick test without a certificate**, one PC only: in Chrome open `chrome://flags/#unsafely-treat-insecure-origin-as-secure`, add `http://<host>:8080`, and relaunch Chrome.

## Browsers and trainers

**Browsers.** Bluetooth in the browser needs a Chromium browser: Chrome, Edge, Opera, Samsung Internet or Brave (enable it in Brave's settings first), on Windows, macOS, Linux or Android. Firefox and Safari, and every browser on iOS, have no Web Bluetooth. On Linux, Chrome and Edge may need `chrome://flags/#enable-experimental-web-platform-features` (or `edge://…`). ANT+ uses a USB stick through WebUSB (`web-ant-plus`).

**Trainers.** Smart trainers that speak the Bluetooth Fitness Machine Service (FTMS), Tacx trainers over FE-C on Bluetooth, and ANT+ FE-C trainers through a USB stick. Power meters, heart-rate straps, speed and cadence sensors, Moxy, CORE body temp, OpenBikeControl buttons, and phone GPS are supported.

## Licence

Open-source software under the [MIT Licence](LICENSE.txt). FIT files are read and written by DAFT.fit's own codec (`src/fit/`), from the FIT protocol; WebUSB ANT+ uses `web-ant-plus` (MIT).
---

## daft.fit Decentralized Backend (Nostr + Blossom)

This build combines **DAFT.fit**'s indoor/outdoor training, BLE/ANT+ trainer control, W'/CP/readiness models, and multi-platform UI with a **daft.fit** decentralized backend (`src/daft-backend/`):

* **Standalone `kind 1301` Nostr manifests + Blossom blobs:** Publishes public or followers-only (`activity.enc.v1` + AES-256-GCM + NIP-44 v2) telemetry blobs to Blossom and signed `kind 1301` events to Nostr relays; there is no account server.
* **NIP-59 gift-wrapped (`kind 1059`) & NIP-44 (`kind 1303`) key grants:** Supports follower epoch key distribution, single-ride DEK grants, and key rotation on revocation.
* **NIP-49 (`ncryptsec1`) backups & `#invite=` links:** Portable encrypted secret-key backups and one-tap pilot onboarding links.
* **Pilot server stack (`deploy/daft-fit-pilot/`):** Includes Caddy, `nostr-rs-relay`, and `blossom-server` configurations for running a private/club backend.

Run the daft.fit backend test suite with:

```bash
npm run test:daft
```
