// @ts-check
//
// The chart along the foot of a full-screen map (route-map.js): the height
// profile, and the line the map's trace is coloured by, along the distance.
// A finger or the mouse on it puts a marker on the map (onPick).
//
//   const chart = new MapChart(host, {onPick: i => ...})
//   chart.show(series, colors)   series: {dist, alt, metric} (see Series)
//   chart.hide()
//   chart.height                 its height in CSS pixels (0 when hidden)

/**
 * @typedef {{
 *   dist: number[],
 *   alt: Array<number | null> | null,
 *   metric: {label: string, unit: string, values: Array<number | null>, format: (v: number) => string} | null,
 * }} Series
 * The activity page's colours (ride-chart.js): the heights in muted, each metric its own.
 * @typedef {{ink: string, muted: string, metric: string | ((ctx: CanvasRenderingContext2D, y: (v: number) => number) => string | CanvasGradient)}} Colors
 */

const L = 40, R = 40, T = 22, B = 18;

/** The index of the sample nearest this distance. @param {number[]} dist @param {number} d */
function nearestIndex(dist, d) {
    let lo = 0, hi = dist.length - 1;
    while(hi - lo > 1) {
        const mid = (lo + hi) >> 1;
        if(dist[mid] < d) lo = mid; else hi = mid;
    }
    return Math.abs(dist[lo] - d) <= Math.abs(dist[hi] - d) ? lo : hi;
}

/** The low and high of the numbers among these, or null. @param {Array<number | null>} vs */
function rangeOf(vs) {
    let lo = Infinity, hi = -Infinity;
    for(const v of vs) if(typeof v === 'number' && Number.isFinite(v)) { if(v < lo) lo = v; if(v > hi) hi = v; }
    return lo === Infinity ? null : {lo, hi};
}

const km = (/** @type {number} */ m) => `${(m / 1000).toFixed(m < 10_000 ? 2 : 1)} km`;

class MapChart {
    /** @param {HTMLElement} host @param {{onPick: (i: number | null) => void, label: string}} opts */
    constructor(host, {onPick, label}) {
        this.onPick = onPick;
        this.el = document.createElement('div');
        this.el.className = 'rm-chart';
        this.el.hidden = true;
        this.el.innerHTML = `<canvas role="img" aria-label="${label.replace(/[<>&"]/g, '')}"></canvas><output class="rm-chart__read" aria-live="off"></output>`;
        this.canvas = /** @type {HTMLCanvasElement} */ (this.el.querySelector('canvas'));
        this.read = /** @type {HTMLOutputElement} */ (this.el.querySelector('output'));
        host.append(this.el);
        /** @type {Series | null} */
        this.series = null;
        /** @type {Colors | null} */
        this.colors = null;
        /** @type {number | null} */
        this.at = null;
        const pick = (/** @type {PointerEvent} */ e) => {
            if(!this.series) return;
            const r = this.canvas.getBoundingClientRect();
            const f = Math.max(0, Math.min(1, (e.clientX - r.left - L) / Math.max(1, r.width - L - R)));
            const d = this.series.dist;
            this.at = nearestIndex(d, d[0] + f * (d[d.length - 1] - d[0]));
            this.draw();
            this.onPick(this.at);
        };
        this.canvas.addEventListener('pointerdown', e => { this.canvas.setPointerCapture?.(e.pointerId); pick(e); });
        this.canvas.addEventListener('pointermove', e => { if(e.pointerType === 'mouse' || e.buttons) pick(e); });
        this.canvas.addEventListener('pointerleave', e => { if(e.pointerType === 'mouse') { this.at = null; this.draw(); this.onPick(null); } });
    }

    /** Its height on screen (CSS px), 0 when hidden. */
    get height() {
        return this.el.hidden ? 0 : this.el.getBoundingClientRect().height;
    }

    /** @param {Series | null} series @param {Colors} colors */
    show(series, colors) {
        const has = !!series && series.dist.length >= 2 && (!!rangeOf(series.alt ?? []) || !!rangeOf(series.metric?.values ?? []));
        this.series = has ? series : null;
        this.colors = colors;
        this.at = null;
        this.el.hidden = !has;
        this.draw();
    }

    hide() {
        this.el.hidden = true;
        this.series = null;
        this.at = null;
    }

