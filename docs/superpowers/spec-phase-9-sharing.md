# Phase 9: decentralized sharing

Status: approved 2026-12-07 with all seven proposals in section 6. Batches 1 to 4 built (section 7).
Roadmap: Phase 9 in `roadmap-2026-11.md`. Builds on the sealed identity (Phase 1), pairing v2 (Phase 3) and
scoped two-way sync (Phase 7).

Phase 9 is large, so this spec splits it. **9a** is sharing itself: the rider's own relays and Blossom server, a
public feed, encrypted circles, and the privacy controls in front of both. **9b** is challenges, quests and
leaderboards, which only make sense once 9a works; section 5 outlines it and it gets its own spec after 9a.

## 1. Audit

A server-era sharing layer is still in the tree. Most of its protocol code is good and tested; the controller
around it is dormant and half-finished.

| Part | There now | Missing or wrong |
|---|---|---|
| Identity (`storage/key-vault.js`, `daft-backend/index.js`) | One Nostr key per rider (`daftfit:nostr:identity.v1`), sealed at rest by Android Keystore, Electron safeStorage or WebCrypto; opened into memory at start. Capacitor plugin logging is off (`capacitor.config.json`), so seal/open no longer reach logcat | Nothing for 9a. Signing stays in JS memory; the key never goes into an event, a log, a sync record or an AI tool |
| Pairing and scopes (`pairing-v2.ts`, `phone-grants.js`, `device-relay.ts`) | Grants with `read`, `write:rides`, `write:plan`, `write:wellness`; revoked grants stay revoked; NIP-42 sign-in (22242), NIP-78 writes (30078), Blossom auth (24242) over the pinned channel; `assertNoSecrets` on every record | No scope for sharing. A paired computer has no rider key, so it can't sign a post |
| Encryption (`daft-protocol/crypto.ts`, `epochs.ts`) | AES-256-GCM blobs, per-ride DEK wrapped by an epoch key or directly by NIP-44 v2; epoch keys and DEKs sent as NIP-44 grants (kind 1303) or NIP-59 gift wraps (1059) | Only used by `backend.js`. No membership list, no handshake, no rotation on removal |
| Controller (`daft-backend/backend.js`) | Builds kind 1301 manifests (public or followers), uploads to Blossom, epochs, follows, kind 5 tombstones, NIP-49 backup | **Never sends anything to a relay**: there is no relay client in `src/`. Nothing dispatches `daft:publish-ride`. Defaults are placeholder hosts (`relay.rides.example.org`). `removeFollow` doesn't rotate the epoch |
| Settings UI (`views/daft-panel.js`) | Relay list, Blossom URL, gift-wrap toggle, NIP-49 backup, "Pilot Onboarding Invite" (English only) | Visibility, categories, circles, approval gate, feed |
| Privacy (`daft-fit/redactActivity.ts`, `preview.ts`) | Privacy zones (circles around a point), sanitized track and preview | Not wired to anything. No start/finish trim, no per-category stripping |
| Dead code | `daft-adapters/` imports `../protocol/types`, which doesn't exist; `daft-fit/parseFit.ts` and `telemetry.ts` have no importers | Remove or fold in during Batch 1 |
| Standards drift | Activity manifests use kind 1301 | NIP-101e (Runstr and others, nips PR #1816) uses kind 1301 for public workout records with a different shape. NIP-EE (MLS) is superseded by the Marmot protocol |

## 2. Sharing model

**Audiences.** Private (the default; nothing leaves the device), a Circle (named group, encrypted), or Public.

**What leaves the device** is decided by category switches per audience: summary (always, for a shared ride),
power and heart rate, GPS route, wellness/HRV, plan. Defaults: circles get summary, power and heart rate; public
gets summary only. GPS route is off everywhere until the rider turns it on, and when on, privacy zones and a
start/finish trim (default 300 m) are applied first. The same `redact` step runs for every audience, before
encryption or upload, and is the only path out.

**Public posts** follow NIP-101e kind 1301 so other Nostr fitness apps can show them. A public `.fit` (optional)
goes to Blossom unencrypted, after redaction, re-encoded by our own FIT codec.

**Circle posts** move off 1301 to our own encrypted kind (number fixed in Batch 1, NIP-78 style), so NIP-101e
clients never see ciphertext. Each post has a DEK; the `.fit` is encrypted once and stored on Blossom; the DEK is
wrapped by the circle's current epoch key. Epoch keys reach members as NIP-59 gift wraps (existing `epochs.ts`).

**Joining a circle** with "Require mutual approval" (on by default): owner sends an invite (gift wrap), the
invitee accepts (gift wrap back), the owner confirms; only then is the invitee added to the wrap list. Off, an
invite link alone is enough.

**Leaving or removal** rotates the epoch at once; new posts use the new key. Old posts stay readable to the
removed member (they had the key); the screen says so.

**Deleting** sends a NIP-09 deletion and a Blossom DELETE. The screen says relays may keep copies.

**Relays and Blossom** are the rider's own: no defaults shipped. Each endpoint can need NIP-42 sign-in (relays)
or kind 24242 auth (Blossom); an optional allowlist limits which hosts the app ever contacts. Unsent posts wait
in an outbox and go when an endpoint answers.

**Which device signs.** Only a device that holds the rider key: the phone, or a desktop with its own rider. A
paired computer gets a new scope, `share`, and sends a share request over the Phase 7 channel; the phone shows it,
redacts, signs and publishes. Circles, settings and the outbox sync to paired computers as records without keys
(epoch keys stay on the signing device).

**AI coach.** daft-mcp gets no sharing tools in Phase 9: it can't publish, invite or read circle posts.

## 3. Batches (9a)

1. **Relays, Blossom, outbox.** A relay client (nostr-tools pool) with NIP-42, Blossom upload/get/delete with
   24242 auth, endpoint settings with allowlist, the outbox, removal of placeholder hosts and dead code, the new
   circle kind. Tests against an in-process relay and Blossom stub: auth, offline then online, refused hosts,
   no key or token in any log line or stored record.
2. **Privacy and public feed.** Share settings (default audience, category switches, zones, trim), the single
   redact step, NIP-101e public posts with optional `.fit`, a feed of people the rider follows, delete. Tests:
   every category off leaves nothing, zones and trim on real tracks, round trip through another NIP-101e parser.
3. **Circles.** Create, invite, mutual approval handshake, epoch keys by gift wrap, encrypted posts and `.fit`,
   rotation on removal and leave, per-circle categories, circle feed. Tests: removed member can't read new posts,
   handshake refused without approval, two members on one relay.
4. **Phone and computer, screens.** The `share` scope and share requests, circle and settings records synced
   without keys, Share button on a ride, Sharing panel replacing `daft-panel` (en, fr, nl). Then the full suite
   and a live check against one real relay and Blossom server DJ runs.

## 4. Tests that hold for every batch

`assertNoSecrets` on every new stored or synced record; a test that greps captured logs for the rider's nsec, hex
key, API keys and tokens and fails on any hit; nothing leaves the device while the audience is Private.

## 5. 9b outline: challenges, quests, leaderboards

Challenges and adaptive workout quests as NIP-58 badges (definition 30009, award 8, Trophy Case 10008), where
execution quality (the existing workout compliance numbers) unlocks the next stage. No platform catalogue or
curator: clubs, organizers, coaches and circles are the authorities, and each device sorts awards into
`curated`, `peer_witnessed` or `personal` (DJ's design, 2026-12-07: `spec-phase-9-challenges-quests.md`, with
open points). Leaderboards are double opt-in, per circle first, public later, computed on each device from
signed results; withdrawal by NIP-09. Its own spec after 9a ships.

What 9a keeps ready for it: proofs and awards go through the same redact step and `assertNoSecrets`; circles
(Batch 3) are the witness pool; the endpoint rules decide which relays a club's events are read from.

## 6. Decisions for DJ

1. **Split Phase 9** into 9a (sharing, this spec) and 9b (challenges and leaderboards, spec later)? Proposal: yes.
2. **Group encryption:** epoch keys sent by gift wrap and rotated on removal (code exists), not MLS/Marmot.
   Proposal: epoch keys now; revisit Marmot if circles grow past about 50 people.
3. **Public format:** NIP-101e kind 1301 for public posts, circle posts on our own encrypted kind. Proposal: yes.
4. **Who signs:** only the phone (or a desktop with its own rider); paired computers ask through a new `share`
   scope. Proposal: yes.
5. **Defaults:** Private; mutual approval on; GPS off for every audience, with zones and a 300 m trim when on;
   no relays or Blossom shipped. Proposal: yes.
6. **Old code:** keep `crypto.ts` and `epochs.ts`, replace the `backend.js` controller and `daft-panel`, delete
   `daft-adapters/`, `parseFit.ts`, `telemetry.ts` and the pilot invite. Proposal: yes.
7. **Own relay:** connect to relays and Blossom servers the rider runs (home server or Tailscale), not a relay
   inside the app. Proposal: yes.

## 7. Built

**Batch 1 (2026-12-07).** `daft-protocol/share-endpoints.ts` (endpoint rules, `canContact`, kinds),
`daft-backend/relay-client.js` (nostr-tools `AbstractRelay`, NIP-42 sign-in, retry once on auth-required),
`blossom-client.js` (BUD-01/02, 24242 auth, SHA-256 checked both ways, no redirects), `share-outbox.js`,
`sharing.js` (controller; reads the key only to sign). The settings panel takes relays, Blossom servers and
"only these servers"; the gift-wrap toggle, epoch button and pilot invite are gone. Deleted `daft-adapters/`,
`parseFit.ts` (and with it `@garmin/fitsdk`), `telemetry.ts`, `invite.ts`. Circle posts use kind 30078 with
`d = daft.fit:circle:<circle>:<ride>`. Tests: `test/daft-sharing.spec.mjs` with an in-process relay and Blossom
server (`test/share-fakes.mjs`).

**Batch 2 (2026-12-07).** `daft-protocol/share-privacy.ts` (settings with the section 2 defaults, `redactForShare`:
the one way out; GPS trim along the route and privacy zones; altitude goes with position; extra channels such as
SmO2 and temperature never leave), `workout-record.ts` (NIP-101e kind 1301 build and parse; reads RUNSTR-style
posts too; a `.fit` is an `imeta` tag), `daft-backend/share-posts.js` (settings, preview, share publicly with a
fresh `.fit` from our codec, share again replaces, unshare by NIP-09 plus Blossom delete, feed of followed riders
without deleted posts). The posted `d` tag is random, never the app's ride id. `decodeActivityEvent` no longer
fetches from a host named in the event. `daft-fit/` (broken imports, replaced by `share-privacy.ts`) is deleted.
Tests: `test/daft-share-posts.spec.mjs`. The settings screen and Share button are Batch 4.

**Batch 3 (2026-12-07).** `daft-protocol/circles.ts` (control messages invite, accept, key, leave, removed, only
inside NIP-59 gift wraps with an inner kind 1304; encrypted circle posts on kind 30078 bound to their `d` tag; a
`.fit` encrypted once with its own key, carried inside the post; keys kept encrypted to the rider themselves with
NIP-44), `daft-backend/share-circles.js` (create, invite by key or link code, accept, approve, remove, leave,
per-circle categories, inbox sync, share, unshare, feed, fetch a file). The owner makes a new epoch key on every
change of members, joins included, so a new member can't read older posts. Members are capped at 50. The old
follower epochs, grants and publishing code in `backend.js` are removed, and their unsealed keys are deleted
from storage on start. `epochs.ts` is no longer used (kept per decision 6). Tests: `test/daft-share-circles.spec.mjs`.

Found while building, for later batches:
- Batch 4: a `.fit` upload needs the Blossom server online at share time; only the signed event waits in the
  outbox. The Share button should say so when no server answers.
- Batch 4: a desktop has its own rider key, so "only the phone signs" must mean: rides from the phone's replica
  are shared through the phone, never signed with the desktop's key.


**Batch 4 (2026-12-07).** A paired computer asks, the phone signs: the new `share` scope (off by default, shown
on both screens) lets a computer write a share request (`share-requests`: ride, audience, circle, with file)
over the pinned channel; the phone keeps it, the rider confirms it under Sharing, and only then the phone
redacts, encrypts and signs with its own key. A request for a ride the phone doesn't have is refused; a computer
without the scope sees "allow sharing on your phone" instead of a Share button that does nothing; an offline
phone gets the request from the computer's queue when it is back. Rides that are the desktop's own are shared
with the desktop's key. The Sharing panel replaces the old daft panel (default audience, per-audience switches,
trim, privacy zones, circles with invites, approvals and removal, servers, outbox); a Share button on each ride
opens a dialog that says what will be shared before it goes. Plain words on the main lines (DAFT.fit ID, post and
file servers); relay and Blossom only in brackets for riders who run their own. Witness signatures and club
badge events belong to 9b and will use the same request path. Tests: share requests in
`test/daft-phone-sync.spec.mjs`, the permission table in `test/daft-phone-grants.spec.mjs`, join rotation and
legacy key cleanup in `test/daft-share-circles.spec.mjs`. Not run from the cloud: a live check on public relays
and Blossom servers (the cloud's network blocks those hosts and WebSockets) and the Android unit tests (no SDK);
CI runs the Android job.
