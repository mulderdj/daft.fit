// Phase 9 Batch 3: training circles. Invites with and without mutual approval,
// keys by gift wrap, encrypted posts and files, a new key on every change of
// members, and nothing readable on the relay or in storage.
import test from 'node:test';
import assert from 'node:assert/strict';
import { finalizeEvent, generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { buildChallengeTemplate } from '../src/daft-protocol/challenges.js';
import { bytesToHex } from 'nostr-tools/utils';
import { createSharingController } from '../src/daft-backend/sharing.js';
import { createSharePosts, rideToShare } from '../src/daft-backend/share-posts.js';
import { createShareCircles } from '../src/daft-backend/share-circles.js';
import { circlePostCoordinate, readCircleMessage, sealForSelf, unwrapCircleMessage, wrapCircleMessage } from '../src/daft-protocol/circles.js';
import { readSharedSummary } from '../src/daft-protocol/share-privacy.js';
import { readRide } from '../src/training/fit-records.js';
import { createFakeRelays, createFakeBlossom, memoryStorage } from './share-fakes.mjs';

const RELAY = 'wss://relay.mine.test';
const BLOSSOM = 'https://blossom.mine.test';
const START = Date.UTC(2026, 11, 7, 9, 0, 0);
const RIDE = { start: START, name: 'Tempo', sport: 'cycling', duration: 600, distance: 5000, avgPower: 250, np: 255, avgHr: 150, maxHr: 160, tss: 15 };
const samples = (n = 600) => Array.from({ length: n }, (_, t) => ({ t, power: 250, heartRate: 150, cadence: 90, speed: 8.3, distance: t * 8.3, lat: 45, lon: 5 + t * 0.0001, altitude: 300 }));

function world() {
  const net = createFakeRelays();
  const store = createFakeBlossom();
  const riders = [];
  function rider(name = '') {
    const sk = generateSecretKey();
    const storage = memoryStorage();
    storage.setItem('daftfit:nostr:epochs.v1', '{"current":{"epochKeyBase64":"old-plain"}}');
    const sharing = createSharingController({ storage, getSecretKey: () => sk, WebSocketImpl: net.WebSocketImpl, fetchImpl: store.fetchImpl });
    sharing.setEndpoints({ relays: [RELAY], blossom: [BLOSSOM] });
    const posts = createSharePosts({ sharing, storage });
    const circles = createShareCircles({ sharing, storage, getSecretKey: () => sk, getPubkey: () => getPublicKey(sk), getSettings: posts.getSettings, getName: () => name });
    const r = { sk, pk: getPublicKey(sk), storage, sharing, posts, circles };
    riders.push(r);
    return r;
  }
  const close = () => Promise.all(riders.map((r) => r.sharing.close()));
  return { net, store, rider, riders, close };
}

test('control messages: only valid ones open, only for their recipient, sender proven by the seal', () => {
  const a = generateSecretKey(), b = generateSecretKey(), c = generateSecretKey();
  const msg = { t: 'accept', circle: 'a'.repeat(32), code: 'b'.repeat(32) };
  const wrap = wrapCircleMessage(msg, a, getPublicKey(b), 1000);
  assert.notEqual(wrap.pubkey, getPublicKey(a), 'the wrap is signed by a one-time key');
  assert.deepEqual(unwrapCircleMessage(wrap, b), { from: getPublicKey(a), msg, sentAt: 1000 });
  assert.equal(unwrapCircleMessage(wrap, c), null);
  assert.equal(unwrapCircleMessage({ ...wrap, content: wrap.content.slice(1) }, b), null);
  assert.equal(readCircleMessage({ t: 'key', circle: 'a'.repeat(32), epoch: 'x', key: 'k', members: [] }), null);
  assert.equal(readCircleMessage({ t: 'shout', circle: 'a'.repeat(32) }), null);
});

test('mutual approval: accept waits for the owner; then shares are encrypted and readable by members only', async () => {
  const w = world();
  const owner = w.rider(), bob = w.rider();
  const circle = await owner.circles.create({ name: 'Tuesday crew' });
  assert.equal(circle.mutual, true);
  assert.equal(owner.storage.getItem('daftfit:nostr:epochs.v1'), null, 'old unsealed keys removed');

  await owner.circles.invite(circle.id, bob.pk);
  await bob.circles.sync();
  const [inv] = bob.circles.invites();
  assert.equal(inv.name, 'Tuesday crew');
  await bob.circles.accept(inv);

  await owner.circles.sync();
  assert.deepEqual(owner.circles.get(circle.id).members.map((m) => m.status), ['member', 'pending']);
  await bob.circles.sync();
  assert.equal(bob.circles.get(circle.id).status, 'joining', 'no key before the owner approves');
  await assert.rejects(bob.circles.share({ circle: circle.id, rideId: 'r1', ride: rideToShare(RIDE), samples: samples() }), /Not an active member/);

  await owner.circles.approve(circle.id, bob.pk);
  await bob.circles.sync();
  assert.equal(bob.circles.get(circle.id).status, 'active');

  // nothing on the relay so far says which circle, who invited whom, or a key
  const wire = JSON.stringify(w.net.wire);
  assert.ok(!wire.includes(circle.id), 'circle id visible on the relay');
  assert.ok(!wire.includes('Tuesday crew'));

  await bob.circles.share({ circle: circle.id, rideId: 'r1', ride: rideToShare(RIDE), samples: samples(), withFile: true });
  const feed = await owner.circles.feed(circle.id);
  assert.equal(feed.length, 1);
  assert.equal(feed[0].author, bob.pk);
  assert.equal(feed[0].payload.summary.avgPowerW, 250, 'circles get power by default');
  assert.equal(feed[0].payload.summary.name, 'Tempo');
  assert.ok(!JSON.stringify(w.net.wire).includes('Tempo'), 'the ride travels only as ciphertext');

  const blob = w.store.blobs.get(feed[0].payload.file.sha256);
  assert.equal(readRide(new DataView(blob.buffer)).samples.length, 0, 'the stored file is not readable without the key');
  const fit = await owner.circles.fetchFile(feed[0].payload.file);
  const read = readRide(new DataView(fit.buffer, fit.byteOffset, fit.byteLength));
  assert.equal(read.samples.length, 600);
  assert.ok(read.samples.every((s) => s.lat === null), 'GPS stays off for circles by default');
  assert.equal(read.samples[10].power, 250);

  const outsider = w.rider();
  const stranger = await outsider.circles.feed(circle.id);
  assert.deepEqual(stranger, []);

  for (const r of w.riders) {
    const text = JSON.stringify([...r.storage.map]);
    assert.ok(!text.includes(bytesToHex(r.sk)), 'a rider key in storage');
    assert.ok(!text.includes(feed[0].payload.file.key), 'a file key in plain storage');
  }
  await w.close();
});

test('no mutual approval: accepting a link is enough; a wrong code is ignored', async () => {
  const w = world();
  const owner = w.rider(), carol = w.rider(), mallory = w.rider();
  const circle = await owner.circles.create({ name: 'Open loop', mutual: false });
  const link = owner.circles.inviteLink(circle.id);
  await carol.circles.accept(link);
  await mallory.circles.accept({ ...link, code: 'f'.repeat(32) });
  await owner.circles.sync();
  await carol.circles.sync();
  await mallory.circles.sync();
  assert.equal(carol.circles.get(circle.id).status, 'active');
  assert.equal(mallory.circles.get(circle.id).status, 'joining');
  assert.deepEqual(owner.circles.get(circle.id).members.map((m) => m.pubkey), [owner.pk, carol.pk]);
  await w.close();
});

test('admins and who may post: set by the owner, known to every member, also to one who joins later', async () => {
  const w = world();
  const owner = w.rider(), carol = w.rider(), dan = w.rider(), eve = w.rider();
  const circle = await owner.circles.create({ name: 'Club', mutual: false });
  const link = owner.circles.inviteLink(circle.id);
  await carol.circles.accept(link);
  await dan.circles.accept(link);
  await owner.circles.sync();
  await carol.circles.sync();
  await dan.circles.sync();
  const may = (who, pk, what) => who.circles.may(circle.id, pk, what);
  // by default: announcements by admins (the owner), group rides and challenges by all
  assert.deepEqual([may(dan, owner.pk, 'announce'), may(dan, carol.pk, 'announce'), may(dan, carol.pk, 'rides'), may(dan, carol.pk, 'challenges')], [true, false, true, true]);
  await assert.rejects(carol.circles.setAdmin(circle.id, dan.pk, true), /owner/);
  await assert.rejects(carol.circles.setRules(circle.id, { announce: 'all' }), /owner/);

  await owner.circles.setAdmin(circle.id, carol.pk, true);
  await owner.circles.setRules(circle.id, { rides: 'admins' });
  await dan.circles.sync();
  assert.deepEqual(dan.circles.adminsOf(circle.id), [owner.pk, carol.pk]);
  assert.deepEqual([may(dan, carol.pk, 'announce'), may(dan, dan.pk, 'rides'), may(dan, carol.pk, 'rides')], [true, false, true]);
  assert.equal(may(dan, eve.pk, 'challenges'), false, 'not a member');

  await eve.circles.accept(link);
  await owner.circles.sync();
  await eve.circles.sync();
  assert.deepEqual(eve.circles.adminsOf(circle.id), [owner.pk, carol.pk]);
  assert.equal(eve.circles.rulesOf(circle.id).rides, 'admins');

  // taken out: no admin any more
  await owner.circles.remove(circle.id, carol.pk);
  await dan.circles.sync();
  assert.deepEqual(dan.circles.adminsOf(circle.id), [owner.pk]);
  await w.close();
});

test('posts: text and a photo, encrypted; announcements only from who may; comments and taking back', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();

  const photo = { bytes: new Uint8Array(3000).fill(7), w: 1600, h: 1200 };
  const mine = await bob.circles.post({ circle: circle.id, text: '  Coffee stop at the top  ', photo });
  assert.equal(bob.circles.notes()[0].text, 'Coffee stop at the top', 'shows at once');
  await assert.rejects(bob.circles.post({ circle: circle.id, text: 'Ride cancelled', announce: true }), /admins/);
  await assert.rejects(bob.circles.post({ circle: circle.id, text: '   ' }), /Nothing/);
  await owner.circles.post({ circle: circle.id, text: 'Club kit is in', announce: true });

  assert.equal(await bob.circles.refresh(), true);
  assert.deepEqual(bob.circles.notes().map((n) => [n.by, n.type, n.text]).sort(), [['Ann', 'announce', 'Club kit is in'], ['Bob', 'post', 'Coffee stop at the top']]);
  assert.equal(bob.circles.rides().length, 0, 'notes are not rides');
  await owner.circles.refresh();
  const seen = owner.circles.notes().find((n) => n.by === 'Bob');
  assert.deepEqual([seen.photo.w, seen.photo.h], [1600, 1200]);
  assert.deepEqual(await owner.circles.fetchFile(seen.photo), photo.bytes);
  assert.ok(!JSON.stringify(w.net.wire).includes('Coffee stop'), 'a post readable on the relay');
  assert.ok(!JSON.stringify([...owner.storage.map]).includes('Coffee stop'), 'a post in plain storage');

  // comments on a note, like on a ride
  await owner.circles.addComment(seen, 'Nice view');
  await bob.circles.refresh();
  assert.deepEqual([...bob.circles.comments().values()].flat().map((c) => c.text), ['Nice view']);

  // an announcement from someone who may no longer post one is not shown
  await owner.circles.setRules(circle.id, { announce: 'all' });
  await bob.circles.refresh();
  await bob.circles.post({ circle: circle.id, text: 'Sunday 9:00 at the church', announce: true });
  await owner.circles.refresh();
  assert.ok(owner.circles.notes().some((n) => n.text === 'Sunday 9:00 at the church'));
  await owner.circles.setRules(circle.id, { announce: 'admins' });
  assert.ok(!owner.circles.notes().some((n) => n.text === 'Sunday 9:00 at the church'));

  // taken back: gone here and for the others, the photo too
  await bob.circles.takeBack(mine);
  assert.ok(!bob.circles.notes().some((n) => n.post === mine.post));
  await owner.circles.refresh();
  assert.ok(!owner.circles.notes().some((n) => n.post === mine.post));
  await assert.rejects(owner.circles.fetchFile(seen.photo));
  await w.close();
});

