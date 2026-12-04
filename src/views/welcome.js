// @ts-check
//
// <welcome-screen>: the first screen when signing in makes sense, never a
// wall. The app works without an account (riders live on this device), so
// "Continue without an account" is always there, and the screen only comes
// when there is something to sign in to:
//
//   server   an app (Android, desktop) with no account server set yet
//   setup    a server without accounts: create the admin account
//   sign-in  a server with accounts, and this device isn't signed in
//
// Not when signed in, not once skipped on this device (Account in the rider
// menu still signs in, and its button shows this screen again), not while
// riding, and not when no server answers (offline: just ride).
//

import { xf } from '../functions.js';
import { riders } from '../riders.js';
import { api } from '../account/api.js';
import { completeSignIn } from '../account/sign-in.js';
import { platform, startPlatform } from '../platform/index.js';
import { serverSetting } from '../platform/server.js';
import { askTrustServer } from './trust-server.js';

const SKIPPED = 'soigneur:welcome-skipped';

const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));

/**
 * Which screen, or null for none.
 * @param {{native: boolean, serverSet: boolean, probe: {available?: boolean, needsSetup?: boolean} | null,
 *          signedIn: boolean, skipped: boolean, riding: boolean}} s
 * @returns {'server' | 'setup' | 'sign-in' | null}
 */
function welcomeMode({native, serverSet, probe, signedIn, skipped, riding}) {
    if(signedIn || skipped || riding) return null;
    if(native && !serverSet) return 'server';
    if(!probe?.available) return null;
    return probe.needsSetup ? 'setup' : 'sign-in';
}

class WelcomeScreen extends HTMLElement {
    connectedCallback() {
        if(this.$dialog) return;
        this.innerHTML = '<dialog class="welcome" aria-labelledby="welcome-title"></dialog>';
        this.$dialog = /** @type {HTMLDialogElement} */ (this.querySelector('dialog'));
        this.$dialog.addEventListener('submit', e => this.onSubmit(e));
        this.$dialog.addEventListener('click', e => this.onClick(e));
        // Escape: the same as continuing without an account
        this.$dialog.addEventListener('cancel', e => { e.preventDefault(); this.skip(); });
        this.abort = new AbortController();
        // a ride starting (the simulator, a key) closes it: riding comes first
        xf.sub('watch:started', () => this.close(), {signal: this.abort.signal});
        this.riding = false;
        xf.sub('db:watchStatus', s => { this.riding = s === 'started'; if(this.riding) this.close(); }, {signal: this.abort.signal});
        this.start();
    }

    disconnectedCallback() {
        this.abort?.abort();
    }

