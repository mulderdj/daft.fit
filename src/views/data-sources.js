// @ts-check
//
// Settings > Devices & sync > Data sources: which connected sensor counts for
// a measurement that more than one of them gives (speed from the trainer, a
// speed sensor or GPS; cadence from the trainer, a power meter or a cadence
// sensor…). A choice appears for each measurement two connected sensors share,
// and goes again when one of them disconnects. It is the same setting as the
// switches on each sensor's card (sources.<metric>).
//
//   providersOf(metric)   the connected sensors giving it, as they come
//

import { xf } from '../functions.js';
import { db } from '../db.js';
import { t, onLocaleChange } from '../i18n/index.js';
import { esc } from './training/format.js';

const METRICS = /** @type {const} */ (['power', 'cadence', 'speed', 'heartRate']);
const BLE = ['ble:controllable', 'ble:powerMeter', 'ble:speedCadenceSensor', 'ble:footPod', 'ble:heartRateMonitor'];
// what a sensor gives whose readings don't carry its name (ANT+, GPS): by its kind
/** @type {Record<string, ReadonlyArray<string>>} */
const KNOWN = {'ant:controllable': ['power', 'cadence', 'speed'], 'ant:hrm': ['heartRate'], 'gps': ['speed']};
const ALL = [...BLE, ...Object.keys(KNOWN)];

/** connected sensors: what each has given since it connected, its name, its last values */
/** @type {Map<string, {metrics: Set<string>, name: string, last: Record<string, number>}>} */
const connected = new Map();

function changed() {
    xf.dispatch('dataSources:changed', Date.now());
}

if(typeof window !== 'undefined') {
    for(const id of ALL) {
        xf.sub(`${id}:connected`, () => {
            if(!connected.has(id)) connected.set(id, {metrics: new Set(KNOWN[id] ?? []), name: connected.get(id)?.name ?? '', last: {}});
            changed();
        });
        xf.sub(`${id}:disconnected`, () => { if(connected.delete(id)) changed(); });
        xf.sub(`${id}:name`, (/** @type {string} */ name) => { const c = connected.get(id); if(c) c.name = String(name ?? ''); });
    }
    // the name a sensor connected with (GPS, ANT+ say it only here)
    xf.sub('sensor:connected', (/** @type {{identifier: string, name?: string}} */ info) => {
        const id = info?.identifier;
        if(!id || !ALL.includes(id)) return;
        const c = connected.get(id) ?? {metrics: new Set(KNOWN[id] ?? []), name: '', last: {}};
        if(info.name) c.name = info.name;
        const fresh = !connected.has(id);
        connected.set(id, c);
        if(fresh) changed();
    });
    // Bluetooth sensors: what each gives, from its own readings (whichever counts)
    for(const id of BLE) {
        for(const metric of METRICS) {
            xf.sub(`${id}:${metric}`, (/** @type {number} */ v) => {
                const c = connected.get(id);
                if(!c) return;
                c.last[metric] = Number(v);
                if(!c.metrics.has(metric)) { c.metrics.add(metric); changed(); }
            });
        }
    }
    xf.sub('gps:fix', (/** @type {{speed: number | null}} */ fix) => {
        const c = connected.get('gps');
        if(c && Number.isFinite(fix?.speed)) c.last.speed = Number(fix.speed);
    });
}

/** The connected sensors that give this measurement. @param {string} metric */
function providersOf(metric) {
    return [...connected.entries()].filter(([, c]) => c.metrics.has(metric)).map(([id]) => id);
}

/** @param {string} metric @param {number | undefined} v */
function valueText(metric, v) {
    if(!Number.isFinite(v)) return '';
    const n = /** @type {number} */ (v);
    if(metric === 'speed') return db.measurement === 'imperial' ? `${(n * 2.236936).toFixed(1)} mph` : `${(n * 3.6).toFixed(1)} km/h`;
    if(metric === 'power') return `${Math.round(n)} W`;
    if(metric === 'cadence') return `${Math.round(n)} rpm`;
    return `${Math.round(n)} bpm`;
}

class DataSources extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        xf.sub('dataSources:changed', () => this.render(), signal);
        xf.sub('db:sources', () => this.render(), signal);
        this._offLocale = onLocaleChange(() => this.render());
        // the values beside each choice, once a second
        this.tick = setInterval(() => this.refreshValues(), 1000);
        this.addEventListener('change', e => {
            const el = /** @type {HTMLInputElement} */ (e.target);
            if(el.matches('input[type=radio][data-metric]')) xf.dispatch('sources', {[String(el.dataset.metric)]: el.value});
        }, signal);
        this.render();
    }

    disconnectedCallback() {
        this.abort?.abort();
        this._offLocale?.();
        clearInterval(this.tick);
    }

    render() {
        const shared = METRICS.map(m => [m, providersOf(m)]).filter(([, ids]) => ids.length >= 2);
        const chosen = /** @type {Record<string, string>} */ (db.sources ?? {});
        this.innerHTML = `<div class="data-sources">
            <h3 class="data-sources__title">${esc(t('sources.title'))}</h3>
            ${shared.length ? shared.map(([metric, ids]) => `
                <fieldset class="data-sources__set">
                    <legend>${esc(t(`sources.metric.${metric}`))}</legend>
                    <div class="data-sources__choices">${/** @type {string[]} */ (ids).map(id => {
                        const c = connected.get(id);
                        return `<label class="data-sources__choice">
                            <input type="radio" name="src-${metric}" data-metric="${metric}" value="${esc(id)}"${chosen[/** @type {string} */ (metric)] === id ? ' checked' : ''}>
                            <span class="data-sources__what"><b>${esc(t(`sources.from.${id}`))}</b>${c?.name ? `<small>${esc(c.name)}</small>` : ''}</span>
                            <span class="data-sources__value" data-value="${esc(id)}:${metric}">${esc(valueText(/** @type {string} */ (metric), c?.last[/** @type {string} */ (metric)]))}</span>
                        </label>`;
                    }).join('')}</div>
                </fieldset>`).join('') : `<p class="data-sources__none">${esc(t('sources.none'))}</p>`}
        </div>`;
    }

    refreshValues() {
        for(const el of /** @type {NodeListOf<HTMLElement>} */ (this.querySelectorAll('[data-value]'))) {
            const [kind, role, metric] = String(el.dataset.value).split(':');
            const id = metric === undefined ? kind : `${kind}:${role}`;
            const m = metric ?? role;
            el.textContent = valueText(m, connected.get(id)?.last[m]);
        }
    }
}

if(!customElements.get('data-sources')) customElements.define('data-sources', DataSources);

export { DataSources, providersOf };
