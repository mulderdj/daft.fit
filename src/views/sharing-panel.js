// @ts-check
//
// <sharing-panel>: the rider menu's Sharing section. Who sees your training
// (invite by username; see always, health, plan and comment as ticks you can
// change; remove), and who shares theirs with you (accept or decline an
// invite; leave). Dispatches 'shares:changed' after a change.
//

import { xf } from '../functions.js';
import { api } from '../account/api.js';
import { esc } from './training/format.js';
import { isCoach } from '../coach/role.js';

const PERMS = [
    ['health', 'Health', 'HRV, sleep, resting heart rate and weight'],
    ['plan', 'Plan', 'add, move and remove planned workouts'],
    ['comment', 'Comment', 'notes on activities and planned days'],
];

class SharingPanel extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('change', e => this.onChange(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        this.load();
    }

    disconnectedCallback() {
        this.abortController?.abort();
    }

    async load(message = '') {
        try {
            const {given = [], received = []} = await api.get('/me/shares');
            this.render(given, received, message);
        } catch(e) {
            this.innerHTML = `<p class="rm--empty">${esc(e.message)}</p>`;
        }
    }

    render(given, received, message) {
        const name = p => `<b>${esc(p.displayName)}</b> <small>@${esc(p.username)}</small>`;
        const ticks = s => PERMS.map(([k, label, title]) => `
            <label class="sharing__tick" title="${esc(title)}"><input type="checkbox" data-share="${esc(s.id)}" data-perm="${k}" ${s[k] ? 'checked' : ''}> ${label}</label>`).join('');
        const allows = s => ['training', ...PERMS.filter(([k]) => s[k]).map(([k]) => k)].join(', ');
        // a coach account has no training of its own to share
        const coach = isCoach();
        this.innerHTML = `${coach ? `
            <p class="rm--note">Athletes share their training with you from their own account (Sharing, your username). Accept their invites here.</p>
            ${message ? `<p class="rm--note sharing__msg" role="status">${esc(message)}</p>` : ''}
            ${received.length ? '' : '<p class="rm--empty">No athletes share with you yet.</p>'}` : `
            <p class="rm--note">Share your training with a coach, club or family member who has an account on this server. They always see your calendar, activities and trends; tick what else they get. You can change or end it at any time.</p>
            ${message ? `<p class="rm--note sharing__msg" role="status">${esc(message)}</p>` : ''}
            ${given.map(s => `
            <div class="rm--service sharing__row" data-given="${esc(s.id)}">
                <div class="rm--svc-body">
                    <span>${name(s.coach)}${s.status === 'pending' ? ' <span class="badge">invited</span>' : ''}</span>
                    <div class="sharing__ticks">${ticks(s)}</div>
                </div>
                <div class="rm--svc-actions">
                    <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="end-share" data-id="${esc(s.id)}">Stop sharing</button>
                </div>
            </div>`).join('')}
            <form class="rm--form" data-form="share">
                <label class="field">Username <input class="input" name="username" maxlength="32" placeholder="their username" required autocomplete="off"></label>
                <div class="sharing__ticks">${PERMS.map(([k, label, title]) =>
                    `<label class="sharing__tick" title="${esc(title)}"><input type="checkbox" name="${k}"> ${label}</label>`).join('')}</div>
                <button type="submit" class="btn rm--btn">Share my training</button>
            </form>`}
            ${received.length ? `<h4 class="rm--h sharing__h">Shared with you</h4>${received.map(s => `
            <div class="rm--service sharing__row" data-received="${esc(s.id)}">
                <div class="rm--svc-body">
                    <span>${name(s.athlete)}</span>
                    <small>${s.status === 'pending' ? 'wants to share' : 'shares'} their ${esc(allows(s))}.</small>
                </div>
                <div class="rm--svc-actions">
                    ${s.status === 'pending' ?
                        `<button type="button" class="btn rm--btn btn--primary" data-act="accept-share" data-id="${esc(s.id)}">Accept</button>
                         <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="end-share" data-id="${esc(s.id)}">Decline</button>` :
                        `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="end-share" data-id="${esc(s.id)}">Leave</button>`}
                </div>
            </div>`).join('')}` : ''}`;
    }

    async act(fn, done) {
        try {
            await fn();
            xf.dispatch('shares:changed', Date.now());
            await this.load(done);
        } catch(e) {
            await this.load(e.message);
        }
    }

    onClick(e) {
        const b = /** @type {HTMLElement} */ (e.target)?.closest?.('[data-act]');
        if(!b) return;
        const id = b.getAttribute('data-id') ?? '';
        const act = b.getAttribute('data-act');
        if(act === 'accept-share') this.act(() => api.post(`/me/shares/${encodeURIComponent(id)}/accept`, {}), 'Accepted: pick them at the top of the Training page.');
        if(act === 'end-share') this.act(() => api.delete(`/me/shares/${encodeURIComponent(id)}`), 'Sharing ended.');
    }

    onChange(e) {
        const box = /** @type {HTMLInputElement} */ (e.target);
        const id = box?.getAttribute?.('data-share');
        if(!id) return;
        this.act(() => api.patch(`/me/shares/${encodeURIComponent(id)}`, {[box.getAttribute('data-perm') ?? '']: box.checked}), '');
    }

    onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (e.target);
        if(form?.getAttribute?.('data-form') !== 'share') return;
        e.preventDefault();
        e.stopPropagation();
        const fd = new FormData(form);
        const body = {username: String(fd.get('username') ?? '').trim()};
        for(const [k] of PERMS) body[k] = fd.get(k) === 'on';
        this.act(() => api.post('/me/shares', body), `Invited @${body.username}. They see your training once they accept.`);
    }
}

customElements.define('sharing-panel', SharingPanel);
