/**
 * @jest-environment jsdom
 */
import { xf } from '../../src/functions.js';
import { markLost, markBack, clearAll } from '../../src/views/sensor-dropout.js';

beforeEach(() => { clearAll(); document.body.innerHTML = ''; xf.dispatch('db:watchStatus', {watchStatus: 'stopped'}); });

describe('sensor dropout', () => {
    test('nothing is marked when not riding', () => {
        markLost('ble:heartRateMonitor');
        expect(document.body.dataset.lost).toBeUndefined();
    });
    test('a drop mid-ride marks the metrics it feeds, and reconnecting clears them', () => {
        xf.dispatch('db:watchStatus', {watchStatus: 'started'});
        markLost('ble:heartRateMonitor');
        expect(document.body.dataset.lost).toBe('hr');
        markLost('ble:speedCadenceSensor');
        expect(document.body.dataset.lost.split(' ').sort()).toEqual(['cadence', 'hr', 'speed']);
        markBack('ble:heartRateMonitor');
        expect(document.body.dataset.lost.split(' ').sort()).toEqual(['cadence', 'speed']);
    });
    test('a metric stays dim while another sensor feeding it is still lost', () => {
        xf.dispatch('db:watchStatus', {watchStatus: 'started'});
        markLost('ble:powerMeter');
        markLost('ble:controllable');
        markBack('ble:powerMeter');
        expect(document.body.dataset.lost).toContain('power');
        markBack('ble:controllable');
        expect(document.body.dataset.lost).toBeUndefined();
    });
    test('ending the ride clears everything', () => {
        xf.dispatch('db:watchStatus', {watchStatus: 'started'});
        markLost('ble:heartRateMonitor');
        xf.dispatch('db:watchStatus', {watchStatus: 'stopped'});
        expect(document.body.dataset.lost).toBeUndefined();
    });
});
