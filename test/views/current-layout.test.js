/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { currentLayout } from '../../src/views/layout.js';

const set = (o, k, value) => Object.defineProperty(o, k, {value, configurable: true});
const size = (inner, client) => {
    set(window, 'innerWidth', inner[0]); set(window, 'innerHeight', inner[1]);
    set(document.documentElement, 'clientWidth', client[0]); set(document.documentElement, 'clientHeight', client[1]);
};
const pointer = fine => { window.matchMedia = q => ({matches: q.includes('fine') === fine, addEventListener() {}, removeEventListener() {}}); };
const original = window.matchMedia;
afterEach(() => { window.matchMedia = original; size([1024, 768], [0, 0]); });

describe('the layout in use', () => {
    test('a phone turned back to portrait is a phone, though wide content zoomed the page out', () => {
        pointer(false);
        size([870, 425], [870, 425]);
        expect(currentLayout()).toBe('phone-landscape');
        size([870, 1780], [425, 870]);
        expect(currentLayout()).toBe('phone');
    });

    test('with a mouse the window counts, scroll bar included, as in the CSS breakpoints', () => {
        pointer(true);
        size([1200, 900], [1185, 900]);
        expect(currentLayout()).toBe('desktop');
    });
});
