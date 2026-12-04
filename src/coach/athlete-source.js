// @ts-check
//
// An athlete's training read from the account server under a share
// (sharing: coach, club, family), shaped like the training history's own
// reads so the Training and ride pages can show it as they show the rider's:
//   profile()       {ftp, weight, wprime, hrThresholds}
//   summaries()     every workout, counted once, with its effective load
//   planEntries()   the plan (intervals.icu's read from their .zwo)
//   wellnessDays()  health days, only with the health permission ([] without)
//   rideFile(id)    {view} or {reason, message}
//
// Reads are cached for a minute; refresh() drops the cache.
//

import { rideSummary, SUMMARY_VERSION } from '../training/summary.js';
import { fitToSamples } from '../training/fit-records.js';
import { mergeRides } from '../training/merge.js';
import { effectiveLoad, restingHrOn, mergeThresholds } from '../training/load-sources.js';

const CACHE_MS = 60 * 1000;
const num = x => Number.isFinite(x);

/**
 * @param {{api: any, athlete: {id: string, displayName?: string, username?: string},
 *   health?: boolean, parseWorkout?: (zwo: string) => any, now?: () => number}} options
 */
function createAthleteSource({api, athlete, health = false, parseWorkout = null, now = () => Date.now()}) {
    const as = {athlete: athlete.id};
    const get = (path) => api.get(path, as);
    const cache = new Map();
    const fitSummaries = new Map();

    function cached(key, fn) {
        const hit = cache.get(key);
        if(hit && now() - hit.at < CACHE_MS) return hit.value;
        const value = fn();
        cache.set(key, {at: now(), value});
        value.catch(() => cache.delete(key));
        return value;
    }

    const profile = () => cached('profile', async () => {
        const data = (await get('/me/profile'))?.data ?? {};
        return {
            ftp: data.ftp > 0 ? data.ftp : 250,
            weight: data.weight > 0 ? data.weight : null,
            wprime: data.wprime > 0 ? data.wprime : 20000, // the app's default W′
            hrThresholds: data.hrThresholds ?? null,
        };
    });

    const wellnessDays = () => (health ? cached('wellness', async () =>
        ((await get('/me/wellness?since=0'))?.days ?? [])
            .filter(d => typeof d?.day === 'string')
            .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0))) : Promise.resolve([]));

    const thresholds = () => cached('thresholds', async () => {
        const own = (await profile()).hrThresholds;
        let garmin = null;
        if(health) {
            try { garmin = (await get('/me/thresholds'))?.garmin ?? null; } catch(e) { garmin = null; }
        }
        return mergeThresholds(own, garmin);
    });

    // a ride saved before summaries were stored with it: read from its .fit once
    async function summaryFromFit(r, p) {
        const meta = {id: r.id, name: r.name ?? 'Ride', workoutId: r.workoutId ?? null,
                      ftp: num(r.stats?.ftp) && r.stats.ftp > 0 ? r.stats.ftp : p.ftp, weight: p.weight};
        try {
            const res = await api.raw(`/me/activities/${encodeURIComponent(r.id)}/fit`, as);
            const read = fitToSamples(new DataView(await res.arrayBuffer()));
            if(num(read.ftp) && read.ftp > 0) meta.ftp = read.ftp;
            if(read.samples.length) {
                const start = read.start ?? ((r.timestamp ?? now()) - read.samples.length * 1000);
                return rideSummary(read.samples, {...meta, start, distance: read.distance});
            }
        } catch(e) { /* skipped below */ }
        return null;
    }

    const ownSummaries = () => cached('own', async () => {
        const [{activities = []}, p] = await Promise.all([get('/me/activities'), profile()]);
        const out = [];
        for(const r of activities) {
            if(r.training?.version === SUMMARY_VERSION) { out.push(r.training); continue; }
            if(!fitSummaries.has(r.id)) fitSummaries.set(r.id, await summaryFromFit(r, p));
            const s = fitSummaries.get(r.id);
            if(s) out.push(s);
        }
        return out;
    });

    const summaries = () => cached('summaries', async () => {
        const [own, external, ratings, hidden, days, th] = await Promise.all([
            ownSummaries(),
            get('/me/external-rides?since=0').then(r => r?.rides ?? []).catch(() => []),
            get('/me/ride-ratings').then(r => r?.ratings ?? {}).catch(() => ({})),
            get('/me/hidden-rides').then(r => new Set(r?.ids ?? [])).catch(() => new Set()),
            wellnessDays().then(list => new Map(list.map(d => [d.day, d]))),
            thresholds(),
        ]);
        return mergeRides(own, external).map(s => {
            const rating = Number.isInteger(ratings[s.id]) ? ratings[s.id] : null;
            const load = effectiveLoad(s, {rating, thresholds: th, restingHr: restingHrOn(s.day, days)});
            const out = {...s, rawTss: num(s.tss) ? s.tss : null, ...load, rating};
            if(hidden.has(s.id)) out.hidden = true;
            return out;
        });
    });

    const planEntries = () => cached('plan', async () => {
        const {entries = []} = await get('/me/plan?since=0');
        return entries.filter(e => !e.deleted && e.data).map(e => {
            const entry = {...e.data, id: e.id, updatedAt: e.updatedAt};
            if(entry.origin === 'intervals' && entry.zwo && !(entry.workout?.intervals?.length > 0) && parseWorkout) {
                const name = entry.workout?.meta?.name ?? entry.name ?? 'Workout';
                try {
                    const w = parseWorkout(entry.zwo);
                    entry.workout = w?.intervals?.length ? {...w, id: entry.workout?.id ?? `icu-${entry.id}`, meta: {...w.meta, name}} : null;
                } catch(err) {
                    entry.workout = null;
                }
                entry.name = name;
            }
            return entry;
        }).sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : (a.updatedAt ?? 0) - (b.updatedAt ?? 0)));
    });

    async function rideFile(id) {
        try {
            const res = await api.raw(`/me/rides/${encodeURIComponent(id)}/file`, as);
            return {view: new DataView(await res.arrayBuffer())};
        } catch(e) {
            return {reason: e.reason ?? (e.status === 0 ? 'offline' : 'refused'), message: e.message};
        }
    }

    return Object.freeze({
        athlete, health,
        profile, summaries, planEntries, wellnessDays, rideFile,
        refresh: () => cache.clear(),
    });
}

export { createAthleteSource };
