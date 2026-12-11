/**
 * @jest-environment jsdom
 */
import { xf } from '../src/functions.js';
import { barMode } from '../src/views/app-bar.js';

describe('app bar mode', () => {
    test('riding while started or paused', () => {
        expect(barMode('started')).toBe('riding');
        expect(barMode('paused')).toBe('riding');
    });

    test('idle otherwise', () => {
        for(const s of ['stopped', 'done', undefined, '']) expect(barMode(s)).toBe('idle');
    });
});

describe('<app-bar> adaptive shell & active session mini-bar', () => {
    afterEach(() => {
        document.body.innerHTML = '';
        document.body.removeAttribute('data-shell-page');
        document.body.removeAttribute('data-shell-mode');
    });

    test('syncs page/mode to body, shows live session summary away from Ride, and returns to Ride', () => {
        const pages = [];
        const ac = new AbortController();
        xf.sub('ui:page-set', p => pages.push(p), {signal: ac.signal});

        document.body.innerHTML = `
            <app-bar class="app-bar" data-mode="idle" data-page="home">
                <div class="app-bar__dock">
                    <div class="app-bar__live" data-bar-live hidden></div>
                    <button type="button" data-bar-return hidden>Ride view</button>
                </div>
                <button type="button" class="app-bar__menu" aria-expanded="false"></button>
                <nav class="app-bar__tabs"></nav>
            </app-bar>`;
        const bar = document.querySelector('app-bar');
        const live = bar.querySelector('[data-bar-live]');
        const ret = bar.querySelector('[data-bar-return]');

        expect(document.body.getAttribute('data-shell-page')).toBe('home');
        expect(document.body.getAttribute('data-shell-mode')).toBe('idle');
        expect(live.hidden).toBe(true);

        xf.dispatch('db:watchStatus', {watchStatus: 'started'});
        xf.dispatch('db:power1s', {power1s: 245});
        xf.dispatch('db:heartRate', {heartRate: 152});
        xf.dispatch('db:elapsed', {elapsed: 754});
        expect(live.hidden).toBe(true); // still on Ride page

        xf.dispatch('db:page', {page: 'training'});
        expect(bar.dataset.page).toBe('training');
        expect(document.body.getAttribute('data-shell-page')).toBe('training');
        expect(document.body.getAttribute('data-shell-mode')).toBe('riding');
        expect(live.hidden).toBe(false);
        expect(ret.hidden).toBe(false);
        expect(live.textContent).toBe('245 W · 152 bpm · 12:34');

        ret.click();
        expect(pages).toContain('home');
        ac.abort();
    });
});

describe('the ride controls on the Ride page', () => {
    beforeEach(() => jest.useFakeTimers());
    afterEach(() => {
        jest.useRealTimers();
        document.body.innerHTML = '';
    });
    const mount = (page = 'home') => {
        document.body.innerHTML = `
            <app-bar class="app-bar" data-mode="idle" data-page="${page}">
                <div class="app-bar__dock">
                    <div class="app-bar__controls"><div id="watch-start" tabindex="0"></div><div id="watch-stop" tabindex="0"></div></div>
                </div>
                <nav class="app-bar__tabs"></nav>
            </app-bar>`;
        return document.querySelector('app-bar');
    };

    test('shown, away after a moment, back at a touch', () => {
        const bar = mount();
        expect(bar.dataset.controls).toBe('shown');
        jest.advanceTimersByTime(1900);
        expect(bar.dataset.controls).toBe('shown');
        jest.advanceTimersByTime(200);
        expect(bar.dataset.controls).toBe('away');
        document.body.dispatchEvent(new Event('pointerdown', {bubbles: true}));
        expect(bar.dataset.controls).toBe('shown');
        jest.advanceTimersByTime(2100);
        expect(bar.dataset.controls).toBe('away');
    });

    test('stay while in use or while End waits for its second tap; elsewhere they stay put', () => {
        const bar = mount();
        bar.querySelector('#watch-stop').setAttribute('data-armed', '1');
        jest.advanceTimersByTime(5000);
        expect(bar.dataset.controls).toBe('shown');
        bar.querySelector('#watch-stop').removeAttribute('data-armed');
        bar.querySelector('#watch-start').focus();
        jest.advanceTimersByTime(5000);
        expect(bar.dataset.controls).toBe('shown');
        document.body.innerHTML = '';
        const other = mount('settings');
        jest.advanceTimersByTime(5000);
        expect(other.dataset.controls).toBe('shown');
    });
});
