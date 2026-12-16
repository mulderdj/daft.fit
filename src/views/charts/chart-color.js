// @ts-check
//
// A colour for a chart: the theme's --chart-<name> when it has one, else the
// theme colour itself. Light and outdoor themes keep their colours dark
// enough for text; lines and areas need less contrast (3:1, not 4.5:1), so
// those themes give charts brighter twins (packages/ui/css/tokens-sport.css).

import { DEFAULT_PERCENTAGES } from '../../analytics.js';

/**
 * @param {Element} el where the theme applies
 * @param {string} name a theme colour, e.g. '--accent', '--zone-3'
 * @param {string} [fallback]
 */
function chartColor(el, name, fallback = '#888') {
    // the theme's colours are set on the body: read once a frame, not once a
    // chart and colour (each read made the browser work out the styles again)
    const key = `${name}|${fallback}`;
    if(!isRoot(el, name)) return read(el, name, fallback);
    // a theme switch redraws the charts in the same frame (and a hidden page
    // has no frames to clear the memo): what was read under another theme is gone
    const theme = themeNow();
    if(theme !== memoTheme) { memo.clear(); memoTheme = theme; }
    if(!memo.has(key)) {
        if(!memo.size) clearSoon();
        memo.set(key, read(el, name, fallback));
    }
    return /** @type {string} */ (memo.get(key));
}

/** @type {Map<string, string>} */
const memo = new Map();
let memoTheme = '';
/** @type {MediaQueryList | null | undefined} */
let light;
// the theme's classes and palette on the body, and the system's light or dark (auto theme)
const themeNow = () => {
    if(light === undefined) light = typeof matchMedia === 'function' ? matchMedia('(prefers-color-scheme: light)') : null;
    const b = document.body;
    return `${b?.className ?? ''}|${b?.getAttribute('data-palette') ?? ''}|${light?.matches ?? ''}`;
};
const clearSoon = () => {
    const later = typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (/** @type {() => void} */ f) => setTimeout(f, 16);
    later(() => memo.clear());
};

/** @param {Element} el @param {string} name @param {string} fallback */
function read(el, name, fallback) {
    const css = getComputedStyle(el);
    return css.getPropertyValue(`--chart-${name.replace(/^--/, '')}`).trim() || css.getPropertyValue(name).trim() || fallback;
}

// an element under the body that doesn't set this colour on the way there
/** @param {Element} el @param {string} name */
function isRoot(el, name) {
    const own = [name, `--chart-${name.replace(/^--/, '')}`].map(n => `${n}:`);
    for(let e = el; e && e !== document.body; e = /** @type {Element} */ (e.parentElement)) {
        const style = e.getAttribute?.('style')?.replace(/\s+/g, '');
        if(style && own.some(n => style.includes(n))) return false;
    }
    return el.isConnected;
}

/**
 * A power line's stroke: each stretch in its zone's colour, hard steps at the zone
 * borders. One for the activity page's chart and the full-screen map's.
 * @param {CanvasRenderingContext2D} ctx @param {(watts: number) => number} y
 * @param {number | null} ftp @param {string[]} zones @param {string} plain with no FTP
 * @returns {CanvasGradient | string}
 */
function zoneStroke(ctx, y, ftp, zones, plain) {
    if(!ctx?.createLinearGradient || !(ftp && ftp > 0)) return plain;
    const top = ftp * 1.6, y0 = y(0), y1 = y(top);
    if(!Number.isFinite(y0) || !Number.isFinite(y1) || y0 === y1) return plain;
    const g = ctx.createLinearGradient(0, y0, 0, y1);
    const stops = [0, ...DEFAULT_PERCENTAGES.map(p => p * ftp / top), 1];
    zones.forEach((z, i) => {
        g.addColorStop(Math.min(1, stops[i]), z);
        g.addColorStop(Math.min(1, stops[i + 1]), z);
    });
    return g;
}

export { chartColor, zoneStroke };
