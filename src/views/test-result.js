// @ts-check
//
// <test-result>: the result of a built-in test, on the Ride page, when the
// test ends or is stopped after its first effort. One-tap offers; Close
// keeps everything as it was.
//
// open({test, result, ftp, current, fit, mode, weight})
//   current  what W′bal uses now {cp, wprime, source}
//   fit      the 90-day model ({ok, cp, wprime} or {ok: false})
//   mode     the rider model's mode ('ask' | 'auto')
// TestResult.actions = {useModel({cp, wprime}, mode), useFtp(ftp)}; tests swap it.
//

import { xf } from '../functions.js';
import { modelSettings } from '../training/rider-model-settings.js';
import { esc, linkedText } from './training/format.js';
import { t } from '../i18n/index.js';

const NAMES = {'3-12': '3 + 12 min Test', 'ramp': 'Ramp Test', '20min': '20 min Test', '2x8': '2 × 8 min Test', 'sprint': 'Sprint Test'};
const kj = j => `${(j / 1000).toFixed(1)} kJ`;
const signed = n => n > 0 ? `+${n}` : n < 0 ? `−${-n}` : '±0';
const row = (label, value, k) => `<div><dt>${esc(label)}</dt><dd${k ? ` data-k="${k}"` : ''}>${esc(value)}</dd></div>`;

const defaultActions = {
    useModel({cp, wprime}, mode) {
        // in Automatically the model wins over `use`: switch to Ask me so this test is what W′bal uses
        modelSettings.set(mode === 'auto' ? {use: {cp, wprime}, mode: 'ask'} : {use: {cp, wprime}});
    },
    useFtp(ftp) { xf.dispatch('ui:ftp-set', ftp); },
};

class TestResult extends HTMLElement {
    static actions = defaultActions;

    connectedCallback() {
        if(this.$dialog) return;
        this.innerHTML = `<dialog class="dialog test-result" aria-label="${esc(t('testr.dialog'))}"></dialog>`;
        this.$dialog = this.querySelector('dialog');
        this.$dialog.addEventListener('click', e => this.onClick(e));
    }
    open(ctx) {
        this.connectedCallback();
        this.ctx = ctx;
        this.done = null;
        this.render();
        if(typeof this.$dialog.showModal === 'function' && !this.$dialog.open) this.$dialog.showModal();
        else this.$dialog.setAttribute('open', '');
    }
    close() {
        if(typeof this.$dialog?.close === 'function') this.$dialog.close();
        this.$dialog?.removeAttribute('open');
    }
    onClick(e) {
        const b = e.target.closest('[data-tr]');
        if(!b) return;
        const {test, result, mode} = this.ctx;
        const v = result.values ?? {};
        if(b.dataset.tr === 'close') return this.close();
        if(b.dataset.tr === 'use-model') {
            TestResult.actions.useModel({cp: v.cp, wprime: v.wprime}, mode);
            this.done = t('testr.modelDone');
        }
        if(b.dataset.tr === 'use-ftp') {
            TestResult.actions.useFtp(v.ftp);
            this.done = t('testr.ftpDone', {w: v.ftp});
        }
        this.render();
    }
    body() {
        const {test, result, ftp, current, fit, mode} = this.ctx;
        const v = result.values ?? {};
        if(!result.ok) {
            const efforts = test === '3-12' && v.p3 ? `<dl class="tr-values">${row('3 min', `${v.p3} W`)}${row('12 min', `${v.p12} W`)}</dl>` : '';
            return `<p class="tr-reason" data-k="reason">${esc(result.reason)}</p>${efforts}
                <p class="tr-note">${esc(t('testr.nothingChanged'))}</p>`;
        }
        if(test === '3-12') {
            const now = current ? `${current.cp} W · ${kj(current.wprime)} (${t(current.source === 'model' ? 'testr.fromModel' : 'testr.fromSettings')})` : '—';
            const model = fit?.ok ? `${fit.cp} W · ${kj(fit.wprime)}` : t('testr.notEnough');
            const same = current && current.cp === v.cp && current.wprime === v.wprime;
            const offer = this.done || same ? '' :
                `<button type="button" class="btn btn--primary" data-tr="use-model">${esc(t(mode === 'auto' ? 'testr.useModelAuto' : 'testr.useModel'))}</button>`;
            return `<dl class="tr-values tr-main">${row('CP', `${v.cp} W`, 'cp')}${row('W′', kj(v.wprime), 'wprime')}</dl>
                <dl class="tr-values">${row('3 min', `${v.p3} W`)}${row('12 min', `${v.p12} W`)}
                ${row(t('testr.wbalNow'), now)}${row(t('testr.model90'), model)}</dl>${offer}`;
        }
        if(test === 'sprint') {
            const wkg = v.peakWkg !== undefined ?
                  `<dl class="tr-values">${row(t('testr.peak'), `${v.peakWkg} W/kg`, 'peak-wkg')}${row(t('testr.best5'), `${v.best5Wkg} W/kg`, 'best5-wkg')}</dl>` : '';
            return `<dl class="tr-values tr-main">${row(t('testr.peak'), `${v.peak} W`, 'peak')}${row(t('testr.best5'), `${v.best5} W`, 'best5')}</dl>${wkg}
                <p class="tr-note">${esc(t(v.sprints === 1 ? 'testr.fromSprint' : 'testr.fromSprints', {n: v.sprints}))}${v.peakWkg === undefined ? ` ${linkedText('place.weightWkg', '#you/profile', 'settings.profileThresholds')}` : ''}</p>`;
        }
        const detail = test === 'ramp' ? row(t('testr.bestMinute'), `${v.best60} W`) :
                       test === '20min' ? row('20 min', `${v.p20} W`) :
                       `${row(t('testr.first8'), `${v.p8a} W`)}${row(t('testr.second8'), `${v.p8b} W`)}`;
        const diff = ftp > 0 ? `${ftp} W (${signed(v.ftp - ftp)} W)` : '—';
        const offer = this.done || v.ftp === ftp ? '' : `<button type="button" class="btn btn--primary" data-tr="use-ftp">${esc(t('testr.useFtp'))}</button>`;
        return `<dl class="tr-values tr-main">${row('FTP', `${v.ftp} W`, 'ftp')}</dl>
            <dl class="tr-values">${detail}${row(t('testr.ftpNow'), diff)}</dl>${offer}`;
    }
    render() {
        const {test, result} = this.ctx;
        this.$dialog.innerHTML = `
            <h2 class="card__title">${esc(result.ok ? NAMES[test] ?? 'Test' : t('testr.noResult', {name: NAMES[test] ?? 'Test'}))}</h2>
            ${this.body()}
            ${this.done ? `<p class="tr-done" role="status">${esc(this.done)}</p>` : ''}
            <div class="tr-actions"><button type="button" class="btn btn--secondary" data-tr="close">${esc(t('common.close'))}</button></div>`;
    }
}

customElements.define('test-result', TestResult);

export { TestResult };
