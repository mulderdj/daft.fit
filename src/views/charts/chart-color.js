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
    const css = getComputedStyle(el);
    return css.getPropertyValue(`--chart-${name.replace(/^--/, '')}`).trim() || css.getPropertyValue(name).trim() || fallback;
}

export { chartColor };
