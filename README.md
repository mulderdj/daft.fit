<picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/images/logo/lockup-dark.svg">
  <img src="src/images/logo/lockup-light.svg" alt="DAFT.fit" width="240">
</picture>

# DAFT.fit

Training for cyclists and runners, kept on your own device. Ride workouts on a smart trainer, record rides and runs outdoors, and see your training, health and plan in one place. There is no sign-up and no DAFT.fit server.

<img src="docs/img/ride.png" alt="A workout on the Ride page" width="190"> <img src="docs/img/feed.png" alt="The Feed with readiness and next workouts" width="190"> <img src="docs/img/activity-map.png" alt="A ride with its route coloured by power" width="190"> <img src="docs/img/progress.png" alt="Form and fitness on the Progress page" width="190">

**[Read the user guide](docs/user-guide.md)** for everything the app does.

## What it does

- **Ride and run**: workouts in ERG, resistance or slope mode, outdoor recording with GPS, a voice coach, and screens you arrange yourself.
- **Understand**: every activity with map, chart, intervals, climbs, power curve and W′ balance. Runs have their own page with pace and running form.
- **Plan**: a calendar with goals and training phases, a workout library, and FTP and CP tests.
- **Follow your progress**: form, readiness, power, running and health over time.
- **Bring your data**: Garmin, intervals.icu, and FIT, GPX and TCX files.
- **Share only what you want**: encrypted circles with friends, challenges and a live beacon.
- **Ask an AI**: let an AI app on your computer [read your training and help you plan](docs/mcp-coach.md).

It works with Bluetooth trainers (FTMS and Tacx FE-C), power meters, heart rate straps, speed and cadence sensors, foot pods, Moxy, CORE and OpenBikeControl. The app is in English, French and Dutch.

## Install

**Android 8 or newer**: download the APK from [Releases](https://github.com/mulderdj/daft.fit/releases). Nearly every phone takes `arm64-v8a`; old 32-bit phones take `armeabi-v7a`.

Version 0.3 is a new app and can't be installed over 0.2 or older. [Make your backups first](docs/user-guide.md#1-install-and-first-start), because uninstalling the old app deletes its data.

**Linux and Windows**: build it from source for now.

## Build it yourself

The app is written in Kotlin with Compose Multiplatform and lives in `kmp/`. You need JDK 21, and the Android SDK for the Android app.

```sh
cd kmp
./gradlew :app:desktop:run               # run it on this computer
./gradlew :app:desktop:packageDeb        # Linux package (packageRpm, packageMsi, packageExe)
./gradlew :app:android:assembleRelease   # Android
./gradlew desktopTest testDebugUnitTest :app:desktop:test   # tests
```

An APK you build yourself has to be signed before Android installs it.

## The older app

The web, Electron and Capacitor app up to 0.2 is no longer developed. Its last version, with its own README and guides, is at the tag [`old-app-0.2-final`](https://github.com/mulderdj/daft.fit/tree/old-app-0.2-final). Its code is still in `src/`, `electron/` and `android/`, and the [developer guide](docs/developer-guide.md) describes it. The browser version and ANT+ only exist there.

## Licence

[MIT](LICENSE.txt)