    draw() {
        const s = this.series, c = this.colors;
        if(!s || !c || this.el.hidden) return;
        const w = Math.max(1, Math.round(this.canvas.clientWidth || 320));
        const h = Math.max(1, Math.round(this.canvas.clientHeight || 120));
        const dpr = Math.min(3, Math.max(1, window.devicePixelRatio || 1));
        if(this.canvas.width !== Math.round(w * dpr) || this.canvas.height !== Math.round(h * dpr)) {
            this.canvas.width = Math.round(w * dpr);
            this.canvas.height = Math.round(h * dpr);
        }
        const ctx = this.canvas.getContext?.('2d');
        if(!ctx) return;
        ctx.save();
        ctx.scale(dpr, dpr);
        ctx.clearRect(0, 0, w, h);
        const d0 = s.dist[0], d1 = s.dist[s.dist.length - 1];
        const x = (/** @type {number} */ d) => L + ((d - d0) / Math.max(1, d1 - d0)) * (w - L - R);
        /** @param {Array<number | null>} vs @param {{lo: number, hi: number}} r @param {number} minSpan */
        const yOf = (vs, r, minSpan) => {
            const mid = (r.lo + r.hi) / 2, half = Math.max(r.hi - r.lo, minSpan) / 2;
            return (/** @type {number} */ v) => T + (1 - (v - (mid - half)) / (2 * half)) * (h - T - B);
        };
        ctx.font = '11px system-ui, sans-serif';
        ctx.textBaseline = 'middle';
        // the height profile: filled, from its lowest point
        const alt = s.alt ? rangeOf(s.alt) : null;
        if(s.alt && alt) {
            const y = yOf(s.alt, alt, 20);
            ctx.beginPath();
            let started = false, lastX = x(d0);
            s.alt.forEach((v, i) => {
                if(typeof v !== 'number' || !Number.isFinite(v)) return;
                const px = x(s.dist[i]);
                if(!started) { ctx.moveTo(px, h - B); ctx.lineTo(px, y(v)); started = true; } else ctx.lineTo(px, y(v));
                lastX = px;
            });
            ctx.lineTo(lastX, h - B);
            ctx.fillStyle = c.muted;
            ctx.globalAlpha = 0.2;
            ctx.fill();
            ctx.globalAlpha = 1;
            ctx.strokeStyle = c.muted;
            ctx.lineWidth = 1;
            ctx.stroke();
            ctx.fillStyle = c.muted;
            ctx.textAlign = 'right';
            ctx.fillText(`${Math.round(alt.hi)} m`, L - 6, T + 4);
            ctx.fillText(`${Math.round(alt.lo)} m`, L - 6, h - B - 4);
        }
        // the line the trace is coloured by, on its own scale (right)
        const met = s.metric ? rangeOf(s.metric.values) : null;
        if(s.metric && met) {
            const y = yOf(s.metric.values, met, 1);
            ctx.beginPath();
            let pen = false;
            s.metric.values.forEach((v, i) => {
                if(typeof v !== 'number' || !Number.isFinite(v)) { pen = false; return; }
                const px = x(s.dist[i]), py = y(v);
                if(pen) ctx.lineTo(px, py); else ctx.moveTo(px, py);
                pen = true;
            });
            ctx.strokeStyle = typeof c.metric === 'function' ? c.metric(ctx, y) : c.metric;
            ctx.lineWidth = 1.5;
            ctx.stroke();
            ctx.fillStyle = c.muted;
            ctx.textAlign = 'left';
            ctx.fillText(`${s.metric.format(met.hi)}`, w - R + 6, T + 4);
            ctx.fillText(`${s.metric.format(met.lo)}`, w - R + 6, h - B - 4);
        }
        // the distance along the foot
        ctx.fillStyle = c.muted;
        ctx.textAlign = 'left';
        ctx.fillText('0', L, h - B / 2);
        ctx.textAlign = 'right';
        ctx.fillText(km(d1 - d0), w - R, h - B / 2);
        // where the finger is: a line, and what is there
        if(this.at !== null) {
            const i = this.at, px = x(s.dist[i]);
            ctx.strokeStyle = c.ink;
            ctx.lineWidth = 1;
            ctx.beginPath();
            ctx.moveTo(px, T - 4);
            ctx.lineTo(px, h - B);
            ctx.stroke();
            const a = s.alt?.[i], m = s.metric?.values[i];
            this.read.textContent = [km(s.dist[i] - d0),
                typeof a === 'number' && Number.isFinite(a) ? `${Math.round(a)} m` : '',
                s.metric && typeof m === 'number' && Number.isFinite(m) ? `${s.metric.format(m)}${s.metric.unit ? ` ${s.metric.unit}` : ''}` : ''].filter(Boolean).join(' · ');
        } else {
            this.read.textContent = s.metric ? s.metric.label : '';
        }
        ctx.restore();
    }
}

export { MapChart, nearestIndex };
