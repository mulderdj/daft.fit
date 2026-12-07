//
// <run-cards>: what a run's file says, next to the ride cards: pace and
// grade-adjusted pace (GAP), NGP and the run's load (rTSS) when a threshold
// pace is set, climbing, pace:HR decoupling; running dynamics (cadence,
// step length, ground contact, vertical oscillation and ratio, balance)
// where the watch or strap recorded them; splits per km or mile with their
// gradient and climb; and the run's shoe. A split zooms the chart to it
// ('interval-zoom', bubbles).
//
//   el.data = {run, unit, shoes}   run: analyseRun's; unit: 'km' | 'mile';
//                                  shoes: {rideId, load(id), choose(id, shoeId)}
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
const MILE = 1.609344;

class RunCards extends HTMLElement {
    connectedCallback() {
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('click', e => {
                const u = e.target.closest('[data-unit]');
                if(u) { this.unit = u.dataset.unit; this.render(); return; }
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

    set data(d) {
        this._data = d;
        this.unit = d?.unit === 'mile' ? 'mile' : 'km';
        this.shoeState = null;
        this.render();
        this.loadShoes();
    }

    async loadShoes() {
        const s = this._data?.shoes;
        if(!s) return;
        try { this.shoeState = await s.load(s.rideId); } catch(e) { this.shoeState = null; }
        this.render();
    }

    shoeCard() {
        const st = this.shoeState;
        if(!st || !st.shoes.length) return '';
        const auto = st.shoes.find(x => x.id === st.counts);
        const opt = (v, label, sel) => `<option value="${esc(v)}"${sel ? ' selected' : ''}>${esc(label)}</option>`;
        const options = [
            opt('', auto && !st.chosen ? t('shoes.auto', {name: auto.name}) : t('shoes.autoNone'), !st.chosen),
            ...st.shoes.filter(x => !x.retiredAt || x.id === st.chosen).map(x => opt(x.id, x.name, st.chosen === x.id)),
            opt('none', t('shoes.none'), st.chosen === 'none'),
        ].join('');
        return this.card('run-shoe', esc(t('shoes.title')), `<select class="rc-shoe" data-shoe aria-label="${esc(t('shoes.title'))}">${options}</select>`);
    }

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
        const mile = this.unit === 'mile';
        const splits = (mile ? r.mileSplits : r.splits) ?? [];
        if(!splits.length) return '';
        const full = mile ? 1609 : 1000, u = mile ? 'mi' : 'km', f = mile ? MILE : 1;
        const p = s => (num(s) ? fmtPace(s * f) : '–');
        const hr = splits.some(s => num(s.avgHr)), cad = splits.some(s => num(s.cadence)), elev = splits.some(s => s.gain || s.loss);
        const rows = splits.map(s => `<tr>
            <th scope="row"><button type="button" class="rs-km" data-zoom="${s.start},${s.end}" aria-label="Zoom the chart to ${u} ${s.n}">${s.distance >= full ? s.n : `${(s.distance / (full === 1000 ? 1000 : 1609.344)).toFixed(2)}`}</button></th>
            <td>${p(s.pace)}</td>
            <td>${p(s.gapPace)}</td>
            ${hr ? `<td>${num(s.avgHr) ? s.avgHr : '–'}</td>` : ''}
            ${cad ? `<td>${num(s.cadence) ? s.cadence : '–'}</td>` : ''}
            ${elev ? `<td>${num(s.grade) ? `${s.grade > 0 ? '+' : ''}${s.grade.toFixed(1)}` : '–'}</td><td>+${s.gain} <small>−${s.loss}</small></td>` : ''}
        </tr>`).join('');
        const toggle = `<div class="rs-unit" role="group" aria-label="${esc(t('analysis.splitUnit'))}">${[['km', 'km'], ['mile', 'mi']].map(([v, l]) =>
            `<button type="button" class="rs-unit__btn" data-unit="${v}" aria-pressed="${this.unit === v}">${l}</button>`).join('')}</div>`;
        return this.card('run-splits', esc(t('analysis.splits')), `${toggle}<div class="rs-scroll"><table class="rc-table rs-table">
            <thead><tr><th scope="col">${u}</th><th scope="col">${esc(t('analysis.pace'))} /${u}</th><th scope="col">${esc(t('analysis.gap'))} /${u}</th>${hr ? `<th scope="col">${esc(t('analysis.hr'))}</th>` : ''}${cad ? '<th scope="col">spm</th>' : ''}${elev ? `<th scope="col">${esc(t('analysis.gradePct'))}</th><th scope="col">m</th>` : ''}</tr></thead>
            <tbody>${rows}</tbody></table></div>`, mile ? t('analysis.splitsTapMile') : t('analysis.splitsTapKm'));
    }

    render() {
        if(!this.isConnected) return;
        const r = this._data?.run;
        if(!r) { this.innerHTML = ''; return; }
        this.innerHTML = this.paceCard(r) + this.dynamicsCard(r) + this.splitsCard(r) + this.shoeCard();
        this.querySelector('[data-shoe]')?.addEventListener('change', async e => {
            const s = this._data?.shoes;
            if(!s) return;
            await s.choose(s.rideId, /** @type {HTMLSelectElement} */ (e.target).value || null);
            this.loadShoes();
        });
    }
}

customElements.define('run-cards', RunCards);

export { RunCards };
