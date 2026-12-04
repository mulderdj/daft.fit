/**
 * @jest-environment jsdom
 */
// Full screen in the Android app: the header keeps clear of the camera hole.

jest.mock('@capacitor/core', () => ({registerPlugin: () => ({get: async () => ({rects: [], width: 400, height: 880})})}));

const { topHoles, fitAroundHoles } = require('../../src/platform/android/cutout.js');

// a header of icons laid out left to right; an icon's margin-left moves it and those after it,
// up to the right-hand group (autoAt: its first icon has margin-left: auto, which absorbs the shift)
function header(lefts, {width = 400, top = 8, size = 40, autoAt = lefts.length} = {}) {
    document.body.innerHTML = `<header>${lefts.map(() => '<button></button>').join('')}</header>`;
    const h = document.querySelector('header');
    const kids = [...h.children];
    const ml = el => parseFloat(el.style.marginLeft) || 0;
    const free = autoAt < lefts.length ? lefts[autoAt] - (lefts[autoAt - 1] + size) : Infinity;
    // past the free space the auto margin is gone and the right-hand group is pushed too
    const shift = i => i < autoAt ? kids.slice(0, i + 1).reduce((s, el) => s + ml(el), 0)
                                  : Math.max(0, kids.slice(0, autoAt).reduce((s, el) => s + ml(el), 0) - free);
    kids.forEach((el, i) => {
        el.getBoundingClientRect = () => {
            const left = lefts[i] + shift(i) - (parseFloat(el.style.marginRight) || 0);
            const t = top + (parseFloat(h.style.paddingTop) || 0);
            return {left, right: left + size, top: t, bottom: t + size, width: size, height: size};
        };
    });
    h.getBoundingClientRect = () => ({left: 0, right: width, top: 0, bottom: 56, width, height: 56});
    Object.defineProperty(h, 'clientWidth', {value: width});
    Object.defineProperty(h, 'scrollWidth', {get: () => Math.max(width, ...kids.map(k => k.getBoundingClientRect().right))});
    return h;
}

describe('camera cutout', () => {
    test('only holes at the top count', () => {
        expect(topHoles({rects: [{left: 180, top: 0, right: 210, bottom: 30}, {left: 0, top: 400, right: 30, bottom: 440}], height: 880}))
            .toEqual([{left: 180, top: 0, right: 210, bottom: 30}]);
    });

    test('no icon under the hole: nothing moves', () => {
        const h = header([10, 60, 110, 300]);
        expect(fitAroundHoles(h, [{left: 185, top: 0, right: 215, bottom: 30}])).toBe('clear');
        expect(h.style.paddingTop).toBe('');
    });

    test('the icon under the hole moves past it into the free space', () => {
        const h = header([10, 60, 110, 160, 300, 350], {autoAt: 4});   // the 4th icon (GPS) sits under the hole
        expect(fitAroundHoles(h, [{left: 165, top: 0, right: 195, bottom: 30}])).toBe('beside');
        expect(h.children[3].style.marginLeft).toBe('41px');
        expect(h.style.paddingTop).toBe('');
    });

    test('the hidden screen hint over the middle does not count', () => {
        const h = header([10, 60, 110, 300]);
        const hint = document.createElement('div');
        hint.style.cssText = 'position: absolute; visibility: hidden';
        hint.getBoundingClientRect = () => ({left: 150, right: 250, top: 10, bottom: 50, width: 100, height: 40});
        h.append(hint);
        expect(fitAroundHoles(h, [{left: 185, top: 0, right: 215, bottom: 30}])).toBe('clear');
        expect(h.style.paddingTop).toBe('');
    });

    test('no room beside it: the header goes just below the hole', () => {
        const h = header([10, 60, 110, 160, 210, 260, 310, 355], {autoAt: 5});
        expect(fitAroundHoles(h, [{left: 165, top: 0, right: 195, bottom: 30}])).toBe('below');
        expect(h.style.paddingTop).toBe('28px');
    });
});
