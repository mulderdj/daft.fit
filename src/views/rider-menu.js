// @ts-check
//
// <rider-menu>: athlete profile, the athletes on this device, and their
// daft.fit account (Backup and Recover Account, relays), in one dialog
// opened from a pill in the header. Everything stays on this device.
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { isValidAvatar, resizeAvatarFile } from '../avatar.js';
import { models } from '../models/models.js';
import { platform } from '../platform/index.js';
import './phone-connect.js';
import './computer-connect.js';
import './connected-computers.js';
import './your-phone.js';
import './daft-panel.js';
import './challenges-panel.js';
import './ai-access.js';
import './shoes-panel.js';
import './bikes-panel.js';
import { t, onLocaleChange } from '../i18n/index.js';

function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

function initial(name) {
    return esc(String(name ?? '?').trim().charAt(0).toUpperCase() || '?');
}

function avatarMarkup(rider) {
    if(isValidAvatar(rider?.avatar)) return `<img class="rm--avatar-img" src="${rider.avatar}" alt="">`;
    return initial(rider?.name);
}

class RiderMenu extends HTMLElement {
    get tab() {
        return this._tab;
    }

    set tab(v) {
        this._tab = v === 'riders' ? 'users' : v === 'shoes' ? 'equipment' : v;
    }

    isOpen() {
        return Boolean(this.$dialog?.open || this.$dialog?.hasAttribute('open'));
    }

    connectedCallback() {
        this.tab = 'profile';
        this.flash = '';
        const ftp = models.ftp.restore();
        const weight = models.weight.restore();
        this._ftp = Number.isFinite(ftp) ? ftp : models.ftp.default;
        this._weight = Number.isFinite(weight) ? weight : models.weight.default;
        this._measurement = models.measurement.restore() || models.measurement.default;
        this._metricsSaved = false;
        this._metricsSavedTimer = null;

        this.innerHTML = `
            <button type="button" class="rm--pill pill" aria-haspopup="dialog">
                <span class="rm--avatar"></span>
                <span class="rm--name sr-only"></span>
                <span class="rm--dot" aria-hidden="true"></span>
            </button>
            <dialog class="rm--dialog" aria-label="${esc(t('rider.dialogAria'))}">
                <div class="rm--head">
                    <nav class="rm--tabs tabs" role="tablist"></nav>
                    <button type="button" class="rm--close" aria-label="${esc(t('common.close'))}">×</button>
                </div>
                <div class="rm--flash flash" role="status" hidden></div>
                <div class="rm--body"></div>
                <input type="file" class="rm--avatar-input" accept="image/*" hidden>
            </dialog>`;

        /** @type {HTMLElement} */
        this.$pill   = this.querySelector('.rm--pill');
        this.$dialog = this.querySelector('dialog');
        this.$tabs   = this.querySelector('.rm--tabs');
        this.$body   = this.querySelector('.rm--body');
        /** @type {HTMLElement} */
        this.$flash  = this.querySelector('.rm--flash');
        /** @type {HTMLInputElement} */
        this.$avatarInput = this.querySelector('.rm--avatar-input');
        this._avatarTargetId = null;

        this.$pill.addEventListener('click', () => this.open());
        this.querySelector('.rm--close').addEventListener('click', () => this.$dialog.close());
        this.$dialog.addEventListener('click', e => { if(e.target === this.$dialog) this.$dialog.close(); });
        this.$tabs.addEventListener('click', e => {
            /** @type {HTMLElement|null} */
            const b = /** @type {Element} */ (e.target).closest('[data-tab]');
            if(b) { this.tab = b.dataset.tab; this.flash = ''; this.render(); }
        });
        this.$body.addEventListener('click', e => this.onClick(e));
        this.$body.addEventListener('submit', e => this.onSubmit(e));
        this.$body.addEventListener('change', e => this.onChange(e));
        this.$avatarInput.addEventListener('change', e => this.onAvatarFile(e));

        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        window.addEventListener('riders:changed', () => this.renderPill(), signal);
        xf.sub('db:ftp', v => {
            this._ftp = v;
            if(this.isOpen() && this.tab === 'profile' && !this.$body.querySelector('[data-form="metrics"]')?.contains(document.activeElement)) {
                this.render();
            }
        }, signal);
        xf.sub('db:weight', v => {
            this._weight = v;
            if(this.isOpen() && this.tab === 'profile' && !this.$body.querySelector('[data-form="metrics"]')?.contains(document.activeElement)) {
                this.render();
            }
        }, signal);
        xf.sub('db:measurement', v => {
            this._measurement = v;
            if(this.isOpen() && this.tab === 'profile') this.render();
        }, signal);
        this._offLocale = onLocaleChange(() => {
            this.$dialog?.setAttribute('aria-label', t('rider.dialogAria'));
            this.querySelector('.rm--close')?.setAttribute('aria-label', t('common.close'));
            this.renderPill();
            if(this.isOpen()) this.render();
        });
        this.renderPill();
    }

    // --- pill ---

