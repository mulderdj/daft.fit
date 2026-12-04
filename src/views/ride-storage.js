// @ts-check
//
// Rides kept on this device: how many (a per-rider setting), how many there
// are and the space their files take, with a warning when that may not fit.
//

import { xf } from '../functions.js';
import { models } from '../models/models.js';
import { confirmAction } from './confirm.js';

const MB = 1024 * 1024;
const LOW_SPACE = 200 * MB;   // free space under this: warn

function formatBytes(bytes) {
    if(bytes < MB) return `${Math.max(0, Math.round(bytes / 1024))} kB`;
    if(bytes < 1024 * MB) return `${(bytes / MB).toFixed(bytes < 10 * MB ? 1 : 0)} MB`;
    return `${(bytes / 1024 / MB).toFixed(1)} GB`;
}

const label = n => n === 0 ? 'All' : String(n);

class RideStorage extends HTMLElement {
    connectedCallback() {
        this.abortController = new AbortController();
        const signal = {signal: this.abortController.signal};
        const options = models.activity.keptChoices
            .map(n => `<option value="${n}">${label(n)}</option>`).join('');
        this.innerHTML = `
            <div class="ride-storage__row">
                <label class="ride-storage__label" for="ride-storage-kept">Activities kept on this device</label>
                <select id="ride-storage-kept" class="input ride-storage__select">${options}</select>
                <span class="ride-storage__usage" aria-live="polite"></span>
            </div>
            <p class="ride-storage__warn card__note" hidden></p>
        `;
        this.$select = /** @type {HTMLSelectElement} */ (this.querySelector('select'));
        this.$usage = this.querySelector('.ride-storage__usage');
        this.$warn = /** @type {HTMLElement} */ (this.querySelector('.ride-storage__warn'));

        this.$select.addEventListener('change', () => this.onChange(), signal);
        for(const topic of ['activity:restore', 'activity:add', 'activity:trimmed', 'rides:kept']) {
            xf.sub(topic, () => this.refresh(), signal);
        }
        this.refresh();
    }
    disconnectedCallback() {
        this.abortController?.abort();
    }
    async onChange() {
        const n = parseInt(this.$select.value, 10);
        const {count} = await models.activity.usage();
        if(n > 0 && count > n) {
            const drop = count - n;
            const ok = await confirmAction({
                title: 'Remove older activities?',
                message: `This removes the ${drop} oldest ${drop === 1 ? 'activity' : 'activities'} from this device. ` +
                    'Activities saved to your account stay there; others are gone for good.',
                confirmLabel: 'Remove',
                danger: true,
            });
            if(!ok) { this.$select.value = String(models.activity.capacity); return; }
        }
        xf.dispatch('ui:rides-kept-set', n);
    }
    async refresh() {
        const cap = models.activity.capacity;
        this.$select.value = String(cap);
        let usage = {count: 0, bytes: 0};
        try { usage = await models.activity.usage(); } catch(e) { /* storage not ready */ }
        this.$usage.textContent = `${usage.count}/${cap === 0 ? '∞' : cap} activities · ${formatBytes(usage.bytes)}`;

        let free = null;
        try {
            const est = await navigator.storage?.estimate?.();
            if(est?.quota) free = Math.max(0, est.quota - (est.usage ?? 0));
        } catch(e) { /* no estimate */ }

        const notes = [];
        if(cap === 0 || cap >= 50) {
            const each = usage.count ? ` Your activities take about ${formatBytes(usage.bytes / usage.count)} each.` : '';
            notes.push(`Keeping many activities uses storage.${each} If the device runs short of space, the browser or system may clear local files; activities saved to your account are safe.`);
        }
        if(free !== null && free < LOW_SPACE) notes.push(`Only ${formatBytes(free)} of storage left for Soigneur Studio.`);
        this.$warn.textContent = notes.join(' ');
        this.$warn.hidden = notes.length === 0;
    }
}

customElements.define('ride-storage', RideStorage);

export { formatBytes };
