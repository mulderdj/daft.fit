// Mutual follows: private, gift-wrapped follow notices; a hidden circle per
// rider holding exactly the riders who follow each other; its key changes only
// when that set changes; unfollowing cuts access at once; a missing or late
// notice never breaks anything; the hidden circle stays out of circle
// management; a second device rebuilds it all from the private follow list.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createSharePosts, rideToShare } from '../src/daft-backend/share-posts.js';
import { createShareCircles } from '../src/daft-backend/share-circles.js';
import { createFollows } from '../src/daft-backend/follows.js';
import { FOLLOW_LIST_KIND } from '../src/daft-protocol/follow-list.js';
import { GIFT_WRAP_KIND, wrapCircleMessage } from '../src/daft-protocol/circles.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const BLOSSOM = 'https://blossom.mine.test';
const RIDE = { start: Date.UTC(2026, 11, 14, 9), name: 'Hills', sport: 'cycling', duration: 3600, distance: 30000, avgPower: 210, avgHr: 140 };

function world() {
  const net = createFakeRelays();
  const store = createFakeBlossom();
  const all = [];
  /** @param {Uint8Array} [sk] the same rider on another device */
  function rider(sk = generateSecretKey()) {
    const pk = getPublicKey(sk);
    const storage = memoryStorage();
    const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, fetchImpl: store.fetchImpl });
    sharing.setEndpoints({ relays: [RELAY], blossom: [BLOSSOM] });
    const posts = createSharePosts({ sharing, storage });
    let list = [];
    const backend = {
      getFollows: () => list,
      addFollow: (p, label = '') => { if (!list.some((f) => f.pubkey === p)) list = [...list, { pubkey: p, label, addedAt: Date.now() }]; },
      removeFollow: (p) => { list = list.filter((f) => f.pubkey !== p); },
    };
    const circles = createShareCircles({ sharing, storage, getSecretKey: () => sk, getPubkey: () => pk, getSettings: posts.getSettings, getFollows: () => list.map((f) => f.pubkey) });
    const follows = createFollows({ backend, circles, sharing, storage, getSecretKey: () => sk, getPubkey: () => pk });
    const r = { sk, pk, storage, sharing, posts, circles, follows, backend };
    all.push(r);
    return r;
  }
  const epochOf = (r) => r.circles.get(r.circles.mutualId())?.epoch ?? null;
  const close = () => Promise.all(all.map((r) => r.sharing.close()));
  return { net, rider, epochOf, close };
}

test('follow back makes a mutual: rides shared with mutuals reach them, not a one-way follower', async () => {
  const w = world();
  const ann = w.rider(), bob = w.rider(), cat = w.rider();
  await bob.follows.follow(ann.pk);          // Bob follows Ann
  await cat.follows.follow(ann.pk);          // so does Cat, one-way
  await ann.circles.sync();
  assert.equal(ann.circles.isMutual(bob.pk), false, 'Ann does not follow Bob yet');
  const before = w.epochOf(ann);
  assert.ok(before, 'Ann has a key for her mutual circle');

  await ann.follows.follow(bob.pk);          // Ann follows back
  assert.equal(ann.circles.isMutual(bob.pk), true);
  assert.notEqual(w.epochOf(ann), before, 'a new mutual: a new key');
  assert.deepEqual(ann.circles.mutuals(), [bob.pk]);
  await bob.circles.sync();
  assert.equal(bob.circles.isMutual(ann.pk), true);

  await ann.circles.share({ circle: ann.circles.mutualId(), rideId: 'r1', ride: rideToShare(RIDE), samples: [] });
  await bob.circles.refresh();
  await cat.circles.refresh();
  const got = bob.circles.mutualRides();
  assert.equal(got.length, 1);
  assert.equal(got[0].author, ann.pk);
  assert.equal(got[0].summary.name, 'Hills');
  assert.deepEqual(cat.circles.mutualRides(), [], 'a one-way follower sees nothing');
  // Bob's copy of Ann's circle names only the two of them
  const theirs = bob.circles.get(ann.circles.mutualId());
  assert.deepEqual(theirs.members.map((m) => m.pubkey).sort(), [ann.pk, bob.pk].sort());
  await w.close();
});

