/*
 * <df-zone-bar> — Light-DOM proportional Z1–Z7 distribution bar.
 *
 * Attributes / properties:
 *   zones       - JSON array string or JS array of up to 7 numeric values (e.g. seconds in Z1–Z7)
 *   show-labels - boolean attribute / showLabels property to render percentage legend
 *   compact     - boolean attribute / compact property for slim bar height
 */

const MAX_ZONES = 7;

function parseZones(raw) {
    if (Array.isArray(raw)) {
        return raw.slice(0, MAX_ZONES).map((n) => {
            const v = Number(n);
            return Number.isFinite(v) && v > 0 ? v : 0;
        });
    }
    if (typeof raw === 'string' && raw.trim()) {
        try {
            const parsed = JSON.parse(raw);
            if (Array.isArray(parsed)) return parseZones(parsed);
        } catch {
            // Fall back to comma-separated numbers
            return parseZones(raw.split(','));
        }
    }
    return [];
}

class DfZoneBar extends HTMLElement {
    static get observedAttributes() {
        return ['zones', 'show-labels', 'compact', 'label'];
    }

    constructor() {
        super();
        this._built = false;
        this._zones = [];
        this._trackEl = null;
        this._legendEl = null;
    }

    get zones() { return this._zones; }
    set zones(val) {
        this._zones = parseZones(val);
        if (this._built) this._sync();
    }

    get showLabels() { return this.hasAttribute('show-labels'); }
    set showLabels(v) { this.toggleAttribute('show-labels', Boolean(v)); }

    get compact() { return this.hasAttribute('compact'); }
    set compact(v) { this.toggleAttribute('compact', Boolean(v)); }

    get label() { return this.getAttribute('label') ?? ''; }
    set label(v) {
        if (v == null || v === '') this.removeAttribute('label');
        else this.setAttribute('label', String(v));
    }

    connectedCallback() {
        this.classList.add('df-zone-bar');
        if (this._zones.length === 0 && this.hasAttribute('zones')) {
            this._zones = parseZones(this.getAttribute('zones'));
        }
        this._ensureDom();
        this._sync();
    }

    attributeChangedCallback(name, oldValue, newValue) {
        if (oldValue === newValue) return;
        if (name === 'zones') {
            this._zones = parseZones(newValue);
        }
        if (this._built) this._sync();
    }

    _ensureDom() {
        if (this._built) return;
        this._built = true;

        const trackEl = document.createElement('div');
        trackEl.className = 'df-zone-bar__track';
        trackEl.setAttribute('role', 'img');

        const legendEl = document.createElement('ul');
        legendEl.className = 'df-zone-bar__legend list-reset';

        this.replaceChildren(trackEl, legendEl);
        this._trackEl = trackEl;
        this._legendEl = legendEl;
    }

    _sync() {
        this.classList.toggle('df-zone-bar--compact', this.compact);

        const total = this._zones.reduce((sum, v) => sum + v, 0);
        const segFrag = document.createDocumentFragment();
        const legFrag = document.createDocumentFragment();
        const summaryParts = [];

        if (total > 0) {
            this._zones.forEach((val, idx) => {
                if (val <= 0) return;
                const zoneNum = idx + 1;
                const pct = Math.round((val / total) * 100);
                summaryParts.push(`Z${zoneNum} ${pct}%`);

                const seg = document.createElement('span');
                seg.className = 'df-zone-bar__segment';
                seg.dataset.zone = String(zoneNum);
                seg.style.flexGrow = String(val);
                seg.title = `Z${zoneNum}: ${pct}%`;
                segFrag.append(seg);

                if (this.showLabels) {
                    const li = document.createElement('li');
                    li.className = 'df-zone-bar__item tabular';

                    const swatch = document.createElement('span');
                    swatch.className = 'df-zone-bar__swatch';
                    swatch.dataset.zone = String(zoneNum);
                    swatch.setAttribute('aria-hidden', 'true');

                    li.append(swatch, document.createTextNode(`Z${zoneNum} ${pct}%`));
                    legFrag.append(li);
                }
            });
        }

        const ariaLabel = this.label || (summaryParts.length ? `Power zones: ${summaryParts.join(', ')}` : 'No zone data');
        this._trackEl.setAttribute('aria-label', ariaLabel);
        if (this.label) this._trackEl.title = this.label;
        else this._trackEl.removeAttribute('title');
        this._trackEl.replaceChildren(segFrag);

        this._legendEl.hidden = !this.showLabels || summaryParts.length === 0;
        this._legendEl.replaceChildren(legFrag);
    }
}

if (!customElements.get('df-zone-bar')) {
    customElements.define('df-zone-bar', DfZoneBar);
}

export { DfZoneBar };
