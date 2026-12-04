// @ts-check
//
// <coach-bar>: on the Feed, Plan and Progress pages, whose training they show
// when athletes share theirs with this account (sharing). One button names
// who is shown; it opens a list to search, with the athletes who have new
// notes first, then the ones who rode last, each with their last ride. "All
// athletes" mixes everyone's rides on the Feed; "Me" is the rider's own
// training (not for a coach account, which has none). While viewing someone
// else, a banner says whose data it is and what the share allows.
//
// The choice is kept per rider on this device. A coach account opens with
// All athletes (or its only athlete).
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { api } from '../account/api.js';
import { coachView } from '../coach/viewing.js';
import { unreadComments } from '../coach/comments.js';
import { isCoach } from '../coach/role.js';
import { esc, fmtDay } from './training/format.js';

const ALL = 'all', ME = 'me';
const choiceKey = () => riders.key('coach-view');
let started = false;            // the first choice is applied once, by the first bar
const lastRides = new Map();    // athlete id → their latest summary (or null)

/**
 * Athletes in the list's order: new notes first, then by their last ride,
 * newest first, then by name; filtered by a search text on name or username.
 * @param {{id: string, name: string, username?: string, unread?: number, last?: number|null, ride?: any}[]} rows
 * @param {string} [query]
 */
function orderAthletes(rows, query = '') {
    const q = query.trim().toLowerCase();
    return rows
        .filter(r => !q || r.name.toLowerCase().includes(q) || (r.username ?? '').toLowerCase().includes(q))
        .sort((a, b) => (b.unread ?? 0) - (a.unread ?? 0) || (b.last ?? 0) - (a.last ?? 0) || a.name.localeCompare(b.name));
}

const initial = name => esc(String(name ?? '?').trim().charAt(0).toUpperCase() || '?');

class CoachBar extends HTMLElement {
    connectedCallback() {
        this.hidden = true;
        this.shares = [];
        this.pending = 0;
        this.unread = new Map();
        this.query = '';
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        xf.sub('db:page', page => { if(page === 'training' || page === 'plan' || page === 'progress') this.load(); else this.close(); }, signal);
        xf.sub('coach:viewing', () => this.render(), signal);
        xf.sub('shares:changed', () => this.load(), signal);
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('input', e => {
            if(!(/** @type {HTMLElement} */ (e.target)).matches?.('.cb-search')) return;
            this.query = /** @type {HTMLInputElement} */ (e.target).value;
            this.renderList();
        }, signal);
        this.addEventListener('keydown', e => this.onKey(e), signal);
        document.addEventListener('click', e => { if(this.isOpen && !this.contains(/** @type {Node} */ (e.target))) this.close(); }, signal);
        this.load();
    }

    disconnectedCallback() {
        this.abortController?.abort();
    }

    get isOpen() { return !!this.querySelector('.cb-panel:not([hidden])'); }

    async load() {
        if(!riders.current()?.account?.token) {
            this.shares = [];
            this.pending = 0;
            coachView.close();
            return this.render();
        }
        try {
            const [{received = []}, unread] = await Promise.all([api.get('/me/shares'), unreadComments(api)]);
            this.unread = new Map(unread.map(u => [u.athleteId, u.count]));
            this.shares = received.filter(s => s.status === 'active');
            this.pending = received.filter(s => s.status === 'pending').length;
        } catch(e) {
            return; // offline: keep what's shown
        }
        // a share that ended, or changed, while viewing it
        const v = coachView.viewing();
        const now = v ? this.shares.find(s => s.athlete.id === v.athlete.id) : null;
        if(v && !now) coachView.close();
        else if(v && now && (now.health !== v.health || now.plan !== v.plan || now.comment !== v.comment)) coachView.open(now);
        const team = coachView.team();
        if(team && team.length !== this.shares.length) coachView.openTeam(this.shares);
        if(!started) { started = true; this.restore(); }
        else if(isCoach() && !coachView.viewing() && !coachView.team()) this.restore();
        this.render();
    }