test('the key changes only when the mutual set changes; unfollowing cuts new rides at once, both sides', async () => {
  const w = world();
  const ann = w.rider(), bob = w.rider(), cat = w.rider();
  await ann.follows.follow(bob.pk);
  await bob.follows.follow(ann.pk);
  await ann.circles.sync();
  await bob.circles.sync();
  const annEpoch = w.epochOf(ann), bobEpoch = w.epochOf(bob);

  // one-way changes: no new key
  await cat.follows.follow(ann.pk);
  await ann.circles.sync();
  assert.equal(w.epochOf(ann), annEpoch, 'a one-way follower: same key');
  await ann.follows.follow(cat.pk);
  assert.notEqual(w.epochOf(ann), annEpoch, 'Cat followed back: new key');
  const withCat = w.epochOf(ann);
  assert.equal(await ann.circles.reconcileMutual(), false, 'nothing changed: nothing rotates');
  assert.equal(w.epochOf(ann), withCat);

  // Bob unfollows Ann: Bob's own key changes at once, Ann's once she hears
  await bob.follows.unfollow(ann.pk);
  assert.notEqual(w.epochOf(bob), bobEpoch, 'Bob rotated without Ann');
  assert.equal(bob.circles.isMutual(ann.pk), false);
  await ann.circles.sync();
  assert.equal(ann.circles.isMutual(bob.pk), false);
  assert.notEqual(w.epochOf(ann), withCat, 'Ann rotated without Bob');
  await ann.circles.share({ circle: ann.circles.mutualId(), rideId: 'r2', ride: rideToShare(RIDE), samples: [] });
  await bob.circles.refresh();
  await cat.circles.sync();
  await cat.circles.refresh();
  assert.deepEqual(bob.circles.mutualRides(), [], 'Bob no longer gets Ann\'s rides');
  assert.equal(cat.circles.mutualRides().length, 1, 'Cat still does');
  await w.close();
});

test('missing, late and repeated notices: no crash, the newest counts', async () => {
  const w = world();
  const ann = w.rider(), bob = w.rider();
  await ann.follows.follow(bob.pk);
  await bob.follows.follow(ann.pk);
  await ann.circles.sync();
  // a non-cooperative client drops Ann without telling her
  bob.backend.removeFollow(ann.pk);
  await ann.circles.sync();
  assert.equal(ann.circles.isMutual(bob.pk), true, 'without a notice nothing changes');
  assert.equal(await ann.circles.reconcileMutual(), false);

  // an older "follow" arriving after a newer "unfollow" changes nothing
  const old = wrapCircleMessage({ t: 'follow', circle: bob.circles.mutualId(), at: 1000 }, bob.sk, ann.pk, Math.floor(Date.now() / 1000));
  await bob.follows.unfollow(ann.pk).catch(() => {});
  await bob.sharing.publishSigned(old);
  await ann.circles.sync();
  assert.equal(ann.circles.isMutual(bob.pk), false, 'the newer unfollow wins');
  // quick follow/unfollow/follow taps settle in order
  await Promise.all([bob.follows.follow(ann.pk), bob.follows.unfollow(ann.pk), bob.follows.follow(ann.pk)]);
  await ann.circles.sync();
  assert.equal(ann.circles.isMutual(bob.pk), true);
  await w.close();
});

