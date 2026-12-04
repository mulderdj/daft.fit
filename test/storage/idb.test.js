/**
 * @jest-environment jsdom
 */

import '../training/fake-idb.js'; // fake-indexeddb with a structuredClone shim
import { idb } from '../../src/storage/idb.js';

describe('IDB', () => {

    global.console = {
        log: jest.fn(),
        error: console.error,
        warn: console.warn,
    };

    const values = [
        {id: '{1ec38b5c-9a08-48e0-c000-09de191988b5}', one: 1},
        {id: '{1ec38b5c-9a08-48e0-c000-09de191988b4}', two: 2}
    ];

    const valuesUpdated = [
        {id: '{1ec38b5c-9a08-48e0-c000-09de191988b5}', zero: 0},
        {id: '{1ec38b5c-9a08-48e0-c000-09de191988b4}', two: 2}
    ];

    test('open', async () => {
        let resOpen = await idb.open('store', 1, ['numbers']);

        expect(resOpen.constructor.name).toMatch(/DBDatabase$/); // IDBDatabase, or fake-indexeddb's
        expect(resOpen.name).toBe('store');
        expect(Array.from(resOpen.objectStoreNames)).toStrictEqual(['numbers']);
    });

    test('add', async () => {
        let resAdd0 = await idb.add('numbers', idb.setId(values[0]));
        let resAdd1 = await idb.add('numbers', idb.setId(values[1]));

        expect(resAdd0).toBe('{1ec38b5c-9a08-48e0-c000-09de191988b5}');
        expect(resAdd1).toBe( '{1ec38b5c-9a08-48e0-c000-09de191988b4}');
    });

    test('get', async () => {
        let resGet = await idb.get('numbers', '{1ec38b5c-9a08-48e0-c000-09de191988b5}');

        expect(resGet).toStrictEqual(values[0]);
    });

    test('getAll', async () => {
        const value = {
            id: '{1ec38b5c-9a08-48e0-c000-09de191988b5}',
            one: 1
        };
        let resGetAll = await idb.getAll('numbers');

        expect(resGetAll.reverse()).toEqual(values);
    });

    test('put', async () => {
        let resPut0 = await idb.put('numbers', idb.setId(valuesUpdated[0]));

        expect(resPut0).toBe('{1ec38b5c-9a08-48e0-c000-09de191988b5}');

        let resGetAll = await idb.getAll('numbers');

        expect(resGetAll.reverse()).toEqual(valuesUpdated);
    });

    test('remove', async () => {
        let resRemove = await idb.remove('numbers', valuesUpdated[0].id);

        expect(resRemove).toBe(undefined);

        let resGetAll = await idb.getAll('numbers');

        expect(resGetAll.reverse()).toEqual([valuesUpdated[1]]);
    });

    test('clear', async () => {
        let resClear = await idb.clear('numbers');

        expect(resClear).toBe(undefined);

        let resGetAll = await idb.getAll('numbers');

        expect(resGetAll).toEqual([]);
    });

    test('write errors reject instead of resolving to []', async () => {
        await idb.add('numbers', { id: 'dup-key', one: 1 });
        await expect(idb.add('numbers', { id: 'dup-key', one: 2 })).rejects.toThrow();
        await idb.clear('numbers');
    });
});



// describe('', () => {
//     test('', () => {
//         expect().toBe();
//     });
// });
