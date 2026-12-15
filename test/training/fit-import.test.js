/**
 * @jest-environment jsdom
 */
import './fake-idb.js';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';
import { importFitFiles } from '../../src/training/fit-import.js';
import { activityFromTrack } from '../../src/training/track-activity.js';
import { fit } from '../../src/fit/fit.js';
import { isRecordedHere } from '../../src/training/ride-files.js';

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings'];
let n = 0;
beforeEach(async () => {
    await idb.start(`fit-import-${n++}`, 6, STORES);
    history.connect({api: null, linked: () => false, thresholdsOn: null});
});

const T = new Date(2026, 10, 18, 7, 30).getTime();

function fitFile(name, start, seconds = 120) {
    const records = Array.from({length: seconds}, (_, i) => ({
        timestamp: start + i * 1000, power: 200, cadence: 85, speed: 8, heart_rate: 135, distance: i * 8,
    }));
    const view = fit.localActivity.encode({records, laps: [], events: [], ftp: 250});
    return new File([view.buffer], name);
}

test('readable files become rides; the same files again are skipped', async () => {
    const files = [fitFile('Morning.fit', T), fitFile('Evening.fit', T + 10 * 3600000)];
    const first = await importFitFiles(files, {ftp: 250, weight: 75});
    expect(first.added).toEqual(['Morning.fit', 'Evening.fit']);
    const rides = await history.summaries();
    expect(rides.map(r => [r.id, r.source, r.name])).toEqual([
        [`fit-${T}`, 'fit', 'Morning'], [`fit-${T + 10 * 3600000}`, 'fit', 'Evening']]);
    expect(rides[0].avgPower).toBe(200);
    expect(rides[0].duration).toBe(120);
    const again = await importFitFiles([fitFile('Morning.fit', T), fitFile('Evening.fit', T + 10 * 3600000)], {ftp: 250, weight: 75});
    expect(again).toEqual({added: [], skipped: ['Morning.fit', 'Evening.fit'], unreadable: []});
});

test('a file starting 60 s after a ride already there is skipped', async () => {
    await history.saveSummary({version: 1, id: 'r1', day: '2026-11-18', start: T, duration: 3600, tss: 50});
    const out = await importFitFiles([fitFile('Garmin.fit', T + 60000)], {ftp: 250, weight: 75});
    expect(out.skipped).toEqual(['Garmin.fit']);
    expect((await history.summaries()).map(r => r.id)).toEqual(['r1']);
});

test('a broken file is listed as unreadable, the rest goes on', async () => {
    const out = await importFitFiles([new File([new Uint8Array(20)], 'broken.fit'), fitFile('ok.fit', T)], {ftp: 250, weight: 75});
    expect(out.unreadable).toEqual(['broken.fit']);
    expect(out.added).toEqual(['ok.fit']);
});

describe('the message after an import', () => {
    const { importMessage } = require('../../src/training/fit-import.js');
    test('says what was added, skipped and unreadable', () => {
        expect(importMessage({added: ['a', 'b'], skipped: [], unreadable: []})).toBe('Imported 2 rides.');
        expect(importMessage({added: ['a'], skipped: ['b'], unreadable: ['c.fit', 'd.fit']}))
            .toBe('Imported 1 ride. 1 was already there. Could not read: c.fit, d.fit.');
        expect(importMessage({added: [], skipped: ['b', 'c'], unreadable: []})).toBe('No new rides: 2 were already there.');
        expect(importMessage({added: [], skipped: [], unreadable: []})).toBe('No .fit files chosen.');
    });
});

