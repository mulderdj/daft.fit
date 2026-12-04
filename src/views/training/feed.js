//
// The Feed page's lists:
//   <next-up>        the next planned workouts (and the next goal event);
//                    a tap opens that day
//   <activity-feed>  every activity, newest first, 20 at a time: name, date,
//                    sport, duration, load, NP, time in zones, comments, and
//                    Analyse; a tap on the day opens the day dialog
//
// data = {today, summaries (countable), plan, comments, ftp}
//

import { planStatus, plannedTss, isGoalEvent } from '../../training/plan.js';
import { goalEventsFromPlan } from '../../training/season.js';
import { openRide } from '../analysis/open-ride.js';
import './ride-thumb.js';
import { coachView } from '../../coach/viewing.js';
import { riders } from '../../riders.js';
import { isValidAvatar } from '../../avatar.js';
import { esc, fmtDuration, fmtDay, fmtTss, sportLabelFor, loadTag, loadTitle } from './format.js';
import { familyOf, subSportName } from '../../training/sports.js';

const PAGE = 20;
const NEXT = 3;

function zoneBar(r) {
    const zones = (r.zoneSeconds ?? []).map((s, i) => ({zone: i + 1, s: Number(s) || 0})).filter(z => z.s > 0);
    if(zones.length === 0) return '';
    return `<div class="dd-zones af-zones" aria-hidden="true">${
        zones.map(z => `<span class="dd-zone" data-zone="${z.zone}" style="flex-grow: ${z.s}"></span>`).join('')}</div>`;
}

const openDay = (el, day) => el.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day}}));

class NextUp extends HTMLElement {
    set data(d) { this._data = d; this.render(); }
    get data() { return this._data; }
    connectedCallback() {
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('click', e => {
                const b = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-day]');
                if(b) openDay(this, b.getAttribute('data-day'));
            });
        }
        this.render();
    }
    render() {
        const d = this._data;
        if(!d || !this.isConnected) return;
        const t = d.today;
        const next = (d.plan ?? [])
            .filter(e => !e.deleted && !isGoalEvent(e) && e.day >= t && planStatus(e, t) === 'planned')
            .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0))
            .slice(0, NEXT);
        const goal = goalEventsFromPlan(d.plan ?? []).find(g => g.day >= t);
        const when = day => (day === t ? 'Today' : fmtDay(day, {weekday: 'short', day: 'numeric', month: 'short'}));
        const row = (day, title, meta) => `<li><button type="button" class="list-row nu-row" data-day="${esc(day)}">
                <span class="nu-when">${esc(when(day))}</span>
                <span class="list-row__main"><span class="list-row__title">${title}</span><span class="list-row__meta">${meta}</span></span>
            </button></li>`;
        const items = next.map(e => row(e.day, esc(e.workout?.meta?.name ?? e.name ?? 'Workout'),
            `${e.workout ? `${Math.round(plannedTss(e.workout, d.ftp))} TSS` : ''}${e.plannedBy?.name ? ` · by ${esc(e.plannedBy.name)}` : ''}`));
        if(goal) items.push(row(goal.day, `<span class="badge cal-goal__prio" data-priority="${esc(goal.priority)}">${esc(goal.priority)}</span> ${esc(goal.name)}`, 'Goal event'));
        this.innerHTML = `<h2 class="card__title">Next up</h2>
            ${items.length ? `<ul class="nu-list">${items.join('')}</ul>` :
                '<p class="card__note">Nothing planned. Plan workouts on the Plan page.</p>'}`;
    }
}

// whose ride this is: its athlete in a coach's team feed, the athlete a
// coach is viewing, else this rider
function rider(ride) {
    const athlete = ride?.athlete ?? coachView.viewing()?.athlete;
    const r = athlete ? {name: athlete.name || athlete.displayName || athlete.username || 'Athlete'} : riders.current();
    const name = String(r?.name ?? 'Rider');
    const avatar = isValidAvatar(r?.avatar) ? `<img src="${r.avatar}" alt="">` : esc(name.trim().charAt(0).toUpperCase() || '?');
    return {name, avatar};
}

