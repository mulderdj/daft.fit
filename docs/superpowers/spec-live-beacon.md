# Phase 9c: Circle Live Beacon (zero-server live tracking)

Status: approved by DJ 2026-12-07 with the decisions in section 8. Docs only so far: nothing in `src/`, `android/` or `electron/` has changed.
Builds on Phase 9a circles, epoch keys, privacy zones and relays, all on main. No DAFT.fit server: points go
to the rider's own relays, encrypted so only the chosen circle's current members can read them.

## 1. Audit: what this reuses

| Part | There now (main) | Beacon use |
|---|---|---|
| Circles (`daft-protocol/circles.ts`, `daft-backend/share-circles.js`) | One epoch key per circle (AES-256), rotated on every join, leave or removal; posts are kind 30078 with `d = daft.fit:circle:<circle>:<post>`, AES-GCM bound to `d` | The circle's **current** epoch key, through a derived key (section 3) |
| Privacy (`daft-protocol/share-privacy.ts`) | Rider's `zones` (up to 10, radius in m), start/finish trim `trimM`, per-circle category switches (`gps`, `powerHr`, ...) | Same zones and switches, applied live (section 5) |
| Relays and outbox (`share-outbox.js`) | Rider-chosen relays, no defaults; the outbox retries until each relay takes an entry | Same relays, but **not** the outbox: a live point is never retried (section 4) |
| Keys | Only the phone holds the nsec; computers ask the phone to sign through the `share` scope | One phone signature per beacon, then a throwaway session key (section 3) |
| Secrets guard (`device-sync.ts`) | `assertNoSecrets` | On every payload before encryption and every event before publishing |
| Live data | `gps:fix` (`gps.js`, Android `platform/android/gps.js`), power/HR/cadence on `xf`, `watch:stopped` / `workout:stopped` | The beacon's inputs and stop signal |
| Map (`views/ride-map.js`, `charts/route-map.js`) | Live breadcrumb and course track | **Live Now** map |

## 2. What the rider sees

- **Before or during a ride:** a **Share Live Beacon** toggle with a circle picker (one circle per ride). Off by default,
  every ride. The picker lists only circles the rider owns or belongs to with a current epoch key.
- **While live:** a pill on the ride screen, **Live with \<Circle\>**. Tapping it offers **Stop sharing** (the ride goes on).
  When the rider is inside a privacy zone the pill says **Live with \<Circle\> · location hidden**.
- **Circle members:** a **Live Now** card at the top of the circle with a map (last point and the trail since they
  opened it) and a telemetry strip: speed or pace, power, heart rate, distance, elapsed time, and how fresh the point is.
  A point older than 60 s greys out and reads **Last update 2 min ago**. When the beacon ends the card reads **Ride finished** for 10 min, then goes.

No words like relay, epoch, key, Nostr or encryption in the UI.

## 3. Protocol

**Event.** NIP-78 app data, `kind 30078`, addressable, so each publish replaces the last on the relay:

```
{kind: 30078, pubkey: <session key>, created_at,
 tags: [["d", "daft.fit:live:<beaconId>"], ["h", <circle tag>], ["expiration", <now + 180 s>],
        ["alt", "Encrypted DAFT.fit live update"]],
 content: nip44v2(JSON payload, conversation key)}
```

- `beaconId`: 16 random bytes, new each time the toggle goes on.
- **Circle tag** `h`: first 16 bytes of `HMAC-SHA256(epochKey, "daft.fit live tag v1")`, hex. Members compute it and
  subscribe with `{kinds: [30078], "#h": [tag]}`; relays can't tie it to the circle id, and it changes with each epoch.
- **Encryption: NIP-44 v2** with the conversation key `HKDF-SHA256(epochKey, salt = "daft.fit live", info = beaconId)`
  (32 bytes) in place of the ECDH key. Same epoch key members already hold, a separate key for beacons, and the
  NIP-44 format (padding hides the payload length). Circle posts stay AES-GCM; only the beacon uses NIP-44.
