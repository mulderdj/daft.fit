// @ts-check
//
// <device-backup>: Settings → Storage, encrypted full-device backup & recovery.
// Exports all local settings, riders, layouts, activities, FIT files, workouts,
// plans, bikes and shoes to one encrypted .daftbackup file tied to the rider's
// NIP-49 ncryptsec key, and recovers from `.daftbackup` + `ncryptsec1...` + passphrase.
//

import { createEncryptedBackup, restoreEncryptedBackup } from '../storage/device-backup.js';
import { fileHandler } from '../file.js';
import { confirmAction } from './confirm.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

class DeviceBackup extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this._status = '';
        this._error = false;
        this._busy = false;
        this._ncryptsec = '';
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this._ncryptsec = '';
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @param {Event} e */
    async onClick(e) {
        const btn = /** @type {Element} */ (e.target).closest('[data-db-act]');
        if(btn?.getAttribute('data-db-act') !== 'copy-ncryptsec' || !this._ncryptsec) return;
        await navigator.clipboard?.writeText(this._ncryptsec).catch(() => {});
        this._setStatus(t('settings.deviceBackupCopiedKey'), false);
    }

    /** @param {Event} e */
    async onSubmit(e) {
        e.preventDefault();
        if(this._busy) return;
        const form = /** @type {HTMLFormElement} */ (e.target);
        const kind = form.getAttribute('data-device-backup');
        const fd = new FormData(form);

        if(kind === 'export') {
            const pass = String(fd.get('passphrase') || '');
            const confirm = String(fd.get('confirmPassphrase') || '');
            if(pass.length < 8) {
                this._setStatus(t('settings.deviceBackupShortPass'), true);
                return;
            }
            if(pass !== confirm) {
                this._setStatus(t('settings.deviceBackupMismatch'), true);
                return;
            }
            this._busy = true;
            this._setStatus(t('settings.deviceBackupWorking'), false);
            try {
                const {blob, filename, ncryptsec, stats} = await createEncryptedBackup(pass);
                await fileHandler.save(blob, filename, 'application/octet-stream');
                this._ncryptsec = ncryptsec;
                form.reset();
                this._setStatus(t('settings.deviceBackupSaved', {
                    file: filename,
                    items: stats.localKeys + stats.idbRecords,
                }), false);
            } catch(err) {
                this._setStatus(err instanceof Error ? err.message : String(err), true);
            } finally {
                this._busy = false;
                this.render();
            }
            return;
        }

        if(kind === 'restore') {
            const file = fd.get('backupFile');
            const ncryptsec = String(fd.get('ncryptsec') || '').trim();
            const pass = String(fd.get('restorePassphrase') || '');
            if(!(file instanceof File) || file.size === 0) {
                this._setStatus(t('settings.deviceBackupPickFile'), true);
                return;
            }
            if(!ncryptsec.startsWith('ncryptsec1')) {
                this._setStatus(t('settings.deviceBackupNeedKey'), true);
                return;
            }
            if(!pass) {
                this._setStatus(t('settings.deviceBackupNeedPass'), true);
                return;
            }
            const ok = await confirmAction({
                title: t('settings.deviceBackupRestoreTitle'),
                message: t('settings.deviceBackupRestoreConfirm'),
                confirmLabel: t('settings.deviceBackupRestoreBtn'),
                danger: true,
            });
            if(!ok) return;

            this._busy = true;
            this._setStatus(t('settings.deviceBackupRestoring'), false);
            try {
                const {stats} = await restoreEncryptedBackup(file, ncryptsec, pass);
                this._ncryptsec = '';
                form.reset();
                this._setStatus(t('settings.deviceBackupRestored', {
                    items: stats.localKeys + stats.idbRecords,
                }), false);
                setTimeout(() => {
                    try { window.location.reload(); } catch(_) {}
                }, 900);
            } catch(err) {
                this._setStatus(err instanceof Error ? err.message : String(err), true);
            } finally {
                this._busy = false;
                this.render();
            }
        }
    }

    /** @param {string} text @param {boolean} isError */
    _setStatus(text, isError) {
        this._status = text;
        this._error = isError;
        const el = this.querySelector('.device-backup__status');
        if(el) {
            el.textContent = text;
            el.classList.toggle('device-backup__status--error', isError);
            /** @type {HTMLElement} */ (el).hidden = !text;
        }
    }

    render() {
        const disabled = this._busy ? 'disabled' : '';
        this.innerHTML = `
            <div class="device-backup">
                <h3 class="device-backup__title">${esc(t('settings.deviceBackupTitle'))}</h3>
                <p class="card__note">${esc(t('settings.deviceBackupNote'))}</p>
                <p class="device-backup__status card__note${this._error ? ' device-backup__status--error' : ''}" role="status" ${this._status ? '' : 'hidden'}>${esc(this._status)}</p>

                <form class="device-backup__form" data-device-backup="export">
                    <div class="device-backup__fields">
                        <input class="input" name="passphrase" type="password" minlength="8" autocomplete="new-password"
                            placeholder="${esc(t('settings.deviceBackupPassPlaceholder'))}"
                            aria-label="${esc(t('settings.deviceBackupPassPlaceholder'))}" required ${disabled}>
                        <input class="input" name="confirmPassphrase" type="password" minlength="8" autocomplete="new-password"
                            placeholder="${esc(t('settings.deviceBackupConfirmPlaceholder'))}"
                            aria-label="${esc(t('settings.deviceBackupConfirmPlaceholder'))}" required ${disabled}>
                    </div>
                    <button type="submit" class="btn btn--secondary" ${disabled}>${esc(t('settings.deviceBackupSaveBtn'))}</button>
                </form>

                ${this._ncryptsec ? `
                    <div class="device-backup__key">
                        <p class="card__note">${esc(t('settings.deviceBackupKeepKeyNote'))}</p>
                        <textarea class="input" rows="2" readonly aria-label="${esc(t('rider.yourBackup'))}">${esc(this._ncryptsec)}</textarea>
                        <button type="button" class="btn btn--secondary" data-db-act="copy-ncryptsec">${esc(t('settings.deviceBackupCopyKey'))}</button>
                    </div>` : ''}

                <form class="device-backup__form device-backup__form--restore" data-device-backup="restore">
                    <div class="device-backup__fields">
                        <input class="input device-backup__file" name="backupFile" type="file"
                            accept=".daftbackup,.json,application/octet-stream"
                            aria-label="${esc(t('settings.deviceBackupFileLabel'))}" required ${disabled}>
                        <input class="input" name="ncryptsec" type="text" autocomplete="off" spellcheck="false"
                            placeholder="ncryptsec1..."
                            aria-label="${esc(t('rider.yourBackup'))}" required ${disabled}>
                        <input class="input" name="restorePassphrase" type="password" autocomplete="current-password"
                            placeholder="${esc(t('rider.passphrase'))}"
                            aria-label="${esc(t('rider.passphrase'))}" required ${disabled}>
                    </div>
                    <button type="submit" class="btn btn--secondary" ${disabled}>${esc(t('settings.deviceBackupRestoreBtn'))}</button>
                </form>
            </div>`;
    }
}

if(!customElements.get('device-backup')) customElements.define('device-backup', DeviceBackup);

export { DeviceBackup };
