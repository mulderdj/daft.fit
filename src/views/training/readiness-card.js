//
// <readiness-card>: today's verdict — ready, take care or rest — with its
// reasons (src/training/readiness.js), and today's planned workout.
//
// data = {today, summaries, plan, wellness, ftp}
//

import { readiness, isHard } from '../../training/readiness.js';
import { planStatus } from '../../training/plan.js';
import { esc, linkedText } from './format.js';
import { t, onLocaleChange } from '../../i18n/index.js';

const WORD_KEY = {'ready': 'training.ready', 'take-care': 'training.takeCare', 'rest': 'training.rest'};
const ADVICE_KEY = {
    'ready': 'training.adviceReady',
    'take-care': 'training.adviceTakeCare',
    'rest': 'training.adviceRest',
};

class ReadinessCard extends HTMLElement {
    set data(d) { this._data = d; this.render(); }
    get data() { return this._data; }
    connectedCallback() {
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
        this.render();
    }
    disconnectedCallback() {
        if(this._unsubLocale) { this._unsubLocale(); this._unsubLocale = null; }
    }

    render() {
        const d = this._data;
        if(!d || !this.isConnected) return;
        const r = readiness({today: d.today, days: d.wellness ?? [], summaries: d.summaries ?? [], ftp: d.ftp});
        const entry = (d.plan ?? []).find(e => !e.deleted && e.day === d.today && planStatus(e, d.today) === 'planned' && e.workout);
        const hard = entry ? isHard(entry.workout, d.ftp) : false;
        const name = entry?.workout?.meta?.name ?? entry?.name ?? 'Workout';
        const plan = entry ? `<p class="rd-plan">Planned today: <strong>${esc(name)}</strong>${hard ? ' · hard' : ''}${
            hard && r.state !== 'ready' ? ' — the Ride page offers an easier option before you start.' : ''}</p>` : '';
        const noGarmin = !(d.wellness ?? []).length;
        this.innerHTML = `
            <div class="rd" data-state="${r.state}">
                <div class="rd-head cluster">
                    <span class="rd-dot" aria-hidden="true"></span>
                    <div>
                        <h2 class="card__title">${esc(t('training.readiness'))}</h2>
                        <p class="rd-word">${esc(t(WORD_KEY[r.state]))}</p>
                    </div>
                </div>
                <p class="rd-advice">${esc(t(ADVICE_KEY[r.state]))}${r.basis === 'form' ? ' Judging by your training load only.' : ''}</p>
                <ul class="rd-reasons list-reset">${r.reasons.map(x => `<li>${esc(x)}</li>`).join('')}</ul>
                ${plan}
                ${noGarmin ? (d.viewing ? `<p class="card__note">${d.viewing.health ? 'No health data from Garmin yet.' : 'Health data isn\'t shared with you.'}</p>` :
                    `<p class="card__note">${linkedText('place.garminHealth', '#settings/connectors', 'connectors.title')}</p>`) : ''}
            </div>`;
    }
}

customElements.define('readiness-card', ReadinessCard);

export { ReadinessCard };
