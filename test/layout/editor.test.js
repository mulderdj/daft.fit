/**
 * @jest-environment jsdom
 */
import { editList, LayoutEditor, editLocked } from '../../src/views/layout-editor.js';

const SIZES = {power: ['small', 'wide', 'large'], hr: ['small', 'wide', 'large'], cad: ['small', 'wide', 'large'], chart: ['wide', 'large']};
const NAMES = {power: 'Power', hr: 'Heart Rate', cad: 'Cadence', chart: 'Live chart'};
const list = () => [{id: 'power', size: 'large'}, {id: 'hr', size: 'small'}, {id: 'cad', size: 'small'}, {id: 'chart', size: 'large'}];
const sizesOf = id => SIZES[id];

describe('list operations', () => {
    test('move', () => {
        expect(editList(list(), {move: [0, 2]}, sizesOf).map(t => t.id)).toEqual(['hr', 'cad', 'power', 'chart']);
        expect(editList(list(), {move: [3, 0]}, sizesOf).map(t => t.id)).toEqual(['chart', 'power', 'hr', 'cad']);
        expect(editList(list(), {move: [0, 9]}, sizesOf).map(t => t.id)).toEqual(['hr', 'cad', 'chart', 'power']);
    });
    test('size cycles through the tile\'s sizes', () => {
        expect(editList(list(), {size: 1}, sizesOf)[1].size).toBe('wide');
        expect(editList(list(), {size: 0}, sizesOf)[0].size).toBe('small');
        expect(editList(list(), {size: 3}, sizesOf)[3].size).toBe('wide');
    });
    test('hide and add', () => {
        expect(editList(list(), {hide: 1}, sizesOf).map(t => t.id)).toEqual(['power', 'cad', 'chart']);
        expect(editList(list().slice(0, 1), {add: {id: 'hr', size: 'small'}}, sizesOf)).toEqual([{id: 'power', size: 'large'}, {id: 'hr', size: 'small'}]);
        expect(editList(list(), {add: {id: 'hr', size: 'small'}}, sizesOf)).toHaveLength(4); // already there
    });
    test('the input list is left alone', () => {
        const l = list();
        editList(l, {move: [0, 2]}, sizesOf);
        expect(l[0].id).toBe('power');
    });
});

describe('editing is locked while riding', () => {
    test('watch running or paused, or a workout started', () => {
        expect(editLocked({watchStatus: 'stopped', workoutStatus: 'stopped'})).toBe(false);
        expect(editLocked({})).toBe(false);
        expect(editLocked({watchStatus: 'started'})).toBe(true);
        expect(editLocked({watchStatus: 'paused'})).toBe(true);
        expect(editLocked({workoutStatus: 'started'})).toBe(true);
    });
});

function setup(extra = {}) {
    const container = document.createElement('div');
    document.body.innerHTML = '';
    document.body.append(container);
    let current = list();
    const render = () => {
        container.innerHTML = current.map((t, i) => `<div data-tile="${t.id}" data-size="${t.size}"><span class="inner">${t.id}</span></div>`).join('');
        [...container.querySelectorAll('[data-tile]')].forEach((el, i) => {
            el.getBoundingClientRect = () => ({left: i * 100, right: i * 100 + 90, top: 0, bottom: 90, width: 90, height: 90});
        });
    };
    render();
    const changes = [], said = [];
    const editor = new LayoutEditor(container, {
        list: () => current,
        sizesOf, nameOf: id => NAMES[id],
        onChange: next => { changes.push(next); current = next; render(); editor.refresh(); },
        announce: text => said.push(text),
        ...extra,
    });
    editor.start();
    return {container, editor, changes, said, get current() { return current; }};
}

const pointer = (type, el, x, pointerType = 'mouse', pointerId = 1) => {
    const e = new MouseEvent(type, {bubbles: true, cancelable: true, clientX: x, clientY: 40, button: 0});
    Object.defineProperty(e, 'pointerType', {value: pointerType});
    Object.defineProperty(e, 'pointerId', {value: pointerId});
    el.dispatchEvent(e);
};

const tile = (t, id) => t.container.querySelector(`[data-tile="${id}"]`);
const box = () => document.querySelector('.le-inspector');

