/**
 * @jest-environment jsdom
 */
//
// Holding Start opens the activity kind menu and doesn't start; a tap still
// starts; picking a kind changes it and the badge on Start shows it; nothing
// opens once the activity has started.
//
import { jest } from '@jest/globals';
jest.mock('../../src/live-share.js', () => ({liveChoices: () => ({sending: null, circles: [], zones: 1}), startLive: () => null, stopLive: () => {}}));
import { xf } from '../../src/functions.js';
import { db } from '../../src/db.js';
import '../../src/views/activity-kind-select.js';
import { HOLD_MS } from '../../src/views/activity-kind-select.js';

function mount() {
    document.body.innerHTML = `
        <div id="watch-start" role="button" tabindex="0"><span data-kind-badge></span></div>
        <activity-kind-select></activity-kind-select>`;
    const start = /** @type {HTMLElement} */ (document.querySelector('#watch-start'));
    const menu = /** @type {HTMLElement} */ (document.querySelector('.kind-menu'));
    const starts = jest.fn();
    start.addEventListener('click', starts);
    return { start, menu, starts };
}

const press = (el, type) => el.dispatchEvent(new MouseEvent(type, { bubbles: true, button: 0, clientX: 10, clientY: 10 }));

beforeEach(() => { jest.useFakeTimers(); db.watchStatus = 'stopped'; xf.dispatch('db:watchStatus', {watchStatus: 'stopped'}); setKind('ride-indoor'); });
afterEach(() => { document.body.innerHTML = ''; jest.useRealTimers(); });
function setKind(k) { xf.dispatch('activityKind', k); }

test('a tap starts, without a menu', () => {
    const { start, menu, starts } = mount();
    press(start, 'pointerdown');
    jest.advanceTimersByTime(100);
    press(start, 'pointerup');
    start.click();
    expect(starts).toHaveBeenCalledTimes(1);
    expect(menu.hidden).toBe(true);
});

test('a hold opens the menu and the click that ends it does not start', () => {
    const { start, menu, starts } = mount();
    press(start, 'pointerdown');
    jest.advanceTimersByTime(HOLD_MS + 10);
    expect(menu.hidden).toBe(false);
    press(start, 'pointerup');
    start.click();
    expect(starts).not.toHaveBeenCalled();
    expect([...menu.querySelectorAll('[data-kind]')].map((b) => b.dataset.kind)).toEqual(['ride-indoor', 'ride-outdoor', 'run-indoor', 'run-outdoor']);
    expect(menu.querySelector('[aria-checked="true"]').dataset.kind).toBe('ride-indoor');
});

test('picking a kind changes it, closes the menu and the badge shows it', () => {
    const { start, menu } = mount();
    start.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true }));
    expect(menu.hidden).toBe(false);
    menu.querySelector('[data-kind="run-outdoor"]').click();
    expect(db.activityKind).toBe('run-outdoor');
    expect(menu.hidden).toBe(true);
    expect(start.querySelector('[data-kind-badge]').dataset.kind).toBe('run-outdoor');
    expect(start.querySelector('[data-kind-badge] use').getAttribute('href')).toBe('#icon-directions_run');
});

test('Escape closes; nothing opens while the activity runs', () => {
    const { start, menu } = mount();
    start.dispatchEvent(new KeyboardEvent('keydown', { key: 'ContextMenu', bubbles: true }));
    expect(menu.hidden).toBe(false);
    menu.querySelector('[data-kind]').dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(menu.hidden).toBe(true);
    db.watchStatus = 'started'; xf.dispatch('db:watchStatus', {watchStatus: 'started'});
    press(start, 'pointerdown');
    jest.advanceTimersByTime(HOLD_MS + 10);
    expect(menu.hidden).toBe(true);
});
