/**
 * @jest-environment jsdom
 */
// Data sources: a choice for each measurement two connected sensors give; gone when one leaves.
const mockDb = {measurement: 'metric', sources: {speed: 'ble:controllable', cadence: 'ble:controllable', power: 'ble:controllable'}};
jest.mock('../../src/db.js', () => ({get db() { return mockDb; }}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import { providersOf } from '../../src/views/data-sources.js';

beforeEach(() => { setLocale('en'); document.body.innerHTML = ''; });
const mount = () => { const el = document.createElement('data-sources'); document.body.append(el); return el; };
const legends = el => [...el.querySelectorAll('legend')].map(l => l.textContent);

test('one sensor: nothing to choose, a note says when there will be', () => {
    xf.dispatch('ble:controllable:connected');
    xf.dispatch('ble:controllable:speed', 8);
    const el = mount();
    expect(el.querySelectorAll('fieldset')).toHaveLength(0);
    expect(el.textContent).toContain('choose here which one counts');
    xf.dispatch('ble:controllable:disconnected');
});

test('the trainer and GPS both give speed: a choice appears, with their values; picking it sets the source', () => {
    const el = mount();
    xf.dispatch('ble:controllable:connected');
    xf.dispatch('ble:controllable:speed', 8);
    xf.dispatch('ble:controllable:cadence', 90);
    xf.dispatch('sensor:connected', {identifier: 'gps', id: 'gps', name: 'Precise (±5 m)'});
    xf.dispatch('gps:connected');
    xf.dispatch('gps:fix', {speed: 7.5});
    expect(providersOf('speed')).toEqual(['ble:controllable', 'gps']);
    expect(legends(el)).toEqual(['Speed']);   // cadence: the trainer alone
    const choices = [...el.querySelectorAll('.data-sources__choice')];
    expect(choices.map(c => c.querySelector('b').textContent)).toEqual(['Trainer', 'GPS']);
    expect(choices[0].querySelector('input').checked).toBe(true);
    expect(choices[0].querySelector('.data-sources__value').textContent).toBe('28.8 km/h');
    const sent = [];
    const ac = new AbortController();
    xf.sub('sources', v => sent.push(v), {signal: ac.signal});
    choices[1].querySelector('input').click();
    expect(sent).toEqual([{speed: 'gps'}]);
    ac.abort();

    // a cadence sensor joins: cadence too; the GPS leaves: speed goes
    xf.dispatch('ble:speedCadenceSensor:connected');
    xf.dispatch('ble:speedCadenceSensor:cadence', 88);
    expect(legends(el)).toEqual(['Cadence', 'Speed']);
    xf.dispatch('gps:disconnected');
    expect(legends(el)).toEqual(['Cadence']);
    xf.dispatch('ble:speedCadenceSensor:disconnected');
    xf.dispatch('ble:controllable:disconnected');
    expect(el.querySelectorAll('fieldset')).toHaveLength(0);
});

test('a sensor counts for a measurement only once it gives it', () => {
    const el = mount();
    xf.dispatch('ble:controllable:connected');
    xf.dispatch('ble:powerMeter:connected');
    xf.dispatch('ble:controllable:cadence', 90);
    expect(legends(el)).toEqual([]);
    xf.dispatch('ble:powerMeter:cadence', 91);
    expect(legends(el)).toEqual(['Cadence']);
    xf.dispatch('ble:powerMeter:disconnected');
    xf.dispatch('ble:controllable:disconnected');
});
