import { ridePreview } from '../../src/training/ride-preview.js';

describe('ridePreview', () => {
    test('power line in bucket means and a thinned GPS track', () => {
        const samples = Array.from({length: 1200}, (_, t) => ({t, power: t < 600 ? 100 : 300, lat: 45 + t / 1e4, lon: 5 + t / 1e4}));
        const p = ridePreview(samples, {points: 4, trackPoints: 100});
        expect(p.plot).toEqual({key: 'power', values: [100, 100, 300, 300]});
        expect(p.track.length).toBeLessThanOrEqual(101);
        expect(p.track.at(-1)).toEqual({lat: samples.at(-1).lat, lon: samples.at(-1).lon});
    });
    test('falls back to heart rate; no GPS gives no track', () => {
        const p = ridePreview(Array.from({length: 100}, () => ({heartRate: 140, lat: 0, lon: 0})));
        expect(p.plot.key).toBe('heartRate');
        expect(p.track).toEqual([]);
    });
    test('a pause without values keeps the level, not a dip to zero', () => {
        const samples = Array.from({length: 300}, (_, t) => ({heartRate: t >= 100 && t < 200 ? null : 140}));
        expect(ridePreview(samples, {points: 3}).plot.values).toEqual([140, 140, 140]);
    });
    test('nothing to show: null', () => {
        expect(ridePreview([{t: 0}])).toBeNull();
    });
});

describe('ridePreview: height profile', () => {
    test('no power: the height profile before heart rate', () => {
        const samples = Array.from({length: 100}, (_, t) => ({heartRate: 140, altitude: 300 + t}));
        expect(ridePreview(samples).plot.key).toBe('altitude');
    });
    test('a flat ride (indoor altitude stuck) falls through to heart rate', () => {
        const samples = Array.from({length: 100}, () => ({heartRate: 140, altitude: 12}));
        expect(ridePreview(samples).plot.key).toBe('heartRate');
    });
});