test('mentions: members named in a post or a comment are told once, marked until opened; no one outside the circle', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob'), eve = w.rider('Eve');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();
  await owner.circles.post({ circle: circle.id, text: 'Hello' });
  await bob.circles.refresh();
  assert.deepEqual(bob.circles.memberNames(circle.id), [{ pubkey: owner.pk, name: 'Ann' }], 'by the name they use there, not the rider');
  assert.deepEqual(bob.circles.memberNames(circle.id, { all: true }).map((m) => m.name).sort(), ['Ann', 'Bob']);

  const p = await bob.circles.post({ circle: circle.id, text: '@Ann coffee?', mentions: [owner.pk, eve.pk, 'nonsense'] });
  assert.deepEqual(p.mentions, [owner.pk], 'only members');
  await owner.circles.refresh();
  const told = owner.circles.takeMentions();
  assert.deepEqual(told.map((m) => [m.by, m.comment, m.post.post]), [['Bob', false, p.post]]);
  assert.deepEqual(owner.circles.takeMentions(), [], 'once');
  const seen = owner.circles.notes().find((n) => n.post === p.post);
  assert.equal(owner.circles.isMentioned(seen), true);
  owner.circles.markSeen(seen);
  assert.equal(owner.circles.isMentioned(seen), false);

  // in a comment
  await bob.circles.addComment(seen, '@Ann see you there', { mentions: [owner.pk] });
  await owner.circles.refresh();
  assert.deepEqual(owner.circles.takeMentions().map((m) => [m.comment, m.post.post]), [[true, p.post]]);
  assert.deepEqual([...owner.circles.comments().values()].flat().map((c) => c.mentions), [[owner.pk]]);
  assert.equal(owner.circles.isMentioned(seen), true);
  // not told of their own
  await owner.circles.addComment(seen, '@Bob ok', { mentions: [bob.pk] });
  await owner.circles.refresh();
  assert.deepEqual(owner.circles.takeMentions(), []);
  await bob.circles.refresh();
  assert.deepEqual(bob.circles.takeMentions().map((m) => m.comment), [true]);
  await w.close();
});

