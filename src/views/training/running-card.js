//
// <running-card> on Progress: kilometres or hours of running per week (bars,
// 12 weeks or a year), the fastest 1 km / 5 km / 10 km / half marathon in
// the last 90 days against ever (from runs opened once, which reads their
// file), and the running threshold pace in use.
//
// data = {today, summaries}
//

import { ToggleCard } from './progress-cards.js';
import { token } from './uplot-chart.js';
import { daySec, weekTitle, shortDay } from './chart-models.js';
import { weeklyRunning, bestRuns } from '../../training/running.js';
import { thresholds } from '../../training/rider-thresholds.js';
import { estimateThresholdPace } from '../../training/run-threshold.js';
import { fmtPace } from '../../analysis/run.js';
import { esc, fmtDuration, linkedText } from './format.js';
import { t } from '../../i18n/index.js';

const clock = s => {
    const t = Math.round(s), h = Math.floor(t / 3600), m = Math.floor(t / 60) % 60, sec = t % 60;
    return h ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`;
};

function runningChart(data, metric = 'km', colors = {}) {
    const weeks = weeklyRunning(data.summaries ?? [], data.today, 52);
    if(!weeks.some(w => w.runs > 0)) return {model: {x: [], series: []}, readout: () => null, weeks};
    const model = {
        x: weeks.map(w => daySec(w.week)),
        series: [{label: metric === 'km' ? 'km' : t('training.hours'), color: colors.accent, kind: 'bars', values: weeks.map(w => w[metric] ?? 0)}],
        ranges: [['12w', t('training.weeks12')], ['1y', t('training.year1')]],
        defaultRange: '12w',
        today: daySec(data.today),
        xFormat: t => shortDay(new Date(t * 1000).toISOString().slice(0, 10)),
        yFormat: v => (metric === 'km' ? `${v} km` : `${v}h`),
    };
    const readout = i => {
        const w = weeks[i];
        if(!w) return null;
        return {
            title: weekTitle(w.week),
            rows: [
                {label: t('ride.distance'), value: `${w.km.toFixed(1)} km`},
                {label: t('training.time'), value: fmtDuration(w.hours * 3600)},
                {label: t('training.runs'), value: String(w.runs)},
                ...(w.climb ? [{label: t('training.climbing'), value: `${w.climb} m`}] : []),
            ],
            more: [],
        };
    };
    return {model, readout, weeks};
}

// the estimated threshold pace to offer: none set, or more than 3 % away from the set one
const PACE_NUDGE = 0.03;
function paceNudge(summaries, today, pace) {
    if(!today) return null;
    const est = estimateThresholdPace(summaries, {lthr: thresholds.effective().running ?? null, today});
    if(!est) return null;
    return !pace || Math.abs(est.pace - pace) / pace > PACE_NUDGE ? est : null;
}

class RunningCard extends ToggleCard {
    get title() { return t('training.running'); }
    get defaultOption() { return 'km'; }
    get options() { return [['km', 'km'], ['hours', t('training.hours')]]; }
    emptyText() { return t('training.runningEmpty'); }
    foot() {
        const best = bestRuns(this.data?.summaries ?? [], {today: this.data?.today});
        const pace = thresholds.effective().runningPace;
        const rows = best.map(b => `<tr><th scope="row">${esc(b.metres === 21097 ? t('rp.half') : b.label)}</th>
            <td>${b.recent ? `${clock(b.recent.seconds)} <small>${fmtPace(b.recent.seconds / b.metres * 1000)} /km</small>` : '–'}</td>
            <td>${clock(b.ever.seconds)} <small>${esc(shortDay(b.ever.day))}</small></td></tr>`).join('');
        const table = rows ? `<table class="rc-table" data-k="best"><thead><tr><th></th><th scope="col">${esc(t('training.days90'))}</th><th scope="col">${esc(t('training.best'))}</th></tr></thead><tbody>${rows}</tbody></table>
            <p class="card__note">${esc(t('training.runningBestNote'))}</p>` : '';
        const offer = paceNudge(this.data?.summaries ?? [], this.data?.today, pace);
        const th = offer ?
            `<p class="card__note pc-nudge" data-k="threshold">${t('rc.nudge', {term: `<span data-term="thresholdPace">${esc(t('rc.term'))}</span>`, pace: fmtPace(offer.pace), set: esc(pace ? t('rc.set', {pace: fmtPace(pace)}) : t('rc.noneSet')), n: offer.runs})}
                <button type="button" class="btn btn--secondary" data-use-pace="${offer.pace}">${esc(t('common.use'))} ${fmtPace(offer.pace)}</button></p>` :
            `<p class="card__note" data-k="threshold">${pace ? t('rc.paceIs', {term: `<span data-term="thresholdPace">${esc(t('term.thresholdPace.title'))}</span>`, pace: fmtPace(pace)}) : linkedText('place.thresholdPace', '#you/profile', 'settings.profileThresholds')}</p>`;
        return table + th;
    }
    onHeadClick(e) {
        const use = e.target.closest('[data-use-pace]');
        if(use) {
            thresholds.setOwn({...thresholds.own(), runningPace: Number(use.dataset.usePace)});
            this.rebuild();
            return;
        }
        super.onHeadClick(e);
    }
    chart() {
        this.result = runningChart(this.data, this.option ?? this.defaultOption, {accent: token(this, '--accent')});
        return this.result;
    }
}

customElements.define('running-card', RunningCard);

export { RunningCard, runningChart, paceNudge };
