// @ts-check
//
// Training circles (Phase 9 Batch 3): create one, invite, approve, share
// encrypted rides, remove or leave, read the circle's posts.
//
// The owner runs the circle: only they invite, approve, remove and hand out
// keys. With "Require mutual approval" on (the default) someone who accepts
// an invite waits until the owner approves; off, accepting is enough. Every
// change of members makes a new epoch key.
//
// Circle records (names, members, status) carry no keys. Epoch keys and
// invite codes are kept per circle, encrypted to the rider themselves
// (circles.ts sealForSelf), and never logged or synced.
//
// Mutual follows: each rider has one hidden circle (hidden: 'mutual') whose
// members are the riders they follow who follow them back. Follow and unfollow
// notices travel gift-wrapped (NIP-59), so relays never see who follows whom.
// reconcile() makes the circle match (follows ∩ followers) and rotates its key
// only when that set changes. A key goes to each mutual with only [owner, them]
// as members, so mutuals never learn of each other. The hidden circle never
// shows in all(), and invites, admins, rules, removing and leaving refuse it.
// See docs/superpowers/spec-following-feed.md.
//

import { bytesToHex } from '@noble/hashes/utils.js';
import { sha256 } from '@noble/hashes/sha2.js';
import {
  CIRCLE_COMMENT_KIND,
  CIRCLE_REACTIONS,
  CIRCLE_COMMENT_MAX,
  CIRCLE_MAX_MEMBERS,
  CIRCLE_NOTE_MAX,
  CIRCLE_PHOTO_MAX_BYTES,
  CIRCLE_PHOTOS_MAX,
  CIRCLE_PROFILE_POST,
  CIRCLE_AVATAR_MAX_BYTES,
  readCircleProfile,
  CIRCLE_ROUTE_MAX_BYTES,
  GIFT_WRAP_KIND,
  buildCircleComment,
  buildCirclePost,
  circlePostCoordinate,
  decryptFile,
  defaultCircleRules,
  encryptFile,
  newCircleId,
  newEpochId,
  newEpochKey,
  openCircleComment,
  openCirclePost,
  openForSelf,
  readCircleNote,
  readCirclePostFile,
  readCirclePhotos,
  readMentions,
  readCircleRules,
  sealForSelf,
  unwrapCircleMessage,
  wrapCircleMessage,
} from '../daft-protocol/circles.js';
import { parseChallenge } from '../daft-protocol/challenges.js';
import { CIRCLE_POST_KIND } from '../daft-protocol/share-endpoints.js';
import { readSharedSummary, redactForShare, shareSwitches } from '../daft-protocol/share-privacy.js';
import { assertNoSecrets } from '../daft-protocol/device-sync.js';
import { withTabLock } from '../storage/tab-lock.js';
import { redactedFit } from './share-posts.js';

/** @typedef {import('../daft-protocol/circles.js').CircleMessage} CircleMessage */
/** @typedef {import('../daft-protocol/share-privacy.js').CategorySwitches} CategorySwitches */
/** @typedef {'pending' | 'member' | 'removed' | 'left'} MemberStatus */
/** @typedef {{pubkey: string, status: MemberStatus, at: number}} Member */
/**
 * @typedef {{
 *   id: string, name: string, owner: string, role: 'owner' | 'member',
 *   status: 'joining' | 'active' | 'removed' | 'left',
 *   mutual: boolean, members: Member[], epoch: string | null,
 *   categories: CategorySwitches | null, createdAt: number,
 *   epochAt?: number,
 *   admins?: string[], rules?: import('../daft-protocol/circles.js').CircleRules, rulesAt?: number,
 *   hidden?: 'mutual',
 * }} Circle admins: besides the owner, who is always one; hidden: a mutual-follows circle, never shown as a circle
 */
/** @typedef {{epochs: Record<string, string>, order: string[], code: string | null}} CircleKeys */
/** @typedef {{circle: string, owner: string, name: string, code: string, mutual: boolean}} CircleInvite */
/** @typedef {{circle: string, post: string, author: string, by: string, eventId: string, createdAt: number, summary: import('../daft-protocol/share-privacy.js').SharedSummary, file: {sha256: string, key: string} | null, photos?: import('../daft-protocol/circles.js').ReadPhoto[]}} CircleRide */
/** @typedef {{id: string, on: string, author: string, by: string, createdAt: number, text: string, rsvp?: 'going' | 'no' | 'joined', react?: import('../daft-protocol/circles.js').CircleReact, mentions?: string[]}} CircleComment on: the ride's coordinate; rsvp: an answer to a group ride or a challenge, without text; react: a reaction, without text */
/** @typedef {import('../daft-protocol/circles.js').ReadNote & {circle: string, post: string, author: string, by: string, eventId: string, createdAt: number}} CircleNote a post that isn't a ride: also a group ride */
/** @typedef {{getItem: (k: string) => string | null, setItem: (k: string, v: string) => void, removeItem?: (k: string) => void}} KV */

const CIRCLES_KEY = 'daftfit:share:circles.v1';
const INVITES_KEY = 'daftfit:share:circle-invites.v1';
const POSTS_KEY = 'daftfit:share:circle-posts.v1';
const INBOX_KEY = 'daftfit:share:circle-inbox.v1';
const KEYS_PREFIX = 'daftfit:share:circle-keys.v1:';
// the circles' rides last seen, encrypted to the rider themselves like the keys
const RIDES_KEY = 'daftfit:share:circle-rides.v1';
// per circle: a busy one doesn't push out a quiet one
const RIDES_MAX = 50;
// NIP-44 encrypts at most 65535 bytes
const SEAL_MAX_BYTES = 60_000;
// the comments on those rides, encrypted the same way
const COMMENTS_KEY = 'daftfit:share:circle-comments.v1';
const COMMENTS_MAX = 300;
const NOTES_KEY = 'daftfit:share:circle-notes.v1';
// posts of others that changed since the rider last opened them (coordinates, sealed)
const UPDATED_KEY = 'daftfit:share:circle-updated.v1';
// posts where others named the rider (in the post or a comment on it), until opened (coordinates, sealed)
const MENTIONED_KEY = 'daftfit:share:circle-mentioned.v1';
// members' profile photos (sealed: they hold file keys), and what this rider last put in each circle
const PROFILES_KEY = 'daftfit:share:circle-profiles.v1';
// who told the rider they follow them: {pubkey: {circle, at, on}}
const FOLLOWERS_KEY = 'daftfit:share:followers.v1';
// the rider's hidden mutual circle (the same id on every device: follows.js)
const MUTUAL_KEY = 'daftfit:share:mutual-circle.v1';
const MUTUALS_MAX = 1000;
const MY_PROFILE_KEY = 'daftfit:share:circle-profile-mine.v1';
// per circle, like rides
const NOTES_MAX = 50;
const NAME_MAX = 40;
const OLD_PLAIN_KEYS = ['daftfit:nostr:epochs.v1', 'daftfit:nostr:grants.v1'];
const MAX_EPOCHS = 300;
const SEEN_MAX = 1000;
const MAX_INVITES = 100;
// gift wraps carry a created_at up to two days in the past (NIP-59)
const WRAP_SKEW_S = 2 * 86_400 + 600;
const HEX64 = /^[0-9a-f]{64}$/;
const HEX32 = /^[0-9a-f]{32}$/;

/**
 * @param {{
 *   sharing: ReturnType<typeof import('./sharing.js').createSharingController>,
 *   storage: KV,
 *   getSecretKey: () => Uint8Array | null,
 *   getPubkey: () => string,
 *   getSettings: () => import('../daft-protocol/share-privacy.js').ShareSettings,
 *   getName?: () => string,
 *   getFollows?: () => string[],
 *   now?: () => number,
 *   onWitness?: (m: {circle: string, from: string, coordinate: string, proof: string, sig: string}) => Promise<void>,
 * }} options
 */