test('editing a post: the writer only; same post, comments kept, photos kept; pinned and unpinned where the rules allow', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();

  const photo = { bytes: new Uint8Array(3000).fill(7), w: 1600, h: 1200 };
  const mine = await bob.circles.post({ circle: circle.id, text: 'Coffe stop', photo });
  await owner.circles.refresh();
  const seen = owner.circles.notes().find((n) => n.post === mine.post);
  await owner.circles.addComment(seen, 'Nice');
  await assert.rejects(owner.circles.edit(seen, { text: 'hacked' }), /writer/);
  await assert.rejects(bob.circles.edit(mine, { pinned: true }), /admins/);

  const edited = await bob.circles.edit(mine, { text: 'Coffee stop' });
  assert.equal(edited.postedAt, mine.createdAt, 'first posted then');
  assert.deepEqual(bob.circles.notes().filter((n) => n.post === mine.post).map((n) => n.text), ['Coffee stop'], 'replaced at once');
  await owner.circles.refresh();
  const after = owner.circles.notes().filter((n) => n.post === mine.post);
  assert.deepEqual(after.map((n) => [n.text, n.postedAt]), [['Coffee stop', mine.createdAt]]);
  assert.deepEqual(await owner.circles.fetchFile(after[0].photo), photo.bytes, 'the photo stays');
  assert.deepEqual((owner.circles.comments().get(circlePostCoordinate(after[0])) ?? []).map((c) => c.text), ['Nice'], 'its comments stay');
  // the others are told once, and it stays marked until opened
  assert.deepEqual(owner.circles.takeUpdates().map((n) => n.text), ['Coffee stop']);
  assert.deepEqual(owner.circles.takeUpdates(), []);
  assert.equal(owner.circles.isUpdated(after[0]), true);
  owner.circles.markSeen(after[0]);
  assert.equal(owner.circles.isUpdated(after[0]), false);
  assert.equal(bob.circles.isUpdated(edited), false, 'not for its writer');

  // photos: one taken away (and removed), one added
  const second = { bytes: new Uint8Array(2500).fill(9), w: 640, h: 480 };
  const withNew = await bob.circles.edit(edited, { photos: { keep: [], add: [second] } });
  assert.deepEqual(withNew.photos.map((p) => p.w), [640]);
  await owner.circles.refresh();
  const now = owner.circles.notes().find((n) => n.post === mine.post);
  assert.deepEqual(await owner.circles.fetchFile(now.photo), second.bytes);
  await assert.rejects(owner.circles.fetchFile(after[0].photo), undefined, 'the photo taken away is removed');
  await assert.rejects(bob.circles.edit(withNew, { photos: { keep: [withNew.photo.sha256], add: Array(6).fill(second) } }), /At most 6/);

  // the owner may pin: an announcement on top, and back to a post
  const ann = await owner.circles.post({ circle: circle.id, text: 'Club kit is in' });
  assert.equal((await owner.circles.edit(ann, { pinned: true })).type, 'announce');
  await bob.circles.refresh();
  assert.equal(bob.circles.notes().find((n) => n.post === ann.post).type, 'announce');
  const pinned = owner.circles.notes().find((n) => n.post === ann.post);
  assert.equal((await owner.circles.edit(pinned, { pinned: false })).type, 'post');
  await bob.circles.refresh();
  assert.equal(bob.circles.notes().find((n) => n.post === ann.post).type, 'post');
  await w.close();
});

test('several photos on a post: all read back, the first also as `photo` for older versions; all gone when taken back', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();

  const pics = [1, 2, 3, 4, 5, 6, 7].map((n) => ({ bytes: new Uint8Array(2000).fill(n), w: 800 + n, h: 600 }));
  const mine = await bob.circles.post({ circle: circle.id, text: 'Col de Porte', photos: pics });
  await owner.circles.refresh();
  const seen = owner.circles.notes().find((n) => n.post === mine.post);
  assert.equal(seen.photos.length, 6, 'at most six');
  assert.deepEqual(seen.photos.map((p) => p.w), [801, 802, 803, 804, 805, 806]);
  assert.equal(seen.photo.sha256, seen.photos[0].sha256);
  assert.deepEqual(await owner.circles.fetchFile(seen.photos[2]), pics[2].bytes);
  // an older post with one photo reads as a list of one
  const one = await bob.circles.post({ circle: circle.id, photo: pics[0] });
  await owner.circles.refresh();
  assert.equal(owner.circles.notes().find((n) => n.post === one.post).photos.length, 1);

  await bob.circles.takeBack(mine);
  for (const p of seen.photos) await assert.rejects(owner.circles.fetchFile(p));

  // a shared ride with photos; shared again without new ones it keeps them, with new ones they replace them
  await bob.circles.share({ circle: circle.id, rideId: 'r9', ride: rideToShare(RIDE), samples: [], photos: pics.slice(0, 2) });
  await owner.circles.refresh();
  const ride = () => owner.circles.rides().find((r) => r.by === 'Bob');
  assert.equal(ride().photos.length, 2);
  const firstTwo = ride().photos;
  await bob.circles.share({ circle: circle.id, rideId: 'r9', ride: rideToShare(RIDE), samples: [] });
  await owner.circles.refresh();
  assert.deepEqual(ride().photos.map((p) => p.sha256), firstTwo.map((p) => p.sha256));
  await bob.circles.share({ circle: circle.id, rideId: 'r9', ride: rideToShare(RIDE), samples: [], photos: [pics[5]] });
  await owner.circles.refresh();
  assert.equal(ride().photos.length, 1);
  await assert.rejects(owner.circles.fetchFile(firstTwo[0]), undefined, 'replaced photos are removed');
  await w.close();
});

