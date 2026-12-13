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

test('installPowerMonitor forwards suspend as lock:hidden and emits desktop:power-state', () => {
    const { xf } = require('../../src/functions.js');
    const { installPowerMonitor } = require('../../src/platform/desktop.js');
    let handler = null;
    const stop = installPowerMonitor({ onPowerState: fn => { handler = fn; return () => { handler = null; }; } });
    const events = [];
    const sub1 = xf.sub('lock:hidden', () => events.push('lock:hidden'));
    const sub2 = xf.sub('desktop:power-state', state => events.push(state));
    try {
        handler('suspend');
        handler('resume');
        expect(events).toEqual(['lock:hidden', 'suspend', 'resume']);
    } finally {
        stop();
        xf.unsub('lock:hidden', sub1);
        xf.unsub('desktop:power-state', sub2);
    }
});
