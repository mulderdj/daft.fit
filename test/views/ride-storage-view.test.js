/**
 * @jest-environment jsdom
 */

jest.mock('../../src/storage/idb.js', () => ({
    idb: {remove: jest.fn(), put: jest.fn(), get: jest.fn(), getAll: jest.fn(async () => [])},
}));

import { idb } from '../../src/storage/idb.js';
import '../../src/views/ride-storage.js';

const flush = () => new Promise(r => setTimeout(r, 0));

describe('ride storage line', () => {
    test('shows the space of the Garmin files next to the rides recorded here', async () => {
        idb.getAll.mockResolvedValue([
            {id: 'r1', blob: {size: 2 * 1024 * 1024}},
            {id: 'g1', source: 'garmin-fit', blob: {size: 3 * 1024 * 1024}},
            {id: 'g2', source: 'garmin-fit', blob: {size: 1024 * 1024}},
        ]);
        const el = document.createElement('ride-storage');
        document.body.append(el);
        await flush(); await flush();
        const text = el.querySelector('.ride-storage__usage').textContent;
        expect(text).toContain('1/∞');
        expect(text).toContain('2.0 MB');
        expect(text).toContain('2 Garmin files · 4.0 MB');
        el.remove();
    });

    test('says nothing of Garmin when there are no Garmin files', async () => {
        idb.getAll.mockResolvedValue([{id: 'r1', blob: {size: 1024}}]);
        const el = document.createElement('ride-storage');
        document.body.append(el);
        await flush(); await flush();
        expect(el.querySelector('.ride-storage__usage').textContent).not.toContain('Garmin');
        el.remove();
    });
});
