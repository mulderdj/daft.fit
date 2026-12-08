/**
 * @jest-environment jsdom
 */
import { startDaftPickers } from '../../src/views/daft-picker.js';
import { setLocale } from '../../src/i18n/index.js';

beforeAll(() => {
    HTMLDialogElement.prototype.showModal ??= function() { this.open = true; };
    HTMLDialogElement.prototype.close ??= function() { this.open = false; };
    startDaftPickers(document);
});

beforeEach(() => {
    setLocale('en');
    document.body.innerHTML = '';
});

const picker = () => document.querySelector('#dialog--picker');
const click = el => el.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true}));
const key = (el, k, init = {}) => el.dispatchEvent(new KeyboardEvent('keydown', {key: k, bubbles: true, cancelable: true, ...init}));

describe('dropdowns open the DAFT option sheet', () => {
    const setup = () => {
        document.body.innerHTML = `<label>Type <select name="type"><option value="road">Road</option><option value="gravel" selected>Gravel</option><option value="tt" disabled>TT</option></select></label>`;
        const sel = document.querySelector('select');
        const changes = [];
        sel.addEventListener('change', () => changes.push(sel.value));
        return {sel, changes};
    };

    test('a tap shows every option, the current one marked, under the field\'s label', () => {
        const {sel} = setup();
        const ev = new MouseEvent('click', {bubbles: true, cancelable: true});
        sel.dispatchEvent(ev);
        expect(ev.defaultPrevented).toBe(true);
        const d = picker();
        expect(d.open).toBe(true);
        expect(d.querySelector('#picker-title').textContent).toBe('Type');
        const rows = [...d.querySelectorAll('[role="option"]')];
        expect(rows.map(r => r.textContent.trim())).toEqual(['Road', 'Gravel', 'TT']);
        expect(rows[1].getAttribute('aria-selected')).toBe('true');
        expect(rows[2].getAttribute('aria-disabled')).toBe('true');
        expect(document.activeElement.getAttribute('role')).toBe('listbox');
        expect(document.activeElement.getAttribute('aria-activedescendant')).toBe(rows[1].id);
    });

    test('picking sets the value, fires change once, closes and returns focus', () => {
        const {sel, changes} = setup();
        click(sel);
        click(picker().querySelector('[data-i="0"]'));
        expect(sel.value).toBe('road');
        expect(changes).toEqual(['road']);
        expect(picker()).toBeNull();
        expect(document.activeElement).toBe(sel);
    });

    test('a disabled option and the current one change nothing; Cancel closes', () => {
        const {sel, changes} = setup();
        click(sel);
        click(picker().querySelector('[data-i="2"]'));
        expect(picker()).not.toBeNull();
        click(picker().querySelector('[data-i="1"]'));
        expect(changes).toEqual([]);
        click(sel);
        click(picker().querySelector('[data-picker="cancel"]'));
        expect(picker()).toBeNull();
        expect(sel.value).toBe('gravel');
    });

    test('keyboard: Enter opens, arrows move, Enter picks; plain arrows on the field stay native', () => {
        const {sel, changes} = setup();
        const arrow = new KeyboardEvent('keydown', {key: 'ArrowDown', bubbles: true, cancelable: true});
        sel.dispatchEvent(arrow);
        expect(arrow.defaultPrevented).toBe(false);
        expect(picker()).toBeNull();
        key(sel, 'Enter');
        const list = picker().querySelector('[role="listbox"]');
        key(list, 'ArrowUp');
        expect(document.activeElement.textContent.trim()).toBe('Road');
        key(list, 'Enter');
        expect(changes).toEqual(['road']);
    });

    test('Escape (the dialog\'s cancel) closes without a change', () => {
        const {sel, changes} = setup();
        click(sel);
        picker().dispatchEvent(new Event('cancel', {cancelable: true}));
        expect(picker()).toBeNull();
        expect(changes).toEqual([]);
    });

    test('multiple, disabled and data-native-picker selects are left alone', () => {
        document.body.innerHTML = `<select multiple><option>a</option></select><select disabled><option>b</option></select><select data-native-picker><option>c</option></select>`;
        for(const s of document.querySelectorAll('select')) click(s);
        expect(picker()).toBeNull();
    });

    test('optgroups show as headings', () => {
        document.body.innerHTML = `<select aria-label="Screen"><optgroup label="Ride"><option>One</option></optgroup><optgroup label="Run"><option>Two</option></optgroup></select>`;
        click(document.querySelector('select'));
        expect([...picker().querySelectorAll('.picker__group')].map(g => g.textContent)).toEqual(['Ride', 'Run']);
        expect(picker().querySelector('#picker-title').textContent).toBe('Screen');
    });
});