    async start({force = false} = {}) {
        await startPlatform();
        const server = await serverSetting.get().catch(() => '');
        this.server = server;
        this.probe = (platform.native && !server) ? null : await api.probe(true).catch(() => null);
        let skipped = false;
        try { skipped = localStorage.getItem(SKIPPED) === '1'; } catch(e) { /* private mode */ }
        let mode = welcomeMode({
            native: platform.native, serverSet: !!server, probe: this.probe,
            signedIn: !!riders.current()?.account?.token, skipped: skipped && !force, riding: this.riding,
        });
        // asked for again in an app whose server doesn't answer: let the rider change it
        if(force && !mode && platform.native) mode = 'server';
        this.show(mode);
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
        const m = this.mode;
        const serverLine = platform.native && this.server && m !== 'server'
            ? `<p class="welcome__server">Server: <b>${esc(this.server.replace(/^https?:\/\//, ''))}</b> <button type="button" class="btn btn--quiet welcome__link" data-change-server>Change</button></p>` : '';
        const pw = (name, auto) => `<label class="field">Password <input class="input" name="${name}" type="password" autocomplete="${auto}" ${auto === 'new-password' ? 'minlength="12"' : ''} required></label>`;
        let form = '';
        if(m === 'server') {
            form = `<form class="welcome__form" data-form="server">
                <label class="field">Address of your Soigneur server <input class="input" name="server" inputmode="url" autocapitalize="off" autocomplete="off" spellcheck="false" placeholder="192.168.1.20:8443" required value="${esc(this.server ?? '')}"></label>
                <button type="submit" class="btn btn--primary">Connect</button>
            </form>`;
        } else if(m === 'setup') {
            form = `<p class="welcome__lead">This server has no accounts yet. The first one becomes the admin, who then makes accounts for the other athletes.</p>
            <form class="welcome__form" data-form="setup">
                <label class="field">Username <input class="input" name="username" autocomplete="username" required pattern="[A-Za-z0-9][A-Za-z0-9._\\-]{1,31}"></label>
                <label class="field">Display name <input class="input" name="displayName" maxlength="64"></label>
                ${pw('password', 'new-password')}
                <p class="welcome__note">At least 12 characters. A few unrelated words make a strong one.</p>
                ${this.probe?.setupCode ? '<label class="field">Setup code <input class="input" name="setupCode" autocomplete="off" required><small>SETUP_CODE in the server\'s .env</small></label>' : ''}
                <button type="submit" class="btn btn--primary">Create the admin account</button>
            </form>`;
        } else {
            form = `<form class="welcome__form" data-form="sign-in">
                <label class="field">Username <input class="input" name="username" autocomplete="username" required></label>
                ${pw('password', 'current-password')}
                <button type="submit" class="btn btn--primary">Sign in</button>
            </form>`;
        }
        this.$dialog.innerHTML = `
            <div class="welcome__box">
                ${this.logo()}
                <h2 class="welcome__title" id="welcome-title">${m === 'setup' ? 'Set up your server' : m === 'server' ? 'Connect to your server' : 'Welcome back'}</h2>
                ${m === 'sign-in' ? '<p class="welcome__lead">Sign in to keep your activities, plan and settings on all your devices, and to share them with your coach.</p>' : ''}
                ${m === 'server' ? '<p class="welcome__lead">The app keeps your activities on this device. With your account server it also syncs them, and brings in intervals.icu and Garmin.</p>' : ''}
                ${serverLine}
                ${form}
                <p class="welcome__error" role="alert" hidden></p>
                <div class="welcome__skip">
                    <button type="button" class="btn btn--secondary" data-skip>Continue without an account</button>
                    <p class="welcome__note">Training works without one: everything stays on this device. Sign in later from the profile menu.</p>
                </div>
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
        if(t.closest('[data-change-server]')) this.show('server');
    }

    async onSubmit(e) {
        const form = /** @type {HTMLFormElement} */ (/** @type {HTMLElement} */ (e.target).closest('form'));
        if(!form) return;
        e.preventDefault();
        const data = /** @type {Record<string, string>} */ (Object.fromEntries(new FormData(form).entries()));
        const button = /** @type {HTMLButtonElement | null} */ (form.querySelector('[type="submit"]'));
        if(button) button.disabled = true;
        this.say('');
        try {
            if(form.dataset.form === 'server') {
                this.server = await serverSetting.set(data.server);
                window.dispatchEvent(new Event('account:server-changed'));
                this.probe = await api.probe(true);
                // the desktop app, a server with its own certificate: trusted once the rider confirms
                if(this.probe.untrusted && await askTrustServer(this.probe.untrusted)) this.probe = await api.probe(true);
                if(this.probe.untrusted) {
                    this.say('This server\'s certificate isn\'t trusted on this device, so the app won\'t talk to it.');
                    return;
                }
                if(!this.probe.available) {
                    this.say(this.probe.offline
                        ? 'No answer from this address. Same network? Is the server\'s certificate installed on this device?'
                        : 'Something answers there, but it isn\'t a Soigneur server.');
                    return;
                }
                this.show(this.probe.needsSetup ? 'setup' : 'sign-in');
                return;
            }
            const setup = form.dataset.form === 'setup';
            const body = setup
                ? {username: data.username, password: data.password, ...(data.displayName ? {displayName: data.displayName} : {}), ...(data.setupCode ? {setupCode: data.setupCode} : {})}
                : {username: data.username, password: data.password, ...(data.code ? {code: data.code} : {})};
            let res;
            try {
                res = await api.post(setup ? '/auth/register' : '/auth/login', body, {token: null});
            } catch(err) {
                // two-step sign-in: the same form asks for the code
                if(err?.reason !== 'two-factor' || form.querySelector('[name="code"]')) throw err;
                const label = document.createElement('label');
                label.className = 'field';
                label.innerHTML = 'Code from your authenticator app <input class="input" name="code" inputmode="numeric" autocomplete="one-time-code" required>';
                form.querySelector('[type="submit"]')?.before(label);
                label.querySelector('input')?.focus();
                this.say(err.message);
                return;
            }
            this.close();
            completeSignIn(res);
        } catch(err) {
            this.say(err?.message ?? 'That didn\'t work. Try again.');
        } finally {
            if(button) button.disabled = false;
        }
    }
}

customElements.define('welcome-screen', WelcomeScreen);

export { WelcomeScreen, welcomeMode, SKIPPED };
