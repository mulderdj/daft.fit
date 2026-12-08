# Spec: encrypted backup file

Status: proposal, awaiting DJ's OK. Nothing built yet.

## Today (main 717f98a)

- Settings › Account & backup makes an `ncryptsec1…` text of the rider's nsec (NIP-49, logN 16; `src/views/account-backup.js`, `daftBackend.identity.exportBackup/importBackup`). It is copy-paste only: no file.
- Rides: one `.fit` at a time from the workout list. No "export everything".
- Everything else lives only on the device: IndexedDB `store` per rider (`src/storage/idb.js`: session, workouts, activity (.fit files), rideSummaries, plan, externalRides, hiddenRides, wellness, rideRatings, rideIntervals, ignoredExternalIds, shoes, bikes), rider-scoped localStorage (`riders.key()`), mirrored to Capacitor Preferences on Android. Connector credentials sit in the sealed vault (`src/connectors/vault.js`).
- Android manifest: `allowBackup="true"`, so Google Auto Backup may copy app data, including the sealed key record that can't be opened on another phone.

## Decisions taken (DJ, 2026-12-08)

- **B1 Contents:** data + settings + keys. That includes the nsec (as ncryptsec) and the connector sign-ins (Garmin Personal API key, intervals.icu key, map API key).
- **B2 Schedule:** manual "Back up now" plus a schedule, default weekly; keep the last 7 files.

## Design

### File name

`daft-<slug>-<pk8>-<yyyy-mm-dd-HHmmss>.daftbackup`: `<slug>` is the rider name lower-cased, reduced to `[a-z0-9-]`, at most 24 chars (`rider` if empty); `<pk8>` is the first 8 hex chars of the pubkey; the time is local. Two backups on one day or two riders with the same name never collide. A pre-restore snapshot adds `-before-restore` and does **not** count toward retention (it is never deleted automatically).

### File format

```
bytes 0..n   header: one line of UTF-8 JSON, no newline inside, ending with 0x0A
             {"daftBackup":1, "createdAt", "app": "0.1.0", "pubkey", "rider": {"name"},
              "ncryptsec": "ncryptsec1…", "cipher": "aes-256-gcm", "kdf": "hkdf-sha256",
              "compressed": "gzip" | "none", "salt": <b64>, "iv": <b64>}
rest         raw ciphertext bytes: AES-256-GCM( compress( payload ) ) via WebCrypto
             AAD = the header bytes up to and including the 0x0A
```

- A reader splits at the first 0x0A, parses the header, refuses an unknown `daftBackup` version or `cipher`, and treats any decrypt failure as "wrong passphrase or damaged file".

- **Data key** = HKDF-SHA256(nsec, salt (16 random bytes), info = "daft.fit backup v1") → AES-256-GCM key, fresh salt and 12-byte IV per file. WebCrypto (taken from PR 22) rather than XChaCha20: as safe with a per-file key, and native speed on large files.
- Restore: passphrase → ncryptsec → nsec → HKDF → payload. **One passphrase opens everything.**
- Because the data key comes from the nsec (which the app already holds in memory), **scheduled backups never ask for the passphrase**, and the passphrase is never stored. The rider sets it once ("Set backup passphrase"); the app keeps only the resulting ncryptsec (logN 16, the Android-safe cap) and reuses it in every file. Changing the passphrase makes a new ncryptsec; older files still open with the old passphrase.
- The header shows the pubkey and rider name in clear so the restore screen can say whose backup it is before asking for the passphrase. Nothing else is readable.
- Trade-off: because the ncryptsec travels in every file, file + passphrase is all a thief needs to try guessing offline. logN 16 is the mobile cap, so the passphrase field asks for at least 12 characters, shows a strength hint, and suggests a 4+ word phrase.
- The stored ncryptsec is a rider-scoped localStorage key (`daftfit:backup:ncryptsec`) and is never sent by phone/device sync: it is added to the sync exclude list, and `assertNoSecrets` (`src/daft-protocol/device-sync.ts`) is extended to refuse any `ncryptsec1` string, with a test.

### Payload

```
{ v: 1,
  idb: { <store>: [records…] },            // every store in DEFAULT_STORES
  local: { <key>: <value> },                // every rider-scoped localStorage key
  connectors: { garmin, intervals, … },     // opened from the vault, re-sealed on restore
  rider: { name, avatar },                  // the athlete's name and photo
  identity: { createdAt } }                 // the nsec itself is only in the header's ncryptsec
```

