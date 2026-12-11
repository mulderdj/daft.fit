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
import { renderSegmentSvg, renderWorkoutSvg } from './challenge-studio.js';
import { decodePolyline } from '../daft-protocol/challenges.js';
import { elevationProfileSvg } from './charts/elevation-profile.js';
import { whoOf } from './circle-rides.js';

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
 * A small picture of what the challenge asks, drawn from its signed definition
 * only (no map tiles, nothing fetched): a segment's elevation profile or its
 * line, a workout's steps.
 * @param {any} c a parsed challenge
 */
function thumbHtml(c) {
    const b = c.spec?.block;
    try {
        if(b?.kind === 'segment' && Array.isArray(b.elevation) && b.elevation.length > 1) {
            const e = b.elevation;
            return elevationProfileSvg(e.map((/** @type {number} */ alt, /** @type {number} */ i) => ({d: (b.lengthM * i) / (e.length - 1), alt})), {label: t('ch.studio.profile')});
        }
        if(b?.kind === 'segment' && b.polyline) return renderSegmentSvg(decodePolyline(b.polyline), c.rules.title);
        if(b?.kind === 'workout' && b.steps?.length) return renderWorkoutSvg(b.steps, t('ch.det.steps'));
    } catch { /* a picture is a nicety */ }
    return '';
}

/** The card: emblem, title, tier and goals, who joined, Join. @param {CircleNote} n @param {boolean} [short] who joined as a count */
function challengeHtml(n, short = false) {
    const c = challengeOf(n);
    if(!c) return '';
    const r = c.rules, {joined, mine} = joinedTo(n), thumb = short ? thumbHtml(c) : '';
    const count = t(joined.length === 1 ? 'ccha.oneJoined' : 'ccha.nJoined', {n: joined.length});
    return `<div class="cc">
        <span class="cc-emblem" aria-hidden="true">${emblemSvg(r, {size: 56})}</span>
        <div class="cc-text">
            <p class="cc-title">${esc(r.title)}</p>
            <p class="cc-goals">${esc([t(`ch.tier.${r.tier}`), goalsText(c)].filter(Boolean).join(' · '))}</p>
            ${r.description ? `<p class="cc-desc">${esc(r.description)}</p>` : ''}
            <p class="cc-count">${esc(count)}${short ? '' : `: ${esc(joined.map(j => whoOf(j)).join(', '))}`}</p>
        </div>
        ${mine ? `<p class="cc-joined">${esc(t('ccha.youJoined'))}</p>`
            : `<button type="button" class="btn btn--primary cc-join" data-join>${esc(t('ccha.join'))}</button>`}
    </div>${short ? `${thumb ? `<div class="cc-thumb">${thumb}</div>` : ''}
    <challenge-standings data-top="3" data-circle="${esc(n.circle)}" data-event="${esc(JSON.stringify(c.event))}"></challenge-standings>` : `<challenge-details data-event="${esc(JSON.stringify(c.event))}" data-by="${esc(n.author ? whoOf(n) : '')}"${n.asset ? ` data-asset="${esc(JSON.stringify({sha256: n.asset.sha256, key: n.asset.key}))}"` : ''}></challenge-details>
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

export { challengeOf, joinedTo, challengeHtml, join };
