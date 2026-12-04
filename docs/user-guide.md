# Soigneur Studio: user guide

Soigneur Studio is a cycling and training app that runs in your browser and on your own server. You ride structured workouts on a smart trainer, record outdoor rides, analyse every ride and plan your training. You can do this alone, as a household, or with a coach.

This guide covers everything you can do in the app. For screenshots of every page, see the [walkthrough](walkthrough/README.md). To run your own server, see [Self-hosting](#self-hosting) below and the [developer guide](developer-guide.md).

**Contents**

1. [Before you start](#1-before-you-start)
2. [Riders and your account](#2-riders-and-your-account)
3. [Connecting sensors](#3-connecting-sensors)
4. [The Ride page](#4-the-ride-page)
5. [Workouts](#5-workouts)
6. [Feed, Plan and Progress](#6-feed-plan-and-progress)
7. [Ride analysis](#7-ride-analysis)
8. [Notes and comments](#8-notes-and-comments)
9. [Coach, club and family sharing](#9-coach-club-and-family-sharing)
10. [Connected services: Garmin, intervals.icu, Strava](#10-connected-services)
11. [AI coach](#11-ai-coach)
12. [Settings](#12-settings)
13. [Phones, tablets and TV](#13-phones-tablets-and-tv)
14. [Self-hosting](#self-hosting)
15. [Troubleshooting](#troubleshooting)
16. [Glossary](#glossary)

---

## 1. Before you start

**Browser.** Bluetooth in the browser needs a Chromium browser: Chrome, Edge, Opera, Samsung Internet or Brave (turn Bluetooth on in Brave's settings first). These work on Windows, macOS, Linux and Android. Firefox, Safari and every browser on iOS have no Web Bluetooth. On Linux, Chrome may need `chrome://flags/#enable-experimental-web-platform-features`.

**Secure page.** The browser only allows Bluetooth and USB on `https://…` or `http://localhost`. On the computer that runs the server, open `http://localhost:8080`. On any other device, open `https://<server address>:8443`, after installing the server's certificate once (see [Self-hosting](#self-hosting)).

**Install as an app.** In Chrome's menu, choose *Install app*. The app then opens in its own window and also works offline.

**What does a figure mean?** Tap any label with a dotted underline, such as TSS or IF, for a short explanation (see the [Glossary](#glossary)).

**Offline.** After the first visit the app is stored on the device. Rides, plan changes, ratings and settings stay on the device and sync once you are back online. The rider menu shows *Offline* and how many rides are waiting. Two things need the server: opening Garmin or intervals.icu rides for analysis, and fetching new data from those services.

## 2. Riders and your account

Click the **rider pill** (top left) to open the rider menu. It has these parts:

- **Riders.** You can keep several riders on one device. Each has their own FTP, weight, W′, workouts, rides and saved sensors. Switching riders reloads the app with that rider's data.
- **Account.** Sign in to your own account server to sync everything across devices. Without an account, a device keeps only your last 7 rides. The first account on a new server becomes the admin. Here you also find:
  - *Display name*, *Change password* and your avatar.
  - *Connected services* (see [section 10](#10-connected-services)).
  - *AI access* (see [section 11](#11-ai-coach)).
- **Sharing.** Who can see your training, and whose training you can see (see [section 9](#9-coach-club-and-family-sharing)).
- **Sensors.** The trainer, heart-rate strap, power meter and other sensors you last used, per rider.
- **Your rides.** Every ride on your account. You can download the `.fit`, see the upload status per service, and use *Send to Strava / intervals.icu / Garmin*.
- **Users** (admins only). Create accounts, reset passwords, change roles, and disable or delete accounts. There are three roles:
  - **Rider:** rides, records and plans their own training.
  - **Coach:** follows the athletes who share with them, with no Ride page (see [section 9](#coach-accounts)).
  - **Admin:** a rider who also manages accounts.

![The rider menu: profile](img/rider-profile.png)
*The rider menu: profile*

![The Account tab: sync and connected services](img/rider-account.png)
*The Account tab: sync and connected services*

**Your numbers.** Set your FTP, weight and W′ in the rider menu. FTP drives the power zones, targets and training load. Soigneur never changes your FTP by itself; it only offers an update when your rides show a clearly different value.

## 3. Connecting sensors

Open **Settings → Devices**, or tap a sensor icon in the slim header on the Ride page.

- **Smart trainer.** Bluetooth FTMS trainers, Tacx trainers over FE-C on Bluetooth, and ANT+ FE-C trainers through a USB stick (WebUSB).
- **Power meter, heart-rate strap, speed and cadence sensors.**
- **Extra sensors.** Moxy (SmO2 and THb), CORE body temperature, OpenBikeControl buttons, and the phone's GPS for outdoor rides.

Pick the device from the browser's list. Soigneur remembers it per rider. If you enable Chrome's persistent Bluetooth permissions (`chrome://flags/#enable-web-bluetooth-new-permissions-backend`), saved sensors reconnect on their own when the app opens.

**Power Match.** If you have both a power meter and a smart trainer, Power Match adjusts the trainer so that your power meter's reading matches the target. Turn it on in *Settings → Ride & Trainer*.

**Spin-down reminder.** Trainers whose brake drifts (Tacx Flux, Flow, Vortex, older Wahoo KICKRs) need a regular spin-down. Soigneur counts rides per trainer and reminds you, by default after 10 rides. You can change the count on the Smart Trainer card. You do the spin-down itself in the trainer maker's app.

**No trainer?** On a development copy, add `?simulate` to the address to get a simulated rider. Never upload rides recorded that way.

## 4. The Ride page

The Ride page is what you look at while riding.

- **Power tile.** A large tile that takes the colour of your current power zone, with the zone name and live W/kg.
- **Other tiles.** A grid with heart rate, cadence, speed, time, load and more (see the [tile list](#tiles) below).
- **Bottom bar.** The ride controls, plus the pages: Ride, Feed, Plan and Progress. The ⚙ button opens Settings.

![The Ride page during a workout, on a desktop](img/ride-desktop.png)
*The Ride page during a workout, on a desktop*

### Control modes

| Mode | What the trainer does | Key |
|---|---|---|
| **ERG** | Holds a target power, whatever your cadence | `E` |
| **Resistance** | Fixed brake level | `R` |
| **Slope (Sim)** | Simulates a gradient; your power is your own | `S` |

Use the ↑ / ↓ keys or the on-screen buttons to change the target.

### Starting, pausing, laps

- **Start or pause.** Press the play button or `Space`. With *Auto Start* on, the ride starts when you begin pedalling. *Auto Pause* pauses it when you stop.
- **Lap or next interval.** Press `L` during a ride.
- **Stop and save.** When you stop, the ride is saved as a `.fit` file on the device. If you have an account it is also uploaded, and from there to Strava and intervals.icu if they are connected. The `.fit` also contains the workout you rode, so its analysis can later compare planned against actual.

### Screens

Swipe between Ride screens (or use the dots, or ← →). Three screens come ready-made:

![The Big numbers screen](img/ride-big-numbers.png)
*The Big numbers screen*

- **Ride:** power, target and the main tiles.
- **Big numbers:** a few large tiles.
- **Chart:** power and target with a large live chart.

**Edit layout** lets you add, remove, move and resize tiles, and add more screens. Phones and larger screens each keep their own layout, and both sync through your account.

### Tiles

| Group | Tiles |
|---|---|
| Power | Power, 3s Power, Lap Power, Power Lap / Avg, Normalized Power, Max Power, W/kg, Target |
| Heart rate | Heart Rate, Avg HR, Lap HR, Max HR |
| Cadence | Cadence, Avg Cadence, Lap Cadence |
| Speed and distance | Speed, Avg Speed, Distance, Slope |
| Time and load | Interval Time, Elapsed Time, TSS, IF, Work (kJ), Carbs |
| Sensors | SmO2, THb, Core and Skin temperature |
| Indicators | Power Zone, 3s Power Zone, HR Zone, Cadence Gauge, Speed Gauge, W′ Balance, Grade Gauge |
| Graphs and map | Live chart, Workout, Statistics, Map |

- **Live chart.** Power coloured by zone, target power, heart rate and cadence, over 5 min, 20 min or the whole ride.
- **Workout.** The workout's profile, with a red cursor showing where you are.
- **Statistics.** Panels for:
  - *This interval*: average against target, time on target, and pacing cues.
  - *Training load*: TSS, IF, NP, kJ, BikeScore, xPower.
  - *Power* and *Heart*: averages, maximums, efficiency and decoupling.
  - *Time in zone*.
  - *Best efforts*.
  - *Anaerobic reserve*: live W′bal, time until W′ runs out, and matches burned.

![The Ride page on a phone](img/ride-phone.png)
*The Ride page on a phone*

### Fuelling

Soigneur estimates how many carbohydrates you burn from your work and intensity. It suggests an intake band (0–30, 30–60 or 60–90 g/h), shows it on the **Carbs** tile, and reminds you to eat every 15, 20 or 30 minutes if you turn on *Fuelling Reminder* in Settings.

### Voice coach

A spoken coach for workouts. In *Settings → Ride & Trainer* you choose:

- **How chatty it is:** off; at intervals; with a recap; or also during intervals.
- **Its tone:** from cheerleader to roast.
- **Its voice.**

Its volume follows the app's sound volume.

### Readiness on the Ride page

If today's plan has a hard workout but your readiness says *Take care* or *Rest*, the Ride page offers three options: ride it easier, swap it for a recovery spin, or move it. Each comes with Undo.

### Keyboard shortcuts

Press `?` in the app to see this list.

| Key | Action |
|---|---|
| `Space` | Start or pause the ride |
| `↑` / `↓` | Raise or lower the target |
| `E` / `R` / `S` | ERG / Resistance / Slope mode |
| `L` | Mark a lap, or skip to the next interval |
| `?` | Show or close the shortcuts |
| `Esc` | Close dialogs or full screen |

## 5. Workouts

Your workouts are under **Plan → Library**, together with your rides and the file loader.

### Built-in library

All workouts are named after French pastries and sorted by type:

| Type | Workouts |
|---|---|
| Recovery | Crème Brûlée Tranquille, Guimauve Douce |
| Endurance | Croissant Régulier, Far Breton Tenace, Kouign-Amann Généreux |
| Sweet Spot | Paris-Brest Grimpant, Pain au Chocolat Fondant |
| Threshold | Opéra Implacable, Brioche Patiente, Tarte Tatin Têtue |
| Over-Unders | Religieuse Rebelle |
| VO2max | Saint-Honoré Ardent, Profiterole Nerveuse, Mille-feuille Robuste, Macaron Vif, Éclair Foudroyant, Madeleine Pressée |
| Anaerobic | Chausson Furieux, Financier Fougueux |
| Sprint | Chouquette Explosive, Praline Pétillante |
| Strength | Canelé Costaud |

All targets are a percentage of your FTP, so the same workout fits every rider.

### Built-in tests

- **3 + 12 min:** estimates CP and W′.
- **Ramp**, **20 min** and **2 × 8 min:** estimate FTP.
- **Sprint:** peak and 5-second power.

All-out efforts run in Slope mode at 1 %, so the power is all yours. The Ramp test ends by itself when you can no longer hold the target. At the end, a result screen offers *Use for W′bal* or *Use as FTP*. Nothing changes unless you tap one of them.

### Loading your own workouts

Click **Load workouts** and pick one or more files:

- `.zwo` (Zwift; also when saved as `.xml`)
- `.erg` (watts) and `.mrc` (percent of FTP), including `[COURSE TEXT]` cues
- `.txt` in the intervals.icu workout text format, for example `- 10m ramp 50-75% 85rpm`, `Main set 5x`, `200w`, `Z2`
- `.fit` courses, for routes with a gradient

If a file can't be read, it is listed in an error message and the other files still load. Imported workouts sync to your account.

![Plan → Library: the workout library and file loader](img/library-desktop.png)
*Plan → Library: the workout library and file loader*

## 6. Feed, Plan and Progress

Three pages in the bottom bar show your training: **Feed**, **Plan** and **Progress**. The ⚙ button in each page header opens Settings.

### Feed

The Feed opens with two cards:

- **Readiness:** each morning *Ready*, *Take care* or *Rest*, with the reasons (HRV against your normal range, resting heart rate, sleep, Body Battery and form).
- **Next up:** your next planned workouts and your next goal event.

Below them are your rides, newest first. Each card shows:

- **Who rode it:** your avatar and name, or the athlete's when you coach someone.
- **The ride:** its name, date and main numbers.
- **Notes:** the latest note, if there is one, and how many notes it has (💬).
- **A preview:** the route map with the power line over it, or the height profile when there is no power.
- **A zone bar** across the bottom.

![The Feed on a desktop: readiness, next up and your rides](img/feed-desktop.png)
*The Feed on a desktop: readiness, next up and your rides*

![The Feed on a phone](img/feed-phone.png)
*The Feed on a phone*

Tap a card to open the [ride analysis](#7-ride-analysis). On a wide screen the preview sits next to the text and more of the latest note is shown.

**Import .fit files** (the upload icon next to the gear on Feed) adds rides from files, several at a time. Files already in the app are skipped. Use it for rides that intervals.icu can't hand over, such as rides that came from Strava.

### Plan

The Plan page has two views, switched at the top:

- **Calendar:** your rides and planned workouts per week (on a phone) or per month, plus a **This week** card comparing this week so far with the same days of last week and your 4-week norm.
- **Library:** your workouts (see [section 5](#5-workouts)).

Tap a day in the calendar to:

- see its rides and planned workouts;
- plan a workout from your library;
- move or remove a planned workout;
- rate how hard a ride felt (1–10);
- hide a ride that was counted twice (undo with *Show*);
- read and write comments for that day.

Planned workouts show as planned, done (planned against actual TSS) or missed.

![Plan → Calendar](img/plan-desktop.png)
*Plan → Calendar*

![A day in the calendar](walkthrough/img/day-dialog.png)
*A day: its rides, plan and comments*

**Riding the plan.** On a day with a planned workout, the Ride page selects that workout when the app opens. It won't replace a workout you picked yourself that day, and it never changes the workout during a ride. A saved ride is matched to that day's plan.

### Progress

Progress shows your long-term trends as cards. Use the chips at the top (*All*, *Cycling*, *Running*, *Load*, *Health*) to filter them. Each card carries a coloured tag saying what it covers: *Cycling* (blue), *Running* (green) or *All sports* (grey). The same colours mark activities on the Feed and the calendar. **Edit layout** lets you move, resize, add or remove cards.

**Kinds of rides and runs.** Soigneur keeps the kind of each activity from Garmin and intervals.icu (road, gravel, mountain bike, cyclo-cross, track, virtual or indoor ride; road, trail, track, treadmill or virtual run) and shows it on the Feed, the calendar and the activity page. Rides recorded in Soigneur are indoor rides. Models and load treat all rides as cycling and all runs as running (your CP, FTP and thresholds don't change with the bike), but where the kind changes what can be compared, it is used: the power curve can show *All rides*, *Outdoor* or *Indoor*, and running best times and the threshold-pace estimate leave trail, treadmill and virtual runs out (their pace doesn't compare with road pace).

| Card | What it shows |
|---|---|
| **Form** | Fitness (42 days), fatigue (7 days) and form over 3 months, a year or all your history, plus a 4-week forecast from your plan. All sports count; the read-out splits a day's load by sport |
| **Weekly volume** | Hours or TSS per week for all sports (stacked: cycling, running, other) or one sport, and kJ (cycling). The read-out lists the kinds of activity that week |
| **FTP trend** | FTP estimated from your best 20 and 60 minutes, with an *Update FTP* button when it is more than 5 % off |
| **Time in zones** | Per week or month |
| **Power curve** | Your best power from 1 s to 2 h for a chosen period (for example 90 days or the previous one), with an all-time-best line, in W or W/kg |
| **CP and W′** | Your rider model, fitted from your best 2–20 minute efforts of the last 90 days |
| **Power profile** | 5 s, 1 min, 5 min and FTP in W/kg, each with a category |
| **Durability** | How well your power holds up late in long rides |
| **Health** | Last night's HRV against your range, resting heart rate, sleep and Body Battery, with 60-day trends |
| **Readiness and rides** | How your rides went on *Ready*, *Take care* and *Rest* days |
| **Weight & W/kg** | Weight and power-to-weight over time |
| **Running** | Kilometres or hours of running per week, your fastest 1 km, 5 km, 10 km and half marathon (last 90 days and ever, from runs you have opened), and your threshold pace. The *Running* chip shows it on its own |
| **Aerobic efficiency**, **Aerobic decoupling** | How your aerobic engine develops |
| **Plan compliance** | Planned against done |

![The Progress page](img/progress-desktop.png)
*The Progress page*

![The power curve with the all-time-best line](img/progress-curve.png)
*The power curve with the all-time-best line*

![Edit layout on the Progress page](img/progress-edit.png)
*Edit layout on the Progress page*

Hover over or touch a chart to see the values and the ride behind them. Drag to zoom, and click a day to open it. The Form and Health charts share one cursor.

### Training load for every activity

Each activity gets a load from the first source that is available:

1. Power.
2. For runs, pace against your running threshold pace (rTSS): the run's normalized graded pace once you have opened it, otherwise its average pace when the run is flat enough (at most 10 m up per km). Set the threshold pace under Settings (*Threshold pace, running*, as minutes:seconds per km); after five runs with heart rate, Settings suggests one, worked out from your heart rate against grade-adjusted pace at your running threshold heart rate.
3. Heart rate against your threshold heart rate for that sport. Set it under Settings; otherwise Garmin's value is used.
4. Your rating of how hard it felt (1–10).
5. An estimate from the sport and the duration.

The calendar marks loads that don't come from power with **HR**, **RPE** or **est.**

## 7. Ride analysis

Open any ride (from Soigneur, Garmin, intervals.icu or an imported `.fit`) from the feed, the calendar or *Your rides*.

- **Header.** Name, date, sport, source and the main facts (time, distance, TSS, IF, NP, average HR). The bin icon deletes the ride.
- **Chart.** The whole ride. Drag to zoom. The dashed line is the workout target. Climbs are marked with a light band and a line along the top. Click a point to open the interval or climb that holds it in the table right below. *Time* / *Distance* picks what the chart runs along (seconds or km); the choice is remembered on this device, and *Distance* only shows for rides with distance.
- **Intervals.** One compact line per interval: time, average against target, and a status (*On target*, *Cut short*, *Skipped*, …). Tap a line for its details: NP, % of FTP, difference from target, time on target, fade, heart rate, HR drift and cadence. Tap the magnifier to zoom the chart to that interval. Recoveries are hidden until you tap *Show recoveries*. Without a workout, Soigneur finds the intervals from your power, or uses your laps.
- **Runs.** A run's page knows it is a run. The facts show moving time, distance, pace, grade-adjusted pace (GAP) and the load. The chart shows pace (faster at the top) instead of speed, with GAP, cadence in steps per minute, ground contact, vertical oscillation and step length to switch on. Below the intervals: a **Pace** card (pace, GAP, NGP, rTSS against your threshold pace, metres up and down, pace:HR decoupling on runs of 30 minutes or more, running power if your watch or pod records it), **Running dynamics** (cadence, step length, ground contact time and balance, vertical oscillation and ratio, where the watch or strap recorded them) and **Splits** per km (pace, GAP, heart rate, cadence, metres up and down; tap a km to zoom the chart to it). Intervals and climbs show their pace. Heart-rate zones use your running threshold heart rate.
- **Climbs.** Under the intervals, every climb Soigneur finds from the ride's altitude: at least 500 m long, 25 m up and 3 % on average, with short dips inside a climb counted as part of it. Each line shows the climb's category (*Cat 4* to *HC*, from length × gradient), time, average power and length · gradient. Tap it for the same details as an interval plus height, average and maximum gradient, VAM (metres climbed per hour) and W/kg, and the chart zooms to it.
- **Route.** The map. Moving over the chart moves a marker along the route.
- **Notes & analysis.** See [section 8](#8-notes-and-comments). The text box can be dragged taller or shorter.
- **Insights and cards.** Decoupling, efficiency, W′bal with each match, durability, best efforts and time in zones.

![Ride analysis: header, facts and the whole ride](img/analysis-desktop.png)
*Ride analysis: header, facts and the whole ride*

![The compact interval table, one interval opened](img/analysis-intervals.png)
*The compact interval table, one interval opened*

**Which workout is compared?** The workout stored in the ride's own `.fit` file wins. Otherwise Soigneur uses the plan entry linked to the ride, or the library workout with the same id or name. This keeps the target line right even if you stopped the workout early.

## 8. Notes and comments

Every ride has a **Notes & analysis** card. You need an account to use it.

- **Who writes.** The athlete, their coaches (if the share allows comments), and an AI (through [AI access](#11-ai-coach)). Each note shows a badge: *Athlete*, *Coach* or *AI*.
- **Writing.** Notes can be up to 4000 characters. You can delete your own notes; AI notes on your rides count as yours.
![Notes & analysis: a note from the athlete and an analysis written by an AI](img/analysis-notes.png)
*Notes & analysis: a note from the athlete and an analysis written by an AI*

- **Day comments.** Comments written on the day (in the day dialog) appear below the ride's notes, marked *on the day*.
- **Visibility.** All notes are visible to everyone who can see the ride. There are no private notes.
- **Feed and unread.** The feed card shows the latest note. Unread comments, including AI notes, show as a badge on the coach bar.

## 9. Coach, club and family sharing

In the rider menu under **Sharing**:

- **Share your training.** Invite someone by their username. Viewing your rides and training is always included. Tick what else they may do:
  - **Health:** see HRV, sleep, resting heart rate and weight.
  - **Plan:** add, move and remove your planned workouts.
  - **Comment:** write notes on your rides and planned days.

  You can change these ticks or remove the share at any time.
- **Training shared with you.** Accept or decline invites, or leave a share.

![Sharing in the rider menu](img/rider-sharing.png)
*Sharing in the rider menu*

**Choosing whose training you see.** Once someone shares with you, the Feed, Plan and Progress pages show a button with the name of whoever you're viewing. Tap it to open the athlete list:

- **Search** by name or username.
- **Order:** athletes with new notes (💬) first, then whoever rode most recently. Each row shows their last ride.
- **All athletes** (with two or more athletes) mixes everyone's latest rides on the Feed, each card with its athlete's name. Tap a card to analyse that ride; Back brings you to *All athletes* again. Plan and Progress always show one athlete, so pick one there.
- **Me** (riders only) shows your own training.
- **Keyboard:** arrows and Enter to choose, Esc to close. On a phone the list opens from the bottom of the screen.

While you view an athlete, a banner shows whose data it is and what the share allows. The feed, calendar, ride analysis and notes then show that athlete's data. Your choice is remembered on the device.

### Coach accounts

An admin can give an account the **Coach** role (rider menu → *Users*). A coach account is for following athletes, not for riding:

- **No riding:** there is no Ride page, no ride controls or keyboard shortcuts, and no sensor or trainer settings. The app opens on the Feed.
- **Your account:** the rider pill (your account) sits at the top left of the Feed, Plan and Progress pages.
- **Athletes:** the Feed opens with *All athletes* (or your only athlete). Athletes share with you from their own account (*Sharing*, your username); you accept their invites under *Sharing*.
- **What a coach can do:** with the share's permissions, plan workouts on an athlete's calendar and write notes on their rides.
- **Not available:** a coach account has no FTP or weight of its own, no connected services, no AI access and no ride history. The server refuses ride uploads and service connections from coach accounts.

## 10. Connected services

You'll find these in the rider menu under *Account → Connected services*. Each rider connects their own.

### Garmin Connect

1. Get your Personal API key: Garmin Connect on the web, *Settings → Personal API Key*.
2. Paste it into Soigneur.

What comes in, every 15 minutes:

- **Health data:** overnight HRV, resting heart rate, sleep, Body Battery, stress, weight and VO2max (90 days back on first connect).
- **Activities:** up to 4 years back.

Garmin's upload API is only open to approved businesses. *Send to Garmin* therefore downloads the `.fit` and opens Garmin's import page for you. You get a warning a week before the key expires.

### intervals.icu

Paste your intervals.icu API key.

- **Rides go up:** new rides upload automatically.
- **Activities come in:** from all sports, 2 years back, then every 15 minutes. All sports count for form and weekly volume. The power curve, FTP and zones use cycling only.
- **The plan syncs both ways.** Workouts planned on intervals.icu show on the calendar (tagged *intervals.icu*) and can be ridden. Workouts planned in Soigneur appear on intervals.icu. Moving or removing on either side follows on the other; when both sides changed, the newer change wins.
- **Limit:** activities that came from Strava can't be read through intervals.icu. Import their `.fit` files instead.

### Strava

Click **Connect with Strava**. New rides then upload to your own Strava. The server admin must set up one Strava API app first (see [Self-hosting](#self-hosting)).

### Duplicates

A ride that arrives from several sources counts once, in this order of preference: Soigneur's own recording, Garmin, an imported `.fit`, then intervals.icu. If a failed upload doesn't go through, Soigneur retries after 30 s, 5 min and 30 min.

## 11. AI coach

You can connect Claude Code, Gemini CLI, LM Studio or another MCP app to your Soigneur server. The AI then reads the same numbers as the app: rides, analyses, form, health and plan. It can debrief a ride, review your week, plan training and save its analysis as a note on a ride.

1. In the rider menu, open *Account → AI access*. Give the key a name, pick a scope and click **Create a key**. Copy the `sst_…` key right away; it is shown only once.
   - **Read my training:** read everything, and write notes on rides.
   - **Read and change my plan:** the same, plus adding, moving and removing planned workouts. Every planned workout is first checked against Soigneur's guardrails, such as how fast fitness may rise and rest days.
2. Register the server in your AI app. For Claude Code:

   ```sh
   claude mcp add -s user soigneur \
     -e SOIGNEUR_URL=http://localhost:8080 \
     -e SOIGNEUR_TOKEN=sst_your_key \
     -- node /path/to/soigneur/server/mcp/index.mjs
   ```

   From another computer, use `https://<server>:8443` and add `-e NODE_EXTRA_CA_CERTS=/path/to/soigneur-root.crt`.
3. Ask in plain words ("debrief my latest ride"), or use the built-in prompts *Ride debrief*, *Weekly review* and *Training plan*.

You can remove a key at any time. Full details, including all tools and privacy notes: [mcp-coach.md](mcp-coach.md).

## 12. Settings

| Section | Contains |
|---|---|
| **Devices** | Trainer, power meter, heart rate, speed and cadence, Moxy, CORE, controls; per-trainer spin-down count |
| **Ride & Trainer** | Sound volume, Power Match, Fuelling Reminder (off / 15 / 20 / 30 min), Auto Start, Auto Pause, simulation, voice coach (chattiness, tone, voice), threshold heart rate per sport, running threshold pace (with an estimate from your runs) |
| **Appearance** | Theme (dark, light), palette (default or Material You), map style, units (metric or imperial) |
| **About** | Version and licence |

![Settings](img/settings-desktop.png)
*Settings*

## 13. Phones, tablets and TV

The app uses one layout that adapts to the screen.

- **Phone, portrait.** The statistics panels are swiped one at a time. During a ride, the bottom bar shows only the ride controls; the pages are behind the menu button.
- **Phone, landscape** (on the handlebars). The tiles that fit, plus the ERG, resistance and slope controls. Swipe for the next screen.
- **Tablet, desktop and TV.** More columns and statistics side by side, scaled up on large screens.

---

## Self-hosting

You need Docker with Docker Compose. In the project folder:

```sh
docker compose up -d --build
```

This starts two containers:

- `soigneur-studio`: serves the app (Caddy).
- `soigneur-studio-api`: the account server, with its data in the `api-data` volume.

Open the app, click the rider pill and create the first account under *Account*. It becomes the admin.

**Riding on the same machine.** Open `http://localhost:8080`. You don't need a certificate.

**Riding on other devices** (phone, tablet, another PC):

1. Put the server's address in a file named `.env` next to `docker-compose.yml`, for example `SOIGNEUR_HOST=192.168.1.20`. Rebuild with `docker compose up -d --build`.
2. On each riding device, install the server's root certificate once:
   - **Android:** in Chrome, open `http://<address>:8080/soigneur-root.crt`. Then go to *Settings → Security → Encryption & credentials → Install a certificate →* **CA certificate**. Afterwards, *Force stop* Chrome.
   - **Windows:** double-click the file, then *Install Certificate → Local Machine →* **Trusted Root Certification Authorities**.
3. Open `https://<address>:8443`.

**Options** (in `.env`):

| Setting | Effect |
|---|---|
| `SOIGNEUR_HOST` | The address other devices use (required for HTTPS from other devices) |
| `SOIGNEUR_EXTRA_HOSTS` | More names with port, comma separated (for example a Tailscale name) |
| `ALLOW_SIGNUP=true` | Lets anyone who can open the app create an account. By default only the admin creates accounts |
| `PUBLIC_URL`, `STRAVA_CLIENT_ID`, `STRAVA_CLIENT_SECRET` | Turn on *Connect with Strava* |
| `INTERVALS_READ_ONLY=true` | Brings data in from intervals.icu but never writes back |

**Updating.** Run `git pull`, then `docker compose build`, then `docker compose up -d --force-recreate`. Your data stays in the `api-data` and `caddy-data` volumes.

**Backup.** Back up the `soigneur-studio_api-data` volume. It contains one SQLite database with all accounts, rides and plans.

## Troubleshooting

| Problem | What to do |
|---|---|
| Bluetooth button does nothing, or "not supported" | Use Chrome or Edge on a secure page: `http://localhost` or `https` with a trusted certificate |
| Address shows "not secure", the app can't be installed, or *ERR_SSL_PROTOCOL_ERROR* | Set `SOIGNEUR_HOST` and rebuild; install `soigneur-root.crt` as a **CA** certificate; restart the browser |
| It worked before, now the certificate is refused | The local certificate may have expired; restart the `web` container so Caddy renews it |
| A ride from intervals.icu can't be analysed | It probably came from Strava; import its `.fit` file instead |
| A ride counts twice | Open the day and use *Hide this ride* |
| The workout target line doesn't match the ride | Rides recorded now carry their workout in the `.fit`; for older rides, check the planned workout on that day |
| Saved sensors don't reconnect | Enable Chrome's persistent Bluetooth permissions flag (see [section 3](#3-connecting-sensors)) |

## Glossary

**In the app:** a figure's label with a dotted underline (TSS, IF, NP, Form, VAM, …) explains itself. Tap or click it, or focus it and press Enter, for a short popup; tap elsewhere or press Escape to close it.

| Term | Meaning |
|---|---|
| **FTP** | Functional Threshold Power: roughly the power you can hold for an hour. Zones and load are based on it |
| **CP / W′** | Critical Power, and the energy you can spend above it (in kJ) before you have to slow down |
| **W′bal** | How much of W′ is left, live |
| **Match** | An effort above FTP that costs at least 2 kJ of W′ |
| **NP** | Normalized Power: the steady power that would cost the same as this varied ride |
| **IF** | Intensity Factor: NP ÷ FTP |
| **TSS** | Training Stress Score: load from duration and intensity (an hour at FTP = 100) |
| **Fitness / fatigue / form** | 42-day and 7-day average load; form = fitness − fatigue |
| **Decoupling** | How much heart rate drifts against power over a steady ride |
| **ERG** | Trainer mode that holds a target power |
