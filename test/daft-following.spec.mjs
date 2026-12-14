// Following feed and peers' relays (outbox model, NIP-65): rider links, relay
// lists, and reading a followed rider's public rides from *their* relay, which
// the follower never added. Gift wraps also go straight to the recipient's relay.
import test from 'node:test';
import assert from 'node:assert/strict';
import { generateSecretKey, getPublicKey, finalizeEvent } from 'nostr-tools/pure';
import { nip19 } from 'nostr-tools';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createPeerRelays } from '../src/daft-backend/peer-relays.js';
import { createSharePosts } from '../src/daft-backend/share-posts.js';
import { riderLink, parseRider, readRelayList, relayListTemplate, cleanRelays, RELAY_LIST_KIND } from '../src/daft-protocol/relay-lists.js';
import { circleInviteUrl, parseCircleInviteUrl, newCircleId } from '../src/daft-protocol/circles.js';
import { createFakeRelays, memoryStorage } from './share-fakes.mjs';

const MINE = 'wss://relay.mine.test';
const THEIRS = 'wss://relay.theirs.test';
const T0 = Date.UTC(2026, 11, 14, 9, 0, 0);

test('rider links: hex, npub, nprofile and daftfit://rider; junk is null', () => {
  const pk = getPublicKey(generateSecretKey());
  const link = riderLink({ pubkey: pk, name: 'Ann', relays: [THEIRS, 'http://plain.test', 'wss://127.0.0.1'] });
  assert.deepEqual(parseRider(link), { pubkey: pk, name: 'Ann', relays: [THEIRS] });
  assert.equal(parseRider(pk.toUpperCase()).pubkey, pk);
  assert.equal(parseRider(nip19.npubEncode(pk)).pubkey, pk);
  assert.deepEqual(parseRider(`nostr:${nip19.nprofileEncode({ pubkey: pk, relays: [THEIRS] })}`).relays, [THEIRS]);
  for (const bad of ['', 'hello', 'daftfit://rider?p=xyz', null, 42]) assert.equal(parseRider(bad), null);
  assert.equal(cleanRelays([MINE, MINE, THEIRS, 'wss://a.test', 'wss://b.test', 'wss://c.test']).length, 4);
});

test('a relay list reads back; a forged one or read-only relays do not count', () => {
  const sk = generateSecretKey();
  const ev = finalizeEvent(relayListTemplate([THEIRS, MINE], 1000), sk);
  assert.deepEqual(readRelayList(ev), { pubkey: getPublicKey(sk), relays: [THEIRS, MINE], createdAt: 1000 });
  assert.equal(readRelayList({ ...ev, tags: [['r', 'wss://evil.test']] }), null);
  const ro = finalizeEvent({ kind: RELAY_LIST_KIND, created_at: 1, tags: [['r', THEIRS, 'read'], ['r', MINE, 'write']], content: '' }, sk);
  assert.deepEqual(readRelayList(ro).relays, [MINE]);
});

test('a circle invite carries the owner relays as hints; old links still read', () => {
  const owner = getPublicKey(generateSecretKey());
  const inv = { circle: newCircleId(), owner, name: 'Club', code: newCircleId(), mutual: true };
  assert.deepEqual(parseCircleInviteUrl(circleInviteUrl({ ...inv, relays: [THEIRS] })).relays, [THEIRS]);
  assert.deepEqual(parseCircleInviteUrl(circleInviteUrl(inv)).relays, []);
});

function person(net, relay) {
  const sk = generateSecretKey();
  const pk = getPublicKey(sk);
  const storage = memoryStorage();
  const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, now: () => T0 });
  sharing.setEndpoints({ relays: [relay], blossom: [] });
  const follows = [];
  const peers = createPeerRelays({ sharing, storage, getPeers: () => follows, now: () => T0 });
  sharing.setPeerRelays(peers);
  const posts = createSharePosts({ sharing, storage, getFollows: () => follows });
  return { sk, pk, sharing, peers, posts, follows };
}