export function createShareCircles({ sharing, storage, getSecretKey, getPubkey, getSettings, getName = () => '', getFollows = () => [], now = Date.now, onWitness = async () => {} }) {
  const nowS = () => Math.floor(now() / 1000);
  // keys from the old followers code were stored unsealed: gone (Phase 9 decision 6)
  for (const k of OLD_PLAIN_KEYS) storage.removeItem?.(k);

  const KEYS_CACHE_MAX = 200;
  const PIECES_CACHE_MAX = 64;
  /** @type {Map<string, {raw: string, pk: string, val: CircleKeys}>} */
  const keysCache = new Map();
  /** @type {Map<string, {raw: string, pk: string, val: any[]}>} */
  const piecesCache = new Map();

  /** @template V @param {Map<string, V>} map @param {string} key @param {V} val @param {number} max */
  function setBounded(map, key, val, max) {
    if (map.has(key)) map.delete(key);
    else if (map.size >= max) {
      const oldest = map.keys().next().value;
      if (oldest !== undefined) map.delete(oldest);
    }
    map.set(key, val);
  }

  function currentPk() {
    try { return getPubkey() || ''; } catch { return ''; }
  }

  /** @param {CircleKeys} k @returns {CircleKeys} */
  const cloneKeys = (k) => ({ epochs: { ...(k.epochs ?? {}) }, order: [...(k.order ?? [])], code: k.code ?? null });

  function sk() {
    const key = getSecretKey();
    if (!key) throw new Error('This device has no rider key: use circles from your phone');
    return key;
  }

  /** @param {string} key @param {any} fallback */
  function read(key, fallback) {
    try { return JSON.parse(storage.getItem(key) ?? 'null') ?? fallback; } catch { return fallback; }
  }
  /** @param {string} key @param {unknown} value */
  function write(key, value) {
    assertNoSecrets(value);
    storage.setItem(key, JSON.stringify(value));
  }

  /** @returns {Circle[]} */
  const all = () => (Array.isArray(read(CIRCLES_KEY, [])) ? read(CIRCLES_KEY, []) : []);
  /** The circles the rider sees and manages: never the hidden mutual one. @returns {Circle[]} */
  const list = () => all().filter((c) => !c.hidden);
  /** @param {string} id */
  function manageable(id) {
    const c = get(id);
    if (c?.hidden) throw new Error('Not a circle you manage');
    return c;
  }
  /** @param {string} id */
  const get = (id) => all().find((c) => c.id === id) ?? null;
  /** @param {Circle} circle */
  function save(circle) {
    write(CIRCLES_KEY, [...all().filter((c) => c.id !== circle.id), circle]);
    return circle;
  }

  /** @param {string} id @returns {CircleKeys} */
  function keysOf(id) {
    const raw = storage.getItem(KEYS_PREFIX + id);
    if (!raw) { keysCache.delete(id); return { epochs: {}, order: [], code: null }; }
    const pk = currentPk();
    const hit = keysCache.get(id);
    if (hit && hit.raw === raw && hit.pk === pk) return cloneKeys(hit.val);
    try {
      const opened = cloneKeys(openForSelf(raw, sk()));
      setBounded(keysCache, id, { raw, pk, val: opened }, KEYS_CACHE_MAX);
      return cloneKeys(opened);
    } catch { return { epochs: {}, order: [], code: null }; }
  }
  /** @param {string} id @param {CircleKeys} keys */
  function saveKeys(id, keys) {
    while (keys.order.length > MAX_EPOCHS) delete keys.epochs[/** @type {string} */ (keys.order.shift())];
    const clean = cloneKeys(keys);
    const sealed = sealForSelf(clean, sk());
    storage.setItem(KEYS_PREFIX + id, sealed);
    setBounded(keysCache, id, { raw: sealed, pk: currentPk(), val: clean }, KEYS_CACHE_MAX);
  }
  /** @param {string} circle @param {string} epoch */
  const keyFor = (circle, epoch) => keysOf(circle).epochs[epoch] ?? null;

  /**
   * Phase 9c: an active circle's current epoch, its key and who is in it now,
   * for the live beacon; null without a current key.
   * @param {string} id
   * @returns {{circle: string, epoch: string, key: string, members: string[], coach: boolean} | null}
   */
  function liveKeyOf(id) {
    const c = get(id);
    if (!c || c.status !== 'active' || !c.epoch) return null;
    const key = keyFor(c.id, c.epoch);
    if (!key) return null;
    const members = [...new Set([c.owner, ...c.members.filter((m) => m.status === 'member').map((m) => m.pubkey)])];
    return { circle: c.id, epoch: c.epoch, key, members, coach: rulesOf(c).live === 'coach' };
  }

  /** Every active circle's live key, for following their beacons. */
  const liveKeys = () => list().map((c) => liveKeyOf(c.id)).filter((k) => k !== null);

  /** @param {CircleMessage} msg @param {string} to */
  async function send(msg, to) {
    if (to === getPubkey()) return;
    await sharing.publishSigned(wrapCircleMessage(msg, sk(), to, nowS()));
  }

  /** @param {Circle} c */
  const activeMembers = (c) => c.members.filter((m) => m.status === 'member').map((m) => m.pubkey);

  /** New epoch key, sent to every member (owner only). @param {Circle} circle */
  async function rotate(circle) {
    const epoch = newEpochId();
    const key = newEpochKey();
    const keys = keysOf(circle.id);
    keys.epochs[epoch] = key;
    keys.order.push(epoch);
    saveKeys(circle.id, keys);
    // later than the one before, also when the clock was set back
    const at = Math.max(now(), (circle.epochAt ?? 0) + 1);
    save({ ...circle, epoch, epochAt: at });
    const members = activeMembers(circle);
    const admins = adminsOf(circle).filter((a) => a !== circle.owner);
    // a mutual circle's key names only the owner and that one rider: mutuals never learn of each other
    for (const m of members) await send({ t: 'key', circle: circle.id, name: circle.name, epoch, key, members: circle.hidden ? [circle.owner, m] : members, at, admins, rules: rulesOf(circle) }, m);
    return epoch;
  }

  /** @param {Circle} c */
  const rulesOf = (c) => readCircleRules(c.rules ?? defaultCircleRules());
  /** The owner and the admins they chose, while members. @param {Circle} c */
  const adminsOf = (c) => [c.owner, ...(c.admins ?? []).filter((a) => a !== c.owner && c.members.some((m) => m.pubkey === a && m.status === 'member'))];

  /**
   * Whether a rider may post this in a circle: announcements, group rides,
   * challenges. Checked by every member's app when a post arrives.
   * @param {string} id @param {string} pubkey @param {keyof import('../daft-protocol/circles.js').CircleRules} what
   */
  function may(id, pubkey, what) {
    const c = get(id);
    if (!c || !c.members.some((m) => m.pubkey === pubkey && m.status === 'member')) return false;
    return rulesOf(c)[what] === 'all' || adminsOf(c).includes(pubkey);
  }

  /** Owner: sends admins and rules to every member; no new key. @param {Circle} c */
  async function sendRules(c) {
    const at = Math.max(now(), (c.rulesAt ?? 0) + 1);
    const saved = save({ ...c, rulesAt: at });
    const admins = adminsOf(saved).filter((a) => a !== c.owner);
    for (const m of activeMembers(saved)) await send({ t: 'rules', circle: c.id, admins, rules: rulesOf(saved), at }, m);
    return saved;
  }

  /** Owner: makes a member an admin, or not. @param {string} id @param {string} pubkey @param {boolean} on */
  async function setAdmin(id, pubkey, on) {
    const c = manageable(id);
    if (!c || c.role !== 'owner') throw new Error('Only the circle owner can choose admins');
    if (pubkey === c.owner) return c;
    if (on && !c.members.some((m) => m.pubkey === pubkey && m.status === 'member')) throw new Error('Not a member of this circle');
    const admins = (c.admins ?? []).filter((a) => a !== pubkey);
    return sendRules({ ...c, admins: on ? [...admins, pubkey] : admins });
  }

  /** Owner: who may post what. @param {string} id @param {Partial<import('../daft-protocol/circles.js').CircleRules>} patch */
  async function setRules(id, patch) {
    const c = manageable(id);
    if (!c || c.role !== 'owner') throw new Error('Only the circle owner can change this');
    return sendRules({ ...c, rules: readCircleRules({ ...rulesOf(c), ...patch }) });
  }

  /**
   * @param {{name: string, mutual?: boolean}} args
   */
  async function create({ name, mutual = true }) {
    const me = getPubkey();
    const circle = save({
      id: newCircleId(), name: String(name).trim().slice(0, 60) || 'Training circle', owner: me, role: 'owner',
      status: 'active', mutual, members: [{ pubkey: me, status: 'member', at: now() }], epoch: null,
      categories: null, createdAt: now(),
    });
    const keys = keysOf(circle.id);
    keys.code = bytesToHex(globalThis.crypto.getRandomValues(new Uint8Array(16)));
    saveKeys(circle.id, keys);
    await rotate(circle);
    return /** @type {Circle} */ (get(circle.id));
  }

  /** What an invite link or QR carries (Batch 4 draws it). Owner only. @param {string} id @returns {CircleInvite} */
  function inviteLink(id) {
    const c = manageable(id);
    if (!c || c.role !== 'owner') throw new Error('Only the circle owner can invite');
    const code = keysOf(id).code;
    if (!code) throw new Error('Circle has no invite code');
    return { circle: c.id, owner: c.owner, name: c.name, code, mutual: c.mutual };
  }

  /** Sends an invite straight to one rider. @param {string} id @param {string} pubkey */
  async function invite(id, pubkey) {
    if (!HEX64.test(pubkey)) throw new Error('Not a rider key');
    const link = inviteLink(id);
    await send({ t: 'invite', circle: link.circle, name: link.name, code: link.code, mutual: link.mutual }, pubkey);
  }

  /** @returns {CircleInvite[]} invites received and not yet answered */
  const invites = () => read(INVITES_KEY, []);

  /** Accepts an invite (from a link or one received). @param {CircleInvite} inv */
  async function accept(inv) {
    if (!HEX64.test(inv?.owner) || !/^[0-9a-f]{32}$/.test(inv?.circle) || !/^[0-9a-f]{32}$/.test(inv?.code)) throw new Error('Not a circle invite');
    manageable(inv.circle);
    if (get(inv.circle)?.status === 'active') return get(inv.circle);
    const circle = save({
      id: inv.circle, name: String(inv.name ?? '').slice(0, 60), owner: inv.owner, role: 'member', status: 'joining',
      mutual: Boolean(inv.mutual), members: [], epoch: null, categories: null, createdAt: now(),
    });
    write(INVITES_KEY, invites().filter((i) => i.circle !== inv.circle));
    await send({ t: 'accept', circle: inv.circle, code: inv.code }, inv.owner);
    return circle;
  }

  /** @param {string} circle */
  function decline(circle) {
    write(INVITES_KEY, invites().filter((i) => i.circle !== circle));
  }

  /** Owner: lets a pending rider in. @param {string} id @param {string} pubkey */
  async function approve(id, pubkey) {
    const c = manageable(id);
    if (!c || c.role !== 'owner') throw new Error('Only the circle owner can approve');
    const m = c.members.find((x) => x.pubkey === pubkey && x.status === 'pending');
    if (!m) throw new Error('Nobody waiting with that key');
    if (activeMembers(c).length >= CIRCLE_MAX_MEMBERS) throw new Error('The circle is full');
    m.status = 'member';
    m.at = now();
    await rotate(save(c));
  }

  /** Owner: takes a rider out; the next key leaves them out. @param {string} id @param {string} pubkey */
  async function remove(id, pubkey) {
    const c = manageable(id);
    if (!c || c.role !== 'owner') throw new Error('Only the circle owner can remove');
    const m = c.members.find((x) => x.pubkey === pubkey && x.status !== 'removed');
    if (!m || pubkey === c.owner) return;
    const was = m.status;
    m.status = 'removed';
    m.at = now();
    save(c);
    if (was === 'member') {
      await send({ t: 'removed', circle: id }, pubkey);
      await rotate(c);
    }
  }

  /** Member: leaves; the owner makes a new key without them. @param {string} id */
  async function leave(id) {
    const c = manageable(id);
    if (!c || c.role !== 'member') throw new Error('Only a member can leave');
    save({ ...c, status: 'left' });
    await send({ t: 'leave', circle: id }, c.owner);
  }

  /** What a circle gets: its own switches, else those of the share settings. @param {{categories?: unknown}} c */
  function categoriesOf(c) {
    // the hidden mutual circle has its own column in the share settings
    const base = /** @type {any} */ (c).hidden ? getSettings().categories.mutual : getSettings().categories.circle;
    return c.categories ? shareSwitches(c.categories, base) : base;
  }

  /** Per-circle category switches; null goes back to the share settings. @param {string} id @param {Partial<CategorySwitches> & {powerHr?: boolean} | null} cats */
  function setCategories(id, cats) {
    const c = get(id);
    if (!c) throw new Error('No such circle');
    const next = cats ? shareSwitches(cats, categoriesOf(c)) : null;
    return save({ ...c, categories: next });
  }

  // --- mutual follows ---------------------------------------------------------

  /** Who told the rider they follow them. @returns {Record<string, {circle: string, at: number, on: boolean}>} */
  function followers() {
    const v = read(FOLLOWERS_KEY, {});
    return v && typeof v === 'object' && !Array.isArray(v) ? v : {};
  }
  /** @param {Record<string, {circle: string, at: number, on: boolean}>} f */
  function saveFollowers(f) {
    const entries = Object.entries(f).sort((a, b) => b[1].at - a[1].at).slice(0, MUTUALS_MAX);
    write(FOLLOWERS_KEY, Object.fromEntries(entries));
  }

  /** The rider's hidden mutual circle id, made once. */
  function mutualId() {
    let id = storage.getItem(MUTUAL_KEY) ?? '';
    if (!HEX32.test(id)) { id = newCircleId(); storage.setItem(MUTUAL_KEY, id); }
    return id;
  }
  /** The rider's hidden mutual circle, made when first needed. @returns {Circle} */
  function mutualCircle() {
    const id = mutualId();
    const c = get(id);
    if (c && c.role === 'owner') return c;
    const me = getPubkey();
    return save({ id, name: '', owner: me, role: 'owner', status: 'active', hidden: 'mutual', mutual: false,
      members: [{ pubkey: me, status: 'member', at: now() }], epoch: null, categories: null, createdAt: now() });
  }

  /** @param {string} pubkey */
  const isMutual = (pubkey) => getFollows().includes(pubkey) && followers()[pubkey]?.on === true;
  /** Riders the rider follows who follow them back. */
  const mutuals = () => [...new Set(getFollows())].filter(isMutual).slice(0, MUTUALS_MAX);

  /**
   * Makes the hidden circle hold exactly the mutual follows. A new key only when
   * that set changed (or this device has no key yet): a one-way follow or
   * unfollow changes nothing. A notice that never comes only leaves the set as
   * it was. Callers hold the circles lock (readInbox does; the public ones take it).
   */
  async function reconcile() {
    const c = mutualCircle();
    const me = getPubkey();
    const want = mutuals();
    const have = activeMembers(c).filter((p) => p !== me);
    const same = want.length === have.length && want.every((p) => have.includes(p));
    if (same && c.epoch && keyFor(c.id, c.epoch)) return false;
    const was = new Map(c.members.map((m) => [m.pubkey, m]));
    const keep = (/** @type {string} */ p) => (was.get(p)?.status === 'member' ? /** @type {Member} */ (was.get(p)) : { pubkey: p, status: /** @type {MemberStatus} */ ('member'), at: now() });
    await rotate(save({ ...c, members: [keep(me), ...want.map(keep)] }));
    return true;
  }
  /** @template T @param {() => Promise<T>} fn */
  const locked = (fn) => withTabLock('daft:circles', fn);
  const reconcileMutual = () => locked(reconcile);

  /** The rider started following someone: tell them privately, and update the mutual circle. @param {string} pubkey */
  function followed(pubkey) {
    if (!HEX64.test(pubkey) || pubkey === getPubkey()) throw new Error('Not a rider key');
    return locked(async () => {
      // their hidden circle, left when the rider unfollowed before: its next key is welcome again
      const theirs = get(followers()[pubkey]?.circle ?? '');
      if (theirs?.hidden && theirs.owner === pubkey && theirs.status !== 'active') save({ ...theirs, status: 'joining' });
      await send({ t: 'follow', circle: mutualId(), at: now() }, pubkey);
      return reconcile();
    });
  }

  /** The rider stopped following someone: tell them privately; a new key leaves them out at once. @param {string} pubkey */
  function unfollowed(pubkey) {
    if (!HEX64.test(pubkey)) throw new Error('Not a rider key');
    return locked(async () => {
      const theirs = get(followers()[pubkey]?.circle ?? '');
      if (theirs?.hidden && theirs.owner === pubkey) save({ ...theirs, status: 'left' });
      await send({ t: 'unfollow', circle: mutualId(), at: now() }, pubkey);
      return reconcile();
    });
  }

  /** Followers from the rider's private list (another device): the newest per rider counts. @param {Record<string, {circle: string, at: number, on: boolean}>} theirs */
  function mergeFollowers(theirs) {
    return locked(async () => {
      const f = followers();
      let changed = false;
      for (const [pk, x] of Object.entries(theirs ?? {})) {
        if (!HEX64.test(pk) || (f[pk]?.at ?? 0) >= x.at) continue;
        f[pk] = x;
        changed = true;
      }
      if (changed) saveFollowers(f);
      return changed;
    });
  }

  /** Takes on the mutual circle id another device made first, so followers' notices keep pointing at it. @param {string} id */
  function adoptMutual(id) {
    if (!HEX32.test(id) || id === storage.getItem(MUTUAL_KEY)) return Promise.resolve(false);
    return locked(async () => {
      const old = storage.getItem(MUTUAL_KEY);
      write(CIRCLES_KEY, all().filter((c) => !(c.id === old && c.hidden && c.role === 'owner')));
      storage.setItem(MUTUAL_KEY, id);
      return true;
    });
  }

  /** @param {string} wrapId */
  function seen(wrapId) {
    const inbox = read(INBOX_KEY, { seen: [], since: 0 });
    return inbox.seen.includes(wrapId);
  }

  /** @param {{from: string, msg: CircleMessage, sentAt: number}} m */
  async function handle({ from, msg, sentAt }) {
    let c = get(msg.circle);
    // a hidden mutual circle only takes keys; invites, rules, leaving and the like are refused
    if (c?.hidden && msg.t !== 'key' && msg.t !== 'follow' && msg.t !== 'unfollow') return;
    switch (msg.t) {
      case 'follow':
      case 'unfollow': {
        if (from === getPubkey()) return;
        const f = followers();
        // the newest counts, whatever order they arrive in
        if ((f[from]?.at ?? 0) >= msg.at) return;
        const before = f[from];
        f[from] = { circle: msg.circle, at: msg.at, on: msg.t === 'follow' };
        saveFollowers(f);
        // they stopped following, or moved to another circle id: their old mutual circle is done
        for (const id of new Set([before?.circle, msg.t === 'unfollow' ? msg.circle : null])) {
          const theirs = id ? get(id) : null;
          if (theirs?.hidden && theirs.owner === from && (msg.t === 'unfollow' || id !== msg.circle)) save({ ...theirs, status: 'removed' });
        }
        await reconcile();
        return;
      }
      case 'invite':
        if (c?.status === 'active') return;
        write(INVITES_KEY, [...invites().filter((i) => i.circle !== msg.circle),
          { circle: msg.circle, owner: from, name: msg.name, code: msg.code, mutual: msg.mutual }].slice(-MAX_INVITES));
        return;
      case 'accept': {
        if (!c || c.role !== 'owner' || keysOf(c.id).code !== msg.code) return;
        const known = c.members.find((m) => m.pubkey === from);
        if (known && known.status !== 'left') return;   // removed stays out; pending or member: nothing new
        c.members = [...c.members.filter((m) => m.pubkey !== from), { pubkey: from, status: 'pending', at: now() }];
        save(c);
        if (!c.mutual) await approve(c.id, from);
        return;
      }
      case 'key': {
        // the first key of a mutual's hidden circle: only from someone the rider follows who said this is theirs
        if (!c) {
          const f = followers()[from];
          if (f?.on && f.circle === msg.circle && getFollows().includes(from)) {
            c = save({ id: msg.circle, name: '', owner: from, role: 'member', status: 'joining', hidden: 'mutual', mutual: false,
              members: [], epoch: null, categories: null, createdAt: now() });
          }
        }
        if (!c || c.role !== 'member' || from !== c.owner || c.status === 'left') return;
        if (!msg.members.includes(getPubkey())) return;
        const keys = keysOf(c.id);
        if (!keys.epochs[msg.epoch]) { keys.epochs[msg.epoch] = msg.key; keys.order.push(msg.epoch); saveKeys(c.id, keys); }
        // an older key that came late only opens what was written with it
        const at = msg.at ?? sentAt * 1000;
        if (at < (c.epochAt ?? 0)) return;
        const rules = msg.rules && at >= (c.rulesAt ?? 0) ? { admins: msg.admins ?? [], rules: msg.rules, rulesAt: at } : {};
        save({ ...c, name: msg.name || c.name, status: 'active', epoch: msg.epoch, epochAt: at, ...rules,
          members: msg.members.map((p) => ({ pubkey: p, status: /** @type {MemberStatus} */ ('member'), at: now() })) });
        return;
      }
      case 'rules':
        // the newest counts, whatever order they arrive in
        if (c && c.role === 'member' && from === c.owner && msg.at >= (c.rulesAt ?? 0)) save({ ...c, admins: msg.admins, rules: msg.rules, rulesAt: msg.at });
        return;
      case 'leave': {
        if (!c || c.role !== 'owner') return;
        const m = c.members.find((x) => x.pubkey === from && x.status !== 'removed');
        if (!m) return;
        const was = m.status;
        m.status = 'left';
        m.at = now();
        save(c);
        if (was === 'member') await rotate(c);
        return;
      }
      case 'removed':
        if (c && c.role === 'member' && from === c.owner) save({ ...c, status: 'removed', epochAt: Math.max(c.epochAt ?? 0, sentAt * 1000) + 1 });
        return;
      case 'witness':
        // only from someone in that circle with the rider, now
        if (c && c.status === 'active' && c.members.some((m) => m.pubkey === from && m.status === 'member')) {
          await onWitness({ circle: msg.circle, from, coordinate: msg.coordinate, proof: msg.proof, sig: msg.sig });
        }
        return;
    }
  }

  /**
   * Reads new gift wraps addressed to the rider and acts on them: invites,
   * accepts, keys, leaving, removal.
   * @returns {Promise<number>} how many were new
   */
  function sync() {
    // one at a time: the app, Feed and Circles may all ask at once
    syncing ??= readInbox().finally(() => { syncing = null; });
    return syncing;
  }
  /** @type {Promise<number> | null} */
  let syncing = null;

  async function readInbox() {
    const me = getPubkey();
    const inbox = read(INBOX_KEY, { seen: [], since: 0 });
    const since = Math.max(0, inbox.since - WRAP_SKEW_S);
    const wraps = await sharing.query([{ kinds: [GIFT_WRAP_KIND], '#p': [me], since }]);
    let fresh = 0;
    // in the order they were sent: a wrap's own time is random (NIP-59)
    const news = wraps.filter((w) => !seen(w.id)).map((w) => ({ w, opened: unwrapCircleMessage(w, sk()) }))
      .sort((a, b) => (a.opened?.sentAt ?? 0) - (b.opened?.sentAt ?? 0));
    for (const { w, opened } of news) {
      await withTabLock('daft:circles', async () => {
        if (seen(w.id)) return;
        if (opened) {
          await handle(opened);
          fresh += 1;
        }
        const box = read(INBOX_KEY, { seen: [], since: 0 });
        box.seen = [...box.seen, w.id].slice(-SEEN_MAX);
        write(INBOX_KEY, box);
      });
    }
    // only once a relay sent something: offline, the next check must not skip ahead
    if (wraps.length > 0) {
      await withTabLock('daft:circles', async () => {
        const box = read(INBOX_KEY, { seen: [], since: 0 });
        write(INBOX_KEY, { ...box, since: Math.max(box.since ?? 0, nowS()) });
      });
    }
    return fresh;
  }

  /** @returns {{rideId: string, circle: string, post: string, eventId: string, fileSha256: string | null}[]} */
  const posts = () => read(POSTS_KEY, []);

  /**
   * Shares a ride with a circle: redacted with the circle's switches,
   * encrypted with the current epoch key, the .fit encrypted once.
   * A claim (Phase 9b) lets members witness the award; the workout and FTP
   * go into the file so they can re-grade it.
   * @param {{circle: string, rideId: string, ride: import('../daft-protocol/share-privacy.js').RideToShare, samples?: import('../daft-protocol/share-privacy.js').SampleToShare[], withFile?: boolean,
   *   claim?: {coordinate: string, proof: string}, workout?: any, ftp?: number, categories?: Partial<CategorySwitches>,
   *   photos?: Array<{bytes: Uint8Array, w: number, h: number}>}} args photos: replace the ride's (none given: keep them)
   */
  async function share({ circle, rideId, ride, samples = [], withFile = false, claim, workout, ftp, categories, photos }) {
    // categories: for this ride only, over the circle's
    const c = get(circle);
    if (!c || c.status !== 'active' || !c.epoch) throw new Error('Not an active member of this circle');
    const settings = getSettings();
    const cats = categories ? shareSwitches(categories, categoriesOf(c)) : categoriesOf(c);
    const redacted = redactForShare(ride, samples, 'circle', { ...settings, categories: { ...settings.categories, circle: cats } });
    if (!redacted) throw new Error('Nothing to share');
    const key = keyFor(c.id, c.epoch);
    if (!key) throw new Error('No key for this circle yet');
    let file = null;
    if (withFile && redacted.samples.length > 0) {
      // the workout with laps on, the FTP with thresholds on; both with a claim, so members can re-grade it
      const sealed = await encryptFile(redactedFit(redacted, { workout: claim || cats.laps ? workout : undefined, ftp: claim || cats.thresholds ? ftp : undefined }));
      const [stored] = await sharing.uploadBlob(sealed.data);
      file = { url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key };
    }
    const before = posts().find((p) => p.circle === circle && p.rideId === rideId);
    const post = before?.post ?? bytesToHex(globalThis.crypto.getRandomValues(new Uint8Array(16)));
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    // photos: new ones replace the ride's; none given keeps those it was shared with
    const had = rides().find((r) => r.post === post && r.author === getPubkey())?.photos ?? [];
    const pics = photos ? await uploadPhotos(photos) : had;
    const template = await buildCirclePost({ circle, post, epoch: c.epoch, key, payload: { v: 1, summary: redacted.summary, file, ...(claim ? { claim } : {}), ...(by ? { by } : {}), ...(pics.length ? { photos: pics } : {}) }, nowS: nowS() });
    const result = await sharing.publish(template);
    const entry = { rideId, circle, post, eventId: result.event.id, fileSha256: file?.sha256 ?? null };
    write(POSTS_KEY, [...posts().filter((p) => !(p.circle === circle && p.rideId === rideId)), entry]);
    saveRides([...rides().filter((r) => !(r.post === post && r.author === getPubkey())),
      { circle, post, author: getPubkey(), by, eventId: entry.eventId, createdAt: result.event.created_at, summary: redacted.summary, file: readCirclePostFile(file), photos: readCirclePhotos(pics) }]);
    if (before?.fileSha256 && before.fileSha256 !== entry.fileSha256) await sharing.removeBlob(before.fileSha256).catch(() => false);
    for (const old of had) if (!pics.some((p) => p.sha256 === old.sha256)) await sharing.removeBlob(old.sha256).catch(() => false);
    return { ...result, redacted };
  }

  /** Takes a ride back from a circle. @param {string} circle @param {string} rideId */
  async function unshare(circle, rideId) {
    const p = posts().find((x) => x.circle === circle && x.rideId === rideId);
    if (!p) return false;
    await retract({ ...p, author: getPubkey() });
    return true;
  }

  /** Takes back one of the rider's own shared rides or notes, also one shared from another device. @param {CircleRide | CircleNote} r */
  async function takeBack(r) {
    if (!isMine(r)) throw new Error('Not your ride');
    await retract({ ...r, fileSha256: ('file' in r ? r.file?.sha256 : r.photo?.sha256) ?? null });
    const route = 'ride' in r ? r.ride?.route : null;
    if (route) await sharing.removeBlob(route.sha256).catch(() => false);
    const asset = 'asset' in r ? r.asset : null;
    if (asset) await sharing.removeBlob(asset.sha256).catch(() => false);
    const first = 'file' in r ? null : r.photo?.sha256;   // a note's first photo went with the post
    for (const p of r.photos ?? []) if (p.sha256 !== first) await sharing.removeBlob(p.sha256).catch(() => false);
  }

  /**
   * Photos (already made small) encrypted and stored, at most CIRCLE_PHOTOS_MAX.
   * @param {Array<{bytes: Uint8Array, w: number, h: number}>} list
   */
  async function uploadPhotos(list) {
    const out = [];
    for (const photo of list.slice(0, CIRCLE_PHOTOS_MAX)) {
      const sealed = await encryptFile(photo.bytes);
      if (sealed.data.byteLength > CIRCLE_PHOTO_MAX_BYTES) throw new Error('The photo is too large');
      const [stored] = await sharing.uploadBlob(sealed.data);
      out.push({ url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key, w: photo.w, h: photo.h });
    }
    return out;
  }

  /**
   * Posts a note in a circle: text, a photo (already made small) or both; an
   * announcement when `announce` and the circle lets this rider.
   * A group ride (`ride`) asks the circle who comes; its route file goes
   * along encrypted, as the organiser made it.
   * @param {{circle: string, text?: string, photo?: {bytes: Uint8Array, w: number, h: number} | null,
   *   photos?: Array<{bytes: Uint8Array, w: number, h: number}> | null, announce?: boolean,
   *   ride?: {title: string, startAt: number, place?: string, route?: {bytes: Uint8Array, format: 'gpx' | 'tcx' | 'fit', name?: string, distanceM: number, climbM?: number | null} | null},
   *   challenge?: any, challengeAsset?: Uint8Array | null, challengeChildren?: any[], mentions?: string[]}} args mentions: members named with @; challenge: a signed challenge definition (kind 30009) for the circle to join
   */
  async function post({ circle, text = '', photo = null, photos = null, announce = false, ride, challenge, challengeAsset = null, challengeChildren, mentions = [] }) {
    const pictures = photos ?? (photo ? [photo] : []);
    const c = get(circle);
    if (!c || c.status !== 'active' || !c.epoch) throw new Error('Not an active member of this circle');
    if (announce && !may(circle, getPubkey(), 'announce')) throw new Error('Only admins may post announcements here');
    if (ride && !may(circle, getPubkey(), 'rides')) throw new Error('Only admins may invite to group rides here');
    if (challenge && !may(circle, getPubkey(), 'challenges')) throw new Error('Only admins may post challenges here');
    const parsedChallenge = challenge ? parseChallenge(challenge) : null;
    if (challenge && !parsedChallenge) throw new Error('Not a valid challenge');
    const body = String(text).trim().slice(0, CIRCLE_NOTE_MAX);
    if (!body && !pictures.length && !ride && !challenge) throw new Error('Nothing to post');
    if (ride && (!String(ride.title ?? '').trim() || !Number.isSafeInteger(ride.startAt))) throw new Error('A group ride needs a title and a start');
    const key = keyFor(c.id, c.epoch);
    if (!key) throw new Error('No key for this circle yet');
    const files = await uploadPhotos(pictures);
    const file = files[0] ?? null;
    let route = null;
    if (ride?.route) {
      const sealed = await encryptFile(ride.route.bytes);
      if (sealed.data.byteLength > CIRCLE_ROUTE_MAX_BYTES) throw new Error('The route file is too large');
      const [stored] = await sharing.uploadBlob(sealed.data);
      route = { url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key, format: ride.route.format,
        name: String(ride.route.name ?? '').slice(0, 120), distanceM: Math.round(ride.route.distanceM), climbM: ride.route.climbM == null ? null : Math.round(ride.route.climbM) };
    }
    let asset = null;
    if (challengeAsset && parsedChallenge?.blob) {
      const sealed = await encryptFile(challengeAsset);
      if (sealed.data.byteLength > CIRCLE_ROUTE_MAX_BYTES) throw new Error('The challenge file is too large');
      const [stored] = await sharing.uploadBlob(sealed.data);
      asset = { url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key };
    }
    const children = Array.isArray(challengeChildren)
      ? challengeChildren.slice(0, 12).map((ch) => parseChallenge(ch)?.event).filter(Boolean)
      : undefined;
    const id = bytesToHex(globalThis.crypto.getRandomValues(new Uint8Array(16)));
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    const type = /** @type {'post' | 'announce' | 'ride' | 'challenge'} */ (ride ? 'ride' : challenge ? 'challenge' : announce ? 'announce' : 'post');
    const named = namedIn(circle, mentions);
    const note = { type, text: body, photo: file, ...(named.length ? { mentions: named } : {}), ...(files.length > 1 ? { photos: files } : {}), ...(challenge ? { challenge } : {}), ...(asset ? { asset } : {}), ...(children?.length ? { children } : {}),
      ...(ride ? { ride: { title: String(ride.title).trim().slice(0, 120), startAt: ride.startAt, place: String(ride.place ?? '').trim().slice(0, 200), route } } : {}) };
    const template = await buildCirclePost({ circle, post: id, epoch: c.epoch, key, payload: { v: 1, note, ...(by ? { by } : {}) }, nowS: nowS() });
    const result = await sharing.publish(template);
    write(POSTS_KEY, [...posts(), { rideId: `note:${id}`, circle, post: id, eventId: result.event.id, fileSha256: file?.sha256 ?? route?.sha256 ?? asset?.sha256 ?? null }]);
    const kept = /** @type {CircleNote} */ ({ circle, post: id, author: getPubkey(), by, eventId: result.event.id, createdAt: result.event.created_at, ...readCircleNote(note) });
    saveNotes([...notesAll(), kept]);
    return kept;
  }

  /**
   * Edits one of the rider's own notes: sent again under the same post, so it
   * replaces the one before and keeps its comments, reactions and answers.
   * Its route and challenge stay as they were; `photos` keeps some of its
   * photos (by hash, in that order) and adds new ones (already made small); the
   * ones left out are removed. `pinned` turns a post into an announcement (on
   * top) or back, where the circle lets this rider.
   * @param {CircleNote} n
   * @param {{text?: string, pinned?: boolean, ride?: {title: string, startAt: number, place?: string},
   *   photos?: {keep: string[], add?: Array<{bytes: Uint8Array, w: number, h: number}>}, mentions?: string[],
   *   challenge?: any, challengeAsset?: Uint8Array | null}} changes challenge: the organiser's edited version of
   *   the challenge the post carries (same challenge), with its file when it has one
   */
  async function edit(n, { text, pinned, ride, photos: pics, mentions, challenge, challengeAsset = null } = {}) {
    if (!isMine(n)) throw new Error('Only its writer may edit a post');
    const c = get(n.circle);
    if (!c || c.status !== 'active' || !c.epoch) throw new Error('Not an active member of this circle');
    const key = keyFor(c.id, c.epoch);
    if (!key) throw new Error('No key for this circle yet');
    let type = n.type;
    if (pinned !== undefined && (n.type === 'post' || n.type === 'announce')) {
      if (pinned && !may(n.circle, getPubkey(), 'announce')) throw new Error('Only admins may pin posts here');
      type = pinned ? 'announce' : 'post';
    }
    const body = String(text ?? n.text).trim().slice(0, CIRCLE_NOTE_MAX);
    // readers find a file by its hash and key; where it lives is the writer's servers
    /** @type {<T extends {sha256: string, key: string}>(f: T) => T & {url: string, size: number}} */
    const file = (f) => ({ url: '', size: 0, ...f });
    const had = (n.photos?.length ? n.photos : n.photo ? [n.photo] : []).map(file);
    const stay = pics ? pics.keep.map((h) => had.find((p) => p.sha256 === h)).filter((p) => p !== undefined) : had;
    if (stay.length + (pics?.add?.length ?? 0) > CIRCLE_PHOTOS_MAX) throw new Error(`At most ${CIRCLE_PHOTOS_MAX} photos`);
    if (!body && !stay.length && !pics?.add?.length && !n.ride && !n.challenge) throw new Error('Nothing to post');
    const photos = [...stay, ...(pics?.add?.length ? await uploadPhotos(pics.add) : [])];
    let groupRide;
    if (n.ride) {
      const r = ride ?? n.ride;
      if (!String(r.title ?? '').trim() || !Number.isSafeInteger(r.startAt)) throw new Error('A group ride needs a title and a start');
      const route = n.ride.route ? { ...file(n.ride.route), format: n.ride.route.format, name: n.ride.route.name, distanceM: n.ride.route.distanceM, climbM: n.ride.route.climbM } : null;
      groupRide = { title: String(r.title).trim().slice(0, 120), startAt: r.startAt, place: String(r.place ?? '').trim().slice(0, 200), route };
    }
    // the challenge, edited: the same one (its coordinate), signed again
    const newer = challenge ? parseChallenge(challenge) : null;
    if (challenge && (!newer || !n.challenge || newer.coordinate !== parseChallenge(n.challenge)?.coordinate)) throw new Error('Not the same challenge');
    let asset = n.asset && (!newer || newer.blob?.sha256 === n.asset.plainSha256) ? { url: '', size: 0, sha256: n.asset.sha256, key: n.asset.key } : null;
    if (newer?.blob && !asset && challengeAsset) {
      const sealed = await encryptFile(challengeAsset);
      if (sealed.data.byteLength > CIRCLE_ROUTE_MAX_BYTES) throw new Error('The challenge file is too large');
      const [stored] = await sharing.uploadBlob(sealed.data);
      asset = { url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key };
    }
    const note = { type, text: body, photo: photos[0] ?? null, ...(photos.length > 1 ? { photos } : {}),
      ...(n.challenge ? { challenge: newer ? newer.event : n.challenge } : {}), ...(asset ? { asset } : {}), ...(n.children?.length ? { children: n.children } : {}),
      ...(groupRide ? { ride: groupRide } : {}), postedAt: n.postedAt ?? n.createdAt };
    const named = namedIn(n.circle, mentions ?? n.mentions ?? []);
    if (named.length) Object.assign(note, { mentions: named });
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    const template = await buildCirclePost({ circle: n.circle, post: n.post, epoch: c.epoch, key, payload: { v: 1, note, ...(by ? { by } : {}) }, nowS: nowS() });
    const result = await sharing.publish(template);
    write(POSTS_KEY, posts().map((p) => (p.circle === n.circle && p.post === n.post
      ? { ...p, eventId: result.event.id, fileSha256: photos[0]?.sha256 ?? n.ride?.route?.sha256 ?? asset?.sha256 ?? null } : p)));
    for (const p of had) if (!photos.some((x) => x.sha256 === p.sha256)) await sharing.removeBlob(p.sha256).catch(() => false);
    if (n.asset && asset?.sha256 !== n.asset.sha256) await sharing.removeBlob(n.asset.sha256).catch(() => false);
    const read = readCircleNote(note);
    if (!read) throw new Error('Nothing to post');
    const kept = /** @type {CircleNote} */ ({ circle: n.circle, post: n.post, author: getPubkey(), by, eventId: result.event.id, createdAt: result.event.created_at, ...read });
    saveNotes([...notesAll().filter((x) => !(x.circle === n.circle && x.post === n.post)), kept]);
    return kept;
  }

  /** @param {{circle: string, post: string, author: string, eventId: string, fileSha256: string | null}} p */
  async function retract(p) {
    withdrawn.add(p.eventId);
    sharing.outbox.drop(p.eventId);
    write(POSTS_KEY, posts().filter((x) => !(x.circle === p.circle && x.post === p.post)));
    saveRides(rides().filter((r) => r.eventId !== p.eventId));
    saveNotes(notesAll().filter((r) => r.eventId !== p.eventId));
    await sharing.publish({
      kind: 5, created_at: nowS(), content: 'Deleted by the rider',
      tags: [['e', p.eventId], ['a', circlePostCoordinate(p)], ['k', String(CIRCLE_POST_KIND)]],
    });
    if (p.fileSha256) await sharing.removeBlob(p.fileSha256).catch(() => false);
  }

  /**
   * The circle's posts this rider can open, newest first. A removed rider
   * still opens what they had keys for; nothing newer.
   * @param {string} id @param {{limit?: number}} [options]
   */
  async function feed(id, { limit = 50 } = {}) {
    const c = get(id);
    if (!c) return [];
    const authors = c.members.map((m) => m.pubkey).filter((p) => HEX64.test(p));
    if (authors.length === 0) return [];
    const events = await sharing.query([{ kinds: [CIRCLE_POST_KIND], authors, limit: limit * 2 }]);
    const deleted = new Set((await sharing.query([{ kinds: [5], authors, '#e': events.map((e) => e.id) }]))
      .flatMap((d) => d.tags.filter((t) => t[0] === 'e' && events.find((e) => e.id === t[1])?.pubkey === d.pubkey).map((t) => t[1])));
    const opened = [];
    for (const ev of events) {
      if (deleted.has(ev.id)) continue;
      const o = await openCirclePost(/** @type {any} */ (ev), keyFor);
      if (o && o.circle === id) opened.push({ ...o, eventId: ev.id });
    }
    return opened.sort((a, b) => b.createdAt - a.createdAt).slice(0, limit);
  }

  /** Whether this rider shared or wrote it. @param {{author: string}} x */
  const isMine = (x) => x.author === getPubkey();
  // taken back or deleted here since the app started: a relay may still return it
  const withdrawn = new Set();

  /** A list kept encrypted to the rider, in as many pieces as needed. @param {string} key @param {unknown[]} all */
  function sealPieces(key, all) {
    /** @type {unknown[][]} */
    const pieces = [[]];
    let size = 0;
    for (const x of all) {
      const n = new TextEncoder().encode(JSON.stringify(x)).length + 1;
      if (size + n > SEAL_MAX_BYTES) { pieces.push([]); size = 0; }
      pieces[pieces.length - 1].push(x);
      size += n;
    }
    const sealed = JSON.stringify(pieces.map((x) => sealForSelf(x, sk())));
    storage.setItem(key, sealed);
    setBounded(piecesCache, key, { raw: sealed, pk: currentPk(), val: [...all] }, PIECES_CACHE_MAX);
  }
  /** @param {string} key @returns {any[]} */
  function openPieces(key) {
    const raw = storage.getItem(key);
    if (!raw) { piecesCache.delete(key); return []; }
    const pk = currentPk();
    const hit = piecesCache.get(key);
    if (hit && hit.raw === raw && hit.pk === pk) return [...hit.val];
    try {
      // the first version kept the rides in one piece
      const pieces = raw.startsWith('[') ? JSON.parse(raw) : [raw];
      const opened = pieces.flatMap((/** @type {string} */ piece) => /** @type {any[]} */ (openForSelf(piece, sk())));
      setBounded(piecesCache, key, { raw, pk, val: opened }, PIECES_CACHE_MAX);
      return [...opened];
    } catch { return []; }
  }
  /** The first `max` of each group, in order. @template T @param {T[]} all @param {(x: T) => string} groupOf @param {number} max @returns {T[]} */
  function firstPer(all, groupOf, max) {
    /** @type {Map<string, number>} */
    const n = new Map();
    return all.filter((x) => {
      const g = groupOf(x), k = (n.get(g) ?? 0) + 1;
      n.set(g, k);
      return k <= max;
    });
  }

  /** The rides last seen in the rider's active circles, newest first; works offline. @returns {CircleRide[]} */
  function rides() {
    const active = new Set(all().filter((c) => c.status === 'active').map((c) => c.id));
    return /** @type {CircleRide[]} */ (openPieces(RIDES_KEY)).filter((r) => active.has(r.circle));
  }
  /** @param {CircleRide[]} all */
  function saveRides(all) {
    sealPieces(RIDES_KEY, firstPer([...all].sort((a, b) => b.summary.startMs - a.summary.startMs), (r) => r.circle, RIDES_MAX));
  }

  /** Notes kept from the rider's active circles, newest first. @returns {CircleNote[]} */
  function notesAll() {
    const active = new Set(all().filter((c) => c.status === 'active').map((c) => c.id));
    return /** @type {CircleNote[]} */ (openPieces(NOTES_KEY)).filter((r) => active.has(r.circle));
  }
  // --- profiles -------------------------------------------------------------------

  /** by: the name they go by @returns {Array<{author: string, createdAt: number, avatar: {sha256: string, key: string} | null, by?: string}>} */
  const profiles = () => openPieces(PROFILES_KEY);
  /** Each member's newest profile, from any circle. @param {ReturnType<typeof profiles>} fresh */
  function keepProfiles(fresh) {
    const by = new Map(profiles().map((p) => [p.author, p]));
    for (const p of fresh) {
      const was = by.get(p.author);
      if ((was?.createdAt ?? -1) <= p.createdAt) by.set(p.author, { ...p, by: p.by || was?.by || '' });
    }
    sealPieces(PROFILES_KEY, [...by.values()]);
  }
  /** A member's profile photo, as a circle file, or null. @param {string} author */
  const avatarOf = (author) => profiles().find((p) => p.author === author)?.avatar ?? null;

  /**
   * Puts the rider's profile photo (a data: URL, already small) and name in each
   * circle they are in, or takes the photo away (null). Only circles where one of
   * them changed hear of it.
   * @param {string | null} dataUrl
   */
  async function setProfile(dataUrl) {
    const bytes = dataUrl ? Uint8Array.from(atob(dataUrl.split(',')[1] ?? ''), (ch) => ch.charCodeAt(0)) : null;
    const hash = bytes?.length ? bytesToHex(sha256(bytes)) : '';
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    // what was sent: the photo's hash, and the name (sent before names counted: the hash alone)
    const sent = by ? `${hash}|${by}` : hash;
    const mine = read(MY_PROFILE_KEY, /** @type {Record<string, string>} */ ({}));
    const due = all().filter((c) => c.status === 'active' && c.epoch && mine[c.id] !== sent);
    if (!due.length) return 0;
    let avatar = null;
    if (hash && bytes) {
      const sealed = await encryptFile(bytes);
      if (sealed.data.byteLength > CIRCLE_AVATAR_MAX_BYTES) throw new Error('The photo is too large');
      const [stored] = await sharing.uploadBlob(sealed.data);
      avatar = { url: stored.url, sha256: stored.sha256, size: stored.size, key: sealed.key };
    }
    for (const c of due) {
      const key = keyFor(c.id, /** @type {string} */ (c.epoch));
      if (!key) continue;
      await sharing.publish(await buildCirclePost({ circle: c.id, post: CIRCLE_PROFILE_POST, epoch: /** @type {string} */ (c.epoch), key,
        payload: { v: 1, profile: { avatar }, ...(by ? { by } : {}) }, nowS: nowS() }));
      mine[c.id] = sent;
      write(MY_PROFILE_KEY, mine);
    }
    if (avatar) keepProfiles([{ author: getPubkey(), createdAt: nowS(), avatar: readCirclePostFile(avatar) }]);
    return due.length;
  }

  /** @param {CircleNote[]} all */
  function saveNotes(all) {
    sealPieces(NOTES_KEY, firstPer([...all].sort((a, b) => b.createdAt - a.createdAt), (r) => r.circle, NOTES_MAX));
  }
  /**
   * The notes to show, newest first: by who is in the circle now, and an
   * announcement only from who may post one (the circle's rules, as they are now).
   * @returns {CircleNote[]}
   */
  function notes() {
    return notesAll().filter((n) => n.type === 'announce' ? may(n.circle, n.author, 'announce')
      : n.type === 'ride' ? may(n.circle, n.author, 'rides')
      : n.type === 'challenge' ? may(n.circle, n.author, 'challenges')
      : (get(n.circle)?.members ?? []).some((m) => m.pubkey === n.author && m.status === 'member'));
  }

  /**
   * Who answered each group ride, by its coordinate: the newest answer of
   * each member counts.
   * @returns {Map<string, {author: string, by: string, answer: 'going' | 'no' | 'joined', createdAt: number}[]>}
   */
  function rsvps() {
    /** @type {Map<string, Map<string, {author: string, by: string, answer: 'going' | 'no' | 'joined', createdAt: number}>>} */
    const by = new Map();
    for (const c of allComments()) {
      if (!c.rsvp) continue;
      const of = by.get(c.on) ?? new Map();
      if ((of.get(c.author)?.createdAt ?? -1) <= c.createdAt) of.set(c.author, { author: c.author, by: c.by, answer: c.rsvp, createdAt: c.createdAt });
      by.set(c.on, of);
    }
    return new Map([...by].map(([k, v]) => [k, [...v.values()]]));
  }

  /**
   * The reactions on each post or ride, by its coordinate: each member's newest
   * one counts, and "none" (taken back) is left out.
   * @returns {Map<string, {author: string, by: string, react: import('../daft-protocol/circles.js').CircleReact, createdAt: number}[]>}
   */
  function reactions() {
    /** @type {Map<string, Map<string, {author: string, by: string, react: import('../daft-protocol/circles.js').CircleReact, createdAt: number}>>} */
    const by = new Map();
    for (const c of allComments()) {
      if (!c.react) continue;
      const of = by.get(c.on) ?? new Map();
      if ((of.get(c.author)?.createdAt ?? -1) <= c.createdAt) of.set(c.author, { author: c.author, by: c.by, react: c.react, createdAt: c.createdAt });
      by.set(c.on, of);
    }
    return new Map([...by].map(([k, v]) => [k, [...v.values()].filter((r) => r.react !== 'none')]));
  }

  /**
   * Reacts to a post or ride; "none" takes the rider's reaction back. An
   * earlier reaction of the rider's is withdrawn.
   * @param {CircleRide | CircleNote} post @param {import('../daft-protocol/circles.js').CircleReact} react
   */
  async function react(post, react) {
    if (react !== 'none' && !CIRCLE_REACTIONS.includes(/** @type {any} */ (react))) throw new Error('Not a reaction');
    const c = get(post.circle);
    const key = c?.status === 'active' && c.epoch ? keyFor(c.id, c.epoch) : null;
    if (!c?.epoch || !key) throw new Error('Not an active member of this circle');
    const on = circlePostCoordinate(post);
    const before = allComments().filter((x) => x.on === on && x.react && isMine(x));
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    const { event } = await sharing.publish(await buildCircleComment({ ride: post, epoch: c.epoch, key, text: '', by, nowS: nowS(), react }));
    saveComments([...allComments().filter((x) => !before.some((b) => b.id === x.id)),
      { id: event.id, on, author: event.pubkey, by, createdAt: event.created_at, text: '', react }]);
    for (const b of before) {
      withdrawn.add(b.id);
      await sharing.publish({ kind: 5, created_at: nowS(), content: 'Reaction changed', tags: [['e', b.id], ['k', String(CIRCLE_COMMENT_KIND)]] }).catch(() => null);
    }
  }

  /**
   * Going or not, to a group ride; joined, to a challenge. An earlier answer
   * of the rider's is taken back.
   * @param {CircleNote} ride @param {'going' | 'no' | 'joined'} answer
   */
  async function rsvp(ride, answer) {
    const fits = ride.type === 'ride' ? answer === 'going' || answer === 'no' : ride.type === 'challenge' && answer === 'joined';
    if (!fits) throw new Error(ride.type === 'challenge' ? 'Not an answer to a challenge' : 'Not a group ride');
    const c = get(ride.circle);
    const key = c?.status === 'active' && c.epoch ? keyFor(c.id, c.epoch) : null;
    if (!c?.epoch || !key) throw new Error('Not an active member of this circle');
    const on = circlePostCoordinate(ride);
    const before = allComments().filter((x) => x.on === on && x.rsvp && isMine(x));
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    const { event } = await sharing.publish(await buildCircleComment({ ride, epoch: c.epoch, key, text: '', by, nowS: nowS(), rsvp: answer }));
    saveComments([...allComments().filter((x) => !before.some((b) => b.id === x.id)),
      { id: event.id, on, author: event.pubkey, by, createdAt: event.created_at, text: '', rsvp: answer }]);
    for (const b of before) {
      withdrawn.add(b.id);
      await sharing.publish({ kind: 5, created_at: nowS(), content: 'Answer changed', tags: [['e', b.id], ['k', String(CIRCLE_COMMENT_KIND)]] }).catch(() => null);
    }
  }

  /** @returns {CircleComment[]} all comments kept, oldest first */
  const allComments = () => openPieces(COMMENTS_KEY);
  /** @param {CircleComment[]} all */
  function saveComments(all) {
    const newest = [...all].sort((a, b) => b.createdAt - a.createdAt);
    sealPieces(COMMENTS_KEY, firstPer(newest, (c) => c.on.split(':').at(-2) ?? '', COMMENTS_MAX).reverse());
  }
  /** The comments on each ride last seen, oldest first, by the ride's coordinate. @returns {Map<string, CircleComment[]>} */
  function comments() {
    const by = new Map();
    for (const c of allComments()) if (!c.rsvp && !c.react) by.set(c.on, [...(by.get(c.on) ?? []), c]);
    return by;
  }

  /** Comments on a ride or note, for everyone in its circle. @param {CircleRide | CircleNote} ride @param {string} text @param {{mentions?: string[]}} [opts] mentions: members named with @ */
  async function addComment(ride, text, { mentions = [] } = {}) {
    const c = get(ride.circle);
    const key = c?.status === 'active' && c.epoch ? keyFor(c.id, c.epoch) : null;
    if (!c?.epoch || !key) throw new Error('Not an active member of this circle');
    const body = String(text).trim().slice(0, CIRCLE_COMMENT_MAX);
    if (!body) throw new Error('Nothing to send');
    const by = String(getName() ?? '').trim().slice(0, NAME_MAX);
    const named = namedIn(c.id, mentions);
    const { event } = await sharing.publish(await buildCircleComment({ ride, epoch: c.epoch, key, text: body, by, nowS: nowS(), mentions: named }));
    saveComments([...allComments().filter((x) => x.id !== event.id),
      { id: event.id, on: circlePostCoordinate(ride), author: event.pubkey, by, createdAt: event.created_at, text: body, ...(named.length ? { mentions: named } : {}) }]);
  }

  /** Deletes one of the rider's own comments. @param {string} id */
  async function removeComment(id) {
    const c = allComments().find((x) => x.id === id);
    if (!c || !isMine(c)) return;
    withdrawn.add(id);
    sharing.outbox.drop(id);
    saveComments(allComments().filter((x) => x.id !== id));
    await sharing.publish({ kind: 5, created_at: nowS(), content: 'Deleted by the rider', tags: [['e', id], ['k', String(CIRCLE_COMMENT_KIND)]] });
  }

  /**
   * Reads the inbox, the circles' rides and the comments on them, and keeps
   * them for rides() and comments(). What the relays don't return stays
   * (offline looks the same as nothing new); a ride or comment goes when its
   * writer took it back. Asks first and merges after, so what the rider
   * shares or writes meanwhile is kept.
   * @returns {Promise<boolean>} whether anything changed
   */
  async function refresh() {
    const fresh = await sync().catch(() => 0);
    const ridesChanged = await refreshRides();
    const commentsChanged = await refreshComments();
    return ridesChanged || commentsChanged || fresh > 0;
  }

  // rides and notes both: one query for the circle's posts
  async function refreshRides() {
    /** @type {CircleRide[]} */
    const found = [];
    /** @type {CircleNote[]} */
    const foundNotes = [];
    /** @type {Array<{author: string, createdAt: number, avatar: {sha256: string, key: string} | null, by?: string}>} */
    const seenProfiles = [];
    for (const c of all().filter((x) => x.status === 'active')) {
      for (const p of await feed(c.id).catch(() => [])) {
        const by = typeof p.payload.by === 'string' ? p.payload.by.trim().slice(0, NAME_MAX) : '';
        const base = { circle: p.circle, post: p.post, author: p.author, by, eventId: p.eventId, createdAt: p.createdAt };
        if (p.post === CIRCLE_PROFILE_POST) {
          const profile = readCircleProfile(p.payload.profile);
          if (profile) seenProfiles.push({ author: p.author, createdAt: p.createdAt, avatar: profile.avatar, by });
          continue;
        }
        const summary = p.payload.summary ? readSharedSummary(p.payload.summary) : null;
        if (summary) { found.push({ ...base, summary, file: readCirclePostFile(p.payload.file), photos: readCirclePhotos(p.payload.photos) }); continue; }
        const note = readCircleNote(p.payload.note);
        if (note) foundNotes.push({ ...base, ...note });
      }
    }
    if (seenProfiles.length) keepProfiles(seenProfiles);
    const known = [...rides(), ...notesAll()];
    const authors = [...new Set(known.map((r) => r.author))];
    const gone = known.length === 0 ? [] : await sharing.query([
      { kinds: [5], authors, '#e': known.map((r) => r.eventId) },
      { kinds: [5], authors, '#a': known.map(circlePostCoordinate) },
    ]).catch(() => []);

    /** Newer replaces older; what its writer took back goes. @template {CircleRide | CircleNote} T @param {T[]} before @param {T[]} fresh */
    const keep = (before, fresh) => {
      const all = new Map(before.map((r) => [circlePostCoordinate(r), r]));
      for (const r of fresh) {
        const k = circlePostCoordinate(r);
        if (!withdrawn.has(r.eventId) && (all.get(k)?.createdAt ?? 0) <= r.createdAt) all.set(k, r);
      }
      for (const [k, r] of all) {
        if (gone.some((d) => d.pubkey === r.author && d.tags.some((t) => (t[0] === 'e' && t[1] === r.eventId)
          || (t[0] === 'a' && t[1] === k && d.created_at >= r.createdAt)))) all.delete(k);
      }
      return [...all.values()];
    };
    const before = rides(), beforeNotes = notesAll();
    const was = JSON.stringify([before, beforeNotes]);
    saveRides(keep(before, found));
    saveNotes(keep(beforeNotes, foundNotes));
    noteUpdates(beforeNotes, notesAll());
    const knew = new Set(beforeNotes.map((n) => n.eventId));
    noteMentions(notesAll().filter((n) => !knew.has(n.eventId) && !isMine(n) && n.mentions?.includes(getPubkey()))
      .map((n) => ({ post: n, by: n.by, comment: false })));
    return JSON.stringify([rides(), notesAll()]) !== was;
  }

  // --- posts others changed ------------------------------------------------------

  /** @returns {string[]} coordinates of others' posts changed since the rider opened them */
  const updatedAll = () => openPieces(UPDATED_KEY);
  /** the changed posts not told yet (this session) @type {CircleNote[]} */
  let untold = [];
  /** Others' notes that came back changed (sent again, edited): marked, and to be told. @param {CircleNote[]} before @param {CircleNote[]} after */
  function noteUpdates(before, after) {
    const was = new Map(before.map((n) => [circlePostCoordinate(n), n]));
    const changed = after.filter((n) => {
      const b = was.get(circlePostCoordinate(n));
      return b && !isMine(n) && n.postedAt && b.eventId !== n.eventId && n.createdAt >= b.createdAt;
    });
    if (!changed.length) return;
    sealPieces(UPDATED_KEY, [...new Set([...updatedAll(), ...changed.map(circlePostCoordinate)])].slice(-200));
    untold = [...untold.filter((u) => !changed.some((c) => circlePostCoordinate(c) === circlePostCoordinate(u))), ...changed];
  }
  /** The members of a circle among these keys (no one else can be named there). @param {string} circle @param {string[]} keys */
  function namedIn(circle, keys) {
    const c = get(circle);
    const members = c ? new Set(activeMembers(c)) : new Set();
    return readMentions(keys).filter((k) => members.has(k));
  }
  /**
   * A circle's members to name with @: each with the name they last used in it
   * (their posts and comments), else the one on their profile, else their short
   * key; the rider too when `all`.
   * @param {string} circle @param {{all?: boolean}} [opts] @returns {Array<{pubkey: string, name: string}>}
   */
  function memberNames(circle, { all = false } = {}) {
    const c = get(circle);
    if (!c) return [];
    const said = [...rides(), ...notesAll()].filter((p) => p.circle === circle)
      .map((p) => /** @type {{author: string, by: string, createdAt: number}} */ (p));
    const on = new Set([...rides(), ...notesAll()].filter((p) => p.circle === circle).map(circlePostCoordinate));
    said.push(...allComments().filter((x) => on.has(x.on)));
    return activeMembers(c).filter((pk) => all || pk !== getPubkey()).map((pk) => {
      if (pk === getPubkey() && String(getName() ?? '').trim()) return { pubkey: pk, name: String(getName()).trim().slice(0, NAME_MAX) };
      const last = said.filter((p) => p.author === pk && p.by).sort((a, b) => b.createdAt - a.createdAt)[0];
      const profile = profiles().find((p) => p.author === pk)?.by;
      return { pubkey: pk, name: last?.by || profile || `${pk.slice(0, 8)}…${pk.slice(-4)}` };
    });
  }
  /** @returns {string[]} */
  const mentionedAll = () => openPieces(MENTIONED_KEY);
  /** mentions not told yet (this session) @type {Array<{post: CircleRide | CircleNote, by: string, comment: boolean}>} */
  let untoldMentions = [];
  /** @param {Array<{post: CircleRide | CircleNote, by: string, comment: boolean}>} found */
  function noteMentions(found) {
    if (!found.length) return;
    sealPieces(MENTIONED_KEY, [...new Set([...mentionedAll(), ...found.map((m) => circlePostCoordinate(m.post))])].slice(-200));
    untoldMentions = [...untoldMentions, ...found];
  }
  /** Whether someone named the rider on this post since they opened it. @param {{circle: string, post: string, author: string}} x */
  const isMentioned = (x) => mentionedAll().includes(circlePostCoordinate(x));
  /** The mentions not told yet, each once. */
  function takeMentions() {
    const out = untoldMentions;
    untoldMentions = [];
    return out;
  }

  /** Whether others changed this post since the rider opened it. @param {{circle: string, post: string, author: string}} x */
  const isUpdated = (x) => updatedAll().includes(circlePostCoordinate(x));
  /** The rider opened it: no longer marked changed. @param {{circle: string, post: string, author: string}} x */
  function markSeen(x) {
    const k = circlePostCoordinate(x), all = updatedAll(), named = mentionedAll();
    if (all.includes(k)) sealPieces(UPDATED_KEY, all.filter((c) => c !== k));
    if (named.includes(k)) sealPieces(MENTIONED_KEY, named.filter((c) => c !== k));
  }
  /** The changed posts not told yet, each once. @returns {CircleNote[]} */
  function takeUpdates() {
    const out = untold;
    untold = [];
    return out;
  }

  async function refreshComments() {
    const on = new Map([...rides(), ...notesAll()].map((r) => [circlePostCoordinate(r), r]));
    if (on.size === 0) {
      if (allComments().length === 0) return false;
      saveComments([]);
      return true;
    }
    const events = await sharing.query([...new Set([...on.values()].map((r) => r.circle))].map((circle) => (
      { kinds: [CIRCLE_COMMENT_KIND], '#a': [...on].filter(([, r]) => r.circle === circle).map(([a]) => a), limit: COMMENTS_MAX }))).catch(() => []);
    const have = new Set(allComments().map((c) => c.id));
    /** @type {CircleComment[]} */
    const found = [];
    for (const ev of events) {
      if (have.has(ev.id)) continue;
      const c = await openCircleComment(/** @type {any} */ (ev), on, keyFor);
      // only from who is in that circle now
      const circle = c && get(/** @type {CircleRide} */ (on.get(c.on)).circle);
      if (c && circle && activeMembers(circle).includes(c.author)) found.push({ id: ev.id, ...c, by: c.by.trim().slice(0, NAME_MAX) });
    }
    const asked = [...new Map([...allComments(), ...found].map((c) => [c.id, c])).values()];
    const gone = asked.length === 0 ? [] : await sharing.query([
      { kinds: [5], authors: [...new Set(asked.map((c) => c.author))], '#e': asked.map((c) => c.id) },
    ]).catch(() => []);

    const before = allComments();
    const still = new Set([...rides(), ...notesAll()].map(circlePostCoordinate));
    const next = [...new Map([...before, ...found].map((c) => [c.id, c])).values()].filter((c) => still.has(c.on) && !withdrawn.has(c.id)
      && !gone.some((d) => d.pubkey === c.author && d.tags.some((t) => t[0] === 'e' && t[1] === c.id)));
    noteMentions(found.filter((c) => !isMine(c) && c.mentions?.includes(getPubkey()) && on.has(c.on))
      .map((c) => ({ post: /** @type {CircleRide | CircleNote} */ (on.get(c.on)), by: c.by, comment: true })));
    if (next.length === before.length && next.every((c) => have.has(c.id))) return false;
    saveComments(next);
    return true;
  }

  /** Fetches and decrypts a circle post's .fit from the rider's Blossom servers. @param {{sha256: string, key: string}} file */
  async function fetchFile(file) {
    return decryptFile(await sharing.getBlob(file.sha256), file.key);
  }

  /**
   * Sends a witness mark to a circle partner (Phase 9b): only inside a circle
   * both are active members of.
   * @param {string} id @param {string} athlete @param {{coordinate: string, proof: string, sig: string}} mark
   */
  async function sendWitness(id, athlete, { coordinate, proof, sig }) {
    const c = get(id);
    if (!c || c.status !== 'active' || !activeMembers(c).includes(athlete)) throw new Error('Not in this circle with you');
    await send({ t: 'witness', circle: id, coordinate, proof, sig }, athlete);
  }

  /** Everyone the rider shares an active circle with: who may witness. */
  const peers = () => new Set(list().filter((c) => c.status === 'active').flatMap((c) => activeMembers(c)).filter((p) => p !== getPubkey()));

  return {
    list, get, create, inviteLink, invite, invites, accept, decline, approve, remove, leave,
    may, setAdmin, setRules,
    rulesOf: (/** @type {string} */ id) => { const c = get(id); return c ? rulesOf(c) : defaultCircleRules(); },
    adminsOf: (/** @type {string} */ id) => { const c = get(id); return c ? adminsOf(c) : []; },
    setCategories, categoriesOf: (/** @type {string} */ id) => { const c = get(id); return c ? categoriesOf(c) : getSettings().categories.circle; },
    sync, share, unshare, takeBack, edit, isUpdated, markSeen, takeUpdates, isMentioned, takeMentions, memberNames, isMine, avatarOf, setProfile, feed,
    rides: () => rides().filter((r) => !get(r.circle)?.hidden),
    /** Rides that mutual follows shared with the rider (their hidden circles), newest first. */
    mutualRides: () => rides().filter((r) => { const c = get(r.circle); return !!c?.hidden && c.role === 'member' && r.author !== getPubkey(); }),
    mutualId, isMutual, mutuals, followed, unfollowed, reconcileMutual, followers, mergeFollowers, adoptMutual,
    notes, post, rsvps, rsvp, reactions, react, comments, addComment, removeComment, refresh, fetchFile, posts, sendWitness, peers,
    liveKeyOf, liveKeys,
  };
}
