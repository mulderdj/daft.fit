# Phase 8b: indoor and outdoor running in the app

Status: built 2026-12-14, in review. Approved by DJ on 2026-12-14 with two additions: foot pods and Stryd count
outdoors too, and an activity selector for a workout. Not yet checked on a real treadmill, foot pod or Stryd.

## 1. Audit

Before 8b the app read runs from Garmin, intervals.icu and `.fit` files (Phase 8) but could not record one.

| Part | There before | Missing |
|---|---|---|
| Recording (`models.js`) | Rides only: the file is always cycling, distance from power or a speed sensor | A run's sport and sub sport, distance from measured speed, cadence in strides as FIT keeps it |
| Bluetooth (`ble/`) | FTMS Indoor Bike Data and control; Cycling Power; CSC | FTMS Treadmill Data and speed and incline control; Running Speed and Cadence (0x1814); a foot pod slot |
| Workouts (`watch.js`) | A step's share of FTP to ERG watts, a slope to sim mode | A run's step: a share of threshold pace to belt speed, a slope to incline |
| Ride screen | Speed, distance | Pace |
| Picking what to record | Nothing: every recording is a ride | A selector |

## 2. What is built

**Activity selector** (`activity-kind.js`, `<activity-kind-select>` beside Start). Four kinds: ride indoors, ride
outdoors, run on a treadmill, run outdoors. Per rider, on this device; the first default follows Settings > Sports
(running only: run outdoors; otherwise ride indoors). Fixed while an activity runs and hidden while riding; after
a stop it can still be put right before saving. With one sport chosen in Settings > Sports, only its kinds are
offered. Picking a workout whose file says `<sportType>run</sportType>` switches a ride to a run on the treadmill;
a ride's file changes nothing, so a runner can follow it by feel.

**Saved as.** Run on a treadmill: `running` / `treadmill`. Run outdoors: `running` / `road`. Ride outdoors:
`cycling` / `road`. Ride indoors: as before (virtual activity without GPS). The summary carries the same, so
Training, the challenge grader and pace analysis treat it as a run (treadmill pace stays out of best paces, as
Phase 8 decided).

**Recording a run.** Distance comes from measured speed: the treadmill, a foot pod or GPS, never from power.
With GPS and no fresh sensor speed for 5 s, GPS counts the distance (as `gps.js` already decides); otherwise the
speed is integrated. On a treadmill the altitude climbs at the step's incline. Cadence from a foot pod (steps per
minute) is saved as strides per minute, half, as FIT stores running cadence; the analysis doubles it back.

**Treadmill** (FTMS 0x1826 with Treadmill Data 0x2ACD, in the trainer slot). Read: speed, total distance,
incline, ramp angle, elevation, energy, heart rate, times, force on belt and power. Supported Speed (0x2AD4)
and Inclination (0x2AD5) ranges are read and every command is held to them. Control: Set Target Speed (0x02)
and then Set Target Inclination (0x03), one after the other.

Safety, by design: the app never starts, stops, pauses or resets the belt. Connecting asks for control
(0x00) only, without Start or Resume (0x07). Stopping the run, Reset trainer and a step without a speed send
nothing. Watts and resistance targets are never sent to a treadmill. The runner starts and stops the belt with
the treadmill's own keys.

**Foot pods** (new slot `ble:footPod`, a card under Speed & Cadence). Running Speed and Cadence (0x1814):
speed, cadence and stride length. Stryd also gives running power over Cycling Power (0x1818), read by the
existing decoder. Speed, cadence and power each have the usual source switch, and appear in Settings > Data
sources when another sensor gives the same. Works indoors and outdoors.

**Run workouts.** A run's step: a share of 5 or less is of threshold pace (Zwift's run files work this way)
and sets the belt speed; a slope is the incline; watts are running power, shown as the target to follow by feel
and never sent to the treadmill. Threshold pace is the rider's own (Profile > thresholds); without one, 5:00 per
km stands in, as 200 W does for a missing FTP.

**Pace tile.** Live pace per km or mile from the speed that counts; on a treadmill step the target pace beside it.
Added to the tile list; not in the default layouts.

## 3. Not done (next)

- A check on a real treadmill (FTMS), a foot pod and a Stryd, and on the Android emulator.
- Starting GPS by itself when an outdoor kind is picked: today the rider connects GPS as for an outdoor ride.
- A run's own default screen (pace, distance, heart rate, cadence in place of power).
- Running power zones and a running power target in watts that the app checks.
- ANT+ foot pods and ANT+ FE-C treadmills.
