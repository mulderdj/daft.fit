/**
 * @jest-environment jsdom
 */
import {
    t,
    getLocale,
    setLocale,
    initI18n,
    onLocaleChange,
    STORAGE_KEY,
    SUPPORTED_LOCALES,
} from '../src/i18n/index.js';
import { en } from '../src/i18n/locales/en.js';
import { fr } from '../src/i18n/locales/fr.js';
import { nl } from '../src/i18n/locales/nl.js';
import '../src/views/language-select.js';
import '../src/views/training/week-card.js';
import '../src/views/training/readiness-card.js';
import '../src/views/training/calendar.js';
import '../src/views/analysis/ride-cards.js';
import fs from 'node:fs';
import path from 'node:path';
import '../src/views/analysis/interval-table.js';
import '../src/views/partner-setting.js';
import '../src/views/training/hr-thresholds.js';
import { GLOSSARY, termKey, termFor } from '../src/views/glossary.js';

describe('i18n module and <language-select>', () => {
    beforeEach(() => {
        localStorage.clear();
        document.body.innerHTML = '';
        document.documentElement.lang = 'en';
        setLocale('en', { persist: false });
    });

    test('translates keys across en, fr, nl with interpolation and safe fallback', () => {
        expect(SUPPORTED_LOCALES).toEqual(['en', 'fr', 'nl']);
        expect(t('nav.settings')).toBe('Settings');
        expect(t('feed.showMore', { count: 5 })).toBe('Show more (5 older)');

        setLocale('fr');
        expect(t('nav.settings')).toBe('Réglages');
        expect(t('feed.showMore', { count: 5 })).toBe('Afficher plus (5 plus anciennes)');

        setLocale('nl');
        expect(t('nav.settings')).toBe('Instellingen');
        expect(t('feed.showMore', { count: 5 })).toBe('Meer tonen (5 oudere)');

        // Unknown key falls back to the key string itself
        expect(t('unknown.key')).toBe('unknown.key');
        // Unsupported locale falls back to en
        expect(t('nav.settings', undefined, 'de')).toBe('Settings');
    });

    test('setLocale persists to localStorage, updates <html lang>, DOM [data-i18n], and notifies listeners', () => {
        document.body.innerHTML = `
            <span data-i18n="nav.ride">Ride</span>
            <nav data-i18n-aria="nav.pages" aria-label="Pages"></nav>
        `;
        const seen = [];
        const unsub = onLocaleChange((loc) => seen.push(loc));

        setLocale('fr-FR');
        expect(getLocale()).toBe('fr');
        expect(localStorage.getItem(STORAGE_KEY)).toBe('fr');
        expect(document.documentElement.lang).toBe('fr');
        expect(document.querySelector('[data-i18n="nav.ride"]').textContent).toBe('Sortie');
        expect(document.querySelector('nav').getAttribute('aria-label')).toBe('Pages');
        expect(seen).toEqual(['fr']);

        setLocale('nl');
        expect(document.querySelector('[data-i18n="nav.ride"]').textContent).toBe('Rit');
        expect(document.querySelector('nav').getAttribute('aria-label')).toBe('Pagina\'s');
        expect(seen).toEqual(['fr', 'nl']);

        // initI18n restores persisted locale
        setLocale('en', { persist: false });
        expect(initI18n()).toBe('nl');
        expect(getLocale()).toBe('nl');
        unsub();
    });

    test('<language-select> updates locale on change and triggers live view re-renders', () => {
        document.body.innerHTML = `
            <span data-i18n="settings.language">Language</span>
            <language-select></language-select>
            <week-card></week-card>
        `;
        const selector = document.querySelector('language-select');
        expect(selector.shadowRoot).toBeNull();
        expect(selector.classList.contains('df-field')).toBe(true);

        const weekCard = document.querySelector('week-card');
        weekCard.data = { today: '2026-12-06', summaries: [], plan: [], ftp: 250 };
        expect(weekCard.querySelector('.card__title').textContent).toBe('This week');

        const select = selector.querySelector('select');
        expect(select.value).toBe('en');

        select.value = 'fr';
        select.dispatchEvent(new Event('change', { bubbles: true }));

        expect(getLocale()).toBe('fr');
        expect(document.querySelector('[data-i18n="settings.language"]').textContent).toBe('Langue');
        expect(weekCard.querySelector('.card__title').textContent).toBe('Cette semaine');

        // Programmatic setLocale keeps <select> synced
        setLocale('nl');
        expect(select.value).toBe('nl');
        expect(weekCard.querySelector('.card__title').textContent).toBe('Deze week');
    });

    test('en, fr, and nl dictionaries have complete key parity with non-empty strings', () => {
        const enKeys = Object.keys(en).sort();
        expect(Object.keys(fr).sort()).toEqual(enKeys);
        expect(Object.keys(nl).sort()).toEqual(enKeys);
        for (const key of enKeys) {
            expect(typeof en[key]).toBe('string');
            expect(en[key].trim().length).toBeGreaterThan(0);
            expect(fr[key].trim().length).toBeGreaterThan(0);
            expect(nl[key].trim().length).toBeGreaterThan(0);
        }
    });

    test('<readiness-card> and <training-calendar> re-render live on locale switch', () => {
        document.body.innerHTML = '<readiness-card></readiness-card><training-calendar layout="month"></training-calendar>';
        const rd = document.querySelector('readiness-card');
        const cal = document.querySelector('training-calendar');
        rd.data = { today: '2026-12-06', summaries: [], plan: [], wellness: [], ftp: 250 };
        cal.data = { today: '2026-12-06', summaries: [], plan: [] };

        expect(rd.querySelector('.card__title').textContent).toBe('Readiness');
        expect(cal.querySelector('[data-nav="today"]').textContent).toBe('Today');

        setLocale('fr');
        expect(rd.querySelector('.card__title').textContent).toBe('Disponibilité');
        expect(cal.querySelector('[data-nav="today"]').textContent).toBe('Aujourd\'hui');

        setLocale('nl');
        expect(rd.querySelector('.card__title').textContent).toBe('Herstelstatus');
        expect(cal.querySelector('[data-nav="today"]').textContent).toBe('Vandaag');
    });

    test('<ride-cards> and <interval-table> re-render live on locale switch', () => {
        document.body.innerHTML = '<ride-cards></ride-cards><interval-table></interval-table>';
        const rc = document.querySelector('ride-cards');
        const it = document.querySelector('interval-table');
        rc.data = {
            analysis: {
                decoupling: 3.2,
                ef: 1.45,
                avgHr: 148,
                bests: [{ seconds: 300, watts: 310, record: 'all' }],
            },
            ftp: 250,
        };
        it.data = {
            analysis: {
                hasPower: true,
                intervals: [],
                climbs: [],
            },
            ftp: 250,
        };

        expect(rc.querySelector('[data-card="endurance"] .card__title').textContent).toBe('Endurance');
        expect(rc.querySelector('.rc-record').textContent).toBe('Best ever');
        expect(it.querySelector('.card__title').textContent).toBe('Intervals');

        setLocale('fr');
        expect(rc.querySelector('[data-card="endurance"] .card__title').textContent).toBe('Endurance');
        expect(rc.querySelector('.rc-record').textContent).toBe('Record absolu');
        expect(it.querySelector('.card__title').textContent).toBe('Intervalles');

        setLocale('nl');
        expect(rc.querySelector('[data-card="endurance"] .card__title').textContent).toBe('Duurvermogen');
        expect(rc.querySelector('.rc-record').textContent).toBe('Beste ooit');
        expect(it.querySelector('.card__title').textContent).toBe('Intervallen');
    });

    test('<language-select> adopts static Settings select markup and syncs on initI18n()', () => {
        localStorage.setItem(STORAGE_KEY, 'fr');
        document.body.innerHTML = `
            <label for="language-select-input" data-i18n="settings.language">Language</label>
            <language-select class="option--value df-field">
                <select id="language-select-input" class="df-field__input input language-select__input" aria-label="Language">
                    <option value="en">English</option>
                    <option value="fr">Français</option>
                    <option value="nl">Nederlands</option>
                </select>
            </language-select>
        `;
        const select = document.querySelector('#language-select-input');
        expect(select).not.toBeNull();
        expect(select.options.length).toBe(3);

        // initI18n() restores persisted 'fr' and syncs already-connected <language-select>
        expect(initI18n()).toBe('fr');
        expect(select.value).toBe('fr');
        expect(document.querySelector('[data-i18n="settings.language"]').textContent).toBe('Langue');

        // User switches to nl via the adopted select
        select.value = 'nl';
        select.dispatchEvent(new Event('change', { bubbles: true }));
        expect(getLocale()).toBe('nl');
        expect(localStorage.getItem(STORAGE_KEY)).toBe('nl');
        expect(document.documentElement.lang).toBe('nl');
        expect(document.querySelector('[data-i18n="settings.language"]').textContent).toBe('Taal');
    });
});

