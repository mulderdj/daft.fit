// @ts-check
//
// Who each of the rider's rides is shared with, from what this device
// shared: Public, Mutual followers, or a circle by name. For the tags on
// Feed, the Share dialog and the count on Following.

import { t } from '../i18n/index.js';
import { sharePosts, shareCircles } from '../daft-backend/index.js';
import { LocalStorageItem } from '../storage/local-storage.js';
import { xf } from '../functions.js';

/** @typedef {{key: string, kind: 'public' | 'mutual' | 'circle', name: string, short: string}} SharedTo short: for a tag; key: 'public' or 'circle:<id>', as the Share dialog names an audience */

/** @returns {Map<string, SharedTo[]>} ride id → audiences, Public first, then Mutual, then circles */
export function sharedIndex() {
    /** @type {Map<string, SharedTo[]>} */
    const out = new Map();
    /** @param {string} id @param {SharedTo} to */
    const add = (id, to) => {
        const list = out.get(id) ?? [];
        if(!list.some(x => x.key === to.key)) list.push(to);
        out.set(id, list);
    };
    try {
        for(const p of sharePosts.posts()) add(String(p.rideId), {key: 'public', kind: 'public', name: t('share.public'), short: t('share.audience.public')});
    } catch { /* not started */ }
    try {
        for(const p of shareCircles.posts()) {
            const c = shareCircles.get(p.circle);
            if(!c || c.status !== 'active') continue;
            add(String(p.rideId), c.hidden
                ? {key: `circle:${c.id}`, kind: 'mutual', name: t('follow.mutualAudience'), short: t('follow.mutual')}
                : {key: `circle:${c.id}`, kind: 'circle', name: c.name, short: c.name});
        }
    } catch { /* not started */ }
    const order = {public: 0, mutual: 1, circle: 2};
    for(const list of out.values()) list.sort((a, b) => order[a.kind] - order[b.kind]);
    return out;
}

/** @param {string} rideId @returns {SharedTo[]} */
export const sharedWith = (rideId) => sharedIndex().get(String(rideId)) ?? [];

/** How many rides went to each kind of audience. */
export function sharedCounts() {
    const n = {public: 0, mutual: 0, circle: 0};
    for(const list of sharedIndex().values()) for(const kind of new Set(list.map(x => x.kind))) n[kind] += 1;
    return n;
}

/**
 * Each audience the rider has shared with, and how many rides: Public,
 * Mutual followers, then circles.
 * @returns {{key: string, kind: SharedTo['kind'], name: string, short: string, rides: string[]}[]}
 */
export function sharedAudiences() {
    /** @type {Map<string, {key: string, kind: SharedTo['kind'], name: string, short: string, rides: string[]}>} */
    const out = new Map();
    for(const [rideId, list] of sharedIndex()) for(const x of list) {
        const a = out.get(x.key) ?? {...x, rides: []};
        a.rides.push(rideId);
        out.set(x.key, a);
    }
    const order = {public: 0, mutual: 1, circle: 2};
    return [...out.values()].sort((a, b) => order[a.kind] - order[b.kind] || a.name.localeCompare(b.name));
}

/** My feed's filter: '' every activity, 'any' all shared, else an audience key */
export const sharedFilter = LocalStorageItem({key: 'feed:shared', fallback: ''});

/** Whether a ride passes the filter. @param {SharedTo[] | undefined} list @param {string} filter */
export function passes(list, filter) {
    if(!filter) return true;
    if(!list?.length) return false;
    return filter === 'any' || list.some(x => x.key === filter);
}

/** Opens Feed, My feed, showing only the rides shared with `filter`. @param {string} filter */
export function showShared(filter) {
    sharedFilter.set(filter);
    LocalStorageItem({key: 'feed:view', fallback: 'mine'}).set('mine');
    xf.dispatch('feed:shared', filter);
    xf.dispatch('ui:page-set', 'training');
}

/**
 * Takes back every ride shared with one audience, one after the other with
 * a pause, so the relays aren't flooded. One that fails doesn't stop the rest.
 * @param {string} key 'public' or 'circle:<id>'
 * @param {{onProgress?: (done: number, total: number) => void, gapMs?: number}} [opts]
 * @param {{sharePosts: any, shareCircles: any}} [deps] for tests
 * @returns {Promise<{done: number, failed: number}>}
 */
export async function takeBackAll(key, {onProgress = () => {}, gapMs = 1500} = {}, deps = {sharePosts, shareCircles}) {
    const rides = sharedAudiences().find(a => a.key === key)?.rides ?? [];
    let done = 0, failed = 0;
    onProgress(0, rides.length);
    for(const rideId of rides) {
        if(done + failed > 0 && gapMs > 0) await new Promise(r => setTimeout(r, gapMs));
        try {
            const ok = key === 'public' ? await deps.sharePosts.unshare(rideId) : await deps.shareCircles.unshare(key.slice(7), rideId);
            if(ok === false) failed++; else done++;
        } catch { failed++; }
        onProgress(done + failed, rides.length);
    }
    xf.dispatch('share:changed', null);
    return {done, failed};
}
