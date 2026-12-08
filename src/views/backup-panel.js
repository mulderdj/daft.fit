// @ts-check
//
// <backup-panel>: Settings › Account & backup, the encrypted backup file
// (docs/superpowers/spec-encrypted-backup.md). Set a passphrase once, then
// "Back up now" saves a .daftbackup of this rider; Restore reads one back.
// Folders and the schedule come later; for now the file is downloaded.
//
import { backups, lastBackup, noteBackup } from '../backup/app.js';
import { MIN_PASSPHRASE_LENGTH } from '../backup/backup-file.js';
import { fileHandler } from '../file.js';
import { confirmAction } from './confirm.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

/** @param {number} n */
const size = (n) => n >= 1e6 ? `${(n / 1e6).toFixed(1)} MB` : `${Math.max(1, Math.round(n / 1e3))} kB`;

class BackupPanel extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this._status = '';
        this._error = false;
        this._busy = false;
        this._changing = false;
        /** @type {{bytes: Uint8Array, header: ReturnType<typeof backups.readHeader>} | null} */
        this._picked = null;
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        this.addEventListener('change', e => this.onChange(e), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this._picked = null;
        this.innerHTML = '';
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @param {string} text @param {boolean} [error] */
    say(text, error = false) {
        this._status = text;
        this._error = error;
        this.render();
    }

    /** @param {unknown} err */
    fail(err) {
        const code = /** @type {any} */ (err)?.code;
        const known = {'wrong-passphrase': 'backup.wrongPassphrase', 'damaged': 'backup.damaged', 'not-a-backup': 'backup.notABackup', 'unsupported': 'backup.unsupported'};
        this.say(code in known ? t(known[code]) : (err instanceof Error ? err.message : String(err)), true);
    }

    /** @param {Event} e */
    async onClick(e) {
        const act = /** @type {Element} */ (e.target).closest('[data-bk-act]')?.getAttribute('data-bk-act');
        if(!act || this._busy) return;
        if(act === 'change') { this._changing = true; this.render(); return; }
        if(act === 'cancel-change') { this._changing = false; this.render(); return; }
        if(act !== 'now') return;
        this._busy = true;
        this.say(t('backup.working'));
        try {
            const file = await backups.createBackup();
            await fileHandler.save(new Blob([/** @type {BlobPart} */ (file.bytes)], {type: 'application/octet-stream'}), file.name, 'application/octet-stream');
            noteBackup(file);
            this._busy = false;
            this.say(t('backup.saved', {file: file.name}));
        } catch(err) {
            this._busy = false;
            this.fail(err);
        }
    }

    /** @param {Event} e */
    async onChange(e) {
        const input = /** @type {HTMLInputElement} */ (e.target);
        if(input.name !== 'backupFile') return;
        const file = input.files?.[0];
        this._picked = null;
        if(!file) return this.render();
        try {
            const bytes = new Uint8Array(await file.arrayBuffer());
            this._picked = {bytes, header: backups.readHeader(bytes)};
            this.say('');
        } catch(err) {
            this.fail(err);
        }
    }

    /** @param {Event} e */
    async onSubmit(e) {
        e.preventDefault();
        if(this._busy) return;
        const form = /** @type {HTMLFormElement} */ (e.target);
        const fd = new FormData(form);
        const kind = form.getAttribute('data-bk-form');
        if(kind === 'passphrase') {
            const pass = String(fd.get('passphrase') ?? '');
            if([...pass].length < MIN_PASSPHRASE_LENGTH) return this.say(t('backup.tooShort', {n: MIN_PASSPHRASE_LENGTH}), true);
            if(pass !== String(fd.get('confirm') ?? '')) return this.say(t('backup.mismatch'), true);
            this._busy = true;
            this.say(t('backup.working'));
            try {
                backups.setPassphrase(pass);
                this._changing = false;
                this._busy = false;
                this.say(t('backup.passphraseSet'));
            } catch(err) {
                this._busy = false;
                this.fail(err);
            }
            return;
        }
        if(kind === 'restore' && this._picked) {
            const ok = await confirmAction({
                title: t('backup.restoreTitle'),
                message: t('backup.restoreConfirm', {name: this._picked.header.riderName || '?'}),
                confirmLabel: t('backup.restoreBtn'),
                danger: true,
            });
            if(!ok) return;
            this._busy = true;
            this.say(t('backup.restoring'));
            try {
                const res = await backups.restoreBackup(this._picked.bytes, String(fd.get('passphrase') ?? ''));
                this._picked = null;
                this.say(res.connectorsFailed.length ? t('backup.restoredNoConnectors') : t('backup.restored'));
                setTimeout(() => { try { window.location.reload(); } catch(_) {} }, 1200);
            } catch(err) {
                this._busy = false;
                this.fail(err);
            }
        }
    }

    passphraseForm() {
        return `
            <form class="rm--form" data-bk-form="passphrase">
                <input class="input" name="passphrase" type="password" minlength="${MIN_PASSPHRASE_LENGTH}" autocomplete="new-password" placeholder="${esc(t('backup.passphrase', {n: MIN_PASSPHRASE_LENGTH}))}" aria-label="${esc(t('backup.passphrase', {n: MIN_PASSPHRASE_LENGTH}))}" required>
                <input class="input" name="confirm" type="password" autocomplete="new-password" placeholder="${esc(t('backup.confirm'))}" aria-label="${esc(t('backup.confirm'))}" required>
                <p class="rm--note">${esc(t('backup.passphraseHint'))}</p>
                <button type="submit" class="btn rm--btn">${esc(t('backup.setPassphrase'))}</button>
                ${this._changing ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-bk-act="cancel-change">${esc(t('common.cancel'))}</button>` : ''}
            </form>`;
    }

    render() {
        const ready = backups.hasPassphrase();
        const last = lastBackup();
        const p = this._picked?.header;
        const dis = this._busy ? 'disabled' : '';
        this.innerHTML = `
            <h3 class="rm--h">${esc(t('backup.title'))}</h3>
            <p class="rm--note">${esc(t('backup.note'))}</p>
            ${this._status ? `<p class="rm--note backup-panel__status${this._error ? ' backup-panel__status--error' : ''}" role="status"><b>${esc(this._status)}</b></p>` : ''}
            ${ready && !this._changing ? `
                <p class="rm--note">${esc(last ? t('backup.last', {when: new Date(last.at).toLocaleString(), size: size(last.size)}) : t('backup.never'))}</p>
                <p class="rm--form rm--inline">
                    <button type="button" class="btn rm--btn" data-bk-act="now" ${dis}>${esc(t('backup.now'))}</button>
                    <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-bk-act="change" ${dis}>${esc(t('backup.changePassphrase'))}</button>
                </p>` : this.passphraseForm()}
            <h3 class="rm--h">${esc(t('backup.restoreTitle'))}</h3>
            <form class="rm--form" data-bk-form="restore">
                <input class="input" name="backupFile" type="file" accept=".daftbackup" aria-label="${esc(t('backup.file'))}" ${dis}>
                ${p ? `
                    <p class="rm--note">${esc(t('backup.fileOf', {name: p.riderName || '?', id: `${p.pubkey.slice(0, 8)}…`, when: new Date(p.createdAt).toLocaleString()}))}</p>
                    <input class="input" name="passphrase" type="password" autocomplete="current-password" placeholder="${esc(t('rider.passphrase'))}" aria-label="${esc(t('rider.passphrase'))}" required ${dis}>
                    <button type="submit" class="btn rm--btn" ${dis}>${esc(t('backup.restoreBtn'))}</button>` : ''}
            </form>`;
    }
}

if(!customElements.get('backup-panel')) customElements.define('backup-panel', BackupPanel);

export { BackupPanel };
