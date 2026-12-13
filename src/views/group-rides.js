// @ts-check
//
// Group rides in a circle: who comes, the calendar entry of a rider who does
// (a C event, so it counts like a training ride, never as a goal to taper
// for), and an organiser's route file read for its distance, climb and map.
//

import { shareCircles } from '../daft-backend/index.js';
import { circlePostCoordinate } from '../daft-protocol/circles.js';
import { history } from '../training/history.js';
import { routeFile } from '../workouts/route-file.js';
import { localCourse } from '../fit/local-course.js';
import { dateLocale, t } from '../i18n/index.js';
import { circleRideId, circleOf, whoOf, fmtDistance, fmtClimb } from './circle-rides.js';
import { esc } from './training/format.js';
import { xf } from '../functions.js';
import { routeForEvent } from '../training/event-route.js';

/** @typedef {import('./circle-rides.js').CircleNote} CircleNote */
/** @typedef {{author: string, by: string}} Rider */

/**
 * Who comes: the organiser unless they said no, and each member whose newest
 * answer is going; and the rider's own answer (the organiser's is going).
 * @param {CircleNote} n
 * @returns {{going: Rider[], mine: 'going' | 'no' | null}}
 */
function goingTo(n, all = shareCircles.rsvps()) {
    const answers = all.get(circlePostCoordinate(n)) ?? [];
    const said = new Map(answers.map(a => [a.author, a]));
    /** @type {Rider[]} */
    const going = said.get(n.author)?.answer === 'no' ? [] : [{author: n.author, by: n.by}];
    for(const a of answers) if(a.answer === 'going' && a.author !== n.author) going.push({author: a.author, by: a.by});
    const own = /** @type {'going' | 'no' | undefined} */ (answers.find(a => shareCircles.isMine(a) && a.answer !== 'joined')?.answer);
    return {going, mine: own ?? (shareCircles.isMine(n) ? 'going' : null)};
}