class ActivityFeed extends HTMLElement {
    set data(d) { this._data = d; this.render(); }
    get data() { return this._data; }
    connectedCallback() {
        this.shown = PAGE;
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('click', e => {
                const t = /** @type {HTMLElement} */ (e.target);
                // the card opens the ride, its notes and analyses on the ride page
                if(t?.closest?.('[data-more]')) { this.shown += PAGE; this.render(); return; }
                const analyse = t?.closest?.('[data-analyse]');
                if(!analyse) return;
                // a ride in the team feed: its athlete's data for the ride page
                const athlete = analyse.closest('[data-athlete]')?.getAttribute('data-athlete');
                if(athlete) coachView.peek(athlete);
                openRide(analyse.getAttribute('data-analyse'), 'training');
            });
        }
        this.render();
    }
    render() {
        const d = this._data;
        if(!d || !this.isConnected) return;
        const all = [...(d.summaries ?? [])].sort((a, b) => (b.start ?? 0) - (a.start ?? 0) || (a.day < b.day ? 1 : -1));
        // a ride's notes: its own thread and its day's general comments
        const comments = [...(d.comments ?? [])].sort((a, b) => (a.createdAt ?? 0) - (b.createdAt ?? 0));
        // (in a team feed, only that athlete's)
        const notesOf = r => comments.filter(c => (!r.athlete || c.athlete?.id === r.athlete.id) && (c.rideId === r.id || (!c.rideId && c.day === r.day)));
        const list = all.slice(0, this.shown);
        if(list.length === 0) { this.innerHTML = ''; return; }
        this.innerHTML = `<h2 class="af-title">Activities</h2>
            <ol class="af-list">${list.map(r => {
                const sport = subSportName(r) || sportLabelFor(r);
                const tag = loadTag(r.loadSource);
                const notes = notesOf(r), n = notes.length, latest = notes.at(-1);
                const who = rider(r);
                return `<li class="card af-item" data-family="${familyOf(r)}" data-analyse="${esc(r.id)}"${r.athlete ? ` data-athlete="${esc(r.athlete.id)}"` : ''}>
                    <button type="button" class="af-main" data-analyse="${esc(r.id)}" aria-label="${esc(`${r.name ?? 'Activity'}, ${fmtDay(r.day, {weekday: 'long', day: 'numeric', month: 'long'})}: analyse`)}">
                        <span class="af-head">
                            <span class="af-avatar" aria-hidden="true">${who.avatar}</span>
                            <span class="af-who">${esc(who.name)}</span>
                            <span class="af-date">${esc(fmtDay(r.day, {weekday: 'short', day: 'numeric', month: 'short'}))}${sport ? ` · ${esc(sport)}` : ''}</span>
                            ${n ? `<span class="af-notes" aria-label="${n} ${n === 1 ? 'note' : 'notes'}">💬 ${n}</span>` : ''}
                        </span>
                        <span class="af-name">${esc(r.name ?? 'Activity')}</span>
                        <span class="af-stats">
                            <span><b>${fmtDuration(r.duration)}</b></span>
                            <span><b>${fmtTss(r.tss)}</b> TSS${tag ? ` <span class="badge cal-load" title="${esc(loadTitle(r.loadSource))}">${tag}</span>` : ''}</span>
                            ${Number.isFinite(r.np) ? `<span><b>${Math.round(r.np)}</b> W NP</span>` : ''}
                            ${Number.isFinite(r.avgHr) ? `<span><b>${Math.round(r.avgHr)}</b> bpm</span>` : ''}
                            ${Number.isInteger(r.rating) ? `<span>RPE <b>${r.rating}</b></span>` : ''}
                        </span>
                        ${latest ? `<span class="af-latest"><span class="af-latest__who">${latest.role === 'ai' ? 'AI' : esc(latest.author?.name ?? '')}:</span> ${esc(latest.text)}</span>` : ''}
                    </button>
                    <ride-thumb class="af-thumb" data-id="${esc(r.id)}"${r.athlete ? ` data-athlete="${esc(r.athlete.id)}"` : ''} title="Analyse activity"></ride-thumb>
                    ${zoneBar(r)}
                </li>`;
            }).join('')}</ol>
            ${all.length > list.length ? `<button type="button" class="btn btn--secondary af-more" data-more>Show more (${all.length - list.length} older)</button>` : ''}`;
    }
}

customElements.define('next-up', NextUp);
customElements.define('activity-feed', ActivityFeed);

export { NextUp, ActivityFeed };