// a recorded ride as a phone app or Strava exports it: times, heart rate, cadence and power in the extensions
function gpxRide(name, start, seconds = 120) {
    const pts = Array.from({length: seconds}, (_, i) => `<trkpt lat="${45.2 + i * 0.00007}" lon="5.7"><ele>${200 + i * 0.1}</ele><time>${new Date(start + i * 1000).toISOString()}</time>
        <extensions><power>210</power><gpxtpx:TrackPointExtension><gpxtpx:hr>140</gpxtpx:hr><gpxtpx:cad>88</gpxtpx:cad></gpxtpx:TrackPointExtension></extensions></trkpt>`).join('');
    return new File([`<?xml version="1.0"?><gpx version="1.1" creator="x" xmlns="http://www.topografix.com/GPX/1/1" xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1"><trk><name>Ride</name><type>cycling</type><trkseg>${pts}</trkseg></trk></gpx>`], name);
}

test('.gpx and .tcx recordings import as rides, with what they hold; a route without times is no activity', async () => {
    const tcxPts = Array.from({length: 90}, (_, i) => `<Trackpoint><Time>${new Date(T + 86400000 + i * 1000).toISOString()}</Time><Position><LatitudeDegrees>${45.2 + i * 0.00003}</LatitudeDegrees><LongitudeDegrees>5.7</LongitudeDegrees></Position><DistanceMeters>${i * 3}</DistanceMeters><HeartRateBpm><Value>150</Value></HeartRateBpm></Trackpoint>`).join('');
    const tcx = new File([`<?xml version="1.0"?><TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2"><Activities><Activity Sport="Running"><Lap><Track>${tcxPts}</Track></Lap></Activity></Activities></TrainingCenterDatabase>`], 'Run.tcx');
    const route = new File(['<?xml version="1.0"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1"><trk><trkseg><trkpt lat="45.2" lon="5.7"><ele>200</ele></trkpt><trkpt lat="45.21" lon="5.7"><ele>210</ele></trkpt></trkseg></trk></gpx>'], 'Route.gpx');
    const res = await importFitFiles([gpxRide('Saturday.gpx', T), tcx, route], {ftp: 250, weight: 75});
    expect(res.added).toEqual(['Saturday.gpx', 'Run.tcx']);
    expect(res.unreadable).toEqual(['Route.gpx']);
    const rides = await history.summaries();
    const ride = rides.find(r => r.name === 'Saturday'), run = rides.find(r => r.name === 'Run');
    expect([ride.id, ride.source, ride.avgPower, ride.duration]).toEqual([`fit-${T}`, 'fit', 210, 120]);
    expect(Math.round(ride.distance / 10)).toBe(Math.round(119 * 7.8 / 10));   // 0.00007° of latitude a second ≈ 7.8 m
    expect(run.sport).toBe('run');
    expect(Math.round(run.distance)).toBe(267);
    // the same again: skipped, as a .fit
    expect((await importFitFiles([gpxRide('Saturday.gpx', T)])).skipped).toEqual(['Saturday.gpx']);
});

test('noisy .gpx track with GPS jitter and multipath spike is smoothed without inflating speed or distance', async () => {
    const start = T + 3 * 86400000;
    const mPerDegLon = (6371008.8 * Math.PI / 180) * Math.cos(45.2 * Math.PI / 180);
    const mPerDegLat = 6371008.8 * Math.PI / 180;
    // Deterministic pseudo-Gaussian jitter (+/- 3.5 m) around 0.00007 deg/s (~7.78 m/s)
    let seed = 1337;
    const gaussian = () => {
        seed = (1664525 * seed + 1013904223) >>> 0;
        const u1 = Math.max(1e-9, ((seed + 0.5) / 4294967296));
        seed = (1664525 * seed + 1013904223) >>> 0;
        const u2 = (seed + 0.5) / 4294967296;
        return Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    };
    const pts = Array.from({length: 120}, (_, i) => {
        let lat = 45.2 + i * 0.00007 + (gaussian() * 3.5) / mPerDegLat;
        let lon = 5.7 + (gaussian() * 3.5) / mPerDegLon;
        if(i === 60) lon += 0.00105; // 80 m multipath outlier
        return `<trkpt lat="${lat.toFixed(7)}" lon="${lon.toFixed(7)}"><ele>${200 + i * 0.05}</ele><time>${new Date(start + i * 1000).toISOString()}</time></trkpt>`;
    }).join('');
    const xml = `<?xml version="1.0"?><gpx version="1.1" creator="x" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>Noisy</name><type>cycling</type><trkseg>${pts}</trkseg></trk></gpx>`;
    const parsed = activityFromTrack(xml, 'Noisy.gpx');
    expect(parsed).toBeTruthy();
    const maxSpeed = Math.max(...parsed.samples.map(s => s.speed ?? 0));
    expect(maxSpeed).toBeLessThan(15);

    const trueDist = 119 * 0.00007 * mPerDegLat;
    const res = await importFitFiles([new File([xml], 'Noisy.gpx')], {ftp: 250, weight: 75});
    expect(res.added).toEqual(['Noisy.gpx']);
    const ride = (await history.summaries()).find(r => r.name === 'Noisy');
    expect(Math.abs(ride.distance - trueDist) / trueDist).toBeLessThan(0.05);
});

