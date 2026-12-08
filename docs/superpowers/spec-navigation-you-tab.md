# Navigation and information architecture: the You tab

Status: audit and plan, waiting for DJ's approval. No code changes yet.
Audited on `main` at `dfb2c52` (PR 11 bikes, PR 14 Electron, PR 15 tile editing all merged).
Feature map behind this plan: https://claude.ai/artifact/5PZhzidB1VUeuhCCfX57pk

Target (Option B): bottom bar `Ride | Feed | Plan | Progress | You`. The five-tab Profile dialog goes away; its contents become sections of You or of Settings. Settings moves behind one gear at the top of You.

---

## 1. Audit

### 1.1 Navigation today

| Piece | Where | How it works |
|---|---|---|
| Pages | `src/index.html`: `#home-page` (Ride), `#workouts-page` (Library, l. 450), `#settings-page` (l. 594), `#training-page` / `#plan-page` / `#progress-page` (l. 1366+, filled by `<training-page view=...>`), `#analysis-page` | One `.page.active` at a time. `xf.reg('ui:page-set')` in `src/db.js:211` sets `db:page`. |
| Tab bar / rail | `<app-bar>` `src/index.html:1392`, `src/views/app-bar.js` | Five `<page-btn>` (`src/views/tabs.js`); `also="workouts"` keeps Plan lit on the Library. Phone bottom bar below 900 px wide or 600 px high; rail 84 px from 900 px, 176 px from 1200 px (`src/css/base.css:295-630`). While riding on a landscape handlebar the tabs fold behind the `.app-bar__menu` button. |
| Page history and Back | `src/views/navigation.js` | Hash map `#ride #feed #plan #progress #workouts #workouts/editor #settings`; `#ride=<id>` opens an analysis (`src/views/analysis/open-ride.js`). Page stack of 32. Android Back: `MainActivity.java:23` fires `daft:back`, `navigateBack()` closes the top overlay first (any `dialog[open]`, which today includes the Profile dialog), then pops the stack, then goes to Ride. |
| Profile dialog | `src/views/rider-menu.js` (409 lines) | One `<rider-menu>` element: a photo pill plus a modal `<dialog>` with tabs `profile, equipment, challenges, account, users` (aliases `shoes` and `riders`). `src/views/rider-pill.js` moves this one element into the active page's `[data-rider-slot]` or the Ride header. |
| Opening a dialog tab from elsewhere | `[data-open-rider-tab]` handled in `src/views/app-bar.js:75-84` | Used by Settings › Athlete & Account (`index.html:628, 634`), `training/model-cards.js:167`, `training/running-card.js:80`. |
| Settings entry points (7) | Tab `index.html:1486`; gears `index.html:72` (Ride), `index.html:458` (Library), `training/training-page.js:92` (Feed, Plan, Progress); Athlete & Account card; plus `Ctrl+,` (`keyboard.js:122`) and the sensor panel's "All sensors" (`sensor-panel.js:139`) | |
| Keyboard | `src/views/keyboard.js:106-140` | `Alt+1-4` pages in browser and app, `Ctrl+1-4` in the desktop app, `Ctrl+,` Settings. No key for Settings by number. |

### 1.2 Settings page today (`#settings-page`, static HTML)

| Section | Lines | Contents and components |
|---|---|---|
| Athlete & Account | 619-638 | Two rows that open the Profile dialog on Profile or Account. |
| Connectors | 639-647 | `<connectors-settings>` (`src/views/connectors-settings.js`): Garmin Personal API, intervals.icu. |
| Devices | 648-1143 | Seven `<details class="device-card">`: trainer (with `<spin-down-panel>`, l. 652), power meter (729), speed and cadence (797), HRM with ANT+ HRM (852, 916), Moxy (945), CORE with OpenBikeControl (1000, 1074), GPS (1093). 98 `<source-switch>` lines decide which sensor feeds power, cadence, speed and HR. `<ant-device-request>` dialog at l. 600. Components in `connection-switch.js`, `data-views.js`. |
| Ride & Trainer | 1144-1226 | `sound-control, power-match, fuelling-reminder, voice-coach-settings, partner-setting, auto-start, auto-pause, virtual-state-source` (all `data-views.js` except `partner-setting.js`). |
| Storage | 1227-1241 | `<ride-storage>`, stored activities list. |
| Appearance | 1242-1301 | `language-select, theme-layout, palette-layout, material-seed-control, map-style-layout, map-provider-config, measurement-value`. |
| About | 1302-1365 | Lead, licence, privacy link. |

