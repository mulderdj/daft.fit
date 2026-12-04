// @ts-check
//
// Settings -> Server: the account server's address. Only in the apps
// (Android, desktop), which carry their own files; in a browser the app's
// own server is the one. Where the address lives: src/platform/server.js.
//
//   <server-address></server-address>
//

import { api } from '../account/api.js';
import { serverSetting } from '../platform/server.js';
import { askTrustServer } from './trust-server.js';

class ServerAddress extends HTMLElement {
    connectedCallback() {
        if(!serverSetting.available) return;
        /** @type {HTMLElement | null} */ (this.closest('section'))?.removeAttribute('hidden');
        this.innerHTML = `
            <form class="list--row--inner option list-row server-address">
                <label class="option--name" for="server-address-input">Address</label>
                <input id="server-address-input" class="input server-address__input" type="text"
                       inputmode="url" autocapitalize="off" autocomplete="off" spellcheck="false"
                       placeholder="192.168.1.20:8443">
                <button type="submit" class="btn btn--secondary">Save</button>
                <p class="server-address__status card__note" role="status" aria-live="polite"></p>
            </form>`;
        /** @type {HTMLInputElement} */
        this.$input = this.querySelector('input');
        /** @type {HTMLElement} */
        this.$status = this.querySelector('.server-address__status');
        this.querySelector('form').addEventListener('submit', e => { e.preventDefault(); this.save(); });
        this.ready = serverSetting.get().then(v => { this.$input.value = v; return this.check(); });
    }

    async save() {
        try {
            this.$input.value = await serverSetting.set(this.$input.value);
        } catch(e) {
            this.say('That is not an address, for example 192.168.1.20:8443.');
            return;
        }
        window.dispatchEvent(new Event('account:server-changed'));
        await this.check();
    }

    async check() {
        this.say('Checking…');
        let s = await api.probe(true);
        if(s.untrusted && await askTrustServer(s.untrusted)) s = await api.probe(true);
        if(s.untrusted) { this.say('This server\'s certificate isn\'t trusted on this device, so the app won\'t talk to it.'); return; }
        this.say(s.available ? 'Connected to the server.'
               : s.offline ? 'No answer from this address. Same Wi-Fi? Is the server\'s certificate installed on the phone?'
               : 'Something answers there, but it is not a Soigneur server.');
    }

    /** @param {string} text */
    say(text) {
        this.$status.textContent = text;
    }
}

customElements.define('server-address', ServerAddress);

export { ServerAddress };
