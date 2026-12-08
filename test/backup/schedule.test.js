/**
 * @jest-environment node
 */
import { createSchedule, KEEP } from '../../src/backup/schedule.js';
import { writeChunked, webFolder, androidFolder, CHUNK } from '../../src/backup/folders.js';

const PK = 'abcdef01' + '0'.repeat(56);
const name = (d, pk = 'abcdef01', extra = '') => `daft-ana-${pk}-2026-12-${String(d).padStart(2, '0')}-120000${extra}.daftbackup`;

function memStore() {
    const m = new Map();
    return {getItem: k => m.has(k) ? m.get(k) : null, setItem: (k, v) => m.set(k, v), m};
}

function memFolder(files = [], {kind = 'desktop', ready = true} = {}) {
    const set = new Set(files);
    return {
        kind,
        ready: jest.fn(async () => ready),
        write: jest.fn(async (n) => { set.add(n); }),
        list: async () => [...set],
        remove: jest.fn(async (n) => { set.delete(n); }),
        set,
    };
}

function setup({folder = memFolder(), ready = true, now = new Date('2026-12-20T12:00:00Z'), fail = false} = {}) {
    let day = 20;
    const backups = {
        hasPassphrase: () => ready,
        createBackup: jest.fn(async () => {
            if(fail) throw new Error('locked');
            return {bytes: new Uint8Array(10), name: name(day++)};
        }),
    };
    const store = memStore();
    let clock = now;
    const s = createSchedule({backups, folder, store, key: k => k, pubkey: () => PK, now: () => clock});
    return {s, backups, folder, store, tick: ms => { clock = new Date(clock.getTime() + ms); }};
}

const DAY = 864e5;

describe('schedule', () => {
    test('weekly by default; due when never run, not again for 7 days', async () => {
        const {s, tick, folder} = setup();
        expect(s.every()).toBe('weekly');
        expect(s.due()).toBe(true);
        await s.runIfDue();
        expect(folder.write).toHaveBeenCalledTimes(1);
        expect(s.due()).toBe(false);
        tick(6 * DAY);
        await s.runIfDue();
        expect(folder.write).toHaveBeenCalledTimes(1);
        tick(DAY);
        expect(s.due()).toBe(true);
        s.setEvery('off');
        expect(s.due()).toBe(false);
    });

    test('no passphrase, no folder permission, or downloads only: nothing runs', async () => {
        for(const opts of [{ready: false}, {folder: memFolder([], {ready: false})}, {folder: memFolder([], {kind: 'download'})}]) {
            const {s, backups} = setup(opts);
            await s.runIfDue();
            expect(backups.createBackup).not.toHaveBeenCalled();
        }
    });

    test('keeps the newest 7 of this rider; other riders and before-restore copies stay', async () => {
        const mine = Array.from({length: 9}, (_, i) => name(i + 1));
        const others = [name(1, '99999999'), name(2, 'abcdef01', '-before-restore')];
        const folder = memFolder([...mine, ...others]);
        const {s} = setup({folder});
        await s.backupNow();
        const left = [...folder.set].filter(n => n.includes('-abcdef01-') && !n.includes('before-restore')).sort();
        expect(left).toHaveLength(KEEP);
        expect(left[0]).toBe(name(4));
        for(const o of others) expect(folder.set.has(o)).toBe(true);
    });

    test('a failed backup is recorded, retried next time, and runIfDue never throws', async () => {
        const {s} = setup({fail: true});
        await expect(s.runIfDue()).resolves.toBeNull();
        expect(s.last().error).toBe('locked');
        expect(s.due()).toBe(true);
    });
});

describe('folders', () => {
    test('chunked write: open, chunks, close; abort on failure', async () => {
        const calls = [];
        const io = {
            open: async n => { calls.push(['open', n]); return 'id1'; },
            chunk: async (id, p) => { calls.push(['chunk', p.length]); if(calls.length > 2 && p.length === 1) throw new Error('disk full'); },
            close: async () => { calls.push(['close']); },
            abort: async () => { calls.push(['abort']); },
        };
        await writeChunked(io, name(1), new Uint8Array(CHUNK + 5));
        expect(calls).toEqual([['open', name(1)], ['chunk', CHUNK], ['chunk', 5], ['close']]);
        calls.length = 0;
        await expect(writeChunked(io, name(1), new Uint8Array(CHUNK + 1))).rejects.toThrow('disk full');
        expect(calls.at(-1)).toEqual(['abort']);
        await expect(writeChunked(io, '../etc/passwd', new Uint8Array(1))).rejects.toThrow(/Not a backup file name/);
    });

    test('android: chunks cross the bridge as base64; only backup names listed', async () => {
        const got = [];
        const plugin = {
            status: async () => ({ready: true, label: 'Documents/DAFT'}),
            open: async () => ({id: 'x'}),
            writeChunk: async ({data}) => { got.push(data); },
            close: async () => {}, abort: async () => {},
            list: async () => ({names: [name(1), 'notes.txt']}),
            remove: jest.fn(async () => {}),
        };
        const f = androidFolder(plugin);
        await f.write(name(1), new Uint8Array([1, 2, 3]));
        expect(got).toEqual([Buffer.from([1, 2, 3]).toString('base64')]);
        expect(await f.list()).toEqual([name(1)]);
        await expect(f.remove('notes.txt')).rejects.toThrow();
        expect(await f.label()).toBe('Documents/DAFT');
    });

    test('web: no permission means not ready and nothing listed; a click may ask', async () => {
        let perm = 'prompt';
        const dir = {
            name: 'Backups',
            queryPermission: async () => perm,
            requestPermission: async () => { perm = 'granted'; return perm; },
            async *entries() { yield [name(1), {kind: 'file'}]; yield ['x.txt', {kind: 'file'}]; },
        };
        const f = webFolder({get: async () => dir, set: async () => {}}, {});
        expect(await f.ready(false)).toBe(false);
        expect(await f.list()).toEqual([]);
        expect(await f.ready(true)).toBe(true);
        expect(await f.list()).toEqual([name(1)]);
        expect(await f.label()).toBe('Backups');
    });
});
