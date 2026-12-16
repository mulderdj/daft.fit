/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { xf } from '../../src/functions.js';
import { RouteMap, projectPoint, fitBounds, tileRange, tileUrl, computeGrades, colorForMetric } from '../../src/views/charts/route-map.js';
import { RideMap } from '../../src/views/ride-map.js';
import { RidePage } from '../../src/views/analysis/ride-page.js';
import { RideChart } from '../../src/views/analysis/ride-chart.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import { RIDE_TILES } from '../../src/layout/tiles.js';
import { cameraOf, vectorStyleUrl, setVectorLoader } from '../../src/views/charts/vector-basemap.js';

const { workout, rideOf } = require('../analysis/fixtures.js');

// Lightweight 2D canvas context mock for jsdom
function makeCtx() {
    const calls = [];
    const rec = name => (...args) => calls.push([name, ...args]);
    return {
        calls,
        save: rec('save'),
        restore: rec('restore'),
        scale: rec('scale'),
        fillRect: rec('fillRect'),
        clearRect: rec('clearRect'),
        beginPath: rec('beginPath'),
        moveTo: rec('moveTo'),
        lineTo: rec('lineTo'),
        stroke: rec('stroke'),
        fill: rec('fill'),
        arc: rec('arc'),
        setLineDash: rec('setLineDash'),
        drawImage: rec('drawImage'),
        fillText: rec('fillText'),
        measureText: () => ({width: 72}),
    };
}

let lastCtx = null;
const origGetContext = HTMLCanvasElement.prototype.getContext;
beforeAll(() => {
    HTMLCanvasElement.prototype.getContext = function() {
        if(!this._mockCtx) this._mockCtx = makeCtx();
        lastCtx = this._mockCtx;
        return this._mockCtx;
    };
});
afterAll(() => {
    HTMLCanvasElement.prototype.getContext = origGetContext;
});

// uPlot stub for Ride Analysis tests
const made = [];
RideChart.uPlot = class {
    constructor(opts, data, el) {
        this.el = el; this.opts = opts; this.data = data;
        this.over = document.createElement('div');
        this.root = document.createElement('div');
        el.append(this.root);
        this.scales = {x: {}};
        made.push(this);
    }
    destroy() { this.root.remove(); }
    setSize() {}
    setSeries() {}
    setScale(k, s) { this.scales[k] = s; }
};
UPlotCard.uPlot = RideChart.uPlot;

const flush = () => new Promise(r => setTimeout(r, 0));

beforeEach(() => {
    document.body.innerHTML = '';
    made.length = 0;
    lastCtx = null;
    globalThis.requestAnimationFrame = cb => { cb(0); return 1; };
    globalThis.cancelAnimationFrame = () => {};
    Object.defineProperty(navigator, 'onLine', {value: false, configurable: true});
});