    // the last choice on this device, else what suits the account
    restore() {
        let saved = null;
        try { saved = localStorage.getItem(choiceKey()); } catch(e) {}
        const coach = isCoach();
        if(saved === ALL && this.shares.length > 1) return this.choose(ALL, false);
        if(saved && saved !== ALL && saved !== ME && this.shares.some(s => s.athlete.id === saved)) return this.choose(saved, false);
        if(saved === ME && !coach) return;
        if(coach && this.shares.length) this.choose(this.shares.length > 1 ? ALL : this.shares[0].athlete.id, false);
    }

    choose(id, remember = true) {
        if(remember) try { localStorage.setItem(choiceKey(), id); } catch(e) {}
        if(id === ME) coachView.close();
        else if(id === ALL) coachView.openTeam(this.shares);
        else coachView.open(this.shares.find(s => s.athlete.id === id));
        this.close();
    }

    current() {
        if(coachView.team()) return ALL;
        return coachView.viewing()?.athlete.id ?? ME;
    }

    onClick(e) {
        const t = /** @type {HTMLElement} */ (e.target);
        if(t?.closest?.('.cb-who')) { this.isOpen ? this.close() : this.openPanel(); return; }
        const opt = t?.closest?.('[data-choose]');
        if(opt) this.choose(opt.getAttribute('data-choose'));
    }