### 1.3 Profile dialog today, tab by tab

| Tab | Render | Components | Platform branches |
|---|---|---|---|
| Profile | `render_profile` | Photo, FTP and weight form (inline in `rider-menu.js`), `<hr-thresholds>` (`training/hr-thresholds.js`) | none |
| Equipment (PR 11) | `render_equipment` | `<shoes-panel>`, `<bikes-panel>` | none |
| Challenges | `render_challenges` | `<challenges-panel>` (`challenges-panel.js`, 550 lines): requests from computers (Android only, l. 142), join club or add challenge, your clubs and Invite QR, list, builder, Verify in circles, Trophy Case, details | requests: Android only |
| Account | `render_account` | Android: `<connected-computers>` + `<computer-connect>`; desktop and web: `<your-phone>` + `<phone-connect>`; `<ai-access>` (hides itself without the Electron bridge, `ai-access.js:35`); `<daft-panel>` (`daft-panel.js`, 380 lines): share requests, outbox, What you share and privacy zones, Training circles, Your sharing servers, Backup and Recover; Show welcome screen | sync widgets swap by platform |
| Users | `render_users` | Athletes on this device, add, rename, switch, remove | none |

### 1.4 The eight findings, traced to code

1. **Hidden second app**: everything in 1.3 sits behind `rider-menu.js`'s `showModal()`. Dutch tab row `Profiel, Uitrusting, Uitdagingen, Account, Gebruikers` overflows `.rm--tabs` (`src/css/rider-menu.css`) at 360-412 px.
2. **Sharing in four places**: Share dialog (`share-dialog.js`, from `analysis/ride-page.js`); `daft-panel.js` `settingsHtml()` and `circlesHtml()`; `challenges-panel.js` Verify (l. 362) and Trophy Case (l. 390); phone requests split: `daft-panel.js:303` reads `shareRequests()` and `challenges-panel.js:106,142` reads `signRequests()`, both from `daft-backend/phone-service.js:101,106`.
3. **Sensors twice**: the Ride header has `connection-switch` for trainer and HR plus `<sensor-tray>` and `<sensor-panel>` (status, connect, mode, log). Settings › Devices has the same `connection-switch for=...` again with pairing, spin-down and source switches. The Ride side is already "status and quick connect"; the duplication is the connect switch itself, which is fine, plus nothing on Ride that does pairing. So the fix is mostly folding Settings › Devices, not removing Ride controls.
4. **Seven Settings entries**: listed in 1.1.
5. **Misplaced**: backup form is the last block of `daft-panel.js` (l. 359); `<ai-access>` in `render_account`; `<week-card>` in `training-page.js` plan view; routes are parsed by `src/workouts/route-file.js` and land in the workout list (`workout-list.js` draws them with `courseToGraph`) with no filter; Verify on Challenges, circles on Account.
6. **Expert settings up front**: `virtual-state-source`, `power-match`, source switches, `palette-layout`, `material-seed-control`, `map-style-layout`, `map-provider-config`, sharing servers form, OpenBikeControl row, ANT+ HRM and `<ant-device-request>`.
7. **Jargon**: labels in `src/i18n/locales/{en,fr,nl}.js`: `rider.relaysBlossom`, `rider.nostrRelaysLabel`, `rider.blossomServersLabel`, `settings.simulation`, `settings.powerMatch` (same word in all three languages), `analysis.wbalMatches`. `src/views/glossary.js` has `wbal` and `matches` but no entry for Power Match, Simulation, ERG or the sharing servers, and it is English only.
8. **Readiness three ways**: Feed `readiness-card.js` uses `.rd[data-state]` with `--rd-color` (`css/training.css:51-57`); Ride `readiness-note.js` uses `.rn[data-state]` with its own `--rn-color` (`readiness-note.css:9,21`) and hard-coded English `WORD`, "Move to", "Not now" (l. 21, 79-85); Progress `health-card.js` is titled "Health" with its own HRV state text (l. 18). All three map to `--good / --warn / --danger`, but through two private variables and three names.

### 1.5 Text that names a place (breaks when things move)