describe('date fields open the DAFT calendar', () => {
    const setup = (attrs = 'value="2026-12-08"') => {
        document.body.innerHTML = `<label>First ride <input type="date" ${attrs}></label>`;
        const input = document.querySelector('input');
        const changes = [];
        input.addEventListener('change', () => changes.push(input.value));
        return {input, changes};
    };

    test('the month grid starts on Monday, with the chosen day marked', () => {
        const {input} = setup();
        click(input);
        const d = picker();
        expect(d.querySelector('#picker-title').textContent).toBe('First ride');
        // December 2026 starts on a Tuesday: one blank cell before the 1st
        const cells = [...d.querySelectorAll('.picker__days > span')];
        expect(cells[0].querySelector('button')).toBeNull();
        expect(cells[1].querySelector('button').dataset.day).toBe('2026-12-01');
        expect(d.querySelectorAll('[data-day]').length).toBe(31);
        expect(d.querySelector('.is-on').dataset.day).toBe('2026-12-08');
        expect(document.activeElement.dataset.day).toBe('2026-12-08');
    });

    test('tapping a day sets the value and fires change; Clear empties a non-required field', () => {
        const {input, changes} = setup();
        click(input);
        click(picker().querySelector('[data-day="2026-12-03"]'));
        expect(input.value).toBe('2026-12-03');
        click(input);
        click(picker().querySelector('[data-picker="clear"]'));
        expect(changes).toEqual(['2026-12-03', '']);
    });

    test('a required field has no Clear; days past max are disabled and the next month is blocked', () => {
        const {input} = setup('value="2026-12-08" max="2026-12-08" required');
        click(input);
        const d = picker();
        expect(d.querySelector('[data-picker="clear"]')).toBeNull();
        expect(d.querySelector('[data-day="2026-12-09"]').disabled).toBe(true);
        expect(d.querySelector('[data-nav="1"]').disabled).toBe(true);
        click(d.querySelector('[data-day="2026-12-09"]'));
        expect(input.value).toBe('2026-12-08');
    });

    test('months and years can be browsed', () => {
        const {input, changes} = setup();
        click(input);
        click(picker().querySelector('[data-nav="-1"]'));
        expect(picker().querySelector('.picker__month').textContent).toMatch(/November 2026/);
        click(picker().querySelector('[data-nav="years"]'));
        click(picker().querySelector('[data-year="2019"]'));
        expect(picker().querySelector('.picker__month').textContent).toMatch(/2019/);
        click(picker().querySelector('[data-day="2019-11-08"]'));
        expect(changes).toEqual(['2019-11-08']);
    });

    test('keyboard: arrows move by day and week, PageDown by month, across month ends', () => {
        const {input} = setup('value="2026-12-30"');
        click(input);
        key(document.activeElement, 'ArrowDown');
        expect(document.activeElement.dataset.day).toBe('2027-01-06');
        key(document.activeElement, 'ArrowLeft');
        expect(document.activeElement.dataset.day).toBe('2027-01-05');
        key(document.activeElement, 'Home');
        expect(document.activeElement.dataset.day).toBe('2027-01-04');
        key(document.activeElement, 'PageUp');
        expect(document.activeElement.dataset.day).toBe('2026-12-04');
    });

    test('French and Dutch: weekday and month names in the language, still Monday first', () => {
        for(const [lang, first, month] of [['fr', /^l/i, /décembre 2026/i], ['nl', /^m/i, /december 2026/i]]) {
            setLocale(lang);
            const {input} = setup();
            click(input);
            const d = picker();
            expect(d.querySelector('.picker__wd').textContent).toMatch(first);
            expect(d.querySelector('.picker__month').textContent).toMatch(month);
            expect(d.querySelector('[data-picker="cancel"]').textContent).toBe(lang === 'fr' ? 'Annuler' : 'Annuleren');
            click(d.querySelector('[data-picker="cancel"]'));
        }
    });
});
