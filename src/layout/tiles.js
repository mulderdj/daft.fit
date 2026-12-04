// @ts-check
//
// Layouts the athlete shapes: which tiles show, in what order, how big.
//
//   layouts = {
//     version: 2,
//     ride:     {phone: {screens: [{id, name, tiles: [{id, size, w?, h?}]}]}, landscape: …, large: …},
//     training: {phone: {cards: [{id, size, w?, h?, hidden}]}, landscape: …, large: …},
//   }
//
// Version 1 layouts ({phone, large}) migrate losslessly to Version 2 on read.
// Three independent screen classes are stored:
//   - `phone`:     portrait phones (< 600 px)
//   - `landscape`: handlebar-mounted landscape phones (height < 600 px)
//   - `large`:     tablets, desktops (including split-screen) and TVs
//

const VERSION = 2;
const SCREEN_CLASSES = /** @type {const} */ (['phone', 'landscape', 'large']);
const MAX_SCREENS = 8;
const GRID_COLS = 12;
const MAX_ROW_SPAN = 6;
const NUMBER = ['small', 'wide', 'large'];
const GRAPH = ['wide', 'large'];

const NUM_BOUNDS  = {minW: 2, maxW: 12, minH: 1, maxH: 4};
const TIME_BOUNDS = {minW: 3, maxW: 12, minH: 1, maxH: 3};
const HERO_BOUNDS = {minW: 3, maxW: 12, minH: 1, maxH: 4};
const IND_BOUNDS  = {minW: 4, maxW: 12, minH: 1, maxH: 3};
const PLOT_BOUNDS = {minW: 6, maxW: 12, minH: 2, maxH: 6};