- `expiration` (NIP-40): relays that honour it drop a beacon that stopped updating, e.g. when the phone dies.
- **Session key.** Signing every 15 s with the phone's key would mean a phone round trip per point from a computer
  and ties every point to the rider's public key on the relay. So each beacon gets a throwaway key. When the toggle goes
  on, the phone signs once a **binding** `{beacon: beaconId, session: <session pubkey>, circle, epoch, until: <now + 12 h>}`
  as an unpublished Nostr event of the rider's key (kind 30078, `d = daft.fit:live-binding:<beaconId>`, the JSON as content). The binding rides inside every
  encrypted payload; members check its signature against the member list and drop events whose binding fails,
  whose `until` passed, or whose `pubkey` isn't the bound session key. On a computer this is one `share`-scope sign request.
  The session secret lives in memory only and is wiped on stop.

**Payload** (before encryption, `assertNoSecrets` first):

```
{v: 1, status: "live" | "hidden" | "ended", seq, t: <sample time ms>,
 pos: {lat, lon} | null,           // 5 decimals; null when hidden or GPS off for this circle
 speed, power, hr, cadence,        // null when the circle's switch is off or no sensor
 dist, elapsed, sport, binding}
```

`seq` goes up by one each publish; a member keeps the highest `seq` it has seen per beacon and ignores lower ones.

**Epoch change during a ride.** The next publish uses the new current epoch: new circle tag, new conversation key, new
binding signature (the phone signs again; from a computer, one more sign request). A removed member stops reading at the next update.

**Stop.** On `watch:stopped` / `workout:stopped`, on **Stop sharing**, or when the app closes cleanly: one last event
with `status: "ended"`, `pos: null`, telemetry null, and `expiration` now + 10 min. It replaces the live point on every relay that took it.

## 4. Timing and no stale replay

- Publish every **15 s** while moving and in the foreground.
- Slow to **30 s** when the app is in the background, battery below 30 %, or a relay refused the last publish;
  to **60 s** when battery is below 15 % or the rider has stood still more than 2 min. Back to 15 s when none of these hold.
- One point waits at a time. A newer point replaces it; a point whose `t` is more than **60 s** old is dropped, never sent.
  After a network gap only the newest fresh point goes. Beacon events never enter `share-outbox.js`.
- Members show a point older than 60 s as stale and hide a beacon with nothing new for 10 min.

## 5. Privacy

- **Zones:** a point inside any of the rider's privacy zones is sent as `status: "hidden"`, `pos: null`. Telemetry still
  goes if the circle allows it, so members see the ride is on without the place.
- **Start trim:** no position until the rider is `trimM` along the route from the start (the share setting, 300 m by default).
  The finish isn't known live; a zone around home covers it. If the rider has no zone set, the beacon still starts: a non-blocking tip beside the toggle suggests adding one and links to the setting. Zones are read at each publish, so one added mid-ride applies from the next update.
- **Circle switches:** `gps` off for that circle means `pos` is always null; `powerHr` off means power, HR and cadence are null.
  The beacon follows the switches at the moment of each publish.
- Indoor rides have no position: the beacon sends telemetry only.
- Nothing is stored after the ride: no beacon history on the sender; members keep the trail in memory only.
- Logs never carry a position, a payload, a key or the binding; the Phase 9 log test that greps captured logs for the nsec also greps for the session secret and a test latitude.

## 6. Strings

