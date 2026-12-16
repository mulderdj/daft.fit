import { VERSION, SCREEN_CLASSES, RIDE_TILES, TRAINING_CARDS, defaultLayouts, migrateLayout, readLayout, boundsFor, clampSpan, screenClass, columnsFor, spanFor, widthFor, heightFor, gridColsFor } from '../../src/layout/tiles.js';

const D = defaultLayouts();
const known = new Set(RIDE_TILES.map(t => t.id));
const ids = screen => screen.tiles.map(t => t.id);

describe('the defaults', () => {
    test('version 2, three Ride screens per screen class (phone, landscape, large), every tile known', () => {
        expect(D.version).toBe(2);
        expect(SCREEN_CLASSES).toEqual(['phone', 'landscape', 'large']);
        for(const cls of SCREEN_CLASSES) {
            expect(D.ride[cls].screens.map(s => s.name)).toEqual(['Ride', 'Big numbers', 'Chart']);
            for(const s of D.ride[cls].screens) for(const t of s.tiles) expect(known.has(t.id)).toBe(true);
            // Power is a 2-row Hero focal anchor on Screen 1 across every screen class
            expect(D.ride[cls].screens[0].tiles[0]).toMatchObject({id: 'power', h: 2});
        }
        expect(ids(D.ride.phone.screens[0]).slice(0, 2)).toEqual(['power', 'target']);
        expect(ids(D.ride.phone.screens[2])).toContain('chart');
        expect(RIDE_TILES.find(t => t.id === 'fuelling')).toMatchObject({id: 'fuelling', name: 'Carbs', size: 'small'});
        expect(RIDE_TILES.find(t => t.id === 'map')).toMatchObject({id: 'map', name: 'Map', size: 'large', graph: true});
    });
    test('every Training card once across phone, landscape and large', () => {
        expect(D.training.large.cards.map(c => c.id)).toEqual(['readiness', 'form', 'week', 'health', 'calendar', 'volume', 'curve', 'model', 'profile', 'cp-trend', 'zones', 'ftp', 'efficiency', 'readiness-perf', 'decoupling', 'compliance', 'durability', 'weight', 'running', 'run-fitness', 'pace-curve', 'run-efficiency', 'run-load', 'run-form', 'pbs']);
        expect(D.training.landscape.cards).toHaveLength(D.training.large.cards.length);
        expect(D.training.phone.cards.every(c => c.size === 'full')).toBe(true);
    });
    test('a fresh copy every time', () => {
        defaultLayouts().ride.phone.screens.pop();
        expect(defaultLayouts().ride.phone.screens).toHaveLength(3);
    });
});

