/*
 * Local-first i18n module for DAFT.fit (en, fr, nl).
 * Zero external dependencies; persists locale in localStorage and updates
 * [data-i18n] / [data-i18n-aria] DOM nodes and registered listeners immediately.
 */

import { en } from './locales/en.js';
import { fr } from './locales/fr.js';
import { nl } from './locales/nl.js';

export const STORAGE_KEY = 'daft:locale';
export const DEFAULT_LOCALE = 'en';
export const SUPPORTED_LOCALES = Object.freeze(['en', 'fr', 'nl']);
export const LOCALE_LABELS = Object.freeze({
    en: 'English',
    fr: 'Français',
    nl: 'Nederlands',
});

const DICTIONARIES = Object.freeze({ en, fr, nl });

// the stored language from the start: elements drawn while the modules load use it too
let currentLocale = readStoredLocale();
const listeners = new Set();

export function normalizeLocale(input) {
    if (typeof input !== 'string') return DEFAULT_LOCALE;
    const base = input.trim().toLowerCase().split(/[-_]/)[0];
    return SUPPORTED_LOCALES.includes(base) ? base : DEFAULT_LOCALE;
}

function readStoredLocale() {
    try {
        const stored = globalThis.localStorage?.getItem(STORAGE_KEY);
        return stored ? normalizeLocale(stored) : DEFAULT_LOCALE;
    } catch {
        return DEFAULT_LOCALE;
    }
}

function writeStoredLocale(locale) {
    try {
        globalThis.localStorage?.setItem(STORAGE_KEY, locale);
    } catch {
        // Ignore storage errors in restricted environments
    }
}

export function getLocale() {
    return currentLocale;
}

// the locale for dates and numbers: French and Dutch dates in those languages;
// English keeps the device's own format (undefined)
export function dateLocale(locale = currentLocale) {
    return {fr: 'fr-FR', nl: 'nl-NL'}[locale];
}

export function t(key, params = undefined, locale = currentLocale) {
    const lang = normalizeLocale(locale);
    const dict = DICTIONARIES[lang] ?? DICTIONARIES[DEFAULT_LOCALE];
    const template = Object.prototype.hasOwnProperty.call(dict, key)
        ? dict[key]
        : (Object.prototype.hasOwnProperty.call(DICTIONARIES[DEFAULT_LOCALE], key)
            ? DICTIONARIES[DEFAULT_LOCALE][key]
            : key);

    if (!params) return template;
    // a value that ends a sentence itself ("5 janv.") takes the template's full stop
    return template.replace(/\{(\w+)\}(\.?)/g, (match, name, stop) => {
        if (!Object.prototype.hasOwnProperty.call(params, name)) return match;
        const value = String(params[name]);
        return stop && value.endsWith('.') ? value : value + stop;
    });
}

export function applyTranslations(root = globalThis.document) {
    if (!root?.querySelectorAll) return;
    for (const el of root.querySelectorAll('[data-i18n]')) {
        const key = el.getAttribute('data-i18n');
        if (key) el.textContent = t(key);
    }
    for (const el of root.querySelectorAll('[data-i18n-aria]')) {
        const key = el.getAttribute('data-i18n-aria');
        if (key) el.setAttribute('aria-label', t(key));
    }
    for (const el of root.querySelectorAll('[data-i18n-title]')) {
        const key = el.getAttribute('data-i18n-title');
        if (key) el.setAttribute('title', t(key));
    }
    for (const el of root.querySelectorAll('[data-i18n-placeholder]')) {
        const key = el.getAttribute('data-i18n-placeholder');
        if (key) el.setAttribute('placeholder', t(key));
    }
}

export const applyDomTranslations = applyTranslations;

export function onLocaleChange(fn) {
    listeners.add(fn);
    return () => listeners.delete(fn);
}

export function setLocale(locale, { persist = true } = {}) {
    const next = normalizeLocale(locale);
    const changed = next !== currentLocale;
    currentLocale = next;

    if (persist) writeStoredLocale(next);
    if (globalThis.document?.documentElement) {
        globalThis.document.documentElement.lang = next;
    }
    applyTranslations(globalThis.document);

    if (changed) {
        for (const fn of listeners) {
            try { fn(next); } catch { /* isolate listener errors */ }
        }
    }
    return next;
}

export function initI18n() {
    const prev = currentLocale;
    const restored = readStoredLocale();
    currentLocale = restored;
    if (globalThis.document?.documentElement) {
        globalThis.document.documentElement.lang = restored;
    }
    applyTranslations(globalThis.document);
    if (restored !== prev) {
        for (const fn of listeners) {
            try { fn(restored); } catch { /* isolate listener errors */ }
        }
    }
    return restored;
}
