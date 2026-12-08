// @ts-check
//
// <ride-bike>: the bike picker in the Ride header, before a ride. Shows the
// bike the next ride counts for (the indoor default, or one picked here) and,
// from 90 % of its service interval, a compact pill (a link to You >
// Equipment): "Service in 40 km" or
// "Service due". It never blocks starting. Shown only once the rider has a
// bike in use; hidden while riding (CSS). The pick is kept by
// history.setNextRideBike and given to the ride when it is recorded
// (training/wiring.js).
//

import { xf } from '../functions.js';
import { history } from '../training/history.js';
import { slotOf } from '../training/bikes.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { serviceText } from './bikes-panel.js';
import { LocalStorageItem } from '../storage/local-storage.js';

const miles = () => {
    try { return LocalStorageItem({key: 'measurement', fallback: 'metric'}).get() === 'imperial'; } catch(e) { return false; }
};

class RideBike extends HTMLElement {
    constructor() {
        super();
        /** @type {Array<Record<string, any>>} */
        this._rows = [];
        /** @type {AbortController | null} */
        this._abort = null;
        /** @type {(() => void) | null} */
        this._unsubLocale = null;
        /** @type {any} */
        this._unsubChanged = null;
    }

    connectedCallback() {
        this._abort = new AbortController();
        this.addEventListener('change', e => this._onChange(e), {signal: this._abort.signal});
        this._unsubLocale = onLocaleChange(() => this.render());
        this._unsubChanged = xf.sub('training:changed', () => this.load());
        this.load();
    }

    disconnectedCallback() {
        this._abort?.abort();
        this._unsubLocale?.();
        if(this._unsubChanged) xf.unsub('training:changed', this._unsubChanged);
    }

    async load() {
        try { this._rows = await history.bikeReport(); } catch(e) { this._rows = []; }
        this.render();
    }

    render() {
        const active = this._rows.filter(r => !r.bike.retiredAt);
        this.hidden = !active.length;
        if(!active.length) { this.innerHTML = ''; return; }
        // a ride recorded here is indoors: the indoor default counts unless one is picked
        const auto = active.find(r => r.bike.isDefault && slotOf(r.bike) === 'indoor') ?? null;
        let picked = history.nextRideBike();
        if(picked && picked !== 'none' && !active.some(r => r.bike.id === picked)) picked = null;
        const current = picked === 'none' ? null : picked ? active.find(r => r.bike.id === picked) : auto;
        const opt = (/** @type {string} */ v, /** @type {string} */ label, /** @type {boolean} */ sel) => `<option value="${esc(v)}"${sel ? ' selected' : ''}>${esc(label)}</option>`;
        const options = [
            opt('', auto ? t('bikes.auto', {name: auto.bike.name}) : t('bikes.autoNone'), !picked),
            ...active.map(r => opt(r.bike.id, r.bike.name, picked === r.bike.id)),
            opt('none', t('bikes.none'), picked === 'none'),
        ].join('');
        const pill = current?.warning ? serviceText(current, miles()) : '';
        const label = esc(t('bikes.bike'));
        this.innerHTML = `<label class="ride-bike"><span class="sr-only">${label}</span>
            <select class="ride-bike__select" data-ride-bike aria-label="${label}" title="${label}">${options}</select></label>
            ${pill ? `<a class="ride-bike__pill" href="#you/equipment" data-warning="${esc(current?.warning ?? '')}">${esc(pill)}</a>` : ''}`;
    }

    /** @param {Event} e */
    _onChange(e) {
        const sel = /** @type {HTMLSelectElement} */ (e.target);
        if(!sel.matches?.('[data-ride-bike]')) return;
        history.setNextRideBike(sel.value || null);
        this.render();
    }
}

customElements.define('ride-bike', RideBike);

export { RideBike };
