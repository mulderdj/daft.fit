/**
 * @jest-environment jsdom
 */
import '../training/fake-idb.js';
import { setLocale } from '../../src/i18n/index.js';
import { ConnectorsSettings } from '../../src/views/connectors-settings.js';

function createStubController(initial = {}) {
    const calls = [];
    let state = {
        personalUseNotice: 'Personal use only: Garmin Personal API keys are issued solely for your own Garmin Connect account and data on your own device.',
        garmin: {
            state: 'disconnected',
            connected: false,
            daysRemaining: null,
            expiresOn: null,
            rateLimitedUntil: null,
            lastSyncAt: null,
            lastError: null,
            ...(initial.garmin ?? {}),
        },
        intervals: {
            state: 'disconnected',
            connected: false,
            athleteId: '0',
            rateLimitedUntil: null,
            lastSyncAt: null,
            lastError: null,
            ...(initial.intervals ?? {}),
        },
    };

    return {
        calls,
        setState(patch) {
            state = {
                ...state,
                garmin: { ...state.garmin, ...(patch.garmin ?? {}) },
                intervals: { ...state.intervals, ...(patch.intervals ?? {}) },
            };
        },
        getStatus: () => state,
        async connectGarmin({ apiKey, expiresOn }) {
            calls.push(['connectGarmin', { apiKey, expiresOn }]);
            state.garmin = {
                ...state.garmin,
                state: 'active',
                connected: true,
                expiresOn: expiresOn ?? null,
                lastSyncAt: Date.parse('2026-12-06T20:00:00Z'),
            };
            return state.garmin;
        },
        disconnectGarmin() {
            calls.push(['disconnectGarmin']);
            state.garmin = {
                state: 'disconnected',
                connected: false,
                daysRemaining: null,
                expiresOn: null,
                rateLimitedUntil: null,
                lastSyncAt: null,
                lastError: null,
            };
            return state.garmin;
        },
        async syncGarmin(opts) {
            calls.push(['syncGarmin', opts]);
            return { status: state.garmin };
        },
        async connectIntervals({ apiKey, athleteId }) {
            calls.push(['connectIntervals', { apiKey, athleteId }]);
            state.intervals = {
                ...state.intervals,
                state: 'active',
                connected: true,
                athleteId,
                lastSyncAt: Date.parse('2026-12-06T20:05:00Z'),
            };
            return state.intervals;
        },
        disconnectIntervals() {
            calls.push(['disconnectIntervals']);
            state.intervals = {
                state: 'disconnected',
                connected: false,
                athleteId: '0',
                rateLimitedUntil: null,
                lastSyncAt: null,
                lastError: null,
            };
            return state.intervals;
        },
        async syncIntervals(opts) {
            calls.push(['syncIntervals', opts]);
            return { status: state.intervals };
        },
    };
}