describe('reading a saved layout & lossless v1 -> v2 migration', () => {
    const one = (tiles, extra = {}) => ({version: 1, ride: {phone: {screens: [{id: 's1', name: 'Mine', tiles}]}, large: D.ride.large}, ...extra});
    test('nothing usable gives the defaults', () => {
        for(const bad of [null, undefined, 'x', 42, [], {version: 9}, {version: 1, ride: 'no'}]) {
            const r = readLayout(bad);
            expect(r.version).toBe(VERSION);
            expect(r.ride.phone.screens).toHaveLength(3);
            expect(r.ride.landscape.screens).toHaveLength(3);
            expect(r.training.large.cards).toHaveLength(25);
        }
    });
    test('run screens: the defaults when there are none saved, the saved ones otherwise', () => {
        const { run, ...old } = defaultLayouts();
        expect(readLayout(old).run).toEqual(run);
        const own = defaultLayouts(); own.run.phone.screens = [{id: 'a', name: 'Track', tiles: [{id: 'pace-lap', size: 'small'}]}];
        expect(readLayout(own).run.phone.screens).toEqual(own.run.phone.screens);
        expect(readLayout(own).ride).toEqual(old.ride);
    });

    test('losslessly migrates version 1 layouts to version 2 and seeds landscape from saved phone screens', () => {
        const v1 = {
            version: 1,
            ride: {
                phone: {screens: [{id: 'custom-p', name: 'Intervals', tiles: [{id: 'power', size: 'wide', w: 8, h: 2}, {id: 'heart-rate', size: 'small'}]}]},
                large: {screens: [{id: 'custom-l', name: 'Studio', tiles: [{id: 'power', size: 'large'}, {id: 'smo2', size: 'small'}]}]},
            },
            training: {
                phone: {cards: [{id: 'ftp', size: 'full', hidden: false}, {id: 'form', size: 'full', hidden: true}]},
                large: {cards: [{id: 'curve', size: 'wide', w: 8, h: 2, hidden: false}]},
            },
        };
        expect(migrateLayout(v1)?.version).toBe(2);
        const r = readLayout(v1);
        expect(r.version).toBe(2);
        expect(r.ride.phone.screens).toEqual([{id: 'custom-p', name: 'Intervals', tiles: [{id: 'power', size: 'wide', w: 8, h: 2}, {id: 'heart-rate', size: 'small'}]}]);
        expect(r.ride.landscape.screens).toEqual(r.ride.phone.screens);
        expect(r.ride.large.screens).toEqual([{id: 'custom-l', name: 'Studio', tiles: [{id: 'power', size: 'large'}, {id: 'smo2', size: 'small'}]}]);
        expect(r.training.phone.cards.find(c => c.id === 'form')?.hidden).toBe(true);
        expect(r.training.large.cards.find(c => c.id === 'curve')).toMatchObject({w: 8, h: 2, hidden: false});
    });
    test('an unknown tile is dropped, a bad size becomes the tile\'s own', () => {
        const r = readLayout(one([{id: 'power', size: 'huge'}, {id: 'gone', size: 'small'}, {id: 'chart', size: 'small'}]));
        expect(r.ride.phone.screens[0].tiles).toEqual([{id: 'power', size: 'large'}, {id: 'chart', size: 'large'}]);
    });
    test('a tile once per screen, at most 8 screens, names kept and cleaned', () => {
        const r = readLayout(one([{id: 'cadence', size: 'small'}, {id: 'cadence', size: 'wide'}]));
        expect(r.ride.phone.screens[0]).toEqual({id: 's1', name: 'Mine', tiles: [{id: 'cadence', size: 'small'}]});
        const many = {version: 1, ride: {phone: {screens: Array.from({length: 12}, (_, i) => ({id: `s${i}`, name: '  ', tiles: []}))}}};
        const m = readLayout(many);
        expect(m.ride.phone.screens).toHaveLength(8);
        expect(m.ride.phone.screens[1].name).toBe('Screen 2');
        expect(m.ride.phone.screens[0].tiles).toEqual([]);       // an empty screen stays
        expect(m.ride.large.screens).toHaveLength(3);             // the other class from the defaults
    });
    test('no screens gives the default screens; duplicate screen ids are renamed', () => {
        expect(readLayout({version: 1, ride: {phone: {screens: []}}}).ride.phone.screens).toHaveLength(3);
        const r = readLayout({version: 1, ride: {phone: {screens: [{id: 'a', tiles: []}, {id: 'a', tiles: []}]}}});
        expect(new Set(r.ride.phone.screens.map(s => s.id)).size).toBe(2);
    });
    test('saved tiles that are all unknown (renamed in an update) give the built-in screens, never an empty Ride page', () => {
        const r = readLayout({version: 1, ride: {phone: {screens: [{id: 'a', name: 'Old', tiles: [{id: 'old-tile'}, {id: 'gone'}]}, {id: 'b', tiles: []}]}}});
        expect(r.ride.phone.screens.map(s => s.name)).toEqual(['Ride', 'Big numbers', 'Chart']);
        // a rider's own empty screens are kept
        const own = readLayout({version: 1, ride: {phone: {screens: [{id: 'a', name: 'Mine', tiles: [{id: 'power'}]}, {id: 'b', name: 'Empty', tiles: []}]}}});
        expect(own.ride.phone.screens.map(s => s.name)).toEqual(['Mine', 'Empty']);
    });

    test('Training: unknown cards dropped, missing cards appended hidden', () => {
        const r = readLayout({version: 1, training: {large: {cards: [{id: 'ftp', size: 'full'}, {id: 'nope'}, {id: 'form', size: 'x', hidden: true}]}}});
        // cards added by updates (shown at once) are left out here: see below
        const cards = r.training.large.cards.filter(c => !['readiness', 'model', 'profile', 'cp-trend', 'efficiency', 'readiness-perf', 'decoupling', 'compliance', 'durability', 'weight', 'running', 'run-fitness', 'pace-curve', 'run-efficiency', 'run-load', 'run-form', 'pbs'].includes(c.id));
        expect(cards.slice(0, 2)).toEqual([{id: 'ftp', size: 'full', hidden: false}, {id: 'form', size: 'narrow', hidden: true}]);
        expect(cards).toHaveLength(8);
        expect(cards.slice(2).every(c => c.hidden)).toBe(true);
    });
});

