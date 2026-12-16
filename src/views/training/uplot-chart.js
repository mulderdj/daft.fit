//
// <UPlotCard>: the base of the Training tab's charts, drawn with uPlot.
//
// A subclass gives two things:
//   head()  -> the card's header HTML (title, toggles)
//   intro() -> optional HTML between the header and the chart (headline numbers)
//   foot()  -> optional HTML under the chart (notes, buttons)
//   chart() -> {model, readout(i)}
//     model = {
//       x: number[]                     x values (unix seconds, or seconds for the power curve)
//       series: [{label, color, values, width?, dash?, kind?: 'line'|'bars'|'points'|'step', points?: true,
//                 fill?: colour, scale?: 'y2' (a second scale, drawn on the right)}]
//       y2Format?: v => label (the right-hand axis)
//       bands?: [[upperSeries, lowerSeries, fill]]   (1-based series index, as in uPlot)
//       time?: true (default), log?: false, xFormat?: v => label, yFormat?: v => label,
//       xTicks?: [x] (where the x axis's labels go),
//       ranges?: [[key, label]], defaultRange?: key, today?: unix seconds,
//       zoom?: false (drag to zoom on desktop), sync?: 'days', marks?: {zero?, today?},
//     }
//     readout(i) = {title, rows: [{label, color?, value, note?}], more: string[], day?: 'YYYY-MM-DD'}
//
// The base draws it with the design tokens, keeps it sized to its card,
// rebuilds on a theme change, shows the read-out next to the cursor (mouse,
// tap or a sliding finger), switches ranges, shares the cursor between
// charts with the same sync key, and opens a day's dialog on click (on
// touch, through the read-out's "Open day" button).
//

import uPlot from 'uplot';
import { onLocaleChange, t } from '../../i18n/index.js';
import { esc, fmtDay } from './format.js';
import { chipSelect, listenChips } from './chip-select.js';
import { ChartTooltip } from '../charts/tooltip.js';
import { chartColor } from '../charts/chart-color.js';

const DAY = 86400;
const RANGE_DAYS = {'1m': 30, '3m': 90, '1y': 365};
const RANGE_ENTRIES = {'12w': 12, '24w': 24, '52w': 52, '12m': 12};

/** A theme colour, or its brighter chart twin (chart-color.js). @param {Element} el @param {string} name */
function token(el, name, fallback = '#888') {
    return chartColor(el, name, fallback);
}

// [min, max] for a range key over sorted xs; null without data
function rangeWindow(xs, range, todaySec) {
    if(!xs || xs.length === 0) return null;
    const first = xs[0], last = xs[xs.length - 1];
    let lo = first;
    if(RANGE_DAYS[range]) lo = Math.max(first, todaySec - RANGE_DAYS[range] * DAY);
    else if(RANGE_ENTRIES[range]) lo = xs[Math.max(0, xs.length - RANGE_ENTRIES[range])];
    if(RANGE_DAYS[range] && todaySec - RANGE_DAYS[range] * DAY < first) lo = todaySec - RANGE_DAYS[range] * DAY;
    let hi = last;
    if(hi - lo < DAY) { lo -= DAY / 2; hi += DAY / 2; }
    return [lo, hi];
}

// the read-out's left edge: right of the cursor, flipped near the right
// edge, always inside the card
function tipLeft(cursorX, tipWidth, cardWidth) {
    const x = cursorX + 14 + tipWidth > cardWidth - 8 ? cursorX - 14 - tipWidth : cursorX + 14;
    return Math.max(8, Math.min(x, cardWidth - tipWidth - 8));
}

// bars are centred on their x: widen the window by half a step on each side
// so the first and last bars aren't cut in half
function padForBars([lo, hi], xs) {
    const steps = xs.slice(1).map((x, i) => x - xs[i]).filter(d => d > 0).sort((a, b) => a - b);
    const half = (steps[Math.floor(steps.length / 2)] ?? DAY) / 2;
    return [lo - half, hi + half];
}

const touchDevice = () => typeof matchMedia === 'function' && matchMedia('(hover: none)').matches;

class UPlotCard extends HTMLElement {
    static uPlot = uPlot;

