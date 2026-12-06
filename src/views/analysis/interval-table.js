//
// <interval-table>: a ride's intervals — from the workout's steps, the
// file's laps, or found from power — one compact line each (time, average
// against target, status); a tap opens its details below it and zooms the
// chart to it ('interval-zoom' {start, end}, bubbles). Recoveries stay
// folded away behind a toggle. Climbs (src/analysis/climbs.js) follow in a
// list of their own, with the same details plus length, height, gradient,
// VAM and W/kg.
//
//   el.data = {analysis, ftp, run}
//   el.openAt(index)   open the interval holding that sample (a click on the chart)
//   el.pick(index)     while marking your own: a tap on the chart (start, then end)
//
// Edit: where the intervals come from (automatic, laps, found, every km or
// mile, your own, none); 'intervals-choice' {choice} bubbles (null: automatic).
//

import { esc } from '../training/format.js';
import { fmtPace } from '../../analysis/run.js';
import { t, onLocaleChange } from '../../i18n/index.js';

const SOURCE = {
    workout: 'From the workout\'s steps.',
    laps: 'From the laps in the activity file.',
    detected: 'Found from your power: 30 s or more at 88 % of FTP or above.',
    'detected-pace': 'Found from your grade-adjusted pace: three or more reps of about one length, 20 % faster than your usual pace, with about one recovery between them.',
    splits: 'Every km or mile, as you chose.',
    mine: 'Marked by you.',
};
const MODE_KEYS = [
    ['auto', 'analysis.modeAuto'],
    ['laps', 'analysis.modeLaps'],
    ['found', 'analysis.modeFound'],
    ['km', 'analysis.modeKm'],
    ['mile', 'analysis.modeMile'],
    ['mine', 'analysis.modeMine'],
    ['none', 'analysis.modeNone'],
];
// a set of similar reps in one line: 6 × 800 m @ 3:42 /km, 1:30 recovery, last 3 % slower
function setLine(set) {
    const pace = num(set.speed) && set.speed > 0 ? ` @ ${fmtPace(1000 / set.speed)} /km` : '';
    const rest = num(set.rest) && set.rest > 0 ? `, ${clock(set.rest)} recovery` : '';
    const fade = num(set.fade) && Math.abs(set.fade) >= 1 ? `, last ${Math.abs(set.fade).toFixed(0)} % ${set.fade > 0 ? 'slower' : 'faster'} than the first` : '';
    return `<b>${set.count} × ${esc(set.label)}</b>${pace}${rest}${fade}`;
}
const statusLabel = s => (s === 'done' ? t('analysis.statusDone') : s === 'cut-short' ? t('analysis.statusCutShort') : s === 'skipped' ? t('analysis.statusSkipped') : s);
const num = x => Number.isFinite(x);
const w = x => (num(x) ? `${Math.round(x)}` : '–');
const pct = x => (num(x) ? `${Math.round(x * 100)} %` : '–');
const km = m => (num(m) ? (m >= 1000 ? `${(m / 1000).toFixed(1)} km` : `${Math.round(m)} m`) : '–');
const grade = g => (num(g) ? `${g.toFixed(1)} %` : '–');
const signed = (x, unit = '') => {
    if(!num(x)) return '–';
    const r = Math.round(x);
    return `${r > 0 ? '+' : r < 0 ? '−' : '±'}${Math.abs(r)}${unit}`;
};
// 4:00, 1:02:30
const clock = s => {
    if(!num(s)) return '–';
    const tSec = Math.round(s), h = Math.floor(tSec / 3600), m = Math.floor(tSec / 60) % 60, sec = tSec % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

// how close a rep came to its target: within 5 % good, 10 % fair
const closeness = pctDiff => (!num(pctDiff) ? null : Math.abs(pctDiff) <= 5 ? 'good' : Math.abs(pctDiff) <= 10 ? 'fair' : 'off');

class IntervalTable extends HTMLElement {
    connectedCallback() {
        if(!this.listening) {
            this.listening = true;
            this.open = null;           // the interval whose details show
            this.showRests = false;
            this.addEventListener('click', e => {
                const target = /** @type {HTMLElement} */ (e.target);
                if(target.closest('[data-rests]')) { this.showRests = !this.showRests; this.render(); return; }
                if(target.closest('[data-edit]')) { this.editing = !this.editing; this.pending = null; this.render(); return; }
                const mode = target.closest('[data-mode]');
                if(mode) { this.choose(mode.getAttribute('data-mode')); return; }
                const remove = target.closest('[data-remove-iv]');
                if(remove) { this.removeMarked(Number(remove.getAttribute('data-remove-iv'))); return; }
                const b = target.closest('[data-toggle]');
                if(!b) return;
                const key = b.getAttribute('data-toggle');
                const i = key.startsWith('c') ? key : Number(key);
                this.open = this.open === i ? null : i;
                this.render();
                const zoom = b.getAttribute('data-zoom');
                if(this.open === i && zoom) {
                    const [start, end] = zoom.split(',').map(Number);
                    this.dispatchEvent(new CustomEvent('interval-zoom', {bubbles: true, detail: {start, end}}));
                }
            });
        }
        if(!this._offLocale) this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this._offLocale?.();
        this._offLocale = null;
    }

    set data(d) { this._data = d; this.open = null; this.render(); }

    get mode() { return this._data?.analysis?.intervalChoice ?? 'auto'; }

    // the intervals as they are now (the work ones, else the laps): where "my own" starts from
    marked() {
        const list = (this._data?.analysis?.intervals ?? []).filter(iv => num(iv.start) && num(iv.end) && iv.end > iv.start);
        const work = list.filter(iv => iv.kind === 'work');
        return (work.length ? work : list.filter(iv => iv.kind === 'lap')).map(iv => ({start: iv.start, end: iv.end}));
    }

    emit(choice) {
        this.dispatchEvent(new CustomEvent('intervals-choice', {bubbles: true, detail: {choice}}));
    }

    choose(mode) {
        this.pending = null;
        if(mode === 'auto') this.emit(null);
        else if(mode === 'mine') this.emit({mode, intervals: this.marked()});   // starts from what's there
        else this.emit({mode});
    }

    removeMarked(i) {
        const iv = (this._data?.analysis?.intervals ?? [])[i];
        if(!iv) return;
        this.emit({mode: 'mine', intervals: this.marked().filter(m => !(m.start === iv.start && m.end === iv.end))});
    }

    // marking your own: the first tap is the start, the second the end
    pick(index) {
        if(!this.editing || this.mode !== 'mine' || !num(index)) return false;
        if(!num(this.pending)) { this.pending = index; this.render(); return true; }
        const start = Math.min(this.pending, index), end = Math.max(this.pending, index) + 1;
        this.pending = null;
        if(end - start >= 5) this.emit({mode: 'mine', intervals: [...this.marked(), {start, end}]});
        else this.render();
        return true;
    }

    head(extra = '') {
        return `<div class="it-head">
                <h2 class="card__title">${esc(t('analysis.intervals'))}</h2>
                ${extra}
                ${this._data?.readOnly ? '' : `<button type="button" class="btn btn--quiet it-edit-btn" data-edit aria-pressed="${!!this.editing}">${esc(this.editing ? t('ride.done') : t('dialog.edit'))}</button>`}
            </div>
            ${this.editing ? `<div class="it-edit" data-k="edit">
                <div class="segmented it-modes" role="group" aria-label="${esc(t('analysis.intervalsFrom'))}">${MODE_KEYS.map(([k, key]) =>
                    `<button type="button" class="segmented__opt" data-mode="${k}" aria-pressed="${k === this.mode}">${esc(t(key))}</button>`).join('')}</div>
                ${this.mode === 'mine' ? `<p class="card__note it-mark" data-k="mark">${num(this.pending)
                    ? 'Now tap the chart where it ends.'
                    : 'Tap the chart where an interval starts, then where it ends. × removes one.'}</p>` : ''}
            </div>` : ''}`;
    }

    // a click on the chart: open the interval holding that sample (showing
    // the recoveries if it is one) and bring it into view
    openAt(index) {
        const list = this._data?.analysis?.intervals ?? [];
        const i = list.findIndex(iv => iv.start !== null && index >= iv.start && index < iv.end);
        if(i < 0) {
            // not in an interval: the climb holding it, if any
            const c = (this._data?.analysis?.climbs ?? []).findIndex(cl => index >= cl.start && index < cl.end);
            if(c < 0) return false;
            this.open = `c${c}`;
            this.render();
            this.querySelector(`[data-climb="${c}"]`)?.scrollIntoView?.({block: 'nearest', behavior: 'smooth'});
            return true;
        }
        if(list[i].kind === 'rest') this.showRests = true;
        this.open = i;
        this.render();
        this.querySelector(`[data-iv="${i}"]`)?.scrollIntoView?.({block: 'nearest', behavior: 'smooth'});
        return true;
    }

    label(iv) {
        if(iv.kind === 'work') return `Rep ${iv.rep}`;
        if(iv.kind === 'lap') return `Lap ${iv.lap}`;
        return t('analysis.recovery');
    }

    details(iv, rep, {power, planned}) {
        const s = iv.stats;
        const items = [
            ...(num(s?.pace) ? [['Pace', t('analysis.pace'), `${fmtPace(s.pace)} /km`]] : []),
            // a run's power (a watch's or a pod's) isn't measured against the bike's FTP
            ...(power ? [['NP', t('analysis.np'), `${w(s?.np)} W`], ...(this._data?.run ? [] : [['% FTP', '% FTP', num(s?.pctFtp) ? `${Math.round(s.pctFtp)} %` : '–']])] : []),
            ...(planned && power && iv.kind === 'work' ? [['± target', '± target', rep ? signed(rep.diffW, ' W') : '–'], ['On target', t('analysis.onTarget'), pct(s?.onTarget)]] : []),
            ...(power ? [['Fade', t('analysis.fade'), num(s?.fade) ? signed(s.fade * 100, ' %') : '–']] : []),
            ['HR', t('analysis.hr'), num(s?.avgHr) ? `${s.avgHr}${num(s.maxHr) ? ` / ${s.maxHr}` : ''} bpm` : '–'],
            ['HR drift', t('analysis.hrDrift'), num(s?.hrDrift) ? `${signed(s.hrDrift)} bpm` : '–'],
            // a run's cadence in steps a minute (the file keeps strides)
            ['Cadence', t('analysis.cadence'), num(s?.avgCadence) ? (this._data?.run ? `${w(s.avgCadence * 2)} spm` : `${w(s.avgCadence)} rpm`) : '–'],
        ];
        return `<dl class="it-detail">${items.map(([k, l, v]) => `<div><dt>${esc(l)}</dt><dd data-l="${k}">${v}</dd></div>`).join('')}</dl>`;
    }

    climbDetails(cl, power) {
        const s = cl.stats;
        const items = [
            ['Category', t('analysis.category'), cl.category ? (cl.category === 'HC' ? 'HC' : `Cat ${cl.category}`) : t('analysis.modeNone')],
            ['Length', t('analysis.length'), km(cl.length)],
            ['Height', t('analysis.height'), `${cl.gain} m`],
            ['Gradient', t('analysis.gradient'), `${grade(cl.avgGrade)} avg, ${grade(cl.maxGrade)} max`],
            ['VAM', 'VAM', num(cl.vam) ? `${cl.vam} m/h` : '–'],
            ...(num(s?.pace) ? [['Pace', t('analysis.pace'), `${fmtPace(s.pace)} /km`]] : []),
            ...(power ? [['W/kg', 'W/kg', num(cl.wkg) ? cl.wkg.toFixed(2) : '–'], ['NP', t('analysis.np'), `${w(s?.np)} W`], ...(this._data?.run ? [] : [['% FTP', '% FTP', num(s?.pctFtp) ? `${Math.round(s.pctFtp)} %` : '–']]),
                ['Fade', t('analysis.fade'), num(s?.fade) ? signed(s.fade * 100, ' %') : '–']] : []),
            ['HR', t('analysis.hr'), num(s?.avgHr) ? `${s.avgHr}${num(s.maxHr) ? ` / ${s.maxHr}` : ''} bpm` : '–'],
            ['HR drift', t('analysis.hrDrift'), num(s?.hrDrift) ? `${signed(s.hrDrift)} bpm` : '–'],
            ['Cadence', t('analysis.cadence'), num(s?.avgCadence) ? `${w(s.avgCadence)} rpm` : '–'],
            ['From', t('analysis.from'), `${cl.startAlt} m to ${cl.topAlt} m, at km ${(cl.startDistance / 1000).toFixed(1)}`],
        ];
        return `<dl class="it-detail">${items.map(([k, l, v]) => `<div><dt>${esc(l)}</dt><dd data-l="${k}">${v}</dd></div>`).join('')}</dl>`;
    }

    climbRows(climbs, power) {
        return climbs.map((cl, c) => {
            const s = cl.stats;
            const open = this.open === `c${c}`;
            const name = esc(`Climb ${cl.climb}`);
            const cat = cl.category ? `${cl.category === 'HC' ? 'HC' : `Cat ${cl.category}`} · ` : '';
            const main = num(s?.pace) ? `<span class="it-avg"><b>${fmtPace(s.pace)}</b> /km</span>`
                : power
                ? `<span class="it-avg"><b>${w(s?.avgPower)}</b> W</span>`
                : `<span class="it-avg"><b>${num(s?.avgHr) ? s.avgHr : '–'}</b> bpm</span>`;
            return `<li class="it-row is-climb${open ? ' is-open' : ''}" data-climb="${c}">
                <button type="button" class="it-sum" data-toggle="c${c}" data-zoom="${cl.start},${cl.end}"
                    aria-expanded="${open}" aria-label="${name}: ${open ? 'hide' : 'show'} details and zoom the chart to it">
                    <span class="it-name">${name}</span>
                    <span class="it-time" data-l="Time">${clock(s?.duration)}</span>
                    ${main}
                    <span class="it-state it-climb">${cat}${km(cl.length)} · ${grade(cl.avgGrade)}</span>
                    <span class="it-chev" aria-hidden="true"></span>
                </button>
                ${open ? this.climbDetails(cl, power) : ''}
            </li>`;
        }).join('');
    }

    climbSection(climbs, power) {
        if(!climbs.length) return '';
        return `<div class="it-head it-climbs-head"><h2 class="card__title">${esc(t('analysis.climbs'))}</h2></div>
            <p class="card__note it-source">At least 500 m long, 25 m up and 3 % on average.</p>
            <ul class="it-list it-climbs list-reset">${this.climbRows(climbs, power)}</ul>`;
    }

    render() {
        if(!this._data || !this.isConnected) return;
        const {analysis} = this._data;
        const list = analysis.intervals ?? [];
        const climbs = analysis.climbs ?? [];
        if(!list.length) {
            this.innerHTML = `<div class="card it">${this.head()}
                <p class="card__note">${this.mode === 'mine' ? 'None marked yet.' : this.mode === 'none' ? 'No intervals, as you chose.' : this._data?.run ?
                    'No intervals in this run: no workout, no laps you pressed, and no set of reps in your pace (three or more of about one length, clearly faster than the rest of the run).' :
                    analysis.hasPower ?
                    'No intervals in this ride: no workout, no laps, and no efforts of 30 s or more at 88 % of FTP.' :
                    'No intervals in this ride: no workout or laps, and no power to find efforts from.'}</p>
                ${this.climbSection(climbs, analysis.hasPower)}</div>`;
            return;
        }
        const planned = analysis.intervalSource === 'workout';
        const reps = new Map((analysis.reps ?? []).map(r => [r.rep, r]));
        const power = analysis.hasPower;
        const rests = list.filter(iv => iv.kind === 'rest').length;
        const rows = list.map((iv, i) => {
            if(iv.kind === 'rest' && !this.showRests) return '';
            const s = iv.stats;
            const rep = iv.kind === 'work' ? reps.get(iv.rep) : null;
            const status = rep ? rep.status : null;
            const open = this.open === i;
            const target = planned && num(iv.target) && iv.target > 0 ? iv.target : null;
            // the headline number: watts (against the target), else a run's pace, else heart rate
            const main = num(s?.pace) ? `<span class="it-avg"><b>${fmtPace(s.pace)}</b> /km</span>`
                : power
                ? `<span class="it-avg"${rep ? ` data-close="${closeness(rep.diffPct) ?? ''}"` : ''}><b>${w(s?.avgPower)}</b>${target ? ` / ${w(target)}` : ''} W</span>`
                : `<span class="it-avg"><b>${num(s?.avgHr) ? s.avgHr : '–'}</b> bpm</span>`;
            const name = esc(this.label(iv));
            return `<li class="it-row${iv.kind === 'work' ? ' is-work' : ''}${iv.kind === 'rest' ? ' is-rest' : ''}${open ? ' is-open' : ''}" data-iv="${i}">
                <button type="button" class="it-sum" data-toggle="${i}"${iv.start !== null ? ` data-zoom="${iv.start},${iv.end}"` : ''}
                    aria-expanded="${open}" aria-label="${name}: ${open ? 'hide' : 'show'} details${iv.start !== null ? ' and zoom the chart to it' : ''}">
                    <span class="it-name">${name}</span>
                    <span class="it-time" data-l="Time">${clock(s ? s.duration : iv.planned)}</span>
                    ${main}
                    <span class="it-state">${status && status !== 'done' ? `<span class="badge it-status" data-status="${status}">${esc(statusLabel(status))}</span>` : ''}</span>
                    <span class="it-chev" aria-hidden="true"></span>
                </button>
                ${this.editing && this.mode === 'mine' && iv.kind === 'work' ? `<button type="button" class="btn btn--quiet it-remove" data-remove-iv="${i}" aria-label="Remove interval ${iv.rep}">×</button>` : ''}
                ${open ? this.details(iv, rep, {power, planned}) : ''}
            </li>`;
        }).join('');
        this.innerHTML = `<div class="card it">
            ${this.head(rests ? `<button type="button" class="btn btn--quiet it-rests" data-rests aria-pressed="${this.showRests}">${esc(t(this.showRests ? 'analysis.hideRecoveries' : 'analysis.showRecoveries', {count: rests}))}</button>` : '')}
            ${(analysis.sets ?? []).length ? `<p class="it-sets" data-k="sets">${analysis.sets.map(setLine).join('<br>')}</p>` : ''}
            <p class="card__note it-source">${esc(SOURCE[analysis.intervalSource] ?? '')} Tap an interval, here or on the chart, for its details.</p>
            <ul class="it-list list-reset">${rows}</ul>
            ${this.climbSection(climbs, power)}
        </div>`;
    }
}

customElements.define('interval-table', IntervalTable);

export { IntervalTable };
