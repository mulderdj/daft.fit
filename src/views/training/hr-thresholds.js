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
import { t, onLocaleChange } from '../../i18n/index.js';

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
        this._offLocale = onLocaleChange(() => { if(!this.contains(document.activeElement)) this.render(); });
    }

    disconnectedCallback() {
        this.abort?.abort();
        clearTimeout(this._savedTimer);
        this._offLocale?.();
        this._offLocale = null;
    }

    render() {
        if(!this.isConnected) return;
        const own = this._store.own();
        const garmin = this._store.garmin();
        const est = this._estimate ?? null;
        const row = (sport, label) => `
            <div class="settings-tile" data-sport-only="${sport}">
                <label for="lthr-${sport}" class="settings-tile--label">${esc(label)}</label>
                <input id="lthr-${sport}" class="settings-tile--input input" name="${sport}" type="number" min="80" max="230" step="1"
                       inputmode="numeric" value="${esc(own[sport] ?? '')}" placeholder="${garmin[sport] ? esc(t('settings.fromGarmin', {value: garmin[sport]})) : 'bpm'}">
                <span class="settings-tile--unit">bpm</span>
            </div>`;
        this.innerHTML = `
            <form class="settings-tiles--cont hr-thresholds">
                <p class="settings-tile--hint">${esc(t('settings.thresholdsHint'))}</p>
                ${row('cycling', t('settings.lthrCycling'))}
                ${row('running', t('settings.lthrRunning'))}
                <div class="settings-tile" data-sport-only="running">
                    <label for="lt-pace" class="settings-tile--label">${esc(t('settings.ltPaceRunning'))}</label>
                    <input id="lt-pace" class="settings-tile--input input" name="runningPace" type="text" inputmode="decimal" autocomplete="off"
                           pattern="\\d{1,2}[:.,']\\d{1,2}" value="${own.runningPace ? fmtPace(own.runningPace) : ''}"
                           placeholder="${est ? esc(t('settings.paceEstimated', {pace: fmtPace(est.pace)})) : 'm:ss'}" aria-describedby="lt-pace-hint">
                    <span class="settings-tile--unit">/km</span>
                </div>
                <p class="settings-tile--hint" id="lt-pace-hint" data-sport-only="running">${est
                    ? `${esc(t('settings.ltPaceEstimatedHint', {runs: est.runs, pace: fmtPace(est.pace)}))} <button type="button" class="btn btn--quiet hr-thresholds__use" data-use-pace="${est.pace}">${esc(t('common.use'))}</button>`
                    : esc(t('settings.ltPaceDefaultHint'))}</p>
                ${this._paceError ? `<p class="settings-tile--hint hr-thresholds__error" role="alert">${esc(t('settings.ltPaceError'))}</p>` : ''}
                <div class="hr-thresholds__foot">
                    <button type="submit" class="btn btn--secondary hr-thresholds__save">${esc(t('settings.saveThresholds'))}</button>
                    <span class="hr-thresholds__status" role="status" aria-live="polite">${this._saved ? esc(t('rider.saved')) : ''}</span>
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
