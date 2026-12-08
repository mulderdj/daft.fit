// @ts-check
//
// <athletes-panel>: You > Athletes on this device. Switch, rename, give a
// photo, remove, and add an athlete. Each athlete's rides, settings and
// sensors stay on this device; switching reloads the app.
//

import { riders } from '../riders.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { pickAvatar, avatarMarkup } from './athlete-profile.js';

function esc(s) {
    return String(s ?? '').replace(/[&<>"']/g, c => ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[c]));
}

class AthletesPanel extends HTMLElement {
    connectedCallback() {
        this.flash = '';
        this.flashLevel = 'good';
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.addEventListener('click', e => this.onClick(e), signal);
        this.addEventListener('submit', e => this.onSubmit(e), signal);
        window.addEventListener('riders:changed', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        this._offLocale = null;
        this.innerHTML = '';
    }

    say(text, level = 'good') {
        this.flash = text;
        this.flashLevel = level;
        this.render();
    }

    render() {
        const list = riders.list();
        this.innerHTML = `
            <p class="rm--flash flash" role="status" data-level="${esc(this.flashLevel)}" ${this.flash ? '' : 'hidden'}>${esc(this.flash)}</p>
            <ul class="rm--list list-reset">
                ${list.map(r => `
                <li class="rm--row list-row${r.current ? ' is-current' : ''}">
                    <button type="button" class="rm--avatar rm--avatar-btn" data-act="pick-avatar" data-id="${esc(r.id)}" title="${esc(t('rider.changePhoto'))}" aria-label="${esc(t('rider.changePhoto'))} ${esc(r.name)}">${avatarMarkup(r)}</button>
                    <span class="rm--who">
                        <b>${esc(r.name)}</b>
                    </span>
                    <span class="rm--actions">
                        ${r.current ? `<span class="rm--tag badge">${esc(t('rider.active'))}</span>` :
                          `<button type="button" class="btn rm--btn" data-act="switch" data-id="${esc(r.id)}">${esc(t('rider.switch'))}</button>`}
                        <button type="button" class="btn rm--btn rm--quiet btn--quiet" data-act="rename" data-id="${esc(r.id)}">${esc(t('rider.rename'))}</button>
                        ${!r.current && r.id !== riders.DEFAULT_ID ?
                          `<button type="button" class="btn rm--btn rm--quiet rm--danger btn--quiet btn--danger" data-act="remove" data-id="${esc(r.id)}">${esc(t('common.remove'))}</button>` : ''}
                    </span>
                </li>`).join('')}
            </ul>
            <form class="rm--form stack rm--inline" data-form="add-rider">
                <label class="field">${esc(t('rider.newAthlete'))} <input class="input" name="name" maxlength="40" placeholder="${esc(t('common.name'))}" required></label>
                <button type="submit" class="btn rm--btn rm--primary btn--primary">${esc(t('rider.addAthlete'))}</button>
            </form>
            <p class="rm--note">${esc(t('rider.switchReloadNote'))}</p>`;
    }

    // two-step confirmation for destructive buttons
    confirmed(btn, label = t('common.tapAgainConfirm')) {
        if(btn.dataset.armed === '1') return true;
        btn.dataset.armed = '1';
        btn.dataset.label = btn.textContent;
        btn.textContent = label;
        setTimeout(() => {
            if(btn.isConnected) { btn.dataset.armed = ''; btn.textContent = btn.dataset.label; }
        }, 4000);
        return false;
    }

    async onClick(e) {
        /** @type {HTMLElement|null} */
        const b = /** @type {Element} */ (e.target).closest('[data-act]');
        if(!b) return;
        const id = b.dataset.id ?? '';
        try {
            switch(b.dataset.act) {
            case 'switch':
                riders.switchTo(id);
                break;
            case 'pick-avatar':
                pickAvatar(id, (msg, level) => this.say(msg, level));
                break;
            case 'rename': {
                const row = b.closest('.rm--row');
                const r = riders.find(id);
                row.querySelector('.rm--who').innerHTML =
                    `<form class="rm--inline" data-form="rename" data-id="${esc(id)}"><input class="input" name="name" maxlength="40" value="${esc(r.name)}" aria-label="${esc(t('riders.nameAria'))}" required><button type="submit" class="btn rm--btn">${esc(t('common.save'))}</button></form>`;
                row.querySelector('input').focus();
                break;
            }
            case 'remove':
                if(!this.confirmed(b, t('riders.deleteData'))) return;
                await riders.remove(id);
                this.say(t('riders.removed'));
                break;
            }
        } catch(err) {
            this.say(err.message, 'warn');
        }
    }

    onSubmit(e) {
        /** @type {HTMLFormElement|null} */
        const form = /** @type {Element} */ (e.target).closest('form[data-form]');
        if(!form) return;
        e.preventDefault();
        const data = Object.fromEntries(new FormData(form).entries());
        try {
            if(form.dataset.form === 'add-rider') {
                const r = riders.add(data.name);
                this.say(`${r.name} added. Switch to them to set their FTP and sensors.`);
            }
            if(form.dataset.form === 'rename') {
                riders.rename(form.dataset.id, data.name);
                this.render();
            }
        } catch(err) {
            this.say(String(err.message ?? err), 'warn');
        }
    }
}

customElements.define('athletes-panel', AthletesPanel);

export { AthletesPanel };
