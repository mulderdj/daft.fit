//
// Training page cards for trends (charts/insight-models.js):
//   <efficiency-card>       aerobic efficiency (NP ÷ heart rate) of steady rides
//   <decoupling-card>       aerobic decoupling (%) across long steady rides
//   <durability-card>       best 5 / 20 min power after 1,000–3,000 kJ (% of fresh best)
//   <readiness-perf-card>   morning HRV or sleep against how the ride went
//   <compliance-card>       planned workouts completed vs missed and load / duration adherence
//   <weight-card>           weekly weight and W/kg at CP (or FTP)
//
// data = {today, summaries, wellness, plan, ftp}
//

import { token } from './uplot-chart.js';
import { ToggleCard } from './progress-cards.js';
import { efficiencyChart, decouplingChart, durabilityChart, readinessChart, complianceChart, weightChart } from '../charts/insight-models.js';
import { t, dateLocale } from '../../i18n/index.js';
import { esc } from './format.js';

const fmtNum = n => n.toLocaleString(dateLocale() ?? 'en-US');

const colors = el => ({accent: token(el, '--accent'), good: token(el, '--good'), warn: token(el, '--warn'), muted: token(el, '--muted')});

class EfficiencyCard extends ToggleCard {
    get title() { return t('training.aerobicEfficiency'); }
    emptyText() { return t('ic.effEmpty'); }
    foot() {
        return `<p class="card__note">${esc(t('ic.effNote'))}</p>`;
    }
    chart() { return efficiencyChart(this.data, colors(this)); }
}

// what a correlation coefficient means, in words
function strength(r) {
    const a = Math.abs(r);
    const word = t(`ic.link.${a < 0.2 ? 'none' : a < 0.4 ? 'weak' : a < 0.6 ? 'moderate' : 'strong'}`);
    if(a < 0.2) return word;
    return t(r > 0 ? 'ic.linkHigher' : 'ic.linkLower', {word});
}

class ReadinessPerfCard extends ToggleCard {
    get title() { return t('training.readinessPerformance'); }
    get defaultOption() { return 'hrv'; }
    get options() { return [['hrv', t('training.hrv')], ['sleep', t('training.sleep')]]; }
    emptyText() { return t('ic.rpEmpty'); }
    foot() {
        const s = this.result?.stats;
        const what = t(this.option === 'sleep' ? 'ic.whatSleep' : 'ic.whatHrv');
        const base = `<p class="card__note">${esc(t('ic.rpBase', {what}))}</p>`;
        if(!s || !s.n) return base;
        if(!s.enough) return `${base}<p class="card__note" data-k="stat">${esc(s.n === 1 ? t('ic.soFarOne') : t('ic.soFarMany', {n: s.n}))}</p>`;
        return `${base}<p class="card__note" data-k="stat">${esc(t('ic.rpStat', {r: s.r?.toFixed(2) ?? '–', n: s.n, what: s.r === null ? t('ic.link.none') : strength(s.r)}))}</p>`;
    }
    chart() {
        this.result = readinessChart(this.data, this.option, colors(this));
        return this.result;
    }
}

class DecouplingCard extends ToggleCard {
    get title() { return t('training.aerobicDecoupling'); }
    emptyText() { return t('ic.decEmpty'); }
    foot() {
        return `<p class="card__note">${esc(t('ic.decNote'))}</p>`;
    }
    chart() { return decouplingChart(this.data, colors(this)); }
}

const DURABILITY_KEY = {1000: 'recent', 2000: 'good', 3000: 'warn'};
const durabilityKey = kj => (DURABILITY_KEY[kj] ? `<span class="pc-key pc-key--${DURABILITY_KEY[kj]}"></span> ${esc(fmtNum(kj))} kJ` : '');

class DurabilityCard extends ToggleCard {
    get title() { return t('training.durability'); }
    get defaultOption() { return '300'; }
    get options() { return [['300', '5 min'], ['1200', '20 min']]; }
    emptyText() { return t('ic.durEmpty', {kj: fmtNum(1000)}); }
    foot() {
        const keys = (this.result?.thresholds ?? []).map(durabilityKey).filter(Boolean).join(' ');
        const legend = keys ? `<p class="card__note pc-legend">${keys}</p>` : '';
        return `${legend}<p class="card__note">${esc(t('ic.durNote', {a: fmtNum(1000), b: fmtNum(2000), c: fmtNum(3000)}))}</p>`;
    }
    chart() {
        this.result = durabilityChart(this.data, Number(this.option ?? this.defaultOption), colors(this));
        return this.result;
    }
}

class ComplianceCard extends ToggleCard {
    get title() { return t('training.planCompliance'); }
    get defaultOption() { return 'workouts'; }
    get options() { return [['workouts', t('ic.workouts')], ['load', t('ic.loadPct')]]; }
    emptyText() { return t('ic.ccEmpty'); }
    intro() {
        const b = this.result?.compliance?.block;
        if(!b || b.due === 0) return '';
        return `<dl class="df-stat-grid cc-stats">
            <div><dt>${t('training.fourWkDone')}</dt><dd data-k="done">${b.done}/${b.due} <small>${b.completionPct} %</small></dd></div>
            <div><dt>${t('training.load')}</dt><dd data-k="load">${b.loadPct !== null ? `${b.loadPct} %` : '–'}</dd></div>
            <div><dt>${t('training.duration')}</dt><dd data-k="duration">${b.durationPct !== null ? `${b.durationPct} %` : '–'}</dd></div>
        </dl>`;
    }
    foot() {
        const legend = this.option === 'load' ?
            `<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> ${esc(t('ic.loadPct'))} <span class="pc-key pc-key--good"></span> ${esc(t('ic.durationPct'))}</p>` :
            `<p class="card__note pc-legend"><span class="pc-key pc-key--good"></span> ${esc(t('chart.completed'))} <span class="pc-key pc-key--warn"></span> ${esc(t('chart.missed'))}</p>`;
        return `${legend}<p class="card__note">${esc(t('ic.ccNote'))}</p>`;
    }
    chart() {
        this.result = complianceChart(this.data, this.option ?? this.defaultOption, colors(this));
        return this.result;
    }
}

class WeightCard extends ToggleCard {
    get title() { return t('training.weightWkg'); }
    emptyText() { return t('training.weightEmpty'); }
    foot() {
        const rows = (this.result?.rows ?? []).filter(r => r.wkg !== null);
        const last = rows.at(-1);
        const now = last ? `<p class="card__note" data-k="now">${esc(t('ic.latest', {kg: last.weight.toFixed(1), wkg: last.wkg.toFixed(2), basis: last.basis, power: last.power}))}</p>` : '';
        return `<p class="card__note pc-legend"><span class="pc-key pc-key--recent"></span> ${esc(t('ic.weightKg'))} <span class="pc-key pc-key--good"></span> W/kg</p>${now}
            <p class="card__note">${esc(t('ic.weightNote'))}</p>`;
    }
    chart() {
        this.result = weightChart(this.data, colors(this));
        return this.result;
    }
}

customElements.define('efficiency-card', EfficiencyCard);
customElements.define('weight-card', WeightCard);
customElements.define('decoupling-card', DecouplingCard);
customElements.define('durability-card', DurabilityCard);
customElements.define('readiness-perf-card', ReadinessPerfCard);
customElements.define('compliance-card', ComplianceCard);

export { EfficiencyCard, DecouplingCard, DurabilityCard, ReadinessPerfCard, ComplianceCard, WeightCard, strength };