    renderPill() {
        const r = riders.current();
        this.$pill.querySelector('.rm--avatar').innerHTML = avatarMarkup(r);
        this.$pill.querySelector('.rm--name').textContent = r.name;
        this.$pill.dataset.sync = 'off';
        this.$pill.title = `${r.name}: kept on this device. Click to switch athlete or back up your account.`;
        this.$pill.setAttribute('aria-label', `${r.name}: athletes and account`);
    }

    // --- dialog ---

    open() {
        this.flash = '';
        this.render();
        if(!this.$dialog.open) this.$dialog.showModal();
        return Promise.resolve();
    }

    say(text, level = 'good') {
        this.flash = text;
        this.$flash.textContent = text;
        this.$flash.dataset.level = level;
        this.$flash.hidden = !text;
    }

    tabs() {
        const list = [['profile', t('rider.tabProfile')], ['equipment', t('equipment.title')], ['challenges', t('rider.tabChallenges')], ['account', t('rider.tabAccount')], ['users', t('rider.tabUsers')]];
        if(!list.some(([k]) => k === this.tab)) this.tab = 'profile';
        return list;
    }

    render() {
        this.$tabs.innerHTML = this.tabs().map(([k, label]) =>
            `<button type="button" class="tabs__tab" role="tab" data-tab="${k}" aria-selected="${k === this.tab}">${esc(label)}</button>`).join('');
        this.$flash.hidden = !this.flash;
        this[`render_${this.tab}`]();
    }

    markMetricsSaved() {
        this._metricsSaved = true;
        const st = this.$body.querySelector('.rm--metrics-status');
        if(st) st.textContent = t('rider.saved');
        clearTimeout(this._metricsSavedTimer);
        this._metricsSavedTimer = setTimeout(() => {
            this._metricsSaved = false;
            const el = this.$body.querySelector('.rm--metrics-status');
            if(el) el.textContent = '';
        }, 2500);
    }

    render_profile() {
        const cur = riders.current();
        const imperial = this._measurement === 'imperial';
        const weightDisplay = imperial ? Math.round(2.20462 * this._weight) : this._weight;
        const weightUnit = imperial ? 'lb' : 'kg';

        this.$body.innerHTML = `
            <div class="rm--card">
                <button type="button" class="rm--avatar rm--big rm--avatar-btn" data-act="pick-avatar" data-id="${esc(cur.id)}" title="${esc(t('rider.changePhoto'))}" aria-label="${esc(t('rider.changePhoto'))}">${avatarMarkup(cur)}</button>
                <span class="rm--who">
                    <b>${esc(cur.name)}</b>
                    <small>${esc(t('rider.thisDeviceOnly'))}</small>
                    <span class="rm--avatar-actions">
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="pick-avatar" data-id="${esc(cur.id)}">${esc(t('rider.photo'))}</button>
                        ${isValidAvatar(cur.avatar) ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="remove-avatar" data-id="${esc(cur.id)}">${esc(t('rider.removePhoto'))}</button>` : ''}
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

    // the rider's daft.fit account: kept on this device, with Backup and
    // Recover Account to move it, and optional relays for availability
    // Phase 9b: clubs, challenges, Verify in Training Circles, the Trophy Case
    render_challenges() {
        this.$body.innerHTML = '<challenges-panel></challenges-panel>';
    }

    render_equipment() {
        this.$body.innerHTML = '<shoes-panel></shoes-panel><bikes-panel></bikes-panel>';
    }

    render_account() {
        const r = riders.current();
        this.$body.innerHTML = `
            <p class="rm--lead">${esc(t('rider.accountKeptLocal', {name: r.name}))}</p>
            ${platform.android ? '<connected-computers></connected-computers><computer-connect></computer-connect>' : '<your-phone></your-phone><phone-connect></phone-connect>'}
            <ai-access></ai-access>
            <daft-panel></daft-panel>
            <p class="rm--note"><button type="button" class="btn btn--quiet rm--btn" data-act="welcome">${esc(t('rider.showWelcome'))}</button></p>`;
    }

    render_users() {
        const list = riders.list();
        this.$body.innerHTML = `
            <h3 class="rm--h">${esc(t('rider.athletesOnDevice'))}</h3>
            <ul class="rm--list list-reset">
                ${list.map(r => `
                <li class="rm--row list-row${r.current ? ' is-current' : ''}">
                    <button type="button" class="rm--avatar rm--avatar-btn" data-act="pick-avatar" data-id="${esc(r.id)}" title="${esc(t('rider.changePhoto'))}" aria-label="${esc(t('rider.changePhoto'))} ${esc(r.name)}">${avatarMarkup(r)}</button>
                    <span class="rm--who">
                        <b>${esc(r.name)}</b>
                    </span>
                    <span class="rm--actions">
                        ${r.current ? `<span class="rm--tag badge">${esc(t('rider.active'))}</span>` :
                          `<button type="button" class="btn rm--btn" data-act="switch" data-id="${esc(r.id)}">${esc(t('rider.switch'))}</button>`}
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="rename" data-id="${esc(r.id)}">${esc(t('rider.rename'))}</button>
                        ${!r.current && r.id !== riders.DEFAULT_ID ?
                          `<button type="button" class="btn rm--btn rm--quiet rm--danger btn--quiet btn--danger" data-act="remove" data-id="${esc(r.id)}">${esc(t('common.remove'))}</button>` : ''}
                    </span>
                </li>`).join('')}
            </ul>
            <form class="rm--form stack rm--inline" data-form="add-rider">
                <label class="field">${esc(t('rider.newAthlete'))} <input class="input" name="name" maxlength="40" placeholder="${esc(t('common.name'))}" required></label>
                <button type="submit" class="btn rm--btn rm--primary btn--primary">${esc(t('rider.addAthlete'))}</button>
            </form>
            <p class="rm--note">${esc(t('rider.switchReloadNote'))}</p>`;
    }

