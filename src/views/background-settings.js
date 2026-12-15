// @ts-check
//
// <background-settings>: Settings, Notifications. Background sync on or off,
// how often (1, 3, 6 or 12 hours), and a line on when it last ran and what it
// did (src/background/run.js).
//
import { t, onLocaleChange, dateLocale } from '../i18n/index.js';
import { esc } from './training/format.js';
import { xf } from '../functions.js';
import { platform } from '../platform/index.js';
import { EVERY_H, bgSettings, bgLast } from '../background/settings.js';

const JOB_NAMES = ['sync', 'circles', 'plan', 'challenges', 'backup', 'reminder', 'notify'];

/**
 * What the last run did, in a line.
 * @param {any} last @param {(key: string, vars?: any) => string} tr @param {string} [locale]
 */
function lastRunText(last, tr, locale) {
    const at = Date.parse(last?.at ?? '');
    if(!last?.ran || !Number.isFinite(at)) return tr('bg.never');
    const when = new Date(at).toLocaleString(locale, {weekday: 'short', hour: '2-digit', minute: '2-digit'});
    const jobs = last.jobs ?? {};
    const did = [];
    if(Number(jobs.sync?.rides) > 0) did.push(tr('bg.did.rides', {count: jobs.sync.rides}));
    if(Number(jobs.plan?.linked) > 0) did.push(tr('bg.did.linked', {count: jobs.plan.linked}));
    if(jobs.challenges?.graded) did.push(Number(jobs.challenges.medals) > 0 ? tr('bg.did.medals', {count: jobs.challenges.medals}) : tr('bg.did.graded'));
    if(jobs.backup?.written) did.push(tr('bg.did.backup'));
    const failed = JOB_NAMES.filter(j => jobs[j]?.error || jobs[j]?.skipped);
    const what = did.length ? did.join(', ') : tr('bg.did.nothing');
    const notDone = failed.length ? ` ${tr('bg.did.failed', {jobs: failed.map(j => tr(`bg.job.${j}`)).join(', ')})}` : '';
    return `${tr('bg.last', {when})}: ${what}.${notDone}`;
}

class BackgroundSettings extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('change', e => this.onChange(e), signal);
        xf.sub('background:ran', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @param {Event} e */
    onChange(e) {
        const el = /** @type {HTMLInputElement} */ (e.target);
        if(el.name === 'bgOn') bgSettings.set({on: el.checked});
        else if(el.name === 'bgEvery') bgSettings.set({everyH: Number(el.value)});
        else return;
        xf.dispatch('background:settings', bgSettings.get());
        this.render();
    }

    render() {
        const s = bgSettings.get();
        this.innerHTML = `
            <label class="rm--check"><input type="checkbox" name="bgOn" ${s.on ? 'checked' : ''}>
                <span>${esc(t('bg.switch'))}<small class="rm--note">${esc(t(platform.android ? 'bg.hint.android' : 'bg.hint.open'))}</small></span></label>
            <label class="field">${esc(t('bg.every'))}
                <select class="input" name="bgEvery" ${s.on ? '' : 'disabled'}>
                    ${EVERY_H.map(h => `<option value="${h}" ${h === s.everyH ? 'selected' : ''}>${esc(t('bg.everyH', {h}))}</option>`).join('')}
                </select>
            </label>
            <p class="rm--note" role="status" data-bg-last>${esc(lastRunText(bgLast.get(), t, dateLocale()))}</p>`;
    }
}

if(typeof window !== 'undefined' && !customElements.get('background-settings')) customElements.define('background-settings', BackgroundSettings);

export { BackgroundSettings, lastRunText };
