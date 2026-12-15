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

import './feed.css';
import '@daft/ui/components/activity-row.js';
import { planStatus, plannedTss, isGoalEvent } from '../../training/plan.js';
import { goalEventsFromPlan } from '../../training/season.js';
import { openRide } from '../analysis/open-ride.js';
import './ride-thumb.js';
import { riders } from '../../riders.js';
import { isValidAvatar } from '../../avatar.js';
import { esc, fmtDuration, fmtDay, fmtTss, sportLabelFor, loadTag, loadTitle } from './format.js';
import { familyOf, subSportName } from '../../training/sports.js';
import { t, onLocaleChange } from '../../i18n/index.js';
import { xf } from '../../functions.js';
import { sharedIndex, sharedAudiences, sharedFilter, passes } from '../shared-with.js';

const PAGE = 20;
const NEXT = 3;

function zoneAttr(r) {
    const raw = (r.zoneSeconds ?? []).map(s => Number(s) || 0);
    return raw.some(s => s > 0) ? ` zones="${esc(JSON.stringify(raw))}"` : '';
}

const openDay = (el, day) => el.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day}}));

// newest first, by the day shown on the card, then by start time (a start
// that disagrees with its day never moves a ride out of place)
const startOf = r => (Number.isFinite(r?.start) ? r.start : 0);
const newestFirst = (a, b) => (a.day < b.day ? 1 : a.day > b.day ? -1 : startOf(b) - startOf(a));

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
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
        this.render();
    }
    disconnectedCallback() {
        if(this._unsubLocale) { this._unsubLocale(); this._unsubLocale = null; }
    }
    render() {
        const d = this._data;
        if(!d || !this.isConnected) return;
        const today = d.today;
        const next = (d.plan ?? [])
            .filter(e => !e.deleted && !isGoalEvent(e) && e.day >= today && planStatus(e, today) === 'planned')
            .sort((a, b) => (a.day < b.day ? -1 : a.day > b.day ? 1 : 0))
            .slice(0, NEXT);
        const goal = goalEventsFromPlan(d.plan ?? []).find(g => g.day >= today);
        const when = day => (day === today ? t('feed.today') : fmtDay(day, {weekday: 'short', day: 'numeric', month: 'short'}));
        const row = (day, title, meta) => `<li><button type="button" class="list-row nu-row" data-day="${esc(day)}">
                <span class="nu-when">${esc(when(day))}</span>
                <span class="list-row__main"><span class="list-row__title">${title}</span><span class="list-row__meta">${meta}</span></span>
            </button></li>`;
        const items = next.map(e => row(e.day, esc(e.workout?.meta?.name ?? e.name ?? t('feed.workout')),
            `${e.workout ? `${Math.round(plannedTss(e.workout, d.ftp))} TSS` : ''}${e.plannedBy?.name ? ` · ${esc(t('feed.by', {name: e.plannedBy.name}))}` : ''}`));
        if(goal) items.push(row(goal.day, `<span class="badge cal-goal__prio" data-priority="${esc(goal.priority)}">${esc(goal.priority)}</span> ${esc(goal.name)}`, esc(t('feed.goalEvent'))));
        this.innerHTML = `<h2 class="card__title">${esc(t('feed.nextUp'))}</h2>
            ${items.length ? `<ul class="nu-list list-reset">${items.join('')}</ul>` :
                `<p class="card__note">${esc(t('feed.nothingPlanned'))}</p>`}`;
    }
}