| Where | Text | Note |
|---|---|---|
| `i18n` `phoneSync.notice.many` | "See Account, Your phone." | en, fr, nl |
| `i18n` `yourPhone.scopesNote` | "Change this on your phone: Account, Connected computers." | |
| `i18n` `share.phoneNoScope` | "(Account, Connected computers)" | |
| `i18n` `share.noRelays` | "Add a server to share to first: Account, Sharing." | |
| `test-result.js:90` | "Set your weight in Settings" | English only |
| `glossary.js:92` | "Set it in Profile & Thresholds" | English only |
| `training/insight-cards.js:115` | "your weight in Profile & Settings" | English only, and wrong today |
| `training/model-cards.js:167`, `training/running-card.js:80` | "Set your weight / threshold pace in" + `data-open-rider-tab` | English only |
| `analysis/ride-page.js:50` | "Connect Garmin in Settings" | English only |
| `analysis/run-cards.js:95` | "in Profile & Thresholds (or Settings)" | English only |

Each becomes a link to the new place (`data-go="you/profile"`, `data-go="settings/connectors"`), so the words stop naming a path.

### 1.6 Other things the change touches

- **Shared state**: `db:page` (one string). The pill is one DOM node moved by `rider-pill.js`; moving it re-runs its `connectedCallback`, so the pill must stay light once the dialog leaves it.
- **Riding**: `<app-bar data-mode="riding">` shows the live mini-bar and "Ride view" on other pages (`app-bar.js:31-36`). Settings changes mid-ride (source switches, Simulation, Power Match) take effect at once, as today.
- **Tests that pin today's shape**: `test/app-bar.test.js:66` (`data-open-rider-tab`), `test/views/rider-menu-profile.test.js`, `test/views/navigation-stack.test.js`, `test/views/keyboard.test.js`, `test/views/ai-access.test.js`, `connectors-settings.test.js`, `shoes-panel.test.js`, `bikes-panel.test.js`, `sensor-panel.test.js`, `test-result.test.js`, `welcome.test.js`.
- **Key safety audit**: `test/daft-phone-host.spec.mjs:437` checks that pairing and sync modules (`computer-connect.js`, `phone-connect.js`, ...) never reach the secret APIs. Any new request-queue component joins that list; the new backup component must not.
- **Visual check**: `test/visual/check.js:20-28` reaches Settings through `#training-page [data-go="settings"]` and the "riders" shot through the pill. Both change.
- **Icons**: the sprite holds only names in `src/icons/icons.json`; `person` (or `account_circle`) must be added for the You tab.

### 1.7 PR 11 (Equipment and bikes)

PR 11 merged on 8 December (`c47c037`), so there is no ordering risk left. What it added and where it lands:

| PR 11 piece | Today | After |
|---|---|---|
| `render_equipment` (`<shoes-panel>` + `<bikes-panel>`) | Profile dialog › Equipment | You › Equipment, unchanged components |
| Tab alias `shoes` → `equipment` | `rider-menu.js` `set tab` | Hash alias `#you/shoes` → `#you/equipment` |
| `<ride-bike>` picker and service pill | Ride header | Stays. Tapping the pill can open `#you/equipment` (small, optional). |
| Bike card on ride analysis | `analysis/ride-cards.js` | Stays |
| `bikes` sync collection, daft-mcp `get_athlete.bikes` | backend | Untouched |

---

## 2. Plan

### 2.1 Route map, before and after

| Screen | Before (hash, entry points) | After (hash, entry points) | Back (Android, browser) |
|---|---|---|---|
| Ride | `#ride`; tab 1, `Alt+1` | Same | Root |
| Feed | `#feed`; tab 2 | Same | → previous page, else Ride |
| Plan › Calendar | `#plan`; tab 3 | Same | Same |
| Plan › Library | `#workouts`, `#workouts/editor`; Plan segmented | Same, plus `#workouts/routes` for the routes filter | Same |
| Progress | `#progress`; tab 4 | Same | Same |
| Ride analysis | `#ride=<id>` | Same | Same |
| **You** | none (Profile dialog, no hash) | `#you`; tab 5, `Alt+5`, the photo pill on every page | → previous page |
| You › Profile & thresholds | dialog tab | `#you/profile` | → `#you` |
| You › Equipment | dialog tab | `#you/equipment` (`#you/shoes` alias) | → `#you` |
| You › Challenges & Trophy Case | dialog tab | `#you/challenges` | → `#you` |
| You › Circles & clubs | dialog Account + Challenges | `#you/circles` | → `#you` |
| You › Athletes on this device | dialog tab Users | `#you/athletes` | → `#you` |
| **Settings** | `#settings`; tab 5, five gears, Athlete card | `#settings`; gear in the You header, `Ctrl+,`, sensor panel "All sensors", and a pinned rail item on desktop (decision D2) | → `#you` (or previous page when opened by key or link) |
| Settings sections | none | `#settings/connectors`, `/devices`, `/sync`, `/ride`, `/sharing`, `/account`, `/appearance`, `/storage`, `/about`: the page scrolls to the section and opens it | → `#settings` top |

