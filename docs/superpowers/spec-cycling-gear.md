# Phase 8c: bike gear tracker

Status: approved by DJ 2026-12-07 with the decisions in section 8. Built 2026-12-07 in three batches (branch `claude/project-thread-57pe41`). Where the build goes beyond the text below: the pre-ride picker lives in the Ride header (`<ride-bike>`, its own row under 780 px) and its pick is given to the next recorded ride; the dev seed (`?simulate&history`) adds two bikes.
Phase 8 kept running shoes only ("shoes only, no bike parts"). This is the deliberate extension to bikes, still
with no component inventory: a bike, its distance and hours, one service interval, and retiring it.

## 1. Audit: the shoe tracker this copies

| Part | Shoes today | Bikes |
|---|---|---|
| Maths, pure (`src/training/shoes.js`) | `shoeProblem`, `newShoe`, `withDefault`, `retired`, `defaultOn`, `shoeOf`, `shoeTotals`. A shoe's distance is never stored: it is `startMeters` plus the merged runs that count for it | `src/training/bikes.js`, the same functions for bikes, plus hours and the service count |
| Default periods | Each time a shoe becomes the default it gets `{from, to}` (days); the period that starts latest wins, so changing the default never moves older runs. "Older runs too" adds a period from `0000-01-01` | The same, kept apart for **outdoor** and **indoor** rides (section 3) |
| Rider's choice per run | `ratings.shoeId` under any of the run's `mergedIds`; `'none'` for no shoe | `ratings.bikeId`, same rules |
| Store (`src/storage/idb.js`, `src/db.js`) | `shoes` store, added in store version 9 | `bikes` store, store version 10 |
| Wiring (`src/training/history.js`) | `shoes`, `putShoes`, `addShoe`, `editShoe`, `setDefaultShoe`, `retireShoe`, `chosenShoes`, `setRunShoe`, `shoeReport`; on a computer paired with a phone that knows shoes, the phone's shoes are the shoes | `bikes`, `putBikes`, `addBike`, `editBike`, `setDefaultBike`, `retireBike`, `logService`, `chosenBikes`, `setRideBike`, `bikeReport`, with the same phone rule |
| Phase 7 sync | Collection `shoes` (`device-sync.ts`, `deletable: true`), fields in `phone-records.js`, checked by `shoeProblem` in `phone-writes.js` (put only: retired, never deleted). Asked only of a phone that names `shoes` in `features` | Collection `bikes`, feature `bikes`, same write rules. `ratings` gains `bikeId` |
| UI | `<shoes-panel>` in the rider menu's Shoes tab: bar to the retire distance, Add, Edit, Make default, Retire; retired ones folded away. Run page: shoe picker in `run-cards.js` | The Shoes tab becomes **Equipment**: `<shoes-panel>` and a new `<bikes-panel>` (same layout) as two sections. Ride page: a bike picker in the same place as the shoe picker |
| AI coach (`coach/read.js`) | `shoes` list, read only | `bikes` list, read only |
| Tests | `test/training/shoes.test.js` (7 cases), `test/views/shoes-panel.test.js`, sync specs | The same cases for bikes, plus indoor/outdoor, hours and service |

"Gear" already means the trainer's virtual gears in the app, so the shared tab is called **Equipment** and the bike strings say **Bikes**.

## 2. Data model

```
bike  {id, name, type, isDefault, startDate, initialKm, serviceKm, servicedAt,
       defaults: [{from, to, older?}], retiredAt, addedAt, updatedAt}
```

| Field | Meaning | Checked by `bikeProblem` |
|---|---|---|
| `name` | 1 to 100 characters | as `shoeProblem` |
| `type` | `road`, `gravel`, `mtb` or `indoor` | one of the four |
| `isDefault` | the default of its slot: `indoor` bikes for indoor rides, the other types for outdoor rides | boolean |
| `startDate` | first day the bike was ridden (YYYY-MM-DD); rides before it never count for it by default | a day, not after today |
| `initialKm` | km already ridden before DAFT.fit counted (like `startMeters`) | 0 to 100,000 |
| `serviceKm` | optional service interval in km (chain, wax); null for none | null or 50 to 20,000 |
| `servicedAt` | when **Log service** was last tapped (ms); null for never | null or a time |
| `defaults` | default periods, as shoes; `older: true` marks a backfill period (section 3) | as shoes |
| `retiredAt` | day retired; null while in use | a day |