| Key | en | fr | nl |
|---|---|---|---|
| `beacon.toggle` | Share Live Beacon | Partager ma position en direct | Live Beacon delen |
| `beacon.pickCircle` | Share with | Partager avec | Delen met |
| `beacon.noCircle` | Join or start a circle to share your ride live. | Rejoignez ou créez un cercle pour partager votre sortie en direct. | Word lid van een kring of start er een om je rit live te delen. |
| `beacon.noZone` | You have no private areas yet. Add your home so the end of your ride stays private. | Vous n'avez aucune zone privée. Ajoutez votre domicile pour garder la fin de votre sortie privée. | Je hebt nog geen privézones. Voeg je huis toe zodat het einde van je rit privé blijft. |
| `beacon.pill` | Live with {circle} | En direct avec {circle} | Live met {circle} |
| `beacon.pillHidden` | Live with {circle} · location hidden | En direct avec {circle} · position masquée | Live met {circle} · locatie verborgen |
| `beacon.stop` | Stop sharing | Arrêter le partage | Stoppen met delen |
| `beacon.liveNow` | Live Now | En direct | Nu live |
| `beacon.lastUpdate` | Last update {ago} | Dernière mise à jour {ago} | Laatste update {ago} |
| `beacon.finished` | Ride finished | Sortie terminée | Rit afgelopen |
| `beacon.hiddenHere` | Location hidden | Position masquée | Locatie verborgen |
| `beacon.indoor` | Riding indoors | Sur home trainer | Binnen aan het fietsen |
| `beacon.banner` | {name} is live in {circle} | {name} est en direct dans {circle} | {name} is live in {circle} |
| `beacon.notifyToggle` | Notify me when someone goes live | Me prévenir quand quelqu'un passe en direct | Laat het me weten als iemand live gaat |
| `circles.pin` | Pin circle | Épingler le cercle | Kring vastzetten |

Checked at 412 px in all three languages, the pill on the ride screen in particular.

## 7. Batches

1. `daft-protocol/live-beacon.ts`: tag, key derivation, binding, build and open, `seq` and staleness rules, with tests
   (wrong epoch, wrong binding, expired binding, replayed `seq`, point over 60 s, zone hit, switches off, `assertNoSecrets`).
2. Sender: `daft-backend/live-beacon.js` on `gps:fix` and the live metrics, throttle, publish to the rider's relays,
   stop on `watch:stopped`; phone signing of the binding and the `share`-scope request from a computer.
3. UI: toggle and picker, pill, Live Now card on the circle page with `<route-map>` and the strip, the Live Now banner, per-circle pin and notification toggle (Android local notification; desktop `Notification`); en/fr/nl; 412 px screenshots.
4. Live check on DJ's machine: two devices, one circle, rider's relay. The cloud session can't reach public relays.

## 8. Decisions (DJ, 2026-12-07)

1. **Session key:** approved. A throwaway session key per beacon, vouched for once by the phone at the start (section 3).
2. **Privacy zone:** the beacon never refuses to start without a zone. With none set, a non-blocking tip (`beacon.noZone`) shows next to
   the toggle; any zone the rider adds, also mid-ride, applies from the next update (section 5).

3. **Notifications:** an in-app **Live Now** banner shows automatically when a circle member goes live (tap opens the circle's Live Now card).
   Each circle also gets a **Notify me when someone goes live** toggle for system notifications: on by default for pinned (close) circles,
   off for the others. Circles have no pinned flag on main yet, so Batch 3 adds a local-only `pinned` setting per circle
   (never synced to members). A system notification names only the member and circle, never a place.

## 9. Coach mode (DJ, 2026-12-14)

The beacon is also a tool for a coach to watch their riders live.

- **More in each update**, each behind the circle's own switch, read at every publish:
  - cadence (cadence switch)
  - metres climbed (elevation switch)
  - heart rate and power zones from the rider's own threshold heart rate and FTP (thresholds switch, with power and heart rate on)
  - the workout step: number of total, seconds left, and its power, speed or cadence target (a new circle-only switch, `plan`: "My workout (step and target)")
  - The Coach preset turns all of these on.
- **Coach updates:** the circle owner sets Live updates to "Every 5 s, for a coach" (`rules.live = "coach"`). Riders in that circle send every 5 s while the app is open (30 s in the background, 60 s on a low battery or standing still). Members of that circle poll every 5 s.
- **Coach view:** the Live Now card is a grid, one tile per rider in name order, finished rides last. Each tile shows the step and target with a green, amber or red edge for how well the rider holds it (within 5 %, within 10 %, beyond). It also shows power and heart rate with zones, then cadence, speed or pace, distance, climb and time. A tap opens the tile wide with the map and the last 10 minutes of power and heart rate, kept in memory only.
- **Later:** two-way coaching (the coach sends a message or changes a target).
