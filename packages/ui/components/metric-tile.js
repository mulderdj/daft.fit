/*
 * <df-metric-tile> — Light-DOM single-metric KPI tile.
 *
 * Attributes / properties:
 *   label  - muted uppercase metric label
 *   value  - primary tabular-numeral readout
 *   unit   - optional unit suffix (e.g. "W", "bpm", "km")
 *   delta  - optional comparison badge (e.g. "+12 W", "-3%")
 *   tone   - "neutral" | "good" | "warn" | "danger" (applies to delta badge)
 *   accent - optional CSS color or custom property name (e.g. "--hr", "--zone-4")
 */

const TONES = new Set(['neutral', 'good', 'warn', 'danger']);

class DfMetricTile extends HTMLElement {
    static get observedAttributes() {
        return ['label', 'value', 'unit', 'delta', 'tone', 'accent'];
    }

    constructor() {
        super();
        this._built = false;
        this._els = null;
    }

    get label() { return this.getAttribute('label') ?? ''; }
    set label(v) { this._setAttr('label', v); }

    get value() { return this.getAttribute('value') ?? ''; }
    set value(v) { this._setAttr('value', v); }

    get unit() { return this.getAttribute('unit') ?? ''; }
    set unit(v) { this._setAttr('unit', v); }

    get delta() { return this.getAttribute('delta') ?? ''; }
    set delta(v) { this._setAttr('delta', v); }

    get tone() {
        const t = this.getAttribute('tone');
        return TONES.has(t) ? t : 'neutral';
    }
    set tone(v) {
        const next = TONES.has(v) ? v : 'neutral';
        this._setAttr('tone', next);
    }

    get accent() { return this.getAttribute('accent') ?? ''; }
    set accent(v) { this._setAttr('accent', v); }

    _setAttr(name, value) {
        if (value == null || value === '') {
            if (this.hasAttribute(name)) this.removeAttribute(name);
        } else {
            const str = String(value);
            if (this.getAttribute(name) !== str) this.setAttribute(name, str);
        }
    }

    connectedCallback() {
        this.classList.add('df-card', 'df-metric-tile');
        this._ensureDom();
        this._sync();
    }

    attributeChangedCallback(_name, oldValue, newValue) {
        if (oldValue === newValue || !this._built) return;
        this._sync();
    }

    _ensureDom() {
        if (this._built) return;
        this._built = true;

        const labelEl = document.createElement('span');
        labelEl.className = 'df-metric-tile__label';

        const readoutEl = document.createElement('div');
        readoutEl.className = 'df-metric-tile__readout';

        const valueEl = document.createElement('span');
        valueEl.className = 'df-metric-tile__value tabular';

        const unitEl = document.createElement('span');
        unitEl.className = 'df-metric-tile__unit';

        readoutEl.append(valueEl, unitEl);

        const deltaEl = document.createElement('span');
        deltaEl.className = 'df-metric-tile__delta tabular';

        this.prepend(labelEl, readoutEl, deltaEl);
        this._els = { labelEl, valueEl, unitEl, deltaEl };
    }

    _sync() {
        const { labelEl, valueEl, unitEl, deltaEl } = this._els;

        const label = this.label;
        labelEl.textContent = label;
        labelEl.hidden = !label;

        valueEl.textContent = this.value || '—';

        const unit = this.unit;
        unitEl.textContent = unit;
        unitEl.hidden = !unit;

        const delta = this.delta;
        deltaEl.textContent = delta;
        deltaEl.hidden = !delta;
        deltaEl.dataset.tone = this.tone;

        const accent = this.accent.trim();
        if (accent) {
            const cssVal = accent.startsWith('--') ? `var(${accent})` : accent;
            this.style.setProperty('--df-metric-accent', cssVal);
            this.dataset.accent = 'true';
        } else {
            this.style.removeProperty('--df-metric-accent');
            delete this.dataset.accent;
        }
    }
}

if (!customElements.get('df-metric-tile')) {
    customElements.define('df-metric-tile', DfMetricTile);
}

export { DfMetricTile };
