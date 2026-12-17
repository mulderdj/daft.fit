# DAFT.fit documentation plan

How to get from `DOCS_AUDIT.md` to a documentation suite that is correct and stays correct.

| | |
|---|---|
| Based on | `DOCS_AUDIT.md`, tree `fdc88ef` (same content as `origin/main` at `dc055cd`), version 0.2.3 |
| Date | 2026-12-17 |
| Method | Every ranked finding was read again in the code. Nothing was built, run or tested on a device |
| Changed so far | Nothing but this file |

**Words used.** *PR 0.3* is the third pull request of Batch 0. *D1* is a decision for the maintainer (§1.2). *V1* is a check to run (§1.5). Sizes are S, M or L.

**Copying commands.** In a table the raw file shows `\|` where the command needs a plain `|`. The rendered page shows it right.

## Summary

- **Batch 0 comes first, and the privacy page is its most urgent part.** The shipped privacy page, some in-app text, the pilot relay stack and the Android release manifest are wrong. Docs written before those are fixed would be wrong too, or would change straight away.
- **Nine decisions are taken** (§1.2): every recommendation was accepted.
- **The pilot relay needs more than new event kinds.** Its list of allowed authors also refuses circle invitations and live updates, because those are signed with one-time keys (§1.3).
- **The re-check found mistakes in the audit itself.** They are corrected in §1.4. Use those values, not the audit's.

---

# 1. Pre-doc triage

## 1.1 The 12 ranked findings

### Fix before documenting

| # | Finding | Fix | PR | Size |
|---|---|---|---|---|
| 1 | Shipped privacy page is wrong | Rewrite `src/privacy.html` with the checklist in §3.2. Also fix the same errors in the app's own text (N1) | 0.8 | M |
| 6 | `daftfit://rider` links open nowhere. Desktop claims the whole scheme but handles only `pair`; circle, challenge, cp and club links are dropped silently | Route all allowed hosts on Android and desktop, always to a preview (D4) | 0.4 | M |
| 7 | Release APKs refuse phone pairing on Android 17. Computers that are already paired stop syncing too | Declare `ACCESS_LOCAL_NETWORK` in the main manifest, and ask for it only when the rider connects a computer (D2) | 0.2 | M |
| 9 | `ws://` and `http://` on a private network pass validation, but every built app blocks them | Refuse them in built apps, and tell riders who saved one (D3) | 0.3 | M |
| 10 | Google Fonts code left in the service worker | Remove it, and let old `daft-fonts` caches be deleted | 0.8 | S |
| 11 | Barlow Condensed has no licence file | Add the upstream OFL text | 0.1 | S |

Plus one item the audit listed outside the ranking (§3.3): the **`deploy/daft-fit-pilot` stack**, PR 0.6, size M. See §1.3.

### Fix during documentation

| # | Finding | Where | PR |
|---|---|---|---|
| 2 | User guide denies the Garmin and intervals.icu connectors | One-line corrections in both guides and the README now; then `docs/user/connectors.md` | 1.1, 3.2, 3.4 |
| 3 | Guides say keys can be plain text | One-line corrections in both guides now; then `docs/architecture/security.md` and the comment in `src/storage/key-vault.js:15-19` | 1.1, 1.4 |
| 4 | README describes retired encrypted activities, kind 1303 and `#invite=` | README; M1 and M2 go to the archive | 0.6, 1.1, 3.7 |
| 5 | `INVARIANTS.md` is partly untrue | `docs/architecture/invariants.md`, with only rules the code keeps | 1.7 |
| 8 | No "delete everything"; limits of removing a rider | Document exactly what is removed, and how to wipe each platform (D5) | 0.8, 1.4, 3.4 |

Stale code comments count here too: `src/connectors/transport.js:12` names `HeadlessBridge.java`, which is `HeadlessRunner.java` (PR 2.5), and `src/daft-backend/deep-links.js:3-4` (PR 0.4).

Wording for #3: "a **new** key is never written in plain text". A plain key left by an old version stays readable when no sealer works (`key-vault.js:322-341`).

### Defer

| # | Finding | Until then |
|---|---|---|
| 12 | App starts in English whatever the device language | Document: "starts in English; choose your language in the first setup step or in Settings" (D9) |

Also deferred, as technical debt that doesn't block the docs:

| Item | Why it can wait |
|---|---|
| Delete `epochs.ts` and the unused half of `crypto.ts`, `nostr.ts`, `types.ts` | No callers. The protocol reference leaves them out, and an ADR says so |
| `getEndpoints()` old shape; `@garmin/fitsdk` in `jest.config.js:30`; unused `strava` and `trainingPeaks` fields and logo files; google-services hooks in `android/app/build.gradle:74-79`; old `example.*` hosts dropped when read (`src/daft-backend/sharing.js:32`) | Invisible to readers. `network.md` says that no push service is used |
| Gemini and map keys are ordinary settings, not sealed (`src/models/models.js:1593`, `:1611`) | The security page says so plainly. Sealing them is a later improvement |
| Day comments UI that nothing can open (`src/views/training/day-dialog.js:111`) | Not documented |
| `file_paths.xml` shares more than needed | Security follow-up |

## 1.2 Decisions

**Decided on 2026-12-17:** the maintainer accepted all nine recommendations below. So PR 0.7 is dropped (D5).

| # | Question | Recommendation | Blocks |
|---|---|---|---|
| D1 | Privacy page in English only, or also French and Dutch? | Correct the English page now; add `privacy.fr.html` and `privacy.nl.html` in Batch 3 | 3.6 |
| D2 | Declare the Android 17 permission before or after a device check? | **Declare now.** Older Android versions never ask for it. Document Android 17 as "not yet tested" until V2 passes | 0.2 |
| D3 | `ws://` and `http://` on a private network: refuse, or allow? | **Refuse in built apps;** keep them on the dev server. Allowing them would weaken the content policy for everyone. `wss://` with an own certificate is the way to go. On Android 17 that is unproven until V2 | 0.3 |
| D4 | Links: fix both platforms, or document "paste only"? | **Fix both.** Never follow or join without a tap | 0.4 |
| D5 | Add "Delete everything on this device" first? | Not now. Document the manual way. If yes, it goes before PR 0.8 | 0.8 |
| D6 | ANT+ can't be reached: its only control is hidden (N2). Restore it, or drop the claim? | **Drop the claim now,** restore it later as a feature with hardware checks | 0.5 |
| D7 | Is the pilot stack still supported? | Yes, as "run your own relay", once PR 0.6 is tested | 0.6 |
| D8 | Who may write to the pilot relay? (§1.3) | Open writing, only for an address shared inside the club, with a disk quota. Keep the rider list on the file server. For a closed relay, choose one that allows writing by signed-in key: the app already answers that request | 0.6 |
| D9 | Is starting in English intended? | Keep for now | – |

**Esri map tiles.** The app contacts Esri whenever a map is shown, without asking. The plan discloses this. Changing the default map is a product choice outside this plan.

## 1.3 The pilot relay stack

Adding the missing kinds to `nostr-relay.toml:29` is necessary but **not enough**.

| Problem | Evidence | Fix |
|---|---|---|
| Kinds 8, 1305, 10008, 30000, 30009, 30078 are refused | `nostr-relay.toml:29` | `event_kind_whitelist = [5, 8, 1059, 1301, 1305, 10002, 10008, 30000, 30009, 30078]` |
| `pubkey_whitelist` refuses every circle invitation and live update. They are signed with one-time keys, which can't be listed beforehand | `src/daft-protocol/circles.ts:283`, `src/daft-protocol/live-beacon.ts:85-88` | D8 |
| 16 KB event limit is too small. A follow list passes it at about 40 people who follow each other. At the app's own limit (1000 follows and 1000 followers) it is about 440 KB, more with long names | `nostr-relay.toml:25`; `src/daft-protocol/follow-list.ts:17` | Raise `max_event_bytes` to 1048576 and both websocket limits above it |
| Uploads stop at 10 MB; the app allows 16 MiB | `deploy/daft-fit-pilot/Caddyfile:29-31`, `blossom-client.js:22` | `max_size 17MB` |
| Map tiles are blocked by this stack's content policy | `deploy/daft-fit-pilot/Caddyfile:15` | Use the policy from the main `Caddyfile` |
| `blossom-server:latest` can change without notice | `.env.example:10`, both compose files | Pin a version |
| README: wrong folder, invite links and setting names that don't exist | `deploy/daft-fit-pilot/README.md:22`, `:29-34` | Rewrite |

How the relay and file server apply these settings comes from general knowledge, not from this repo. V14 and V15 test it.

