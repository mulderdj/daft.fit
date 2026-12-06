/*
 * <language-select> — Light-DOM language selector for Settings -> Appearance.
 * Uses @daft/ui .df-field / .df-field__input primitives and syncs live with src/i18n.
 */

import { SUPPORTED_LOCALES, LOCALE_LABELS, getLocale, setLocale, onLocaleChange, t } from '../i18n/index.js';

class LanguageSelect extends HTMLElement {
    constructor() {
        super();
        this._built = false;
        this._select = null;
        this._unsub = null;
        this._onChange = () => {
            if (this._select) setLocale(this._select.value);
        };
    }

    connectedCallback() {
        this.classList.add('df-field');
        this._ensureDom();
        this._sync();
        this._select.removeEventListener('change', this._onChange);
        this._select.addEventListener('change', this._onChange);
        this._unsub?.();
        this._unsub = onLocaleChange(() => this._sync());
    }

    disconnectedCallback() {
        this._select?.removeEventListener('change', this._onChange);
        if (this._unsub) {
            this._unsub();
            this._unsub = null;
        }
    }

    _ensureDom() {
        if (this._built && this._select?.isConnected) return;
        this._built = true;

        let select = this.querySelector('select');
        if (!select) {
            select = document.createElement('select');
            this.replaceChildren(select);
        }
        select.className = 'df-field__input input language-select__input';
        select.id = 'language-select-input';

        const existingValues = Array.from(select.options).map(o => o.value);
        const matches = existingValues.length === SUPPORTED_LOCALES.length &&
            SUPPORTED_LOCALES.every((code, i) => existingValues[i] === code);
        if (!matches) {
            select.replaceChildren();
            for (const code of SUPPORTED_LOCALES) {
                const opt = document.createElement('option');
                opt.value = code;
                opt.textContent = LOCALE_LABELS[code] ?? code;
                select.append(opt);
            }
        }

        this._select = select;
    }

    _sync() {
        if (!this._select) return;
        const active = getLocale();
        if (this._select.value !== active) this._select.value = active;
        this._select.setAttribute('aria-label', t('settings.language'));
    }
}

if (!customElements.get('language-select')) {
    customElements.define('language-select', LanguageSelect);
}

export { LanguageSelect };
