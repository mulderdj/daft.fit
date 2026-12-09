// @ts-check
//
// Challenges in a circle: a card with the challenge's emblem, goals and who
// joined, and Join, which keeps the signed definition among the rider's
// challenges (as an invite link would) and tells the circle.
//

import { shareCircles, challenges } from '../daft-backend/index.js';
import { circlePostCoordinate } from '../daft-protocol/circles.js';
import { parseChallenge } from '../daft-protocol/challenges.js';
import { t } from '../i18n/index.js';
import { esc } from './training/format.js';
import { emblemSvg } from './emblem.js';
import { goalsText } from './challenges-panel.js';
import { whoOf } from './circle-rides.js';

/** @typedef {import('./circle-rides.js').CircleNote} CircleNote */

/** the challenge a note carries, checked @param {CircleNote} n */
const challengeOf = n => (n.challenge ? parseChallenge(n.challenge) : null);

/**
 * Who joined: whoever posted it, and each member who said so; and whether
 * this rider has it among their challenges.
 * @param {CircleNote} n
 */
function joinedTo(n, all = shareCircles.rsvps()) {
    const answers = (all.get(circlePostCoordinate(n)) ?? []).filter(a => a.answer === 'joined' && a.author !== n.author);
    const joined = [{author: n.author, by: n.by}, ...answers.map(a => ({author: a.author, by: a.by}))];
    const c = challengeOf(n);
    const mine = shareCircles.isMine(n) || answers.some(a => shareCircles.isMine(a)) || (!!c && !!challenges.definition(c.coordinate));
    return {joined, mine};
}

/** The card: emblem, title, tier and goals, who joined, Join. @param {CircleNote} n @param {boolean} [short] who joined as a count */
function challengeHtml(n, short = false) {
    const c = challengeOf(n);
    if(!c) return '';
    const r = c.rules, {joined, mine} = joinedTo(n);
    const count = t(joined.length === 1 ? 'ccha.oneJoined' : 'ccha.nJoined', {n: joined.length});
    return `<div class="cc">
        <span class="cc-emblem" aria-hidden="true">${emblemSvg(r, {size: 56})}</span>
        <div class="cc-text">
            <p class="cc-title">${esc(r.title)}</p>
            <p class="cc-goals">${esc([t(`ch.tier.${r.tier}`), goalsText(r)].filter(Boolean).join(' · '))}</p>
            ${r.description ? `<p class="cc-desc">${esc(r.description)}</p>` : ''}
            <p class="cc-count">${esc(count)}${short ? '' : `: ${esc(joined.map(j => whoOf(j)).join(', '))}`}</p>
        </div>
        ${mine ? `<p class="cc-joined">${esc(t('ccha.youJoined'))}</p>`
            : `<button type="button" class="btn btn--primary cc-join" data-join>${esc(t('ccha.join'))}</button>`}
    </div>`;
}

/** Join: the challenge kept here, the circle told. @param {CircleNote} n */
async function join(n) {
    if(!n.challenge) throw new Error('Not a challenge');
    challenges.keepDefinition(n.challenge);
    await shareCircles.rsvp(n, 'joined');
}

export { challengeOf, joinedTo, challengeHtml, join };
