# Phase 7: two-way sync with the phone

Status (2026-12-07): the proposals in section 8 are approved. All three batches are built. Not done: the live checks in section 7. [Roadmap](roadmap-2026-11.md).

**Goal:** a paired computer can send rides, plan changes and health data to the rider's phone, as far as the rider allows it, and loses that the moment the rider revokes it. The phone's rides show up in the computer's own screens and in `daft-mcp`. The account key (`nsec`) and the Garmin and intervals.icu keys stay where they are.

## 1. Audit

### What there is

| Part | Where | Does today |
| --- | --- | --- |
| Pairing v2 | `src/daft-protocol/pairing-v2.ts` | QR or link, 6-digit code, Allow on the phone, X25519 + AES-256-GCM channel. The grant is always `scope: "read"` |
| Phone server | `PhoneLinkServer.java`, `PhoneLinkPlugin.java`, `KeystoreIdentity.java` | WSS on the Wi-Fi or hotspot address, one computer at a time, certificate key in the Android Keystore. Passes sealed text on and never reads it |
| Phone side | `phone-host.js`, `phone-data.js` in `src/daft-backend/` | Answers read requests; stamps every record with a time, notices deletions |
| Computer side | `device-sync.js`, `phone-link.js`, `electron/pairing-transport.cjs` | Own device key, pinned connection, read-only copy (`daftfit-replica`) |
| Ride files | `src/daft-protocol/blob-sync.ts` | `.fit` from phone to computer, in 512 KiB parts, checked by SHA-256, at most 16 MiB |
| Permission check | `authorizeDevice()` in `pairing-v2.ts` | Knows `EVENT` and `BLOB_PUT`, and refuses them. **Only tests call it** |

**What syncs, and how it is addressed.** One way, phone to computer:

| Data | Synced | Addressed by |
| --- | --- | --- |
| Rides recorded on or imported into the phone | Summary and `.fit` | Ride id; file by SHA-256 |
| Workouts, plan, ratings | Yes; notes on rides are left out | Record id |
| Profile | FTP, weight, threshold heart rate | `self` |
| Health data | **No** | |
| Garmin and intervals.icu rides | No, on purpose since Phase 5 | |

**Where the keys are:**

| Key | Sealed by | Reaches the other device |
| --- | --- | --- |
| `nsec` on the phone | Android Keystore (`KeyVaultPlugin.java`). Sealed at rest; open in the app's memory while it runs | Never. Pairing uses only the public key |
| Computer's device key | Electron `safeStorage` | Only its public half |
| Phone's certificate key | Made in the Keystore, can't be exported | Only its fingerprint |
| Session keys | Not stored; new for each connection | Not applicable |
| Garmin and intervals.icu keys | The connector vault on the device where they were typed | Never |

### What the brief assumes, and what is there

| Brief | Today |
| --- | --- |
| There is a local Nostr relay to extend | There is none. Nothing speaks NIP-01 or NIP-42 between the devices. The only relay code is for public sharing |
| There is a device registry | Only on the computer (its phones). **The phone forgets the computer when the copy is done**, so there is nothing to revoke |
| Rides recorded on the phone can't reach the computer | They can, with their files, under `read`. What is missing is the way back, and showing them |
| Devices reconnect | They don't. Every copy needs a new code and a new Allow, on a new port |
| A revoked phone loses its access | The phone holds the data and the account key; it gives access, it doesn't get it. See section 5 |

### Gaps