    connectedCallback() {
        this.classList.add('uc-card');
        if(!this.$plot) {
            this.innerHTML = `<div class="uc-head"></div><div class="uc-intro"></div><div class="uc-plot"></div><div class="uc-foot"></div><div class="uc-tip" hidden></div>`;
            this.$head = this.querySelector('.uc-head');
            this.$intro = this.querySelector('.uc-intro');
            this.$foot = this.querySelector('.uc-foot');
            this.$plot = this.querySelector('.uc-plot');
            this.$tip = this.querySelector('.uc-tip');
            this.tooltip = new ChartTooltip(this.$tip, {owner: this});
            this.addEventListener('click', e => this.onClick(e));
            listenChips(this, e => this.onClick(e));
        }
        if(typeof ResizeObserver === 'function') {
            // one resize per frame, and none when the size did not change (or the plot is hidden)
            this.resize = new ResizeObserver(() => {
                if(this._resizeRaf) return;
                this._resizeRaf = requestAnimationFrame(() => {
                    this._resizeRaf = 0;
                    if(!this.plot || !this.$plot?.clientWidth) return;
                    const {width, height} = this.size();
                    if(width === this.plot.width && height === this.plot.height) return;
                    this.plot.setSize({width, height});
                });
            });
            this.resize.observe(this.$plot);
        }
        if(typeof MutationObserver === 'function') {
            this.theme = new MutationObserver(() => this.rebuild());
            this.theme.observe(document.body, {attributes: true, attributeFilter: ['class', 'data-palette']});
        }
        this._themeRaf = 0;
        this._inView = typeof IntersectionObserver !== 'function';
        this._pendingPlot = false;
        if(typeof IntersectionObserver === 'function') {
            this._io = new IntersectionObserver((entries) => {
                if(entries.some(e => e.isIntersecting)) {
                    this._inView = true;
                    this._io?.disconnect();
                    this._io = null;
                    if(this._pendingPlot) {
                        this._pendingPlot = false;
                        this.rebuild();
                    }
                }
            }, {rootMargin: '200px 0px'});
            this._io.observe(this);
        }
        this._onThemeChanged = () => {
            if(this._themeRaf) return;
            if(typeof requestAnimationFrame === 'function') {
                this._themeRaf = requestAnimationFrame(() => { this._themeRaf = 0; this.rebuild(); });
            } else {
                this.rebuild();
            }
        };
        window.addEventListener('theme:changed', this._onThemeChanged);
        this._offLocale = onLocaleChange(() => { if(this.isConnected) this.rebuild(); });
        this.rebuild();
    }