Field names follow DJ's brief (`startDate`, `initialKm`); shoes store metres, bikes store km to one decimal.
No brand field and no parts: a bike is one line.

## 3. Which bike a ride counts for

Cycling rides only (`familyOf(s) === 'cycling'`), hidden ones left out, after merging, so a ride from the
local trainer `.fit`, Garmin `.fit` and intervals.icu counts once (`local > Garmin .fit > intervals.icu`, as `merge.js` keeps it).

1. The rider's choice wins: `ratings.bikeId` under the ride's id or any of its `mergedIds`. `'none'` means no bike.
2. Otherwise the default of the ride's day **in its slot**: `isIndoor(s)` (sports.js: virtual, indoor, or recorded
   in DAFT.fit) picks the default `indoor` bike, else the default outdoor bike. One default per slot at a time.
3. Making a bike the default starts a period today and ends the slot's old default yesterday, as `withDefault`
   does, but only among bikes of the same slot.
4. **Older rides too** (a check box when adding, as shoes): a period from `startDate` with `older: true`.
   `defaultOn` prefers a normal period over an `older` one, so a backfill only fills days no other default covered.
   (Shoes get the same effect from a period starting at `0000-01-01`; bikes have a real start date, so they need the flag.)
5. A ride before `startDate` never counts for that bike by default; the rider can still pick it by hand.

Retiring ends the bike's default period (as `retired`). Its rides stay counted.

## 4. Totals

`bikeTotals(bikes, rides, chosen)` returns per bike:

- `km`: `initialKm` + the distance of its rides (indoor rides count their virtual distance; the chain still turned).
- `hours`: moving time of its rides. A summary's `movingTime` where the source gives one, else `duration`.
  Batch 1 checks what each source fills: intervals.icu gives `moving_time`, a Garmin `.fit` has `total_timer_time`,
  a DAFT.fit ride counts its seconds of samples.
- `rides`: count.
- `sinceService`: km of rides that started after `servicedAt` (all of them when it is null, plus `initialKm`).
- `warning`: `serviceSoon` from 90 % of `serviceKm`, `service` from 100 %; none without an interval or once retired.

No retire distance and no wear bar: bikes don't wear out at a distance. The bar shows `sinceService` against `serviceKm` when set.

## 5. UI (same layout as `<shoes-panel>`)

Equipment tab, with a **Shoes** section (unchanged) and a **Bikes** section below it. One row per bike: name, type, `Default` / `Retired` badges, `1,234 km · 56 h · 78 rides`, and when an
interval is set a bar `Service in 120 km` (or `Service due`). Actions: **Edit**, **Make default**,
**Log service** (one tap, no dialog, then a toast with Undo), **Retire bike** (confirm, as shoes).
Add / Edit form: Name, Type, Start date, Already ridden (km or mi), Service every (km or mi, optional),
Default for new rides from today, Also count older rides from the start date. Retired bikes fold away.

Ride page: a bike picker beside the ride's summary: `Default: <name>`, each bike in use, `No bike`.
Distances show in km or mi as the rider measures, as shoes do.

