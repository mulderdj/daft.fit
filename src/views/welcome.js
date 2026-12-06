// @ts-check
//
// <welcome-screen>: the first screen on a device, never a wall. Everything
// stays on this device, so starting is one tap; an athlete who already has
// a daft.fit account recovers it here from their backup (the text Backup
// gave them, and its passphrase).
//
// Not once dismissed on this device (Account in the rider menu shows it
// again), and not while riding.
//

import { xf } from '../functions.js';
import { daftBackend } from '../daft-backend/index.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

const SKIPPED = 'soigneur:welcome-skipped';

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
            this.$dialog.addEventListener('cancel', e => { e.preventDefault(); this.skip(); });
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

    /** the rider menu's "Show the welcome screen" */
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
                   : '<h1 class="welcome__name">Soigneur Studio</h1>';
    }

    render() {
        const recover = this.recovering ? `
                <form class="welcome__form stack" data-form="recover">
                    <label class="field">${esc(t('rider.yourBackup'))} <input class="input" name="backup" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="ncryptsec1…" required></label>
                    <label class="field">${esc(t('rider.passphrase'))} <input class="input" name="passphrase" type="password" autocomplete="current-password" required></label>
                    <button type="submit" class="btn btn--primary">${esc(t('rider.recoverAccount'))}</button>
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
        if(t.closest('[data-skip]')) { this.skip(); return; }
        if(t.closest('[data-recover]')) { this.recovering = true; this.show('start'); }
    }

    onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (/** @type {HTMLElement} */ (e.target).closest('form'));
        if(!form) return;
        e.preventDefault();
        const data = /** @type {Record<string, string>} */ (Object.fromEntries(new FormData(form).entries()));
        try {
            daftBackend.identity.importBackup(String(data.backup ?? '').trim(), String(data.passphrase ?? ''));
            this.skip();
            xf.dispatch('daft:account:recovered', daftBackend.identity.getIdentity()?.pubkey);
        } catch(err) {
            this.say('That backup and passphrase don\'t match. Check both and try again.');
        }
    }
}

customElements.define('welcome-screen', WelcomeScreen);

export { WelcomeScreen, welcomeMode, SKIPPED };
