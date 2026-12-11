// Cropping an activity: only the chosen part is kept, written again as a .fit.
import { fit } from '../../src/fit/fit.js';
import { readRide } from '../../src/training/fit-records.js';
import { cropFit, cropTimeline } from '../../src/training/crop-ride.js';

const T = Date.UTC(2026, 11, 1, 8);
/** A 20-minute run at 3 m/s on a treadmill, then 20 minutes standing still (Stop forgotten). */
function forgotStop({sport = 'running', subSport = 'treadmill'} = {}) {
    const records = Array.from({length: 2400}, (_, i) => ({
        timestamp: T + i * 1000,
        heart_rate: i < 1200 ? 150 : 90,
        speed: i < 1200 ? 3 : 0,
        distance: Math.min(i, 1200) * 3,
        ...(sport === 'cycling' ? {power: i < 1200 ? 220 : 0} : {}),
    }));
    return fit.localActivity.encode({records, laps: [{start_time: T, timestamp: T + 2399 * 1000}],
        events: [{timestamp: T, event: 'timer', event_type: 'start'}, {timestamp: T + 2399 * 1000, event: 'timer', event_type: 'stop_all'}],
        ftp: 260, sport, subSport});
}

test('the timeline: seconds from the start, with distance and heart rate', () => {
    const {startMs, endMs, points} = cropTimeline(forgotStop());
    expect([startMs, endMs]).toEqual([T, T + 2399 * 1000]);
    expect(points).toHaveLength(2400);
    expect(points[600]).toMatchObject({t: 600, d: 1800, hr: 150});
});

test('cropped: only the window is kept, distance starts at zero, sport, sub-sport and FTP carry over', () => {
    const cut = readRide(cropFit(forgotStop(), T + 60_000, T + 1199_000));
    expect(cut.samples).toHaveLength(1140);
    expect(cut.samples[0].distance).toBe(0);
    expect(cut.samples.at(-1).distance).toBe(3417);
    expect(cut.samples.every(s => s.heartRate === 150)).toBe(true);
    expect(cut.sport).toBe('running');
    expect(cut.subSport).toBe('treadmill');
    const ride = readRide(cropFit(forgotStop({sport: 'cycling', subSport: 'generic'}), T, T + 1199_000));
    expect(ride.ftp).toBe(260);
    expect(ride.samples.every(s => s.power === 220)).toBe(true);
});

test('too short, backwards or empty windows are refused', () => {
    const view = forgotStop();
    expect(() => cropFit(view, T, T + 30_000)).toThrow(/at least 60 seconds/);
    expect(() => cropFit(view, T + 600_000, T)).toThrow();
    expect(() => cropFit(view, T + 5_000_000, T + 6_000_000)).toThrow(/Nothing was recorded/);
});
