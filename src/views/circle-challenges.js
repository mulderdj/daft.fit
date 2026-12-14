// @ts-check
//
// Challenges in a circle: a card with the challenge's emblem, goals and who
// joined, and Join, which keeps the signed definition (v1 or v2, plus any
// encrypted asset or child definitions) among the rider's joined challenges
// and tells the circle.

import './challenge-details.js';
import './challenge-standings.js';
import {sha256} from '@noble/hashes/sha2.js';
import { bytesToHex } from '@noble/hashes/utils.js';
import { shareCircles, challenges } from '../daft-backend/index.js';
import { circlePostCoordinate } from '../daft-protocol/circles.js';
import { parseChallenge } from '../daft-protocol/challenges.js';
import { t } from '../i18n/index.js';
import { esc } from './training/format.js';
import { emblemSvg } from './emblem.js';
import { goalsText } from './challenges-panel.js';
import { renderWorkoutSvg } from './challenge-studio.js';
import { decodePolyline } from '../daft-protocol/challenges.js';
import { whoOf } from './circle-rides.js';
import { xf } from '../functions.js';

/** @typedef {import('../daft-backend/share-circles.js').CircleNote} CircleNote */

/** the challenge a note carries, checked @param {CircleNote} n */
const challengeOf = n => (n.challenge ? parseChallenge(n.challenge) : null);

/**
 * Who joined: whoever posted it, and each member who said so; and whether
 * this rider has joined it.
 * @param {CircleNote} n
 */
function joinedTo(n, all = shareCircles.rsvps()) {
    const answers = (all.get(circlePostCoordinate(n)) ?? []).filter(a => a.answer === 'joined' && a.author !== n.author);
    const joined = [{author: n.author, by: n.by}, ...answers.map(a => ({author: a.author, by: a.by}))];
    const c = challengeOf(n);
    const mine = shareCircles.isMine(n)
        || answers.some(a => shareCircles.isMine(a))
        || (!!c && (challenges.isJoined?.(c.coordinate) ?? Boolean(challenges.definition(c.coordinate))));
    return {joined, mine};
}

/**
 * A segment's line with its heights (spread along it), for the feed tile's map; null for another kind.
 * @param {CircleNote} n @returns {{id: string, load: () => Promise<Array<{lat: number, lon: number, altitude: number | null}>>} | null}
 */
function challengeTrack(n) {
    const b = challengeOf(n)?.spec?.block;
    if(b?.kind !== 'segment' || !b.polyline) return null;
    return {id: `seg:${b.polyline.length}:${b.polyline.slice(0, 32)}`, load: async () => {
        const pts = decodePolyline(b.polyline), e = Array.isArray(b.elevation) ? b.elevation : [];
        return pts.map((p, i) => ({...p, altitude: e.length > 1 ? e[Math.round((i * (e.length - 1)) / Math.max(1, pts.length - 1))] : null}));
    }};
}

/**
 * The feed tile's pictures besides its photos: a segment on the map (challengeTrack),
 * else the workout's steps; the emblem in the corner. With nothing to draw, the emblem itself.
 * @param {CircleNote} n @returns {{art: string, badge: string}}
 */
function challengeArt(n) {
    const c = challengeOf(n);
    if(!c) return {art: '', badge: ''};
    const b = c.spec?.block;
    let art = '';
    try { if(b?.kind === 'workout' && b.steps?.length) art = renderWorkoutSvg(b.steps, t('ch.det.steps')); } catch { /* a picture is a nicety */ }
    if(!art && !challengeTrack(n)) return {art: `<span class="cc-bigemblem">${emblemSvg(c.rules, {size: 72})}</span>`, badge: ''};
    return {art, badge: emblemSvg(c.rules, {size: 32})};
}

const JOINED_ICON = '<svg class="icon cc-joined__icon" aria-hidden="true"><use href="#icon-check"></use></svg>';

/** Join, or that the rider did, for the tile's bar. @param {CircleNote} n */
function joinHtml(n) {
    if(!challengeOf(n)) return '';
    return joinedTo(n).mine ? `<span class="cc-joined">${JOINED_ICON}${esc(t('ccha.youJoined'))}</span>`
        : `<button type="button" class="btn btn--primary cc-join" data-join>${esc(t('ccha.join'))}</button>`;
}

/** The top three, under the tile. @param {CircleNote} n */
function standingsHtml(n) {
    const c = challengeOf(n);
    return c ? `<challenge-standings data-top="3" data-circle="${esc(n.circle)}" data-event="${esc(JSON.stringify(c.event))}"></challenge-standings>` : '';
}

