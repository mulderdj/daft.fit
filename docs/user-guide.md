<!-- audience: user | sources: kmp/feature/, kmp/app/shared/src/commonMain/, kmp/ui/designsystem/src/commonMain/ | checked: 2026-12-24 -->
# DAFT.fit: user guide

This guide is for version 0.3, the new app for Android and the desktop. Names in **bold** are the ones you see on the screen. The pictures show an invented rider. In the app a real map lies under the routes; it is left out here.

The app speaks English, French and Dutch.

**Contents**

1. [Install and first start](#1-install-and-first-start)
2. [Find your way](#2-find-your-way)
3. [Connect your sensors](#3-connect-your-sensors)
4. [Ride](#4-ride)
5. [Feed](#5-feed)
6. [Look at a ride or run](#6-look-at-a-ride-or-run)
7. [Plan and workouts](#7-plan-and-workouts)
8. [Progress](#8-progress)
9. [Garmin and intervals.icu](#9-garmin-and-intervalsicu)
10. [Share with others](#10-share-with-others)
11. [Your account and backup](#11-your-account-and-backup)
12. [Your phone and your computer](#your-phone-and-your-computer)
13. [Other settings](#13-other-settings)
14. [When something doesn't work](#14-when-something-doesnt-work)
15. [Words used in the app](#15-words-used-in-the-app)

---

## 1. Install and first start

**You need** a phone or tablet with Android 8 or newer, or a Linux computer with Bluetooth. There is no Windows, macOS or browser version of 0.3. The [README](../README.md#install) says which file to download.

**If you have an older DAFT.fit on the phone**, Android won't install 0.3 over it. First make a backup file and a backup of your key in the old app. Then uninstall the old app, install 0.3, tap **Recover Account** and restore your backup file. Uninstalling deletes everything the old app kept on the phone, so check that you have both backups somewhere else.

<img src="img/welcome.png" alt="The welcome screen with the buttons Start and Recover Account" width="240"> <img src="img/setup-numbers.png" alt="Step 3 of the setup: weight, FTP, threshold pace and threshold heart rate" width="240">

There is no sign-up. **Start** takes you through five short steps:

1. **About you**: name, photo, language and units.
2. **Your sport**: cycling, running or both. With one sport, the other one's cards are hidden.
3. **Your numbers**: weight, FTP, threshold pace and threshold heart rate. They set your zones and training load. Leave out what you don't know.
4. **Privacy and sharing**: who sees a ride when you share it, and how much of the start and end of a route is hidden.
5. **How it looks**: light or dark, and the colours of the map.

**Later** skips the setup. You can do it again with **Set up again** in **Settings**, **About**.

If you used DAFT.fit before, tap **Recover Account**. You can bring back your key, or everything from a backup file. See [Your account and backup](#11-your-account-and-backup).

## 2. Find your way

<img src="img/feed.png" alt="The Feed page with today's readiness, the next workouts and this week" width="240"> <img src="img/you.png" alt="The You page" width="240">

| Where | What |
|---|---|
| **Ride** | Ride or run, with live numbers |
| **Feed** | Today, this week and all your activities |
| **Plan** | Your calendar, workouts and routes |
| **Progress** | Form, health, power and running over time |
| **You** (your photo or initial, top left) | Profile, equipment, challenges, circles, the people you follow, and the athletes on this device |
| **Settings** (the gear on **You**; bottom left on a computer) | Everything else |

A label with a dotted line under it, such as TSS, explains itself when you tap it.

Several people can use one device. Add them in **You**, **Athletes on this device**. Everyone has their own activities, settings and key. Deleting an athlete deletes all of that, for good.

Enter your bikes and shoes in **You**, **Equipment**. The app counts their distance and tells you when a bike needs service or shoes are worn. You can have one default bike for indoors and one for outdoors.

## 3. Connect your sensors

Tap a sensor in the bar at the top of **Ride**, or open **Settings**, **Devices & sync**, **Open Devices**. Scan and pick the sensor. The app remembers it and connects again next time.

| Sensor | Which ones |
|---|---|
| Smart trainer | Bluetooth trainers with FTMS, and Tacx trainers with FE-C over Bluetooth |
| Power, heart rate, speed and cadence | Bluetooth power meters, straps, and speed and cadence sensors |
| Running | Bluetooth foot pods |
| Others | Moxy muscle oxygen, CORE body temperature, OpenBikeControl buttons |
| Position | The phone's GPS |

ANT+ doesn't work in this app.

- **Power Match** makes the trainer follow your power meter, so indoor and outdoor numbers agree.
- If you have two sensors for the same number, choose in Devices which one counts.
- A trainer that supports it can be calibrated with a spin-down. The app can remind you.

## 4. Ride

<img src="img/ride.png" alt="A workout while riding: power in the colour of its zone, target, heart rate and the live chart" width="240"> <img src="img/ride-start.png" alt="Holding the start button opens a menu with indoors, outdoors, treadmill and running outdoors" width="240"> <img src="img/trainer.png" alt="The trainer panel with ERG, resistance and slope" width="240">

### Start, pause and finish

1. Tap the start button. **Hold it** to choose **Ride indoors**, **Ride outdoors**, **Run on a treadmill** or **Run outdoors**. The app remembers your choice.
2. The buttons disappear after about two seconds. Touch the screen to see them again.
3. While you ride you have pause, the previous interval, and lap. In a workout, lap goes to the next interval.
4. To stop, pause first and tap **End ride**. Then choose **Finish & save**, **Keep riding** or **Discard**.

The app keeps recording outdoors with the screen off. On Android 16 and newer, the lock screen shows the ride live.

### Ride a workout

If your plan has a workout today, it is ready on the Ride page. To pick another one, open the ⋮ menu and choose a workout, or **Free ride**.

If your readiness is low and the workout is hard, the app offers to make it easier, swap it for a recovery spin, or move it. You can undo that.

### Control the trainer

Tap **TRN** at the top.

| Mode | What the trainer does |
|---|---|
| **ERG** | Holds a target power, whatever your cadence |
| **Res.** | Holds a fixed resistance |
| **Slope** | Feels like a climb of the slope you set |

The lock keeps a workout from changing the mode. Use − and + to change the target.

### Screens and tiles

You start with three screens: **Ride**, **Big numbers** and **Chart**. Swipe between them. Hold a tile to change the layout: the tile comes loose and you drag it where you want it. The layout button at the top does the same without moving anything. While you edit:

- Tap a tile and pull one of its four edges to make it larger or smaller.
- Drag a tile to the bar at the bottom to remove it, or to the side of the page to take it to the next screen.
- The + button adds a tile. Next to it are Undo and Done.
- Tap the name of the open screen to rename, move or remove it.

The layout can't be changed during a ride. You can have up to eight screens. Phones, larger screens and runs each have their own layout.

<img src="img/ride-layout.png" alt="A tile being edited, with a grip on each of its four edges" width="240"> <img src="img/ride-outdoor.png" alt="The outdoor look with dark numbers on a light background" width="240">

In bright sun, choose **Outdoor look (high contrast)** in the ⋮ menu.

<img src="img/ride-desktop.png" alt="The Ride page on a computer" width="720">

### Voice, drinks and automatic pause

You find these in **Settings**, **Ride behaviour**.

- **Voice coach** announces intervals. If you like, it also gives a recap and talks during the interval. It has five tones, from Cheerleader to Roast.
- **Fuelling Reminder** tells you when to eat and drink.
- **Virtual Partner** rides along at your best or at a steady speed.
- **Auto Start** and **Auto Pause** start and pause the ride for you.

### Keys on a computer

| Key | Does |
|---|---|
| Space | Start, pause, resume |
| ↑ ↓ | Target up or down: 5 W, 5 % resistance or 0.5 % slope |
| E, R, S | ERG, resistance, slope |
| L | Lap or next interval |
| ← → | Other Ride screen |
| Alt+1 to Alt+5 (or Ctrl+1 to Ctrl+5) | Ride, Feed, Plan, Progress, You |
| Ctrl+comma | Settings |
| ? | Show all keys |
| Esc | Close a window or leave full screen |

## 5. Feed

<img src="img/feed-activities.png" alt="Activities in the Feed with the route, the power line and the time in zones" width="240">

- **Readiness** says **Ready**, **Take care** or **Rest**, and why. It looks at your training load and, if the app has them, your heart rate variability, resting heart rate, sleep and Body Battery.
- **Next up** and **This week** show what is planned and what you did.
- Below are your activities. Filter them by sport or search for one. Tap one to open it.
- The ⋮ menu of an activity hides or deletes it. A hidden one doesn't count for your training load.

**Import** adds files from other apps and devices: `.fit`, `.fit.gz`, `.gpx` and `.tcx`, several at once. This is also how to bring in rides from Strava, because the app can't connect to Strava directly.

## 6. Look at a ride or run

<img src="img/activity.png" alt="The top of a ride with duration, distance, power and training load" width="240"> <img src="img/activity-map.png" alt="The route coloured by power, with the power and heart rate chart below" width="240"> <img src="img/activity-power.png" alt="Heart rate recovery, the power curve, and power against heart rate" width="240">

An activity only shows the cards it has data for.

- **Route**: choose what colours the line, such as power, heart rate or slope. Open it full screen to zoom.
- **Chart**: choose the lines, time or distance, and one chart or separate ones. Tap an interval to see it in the chart.
- **Intervals** come from the workout or your laps. If there are none, the app looks for hard parts. **Edit** changes them.
- **Rep by rep**, heart rate recovery, climbs, **Durability** and W′ show how you held up.
- **Best efforts** and the power curve compare the ride with your last 90 days and all time.
- **Ratings & Gear**: say how hard it was and how you felt, and pick the bike or shoes.

The ⋮ menu makes a segment, saves the activity as a FIT file, or crops the start and end. A crop can be undone.

<img src="img/run.png" alt="A run with pace, grade adjusted pace and climbing" width="240">

**Runs** show pace instead of speed. They have splits, pace adjusted for hills (GAP), a pace curve and, with the right sensor, running dynamics such as cadence and ground contact.

## 7. Plan and workouts

<img src="img/plan-desktop.png" alt="A month in the calendar on a computer, with training phases, rides and planned workouts" width="720">

### Calendar

Tap a day to plan a workout, open what you did, or move or remove what was planned. A ride on the same day counts for the plan.

**+ Goal** adds an event with its date, length and priority. The app then shows the training phases up to that day and the form you can expect.

### Library

<img src="img/plan.png" alt="A week in the calendar on a phone" width="240"> <img src="img/library.png" alt="The workout library with a filter for category and duration" width="240">

The built-in workouts are named after French pastries. You can also:

- make your own with **New**;
- import workouts from `.zwo`, `.erg`, `.mrc` and intervals.icu `.txt` files;
- import routes from `.fit`, `.gpx` and `.tcx` files, to ride indoors or follow outdoors.

### Tests

Five tests are in the library.

| Test | Gives you |
|---|---|
| 3 + 12 min | CP and W′ |
| Ramp, 20 min, 2 × 8 min | FTP |
| Sprint | Your peak power |

After a test the app shows the result. Your numbers only change when you tap **Use as FTP** or **Use for W′bal**.

## 8. Progress

<img src="img/progress-desktop.png" alt="Progress on a computer with form and weekly volume" width="720">

Choose **All**, **Cycling**, **Running**, **Load** or **Health** at the top. Hold the title of a card, or use the layout button, to add, move, resize and remove cards as on [Ride](#screens-and-tiles).

- **Form** shows fitness, fatigue and form, and where your plan takes them.
- **Health** shows heart rate variability, resting heart rate, sleep and weight. **Log Wellness** adds a day by hand.
- **Cycling** has your power curve, power profile, FTP over time, efficiency and time in zones.
- **Running** has your pace curve, predicted race times, running load and running form.
- **Personal bests** lists your records.

The app never changes your FTP by itself. If your rides suggest another one, you see a button to use it.

Training load comes from power if there is any. Otherwise the app uses pace or heart rate, then how hard you said it was, then an estimate. The numbers are a guide, not medical advice.

## 9. Garmin and intervals.icu

Go to **Settings**, **Connectors**. You need a key from the service; the page explains how to get one.

- **Garmin** brings in your activities and health data. Your key can expire, so enter its end date and the app shows when a new one is due.
- **intervals.icu** brings in activities. With **Two-way plan sync**, your plan is the same in both.

**Get history** fetches earlier activities, from three months to everything. **Disconnect / Wipe Key** removes the key from this device.

New data comes in by itself every few hours. You choose how often in **Settings**, **Notifications**. On Android this also works with the app closed.

On a computer, an AI app such as Claude Code can read your training and help you plan. See [AI coach](mcp-coach.md).

## 10. Share with others

Nothing leaves your device until you share it. There is no DAFT.fit server: shared things go through servers you choose in **Settings**, **Sharing & privacy**. **Use suggested servers** fills in a set to start with.

> Someone who has received a ride can keep a copy. Taking it back asks the servers to delete it, but can't undo that.

### Share a ride

<img src="img/share.png" alt="The share window: who sees the ride and which data goes along" width="240">

Open the ride and tap the share button. Choose who sees it and which data goes along. A shared route is cut at both ends. You can add **Privacy zones** around places such as your home.

You choose what each group normally sees in **Settings**, **Sharing & privacy**.

### Circles and following

<img src="img/circle-feed.png" alt="The circle feed with a group ride, a challenge and a shared ride" width="240"> <img src="img/circles.png" alt="A circle with its members and what it may see" width="240"> <img src="img/challenges.png" alt="A segment challenge with medals" width="240">

A **circle** is a closed group, such as your club. Create one in **You**, **Circles**, and send the invite link. If **I let each member in** is on, you approve everyone. In the circle feed you share rides, write posts, plan group rides and start challenges.

**Following** is for public rides. Send someone your link or QR code, or add theirs.

### Challenges

A challenge is a single ride, a segment, a workout or a longer quest. Your device checks your rides against it. Nothing is published until you confirm.

### Live Beacon

Hold the start button on **Ride** and turn on **Share Live Beacon** to let a circle follow your ride live. You need a circle for this.

## 11. Your account and backup

Your account is a key that lives on your device. Nobody can reset it for you, so make a backup. Go to **Settings**, **Account & backup**.

| Backup | What is in it |
|---|---|
| Your key | Only your identity: who you are to your circles and followers. Protected by a passphrase |
| **Backup file** | Your activities, plan, settings and keys, in one encrypted file. The passphrase needs at least 12 characters |

The app can write the backup file daily or weekly to a folder you choose. It keeps the last seven. **Without the passphrase, nobody can open the file, and that includes you.**

Restoring replaces the data of that athlete. Activities from Garmin and intervals.icu are downloaded again after a restore, and a paired computer has to be connected again.

## Your phone and your computer

<img src="img/connect-computer.png" alt="The phone shows a code that the computer reads" width="240">

You can work with your phone's data on the computer. The two talk directly to each other over your own network.

1. On the phone, open **Settings**, **Devices & sync** and tap **Show code**. Android 17 asks if the app may use the local network.
2. On the computer, open **Settings**, **Devices & sync** and choose **Connect to your phone**. Paste the link, or open a picture of the code.
3. Check that both show the same number, and allow it on the phone.

The computer can always read. On the phone you decide whether it may also **Sync rides**, **Edit plan**, **Sync health data** and **Share rides**. If both changed the same thing, the phone wins. **Revoke** ends the access.

## 13. Other settings

- **Appearance**: language, light or dark, units, colours, and the style of the map. Some map styles need your own key from the provider.
- **Notifications**: a reminder in the morning of a planned workout, and news from circles and challenges.
- **Storage**: how many activities stay on the device. You can also save or delete files here.
- **About**: the version, and the setup again.

**Privacy.** There is no tracking. The app only contacts Garmin and intervals.icu if you connect them. The map comes from the provider you choose, so that provider can see which area you look at.

## 14. When something doesn't work

| Problem | Try this |
|---|---|
| Android won't install the app | An older DAFT.fit is still there. Make your backups, then uninstall it. See [Install](#1-install-and-first-start) |
| A sensor isn't found | Wake it up, and close other apps that use it. On Android, allow nearby devices |
| The trainer doesn't react | Tap **TRN** and check that it is connected and in the right mode |
| No position outdoors | Allow location for the app and wait for GPS under open sky |
| An activity has no chart or map | Its file isn't on this device. Open it while you are online, or import the file |
| Garmin stopped bringing in data | The key may have expired. Enter a new one in **Connectors** |
| Sharing doesn't work | Check that there are servers in **Sharing & privacy** |
| The phone and computer don't find each other | Put both on the same network and keep the code open on the phone. It works for about three minutes |
| The backup doesn't open | Use the passphrase from when that file was made |

Found a mistake? [Open an issue](https://github.com/mulderdj/daft.fit/issues) and leave out personal data: everyone can read it.

## 15. Words used in the app

| Word | Meaning |
|---|---|
| **FTP** | The power you can hold for about an hour. Your zones and load are based on it |
| **CP and W′** | Critical power, and the amount of work you can do above it before you have to ease off |
| **W′bal** | How much of W′ is left |
| **Match** | A hard effort that uses at least 2 kJ of W′ |
| **NP** | The steady power that would have cost you as much as this uneven ride |
| **IF** | NP divided by FTP |
| **TSS** | Training load. One hour at FTP is 100 |
| **Fitness, fatigue, form** | Your load over 6 weeks, over 1 week, and the difference |
| **Decoupling** | How far your heart rate drifts up at the same power |
| **EF** | NP divided by average heart rate. Higher means fitter |
| **GAP** | Your running pace as if the road were flat |
| **NGP** | Like NP, but for running pace |
| **HRV** | Variation between heartbeats, a sign of how rested you are |
| **RPE** | How hard it felt, from 1 to 10 |

The power zones are: Z1 Recovery, Z2 Endurance, Z3 Tempo, Z4 Sweet Spot, Z5 Threshold, Z6 VO2 Max and Z7 Anaerobic.