test('profile photos: each member\'s, encrypted, in the circles they are in; sent once, replaced, taken away', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();

  assert.equal(owner.circles.memberNames(circle.id)[0].name.includes('…'), true, 'unknown yet: the short key');
  const photo = (n) => `data:image/jpeg;base64,${Buffer.from(new Uint8Array(1500).fill(n)).toString('base64')}`;
  assert.equal(await bob.circles.setProfile(photo(1)), 1);
  assert.equal(await bob.circles.setProfile(photo(1)), 0, 'the same photo is not sent again');
  await owner.circles.refresh();
  const seen = owner.circles.avatarOf(bob.pk);
  assert.ok(seen, 'Ann sees Bob\'s photo');
  assert.deepEqual(await owner.circles.fetchFile(seen), new Uint8Array(1500).fill(1));
  assert.ok(!JSON.stringify(w.net.wire).includes(Buffer.from(new Uint8Array(1500).fill(1)).toString('base64').slice(0, 40)), 'a photo readable on the relay');
  assert.equal(owner.circles.notes().length + owner.circles.rides().length, 0, 'a profile is neither a post nor a ride');
  assert.deepEqual(owner.circles.memberNames(circle.id), [{ pubkey: bob.pk, name: 'Bob' }], 'named by their profile before they post');

  await bob.circles.setProfile(photo(2));
  await owner.circles.refresh();
  assert.deepEqual(await owner.circles.fetchFile(owner.circles.avatarOf(bob.pk)), new Uint8Array(1500).fill(2));
  await bob.circles.setProfile(null);
  await owner.circles.refresh();
  assert.equal(owner.circles.avatarOf(bob.pk), null);
  assert.equal(owner.circles.memberNames(circle.id)[0].name, 'Bob', 'the name stays without a photo');
  await w.close();
});

test('rules messages: checked field by field', () => {
  const circle = 'a'.repeat(32), pk = 'b'.repeat(64);
  assert.deepEqual(readCircleMessage({ t: 'rules', circle, admins: [pk, pk], rules: { announce: 'all', rides: 'nobody' }, at: 5 }),
    { t: 'rules', circle, admins: [pk], rules: { announce: 'all', rides: 'all', challenges: 'all' }, at: 5 });
  assert.equal(readCircleMessage({ t: 'rules', circle, admins: ['x'], rules: {}, at: 5 }), null);
  assert.equal(readCircleMessage({ t: 'rules', circle, admins: [], rules: {}, at: 0 }), null);
  // a key from an older version: no admins or rules
  const key = readCircleMessage({ t: 'key', circle, epoch: 'c'.repeat(16), key: Buffer.alloc(32).toString('base64'), members: [pk], admins: [pk, 'd'.repeat(64)], rules: { announce: 'all' } });
  assert.deepEqual([key.admins, key.rules.announce], [[pk], 'all'], 'admins are members');
  assert.equal('admins' in readCircleMessage({ t: 'key', circle, epoch: 'c'.repeat(16), key: Buffer.alloc(32).toString('base64'), members: [pk] }), false);
});

test('removal and leaving make a new key: old posts stay readable, new ones do not', async () => {
  const w = world();
  const owner = w.rider(), bob = w.rider(), carol = w.rider();
  const circle = await owner.circles.create({ name: 'Club', mutual: false });
  const link = owner.circles.inviteLink(circle.id);
  await bob.circles.accept(link);
  await carol.circles.accept(link);
  await owner.circles.sync();
  await bob.circles.sync();
  await carol.circles.sync();
  assert.equal(carol.circles.get(circle.id).status, 'active');
  const epochBefore = owner.circles.get(circle.id).epoch;

  await owner.circles.share({ circle: circle.id, rideId: 'old', ride: rideToShare({ ...RIDE, name: 'Before' }), samples: [] });
  await owner.circles.remove(circle.id, carol.pk);
  assert.notEqual(owner.circles.get(circle.id).epoch, epochBefore);
  await bob.circles.sync();
  await owner.circles.share({ circle: circle.id, rideId: 'new', ride: rideToShare({ ...RIDE, name: 'After' }), samples: [] });

  await carol.circles.sync();
  assert.equal(carol.circles.get(circle.id).status, 'removed');
  assert.deepEqual((await carol.circles.feed(circle.id)).map((p) => p.payload.summary.name), ['Before']);
  assert.deepEqual((await bob.circles.feed(circle.id)).map((p) => p.payload.summary.name).sort(), ['After', 'Before']);

  // removed stays removed, even with the code
  await carol.circles.accept(link);
  await owner.circles.sync();
  assert.equal(owner.circles.get(circle.id).members.find((m) => m.pubkey === carol.pk).status, 'removed');

  const epochMid = owner.circles.get(circle.id).epoch;
  await bob.circles.leave(circle.id);
  await owner.circles.sync();
  assert.notEqual(owner.circles.get(circle.id).epoch, epochMid, 'leaving makes a new key too');
  assert.equal(bob.circles.get(circle.id).status, 'left');

  // unshare: gone from the feed
  await owner.circles.unshare(circle.id, 'old');
  assert.deepEqual((await owner.circles.feed(circle.id)).map((p) => p.payload.summary.name), ['After']);
  await w.close();
});

test('per-circle categories: a circle can get GPS (trimmed) while others do not', async () => {
  const w = world();
  const owner = w.rider();
  const a = await owner.circles.create({ name: 'Close friends' });
  owner.circles.setCategories(a.id, { gps: true, powerHr: false });
  const res = await owner.circles.share({ circle: a.id, rideId: 'r', ride: rideToShare(RIDE), samples: samples() });
  assert.equal(res.redacted.hasRoute, true);
  assert.equal(res.redacted.summary.avgPowerW, undefined);
  assert.ok(!('lat' in res.redacted.samples[0]), 'the start is trimmed');
  // for one ride, other switches; the circle's stay as they were
  const once = await owner.circles.share({ circle: a.id, rideId: 'r2', ride: { ...rideToShare(RIDE), notes: 'Hard day' }, samples: samples(), categories: { power: true, notes: true, gps: false } });
  assert.deepEqual([typeof once.redacted.summary.avgPowerW, once.redacted.summary.avgHrBpm, once.redacted.summary.notes, once.redacted.hasRoute], ['number', undefined, 'Hard day', false]);
  const again = await owner.circles.share({ circle: a.id, rideId: 'r3', ride: rideToShare(RIDE), samples: samples() });
  assert.deepEqual([again.redacted.summary.avgPowerW, again.redacted.hasRoute], [undefined, true]);
  // a member reads the notes
  const [mine] = owner.circles.rides().filter((r) => r.summary.notes);
  assert.equal(mine.summary.notes, 'Hard day');
  await w.close();
});

