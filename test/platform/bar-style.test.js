import { barStyleFor, chromiumOf } from '../../src/platform/android/bar-style.js';

const ua = v => `Mozilla/5.0 (Linux; Android 15; Pixel 8 Build/AP3A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/${v}.0.6367.219 Mobile Safari/537.36`;

describe('Android bar icons', () => {
    test('an older WebView: the bars sit on the system\'s background, the icons follow the system', () => {
        expect(chromiumOf(ua(124))).toBe(124);
        expect(barStyleFor('dark', ua(124))).toBe('DEFAULT');
        expect(barStyleFor('light', ua(124))).toBe('DEFAULT');
    });

    test('edge to edge (Chromium 140+): the icons follow the app\'s theme', () => {
        expect(barStyleFor('light', ua(140))).toBe('LIGHT');
        expect(barStyleFor('dark', ua(141))).toBe('DARK');
        expect(barStyleFor('dark', 'unknown')).toBe('DARK');
    });
});
