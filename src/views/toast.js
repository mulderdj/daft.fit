// @ts-check
//
// In-app toast notifications: top-layer (`popover="manual"` with fixed fallback),
// accessible (`role="status"`, `aria-live="polite"`), auto-dismissing, and
// pointer-events:none so they never interrupt riding or clicks.
//
// Usage:
//   xf.dispatch('ui:toast', 'ERG mode');
//   xf.dispatch('ui:toast', {text: 'Tap Stop again to end ride', tone: 'warn', duration: 3000});
//   showToast({text: 'Activity hidden', actionLabel: 'Undo', onAction: () => {}});  // 6 s, clickable
//

import { xf } from '../functions.js';

const DEFAULT_DURATION = 2600;
const ACTION_DURATION = 6000;

class ToastHost {
    constructor() {
        this.el = null;
        this.timer = null;
    }

    ensure() {
        if(this.el && this.el.isConnected) return this.el;
        if(typeof document === 'undefined' || !document.body) return null;
        const el = document.createElement('div');
        el.className = 'app-toast';
        el.setAttribute('role', 'status');
        el.setAttribute('aria-live', 'polite');
        el.setAttribute('aria-atomic', 'true');
        if(typeof el.showPopover === 'function') el.setAttribute('popover', 'manual');
        el.hidden = true;
        document.body.append(el);
        this.el = el;
        return el;
    }

    show(payload) {
        const opts = typeof payload === 'string' ? {text: payload} : (payload ?? {});
        const text = String(opts.text ?? '').trim();
        if(!text) return;
        const el = this.ensure();
        if(!el) return;
        const tone = ['info', 'good', 'warn', 'danger'].includes(opts.tone) ? opts.tone : 'info';
        const fallback = typeof opts.onAction === 'function' ? ACTION_DURATION : DEFAULT_DURATION;
        const duration = Number.isFinite(opts.duration) && opts.duration > 0 ? opts.duration : fallback;

        el.textContent = text;
        // optional action (e.g. Undo): the toast takes clicks only while it has one
        const hasAction = typeof opts.onAction === 'function' && !!opts.actionLabel;
        el.classList.toggle('has-action', hasAction);
        if(hasAction) {
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.className = 'app-toast__action';
            btn.textContent = String(opts.actionLabel);
            btn.addEventListener('click', () => { this.hide(); opts.onAction(); }, {once: true});
            el.append(btn);
        }
        el.dataset.tone = tone;
        el.hidden = false;
        if(typeof el.showPopover === 'function') {
            try {
                if(!el.matches?.(':popover-open')) el.showPopover();
            } catch(_) {}
        }
        clearTimeout(this.timer);
        this.timer = setTimeout(() => this.hide(), duration);
    }

    hide() {
        clearTimeout(this.timer);
        this.timer = null;
        const el = this.el;
        if(!el) return;
        if(typeof el.hidePopover === 'function') {
            try {
                if(el.matches?.(':popover-open')) el.hidePopover();
            } catch(_) {}
        }
        el.hidden = true;
    }
}

const toastHost = new ToastHost();

function showToast(payload) {
    toastHost.show(payload);
}

xf.sub('ui:toast', payload => toastHost.show(payload));

export { ToastHost, toastHost, showToast };
