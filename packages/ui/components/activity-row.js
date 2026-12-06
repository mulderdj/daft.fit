/*
 * <df-activity-row> — Light-DOM selectable activity summary row.
 *
 * Attributes / properties:
 *   title    - activity title
 *   date     - formatted date string (e.g. "2026-12-05")
 *   sport    - sport label (e.g. "Cycling", "Running")
 *   distance - formatted distance (e.g. "54.2 km")
 *   duration - formatted duration (e.g. "1h 32m")
 *   load     - formatted training load (e.g. "98 TSS")
 *   selected - boolean attribute / property for active selection state
 *   zones    - optional JSON string or JS array of Z1–Z7 values for inline <df-zone-bar compact>
 *
 * Events:
 *   df-select - bubbling CustomEvent fired on click or Enter/Space activation
 */

import './zone-bar.js';

class DfActivityRow extends HTMLElement {
    static get observedAttributes() {
        return ['title', 'date', 'sport', 'distance', 'duration', 'load', 'selected', 'zones'];
    }

    constructor() {
        super();
        this._built = false;
        this._zones = null;
        this._els = null;
        this._onClick = this._handleActivate.bind(this);
        this._onKeyDown = this._handleKeyDown.bind(this);
    }

    get title() { return this.getAttribute('title') ?? ''; }
    set title(v) { this._setAttr('title', v); }

    get date() { return this.getAttribute('date') ?? ''; }
    set date(v) { this._setAttr('date', v); }

    get sport() { return this.getAttribute('sport') ?? ''; }
    set sport(v) { this._setAttr('sport', v); }

    get distance() { return this.getAttribute('distance') ?? ''; }
    set distance(v) { this._setAttr('distance', v); }

    get duration() { return this.getAttribute('duration') ?? ''; }
    set duration(v) { this._setAttr('duration', v); }

    get load() { return this.getAttribute('load') ?? ''; }
    set load(v) { this._setAttr('load', v); }

    get selected() { return this.hasAttribute('selected'); }
    set selected(v) { this.toggleAttribute('selected', Boolean(v)); }

    get zones() { return this._zones ?? this.getAttribute('zones') ?? ''; }
    set zones(v) {
        if (Array.isArray(v)) {
            this._zones = v;
            if (this._built) this._syncZones();
        } else {
            this._zones = null;
            this._setAttr('zones', v);
        }
    }

    _setAttr(name, value) {
        if (value == null || value === '') {
            if (this.hasAttribute(name)) this.removeAttribute(name);
        } else {
            const str = String(value);
            if (this.getAttribute(name) !== str) this.setAttribute(name, str);
        }
    }

    connectedCallback() {
        this.classList.add('df-card', 'df-activity-row');
        if (!this.hasAttribute('role')) this.setAttribute('role', 'button');
        if (!this.hasAttribute('tabindex')) this.setAttribute('tabindex', '0');

        this._ensureDom();
        this._sync();

        this.addEventListener('click', this._onClick);
        this.addEventListener('keydown', this._onKeyDown);
    }

    disconnectedCallback() {
        this.removeEventListener('click', this._onClick);
        this.removeEventListener('keydown', this._onKeyDown);
    }

    attributeChangedCallback(name, oldValue, newValue) {
        if (oldValue === newValue || !this._built) return;
        if (name === 'zones') {
            this._zones = null;
            this._syncZones();
            return;
        }
        this._sync();
    }

    _handleActivate() {
        this.dispatchEvent(new CustomEvent('df-select', {
            bubbles: true,
            composed: true,
            detail: { element: this },
        }));
    }

    _handleKeyDown(e) {
        if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            this._handleActivate();
        }
    }

    _ensureDom() {
        if (this._built) return;
        this._built = true;

        const headerSlot = this.querySelector(':scope > [data-slot="header"]');
        const footerSlot = this.querySelector(':scope > [data-slot="footer"]');
        const asideSlot = this.querySelector(':scope > [data-slot="aside"]');

        const contentEl = document.createElement('div');
        contentEl.className = 'df-activity-row__content';

        const bodyEl = document.createElement('div');
        bodyEl.className = 'df-activity-row__body';

        const mainEl = document.createElement('div');
        mainEl.className = 'df-activity-row__main cluster cluster--between';

        const metaEl = document.createElement('div');
        metaEl.className = 'df-activity-row__meta';

        const titleEl = document.createElement('span');
        titleEl.className = 'df-activity-row__title';

        const subEl = document.createElement('span');
        subEl.className = 'df-activity-row__sub tabular';

        metaEl.append(titleEl, subEl);

        const metricsEl = document.createElement('div');
        metricsEl.className = 'df-activity-row__metrics cluster';

        const distEl = document.createElement('span');
        distEl.className = 'df-activity-row__metric tabular';

        const durEl = document.createElement('span');
        durEl.className = 'df-activity-row__metric tabular';

        const loadEl = document.createElement('span');
        loadEl.className = 'df-activity-row__metric df-activity-row__metric--load tabular';

        metricsEl.append(distEl, durEl, loadEl);
        mainEl.append(metaEl, metricsEl);

        if (headerSlot) bodyEl.append(headerSlot);
        bodyEl.append(mainEl);
        if (footerSlot) bodyEl.append(footerSlot);

        contentEl.append(bodyEl);
        if (asideSlot) contentEl.append(asideSlot);

        const zoneBarEl = document.createElement('df-zone-bar');
        zoneBarEl.className = 'df-activity-row__zones';
        zoneBarEl.setAttribute('compact', '');

        this.replaceChildren(contentEl, zoneBarEl);
        this._els = { titleEl, subEl, distEl, durEl, loadEl, zoneBarEl };
    }

    _sync() {
        const { titleEl, subEl, distEl, durEl, loadEl } = this._els;

        this.setAttribute('aria-pressed', this.selected ? 'true' : 'false');

        titleEl.textContent = this.title || 'Untitled activity';

        const subParts = [this.date, this.sport].filter(Boolean);
        subEl.textContent = subParts.join(' · ');
        subEl.hidden = subParts.length === 0;

        const setMetric = (el, val) => {
            el.textContent = val;
            el.hidden = !val;
        };
        setMetric(distEl, this.distance);
        setMetric(durEl, this.duration);
        setMetric(loadEl, this.load);

        this._syncZones();
    }

    _syncZones() {
        const { zoneBarEl } = this._els;
        const raw = this._zones ?? this.getAttribute('zones');
        const hasZones = Array.isArray(raw)
            ? raw.some((v) => Number(v) > 0)
            : typeof raw === 'string' && raw.trim().length > 0;

        if (!hasZones) {
            zoneBarEl.hidden = true;
            return;
        }

        zoneBarEl.hidden = false;
        if (Array.isArray(raw)) {
            zoneBarEl.zones = raw;
        } else {
            zoneBarEl.setAttribute('zones', raw);
        }
    }
}

if (!customElements.get('df-activity-row')) {
    customElements.define('df-activity-row', DfActivityRow);
}

export { DfActivityRow };
