// @ts-check
//
// A colour for a chart: the theme's --chart-<name> when it has one, else the
// theme colour itself. Light and outdoor themes keep their colours dark
// enough for text; lines and areas need less contrast (3:1, not 4.5:1), so
// those themes give charts brighter twins (packages/ui/css/tokens-sport.css).

/**
 * @param {Element} el where the theme applies
 * @param {string} name a theme colour, e.g. '--accent', '--zone-3'
 * @param {string} [fallback]
 */
function chartColor(el, name, fallback = '#888') {
    // the theme's colours are set on the body: read once a frame, not once a
    // chart and colour (each read made the browser work out the styles again)
    const key = `${name}|${fallback}`;
    if(!isRoot(el)) return read(el, name, fallback);
    if(!memo.has(key)) {
        if(!memo.size) clearSoon();
        memo.set(key, read(el, name, fallback));
    }
    return /** @type {string} */ (memo.get(key));
}

/** @type {Map<string, string>} */
const memo = new Map();
const clearSoon = () => {
    const later = typeof requestAnimationFrame === 'function' ? requestAnimationFrame : (/** @type {() => void} */ f) => setTimeout(f, 16);
    later(() => memo.clear());
};

/** @param {Element} el @param {string} name @param {string} fallback */
function read(el, name, fallback) {
    const css = getComputedStyle(el);
    return css.getPropertyValue(`--chart-${name.replace(/^--/, '')}`).trim() || css.getPropertyValue(name).trim() || fallback;
}

// an element under the body with no theme colours of its own on the way there
/** @param {Element} el */
function isRoot(el) {
    for(let e = el; e && e !== document.body; e = /** @type {Element} */ (e.parentElement)) {
        if(e.getAttribute?.('style')?.includes('--')) return false;
    }
    return el.isConnected;
}

export { chartColor };