test('joining makes a new key: a new member cannot open what was shared before they joined', async () => {
  const w = world();
  const owner = w.rider(), dana = w.rider();
  const circle = await owner.circles.create({ name: 'Early birds' });
  await owner.circles.share({ circle: circle.id, rideId: 'before', ride: rideToShare({ ...RIDE, name: 'Before Dana' }), samples: samples(), withFile: true });
  const [early] = await owner.circles.feed(circle.id);
  await owner.circles.invite(circle.id, dana.pk);
  await dana.circles.sync();
  await dana.circles.accept(dana.circles.invites()[0]);
  await owner.circles.sync();
  await owner.circles.approve(circle.id, dana.pk);
  await dana.circles.sync();
  await owner.circles.share({ circle: circle.id, rideId: 'after', ride: rideToShare({ ...RIDE, name: 'After Dana' }), samples: [] });
  assert.deepEqual((await dana.circles.feed(circle.id)).map((p) => p.payload.summary.name), ['After Dana']);
  assert.deepEqual((await owner.circles.feed(circle.id)).map((p) => p.payload.summary.name).sort(), ['After Dana', 'Before Dana']);
  // the old file's key only travels inside the old post, which Dana can't open
  const blob = w.store.blobs.get(early.payload.file.sha256);
  assert.ok(blob, 'the encrypted file is on the server');
  assert.equal(readRide(new DataView(blob.buffer)).samples.length, 0);
  await w.close();
});

test('on start, leftover unsealed follower keys are wiped and circle keys stay', async () => {
  const w = world();
  const owner = w.rider();
  const circle = await owner.circles.create({ name: 'Keep me' });
  owner.storage.setItem('daftfit:nostr:epochs.v1', '{"current":{"epochKeyBase64":"bGVnYWN5"}}');
  owner.storage.setItem('daftfit:nostr:grants.v1', '{"epochs":{"x":{"epochKeyBase64":"bGVnYWN5"}}}');
  // the app starts again: a new controller on the same storage
  const again = createShareCircles({ sharing: owner.sharing, storage: owner.storage, getSecretKey: () => owner.sk, getPubkey: () => owner.pk, getSettings: owner.posts.getSettings });
  assert.equal(owner.storage.getItem('daftfit:nostr:epochs.v1'), null);
  assert.equal(owner.storage.getItem('daftfit:nostr:grants.v1'), null);
  await again.share({ circle: circle.id, rideId: 'r', ride: rideToShare(RIDE), samples: [] });
  assert.deepEqual((await again.feed(circle.id)).map((p) => p.payload.summary.name), ['Tempo']);
  await w.close();
});

test('rides of others: with their name, kept encrypted for offline, gone once taken back', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('  Bob Rider  ');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  assert.equal(await bob.circles.refresh(), true, 'being let in is a change');
  assert.equal(bob.circles.get(circle.id).status, 'active', 'refresh reads the inbox too');

  await bob.circles.share({ circle: circle.id, rideId: 'r1', ride: rideToShare(RIDE), samples: samples(), withFile: true });
  await owner.circles.share({ circle: circle.id, rideId: 'r2', ride: rideToShare(RIDE), samples: samples() });
  assert.equal(await owner.circles.refresh(), true);
  assert.deepEqual(owner.circles.rides().map((r) => owner.circles.isMine(r)).sort(), [false, true], 'the rider\'s own too');
  const others = () => owner.circles.rides().filter((r) => !owner.circles.isMine(r));
  const rides = others();
  assert.equal(rides[0].by, 'Bob Rider');
  assert.equal(rides[0].author, bob.pk);
  assert.equal(rides[0].summary.avgPowerW, 250);
  const fit = await owner.circles.fetchFile(rides[0].file);
  assert.equal(readRide(new DataView(fit.buffer, fit.byteOffset, fit.byteLength)).samples.length, 600, 'its file opens from the kept ride');
  assert.equal(await owner.circles.refresh(), false, 'nothing new');

  // the space matters: base64 ciphertext has none, so the name can't turn up by chance
  assert.ok(!JSON.stringify(w.net.wire).includes('Bob Rider'), 'the name is readable on the relay');
  assert.ok(!JSON.stringify([...owner.storage.map]).includes('Tempo'), 'a ride in plain storage');
  assert.ok(!JSON.stringify([...owner.storage.map]).includes(rides[0].file.key), 'a file key in plain storage');

  const query = owner.sharing.query;
  owner.sharing.query = async () => { throw new Error('offline'); };
  assert.equal(await owner.circles.refresh(), false);
  assert.equal(others().length, 1, 'still there offline');
  owner.sharing.query = query;

  await bob.circles.unshare(circle.id, 'r1');
  assert.equal(await owner.circles.refresh(), true);
  assert.deepEqual(others(), []);
  await w.close();
});