Implementation of sub-routes: `navigation.js` maps `page/section` hashes; `db:page` stays a page name and a new `db:section` carries the section, so `.page[page=...]` and every `xf.sub('db:page')` keep working. The page stack stores `page/section` strings so Android Back steps out of a section before it leaves the page. Old `#settings` links keep working.

Web, desktop and Android differ only where they do today: phone sync shows `<your-phone>` + `<phone-connect>` off Android and `<connected-computers>` + `<computer-connect>` on Android; AI access shows only in the desktop app; the request queue shows only on Android.

### 2.2 Relocation matrix

| Item | From | To |
|---|---|---|
| Photo, FTP and weight, HR and pace thresholds | Dialog › Profile | You › Profile & thresholds (new `<athlete-profile>`, extracted from `render_profile`) |
| Shoes, bikes | Dialog › Equipment | You › Equipment |
| Clubs, join, challenges list, builder, Trophy Case | Dialog › Challenges | You › Challenges & Trophy Case (`<challenges-panel>` split: clubs move to Circles & clubs) |
| Training circles (create, invite, let in, leave), Verify in circles, your clubs and Invite QR | Dialog › Account (`daft-panel.js` `circlesHtml`), Dialog › Challenges | You › Circles & clubs (new `<circles-panel>` from `circlesHtml`; Verify and clubs moved next to it) |
| Your DAFT.fit ID (copy) | Dialog › Account | You header, under the name (people need it to be invited) and Settings › Account & backup |
| Athletes on this device | Dialog › Users | You › Athletes (new `<athletes-panel>` from `render_users`); "Users" label becomes "Athletes" |
| Garmin, intervals.icu | Settings › Connectors | Same |
| AI access keys (daft-mcp) | Dialog › Account | Settings › Connectors, third block, desktop app only |
| Trainer, power meter, speed and cadence, HRM (with spin-down on the trainer) | Settings › Devices | Settings › Devices & sync › Sensors |
| ANT+ HRM, Moxy, CORE, OpenBikeControl, GPS, ANT+ pairing dialog | Settings › Devices | Settings › Devices & sync › Advanced: more sensors (folded) |
| Source switches (which sensor feeds power, cadence, speed, HR) | Inside each device card | Stay inside each card but in a folded "Data source" row per card, closed by default. Single fold per area, not one shared panel, so the per-sensor wiring in `connection-switch.js` is untouched. |
| Your phone / Connected computers, pairing code | Dialog › Account | Settings › Devices & sync › Phone and computer |
| Share requests and challenge sign requests from the computer | Dialog › Account and Dialog › Challenges (phone only) | One list: Settings › Devices & sync › Requests from your computer (new `<phone-requests>` reading both `shareRequests()` and `signRequests()`, reusing the confirm code in `daft-panel.js` and `challenge-actions.js`). A count badge on the You tab and a "Review" line at the top of You while any wait. |
| Sharing outbox (computer) | Dialog › Account | Settings › Sharing & privacy |
| What you share: default audience, categories, trim route ends, privacy zones | Dialog › Account | Settings › Sharing & privacy |
| Your sharing servers (post and file servers, only these) | Dialog › Account | Settings › Sharing & privacy › Advanced, with a plain lead: "Where your shared rides and circle posts are sent and kept. Sharing needs at least one." Field labels lose `wss://`/Blossom wording from the label; the protocol names move into a term tip. |
| Backup and recover account | Last block of Dialog › Account | Settings › Account & backup, first block (new `<account-backup>` extracted from `daft-panel.js`, same calls to `daftBackend.identity.exportBackup/importBackup`) |
| Show the welcome screen | Dialog › Account | Settings › About |
| Sound, voice coach, fuelling reminder, virtual partner, auto start, auto pause | Settings › Ride & Trainer | Settings › Ride behaviour |
| Power Match, Simulation (virtual state source) | Settings › Ride & Trainer | Settings › Ride behaviour › Advanced, with plain labels (2.4) |
| Language, theme, units | Settings › Appearance | Same |
| Palette, seed colour, map style, map provider | Settings › Appearance | Settings › Appearance › Advanced |
| Storage, About | Settings | Same, at the end |
| Athlete & Account card | Settings | Removed (You replaces it) |
| Settings gears | Ride, Feed, Plan, Library, Progress headers | Removed; Settings only from You (plus D2) |
| Week card | Plan › Calendar | Feed, under Next up (decision D4) |
| Routes | Mixed into Library › Workouts | Library gets a `Workouts | Routes` filter (`#workouts/routes`); import stays one button |
| Readiness | Three names, two colour variables | One name "Readiness" and one state set (Ready, Take care, Rest) on Feed and Ride; Progress keeps the Health card for the inputs (HRV, resting HR, sleep) and adds today's readiness chip. New tokens `--readiness-ready / -take-care / -rest` in `packages/ui/css/tokens-sport.css`, used by `.rd` and `.rn`. Ride note strings move to i18n. |

