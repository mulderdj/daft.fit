# Phase 6: Bluetooth and Tacx trainer hardening (12b)

Status (2026-12-07): the software part below is built and tested against fake devices. The live session on the rider's Tacx trainer is still to do (section 5).

## 1. Audit

| Area | Was there | Gap closed in this phase |
| --- | --- | --- |
| Codecs `src/ble/protocols/` (FTMS, Cycling Power, CSC, Heart Rate, FE-C) | Complete, with tests per service | A packet cut short made later fields read the wrong bytes; an FE-C frame without its checksum, or with a wrong length, was accepted |
| Log and recorder `src/ble/ble-log.js` | Event log (500), recorder started by hand | Commands sent were not recorded; a full recording lost the newest packets; nothing to look at when the recorder was off |
| Commands `src/ble/session.js` | One GATT queue, write and forget | No answer awaited, no retry, the same target sent several times, one hanging write held up everything |
| Stop and disconnect | Trainer kept its last target | No release; stopping a workout even sent its first step again |
| Reconnect | 3 attempts in 3 s | Too short; a drop during setup counted as connected; an old attempt could end a newer connection |

## 2. Parser tests

`test/daft-ble-hardening.spec.mjs` (in `npm run test:daft`) holds hex packets with the values they must give: power, cadence, speed, heart rate, resistance, control point answers and machine status. Each is also decoded at every shorter length, and 2000 random packets must not throw.

- A field that does not fit ends the packet. The fields before it count.
- An FE-C frame is 13 bytes with length 9 and a correct checksum; a bare 8-byte page is read too.

The hex packets are written from the Bluetooth SIG and ANT+ FE-C layouts. **They are not captures.** Captures come from section 5: a saved recording put in `test/ble/fixtures/*.json` is replayed by `test/ble/session.test.js` without further code.

## 3. Connection and packet log

In the sensor panel (Ride header, tap a sensor), under **Log**:

- **Log:** the last 500 events over all sensors (30 shown per sensor): connect, services, drops, attempts, commands, retries, refusals.
- **Packets:** the last raw packets of the sensor in hex, received (`<`) and sent (`>`). The last 200 per sensor are always kept, in memory only.
- **Save log:** events and those last packets as JSON, so a problem can be saved after it happened.
- **Record packets:** everything from start to stop, the newest 50,000 packets; `dropped` says how many older ones are gone. Format `daft-ble-recording` version 1; sent packets have `dir: "out"`.

Files hold device names and sensor data, no keys or account data. Nothing leaves the device unless the rider saves and shares the file.

## 4. Commands, release and reconnect

`src/ble/trainer-control.js` is the command channel for one connection:

- One command at a time. Over FTMS the trainer's answer is awaited (2 s); FE-C has none.
- Only the newest target waits behind the one under way. A target the trainer already has is not sent again.
- No answer or a failed write: at most 3 times in total, and not when a newer target came. A write that never ends is given up after 2 s.
- `controlNotPermitted`: ask for control once, then send the target again. Other refusals are logged and not repeated.
- A trainer that does not answer the first request is not waited for after that.
- Control lost to another app: asked back with the target, at most once in 5 s.

**Release** is the lowest resistance, or a level road when the trainer does not support resistance control.

- Stop or discard: released until there is a new target, another mode or a new ride. What the stop itself sets does not count. A reconnect keeps it released.
- Disconnect in the app: released first (at most 1.5 s), then the link is closed.
- Pause keeps the target.
- When the link drops, the app cannot release anything; what the trainer does then is its own behaviour. The same goes for closing the app without Disconnect.

**Reconnect:** 7 attempts with waits adding up to about a minute, then the target is sent again. After 3 s the rider is told (`<identifier>:lost` dims the tiles and shows the toast) while it goes on trying. Disconnect or a new connection ends the old attempts.

## 5. Still to do

1. Live session on the Tacx trainer, recorder on: connect, ERG steps, slope, stop, walk out of range and back, Disconnect. Check that the resistance really goes down on stop, and which commands the trainer refuses.
2. Put that recording in `test/ble/fixtures/`.
3. The same on Android: the native plugin has its own timeouts, not tested here.
4. ANT+ (`src/ant/devices.js`) has none of section 4 yet.
5. Add-ons from 12b: Wahoo legacy, and spin-down from the app.
