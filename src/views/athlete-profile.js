// @ts-check
//
// <athlete-profile>: You > Profile & thresholds. The athlete's photo, FTP
// and weight, and the heart rate and running thresholds (<hr-thresholds>).
// Everything stays on this device.
//
//   pickAvatar(id, done)   opens the photo picker for athlete `id`; shared
//                          with <athletes-panel> and the You header
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { isValidAvatar, resizeAvatarFile } from '../avatar.js';
import { models } from '../models/models.js';
import { t, onLocaleChange } from '../i18n/index.js';

function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

function initial(name) {
    return esc(String(name ?? '?').trim().charAt(0).toUpperCase() || '?');
}

/** The athlete's photo, or the first letter of their name. */
function avatarMarkup(rider) {
    if(isValidAvatar(rider?.avatar)) return `<img class="rm--avatar-img" src="${rider.avatar}" alt="">`;
    return initial(rider?.name);
}

/** @type {HTMLInputElement | null} */
let avatarInput = null;
/** @type {{id: string, done?: (msg: string, level?: string) => void} | null} */
let avatarTarget = null;

/**
 * Open the photo picker for athlete `id`; `done` gets a message once the
 * photo is stored or refused.
 * @param {string} id
 * @param {(msg: string, level?: string) => void} [done]
 */
function pickAvatar(id, done) {
    if(!avatarInput) {
        avatarInput = document.createElement('input');
        avatarInput.type = 'file';
        avatarInput.accept = 'image/*';
        avatarInput.hidden = true;
        avatarInput.className = 'avatar-input';
        avatarInput.addEventListener('change', async () => {
            const input = /** @type {HTMLInputElement} */ (avatarInput);
            const file = input.files?.[0];
            input.value = '';
            const target = avatarTarget;
            if(!file || !target) return;
            try {
                riders.setAvatar(target.id, await resizeAvatarFile(file));
                target.done?.('Photo updated.');
            } catch(err) {
                target.done?.(err?.message || 'Could not use that image.', 'warn');
            }
        });
    }
    if(!avatarInput.isConnected) document.body.append(avatarInput);
    avatarTarget = {id: id || riders.current().id, done};
    avatarInput.value = '';
    avatarInput.click();
}