New Settings order: Connectors, Devices & sync, Ride behaviour, Sharing & privacy, Account & backup, Appearance, Storage, About. A short section index sits at the top on phones (links to the `#settings/<section>` anchors).

### 2.3 You page shape

Phone: a header (photo, name, DAFT.fit ID copy, gear for Settings), the request line when needed, then five rows that each open their section as its own view (`#you/<section>`), so no long scroll and Back works. Tablet and desktop: the same rows as a two-column grid of cards with a short summary (FTP and weight; default bike and shoe with km; open challenges; circles count; athletes count). Typography, cards and slim pills as in the current design tokens; no emoji.

### 2.4 Plain labels and term tips (en, then fr and nl)

| Key | Today | Proposed label | Term tip |
|---|---|---|---|
| `settings.powerMatch` | Power Match | Match ERG to your power meter | In ERG, nudges the trainer's target so your own power meter (cranks or pedals) reads the target, not the trainer's own sensor. |
| `settings.simulation` | Simulation | Speed and distance from | Your power through the speed model (default), or the speed the trainer reports. |
| `rider.relaysBlossom` | Your sharing servers | Where shared rides go | Post servers (Nostr relays) carry the post; file servers (Blossom) hold the ride file. |
| `analysis.wbalMatches` | W′bal and matches | W′ balance and hard efforts | Keep `wbal` and `matches` tips; "matches" stays inside the tip. |

The glossary is English only today; the plan moves its titles and texts into the locale files in Batch 4 so tips show in fr and nl too.

---

## 3. Execution batches

Each batch is one commit (or a few) on its own, ships alone, keeps all saved data keys, and can be reverted with `git revert`. Gates after every batch: `npm run typecheck`, `npx jest`, `npm run test:daft`, `npm run build`, and the visual check `node test/visual/check.js --langs en,fr,nl` at phone portrait (nl included), handlebar landscape and desktop, in the cloud session (CI has no visual job).

### Batch 1: Settings regrouped, Advanced folds, request queue

No change to the tab bar or the dialog's existence; the dialog loses its Account tab.

- Modify `src/index.html` (Settings page l. 594-1365): new section order and ids, section index, `<details class="settings__advanced">` folds for Devices, Ride behaviour, Appearance; per-card "Data source" folds; remove the Account row of the Athlete card.
- Create `src/views/account-backup.js`, `src/views/sharing-settings.js` (What you share, zones, outbox, servers), `src/views/phone-requests.js`.
- Modify `src/views/daft-panel.js` (shrinks to circles only, renamed in Batch 2), `src/views/challenges-panel.js` (requests out; circles in next to Verify), `src/views/rider-menu.js` (drop `render_account`; sync widgets and AI access mount in Settings).
- Modify `src/views/navigation.js` (`#settings/<section>` scroll and open), `src/css/settings.css`, `src/i18n/locales/{en,fr,nl}.js` (section titles, Advanced, the four place-naming strings in 1.5).
- Tests: new `test/views/phone-requests.test.js`, `account-backup.test.js`; update `test/app-bar.test.js` (account tab gone); add `phone-requests.js` to the audit list in `test/daft-phone-host.spec.mjs`.
- Safety: backup export and restore run through the same two calls; test a round trip in jsdom and check on DJ's Android (Keystore) before merge. `<details>` keeps its children connected, so folded sensors keep their BLE subscriptions; the ANT+ dialog keeps its id. Nothing moves the Ride page's nodes.

### Batch 2: You tab, Profile dialog retired

