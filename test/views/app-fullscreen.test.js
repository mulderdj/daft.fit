/**
 * @jest-environment jsdom
 */
// Full screen announces itself, so the Android app can hide its system bars.

const { initAppFullscreen } = require('../../src/views/app-fullscreen.js');

test('entering and leaving full screen is announced as app:fullscreen', async () => {
    window.matchMedia = () => ({matches: true});   // a phone: no browser Fullscreen API
    document.body.innerHTML = '<button data-app-fullscreen></button>';
    const seen = [];
    window.addEventListener('app:fullscreen', e => seen.push(e.detail));
    const fs = initAppFullscreen(document);
    await fs.enter();
    expect(document.body.classList.contains('is-app-full')).toBe(true);
    await fs.exit();
    expect(seen).toEqual([false, true, false]);
    fs.destroy();
});