describe('a card added by an update', () => {
    test('Readiness is added visible, first, to a saved Training layout without it', () => {
        const saved = {version: 1, training: {large: {cards: ['form', 'week', 'health', 'calendar', 'volume', 'curve', 'zones', 'ftp'].map(id => ({id, size: 'narrow'}))}}};
        const cards = readLayout(saved).training.large.cards;
        expect(cards[0]).toMatchObject({id: 'readiness', hidden: false});
        expect(cards).toHaveLength(25);
        // the rider model's cards too, after the power curve
        const ids = cards.filter(c => !c.hidden).map(c => c.id);
        expect(ids.indexOf('model')).toBe(ids.indexOf('curve') + 1);
        expect(ids.indexOf('profile')).toBe(ids.indexOf('curve') + 2);
        expect(ids.indexOf('cp-trend')).toBe(ids.indexOf('curve') + 3);
        // and the trend cards, shown
        expect(cards.find(c => c.id === 'efficiency')).toMatchObject({hidden: false});
        expect(cards.find(c => c.id === 'readiness-perf')).toMatchObject({hidden: false});
        expect(cards.find(c => c.id === 'decoupling')).toMatchObject({hidden: false});
        expect(cards.find(c => c.id === 'compliance')).toMatchObject({hidden: false});
        expect(cards.find(c => c.id === 'durability')).toMatchObject({hidden: false});
        expect(cards.find(c => c.id === 'weight')).toMatchObject({hidden: false});
    });
    test('a rider who hid it keeps it hidden', () => {
        const saved = {version: 1, training: {large: {cards: [{id: 'form', size: 'narrow'}, {id: 'readiness', size: 'wide', hidden: true}]}}};
        expect(readLayout(saved).training.large.cards.find(c => c.id === 'readiness').hidden).toBe(true);
    });
});

describe('the grid & resize bounds', () => {
    test('three independent screen classes: phone, landscape, large', () => {
        expect(['phone', 'phone-landscape', 'tablet', 'desktop', 'tv'].map(screenClass)).toEqual(['phone', 'landscape', 'large', 'large', 'large']);
    });
    test('columns per layout and split-screen compaction', () => {
        expect(columnsFor('phone', 390)).toBe(3);
        expect(columnsFor('phone-landscape', 800)).toBe(5);
        expect(columnsFor('tablet', 900)).toBe(4);
        expect(columnsFor('desktop', 1440)).toBe(4);
        expect(columnsFor('tv', 2560)).toBe(6);
        expect(gridColsFor(844, 'phone-landscape', 'ride')).toBe(12);
        expect(gridColsFor(680, 'tablet', 'ride')).toBe(6);
        expect(gridColsFor(860, 'tablet', 'ride')).toBe(9);
        expect(gridColsFor(1280, 'desktop', 'ride')).toBe(12);
    });
    test('spans per size and per-tile min/max bounds clamping', () => {
        expect(spanFor('small', 3)).toBe(1);
        expect(spanFor('wide', 3)).toBe(2);
        expect(spanFor('large', 5)).toBe(5);
        expect(boundsFor('chart', 'ride')).toEqual({minW: 4, maxW: 12, minH: 2, maxH: 6});
        expect(boundsFor('stats', 'ride')).toEqual({minW: 3, maxW: 12, minH: 2, maxH: 6});
        // on a PC or tablet, half as wide still fits the value
        expect(boundsFor('cadence', 'ride', 'desktop').minW).toBe(1);
        expect(boundsFor('elapsed-time', 'ride', 'desktop').minW).toBe(2);
        expect(boundsFor('power', 'ride', 'tablet').minW).toBe(2);
        expect(boundsFor('ind-hr', 'ride', 'tv').minW).toBe(2);
        expect(boundsFor('chart', 'ride', 'desktop').minW).toBe(3);
        expect(boundsFor('stats', 'ride', 'desktop').minW).toBe(2);
        expect(boundsFor('cadence', 'ride', 'phone').minW).toBe(2);
        expect(boundsFor('cadence', 'ride', 'phone-landscape').minW).toBe(2);
        expect(boundsFor('cadence', 'ride')).toEqual({minW: 2, maxW: 12, minH: 1, maxH: 4});
        expect(clampSpan('chart', 2, 1, 'ride')).toEqual({w: 4, h: 2});
        expect(clampSpan('cadence', 20, 9, 'ride')).toEqual({w: 12, h: 4});
        expect(clampSpan('chart', 10, 3, 'ride', 6)).toEqual({w: 6, h: 3});
    });
    test('12-column widths and row heights are preserved and clamped', () => {
        const r = readLayout({
            version: 2,
            ride: {phone: {screens: [{id: 's1', name: 'Custom', tiles: [{id: 'power', size: 'wide', w: 5, h: 3}, {id: 'cadence', size: 'small', w: 99, h: 0}]}]}},
            training: {large: {cards: [{id: 'ftp', size: 'wide', w: 7, h: 2}]}},
        });
        expect(r.ride.phone.screens[0].tiles).toEqual([
            {id: 'power', size: 'wide', w: 5, h: 3},
            {id: 'cadence', size: 'small'},
        ]);
        expect(r.training.large.cards.find(c => c.id === 'ftp')).toMatchObject({w: 7, h: 2});
        expect(widthFor({id: 'power', size: 'wide', w: 5}, 'phone', 'ride')).toBe(5);
        expect(widthFor({id: 'power', size: 'wide'}, 'phone', 'ride')).toBe(8);
        expect(heightFor({id: 'power', size: 'wide', h: 3}, 'ride')).toBe(3);
        expect(heightFor({id: 'chart', size: 'large'}, 'ride')).toBe(3);
    });
});