    disconnectedCallback() {
        if(this._themeRaf && typeof cancelAnimationFrame === 'function') {
            cancelAnimationFrame(this._themeRaf);
            this._themeRaf = 0;
        }
        if(this._onThemeChanged) window.removeEventListener('theme:changed', this._onThemeChanged);
        this._offLocale?.();
        this._offLocale = null;
        clearTimeout(this.clickTimer);
        this.hideTip();
        this._io?.disconnect();
        this._io = null;
        if(this._visRaf && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(this._visRaf);
        this._visRaf = 0;
        this.resize?.disconnect();
        if(this._resizeRaf) cancelAnimationFrame(this._resizeRaf);
        this._resizeRaf = 0;
        this.theme?.disconnect();
        this.plot?.destroy();
        this.plot = null;
    }

    checkVisible() {
        if(this._inView || !this._pendingPlot) return;
        const r = this.getBoundingClientRect?.();
        if(r && r.width > 0 && r.height > 0 && r.top < (globalThis.innerHeight || 900) + 200 && r.bottom > -200) {
            this._inView = true;
            this._io?.disconnect();
            this._io = null;
            this._pendingPlot = false;
            this.rebuild();
        }
    }

    hideTip() {
        this.tooltip?.hide();
    }

    set data(d) {
        this._data = d;
        this.rebuild();
    }

    get data() { return this._data; }

    size() {
        const w = this.$plot?.clientWidth || 600;
        return {width: w, height: this.plotHeight?.(w) ?? Math.max(170, Math.min(240, Math.round(w * 0.4)))};
    }

    onClick(e) {
        const r = e.target.closest('[data-range]');
        if(r) { this.range = r.dataset.range; this.rebuild(); return; }
        const open = e.target.closest('[data-open-day]');
        if(open) { this.openDay(open.dataset.openDay); return; }
        this.onHeadClick?.(e);
    }

    openDay(day) {
        if(day) this.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day}}));
    }

    rangeButtons(model) {
        if(!model.ranges?.length) return '';
        return chipSelect(t('chart.period'), 'range', model.ranges, this.range);
    }

    rebuild() {
        if(!this._data || !this.isConnected || !this.$plot) return;
        clearTimeout(this.clickTimer);
        const {model, readout} = this.chart();
        this.readout = readout;
        this.model = model;
        this.range = this.range && model.ranges?.some(([k]) => k === this.range) ? this.range : model.defaultRange;
        this.$head.innerHTML = this.head() + this.rangeButtons(model);
        this.$intro.innerHTML = this.intro?.() ?? '';
        this.$foot.innerHTML = this.foot?.() ?? '';
        this.hideTip();
        this.plot?.destroy();
        this.plot = null;
        this.$plot.innerHTML = '';
        if(!model.x?.length) {
            this.$plot.innerHTML = `<p class="card__note uc-empty">${esc(this.emptyText?.() ?? t('chart.empty'))}</p>`;
            return;
        }
        if(!this._inView) {
            // whether it is on screen: read once the cards given data together
            // are all written, one layout for all of them, not one each (still
            // before the frame is painted)
            if(typeof requestAnimationFrame === 'function') {
                this._pendingPlot = true;
                if(!this._visRaf) this._visRaf = requestAnimationFrame(() => { this._visRaf = 0; this.plotIfVisible(); });
                return;
            }
            const r = this.getBoundingClientRect?.();
            const visibleNow = r && r.width > 0 && r.height > 0 && r.top < (globalThis.innerHeight || 900) + 200 && r.bottom > -200;
            if(!visibleNow) {
                this._pendingPlot = true;
                return;
            }
            this._inView = true;
            this._io?.disconnect();
            this._io = null;
        }
        this._pendingPlot = false;
        this.drawPlot(model);
    }

    // a plot waiting for its card: drawn now if the card is on screen (else
    // when it comes into view)
    plotIfVisible() {
        if(this._inView || !this._pendingPlot || !this.isConnected || !this.model?.x?.length) return;
        const r = this.getBoundingClientRect?.();
        if(!(r && r.width > 0 && r.height > 0 && r.top < (globalThis.innerHeight || 900) + 200 && r.bottom > -200)) return;
        this._inView = true;
        this._io?.disconnect();
        this._io = null;
        this._pendingPlot = false;
        this.drawPlot(this.model);
    }

    drawPlot(model) {
        const U = UPlotCard.uPlot;
        const muted = token(this, '--muted'), line = token(this, '--line');
        const font = `11px ${token(this, '--font-num', 'system-ui')}`;
        const axis = {stroke: muted, font, grid: {stroke: line, width: 1}, ticks: {show: false}};
        const bars = U.paths?.bars ? U.paths.bars({size: [0.7, 48], align: 0}) : null;
        const spline = U.paths?.spline ? U.paths.spline() : null;
        const stepped = U.paths?.stepped ? U.paths.stepped({align: 1}) : null;
        const time = model.time !== false;
        const y2 = model.series.some(s => s.scale === 'y2');
        const series = [{}, ...model.series.map(s => ({
            label: s.label,
            stroke: s.kind === 'bars' ? 'transparent' : (s.color),
            fill: s.kind === 'bars' ? s.color : s.fill,
            width: s.width ?? (s.kind === 'bars' ? 0 : 2),
            dash: s.dash,
            scale: s.scale === 'y2' ? 'y2' : 'y',
            // points: no line between them (a scatter); smooth: monotone spline;
            // step: each value holds until the next (a record until it is beaten)
            paths: s.kind === 'bars' ? bars : s.kind === 'points' ? () => null : s.kind === 'step' && stepped ? stepped : (s.smooth && spline ? spline : undefined),
            points: {show: !!s.points || s.kind === 'points', size: s.kind === 'points' ? 7 : 6, fill: s.color, stroke: s.color},
            spanGaps: !!s.spanGaps,
        }))];
        // a window of days only for a time axis (reps, watts: their own range)
        const span = model.time === false ? null : rangeWindow(model.x, this.range ?? 'all', model.today ?? model.x[model.x.length - 1]);
        const hasBars = model.series.some(s => s.kind === 'bars');
        const window = span && hasBars ? padForBars(span, model.x) : span;
        const marks = model.marks ?? {};
        const opts = {
            ...this.size(),
            padding: [6, 8, 0, 0],
            legend: {show: false},
            series,
            bands: (model.bands ?? []).map(([a, b, fill]) => ({series: [a, b], fill})),
            // days are UTC days throughout (daySec): put the ticks on them,
            // not on local midnights
            tzDate: ts => uPlot.tzDate(new Date(ts * 1e3), 'Etc/UTC'),
            scales: {
                x: {time, distr: model.log ? 3 : 1, ...(model.xRange ? {range: model.xRange} : {})},
                y: model.yRange ? {range: model.yRange} : hasBars ? {range: (u, min, max) => [Math.min(0, min ?? 0), (max ?? 0) > 0 ? max * 1.08 : 1]} : {},
                ...(y2 ? {y2: model.y2Range ? {range: model.y2Range} : {}} : {}),
            },
            axes: [
                {...axis, size: 22, gap: 4, labelSize: 0, labelGap: 0, ...(model.xTicks ? {splits: () => model.xTicks, filter: (u, splits) => splits} : {}), values: model.xFormat ? (u, ts) => ts.map(model.xFormat) :
                    (time ? (u, ts) => ts.map(t => fmtDay(new Date(t * 1000).toISOString().slice(0, 10), {day: 'numeric', month: 'short'})) : undefined)},
                {...axis, size: 32, gap: 4, labelSize: 0, labelGap: 0, values: model.yFormat ? (u, ts) => ts.map(model.yFormat) : undefined},
                ...(y2 ? [{...axis, scale: 'y2', side: 1, size: 30, gap: 4, labelSize: 0, labelGap: 0, grid: {show: false}, values: model.y2Format ? (u, ts) => ts.map(model.y2Format) : undefined}] : []),
            ],
            cursor: {
                drag: {x: model.zoom === true && !touchDevice(), y: false},
                y: false,
                points: {size: 7, fill: (u, i) => series[i].stroke === 'transparent' ? series[i].fill : series[i].stroke},
                ...(model.sync ? {sync: {key: model.sync}} : {}),
                // a double-click goes back to the chosen period, not to all data
                ...(window && !model.log ? {bind: {dblclick: u => e => {
                    if(e.button === 0) u.setScale('x', {min: window[0], max: window[1]});
                    return null;
                }}} : {}),
            },
            hooks: {
                drawClear: [u => this.drawMarks(u, marks, {muted, line})],
                setCursor: [u => this.showTip(u)],
            },
        };
        const data = [model.x, ...model.series.map(s => s.values)];
        this.plot = new U(opts, data, this.$plot);
        // open on the chosen period; a drag-zoom then sets its own scale
        if(window && !model.log) this.plot.setScale?.('x', {min: window[0], max: window[1]});
        if(this.plot.over) {
            this.plot.over.addEventListener('mouseleave', () => { if(!touchDevice()) this.hideTip(); });
            // a click opens the day; where a double-click zooms out, wait to
            // see that it isn't one (uPlot already swallows the click ending a drag)
            const zooms = opts.cursor.drag.x;
            this.plot.over.addEventListener('click', (e) => {
                if(touchDevice() || e.detail > 1) return;
                const i = this.plot.cursor?.idx;
                if(i == null) return;
                const day = this.readout(i)?.day;
                clearTimeout(this.clickTimer);
                if(zooms) this.clickTimer = setTimeout(() => this.openDay(day), 250);
                else this.openDay(day);
            });
            this.plot.over.addEventListener('dblclick', () => clearTimeout(this.clickTimer));
            const touch = (e) => {
                const t = e.touches?.[0];
                if(!t) return;
                const r = this.plot.over.getBoundingClientRect();
                this.touching = true;
                this.plot.setCursor({left: t.clientX - r.left, top: t.clientY - r.top});
                this.touching = false;
            };
            // a finger sliding sideways moves the read-out; two fingers pinch-zoom
            // and pan when zoom is enabled; a vertical swipe scrolls the page
            const fullBounds = model.x.length > 1 ? [model.x[0], model.x[model.x.length - 1]] : null;
            const canPinch = model.zoom === true && !model.log && !!fullBounds;
            let start = null;
            let pinch = null;
            this.plot.over.addEventListener('touchstart', e => {
                if(canPinch && e.touches?.length === 2 && this.plot?.scales?.x) {
                    const [a, b] = e.touches;
                    start = null;
                    this.hideTip();
                    pinch = {
                        dist: Math.max(10, Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY)),
                        midX: (a.clientX + b.clientX) / 2,
                        min: Number.isFinite(this.plot.scales.x.min) ? this.plot.scales.x.min : fullBounds[0],
                        max: Number.isFinite(this.plot.scales.x.max) ? this.plot.scales.x.max : fullBounds[1],
                    };
                    return;
                }
                pinch = null;
                const t = e.touches?.[0];
                start = t ? {x: t.clientX, y: t.clientY} : null;
                touch(e);
            }, {passive: true});
            this.plot.over.addEventListener('touchmove', e => {
                if(canPinch && e.touches?.length === 2 && pinch && this.plot) {
                    const [a, b] = e.touches;
                    const dist = Math.max(10, Math.hypot(b.clientX - a.clientX, b.clientY - a.clientY));
                    const midX = (a.clientX + b.clientX) / 2;
                    const rect = this.plot.over.getBoundingClientRect();
                    const [fullMin, fullMax] = fullBounds;
                    const fullSpan = Math.max(DAY, fullMax - fullMin);
                    const initSpan = Math.max(DAY, pinch.max - pinch.min);
                    const scale = Math.max(0.05, Math.min(20, pinch.dist / dist));
                    const nextSpan = Math.max(DAY * 3, Math.min(fullSpan, initSpan * scale));
                    const anchorFrac = Math.max(0, Math.min(1, (pinch.midX - rect.left) / Math.max(1, rect.width)));
                    const anchorVal = pinch.min + anchorFrac * initSpan;
                    const panFrac = (midX - pinch.midX) / Math.max(1, rect.width);
                    let nextMin = anchorVal - anchorFrac * nextSpan - panFrac * nextSpan;
                    let nextMax = nextMin + nextSpan;
                    if(nextMin < fullMin) { nextMin = fullMin; nextMax = fullMin + nextSpan; }
                    if(nextMax > fullMax) { nextMax = fullMax; nextMin = fullMax - nextSpan; }
                    this.plot.setScale('x', {min: Math.max(fullMin, nextMin), max: Math.min(fullMax, nextMax)});
                    e.preventDefault();
                    return;
                }
                const t = e.touches?.[0];
                if(!t || !start || Math.abs(t.clientY - start.y) > Math.abs(t.clientX - start.x)) return;
                touch(e);
                e.preventDefault();
            }, {passive: false});
            this.plot.over.addEventListener('touchend', e => {
                if((e.touches?.length ?? 0) < 2) { pinch = null; start = null; }
            }, {passive: true});
            this.plot.over.addEventListener('touchcancel', () => { pinch = null; start = null; }, {passive: true});
            this.plot.over.style.touchAction = 'pan-y';
        }
    }

    drawMarks(u, marks, {muted, line}) {
        const ctx = u.ctx;
        if(!ctx || !u.bbox) return;
        ctx.save();
        ctx.lineWidth = 1;
        if(marks.zero) {
            const y = u.valToPos(0, 'y', true);
            ctx.strokeStyle = muted;
            ctx.beginPath(); ctx.moveTo(u.bbox.left, y); ctx.lineTo(u.bbox.left + u.bbox.width, y); ctx.stroke();
        }
        if(marks.today != null) {
            const x = u.valToPos(marks.today, 'x', true);
            ctx.setLineDash([2, 3]);
            ctx.strokeStyle = line;
            ctx.beginPath(); ctx.moveTo(x, u.bbox.top); ctx.lineTo(x, u.bbox.top + u.bbox.height); ctx.stroke();
        }
        ctx.restore();
    }

    showTip(u) {
        const i = u.cursor?.idx;
        // a day from the shared cursor outside this chart's view: no read-out
        const outside = u.cursor?.left < 0 || u.cursor?.left > (u.over?.clientWidth ?? Infinity);
        // only the chart under the mouse or finger shows a read-out; a chart
        // following the shared cursor (no event of its own) shows just the line
        const own = this.touching || u.cursor?.event != null || !('event' in (u.cursor ?? {}));
        if(i == null || outside || !own) { this.hideTip(); return; }
        const r = this.readout(i);
        if(!r) { this.hideTip(); return; }
        const touchy = touchDevice();
        const html = `
            <div class="uc-tip__title">${esc(r.title)}</div>
            ${r.rows?.length ? `<dl>${r.rows.map(row => `
                <div><dt>${row.color ? `<i style="background:${esc(row.color)}"></i>` : ''}${esc(row.label)}</dt>
                <dd>${esc(row.value)}${row.note ? ` <small>${esc(row.note)}</small>` : ''}</dd></div>`).join('')}</dl>` : ''}
            ${(r.more ?? []).map(m => `<div class="uc-tip__more">${esc(m)}</div>`).join('')}
            ${touchy && r.day ? `<button type="button" class="btn btn--secondary uc-tip__open" data-open-day="${esc(r.day)}">${esc(t('chart.openDay'))} ›</button>` : ''}`;
        const over = u.over?.getBoundingClientRect() ?? this.$plot.getBoundingClientRect();
        this.tooltip.show({html, x: over.left + u.cursor.left, plotTop: over.top, touch: touchy});
    }
}

export { UPlotCard, rangeWindow, tipLeft, padForBars, token };