test('the hidden circle stays out of circle management', async () => {
  const w = world();
  const ann = w.rider(), bob = w.rider();
  await ann.follows.follow(bob.pk);
  await bob.follows.follow(ann.pk);
  await ann.circles.sync();
  await bob.circles.sync();
  await ann.circles.sync();   // Bob's key comes back once he heard Ann follows him
  const mine = ann.circles.mutualId(), theirs = bob.circles.mutualId();
  assert.ok(ann.circles.get(mine)?.hidden && ann.circles.get(theirs)?.hidden);
  assert.deepEqual(ann.circles.list(), [], 'never listed as a circle');
  assert.throws(() => ann.circles.inviteLink(mine), /Not a circle you manage/);
  await assert.rejects(ann.circles.setRules(mine, { rides: 'admins' }), /Not a circle you manage/);
  await assert.rejects(ann.circles.remove(mine, bob.pk), /Not a circle you manage/);
  await assert.rejects(ann.circles.leave(theirs), /Not a circle you manage/);
  await assert.rejects(ann.circles.accept({ circle: theirs, owner: bob.pk, name: 'x', code: 'c'.repeat(32), mutual: false }), /Not a circle you manage/);
  // messages other than keys for a hidden circle are ignored
  const rulesAt = ann.circles.get(theirs).rulesAt;
  await bob.sharing.publishSigned(wrapCircleMessage({ t: 'rules', circle: theirs, admins: [], rules: { announce: 'all', rides: 'all', challenges: 'all' }, at: Date.now() }, bob.sk, ann.pk, Math.floor(Date.now() / 1000)));
  await bob.sharing.publishSigned(wrapCircleMessage({ t: 'invite', circle: mine, name: 'x', code: 'c'.repeat(32), mutual: false }, bob.sk, ann.pk, Math.floor(Date.now() / 1000)));
  await ann.circles.sync();
  assert.equal(ann.circles.get(theirs).rulesAt, rulesAt);
  assert.deepEqual(ann.circles.invites(), []);
  assert.deepEqual(ann.circles.liveKeys(), [], 'no live beacon to mutuals');
  await w.close();
});

test('relays never see who follows whom; a second device rebuilds follows and mutuals from the private list', async () => {
  const w = world();
  const ann = w.rider(), bob = w.rider();
  await ann.follows.follow(bob.pk, { label: 'Bob' });
  await bob.follows.follow(ann.pk);
  await ann.circles.sync();
  const stored = w.net.stored.get(RELAY) ?? [];
  for (const e of stored.filter((x) => x.kind === GIFT_WRAP_KIND)) {
    assert.notEqual(e.pubkey, ann.pk, 'wraps are signed by one-time keys');
    assert.notEqual(e.pubkey, bob.pk);
  }
  const list = stored.find((e) => e.kind === FOLLOW_LIST_KIND && e.pubkey === ann.pk);
  assert.ok(list, 'Ann\'s private list is out');
  assert.ok(!JSON.stringify(list).includes(bob.pk), 'and names nobody in the clear');
  assert.ok(!stored.some((e) => e.kind === 3), 'no public contact list');

  const ann2 = w.rider(ann.sk);
  assert.equal(await ann2.follows.pull(), 'pulled');
  await ann2.circles.sync();   // who follows Ann: from her inbox, read from the start on a new device
  assert.deepEqual(ann2.follows.list().map((f) => [f.pubkey, f.label]), [[bob.pk, 'Bob']]);
  assert.equal(ann2.circles.mutualId(), ann.circles.mutualId(), 'the same hidden circle on both devices');
  assert.equal(ann2.circles.isMutual(bob.pk), true);
  // the second device's rides reach Bob too
  await ann2.circles.share({ circle: ann2.circles.mutualId(), rideId: 'r3', ride: rideToShare(RIDE), samples: [] });
  await bob.circles.sync();
  await bob.circles.refresh();
  assert.equal(bob.circles.mutualRides().length, 1);
  await w.close();
});

test('mutual followers get their own switches, not the training circle\'s; older settings get the safe default', async () => {
  const { defaultShareSettings, normalizeShareSettings } = await import('../src/daft-protocol/share-privacy.ts');
  const d = defaultShareSettings();
  assert.equal(d.categories.mutual.gps, false);
  // settings saved before the Mutual column: a circle with the route on doesn't hand it to mutuals
  const old = normalizeShareSettings({ categories: { circle: { ...d.categories.circle, gps: true }, public: d.categories.public } });
  assert.equal(old.categories.circle.gps, true);
  assert.deepEqual(old.categories.mutual, d.categories.mutual);
  const w = world();
  const ann = w.rider(), bob = w.rider();
  await bob.follows.follow(ann.pk);
  await ann.circles.sync();
  await ann.follows.follow(bob.pk);
  assert.deepEqual(ann.circles.categoriesOf(ann.circles.mutualId()), normalizeShareSettings({}).categories.mutual);
  await w.close();
});
