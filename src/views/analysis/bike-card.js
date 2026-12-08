//
// <bike-card>: the bike a ride counts for, on the ride page, next to the
// ride cards (as the shoe on a run's cards). Shown once the rider has a bike.
//
//   el.data = {rideId, load(id), choose(id, bikeId)}
//     load: {bikes, chosen, counts} (ride-source.js); choose: bikeId, 'none' or null for the default
//

import { esc } from '../training/format.js';
import { t, onLocaleChange } from '../../i18n/index.js';

class BikeCard extends HTMLElement {
    connectedCallback() {
        if(!this._offLocale) this._offLocale = onLocaleChange(() => this.render());
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('change', async e => {
                const sel = /** @type {HTMLSelectElement} */ (e.target);
                if(!sel.matches?.('[data-bike]') || !this._data) return;
                await this._data.choose(this._data.rideId, sel.value || null);
                this.load();
            });
        }
        this.render();
    }

    disconnectedCallback() {
        this._offLocale?.();
        this._offLocale = null;
    }

    set data(d) {
        this._data = d;
        this.state = null;
        this.load();
    }

    async load() {
        const d = this._data;
        if(!d) return;
        try { this.state = await d.load(d.rideId); } catch(e) { this.state = null; }
        this.render();
    }

    render() {
        if(!this.isConnected) return;
        const st = this.state;
        if(!st || !st.bikes.length) { this.innerHTML = ''; return; }
        const auto = st.bikes.find(x => x.id === st.counts);
        const opt = (v, label, sel) => `<option value="${esc(v)}"${sel ? ' selected' : ''}>${esc(label)}</option>`;
        const options = [
            opt('', auto && !st.chosen ? t('bikes.auto', {name: auto.name}) : t('bikes.autoNone'), !st.chosen),
            ...st.bikes.filter(x => !x.retiredAt || x.id === st.chosen).map(x => opt(x.id, x.name, st.chosen === x.id)),
            opt('none', t('bikes.none'), st.chosen === 'none'),
        ].join('');
        const title = esc(t('bikes.bike'));
        this.innerHTML = `<section class="card rc-card" data-card="ride-bike"><h2 class="card__title">${title}</h2>
            <select class="rc-shoe" data-bike aria-label="${title}">${options}</select></section>`;
    }
}

customElements.define('bike-card', BikeCard);

export { BikeCard };
