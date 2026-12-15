//
// The rider model's cards on the Training page (src/training/rider-model.js):
//
//   <model-card>    CP and W′ from the best efforts of 2–20 min in 90 days,
//                   what W′bal uses, and the offer or the automatic setting
//   <profile-card>  the power profile: 5 s, 1 min, 5 min and FTP in W/kg,
//                   against a category table (men's or women's)
//   <cp-trend-card> CP and W′ week by week over a year (rolling 90-day fits),
//                   and how they moved in the last 6 weeks
//
// The model arrives with 'rider-model:changed' (rider-model-wiring.js); the
// last one is kept here, so a card shown later has it at once.
// data = {today, ftp, weight, summaries}
//

import './model-cards.css';
import { xf } from '../../functions.js';
import { t, getLocale } from '../../i18n/index.js';
import { powerProfile, cpTrend, cpChange, TREND_WEEKS, CATEGORIES } from '../../training/rider-model.js';
import { modelSettings } from '../../training/rider-model-settings.js';
import { modelNow } from '../../training/rider-model-wiring.js';
import { UPlotCard, token } from './uplot-chart.js';
import { durationLabel, cpTrendChart } from './chart-models.js';
import { esc, fmtDay, linkedText } from './format.js';
import { chipSelect, listenChips } from './chip-select.js';

let latest = null;
const cards = new Set();
window.addEventListener('rider-model:changed', e => {
    latest = e.detail?.data ?? null;
    for(const c of cards) c.render();
});
// this module loads with the Training pages, maybe after the model was last
// announced: ask for it once
modelNow().then(m => {
    if(latest || !m) return;
    latest = m;
    for(const c of cards) c.render();
}).catch(() => {});
// the test button is hidden during a ride
let riding = false;
xf.sub('db:watchStatus', s => {
    const now = s === 'started' || s === 'paused';
    if(now === riding) return;
    riding = now;
    for(const c of cards) c.render();
});

const kj = w => `${(w / 1000).toFixed(1)} kJ`;

const segmented = chipSelect;

class ModelCardBase extends HTMLElement {
    set data(d) { this._data = d; this.render(); }
    get data() { return this._data; }
    connectedCallback() {
        cards.add(this);
        if(!this.listening) {
            this.listening = true;
            this.addEventListener('click', e => this.onClick(e));
            listenChips(this, e => this.onClick(e));
        }
        this.render();
    }
    disconnectedCallback() { cards.delete(this); }
    // a shared athlete's model comes with the page data; the rider's own is pushed
    get model() { return this._data?.viewing ? (this._data.model ?? null) : latest; }
}

class CpTrendPlot extends UPlotCard {
    head() { return ''; }
    emptyText() { return t('mc.trendEmpty'); }
    foot() {
        const fitted = (this.result?.rows ?? []).filter(r => r.cp !== null);
        let delta = '';
        if(fitted.length >= 2) {
            const first = fitted[0], last = fitted[fitted.length - 1];
            const dCp = last.cp - first.cp;
            const dWp = (last.wprime - first.wprime) / 1000;
            const fmtS = (v, u, d = 0) => `${v > 0 ? '+' : v < 0 ? '−' : '±'}${Math.abs(v).toFixed(d)} ${u}`;
            delta = `<p class="card__note" data-k="trend-delta">${esc(t('mc.since', {day: fmtDay(first.week, {day: 'numeric', month: 'short'}), cp: fmtS(dCp, 'W'), wp: fmtS(dWp, 'kJ', 1)}))}</p>`;
        }
        return `<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> CP (W) <span class="pc-key pc-key--model"></span> W′ (kJ)</p>${delta}<p class="card__note">${esc(t('mc.trendNote'))}</p>`;
    }
    chart() {
        this.result = cpTrendChart(this.data, {accent: token(this, '--accent'), good: token(this, '--good')});
        return this.result;
    }
}
customElements.define('cp-trend-plot', CpTrendPlot);

class ModelCard extends ModelCardBase {
    onClick(e) {
        const b = e.target.closest('[data-mc], [data-mode], [data-mc-view]');
        if(!b) return;
        if(b.dataset.mcView) { this.view = b.dataset.mcView; this.render(); return; }
        if(b.dataset.mode) modelSettings.set({mode: b.dataset.mode});
        else if(b.dataset.mc === 'use' && this.model?.offer) modelSettings.set({use: {cp: this.model.offer.cp, wprime: this.model.offer.wprime}});
        else if(b.dataset.mc === 'unuse') modelSettings.set({use: null});
        else if(b.dataset.mc === 'ride-test' && !riding) { xf.dispatch('tests:ride', '3-12'); return; }
        this.render();
    }

