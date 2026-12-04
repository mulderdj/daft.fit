/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { api, ApiError } from '../../src/account/api.js';
import { legacyServer } from '../../src/account/legacy-server.js';
import { riders } from '../../src/riders.js';

// Phase 1: this device is the only source of truth; the account server is off
// unless this device turned it on
describe('local-first: the account server is off by default', () => {
    beforeEach(() => {
        localStorage.clear();
        global.fetch = jest.fn(async () => { throw new Error('no request expected'); });
    });
    afterEach(() => { delete global.fetch; });

    test('off unless turned on for this device', () => {
        expect(legacyServer.enabled()).toBe(false);
        legacyServer.setEnabled(true);
        expect(legacyServer.enabled()).toBe(true);
        legacyServer.setEnabled(false);
        expect(legacyServer.enabled()).toBe(false);
    });

    test('no server is asked for: the app runs as with no server', async () => {
        expect(await api.probe(true)).toEqual({available: false, localOnly: true});
        expect(global.fetch).not.toHaveBeenCalled();
    });

    test('a request from a rider still linked to an account goes nowhere', async () => {
        riders.linkAccount(riders.current().id, {accountId: 'a1', username: 'me', role: 'athlete', token: 't'});
        try {
            await expect(api.get('/me/profile')).rejects.toBeInstanceOf(ApiError);
            await expect(api.put('/me/plan/x', {})).rejects.toMatchObject({status: 0, reason: 'local-only'});
            expect(global.fetch).not.toHaveBeenCalled();
        } finally {
            riders.unlinkAccount(riders.current().id);
        }
    });

    test('turned on, requests reach the server again', async () => {
        legacyServer.setEnabled(true);
        global.fetch = jest.fn(async () => ({ok: true, status: 200, json: async () => ({ok: 1})}));
        expect(await api.get('/me/profile')).toEqual({ok: 1});
        expect(global.fetch).toHaveBeenCalledTimes(1);
    });
});
