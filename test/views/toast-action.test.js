/**
 * @jest-environment jsdom
 */
import { ToastHost } from '../../src/views/toast.js';

describe('toast with an action', () => {
    test('shows a clickable Undo that runs once and dismisses', () => {
        const host = new ToastHost();
        const fn = jest.fn();
        host.show({text: 'Hidden', actionLabel: 'Undo', onAction: fn});
        expect(host.el.classList.contains('has-action')).toBe(true);
        host.el.querySelector('.app-toast__action').click();
        expect(fn).toHaveBeenCalledTimes(1);
        expect(host.el.hidden).toBe(true);
    });
    test('plain toasts have no action', () => {
        const host = new ToastHost();
        host.show('Hello');
        expect(host.el.classList.contains('has-action')).toBe(false);
        expect(host.el.querySelector('button')).toBeNull();
    });
});