- Create `src/views/you-page.js` (header, rows or cards, sub-views), `src/views/athlete-profile.js` (from `render_profile`), `src/views/athletes-panel.js` (from `render_users`), `src/views/circles-panel.js` (from `daft-panel.js` circles + clubs and Verify from `challenges-panel.js`).
- Modify `src/index.html`: `#you-page`; tab 5 becomes `you-tab-btn` (`param="you" also="settings"`); remove the Athlete & Account card.
- Modify `src/views/rider-menu.js`: pill only; a tap goes to `#you`. Keep the element name so `rider-pill.js` placement stays as is.
- Modify `src/views/app-bar.js` (drop the `[data-open-rider-tab]` handler, replaced by `data-go`), `src/views/navigation.js` (`#you`, `#you/<section>`, stack entries with sections), `src/views/keyboard.js` (`Alt+5`, `Ctrl+5` in the app), `src/icons/icons.json` (`person`), `src/css/rider-menu.css` (pill only), new `src/css/you.css`.
- Modify links: `training/model-cards.js:167`, `training/running-card.js:80` to `data-go="you/profile"`.
- Delete `src/views/daft-panel.js` once empty.
- Tests: rewrite `test/views/rider-menu-profile.test.js` as `athlete-profile.test.js`; new `you-page.test.js`, `navigation-stack.test.js` cases for sections and Back; `keyboard.test.js` for `Alt+5`; update `test/visual/check.js` targets (`you`, `settings` via the You gear).
- Safety: switching athlete still reloads the app (`rider.switchReloadNote`); a ride in progress keeps recording on any page, and the riding mini-bar shows on You and Settings like any page. Revert restores the dialog in one step.

### Batch 3: headers, sensors, readiness, routes, week card

- Remove gears: `src/index.html:72` and `:458`, `src/views/training/training-page.js:92`.
- `src/views/sensor-panel.js:139`: "All sensors" opens `#settings/devices`.
- Readiness: tokens in `packages/ui/css/tokens-sport.css`; `src/css/training.css:51-57`, `src/views/readiness-note.css`, `src/views/readiness-note.js` (strings to i18n), `src/views/training/health-card.js` (today's readiness chip).
- Routes: `src/views/workout-list.js` filter, `src/index.html` Library toolbar, `navigation.js` `#workouts/routes`.
- Week card: `src/views/training/training-page.js` moves `<week-card>` from the plan view to the feed view; `src/views/training/feed.css` grid.
- `src/views/ride-bike.js`: service pill opens `#you/equipment` (optional).
- Tests: `sensor-panel.test.js`, a readiness token test next to `test/brand-tokens.test.js`, workout list filter test, visual check.
- Safety: no change to the Ride page's sensor buttons, the dock or recording. Readiness logic (`src/training/readiness.js`) is untouched; only names and colours.

### Batch 4: words, term tips, dead code

- Plain labels and tips from 2.4 in en, fr, nl; glossary texts into the locale files (`src/views/glossary.js` reads `t()`).
- The English-only place-naming strings in 1.5 become i18n keys with links.
- Delete unused keys: `rider.tab*`, `rider.dialogAria`, `settings.athleteAccounts`, `settings.profileThresholds*`, `settings.account*`; unused CSS in `rider-menu.css`.
- Add a test that every `t()` key used in `src/views` exists in en, fr and nl.
- Gates as above, plus a check that the nl phone bar and You rows fit at 360 px.

---

## 4. Open decisions (recommended pick first)

- **D1. Settings from Ride is one tap more.** Today: Ride gear (1 tap). After: You tab, then gear (2 taps). Mid-ride, the sensor panel's "All sensors" still opens Devices in one tap, and `Ctrl+,` stays. Recommend: accept the extra tap.
- **D2. Desktop rail.** Recommend: on 900 px and wider, pin Settings as a small item at the bottom of the rail (room is there); phones keep five tabs.
- **D3. Tab label.** Recommend: You / Vous / Jij. Alternative: Me / Moi / Ik.
- **D4. Week card.** Recommend: move it to Feed under Next up. Alternative: keep it on Plan and reframe it as "This week: planned against done".
- **D5. Request queue.** Recommend: Settings › Devices & sync, plus a badge on the You tab and a "Review" line at the top of You while requests wait. Alternative: the list itself at the top of You.
- **D6. You on phones.** Recommend: rows that open section views (short page, Back works). Alternative: one long scrolling page.
- **D7. Routes.** Recommend: a Workouts | Routes filter inside Library. Alternative: a third Plan segment, Calendar | Library | Routes.