describe('<connectors-settings> Settings UI', () => {
    beforeEach(() => {
        localStorage.clear();
        document.body.innerHTML = '';
        setLocale('en', { persist: false });
    });

    test('renders personal-use notice, connects Garmin & intervals.icu without echoing keys in DOM, and supports Sync Now + Wipe Key', async () => {
        const ctl = createStubController();
        const el = /** @type {ConnectorsSettings} */ (document.createElement('connectors-settings'));
        el.controller = /** @type {any} */ (ctl);
        document.body.appendChild(el);

        expect(el.querySelector('[data-garmin-notice]').textContent).toContain('Personal use only');
        expect(el.querySelector('[data-garmin-status]').getAttribute('data-connector-status')).toBe('disconnected');
        expect(el.querySelector('[data-intervals-status]').getAttribute('data-connector-status')).toBe('disconnected');

        // Submit Garmin key + optional expiry
        const gKey = /** @type {HTMLInputElement} */ (el.querySelector('[data-garmin-key]'));
        const gExp = /** @type {HTMLInputElement} */ (el.querySelector('[data-garmin-expiry]'));
        gKey.value = 'mock-garmin-ui-key-123456';
        gExp.value = '2027-01-15';
        el.querySelector('form[data-connector-form="garmin"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
        await new Promise((r) => setTimeout(r, 0));

        expect(ctl.calls[0]).toEqual(['connectGarmin', { apiKey: 'mock-garmin-ui-key-123456', expiresOn: '2027-01-15' }]);
        expect(el.innerHTML.includes('mock-garmin-ui-key-123456')).toBe(false);
        expect(el.querySelector('[data-garmin-status]').getAttribute('data-connector-status')).toBe('active');

        // Manual Sync Now & Disconnect / Wipe Key
        /** @type {HTMLButtonElement} */ (el.querySelector('[data-garmin-sync]')).click();
        await new Promise((r) => setTimeout(r, 0));
        expect(ctl.calls[1]).toEqual(['syncGarmin', { manual: true }]);

        /** @type {HTMLButtonElement} */ (el.querySelector('[data-garmin-disconnect]')).click();
        expect(ctl.calls[2]).toEqual(['disconnectGarmin']);
        expect(el.querySelector('[data-garmin-status]').getAttribute('data-connector-status')).toBe('disconnected');

        // Connect intervals.icu with Athlete ID
        const iKey = /** @type {HTMLInputElement} */ (el.querySelector('[data-intervals-key]'));
        const iAth = /** @type {HTMLInputElement} */ (el.querySelector('[data-intervals-athlete]'));
        iKey.value = 'mock-icu-ui-key-987654';
        iAth.value = 'i7788';
        el.querySelector('form[data-connector-form="intervals"]').dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
        await new Promise((r) => setTimeout(r, 0));

        expect(ctl.calls[3]).toEqual(['connectIntervals', { apiKey: 'mock-icu-ui-key-987654', athleteId: 'i7788' }]);
        expect(el.innerHTML.includes('mock-icu-ui-key-987654')).toBe(false);
        expect(el.querySelector('[data-intervals-status]').getAttribute('data-connector-status')).toBe('active');
    });

    test('surfaces expiring-soon, revoked, and rate-limited states and translates across en/fr/nl', () => {
        const ctl = createStubController({
            garmin: { state: 'expiring-soon', connected: true, expiresOn: '2026-12-09', daysRemaining: 3 },
            intervals: { state: 'rate-limited', connected: true, athleteId: 'i99', rateLimitedUntil: Date.now() + 30_000 },
        });
        const el = /** @type {ConnectorsSettings} */ (document.createElement('connectors-settings'));
        el.controller = /** @type {any} */ (ctl);
        document.body.appendChild(el);

        expect(el.querySelector('[data-garmin-status]').getAttribute('data-connector-status')).toBe('expiring-soon');
        expect(el.querySelector('[data-garmin-status]').textContent).toBe('Expiring soon');
        expect(el.querySelector('[data-garmin-warning]').textContent).toContain('2026-12-09');
        expect(el.querySelector('[data-intervals-status]').getAttribute('data-connector-status')).toBe('rate-limited');

        ctl.setState({ garmin: { state: 'revoked', connected: false, lastError: 'Garmin no longer accepts this Personal API key.' } });
        el.render();
        expect(el.querySelector('[data-garmin-status]').getAttribute('data-connector-status')).toBe('revoked');
        expect(el.querySelector('[data-garmin-error]').textContent).toContain('Garmin no longer accepts');

        setLocale('fr');
        expect(el.querySelector('[data-garmin-status]').textContent).toBe('Révoquée');
        setLocale('nl');
        expect(el.querySelector('[data-garmin-status]').textContent).toBe('Ingetrokken');
    });
});

describe('web CORS notice', () => {
    const mount = (plat) => {
        setLocale('en');
        const el = new ConnectorsSettings();
        el.controller = createStubController();
        el._platform = plat;
        document.body.append(el);
        return el;
    };
    afterEach(() => { document.body.innerHTML = ''; });

    test('shown on plain web', () => {
        expect(mount({ desktop: false, android: false }).querySelector('[data-connectors-web-notice]')).not.toBeNull();
    });
    test('hidden on desktop and android', () => {
        expect(mount({ desktop: true, android: false }).querySelector('[data-connectors-web-notice]')).toBeNull();
        expect(mount({ desktop: false, android: true }).querySelector('[data-connectors-web-notice]')).toBeNull();
    });
});
