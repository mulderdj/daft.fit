/**
 * @jest-environment jsdom
 */
// Settings > Sports: cycling, running or both; the page is marked so the other sport's UI hides.
import { setLocale } from '../../src/i18n/index.js';
import { sportsChoice, allowsSport, offeredSports } from '../../src/sports-choice.js';
import { xf } from '../../src/functions.js';
import '../../src/views/sports-select.js';

beforeEach(() => { localStorage.clear(); document.body.innerHTML = ''; setLocale('en'); });

test('both by default; choosing one marks the page, limits the sports offered, and tells the app', () => {
    expect(sportsChoice()).toBe('both');
    expect(offeredSports()).toEqual(['cycling', 'running']);
    const el = document.createElement('sports-select');
    document.body.append(el);
    const select = el.querySelector('select');
    expect([...select.options].map(o => o.textContent)).toEqual(['Cycling and running', 'Cycling only', 'Running only']);
    const heard = jest.fn();
    xf.sub('sports:changed', heard);
    select.value = 'running';
    select.dispatchEvent(new Event('change', {bubbles: true}));
    expect(sportsChoice()).toBe('running');
    expect(document.documentElement.dataset.sports).toBe('running');
    expect(allowsSport('cycling')).toBe(false);
    expect(offeredSports(['cycling', 'running', 'multisport'])).toEqual(['running']);
    expect(heard).toHaveBeenCalledWith('running');
});

test('fr and nl have every label', () => {
    for(const lang of ['fr', 'nl']) {
        setLocale(lang);
        const el = document.createElement('sports-select');
        document.body.append(el);
        expect(el.textContent).not.toMatch(/settings\.sports/);
    }
});
