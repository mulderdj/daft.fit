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
//   showSettingsSection(name)      opens a section (#settings/devices), like a
//                                  row on You: on a phone the list, or one
//                                  section with a back arrow; from 900 px the
//                                  list is a sidebar beside the open section
//                                  (the first one when none is chosen)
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
import './notify-settings.js';
import './background-settings.js';

const SECTIONS = Object.freeze(['connectors', 'devices', 'ride', 'notifications', 'sharing', 'account', 'appearance', 'storage', 'about']);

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

const WIDE = '(min-width: 900px)';
const wide = () => typeof matchMedia === 'function' && matchMedia(WIDE).matches;
/** the section the rider chose ('' for the list) */
let chosen = '';

/** Opens a section, or the list for ''. @param {string} name */
function showSettingsSection(name) {
    if(name && !SECTIONS.includes(name)) return false;
    chosen = name;
    const view = /** @type {HTMLElement | null} */ (document.querySelector('#settings-page .settings'));
    if(!view) return false;
    // beside the sidebar there is always a section to show: the first in it
    const first = view.querySelector('[data-settings-link]')?.getAttribute('data-settings-link') ?? SECTIONS[0];
    const open = name || (wide() ? first : '');
    view.dataset.open = open;
    for(const el of view.querySelectorAll('[data-settings-section]')) {
        /** @type {HTMLElement} */ (el).hidden = el.getAttribute('data-settings-section') !== open;
    }
    for(const a of view.querySelectorAll('[data-settings-link]')) {
        if(a.getAttribute('data-settings-link') === open) a.setAttribute('aria-current', 'page');
        else a.removeAttribute('aria-current');
    }
    if(typeof window.scrollTo === 'function') { try { window.scrollTo({top: 0}); } catch(_) { /* jsdom */ } }
    return true;
}

/** the section in a hash, '' for #settings itself @param {string} hash */
const sectionOf = (hash) => /^#settings\/([a-z]+)/i.exec(hash)?.[1]?.toLowerCase() ?? '';

if(typeof window !== 'undefined') {
    if(!customElements.get('page-mount')) customElements.define('page-mount', PageMount);
    if(!customElements.get('sync-settings')) customElements.define('sync-settings', SyncSettings);
    window.addEventListener('settings:section', e => showSettingsSection(String(/** @type {CustomEvent} */ (e).detail ?? '')));
    // Settings opened from the gear or the rail: the section in its address, else the list
    xf.sub('db:page', p => { if((typeof p === 'string' ? p : p?.page) === 'settings') showSettingsSection(sectionOf(location.hash)); });
    // from phone to wide and back: the sidebar needs a section beside it, the list doesn't
    if(typeof matchMedia === 'function') matchMedia(WIDE).addEventListener?.('change', () => showSettingsSection(chosen));
    if(document.readyState === 'loading') document.addEventListener('DOMContentLoaded', () => showSettingsSection(sectionOf(location.hash)), {once: true});
    else showSettingsSection(sectionOf(location.hash));
    document.addEventListener('click', e => {
        const b = e.target instanceof Element ? e.target.closest('[data-reopen-welcome]') : null;
        if(b) /** @type {any} */ (document.querySelector('welcome-screen'))?.reopen?.();
        const again = e.target instanceof Element ? e.target.closest('[data-setup-again]') : null;
        if(again) /** @type {any} */ (document.querySelector('rider-setup'))?.open?.({again: true});
    });
}

export { PageMount, SyncSettings, showSettingsSection, SECTIONS };
