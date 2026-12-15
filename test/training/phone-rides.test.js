/**
 * @jest-environment jsdom
 */
// A computer paired with the rider's phone: the phone's rides (the read-only
// copy, daftfit-replica) on the Training screen like the computer's own,
// each once, opening the ride analysis; never deleted from here.
import './fake-idb.js';
import './browser-stubs.js';
import { generateSecretKey, getPublicKey } from 'nostr-tools/pure';
import { idb } from '../../src/storage/idb.js';
import { history } from '../../src/training/history.js';
import { fit } from '../../src/fit/fit.js';
import { createPairedPhoneStore, createReplicaStore, memoryKeyValue } from '../../src/daft-backend/device-sync.js';
import { createPhoneLayer } from '../../src/daft-backend/phone-layer.js';
import { sha256Hex } from '../../src/daft-protocol/blob-sync.ts';
import { phoneRideSummary } from '../../src/views/analysis/phone-ride.js';
import { RidePage } from '../../src/views/analysis/ride-page.js';
import '../../src/views/training/feed.js';
import '../../src/views/training/day-dialog.js';

const STORES = ['session', 'workouts', 'activity', 'rideSummaries', 'plan', 'externalRides', 'hiddenRides', 'wellness', 'rideRatings'];
const rider = getPublicKey(generateSecretKey());
const device = getPublicKey(generateSecretKey());
const at = (day, h = 9) => Date.parse(`${day}T0${h}:00:00Z`);
const ride = (id, day, more = {}) => ({id, day, start: at(day), duration: 3600, tss: 50, name: id, sport: 'cycling', zoneSeconds: [600, 3000], ...more});

function fitBytes(start, seconds = 120) {
    const records = Array.from({length: seconds}, (_, i) => ({timestamp: start + i * 1000, power: 200, heart_rate: 140, cadence: 90, speed: 9, distance: (i + 1) * 9}));
    const v = fit.localActivity.encode({records, laps: [], events: [], ftp: 260});
    return new Uint8Array(v.buffer, v.byteOffset, v.byteLength).slice();
}

let n = 0;
let queued;
async function paired(phoneRides) {
    await idb.start(`phone-rides-${n++}`, 6, STORES);
    history.clearIgnoredMemory();
    const replica = createReplicaStore({kv: memoryKeyValue()});
    await replica.apply(rider, {type: 'changes', rider, cursor: 5, collections: {rides: {
        records: phoneRides.map(({id, ...data}) => ({id, updatedAt: 5, data})),
        tombstones: [],
    }}});
    queued = [];
    const queue = {items: async () => [], put: async (_r, changes) => { queued.push(...changes); }, drop: async () => {}};
    const layer = createPhoneLayer({rider: () => rider, view: replica.view, queue, rideBytes: async () => null});
    history.connect({phone: layer});
    return {replica, layer};
}

afterEach(() => history.connect({phone: null}));

describe('the phone\'s rides on the computer\'s Training screen', () => {
    test('listed with the computer\'s own, each once: the same id, or 80 % overlap with a Garmin copy', async () => {
        await paired([ride('p1', '2026-12-01'), ride('p2', '2026-12-02'), ride('c1', '2026-12-03')]);
        await history.saveSummary(ride('c1', '2026-12-03'));                    // recorded here, sent to the phone
        await idb.put('externalRides', {...ride('garmin-9', '2026-12-02'), source: 'garmin', start: at('2026-12-02') + 60_000});
        const all = await history.summaries();
        expect(all.map(s => s.id).sort()).toEqual(['c1', 'p1', 'p2']);
        const p2 = all.find(s => s.id === 'p2');
        expect(p2.onPhone).toBe(true);
        expect(p2.mergedIds).toEqual(['p2', 'garmin-9']);
        expect(all.find(s => s.id === 'c1').onPhone).toBeUndefined();         // this computer's own copy wins
        expect(await idb.getAll('rideSummaries')).toHaveLength(1);              // nothing of the phone's written here
    });

    test('in the feed, a phone ride opens its analysis with the phone\'s file', async () => {
        const {replica} = await paired([ride('p1', '2026-12-01')]);
        const bytes = fitBytes(at('2026-12-01'));
        await replica.putRideFile(rider, 'p1', {sha256: sha256Hex(bytes), bytes});
        const el = document.createElement('activity-feed');
        document.body.replaceChildren(el);
        el.data = {summaries: await history.summaries(), comments: []};
        const row = el.querySelector('[data-analyse="p1"]');
        expect(row).not.toBeNull();
        row.dispatchEvent(new CustomEvent('df-select', {bubbles: true}));
        expect(location.hash).toBe('#ride=p1');
        const f = await history.rideFile('p1');
        expect(f.source).toBe('phone-fit');
        expect(new Uint8Array(f.view.buffer, f.view.byteOffset, f.view.byteLength)).toEqual(bytes);
    });

    test('the day dialog offers Hide but not Delete for a phone ride; hidden stays on this computer', async () => {
        await paired([ride('p1', '2026-12-01')]);
        await history.saveSummary(ride('c1', '2026-12-01', {start: at('2026-12-01', 6)}));
        document.body.innerHTML = '<day-dialog></day-dialog>';
        const dlg = document.querySelector('day-dialog');
        dlg.open('2026-12-01', {today: '2026-12-15', summaries: await history.summaries(), plan: [], workouts: []});
        expect(dlg.querySelector('[data-analyse="p1"]')).not.toBeNull();
        expect(dlg.querySelector('[data-delete-ride="p1"]')).toBeNull();
        expect(dlg.querySelector('[data-delete-ride="c1"]')).not.toBeNull();   // the computer's own ride can be deleted
        dlg.querySelector('[data-hide="p1"]').click();
        await new Promise(r => setTimeout(r, 0));
        expect((await history.summaries()).find(s => s.id === 'p1').hidden).toBe(true);
        expect(queued).toEqual([]);                                             // nothing asked of the phone
    });

    test('the ride page has no Delete for a phone ride, also one opened by its link alone', async () => {
        const m = new Map();
        const phones = createPairedPhoneStore({getItem: k => m.get(k) ?? null, setItem: (k, v) => m.set(k, v), removeItem: k => m.delete(k)});
        phones.save({rider, device, name: 'Laptop', scope: 'read', cursor: 1});
        const {replica} = await paired([ride('p1', '2026-12-01')]);
        history.connect({phone: null});                                         // the link alone: the layer isn't in use
        const fromLink = await phoneRideSummary('p1', {phones, replica});
        expect(fromLink).toMatchObject({id: 'p1', onPhone: true});
        const own = ride('c1', '2026-12-02');
        const shown = async (summary) => {
            RidePage.source = {summary: async () => summary, ride: async () => ({reason: 'phone-missing'}), context: async () => ({summaries: []}), canEditIntervals: () => true};
            document.body.innerHTML = '<ride-page></ride-page>';
            const page = document.querySelector('ride-page');
            await page.open(summary.id);
            return page;
        };
        expect((await shown(fromLink)).querySelector('[data-rp-delete]')).toBeNull();
        expect((await shown(own)).querySelector('[data-rp-delete]')).not.toBeNull();
    });
});