1. **No grants on the phone**, so no permissions to check and nothing to revoke.
2. **No reconnect.** A queue that empties by itself needs one.
3. **No way to write.** `computerRequest` allows only `req` and `close`.
4. **Phone rides are an island on the computer.** Only `#ride=<id>` links read the copy. The Training screen, form, progress and `daft-mcp` use `history`, which doesn't know it. The computer's rider and the phone's rider are also two different profiles, with nothing linking them.
5. **One failed read deletes everything (a bug in today's sync).** When a store on the phone can't be read, `idb.getAll` answers `[]`. `phone-data.js` takes that for "all deleted" and sends final deletions. Reproduced: after the next good read the computer still has 0 rides, and only pairing again helps. Fixed in batch 1.
6. **Tailscale doesn't work.** Its addresses (`100.64.0.0/10`) are refused in `pairing-v2.ts`, `pairing-transport.cjs` and `PrivateNetwork.java`, and the phone skips VPN interfaces.
7. **The phone serves only while the app is open and the screen is on.** Once it dozes, Android cuts the network.

### `daft-mcp`

Its tools read through `history` (`src/coach/wiring.js`). When `history` includes the phone's copy (section 4), the tools see phone rides, their files and the phone's plan without a change to the tools. Health data still needs the key's own `health` option.

## 2. Permissions

The phone decides; the computer is told. A grant says what **the computer** may do:

| Scope | The computer may | It may not |
| --- | --- | --- |
| `read` (always) | Read rides and files, workouts, plan, ratings, profile | Read health data |
| `write:rides` | Add a ride with its `.fit`; set a ride's rating and notes | Replace or delete a ride |
| `write:plan` | Add, change and remove planned workouts, goal events and its own library workouts | Change a ridden entry, or one from intervals.icu |
| `write:wellness` | Read health data and add to it | Overwrite a better source (section 4) |

- New and existing pairings have `read` only. The rider turns on the others on the phone, in **Connected computers**.
- Health data is left out of `read`, as with `daft-mcp`: it needs its own yes.
- No scope covers the profile (FTP, weight), settings, connections, other grants, keys, or deleting rides. There is no message for those.
- **Grant**, on the phone, per rider: `{id, device, name, scopes, rider, issuedAt, lastSeenAt, revokedAt}`. `id` is 16 random bytes, new at each pairing. No secrets: `assertNoSecrets` at every save.
- Older computers check `scope === "read"`, so that field stays and `scopes` is added next to it.

## 3. Protocol

### Nostr for identity and writes, today's messages for reading

| | Full relay | **Chosen** |
| --- | --- | --- |
| Reading | Every record a signed event, in a second store on the phone | Today's `req` and `snapshot` / `changes`, unchanged |
| Writing | Signed `EVENT`, answered with `OK` | The same |
| Signing in | NIP-42 | The same |
| Files | Blossom over HTTP | Same addressing (SHA-256) and the same signed upload authorization, sent over the one open connection |

A full relay would keep the rider's data twice on the phone, with two versions of the truth, and sign thousands of records. No other Nostr app could use it anyway, because the connection is pinned to our own certificate. So NStore and NCache are not needed either. What Nostr adds here is who wrote something, and that is what the writes use.

Everything goes over the pinned WSS. After sign-in it is sealed by the pairing v2 channel, so neither Electron's main process nor the Java server sees data.

### Signing in again, without a code

```
computer -> ["AUTH"]
phone    -> ["AUTH", <32 random bytes>, <phone's one-time X25519 key>]
computer -> ["AUTH", <kind 22242, signed by the device key:
                      challenge, relay = daftfit:<certificate fingerprint>,
                      grant id, computer's one-time X25519 key>]
phone    -> sealed {type: "welcome", grant}      or ["CLOSED", "restricted: ..."]
```

- The computer speaks first: one from before Phase 7 starts with its pairing hello and would trip over a challenge it didn't ask for.
- The certificate pin proves the phone; the signature proves the computer. Both one-time keys, the challenge, the fingerprint and the grant id go into the key derivation (HKDF-SHA256).
- The challenge works once. The event's time is not used, so wrong clocks don't matter.
- An unknown grant id, or another computer's, gets `restricted`. Only a computer that proved the grant is its own hears `revoked`, or `other-rider` when the phone is on another rider's profile. Only `revoked` makes it remove its copy.
- The phone keeps one port, chosen at the first pairing, and serves while the app is open. During a connection it tells the computer its current addresses. If the address changed in between, scanning a new code finds the phone again.

### Writing

An event of kind `30078` (app data), signed by the device key, inside the channel:

```
["d", "daftfit:<plan | workouts | rides | ratings | wellness>:<id>"]
["grant", <grant id>]   ["op", "put" | "delete"]   ["base", <hash of the version it changes, or "none">]
["x", <SHA-256 of the .fit>]     rides only
["-"]                            never for a public relay (NIP-70)
```

The answer is `["OK", <event id>, true | false, "<code>: <reason>"]`.

The phone checks in this order and stops at the first no:

1. Size, shape and signature; the author is the device signed in on this connection.
2. The grant, **read again from storage for every message**: it exists, is not revoked and has the same id as the event's.
3. The scope that the **collection** needs. The computer doesn't get to name a scope.
4. `assertNoSecrets`, then a fixed list of fields per collection.
5. Seen before: the same answer again, and nothing else happens.
6. The rules in section 4.

| Code | Meaning | The computer |
| --- | --- | --- |
| `restricted` | No such scope | Keeps it queued and shows it |
| `conflict` | The phone's version is not the `base` | Drops its change, shows the phone's version and says so |
| `deleted` | Deleted on the phone | Drops it |
| `invalid` | Bad data | Drops it, shows it |
| `revoked` | The grant is gone | Stops (section 5) |
| `error` | The phone couldn't store it | Tries again |

**Files:** the computer sends `{type: "blob-put", ride, sha256, size}` with a kind `24242` authorization (`t` = `upload`, `x` = the hash). Then come the same parts as today, the other way. At most 16 MiB a file, one at a time, and 200 files a day per computer. A file without an accepted ride is thrown away after an hour.

**Log:** the phone keeps the last 200 decisions: time, computer, collection, what was asked, and the code. No contents, ids or keys.

## 4. Data rules

The phone's version is the version. A computer asks for a change; the phone checks it, stores it in its own stores, and it comes back with the next `changes`.

**On the computer, `history` reads three layers:** its own stores, the phone's copy, and changes not confirmed yet. The rider chooses once which profile on the computer a phone belongs to. Nothing from the copy is written into the computer's own stores, so forgetting a phone removes exactly its data.

New plan entries made on a paired computer belong to the phone. What the computer had planned before stays its own and isn't sent, and neither are rides from before the pairing.

**No loops:** only what the rider does on the computer goes into the queue, and health data this computer has and the phone doesn't, or from a lesser source. What came from the phone never does. The times and sync notes on a record are left out of its hash, so a sync alone changes nothing.

| Data | Rule |
| --- | --- |
| Rides | The same ride: same id or same file hash, else the 80 % overlap rule in `merge.js`. Best source: trainer `.fit`, then Garmin, then an imported `.fit`, then intervals.icu. The phone works out the summary from the `.fit` itself and takes only name, workout, FTP and weight from the computer |
| Plan | `base` decides, not the clock. A ridden entry wins from any edit. One intervals.icu event is one entry, whichever device fetched it. **Only the phone sends phone entries to intervals.icu**, or the event would be made twice |
| Ratings and notes | `base` decides |
| Health | Per value: manual, then Garmin, then intervals.icu (`mergeWellnessRecord`). For two values from the same source, `base` decides |

**Deleting:**

| What | Happens |
| --- | --- |
| Ride deleted on the phone | Gone from the copy with its file, for good. If it was recorded on the computer, the computer's own file is hidden, not deleted, and is not sent again |
| Phone ride deleted on the computer | Hidden on the computer only. The phone keeps it |
| Garmin or intervals.icu ride deleted | Stays in `ignoredExternalIds` on that device. Never becomes a deletion for the other one |
| Ride deleted on the phone, and the computer has its own Garmin connection | Garmin's copy can show on the computer. The two kinds of deletion stay apart |
| A store on the phone reads as empty or fails | No deletions are sent. A real "delete all" goes through once the phone has seen it empty twice, in two starts of the app |

**The queue** is kept on the computer per phone, signed once, so a retry has the same event id and file hash. Order: plan and ratings first, then rides, oldest first, each with its file before its event. It is sent when the computer connects: at start, on a change, and every 5 minutes while something waits. A newer change to the same record replaces one that was never sent. Phone to computer needs no queue: the computer asks for everything since its last position.

## 5. Revoking

**On the phone, revoke a computer.** In this order: store `revokedAt`, close its connection, drop unfinished files. The next message is refused, also one already on its way, because the grant is read for every message.

**Signed times are not trusted.** A stolen computer can put any time on an event, so "signed after revocation" can't be the test. Instead:

- After revoking, nothing from that grant is accepted, whenever it was signed.
- Pairing again makes a new grant id. Events with the old id stay refused.
- Revoked grants are kept as a record and can't be turned on again.

**No shared keys to change.** Every connection has its own keys and they are never stored, so a revoked computer holds nothing that opens later traffic.

**What it can't do:** take back what was copied. The app on the computer removes its copy and its queue when it hears it was revoked (the phone keeps answering for that, up to 30 days); a stolen computer that never connects keeps them. The screen says so.

**A lost phone** is the other way around. On the computer, **Forget phone** drops the pin, the queue and the copy, and ignores the phone from then on. The account key was on the phone and can't be revoked by a computer; Android's own lock and remote erase protect it.

## 6. Batches

Each ends with its tests, `npm run typecheck`, a summary and a commit.

### Batch 1: grants, signing in, the gate, revoking

- Grant store and log on the phone; `authorizeDevice` with scopes, used for every message.
- Signing in again; a fixed port; the server stays up while the app is open (with `PhoneLinkPlugin.java`).
- The checks for `EVENT` and `blob-put`. Nothing is stored yet: an allowed write gets `error`.
- Revoking. The fix for gap 5.

**Done when:** a paired computer connects again without a code; every scope lets through its own collections and nothing else; a revoked computer is cut off in the middle of a connection, and stays out with old, new and backdated events; a failed read on the phone sends no deletions.

### Batch 2: two-way data and the queue

The largest one. If it runs over, health data moves to its own commit.

- Linking a phone to a profile; `history` with the phone's copy.
- The queue; storing rides, plan, ratings and health on the phone.
- Health data in the sync, only with its scope.

**Done when:** a ride from the phone is in the computer's Training screen and in `list_rides` and `get_ride_analysis` of `daft-mcp`; a ride recorded on the computer while offline arrives once, with its file; the same sync twice changes nothing on either side; every row of section 4 has a test.

### Batch 3: screens, Tailscale, the whole chain

- Phone, **Connected computers**: name, connected or last seen, last sync, switches (Read is fixed on; Sync rides, Edit plan, Sync health data), **Revoke** with a question first, and the log.
- Computer, **Your phone**: connected, offline with the number waiting, or up to date; last sync; what the phone allows (shown, not changed here); **Sync now**; **Forget phone**.
- Tailscale: `100.64.0.0/10` in the three address checks. On the phone only for an interface Android reports as a VPN, because mobile networks use the same range. The computer remembers one address of each kind.
- Texts in en, fr and nl. User guide and roadmap.
- A test with both sides, end to end.

**Done when:** the full suite passes (`typecheck`, `build`, Jest, `test:daft`, `test:electron`, and the Android unit tests), and the live check below has been done or is reported as not done.

## 7. Tests

| | Batch | Cases |
| --- | --- | --- |
| Scopes | 1 | Each of the 4 against each collection, `put` and `delete`, and files |
| Signing in | 1 | Wrong key, challenge, fingerprint or grant; a challenge used twice; a tampered frame |
| Revoking | 1 | Idle, mid-sync and mid-file; a write already on its way; backdated; paired again with the old queue |
| Secrets | 1, 2 | `nsec`, `apiKey`, `token`, `bearer` and `dft_` keys in every kind of message, both ways |
| Deletion guard | 1 | Read fails, reads empty, one record gone, all really deleted |
| Rides | 2 | New, same again, same ride from Garmin, deleted on the phone, damaged file, wrong hash, too large |
| Plan | 2 | Add, move, remove; changed on both sides; ridden meanwhile; from intervals.icu on both devices |
| Health | 2 | Each pair of sources; two manual values; without the scope nothing is sent |
| Queue | 2 | Offline, restart, connection lost after the write but before the `OK`, lost mid-file |
| Screens | 3 | Every state, the switches, the questions, 3 languages |
| End to end | 3 | Two peers: rides and files, scopes, offline queue, revoke mid-session, forget phone |
| Live, by the rider | 3 | Android phone and Linux desktop: Wi-Fi, hotspot, Tailscale; screen off during a sync; Windows |

## 8. Decided (2026-12-07, all as proposed)

| | Proposed | Instead |
| --- | --- | --- |
| 1. Relay | Nostr sign-in and signed writes; reading stays as it is | A full NIP-01 relay with every record as an event: at least one more batch, and the data is on the phone twice |
| 2. Health data | Not in `read`; **Sync health data** covers reading and writing | Reading it in `read`, as the list of scopes in the brief could also mean |
| 3. Who changes permissions | Only the phone | Also the computer: a stolen one could then allow itself everything |
| 4. Plan changed on both sides | The phone's version wins, and the computer says so | The last change wins: depends on both clocks |
| 5. Phone asleep | Syncs while DAFT.fit is open on the phone | An Android background service with a permanent notification, as a later phase |
