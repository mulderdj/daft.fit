/**
 * @jest-environment jsdom
 */
const mockDispatch = jest.fn();
const mockImport = jest.fn(async () => ({ added: ['a.fit'], skipped: [], unreadable: [] }));
const mockWorkout = jest.fn();
jest.mock('../../src/functions.js', () => ({ xf: { dispatch: (...a) => mockDispatch(...a) } }));
jest.mock('../../src/db.js', () => ({ db: { ftp: 250, weight: 70 } }));
jest.mock('../../src/views/confirm.js', () => ({ confirmAction: async () => false }));
jest.mock('../../src/training/fit-import.js', () => ({ importFitFiles: (...a) => mockImport(...a), importMessage: () => '1 ride added.' }));
jest.mock('../../src/training/fit-workout.js', () => ({ workoutFromFit: (...a) => mockWorkout(...a) }));
const { openFile, fileFromBase64, bytesOf } = require('../../src/views/open-file.js');

const file = (name = 'ride.fit') => fileFromBase64(btoa('abc'), name);

beforeEach(() => { mockDispatch.mockClear(); mockImport.mockClear(); mockWorkout.mockReset(); });

describe('openFile', () => {
    test('from base64: the bytes and the name', async () => {
        const f = file('x.fit');
        expect(f.name).toBe('x.fit');
        expect(new Uint8Array(await bytesOf(f))).toEqual(new Uint8Array([97, 98, 99]));
    });

    test('Activity: imported with the rider\'s FTP and weight, then Training', async () => {
        expect(await openFile(file(), { choose: async () => true })).toBe('activity');
        expect(mockImport.mock.calls[0][1]).toEqual({ ftp: 250, weight: 70 });
        expect(mockDispatch).toHaveBeenCalledWith('ui:page-set', 'training');
        expect(mockDispatch).toHaveBeenCalledWith('ui:toast', expect.objectContaining({ text: '1 ride added.' }));
    });

    test('Workout: a .fit workout is saved to the library', async () => {
        mockWorkout.mockReturnValue({ meta: { name: 'VO2' }, intervals: [] });
        expect(await openFile(file(), { choose: async () => 'alt' })).toBe('workout');
        expect(mockWorkout.mock.calls[0][1]).toEqual({ ftp: 250, name: 'ride.fit' });
        expect(mockDispatch).toHaveBeenCalledWith('ui:workout:save', { meta: { name: 'VO2' }, intervals: [] });
        expect(mockDispatch).toHaveBeenCalledWith('ui:page-set', 'workouts');
    });

    test('Workout without steps (a course, a .gpx): the library upload reads it', async () => {
        mockWorkout.mockReturnValue(null);
        const f = file('route.gpx');
        await openFile(f, { choose: async () => 'alt' });
        expect(mockWorkout).not.toHaveBeenCalled();
        expect(mockDispatch).toHaveBeenCalledWith('ui:workout:upload', [f]);
    });

    test('Cancel does nothing', async () => {
        expect(await openFile(file(), { choose: async () => false })).toBeNull();
        expect(mockImport).not.toHaveBeenCalled();
        expect(mockDispatch).not.toHaveBeenCalled();
    });
});