/** the day of a moment, where the rider is @param {number} ms */
function dayOf(ms) {
    const d = new Date(ms);
    return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Puts a group ride in the rider's calendar, once. @param {CircleNote} n */
async function planGroupRide(n) {
    const r = n.ride, id = circleRideId(n);
    if(!r || (await history.planEntries()).some(e => e.groupRide === id)) return;
    const time = new Date(r.startAt).toLocaleTimeString(dateLocale(), {hour: '2-digit', minute: '2-digit'});
    const entry = await history.addGoalEvent(dayOf(r.startAt), {
        name: r.title, priority: 'C', eventType: 'group-ride',
        notes: [time, r.place, circleOf(n)].filter(Boolean).join(' · ').slice(0, 500),
    }, id);
    // its route goes along once it is here (never holding up the calendar), so the
    // calendar draws it, also offline or once out of the circle
    groupRouteOf(n).then(route => (route && entry?.id ? history.updateGoalEvent(entry.id, {route}) : null)).catch(() => {});
}

/** A group ride's route, small, for its calendar event; null without one (or when it can't be had). @param {CircleNote} n */
async function groupRouteOf(n) {
    const route = n.ride?.route;
    if(!route) return null;
    try {
        const read = readRoute(await shareCircles.fetchFile(route), `route.${route.format}`);
        return routeForEvent(read.track, {name: read.name || route.name, distanceM: route.distanceM, climbM: route.climbM});
    } catch { return null; }
}

/** Takes a group ride out of the rider's calendar. @param {CircleNote} n */
async function unplanGroupRide(n) {
    const id = circleRideId(n);
    for(const e of await history.planEntries()) if(e.groupRide === id) await history.removeGoalEvent(e.id);
}

/** A group ride that moved (or was renamed): its day in the calendar follows, where it is. @param {CircleNote} n */
async function replanGroupRide(n) {
    const id = circleRideId(n);
    if(!(await history.planEntries()).some(e => e.groupRide === id)) return;
    await unplanGroupRide(n);
    await planGroupRide(n);
}

/** Going or not: the answer goes to the circle, the ride in or out of the calendar. @param {CircleNote} n @param {'going' | 'no'} answer */
async function answer(n, answer) {
    await shareCircles.rsvp(n, answer);
    await (answer === 'going' ? planGroupRide(n) : unplanGroupRide(n));
}

/** @param {ReturnType<typeof localCourse.fromTrack>} course */
function climbOf(course) {
    let up = 0;
    const pts = course.pointsSimplified?.length ? course.pointsSimplified : course.points;
    for(let i = 1; i < pts.length; i++) up += Math.max(0, pts[i].y - pts[i - 1].y);
    return up;
}

/**
 * A route file read: its format, name, distance, climb and track.
 * @param {Uint8Array} bytes @param {string} [fileName]
 */
function readRoute(bytes, fileName = '') {
    const fit = /\.fit$/i.test(fileName) || (bytes.length > 12 && String.fromCharCode(...bytes.slice(8, 12)) === '.FIT');
    const text = fit ? '' : new TextDecoder().decode(bytes);
    if(!fit && !routeFile.isRoute(text, fileName)) throw new Error(t('cgroup.badRoute'));
    const course = fit ? localCourse.decode(bytes, fileName) : routeFile.parse(text, fileName);
    const toDeg = fit ? (/** @type {number} */ v) => v * (180 / 2 ** 31) : (/** @type {number} */ v) => v;
    const track = course.points.filter(p => Number.isFinite(p.position_lat) && Number.isFinite(p.position_long))
        .map(p => ({lat: toDeg(/** @type {number} */ (p.position_lat)), lon: toDeg(/** @type {number} */ (p.position_long)), altitude: p.y, distance: p.distance}));
    if(!(course.meta.distance > 0) || track.length < 2) throw new Error(t('cgroup.badRoute'));
    const format = /** @type {'gpx' | 'tcx' | 'fit'} */ (fit ? 'fit' : /<TrainingCenterDatabase[\s>]/.test(text.slice(0, 2000)) ? 'tcx' : 'gpx');
    return {format, name: course.meta.name, distanceM: course.meta.distance, climbM: climbOf(course), track};
}

/**
 * When, where, the route's figures, who comes and the rider's answer, with
 * Going / Not going (a ride that has started takes no answers).
 * @param {CircleNote} n @param {boolean} [short] the feed's card: who comes as a count
 */
function groupRideHtml(n, short = false) {
    const r = n.ride;
    if(!r) return '';
    const {going} = goingTo(n);
    const when = new Date(r.startAt).toLocaleString(dateLocale(), {weekday: 'long', day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit'});
    const route = r.route ? [r.route.name, fmtDistance(r.route.distanceM), r.route.climbM ? `↑ ${fmtClimb(r.route.climbM)}` : ''].filter(Boolean).join(' · ') : '';
    return `<div class="cg">
        <p class="cg-title">${esc(r.title)}</p>
        <p class="cg-when">${esc(when)}</p>
        ${r.place ? `<p class="cg-place">${esc(t('cgroup.meet', {place: r.place}))}</p>` : ''}
        ${route ? `<p class="cg-route">${esc(route)}</p>` : ''}
        <p class="cg-count">${esc(t(going.length === 1 ? 'cgroup.oneGoing' : 'cgroup.nGoing', {n: going.length}))}${short || !going.length ? '' : `: ${esc(going.map(g => whoOf(g)).join(', '))}`}</p>
        ${short ? '' : answersHtml(n)}
    </div>`;
}

/** Going or not, while the ride is still to come; nothing after. @param {CircleNote} n */
function answersHtml(n) {
    if(!n.ride || n.ride.startAt <= Date.now()) return '';
    const {mine} = goingTo(n);
    const button = (/** @type {'going' | 'no'} */ to) => `<button type="button" class="btn ${mine === to ? 'btn--primary' : 'btn--secondary'} cg-answer"
        data-rsvp="${to}" aria-pressed="${mine === to}">${esc(t(to === 'going' ? 'cgroup.going' : 'cgroup.notGoing'))}</button>`;
    return `<div class="cluster cg-answers">${button('going')}${button('no')}</div>`;
}

/**
 * What changed, told once: a group ride with its new start and meeting place.
 * @param {CircleNote} n
 */
function changedText(n) {
    if(!n.ride) return t('cpost.changedPost', {who: whoOf(n)});
    const when = new Date(n.ride.startAt).toLocaleString(dateLocale(), {weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});
    return t('cgroup.changed', {who: whoOf(n), title: n.ride.title, when: [when, n.ride.place].filter(Boolean).join(', ')});
}

// posts others changed: the rider is told, and a group ride in their calendar moves with it
if(typeof window !== 'undefined') {
    xf.sub('circles:updated', async (/** @type {CircleNote[]} */ notes) => {
        for(const n of notes) if(n.ride) await replanGroupRide(n).catch(() => {});
        const text = notes.length === 1 ? changedText(notes[0]) : t('cpost.changedMany', {n: notes.length});
        xf.dispatch('ui:toast', {text, duration: 8000});
    });
}

export { changedText, groupRouteOf, goingTo, groupRideHtml, answersHtml, planGroupRide, replanGroupRide, unplanGroupRide, answer, readRoute, dayOf };
