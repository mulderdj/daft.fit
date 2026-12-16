// @ts-check
//
// Which layout the app is in. The CSS breakpoints match these numbers
// (see src/css/ride.css); JS uses this where behaviour changes per layout.
//

const PHONE_MAX = 599;
const DESKTOP_MIN = 1200;
const TV_MIN = {width: 2200, height: 1100};

function layoutFor(width, height, coarse = true) {
    if(coarse && height <= PHONE_MAX && width > height && width < DESKTOP_MIN) return 'phone-landscape';
    if(width <= PHONE_MAX) return 'phone';
    if(width < DESKTOP_MIN) return 'tablet';
    if(width >= TV_MIN.width && height >= TV_MIN.height) return 'tv';
    return 'desktop';
}

function isFinePointer() {
    if(typeof matchMedia !== 'function') return false;
    return matchMedia('(pointer: fine)').matches && !matchMedia('(pointer: coarse)').matches;
}

/**
 * The page's size as the CSS breakpoints see it. On a touch screen innerWidth
 * isn't that: with content wider than the screen (the landscape cards, just
 * after turning back to portrait) the browser zooms out and innerWidth grows along.
 */
function viewport(coarse) {
    const root = document.documentElement;
    return coarse && root.clientWidth > 0 && root.clientHeight > 0 ?
        {width: root.clientWidth, height: root.clientHeight} :
        {width: window.innerWidth, height: window.innerHeight};
}

function currentLayout() {
    const coarse = !isFinePointer();
    const {width, height} = viewport(coarse);
    return layoutFor(width, height, coarse);
}

function isPhone(layout = currentLayout()) {
    return layout === 'phone' || layout === 'phone-landscape';
}

// the live chart on a phone has room for the last 5 minutes only; the
// rider's own choice (5 min / 20 min / whole ride) applies on wider screens
function chartRangeFor(layout, saved) {
    return isPhone(layout) ? '5' : saved;
}

export { layoutFor, currentLayout, isPhone, chartRangeFor };