describe('the editor on the page', () => {
    test('tiles are clean: no handle or remove button; each tile is a focusable, named handle; stop gives the tile back', () => {
        const t = setup();
        expect(t.container.querySelectorAll('button')).toHaveLength(0);
        expect(t.container.querySelectorAll('[data-le-handle], [data-le-hide]')).toHaveLength(0);
        const hr = tile(t, 'hr');
        expect(hr.getAttribute('tabindex')).toBe('0');
        expect(hr.getAttribute('aria-label')).toBe('Move Heart Rate');
        expect(document.getElementById(hr.getAttribute('aria-describedby'))?.textContent).toMatch(/long-press/i);
        expect(t.container.classList.contains('is-editing')).toBe(true);
        t.editor.stop();
        expect(hr.hasAttribute('tabindex')).toBe(false);
        expect(hr.hasAttribute('aria-label')).toBe(false);
        expect(hr.hasAttribute('aria-describedby')).toBe(false);
        expect(t.container.classList.contains('is-editing')).toBe(false);
    });
    test('the context box holds the selected tile\'s name, size and Remove', () => {
        const t = setup();
        tile(t, 'hr').querySelector('.inner').click();
        expect(box().querySelector('.le-insp__title').textContent).toBe('Heart Rate');
        expect(box().querySelector('[data-le-size]').textContent).toMatch(/small/i);
        box().querySelector('[data-le-size]').click();
        expect(t.current[1].size).toBe('wide');
        tile(t, 'cad').click();
        box().querySelector('[data-le-hide]').click();
        expect(t.current.map(x => x.id)).toEqual(['power', 'hr', 'chart']);
        expect(t.said.at(-1)).toBe('Cadence removed');
        expect(t.editor.selectedId).toBe('chart');                    // the tile now in its place
        expect(document.activeElement).toBe(tile(t, 'chart'));
    });
    test('the context box sits below the tile, or above it when there is no room below', () => {
        const t = setup();
        const b = box();
        b.getBoundingClientRect = () => ({left: 0, top: 0, right: 120, bottom: 60, width: 120, height: 60});
        Object.defineProperty(window, 'innerHeight', {value: 400, configurable: true});
        tile(t, 'hr').click();
        expect(b.dataset.place).toBe('below');
        expect(b.style.top).toBe('98px');                             // the tile's bottom (90) + 8
        tile(t, 'cad').getBoundingClientRect = () => ({left: 200, right: 290, top: 300, bottom: 390, width: 90, height: 90});
        tile(t, 'cad').click();
        expect(b.dataset.place).toBe('above');
        expect(b.style.top).toBe('232px');                            // 300 - 8 - 60
        expect(b.style.left).toBe('185px');                           // centred on the tile
    });
    test('keys on a focused tile move, size and remove it, and say what happened', () => {
        const t = setup();
        const key = (id, k) => tile(t, id).dispatchEvent(new KeyboardEvent('keydown', {key: k, bubbles: true, cancelable: true}));
        key('hr', 'ArrowDown');
        expect(t.current.map(x => x.id)).toEqual(['power', 'cad', 'hr', 'chart']);
        expect(t.said.at(-1)).toBe('Heart Rate moved to place 3');
        expect(document.activeElement).toBe(tile(t, 'hr'));          // focus follows the tile
        key('hr', 'ArrowLeft');
        expect(t.current.map(x => x.id)).toEqual(['power', 'hr', 'cad', 'chart']);
        key('power', 'Enter');
        expect(t.current[0].size).toBe('small');
        key('chart', 'Delete');
        expect(t.current.map(x => x.id)).toEqual(['power', 'hr', 'cad']);
        expect(document.activeElement).toBe(tile(t, 'cad'));
    });
    test('keys inside a tile\'s content are left alone', () => {
        const t = setup();
        tile(t, 'hr').querySelector('.inner').dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowDown', bubbles: true, cancelable: true}));
        expect(t.changes).toHaveLength(0);
    });
    test('a mouse drag over two tiles moves the tile there', () => {
        const t = setup();
        const el = tile(t, 'power');
        pointer('pointerdown', el, 45);
        pointer('pointermove', el, 160);
        pointer('pointermove', el, 250);
        pointer('pointerup', el, 250);
        expect(t.current.map(x => x.id)).toEqual(['hr', 'cad', 'power', 'chart']);
        expect(t.said.at(-1)).toBe('Power moved to place 3');
    });
    test('dragging keeps working after the first drop (the container is no resize edge)', () => {
        const t = setup({grid: {maxW: 12, maxH: 4}});
        const drag = (id, from, to) => {
            const el = tile(t, id).querySelector('.inner');
            pointer('pointerdown', el, from);
            pointer('pointermove', el, to);
            pointer('pointerup', el, to);
        };
        drag('power', 45, 250);
        expect(t.current.map(x => x.id)).toEqual(['hr', 'cad', 'power', 'chart']);
        drag('chart', 345, 45);
        expect(t.current.map(x => x.id)).toEqual(['chart', 'hr', 'cad', 'power']);
        drag('hr', 145, 345);
        expect(t.current.map(x => x.id)).toEqual(['chart', 'cad', 'power', 'hr']);
    });
    test('a finger that moves at once scrolls; a long press lifts the tile and then drags', () => {
        jest.useFakeTimers();
        const t = setup();
        const el = () => tile(t, 'power').querySelector('.inner');
        pointer('pointerdown', el(), 45, 'touch');
        pointer('pointermove', el(), 250, 'touch');
        jest.advanceTimersByTime(500);                                // the swipe cancelled the long press
        pointer('pointerup', el(), 250, 'touch');
        expect(t.changes).toHaveLength(0);
        pointer('pointerdown', el(), 45, 'touch');
        jest.advanceTimersByTime(200);                                // too short a press
        pointer('pointerup', el(), 45, 'touch');
        expect(tile(t, 'power').classList.contains('le-lifted')).toBe(false);
        pointer('pointerdown', el(), 45, 'touch');
        jest.advanceTimersByTime(450);
        expect(tile(t, 'power').classList.contains('le-lifted')).toBe(true);
        expect(box().classList.contains('le-inspector--busy')).toBe(true);
        pointer('pointermove', el(), 250, 'touch');
        pointer('pointerup', el(), 250, 'touch');
        expect(t.current.map(x => x.id)).toEqual(['hr', 'cad', 'power', 'chart']);
        expect(box().classList.contains('le-inspector--busy')).toBe(false);
        jest.useRealTimers();
    });
    test('a second finger neither starts its own drag nor moves the lifted tile; a lifted tile blocks touch scrolling', () => {
        jest.useFakeTimers();
        const t = setup();
        const el = id => tile(t, id).querySelector('.inner');
        pointer('pointerdown', el('power'), 45, 'touch');
        jest.advanceTimersByTime(450);
        pointer('pointerdown', el('cad'), 245, 'touch', 2);           // a second finger lands on another tile
        pointer('pointermove', el('cad'), 345, 'touch', 2);
        pointer('pointerup', el('cad'), 345, 'touch', 2);
        expect(t.changes).toHaveLength(0);
        expect(tile(t, 'power').classList.contains('le-lifted')).toBe(true);
        const tm = new Event('touchmove', {bubbles: true, cancelable: true});
        el('power').dispatchEvent(tm);
        expect(tm.defaultPrevented).toBe(true);
        pointer('pointermove', el('power'), 250, 'touch');
        pointer('pointerup', el('power'), 250, 'touch');
        expect(t.current.map(x => x.id)).toEqual(['hr', 'cad', 'power', 'chart']);
        const after = new Event('touchmove', {bubbles: true, cancelable: true});
        el('power').dispatchEvent(after);
        expect(after.defaultPrevented).toBe(false);                    // nothing lifted: the page scrolls
        jest.useRealTimers();
    });
    test('a long press opens no context menu on a tile', () => {
        const t = setup();
        const e = new MouseEvent('contextmenu', {bubbles: true, cancelable: true});
        tile(t, 'hr').querySelector('.inner').dispatchEvent(e);
        expect(e.defaultPrevented).toBe(true);
    });
    test('while editing, a tap on a tile does not reach it (no tile switching)', () => {
        const t = setup();
        let reached = 0;
        t.container.querySelector('[data-tile="hr"] .inner').addEventListener('click', () => reached++);
        t.container.querySelector('[data-tile="hr"] .inner').click();
        expect(reached).toBe(0);
    });
});