test('group rides: a route along, encrypted; going or not, the newest answer counts; only where the rules allow', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob'), cas = w.rider('Cas');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  for (const r of [bob, cas]) await r.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  for (const r of [bob, cas]) await r.circles.refresh();

  const startAt = Date.UTC(2026, 11, 13, 8);
  const gpx = new TextEncoder().encode('<gpx><trk><trkseg><trkpt lat="52.1" lon="5.1"/><trkpt lat="52.2" lon="5.2"/></trkseg></trk></gpx>');
  await assert.rejects(bob.circles.post({ circle: circle.id, ride: { title: '  ', startAt } }), /title/);
  const made = await bob.circles.post({ circle: circle.id, text: 'Coffee at km 40',
    ride: { title: 'Sunday loop', startAt, place: 'The church', route: { bytes: gpx, format: 'gpx', name: 'Loop', distanceM: 13000.4, climbM: 120.6 } } });
  assert.ok(!JSON.stringify(w.net.wire).includes('Sunday loop'), 'a group ride readable on the relay');

  await owner.circles.refresh();
  const seen = owner.circles.notes().find((n) => n.type === 'ride');
  assert.deepEqual([seen.ride.title, seen.ride.startAt, seen.ride.place, seen.ride.route.distanceM, seen.ride.route.climbM, seen.text],
    ['Sunday loop', startAt, 'The church', 13000, 121, 'Coffee at km 40']);
  assert.deepEqual(await owner.circles.fetchFile(seen.ride.route), gpx);

  // answers: the newest of each rider counts, and they are not comments
  await owner.circles.rsvp(seen, 'going');
  await cas.circles.refresh();
  await cas.circles.rsvp(cas.circles.notes()[0], 'going');
  await cas.circles.rsvp(cas.circles.notes()[0], 'no');
  await bob.circles.refresh();
  const answers = bob.circles.rsvps().get(`30078:${made.author}:daft.fit:circle:${circle.id}:${made.post}`);
  assert.deepEqual(answers.map((a) => [a.by, a.answer]).sort(), [['Ann', 'going'], ['Cas', 'no']]);
  assert.equal([...bob.circles.comments().values()].flat().length, 0, 'an answer is no comment');
  await assert.rejects(bob.circles.rsvp(bob.circles.notes().find((n) => n.type !== 'ride') ?? { ...made, type: 'post' }, 'going'), /group ride/);

  // reactions: the newest of each rider counts, "none" takes one back, and they are neither comments nor answers
  const on = `30078:${made.author}:daft.fit:circle:${circle.id}:${made.post}`;
  await owner.circles.react(seen, 'fire');
  await cas.circles.react(cas.circles.notes()[0], 'like');
  await cas.circles.react(cas.circles.notes()[0], 'clap');
  await owner.circles.react(seen, 'none');
  await owner.circles.react(seen, 'heart');
  await bob.circles.refresh();
  assert.deepEqual(bob.circles.reactions().get(on).map((r) => [r.by, r.react]).sort(), [['Ann', 'heart'], ['Cas', 'clap']]);
  await cas.circles.react(cas.circles.notes()[0], 'none');
  await bob.circles.refresh();
  assert.deepEqual(bob.circles.reactions().get(on).map((r) => r.by), ['Ann']);
  assert.equal([...bob.circles.comments().values()].flat().length, 0, 'a reaction is no comment');
  assert.equal(bob.circles.rsvps().get(on).length, 2, 'a reaction is no answer');
  assert.ok(!JSON.stringify(w.net.wire).includes('heart'), 'a reaction readable on the relay');
  await assert.rejects(bob.circles.react(seen, 'thumbs'), /reaction/);

  // only admins may invite: a member's ride is no longer shown, and a new one refused
  await owner.circles.setRules(circle.id, { rides: 'admins' });
  await bob.circles.refresh();
  assert.ok(!owner.circles.notes().some((n) => n.type === 'ride'));
  await assert.rejects(bob.circles.post({ circle: circle.id, ride: { title: 'Another', startAt } }), /admins/);

  // taken back: the route goes too
  await owner.circles.setRules(circle.id, { rides: 'all' });
  await bob.circles.takeBack(made);
  await owner.circles.refresh();
  await assert.rejects(owner.circles.fetchFile(seen.ride.route));
  await w.close();
});

test('challenges: the signed definition goes along; joined is an answer; only where the rules allow', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.refresh();
  await bob.circles.refresh();

  const rules = { id: '0123456789abcdef', title: 'Hill week', tier: 'silver', sport: 'cycling', minClimbM: 800 };
  const challenge = finalizeEvent(buildChallengeTemplate(rules, 1_800_000_000), generateSecretKey());
  await assert.rejects(owner.circles.post({ circle: circle.id, challenge: { ...challenge, sig: '0'.repeat(128) } }), /valid challenge/);
  const made = await owner.circles.post({ circle: circle.id, text: 'Who is in?', challenge });
  assert.ok(!JSON.stringify(w.net.wire).includes('Hill week'), 'a challenge readable on the relay');

  await bob.circles.refresh();
  const seen = bob.circles.notes().find((n) => n.type === 'challenge');
  assert.deepEqual([seen.challenge.id, seen.text], [challenge.id, 'Who is in?']);
  await assert.rejects(bob.circles.rsvp(seen, 'going'), /challenge/);
  await bob.circles.rsvp(seen, 'joined');
  await owner.circles.refresh();
  const on = `30078:${made.author}:daft.fit:circle:${circle.id}:${made.post}`;
  assert.deepEqual(owner.circles.rsvps().get(on).map((a) => [a.by, a.answer]), [['Bob', 'joined']]);

  // edited by its organiser: the same post carries the new version, its answers stay; another challenge is refused
  const issuer = generateSecretKey();
  const v1 = finalizeEvent(buildChallengeTemplate({ ...rules, id: 'fedcba9876543210' }, 1_800_000_000), issuer);
  const own = await owner.circles.post({ circle: circle.id, text: 'Mine', challenge: v1 });
  await bob.circles.refresh();
  bob.circles.takeUpdates();
  const v2 = finalizeEvent(buildChallengeTemplate({ ...rules, id: 'fedcba9876543210', title: 'Hill fortnight' }, 1_800_000_100), issuer);
  await assert.rejects(owner.circles.edit(own, { challenge }), /same challenge/);
  await owner.circles.edit(own, { challenge: v2 });
  await bob.circles.refresh();
  assert.equal(bob.circles.notes().find((n) => n.post === own.post).challenge.id, v2.id);
  assert.deepEqual(bob.circles.takeUpdates().map((n) => n.post), [own.post], 'told it changed');
  assert.deepEqual(owner.circles.rsvps().get(on).map((a) => a.answer), ['joined']);

  // only admins may post challenges: Bob's is refused
  await owner.circles.setRules(circle.id, { challenges: 'admins' });
  await bob.circles.refresh();
  await assert.rejects(bob.circles.post({ circle: circle.id, challenge }), /admins/);
  assert.ok(bob.circles.notes().some((n) => n.type === 'challenge'), "the owner's still shows");
  await w.close();
});

test('a summary from someone else is checked field by field', () => {
  assert.equal(readSharedSummary(null), null);
  assert.equal(readSharedSummary({ startMs: 'x', durationS: 1 }), null);
  assert.equal(readSharedSummary({ startMs: 1e300, durationS: 1 }), null);
  assert.deepEqual(readSharedSummary({ startMs: START, durationS: 60, sport: '"><img>', name: {}, distanceM: '9', avgPowerW: '<b>', tss: 5, extra: 1 }),
    { sport: 'other', name: '', startMs: START, durationS: 60, distanceM: null, elevationGainM: null, tss: 5 });
});