/**
 * The card: emblem, title, tier and goals, who joined, Join. The feed's tile
 * (short) has the words only: its pictures, Join and standings go around them.
 * @param {CircleNote} n @param {boolean} [short]
 */
function challengeHtml(n, short = false) {
    const c = challengeOf(n);
    if(!c) return '';
    const r = c.rules, {joined, mine} = joinedTo(n);
    const count = t(joined.length === 1 ? 'ccha.oneJoined' : 'ccha.nJoined', {n: joined.length});
    if(short) return `<div class="cc cc--tile">
        <p class="cc-title">${esc(r.title)}</p>
        <p class="cc-goals">${esc([t(`ch.tier.${r.tier}`), goalsText(c)].filter(Boolean).join(' · '))}</p>
        ${r.description ? `<p class="cc-desc">${esc(r.description)}</p>` : ''}
        <p class="cc-count">${esc(count)}</p>
    </div>`;
    return `<div class="cc">
        <span class="cc-emblem" aria-hidden="true">${emblemSvg(r, {size: 56})}</span>
        <div class="cc-text">
            <p class="cc-title">${esc(r.title)}</p>
            <p class="cc-goals">${esc([t(`ch.tier.${r.tier}`), goalsText(c)].filter(Boolean).join(' · '))}</p>
            ${r.description ? `<p class="cc-desc">${esc(r.description)}</p>` : ''}
            <p class="cc-count">${esc(count)}${short ? '' : `: ${esc(joined.map(j => whoOf(j)).join(', '))}`}</p>
        </div>
        ${mine ? `<p class="cc-joined">${JOINED_ICON}${esc(t('ccha.youJoined'))}</p>`
            : `<button type="button" class="btn btn--primary cc-join" data-join>${esc(t('ccha.join'))}</button>`}
    </div>${`<challenge-details data-event="${esc(JSON.stringify(c.event))}" data-by="${esc(n.author ? whoOf(n) : '')}"${n.asset ? ` data-asset="${esc(JSON.stringify({sha256: n.asset.sha256, key: n.asset.key}))}"` : ''}></challenge-details>
    <challenge-standings data-circle="${esc(n.circle)}" data-event="${esc(JSON.stringify(c.event))}"></challenge-standings>`}`;
}

/** Join: the challenge (and any encrypted circle asset / child definitions) kept & joined here, the circle told. @param {CircleNote} n */
async function join(n) {
    if(!n.challenge) throw new Error('Not a challenge');
    if(Array.isArray(n.children)) {
        for(const child of n.children) {
            try { challenges.keepDefinition(child, {join: true}); } catch { /* ignore invalid child */ }
        }
    }
    challenges.keepDefinition(n.challenge, {join: true});
    if(n.asset) {
        const bytes = await shareCircles.fetchFile({sha256: n.asset.sha256, key: n.asset.key});
        if(bytesToHex(sha256(bytes)) !== n.asset.plainSha256) {
            throw new Error('The challenge file did not match its signed definition');
        }
        await challenges.putAsset(bytes);
    }
    await shareCircles.rsvp(n, 'joined');
}

/**
 * A challenge the organiser edited, as it came in a circle post: kept here in
 * place of the one before (when the rider has it), with its file. Medals
 * already earned stay, marked as under the earlier rules.
 * @param {CircleNote} n
 */
async function adoptEdited(n) {
    const c = challengeOf(n);
    if(!c || !challenges.definition(c.coordinate)) return false;
    if(n.asset && c.blob && !(await challenges.getAsset(c.blob.sha256).catch(() => null))) {
        const bytes = await shareCircles.fetchFile({sha256: n.asset.sha256, key: n.asset.key});
        if(bytesToHex(sha256(bytes)) !== n.asset.plainSha256) return false;
        await challenges.putAsset(bytes);
    }
    challenges.keepDefinition(n.challenge);
    return true;
}

if(typeof window !== 'undefined') {
    xf.sub('circles:updated', async (/** @type {CircleNote[]} */ notes) => {
        let any = false;
        for(const n of notes) if(n.type === 'challenge') any = (await adoptEdited(n).catch(() => false)) || any;
        if(any) xf.dispatch('challenges:changed', Date.now());
    });
}

export { adoptEdited, challengeOf, joinedTo, challengeHtml, challengeArt, challengeTrack, joinHtml, standingsHtml, join };