describe('Web Mercator helpers', () => {
    test('projectPoint maps equator/prime meridian to (0.5, 0.5) and clamps polar latitudes', () => {
        const origin = projectPoint(0, 0);
        expect(origin.x).toBeCloseTo(0.5, 6);
        expect(origin.y).toBeCloseTo(0.5, 6);

        const amsterdam = projectPoint(52.3676, 4.9041);
        expect(amsterdam.x).toBeGreaterThan(0.5);
        expect(amsterdam.y).toBeLessThan(0.5);

        const pole = projectPoint(90, 0);
        expect(Number.isFinite(pole.y)).toBe(true);
        expect(pole.y).toBeGreaterThanOrEqual(0);
    });

    test('fitBounds fits all points inside the padded canvas and tileRange returns valid tiles', () => {
        const pts = [
            {lat: 52.35, lon: 4.85},
            {lat: 52.37, lon: 4.90},
            {lat: 52.39, lon: 4.95},
        ];
        const view = fitBounds(pts, 400, 300, 24);
        expect(view.zoom).toBeGreaterThan(8);
        expect(view.zoom).toBeLessThan(18);
        for(const p of pts) {
            const c = view.toCanvas(p.lat, p.lon);
            expect(c.x).toBeGreaterThanOrEqual(20);
            expect(c.x).toBeLessThanOrEqual(380);
            expect(c.y).toBeGreaterThanOrEqual(20);
            expect(c.y).toBeLessThanOrEqual(280);
        }

        const tiles = tileRange(view);
        expect(tiles.length).toBeGreaterThan(0);
        for(const t of tiles) {
            expect(t.z).toBe(view.tileZoom);
            expect(t.x).toBeGreaterThanOrEqual(0);
            expect(t.y).toBeGreaterThanOrEqual(0);
            expect(t.size).toBeGreaterThan(0);
        }
    });

    test('tileUrl and tileRange support all map providers including API key and custom URL', () => {
        expect(tileUrl(12, 2099, 1461, false, 'standard')).toContain('World_Dark_Gray_Base/MapServer/tile/12/1461/2099');
        expect(tileUrl(12, 2099, 1461, true, 'standard')).toContain('World_Light_Gray_Base/MapServer/tile/12/1461/2099');
        expect(tileUrl(12, 2099, 1461, false, 'terrain')).toBe('https://a.tile.opentopomap.org/12/2099/1461.png');
        expect(tileUrl(12, 2099, 1461, false, 'cyclosm')).toBe('https://a.tile-cyclosm.openstreetmap.fr/cyclosm/12/2099/1461.png');
        expect(tileUrl(12, 2099, 1461, false, 'satellite')).toBe('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/12/1461/2099');
        expect(tileUrl(12, 2099, 1461, false, 'osm')).toBe('https://tile.openstreetmap.org/12/2099/1461.png');
        expect(tileUrl(12, 2099, 1461, false, 'mapy', {apiKey: ''})).toBeNull();
        expect(tileUrl(12, 2099, 1461, false, 'mapy', {apiKey: 'mapykey'})).toBe('https://api.mapy.com/v1/maptiles/outdoor/256/12/2099/1461?apikey=mapykey');
        expect(tileUrl(12, 2099, 1461, false, 'thunderforest', {apiKey: ''})).toBeNull();
        expect(tileUrl(12, 2099, 1461, false, 'thunderforest', {apiKey: 'secret'})).toBe('https://tile.thunderforest.com/cycle/12/2099/1461.png?apikey=secret');
        expect(tileUrl(12, 2099, 1461, false, 'custom', {
            customUrl: 'https://tiles.example.com/{z}/{x}/{y}.png?k={key}',
            apiKey: 'abc123',
        })).toBe('https://tiles.example.com/12/2099/1461.png?k=abc123');

        const closeView = fitBounds([{lat: 52.3676, lon: 4.9041}, {lat: 52.3677, lon: 4.9042}], 400, 300, 24);
        const terrainTiles = tileRange(closeView, 17);
        expect(terrainTiles.length).toBeGreaterThan(0);
        for(const t of terrainTiles) {
            expect(t.z).toBeLessThanOrEqual(17);
        }
    });
});

