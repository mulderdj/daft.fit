// @ts-check
//
// Whose training the Training and ride pages show: the rider's own (null), an
// athlete who shares theirs with this account, or all of them at once (the
// team: the Feed mixes their rides). Dispatches 'coach:viewing' with
// {athlete, health, plan, comment}, {team: [...]} or null.
//
//   open(share)       one athlete
//   openTeam(shares)  every athlete (Feed only; Plan and Progress ask for one)
//   peek(athleteId)   one athlete from the team, e.g. to open a ride; the
//                     team comes back when a Training page shows again
//   close()           the rider's own training
//

import { xf } from '../functions.js';
import { api } from '../account/api.js';
import { models } from '../models/models.js';
import { createAthleteSource } from './athlete-source.js';
import { createAthleteActions } from './athlete-actions.js';
import { zwo } from '../workouts/zwo.js';
import { confirmAction } from '../views/confirm.js';

/** @type {null | {share: any, source: ReturnType<typeof createAthleteSource>, actions: ReturnType<typeof createAthleteActions> | null}} */
let current = null;
/** @type {null | any[]} the shares shown together (team) */
let team = null;
/** @type {null | any[]} the team to return to after peek() */
let back = null;

// one source per athlete and permissions, so its one-minute cache serves the
// team and the single view alike
const sources = new Map();
function sourceFor(share) {
    const key = `${share.athlete.id}:${share.health ? 1 : 0}`;
    if(!sources.has(key)) sources.set(key, createAthleteSource({
        api,
        athlete: share.athlete,
        health: !!share.health,
        parseWorkout: text => models.workout.parse(text),
    }));
    return sources.get(key);
}

function entry(share) {
    const source = sourceFor(share);
    const actions = share.plan ? createAthleteActions({
        api, source, confirm: confirmAction,
        toZwo: workout => zwo.write(zwo.fromInterval(workout)),
    }) : null;
    return {share, source, actions};
}

const announce = () => xf.dispatch('coach:viewing', team ? {team: teamView()} : viewing());

/**
 * Show a shared athlete's training. `share` as GET /me/shares lists it under
 * `received` (active only).
 * @param {{id: string, athlete: {id: string, displayName: string, username: string}, health: boolean, plan: boolean, comment: boolean, status: string}} share
 */
function open(share) {
    if(!share || share.status !== 'active') return;
    current = entry(share);
    team = null;
    back = null;
    announce();
}

// every athlete at once: their rides in one feed
function openTeam(shares) {
    const active = (shares ?? []).filter(s => s?.status === 'active');
    if(active.length === 0) return close();
    current = null;
    team = active;
    back = null;
    announce();
}

// one athlete of the team for a moment (their ride); the team returns after
function peek(athleteId) {
    const was = team;
    const share = was?.find(s => s.athlete.id === athleteId);
    if(!share) return;
    open(share);
    back = was;
}

function close() {
    if(!current && !team) return;
    current = null;
    team = null;
    back = null;
    xf.dispatch('coach:viewing', null);
}

/** @returns {null | {athlete: any, health: boolean, plan: boolean, comment: boolean}} */
function viewing() {
    if(!current) return null;
    const {athlete, health, plan, comment} = current.share;
    return {athlete, health: !!health, plan: !!plan, comment: !!comment};
}

/** @returns {null | {athlete: any, health: boolean, plan: boolean, comment: boolean, source: any}[]} */
function teamView() {
    if(!team) return null;
    return team.map(s => ({athlete: s.athlete, health: !!s.health, plan: !!s.plan, comment: !!s.comment, source: sourceFor(s)}));
}

const source = () => current?.source ?? null;
// the plan actions under the plan permission, else null (read-only)
const actions = () => current?.actions ?? null;

// back on a Training page after peeking at one athlete: the team again
xf.sub('db:page', page => {
    if(back && (page === 'training' || page === 'plan' || page === 'progress')) openTeam(back);
});

// signing out ends viewing someone else and clears cached athlete sources
xf.sub('account:signed-out', () => {
    sources.clear();
    close();
});

export const coachView = { open, openTeam, peek, close, viewing, team: teamView, source, actions, sourceFor };