| Key | en | fr | nl |
|---|---|---|---|
| `equipment.title` | Equipment | Équipement | Uitrusting |
| `bikes.title` | Bikes | Vélos | Fietsen |
| `bikes.lead` | How far and how long each bike has ridden, each ride counted once. | Distance et temps de chaque vélo, chaque sortie comptée une fois. | Hoe ver en hoe lang elke fiets reed, elke rit één keer geteld. |
| `bikes.empty` | No bikes yet. Add one to count its distance. | Aucun vélo. Ajoutez-en un pour compter sa distance. | Nog geen fietsen. Voeg er een toe om de afstand te tellen. |
| `bikes.addBike` | Add bike | Ajouter un vélo | Fiets toevoegen |
| `bikes.type` | Type | Type | Type |
| `bikes.typeRoad` | Road | Route | Racefiets |
| `bikes.typeGravel` | Gravel | Gravel | Gravel |
| `bikes.typeMtb` | Mountain bike | VTT | Mountainbike |
| `bikes.typeIndoor` | Indoor | Home trainer | Indoor |
| `bikes.startDate` | First ride | Première sortie | Eerste rit |
| `bikes.initial` | Already ridden | Déjà parcouru | Al gereden |
| `bikes.serviceEvery` | Service every | Entretien tous les | Onderhoud elke |
| `bikes.makeDefault` | Default for new rides from today | Par défaut pour les nouvelles sorties dès aujourd'hui | Standaard voor nieuwe ritten vanaf vandaag |
| `bikes.olderRides` | Also count older rides from the first ride that have no bike | Compter aussi les sorties plus anciennes sans vélo depuis la première sortie | Tel ook oudere ritten zonder fiets mee vanaf de eerste rit |
| `bikes.default` | Default | Par défaut | Standaard |
| `bikes.totals` | {km} · {h} h · {n} rides | {km} · {h} h · {n} sorties | {km} · {h} u · {n} ritten |
| `bikes.serviceIn` | Service in {d} | Entretien dans {d} | Onderhoud over {d} |
| `bikes.serviceDue` | Service due | Entretien à faire | Onderhoud nodig |
| `bikes.logService` | Log service | Entretien fait | Onderhoud gedaan |
| `bikes.serviceLogged` | Service logged. Counting from zero. | Entretien noté. Le compteur repart de zéro. | Onderhoud genoteerd. De teller begint opnieuw. |
| `bikes.undo` | Undo | Annuler | Ongedaan maken |
| `bikes.retire` | Retire bike | Retirer le vélo | Fiets buiten gebruik |
| `bikes.retireTitle` | Retire {name}? | Retirer {name} ? | {name} buiten gebruik stellen? |
| `bikes.retireBody` | Its rides stay counted. New rides no longer use it as the default. | Ses sorties restent comptées. Il n'est plus le vélo par défaut. | Zijn ritten blijven geteld. Nieuwe ritten gebruiken hem niet meer als standaard. |
| `bikes.retired` | Retired | Retiré | Buiten gebruik |
| `bikes.retiredCount` | Retired bikes ({n}) | Vélos retirés ({n}) | Fietsen buiten gebruik ({n}) |
| `bikes.auto` | Default: {name} | Par défaut : {name} | Standaard: {name} |
| `bikes.none` | No bike | Aucun vélo | Geen fiets |

French strings keep the non-breaking space before `:` and `?`. All three are checked at 412 px, as Phase 9b's fr overflow fix.

## 6. Sync, AI coach, safety

- Phase 7: new collection `bikes` (`deletable: true`, not singleton) and phone feature `bikes`; a computer asks only a
  phone that names it, and sends everything again when a phone first names it, as for `shoes`. `phone-writes.js`
  checks `bikeProblem`, accepts `put` only (retire, never delete), and keeps `bikeId` on `ratings`.
  **Log service** is a `put` of the bike with a new `servicedAt`, so it needs `write:rides`, like shoes.
- daft-mcp: `bikes` next to `shoes` in the athlete read (`name, type, km, hours, rides, is_default, retired,
  service_km, since_service_km, warning`). Read only: AI apps can't add, retire or service a bike.
- `assertNoSecrets` covers the new records through the existing sync path; one test adds a bike named like an nsec and expects a refusal.

## 7. Batches

1. `bikes.js` and its tests (slots, backfill flag, hours, service), store version 10, `history.js` wiring, ride-page picker.
2. Phase 7 collection and feature, `phone-writes.js`, Android phone service, sync specs, daft-mcp read.
3. `<bikes-panel>`, Shoes tab renamed Equipment with both sections, en/fr/nl strings, 412 px screenshots in all three languages.

## 8. Decisions (DJ, 2026-12-07)

1. **Defaults:** one default for outdoor rides and one for indoor rides, with a manual bike choice on any ride (section 3).
2. **Navigation:** Shoes and Bikes share one tab, labelled **Equipment** (section 5). Not "Gear", which already means the trainer's virtual gears.

3. **Service due at ride start:** the pre-ride bike selector shows a compact, non-blocking pill (`Service due` or `Service in {d}` from 90 %) next to the chosen bike. It never blocks starting the workout.
