// @ts-check
//
// <ride-crop>: Crop activity, at the foot of the ride page. Two sliders set
// where the activity starts and ends (a forgotten Stop, a ride home that
// wasn't training); the part kept is drawn in the accent colour over the
// activity's speed or power. Save writes the cropped activity; Undo crop
// brings the recording back. Set up with el.setup({...}).

import { t } from '../../i18n/index.js';
import { esc } from '../training/format.js';

/** The shortest activity a crop may leave, in seconds (as crop-ride.js). */
const MIN_S = 60;

/** A moment in the activity, to the second: 1:05:09 or 5:09. @param {number} s */
const clock = (s) => { const h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = String(Math.round(s % 60)).padStart(2, '0'); return h ? `${h}:${String(m).padStart(2, '0')}:${x}` : `${m}:${x}`; };

/**
 * @typedef {{
 *   samples: Array<{t: number, speed?: number | null, power?: number | null, distance?: number | null}>,
 *   start: number,
 *   cropped: {fromMs: number, toMs: number} | null,
 *   crop: (fromMs: number, toMs: number) => Promise<unknown>,
 *   uncrop: () => Promise<unknown>,
 * }} CropSetup
 */

class RideCrop extends HTMLElement {
    /** @param {CropSetup} o */
    setup(o) {
        this.o = o;
        this.last = o.samples.at(-1)?.t ?? 0;
        this.from = 0;
        this.to = this.last;
        this.busy = false;
        this.render();
        this.addEventListener('input', this.onInput);
        this.addEventListener('click', this.onClick);
    }

    /** @param {Event} e */
    onInput = (e) => {
        const el = /** @type {HTMLInputElement} */ (e.target);
        const v = Number(el.value);
        if(el.name === 'cropFrom') { this.from = Math.min(v, this.last - MIN_S); if(this.to - this.from < MIN_S) this.to = this.from + MIN_S; }
        else if(el.name === 'cropTo') { this.to = Math.max(v, MIN_S); if(this.to - this.from < MIN_S) this.from = this.to - MIN_S; }
        else return;
        this.sync();
    };

    /** @param {Event} e */
    onClick = async (e) => {
        const el = /** @type {Element} */ (e.target);
        const act = el.closest?.('[data-crop]')?.getAttribute('data-crop');
        if(!act || this.busy || !this.o) return;
        this.busy = true;
        this.say('');
        try {
            if(act === 'save') await this.o.crop(this.o.start + this.from * 1000, this.o.start + this.to * 1000);
            else if(act === 'undo') await this.o.uncrop();
            this.dispatchEvent(new CustomEvent('ride-crop:done', {bubbles: true, detail: {act}}));
        } catch(err) {
            this.say(err instanceof Error ? err.message : String(err));
        }
        this.busy = false;
    };

    /** @param {string} text */
    say(text) {
        const p = this.querySelector('[data-crop-msg]');
        if(p) p.textContent = text;
    }

    /** the activity's speed (or power) as a line, the kept part shaded */
    profileSvg() {
        const s = this.o?.samples ?? [];
        const key = s.some(x => Number.isFinite(x.power) && /** @type {number} */ (x.power) > 0) ? 'power' : 'speed';
        const step = Math.max(1, Math.floor(s.length / 300));
        const pts = s.filter((_, i) => i % step === 0).map(x => [x.t, Number(x[key]) || 0]);
        const max = Math.max(1, ...pts.map(p => p[1]));
        const W = 300, H = 60, x = (/** @type {number} */ v) => (v / Math.max(1, this.last)) * W;
        const line = pts.map(([tt, v], i) => `${i ? 'L' : 'M'}${x(tt).toFixed(1)},${(H - (v / max) * (H - 4)).toFixed(1)}`).join('');
        return `<svg class="rc-svg" viewBox="0 0 ${W} ${H}" preserveAspectRatio="none" role="img" aria-label="${esc(t('rcrop.profile'))}">
            <rect class="rc-keep" data-crop-keep x="${x(this.from).toFixed(1)}" y="0" width="${(x(this.to) - x(this.from)).toFixed(1)}" height="${H}"></rect>
            <path class="rc-line" d="${line}" fill="none" vector-effect="non-scaling-stroke"></path>
        </svg>`;
    }

    /** what the crop keeps, in words */
    info() {
        const s = this.o?.samples ?? [];
        const at = (/** @type {number} */ tt) => s.find(x => x.t >= tt) ?? s.at(-1);
        const d0 = Number(at(this.from)?.distance), d1 = Number(at(this.to)?.distance);
        const km = Number.isFinite(d0) && Number.isFinite(d1) && d1 > d0 ? ` · ${((d1 - d0) / 1000).toFixed(2)} km` : '';
        return t('rcrop.keeps', {time: clock(this.to - this.from), from: clock(this.from), to: clock(this.to)}) + km;
    }

    sync() {
        const keep = this.querySelector('[data-crop-keep]');
        if(keep) {
            const W = 300, x = (/** @type {number} */ v) => (v / Math.max(1, this.last)) * W;
            keep.setAttribute('x', x(this.from).toFixed(1));
            keep.setAttribute('width', (x(this.to) - x(this.from)).toFixed(1));
        }
        const from = /** @type {HTMLInputElement | null} */ (this.querySelector('[name="cropFrom"]'));
        const to = /** @type {HTMLInputElement | null} */ (this.querySelector('[name="cropTo"]'));
        if(from) from.value = String(this.from);
        if(to) to.value = String(this.to);
        const info = this.querySelector('[data-crop-info]');
        if(info) info.textContent = this.info();
        const save = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-crop="save"]'));
        if(save) save.disabled = this.from === 0 && this.to === this.last;
    }

    render() {
        const o = this.o;
        if(!o || this.last < MIN_S * 2) { this.innerHTML = ''; return; }
        const slider = (/** @type {string} */ name, /** @type {number} */ value, /** @type {string} */ label) =>
            `<label class="field rc-field">${esc(label)}<input class="rc-range" type="range" name="${name}" min="0" max="${this.last}" step="1" value="${value}"></label>`;
        this.innerHTML = `<details class="card rc">
            <summary class="card__title rc-summary">${esc(t('rcrop.title'))}</summary>
            <p class="card__note">${esc(t(o.cropped ? 'rcrop.croppedNote' : 'rcrop.lead'))}</p>
            ${this.profileSvg()}
            ${slider('cropFrom', this.from, t('rcrop.start'))}
            ${slider('cropTo', this.to, t('rcrop.end'))}
            <p class="card__note" data-crop-info>${esc(this.info())}</p>
            <div class="cluster rc-actions">
                <button type="button" class="btn btn--primary" data-crop="save" disabled>${esc(t('rcrop.save'))}</button>
                ${o.cropped ? `<button type="button" class="btn btn--secondary" data-crop="undo">${esc(t('rcrop.undo'))}</button>` : ''}
            </div>
            <p class="card__note" data-crop-msg role="status"></p>
        </details>`;
    }
}

if(!customElements.get('ride-crop')) customElements.define('ride-crop', RideCrop);

export { RideCrop };
