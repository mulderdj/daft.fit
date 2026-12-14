// @ts-check
//
// <account-backup>: Settings, Account & backup. The rider's key is kept only
// on this device, so the encrypted NIP-49 backup comes first, then Recover,
// then the DAFT.fit ID others need to invite them. The backup text is
// encrypted with the rider's passphrase and is cleared when they leave
// Settings (the element is unmounted by <page-mount>).
//
import { daftBackend } from '../daft-backend/index.js';
import { riders } from '../riders.js';
import { xf } from '../functions.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';
import { vaultBannerHtml, handleVaultBannerClick } from './vault-banner.js';

class AccountBackup extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this._backupOutput = '';
        this._flash = '';
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        xf.sub('daft:identity', () => this.render(), signal);
        xf.sub('daft:vault-state', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this._backupOutput = '';
        this.innerHTML = '';
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
    }

    /** @param {Event} e */
    async onClick(e) {
        if (await handleVaultBannerClick(e, {
            onFocusRecover: () => /** @type {HTMLElement | null} */ (this.querySelector('[data-backup-form="import"] [name="ncryptsec"]'))?.focus(),
        })) {
            this.render();
            return;
        }
        const btn = /** @type {Element} */ (e.target).closest('[data-backup-act]');
        if(btn?.getAttribute('data-backup-act') !== 'copy-pubkey') return;
        const pk = daftBackend.identity.ensureIdentity().pubkey;
        await navigator.clipboard?.writeText(pk).catch(() => {});
        this._flash = t('rider.copiedPubkey');
        this.render();
    }

    /** @param {Event} e */
    async onSubmit(e) {
        e.preventDefault();
        if(this._busy) return;
        const form = /** @type {HTMLFormElement} */ (e.target);
        const kind = form.getAttribute('data-backup-form');
        const fd = new FormData(form);
        this._busy = true;
        try {
            if(kind === 'export') {
                const pw = String(fd.get('backupPassword') || '');
                const id = daftBackend.identity;
                this._backupOutput = typeof id.exportBackupAsync === 'function'
                    ? await id.exportBackupAsync(pw, 16)
                    : id.exportBackup(pw, 16);
                this._flash = t('rider.backupGenerated');
            } else if(kind === 'import') {
                const restored = await daftBackend.identity.importBackup(String(fd.get('ncryptsec') || '').trim(), String(fd.get('restorePassword') || ''));
                this._flash = t('rider.restoredIdentity', {pubkey: restored.pubkey.slice(0, 12)});
            } else return;
        } catch(err) {
            this._flash = err instanceof Error ? err.message : String(err);
        } finally {
            this._busy = false;
        }
        this.render();
    }

    render() {
        let pubkey = '';   // no ID until the key is opened; Recover works without it
        try { pubkey = daftBackend.identity.ensureIdentity().pubkey; } catch(_) { /* locked */ }
        this.innerHTML = `
            ${vaultBannerHtml({ showRecoverLink: false })}
            <p class="rm--note">${esc(t('rider.accountKeptLocal', {name: riders.current().name}))}</p>
            ${this._flash ? `<p class="rm--note" role="status"><b>${esc(this._flash)}</b></p>` : ''}
            <h3 class="rm--h">${esc(t('rider.backupRecoverTitle'))}</h3>
            <p class="rm--note">${esc(t('rider.backupRecoverNote'))}</p>
            <form class="rm--form rm--inline" data-backup-form="export">
                <input class="input" name="backupPassword" type="password" minlength="8" autocomplete="new-password" placeholder="${esc(t('rider.backupPassphrasePlaceholder'))}" aria-label="${esc(t('rider.backupPassphrasePlaceholder'))}" required>
                <button type="submit" class="btn rm--btn">${esc(t('rider.backupBtn'))}</button>
            </form>
            ${this._backupOutput ? `<textarea class="input account-backup__output" rows="2" readonly aria-label="${esc(t('rider.yourBackup'))}">${esc(this._backupOutput)}</textarea>` : ''}
            <form class="rm--form account-backup__recover" data-backup-form="import">
                <input class="input" name="ncryptsec" placeholder="ncryptsec1..." aria-label="${esc(t('rider.yourBackup'))}" required>
                <input class="input" name="restorePassword" type="password" autocomplete="current-password" placeholder="${esc(t('rider.passphrase'))}" aria-label="${esc(t('rider.passphrase'))}" required>
                <button type="submit" class="btn rm--btn">${esc(t('rider.recoverAccount'))}</button>
            </form>
            ${pubkey ? `<p class="rm--note">
                ${esc(t('rider.daftPubkey'))} <code>${esc(pubkey.slice(0, 16))}…${esc(pubkey.slice(-8))}</code>
                <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-backup-act="copy-pubkey">${esc(t('rider.copyFullHex'))}</button>
            </p>` : ''}`;
    }
}

if(!customElements.get('account-backup')) customElements.define('account-backup', AccountBackup);

export { AccountBackup };
