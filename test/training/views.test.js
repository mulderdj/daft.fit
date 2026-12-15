/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import { UPlotCard } from '../../src/views/training/uplot-chart.js';
import { ftpNudge } from '../../src/views/training/progress-cards.js';
import { syncCounts, sportLabel, garminCounts, loadTag } from '../../src/views/training/format.js';
import '../../src/views/training/health-card.js';
import '../../src/views/training/hr-thresholds.js';
import { weekAtTop } from '../../src/views/training/calendar.js';
import '../../src/views/training/day-dialog.js';
import '../../src/views/training/form-card.js';

const today = '2026-11-25';
const workout = (id, name) => ({id, meta: {name}, intervals: [{duration: 3600, steps: [{duration: 3600, power: 0.79}]}]});
const data = {
    today,
    summaries: [{id: 'r1', day: '2026-11-24', name: 'Sweet spot', duration: 3900, tss: 70, start: 0}],
    plan: [
        {id: 'p1', day: '2026-11-24', workout: workout('w1', 'Sweet spot'), rideId: 'r1', deleted: false},
        {id: 'p2', day: '2026-11-23', workout: workout('w2', 'Endurance'), rideId: null, deleted: false},
        {id: 'p3', day: '2026-11-27', workout: workout('w3', 'VO2 max'), rideId: null, deleted: false},
    ],
    workouts: [workout('a', 'Sweet spot 2x20'), workout('b', 'VO2 max 5x4'), workout('c', 'Endurance 90')],
};

function calendar(layout) {
    document.body.innerHTML = `<training-calendar layout="${layout}"></training-calendar>`;
    const el = document.querySelector('training-calendar');
    el.data = data;
    return el;
}

describe('the day dialog and ride analysis', () => {
    test('every activity has Analyse, which opens its page', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.open('2026-11-24', data);
        const b = el.querySelector('[data-analyse="r1"]');
        expect(b.textContent).toMatch(/Analyse/);
        b.click();
        expect(location.hash).toBe('#ride=r1');
    });
});

describe('calendar', () => {
    test('moved to another place on the page (a layout edit), it keeps its month and steps once', () => {
        const el = calendar('desktop');
        const month = () => el.querySelector('.cal-days, .cal-grid')?.parentElement && el.textContent.match(/(January|February|March|April|May|June|July|August|September|October|November|December) \d{4}/)?.[0];
        const before = month();
        const box = document.createElement('div');
        document.body.append(box);
        expect(() => box.append(el)).not.toThrow();
        expect(month()).toBe(before);
        el.querySelector('[data-nav="next"]').click();
        expect(month()).toBe('December 2026');
    });

    test('a continuous week list on a phone: this week first (the page head stays in view), 8 after', () => {
        const el = calendar('phone');
        expect([...el.querySelectorAll('.cal-wk')].map(w => w.dataset.wk)).toEqual(
            ['2026-11-23', '2026-11-30', '2026-12-07', '2026-12-14', '2026-12-21', '2026-12-28',
             '2027-01-04', '2027-01-11', '2027-01-18']);
        expect(el.querySelectorAll('.cal-day')).toHaveLength(63);
        expect(el.querySelectorAll('.cal-wk[data-wk="2026-11-23"] .cal-day')).toHaveLength(7);
        expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 23 – Nov 29, 2026/);
    });

    test('a month grid on wider screens', () => {
        const el = calendar('desktop');
        expect(el.querySelectorAll('.cal-day')).toHaveLength(42);
        expect(el.querySelector('.cal-title').textContent).toMatch(/November 2026/);
    });

    test('done, missed and planned entries', () => {
        const el = calendar('phone');
        const done = el.querySelector('.cal-day[data-day="2026-11-24"]');
        expect(done.textContent).toMatch(/done/);
        expect(done.textContent).toMatch(/planned 62 \/ actual 70 TSS/);
        expect(el.querySelector('.cal-day[data-day="2026-11-23"]').textContent).toMatch(/missed/);
        expect(el.querySelector('.cal-day[data-day="2026-11-27"]').textContent).toMatch(/planned/);
    });

    test('next week', () => {
        const el = calendar('phone');
        el.querySelector('[data-nav="next"]').click();
        expect(el.querySelector('.cal-day[data-day="2026-11-30"]')).not.toBeNull();
        expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 30 – Dec 6, 2026/);
    });

    test('opening a day', () => {
        const el = calendar('phone');
        const days = [];
        el.addEventListener('day-open', e => days.push(e.detail.day));
        el.querySelector('.cal-day[data-day="2026-11-27"] .cal-open').click();
        expect(days).toEqual(['2026-11-27']);
    });
});