describe('full-app i18n coverage & parity', () => {
    beforeEach(() => {
        localStorage.clear();
        document.body.innerHTML = '';
        document.documentElement.lang = 'en';
        setLocale('en', { persist: false });
    });

    test('all interpolation {param} placeholders match across en, fr, and nl', () => {
        const paramsOf = (str) => [...str.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();
        for (const key of Object.keys(en)) {
            expect(paramsOf(fr[key])).toEqual(paramsOf(en[key]));
            expect(paramsOf(nl[key])).toEqual(paramsOf(en[key]));
        }
    });

    test('every data-i18n* attribute in src/index.html resolves to a defined key in en, fr, and nl', () => {
        const html = fs.readFileSync(path.join(process.cwd(), 'src/index.html'), 'utf8');
        const matches = [...html.matchAll(/data-i18n(?:-(?:aria|title|placeholder))?="([^"]+)"/g)];
        expect(matches.length).toBeGreaterThan(100);
        for (const [, key] of matches) {
            expect(Object.prototype.hasOwnProperty.call(en, key)).toBe(true);
            expect(Object.prototype.hasOwnProperty.call(fr, key)).toBe(true);
            expect(Object.prototype.hasOwnProperty.call(nl, key)).toBe(true);
        }
    });

    test('every literal t() key and data-i18n* attribute in src/views exists in en, fr and nl', () => {
        const files = fs.readdirSync(path.join(process.cwd(), 'src/views'), { recursive: true })
            .filter((f) => String(f).endsWith('.js'))
            .map((f) => path.join(process.cwd(), 'src/views', String(f)));
        const missing = [];
        let found = 0;
        for (const file of files) {
            const src = fs.readFileSync(file, 'utf8');
            const keys = [
                ...[...src.matchAll(/\bt\(\s*'([\w.-]+)'/g)].map((m) => m[1]),
                ...[...src.matchAll(/data-i18n(?:-(?:aria|title|placeholder))?="([\w.-]+)"/g)].map((m) => m[1]),
                ...[...src.matchAll(/dataset\.i18n\s*=\s*'([\w.-]+)'/g)].map((m) => m[1]),
            ];
            for (const key of keys) {
                found += 1;
                for (const [lang, dict] of [['en', en], ['fr', fr], ['nl', nl]]) {
                    if (!Object.prototype.hasOwnProperty.call(dict, key)) missing.push(`${lang} ${key} (${path.relative(process.cwd(), file)})`);
                }
            }
        }
        expect(found).toBeGreaterThan(500);
        expect(missing).toEqual([]);
    });

    test('term tips read the locale: every glossary entry has a title and text in en, fr and nl', () => {
        for (const key of Object.keys(GLOSSARY)) {
            for (const dict of [en, fr, nl]) {
                expect(dict[`term.${key}.title`]?.length).toBeGreaterThan(1);
                expect(dict[`term.${key}.text`]?.length).toBeGreaterThan(20);
            }
        }
        setLocale('nl', { persist: false });
        expect(termKey('Conditie')).toBe('fitness');
        expect(termFor('fitness').title).toBe('Conditie · CTL');
        setLocale('fr', { persist: false });
        expect(termKey('Forme')).toBe('form');
        expect(termFor('powerMatch').text).toMatch(/ERG/);
        setLocale('en', { persist: false });
        expect(termKey('Form')).toBe('form');
    });

    test('setLocale translates data-i18n-title and data-i18n-placeholder attributes', () => {
        document.body.innerHTML = `
            <button data-i18n-title="ride.startRide" title="Start ride"></button>
            <input data-i18n-placeholder="workouts.searchPlaceholder" placeholder="Search workouts…">
        `;
        setLocale('fr');
        expect(document.querySelector('button').getAttribute('title')).toBe('Démarrer la sortie');
        expect(document.querySelector('input').getAttribute('placeholder')).toBe('Rechercher une séance…');
        setLocale('nl');
        expect(document.querySelector('button').getAttribute('title')).toBe('Rit starten');
        expect(document.querySelector('input').getAttribute('placeholder')).toBe('Trainingen zoeken…');
    });

    test('<partner-setting> and <hr-thresholds> update live on locale switch', () => {
        document.body.innerHTML = '<partner-setting></partner-setting><hr-thresholds></hr-thresholds>';
        const ps = document.querySelector('partner-setting');
        const hr = document.querySelector('hr-thresholds');
        expect(ps.querySelector('option[value="best"]').textContent).toBe('Your best');
        expect(hr.querySelector('.hr-thresholds__save').textContent).toBe('Save thresholds');

        setLocale('fr');
        expect(ps.querySelector('option[value="best"]').textContent).toBe('Votre record');
        expect(hr.querySelector('.hr-thresholds__save').textContent).toBe('Enregistrer les seuils');

        setLocale('nl');
        expect(ps.querySelector('option[value="best"]').textContent).toBe('Je beste');
        expect(hr.querySelector('.hr-thresholds__save').textContent).toBe('Drempels opslaan');
    });
});