// whose ride this is: this rider's
function rider() {
    const r = riders.current();
    const name = String(r?.name ?? t('feed.rider'));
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
                if(t?.closest?.('[data-more]')) { this.shown += PAGE; this.render(); }
            });
            this.addEventListener('change', e => {
                const el = /** @type {HTMLSelectElement} */ (e.target);
                if(!el.matches?.('[data-shared-filter]')) return;
                sharedFilter.set(el.value);
                this.shown = PAGE;
                this.render();
                /** @type {HTMLElement | null} */ (this.querySelector('[data-shared-filter]'))?.focus();
            });
            this.addEventListener('df-select', e => {
                const row = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-analyse]');
                if(!row) return;
                openRide(row.getAttribute('data-analyse'), 'training');
            });
        }
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
        this.abort = new AbortController();
        xf.sub('share:changed', () => this.render(), {signal: this.abort.signal});
        xf.sub('feed:shared', () => { this.shown = PAGE; this.render(); }, {signal: this.abort.signal});
        this.render();
    }
    disconnectedCallback() {
        if(this._unsubLocale) { this._unsubLocale(); this._unsubLocale = null; }
        this.abort?.abort();
    }
    render() {
        const d = this._data;
        if(!d || !this.isConnected) return;
        const shared = sharedIndex();
        // only the rider's own rides can be shared: no filter in a team feed
        const team = (d.summaries ?? []).some(r => r.athlete);
        const audiences = team ? [] : sharedAudiences();
        const known = new Set(['', 'any', ...audiences.map(a => a.key)]);
        const filter = known.has(sharedFilter.get()) ? sharedFilter.get() : '';
        const filterHtml = audiences.length ? `<label class="af-filter">${esc(t('feed.sharedFilter'))}
            <select class="input" data-shared-filter>
                <option value=""${filter === '' ? ' selected' : ''}>${esc(t('feed.allActivities'))}</option>
                <option value="any"${filter === 'any' ? ' selected' : ''}>${esc(t('feed.allShared', {n: shared.size}))}</option>
                ${audiences.map(a => `<option value="${esc(a.key)}"${filter === a.key ? ' selected' : ''}>${esc(`${a.name} (${a.rides.length})`)}</option>`).join('')}
            </select></label>` : '';
        const all = [...(d.summaries ?? [])].filter(r => passes(shared.get(String(r.id)), filter)).sort(newestFirst);
        // a ride's notes: its own thread and its day's general comments
        const comments = [...(d.comments ?? [])].sort((a, b) => (a.createdAt ?? 0) - (b.createdAt ?? 0));
        // (in a team feed, only that athlete's)
        const notesOf = r => comments.filter(c => (!r.athlete || c.athlete?.id === r.athlete.id) && (c.rideId === r.id || (!c.rideId && c.day === r.day)));
        const list = all.slice(0, this.shown);
        if(list.length === 0 && !filter) { this.innerHTML = ''; return; }
        const rows = list.map(r => {
                const sport = subSportName(r) || sportLabelFor(r);
                const tag = loadTag(r.loadSource);
                const notes = notesOf(r), n = notes.length, latest = notes.at(-1);
                const who = rider(r);
                const dateStr = fmtDay(r.day, {weekday: 'short', day: 'numeric', month: 'short'});
                const aria = t('feed.analyseAria', {name: r.name ?? t('feed.activity'), date: fmtDay(r.day, {weekday: 'long', day: 'numeric', month: 'long'})});
                const extraStats = [
                    tag ? `<span class="badge cal-load" title="${esc(loadTitle(r.loadSource))}">${tag}</span>` : '',
                    Number.isFinite(r.np) ? `<span><b>${Math.round(r.np)}</b> W NP</span>` : '',
                    Number.isFinite(r.avgHr) ? `<span><b>${Math.round(r.avgHr)}</b> bpm</span>` : '',
                    Number.isInteger(r.rating) ? `<span>RPE <b>${r.rating}</b></span>` : '',
                ].filter(Boolean).join('');
                const footer = extraStats || latest ? `<div class="af-footer" data-slot="footer">
                    ${extraStats ? `<span class="af-stats">${extraStats}</span>` : ''}
                    ${latest ? `<span class="af-latest"><span class="af-latest__who">${latest.role === 'ai' ? 'AI' : esc(latest.author?.name ?? '')}:</span> ${esc(latest.text)}</span>` : ''}
                </div>` : '';
                return `<li><df-activity-row class="af-item" data-family="${familyOf(r)}" data-analyse="${esc(r.id)}"${r.athlete ? ` data-athlete="${esc(r.athlete.id)}"` : ''}
                    title="${esc(r.name ?? t('feed.activity'))}"
                    date="${esc(dateStr)}"
                    sport="${esc(sport)}"
                    duration="${esc(fmtDuration(r.duration))}"
                    load="${esc(`${fmtTss(r.tss)} TSS`)}"${zoneAttr(r)}
                    aria-label="${esc(aria)}">
                    <span class="af-head cluster" data-slot="header">
                        <span class="af-avatar" aria-hidden="true">${who.avatar}</span>
                        <span class="af-who">${esc(who.name)}</span>
                        ${r.athlete ? '' : (shared.get(String(r.id)) ?? []).map(x => `<span class="af-shared af-shared--${x.kind}" title="${esc(t('share.sharedWith', {who: x.name}))}">${esc(x.short)}</span>`).join('')}
                        ${n ? `<span class="af-notes" aria-label="${esc(t(n === 1 ? 'feed.note' : 'feed.notes', {n}))}"><svg class="notes-icon" aria-hidden="true"><use href="#icon-chat_bubble"></use></svg>${n}</span>` : ''}
                    </span>
                    ${footer}
                    <ride-thumb class="af-thumb" data-slot="aside" data-id="${esc(r.id)}"${r.athlete ? ` data-athlete="${esc(r.athlete.id)}"` : ''} title="${esc(t('feed.analyse'))}"></ride-thumb>
                </df-activity-row></li>`;
            });
        const head = `<h2 class="af-title">${esc(t('feed.activities'))}</h2>${filterHtml}
            ${list.length === 0 ? `<p class="af-empty">${esc(t('feed.noneShared'))}</p>` : ''}`;
        const more = all.length > list.length ? `<button type="button" class="btn btn--secondary af-more" data-more>${esc(t('feed.showMore', {count: all.length - list.length}))}</button>` : '';
        const ol = this.querySelector(':scope > .af-list');
        if(ol && this._head === head) {
            // the same activities stay as they are: their thumbnails and maps aren't drawn again
            patchRows(ol, rows);
            if(this._more !== more) {
                this.querySelector(':scope > [data-more]')?.remove();
                if(more) ol.insertAdjacentHTML('afterend', more);
            }
        } else {
            this.innerHTML = `${head}
            <ol class="af-list list-reset">${rows.join('')}</ol>
            ${more}`;
            const items = this.querySelector(':scope > .af-list')?.children ?? [];
            for(let i = 0; i < items.length; i++) /** @type {any} */ (items[i])._afHtml = rows[i];
        }
        this._head = head;
        this._more = more;
    }
}

// a list's rows as these: a row whose markup is the same is kept (unless its
// thumbnail found no file yet: drawn anew, the file may have come since), the
// others made from their markup
function patchRows(ol, rows) {
    /** @type {Map<string, Element[]>} */
    const old = new Map();
    for(const li of ol.children) {
        const html = /** @type {any} */ (li)._afHtml;
        if(typeof html !== 'string' || li.querySelector('ride-thumb')?.hidden) continue;
        if(!old.has(html)) old.set(html, []);
        old.get(html).push(li);
    }
    const wanted = rows.map(html => old.get(html)?.shift() ?? null);
    const keep = new Set(wanted);
    for(const li of [...ol.children]) if(!keep.has(li)) li.remove();
    const box = document.createElement('ol');
    rows.forEach((html, i) => {
        let li = wanted[i];
        if(!li) {
            box.innerHTML = html;
            li = /** @type {Element} */ (box.firstElementChild);
            /** @type {any} */ (li)._afHtml = html;
        }
        const at = ol.children[i] ?? null;
        if(at !== li) ol.insertBefore(li, at);
    });
}

customElements.define('next-up', NextUp);
customElements.define('activity-feed', ActivityFeed);

export { NextUp, ActivityFeed };
