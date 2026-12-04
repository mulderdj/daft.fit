# Pilot Deployment Guide (10–30 Riders)

This stack runs the static PWA frontend, an allowlisted `nostr-rs-relay`, and an allowlisted `blossom-server` behind Caddy with automatic Let's Encrypt HTTPS/WSS on a single small VPS (1–2 vCPU, 1–2 GB RAM).

## 1. Prerequisites
1. Point three DNS records (`A` / `AAAA`) to your VPS:
   - `rides.example.org` (static PWA)
   - `relay.rides.example.org` (Nostr WebSocket relay)
   - `blossom.rides.example.org` (Blossom telemetry blob store)
2. Build the frontend bundle from the repository root:
   ```bash
   npm ci && npm run build
   ```

## 2. Configure Allowlists & Environment
1. Copy `.env.example` to `.env` and set `PILOT_DOMAIN` and `CADDY_EMAIL`.
2. Update `relay_url` and `pubkey_whitelist` in `nostr-relay.toml`.
3. Update `publicDomain` and `storage.rules[*].pubkeys` in `blossom.pilot.config.yml`.

## 3. Start the Stack
```bash
cd deploy/pilot
docker compose -f docker-compose.pilot.yml up -d
docker compose -f docker-compose.pilot.yml logs -f
```

Confirm Blossom starts cleanly with your config schema and pin the exact container image digest once verified.

## 4. Onboard Riders With One Tap (`#invite=`)
1. Open `https://rides.example.org` on your own phone/browser.
2. Go to **Settings -> Key Backup & Recovery (NIP-49)** and save your own encrypted `ncryptsec` backup first.
3. Point **Settings -> Relays & Blossom Endpoint** to `wss://relay.rides.example.org` and `https://blossom.rides.example.org`.
4. Under **Settings -> Pilot Onboarding Link**, enter your club name and tap **Create Invite Link**.
5. Share that `#invite=...` URL with your riding friends. When each rider opens it, they confirm endpoints in one tap, copy their hex pubkey from Settings, and send it to you to add to `nostr-relay.toml` and `blossom.pilot.config.yml` (then restart `nostr-relay` and `blossom`).

## 5. Backups & Erasure (GDPR Pilot Operator Checklist)
- Back up the Docker volumes `pilot_relay_data` (SQLite DB) and `pilot_blossom_data` (`/app/data/sqlite.db` + `/app/data/blobs`) daily (e.g., via `restic` or `borg` to encrypted object storage).
- Because you operate this pilot server, you can honor full deletion requests directly by removing the rider's events from the relay DB and deleting their blobs from `/app/data/blobs` + the Blossom SQLite index.