describe('<route-map> component', () => {
    test('setTrack, appendPoint, and setCursor draw cleanly without throwing', () => {
        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({
            points: [
                {lat: 52.360, lon: 4.880, power: 150},
                {lat: 52.365, lon: 4.890, power: 260},
                {lat: 52.370, lon: 4.900, power: 340},
            ],
            ftp: 250,
        });
        expect(map._points).toHaveLength(3);
        expect(lastCtx.calls.some(c => c[0] === 'stroke')).toBe(true);
        expect(lastCtx.calls.some(c => c[0] === 'arc')).toBe(true);

        map.appendPoint({lat: 52.375, lon: 4.910, power: 200});
        expect(map._points).toHaveLength(4);

        // Null Island is ignored
        map.appendPoint({lat: 0, lon: 0});
        expect(map._points).toHaveLength(4);

        const arcsBefore = lastCtx.calls.filter(c => c[0] === 'arc').length;
        map.setCursor({lat: 52.365, lon: 4.890});
        expect(map._cursor).toEqual({lat: 52.365, lon: 4.890});
        expect(lastCtx.calls.filter(c => c[0] === 'arc').length).toBeGreaterThan(arcsBefore);

        map.setCursor(null);
        expect(map._cursor).toBeNull();
    });

    test('computes grades and supports switching colormap overlays across all ride metrics', () => {
        const pts = [
            {lat: 52.3600, lon: 4.8800, power: 140, heartRate: 128, speed: 7.5, altitude: 10, distance: 0, cadence: 82},
            {lat: 52.3605, lon: 4.8800, power: 240, heartRate: 152, speed: 6.2, altitude: 14, distance: 55, cadence: 86},
            {lat: 52.3610, lon: 4.8800, power: 340, heartRate: 174, speed: 5.0, altitude: 20, distance: 110, cadence: 90},
            {lat: 52.3615, lon: 4.8800, power: 180, heartRate: 145, speed: 11.0, altitude: 16, distance: 165, cadence: 78},
        ];
        const grades = computeGrades(pts);
        expect(grades[1]).toBeGreaterThan(5);
        expect(grades[3]).toBeLessThan(-2);

        const colors = {accent: '#4C9AFF', zones: ['#1', '#2', '#3', '#4', '#5', '#6', '#7']};
        expect(colors.zones).toContain(colorForMetric('power', 250, {min: 100, max: 350}, colors, 250));
        expect(colorForMetric('grade', 10, {min: -12, max: 12}, colors)).toMatch(/^rgb\(/);
        expect(colorForMetric('speed', 30, {min: 15, max: 45}, colors)).toMatch(/^rgb\(/);
        expect(colorForMetric('elevation', 15, {min: 10, max: 20}, colors)).toMatch(/^rgb\(/);

        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({points: pts, ftp: 250});

        const availIds = map.availableMetrics().map(m => m.id);
        expect(availIds).toEqual(['power', 'heartRate', 'speed', 'grade', 'elevation', 'cadence', 'none']);
        expect(map.getMetric()).toBe('power');

        for(const id of ['heartRate', 'speed', 'grade', 'elevation', 'cadence', 'none']) {
            map.setMetric(id);
            expect(map.getMetric()).toBe(id);
            expect(map.$metricSelect.value).toBe(id);
        }
    });

    test('supports fullscreen mode with pan, zoom, and resetView', async () => {
        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({
            points: [
                {lat: 52.360, lon: 4.880, speed: 8},
                {lat: 52.370, lon: 4.900, speed: 10},
            ],
        });

        expect(map.full).toBe(false);
        expect(map.$zoomControls.hidden).toBe(true);

        await map.enterFull();
        expect(map.full).toBe(true);
        expect(map.classList.contains('is-full')).toBe(true);
        expect(map.$zoomControls.hidden).toBe(false);

        const baseZoom = map._lastView.zoom;
        const baseCx = map._lastView.cx;
        map.zoomBy(1.5);
        expect(map._panZoom.zoom).toBeCloseTo(baseZoom + 1.5, 4);

        map.panBy(60, -40);
        expect(map._panZoom.cx).not.toBeCloseTo(baseCx, 6);

        map.resetView();
        expect(map._panZoom).toBeNull();

        map.exitFull({fromBack: true});
        expect(map.full).toBe(false);
        expect(map.classList.contains('is-full')).toBe(false);
        expect(map.$zoomControls.hidden).toBe(true);
    });
});

describe('vector maps', () => {
    // a MapLibre stand-in: records the camera, loads at once
    const maps = [];
    class FakeMap {
        constructor(o) { this.o = o; this.cams = []; this.handlers = {}; maps.push(this); setTimeout(() => this.handlers.load?.(), 0); }
        on(ev, fn) { this.handlers[ev] = fn; }
        jumpTo(c) { this.cams.push(c); }
        resize() {}
        remove() { this.removed = true; }
    }
    beforeEach(() => { maps.length = 0; setVectorLoader(async () => ({Map: FakeMap})); });
    const online = on => Object.defineProperty(navigator, 'onLine', {value: on, configurable: true});
    const track = [{lat: 45.18, lon: 5.72}, {lat: 45.20, lon: 5.75}];

    test('a preview never starts a vector map of its own (a WebGL map each, ~16 to a browser): map tiles instead', async () => {
        online(true);
        const thumb = document.createElement('route-map');
        thumb.setAttribute('preview', '');
        document.body.append(thumb);
        thumb.setMapStyle('vector');
        thumb.setTrack({points: track});
        await flush(); await flush();
        expect(maps).toHaveLength(0);
        expect(thumb.querySelector('.rm-vector')).toBeNull();
        // the full map does
        const full = new RouteMap();
        document.body.append(full);
        full.setMapStyle('vector');
        full.setTrack({points: track});
        await flush(); await flush();
        expect(maps).toHaveLength(1);
        thumb.remove(); full.remove();
    });

    test('the canvas view becomes a MapLibre camera one zoom level lower', () => {
        const {x: cx, y: cy} = projectPoint(45.19, 5.73);
        const cam = cameraOf({cx, cy, zoom: 13});
        expect(cam.zoom).toBe(12);
        expect(cam.center[0]).toBeCloseTo(5.73, 6);
        expect(cam.center[1]).toBeCloseTo(45.19, 6);
    });

    test('styles: OpenFreeMap light and dark; MapTiler only with a key, and the key encoded', () => {
        expect(vectorStyleUrl('vector', true)).toBe('https://tiles.openfreemap.org/styles/liberty');
        expect(vectorStyleUrl('vector', false)).toBe('https://tiles.openfreemap.org/styles/dark');
        expect(vectorStyleUrl('maptiler', true, '')).toBeNull();
        expect(vectorStyleUrl('maptiler', true, ' a&b ')).toBe('https://api.maptiler.com/maps/outdoor-v4/style.json?key=a%26b');
        expect(vectorStyleUrl('osm', true)).toBeNull();
    });

    test('Vector: the map behind the canvas follows it, the canvas lets it show through, raster tiles are not fetched', async () => {
        online(true);
        const map = new RouteMap();
        document.body.append(map);
        map.setMapStyle('vector');
        map.setTrack({points: track});
        await flush(); await flush();
        expect(maps).toHaveLength(1);
        expect(maps[0].o).toMatchObject({interactive: false, style: expect.stringContaining('openfreemap')});
        expect(map.querySelector('.rm-vector')).toBe(map.firstElementChild);
        lastCtx.calls.length = 0;
        map.setCursor({lat: 45.19, lon: 5.73});
        expect(lastCtx.calls.some(c => c[0] === 'clearRect')).toBe(true);
        expect(lastCtx.calls.some(c => c[0] === 'drawImage')).toBe(false);
        expect(maps[0].cams.at(-1).center[1]).toBeCloseTo(45.19, 1);
        expect(lastCtx.calls.some(c => c[0] === 'fillText' && String(c[1]).includes('OpenFreeMap'))).toBe(true);

        // another style lets the vector map go
        map.setMapStyle('osm');
        expect(maps[0].removed).toBe(true);
        expect(map.querySelector('.rm-vector')).toBeNull();
    });

    test('offline, or MapTiler without a key: the plain grid, no vector map', async () => {
        online(false);
        const map = new RouteMap();
        document.body.append(map);
        map.setMapStyle('vector');
        map.setTrack({points: track});
        online(true);
        delete document.body.dataset.mapApiKey;
        map.setMapStyle('maptiler');
        await flush();
        expect(maps).toHaveLength(0);
        expect(map.querySelector('.rm-vector')).toBeNull();
    });

    test('MapLibre failing to load (no WebGL): the canvas carries on as before', async () => {
        setVectorLoader(async () => { throw new Error('no WebGL'); });
        online(true);
        const map = new RouteMap();
        document.body.append(map);
        map.setMapStyle('vector');
        map.setTrack({points: track});
        await flush(); await flush();
        lastCtx.calls.length = 0;
        map.setCursor({lat: 45.19, lon: 5.73});
        expect(lastCtx.calls.some(c => c[0] === 'fillRect')).toBe(true);
        expect(lastCtx.calls.some(c => c[0] === 'clearRect')).toBe(false);
    });
});

describe('<ride-map> tile', () => {
    test('shows empty state initially, updates on gps:fix, and resets on next ride after watch:stopped', () => {
        expect(RIDE_TILES.some(t => t.id === 'map')).toBe(true);

        const tile = new RideMap();
        document.body.append(tile);
        const empty = tile.querySelector('[data-rm-empty]');
        expect(empty.hidden).toBe(false);
        expect(empty.textContent).toMatch(/Turn on GPS/i);

        xf.dispatch('gps:fix', {lat: 52.3676, lon: 4.9041, accuracy: 6});
        expect(empty.hidden).toBe(true);
        expect(tile.$map._points).toHaveLength(1);
        expect(tile.querySelector('[data-rm-meta]').textContent).toContain('±6 m');

        xf.dispatch('gps:fix', {lat: 52.3700, lon: 4.9100, accuracy: 5});
        expect(tile.$map._points).toHaveLength(2);
        expect(tile.querySelector('[data-rm-meta]').textContent).toMatch(/m · ±5 m/);

        xf.dispatch('watch:stopped');
        // Trail stays visible after stopping until the next ride's fix arrives
        expect(tile.$map._points).toHaveLength(2);

        xf.dispatch('gps:fix', {lat: 52.3800, lon: 4.9200, accuracy: 4});
        expect(tile.$map._points).toHaveLength(1);
    });

    test('draws a .fit course track when db:workout carries GPS points', () => {
        const semi = deg => Math.round(deg * 2147483648 / 180);
        const tile = new RideMap();
        document.body.append(tile);

        xf.dispatch('db:workout', {
            workout: {
                points: [
                    {position_lat: semi(52.36), position_long: semi(4.88)},
                    {position_lat: semi(52.37), position_long: semi(4.90)},
                ],
            },
        });
        expect(tile.$map._course).toHaveLength(2);
        expect(tile.querySelector('[data-rm-empty]').hidden).toBe(true);
    });
});

describe('Ride Analysis route map integration', () => {
    const summary = {
        id: 'gps-1', name: 'Outdoor Loop', day: '2026-11-20',
        start: Date.UTC(2026, 10, 20, 8), duration: 600, tss: 40, np: 220, if: 0.88, avgHr: 145,
    };

    function openPageWithRide(ride) {
        RidePage.source = {
            summary: async () => summary,
            ride: async () => ({ride}),
            context: async () => ({ftp: 250, weight: 75, wprime: 20000, lthr: 170, workout: null, summaries: [summary]}),
        };
        document.body.innerHTML = '<ride-page></ride-page>';
        return document.querySelector('ride-page');
    }

    test('renders <route-map> for GPS rides and updates cursor on ride-chart:cursor', async () => {
        const base = rideOf(workout());
        base.samples.forEach((s, i) => {
            s.lat = 52.36 + i * 0.0001;
            s.lon = 4.88 + i * 0.0001;
        });
        const page = openPageWithRide({...base, laps: []});
        await page.open('gps-1');
        await flush();

        const map = page.querySelector('route-map.rp-map');
        expect(map).not.toBeNull();
        expect(map._points.length).toBeGreaterThan(2);

        const chart = page.querySelector('ride-chart');
        // the map comes first, then the charts
        expect(map.compareDocumentPosition(chart) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
        chart.dispatchEvent(new CustomEvent('ride-chart:cursor', {detail: {index: 10}, bubbles: true}));
        expect(map._cursor).toEqual({lat: base.samples[10].lat, lon: base.samples[10].lon});

        chart.dispatchEvent(new CustomEvent('ride-chart:cursor', {detail: {index: null}, bubbles: true}));
        expect(map._cursor).toBeNull();
    });

    test('hides <route-map> for indoor rides without GPS coordinates', async () => {
        const base = rideOf(workout());
        const page = openPageWithRide({...base, laps: []});
        await page.open('gps-1');
        await flush();

        expect(page.querySelector('route-map')).toBeNull();
    });
});

describe('full screen: a chart along the foot', () => {
    test('the lines have the activity chart\'s colours', async () => {
        const map = new RouteMap();
        map.style.cssText = '--hr: #c00001; --cadence: #c00002; --zone-2: #c00003; --muted: #c00004';
        document.body.append(map);
        map.setTrack({points: climb, ftp: 200});
        await map.enterFull();
        const at = metric => { map.setMetric(metric); map._showChart(); return map._chart.colors.metric; };
        expect(map._chart.colors.muted).toBe('#c00004');
        expect(at('heartRate')).toBe('#c00001');
        expect(at('cadence')).toBe('#c00002');
        expect(at('speed')).toBe('#c00003');
        expect(typeof at('power')).toBe('function');   // zone by zone, as in the activity's power line
        map.exitFull({fromBack: true});
    });

    const climb = Array.from({length: 50}, (_, i) => ({lat: 45.2 + i * 0.001, lon: 5.7, altitude: 200 + i * 4, power: 150 + (i % 5) * 20, heartRate: 140 + i % 9, cadence: 80 + i % 7, speed: 4 + i % 3}));

    test('the heights and the trace colouring along the distance; a touch puts the marker on the map; gone again after', async () => {
        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({points: climb});
        await map.enterFull();
        const chart = map._chart;
        expect(chart.el.hidden).toBe(false);
        const series = map._chartSeries();
        expect(series.dist[0]).toBe(0);
        expect(series.dist.at(-1)).toBeGreaterThan(5400);
        expect(series.alt.at(-1)).toBe(396);
        expect(series.metric.values[1]).toBe(170);
        chart.onPick(10);
        expect(map._cursor).toEqual({lat: climb[10].lat, lon: climb[10].lon});
        map.exitFull({fromBack: true});
        expect(chart.el.hidden).toBe(true);
        expect(map._cursor).toBeNull();
    });

    test('the trace fitted in the space above the chart: the same zoom, its middle moved up by half the chart', async () => {
        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({points: climb});
        await map.enterFull();
        Object.defineProperty(map._chart, 'height', {get: () => 200});
        const above = map._fitAbove(climb, 400, 800, 24);
        const plain = fitBounds(climb, 400, 600, 24);
        expect(above.zoom).toBe(plain.zoom);
        // the trace's middle lands in the middle of the 600 px above the chart
        const mid = above.toCanvas((climb[0].lat + climb.at(-1).lat) / 2, 5.7);
        expect(mid.y).toBeCloseTo(300, 0);
        map.exitFull({fromBack: true});
        expect(map._fitAbove(climb, 400, 800, 24).zoom).toBe(fitBounds(climb, 400, 800, 24).zoom);
    });

    test('a line without heights takes a profile given to it; nothing to show: no chart', async () => {
        const map = new RouteMap();
        document.body.append(map);
        map.setTrack({points: [{lat: 45.2, lon: 5.7}, {lat: 45.21, lon: 5.7}, {lat: 45.22, lon: 5.7}]});
        await map.enterFull();
        expect(map._chart.el.hidden).toBe(true);
        map.setProfile([100, 150, 300]);
        expect(map._chart.el.hidden).toBe(false);
        expect(map._chartSeries().alt).toEqual([100, 150, 300]);
        map.exitFull({fromBack: true});
    });
});
