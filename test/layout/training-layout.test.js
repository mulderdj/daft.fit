/**
 * @jest-environment jsdom
 */
import { layouts } from '../../src/layout/store.js';
import { defaultLayouts } from '../../src/layout/tiles.js';
import { TrainingLayout } from '../../src/views/training/training-layout.js';

const IDS = ['form', 'week', 'health', 'calendar', 'volume', 'curve', 'model', 'profile', 'zones', 'ftp'];

function size(w, h) {
    Object.defineProperty(window, 'innerWidth', {value: w, configurable: true});
    Object.defineProperty(window, 'innerHeight', {value: h, configurable: true});
}

function setup() {
    document.body.innerHTML = `<div class="tp-tools"></div><div class="tp-layout"></div><div class="training"></div>`;
    const cards = Object.fromEntries(IDS.map(id => { const el = document.createElement('div'); el.className = 'card'; el.textContent = id; return [id, el]; }));
    const tl = new TrainingLayout({
        tools: document.querySelector('.tp-tools'), bar: document.querySelector('.tp-layout'),
        grid: document.querySelector('.training'), cards,
    });
    return {tl, cards, grid: document.querySelector('.training')};
}

const shown = grid => [...grid.children].map(c => c.dataset.tile);

beforeEach(() => {
    while(layouts.editing) layouts.endEdit();      // an edit a previous test left open
    localStorage.clear();
    layouts.save(defaultLayouts());
    size(1440, 900);
    HTMLDialogElement.prototype.showModal ??= function() { this.open = true; };
    HTMLDialogElement.prototype.close ??= function() { this.open = false; };
});

describe('the Training cards', () => {
    test('in the layout\'s order, with their sizes; hidden cards are left out', () => {
        const l = defaultLayouts();
        l.training.large.cards = [{id: 'ftp', size: 'full'}, {id: 'form', size: 'wide'}, ...l.training.large.cards.filter(c => !['ftp', 'form', 'zones'].includes(c.id)), {id: 'zones', size: 'narrow', hidden: true}];
        layouts.save(l);
        const {grid, cards} = setup();
        expect(shown(grid)).toEqual(['ftp', 'form', 'week', 'health', 'calendar', 'volume', 'curve', 'model', 'profile']);
        expect(cards.ftp.dataset.size).toBe('full');
        expect(cards.zones.isConnected).toBe(false);
    });

    test('a phone gets the phone layout (every card full width)', () => {
        size(390, 844);
        const {grid} = setup();
        expect([...grid.children].every(c => c.dataset.size === 'full')).toBe(true);
    });

    test('a layout change from the account re-arranges, unless editing', () => {
        const {tl, grid} = setup();
        const l = defaultLayouts(); l.training.large.cards.reverse();
        layouts.applyRemote(l);
        expect(shown(grid)[0]).toBe('ftp');
    });
});

describe('editing the Training cards', () => {
    test('Edit layout: move, resize width/height and remove, then Done saves', () => {
        const {tl, grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        expect(grid.classList.contains('is-editing')).toBe(true);
        expect(grid.querySelectorAll('[data-le-handle]')).toHaveLength(10);
        grid.querySelector('[data-tile="week"] [data-le-w="1"]').click();
        grid.querySelector('[data-tile="week"] [data-le-h="1"]').click();
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        grid.querySelector('[data-tile="ftp"] [data-le-handle]').dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowUp', bubbles: true}));
        document.querySelector('[data-tl="done"]').click();
        const saved = layouts.get().training.large.cards;
        expect(saved.find(c => c.id === 'week')).toMatchObject({w: 9, h: 2});
        expect(saved.find(c => c.id === 'zones').hidden).toBe(true);
        // the cards that came later (efficiency, readiness-perf, decoupling, compliance, durability) stay after the moved one
        expect(saved.filter(c => !c.hidden && !['efficiency', 'readiness-perf', 'decoupling', 'compliance', 'durability', 'weight', 'running', 'run-fitness', 'pace-curve', 'run-efficiency', 'run-load', 'run-form'].includes(c.id)).map(c => c.id).slice(-2)).toEqual(['ftp', 'profile']);
        expect(grid.classList.contains('is-editing')).toBe(false);
    });

    test('on a phone cards also get width/height steppers', () => {
        size(390, 844);
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        expect(grid.querySelector('[data-le-w="-1"]')).not.toBeNull();
        expect(grid.querySelector('[data-le-h="1"]')).not.toBeNull();
        expect(grid.querySelectorAll('[data-le-handle]')).toHaveLength(10);
    });

    test('Add card lists the hidden cards and brings one back', () => {
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        document.querySelector('[data-tl="add"]').click();
        expect([...document.querySelectorAll('[data-tl-add]')].map(b => b.dataset.tlAdd)).toEqual(['zones']);
        document.querySelector('[data-tl-add="zones"]').click();
        expect(shown(grid).at(-1)).toBe('zones');
    });

    test('Cancel and Reset', async () => {
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        document.querySelector('[data-tl="cancel"]').click();
        expect(shown(grid)).toContain('zones');
        document.querySelector('[data-tl-edit]').click();
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        document.querySelector('[data-tl="reset"]').click();
        document.querySelector('#dialog--confirm [data-confirm="ok"]').click();
        await Promise.resolve();
        expect(shown(grid)).toContain('zones');
    });

    test('a card that hides itself (Health without data) is still there to move while editing', () => {
        const {grid, cards} = setup();
        cards.health.hidden = true;
        document.querySelector('[data-tl-edit]').click();
        expect(cards.health.querySelector('[data-le-handle]')).not.toBeNull();
        expect(cards.health.dataset.lePlaceholder).toBe('true');
        document.querySelector('[data-tl="done"]').click();
        expect(cards.health.dataset.lePlaceholder).toBeUndefined();
    });
});

describe('Batch 3 editing: inspector, undo/redo, draft across resize', () => {
    test('on a phone the selected-card inspector resizes with single taps, within bounds', () => {
        size(390, 844);
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        const insp = document.querySelector('.le-inspector');
        expect(insp).not.toBeNull();
        const first = grid.querySelector('.is-selected');
        expect(first).not.toBeNull();
        const id = first.dataset.tile;
        const before = layouts.get().training.phone.cards.find(c => c.id === id);
        insp.querySelector('[data-insp="h+"]').click();
        document.querySelector('[data-tl="done"]').click();
        expect(document.querySelector('.le-inspector')).toBeNull();
        const after = layouts.get().training.phone.cards.find(c => c.id === id);
        expect(after.h).toBeGreaterThan(before.h ?? 1);
    });

    test('Undo and Redo step through edits', () => {
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        const undo = document.querySelector('[data-tl="undo"]'), redo = document.querySelector('[data-tl="redo"]');
        expect(undo.disabled).toBe(true);
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        expect(shown(grid)).not.toContain('zones');
        expect(undo.disabled).toBe(false);
        undo.click();
        expect(shown(grid)).toContain('zones');
        expect(redo.disabled).toBe(false);
        redo.click();
        expect(shown(grid)).not.toContain('zones');
    });

    test('an unsaved edit survives the window being resized', () => {
        const {grid} = setup();
        document.querySelector('[data-tl-edit]').click();
        grid.querySelector('[data-tile="zones"] [data-le-hide]').click();
        size(1300, 800);
        window.dispatchEvent(new Event('resize'));
        expect(grid.classList.contains('is-editing')).toBe(true);
        expect(shown(grid)).not.toContain('zones');
    });
});
