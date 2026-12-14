// @ts-check
//
// Who each of the rider's rides is shared with, from what this device
// shared: Public, Mutual followers, or a circle by name. For the tags on
// Feed, the Share dialog and the count on Following.

import { t } from '../i18n/index.js';
import { sharePosts, shareCircles } from '../daft-backend/index.js';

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