test('following a rider on another relay: their relay list is found, then their public rides', async () => {
  const net = createFakeRelays();
  const ann = person(net, THEIRS);
  const bob = person(net, MINE);
  // Ann publishes her relay list to her relay and, copied by some other path, to Bob's
  assert.equal(await ann.peers.publishOwn(), true);
  assert.equal(await ann.peers.publishOwn(), false, 'unchanged: not again within a week');
  const list = (net.stored.get(THEIRS) ?? []).find((e) => e.kind === RELAY_LIST_KIND);
  await bob.sharing.publishTo([MINE], list);
  // a public ride on Ann's relay only
  await ann.sharing.publish({ kind: 1301, created_at: Math.floor(T0 / 1000), tags: [['title', 'Hills'], ['exercise', 'cycling'], ['distance', '42.0', 'km']], content: '' });

  assert.deepEqual(await bob.posts.feed(), [], 'not followed: nothing');
  bob.follows.push(ann.pk);
  assert.deepEqual(bob.peers.all(), [], 'no list known yet');
  assert.equal(await bob.peers.refresh(), true);
  assert.deepEqual(bob.peers.of(ann.pk), [THEIRS]);
  const feed = await bob.posts.feed();
  assert.equal(feed.length, 1);
  assert.equal(feed[0].pubkey, ann.pk);
  assert.equal(feed[0].title, 'Hills');
  await Promise.all([ann.sharing.close(), bob.sharing.close()]);
});

test('a hint from a link reaches a rider before any relay list; the peer relays switch off blocks it', async () => {
  const net = createFakeRelays();
  const ann = person(net, THEIRS);
  const bob = person(net, MINE);
  await ann.sharing.publish({ kind: 1301, created_at: Math.floor(T0 / 1000), tags: [['title', 'Flat'], ['exercise', 'cycling']], content: '' });
  bob.follows.push(ann.pk);
  bob.peers.learn(ann.pk, parseRider(riderLink({ pubkey: ann.pk, relays: [THEIRS] })).relays);
  assert.equal((await bob.posts.feed()).length, 1);
  bob.sharing.setEndpoints({ relays: [MINE], blossom: [], peerRelays: false });
  assert.equal((await bob.posts.feed()).length, 0);
  await Promise.all([ann.sharing.close(), bob.sharing.close()]);
});

test('a gift wrap to a peer also goes straight to their relay', async () => {
  const net = createFakeRelays();
  const ann = person(net, THEIRS);
  const bob = person(net, MINE);
  bob.follows.push(ann.pk);
  bob.peers.learn(ann.pk, [THEIRS]);
  const wrap = finalizeEvent({ kind: 1059, created_at: Math.floor(T0 / 1000), tags: [['p', ann.pk]], content: 'x' }, generateSecretKey());
  await bob.sharing.publishSigned(wrap);
  assert.ok((net.stored.get(THEIRS) ?? []).some((e) => e.id === wrap.id));
  assert.ok((net.stored.get(MINE) ?? []).some((e) => e.id === wrap.id));
  await Promise.all([ann.sharing.close(), bob.sharing.close()]);
});

test('who new shares go to: Mutual by default only once there is a relay; a choice counts, but never Mutual or Public without a relay', () => {
  const storage = memoryStorage();
  let relays = [];
  const posts = createSharePosts({ sharing: { getEndpoints: () => ({ relays }) }, storage });
  assert.equal(posts.getSettings().defaultAudience, 'private', 'no relay: private');
  relays = [MINE];
  assert.equal(posts.getSettings().defaultAudience, 'mutual', 'a relay: mutual');
  posts.setSettings({ ...posts.getSettings(), trimM: 500 });
  relays = [];
  assert.equal(posts.getSettings().defaultAudience, 'private', 'saving other settings does not pin the default');
  relays = [MINE];
  posts.setSettings({ ...posts.getSettings(), defaultAudience: 'public', audienceChosen: true });
  assert.equal(posts.getSettings().defaultAudience, 'public');
  relays = [];
  assert.equal(posts.getSettings().defaultAudience, 'private', 'without a relay nothing goes out by default');
});