    onKey(e) {
        if(!this.isOpen) return;
        const opts = [...this.querySelectorAll('[data-choose]')];
        const at = opts.findIndex(o => o.classList.contains('is-active'));
        const move = d => {
            opts[at]?.classList.remove('is-active');
            const next = opts[Math.max(0, Math.min(opts.length - 1, at + d))];
            next?.classList.add('is-active');
            next?.scrollIntoView?.({block: 'nearest'});
        };
        if(e.key === 'ArrowDown') { e.preventDefault(); move(1); }
        else if(e.key === 'ArrowUp') { e.preventDefault(); move(-1); }
        else if(e.key === 'Enter') { e.preventDefault(); const o = opts[at] ?? opts[0]; if(o) this.choose(o.getAttribute('data-choose')); }
        else if(e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); this.close(); /** @type {HTMLElement | null} */ (this.querySelector('.cb-who'))?.focus(); }
    }

    openPanel() {
        const panel = /** @type {HTMLElement} */ (this.querySelector('.cb-panel'));
        if(!panel) return;
        panel.hidden = false;
        this.querySelector('.cb-who')?.setAttribute('aria-expanded', 'true');
        this.query = '';
        const search = /** @type {HTMLInputElement} */ (this.querySelector('.cb-search'));
        if(search) { search.value = ''; search.focus(); }
        this.renderList();
        this.loadLastRides();
    }

    close() {
        const panel = /** @type {HTMLElement} */ (this.querySelector('.cb-panel'));
        if(panel) panel.hidden = true;
        this.querySelector('.cb-who')?.setAttribute('aria-expanded', 'false');
    }

    // each athlete's latest ride, for the list (the sources cache a minute)
    async loadLastRides() {
        await Promise.all(this.shares.filter(s => !lastRides.has(s.athlete.id)).map(async s => {
            try {
                const all = await coachView.sourceFor(s).summaries();
                const latest = all.reduce((a, r) => (!a || (r.start ?? 0) > (a.start ?? 0) ? r : a), null);
                lastRides.set(s.athlete.id, latest);
            } catch(e) {
                lastRides.set(s.athlete.id, null);
            }
            if(this.isOpen) this.renderList();
        }));
    }

    rows() {
        return this.shares.map(s => {
            const last = lastRides.get(s.athlete.id);
            return {id: s.athlete.id, name: s.athlete.displayName || s.athlete.username, username: s.athlete.username,
                    unread: this.unread.get(s.athlete.id) ?? 0, last: last?.start ?? null, ride: last};
        });
    }

    renderList() {
        const list = this.querySelector('.cb-list');
        if(!list) return;
        const cur = this.current();
        const badge = n => (n ? `<span class="cb-new" aria-label="${n} new note${n === 1 ? '' : 's'}">💬 ${n}</span>` : '');
        const option = (id, name, sub, n, avatar) => `<li role="option" class="cb-opt${id === cur ? ' is-current' : ''}" data-choose="${esc(id)}" aria-selected="${id === cur}" tabindex="-1">
                <span class="cb-avatar" aria-hidden="true">${avatar}</span>
                <span class="cb-name">${esc(name)}${sub ? `<small>${sub}</small>` : ''}</span>${badge(n)}</li>`;
        const q = this.query.trim().toLowerCase();
        const fixed = [];
        if(this.shares.length > 1 && (!q || 'all athletes'.includes(q))) {
            fixed.push(option(ALL, 'All athletes', `${this.shares.length} athletes · their latest activities`, 0, '👥'));
        }
        if(!isCoach() && (!q || 'me'.includes(q))) fixed.push(option(ME, 'Me', 'your own training', 0, initial(riders.current()?.name)));
        const rideText = r => (r === undefined ? 'Loading…' : r ? `${esc(fmtDay(r.ride.day, {weekday: 'short', day: 'numeric', month: 'short'}))} · ${esc(r.ride.name ?? 'Activity')}` : 'No activities yet');
        const people = orderAthletes(this.rows(), this.query).map(r =>
            option(r.id, r.name, rideText(lastRides.has(r.id) ? (r.ride ? r : null) : undefined), r.unread, initial(r.name)));
        list.innerHTML = [...fixed, ...people].join('') || '<li class="cb-empty">No one by that name.</li>';
    }

    render() {
        const v = coachView.viewing();
        const team = coachView.team();
        const coach = isCoach();
        const open = this.isOpen;
        this.hidden = this.shares.length === 0 && this.pending === 0 && !v && !team && !coach;
        if(this.hidden) { this.innerHTML = ''; return; }
        const total = [...this.unread.values()].reduce((a, b) => a + b, 0);
        const name = team ? 'All athletes' : v ? (v.athlete.displayName || v.athlete.username) : 'Me';
        const sub = team ? `${team.length} athletes` : v ? 'athlete' : 'your own training';
        const allows = v ? ['training', v.health ? 'health' : '', v.plan ? 'plan' : '', v.comment ? 'comments' : ''].filter(Boolean).join(', ') : '';
        const me = riders.current()?.account?.username ?? '';
        this.innerHTML = `
            <div class="coach-bar">
                ${this.shares.length ? `<div class="cb">
                    <button type="button" class="btn cb-who" aria-haspopup="listbox" aria-expanded="false" title="Whose training">
                        <span class="cb-avatar" aria-hidden="true">${team ? '👥' : initial(name)}</span>
                        <span class="cb-name">${esc(name)}<small>${esc(sub)}</small></span>
                        ${total ? `<span class="cb-new" aria-label="${total} new note${total === 1 ? '' : 's'}">💬 ${total}</span>` : ''}
                        <svg class="cb-caret" viewBox="0 0 24 24" aria-hidden="true"><path d="M7 10l5 5 5-5z"/></svg>
                    </button>
                    <div class="cb-panel" hidden>
                        <input class="input cb-search" type="search" placeholder="Search athletes" aria-label="Search athletes" autocomplete="off">
                        <ul class="cb-list" role="listbox" aria-label="Whose training"></ul>
                    </div>
                </div>` : ''}
                ${coach && !this.shares.length ? `<p class="card__note coach-bar__note">No athletes yet. Ask your athletes to share their training with <b>@${esc(me)}</b> (account menu, Sharing), then accept their invites in your account menu.</p>` : ''}
                ${this.pending ? `<p class="card__note coach-bar__note">${this.pending} invite${this.pending === 1 ? '' : 's'} to see someone's training: accept in your account menu, under Sharing.</p>` : ''}
            </div>
            ${v ? `<p class="coach-bar__banner" role="status">Viewing <b>${esc(v.athlete.displayName)}</b>'s training (shared: ${esc(allows)}). ${
                v.plan ? 'Workouts you plan show your name.' : 'Read-only.'}</p>` : ''}
            ${team ? `<p class="coach-bar__banner" role="status">All your athletes' latest activities. Choose one athlete to see their plan and progress.</p>` : ''}`;
        if(open) this.openPanel();
    }
}

customElements.define('coach-bar', CoachBar);

export { CoachBar, orderAthletes };
