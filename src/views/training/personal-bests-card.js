//
// <personal-bests-card> on Progress: the personal bests of running and
// cycling over distances (fastest time) or durations (running: best pace,
// cycling: best power), and how the picked one progressed over time.
//
// data = {today, summaries}
//

import { ToggleCard } from './progress-cards.js';
import { token } from './uplot-chart.js';
import { daySec, shortDay } from './chart-models.js';
import { chipSelect } from './chip-select.js';
import { personalBests } from '../../training/personal-bests.js';
import { fmtPace } from '../../analysis/run.js';
import { esc } from './format.js';
import { t } from '../../i18n/index.js';

const clock = s => {
    const x = Math.round(s), h = Math.floor(x / 3600), m = Math.floor(x / 60) % 60, sec = x % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

const distanceLabel = m => m === 1609 ? t('pb.mile') : m === 21097 ? t('rp.half') : m === 42195 ? t('pb.marathon') : `${m / 1000} km`;
const durationLabel = s => s < 60 ? `${s} s` : s < 3600 ? `${s / 60} min` : `${s / 3600} h`;

// a best as shown: a time, a pace (m/s) or watts
function fmtValue(v, sport, basis) {
    if(basis === 'distance') return clock(v);
    return sport === 'run' ? `${fmtPace(1000 / v)} /km` : `${Math.round(v)} W`;
}

// how much a best improved on the one before it, as shown (empty for the first)
function fmtGain(b, sport, basis) {
    if(b.previous === null) return '';
    if(basis === 'distance') return `−${clock(b.previous - b.value)}`;
    if(sport === 'run') return `−${Math.round(1000 / b.previous - 1000 / b.value)} s/km`;
    return `+${Math.round(b.value - b.previous)} W`;
}

const PERIODS = {all: null, '1y': 365};

function personalBestsChart(data, {sport, basis, pick, period = 'all'}, colors = {}) {
    const list = personalBests(data.summaries ?? [], {sport, basis, today: data.today, days: PERIODS[period] ?? null});
    const row = list.find(b => b.key === pick) ?? list.find(b => b.progression.length > 1) ?? list[0];
    if(!row) return {model: {x: [], series: []}, readout: () => null, list, row: null};
    const p = row.progression;
    const model = {
        x: p.map(e => daySec(e.day)),
        series: [{label: basis === 'distance' ? distanceLabel(row.key) : durationLabel(row.key), color: colors.accent, kind: 'line', points: true, values: p.map(e => e.value)}],
        today: daySec(data.today),
        xFormat: x => shortDay(new Date(x * 1000).toISOString().slice(0, 10)),
        yFormat: v => fmtValue(v, sport, basis),
    };
    const readout = i => {
        const e = p[i];
        if(!e) return null;
        return {
            title: shortDay(e.day),
            rows: [
                {label: t('pb.best'), value: fmtValue(e.value, sport, basis)},
                ...(e.name ? [{label: t('feed.activity'), value: String(e.name)}] : []),
            ],
            more: [],
        };
    };
    return {model, readout, list, row};
}

class PersonalBestsCard extends ToggleCard {
    get title() { return t('pb.title'); }
    emptyText() { return t('pb.empty'); }
    setup() {
        const summaries = this.data?.summaries ?? [];
        // until the rider picks one: running if it has any best, else cycling (data
        // keeps arriving while activities are read, so this is worked out again each time)
        if(!this.sportPicked) {
            const has = sport => ['distance', 'duration'].some(basis => personalBests(summaries, {sport, basis}).length);
            this.sport = has('run') || !has('ride') ? 'run' : 'ride';
        }
        this.basis = this.basis ?? 'distance';
        this.period = this.period ?? 'all';
    }
    head() {
        this.setup();
        return `<h2 class="card__title">${esc(this.title)}</h2><div class="mc-toggles">${
            chipSelect(t('training.sport'), 'pb-sport', [['run', t('pb.run')], ['ride', t('pb.ride')]], this.sport)}${
            chipSelect(this.title, 'pb-basis', [['distance', t('pb.distance')], ['duration', t('pb.duration')]], this.basis)}${
            chipSelect(t('pb.period'), 'pb-period', [['all', t('training.allTime')], ['1y', t('training.year1')]], this.period)}</div>`;
    }
    // the dropdowns' own attributes: the page tags the card itself with
    // data-sport (its topic), which a click anywhere inside would match
    onHeadClick(e) {
        const sp = e.target.closest('[data-pb-sport]');
        if(sp) { this.sport = sp.dataset.pbSport; this.sportPicked = true; this.pick = null; this.rebuild(); return; }
        const ba = e.target.closest('[data-pb-basis]');
        if(ba) { this.basis = ba.dataset.pbBasis; this.pick = null; this.rebuild(); return; }
        const pd = e.target.closest('[data-pb-period]');
        if(pd) { this.period = pd.dataset.pbPeriod; this.pick = null; this.rebuild(); return; }
        const pk = e.target.closest('[data-pb]');
        if(pk) { this.pick = Number(pk.dataset.pb); this.rebuild(); return; }
    }
    foot() {
        const {list, row} = this.result ?? {list: [], row: null};
        if(!list.length) return '';
        const sport = this.sport, basis = this.basis;
        const rows = list.map(b => `<tr data-pb="${b.key}"${b === row ? ' aria-selected="true"' : ''} tabindex="0">
            <th scope="row">${esc(basis === 'distance' ? distanceLabel(b.key) : durationLabel(b.key))}</th>
            <td>${esc(fmtValue(b.value, sport, basis))}</td>
            <td><small>${esc(shortDay(b.day))}</small></td>
            <td><small>${esc(fmtGain(b, sport, basis))}</small></td></tr>`).join('');
        return `<table class="rc-table" data-k="pbs"><thead><tr><th></th><th scope="col">${esc(t('pb.best'))}</th><th scope="col">${esc(t('pb.set'))}</th><th scope="col">${esc(t('pb.gain'))}</th></tr></thead><tbody>${rows}</tbody></table>
            <p class="card__note">${esc(t('pb.note'))}</p>`;
    }
    chart() {
        this.setup();
        this.result = personalBestsChart(this.data ?? {}, {sport: this.sport, basis: this.basis, pick: this.pick, period: this.period}, {accent: token(this, '--accent')});
        return this.result;
    }
}

customElements.define('personal-bests-card', PersonalBestsCard);

export { PersonalBestsCard, personalBestsChart };
