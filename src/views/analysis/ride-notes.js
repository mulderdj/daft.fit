// @ts-check
//
// <ride-notes>: the ride's notes and analyses on the ride page, by the
// athlete, their coaches and an AI (written through Soigneur's MCP server),
// with the day's own comments below them. Anyone who may comment writes
// here; you delete your own (an AI's notes on your rides count as yours).
//
//   el.data = {rideId, day}
//

import { api } from '../../account/api.js';
import { riders } from '../../riders.js';
import { coachView } from '../../coach/viewing.js';
import { createCommenter } from '../../coach/comments.js';
import { esc } from '../training/format.js';

const ROLE = {athlete: 'Athlete', coach: 'Coach', ai: 'AI'};
const MAX = 4000;

// comments are on with an account: your own rides, or an athlete's under a
// share with the comment permission
function commenterNow() {
    if(!riders.current()?.account?.token) return null;
    const v = coachView.viewing();
    if(v) return v.comment ? createCommenter({api, athleteId: v.athlete.id}) : null;
    return createCommenter({api});
}

const when = t => new Date(t).toLocaleString(undefined, {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});

function noteHtml(c) {
    return `<li class="rn-note rn-note--${esc(c.role ?? 'athlete')}">
        <div class="rn-meta">
            <span class="badge rn-role">${ROLE[c.role] ?? 'Athlete'}</span>
            <b>${esc(c.author?.name ?? '')}</b> · ${esc(when(c.createdAt))}${c.rideId ? '' : ' · on the day'}
            ${c.mine ? `<button type="button" class="btn btn--quiet rn-del" data-del="${esc(c.id)}" aria-label="Delete note">Delete</button>` : ''}
        </div>
        <div class="rn-text">${esc(c.text)}</div>
    </li>`;
}

class RideNotes extends HTMLElement {
    connectedCallback() {
        if(this.wired) return;
        this.wired = true;
        this.addEventListener('click', e => this.onClick(e));
        this.addEventListener('submit', e => this.onSubmit(e));
    }

    set data(d) {
        this._data = d;
        this.commenter = commenterNow();
        this.hidden = !this.commenter;
        if(this.commenter) this.load();
    }

    async load() {
        const token = (this._loadToken = Symbol());
        const {rideId, day} = this._data ?? {};
        this.list = [];
        this.error = null;
        this.render(true);
        try {
            // the ride's thread, then the day's general comments
            const all = await this.commenter.list();
            if(this._loadToken !== token || this._data?.rideId !== rideId) return;
            this.list = all.filter(c => c.rideId === rideId || (!c.rideId && c.day === day))
                .sort((a, b) => a.createdAt - b.createdAt);
        } catch(e) {
            if(this._loadToken !== token || this._data?.rideId !== rideId) return;
            this.error = e?.message ?? 'The notes could not be read.';
        }
        this.render();
    }

    render(loading = false) {
        const list = this.list ?? [];
        this.className = 'card rp-notes';
        this.innerHTML = `<div class="card__head"><h2 class="card__title">Notes &amp; analysis</h2></div>
            ${loading ? '<p class="card__note">Reading the notes…</p>' : list.length
                ? `<ul class="rn-list">${list.map(noteHtml).join('')}</ul>`
                : '<p class="card__note">No notes yet. Write how it felt, or ask your AI to analyse this activity: it saves its analysis here.</p>'}
            <form class="rn-form">
                <textarea class="input" name="text" rows="3" maxlength="${MAX}" placeholder="How did it go? What stood out?" aria-label="Write a note on this activity" required></textarea>
                <button type="submit" class="btn">Save note</button>
            </form>
            <p class="card__note rn-error"${this.error ? '' : ' hidden'}>${esc(this.error ?? '')}</p>`;
        this.error = null;
    }

    async onSubmit(e) {
        const form = /** @type {HTMLFormElement | null} */ (/** @type {HTMLElement} */ (e.target).closest?.('.rn-form') ?? null);
        if(!form) return;
        e.preventDefault();
        const field = /** @type {HTMLTextAreaElement} */ (form.elements.namedItem('text'));
        const text = field.value.trim();
        if(!text || !this.commenter) return;
        try {
            const c = await this.commenter.add(this._data.day, text, this._data.rideId);
            if(c) this.list = [...(this.list ?? []), c];
        } catch(err) {
            this.error = err?.message ?? 'The note could not be saved.';
        }
        this.render();
    }

    async onClick(e) {
        const del = /** @type {HTMLElement} */ (e.target).closest?.('[data-del]');
        if(!del || !this.commenter) return;
        const id = del.getAttribute('data-del');
        try {
            await this.commenter.remove(id);
            this.list = (this.list ?? []).filter(c => c.id !== id);
        } catch(err) {
            this.error = err?.message ?? 'The note could not be deleted.';
        }
        this.render();
    }
}

customElements.define('ride-notes', RideNotes);

export { RideNotes };
