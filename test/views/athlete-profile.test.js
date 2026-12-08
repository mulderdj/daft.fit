/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { xf } from '../../src/functions.js';
import '../../src/views/training/hr-thresholds.js';
import '../../src/views/athlete-profile.js';
import '../../src/views/athletes-panel.js';
import '../../src/views/rider-menu.js';
import { riders } from '../../src/riders.js';

describe('You > Profile & thresholds', () => {
    beforeEach(() => {
        localStorage.clear();
        xf.dispatch('db:ftp', {ftp: 250});
        xf.dispatch('db:weight', {weight: 75});
        xf.dispatch('db:measurement', {measurement: 'metric'});
    });

    afterEach(() => {
        jest.restoreAllMocks();
        document.body.innerHTML = '';
    });

    test('shows the photo card, FTP and weight, and the thresholds', () => {
        document.body.innerHTML = '<athlete-profile></athlete-profile>';
        const el = document.querySelector('athlete-profile');
        expect(el.querySelector('.rm--card .rm--avatar-btn')).not.toBeNull();
        expect(el.querySelector('form[data-form="metrics"]')).not.toBeNull();
        expect(el.querySelector('hr-thresholds')).not.toBeNull();
        expect(el.querySelector('[data-form="add-rider"]')).toBeNull();
    });

    test('the photo pill opens You, with no dialog', () => {
        document.body.innerHTML = '<rider-menu></rider-menu>';
        const pages = [];
        const ac = new AbortController();
        xf.sub('ui:page-set', p => pages.push(p), {signal: ac.signal});
        document.querySelector('.rm--pill').click();
        expect(pages).toEqual(['you']);
        expect(document.querySelector('rider-menu dialog')).toBeNull();
        ac.abort();
    });

    test('Athletes on this device lists the athletes and adds one', () => {
        document.body.innerHTML = '<athletes-panel></athletes-panel>';
        const el = document.querySelector('athletes-panel');
        expect(el.querySelectorAll('.rm--row')).toHaveLength(riders.list().length);
        const form = el.querySelector('form[data-form="add-rider"]');
        form.elements.name.value = 'Sam';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        expect(riders.list().some(r => r.name === 'Sam')).toBe(true);
        expect(el.querySelector('.rm--flash').hidden).toBe(false);
        expect(el.querySelectorAll('.rm--row')).toHaveLength(riders.list().length);
    });

    test('edits FTP and Weight in metric units, dispatches events, and shows Saved feedback', async () => {
        document.body.innerHTML = '<athlete-profile></athlete-profile>';
        const el = document.querySelector('athlete-profile');
        xf.dispatch('db:ftp', {ftp: 240});
        xf.dispatch('db:weight', {weight: 72});

        const ftps = [];
        const weights = [];
        const ac = new AbortController();
        xf.sub('ui:ftp-set', v => ftps.push(v), {signal: ac.signal});
        xf.sub('ui:weight-set', v => weights.push(v), {signal: ac.signal});

        const form = el.querySelector('form[data-form="metrics"]');
        expect(form.elements.ftp.value).toBe('240');
        expect(form.elements.weight.value).toBe('72');
        expect(form.textContent).toContain('(kg)');

        form.elements.ftp.value = '275';
        form.elements.weight.value = '70';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));

        expect(ftps).toEqual([275]);
        expect(weights).toEqual([70]);
        expect(el.querySelector('.rm--metrics-status').textContent).toBe('Saved');

        ac.abort();
    });

    test('displays Weight in lb when measurement is imperial and converts back to kg on save', async () => {
        document.body.innerHTML = '<athlete-profile></athlete-profile>';
        const el = document.querySelector('athlete-profile');
        xf.dispatch('db:weight', {weight: 75});
        xf.dispatch('db:measurement', {measurement: 'imperial'});

        const weights = [];
        const ac = new AbortController();
        xf.sub('ui:weight-set', v => weights.push(v), {signal: ac.signal});

        const form = el.querySelector('form[data-form="metrics"]');
        expect(form.textContent).toContain('(lb)');
        expect(form.elements.weight.value).toBe(String(Math.round(2.20462 * 75)));

        form.elements.weight.value = '176';
        form.elements.weight.dispatchEvent(new Event('change', {bubbles: true}));

        expect(weights).toEqual([Math.round(0.453592 * 176)]);
        expect(el.querySelector('.rm--metrics-status').textContent).toBe('Saved');

        ac.abort();
    });
});
