// @ts-check
//
// <notify-settings>: Settings, Notifications. The master switch, a switch per
// kind (circles, workout reminder, challenges, sync) with a line on what it
// tells, the time of the workout reminder, and, when the platform said no,
// how to allow notifications again.
//
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { platform } from '../platform/index.js';
import { xf } from '../functions.js';
import { KINDS, notifySettings, ensurePermission, permissionState } from '../notify/index.js';

class NotifySettings extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        /** @type {import('../notify/index.js').PermissionState | ''} */
        this.permission = '';
        this.addEventListener('change', e => this.onChange(e), signal);
        this.addEventListener('click', e => {
            if(/** @type {Element} */ (e.target).closest?.('[data-notify-act="allow"]')) this.ask();
        }, signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
        this.refresh();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** the platform's permission, then render */
    async refresh() {
        this.permission = await permissionState().catch(() => 'unsupported');
        this.render();
    }

    async ask() {
        this.permission = await ensurePermission().catch(() => 'unsupported');
        this.render();
    }

    /** @param {Event} e */
    onChange(e) {
        const el = /** @type {HTMLInputElement} */ (e.target);
        const kind = el.getAttribute('data-notify-kind');
        if(el.name === 'notifyOn') notifySettings.set({on: el.checked});
        else if(kind) notifySettings.set({kinds: {[kind]: el.checked}});
        else if(el.name === 'reminderAt') { notifySettings.set({reminderAt: el.value}); xf.dispatch('background:settings'); return; }
        else return;
        // the reminder's schedule on Android (background/app.js)
        xf.dispatch('background:settings');
        // switched on: the platform asks the first time
        if(el.checked) this.ask();
        else this.render();
    }

    permissionHtml() {
        const s = notifySettings.get();
        if(this.permission === 'denied') {
            return `<p class="rm--note" role="status"><b>${esc(t('notify.denied'))}</b> ${esc(t(platform.android ? 'notify.deniedAndroid' : 'notify.deniedBrowser'))}</p>`;
        }
        if(this.permission === 'unsupported') return `<p class="rm--note">${esc(t('notify.unsupported'))}</p>`;
        if(this.permission === 'default' && s.on) {
            return `<p class="rm--note">${esc(t('notify.notAsked'))}
                <button type="button" class="btn rm--btn btn--secondary" data-notify-act="allow">${esc(t('notify.allow'))}</button></p>`;
        }
        return '';
    }

    render() {
        const s = notifySettings.get();
        this.innerHTML = `
            ${this.permissionHtml()}
            <p class="rm--note">${esc(t('notify.lead'))}</p>
            <label class="rm--check"><input type="checkbox" name="notifyOn" ${s.on ? 'checked' : ''}>
                <span>${esc(t('notify.master'))}<small class="rm--note">${esc(t('notify.masterHint'))}</small></span></label>
            <fieldset class="rm--choices" ${s.on ? '' : 'disabled'}>
                <legend>${esc(t('notify.kinds'))}</legend>
                ${KINDS.map(k => `<label class="rm--check"><input type="checkbox" data-notify-kind="${k}" ${s.kinds[k] ? 'checked' : ''}>
                    <span>${esc(t(`notify.kind.${k}`))}<small class="rm--note">${esc(t(`notify.kind.${k}.hint`))}</small></span></label>`).join('')}
            </fieldset>
            <label class="field">${esc(t('notify.reminderAt'))}
                <input class="input" type="time" name="reminderAt" value="${esc(s.reminderAt)}" ${s.on && s.kinds.workout ? '' : 'disabled'}>
            </label>`;
    }
}

if(typeof window !== 'undefined' && !customElements.get('notify-settings')) customElements.define('notify-settings', NotifySettings);

export { NotifySettings };
