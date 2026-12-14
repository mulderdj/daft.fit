//
// The ride page's extra charts (charts/insight-models.js): rep by rep,
// heart-rate recovery, this ride's power curve against the 90 days before
// it, and power against heart rate. <ride-insights> shows those the ride has
// data for.
//
//   el.data = {samples, pauses, analysis, ftp, summaries, day, id}
//

import { UPlotCard, token } from '../training/uplot-chart.js';
import { repsChart, recoveryChart, rideCurveChart, powerHrChart } from '../charts/insight-models.js';
import { esc } from '../training/format.js';
import { t } from '../../i18n/index.js';

const colors = el => ({
    accent: token(el, '--accent'), muted: token(el, '--muted'), hr: token(el, '--hr', '#e5484d'), good: token(el, '--good'), warn: token(el, '--warn'),
});

// a line of keys under a chart: [color, label, dashed?]
const legend = keys => `<p class="card__note rc-legend">${keys.map(([color, label, dashed]) =>
    `<span class="rc-key${dashed ? ' rc-key--dash' : ''}" style="--key:${color}"></span> ${esc(label)}`).join(' ')}</p>`;

class InsightCard extends UPlotCard {
    head() { return `<h2 class="card__title">${esc(this.title)}</h2>`; }
    foot() { return (this.keys ? legend(this.keys) : '') + (this.note ? `<p class="card__note">${esc(this.note)}</p>` : ''); }
}

class RepsCard extends InsightCard {
    get title() { return t('analysis.repsTitle'); }
    get keys() {
        const c = colors(this), labels = (this.model?.series ?? []).map(s => s.label);
        return [[c.accent, this.data?.run ? t('analysis.pace') : t('ride.power')], ...(labels.includes('Target') ? [[c.muted, t('ride.target'), true]] : []),
            ...(labels.includes('Heart rate') ? [[c.hr, t('analysis.avgHr')], [c.hr, t('analysis.maxHr'), true]] : [])];
    }
    get note() {
        return this.data?.run ? t('analysis.repsRunNote') : t('analysis.repsRideNote');
    }
    chart() { return repsChart({analysis: this.data.analysis, ftp: this.data.ftp, run: this.data.run}, colors(this)); }
}

class RecoveryCard extends InsightCard {
    get title() { return t('analysis.recoveryTitle'); }
    get keys() { return [[colors(this).good, t('analysis.recoveryKey')]]; }
    get note() { return t('analysis.recoveryNote'); }
    chart() { return recoveryChart(this.data, colors(this)); }
}

class RideCurveCard extends InsightCard {
    get title() { return this.data?.run ? t('analysis.runPowerCurveTitle') : t('analysis.rideCurveTitle'); }
    get note() {
        return this.data?.run ? t('analysis.runPowerCurveNote') : t('analysis.rideCurveNote');
    }
    chart() { return rideCurveChart({samples: this.data.samples, pauses: this.data.pauses, summaries: this.data.summaries, today: this.data.day, id: this.data.id, run: this.data.run}, colors(this)); }
}

class PowerHrCard extends InsightCard {
    get title() { return t('analysis.powerHrTitle'); }
    get note() { return t('analysis.powerHrNote'); }
    chart() { return powerHrChart(this.data, colors(this)); }
}

const CARDS = [
    ['reps-card', RepsCard, d => repsChart({analysis: d.analysis, ftp: d.ftp, run: d.run})],
    ['recovery-card', RecoveryCard, d => recoveryChart(d)],
    ['ride-curve-card', RideCurveCard, d => rideCurveChart({samples: d.samples, pauses: d.pauses, summaries: d.summaries, today: d.day, id: d.id, run: d.run})],
    ['power-hr-card', PowerHrCard, d => powerHrChart(d)],
];
for(const [tag, cls] of CARDS) customElements.define(tag, cls);

class RideInsights extends HTMLElement {
    set data(d) {
        this.innerHTML = '';
        for(const [tag, , has] of CARDS) {
            let ok = false;
            try { ok = has(d).model.x.length > 0; } catch(e) { console.warn(`:ride-insights :${tag}`, e); }
            if(!ok) continue;
            const card = document.createElement(tag);
            card.className = 'card rp-insight';
            this.append(card);
            // one chart that fails never takes the ride page down
            try { card.data = d; } catch(e) { console.warn(`:ride-insights :${tag}`, e); card.remove(); }
        }
        this.hidden = !this.children.length;
    }
}

customElements.define('ride-insights', RideInsights);

export { RideInsights };
