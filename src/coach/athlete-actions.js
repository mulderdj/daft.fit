// @ts-check
//
// Planning for a shared athlete (sharing, with the plan permission): the day
// dialog's plan actions, written to the athlete's plan on the account server.
// The server labels each entry with who planned it. New and moved workouts go
// through the same checks as the AI coach (server/mcp/plan.js); what they find
// is shown, and the coach decides. Past days and days already ridden are
// refused.
//

import { xf } from '../functions.js';
import { uuid } from '../storage/uuid.js';
import { readiness } from '../training/readiness.js';
import { countable } from '../training/merge.js';
import { today as localToday } from '../training/dates.js';
import { normalizeGoalEvent } from '../training/season.js';
import { checkPlan } from '../../server/mcp/plan.js';

// what the checks say, for a person: the finding up to its advice for an AI
// app, without entry ids
function plain(message) {
    const s = String(message).split(';')[0].replace(/ \([0-9a-z-]{8,}\)/gi, '').trim();
    return /[.!?]$/.test(s) ? s : `${s}.`;
}

/**
 * @param {{api: any, source: any, confirm: (opts: any) => Promise<boolean>,
 *   toZwo?: (workout: any) => string | null, today?: () => string}} options
 */
function createAthleteActions({api, source, confirm, toZwo = () => null, today = localToday}) {
    const as = {athlete: source.athlete.id};

    function changed() {
        source.refresh();
        xf.dispatch('training:changed', Date.now());
    }

    // the stored form of an entry, as the app sends it
    function storable(entry) {
        const {id, updatedAt, deleted, dirty, plannedBy, ...data} = entry;
        return data;
    }

    async function put(id, data) {
        await api.put(`/me/plan/${encodeURIComponent(id)}`, {data}, as);
        changed();
    }

    async function entryById(id) {
        return (await source.planEntries()).find(e => e.id === id) ?? null;
    }

    // true when the coach goes ahead
    async function checked(change) {
        const [p, summaries, entries, days] = await Promise.all([
            source.profile(), source.summaries(), source.planEntries(), source.wellnessDays()]);
        const t = today();
        const list = countable(summaries);
        const verdict = readiness({today: t, days, summaries: list, ftp: p.ftp});
        const ctx = {today: t, ftp: p.ftp, summaries: list, entries, verdict};
        const findings = checkPlan(ctx, change, {}).findings ?? [];
        const blocking = findings.find(f => f.rule === 'day' && /in the past|already has a ride/.test(f.message));
        if(blocking) {
            await confirm({title: 'Can\'t plan that day', message: plain(blocking.message), confirmLabel: 'OK', cancelLabel: 'Close'});
            return false;
        }
        if(findings.length === 0) return true;
        return confirm({
            title: 'Check this plan',
            message: findings.map(f => plain(f.message)).join(' '),
            confirmLabel: 'Plan anyway',
        });
    }

    async function zwoOf(workout) {
        try { return toZwo(workout) || null; } catch(e) { return null; }
    }

    return Object.freeze({
        async addPlanEntry(day, workout) {
            if(!(await checked({add: [{day, workout}]}))) return null;
            const data = {day, workout: JSON.parse(JSON.stringify(workout ?? null)), rideId: null,
                          origin: 'auuki', zwo: await zwoOf(workout), name: workout?.meta?.name ?? null};
            await put(uuid(), data);
            return data;
        },
        async movePlanEntry(id, day) {
            const e = await entryById(id);
            if(!e) return;
            if(!(await checked({move: new Map([[id, day]])}))) return;
            await put(id, {...storable(e), day});
        },
        async removePlanEntry(id) {
            await api.delete(`/me/plan/${encodeURIComponent(id)}`, as);
            changed();
        },
        async addGoalEvent(day, event) {
            const norm = normalizeGoalEvent(event);
            await put(uuid(), {day, kind: 'event', event: norm, workout: null, zwo: null, rideId: null, origin: 'auuki', name: norm.name});
        },
        async updateGoalEvent(id, patch = {}) {
            const e = await entryById(id);
            if(!e) return;
            const day = typeof patch.day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(patch.day) ? patch.day : e.day;
            const norm = normalizeGoalEvent({...e.event, ...patch});
            await put(id, {...storable(e), day, kind: 'event', event: norm, workout: null, zwo: null, name: norm.name});
        },
        async removeGoalEvent(id) {
            await api.delete(`/me/plan/${encodeURIComponent(id)}`, as);
            changed();
        },
    });
}

export { createAthleteActions, plain };
