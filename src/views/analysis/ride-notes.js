//
// <ride-notes>: the rider's own notes on a ride, on the ride page, and under
// them what AI apps wrote (add_ride_note), marked so; the rider can delete those.
// Private: nothing here is shared.
//
//   el.data = {rideId, load(id), save(id, text), remove(id, noteId)}
//     load: {own: text, ai: [{id, at, text}]} (ride-source.js)
//

import { xf } from '../../functions.js';
import { esc } from '../training/format.js';
import { t, onLocaleChange, dateLocale } from '../../i18n/index.js';

const when = at => new Date(at).toLocaleString(dateLocale(), {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit'});

class RideNotes extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('input', () => this.mark(), signal);
        this.addEventListener('submit', e => { e.preventDefault(); this.save(); }, signal);
        this.addEventListener('click', e => {
            const id = /** @type {Element} */ (e.target).closest?.('[data-rn-delete]')?.getAttribute('data-rn-delete');
            if(id) this.run(() => this._data.remove(this._data.rideId, id));
        }, signal);
        // a note from an AI app, or from the phone
        xf.sub('training:changed', () => this.load(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    set data(d) {
        this._data = d;
        this.state = null;
        this.load();
    }

    get $text() { return /** @type {HTMLTextAreaElement | null} */ (this.querySelector('textarea')); }

    async load() {
        const d = this._data;
        if(!d) return;
        let state;
        try { state = await d.load(d.rideId); } catch(e) { return; }
        if(this._data !== d) return;
        if(JSON.stringify(state) === JSON.stringify(this.state)) return;
        this.render(state);
    }

    async run(fn) {
        try { await fn(); } catch(e) { xf.dispatch('ui:toast', t('rnotes.failed')); return false; }
        await this.load();
        return true;
    }

    async save() {
        const text = this.$text?.value.trim() ?? '';
        if(await this.run(() => this._data.save(this._data.rideId, text))) xf.dispatch('ui:toast', t('rnotes.saved'));
        this.mark();
    }

    // Save only when there is something to save
    mark() {
        const btn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[type="submit"]'));
        if(btn) btn.disabled = (this.$text?.value.trim() ?? '') === (this.state?.own ?? '');
    }

    // what is being typed stays
    render(next = this.state) {
        const typed = this.$text && this.$text.value.trim() !== (this.state?.own ?? '') ? this.$text.value : null;
        const focus = this.$text && document.activeElement === this.$text ? [this.$text.selectionStart, this.$text.selectionEnd] : null;
        this.state = next;
        if(!this.isConnected || !next) { this.innerHTML = ''; return; }
        this.innerHTML = `<section class="card rp-notes"><h2 class="card__title">${esc(t('rnotes.title'))}</h2>
            <form class="dd-comment-form">
                <textarea class="input" rows="2" maxlength="5000" placeholder="${esc(t('rnotes.hint'))}" aria-label="${esc(t('rnotes.title'))}"></textarea>
                <button type="submit" class="btn">${esc(t('common.save'))}</button>
            </form>
            ${next.ai.length ? `<ul class="dd-list dd-comments list-reset">${next.ai.map(n => `
                <li class="list-row dd-comment"><div class="list-row__main">
                    <div class="list-row__meta"><b>${esc(t('rnotes.byAi'))}</b> · ${esc(when(n.at))}</div>
                    <div class="dd-comment__text">${esc(n.text)}</div></div>
                    <button type="button" class="btn btn--quiet" data-rn-delete="${esc(n.id)}" aria-label="${esc(t('rnotes.delete'))}">${esc(t('common.delete'))}</button></li>`).join('')}</ul>` : ''}
        </section>`;
        const $text = this.$text;
        $text.value = typed ?? next.own;
        if(focus) { $text.focus(); $text.setSelectionRange(focus[0], focus[1]); }
        this.mark();
    }
}

if(!customElements.get('ride-notes')) customElements.define('ride-notes', RideNotes);

export { RideNotes };