class AthleteProfile extends HTMLElement {
    connectedCallback() {
        this.flash = '';
        const ftp = models.ftp.restore();
        const weight = models.weight.restore();
        this._ftp = Number.isFinite(ftp) ? ftp : models.ftp.default;
        this._weight = Number.isFinite(weight) ? weight : models.weight.default;
        this._measurement = models.measurement.restore() || models.measurement.default;
        this._metricsSaved = false;
        this._metricsSavedTimer = null;

        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        this.addEventListener('change', e => this.onChange(e), signal);
        // not while the rider is typing in the form
        const typing = () => this.querySelector('[data-form="metrics"]')?.contains(document.activeElement);
        xf.sub('db:ftp', v => { this._ftp = v; if(!typing()) this.render(); }, signal);
        xf.sub('db:weight', v => { this._weight = v; if(!typing()) this.render(); }, signal);
        xf.sub('db:measurement', v => { this._measurement = v; this.render(); }, signal);
        window.addEventListener('riders:changed', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
        clearTimeout(this._metricsSavedTimer);
        this.innerHTML = '';
    }

    say(text, level = 'good') {
        this.flash = text;
        this.flashLevel = level;
        this.render();
    }

    markMetricsSaved() {
        this._metricsSaved = true;
        const st = this.querySelector('.rm--metrics-status');
        if(st) st.textContent = t('rider.saved');
        clearTimeout(this._metricsSavedTimer);
        this._metricsSavedTimer = setTimeout(() => {
            this._metricsSaved = false;
            const el = this.querySelector('.rm--metrics-status');
            if(el) el.textContent = '';
        }, 2500);
    }

    render() {
        const cur = riders.current();
        const imperial = this._measurement === 'imperial';
        const weightDisplay = imperial ? Math.round(2.20462 * this._weight) : this._weight;
        const weightUnit = imperial ? 'lb' : 'kg';

        this.innerHTML = `
            <p class="rm--flash flash" role="status" data-level="${esc(this.flashLevel ?? 'good')}" ${this.flash ? '' : 'hidden'}>${esc(this.flash)}</p>
            <div class="rm--card">
                <button type="button" class="rm--avatar rm--big rm--avatar-btn" data-act="pick-avatar" title="${esc(t('rider.changePhoto'))}" aria-label="${esc(t('rider.changePhoto'))}">${avatarMarkup(cur)}</button>
                <span class="rm--who">
                    <b>${esc(cur.name)}</b>
                    <small>${esc(t('rider.thisDeviceOnly'))}</small>
                    <span class="rm--avatar-actions">
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="pick-avatar">${esc(t('rider.photo'))}</button>
                        ${isValidAvatar(cur.avatar) ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="remove-avatar">${esc(t('rider.removePhoto'))}</button>` : ''}
                    </span>
                </span>
            </div>
            <h3 class="rm--h">${esc(t('rider.athleteMetrics'))}</h3>
            <form class="rm--metrics" data-form="metrics">
                <div class="rm--metrics-grid">
                    <label class="field"><span class="field__label">FTP <span class="rm--unit">(W)</span></span>
                        <input class="input" name="ftp" type="number" min="0" max="500" step="1" inputmode="numeric" value="${esc(this._ftp)}" required>
                    </label>
                    <label class="field"><span class="field__label">${esc(t('rider.weight'))} <span class="rm--unit">(${weightUnit})</span></span>
                        <input class="input" name="weight" type="number" min="1" max="1100" step="1" inputmode="numeric" value="${esc(weightDisplay)}" required>
                    </label>
                </div>
                <div class="rm--metrics-foot">
                    <button type="submit" class="btn btn--secondary rm--btn">${esc(t('rider.saveMetrics'))}</button>
                    <span class="rm--metrics-status" role="status" aria-live="polite">${this._metricsSaved ? esc(t('rider.saved')) : ''}</span>
                </div>
            </form>
            <h3 class="rm--h">${esc(t('rider.hrRunThresholds'))}</h3>
            <hr-thresholds></hr-thresholds>`;
    }

    onClick(e) {
        /** @type {HTMLElement|null} */
        const b = /** @type {Element} */ (e.target).closest('[data-act]');
        if(!b) return;
        const id = riders.current().id;
        if(b.dataset.act === 'pick-avatar') pickAvatar(id, (msg, level) => this.say(msg, level));
        if(b.dataset.act === 'remove-avatar') {
            riders.setAvatar(id, null);
            this.say('Photo removed.');
        }
    }

    /** kg from what the rider typed, in their units */
    kg(raw) {
        return this._measurement === 'imperial' ? Math.round(0.453592 * raw) : Math.round(raw);
    }

    onChange(e) {
        const el = e.target;
        if(!el.closest?.('form[data-form="metrics"]')) return;
        if(el.name === 'ftp') {
            const ftp = parseInt(el.value, 10);
            if(Number.isFinite(ftp)) {
                this._ftp = ftp;
                this.markMetricsSaved();
                xf.dispatch('ui:ftp-set', ftp);
            }
        }
        if(el.name === 'weight') {
            const raw = parseFloat(el.value);
            if(Number.isFinite(raw)) {
                this._weight = this.kg(raw);
                this.markMetricsSaved();
                xf.dispatch('ui:weight-set', this._weight);
            }
        }
    }

    onSubmit(e) {
        /** @type {HTMLFormElement|null} */
        const form = /** @type {Element} */ (e.target).closest('form[data-form="metrics"]');
        if(!form) return;
        e.preventDefault();
        const data = Object.fromEntries(new FormData(form).entries());
        const ftp = parseInt(String(data.ftp), 10);
        const rawWeight = parseFloat(String(data.weight));
        this.markMetricsSaved();
        if(Number.isFinite(ftp)) {
            this._ftp = ftp;
            xf.dispatch('ui:ftp-set', ftp);
        }
        if(Number.isFinite(rawWeight)) {
            this._weight = this.kg(rawWeight);
            xf.dispatch('ui:weight-set', this._weight);
        }
    }
}

customElements.define('athlete-profile', AthleteProfile);

export { AthleteProfile, pickAvatar, avatarMarkup };
