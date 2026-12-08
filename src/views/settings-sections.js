// @ts-check
//
// The Settings page's moving parts, now that what used to sit in the old
// athlete dialog's Account tab lives here:
//
//   <page-mount page="settings">   stamps its <template> while its page is on
//                                  screen and clears it when the rider leaves,
//                                  the way the dialog's tab did: pairing stops
//                                  serving, a new AI key goes off the screen
//   <sync-settings>                the phone and computer link for this
//                                  platform (requests and computers on the
//                                  phone, "Your phone" everywhere else)
//   showSettingsSection(name)      scrolls to a section (#settings/devices)
//   [data-reopen-welcome]          the welcome screen again
//
import { xf } from '../functions.js';
import { platform } from '../platform/index.js';
import './phone-connect.js';
import './computer-connect.js';
import './connected-computers.js';
import './your-phone.js';
import './ai-access.js';
import './phone-requests.js';
import './sharing-settings.js';
import './account-backup.js';
import './backup-panel.js';

const SECTIONS = Object.freeze(['connectors', 'devices', 'ride', 'sharing', 'account', 'appearance', 'storage', 'about']);

class PageMount extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const page = this.getAttribute('page') ?? '';
        xf.sub('db:page', p => this.toggle((typeof p === 'string' ? p : p?.page) === page), {signal: this.abort.signal});
        this.toggle(!!this.closest('.page')?.classList.contains('active'));
    }

    disconnectedCallback() {
        this.abort?.abort();
        this.toggle(false);
    }

    /** @param {boolean} on */
    toggle(on) {
        const tpl = this.querySelector(':scope > template');
        const live = [...this.children].filter(c => c !== tpl);
        if(!on) { live.forEach(c => c.remove()); return; }
        if(live.length || !(tpl instanceof HTMLTemplateElement)) return;
        this.append(tpl.content.cloneNode(true));
    }
}

class SyncSettings extends HTMLElement {
    connectedCallback() {
        this.innerHTML = platform.android
            ? '<phone-requests></phone-requests><connected-computers></connected-computers><computer-connect></computer-connect>'
            : '<your-phone></your-phone><phone-connect></phone-connect>';
    }

    disconnectedCallback() {
        this.innerHTML = '';
    }
}

/** @param {string} name */
function showSettingsSection(name) {
    if(!SECTIONS.includes(name)) return false;
    const el = document.querySelector(`#settings-page [data-settings-section="${name}"]`);
    if(!el) return false;
    requestAnimationFrame(() => el.scrollIntoView?.({block: 'start'}));
    return true;
}

if(typeof window !== 'undefined') {
    if(!customElements.get('page-mount')) customElements.define('page-mount', PageMount);
    if(!customElements.get('sync-settings')) customElements.define('sync-settings', SyncSettings);
    window.addEventListener('settings:section', e => showSettingsSection(String(/** @type {CustomEvent} */ (e).detail ?? '')));
    document.addEventListener('click', e => {
        const b = e.target instanceof Element ? e.target.closest('[data-reopen-welcome]') : null;
        if(b) /** @type {any} */ (document.querySelector('welcome-screen'))?.reopen?.();
    });
}

export { PageMount, SyncSettings, showSettingsSection, SECTIONS };