test('comments: everyone in the circle reads them, encrypted on the relay and here; each deletes their own', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob'), eve = w.rider('Eve');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  for (const r of [bob, eve]) { await r.circles.accept(owner.circles.inviteLink(circle.id)); await owner.circles.refresh(); }
  await bob.circles.refresh();
  await eve.circles.refresh();
  await bob.circles.share({ circle: circle.id, rideId: 'r1', ride: rideToShare(RIDE), samples: samples() });
  const of = (r) => [...r.circles.comments().values()].flat();

  await owner.circles.refresh();
  await owner.circles.addComment(owner.circles.rides()[0], '  Strong finish!  ');
  assert.equal(of(owner)[0].text, 'Strong finish!', 'shows at once');
  assert.equal(await bob.circles.refresh(), true);
  await bob.circles.addComment(bob.circles.rides()[0], 'Thanks');
  await owner.circles.refresh();
  assert.deepEqual(of(owner).map((c) => [c.by, c.text]).sort(), [['Ann', 'Strong finish!'], ['Bob', 'Thanks']]);
  assert.equal(await owner.circles.refresh(), false, 'nothing new');
  assert.ok(!JSON.stringify(w.net.wire).includes('Strong finish'), 'a comment readable on the relay');
  assert.ok(!JSON.stringify([...bob.storage.map]).includes('Strong finish'), 'a comment in plain storage');

  // someone taken out still has an old key: what they write now is not shown
  await eve.circles.refresh();
  await owner.circles.remove(circle.id, eve.pk);
  await bob.circles.refresh();
  await eve.circles.addComment(eve.circles.rides()[0], 'Still here');
  await bob.circles.refresh();
  assert.ok(!of(bob).some((c) => c.text === 'Still here'));

  const annsId = of(bob).find((c) => c.by === 'Ann').id;
  await bob.circles.removeComment(annsId);
  assert.equal(of(bob).length, 2, 'not someone else\'s');
  await owner.circles.removeComment(annsId);
  await owner.circles.refresh();
  assert.deepEqual(of(owner).map((c) => c.text), ['Thanks'], 'does not come back');
  await bob.circles.refresh();
  assert.deepEqual(of(bob).map((c) => c.text), ['Thanks']);

  await assert.rejects(owner.circles.takeBack(owner.circles.rides()[0]), /Not your ride/);
  await bob.circles.takeBack(bob.circles.rides()[0]);
  assert.deepEqual(bob.circles.posts(), []);
  await bob.circles.refresh();
  assert.deepEqual(bob.circles.rides(), []);
  await owner.circles.refresh();
  assert.deepEqual(owner.circles.rides(), []);
  assert.deepEqual(of(owner), []);
  await w.close();
});

test('many long comments are kept in pieces', async () => {
  const w = world();
  const ann = w.rider('Ann');
  const circle = await ann.circles.create({ name: 'Crew' });
  await ann.circles.share({ circle: circle.id, rideId: 'r1', ride: rideToShare(RIDE), samples: samples() });
  for (let i = 0; i < 30; i += 1) await ann.circles.addComment(ann.circles.rides()[0], `${i} ${'漢'.repeat(990)}`);
  assert.equal([...ann.circles.comments().values()].flat().length, 30);
  await w.close();
});

test('the newest key counts, whatever order the keys arrive in', async () => {
  const w = world();
  const owner = w.rider('Ann'), bob = w.rider('Bob');
  const circle = await owner.circles.create({ name: 'Crew', mutual: false });
  await bob.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.sync();
  const eve = w.rider('Eve');
  await eve.circles.accept(owner.circles.inviteLink(circle.id));
  await owner.circles.sync();

  // the relay hands Bob one message per check, the latest first
  const query = bob.sharing.query;
  const wraps = (await query([{ kinds: [1059], '#p': [bob.pk] }])).map((x) => ({ x, m: unwrapCircleMessage(x, bob.sk) }))
    .filter(({ m }) => m.msg.t === 'key').sort((a, b) => b.m.msg.at - a.m.msg.at).map(({ x }) => x);
  assert.equal(wraps.length, 2);
  for (const one of wraps) { bob.sharing.query = async () => [one]; await bob.circles.sync(); }
  bob.sharing.query = query;
  assert.equal(bob.circles.get(circle.id).epoch, owner.circles.get(circle.id).epoch);
  assert.equal(bob.circles.get(circle.id).members.length, 3);
  await w.close();
});

test('a busy circle does not push a quiet one\'s rides out; rides kept by the first version still open', async () => {
  const w = world();
  const ann = w.rider('Ann');
  const busy = await ann.circles.create({ name: 'Busy' }), quiet = await ann.circles.create({ name: 'Quiet' });
  await ann.circles.share({ circle: quiet.id, rideId: 'old', ride: rideToShare({ ...RIDE, start: START - 86_400_000 }) });
  for (let i = 0; i < 55; i += 1) await ann.circles.share({ circle: busy.id, rideId: `r${i}`, ride: rideToShare({ ...RIDE, start: START + i * 1000 }) });
  const count = (id) => ann.circles.rides().filter((r) => r.circle === id).length;
  assert.deepEqual([count(busy.id), count(quiet.id)], [50, 1]);
  const kept = ann.circles.rides().slice(0, 3);
  ann.storage.setItem('daftfit:share:circle-rides.v1', sealForSelf(kept, ann.sk));
  assert.deepEqual(ann.circles.rides(), kept);
  await w.close();
});

