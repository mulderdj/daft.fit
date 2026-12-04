/**
 * @jest-environment jsdom
 */
import { detect, platform, startPlatform } from '../../src/platform/index.js';

describe('platform', () => {
    afterEach(() => { delete window.Capacitor; });

    test('a browser is the web: nothing native, no patch to load', async () => {
        expect(detect()).toBe('web');
        expect(platform).toMatchObject({kind: 'web', native: false, android: false, desktop: false});
        expect(await startPlatform()).toBe(platform);
    });

    test('Capacitor\'s bridge in the page is the Android app', () => {
        window.Capacitor = {getPlatform: () => 'android'};
        expect(detect()).toBe('android');
        window.Capacitor = {isNativePlatform: () => true};
        expect(detect()).toBe('android');
        window.Capacitor = {isNativePlatform: () => false, getPlatform: () => 'web'};
        expect(detect()).toBe('web');
    });
});

test('only the platform layer imports Capacitor', () => {
    const fs = require('node:fs');
    const path = require('node:path');
    const root = path.join(__dirname, '../../src');
    const offenders = [];
    const walk = dir => {
        for(const e of fs.readdirSync(dir, {withFileTypes: true})) {
            const p = path.join(dir, e.name);
            if(e.isDirectory()) { if(p !== path.join(root, 'platform')) walk(p); continue; }
            if(/\.js$/.test(e.name) && /from '@capacitor/.test(fs.readFileSync(p, 'utf8'))) offenders.push(path.relative(root, p));
        }
    };
    walk(root);
    expect(offenders).toEqual([]);
});
