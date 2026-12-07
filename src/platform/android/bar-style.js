// @ts-check
//
// The style of Android's status and navigation bar icons. With a WebView
// older than Chromium 140, Capacitor lays the page out between the bars, so
// the bars sit on the activity's own background, which follows the system's
// light or dark mode (Theme.AppCompat.DayNight), not the app's theme: the
// icons have to follow the system too (DEFAULT), or a dark app on a light
// phone gets white icons on a white bar (Android 15). From Chromium 140 the
// page is drawn under the bars (viewport-fit=cover): the icons follow the
// app's theme.
//

const EDGE_TO_EDGE_CHROMIUM = 140;

/** @param {string} userAgent @returns {number} 0 when unknown */
function chromiumOf(userAgent) {
    return Number(/Chrome\/(\d+)/.exec(String(userAgent ?? ''))?.[1] ?? 0);
}

/**
 * 'LIGHT' (dark icons), 'DARK' (light icons) or 'DEFAULT' (as the system)
 * @param {'light' | 'dark'} mode the app's theme
 * @param {string} userAgent
 */
function barStyleFor(mode, userAgent) {
    const v = chromiumOf(userAgent);
    if(v > 0 && v < EDGE_TO_EDGE_CHROMIUM) return 'DEFAULT';
    return mode === 'light' ? 'LIGHT' : 'DARK';
}

export { barStyleFor, chromiumOf, EDGE_TO_EDGE_CHROMIUM };
