# Following feed and peers' relays

Status: building (2026-12-14). Decision (DJ): option (a), the app may contact the relays of riders you follow and of your circle members.

## 1. The gap

- A ride shared Public goes to the rider's own relays as a workout record. The backend keeps a follow list, and `sharePosts.feed()` reads the followed riders' records. But nothing in the UI shows that feed or lets you follow someone.
- Every read goes only to the rider's own relays. A followed rider, a circle member or a live beacon on another relay is never seen. Today that means everyone has to use one common relay.

## 2. What the rider gets

- **Following** on You:
  - your rider link to share (copy)
  - a field to paste a rider link, a DAFT.fit ID (hex) or an npub / nprofile
  - the riders you follow, with Unfollow
- **Follow** next to each circle member who isn't followed yet.
- A **Following** section on Feed with the public rides of the riders you follow: who, when, title, distance, time, climb, power and heart rate, newest first.

## 3. Relays (outbox model, NIP-65)

- Each rider publishes a relay list (kind 10002, one `r` tag per relay) when the app starts and whenever their relays change.
- Peers are the riders you follow and your circle members. For each peer the app asks its own relays and any hinted relays for the peer's newest relay list, and keeps it (at most 4 relays per peer, 20 in all).
- **Reads** (posts, circle posts and comments, live beacons, relay lists) go to your relays and your peers' relays.
- **Gift wraps** (invites, keys and other one-to-one circle messages) also go once, straight, to the recipient's relays.
- Hints: a rider link and a circle invite link carry the sender's relays (`r=`), so the first contact works before any relay list is known.
- **Limits:** a separate switch, "Also use the relays of riders I follow and of my circle members" (on by default), allows these peer relays even with "Only contact these servers" on; off, the app reads only your own relays. Peer relays must be public wss:// hosts; private and local addresses are dropped. Nothing is written to a peer's relay except a gift wrap addressed to that peer.

## 4. Links

- Rider: `daftfit://rider?p=<hex>&n=<name>&r=<wss>&r=…`
- Circle invite: as before, plus `r=` for the owner's relays.

## 5. Mutual follows (decision a, 2026-12-14)

- **A separate feed:** Feed's switch gets a third choice, Following: the public rides of everyone you follow, plus the rides mutual follows shared with their mutuals (marked Mutual).
- **A sharing level:** "Mutual followers" sits beside Public and the circles in the share dialog. It is the default for new shares, but only once the rider has a relay; without one the default is Private, and a chosen Mutual or Public also falls back to Private.
- **Private notices:** following or unfollowing someone sends them a `follow` / `unfollow` circle message, gift-wrapped (NIP-59: a one-time key signs the wrap, its time is random), so relays never see who follows whom. No public contact list (kind 3) is published. The notice names the sender's hidden mutual circle and carries `at` (ms): the newest per rider counts, whatever order they arrive in.
- **The hidden mutual circle:** each rider owns one circle marked `hidden: 'mutual'`, holding exactly the riders they follow who follow them back. Reconciling (after any notice, follow, unfollow or list sync) compares that set with the circle's members and makes a new key only when it changed, or when this device has no key yet. A one-way follow or unfollow never rotates. Each mutual's key message names only the owner and that rider, so mutuals never learn of each other.
- **Unfollow:** the rider's own circle rotates at once without them, and the unfollow notice lets the other side do the same. A client that never sends one only leaves the set as it was: nothing breaks, and the rider can still unfollow them.
- **Isolation:** the hidden circle is never in `list()` (so never in the circles screens, live beacon or witnessing); invites, admins, rules, removing, leaving and accepting refuse it, and only keys and follow notices are taken for it. Follow changes are queued one at a time, and inbox handling holds the circles lock, so quick taps settle in order.
- **Devices (NIP-51 style):** the follow list, the hidden circle's id and the known followers go in one kind 30000 event (`d` = `daft.fit:follows`), its content encrypted to the rider (NIP-44); only the `d` tag is in the clear. The newest list wins: a new device takes the follows and the circle id, and rebuilds who follows it from its inbox, read from the start.

## 6. Not in this

- Comments and reactions on public rides
- A search or directory of riders
- Follower counts
