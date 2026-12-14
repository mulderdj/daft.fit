// @ts-check
//
// <backup-panel>: Settings › Account & backup, the encrypted backup file
// (docs/superpowers/spec-encrypted-backup.md). Set a passphrase once, then
// "Back up now" writes a .daftbackup of this rider to the backup folder
// (downloaded where there is none), the schedule runs it when due, and
// Restore reads one back, first keeping a copy of what was here.
//
import { backups, folder, schedule } from '../backup/app.js';
import { MIN_PASSPHRASE_LENGTH } from '../backup/backup-file.js';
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
        this._folder = null;
        folder.label().then(l => { this._folder = l; if(this.isConnected) this.render(); }).catch(() => {});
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
        const known = {
            'wrong-passphrase': 'backup.wrongPassphrase',
            'damaged': 'backup.damaged',
            'not-a-backup': 'backup.notABackup',
            'unsupported': 'backup.unsupported',
            'unbacked-data': 'backup.unbackedData',
            'no-sealer': 'rider.vaultUnavailable',
            'seal-failed': 'rider.vaultUnavailable',
        };
        this.say(code in known ? t(known[code]) : (err instanceof Error ? err.message : String(err)), true);
    }

    /** @param {Event} e */
    async onClick(e) {
        const act = /** @type {Element} */ (e.target).closest('[data-bk-act]')?.getAttribute('data-bk-act');
        if(!act || this._busy) return;
        if(act === 'change') { this._changing = true; this.render(); return; }
        if(act === 'cancel-change') { this._changing = false; this.render(); return; }
        if(act === 'folder') {
            try {
                const l = await folder.pick();
                if(l) this._folder = l;
                this.say(l ? t('backup.folderSet', {folder: l}) : '');
            } catch(err) {
                if(/** @type {any} */ (err)?.name !== 'AbortError') this.fail(err);
            }
            return;
        }
        if(act !== 'now') return;
        this._busy = true;
        this.say(t('backup.working'));
        try {
            const file = await schedule.backupNow({ask: true});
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
        if(input.name === 'every') {
            schedule.setEvery(/** @type {any} */ (input.value));
            return this.render();
        }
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
                if(typeof /** @type {any} */ (backups).setPassphraseAsync === 'function') {
                    await /** @type {any} */ (backups).setPassphraseAsync(pass);
                } else {
                    backups.setPassphrase(pass);
                }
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
            const picked = this._picked;
            const pass = String(fd.get('passphrase') ?? '');
            const riderName = picked.header.riderName || '?';
            const noAutoSnapshot = !backups.hasPassphrase() || folder.kind === 'download';
            const hasData = noAutoSnapshot ? await backups.hasData?.().catch(() => false) : false;
            const warnNoBackup = Boolean(hasData && noAutoSnapshot);
            const ok = await confirmAction({
                title: t('backup.restoreTitle'),
                message: t(warnNoBackup ? 'backup.restoreConfirmNoBackup' : 'backup.restoreConfirm', {name: riderName}),
                confirmLabel: t(warnNoBackup ? 'backup.restoreOverwriteBtn' : 'backup.restoreBtn'),
                danger: true,
            });
            if(!ok) return;
            this._busy = true;
            this.say(t('backup.restoring'));
            const finish = (/** @type {any} */ res) => {
                this._picked = null;
                this._busy = false;
                const done = res.connectorsFailed.length ? t('backup.restoredNoConnectors') : t('backup.restored');
                this.say(res.beforeRestore ? `${t('backup.keptBefore', {file: res.beforeRestore})} ${done}` : done);
                setTimeout(() => { try { window.location.reload(); } catch(_) {} }, 1200);
            };
            try {
                // a copy of what is here first, where there is a folder to keep it in
                const keep = folder.kind !== 'download' && await folder.ready(true).catch(() => false);
                const res = await backups.restoreBackup(picked.bytes, pass, {
                    onBeforeRestore: keep ? (file) => folder.write(file.name, file.bytes) : undefined,
                    forceOverwrite: warnNoBackup,
                });
                finish(res);
            } catch(err) {
                if(/** @type {any} */ (err)?.code === 'unbacked-data') {
                    const overwriteOk = await confirmAction({
                        title: t('backup.restoreTitle'),
                        message: t('backup.restoreConfirmNoBackup', {name: riderName}),
                        confirmLabel: t('backup.restoreOverwriteBtn'),
                        danger: true,
                    });
                    if(!overwriteOk) { this._busy = false; this.say(''); return; }
                    try {
                        finish(await backups.restoreBackup(picked.bytes, pass, {forceOverwrite: true}));
                        return;
                    } catch(retryErr) {
                        err = retryErr;
                    }
                }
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
                <p class="rm--note">${esc(t('backup.passphraseHint', {n: MIN_PASSPHRASE_LENGTH}))}</p>
                <button type="submit" class="btn rm--btn">${esc(t('backup.setPassphrase'))}</button>
                ${this._changing ? `<button type="button" class="btn rm--btn rm--quiet btn--quiet" data-bk-act="cancel-change">${esc(t('common.cancel'))}</button>` : ''}
            </form>`;
    }

    render() {
        const ready = backups.hasPassphrase();
        const last = schedule.last();
        const every = schedule.every();
        const download = folder.kind === 'download';
        const p = this._picked?.header;
        const dis = this._busy ? 'disabled' : '';
        this.innerHTML = `
            <h3 class="rm--h">${esc(t('backup.title'))}</h3>
            <p class="rm--note">${esc(t('backup.note'))}</p>
            ${this._status ? `<p class="rm--note backup-panel__status${this._error ? ' backup-panel__status--error' : ''}" role="status"><b>${esc(this._status)}</b></p>` : ''}
            ${ready && !this._changing ? `
                <p class="rm--note">${esc(last?.okAt ? t('backup.last', {when: new Date(last.okAt).toLocaleString(), size: size(last.size)}) : t('backup.never'))}</p>
                ${last?.error ? `<p class="rm--note backup-panel__status--error">${esc(t('backup.lastFailed', {error: last.error}))}</p>` : ''}
                ${download ? (every !== 'off' && schedule.due() ? `<p class="rm--note"><b>${esc(t('backup.due'))}</b></p>` : '') : `
                <p class="rm--note">${esc(this._folder ? t('backup.folder', {folder: this._folder}) : t('backup.noFolder'))}
                    <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-bk-act="folder" ${dis}>${esc(t('backup.chooseFolder'))}</button></p>`}
                <label class="rm--note backup-panel__every">${esc(t('backup.every'))}
                    <select class="input" name="every" ${dis}>
                        ${['off', 'daily', 'weekly'].map(v => `<option value="${v}"${v === every ? ' selected' : ''}>${esc(t(`backup.every.${v}`))}</option>`).join('')}
                    </select></label>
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
