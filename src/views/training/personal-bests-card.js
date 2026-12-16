//
// <personal-bests-card> on Progress: personal bests of running (over
// distances, fastest time) and cycling (over durations, best power), for
// all time or a period (see training/personal-bests.js).
//
// Overview: a strip with each best (a star when set in the period; what the
// period gained, else when it was set), and under it every distance as % of
// its all-time best (up is better, for a time too): the period's best as a
// line, and every effort of the period as shading (darker = more of them).
// A distance tapped, in the strip or the chart: its history, as steps (a
// best holds until it is beaten), until tapped again or Back.
//
// data = {today, summaries}
//

import './personal-bests.css';
import { ToggleCard } from './progress-cards.js';
import { token } from './uplot-chart.js';
import { daySec } from './chart-models.js';
import { chipSelect } from './chip-select.js';
import { pbOverview } from '../../training/personal-bests.js';
import { fmtPace } from '../../analysis/run.js';
import { esc, fmtDay } from './format.js';
import { t } from '../../i18n/index.js';

const PERIODS = {'90d': 90, '1y': 365, all: null};
const BINS = 12;

const clock = s => {
    const x = Math.round(s), h = Math.floor(x / 3600), m = Math.floor(x / 60) % 60, sec = x % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

const DISTANCE_KEYS = {1609: 'pb.mile', 21097: 'pb.half', 42195: 'pb.marathon'};
const distanceLabel = m => (DISTANCE_KEYS[m] ? t(DISTANCE_KEYS[m]) : `${m / 1000} km`);
const durationLabel = s => (s < 60 ? `${s} s` : s < 3600 ? `${s / 60} min` : `${s / 3600} h`);
const keyLabel = (key, sport) => (sport === 'run' ? distanceLabel(key) : durationLabel(key));

const fmtValue = (v, sport) => (sport === 'run' ? clock(v) : `${Math.round(v)} W`);
const fmtGain = (g, sport) => (sport === 'run' ? `−${g < 60 ? `${Math.round(g)} s` : clock(g)}` : `+${Math.round(g)} W`);
const monthYear = day => fmtDay(day, {month: 'short', year: 'numeric'});
const fmtPct = v => `${Math.round(v)} %`;

// a distance's history: % of its all-time best at each new best, held to today
function progressionChart(o, key, today, colors = {}) {
    const k = o.keys.find(x => x.key === key);
    const p = k.progression;
    const pct = v => (o.lower ? k.ever.value / v : v / k.ever.value) * 100;
    const x = p.map(e => daySec(e.day));
    const steps = p.map(e => pct(e.value));
    const held = today && today > p[p.length - 1].day;
    if(held) { x.push(daySec(today)); steps.push(steps[steps.length - 1]); }
    const low = Math.min(...steps);
    const model = {
        x,
        series: [
            {label: keyLabel(key, o.sport), color: colors.accent, kind: 'step', values: steps},
            {label: t('pb.best'), color: colors.accent, kind: 'points', values: held ? [...steps.slice(0, -1), null] : steps},
        ],
        today: daySec(today),
        // a little room past today, for the last date's label
        xRange: [x[0], x[x.length - 1] + Math.max(86400 * 7, (x[x.length - 1] - x[0]) * 0.06)],
        yRange: [Math.max(0, Math.floor((low - 2) / 5) * 5), 101],
        xFormat: v => monthYear(new Date(v * 1000).toISOString().slice(0, 10)),
        yFormat: fmtPct,
    };
    const readout = i => {
        const e = p[Math.min(i, p.length - 1)];
        if(!e) return null;
        const prev = p[p.indexOf(e) - 1];
        return {
            title: i >= p.length ? t('pb.stillBest') : fmtDay(e.day, {day: 'numeric', month: 'short', year: 'numeric'}),
            day: e.day,
            rows: [
                {label: t('pb.best'), color: colors.accent, value: fmtValue(e.value, o.sport)},
                ...(o.sport === 'run' ? [{label: t('pb.pace'), value: `${fmtPace(e.value / key * 1000)} /km`}] : []),
                {label: t('pb.ofBest'), value: fmtPct(pct(e.value))},
                ...(prev ? [{label: t('pb.gain'), value: fmtGain(Math.abs(e.value - prev.value), o.sport)}] : []),
                ...(e.name ? [{label: t('feed.activity'), value: String(e.name)}] : []),
            ],
            more: [],
        };
    };
    return {model, readout};
}

// the overview: every key as % of its all-time best; the period's best a
// line, the period's efforts a strip per key, darker where more of that key's
// efforts are (each key's own scale: a marathon or two reads as well as a
// hundred 1 km); one tap target a column
function overviewSvg(o, {width, height, showPeriod}) {
    const L = 36, R = 6, T = 8, B = 22;
    const w = Math.max(200, width), pw = w - L - R, ph = height - T - B;
    const all = o.keys.flatMap(k => k.efforts).concat(o.keys.map(k => k.periodPct).filter(v => v !== null)).sort((a, b) => a - b);
    const p5 = all.length ? all[Math.floor(all.length * 0.05)] : 90;
    const lo = Math.max(50, Math.min(90, Math.floor((p5 - 1) / 5) * 5));
    const y = v => T + (1 - (Math.max(lo, Math.min(101, v)) - lo) / (101 - lo)) * ph;
    const colW = pw / o.keys.length;
    const cx = i => L + colW * (i + 0.5);
    const binH = (100 - lo) / BINS;
    const counts = o.keys.map(k => {
        const c = Array(BINS).fill(0);
        for(const v of k.efforts) c[Math.max(0, Math.min(BINS - 1, Math.floor((v - lo) / binH)))] += 1;
        return c;
    });
    const step = 100 - lo > 25 ? 10 : 5;
    const out = [];
    for(let v = lo; v <= 100; v += step) {
        out.push(`<line class="pb-grid" x1="${L}" x2="${w - R}" y1="${y(v)}" y2="${y(v)}"/>`,
            `<text class="pb-axis" x="${L - 4}" y="${y(v) + 4}" text-anchor="end">${v} %</text>`);
    }
    counts.forEach((c, i) => {
        const most = Math.max(...c);
        c.forEach((n, b) => {
            if(!n) return;
            const top = y(lo + (b + 1) * binH), bottom = y(lo + b * binH);
            out.push(`<rect class="pb-bin" x="${L + colW * i + colW * 0.22}" y="${top}" width="${colW * 0.56}" height="${bottom - top}" fill-opacity="${(0.08 + 0.82 * n / most).toFixed(2)}"/>`);
        });
    });
    out.push(`<line class="pb-ever" x1="${L}" x2="${w - R}" y1="${y(100)}" y2="${y(100)}"/>`);
    if(showPeriod) {
        let d = '';
        o.keys.forEach((k, i) => { if(k.periodPct === null) { d += ' '; return; } d += `${/[\d]$/.test(d) ? ' L' : ' M'}${cx(i)} ${y(k.periodPct)}`; });
        out.push(`<path class="pb-period" d="${d.trim()}"/>`);
        o.keys.forEach((k, i) => {
            if(k.periodPct !== null) out.push(`<circle class="pb-dot${k.isNew ? ' pb-dot--new' : ''}" cx="${cx(i)}" cy="${y(k.periodPct)}" r="4"/>`);
        });
    }
    o.keys.forEach((k, i) => {
        out.push(`<text class="pb-axis" x="${cx(i)}" y="${height - 6}" text-anchor="middle">${esc(keyLabel(k.key, o.sport))}</text>`);
        if(k.ever) out.push(`<rect class="pb-hit" data-pb-key="${k.key}" x="${L + colW * i}" y="0" width="${colW}" height="${height}"><title>${esc(keyLabel(k.key, o.sport))}</title></rect>`);
    });
    const label = o.keys.filter(k => k.ever).map(k => `${keyLabel(k.key, o.sport)} ${fmtValue(k.ever.value, o.sport)}${showPeriod && k.periodPct !== null ? `, ${fmtPct(k.periodPct)}` : ''}`).join('; ');
    return `<svg class="pb-chart" width="${w}" height="${height}" viewBox="0 0 ${w} ${height}" role="img" aria-label="${esc(`${t('pb.title')}: ${label}`)}">${out.join('')}</svg>`;
}

class PersonalBestsCard extends ToggleCard {
    get title() { return t('pb.title'); }
    emptyText() { return t('pb.empty'); }

    connectedCallback() {
        super.connectedCallback();
        // the overview is drawn to the card's width: again when that changes
        if(!this._pbResize && typeof ResizeObserver === 'function' && this.$plot) {
            this._pbResize = new ResizeObserver(() => {
                const w = this.$plot?.clientWidth;
                if(w && Math.abs(w - (this._pbWidth ?? 0)) > 1) this.drawOverview();
            });
            this._pbResize.observe(this.$plot);
        }
    }
    disconnectedCallback() {
        super.disconnectedCallback?.();
        this._pbResize?.disconnect();
        this._pbResize = null;
    }

    setup() {
        const summaries = this.data?.summaries ?? [], today = this.data?.today;
        this.period = this.period ?? '1y';
        // until the rider picks one: running if it has any best, else cycling (data
        // keeps arriving while activities are read, so this is worked out again each time)
        if(!this.sportPicked) {
            this.sport = pbOverview(summaries, {sport: 'run', today}).any || !pbOverview(summaries, {sport: 'ride', today}).any ? 'run' : 'ride';
        }
    }

    head() {
        return `<h2 class="card__title">${esc(this.title)}</h2><div class="mc-toggles">${
            chipSelect(t('training.sport'), 'pb-sport', [['run', t('pb.run')], ['ride', t('pb.ride')]], this.sport)}${
            chipSelect(t('pb.period'), 'pb-period', [['90d', t('training.days90')], ['1y', t('training.year1')], ['all', t('training.allTime')]], this.period)}</div>`;
    }

    intro() {
        const o = this.overview;
        if(!o?.any) return '';
        const inPeriod = !!o.from;
        const cells = o.keys.map(k => {
            const label = esc(keyLabel(k.key, o.sport));
            if(!k.ever) return `<button type="button" class="pb-cell" disabled><span class="pb-cell__label">${label}</span><span class="pb-cell__value">–</span><span class="pb-cell__sub">&nbsp;</span></button>`;
            // set in the period: a star with what it gained; else when it was set
            const sub = inPeriod && k.isNew ?
                `<span class="pb-cell__sub pb-cell__sub--gain"><svg class="pb-cell__new" role="img" aria-label="${esc(t('pb.newMark'))}"><use href="#icon-star-fill"></use></svg>${esc(k.gain !== null ? fmtGain(k.gain, o.sport) : t('pb.new'))}</span>` :
                `<span class="pb-cell__sub">${esc(monthYear(k.ever.day))}</span>`;
            return `<button type="button" class="pb-cell" data-pb-key="${k.key}" aria-pressed="${k.key === this.drill}"><span class="pb-cell__label">${label}</span><span class="pb-cell__value">${esc(fmtValue(k.ever.value, o.sport))}</span>${sub}</button>`;
        }).join('');
        const drill = this.drill !== null && this.drill !== undefined ?
            `<div class="pb-drill"><button type="button" class="btn btn--secondary" data-pb-back>${esc(t('pb.back'))}</button><b>${esc(t('pb.history', {name: keyLabel(this.drill, o.sport)}))}</b></div>` : '';
        return `<div class="pb-strip">${cells}</div>${drill}`;
    }

    foot() {
        const o = this.overview;
        if(!o?.any) return '';
        if(this.drill !== null && this.drill !== undefined) return `<p class="card__note">${esc(t('pb.stepNote'))}</p>`;
        const inPeriod = !!o.from;
        const item = (kind, words) => `<span class="pb-legend__item"><span class="pb-key pb-key--${kind}"></span>${esc(words)}</span>`;
        const legend = `<p class="card__note pb-legend">${item('ever', t('pb.allTimeBest'))}${inPeriod ? item('period', t('pb.periodBest')) : ''}${item('efforts', t('pb.efforts'))}</p>`;
        const names = keys => keys.map(k => keyLabel(k, o.sport)).join(', ');
        const facts = [
            ...(inPeriod ? [o.newKeys.length ? t('pb.newIn', {list: names(o.newKeys)}) : t('pb.noneNew')] : []),
            ...(o.oldest !== null ? [t('pb.oldest', {name: keyLabel(o.oldest, o.sport), day: monthYear(o.keys.find(k => k.key === o.oldest).ever.day)})] : []),
        ];
        return `${legend}<p class="card__note">${esc(facts.join(' · '))}</p><p class="card__note">${esc(t('pb.tap'))}</p>`;
    }

    onHeadClick(e) {
        const sp = e.target.closest('[data-pb-sport]');
        if(sp) { this.sport = sp.dataset.pbSport; this.sportPicked = true; this.drill = null; this.rebuild(); return; }
        const pd = e.target.closest('[data-pb-period]');
        if(pd) { this.period = pd.dataset.pbPeriod; this.rebuild(); return; }
        if(e.target.closest('[data-pb-back]')) { this.drill = null; this.rebuild(); return; }
        const k = e.target.closest('[data-pb-key]');
        if(k) {
            const key = Number(k.dataset.pbKey);
            this.drill = this.drill === key ? null : key;
            this.rebuild();
        }
    }

    chart() {
        this.setup();
        this.overview = pbOverview(this.data?.summaries ?? [], {sport: this.sport, today: this.data?.today, days: PERIODS[this.period] ?? null});
        const o = this.overview;
        if(this.drill !== null && this.drill !== undefined && !o.keys.find(k => k.key === this.drill)?.ever) this.drill = null;
        if(this.drill === null || this.drill === undefined) return {model: {x: [], series: []}, readout: () => null};
        return progressionChart(o, this.drill, this.data?.today, {accent: token(this, '--accent')});
    }

    // the base draws the history (uPlot); the overview is drawn here, in its place
    rebuild() {
        super.rebuild();
        this.drawOverview();
    }

    drawOverview() {
        if(!this._data || !this.isConnected || !this.$plot || !this.overview?.any) return;
        if(this.drill !== null && this.drill !== undefined) return;
        const width = this.$plot.clientWidth || 320;
        this._pbWidth = width;
        this.$plot.innerHTML = overviewSvg(this.overview, {width, height: this.size().height, showPeriod: !!this.overview.from});
    }
}

customElements.define('personal-bests-card', PersonalBestsCard);

export { PersonalBestsCard, progressionChart, overviewSvg };
