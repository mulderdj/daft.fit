// @ts-check
//
// <pace-value>: the live pace, minutes per km (or mile), from the speed that
// counts: treadmill, foot pod or GPS. A run's step on the treadmill shows its
// target pace below.

import { xf } from '../functions.js';

const KM = 1000, MILE = 1609.344;
// slower than 30 min per km is standing, not running
const SLOWEST_S_PER_KM = 1800;

/**
 * Seconds per km (or mile) as m:ss, or '--' when standing.
 * @param {number} mps @param {'metric' | 'imperial' | string} [measurement]
 */
function formatPace(mps, measurement = 'metric') {
    if(!(Number.isFinite(mps) && mps > 0)) return '--';
    const perKm = KM / mps;
    if(perKm > SLOWEST_S_PER_KM) return '--';
    const total = Math.round(measurement === 'imperial' ? MILE / mps : perKm);
    const min = Math.floor(total / 60), sec = total % 60;
    return `${min}:${String(sec).padStart(2, '0')}`;
}

class PaceValue extends HTMLElement {
    connectedCallback() {
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.speed = 0;
        this.target = 0;
        this.measurement = 'metric';
        xf.sub('db:speed', (/** @type {number} */ v) => { this.speed = v; this.render(); }, signal);
        xf.sub('db:speedTarget', (/** @type {number} */ v) => { this.target = v; this.render(); }, signal);
        xf.sub('db:measurement', (/** @type {string} */ m) => { this.measurement = m; this.render(); }, signal);
        this.render();
    }

    disconnectedCallback() { this.abort?.abort(); }

    render() {
        const now = formatPace(this.speed, this.measurement);
        const target = this.target > 0 ? formatPace(this.target, this.measurement) : '';
        if(this.textContent === now + target) return;
        this.replaceChildren(document.createTextNode(now));
        if(target) {
            const small = document.createElement('small');
            small.className = 'pace-value__target';
            small.textContent = target;
            this.append(' ', small);
        }
    }
}

customElements.define('pace-value', PaceValue);

export { formatPace };