**Risk of D8:** anyone who learns the address can write to an open relay, fill its disk or slow it down. If `messages_per_sec = 5` counts for the whole server, as we think it does, one outsider could lock out the club. V14 checks that. If so, raise it and limit each address in Caddy. The guide must state this risk.

## 1.4 New findings and audit corrections

**New findings**

| # | Finding | Evidence | Where fixed |
|---|---|---|---|
| N1 | The app says everything sent to the suggested servers is encrypted. Public rides, relay lists, awards and challenge definitions are not. The setup says "Nothing leaves this device unless you share it", but maps contact Esri | `src/i18n/locales/en.js:121`, `:2755`; same keys in fr and nl; comment in `share-endpoints.ts:39-43` | 0.8 |
| N2 | ANT+ can't be used. The heart-rate card is hidden by `ant-not-supported`, and no trainer control exists on the page. README, user guide and privacy page promise it | `src/index.html:982`, `src/css/settings.css:412` | 0.5 |
| N3 | Error texts send people to "Account, AI access". It is under **Settings, Connectors** | `electron/ai-contract.cjs:38-42`, `server/mcp/client.mjs:10`, `server/mcp/index.mjs:24` | 0.5 |
| N4 | The backup setting says "while DAFT.fit is open". On Android it also runs with the app closed | `en.js:896`, `src/background/run.js:16` | 0.8 |
| N5 | With relays set, the app publishes a public relay list by itself, at start and about weekly | `src/daft-backend/peer-relays.js:86-99` | Document in 0.8 and 1.2 |
| N6 | README's first image is missing | `README.md:1` points to `lockup.png`, which was deleted | 0.1 |
| N7 | The content policy is kept by hand in four places, and the pilot copy has drifted | `Caddyfile:29`, `vite.config.mjs:67-77`, `electron/app-csp.cjs:4-15`, pilot `Caddyfile:15` | Test in 0.6 |
| N8 | The walkthrough describes the removed account server, and its capture script can't work any more | `docs/walkthrough/README.md:183-258`, `docs/walkthrough/capture.js:8-50` | 3.7 |
| N9 | Every picture in `docs/img` and the walkthrough dates from 2026-12-04, before the redesign. Ten in `docs/img` aren't used | one commit, `c087d34` | 3.5 |
| N10 | On Android, Back on the privacy page sends the app to the background. The only way back is a link in the footer | `src/index.html:1491`, `MainActivity.java` (`handleOnBackPressed`) | 0.8 |
| N11 | The finished Android app has more permissions than its main manifest: plugins and WorkManager add `ACCESS_COARSE_LOCATION`, `BLUETOOTH`, `BLUETOOTH_ADMIN` and `RECEIVE_BOOT_COMPLETED` | A merged manifest from an earlier local build | Document in 0.8 and 1.2 |

**Corrections to `DOCS_AUDIT.md`**

| Audit says | Correct |
|---|---|
| §2.2: rider database is version 6 | **Version 10** (`src/db.js:545`). 6 is only the function's default |
| §2.2: four other databases | Seven. Add `daftfit-phone-sync`, `daftfit-phone-writes` (`phone-service.js:41`, `:72`) and `daftfit-phone-queue` (`phone-sync.js:49`) |
| §1.2, §5.2: ANT+ works on web and desktop | No rider can reach it (N2) |
| Finding 7: "probably can't host" | Certain in the code: it refuses before opening a socket (`PhoneLinkPlugin.java:78-80`). Only Android's own behaviour is untested |
| §4.3: the wrapping key is "left behind" | It is shared by all riders, so keeping it is right |
| §7.1: `mcp-coach.md` matches the code | Wrong place in Settings (N3) |
| §7.2: "eight more palettes" | Ten in all, Material You included (`src/models/models.js:387`) |

## 1.5 Checks for every unverified item

This covers §7.5 of the audit and each `[unverified]` mark elsewhere in it. **Needed by** names the PR that can't state the fact before the check. If a check can't be done, the doc says "not tested on real hardware". Results and dates go into `docs/roadmap.md`, which PR 0.1 creates for this.

**Safety.** Use throwaway riders and keys. `npm run desktop` uses the real data folder; on Linux put `XDG_CONFIG_HOME=$(mktemp -d)` in front of it. Use a spare phone or an emulator where a step uninstalls the app, because that deletes the rider's data.

### Settled by reading the code

| Item | Answer |
|---|---|
| `privacy.html` against real network use | Wrong; see #1 and N1 |
| ANT+ in the Android app | No. It exists only through WebUSB, and the control is hidden (N2) |
| Full wipe on desktop | Delete `~/.config/DAFT.fit` (Linux) or `%APPDATA%\DAFT.fit` (Windows). Backups in `Documents/DAFT.fit Backups` and the keychain entry stay. V4 confirms it |
| Setup asks for a backup | No. The setup steps don't mention it |

### Commands and builds

| # | Check | Exactly | Pass | Needed by |
|---|---|---|---|---|
| V1 | Gates at this commit | `npm ci --no-audit --no-fund && npm audit --omit=dev --audit-level=high && npm run typecheck && npm run lint && npm run build && npm test && npm run test:daft`; then `npm run test:electron` (needs a display); then `cd android && ./gradlew testDebugUnitTest` (JDK 21). Or read CI: `gh run list --workflow ci.yml --commit $(git rev-parse HEAD)` | All exit 0 | 0.1 |
| V1b | Visual check | `npx vite --port 1234 --strictPort`, then in a second terminal `npm run check:visual -- --url http://localhost:1234 --langs en,fr,nl` (set `CHROME_PATH` if needed) | Exit 0 | 0.5, 0.8 |
| V2a | Release APK declares the permission | `DAFT_DEBUG_KEYSTORE=<keystore> npm run android:apk:release`, then `<sdk>/build-tools/<version>/aapt2 dump permissions android/app/build/outputs/apk/release/app-release.apk \| grep -c ACCESS_LOCAL_NETWORK`. Keep the full permission list for `permissions.md` | 0 before the fix, 1 after | 0.2, 1.2 |
| V3 | Garmin and intervals.icu from a browser | Commands below the table | No `Access-Control-Allow-Origin` in the answer: document "Android and desktop only", as the app already says. If it is allowed, try a real sync in Chrome too | 2.5, 3.2 |
| V4 | Desktop wipe | `export XDG_CONFIG_HOME=$(mktemp -d); npm run desktop`; make a rider; quit; `ls $XDG_CONFIG_HOME/DAFT.fit`; delete that folder; start again. Repeat on Windows with `%APPDATA%\DAFT.fit` | Welcome screen appears | **0.8**, 1.4, 3.4 |
| V5 | User guide against the app. The audit's open item is §3–7; the rest is included because it moves too | `npm start`, open `http://localhost:1234/?simulate&history`, follow `docs/user-guide.md` lines 25–392; find each named control on screen and in `src/i18n/locales/en.js` | Each sentence marked right, wrong or needs hardware | 3.1–3.4 |
| V6 | Walkthrough | None. It is stale by reading (N8) and will be removed | – | 3.7 |

```sh
curl -si -X OPTIONS 'https://personal.connectapi.garmin.com/personalapitoken-service/personal-api/personal-api-key/token' \
  -H 'Origin: https://rides.example.org' -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: authorization,content-type' | grep -iE '^HTTP|access-control'
# run again with GET and PUT
curl -si -X OPTIONS 'https://intervals.icu/api/v1/athlete/0' \
  -H 'Origin: https://rides.example.org' -H 'Access-Control-Request-Method: GET' \
  -H 'Access-Control-Request-Headers: authorization' | grep -iE '^HTTP|access-control'
```

### Phone and computer

Start with `npm run android:apk && adb install -r android/app/build/outputs/apk/debug/app-debug.apk` unless the row says otherwise.