Values go through a tagged JSON codec so IndexedDB records round-trip exactly: `{"$t":"u8","b64":…}` for `Uint8Array`/`ArrayBuffer` (incl. .fit bytes), `{"$t":"blob","type":…,"b64":…}` for `Blob`, `{"$t":"date","ms":…}` for `Date`. Unknown tags fail the restore rather than load bad data.

**Left out** (device-bound, rebuilt after restore): the key-vault wrap key and sealed records, phone/computer pairings and grants (`daftfit-replica`, phone-grants), AI access grants (Electron userData), window/theme state, BLE known-device list.

### Where it's written

| Platform | Folder | How |
|---|---|---|
| Android | Picked once (Documents, SD card, a Syncthing/Drive folder) | New native `BackupFolderPlugin` (like `KeyVaultPlugin.java`): `ACTION_OPEN_DOCUMENT_TREE` + persistable URI permission; chunked writes `open(name) → writeChunk(id, b64) × n → close(id)` with 512 KiB chunks into `<name>.part`, renamed on close, so a 100 MB backup never crosses the bridge as one string; `list`, `remove`, and `readChunk` for restore |
| Desktop app | Default `Documents/DAFT.fit Backups`, changeable | Main process writes via IPC (`backup:open/write-chunk/close/list/remove/pick-folder`, same chunking, `.part` then rename), files 0600 |
| Web (Chrome/Edge) | Picked once with `showDirectoryPicker` | Handle kept in IndexedDB; writes through `createWritable()` chunk by chunk; the browser asks for permission again on the first backup of a session |
| Web (others) | Downloads | Manual only; the schedule turns into a "Backup due" reminder |

### Schedule

- Off / daily / weekly (default weekly). Retention: keep the newest 7 files per rider in the folder; only files matching our name pattern are ever deleted.
- "Scheduled" means **run when due**: on app start and after a ride is saved, if the last successful backup is older than the period. No true background job (it would need native code reading the WebView's IndexedDB).
- Multiple riders: one file per rider, each sealed with that rider's own key. Scheduled runs back up the rider who is active (each rider's own schedule and last-backup time); a rider without a backup passphrase is skipped.
- Triggers: one minute after the rider's database opens, and after each saved ride (`activity:save:success`). A failed run (e.g. a connector sign-in not yet unlocked) is recorded and retried on the next trigger; it never writes a backup without the sign-ins.
- Settings shows the last backup time and size, the folder, and "Back up now".

### Restore

- From Settings › Account & backup and from the welcome screen: pick a `.daftbackup` file → shows rider name + pubkey → passphrase → restore.
- Replaces that rider's data. When that rider already has data and a backup folder is set, what was there is first saved as `…-before-restore.daftbackup`, so the restore can be undone. On a fresh install (welcome screen) or with no folder set, the snapshot is skipped and the restore goes ahead; it never blocks the restore.
- The nsec goes through the existing `importBackup` path (key-vault keeps any other key aside). Connector keys are re-sealed with this device's sealer. Devices must be paired again.

### Android Auto Backup

Set `allowBackup="false"`, `fullBackupContent="false"` and `dataExtractionRules` excluding everything (Android 12+ device transfer), so the `.daftbackup` file is the only backup to think about, and a restored phone never gets a sealed key it can't open.

## Safety

- The nsec only ever leaves memory as ncryptsec; HKDF output and payload never touch logs (see android-logging fix: plugin calls carry only ciphertext).
- `test/daft-phone-host.spec.mjs` audit: pairing/sync modules must still not reach the secret APIs; the backup module is the only new reader.
- Tests: round trip (export → import) in jsdom for format, codec (Uint8Array, Blob, Date), wrong passphrase, tampered header/body (AAD), file names, retention (snapshots kept), skip rules, `assertNoSecrets` refusing an ncryptsec; Electron IPC test; Android check of folder picking and Keystore re-seal on DJ's phone before merge.

## Batches

1. Format + crypto module (`src/backup/`), payload collect/apply, tests.
2. Settings UI: passphrase, Back up now, restore (file download/upload everywhere first).
3. Folders + schedule + retention: Electron IPC, web directory picker, Android `BackupFolderPlugin` with chunked writes (check a 100 MB file on DJ's phone); `allowBackup="false"`.
4. Welcome-screen restore, en/fr/nl strings, user guide, one visual sweep.