    // two-step confirmation for destructive buttons
    confirmed(btn, label = t('common.tapAgainConfirm')) {
        if(btn.dataset.armed === '1') return true;
        btn.dataset.armed = '1';
        btn.dataset.label = btn.textContent;
        btn.textContent = label;
        setTimeout(() => {
            if(btn.isConnected) { btn.dataset.armed = ''; btn.textContent = btn.dataset.label; }
        }, 4000);
        return false;
    }

    async onClick(e) {
        /** @type {HTMLElement|null} */
        const b = /** @type {Element} */ (e.target).closest('[data-act]');
        if(!b) return;
        const id = b.dataset.id;
        try {
            switch(b.dataset.act) {
            case 'switch':
                riders.switchTo(id);
                break;
            case 'pick-avatar':
                this._avatarTargetId = id || riders.current().id;
                this.$avatarInput.value = '';
                this.$avatarInput.click();
                break;
            case 'remove-avatar':
                riders.setAvatar(id || riders.current().id, null);
                this.say('Photo removed.');
                this.render();
                break;
            case 'rename': {
                const row = b.closest('.rm--row');
                const r = riders.find(id);
                row.querySelector('.rm--who').innerHTML =
                    `<form class="rm--inline" data-form="rename" data-id="${esc(id)}"><input class="input" name="name" maxlength="40" value="${esc(r.name)}" aria-label="Rider name" required><button type="submit" class="btn rm--btn">Save</button></form>`;
                row.querySelector('input').focus();
                break;
            }
            case 'remove':
                if(!this.confirmed(b, 'Delete their data?')) return;
                await riders.remove(id);
                this.say('Rider removed from this device.');
                this.render();
                break;
            case 'welcome':
                this.$dialog.close();
                /** @type {any} */ (document.querySelector('welcome-screen'))?.reopen();
                break;
            }
        } catch(err) {
            this.say(err.message, 'warn');
        }
    }

    async onAvatarFile(e) {
        const input = /** @type {HTMLInputElement} */ (e.target);
        const file = input.files?.[0];
        input.value = '';
        if(!file) return;
        const id = this._avatarTargetId || riders.current().id;
        try {
            const dataUrl = await resizeAvatarFile(file);
            riders.setAvatar(id, dataUrl);
            this.say('Photo updated.');
            this.render();
        } catch(err) {
            this.say(err?.message || 'Could not use that image.', 'warn');
        }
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
                const kg = this._measurement === 'imperial' ? Math.round(0.453592 * raw) : Math.round(raw);
                this._weight = kg;
                this.markMetricsSaved();
                xf.dispatch('ui:weight-set', kg);
            }
        }
    }

    onSubmit(e) {
        /** @type {HTMLFormElement|null} */
        const form = /** @type {Element} */ (e.target).closest('form[data-form]');
        if(!form) return;
        e.preventDefault();
        const data = Object.fromEntries(new FormData(form).entries());
        try {
            switch(form.dataset.form) {
            case 'metrics': {
                const ftp = parseInt(String(data.ftp), 10);
                const rawWeight = parseFloat(String(data.weight));
                this.markMetricsSaved();
                if(Number.isFinite(ftp)) {
                    this._ftp = ftp;
                    xf.dispatch('ui:ftp-set', ftp);
                }
                if(Number.isFinite(rawWeight)) {
                    const kg = this._measurement === 'imperial' ? Math.round(0.453592 * rawWeight) : Math.round(rawWeight);
                    this._weight = kg;
                    xf.dispatch('ui:weight-set', kg);
                }
                break;
            }
            case 'add-rider': {
                const r = riders.add(data.name);
                this.say(`${r.name} added. Switch to them to set their FTP and sensors.`);
                this.render();
                break;
            }
            case 'rename':
                riders.rename(form.dataset.id, data.name);
                this.render();
                break;
            }
        } catch(err) {
            this.say(String(err.message ?? err), 'warn');
        }
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
        clearTimeout(this._metricsSavedTimer);
    }
}

customElements.define('rider-menu', RiderMenu);

export { RiderMenu };
