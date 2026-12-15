/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';

// Cards given data together (a page's push) don't each read the layout as
// they are written: whether a card is on screen is read once in the next
// frame, before it is painted; cards off screen plot when they come into view

let frames, observers, made, reads;

beforeEach(() => {
    frames = [];
    observers = [];
    made = 0;
    reads = 0;
    global.requestAnimationFrame = (fn) => { frames.push(fn); return frames.length; };
    global.cancelAnimationFrame = (id) => { frames[id - 1] = null; };
    global.IntersectionObserver = class { constructor(cb) { this.cb = cb; observers.push(this); } observe(el) { this.el = el; } disconnect() { this.gone = true; } };
    UPlotCard.uPlot = class {
        constructor(opts, data, el) { made++; this.over = document.createElement('div'); this.root = document.createElement('div'); el.append(this.root); this.cursor = {}; this.series = opts.series; }
        destroy() { this.root.remove(); }
        setSize() {}
        setScale() {}
    };
    UPlotCard.uPlot.paths = {bars: () => () => null};
});

afterEach(() => {
    delete global.IntersectionObserver;
    delete global.requestAnimationFrame;
    delete global.cancelAnimationFrame;
});

class VisCard extends UPlotCard {
    head() { return '<h2 class="card__title">Test</h2>'; }
    chart() {
        return {model: {x: [1795000000, 1795086400], series: [{label: 'A', color: '#fff', values: [1, 2]}]}, readout: () => ({title: '', rows: [], more: []})};
    }
    getBoundingClientRect() {
        reads++;
        const top = Number(this.dataset.top);
        return {width: 300, height: 200, top, bottom: top + 200};
    }
}
customElements.define('vis-uplot-card', VisCard);

const flush = () => { const f = frames; frames = []; for(const fn of f) fn?.(); };

test('no layout read while the cards are written; the one on screen plotted in the next frame, the others when they come into view', () => {
    document.body.innerHTML = '<vis-uplot-card data-top="0"></vis-uplot-card><vis-uplot-card data-top="3000"></vis-uplot-card><vis-uplot-card data-top="6000"></vis-uplot-card>';
    const cards = [...document.querySelectorAll('vis-uplot-card')];
    for(const c of cards) c.data = {x: 1};
    for(const c of cards) c.data = {x: 2};      // given again in the same frame: still one check each
    expect(reads).toBe(0);
    expect(made).toBe(0);
    expect(frames.filter(Boolean)).toHaveLength(3);
    flush();
    expect(reads).toBe(3);
    expect(made).toBe(1);
    expect(cards[0].plot).toBeTruthy();
    expect(cards[1].plot).toBeNull();
    // the second scrolls into view
    observers[1].cb([{isIntersecting: true}]);
    expect(made).toBe(2);
    expect(cards[1].plot).toBeTruthy();
    // data again: a card that was on screen plots at once, no check
    reads = 0;
    cards[0].data = {x: 3};
    expect(made).toBe(3);
    expect(reads).toBe(0);
});

test('a card taken off the page before its frame: nothing drawn', () => {
    document.body.innerHTML = '<vis-uplot-card data-top="0"></vis-uplot-card>';
    const card = document.querySelector('vis-uplot-card');
    card.data = {x: 1};
    card.remove();
    flush();
    expect(made).toBe(0);
});