| # | Check | Steps | Pass | Needed by |
|---|---|---|---|---|
| V2 | Pairing on Android 17 | `adb shell getprop ro.build.version.sdk` prints 37 or more. Install the **release** APK with the fix. Settings → Devices & sync → Connect a computer → Show code; allow the prompt; pair; sync. Then on a fresh install, refuse the prompt. Then update over an install that is already paired, open the app, switch away and back. Then, with the permission refused and later allowed, use a relay at `wss://<home network address>` | Allowed: it connects, and `adb shell dumpsys package fit.daft.app \| grep ACCESS_LOCAL_NETWORK` shows `granted=true`. Refused: a clear message, no crash. No prompt at app start. Note what happens to a relay on the home network | Claims "works on Android 17" and D3 |
| V7 | Pairing and sync over Wi-Fi | `npm run desktop:dist`, start the AppImage. Show the code, paste the link, compare the digits, Allow. Open a ride. Try to plan before and after turning on *Edit plan*. Restart both. Revoke | Same digits; full chart; plan refused, then accepted once; reconnects without a code; revoke removes the copy | 1.5, 3.2 |
| V7b | Server on the phone | `cd android && ./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=fit.daft.app.phonelink.PhoneLinkDeviceTest` (removes the app's data) | Green | 1.5 |
| V8 | Windows | Build through Actions → Builds → Run workflow, install, click a `daftfit://pair` link, repeat V7 | The link opens the app; pairing works | 1.6 |
| V9 | Hotspot and Tailscale | Airplane mode on, hotspot on, repeat V7. Then Tailscale on both, sync once at home, phone on mobile data, Sync now | Both sync | 3.2 |
| V10 | Desktop GPS | `npm run desktop`; add GPS; wait 60 s; watch outbound hosts in a network monitor | A position: document it, with any service contacted. An error: "not supported on desktop" | 1.6 |
| V11 | Outdoor ride, screen off, with live beacon | Two riders in one circle on one relay. A rides 15 min with the screen off; B watches. `adb shell dumpsys activity services fit.daft.app \| grep -A3 RideService` | No gap in the track over 10 s. B never sees a position older than 60 s. Nothing shows inside a privacy zone | 2.4, 3.3 |
| V12 | Android look | Android 15: all three themes with the system dark and light, `adb exec-out screencap -p > bar.png`. Android 13 or later: launcher icon, themed icon, splash | Icons readable; mark not cut off | Roadmap only |
| V23 | Backup and restore | On Android, desktop and Chrome: throwaway rider, two rides, set a passphrase, *Back up now*. Restore the file on a fresh install of another platform. Restore the key text separately | Rides, `.fit` files, settings and key are back; pairing has to be done again | 1.5, 3.4 |
| V24 | Background work on Android | Choose a backup folder, set daily, close the app. `adb shell dumpsys jobscheduler \| grep -A20 fit.daft.app`, then `adb shell cmd jobscheduler run -f fit.daft.app <job id>` | A backup appears, and a due notification shows, with the app closed | 0.8, 3.4 |

### Hardware

| # | Check | Steps | Pass | Needed by |
|---|---|---|---|---|
| V13a | FTMS trainer | Sensor panel → Record packets. ERG 100, 200, 100 W; resistance; slope 0, 5, −2 %; Stop; out of range for 30 s and back. Save the log | Follows within about 10 s, releases on Stop, reconnects within about a minute | 2.2 |
| V13b | Tacx without FTMS | As V13a | Log shows FE-C, and it follows | 2.2 |
| V13c | Each sensor: heart rate, power, speed and cadence, Moxy, CORE, OpenBikeControl | Connect, ride 2 min, disconnect, restart the app | Believable value; reconnects. Note brand and model | 2.2 |
| V13d | Treadmill, foot pod, Stryd | Hold Play, pick a treadmill run; change speed and incline; 3 min each | Pace within about 5 % of the display | 2.2, 3.1 |
| V13e | ANT+ (only if D6 restores it) | A stick with a strap or trainer, in Chrome and on desktop. Desktop has no USB chooser today, so expect it to fail there | Live value | – |

### Servers and outside services

| # | Check | Exactly | Pass | Needed by |
|---|---|---|---|---|
| V14 | Relay | In `deploy/daft-fit-pilot` with a filled `.env`: `docker compose -f docker-compose.pilot.yml config -q && docker compose -f docker-compose.pilot.yml up -d`. Run `node scripts/relay-probe.mjs wss://relay.<domain>` (made in PR 0.6): one event of each kind in §1.3, with 1059 and 30078 also from a one-time key, and one follow list with 1000 follows and 1000 followers. Send faster than 5 a second from a second address. Then two riders: invite, post, comment, live, challenge, take back | Every event gets `OK true`; nothing refused in `docker compose -f docker-compose.pilot.yml logs`; the second address doesn't block the first | **0.6**, 1.3, 2.8 |
| V15 | Blossom | Share a 15 MiB file to a circle; open it as the second rider; take it back; `curl -sI https://blossom.example.org/<sha256>`. Upload with an unlisted key | Opens; then 404; unlisted key refused | **0.6**, 1.3, 2.8 |
| V16 | Pilot web app | Open it with the console open; show a map in the default and the vector style | No content policy errors | **0.6**, 2.8 |
| V17 | Garmin, live | Connectors → Garmin → own key → Sync Now; open a ride; look at health data; Disconnect. On desktop and Android | Activity has a chart; some wellness filled; rides stay after the wipe | 2.5, 3.2 |
| V18 | intervals.icu, live | Own test key; plan a workout; move it there; delete it here; Sync Now each time | Each change arrives once | 2.5, 3.2 |
| V19 | Map providers' terms | For each host in `route-map.js` and `vector-basemap.js`, read the current terms. Compare the attribution the map shows | A dated table: allowed, attribution, limits, link | 1.2 |
| V20 | Garmin and intervals.icu terms | Read the current terms. Confirm both base addresses | Dated note; the in-app notice still right | 2.5 |
| V21 | Suggested public servers | `for h in relay.damus.io nos.lol relay.primal.net; do curl -s -H 'Accept: application/nostr+json' https://$h \| head -c 600; echo; done`; `curl -sI https://blossom.primal.net`; `curl -sI https://cdn.satellite.earth`; read their policies | Limits for kinds, size and retention noted | 1.2, 3.3 |
| V22 | Gemini model | `curl -s -H 'x-goog-api-key: <KEY>' 'https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000' \| grep tts` | `gemini-2.5-flash-preview-tts` is listed | 1.2 |

---

# 2. Target tree and file definitions

## 2.1 Tree

```
README.md                         Landing page
src/privacy.html                  In-app privacy page (+ privacy.fr.html, privacy.nl.html: D1)
docs/
  README.md                       Index by reader
  roadmap.md                      Open work and open checks only
  user/
    getting-started.md            sensors-and-trainers.md      riding.md
    running.md                    workouts-and-tests.md        training.md
    ride-analysis.md              gear.md                      connectors.md
    phone-and-computer.md         sharing.md                   live-beacon.md
    challenges.md                 ai-coach.md                  account-and-backup.md
    settings.md                   troubleshooting.md           glossary.md
  architecture/
    overview.md                   state-and-events.md          storage.md
    platforms.md                  security.md                  state-machines.md
    invariants.md
  reference/
    network.md                    permissions.md               nostr-events.md
    blossom.md                    circles.md                   live-beacon.md
    challenges.md                 links.md                     pairing-and-sync.md
    backup-file.md                metrics.md                   hardware.md
    fit-and-files.md              connectors.md                ai-access.md
    native-bridges.md
  contributing/
    getting-started.md            testing.md                   conventions.md
    recipes.md                    i18n.md                      design-system.md
    documentation.md
  operations/
    self-hosting.md               relay-and-blossom.md         release.md
  decisions/
    README.md                     0001-local-first.md          0002-phone-is-the-authority.md
    0003-nostr-and-blossom.md     0004-circles-replace-followers-only.md
    0005-own-fit-codec.md         0006-file-url-in-public-records.md
    0007-fixed-android-signing-key.md
  img/                            New pictures only
  archive/                        Old plans, specs and research, unchanged
deploy/daft-fit-pilot/README.md   Short; points to operations/relay-and-blossom.md
```

**Split by reader.** *user* is for riders: no file names, no kind numbers. *reference* holds facts in tables, for integrators and contributors. *architecture* explains how and why. Each fact lives in one place and is linked from elsewhere.

In the tables below, paths under `src/` are written in full the first time; folders such as `connectors/` mean `src/connectors/`.

## 2.2 Root and in-app pages

| File | Audience | Scope | Source of truth | Action |
|---|---|---|---|---|
| `README.md` | All | What the app is, platforms, quick start, links, licence with third-party fonts. Excludes feature detail and Docker certificates | `package.json`, `docs/README.md`, `LICENSE.txt`, `packages/ui/fonts/OFL-*.txt` | rewrite |
| `src/privacy.html` | User | What stays on the device, what leaves it, to whom and when; permissions; deleting data. Excludes cryptographic detail | In PR 0.8: the code files listed for `network.md` and `permissions.md` in §2.5, plus `src/riders.js` and `src/models/models.js` (rides kept). From PR 1.2: `docs/reference/network.md` and `permissions.md` | rewrite |
| `src/privacy.fr.html`, `src/privacy.nl.html` | User | Translations of the same page. Exclude anything the English page doesn't say | `src/privacy.html` | create (D1) |
| In-app texts N1–N4 | User | Only the wrong sentences. Excludes other rewording | `src/i18n/locales/{en,fr,nl}.js`, `electron/ai-contract.cjs`, `server/mcp/*.mjs` | update |
| `deploy/daft-fit-pilot/README.md` | Maintainer/Integrator | Start the stack in a few steps. Excludes explanation | Files in the same folder | rewrite |
| `CLAUDE.md` | Contributor (agents) | Out of scope; it has uncommitted changes by the maintainer | – | leave alone |
| `docs/README.md` | All | Index by reader, one line per page. Excludes content of its own | The tree | create |
| `docs/roadmap.md` | Maintainer/Integrator | Open work and open checks from §1.5. Excludes finished phases | Maintainer; §1.5 | create in 0.1 with the open checks; finish in 3.7 from `roadmap-2026-11.md` |

## 2.3 `docs/user/`

Audience for all: **User**. Control names must match `src/i18n/locales/en.js`.

| File | Scope | Source of truth | Action |
|---|---|---|---|
| `getting-started.md` | Install, first start, setup, language, offline use. Excludes self-hosting | `src/views/welcome.js`, `views/rider-setup.js`, `views/compatibility.js`, `views/language-select.js` | create, from user guide §1–2 |
| `sensors-and-trainers.md` | Connect, choose sources, lost connections, trainers that work. Excludes protocol detail | `src/ble/devices.js`, `ble/web-ble.js`, `views/device-list.js`, `src/index.html` (device cards) | create, from §3 |
| `riding.md` | Ride page, screens, tiles, modes, Power Match, fuelling, voice, keyboard, GPS rides, saving. Excludes running | `src/layout/tiles.js`, `views/keyboard.js`, `src/power-match.js`, `src/fuelling.js`, `src/voice-coach/` | create, from §4 and §10 |
| `running.md` | Choosing an activity, treadmill, foot pods, pace, run screens. Excludes pace and load formulas | `src/activity-kind.js`, `layout/tiles.js:236-281`, `ble/protocols/rsc.js` | create |
| `workouts-and-tests.md` | Library, fitness tests, file formats, routes, virtual partner. Excludes how results are calculated | `src/workouts/`, `src/tests/`, `src/course.js`, `src/partner.js` | create, from §5 |
| `training.md` | Feed, calendar, goals, readiness, progress cards, load, personal bests. Excludes formulas | `src/training/`, `views/training/training-page.js` | create, from §6 |
| `ride-analysis.md` | Map, charts, intervals, crop, imports, hiding duplicates. Excludes definitions of each metric | `src/analysis/`, `views/analysis/`, `training/crop-ride.js`, `training/fit-import.js` | create, from §7–8 |
| `gear.md` | Bikes, service interval, shoes, defaults. Excludes single parts such as chains, which the app doesn't track | `training/bikes.js`, `training/shoes.js`, `views/bikes-panel.js`, `views/shoes-panel.js` | create |
| `connectors.md` | Garmin and intervals.icu: get a key, what comes in, what goes back, expiry, removal, platforms. States that Strava isn't supported. Excludes endpoints and rate limits | `src/connectors/`, `views/connectors-settings.js` | create |
| `phone-and-computer.md` | Pairing, permissions, when it syncs, conflicts, revoking. Excludes the pairing protocol | `views/phone-connect.js`, `src/daft-backend/phone-grants.js` | create, from §10 |
| `sharing.md` | Choosing servers, public or circle, privacy zones, following, circles, comments, group rides, taking a post back and its limits. Excludes live position, challenges and running a server | `daft-protocol/share-privacy.ts`, `views/sharing-settings.js`, `views/circles-panel.js`, `views/following-panel.js` | create |
| `live-beacon.md` | Start, who sees it, coach mode, privacy zones, stop. Excludes encryption and event format | `src/live-share.js`, `views/live-now.js` | create |
| `challenges.md` | Join, studio, quests, trophies, what "witnessed" means and doesn't mean. Excludes the definition format and grading rules | `views/challenge-studio.js`, `views/challenges-panel.js`, `daft-backend/clubs.js` | create |
| `ai-coach.md` | Key, connecting an AI app, tools, plan rules. Excludes the socket protocol | `electron/ai-contract.cjs`, `server/mcp/tools.mjs`, `src/coach/plan-check.js` | create, moved from `docs/mcp-coach.md` |
| `account-and-backup.md` | The account key, backup text and file, restore, riders, removing a rider, deleting everything per platform. Excludes the file format and how keys are sealed | `src/backup/`, `src/riders.js`, `views/backup-panel.js` | create, from §2 |
| `settings.md` | Each section: themes, palettes, maps and their keys, notifications, background sync, rides kept. Excludes server and connector set-up | `views/settings-sections.js`, `src/models/models.js`, `src/notify/settings.js`, `src/background/settings.js` | create, from §9 |
| `troubleshooting.md` | Symptom and remedy. Excludes server operation and build problems | Error texts in `src/i18n/locales/en.js` | create, from the old table |
| `glossary.md` | Short meanings. Excludes formulas | `term.*` keys in `src/i18n/locales/en.js` | create, from the old glossary |

## 2.4 `docs/architecture/`

Audience for all: **Contributor**, also Maintainer/Integrator for `security.md`.

| File | Scope | Source of truth | Action |
|---|---|---|---|
| `overview.md` | Local-first model, folders, start sequence, what runs where. Excludes storage detail | `src/index.js`, `src/daft-backend/index.js`, `vite.config.mjs` | create, from developer guide §1, 3, 4 |
| `state-and-events.md` | Event bus, models, custom elements, event list. Excludes trainer and pairing states | `src/functions.js`, `src/db.js`, `src/models/models.js` | create, from developer guide §4 |
| `storage.md` | Databases, stores, keys, mirror, versions, how to add a store, what removal deletes. Excludes key sealing and the backup format | `src/storage/`, `src/db.js:545`, `src/riders.js`, `src/backup/folders.js`, `src/daft-backend/{device-sync,phone-service,phone-sync,index}.js` | create, from developer guide §11 |
| `platforms.md` | Feature table per platform, how platforms are told apart, service worker, background work. Excludes permissions and build steps | `src/platform/`, `electron/main.cjs`, `AndroidManifest.xml`, `src/sw.js`, `src/sw-register.js` | create |
| `security.md` | What is protected from whom, key lifecycle, sealers, content policy, known limits. Excludes byte formats | `src/storage/key-vault.js`, `src/connectors/vault.js`, `KeyVaultPlugin.java`, `electron/{main,app-csp}.cjs`, `network_security_config.xml`, `scripts/lint-boundaries.mjs` | create |
| `state-machines.md` | Diagrams: ride clock, vault, trainer session, pairing, phone queue, outbox, circle keys, app update, background jobs on Android. Excludes message formats | `src/watch.js`, `key-vault.js`, `src/ble/session.js`, `pairing-v2.ts`, `phone-queue.js`, `share-outbox.js`, `share-circles.js`, `sw-register.js`, `src/background/`, `BackgroundWorker.java`, `HeadlessRunner.java` | create |
| `invariants.md` | Rules the code keeps, each with the file or test that enforces it. Excludes code style | `src/daft-protocol/challenges.ts:31-32`, `workout-record.ts`, `scripts/lint-boundaries.mjs` | create; replaces `docs/daft-fit/INVARIANTS.md` |

## 2.5 `docs/reference/`

Audience for all: **Maintainer/Integrator** and **Contributor**.

| File | Scope | Source of truth | Action |
|---|---|---|---|
| `network.md` | **The one list of outside hosts:** purpose, trigger, data sent, default or opt-in, offline behaviour, provider terms. Includes what the content policy allows. Excludes event and file formats | `relay-client.js`, `blossom-client.js`, `connectors/transport.js`, `electron/connector-http.cjs`, `route-map.js`, `vector-basemap.js`, `map-cache.js`, `gemini-speech.js`, `share-endpoints.ts`, `peer-relays.js` | create |
| `permissions.md` | Each Android, browser and desktop permission, why and when. Excludes hosts and what is sent to them | `android/app/src/main/AndroidManifest.xml`, the plugins' manifests in `node_modules/@capacitor*/`, `android/variables.gradle`, `LocalNetworkAccess.java`, `electron/main.cjs` | create |
| `nostr-events.md` | Kinds, tags, content, visibility, limits, relay choice, outbox, conflicts. Excludes circle message bodies | `src/daft-protocol/*.ts` except `epochs.ts`; `share-outbox.js`, `peer-relays.js` | create |
| `blossom.md` | Upload, fetch, hashes, limits, removal and its limits. Excludes running a server | `blossom-client.js`, `share-posts.js`, `share-circles.js` | create |
| `circles.md` | Keys, epochs, members, message types, files. Excludes the event table and relay choice | `circles.ts`, `share-circles.js`, AES helpers in `crypto.ts` | create |
| `live-beacon.md` | Binding, encryption, timing, privacy rules. Excludes how to use it | `live-beacon.ts`, `live-beacon.js`, `share-privacy.ts` | create, from `spec-live-beacon.md` |
| `challenges.md` | Definition v1 and v2, grading, segments, proof, witness, trust levels. Excludes how to use the studio | `challenges.ts`, `challenge-grader.js`, `segment-matcher.js`, `witness.js`, `clubs.js`, `studio-bundle.js` | create, from the studio plan §3 |
| `links.md` | Every `daftfit://` link, parameters, limits, platform table. Excludes the pairing handshake | `deep-links.js`, `relay-lists.ts`, `pairing-v2.ts`, `AndroidManifest.xml`, `MainActivity.java`, `electron/pairing-transport.cjs` | create |
| `pairing-and-sync.md` | Link, handshake, messages, scopes, conflicts, limits, error codes. Excludes the screens on both devices | `pairing-v2.ts`, `device-relay.ts`, `device-sync.ts`, `blob-sync.ts`, `phone-*.js`, `PhoneLinkServer.java`, `electron/pairing-transport.cjs` | create |
| `backup-file.md` | `.daftbackup` format, contents, what is left out, schedule. Excludes how to make and restore a backup | `src/backup/`, `electron/backup-folder.cjs` | create, from `spec-encrypted-backup.md`; keep the section names that comments cite |
| `metrics.md` | Formula, inputs, limits and edge cases for each metric. Explains the two decoupling values. Excludes how to read the charts | `src/analytics.js`, `training/{summary,load,load-sources,rider-model,readiness,run-progress,run-threshold}.js`, `analysis/{ride,run,climbs}.js` | create |
| `hardware.md` | Services, characteristics, control order, commands, timings, tested devices. Excludes how to connect a sensor | `src/ble/`, `src/ant/devices.js`, `src/power-match.js`, `src/spin-down.js` | create |
| `fit-and-files.md` | FIT codec, import, export, crop, workout and route formats. Excludes workout design and grading | `src/fit/`, `training/{fit-import,fit-records,crop-ride,track-activity}.js`, `src/workouts/` | create, from developer guide §6 |
| `connectors.md` | Endpoints, tokens, rate limits, source order, deleted rides. Excludes getting a key | `src/connectors/`, `electron/connector-http.cjs`, `HeadlessRunner.java` | create |
| `ai-access.md` | Local socket, key hash, scopes, allowed fields, error codes. Excludes setting up an AI app | `electron/ai-*.cjs`, `server/mcp/`, `src/coach/` | create |
| `native-bridges.md` | `window.daftDesktop` and the Capacitor plugins: methods, arguments, errors. Excludes the pairing protocol | `electron/preload.cjs`, `src/platform/android/plugins.js`, `android/app/src/main/java/fit/daft/app/**/*Plugin.java` | create |

## 2.6 `docs/contributing/`, `operations/`, `decisions/`

| File | Audience | Scope | Source of truth | Action |
|---|---|---|---|---|
| `contributing/getting-started.md` | Contributor | Tools, versions, environment variables, running each platform, simulator, own HTTPS certificates, known traps (Java version, `patch-package`, Bluetooth on Linux). Excludes release | `package.json`, `vite.config.mjs`, `ci.yml`, `android/variables.gradle`, `electron/main.cjs` | create, from developer guide §2 |
| `contributing/testing.md` | Contributor | Each gate, when to run it, what it doesn't prove; why layout is checked on a bundled build. Excludes device checks, which are in `docs/roadmap.md` | `package.json`, `jest.config.js`, `ci.yml`, `test/visual/check.js` | create, from developer guide §13 |
| `contributing/conventions.md` | Contributor | Code style, boundaries, `auuki` names to keep, branches and pull requests. Excludes writing docs | `biome.json`, `scripts/lint-boundaries.mjs`, `tsconfig*.json` | create, from developer guide §15 |
| `contributing/recipes.md` | Contributor | Add a tile, card, workout, store, setting, sensor. Excludes architecture background | The files each recipe names | create, from developer guide §16 |
| `contributing/i18n.md` | Contributor | Keys, prefixes and their meaning, fallback, adding a language, what the tests miss. Excludes wording style per language | `src/i18n/`, `test/i18n.test.js` | create |
| `contributing/design-system.md` | Contributor | Tokens, themes, palettes, fonts and licences, icons. Excludes page layouts | `packages/ui/`, `src/icons/`, `scripts/icon-sprite.mjs`, `test/brand-tokens.test.js` | create |
| `contributing/documentation.md` | Contributor | The rules in §4. Excludes code style | `scripts/check-docs.mjs`, `test/docs/` | create |
| `operations/self-hosting.md` | Maintainer/Integrator | Docker, certificates, updating. Excludes relays | `Dockerfile`, `docker-compose.yml`, `Caddyfile`, `.env.example` | create, from README and user guide |
| `operations/relay-and-blossom.md` | Maintainer/Integrator | Own relay and file server, who may write, sizes, storage time, backup, erasure. Excludes hosting the web app | `deploy/daft-fit-pilot/` | create |
| `operations/release.md` | Maintainer/Integrator | Version, tag, artifacts, signing and its variables, checks, debug against release APK. Excludes local development builds | `scripts/release.mjs`, `builds.yml`, `android-apk.yml`, `android/app/build.gradle` | create, from developer guide §14 |
| `decisions/README.md` | Contributor | What an ADR is here; the list. Excludes the decisions themselves | The files in the folder | create |
| `decisions/0001-local-first.md` | All but User | Why data lives on the device and there is no account server. Excludes storage detail | `src/index.js`, `src/storage/`; history in `PROJECT_DESCRIPTION.md` and the roadmap | create |
| `decisions/0002-phone-is-the-authority.md` | All but User | Why the phone wins a conflict and a computer can never delete a ride. Excludes the protocol | `device-sync.ts`, `phone-writes.js`, `phone-grants.js` | create |
| `decisions/0003-nostr-and-blossom.md` | All but User | Why these two, and why no chain. Excludes event formats | `relay-client.js`, `blossom-client.js`; `PROJECT_DESCRIPTION.md` | create |
| `decisions/0004-circles-replace-followers-only.md` | All but User | Why kind 1303 and `activity.enc.v1` were retired, and what happens to that code. Excludes the circle protocol | `circles.ts`, `share-circles.js`, unused `epochs.ts`; `spec-phase-9-sharing.md` | create |
| `decisions/0005-own-fit-codec.md` | All but User | Why not Garmin's SDK. Excludes the format | `src/fit/codec.js`, `src/fit/profile.js` | create |
| `decisions/0006-file-url-in-public-records.md` | All but User | Why public workouts carry the file's address, against old invariant 2. Excludes circle posts | `workout-record.ts:95` | create |
| `decisions/0007-fixed-android-signing-key.md` | All but User | Why releases use one fixed debug key, and the risk. Excludes the release steps | `android/app/build.gradle`, `builds.yml` | create |

*All but User* means Contributor and Maintainer/Integrator.

## 2.7 What happens to the existing Markdown

All 51 tracked files. Archived files change only in their first line, which says what replaced them, and in links that the move would break.

| Existing | Action | Where |
|---|---|---|
| `README.md`, `deploy/daft-fit-pilot/README.md` | rewrite | In place |
| `CLAUDE.md` | leave alone | – |
| `docs/user-guide.md` | delete after splitting | `docs/user/`, `operations/self-hosting.md` |
| `docs/developer-guide.md` | delete after splitting | `docs/contributing/`, `docs/architecture/`, `reference/fit-and-files.md`, `docs/operations/` |
| `docs/mcp-coach.md` | move and update | `docs/user/ai-coach.md` |
| `docs/walkthrough/README.md`, with its pictures, video and `capture.js` | delete | What is still right goes to `docs/user/` |
| `docs/daft-fit/INVARIANTS.md` | replace, then archive | `architecture/invariants.md` |
| `docs/daft-fit/PROJECT_DESCRIPTION.md` | archive after taking the decisions out | `docs/archive/daft-fit/` |
| `docs/daft-fit/specs/M1-public-feed.md`, `M2-private-encryption.md` | archive | `docs/archive/daft-fit/` |
| `docs/superpowers/roadmap-2026-11.md` | archive | `docs/archive/`; open items to `docs/roadmap.md` |
| `spec-encrypted-backup.md`, `spec-live-beacon.md`, `spec-following-feed.md` | archive **with their replacement**, because code comments cite them | `docs/archive/specs/` |
| `spec-mcp-coach-local-first.md` | archive in 3.4, because it links to `mcp-coach.md` | `docs/archive/specs/` |
| The other 10 `docs/superpowers/spec-*.md` | archive | `docs/archive/specs/` |
| `docs/superpowers/plans/` (10) | archive | `docs/archive/plans/` |
| `docs/superpowers/specs/` (14) | archive | `docs/archive/specs/` |
| `docs/superpowers/research/` (1) | archive; formulas go to `reference/metrics.md` | `docs/archive/research/` |
| `docs/superpowers/assets/branding/*.pdf` (not Markdown) | move | `docs/archive/assets/branding/` |
| `DOCS_AUDIT.md`, `DOCS_PLAN.md` (untracked) | archive at the end | `docs/archive/docs-2026-12/` |

**Moving breaks comments, not builds.** No test reads a docs file, and no build includes one. These 22 comment lines need the new path in the same PR as the move:

| Cited file | Comments in |
|---|---|
| `spec-encrypted-backup.md` (8) | `src/backup/{backup-file,folders,index,rider-data,schedule}.js`, `src/views/backup-panel.js`, `electron/backup-folder.cjs:1`, `res/xml/data_extraction_rules.xml:4` |
| `spec-following-feed.md` (5) | `daft-backend/{follows,peer-relays,share-circles}.js`, `daft-protocol/{follow-list,relay-lists}.ts` |
| `spec-live-beacon.md` (2) | `daft-backend/live-beacon.js:5`, `daft-protocol/live-beacon.ts:12` |
| `INVARIANTS.md #7` (2) | `daft-protocol/challenges.ts:31-32` |
| `spec-branding.md` (1), branding PDF (1) | `packages/ui/css/tokens.css:145`, `scripts/brand-icons.mjs:4` |
| Walkthrough (2) | Its own `capture.js`; gone with it |
| `challenge-studio-notes.md` (1) | `test/daft-segment-matcher.spec.mjs:2`, by name only; still right after the move |

The untracked `docs/superpowers/daft_fit_challenges_quests_spec.md` is the maintainer's own file. It is not moved or committed.

---

# 3. Phased execution

## 3.1 Order

```
0.1 ─▶ 0.2, 0.3, 0.4, 0.5 ─▶ 0.8 ─▶ Batch 1 ─▶ Batch 2 ─▶ Batch 3
  │    (any order)            ▲
  │    0.7 (only if D5 = yes) ┘
  └──▶ 0.6, alongside: must be done before 2.8, and before 1.3 says "tested"
```

Each PR stands alone, and the app works after each one. New pages are added before old ones are removed, so no topic disappears in between.

**Done for every PR**

1. `npm run docs:check` passes (from PR 0.1).
2. `npm test` passes, because the parity tests read code, config and docs.
3. Every fact was read in the named source at that commit. Anything else is marked "not tested".
4. From PR 1.1, `docs/README.md` lists every page the PR adds, moves or removes, and no page that doesn't exist yet.
5. A moved or deleted page leaves no link behind. Find them with `git grep -n <file name>`.
6. Every check in §1.5 that names this PR has a dated result in `docs/roadmap.md`, or the page says "not tested on real hardware".
7. CI is green.

## 3.2 Batch 0: blockers and privacy page

| PR | Content | Files | Done when |
|---|---|---|---|
| **0.1** Tools and small gaps (M) | `docs:check` and `docs:stale`; check in CI; open-checks list; missing font licence; broken README image and path | `scripts/check-docs.mjs` (new), `package.json`, `.github/workflows/ci.yml`, `docs/roadmap.md` (new, the checks of §1.5), `packages/ui/fonts/OFL-barlow-condensed.txt` (new, copied from the upstream project), `README.md` (line 1; the `src/Metrics` mention) | V1 recorded. The checker passes, with the old docs on its legacy list (§4.2), and fails on a deliberately broken link, path and header. `ls packages/ui/fonts/OFL-*.txt` shows 3 |
| **0.2** Android 17 (M) | Permission in the main manifest (D2). The prompt appears only from *Connect a computer*, not at every start for riders who are already paired | `android/app/src/main/AndroidManifest.xml`, `android/app/src/debug/AndroidManifest.xml` (delete), `PhoneLinkPlugin.java` (an `ask` option), `LocalNetworkAccess.java` (comments), `src/platform/android/phone-link.js`, `src/daft-backend/phone-host.js`, `src/views/connected-computers.js`, `src/i18n/locales/{en,fr,nl}.js`, `test/daft-phone-host.spec.mjs`, `android/app/src/test/java/fit/daft/app/ManifestPermissionTest.java` (new) | V2a gives 1. `./gradlew testDebugUnitTest` and `npx tsx --test test/daft-phone-host.spec.mjs` pass. A start without `ask` never shows a prompt, in a test. V2 done, or "Android 17 not tested" in `docs/roadmap.md` |
| **0.3** Server addresses (M) | Refuse `ws://` and `http://` in built apps (D3). Use a build constant in `vite.config.mjs`, as `__DAFT_APP_VERSION__` does; `import.meta` would break Jest. A rider who saved such an address is told, not silently cut off | `vite.config.mjs`, `src/css.d.ts`, `src/daft-protocol/share-endpoints.ts`, `src/daft-backend/{sharing,blossom-client}.js`, `src/views/sharing-settings.js`, `src/i18n/locales/{en,fr,nl}.js` (`rider.endpointsSkipped`), `test/daft-sharing.spec.mjs:55-68`, `test/views/sharing-settings.test.js` | `npx tsx --test test/daft-sharing.spec.mjs test/daft-challenges.spec.mjs` and `npx jest test/i18n.test.js test/views/sharing-settings.test.js` pass, for both values of the constant. A saved `ws://192.168.1.20:7777` stays stored until the rider saves, is shown with the new message, and the waiting posts say why they wait. `npm start` still accepts it |
| **0.4** Links (L; split Android and desktop if it grows) | All link types on Android and desktop (D4). **Preview for a rider link:** the name is marked "name given in the link", with part of the ID and the relays it would add. Nothing is stored or contacted before the tap. **Desktop:** pairing keeps its own channel and 1024-character limit; other links get a second channel with a limit of 8192 | `AndroidManifest.xml`, `MainActivity.java`, `src/daft-backend/deep-links.js`, `src/views/following-panel.js`, `src/i18n/locales/{en,fr,nl}.js`, `electron/{main,pairing-transport,preload}.cjs`, `src/platform/desktop.js`; tests `test/daft-backend/deep-links.test.js`, `test/daft-phone-link.spec.mjs`, `test/views/following-panel.test.js`, `test/electron/pairing-transport.check.cjs`, `DeepLinkTest.java` | Those tests pass, and a circle link never reaches the pairing screen. On a phone `adb shell am start -a android.intent.action.VIEW -d 'daftfit://rider?p=<64 hex>'` opens the preview. On a packaged desktop build each link opens its preview. Nothing is joined or followed without a tap |
| **0.5** Wrong promises (S) | ANT+ claim removed (D6); right place for AI access (N3) | `src/i18n/locales/{en,fr,nl}.js` (About text, `en.js:684`), `src/index.html:1485`, `README.md` (lines 5, 86, 119, 121, 130; keep the licence note on 125 while the code ships), `docs/user-guide.md:65`, `docs/mcp-coach.md:9` and `:112`, `electron/ai-contract.cjs`, `electron/ai-grants.cjs:2`, `server/mcp/{client,index}.mjs` | `npm test` and `npm run test:daft` pass. `git grep -n "Account, AI" -- src electron server` is empty. `git grep -n "ANT+" -- README.md docs/user-guide.md src/index.html` shows only the licence note and the hidden card |
| **0.6** Pilot stack (M) | §1.3, with D7 and D8; a small tool that sends test events with throwaway keys | `deploy/daft-fit-pilot/{nostr-relay.toml,Caddyfile,blossom.pilot.config.yml,docker-compose.pilot.yml,docker-compose.dev.yml,.env.example,README.md}`, `README.md` (the pilot lines), `scripts/relay-probe.mjs` (new), `test/docs/relay-kinds.test.js` and `test/docs/content-policy.test.js` (new) | `caddy validate` passes. Both tests pass, and fail on a deliberate mistake. **V14, V15 and V16 pass.** A first run may use a local address, but one run on a real server is needed |
| **0.7** Delete everything (M) | Only if D5 is "yes" | `src/riders.js`, `src/views/athletes-panel.js`, `src/i18n/locales/{en,fr,nl}.js`, `test/riders-delete.test.js` (new) | Nothing left in storage on each platform, checked by hand, and by the test for web |
| **0.8** Privacy (M) | Privacy page; in-app claims N1 and N4; service worker fonts; the way back from the page (N10) | `src/privacy.html`, `src/index.html:1491`, `MainActivity.java`, `src/i18n/locales/{en,fr,nl}.js` (`share.suggestedFilled`, `setup.lead.privacy`, `backup.every`), comment in `share-endpoints.ts:39-43`, `src/sw.js`, `test/sw.test.js:123-147`, `test/docs/hosts.js` and `test/docs/privacy-hosts.test.js` (new) | Checklist below. `npx jest test/sw.test.js test/brand-tokens.test.js test/i18n.test.js test/docs` passes. `git grep -n -e fonts.googleapis -e fonts.gstatic -- src` is empty. V1b passes; V4 done. The page opens from Settings → About on web, Android and desktop, and Back returns to Settings on Android |

**Privacy page checklist (PR 0.8).** It must state:

- Map providers, Esri by default; they see the IP address and the map area. Optional map keys and own tile address.
- Garmin and intervals.icu: off by default, own key. Planned workouts are also **written to** intervals.icu.
- Gemini voice: off by default, own key; it receives the coaching text.
- Relays and file servers the rider chooses, **and** relays of people they follow. The relay list is published automatically.
- What is public (a public ride's summary and file, awards, challenges) and what is encrypted (circles, live).
- Live position, phone and computer sync, and AI access, where the AI app passes data to its own provider.
- Background work every 3 hours and notifications, with how to turn them off.
- Bluetooth, location, camera, notification and local network permissions (the last only on Android 17, to connect a computer), in terms that are right on each platform.
- All ride files are kept unless the rider chooses fewer.
- What removing a rider does and doesn't delete; how to delete everything; that copies on servers can't be guaranteed gone.
- No tracking, no ads, no analytics. That is still true.

Two technical points. Put *Back to the app* at the top as well as the bottom. Keep the exact text `<meta charset="UTF-8"/>`: the build replaces it to add the content policy, and without it the page silently loses that policy.

The maintainer reads this page before it ships. This plan is not legal advice.

## 3.3 Batch 1: architecture, network, protocols, security

| PR | Content | Files | Done when |
|---|---|---|---|
| **1.1** Frame (S) | Index, writing rules, architecture overview, first README correction | `docs/README.md`, `docs/contributing/documentation.md`, `docs/architecture/overview.md`, `README.md` (backend section, connector lines), one-line corrections in `docs/user-guide.md` (§2 key storage, §8 connectors) and `docs/developer-guide.md` (lines 222, 227, 284), `.github/pull_request_template.md` (new) | README has no `1303`, `activity.enc` or `#invite`. The folder list matches `git ls-files src` |
| **1.2** Network and permissions (M) | The single host list | `docs/reference/network.md`, `docs/reference/permissions.md`, `src/privacy.html` if they differ; new `test/docs/network-hosts.test.js`, `test/docs/permissions.test.js` | Privacy page compared with both, line by line. Tests fail on a host or permission added on one side only. V19, V21 and V22 recorded with date |
| **1.3** Events and files (L) | Nostr, Blossom, circles | `docs/reference/{nostr-events,blossom,circles}.md`; `spec-following-feed.md` to the archive with its 5 comments; new `test/docs/event-kinds.test.js` | Every published kind is in the table and the reverse. Each tag was compared with the function that writes it |
| **1.4** Security and storage (M) | Keys, vault, databases, wiping | `docs/architecture/{security,storage}.md`, comment in `src/storage/key-vault.js:15-19`; new `test/docs/storage.test.js` | Page states version 10 and all 8 databases. Test compares store names and version. V4 done |
| **1.5** Links, pairing, backup (L) | Three formats | `docs/reference/{links,pairing-and-sync,backup-file}.md`; `spec-encrypted-backup.md` to the archive with its 8 comments | Each limit and error code matches its constant. Example links pass the app's own parsers, in `test/docs/links.test.js`. V7, V7b and V23 done, or marked "not tested" |
| **1.6** Platforms and events (M) | Platform table, event bus, native bridges | `docs/architecture/{platforms,state-and-events}.md`, `docs/reference/native-bridges.md` | Every method in `electron/preload.cjs` and each plugin is listed. V8 and V10 done or marked |
| **1.7** States and invariants (M) | Nine state diagrams; current rules | `docs/architecture/{state-machines,invariants}.md`, comments in `src/daft-protocol/challenges.ts:31-32`, `docs/daft-fit/INVARIANTS.md` to the archive | Each invariant names its enforcing file or test. Each diagram's states occur in the code |
| **1.8** Decisions (S) | Seven ADRs | `docs/decisions/` (8 files) | Each names its source. The maintainer confirms the reasons |

## 3.4 Batch 2: domain logic and engineering

| PR | Content | Files | Done when |
|---|---|---|---|
| **2.1** Metrics (M) | Formulas and limits | `docs/reference/metrics.md` | Every number matches its constant. One worked example for NP, TSS, W′bal, CP and decoupling, computed with the app's own functions in `test/docs/metrics-examples.test.js` |
| **2.2** Hardware (M) | Bluetooth and trainer control | `docs/reference/hardware.md`; new `test/docs/ble-uuids.test.js` | UUID table equals `src/ble/uuids.js`; unused ones are marked. Says that Wahoo's own protocol, ANT+ and spin-down commands aren't available. Each device is "tested, date" (V13) or "not tested" |
| **2.3** Challenges (M) | Definition, grading, proof, witness | `docs/reference/challenges.md`, `test/docs/challenge-examples.test.js` (new) | The example definitions pass the app's validator in a test. States what a witness does not prove |
| **2.4** Live beacon (S) | Data flow and timing | `docs/reference/live-beacon.md`; `spec-live-beacon.md` to the archive with its 2 comments, and the links to it in `roadmap-2026-11.md` | Timing matches the constants. Screen-off claim follows V11 |
| **2.5** Files, connectors, AI (M) | Three references | `docs/reference/{fit-and-files,connectors,ai-access}.md`, comment in `src/connectors/transport.js:12` | Formats match `src/workouts/formats.js` and `route-file.js`. All 14 AI tools are listed. V3 and V20 recorded; V17 and V18 done or marked |
| **2.6** Contributor guides (M) | Set-up, tests, conventions, recipes | `docs/contributing/{getting-started,testing,conventions,recipes}.md` | Someone follows *getting started* on a clean clone and reaches a running app. Every `npm run` in the docs exists (checker). Test counts aren't written down |
| **2.7** i18n and design (M) | Languages and tokens | `docs/contributing/{i18n,design-system}.md`, comment in `packages/ui/css/tokens.css:145` (now points to `design-system.md`) | All key prefixes explained. Palettes match `models.js:387`. Three font licences named |
| **2.8** Operations (M) | Hosting, relay, release; end of the old developer guide | `docs/operations/{self-hosting,relay-and-blossom,release}.md`, `deploy/daft-fit-pilot/README.md` (link); delete `docs/developer-guide.md` and fix its links in `README.md:7` and `docs/user-guide.md:5` | Needs 0.6. A fresh `docker compose up -d --build` works by following the page. Relay page equals what V14–V16 tested. Release page covers tag, signing, and debug against release APK. Every section (1–16) of the old guide has a new home, or is listed as dropped in the PR |

## 3.5 Batch 3: rider guides and cleanup

| PR | Content | Files | Done when |
|---|---|---|---|
| **3.1** Start and ride (M) | `docs/user-guide.md` §1–5, checked with V5 | `docs/user/{getting-started,sensors-and-trainers,riding,running,workouts-and-tests}.md` | Every control name exists in `en.js`. A new rider can install, set up and save a simulated ride by following it |
| **3.2** Train and connect (M) | `docs/user-guide.md` §6–8 and §10, checked with V5 | `docs/user/{training,ride-analysis,gear,connectors,phone-and-computer}.md` | As 3.1. Connector page states platforms (V3), expiry and what is written back |
| **3.3** Share (M) | Social features | `docs/user/{sharing,live-beacon,challenges}.md` | Public and encrypted are clearly apart. Says that taking a post back is a request, not a guarantee. Agrees with the privacy page |
| **3.4** Account, settings, help (M) | Remaining pages; end of the old guides | `docs/user/{account-and-backup,settings,ai-coach,troubleshooting,glossary}.md`; `README.md:7` (link to `docs/README.md`); delete `docs/user-guide.md` and `docs/mcp-coach.md`; `spec-mcp-coach-local-first.md` to the archive; links in `roadmap-2026-11.md`, `docs/walkthrough/README.md` | Every section of the old guide has a new home or is listed as dropped in the PR. Settings page lists all 9 sections |
| **3.5** Pictures (M) | New pictures from one script | `scripts/docs-shots.mjs` (new, using the page list of `test/visual/check.js`), `docs/img/` | One command makes all pictures, with simulated data only. No unused picture (checker) |
| **3.6** Privacy page in French and Dutch (S) | D1 | `src/privacy.{fr,nl}.html`, `src/privacy.html` (links between them), `vite.config.mjs`, `src/index.html:1491` and the code that sets its address for the language, `test/sw.test.js`, `test/docs/privacy-hosts.test.js` | The three pages have the same sections and name the same providers. Each carries the content policy after a build. The service worker serves all three |
| **3.7** Archive and links (M) | Everything left in §2.7; README; roadmap | To `docs/archive/`: `PROJECT_DESCRIPTION.md`, M1 and M2, `roadmap-2026-11.md`, the last 10 `spec-*.md`, 10 plans, 14 specs, 1 research file, the branding PDF, `DOCS_AUDIT.md`, `DOCS_PLAN.md`. Finish `docs/roadmap.md` and `README.md`. Delete `docs/walkthrough/`. Update `scripts/brand-icons.mjs:4` and the legacy list in `scripts/check-docs.mjs` | `npm run docs:check` passes with an empty legacy list. `git grep -n -e docs/superpowers -e docs/daft-fit -e docs/walkthrough` finds only the archive. Every page is reachable from `docs/README.md`. The maintainer's untracked spec is untouched |

**Finished when** a reader can answer these from the docs alone, and the answer matches the code: what leaves my device, how do I get my data back, which trainer works, how do I build and release, how do I read a DAFT.fit event in another app.

---

# 4. Keeping docs and code together

Rules that only ask people to remember will fail. So the facts that went wrong before get a test, and the rest gets one short checklist.

## 4.1 One source for each fact

| Fact | Source of truth | Everything else |
|---|---|---|
| Outside hosts | The code; reviewed list in `docs/reference/network.md` | The privacy page names each provider; others link |
| Event kinds | Constants in `src/daft-protocol/` and `blossom-client.js` | `nostr-events.md` table, pilot relay list. Kinds that never go to a relay (1303, 1304, 22242, 24242) are marked |
| Content policy | `Caddyfile` | `vite.config.mjs`, `electron/app-csp.cjs`, pilot `Caddyfile` |
| Permissions | The merged Android manifest: the app's own, the plugins' and WorkManager's | `permissions.md`, privacy page |
| Databases and versions | `src/db.js`, `src/storage/{idb,key-vault}.js`, `src/backup/folders.js`, `src/daft-backend/{device-sync,phone-service,phone-sync,index}.js` | `storage.md` |
| Limits, timings, formulas | The constant in the code | One reference page, with the name of the constant |
| Control names and glossary | `src/i18n/locales/en.js` | `docs/user/` |
| Commands | `package.json` | Docs name the command, not its content |
| Reasons | `docs/decisions/` | Others link |

Leave out what goes stale by itself: test counts, line counts, file sizes, "recently", "new".

## 4.2 Automatic checks

All are ordinary Jest tests or one small script, so they run in the existing CI job.

| Check | Fails when | From |
|---|---|---|
| `npm run docs:check` (`scripts/check-docs.mjs`) | A link, anchor or picture is missing; a file path in backticks or an `npm run` command doesn't exist; a page has no header, or names a source that is gone; a page isn't reachable from `docs/README.md`; a picture isn't used | 0.1 |
| `test/docs/relay-kinds.test.js` | The pilot relay refuses a kind the app publishes | 0.6 |
| `test/docs/content-policy.test.js` | The four policies differ beyond an agreed list | 0.6 |
| `test/docs/privacy-hosts.test.js` | The code has a host that the privacy page doesn't cover | 0.8 |
| `test/docs/network-hosts.test.js` | `network.md` and the hosts in `src/`, `electron/`, `server/` and `android/` differ | 1.2 |
| `test/docs/permissions.test.js` | The manifest and `permissions.md` differ | 1.2 |
| `test/docs/event-kinds.test.js` | A kind is missing from the code or from the table | 1.3 |
| `test/docs/storage.test.js` | Stores or database version differ from `storage.md` | 1.4 |
| `test/docs/links.test.js` | An example link is refused by the app's parsers | 1.5 |
| `test/docs/metrics-examples.test.js`, `ble-uuids.test.js`, `challenge-examples.test.js` | A worked example, a UUID or an example definition is wrong | 2.1, 2.2, 2.3 |

**How they work, so they don't fail for silly reasons**

- **Legacy list.** The old docs name many files that are gone. Until it is replaced, the checker tests only links and pictures in `docs/superpowers/`, `docs/daft-fit/`, `docs/walkthrough/`, `docs/user-guide.md`, `docs/developer-guide.md` and `docs/mcp-coach.md`. Each PR that removes one takes it off the list; 3.7 leaves it empty. `docs/archive/` gets the same treatment for good, and must carry its label. The two orphan rules are warnings until 3.7. Page headers are required only under `docs/`. Untracked files are ignored.
- **Hosts.** `test/docs/hosts.js` lists each contacted host with the provider's name, because the privacy page says "Esri" and not `server.arcgisonline.com`. A second list holds ignored addresses with a reason: XML namespaces, licence links, examples. An address in neither list fails.
- **Kinds.** The test looks for both constants and plain numbers such as `kind: 5`, and compares them with a *published* and a *not published* list. An unknown number fails.
- **Policies.** The test reads the four files as text. One difference is allowed: the Vite copy has no `frame-ancestors`, because a page can't set it itself.
- **Permissions.** The test reads the app's manifest and the plugins' manifests. `RECEIVE_BOOT_COMPLETED` comes with an Android library, so it is listed by hand and confirmed with V2a.

**Limits.** The host test finds addresses written in the code. It can't see one built at run time or typed by the rider, so `network.md` lists those by hand. Wording and completeness still need a reader.

## 4.3 Page header

Each page starts with one line that the checker reads:

```md
<!-- audience: contributor | sources: src/storage/idb.js, src/db.js | checked: 2026-12-20 -->
```

- `sources` must exist. Renaming a file then fails the check until the page is updated.
- `npm run docs:stale` (PR 0.1) lists pages whose sources changed after `checked`. It only advises and never blocks. Look at it before each release.

## 4.4 Pull request checklist

For `.github/pull_request_template.md`. Delete the lines that don't apply.

```md
- [ ] New or changed outside address → `docs/reference/network.md` and `src/privacy.html`
- [ ] New or changed permission → `docs/reference/permissions.md` and `src/privacy.html`
- [ ] New or changed event kind, tag or content → `nostr-events.md`, and `deploy/daft-fit-pilot/nostr-relay.toml`
- [ ] New store, key or version → `docs/architecture/storage.md`; is it in the backup, and removed with the rider?
- [ ] Changed link, pairing, sync or backup format → its reference page; can older versions still read it?
- [ ] Changed formula or limit → `docs/reference/metrics.md`
- [ ] Renamed control or setting → search `docs/user/`
- [ ] Something sent, stored or shared that wasn't before → `src/privacy.html`, read by the maintainer
- [ ] Choice that is hard to reverse → a page in `docs/decisions/`
```

## 4.5 Working rules

1. **Same PR.** A change in behaviour and its docs go in together.
2. **No claim without a source.** If it wasn't seen in the code or on a device, write "not tested".
3. **Plans aren't docs.** A spec goes to `docs/archive/` when its feature ships, and its facts go to a reference page in that PR.
4. **Comments cite reference pages,** never plans or the archive.
5. **Archived pages aren't edited.** Their first line says "Archived" and links to the replacement.
6. **ADRs aren't rewritten.** A new one replaces an old one and links back.
7. **Before each release:** run `docs:stale`, read the privacy page against `network.md`, and update the "tested" dates in `hardware.md`.