describe('calendar through the years', () => {
    // two years of history: a ride every 3 days in 2024, a few in 2025
    const history = [];
    for(let i = 0; i < 366; i += 3) {
        const d = new Date(2024, 0, 1 + i, 12);
        const day = `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
        history.push({id: `h${i}`, day, name: 'Base', duration: 3600, tss: 40 + (i % 5) * 30, start: i});
    }
    history.push({id: 'y1', day: '2025-06-10', name: 'Long', duration: 18000, tss: 300, start: 1});
    const years = {...data, summaries: [...data.summaries, ...history]};

    function cal(layout) {
        document.body.innerHTML = `<training-calendar layout="${layout}"></training-calendar>`;
        const el = document.querySelector('training-calendar');
        el.data = years;
        return el;
    }

    afterEach(() => localStorage.clear());
    // jsdom does not scroll: a stand-in the tests can spy on
    HTMLElement.prototype.scrollIntoView ??= function() {};

    // jsdom has no layout: the list's scroller 600 px high from 100 px down
    // the screen, weeks 400 px tall one under the other, year rows 30 px;
    // scrollTop works. Returns the undo.
    function layout() {
        const SC_TOP = 100, WK = 400, ROW = 30;
        const tops = new WeakMap(), undo = [];
        const define = (proto, key, desc) => {
            const old = Object.getOwnPropertyDescriptor(proto, key);
            Object.defineProperty(proto, key, {configurable: true, ...desc});
            undo.push(() => old ? Object.defineProperty(proto, key, old) : delete proto[key]);
        };
        define(HTMLElement.prototype, 'scrollTop', {get() { return tops.get(this) ?? 0; }, set(v) { tops.set(this, Math.max(0, v)); }});
        define(Element.prototype, 'getClientRects', {value() { return [{}]; }});
        define(Element.prototype, 'getBoundingClientRect', {value() {
            const sc = this.closest('.cal-scroll');
            let top = 0, h = 0;
            if(this === sc) { top = SC_TOP; h = 600; }
            else if(this.classList.contains('cal-wk')) { top = SC_TOP + [...this.parentElement.children].indexOf(this) * WK - sc.scrollTop; h = WK; }
            else if(this.classList.contains('cal-yday') && sc) { top = SC_TOP + (Number(this.style.gridRow) - 1) * ROW - sc.scrollTop; h = ROW - 2; }
            return /** @type {DOMRect} */ ({top, bottom: top + h, left: 0, right: 0, width: 0, height: h});
        }});
        return () => undo.reverse().forEach(f => f());
    }

    test('the title opens a picker with every year that has activities, newest first', () => {
        const el = cal('desktop');
        el.querySelector('[data-jump-open]').click();
        const dlg = document.querySelector('dialog.cal-picker');
        expect(dlg.open).toBe(true);
        expect([...dlg.querySelectorAll('.cal-picker__ytitle')].map(h => h.textContent)).toEqual(['2026', '2025', '2024']);
        expect(dlg.querySelectorAll('[data-jump]')).toHaveLength(36);
        // the month in view is marked and has focus
        const current = dlg.querySelector('[aria-current]');
        expect(current.dataset.jump).toBe('2026-11');
        expect(document.activeElement).toBe(current);
        // counts and TSS in words, not only a shade
        const june = dlg.querySelector('[data-jump="2025-06"]');
        expect(june.textContent).toContain('1 activity');
        expect(june.getAttribute('aria-label')).toBe('June 2025: 1 activity, 300 TSS');
        expect(dlg.querySelector('[data-jump="2025-01"]').className).toContain('cal-lvl-0');
        expect(june.className).not.toContain('cal-lvl-0');
    });

    test('picking a month shows it and closes the picker', () => {
        const el = cal('desktop');
        el.querySelector('[data-jump-open]').click();
        document.querySelector('[data-jump="2024-03"]').click();
        expect(document.querySelector('dialog.cal-picker').open).toBe(false);
        expect(el.anchor).toBe('2024-03-01');
        expect(el.querySelector('.cal-title').textContent).toMatch(/March 2024/);
        expect(el.querySelector('.cal-day[data-day="2024-03-04"] .cal-ride')).not.toBeNull();
    });

    test('on a phone the picked month opens at its first week that is mostly in it', () => {
        const undo = layout();
        try {
            const el = cal('phone');
            el.querySelector('[data-jump-open]').click();
            document.querySelector('[data-jump="2024-09"]').click();     // 1 Sep 2024 is a Sunday
            expect(el.querySelector('.cal-title').textContent).toMatch(/Sep 2 – Sep 8, 2024/);
            // a new window: that week first, at the top of the list
            expect(el.topWeek()).toEqual({week: '2024-09-02', top: 100});
            expect(el.querySelector('.cal-wk[data-wk="2024-09-02"] .cal-day[data-day="2024-09-02"]')).not.toBeNull();
            expect(el.querySelectorAll('.cal-wk')).toHaveLength(9);
            el.querySelector('[data-jump-open]').click();
            document.querySelector('[data-jump="2025-01"]').click();     // 1 Jan 2025 is a Wednesday: its own week
            expect(el.topWeek().week).toBe('2024-12-30');
            expect(el.querySelector('.cal-title').textContent).toMatch(/Dec 30 – Jan 5, 2025/);
        } finally {
            undo();
        }
    });

    test('in Year view a month from the picker shows that year, still in Year view', () => {
        const el = cal('phone');
        el.querySelector('[data-mode="year"]').click();
        el.querySelector('[data-jump-open]').click();
        document.querySelector('[data-jump="2024-03"]').click();
        expect(el.mode).toBe('year');
        expect(el.anchor).toBe('2024-03-01');
        expect(el.querySelector('.cal-title').textContent).toMatch(/2024/);
        expect(el.querySelector('.cal-year')).not.toBeNull();
        // a month name in the year still opens that month in the week list
        el.querySelector('.cal-ymonth[data-month="2024-06"]').click();
        expect(el.mode).toBe('days');
    });

    test('Escape closes the picker', () => {
        const el = cal('desktop');
        el.querySelector('[data-jump-open]').click();
        const dlg = document.querySelector('dialog.cal-picker');
        dlg.dispatchEvent(new KeyboardEvent('keydown', {key: 'Escape', bubbles: true}));
        expect(dlg.open).toBe(false);
        expect(el.anchor).toBe(today);
    });

    test('year view: a cell per day, shaded by TSS, plan days outlined, totals in the title', () => {
        const el = cal('desktop');
        el.querySelector('[data-mode="year"]').click();
        expect(el.querySelectorAll('.cal-yday[data-day]')).toHaveLength(365);
        expect(el.querySelector('.cal-title').textContent).toMatch(/2026/);
        expect(el.querySelector('.cal-year-totals').textContent).toBe('1 activity · 1.1 h · 70 TSS');
        expect(el.querySelector('[data-day="2026-11-24"]').className).toContain('cal-lvl-2');
        expect(el.querySelector('[data-day="2026-11-25"]').className).toContain('cal-lvl-0');
        expect(el.querySelector('[data-day="2026-11-27"]').classList.contains('has-plan')).toBe(true);
        expect(el.querySelectorAll('.cal-ymonth')).toHaveLength(12);
        // a leap year, and every step from TSS
        el.querySelector('[data-nav="prev"]').click();
        el.querySelector('[data-nav="prev"]').click();
        expect(el.querySelectorAll('.cal-yday[data-day]')).toHaveLength(366);
        const levels = new Set([...el.querySelectorAll('.cal-yday[data-day]')].map(c => c.className.match(/cal-lvl-(\d)/)[1]));
        expect([...levels].sort()).toEqual(['0', '1', '2', '3', '4']);
        expect(el.querySelector('[data-day="2024-01-01"]').getAttribute('aria-label')).toMatch(/1 activity, 40 TSS/);
    });

    test('year view: a day opens it, a month label shows that month', () => {
        const el = cal('desktop');
        el.querySelector('[data-mode="year"]').click();
        const days = [];
        el.addEventListener('day-open', e => days.push(e.detail.day));
        el.querySelector('.cal-yday[data-day="2026-03-14"]').click();
        expect(days).toEqual(['2026-03-14']);
        el.querySelector('.cal-ymonth[data-month="2026-03"]').click();
        expect(el.mode).toBe('days');
        expect(el.querySelector('.cal-title').textContent).toMatch(/March 2026/);
    });

    test('the mode is kept on this device; the default is the week list / month grid', () => {
        expect(cal('phone').querySelectorAll('.cal-wk')).toHaveLength(9);
        cal('phone').querySelector('[data-mode="year"]').click();
        const again = cal('phone');
        expect(again.querySelector('.cal-year')).not.toBeNull();
        expect(again.querySelector('[data-mode="year"]').getAttribute('aria-pressed')).toBe('true');
        again.querySelector('[data-mode="days"]').click();
        expect(cal('phone').querySelectorAll('.cal-wk')).toHaveLength(9);
    });

    const touch = (el, type, x, y, target = el) => {
        const e = new Event(type, {bubbles: true});
        const p = [{clientX: x, clientY: y}];
        Object.defineProperty(e, type === 'touchend' ? 'changedTouches' : 'touches', {value: p});
        target.dispatchEvent(e);
    };

    test('a horizontal swipe steps; a vertical one or one on the heatmap does not', () => {
        const el = cal('desktop');
        const nav = jest.spyOn(el, 'navigate');
        const body = el.querySelector('.cal-days');
        touch(el, 'touchstart', 200, 100, body); touch(el, 'touchend', 100, 110, body);
        expect(nav).toHaveBeenLastCalledWith('next');
        touch(el, 'touchstart', 100, 100, el.querySelector('.cal-days')); touch(el, 'touchend', 200, 90, el.querySelector('.cal-days'));
        expect(nav).toHaveBeenLastCalledWith('prev');
        nav.mockClear();
        touch(el, 'touchstart', 100, 100, el.querySelector('.cal-days')); touch(el, 'touchend', 160, 300, el.querySelector('.cal-days'));
        touch(el, 'touchstart', 100, 100, el.querySelector('.cal-days')); touch(el, 'touchend', 120, 100, el.querySelector('.cal-days'));
        expect(nav).not.toHaveBeenCalled();
        el.querySelector('[data-mode="year"]').click();
        const scroll = el.querySelector('.cal-year-scroll .cal-yday');
        touch(el, 'touchstart', 300, 100, scroll); touch(el, 'touchend', 100, 100, scroll);
        expect(nav).not.toHaveBeenCalled();
    });

    test('the continuous week list scrolls: a swipe does not step it; the phone year does', () => {
        const el = cal('phone');
        const nav = jest.spyOn(el, 'navigate');
        const body = el.querySelector('.cal-days');
        touch(el, 'touchstart', 200, 100, body); touch(el, 'touchend', 100, 110, body);
        expect(nav).not.toHaveBeenCalled();
        el.querySelector('[data-mode="year"]').click();
        const cell = el.querySelector('.cal-yday');
        touch(el, 'touchstart', 200, 100, cell); touch(el, 'touchend', 100, 110, cell);
        expect(nav).toHaveBeenLastCalledWith('next');
    });

    test('the list scrolls in the card: earlier weeks load near its top, later ones near its end, the view stays put', () => {
        const made = [];
        global.IntersectionObserver = class { constructor(cb, opts) { this.cb = cb; this.opts = opts; made.push(this); } observe() {} unobserve() {} disconnect() {} };
        const undo = layout();
        const page = jest.spyOn(window, 'scrollBy').mockImplementation(() => {});
        const into = jest.spyOn(HTMLElement.prototype, 'scrollIntoView');
        try {
            const el = cal('phone');
            const sc = el.querySelector('.cal-scroll');
            // the bar stays out of the scroller; the scroller is the root
            expect(sc.contains(el.querySelector('.cal-bar'))).toBe(false);
            expect(el.classList.contains('cal--fill')).toBe(true);
            expect(el.querySelector('[data-earlier]')).toBeNull();
            const io = made.at(-1);
            expect(io.opts.root).toBe(sc);
            const early = sc.querySelector('.cal-less'), late = sc.querySelector('.cal-more');
            expect(sc.firstElementChild).toBe(early);
            expect(sc.lastElementChild).toBe(late);
            const wks = () => [...el.querySelectorAll('.cal-wk')].map(w => w.dataset.wk);
            // opening: this week first, at the top
            expect(sc.scrollTop).toBe(0);
            expect(el.topWeek()).toEqual({week: '2026-11-23', top: 100});
            // near the top: four weeks before it, and this week stays where it was
            io.cb([{target: early, isIntersecting: true}]);
            expect(wks()).toHaveLength(13);
            expect(wks()[0]).toBe('2026-10-26');
            expect(sc.scrollTop).toBe(4 * 400);
            expect(el.topWeek()).toEqual({week: '2026-11-23', top: 100});
            expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 23 – Nov 29, 2026/);
            // near the end: four after
            io.cb([{target: late, isIntersecting: true}]);
            expect(wks()).toHaveLength(17);
            expect(wks().at(-1)).toBe('2027-02-15');
            expect(sc.scrollTop).toBe(4 * 400);
            // at most 30: dropped on top, the view still stays
            for(let i = 0; i < 4; i++) io.cb([{target: late, isIntersecting: true}]);
            expect(wks()).toHaveLength(30);
            expect(el.topWeek()).toEqual({week: '2026-11-23', top: 100});
            // not near: nothing
            io.cb([{target: early, isIntersecting: false}]);
            expect(wks()).toHaveLength(30);
            // the page itself never scrolled
            expect(page).not.toHaveBeenCalled();
            expect(into).not.toHaveBeenCalled();
        } finally {
            page.mockRestore();
            into.mockRestore();
            undo();
            delete global.IntersectionObserver;
        }
    });

    test('the week list loads earlier and later weeks, and keeps at most 30', () => {
        const el = cal('phone');
        const wks = () => [...el.querySelectorAll('.cal-wk')].map(w => w.dataset.wk);
        el.loadEarlier();
        expect(wks()).toHaveLength(13);
        expect(wks()[0]).toBe('2026-10-26');
        expect(el.querySelectorAll('.cal-wk[data-wk="2026-10-26"] .cal-day')).toHaveLength(7);
        el.loadLater();
        expect(wks()).toHaveLength(17);
        expect(wks().at(-1)).toBe('2027-02-15');
        // in order, one of each
        expect(wks()).toEqual([...new Set(wks())].sort());
        for(let i = 0; i < 5; i++) el.loadLater();
        expect(wks()).toHaveLength(30);
        expect(wks().at(-1)).toBe('2027-07-05');
        expect(el.range).toEqual({first: wks()[0], last: '2027-07-05'});
        for(let i = 0; i < 10; i++) el.loadEarlier();
        expect(wks()).toHaveLength(30);
        expect(el.range.first).toBe(wks()[0]);
        expect(el.range.last).toBe(wks().at(-1));
        expect(wks()).toEqual([...new Set(wks())].sort());
        // a data refresh keeps the weeks in the page
        const before = wks();
        el.data = {...years};
        expect(wks()).toEqual(before);
    });

    test('the title follows the week at the top, under the bar', () => {
        const weeks = [{week: 'a', bottom: 40}, {week: 'b', bottom: 125}, {week: 'c', bottom: 600}];
        expect(weekAtTop(weeks, 0)).toBe('a');
        expect(weekAtTop(weeks, 120)).toBe('c');     // b shows 5 px only
        expect(weekAtTop(weeks, 100)).toBe('b');
        expect(weekAtTop(weeks, 900)).toBe('c');
        expect(weekAtTop([], 0)).toBeNull();
        const el = cal('phone');
        // jsdom has no layout: give the weeks a place
        const tops = {'2026-11-30': [-300, 50], '2026-12-07': [50, 400]};
        for(const w of el.querySelectorAll('.cal-wk')) {
            const [top, bottom] = tops[w.dataset.wk] ?? (w.dataset.wk < '2026-11-30' ? [-2000, -300] : [400, 2000]);
            w.getBoundingClientRect = () => /** @type {DOMRect} */ ({top, bottom});
        }
        // not shown (another page scrolls the window): the title stays
        el.followScroll();
        expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 23 – Nov 29, 2026/);
        el.getClientRects = () => /** @type {DOMRectList} */ (/** @type {unknown} */ ([{}]));
        el.followScroll();
        expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 30 – Dec 6, 2026/);
        // › steps from the week in view
        el.querySelector('[data-nav="next"]').click();
        expect(el.querySelector('.cal-title').textContent).toMatch(/Dec 7 – Dec 13, 2026/);
    });

    test('Today and ‹ › scroll the list (not the page) to a week; one far away gets a new window', () => {
        const undo = layout();
        const page = jest.spyOn(window, 'scrollBy').mockImplementation(() => {});
        const into = jest.spyOn(HTMLElement.prototype, 'scrollIntoView');
        try {
            const el = cal('phone');
            const sc = () => el.querySelector('.cal-scroll');
            el.querySelector('[data-nav="prev"]').click();
            // earlier weeks first (it was the first), then that week at the top
            expect(el.querySelectorAll('.cal-wk')).toHaveLength(13);
            expect(el.topWeek()).toEqual({week: '2026-11-16', top: 100});
            expect(sc().scrollTop).toBe(3 * 400);
            for(let i = 0; i < 3; i++) el.querySelector('[data-nav="prev"]').click();
            expect(el.topWeek()).toEqual({week: '2026-10-26', top: 100});
            expect(el.querySelector('.cal-wk').dataset.wk).toBe('2026-09-28');
            el.querySelector('[data-nav="today"]').click();
            expect(el.topWeek()).toEqual({week: '2026-11-23', top: 100});
            expect(el.querySelector('.cal-title').textContent).toMatch(/Nov 23 – Nov 29, 2026/);
            el.querySelector('[data-nav="next"]').click();
            expect(el.topWeek()).toEqual({week: '2026-11-30', top: 100});
            el.showWeek('2024-05-15');
            expect(el.querySelectorAll('.cal-wk')).toHaveLength(9);
            expect(el.querySelector('.cal-wk').dataset.wk).toBe('2024-05-13');
            expect(el.topWeek()).toEqual({week: '2024-05-13', top: 100});
            expect(sc().scrollTop).toBe(0);
            expect(page).not.toHaveBeenCalled();
            expect(into).not.toHaveBeenCalled();
        } finally {
            page.mockRestore();
            into.mockRestore();
            undo();
        }
    });

    test('the title follows the list as it scrolls', async () => {
        const undo = layout();
        try {
            const el = cal('phone');
            const sc = el.querySelector('.cal-scroll');
            sc.scrollTop = 2 * 400 + 100;      // the third week's top 100 px above the top
            sc.dispatchEvent(new Event('scroll'));
            await new Promise(r => requestAnimationFrame(r));
            expect(el.querySelector('.cal-title').textContent).toMatch(/Dec 7 – Dec 13, 2026/);
            sc.scrollTop = 3 * 400 - 4;        // 4 px of the third week left: the fourth
            sc.dispatchEvent(new Event('scroll'));
            await new Promise(r => requestAnimationFrame(r));
            expect(el.querySelector('.cal-title').textContent).toMatch(/Dec 14 – Dec 20, 2026/);
        } finally {
            undo();
        }
    });

    test('the phone year scrolls to the month once it is on screen with data, then not on a refresh', () => {
        const undo = layout();
        try {
            cal('phone').querySelector('[data-mode="year"]').click();      // kept on this device
            document.body.innerHTML = '<training-calendar layout="phone"></training-calendar>';
            const el = document.querySelector('training-calendar');
            // connected before the data; the first data is empty
            el.data = {today: '2026-12-15', summaries: [], plan: []};
            const sc = () => el.querySelector('.cal-scroll');
            const dec = Number(el.querySelector('.cal-yday[data-day="2026-12-01"]').style.gridRow);
            expect(sc().scrollTop).toBe((dec - 1) * 30 - 4);
            el.data = {...years, today: '2026-12-15'};
            expect(sc().scrollTop).toBe((dec - 1) * 30 - 4);
            // the rider scrolls; a data refresh leaves it there
            sc().scrollTop = 120;
            sc().dispatchEvent(new Event('scroll'));
            el.data = {...years, today: '2026-12-15'};
            expect(sc().scrollTop).toBe(120);
            // ‹ (the year before): to its month again
            el.querySelector('[data-nav="prev"]').click();
            expect(el.querySelector('.cal-title').textContent).toMatch(/2025/);
            const dec25 = Number(el.querySelector('.cal-yday[data-day="2025-12-01"]').style.gridRow);
            expect(sc().scrollTop).toBe((dec25 - 1) * 30 - 4);
            el.querySelector('[data-nav="today"]').click();
            expect(sc().scrollTop).toBe((dec - 1) * 30 - 4);
        } finally {
            undo();
        }
    });

    test('the phone year waits for the page to show before it scrolls to the month', () => {
        cal('phone').querySelector('[data-mode="year"]').click();      // kept on this device
        document.body.innerHTML = '<training-calendar layout="phone"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = {...years, today: '2026-12-15'};      // jsdom: not laid out (a hidden page)
        const undo = layout();
        try {
            const sc = el.querySelector('.cal-scroll');
            expect(sc.scrollTop).toBe(0);
            el.reshow();
            const dec = Number(el.querySelector('.cal-yday[data-day="2026-12-01"]').style.gridRow);
            expect(sc.scrollTop).toBe((dec - 1) * 30 - 4);
            // shown again later: where the rider left it
            sc.scrollTop = 200;
            sc.dispatchEvent(new Event('scroll'));
            sc.scrollTop = 0;       // a hidden scroller forgets
            el.reshow();
            expect(sc.scrollTop).toBe(200);
        } finally {
            undo();
        }
    });

    test('the phone bar: title and switch, the year totals on their own line, then + Goal ‹ Today ›, then the weekdays', () => {
        const el = cal('phone');
        el.querySelector('[data-mode="year"]').click();
        const bar = el.querySelector('.cal-bar');
        expect([...bar.children].map(c => c.className)).toEqual(['card__title cal-title', 'cal-modes', 'cal-year-totals', 'cal-nav', 'cal-ywds']);
        expect(el.querySelector('.cal-title .cal-year-totals')).toBeNull();
        expect(el.querySelector('.cal-scroll .cal-year--rows')).not.toBeNull();
        // the desktop keeps the totals beside the year
        const desk = cal('desktop');
        expect(desk.querySelector('.cal-title .cal-year-totals')).not.toBeNull();
        expect(desk.querySelector('.cal-scroll')).toBeNull();
        expect(desk.classList.contains('cal--fill')).toBe(false);
    });

    test('the phone year: Mon–Sun across, a row per week, month labels at the left', () => {
        const el = cal('phone');
        el.querySelector('[data-mode="year"]').click();
        expect(el.querySelector('.cal-year-scroll')).toBeNull();
        expect(el.querySelectorAll('.cal-ywds span')).toHaveLength(8);
        expect(el.querySelector('.cal-ywds').textContent.replace(/\s/g, '')).toBe('MTWTFSS');
        const cells = [...el.querySelectorAll('.cal-yday[data-day]')];
        expect(cells).toHaveLength(365);
        const col = c => Number(c.style.gridColumn.split('/')[0]), row = c => Number(c.style.gridRow.split('/')[0]);
        expect(new Set(cells.map(col))).toEqual(new Set([2, 3, 4, 5, 6, 7, 8]));
        expect(new Set(cells.map(row)).size).toBe(53);
        // 1 Jan 2026 is a Thursday, in the first row; Monday 5 Jan starts row 2
        const at = d => el.querySelector(`[data-day="${d}"]`);
        expect([col(at('2026-01-01')), row(at('2026-01-01'))]).toEqual([5, 1]);
        expect([col(at('2026-01-05')), row(at('2026-01-05'))]).toEqual([2, 2]);
        const labels = [...el.querySelectorAll('.cal-ymonth')];
        expect(labels).toHaveLength(12);
        expect(labels.every(l => col(l) === 1)).toBe(true);
        // March starts on a Sunday: its label is on that row
        expect(row(el.querySelector('[data-month="2026-03"]'))).toBe(row(at('2026-03-01')));
        expect(at('2026-11-24').className).toContain('cal-lvl-2');
        expect(at('2026-11-27').classList.contains('has-plan')).toBe(true);
        expect(at(today).classList.contains('is-today')).toBe(true);
        expect(el.querySelector('.cal-year-totals').textContent).toBe('1 activity · 1.1 h · 70 TSS');
        const days = [];
        el.addEventListener('day-open', e => days.push(e.detail.day));
        at('2026-03-14').click();
        expect(days).toEqual(['2026-03-14']);
        el.querySelector('[data-nav="prev"]').click();
        expect(el.querySelector('.cal-title').textContent).toMatch(/2025/);
        el.querySelector('.cal-ymonth[data-month="2025-06"]').click();
        expect(el.mode).toBe('days');
        expect(el.querySelector('.cal-title').textContent).toMatch(/Jun 2 – Jun 8, 2025/);
    });

    test('the desktop year keeps weeks as columns', () => {
        const el = cal('desktop');
        el.querySelector('[data-mode="year"]').click();
        expect(el.querySelector('.cal-year-scroll .cal-year')).not.toBeNull();
        expect(el.querySelector('.cal-ywds')).toBeNull();
        expect(el.querySelector('[data-day="2026-01-05"]').style.gridColumn).toBe('2');
    });

    test('PageUp/PageDown and arrows step, but not inside an input', () => {
        const el = cal('desktop');
        const nav = jest.spyOn(el, 'navigate');
        const key = (k, target = el) => target.dispatchEvent(new KeyboardEvent('keydown', {key: k, bubbles: true, cancelable: true}));
        key('PageDown');
        expect(nav).toHaveBeenLastCalledWith('next');
        expect(el.querySelector('.cal-title').textContent).toMatch(/December 2026/);
        key('ArrowLeft', el.querySelector('[data-nav="today"]'));
        expect(nav).toHaveBeenLastCalledWith('prev');
        key('PageUp');
        expect(el.querySelector('.cal-title').textContent).toMatch(/October 2026/);
        nav.mockClear();
        const input = document.createElement('input');
        el.append(input);
        key('ArrowRight', input);
        key('ArrowDown');
        expect(nav).not.toHaveBeenCalled();
    });

    test('a malformed day is left out of the picker and the heatmap', () => {
        document.body.innerHTML = '<training-calendar layout="desktop"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = {...years, summaries: [...years.summaries, {id: 'x', day: '<img src=x onerror=alert(1)>', name: 'X', tss: 10}]};
        el.querySelector('[data-jump-open]').click();
        const dlg = document.querySelector('dialog.cal-picker');
        expect(dlg.querySelector('img')).toBeNull();
        expect([...dlg.querySelectorAll('.cal-picker__ytitle')].map(h => h.textContent)).toEqual(['2026', '2025', '2024']);
    });

    test('a click on the dialog padding keeps the picker open; the backdrop closes it', () => {
        const el = cal('desktop');
        el.querySelector('[data-jump-open]').click();
        const dlg = document.querySelector('dialog.cal-picker');
        dlg.getBoundingClientRect = () => ({left: 10, top: 10, right: 310, bottom: 410, width: 300, height: 400});
        dlg.dispatchEvent(new MouseEvent('click', {bubbles: true, clientX: 15, clientY: 200}));
        expect(dlg.open).toBe(true);
        dlg.dispatchEvent(new MouseEvent('click', {bubbles: true, clientX: 400, clientY: 200}));
        expect(dlg.open).toBe(false);
    });

    test('year view: the month labels are the tab stops, not every day', () => {
        const el = cal('desktop');
        el.querySelector('[data-mode="year"]').click();
        expect([...el.querySelectorAll('.cal-yday')].every(c => c.tabIndex === -1)).toBe(true);
        expect([...el.querySelectorAll('.cal-ymonth')].every(c => c.tabIndex === 0)).toBe(true);
    });

    test('in year mode prev/next step a year', () => {
        const el = cal('desktop');
        el.querySelector('[data-mode="year"]').click();
        el.querySelector('[data-nav="next"]').click();
        expect(el.querySelector('.cal-yday[data-day="2027-01-01"]')).not.toBeNull();
        expect(el.querySelector('[data-nav="next"]').getAttribute('aria-label')).toBe('Next year');
    });
});

describe('intervals.icu entries', () => {
    const icu = {...data, plan: [...data.plan,
        {id: 'i1', day: '2026-11-27', workout: workout('wi', 'Threshold'), rideId: null, deleted: false, origin: 'intervals'},
        {id: 'i2', day: '2026-11-28', workout: null, name: 'Odd file', rideId: null, deleted: false, origin: 'intervals'}]};

    test('the calendar tags them, and shows an unreadable one by name', () => {
        document.body.innerHTML = '<training-calendar layout="desktop"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = icu;
        const items = [...el.querySelectorAll('.cal-plan')];
        const threshold = items.find(i => i.textContent.includes('Threshold'));
        expect(threshold.querySelector('.badge-icu')).not.toBeNull();
        const odd = items.find(i => i.textContent.includes('Odd file'));
        expect(odd.querySelector('.badge-icu')).not.toBeNull();
        expect(items.find(i => i.textContent.includes('VO2 max')).querySelector('.badge-icu')).toBeNull();
    });

    test('the day dialog tags them; an unreadable one can be removed', async () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {removePlanEntry: jest.fn()};
        el.open('2026-11-28', icu);
        expect(el.textContent).toContain('Odd file');
        expect(el.textContent).toContain('could not be read');
        expect(el.querySelector('.badge-icu')).not.toBeNull();
        el.querySelector('[data-remove="i2"]').click();
        await confirmOk();
        expect(el.actions.removePlanEntry).toHaveBeenCalledWith('i2');
    });
});


// removing is confirmed first: click the dialog's OK, then let the handler finish
async function confirmOk() {
    await Promise.resolve();
    document.querySelector('#dialog--confirm [data-confirm="ok"]').click();
    await new Promise(r => setTimeout(r, 0));
}

describe('day dialog', () => {
    function dialog() {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {addPlanEntry: jest.fn(async () => {}), movePlanEntry: jest.fn(), removePlanEntry: jest.fn()};
        el.open('2026-11-27', data);
        return el;
    }

    test('search filters the library', () => {
        const el = dialog();
        const search = el.querySelector('input[type=search]');
        search.value = 'vo2';
        search.dispatchEvent(new Event('input', {bubbles: true}));
        const names = [...el.querySelectorAll('.dd-pick')].map(b => b.textContent.trim());
        expect(names).toEqual(['VO2 max 5x4']);
    });

    test('read-only (a shared athlete): rides can be analysed, nothing changed; coach-planned entries say who', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {addPlanEntry: jest.fn(), movePlanEntry: jest.fn(), removePlanEntry: jest.fn(), hideRide: jest.fn()};
        const plan = data.plan.map(e => (e.id === 'p3' ? {...e, plannedBy: {id: 'c1', name: 'Anna'}} : e));
        el.open('2026-11-27', {...data, plan, readOnly: true});
        expect(el.querySelector('.badge-coach').textContent).toBe('Anna');
        for(const sel of ['.dd-pick', '.dd-search', '[data-move]', '[data-remove]', '[data-ride]', '[data-add-goal]']) {
            expect(el.querySelector(sel)).toBeNull();
        }
        el.open('2026-11-24', {...data, readOnly: true});
        expect(el.querySelector('[data-analyse="r1"]')).not.toBeNull();
        expect(el.querySelector('[data-hide]')).toBeNull();
        expect(el.querySelector('[data-delete-ride]')).toBeNull();
    });

    test('an accepted group ride opens from the calendar, with its route and climb', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {addPlanEntry: jest.fn()};
        const id = 'circle:c1:ab:dd';
        el.open('2026-11-27', {...data, plan: [...data.plan, {id: 'g1', day: '2026-11-27', name: 'Sunday loop', priority: 'C', eventType: 'group-ride', groupRide: id}]});
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail), {once: true});
        el.querySelector(`[data-open-group="${id}"]`).click();
        expect(opened).toHaveBeenCalledWith({id, from: 'training'});
    });

    test('a day that is over has no workout picker; today still has', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {addPlanEntry: jest.fn()};
        el.open('2026-11-24', data);
        expect(el.querySelector('.dd-search')).toBeNull();
        expect(el.querySelector('.dd-library')).toBeNull();
        el.open(today, data);
        expect(el.querySelector('.dd-pick')).not.toBeNull();
    });

    test('picking a workout plans it on that day', async () => {
        const el = dialog();
        el.querySelector('.dd-pick[data-id="a"]').click();
        await Promise.resolve();
        expect(el.actions.addPlanEntry).toHaveBeenCalledWith('2026-11-27', data.workouts[0]);
    });

    test('a ride can be hidden, and a hidden ride shown again', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {hideRide: jest.fn(async () => {}), showRide: jest.fn(async () => {})};
        el.open('2026-11-24', {...data, summaries: [...data.summaries,
            {id: 'icu-7', day: '2026-11-24', name: 'Commute', duration: 1200, tss: 15, start: 5, hidden: true}]});
        const rows = [...el.querySelectorAll('.dd-ride')];
        expect(rows.map(r => r.classList.contains('is-hidden'))).toEqual([false, true]);
        el.querySelector('[data-hide="r1"]').click();
        expect(el.actions.hideRide).toHaveBeenCalledWith('r1');
        el.querySelector('[data-show="icu-7"]').click();
        expect(el.actions.showRide).toHaveBeenCalledWith('icu-7');
    });

    test('a planned entry can be removed', async () => {
        const el = dialog();
        el.querySelector('[data-remove="p3"]').click();
        await confirmOk();
        expect(el.actions.removePlanEntry).toHaveBeenCalledWith('p3');
    });
});

describe('FTP nudge', () => {
    test('only beyond 5 %', () => {
        expect(ftpNudge(260, 250)).toBeNull();
        expect(ftpNudge(262, 250)).toBeNull(); // 4.8 %
        expect(ftpNudge(268.4, 250)).toBe(268);
        expect(ftpNudge(230, 250)).toBe(230);
        expect(ftpNudge(null, 250)).toBeNull();
    });
});

describe('other sports and intervals.icu status', () => {
    test('a run on the calendar shows "Run" and its duration', () => {
        document.body.innerHTML = '<training-calendar layout="desktop"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = {...data, summaries: [...data.summaries,
            {id: 'icu-run', day: '2026-11-26', name: 'Lunch', sport: 'run', duration: 2700, tss: 40, start: 9},
            {id: 'icu-run2', day: '2026-11-26', name: 'Easy run', sport: 'run', duration: 1800, tss: 20, start: 10}]};
        const item = [...el.querySelectorAll('.cal-ride')].find(i => i.textContent.includes('Lunch'));
        expect(item.querySelector('.cal-sport').textContent).toBe('Run');
        expect(item.textContent).toContain('0:45');
        // the name already says it: no second label
        expect([...el.querySelectorAll('.cal-ride')].find(i => i.textContent.includes('Easy run')).querySelector('.cal-sport')).toBeNull();
        const ride = [...el.querySelectorAll('.cal-item')].find(i => i.textContent.includes('Sweet spot'));
        expect(ride.querySelector('.cal-sport')).toBeNull();
    });

    test('the day dialog names the sport of a run', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.open('2026-11-26', {...data, summaries: [{id: 'icu-run', day: '2026-11-26', name: 'Lunch', sport: 'run', duration: 2700, tss: 40, start: 9}]});
        expect(el.querySelector('.dd-ride .list-row__meta').textContent).toMatch(/^\s*Run · 0:45/);
    });

    test('sport names', () => {
        expect(sportLabel('run')).toBe('Run');
        expect(sportLabel('weighttraining')).toBe('Strength');
        expect(sportLabel('nordicski')).toBe('Cross-country ski');
        expect(sportLabel('padel')).toBe('Padel');
        expect(sportLabel('cycling')).toBe('');
        expect(sportLabel(undefined)).toBe('');
    });

    test('the account card counts what the sync found', () => {
        expect(syncCounts({lastRun: 1, stored: 412, skipped: {STRAVA: 12}})).toBe('412 activities · 12 from Strava weren\'t available');
        expect(syncCounts({stored: 1, skipped: {}})).toBe('1 activity');
        expect(syncCounts({stored: 3, skipped: {STRAVA: 1, GARMIN_CONNECT: 2}}))
            .toBe('3 activities · 1 from Strava, 2 from Garmin weren\'t available');
        expect(syncCounts(null)).toBe('');
    });
});

// jsdom has no canvas: a stand-in uPlot that only records what it was given
UPlotCard.uPlot = class {
    constructor(opts, data, el) { this.opts = opts; this.data = data; this.over = document.createElement('div'); this.root = document.createElement('div'); el.append(this.root); this.cursor = {}; this.select = {width: 0}; }
    destroy() { this.root.remove(); }
    setSize() {}
    setCursor() {}
};

describe('loads, ratings and health', () => {
    test('workouts whose load is not from power carry a tag', () => {
        expect(loadTag('power')).toBe('');
        expect(loadTag('hr')).toBe('HR');
        expect(loadTag('rpe')).toBe('RPE');
        expect(loadTag('estimate')).toBe('est.');
        expect(loadTag('garmin')).toBe('Garmin');
        expect(loadTag('intervals')).toBe('intervals.icu');
        document.body.innerHTML = '<training-calendar layout="desktop"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = {...data, summaries: [
            {id: 'g1', day: '2026-11-26', name: 'Gym', sport: 'weighttraining', duration: 3600, tss: 30, loadSource: 'estimate', start: 1},
            {id: 'g2', day: '2026-11-26', name: 'Run', sport: 'run', duration: 3600, tss: 69, loadSource: 'hr', start: 2},
            {id: 'g3', day: '2026-11-26', name: 'Ride', duration: 3600, tss: 60, loadSource: 'power', start: 3},
            {id: 'g4', day: '2026-11-26', name: 'Loop', duration: 3600, tss: 55, loadSource: 'intervals', start: 4},
        ]};
        const tag = name => [...el.querySelectorAll('.cal-ride')].find(i => i.textContent.includes(name)).querySelector('.cal-load')?.textContent;
        expect(tag('Gym')).toBe('est.');
        expect(tag('Run')).toBe('HR');
        expect(tag('Ride')).toBeUndefined();
        expect(tag('Loop')).toBe('intervals.icu');
        const loop = [...el.querySelectorAll('.cal-ride')].find(i => i.textContent.includes('Loop')).querySelector('.cal-load');
        expect(loop.title).toMatch(/intervals\.icu’s summary/);
    });

    test('the day dialog asks how hard a workout without power or heart rate was', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {rateRide: jest.fn(async () => {})};
        el.open('2026-11-26', {...data, summaries: [
            {id: 'g1', day: '2026-11-26', name: 'Gym', sport: 'weighttraining', duration: 3600, tss: 49, loadSource: 'rpe', rating: 7, start: 1},
            {id: 'g3', day: '2026-11-26', name: 'Ride', duration: 3600, tss: 60, loadSource: 'power', start: 3},
        ]});
        const buttons = el.querySelectorAll('[data-rate="g1"]');
        expect(buttons).toHaveLength(10);
        expect(el.querySelector('[data-rate="g1"][aria-pressed="true"]').dataset.rpe).toBe('7');
        expect(el.querySelector('[data-rate="g3"]')).toBeNull();
        el.querySelector('[data-rate="g1"][data-rpe="5"]').click();
        expect(el.actions.rateRide).toHaveBeenCalledWith('g1', 5);
        el.open('2026-11-26', {...data, summaries: [{id: 'g1', day: '2026-11-26', name: 'Gym', duration: 3600, tss: 49, loadSource: 'rpe', rating: 7, start: 1}]});
        el.querySelector('[data-rate="g1"][data-rpe="7"]').click();   // the same again takes it away
        expect(el.actions.rateRide).toHaveBeenLastCalledWith('g1', null);
    });

    test('the health card: last night against the normal range, resting HR, sleep, Body Battery', () => {
        document.body.innerHTML = '<health-card></health-card>';
        const el = document.querySelector('health-card');
        const days = Array.from({length: 20}, (_, i) => ({day: `2026-11-${String(i + 4).padStart(2, '0')}`, hrv: 60, restingHr: 48}));
        days.push({day: '2026-11-24', hrv: 44, hrvBaseline: {low: 52, high: 66}, restingHr: 53, sleepSeconds: 25920, sleepScore: 71, bodyBattery: 62});
        el.data = {today, wellness: days};
        expect(el.hidden).toBe(false);
        expect(el.querySelector('[data-hrv-state]').dataset.hrvState).toBe('below');
        expect(el.textContent).toContain('44');
        expect(el.textContent).toContain('52–66');
        expect(el.textContent).toContain('53');
        expect(el.textContent).toContain('7:12');
        expect(el.textContent).toContain('71');
        expect(el.textContent).toContain('62');
        expect(el.querySelector('.uc-plot > div')).not.toBeNull(); // the chart
        // today's readiness as on the Feed: HRV below its range and resting HR up
        const chip = el.querySelector('.readiness-chip');
        expect(chip.dataset.state).toBe('rest');
        expect(chip.textContent).toBe('Rest');
        el.data = {today, wellness: []};
        expect(el.hidden).toBe(true);
    });

    test('Garmin status text', () => {
        expect(garminCounts({activities: 120, days: 90})).toBe('120 activities · 90 days of health data');
        expect(garminCounts({activities: 1, days: 1})).toBe('1 activity · 1 day of health data');
        expect(garminCounts(null)).toBe('');
    });
});

describe('threshold heart rate in Settings', () => {
    test('shows Garmin\'s value as a hint and saves the rider\'s own', () => {
        const saved = [];
        const store = {
            own: () => ({cycling: null, running: 171}),
            garmin: () => ({cycling: 165, running: 172}),
            setOwn: v => saved.push(v),
        };
        document.body.innerHTML = '<hr-thresholds></hr-thresholds>';
        const el = document.querySelector('hr-thresholds');
        el.store = store;
        const cycling = el.querySelector('input[name="cycling"]');
        const running = el.querySelector('input[name="running"]');
        expect(cycling.value).toBe('');
        expect(cycling.placeholder).toBe('165 from Garmin');
        expect(running.value).toBe('171');
        cycling.value = '158';
        el.querySelector('form').dispatchEvent(new Event('submit', {cancelable: true, bubbles: true}));
        expect(saved).toEqual([{cycling: '158', running: '171', runningPace: null}]);
    });
});

describe('ride a planned workout', () => {
    test('the day dialog offers "Ride this workout" for open, readable entries', () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {rideWorkout: jest.fn()};
        el.open('2026-11-24', {...data, plan: [
            {id: 'a', day: '2026-11-24', workout: workout('wa', 'Open'), rideId: null, deleted: false},
            {id: 'b', day: '2026-11-24', workout: workout('wb', 'Done'), rideId: 'r1', deleted: false},
            {id: 'c', day: '2026-11-24', workout: null, name: 'Odd file', rideId: null, deleted: false, origin: 'intervals'},
        ]});
        expect([...el.querySelectorAll('[data-ride]')].map(b => b.dataset.ride)).toEqual(['a']);
        el.querySelector('[data-ride="a"]').click();
        expect(el.actions.rideWorkout).toHaveBeenCalledWith('a');
    });
});

describe('a ridden plan entry and its ride are one item', () => {
    function open(plan, summaries = data.summaries) {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {};
        el.open('2026-11-24', {...data, ftp: 250, summaries, plan});
        return el;
    }
    const done = {id: 'p1', day: '2026-11-24', workout: workout('w1', 'Sweet spot'), rideId: 'r1', deleted: false, origin: 'intervals'};

    test('one item: the ride, done, its planned TSS and the workout profile; no Move or Remove', () => {
        const el = open([done]);
        expect(el.querySelectorAll('.dd-list > li')).toHaveLength(1);
        const item = el.querySelector('.dd-done');
        expect(item.textContent).toMatch(/done/);
        expect(item.textContent).toMatch(/70 TSS \(planned \d+\)/);
        expect(item.querySelector('.badge-icu')).not.toBeNull();
        expect(item.querySelector('[data-graph="p1"]')).not.toBeNull();
        expect(item.querySelector('[data-analyse="r1"]')).not.toBeNull();
        expect(el.querySelector('[data-move], [data-remove]')).toBeNull();
        expect(el.textContent).not.toMatch(/Planned/);
    });

    test('a hidden ride and its plan entry stay apart', () => {
        const el = open([done], [{...data.summaries[0], hidden: true}]);
        expect(el.querySelector('.dd-done')).toBeNull();
        expect(el.querySelector('[data-remove="p1"]')).not.toBeNull();
    });

    test('an open entry the same day stays under Planned', () => {
        const el = open([done, {id: 'p9', day: '2026-11-24', workout: workout('w9', 'Extra'), rideId: null, deleted: false}]);
        expect(el.querySelectorAll('.dd-done')).toHaveLength(1);
        expect(el.querySelector('[data-ride="p9"]')).not.toBeNull();
    });
});

describe('small graphs in the day dialog', () => {
    function open(day, extra) {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {};
        el.open(day, {...data, ftp: 250, ...extra});
        return el;
    }

    test('a planned workout shows its profile; one that could not be read does not', () => {
        const two = {id: 'w9', meta: {name: 'Two steps'}, intervals: [
            {duration: 600, steps: [{duration: 600, power: 0.6}]},
            {duration: 300, steps: [{duration: 300, power: 1.05}]},
        ]};
        const el = open('2026-11-28', {plan: [
            {id: 'a', day: '2026-11-28', workout: two, rideId: null, deleted: false},
            {id: 'c', day: '2026-11-28', workout: null, name: 'Odd file', rideId: null, deleted: false, origin: 'intervals'},
        ]});
        const graphs = el.querySelectorAll('.dd-graph');
        expect(graphs).toHaveLength(1);
        expect(graphs[0].dataset.graph).toBe('a');
        expect(graphs[0].querySelectorAll('.graph--bar')).toHaveLength(2);
        expect(graphs[0].getAttribute('role')).toBe('img');
        expect(graphs[0].getAttribute('aria-label')).toMatch(/15 min/);
    });

    test('a ride with power shows its time in zones; one without power does not', () => {
        const el = open('2026-11-24', {summaries: [
            {id: 'r1', day: '2026-11-24', name: 'Sweet spot', duration: 3600, tss: 70, start: 1, zoneSeconds: [600, 1200, 0, 1800, 0, 0, 0]},
            {id: 'r2', day: '2026-11-24', name: 'Outdoor', duration: 3600, tss: 50, start: 2, zoneSeconds: [0, 0, 0, 0, 0, 0, 0], loadSource: 'hr'},
        ]});
        const bars = el.querySelectorAll('df-zone-bar.dd-zones');
        expect(bars).toHaveLength(1);
        const parts = [...bars[0].querySelectorAll('.df-zone-bar__segment')];
        expect(parts.map(p => p.dataset.zone)).toEqual(['1', '2', '4']);
        expect(parts.map(p => p.style.flexGrow)).toEqual(['600', '1200', '1800']);
        expect(bars[0].querySelector('.df-zone-bar__track').getAttribute('aria-label')).toBe('Time in zones: Z1 10 min, Z2 20 min, Z4 30 min');
    });
});

describe('season planning: calendar badges, phases, day-dialog goals, and form card race callout', () => {
    const withGoals = {
        ...data,
        ftp: 250,
        summaries: [
            {id: 'r1', day: '2026-11-20', name: 'Build ride', duration: 5400, tss: 95, start: 1},
            {id: 'r2', day: '2026-11-22', name: 'Long ride', duration: 7200, tss: 120, start: 2},
            {id: 'r3', day: '2026-11-24', name: 'Sweet spot', duration: 3900, tss: 70, start: 3},
        ],
        plan: [
            ...data.plan,
            {id: 'gb', day: '2026-11-29', kind: 'event', event: {name: 'Autumn Crit', priority: 'B', eventType: 'crit', targetDurationS: 3600, targetTss: 85}},
            {id: 'ga', day: '2026-12-20', kind: 'event', event: {name: 'Solstice Fondo', priority: 'A', eventType: 'gran-fondo', targetDurationS: 14400, targetTss: 240, notes: '135 km'}},
        ],
    };

    test('calendar renders goal badges, weekly phase pills and mini-taper without altering .cal-day counts', () => {
        document.body.innerHTML = '<training-calendar layout="desktop"></training-calendar>';
        const el = document.querySelector('training-calendar');
        el.data = withGoals;
        expect(el.querySelectorAll('.cal-day')).toHaveLength(42);

        // Goal day in November view shows priority badge + event name + type
        const critDay = el.querySelector('.cal-day[data-day="2026-11-29"]');
        expect(critDay.classList.contains('has-goal')).toBe(true);
        const goalBadge = critDay.querySelector('.cal-goal');
        expect(goalBadge.dataset.priority).toBe('B');
        expect(goalBadge.textContent).toContain('Autumn Crit');
        expect(goalBadge.textContent).toContain('Criterium');

        // Week rows show Build / Peak phases and Mini-taper on the B-goal week
        const weekNov23 = el.querySelector('.cal-week[data-week="2026-11-23"]');
        expect(weekNov23).not.toBeNull();
        expect(weekNov23.dataset.phase).toBe('peak');
        expect(weekNov23.querySelector('.cal-phase--mini').textContent).toBe('Mini-taper');
        expect(weekNov23.textContent).toContain('Solstice Fondo');

        // Clicking + Goal opens the day dialog in goal mode
        const opened = [];
        el.addEventListener('day-open', e => opened.push(e.detail));
        el.querySelector('[data-add-goal]').click();
        expect(opened).toEqual([{day: today, goal: true}]);
    });

    test('day dialog adds, edits and removes goal events', async () => {
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const el = document.querySelector('day-dialog');
        el.actions = {
            addGoalEvent: jest.fn(async () => {}),
            updateGoalEvent: jest.fn(async () => {}),
            removeGoalEvent: jest.fn(async () => {}),
        };

        // Add a new goal event
        el.open('2026-12-12', withGoals, {goal: true});
        const form = el.querySelector('.dd-goal-form');
        expect(form).not.toBeNull();
        form.querySelector('[name="goalName"]').value = 'Club Hill Climb';
        form.querySelector('[name="goalPriority"]').value = 'C';
        form.querySelector('[name="goalType"]').value = 'tt';
        form.querySelector('[name="goalDurationMin"]').value = '30';
        form.querySelector('[name="goalTss"]').value = '55';
        form.querySelector('[name="goalNotes"]').value = 'All-out 20 min climb';
        form.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await Promise.resolve();
        expect(el.actions.addGoalEvent).toHaveBeenCalledWith('2026-12-12', {
            name: 'Club Hill Climb',
            priority: 'C',
            eventType: 'tt',
            targetDurationS: 1800,
            targetTss: 55,
            notes: 'All-out 20 min climb',
        });

        // Edit and remove an existing goal event
        el.open('2026-12-20', withGoals);
        expect(el.querySelector('.dd-goal').textContent).toContain('Solstice Fondo');
        expect(el.querySelector('.dd-goal').textContent).toContain('135 km');
        el.querySelector('[data-edit-goal="ga"]').click();
        const editForm = el.querySelector('.dd-goal-form');
        expect(editForm.querySelector('[name="goalName"]').value).toBe('Solstice Fondo');
        editForm.querySelector('[name="goalName"]').value = 'Solstice Gran Fondo XL';
        editForm.dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
        await Promise.resolve();
        expect(el.actions.updateGoalEvent).toHaveBeenCalledWith('ga', expect.objectContaining({
            day: '2026-12-20',
            name: 'Solstice Gran Fondo XL',
            priority: 'A',
        }));

        el.open('2026-12-20', withGoals);
        el.querySelector('[data-remove-goal="ga"]').click();
        await Promise.resolve();
        expect(el.actions.removeGoalEvent).toHaveBeenCalledWith('ga');
    });

    test('form-card shows race-day readiness callout, tune-up race and opens race day on click', () => {
        document.body.innerHTML = '<form-card></form-card>';
        const el = document.querySelector('form-card');
        el.data = withGoals;
        const callout = el.querySelector('.fc-goal');
        expect(callout).not.toBeNull();
        expect(callout.dataset.priority).toBe('A');
        expect(callout.textContent).toContain('Solstice Fondo');
        expect(callout.textContent).toContain('in 25 days');
        expect(callout.querySelector('[data-k="race-tsb"]').textContent).toMatch(/^[+-]?\d+$/);
        expect(callout.querySelector('[data-k="race-guidance"]').textContent.length).toBeGreaterThan(10);
        expect(callout.querySelector('.fc-goal__tuneup').textContent).toContain('Autumn Crit');

        const opened = [];
        el.addEventListener('day-open', e => opened.push(e.detail.day));
        callout.querySelector('[data-open-day="2026-12-20"]').click();
        expect(opened).toEqual(['2026-12-20']);
    });
});
