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

### File format: `daft-<rider>-<yyyy-mm-dd>.daftbackup`

```
line 1   JSON header  {"daftBackup":1, "createdAt", "app": "0.1.0", "pubkey", "rider": {"name"},
                       "ncryptsec": "ncryptsec1…", "cipher": "xchacha20poly1305", "nonce": <b64>}
rest     ciphertext   XChaCha20-Poly1305( gzip( payload JSON ) ), AAD = header bytes
```

- **Data key** = HKDF-SHA256(nsec, salt = nonce, info = "daft.fit backup v1"), 32 bytes. `@noble/ciphers` and `@noble/hashes` are already dependencies.
- Restore: passphrase → ncryptsec → nsec → HKDF → payload. **One passphrase opens everything.**
- Because the data key comes from the nsec (which the app already holds in memory), **scheduled backups never ask for the passphrase**, and the passphrase is never stored. The rider sets it once ("Set backup passphrase"); the app keeps only the resulting ncryptsec (logN 16, the Android-safe cap) and reuses it in every file. Changing the passphrase makes a new ncryptsec; older files still open with the old passphrase.
- The header shows the pubkey and rider name in clear so the restore screen can say whose backup it is before asking for the passphrase. Nothing else is readable.

### Payload

```
{ v: 1,
  idb: { <store>: [records…] },            // every store in DEFAULT_STORES, .fit bytes as base64
  local: { <key>: <value> },                // every rider-scoped localStorage key
  connectors: { garmin, intervals, … },     // opened from the vault, re-sealed on restore
  identity: { createdAt } }                 // the nsec itself is only in the header's ncryptsec
```

**Left out** (device-bound, rebuilt after restore): the key-vault wrap key and sealed records, phone/computer pairings and grants (`daftfit-replica`, phone-grants), AI access grants (Electron userData), window/theme state, BLE known-device list.

### Where it's written

| Platform | Folder | How |
|---|---|---|
| Android | Picked once (Documents, SD card, a Syncthing/Drive folder) | New native `BackupFolderPlugin` (like `KeyVaultPlugin.java`): `ACTION_OPEN_DOCUMENT_TREE` + persistable URI permission; JS passes bytes, Java writes/lists/deletes files in that tree |
| Desktop app | Default `Documents/DAFT.fit Backups`, changeable | Main process writes via IPC (`backup:write/list/remove/pick-folder`), files 0600 |
| Web (Chrome/Edge) | Picked once with `showDirectoryPicker` | Handle kept in IndexedDB; the browser asks for permission again on the first backup of a session |
| Web (others) | Downloads | Manual only; the schedule turns into a "Backup due" reminder |

### Schedule

- Off / daily / weekly (default weekly). Retention: keep the newest 7 files per rider in the folder; only files matching our name pattern are ever deleted.
- "Scheduled" means **run when due**: on app start and after a ride is saved, if the last successful backup is older than the period. No true background job (it would need native code reading the WebView's IndexedDB).
- Multiple riders: one file per rider, each sealed with that rider's own key. A rider without a backup passphrase is skipped and gets a reminder.
- Settings shows the last backup time and size, the folder, and "Back up now".

### Restore

- From Settings › Account & backup and from the welcome screen: pick a `.daftbackup` file → shows rider name + pubkey → passphrase → restore.
- Replaces that rider's data; what was there first is saved as a backup file in the same folder (`…-before-restore.daftbackup`), so a restore can be undone.
- The nsec goes through the existing `importBackup` path (key-vault keeps any other key aside). Connector keys are re-sealed with this device's sealer. Devices must be paired again.

### Android Auto Backup

Set `allowBackup="false"` so the `.daftbackup` file is the only backup to think about, and a restored phone never gets a sealed key it can't open.

## Safety

- The nsec only ever leaves memory as ncryptsec; HKDF output and payload never touch logs (see android-logging fix: plugin calls carry only ciphertext).
- `test/daft-phone-host.spec.mjs` audit: pairing/sync modules must still not reach the secret APIs; the backup module is the only new reader.
- Tests: round trip (export → import) in jsdom for format, wrong passphrase, tampered header/body (AAD), retention, skip rules; Electron IPC test; Android check of folder picking and Keystore re-seal on DJ's phone before merge.

## Batches

1. Format + crypto module (`src/backup/`), payload collect/apply, tests.
2. Settings UI: passphrase, Back up now, restore (file download/upload everywhere first).
3. Folders + schedule + retention: Electron IPC, web directory picker, Android `BackupFolderPlugin`; `allowBackup="false"`.
4. Welcome-screen restore, en/fr/nl strings, user guide, one visual sweep.
