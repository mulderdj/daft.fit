// @ts-check
//
// <welcome-screen>: the first screen on a device, never a wall. Everything
// stays on this device, so starting is one tap; an athlete who already has
// a daft.fit account recovers it here from their backup (the text Backup
// gave them, and its passphrase).
//
// Not once dismissed on this device (Settings > About shows it again), and not while riding.
//

import { xf } from '../functions.js';
import { daftBackend } from '../daft-backend/index.js';
import { backups } from '../backup/app.js';
import { confirmAction } from './confirm.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

const SKIPPED = 'daft:welcome-skipped';

/**
 * Which screen, or null for none.
 * @param {{skipped: boolean, riding: boolean}} s
 * @returns {'start' | null}
 */
function welcomeMode({skipped, riding}) {
    return skipped || riding ? null : 'start';
}

class WelcomeScreen extends HTMLElement {
    connectedCallback() {
        if(!this.$dialog) {
            this.innerHTML = '<dialog class="welcome" aria-labelledby="welcome-title"></dialog>';
            this.$dialog = /** @type {HTMLDialogElement} */ (this.querySelector('dialog'));
            this.$dialog.addEventListener('submit', e => this.onSubmit(e));
            this.$dialog.addEventListener('click', e => this.onClick(e));
            // Escape: the same as starting
            this.$dialog.addEventListener('cancel', e => { e.preventDefault(); this.skip(); xf.dispatch('welcome:started', Date.now()); });
            this.abort = new AbortController();
            // a ride starting (the simulator, a key) closes it: riding comes first
            xf.sub('watch:started', () => this.close(), {signal: this.abort.signal});
            this.riding = false;
            xf.sub('db:watchStatus', s => { this.riding = s === 'started'; if(this.riding) this.close(); }, {signal: this.abort.signal});
            this.start();
        }
        if(!this._offLocale) {
            this._offLocale = onLocaleChange(() => {
                if(this.mode && (this.$dialog?.open || this.$dialog?.hasAttribute('open'))) this.render();
            });
        }
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    start({force = false} = {}) {
        let skipped = false;
        try { skipped = localStorage.getItem(SKIPPED) === '1'; } catch(e) { /* private mode */ }
        this.recovering = false;
        this.show(welcomeMode({skipped: skipped && !force, riding: this.riding}));
    }

    /** Settings > About: "Show the welcome screen" */
    reopen() {
        try { localStorage.removeItem(SKIPPED); } catch(e) {}
        return this.start({force: true});
    }

    show(mode) {
        this.mode = mode;
        if(!mode) { this.close(); return; }
        this.render();
        if(!this.$dialog.open) {
            try { this.$dialog.showModal(); } catch(e) { this.$dialog.setAttribute('open', ''); }
        }
        /** @type {HTMLElement | null} */ (this.$dialog.querySelector('input:not([type=hidden])'))?.focus();
    }

    close() {
        if(this.$dialog?.open) this.$dialog.close();
        else this.$dialog?.removeAttribute('open');
    }

    skip() {
        try { localStorage.setItem(SKIPPED, '1'); } catch(e) {}
        this.close();
    }

    logo() {
        const svg = document.querySelector('.about__logo');
        return svg ? `<div class="welcome__logo">${svg.outerHTML.replace('class="about__logo"', 'class="welcome__logo-svg"')}</div>`
                   : '<h1 class="welcome__name">DAFT.fit</h1>';
    }

    render() {
        const recover = this.recovering ? `
                <form class="welcome__form stack" data-form="recover">
                    <label class="field">${esc(t('rider.yourBackup'))} <input class="input" name="backup" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="ncryptsec1…" required></label>
                    <label class="field">${esc(t('rider.passphrase'))} <input class="input" name="passphrase" type="password" autocomplete="current-password" required></label>
                    <button type="submit" class="btn btn--primary">${esc(t('rider.recoverAccount'))}</button>
                </form>
                <form class="welcome__form stack" data-form="restore-file">
                    <p class="welcome__note">${esc(t('backup.welcomeFile'))}</p>
                    <label class="field">${esc(t('backup.file'))} <input class="input" name="file" type="file" accept=".daftbackup" required></label>
                    <label class="field">${esc(t('rider.passphrase'))} <input class="input" name="passphrase" type="password" autocomplete="current-password" required></label>
                    <button type="submit" class="btn btn--secondary">${esc(t('backup.restoreBtn'))}</button>
                </form>` : `
                <div class="welcome__skip">
                    <button type="button" class="btn btn--secondary" data-recover>${esc(t('rider.recoverAccount'))}</button>
                    <p class="welcome__note">${esc(t('rider.recoverPrompt'))}</p>
                </div>`;
        this.$dialog.innerHTML = `
            <div class="welcome__box">
                ${this.logo()}
                <h2 class="welcome__title" id="welcome-title">${esc(t('rider.welcomeTitle'))}</h2>
                <p class="welcome__lead">${esc(t('rider.welcomeLead'))}</p>
                <button type="button" class="btn btn--primary" data-skip>${esc(t('rider.start'))}</button>
                ${recover}
                <p class="welcome__error" role="alert" hidden></p>
            </div>`;
    }

    say(text) {
        const el = /** @type {HTMLElement} */ (this.$dialog.querySelector('.welcome__error'));
        el.textContent = text ?? '';
        el.hidden = !text;
    }

    onClick(e) {
        const t = /** @type {HTMLElement} */ (e.target);
        // Start: a new rider, who sets up next (rider-setup.js)
        if(t.closest('[data-skip]')) { this.skip(); xf.dispatch('welcome:started', Date.now()); return; }
        if(t.closest('[data-recover]')) { this.recovering = true; this.show('start'); }
    }

    /** A whole .daftbackup on a fresh device: data, settings, key; then a restart. @param {HTMLFormElement} form */
    async restoreFile(form) {
        const fd = new FormData(form);
        const file = fd.get('file');
        if(!(file instanceof File) || !file.size) return;
        const pass = String(fd.get('passphrase') ?? '');
        const bytes = new Uint8Array(await file.arrayBuffer());
        const known = {
            'wrong-passphrase': 'backup.wrongPassphrase',
            'damaged': 'backup.damaged',
            'not-a-backup': 'backup.notABackup',
            'unsupported': 'backup.unsupported',
            'unbacked-data': 'backup.unbackedData',
            'no-sealer': 'rider.vaultUnavailable',
            'seal-failed': 'rider.vaultUnavailable',
        };
        const finish = (/** @type {any} */ res) => {
            try { localStorage.setItem(SKIPPED, '1'); } catch(_) {}
            this.say(res.connectorsFailed.length ? t('backup.restoredNoConnectors') : t('backup.restored'));
            setTimeout(() => { try { window.location.reload(); } catch(_) {} }, 1200);
        };
        try {
            this.say(t('backup.restoring'));
            finish(await backups.restoreBackup(bytes, pass));
        } catch(err) {
            if(/** @type {any} */ (err)?.code === 'unbacked-data') {
                const name = (() => { try { return backups.readHeader?.(bytes)?.riderName || '?'; } catch(_) { return '?'; } })();
                const ok = await confirmAction({
                    title: t('backup.restoreTitle'),
                    message: t('backup.restoreConfirmNoBackup', {name}),
                    confirmLabel: t('backup.restoreOverwriteBtn'),
                    danger: true,
                });
                if(!ok) { this.say(''); return; }
                try {
                    this.say(t('backup.restoring'));
                    finish(await backups.restoreBackup(bytes, pass, {forceOverwrite: true}));
                    return;
                } catch(retryErr) {
                    err = retryErr;
                }
            }
            const code = /** @type {any} */ (err)?.code;
            this.say(code in known ? t(known[code]) : (err instanceof Error ? err.message : String(err)));
        }
    }

    async onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (/** @type {HTMLElement} */ (e.target).closest('form'));
        if(!form) return;
        e.preventDefault();
        if(form.dataset.form === 'restore-file') { this.restoreFile(form); return; }
        const data = /** @type {Record<string, string>} */ (Object.fromEntries(new FormData(form).entries()));
        try {
            const restored = await daftBackend.identity.importBackup(String(data.backup ?? '').trim(), String(data.passphrase ?? ''));
            this.skip();
            xf.dispatch('daft:account:recovered', restored?.pubkey ?? daftBackend.identity.getIdentity()?.pubkey);
        } catch(err) {
            const code = /** @type {any} */ (err)?.code;
            this.say(code === 'no-sealer' || code === 'seal-failed' ? t('rider.vaultUnavailable') : t('welcome.mismatch'));
        }
    }
}

customElements.define('welcome-screen', WelcomeScreen);

export { WelcomeScreen, welcomeMode, SKIPPED };