    render() {
        if(!this.isConnected) return;
        const m = this.model, d = this._data ?? {};
        const view = this.view ?? 'now';
        const settings = modelSettings.get();
        const viewToggle = segmented(t('mc.view'), 'mc-view', [['now', t('mc.now')], ['trend', t('mc.trend')]], view);
        const ro = !!d.readOnly;
        const modeToggle = view === 'now' && !ro ? segmented(t('mc.useModel'), 'mode', [['ask', t('mc.askMe')], ['auto', t('mc.auto')]], settings.mode) : '';
        const head = `<div class="pc-head"><h2 class="card__title">${esc(t('training.cpWprime'))}</h2><div class="mc-toggles">${viewToggle}${modeToggle}</div></div>`;
        if(!m && view === 'now') { this.innerHTML = `${head}<p class="card__note">${esc(t('mc.working'))}</p>`; return; }
        if(view === 'trend') {
            this.innerHTML = `${head}<cp-trend-plot></cp-trend-plot>`;
            const plot = this.querySelector('cp-trend-plot');
            if(plot) plot.data = {today: d.today, summaries: d.summaries ?? [], trend: m?.trend?.slice(-24) ?? (d.today ? cpTrend(d.summaries ?? [], d.today) : [])};
            return;
        }
        const fit = m.fit, eff = m.effective;
        const activeFtp = eff?.source === 'settings' && eff?.cp > 0 ? eff.cp : (d.ftp > 0 ? d.ftp : null);
        let body;
        if(fit.ok) {
            const ofFtp = activeFtp ? `<p class="mc-ftp">${esc(t('mc.ofFtp', {pct: Math.round(fit.cp / activeFtp * 100), ftp: activeFtp}))}</p>` : '';
            const efforts = fit.points.map(p => `<li class="mc-effort"><span class="mc-dur">${durationLabel(p.seconds)}</span>
                <span class="mc-w">${Math.round(p.watts)} W</span>
                <span class="mc-from">${esc(p.name ?? t('mc.ride'))} · ${esc(fmtDay(p.day))}</span></li>`).join('');
            body = `
                <dl class="df-stat-grid mc-values">
                    <div><dt>CP</dt><dd data-k="cp">${fit.cp} W</dd></div>
                    <div><dt>W′</dt><dd data-k="wprime">${kj(fit.wprime)}</dd></div>
                    <div><dt>${esc(t('training.fit'))}</dt><dd data-k="r2" title="${esc(t('mc.fitTitle'))}">R² ${fit.r2.toFixed(3)}</dd></div>
                </dl>
                ${ofFtp}
                <details class="mc-details"><summary>${esc(t('mc.fromBest'))}</summary><ul class="mc-efforts">${efforts}</ul></details>`;
        } else {
            const ride = riding || ro ? '' : ` <button type="button" class="btn btn--secondary" data-mc="ride-test">${esc(t('mc.rideTest'))}</button>`;
            body = `<p class="mc-missing">${esc(t('mc.notEnough', {what: fit.why ? t(fit.why[0], fit.why[1]) : fit.missing}))}</p>
                <p class="card__note mc-test">${esc(t('mc.oneSession'))}${ride}</p>`;
        }
        const using = ro ? '' : eff.source === 'model' ?
            `<p class="card__note mc-using cluster cluster--wrap">${esc(t('mc.usesModel', {cp: eff.cp, wp: kj(eff.wprime)}))}${
                settings.mode === 'ask' ? ' <button type="button" class="btn btn--secondary" data-mc="unuse">' + esc(t('mc.backToMine')) + '</button>' : ''}</p>` :
            `<p class="card__note mc-using cluster cluster--wrap">${esc(t('mc.usesFtp', {cp: eff.cp, wp: kj(eff.wprime)}))}${
                settings.mode === 'auto' ? ` ${esc(t('mc.takesOver'))}` : ''}</p>`;
        const offer = m.offer && !ro ? `<p class="card__note pc-nudge">${esc(t('mc.suggest', {cp: m.offer.cp, wp: kj(m.offer.wprime)}))}
            <button type="button" class="btn btn--secondary" data-mc="use">${esc(t('mc.useWbal'))}</button></p>` : '';
        this.innerHTML = `${head}${body}${offer}${using}<p class="card__note">${esc(t('mc.ftpUntouched'))}</p>`;
    }
}

class ProfileCard extends ModelCardBase {
    onClick(e) {
        const b = e.target.closest('[data-table]');
        if(!b) return;
        modelSettings.set({table: b.dataset.table});
        this.render();
    }