test('an imported .fit is kept for the ride page, not as a ride recorded here', async () => {
    const {added} = await importFitFiles([fitFile('Kept.fit', T)], {ftp: 250});
    expect(added).toEqual(['Kept.fit']);
    const id = `fit-${T}`;
    const record = await idb.get('activity', id);
    expect(record.source).toBe('imported-fit');
    const file = await history.rideFile(id);
    expect(file.source).toBe('imported-fit');
    expect(file.view.byteLength).toBeGreaterThan(100);
    expect(isRecordedHere(record)).toBe(false);
});

test('a ride imported before files were kept gets its file when imported again', async () => {
    await importFitFiles([fitFile('Old.fit', T)], {ftp: 250});
    await idb.remove('activity', `fit-${T}`);
    const again = await importFitFiles([fitFile('Old.fit', T)], {ftp: 250});
    expect(again.skipped).toEqual(['Old.fit']);
    expect((await idb.get('activity', `fit-${T}`)).source).toBe('imported-fit');
});

test('a ride that followed a workout is named after it', async () => {
    const records = Array.from({length: 120}, (_, i) => ({timestamp: T + i * 1000, power: 200, cadence: 85, speed: 8, heart_rate: 135, distance: i * 8}));
    const workout = {meta: {name: 'Endurance + Strides'}, intervals: [{duration: 120, steps: [{duration: 120, power: 0.8}]}]};
    const view = fit.localActivity.encode({records, laps: [], events: [], ftp: 250, workout});
    await importFitFiles([new File([view.buffer], 'workout-14-12-2026-at-23-01h.fit')], {ftp: 250});
    expect((await idb.get('externalRides', `fit-${T}`)).name).toBe('Endurance + Strides');
});

test('an imported ride is that day\'s planned workout, done', async () => {
    const e = await history.addPlanEntry('2026-11-18', {id: 'w1', meta: {name: 'Endurance'}, intervals: []});
    await importFitFiles([fitFile('Planned.fit', T)], {ftp: 250});
    const entry = (await history.planEntries()).find(x => x.id === e.id);
    expect(entry.rideId).toBe(`fit-${T}`);
});

test('a ride imported before the matching: importing it again marks the plan done', async () => {
    await importFitFiles([fitFile('Early.fit', T)], {ftp: 250});
    const e = await history.addPlanEntry('2026-11-18', {id: 'w2', meta: {name: 'Endurance'}, intervals: []});
    const again = await importFitFiles([fitFile('Early.fit', T)], {ftp: 250});
    expect(again.skipped).toEqual(['Early.fit']);
    expect((await history.planEntries()).find(x => x.id === e.id).rideId).toBe(`fit-${T}`);
});

test('a file from another device is read with the rider\'s FTP of the day it was ridden, not its own', async () => {
    history.connect({thresholdsOn: day => ({ftp: day === '2026-11-18' ? 200 : 999})});
    await importFitFiles([fitFile('Watch.fit', T)], {ftp: 250, weight: 75});
    const [ride] = await history.summaries();
    expect(ride.ftp).toBe(200);
    expect(ride.loadSource).toBe('power');
});
