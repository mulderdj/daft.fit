//
// <hr-thresholds>: the rider's threshold heart rate for cycling and
// running, in Settings. Empty uses Garmin's value (shown as a hint). Used
// for the load of workouts with heart rate but no power. Also the running
// threshold pace (min:ss per km) for runs' pace load (rTSS), with an
// estimate from the rider's runs (run-threshold.js) to take over.
//

import { thresholds } from '../../training/rider-thresholds.js';
import { xf } from '../../functions.js';
import { esc } from './format.js';
import { estimateThresholdPace, parsePace } from '../../training/run-threshold.js';
import { fmtPace } from '../../analysis/run.js';
import { today } from '../../training/dates.js';

class HrThresholds extends HTMLElement {
    constructor() {
        super();
        this._store = thresholds;
        this._saved = false;
    }

    set store(s) {
        this._store = s;
        this.render();
    }

    // the estimate needs the rider's runs: read once the element is on the page
    async estimate() {
        try {
            const { history } = await import('../../training/history.js');
            const all = await history.summaries();
            const est = estimateThresholdPace(all, {lthr: this._store.effective().running ?? null, today: today()});
            if(JSON.stringify(est) !== JSON.stringify(this._estimate)) { this._estimate = est; this.render(); }
        } catch(e) { /* no history here: no estimate */ }
    }

    connectedCallback() {
        this.render();
        this.estimate();
        this.abort = new AbortController();
        // Garmin's values arrive with the sync; the rider's own with the profile
        xf.sub('training:changed', () => { if(!this.contains(document.activeElement)) { this.render(); this.estimate(); } }, {signal: this.abort.signal});
    }

    disconnectedCallback() {
        this.abort?.abort();
        clearTimeout(this._savedTimer);
    }

    render() {
        if(!this.isConnected) return;
        const own = this._store.own();
        const garmin = this._store.garmin();
        const est = this._estimate ?? null;
        const row = (sport, label) => `
            <div class="settings-tile">
                <label for="lthr-${sport}" class="settings-tile--label">${label}</label>
                <input id="lthr-${sport}" class="settings-tile--input input" name="${sport}" type="number" min="80" max="230" step="1"
                       inputmode="numeric" value="${esc(own[sport] ?? '')}" placeholder="${garmin[sport] ? `${esc(garmin[sport])} from Garmin` : 'bpm'}">
                <span class="settings-tile--unit">bpm</span>
            </div>`;
        this.innerHTML = `
            <form class="settings-tiles--cont hr-thresholds">
                <p class="settings-tile--hint">Threshold heart rate, for the training load of workouts with heart rate but no power. Leave empty to use Garmin's.</p>
                ${row('cycling', 'Threshold HR, cycling')}
                ${row('running', 'Threshold HR, running')}
                <div class="settings-tile">
                    <label for="lt-pace" class="settings-tile--label">Threshold pace, running</label>
                    <input id="lt-pace" class="settings-tile--input input" name="runningPace" type="text" inputmode="decimal" autocomplete="off"
                           pattern="\\d{1,2}[:.,']\\d{1,2}" value="${own.runningPace ? fmtPace(own.runningPace) : ''}"
                           placeholder="${est ? `${fmtPace(est.pace)} estimated` : 'm:ss'}" aria-describedby="lt-pace-hint">
                    <span class="settings-tile--unit">/km</span>
                </div>
                <p class="settings-tile--hint" id="lt-pace-hint">${est
                    ? `Estimated from ${est.runs} runs (heart rate against grade-adjusted pace, at your running threshold heart rate): ${fmtPace(est.pace)} /km. <button type="button" class="btn btn--quiet hr-thresholds__use" data-use-pace="${est.pace}">Use</button>`
                    : 'The pace you can hold for about an hour, for the load of runs (rTSS). An estimate appears after five runs with heart rate in the last four months, once your running threshold heart rate is known.'}</p>
                ${this._paceError ? '<p class="settings-tile--hint hr-thresholds__error" role="alert">Write the pace as minutes:seconds per km, between 2:30 and 15:00, e.g. 4:45.</p>' : ''}
                <div class="hr-thresholds__foot">
                    <button type="submit" class="btn btn--secondary hr-thresholds__save">Save thresholds</button>
                    <span class="hr-thresholds__status" role="status" aria-live="polite">${this._saved ? 'Saved' : ''}</span>
                </div>
            </form>`;
        this.querySelector('form').addEventListener('submit', e => {
            e.preventDefault();
            const data = Object.fromEntries(new FormData(e.target).entries());
            const paceText = String(data.runningPace ?? '').trim();
            const runningPace = paceText ? parsePace(paceText) : null;
            this._paceError = !!paceText && runningPace === null;
            if(this._paceError) { this.render(); return; }
            this._store.setOwn({cycling: data.cycling, running: data.running, runningPace});
            this._saved = true;
            clearTimeout(this._savedTimer);
            this._savedTimer = setTimeout(() => { this._saved = false; const st = this.querySelector('.hr-thresholds__status'); if(st) st.textContent = ''; }, 2500);
            this.render();
        });
        this.querySelector('[data-use-pace]')?.addEventListener('click', e => {
            const input = /** @type {HTMLInputElement} */ (this.querySelector('#lt-pace'));
            input.value = fmtPace(Number(/** @type {HTMLElement} */ (e.currentTarget).dataset.usePace));
            input.focus();
        });
    }
}

customElements.define('hr-thresholds', HrThresholds);

export { HrThresholds };