test('circle wrap/post/comment reject events whose metadata changed even when verifiedSymbol is cached', async () => {
  const { verifyEvent } = await import('nostr-tools/pure');
  const { buildCirclePost, openCirclePost, buildCircleComment, openCircleComment, newCircleId, newEpochId, newEpochKey } = await import('../src/daft-protocol/circles.js');
  const aSk = generateSecretKey(), bSk = generateSecretKey(), bPk = getPublicKey(bSk);
  const cid = newCircleId(), epoch = newEpochId(), key = newEpochKey();
  const keyFor = (c, e) => (c === cid && e === epoch ? key : null);

  const wrap = wrapCircleMessage({ t: 'invite', circle: cid, name: 'Test', code: newCircleId(), mutual: false }, aSk, bPk, 1000);
  assert.equal(verifyEvent(wrap), true);
  assert.equal(unwrapCircleMessage({ ...wrap, created_at: wrap.created_at + 1 }, bSk), null);

  const postId = newCircleId();
  const postEv = finalizeEvent(await buildCirclePost({ circle: cid, post: postId, epoch, key, payload: { v: 1, summary: { sport: 'cycling', name: 'R', startMs: START, durationS: 60, distanceM: 1000, elevationGainM: 0 } }, nowS: 1000 }), aSk);
  assert.equal(verifyEvent(postEv), true);
  assert.ok(await openCirclePost(postEv, keyFor));
  assert.equal(await openCirclePost({ ...postEv, created_at: postEv.created_at + 5 }, keyFor), null);

  const coord = circlePostCoordinate({ circle: cid, post: postId, author: postEv.pubkey });
  const rides = new Map([[coord, { circle: cid, post: postId, author: postEv.pubkey }]]);
  const commEv = finalizeEvent(await buildCircleComment({ ride: { circle: cid, post: postId, author: postEv.pubkey }, epoch, key, text: 'Nice', by: 'A', nowS: 1001 }), aSk);
  assert.equal(verifyEvent(commEv), true);
  assert.ok(await openCircleComment(commEv, rides, keyFor));
  assert.equal(await openCircleComment({ ...commEv, created_at: commEv.created_at + 10 }, rides, keyFor), null);
});

test('inbox durability: transient handle() failure leaves wrap unseen for retry, and unsolicited invites cap at 100', async () => {
  const w = world();
  const owner = w.rider('Owner');
  const bob = w.rider('Bob');

  // Owner with custom failing-then-succeeding onWitness
  let failOnce = true;
  const witnessed = [];
  const ownerCircles = createShareCircles({
    sharing: owner.sharing,
    storage: owner.storage,
    getSecretKey: () => owner.sk,
    getPubkey: () => owner.pk,
    getSettings: owner.posts.getSettings,
    getName: () => 'Owner',
    onWitness: async (m) => {
      if (failOnce) {
        failOnce = false;
        throw new Error('transient disk error');
      }
      witnessed.push(m);
    },
  });

  const circle = await ownerCircles.create({ name: 'Recovery crew', mutual: false });
  await ownerCircles.invite(circle.id, bob.pk);
  await bob.circles.sync();
  await bob.circles.accept(bob.circles.invites()[0]);
  await ownerCircles.sync();
  await bob.circles.sync();

  // Send a witness message via relay directly to owner's inbox
  const coord = `30009:${owner.pk}:daft.fit:challenge:${'a'.repeat(16)}`;
  const sig = 'b'.repeat(128);
  const witnessWrap = wrapCircleMessage(
    { t: 'witness', circle: circle.id, coordinate: coord, proof: '1', sig },
    bob.sk,
    owner.pk,
    Math.floor(Date.now() / 1000)
  );
  await bob.sharing.publishSigned(witnessWrap);

  // First sync fails transiently inside onWitness -> must reject, not mark seen, and not record witness
  await assert.rejects(ownerCircles.sync(), /transient disk error/);
  assert.deepEqual(witnessed, []);

  // Second sync recovers the unmarked wrap and delivers onWitness cleanly
  const recoveredCount = await ownerCircles.sync();
  assert.equal(recoveredCount, 1);
  assert.equal(witnessed.length, 1);
  assert.equal(witnessed[0].sig, sig);

  // Flooding 120 unsolicited invites caps stored invites at 100, keeping newest
  const victim = w.rider('Victim');
  const relayEvents = w.net.stored.get(RELAY) ?? [];
  for (let i = 0; i < 120; i++) {
    const strangerSk = generateSecretKey();
    const wrap = wrapCircleMessage(
      { t: 'invite', circle: i.toString(16).padStart(32, '0'), name: `Spam ${i}`, code: 'c'.repeat(32), mutual: true },
      strangerSk,
      victim.pk,
      1000 + i
    );
    relayEvents.push(wrap);
  }
  w.net.stored.set(RELAY, relayEvents);
  await victim.circles.sync();
  const kept = victim.circles.invites();
  assert.equal(kept.length, 100);
  assert.equal(kept[0].name, 'Spam 20');
  assert.equal(kept[99].name, 'Spam 119');
  await w.close();
});

test('circle key and encrypted-piece memoization invalidates on writes and rider switches', async () => {
  const w = world();
  const alice = w.rider('Alice');
  let activeStorage = alice.storage;
  let activeSk = alice.sk;
  let activePk = alice.pk;
  let getsForKeys = 0;
  const wrappedStorage = {
    getItem: (k) => { if (k.startsWith('daftfit:share:circle-keys.v1:')) getsForKeys++; return activeStorage.getItem(k); },
    setItem: (k, v) => activeStorage.setItem(k, v),
    removeItem: (k) => activeStorage.removeItem?.(k),
  };
  const circles = createShareCircles({
    sharing: alice.sharing,
    storage: wrappedStorage,
    getSecretKey: () => activeSk,
    getPubkey: () => activePk,
    getSettings: alice.posts.getSettings,
    getName: () => 'Alice',
  });

  const c1 = await circles.create({ name: 'Memo crew', mutual: false });
  const inv1 = circles.inviteLink(c1.id);
  const before = getsForKeys;
  // Repeated reads still check storage raw value, and return correct result without corruption
  for (let i = 0; i < 10; i++) assert.equal(circles.inviteLink(c1.id).code, inv1.code);
  assert.ok(getsForKeys >= before + 10);

  // Switch active rider/storage behind the same instance -> must invalidate memoized keys & pieces cleanly
  const bob = w.rider('Bob');
  activeStorage = bob.storage;
  activeSk = bob.sk;
  activePk = bob.pk;
  assert.deepEqual(circles.list(), []);
  assert.deepEqual(circles.rides(), []);
  const c2 = await circles.create({ name: 'Bob crew', mutual: false });
  assert.notEqual(circles.inviteLink(c2.id).code, inv1.code);
  assert.deepEqual(circles.list().map((c) => c.name), ['Bob crew']);

  // Switching back to Alice restores Alice's invite code and list immediately
  activeStorage = alice.storage;
  activeSk = alice.sk;
  activePk = alice.pk;
  assert.equal(circles.inviteLink(c1.id).code, inv1.code);
  assert.deepEqual(circles.list().map((c) => c.name), ['Memo crew']);
  await w.close();
});


test('circle rules: live updates are normal unless the owner asks for coach', async () => {
  const { readCircleRules } = await import('../src/daft-protocol/circles.js');
  assert.equal(readCircleRules({}).live, undefined);
  assert.equal(readCircleRules({ live: 'coach' }).live, 'coach');
  assert.equal(readCircleRules({ live: 'turbo' }).live, undefined);
});
