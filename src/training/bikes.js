// @ts-check
//
// Bikes: how far and how long each has ridden, and when it was last
// serviced. Pure. The same rules as running shoes (shoes.js), with two
// default slots: one for outdoor rides, one for indoor rides.
//
//   bike  {id, name, type, isDefault, startDate, initialKm, serviceKm, servicedAt,
//          defaults: [{from, to, older?}], retiredAt, addedAt, updatedAt}
//
// A bike's distance is never stored: it is initialKm plus the merged rides
// that count for it, so a ride from the trainer, Garmin and intervals.icu
// counts once and a hidden ride counts for none.
//
// Which bike a ride counts for: the one the rider chose (a rating's bikeId
// under any of the ride's mergedIds; 'none' for no bike), else the default of
// the ride's day in its slot (indoor bikes for indoor rides). A period marked
// older (the "older rides too" backfill) only fills days no other default of
// the slot covers, and never before the bike's start date.
//

import { familyOf, isIndoor } from './sports.js';
import { dayBefore, closed } from './shoes.js';

const TYPES = ['road', 'gravel', 'mtb', 'indoor'];
const WARN_AT = 0.9;
const DAY = /^\d{4}-\d{2}-\d{2}$/;
const MAX_KM = 100_000;

/** @param {unknown} v */
const num = (v) => typeof v === 'number' && Number.isFinite(v);
/** @param {unknown} v */
const isDay = (v) => typeof v === 'string' && DAY.test(v);
/** 'indoor' or 'outdoor' @param {Record<string, any>} b */
const slotOf = (b) => (b?.type === 'indoor' ? 'indoor' : 'outdoor');
/** @param {number} x */
const km1 = (x) => Math.round(x * 10) / 10;

/**
 * Why this isn't a bike, or null.
 * @param {Record<string, any>} b @param {string} [today] YYYY-MM-DD: a start date may not be after it
 */
function bikeProblem(b, today) {
    if(!b || typeof b !== 'object') return 'not a bike';
    if(typeof b.name !== 'string' || !b.name.trim() || b.name.length > 100) return 'bad name';
    if(!TYPES.includes(b.type)) return 'bad type';
    if(b.isDefault != null && typeof b.isDefault !== 'boolean') return 'bad default';
    if(b.startDate != null && (!isDay(b.startDate) || (today && b.startDate > today))) return 'bad start date';
    if(b.initialKm != null && !(num(b.initialKm) && b.initialKm >= 0 && b.initialKm <= MAX_KM)) return 'bad start distance';
    if(b.serviceKm != null && !(num(b.serviceKm) && b.serviceKm >= 50 && b.serviceKm <= 20_000)) return 'bad service interval';
    if(b.servicedAt != null && !(num(b.servicedAt) && b.servicedAt > 0)) return 'bad service time';
    if(b.retiredAt != null && !isDay(b.retiredAt)) return 'bad retire day';
    if(b.addedAt != null && !isDay(b.addedAt)) return 'bad day added';
    if(b.defaults != null) {
        if(!Array.isArray(b.defaults) || b.defaults.length > 100) return 'bad default days';
        for(const p of b.defaults) {
            if(!p || typeof p !== 'object' || !isDay(p.from) || !(p.to === null || p.to === undefined || isDay(p.to)) || (p.to && p.to < p.from)
                || (p.older != null && typeof p.older !== 'boolean')) return 'bad default days';
        }
    }
    return null;
}

/**
 * A new bike, not yet anyone's default (see withDefaultBike).
 * @param {{id: string, name: string, type?: string, startDate?: string | null, initialKm?: number,
 *   serviceKm?: number | null, today: string}} o
 */
function newBike({id, name, type = 'road', startDate = null, initialKm = 0, serviceKm = null, today}) {
    return {
        id, name: name.trim(), type, isDefault: false, startDate: startDate || today, initialKm: km1(initialKm || 0),
        serviceKm: serviceKm || null, servicedAt: null, defaults: [], retiredAt: null, addedAt: today,
    };
}

/**
 * The bikes to store when `id` becomes the default of its slot from `today`:
 * the slot's old default ends yesterday. Only changed bikes. olderRides: the
 * new default also counts for older rides of its slot from its start date
 * that no other default covered.
 * @param {Array<Record<string, any>>} bikes @param {string} id @param {string} today @param {boolean} [olderRides]
 */
