<!-- audience: contributor, maintainer | sources: kmp/build-logic/, kmp/app/, kmp/core/, kmp/ui/, kmp/feature/, kmp/gradle/libs.versions.toml, .github/workflows/kmp.yml | checked: 2026-12-24 -->
# DAFT.fit: developer guide

How the app in `kmp/` is organised, and how to build, test and change it. For what the app does, see the [user guide](user-guide.md). Commands run in `kmp/` unless it says otherwise.

**Contents**

1. [Set up](#1-set-up)
2. [Modules](#2-modules)
3. [How the app fits together](#3-how-the-app-fits-together)
4. [Data and keys](#4-data-and-keys)
5. [Sensors and recording](#5-sensors-and-recording)
6. [Sharing and the phone link](#6-sharing-and-the-phone-link)
7. [Tests and checks](#7-tests-and-checks)
8. [Build and release](#8-build-and-release)
9. [How to make common changes](#9-how-to-make-common-changes)
10. [The old app in this repository](#10-the-old-app-in-this-repository)

---

## 1. Set up

You need JDK 21 and the Android SDK. Set `ANDROID_HOME`, or write `sdk.dir=/path/to/sdk` in `kmp/local.properties`, which git ignores.

```sh
./gradlew :app:desktop:run              # the desktop app
./gradlew :app:android:installDebug     # on a connected phone
```

The debug build has the same application id, `fit.daft.app`, as the release build but another key. Android won't install one over the other.

If Maven Central answers with error 429, copy `kmp/ci/maven-mirror.init.gradle` to `~/.gradle/init.d/`. CI does the same.

The app is Kotlin Multiplatform with Compose Multiplatform. Room stores the data, Ktor does the network, Kable does Bluetooth and MapLibre draws the maps. The versions are in `kmp/gradle/libs.versions.toml`.

## 2. Modules

| Module | What is in it |
|---|---|
| `:core:domain` | Workouts and their file formats, power physics, the ride timer, voice coach, Power Match, plan checks. Pure Kotlin |
| `:core:fit` | Reading and writing FIT files. Pure Kotlin |
| `:core:training` | Training load, readiness, ride and run analysis, the power model, personal bests. Pure Kotlin |
| `:core:protocol` | The format and encryption of everything that is shared, and challenge grading |
| `:core:storage` | The Room databases, the key vault and the backup file |
| `:core:hardware` | Bluetooth, GPS, sound, speech and the screen lock |
| `:core:sync` | Relays and file servers, circles, challenges, Live Beacon, the phone link and background jobs |
| `:core:connectors` | Garmin and intervals.icu |
| `:core:ai` | The tools an AI app can use |
| `:ui:designsystem` | Theme, shared controls, icons and all texts |
| `:ui:charts`, `:ui:maps` | Charts and maps |
| `:feature:ride`, `:feature:training`, `:feature:analysis`, `:feature:social`, `:feature:devices`, `:feature:settings` | The screens. `training` holds Feed, Plan and Progress |
| `:app:shared` | Brings everything together: navigation, the data of each athlete, first start |
| `:app:android`, `:app:desktop` | What only that platform can do, such as notifications and file pickers |

Which module may use which is fixed in `kmp/build-logic`, in `DaftBoundariesPlugin.kt`, and checked in CI. The main rules:

- `core` never uses `ui`, `feature` or `app`.
- A feature never uses another feature. If two need to work together, `:app:shared` connects them.
- The pure modules use no Android, Java file or network code.
- Only `:ui:maps` uses MapLibre, and only the platform code in `:core:hardware` uses Kable.
- `BouncyCastleProvider` is never registered. Call the BouncyCastle classes directly.

If you need a new dependency between modules, change the list in the plugin in the same pull request and say why.

Code goes in `commonMain` when it can. Platform code is in `androidMain` and `desktopMain`.

## 3. How the app fits together

`AppContainer` in `:app:shared` is the root. It owns what all athletes share, such as sensors, language and theme.

It holds one `RiderScope` at a time: everything that belongs to the current athlete, with their own database, keys and controllers. Switching athletes closes the scope and opens another, so data can't leak between them. Anything new that belongs to a person goes in `RiderScope`.

`PlatformAppServices` is the list of what a platform must provide. Android and desktop each implement it, and tests use `TestPlatformServices`.

A screen has four parts:

| Part | Does |
|---|---|
| `…UiState` | Everything the screen shows, as one immutable value |
| `…Intent` | What the user can do |
| `…Controller` | Handles intents and publishes the state |
| `…Screen` | Draws the state and sends intents. It has no logic of its own |

There are no Android ViewModels. `DaftApp.kt` chooses the page and lays it out for a phone, tablet or computer.

## 4. Data and keys

**Databases.** Each athlete has a Room database, described in `DaftEntities.kt`: activities, summaries, plan, workouts, health, bikes and shoes, and a table for settings. A computer connected to a phone keeps the phone's data in a separate replica database. The schemas are saved in `kmp/core/storage/schemas`.

> When you change an entity, raise the version of the database, write a migration and commit the new schema. People have data in version 1, and it exists nowhere else.

**An activity** is a FIT file plus a summary. The lists and the progress charts use the summaries. The activity page reads the file.

**Keys.** `KeyVault` keeps the account key and `ConnectorVault` the Garmin and intervals.icu keys. Both are sealed with Android Keystore, the Secret Service on Linux or DPAPI on Windows. Never log a key, and never put one in the database or an error message.

**Backup.** `BackupFileCodec` writes one encrypted file. Files made by the old app must stay readable, and a test checks that with a saved example.

**Data folder on a computer:** `~/.local/share/daft-fit` on Linux, `%APPDATA%\daft-fit` on Windows.

## 5. Sensors and recording

`BleTransport` hides the platform's Bluetooth. The files in the `gatt` package of `:core:hardware` turn bytes into values and back, one file per kind of sensor. `BleDeviceManager` holds the connections and `TrainerControl` steers the trainer.

`RideController` takes the sensor values once a second, runs the workout and saves each second. A ride therefore survives a crash.

On Android a foreground service keeps recording when the screen is off.

## 6. Sharing and the phone link

DAFT.fit has no server of its own. Small signed messages go through Nostr relays, and files go to Blossom file servers. Both are chosen by the user. What goes to a circle is encrypted for its members.

- `:core:protocol` defines the messages. Older versions of the app must be able to read them, so add fields but don't change what a field means.
- `SharingController` sends and receives. `ShareOutbox` tries again later if a server can't be reached.
- `SharePrivacy` decides what is taken out of a ride before it is shared. Every new field of a shared ride has to go through it.

The **phone link** is separate. The phone runs a small server on the local network, and the computer connects to it after both show the same number. `PhoneHost` is the phone's side, `PhoneConnection` the computer's. The phone's data wins.

**Background jobs** run in this order: sync, circles, plan, challenges, backup, reminder, notify. Android starts them with WorkManager. On a computer they run while the app is open. One failing job doesn't stop the others.

**AI access** uses a small program that the desktop app puts in its data folder. Its source is in `server/mcp`. After changing it, run this in the top folder and commit the result:

```sh
npm ci && node scripts/build-kmp-mcp.mjs
```

## 7. Tests and checks

```sh
./gradlew :core:training:desktopTest                          # one module
./gradlew :app:shared:desktopTest --tests '*RideDayTest'      # one class
./gradlew desktopTest testDebugUnitTest :app:desktop:test     # everything
./gradlew :checkArchitectureBoundaries                        # module rules
```

Tests in `commonTest` run on both platforms. `desktopTest` is the quickest, so use it while you work.

- **Examples from the old app.** The files in `kmp/test-fixtures` hold results of the old JavaScript code. The Kotlin code has to give the same numbers. If a difference is intended, say so in the test.
- **Screens.** `DaftAppRenderTest` draws the pages in several sizes. Other tests in `:app:shared` press buttons and check that touch areas are large enough and don't overlap.
- **Two devices.** `CirclesInAppTest` and `PhoneAndComputerTest` run two apps in one process with a pretend network.

These tests can't show problems with real Bluetooth, GPS or the map on Android. Try those on a phone.

CI (`.github/workflows/kmp.yml`) runs the boundaries, all tests, a start of the desktop app, and release builds. It starts when something in `kmp/` changes. `npm run docs:check` checks the links and paths in the documentation.

## 8. Build and release

| Command | Result |
|---|---|
| `./gradlew :app:android:assembleRelease` | One unsigned APK per processor type |
| `./gradlew :app:android:bundleRelease` | A bundle for an app store |
| `./gradlew :app:desktop:packageDeb` | A Linux package. `packageRpm` makes the other kind |

- Run `assembleRelease` and `bundleRelease` **separately**. Together, the APKs are not split per processor.
- A desktop package can only be made on the system it is for. The Windows installer is made, installed and started on a Windows machine in GitHub Actions (`kmp.yml`, `release.yml`).
- Sign the APK with `apksigner`. The release key is not in the repository and must never be.

**For a new version**, change `versionCode` and `versionName` in `kmp/app/android/build.gradle.kts` and `packageVersion` in `kmp/app/desktop/build.gradle.kts`. `versionCode` has to go up each time.

## 9. How to make common changes

**A text.** Every text exists in English, French and Dutch, in the `i18n` folder of `:ui:designsystem`. Put new ones in `LocaleKmp.kt`, with a key that starts with `kmp.`. The other three files hold the texts that came from the old app, and a test checks that their number of keys stays the same.

**A Ride tile.** Add it to `RideTileCatalog`, draw it in `:feature:ride`, and add its value to `RideUiState`. Saved layouts name tiles by their id, so never rename an id.

**A sensor.** Write a codec in the `gatt` package with a test that uses real bytes, add its identifiers to `BleUuids` and connect it in `BleDeviceManager`. Then show it in `:feature:devices`.

**A setting.** Store it in the athlete's settings table and add it to the state, intents and controller in `:feature:settings`. Check that it survives a backup and restore.

**A figure in the analysis.** Calculate it in `:core:training` with a test, and only draw it in the feature module.

## 10. The old app in this repository

`src/`, `electron/` and `android/` hold the web, Electron and Capacitor app up to 0.2.3. It isn't developed any more. It is still useful as the reference for the numbers in `kmp/test-fixtures`; the `scripts/export-kmp-*.mjs` scripts make those files from it. Its own guide is [in the archive](archive/developer-guide-old-app.md).

`server/mcp` is not old: the new app uses it.