    render() {
        if(!this.isConnected) return;
        const m = this.model, d = this._data ?? {};
        const table = modelSettings.get().table;
        const head = `<div class="pc-head"><h2 class="card__title">${esc(t('training.powerProfile'))}</h2>${
            segmented(t('mc.table'), 'table', [['men', t('mc.men')], ['women', t('mc.women')]], table)}</div>`;
        if(!m) { this.innerHTML = `${head}<p class="card__note">${esc(t('mc.workingProfile'))}</p>`; return; }
        const p = powerProfile({meanMax: m.meanMax, ftp: d.ftp, weight: d.weight, table, locale: getLocale()});
        if(p.needsWeight) {
            this.innerHTML = `${head}<p class="mc-missing">${linkedText('place.weightProfile', '#you/profile', 'settings.profileThresholds')}</p>`;
            return;
        }
        const top = CATEGORIES.length;
        const rows = p.rows.map(r => `<li class="pp-row">
            <span class="pp-label">${r.label}</span>
            <span class="pp-wkg">${r.wkg === null ? '–' : `${r.wkg.toFixed(2)} W/kg`}</span>
            <span class="pp-bar" aria-hidden="true"><span style="width: ${r.score === null ? 0 : Math.round(r.score / top * 100)}%"></span></span>
            <span class="pp-cat">${esc(r.category ?? t('mc.noEffort'))}</span></li>`).join('');
        this.innerHTML = `${head}<ul class="pp-rows">${rows}</ul>
            ${p.sentence ? `<p class="pp-sentence">${esc(p.sentence)}</p>` : ''}
            <p class="card__note">${esc(t('mc.profileNote', {kg: d.weight}))}</p>`;
    }
}

// the change in the last 6 weeks, in words
const SIX = 6;
const signed = (v, digits = 0) => `${v > 0 ? '+' : v < 0 ? '−' : '±'}${Math.abs(v).toFixed(digits)}`;
// (in W/kg when the chart shows W/kg: `perKg` the weight)
function changeSentence(rows, perKg = null) {
    const c = cpChange(rows, SIX);
    if(!c) return t('mc.change6None');
    const base = c.cp - c.dCp;
    const pct = base > 0 ? Math.round(c.dCp / base * 1000) / 10 : 0;
    const cp = perKg ? `${signed(c.dCp / perKg, 2)} W/kg` : `${signed(c.dCp)} W`;
    return t('mc.change6', {cp: `${cp} (${signed(pct, 1)} %)`, wp: `${signed(c.dWprime / 1000, 1)} kJ`});
}

// a Progress card: the trend on its own, a year of weeks; the unit toggle as
// on the power curve (W/kg with a weight)
class CpTrendCard extends UPlotCard {
    connectedCallback() { cards.add(this); super.connectedCallback(); }
    disconnectedCallback() { cards.delete(this); super.disconnectedCallback(); }
    render() { this.rebuild(); }
    get title() { return t('training.cpTrend'); }
    rows() {
        const d = this.data ?? {};
        const m = d.viewing ? (d.model ?? null) : latest;
        return m?.trend?.length ? m.trend : (d.today ? cpTrend(d.summaries ?? [], d.today, TREND_WEEKS) : []);
    }
    head() {
        const wkg = this.data?.weight > 0;
        this.unit = wkg ? (this.unit ?? 'w') : 'w';
        return `<h2 class="card__title">${esc(this.title)}</h2>${wkg ? segmented(this.title, 'opt', [['w', 'W'], ['wkg', 'W/kg']], this.unit) : ''}`;
    }
    onHeadClick(e) {
        const opt = e.target.closest('[data-opt]');
        if(opt) { this.unit = opt.dataset.opt; this.rebuild(); }
    }
    emptyText() { return t('mc.trendEmpty'); }
    foot() {
        const unit = this.unit === 'wkg' ? 'W/kg' : 'W';
        return `<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> CP (${unit}) <span class="pc-key pc-key--model"></span> W′ (kJ)</p>
            <p class="card__note" data-k="change">${esc(changeSentence(this.result?.rows ?? [], this.unit === 'wkg' && this.data?.weight > 0 ? this.data.weight : null))}</p>
            <p class="card__note">${esc(t('mc.trendYearNote'))}</p>`;
    }
    chart() {
        this.result = cpTrendChart({...this.data, trend: this.rows()}, {accent: token(this, '--accent'), good: token(this, '--good')}, {unit: this.unit ?? 'w', year: true});
        return this.result;
    }
}

customElements.define('model-card', ModelCard);
customElements.define('cp-trend-card', CpTrendCard);
customElements.define('profile-card', ProfileCard);

export { ModelCard, ProfileCard, CpTrendCard };
