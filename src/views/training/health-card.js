//
// <health-card>: last night from Garmin. HRV against the rider's normal
// range, resting heart rate against its 30-day average, sleep and Body
// Battery; below, HRV with each night's normal range as a band and resting
// heart rate on uPlot: a read-out per night, zoom (1 month / 3 months /
// all), the cursor shared with the form card, a click opens the day.
// Hidden when there is no health data. Today's readiness (as on the Feed)
// sits in the title as a chip.
//
// data = {today, wellness: Day[], summaries, ftp}
//

import { hrvRange, hrvState, latestNight, restingTrend, sortedDays } from '../../training/wellness.js';
import { readiness } from '../../training/readiness.js';
import { UPlotCard, token } from './uplot-chart.js';
import { healthChart } from './chart-models.js';
import { esc, fmtDay, fmtDuration } from './format.js';
import { t, onLocaleChange, getLocale } from '../../i18n/index.js';

const stateText = state => t(`hc.${state}`);

class HealthCard extends UPlotCard {
    connectedCallback() {
        super.connectedCallback();
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
    }

    disconnectedCallback() {
        if(this._unsubLocale) { this._unsubLocale(); this._unsubLocale = null; }
        super.disconnectedCallback?.();
    }

    night() {
        return latestNight(sortedDays(this.data?.wellness));
    }

    head() {
        const night = this.night();
        this.hidden = !night;
        const when = !night ? '' : night.day === this.data.today ? t('hc.lastNight') : fmtDay(night.day);
        return `<h2 class="card__title hc-title">${esc(t('training.health'))} <small class="hc-when" data-k="when">${esc(when)}</small>${night ? this.readinessChip() : ''}</h2>`;
    }

    // today's readiness, the same verdict and words as the Feed's card
    readinessChip() {
        const d = this.data;
        const r = readiness({today: d.today, days: d.wellness ?? [], summaries: d.summaries ?? [], ftp: d.ftp, locale: getLocale()});
        const key = {'ready': 'training.ready', 'take-care': 'training.takeCare', 'rest': 'training.rest'}[r.state];
        if(!key) return '';
        return ` <span class="readiness-chip" data-state="${esc(r.state)}" data-k="readiness" title="${esc(t('training.readiness'))}">${esc(t(key))}</span>`;
    }

    intro() {
        const days = sortedDays(this.data.wellness);
        const night = this.night();
        if(!night) return '';
        const range = hrvRange(days);
        const state = hrvState(night.hrv, range);
        const rest = restingTrend(days);
        const item = (label, value, note = '', attrs = '') => `<div ${attrs}><dt>${label}</dt><dd>${value}</dd>${note ? `<small>${note}</small>` : ''}</div>`;
        const items = [];
        if(Number.isFinite(night.hrv) && night.hrv > 0) {
            const note = state ? `${stateText(state)} (${range.low}–${range.high})` : t('hc.rangeAfter');
            items.push(item(esc(t('training.hrv')), `${Math.round(night.hrv)}<small> ms</small>`, esc(note), `class="hc-hrv" data-hrv-state="${state ?? 'none'}"`));
        }
        if(rest && rest.day === night.day) {
            const note = Number.isFinite(rest.average) ?
                  `${rest.value - rest.average > 0 ? '+' : rest.value === rest.average ? '±' : '−'}${Math.abs(rest.value - rest.average)} ${esc(t('hc.vs30'))}` : '';
            items.push(item(esc(t('training.restingHr')), `${rest.value}<small> bpm</small>`, note));
        }
        if(Number.isFinite(night.sleepSeconds) && night.sleepSeconds > 0) {
            items.push(item(esc(t('training.sleep')), fmtDuration(night.sleepSeconds), Number.isFinite(night.sleepScore) ? esc(t('hc.score', {n: night.sleepScore})) : ''));
        }
        if(Number.isFinite(night.bodyBattery) && night.bodyBattery > 0) items.push(item(esc(t('training.bodyBattery')), String(night.bodyBattery)));
        return `<dl class="df-stat-grid hc-grid">${items.join('')}</dl>`;
    }

    foot() {
        const smooth = ` · ${esc(this.model?.smoothDays > 1 ? t('hc.avgDays', {n: this.model.smoothDays}) : t('hc.daily'))}`;
        return `<p class="card__note hc-legend"><span class="hc-key hc-key--hrv"></span>${esc(t('training.hrv'))} (ms) <span class="hc-key hc-key--rest"></span>${esc(t('hc.restingBpm'))} <span class="hc-key hc-key--band"></span>${esc(t('hc.normalRange'))}${smooth}</p>`;
    }

    chart() {
        return healthChart(this.data, {accent: token(this, '--accent'), hr: token(this, '--hr'), band: token(this, '--band', 'rgba(76,154,255,0.15)')}, this.range ?? '3m');
    }
}

customElements.define('health-card', HealthCard);

export { HealthCard };