describe('selected tile', () => {
    test('the first tile is selected on start and selection clears on stop', () => {
        const { container, editor } = setup();
        expect(editor.selectedId).toBe('power');
        editor.select('hr');
        expect(editor.selectedId).toBe('hr');
        editor.stop();
        expect(container.querySelectorAll('.is-selected')).toHaveLength(0);
        expect(document.querySelector('.le-inspector')).toBeNull();
    });
});

describe('size bounds', () => {
    const grid = {maxW: 12, maxH: 4, boundsOf: id => id === 'power' ? {minW: 3, maxW: 8, minH: 2, maxH: 3} : null, widthOf: t => t.w ?? 6, heightOf: t => t.h ?? 2};
    const items = () => [{id: 'power', w: 6, h: 2}, {id: 'hr', w: 6, h: 2}];

    test('width and height steps stop at the tile\'s min and max', () => {
        expect(editList(items(), {w: [0, 99]}, sizesOf, grid)[0].w).toBe(8);
        expect(editList(items(), {w: [0, -99]}, sizesOf, grid)[0].w).toBe(3);
        expect(editList(items(), {h: [0, 99]}, sizesOf, grid)[0].h).toBe(3);
        expect(editList(items(), {h: [0, -99]}, sizesOf, grid)[0].h).toBe(2);
    });
    test('dragging an edge (span) is clamped the same way', () => {
        const t = editList(items(), {span: [0, 20, 20]}, sizesOf, grid)[0];
        expect([t.w, t.h]).toEqual([8, 3]);
        const u = editList(items(), {span: [0, 0, 0]}, sizesOf, grid)[0];
        expect([u.w, u.h]).toEqual([3, 2]);
    });
    test('a tile without its own bounds uses the whole grid', () => {
        const t = editList(items(), {span: [1, 20, 20]}, sizesOf, grid)[1];
        expect([t.w, t.h]).toEqual([12, 4]);
        const u = editList(items(), {span: [1, 0, 0]}, sizesOf, grid)[1];
        expect([u.w, u.h]).toEqual([1, 1]);
    });
});