function withDefaultBike(bikes, id, today, olderRides = false) {
    const me = bikes.find((b) => b.id === id);
    if(!me) return [];
    const slot = slotOf(me);
    const out = [];
    for(const b of bikes) {
        if(slotOf(b) !== slot) continue;
        const open = (b.defaults ?? []).find((/** @type {any} */ p) => p.to == null && !p.older);
        if(b.id === id) {
            const extra = olderRides && b.startDate && b.startDate < today ? [{from: b.startDate, to: dayBefore(today), older: true}] : [];
            if(open && b.isDefault && !extra.length) continue;
            const keep = (b.defaults ?? []).filter((/** @type {any} */ p) => !(open && p === open));
            out.push({...b, isDefault: true, defaults: [...keep, ...extra, open ?? {from: today, to: null}]});
        } else if(open || b.isDefault) {
            out.push({...b, isDefault: false, defaults: closed(b.defaults ?? [], today)});
        }
    }
    return out;
}

/** a bike retired today: no longer anyone's default @param {Record<string, any>} b @param {string} today */
function retiredBike(b, today) {
    return {...b, isDefault: false, defaults: closed(b.defaults ?? [], today), retiredAt: today};
}

/**
 * The default bike of a day in a slot: a normal period covering it (the one
 * that starts latest), else an older (backfill) one.
 * @param {Array<Record<string, any>>} bikes @param {string} day @param {'indoor' | 'outdoor'} slot
 */
function defaultBikeOn(bikes, day, slot) {
    let best = null, from = '', older = true;
    for(const b of bikes) {
        if(slotOf(b) !== slot) continue;
        for(const p of b.defaults ?? []) {
            if(!(p.from <= day && (p.to == null || day <= p.to))) continue;
            if(p.older && b.startDate && day < b.startDate) continue;
            const o = !!p.older;
            if((older && !o) || (o === older && p.from >= from)) { best = b; from = p.from; older = o; }
        }
    }
    return best;
}

/**
 * The bike a ride counts for, or null.
 * @param {Record<string, any>} ride a merged summary
 * @param {Array<Record<string, any>>} bikes
 * @param {Map<string, string>} chosen ride id -> bikeId ('none': no bike)
 */
function bikeOf(ride, bikes, chosen = new Map()) {
    for(const id of [ride.id, ...(ride.mergedIds ?? [])]) {
        const c = chosen.get(id);
        if(c === 'none') return null;
        if(c) return bikes.find((b) => b.id === c) ?? null;
    }
    if(!ride.day) return null;
    const b = defaultBikeOn(bikes, ride.day, isIndoor(ride) ? 'indoor' : 'outdoor');
    return b && (!b.startDate || ride.day >= b.startDate) ? b : null;
}

/** km of a ride @param {Record<string, any>} r */
const kmOf = (r) => (num(r.distance) && r.distance > 0 ? r.distance / 1000 : 0);
/** seconds of a ride: moving time where the source gave one @param {Record<string, any>} r */
const secondsOf = (r) => (num(r.movingTime) && r.movingTime > 0 ? r.movingTime : num(r.duration) && r.duration > 0 ? r.duration : 0);

/**
 * Each bike with its km, hours, rides, km since its last service and warning
 * ('serviceSoon' from 90 %, 'service' from 100 % of its interval). Cycling
 * rides only, hidden ones left out.
 * @param {Array<Record<string, any>>} bikes
 * @param {Array<Record<string, any>>} rides merged summaries (history.summaries)
 * @param {Map<string, string>} chosen
 */
function bikeTotals(bikes, rides, chosen = new Map()) {
    /** @type {Map<string, {km: number, seconds: number, rides: number, since: number}>} */
    const sum = new Map(bikes.map((b) => [b.id, {km: 0, seconds: 0, rides: 0, since: 0}]));
    for(const r of rides) {
        if(r.hidden || familyOf(r) !== 'cycling') continue;
        const b = bikeOf(r, bikes, chosen);
        if(!b) continue;
        const t = /** @type {{km: number, seconds: number, rides: number, since: number}} */ (sum.get(b.id));
        t.km += kmOf(r);
        t.seconds += secondsOf(r);
        t.rides += 1;
        if(!b.servicedAt || (num(r.start) && r.start > b.servicedAt)) t.since += kmOf(r);
    }
    return bikes.map((b) => {
        const t = sum.get(b.id) ?? {km: 0, seconds: 0, rides: 0, since: 0};
        const initial = num(b.initialKm) ? b.initialKm : 0;
        const sinceService = km1(t.since + (b.servicedAt ? 0 : initial));
        const interval = num(b.serviceKm) && b.serviceKm > 0 ? b.serviceKm : null;
        const share = interval ? sinceService / interval : null;
        const warning = b.retiredAt || share == null ? null : share >= 1 ? 'service' : share >= WARN_AT ? 'serviceSoon' : null;
        return {bike: b, km: km1(initial + t.km), hours: Math.round(t.seconds / 360) / 10, rides: t.rides,
            sinceService, serviceKm: interval, share, warning};
    });
}

export { TYPES, WARN_AT, slotOf, bikeProblem, newBike, withDefaultBike, retiredBike, defaultBikeOn, bikeOf, bikeTotals };
