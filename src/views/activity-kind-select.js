// @ts-check
//
// <activity-kind-select>: beside Start, what the next activity is: a ride or a
// run, indoors or out (activity-kind.js). Fixed once the activity starts;
// after a stop it can still be put right before saving. With one sport chosen
// in Settings > Sports, only that sport's kinds are offered.

import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { ACTIVITY_KINDS, setActivityKind, storedKind, isRun } from '../activity-kind.js';
import { allowsSport } from '../sports-choice.js';

class ActivityKindSelect extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.kind = storedKind();
        this.locked = false;
        xf.sub('db:activityKind', (/** @type {string} */ k) => { this.kind = k; this.render(); }, signal);
        xf.sub('db:watchStatus', (/** @type {string} */ s) => {
            this.locked = s === 'started' || s === 'paused';
            this.render();
        }, signal);
        xf.sub('sports:changed', () => this.render(), signal);
        this.addEventListener('change', e => {
            const v = /** @type {HTMLSelectElement} */ (e.target).value;
            setActivityKind(/** @type {import('../activity-kind.js').ActivityKind} */ (v));
        }, signal);
        this.offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.offLocale?.();
    }

    render() {
        const kinds = ACTIVITY_KINDS.filter(k => k === this.kind || allowsSport(isRun(k) ? 'running' : 'cycling'));
        const select = document.createElement('select');
        select.className = 'input app-bar__kind-select';
        select.setAttribute('aria-label', t('activityKind.label'));
        select.title = t('activityKind.label');
        select.disabled = this.locked;
        for(const k of kinds) {
            const opt = document.createElement('option');
            opt.value = k;
            opt.textContent = t(`activityKind.${k}`);
            opt.selected = k === this.kind;
            select.append(opt);
        }
        this.dataset.kind = this.kind;
        this.replaceChildren(select);
    }
}

customElements.define('activity-kind-select', ActivityKindSelect);

export { ActivityKindSelect };
