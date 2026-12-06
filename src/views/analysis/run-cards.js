//
// <run-cards>: what a run's file says, next to the ride cards: pace and
// grade-adjusted pace (GAP), NGP and the run's load (rTSS) when a threshold
// pace is set, climbing, pace:HR decoupling; running dynamics (cadence,
// step length, ground contact, vertical oscillation and ratio, balance)
// where the watch or strap recorded them; and splits per km. A split zooms
// the chart to it ('interval-zoom', bubbles).
//
//   el.data = {run}      run: analyseRun's
//

import { esc } from '../training/format.js';
import { fmtPace } from '../../analysis/run.js';
import { t, onLocaleChange } from '../../i18n/index.js';

const num = x => Number.isFinite(x);
const clock = s => {
    const tSec = Math.round(s), h = Math.floor(tSec / 3600), m = Math.floor(tSec / 60) % 60, sec = tSec % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};
const pace = s => (num(s) ? `${fmtPace(s)}<small> /km</small>` : '–');

class RunCards extends HTMLElement {
    connectedCallback() {
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('click', e => {
                const b = e.target.closest('[data-zoom]');
                if(!b) return;
                const [start, end] = b.dataset.zoom.split(',').map(Number);
                this.dispatchEvent(new CustomEvent('interval-zoom', {bubbles: true, detail: {start, end}}));
            });
        }
        if(!this._offLocale) this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this._offLocale?.();
        this._offLocale = null;
    }

    set data(d) { this._data = d; this.render(); }

    card(name, title, body, note = '') {
        return `<section class="card rc-card" data-card="${name}"><h2 class="card__title">${title}</h2>${body}${note ? `<p class="card__note">${note}</p>` : ''}</section>`;
    }

    facts(items) {
        return `<dl class="df-stat-grid rc-facts">${items.map(([k, l, v, n]) => `<div><dt>${esc(l)}</dt><dd data-l="${esc(k)}">${v}</dd>${n ? `<small>${esc(n)}</small>` : ''}</div>`).join('')}</dl>`;
    }

    paceCard(r) {
        const items = [
            ['Pace', t('analysis.pace'), pace(r.pace), `${(r.distance / 1000).toFixed(2)} km in ${clock(r.movingSeconds)} moving`],
            ['GAP', t('analysis.gap'), pace(r.gapPace), 'as if it were flat'],
            ['NGP', t('analysis.ngp'), pace(r.ngpPace), 'what it cost, hills and surges in'],
        ];
        if(num(r.rtss)) items.push(['rTSS', t('analysis.rtss'), `${r.rtss}`, `intensity ${r.intensity.toFixed(2)}`]);
        if(r.gain > 0 || r.loss > 0) items.push(['Elevation', t('analysis.elevation'), `+${r.gain}<small> m</small> −${r.loss}<small> m</small>`, '']);
        if(num(r.decoupling)) items.push(['Decoupling', t('analysis.decoupling'), `${r.decoupling.toFixed(1)}<small> %</small>`,
            r.decoupling < 5 ? 'steady: heart rate held with pace' : 'heart rate drifted up against pace']);
        if(num(r.avgPower)) items.push(['Power', t('analysis.power'), `${r.avgPower}<small> W</small>`, 'running power']);
        const note = num(r.rtss) ? '' : 'Set your running threshold pace in Profile & Thresholds (or Settings) to see this run\'s load (rTSS).';
        return this.card('run-pace', esc(t('analysis.pace')), this.facts(items), note);
    }

    dynamicsCard(r) {
        const d = r.dynamics, items = [];
        if(num(d.cadence)) items.push(['Cadence', t('analysis.cadence'), `${d.cadence}<small> spm</small>`, 'steps per minute']);
        if(num(d.stepLength)) items.push(['Step length', t('analysis.stepLength'), `${d.stepLength.toFixed(2)}<small> m</small>`, '']);
        if(num(d.stanceTime)) items.push(['Ground contact', t('analysis.groundContact'), `${d.stanceTime}<small> ms</small>`, '']);
        if(num(d.stanceBalance)) items.push(['GCT balance', t('analysis.gctBalance'), `${d.stanceBalance.toFixed(1)}<small> % L</small>`, '']);
        if(num(d.verticalOscillation)) items.push(['Vertical oscillation', t('analysis.verticalOscillation'), `${d.verticalOscillation.toFixed(1)}<small> cm</small>`, '']);
        if(num(d.verticalRatio)) items.push(['Vertical ratio', t('analysis.verticalRatio'), `${d.verticalRatio.toFixed(1)}<small> %</small>`, '']);
        if(!items.length) return '';
        return this.card('run-dynamics', esc(t('analysis.runningDynamics')), this.facts(items),
            items.length === 1 ? 'Step length, ground contact and vertical oscillation need a watch or strap that records running dynamics.' : '');
    }

    splitsCard(r) {
        if(!r.splits.length) return '';
        const hr = r.splits.some(s => num(s.avgHr)), cad = r.splits.some(s => num(s.cadence)), elev = r.splits.some(s => s.gain || s.loss);
        const rows = r.splits.map(s => `<tr>
            <th scope="row"><button type="button" class="rs-km" data-zoom="${s.start},${s.end}" aria-label="Zoom the chart to km ${s.n}">${s.distance >= 1000 ? s.n : `${(s.distance / 1000).toFixed(2)}`}</button></th>
            <td>${num(s.pace) ? fmtPace(s.pace) : '–'}</td>
            <td>${num(s.gapPace) ? fmtPace(s.gapPace) : '–'}</td>
            ${hr ? `<td>${num(s.avgHr) ? s.avgHr : '–'}</td>` : ''}
            ${cad ? `<td>${num(s.cadence) ? s.cadence : '–'}</td>` : ''}
            ${elev ? `<td>+${s.gain} <small>−${s.loss}</small></td>` : ''}
        </tr>`).join('');
        return this.card('run-splits', esc(t('analysis.splits')), `<div class="rs-scroll"><table class="rc-table rs-table">
            <thead><tr><th scope="col">km</th><th scope="col">${esc(t('analysis.pace'))}</th><th scope="col">${esc(t('analysis.gap'))}</th>${hr ? `<th scope="col">${esc(t('analysis.hr'))}</th>` : ''}${cad ? '<th scope="col">spm</th>' : ''}${elev ? '<th scope="col">m</th>' : ''}</tr></thead>
            <tbody>${rows}</tbody></table></div>`, 'Tap a km to zoom the chart to it.');
    }

    render() {
        if(!this.isConnected) return;
        const r = this._data?.run;
        if(!r) { this.innerHTML = ''; return; }
        this.innerHTML = this.paceCard(r) + this.dynamicsCard(r) + this.splitsCard(r);
    }
}

customElements.define('run-cards', RunCards);

export { RunCards };