const RIDE_TILES = [
    {id: 'power',                 category: 'Power',            name: 'Power',            description: 'Power in its zone colour, 3 s power on tap', sizes: NUMBER, size: 'large', ...HERO_BOUNDS},
    {id: 'power-3s',              category: 'Power',            name: '3s Power',         description: '3-second smoothed power', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'power-lap',             category: 'Power',            name: 'Lap Power',        description: 'Average power for the current lap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'power-avg',             category: 'Power',            name: 'Power Lap / Avg',  description: 'Lap and average power, kcal, gear on tap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'power-np',              category: 'Power',            name: 'Normalized Power', description: 'Normalized Power (NP) for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'power-max',             category: 'Power',            name: 'Max Power',        description: 'Peak power reached in this ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'power-wkg',             category: 'Power',            name: 'W/kg',             description: 'Live power-to-weight ratio', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'target',                category: 'Power',            name: 'Target',           description: 'Target power, resistance or slope', sizes: NUMBER, size: 'small', ...HERO_BOUNDS},
    {id: 'heart-rate',            category: 'Heart Rate',       name: 'Heart Rate',       description: 'Live heart rate; average and max on tap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'hr-avg',                category: 'Heart Rate',       name: 'Avg HR',           description: 'Average heart rate for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'hr-lap',                category: 'Heart Rate',       name: 'Lap HR',           description: 'Average heart rate for the current lap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'hr-max',                category: 'Heart Rate',       name: 'Max HR',           description: 'Maximum heart rate reached in this ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'cadence',               category: 'Cadence',          name: 'Cadence',          description: 'Live cadence; lap, average and target on tap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'cadence-avg',           category: 'Cadence',          name: 'Avg Cadence',      description: 'Average cadence for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'cadence-lap',           category: 'Cadence',          name: 'Lap Cadence',      description: 'Average cadence for the current lap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'speed',                 category: 'Speed & Distance', name: 'Speed',            description: 'Live speed', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'speed-avg',             category: 'Speed & Distance', name: 'Avg Speed',        description: 'Average speed for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'distance',              category: 'Speed & Distance', name: 'Distance',         description: 'Distance covered', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'partner-gap',           category: 'Speed & Distance', name: 'Partner',          description: 'On a route: seconds behind or ahead of your virtual partner', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'route-left',            category: 'Speed & Distance', name: 'To Finish',        description: 'Distance to the end of the route you are riding', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'ascent',                category: 'Climbing',         name: 'Ascent',           description: 'Metres climbed in this ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'route-climb',           category: 'Climbing',         name: 'Route Climb',      description: 'On a route: metres climbed out of its total', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'climb-left',            category: 'Climbing',         name: 'Climb Left',       description: 'On a route: metres still to climb', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'vam',                   category: 'Climbing',         name: 'VAM',              description: 'Climbing speed in metres an hour, over 30 seconds', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'vam-3s',                category: 'Climbing',         name: 'VAM 3s',           description: 'Climbing speed in metres an hour, over 3 seconds (jumpy)', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'slope',                 category: 'Speed & Distance', name: 'Slope',            description: 'Slope in slope mode', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'interval-time',         category: 'Time & Load',      name: 'Interval Time',    description: 'Time left in this interval', sizes: NUMBER, size: 'small', ...TIME_BOUNDS},
    {id: 'elapsed-time',          category: 'Time & Load',      name: 'Elapsed Time',     description: 'Time since the start', sizes: NUMBER, size: 'small', ...TIME_BOUNDS},
    {id: 'tss',                   category: 'Time & Load',      name: 'TSS',              description: 'Training Stress Score for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'if',                    category: 'Time & Load',      name: 'IF',               description: 'Intensity Factor for the ride', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'kj',                    category: 'Time & Load',      name: 'Work (kJ)',        description: 'Total mechanical work in kilojoules', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'fuelling',              category: 'Time & Load',      name: 'Carbs',            description: 'Carbs burned and recommended intake, g/h on tap', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'smo2',                  category: 'Sensors',          name: 'SmO2',             description: 'Muscle oxygen (Moxy)', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'thb',                   category: 'Sensors',          name: 'THb',              description: 'Total haemoglobin (Moxy)', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'core-body-temperature', category: 'Sensors',          name: 'Core',             description: 'Core body temperature (CORE sensor)', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'skin-temperature',      category: 'Sensors',          name: 'Skin',             description: 'Skin temperature (CORE sensor)', sizes: NUMBER, size: 'small', ...NUM_BOUNDS},
    {id: 'ind-power',             category: 'Indicators',       name: 'Power Zone',       description: 'Visual power zone gauge with target marker (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-power3s',           category: 'Indicators',       name: '3s Power Zone',    description: 'Power zone gauge on 3-second smoothed power, with target marker (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-hr',                category: 'Indicators',       name: 'HR Zone',          description: 'Visual heart rate zone gauge (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-cadence',           category: 'Indicators',       name: 'Cadence Gauge',    description: 'Visual cadence gauge with optimal zone & target (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-speed',             category: 'Indicators',       name: 'Speed Gauge',      description: 'Visual speed gauge (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-wbal',              category: 'Indicators',       name: 'W′ Balance',       description: 'Visual anaerobic reserve tank (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'ind-grade',             category: 'Indicators',       name: 'Grade Gauge',      description: 'Visual slope & climb indicator (tap to switch Bar / Dial / Meter)', sizes: NUMBER, size: 'wide', ...IND_BOUNDS},
    {id: 'chart',                 category: 'Graphs & Map',     name: 'Live chart',       description: 'Power, target, heart rate and cadence over the ride', sizes: GRAPH, size: 'large', graph: true, ...PLOT_BOUNDS},
    {id: 'workout',               category: 'Graphs & Map',     name: 'Workout',          description: 'The workout\'s intervals and where you are', sizes: GRAPH, size: 'large', graph: true, ...PLOT_BOUNDS},
    {id: 'stats',                 category: 'Graphs & Map',     name: 'Statistics',       description: 'Training load, peaks and zones of this ride', sizes: GRAPH, size: 'large', graph: true, ...PLOT_BOUNDS},
    {id: 'map',                   category: 'Graphs & Map',     name: 'Map',              description: 'Live GPS route and position', sizes: GRAPH, size: 'large', graph: true, ...PLOT_BOUNDS},
];

const CARD = ['narrow', 'wide', 'full'];
const CARD_BOUNDS      = {minW: 4, maxW: 12, minH: 1, maxH: 4};
const WIDE_CARD_BOUNDS = {minW: 6, maxW: 12, minH: 1, maxH: 4};

const TRAINING_CARDS = [
    {id: 'readiness',      name: 'Readiness',               sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'form',           name: 'Form',                    sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'week',           name: 'This week',               sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'health',         name: 'Health',                  sizes: CARD, size: 'full',   ...WIDE_CARD_BOUNDS},
    {id: 'calendar',       name: 'Calendar',                sizes: CARD, size: 'full',   ...WIDE_CARD_BOUNDS},
    {id: 'volume',         name: 'Weekly volume',           sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'curve',          name: 'Power curve',             sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'model',          name: 'CP and W′',               sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'profile',        name: 'Power profile',           sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'zones',          name: 'Time in zones',           sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'ftp',            name: 'FTP trend',               sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'efficiency',     name: 'Aerobic efficiency',      sizes: CARD, size: 'full',   ...WIDE_CARD_BOUNDS},
    {id: 'readiness-perf', name: 'Readiness & performance', sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'decoupling',     name: 'Aerobic decoupling',      sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'compliance',     name: 'Plan compliance',         sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'durability',     name: 'Durability',              sizes: CARD, size: 'full',   ...WIDE_CARD_BOUNDS},
    {id: 'weight',         name: 'Weight & W/kg',           sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'running',        name: 'Running',                 sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'run-fitness',    name: 'Running fitness',         sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'pace-curve',     name: 'Pace curve',              sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'run-efficiency', name: 'Running efficiency',      sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
    {id: 'run-load',       name: 'Running load',            sizes: CARD, size: 'narrow', ...CARD_BOUNDS},
    {id: 'run-form',       name: 'Running form',            sizes: CARD, size: 'wide',   ...CARD_BOUNDS},
];

// cards an update adds that a saved layout should show (not hide): at their default place
const ADDED_VISIBLE = new Set(['readiness', 'model', 'profile', 'efficiency', 'readiness-perf', 'decoupling', 'compliance', 'durability', 'weight',
    'running', 'run-fitness', 'pace-curve', 'run-efficiency', 'run-load', 'run-form']);

const RIDE_BY_ID = new Map(RIDE_TILES.map(t => [t.id, t]));
const CARD_BY_ID = new Map(TRAINING_CARDS.map(c => [c.id, c]));

/**
 * @param {string} id
 * @param {string} [size]
 * @param {{w?: number, h?: number}} [dims]
 */
function t(id, size = RIDE_BY_ID.get(id)?.size ?? 'small', dims = {}) {
    /** @type {{id: string, size: string, w?: number, h?: number}} */
    const out = {id, size};
    if(typeof dims.w === 'number') out.w = dims.w;
    if(typeof dims.h === 'number') out.h = dims.h;
    return out;
}

function defaultLayouts() {
    return {
        version: VERSION,
        ride: {
            phone: {screens: [
                // 2-row Hero Power focal anchor + above-the-fold telemetry & live chart
                {id: 'ride', name: 'Ride', tiles: [
                    t('power', 'wide', {w: 8, h: 2}),
                    t('target', 'small', {w: 4, h: 1}),
                    t('interval-time', 'small', {w: 4, h: 1}),
                    t('heart-rate', 'small', {w: 4}),
                    t('cadence', 'small', {w: 4}),
                    t('elapsed-time', 'small', {w: 4}),
                    t('speed', 'small', {w: 6}),
                    t('distance', 'small', {w: 6}),
                    t('chart', 'large', {w: 12, h: 2}),
                ]},
                {id: 'big', name: 'Big numbers', tiles: ['power', 'heart-rate', 'cadence', 'interval-time'].map(id => t(id, 'large'))},
                {id: 'chart', name: 'Chart', tiles: [t('power', 'wide'), t('target'), t('chart', 'large'), t('workout', 'large'), t('stats', 'large')]},
            ]},
            landscape: {screens: [
                // Handlebar landscape cockpit: 2-row Hero Power left, telemetry + compact chart right
                {id: 'ride', name: 'Ride', tiles: [
                    t('power', 'wide', {w: 6, h: 2}),
                    t('target', 'small', {w: 3, h: 1}),
                    t('heart-rate', 'small', {w: 3, h: 1}),
                    t('cadence', 'small', {w: 3, h: 1}),
                    t('interval-time', 'small', {w: 3, h: 1}),
                    t('elapsed-time', 'small', {w: 3, h: 1}),
                    t('speed', 'small', {w: 3, h: 1}),
                    t('chart', 'wide', {w: 6, h: 2}),
                    t('distance', 'small', {w: 6, h: 1}),
                ]},
                {id: 'big', name: 'Big numbers', tiles: ['power', 'heart-rate', 'cadence', 'interval-time'].map(id => t(id, 'wide', {w: 6, h: 2}))},
                {id: 'chart', name: 'Chart', tiles: [t('power', 'small', {w: 4, h: 2}), t('chart', 'wide', {w: 8, h: 2}), t('workout', 'large'), t('stats', 'large')]},
            ]},
            large: {screens: [
                // Desktop / Tablet: 2-row Hero Power focal anchor + balanced telemetry & side-by-side chart/workout
                {id: 'ride', name: 'Ride', tiles: [
                    t('power', 'wide', {w: 6, h: 2}),
                    t('target', 'small', {w: 3, h: 1}),
                    t('interval-time', 'small', {w: 3, h: 1}),
                    t('heart-rate', 'small', {w: 3, h: 1}),
                    t('cadence', 'small', {w: 3, h: 1}),
                    t('elapsed-time', 'small', {w: 4, h: 1}),
                    t('speed', 'small', {w: 4, h: 1}),
                    t('distance', 'small', {w: 4, h: 1}),
                    t('chart', 'wide', {w: 7, h: 3}),
                    t('workout', 'wide', {w: 5, h: 3}),
                    t('stats', 'large'),
                ]},
                {id: 'big', name: 'Big numbers', tiles: ['power', 'heart-rate', 'cadence', 'interval-time'].map(id => t(id, 'wide', {w: 6, h: 2}))},
                {id: 'chart', name: 'Chart', tiles: [t('power', 'wide'), t('target'), t('heart-rate'), t('cadence'), t('chart', 'large')]},
            ]},
        },
        training: {
            phone:     {cards: TRAINING_CARDS.map(c => ({id: c.id, size: 'full', hidden: false}))},
            landscape: {cards: TRAINING_CARDS.map(c => ({id: c.id, size: c.size === 'narrow' ? 'wide' : c.size, hidden: false}))},
            large:     {cards: TRAINING_CARDS.map(c => ({id: c.id, size: c.size, hidden: false}))},
        },
    };
}

const isObj = x => typeof x === 'object' && x !== null && !Array.isArray(x);

function clampInt(v, min, max) {
    return Number.isInteger(v) && v >= min && v <= max ? v : null;
}

function boundsFor(id, kind = 'ride') {
    const def = kind === 'training' ? CARD_BY_ID.get(id) : RIDE_BY_ID.get(id);
    if(!def) return {minW: 2, maxW: GRID_COLS, minH: 1, maxH: MAX_ROW_SPAN};
    return {
        minW: def.minW ?? 2,
        maxW: def.maxW ?? GRID_COLS,
        minH: def.minH ?? 1,
        maxH: def.maxH ?? MAX_ROW_SPAN,
    };
}

function clampSpan(id, w, h, kind = 'ride', maxCols = GRID_COLS) {
    const b = boundsFor(id, kind);
    const effMaxW = Math.max(1, Math.min(b.maxW, maxCols));
    const effMinW = Math.min(b.minW, effMaxW);
    const cw = Math.min(effMaxW, Math.max(effMinW, Math.round(Number(w) || effMinW)));
    const ch = Math.min(b.maxH, Math.max(b.minH, Math.round(Number(h) || b.minH)));
    return {w: cw, h: ch};
}

function readTiles(tiles) {
    const seen = new Set();
    const out = [];
    for(const tile of Array.isArray(tiles) ? tiles : []) {
        const def = RIDE_BY_ID.get(tile?.id);
        if(!def || seen.has(def.id)) continue;
        seen.add(def.id);
        /** @type {{id: string, size: string, w?: number, h?: number}} */
        const entry = {id: def.id, size: def.sizes.includes(tile.size) ? tile.size : def.size};
        const w = clampInt(tile.w, 1, GRID_COLS);
        const h = clampInt(tile.h, 1, MAX_ROW_SPAN);
        if(w !== null) entry.w = w;
        if(h !== null) entry.h = h;
        out.push(entry);
    }
    return out;
}

function readScreens(saved, fallback) {
    if(!isObj(saved) || !Array.isArray(saved.screens) || saved.screens.length === 0) return fallback;
    const ids = new Set();
    const screens = saved.screens.slice(0, MAX_SCREENS).map((s, i) => {
        let id = typeof s?.id === 'string' && s.id.trim() ? s.id.trim().slice(0, 40) : `screen-${i + 1}`;
        while(ids.has(id)) id = `${id}-${i + 1}`;
        ids.add(id);
        const name = typeof s?.name === 'string' && s.name.trim() ? s.name.trim().slice(0, 24) : `Screen ${i + 1}`;
        return {id, name, tiles: readTiles(s?.tiles)};
    });
    // tiles were saved but none is known any more (renamed in an update):
    // the built-in screens, not a Ride page without tiles
    const hadTiles = saved.screens.some(s => Array.isArray(s?.tiles) && s.tiles.length > 0);
    if(hadTiles && screens.every(s => s.tiles.length === 0)) return fallback;
    return screens;
}

function readCards(saved, fallback) {
    if(!isObj(saved) || !Array.isArray(saved.cards)) return fallback;
    const seen = new Set();
    const out = [];
    for(const c of saved.cards) {
        const def = CARD_BY_ID.get(c?.id);
        if(!def || seen.has(def.id)) continue;
        seen.add(def.id);
        /** @type {{id: string, size: string, hidden: boolean, w?: number, h?: number}} */
        const entry = {id: def.id, size: def.sizes.includes(c.size) ? c.size : def.size, hidden: c.hidden === true};
        const w = clampInt(c.w, 1, GRID_COLS);
        const h = clampInt(c.h, 1, MAX_ROW_SPAN);
        if(w !== null) entry.w = w;
        if(h !== null) entry.h = h;
        out.push(entry);
    }
    TRAINING_CARDS.forEach((def, i) => {
        if(seen.has(def.id)) return;
        if(ADDED_VISIBLE.has(def.id)) out.splice(Math.min(i, out.length), 0, {id: def.id, size: def.size, hidden: false});
        else out.push({id: def.id, size: def.size, hidden: true});
    });
    return out;
}

/**
 * Losslessly upgrades a Version 1 layout ({phone, large}) to Version 2
 * ({phone, landscape, large}), seeding `landscape` from the user's saved
 * `phone` Ride screens (or defaults if unset) so no customization is lost.
 */
function migrateLayout(saved) {
    if(!isObj(saved)) return null;
    if(saved.version === VERSION) return saved;
    if(saved.version === 1) {
        const ride = isObj(saved.ride) ? saved.ride : {};
        const training = isObj(saved.training) ? saved.training : {};
        return {
            version: VERSION,
            ride: {
                phone: ride.phone,
                landscape: ride.landscape ?? ride.phone,
                large: ride.large,
            },
            training: {
                phone: training.phone,
                landscape: training.landscape ?? training.phone,
                large: training.large,
            },
        };
    }
    return null;
}

// A saved layout made safe to use: whatever it is, the result has at least
// one Ride screen per class and every Training card exactly once.
function readLayout(saved) {
    const d = defaultLayouts();
    const migrated = migrateLayout(saved);
    if(!migrated) return d;
    const ride = isObj(migrated.ride) ? migrated.ride : {};
    const training = isObj(migrated.training) ? migrated.training : {};
    return {
        version: VERSION,
        ride: {
            phone:     {screens: readScreens(ride.phone, d.ride.phone.screens)},
            landscape: {screens: readScreens(ride.landscape, d.ride.landscape.screens)},
            large:     {screens: readScreens(ride.large, d.ride.large.screens)},
        },
        training: {
            phone:     {cards: readCards(training.phone, d.training.phone.cards)},
            landscape: {cards: readCards(training.landscape, d.training.landscape.cards)},
            large:     {cards: readCards(training.large, d.training.large.cards)},
        },
    };
}

/**
 * @param {string} layoutName
 * @returns {'phone' | 'landscape' | 'large'}
 */
function screenClass(layoutName) {
    if(layoutName === 'phone') return 'phone';
    if(layoutName === 'phone-landscape' || layoutName === 'landscape') return 'landscape';
    return 'large';
}

function columnsFor(layoutName, _width) {
    if(layoutName === 'phone') return 3;
    if(layoutName === 'phone-landscape') return 5;
    if(layoutName === 'tablet') return 4;
    if(layoutName === 'tv') return 6;
    return 4;
}

function spanFor(size, columns) {
    if(size === 'large') return columns;
    if(size === 'wide') return Math.min(2, columns);
    return 1;
}

function widthFor(item, layoutName = 'desktop', kind = 'ride') {
    if(Number.isInteger(item?.w) && item.w >= 1 && item.w <= GRID_COLS) return item.w;
    const size = item?.size;
    const cls = screenClass(layoutName);
    if(kind === 'training') {
        if(cls === 'phone') return size === 'narrow' ? 6 : 12;
        if(cls === 'landscape') return size === 'full' ? 12 : 6;
        if(size === 'full') return 12;
        if(size === 'wide') return 8;
        return 4;
    }
    if(size === 'large') return 12;
    if(cls === 'phone') return size === 'wide' ? 8 : 4;
    if(cls === 'landscape') return size === 'wide' ? 6 : 3;
    return size === 'wide' ? 6 : 3;
}

function heightFor(item, kind = 'ride') {
    if(Number.isInteger(item?.h) && item.h >= 1 && item.h <= MAX_ROW_SPAN) return item.h;
    if(kind === 'training') return 1;
    const id = item?.id;
    if(id === 'stats') return 4;
    if(id === 'chart' || id === 'map') return 3;
    if(id === 'workout' || (typeof id === 'string' && id.startsWith('ind-'))) return 2;
    if(id === 'power' && item?.size === 'large') return 2;
    return 1;
}

function sizeForWidth(w, kind = 'ride') {
    if(kind === 'training') return w >= 10 ? 'full' : w >= 6 ? 'wide' : 'narrow';
    return w >= 10 ? 'large' : w >= 6 ? 'wide' : 'small';
}

function gridColsFor(width, layoutName = 'desktop', kind = 'ride') {
    const cls = screenClass(layoutName);
    if(cls === 'phone' || cls === 'landscape') return GRID_COLS;
    const w = Number(width) || 1200;
    if(kind === 'training') return w >= 1080 ? 12 : w >= 720 ? 8 : 4;
    return w >= 1100 ? 12 : w >= 800 ? 9 : 6;
}

export {
    VERSION, SCREEN_CLASSES, RIDE_TILES, TRAINING_CARDS, RIDE_BY_ID, CARD_BY_ID, MAX_SCREENS, GRID_COLS, MAX_ROW_SPAN,
    defaultLayouts, migrateLayout, readLayout, boundsFor, clampSpan, screenClass, columnsFor, spanFor, widthFor, heightFor, sizeForWidth, gridColsFor,
};
