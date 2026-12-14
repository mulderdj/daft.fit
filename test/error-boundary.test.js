/**
 * @jest-environment jsdom
 */
import { installErrorBoundary, showBootErrorBanner } from '../src/error-boundary.js';

describe('global error boundary', () => {
    beforeEach(() => {
        document.body.innerHTML = '';
        jest.spyOn(console, 'error').mockImplementation(() => {});
    });
    afterEach(() => {
        jest.restoreAllMocks();
    });

    test('dispatches generic localized toast on error and unhandledrejection without leaking secrets', () => {
        const dispatches = [];
        const fakeWin = new EventTarget();
        const xf = { dispatch: (ev, data) => dispatches.push([ev, data]) };
        let clock = 100_000;
        const uninstall = installErrorBoundary({
            win: fakeWin,
            xf,
            t: (k) => (k === 'error.unexpected' ? 'Something went wrong.' : k),
            minIntervalMs: 10_000,
            now: () => clock,
        });

        fakeWin.dispatchEvent(new ErrorEvent('error', { error: new Error('leak nsec1secretkeyhere123') }));
        expect(dispatches).toHaveLength(1);
        expect(dispatches[0]).toEqual([
            'ui:toast',
            { text: 'Something went wrong.', tone: 'warn', duration: 4000 },
        ]);
        expect(JSON.stringify(dispatches)).not.toContain('nsec1');

        // Rate-limited burst within 10s
        const rej = new Event('unhandledrejection');
        rej.reason = new Error('boom 2');
        fakeWin.dispatchEvent(rej);
        expect(dispatches).toHaveLength(1);

        // Allowed again after minIntervalMs
        clock += 10_000;
        const rej2 = new Event('unhandledrejection');
        rej2.reason = new Error('boom 3');
        fakeWin.dispatchEvent(rej2);
        expect(dispatches).toHaveLength(2);

        uninstall();
        clock += 20_000;
        fakeWin.dispatchEvent(new ErrorEvent('error', { error: new Error('after uninstall') }));
        expect(dispatches).toHaveLength(2);
    });

    test('showBootErrorBanner prepends accessible plain-text alert banner', () => {
        const banner = showBootErrorBanner(document, 'Could not start <DAFT>');
        expect(banner).not.toBeNull();
        expect(banner.getAttribute('role')).toBe('alert');
        expect(banner.textContent).toBe('Could not start <DAFT>');
        expect(document.querySelectorAll('[data-boot-error]')).toHaveLength(1);
        showBootErrorBanner(document, 'Retry message');
        expect(document.querySelectorAll('[data-boot-error]')).toHaveLength(1);
        expect(document.querySelector('[data-boot-error]').textContent).toBe('Retry message');
    });
});
