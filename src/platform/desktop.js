// @ts-check
//
// Desktop (Electron) platform integration: syncs theme to native window chrome
// and renders a non-blocking live Bluetooth device chooser dialog.
//

import { xf } from '../functions.js';
import { t } from '../i18n/index.js';

function readThemeState() {
    const body = document.body;
    const isLight = body?.classList.contains('white-theme') || body?.classList.contains('outdoor-theme') ||
        (body?.classList.contains('auto-theme') &&
            typeof matchMedia === 'function' && matchMedia('(prefers-color-scheme: light)').matches);
    const bg = body ? getComputedStyle(body).getPropertyValue('--bg').trim() : '';
    return {mode: isLight ? 'light' : 'dark', bg};
}

function installDesktopTheme(desktop) {
    if(typeof desktop.setTheme !== 'function') return;
    const push = (detail) => {
        const info = detail?.mode ? {mode: detail.mode, bg: detail.bg || readThemeState().bg} : readThemeState();
        desktop.setTheme(info).catch(() => {});
    };
    if(document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', () => push(), {once: true});
    } else {
        push();
    }
    window.addEventListener('theme:changed', e => {
        push(/** @type {CustomEvent} */ (e).detail);
    });
}

function installBluetoothChooser(desktop) {
    if(typeof desktop.onBluetoothDevices !== 'function') return;
    /** @type {HTMLDialogElement | null} */
    let dlg = null;
    /** @type {HTMLElement | null} */
    let listEl = null;
    /** @type {HTMLElement | null} */
    let statusEl = null;

    function ensureDialog() {
        if(dlg && dlg.isConnected) return dlg;
        dlg = document.createElement('dialog');
        dlg.id = 'dialog--bt-desktop';
        dlg.className = 'dialog confirm-dialog';
        dlg.setAttribute('aria-labelledby', 'bt-desktop-title');
        dlg.innerHTML = `
            <h2 id="bt-desktop-title" class="card__title">${t('bt.title')}</h2>
            <p class="confirm-dialog__msg" data-bt-status>${t('bt.scanning')}</p>
            <div class="bt-desktop__list" data-bt-list role="listbox" aria-label="${t('bt.devices')}" style="display:grid;gap:var(--space-2);max-height:45dvh;overflow-y:auto;"></div>
            <div class="confirm-dialog__actions">
                <button type="button" class="btn btn--secondary" data-bt-cancel>${t('common.cancel')}</button>
            </div>`;
        listEl = dlg.querySelector('[data-bt-list]');
        statusEl = dlg.querySelector('[data-bt-status]');
        dlg.addEventListener('cancel', e => {
            e.preventDefault();
            desktop.cancelBluetooth?.();
        });
        dlg.addEventListener('click', e => {
            const t = /** @type {Element | null} */ (e.target);
            if(!t) return;
            if(t.closest('[data-bt-cancel]')) {
                desktop.cancelBluetooth?.();
                return;
            }
            const pick = /** @type {HTMLElement | null} */ (t.closest('[data-bt-id]'));
            if(pick) desktop.pickBluetooth?.(pick.dataset.btId);
        });
        document.body.append(dlg);
        return dlg;
    }

    desktop.onBluetoothDevices((/** @type {{open?: boolean, devices?: Array<{deviceId: string, deviceName?: string}>}} */ {open = false, devices = []} = {}) => {
        if(!open) {
            if(dlg?.open) dlg.close();
            return;
        }
        const d = ensureDialog();
        if(!d.open) {
            if(typeof d.showModal === 'function') d.showModal();
            else d.setAttribute('open', '');
        }
        if(statusEl) {
            statusEl.textContent = devices.length
                ? t('bt.choose')
                : t('bt.wake');
        }
        if(listEl) {
            listEl.replaceChildren();
            for(const dev of devices) {
                const btn = document.createElement('button');
                btn.type = 'button';
                btn.className = 'btn btn--secondary';
                btn.setAttribute('role', 'option');
                btn.dataset.btId = dev.deviceId;
                btn.textContent = dev.deviceName || dev.deviceId;
                listEl.append(btn);
            }
        }
    });
}

function installPowerMonitor(desktop) {
    if(typeof desktop?.onPowerState !== 'function') return () => {};
    return desktop.onPowerState(state => {
        if(state === 'suspend') xf.dispatch('lock:hidden');
        xf.dispatch('desktop:power-state', state);
    });
}

const desktop = /** @type {any} */ (typeof window !== 'undefined' ? window : null)?.daftDesktop;
if(desktop) {
    installDesktopTheme(desktop);
    installBluetoothChooser(desktop);
    installPowerMonitor(desktop);
}

export { installDesktopTheme, installBluetoothChooser, installPowerMonitor };
