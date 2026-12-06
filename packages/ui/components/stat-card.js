/*
 * <df-stat-card> — Light-DOM multi-metric summary card wrapping .df-stat-grid (<dl>).
 *
 * Attributes / properties:
 *   heading  - card title rendered in .df-card__title
 *   subtitle - optional muted subtitle rendered in .df-card__note
 *   items    - JS array of { label, value, unit?, hint? }
 *
 * Declarative markup support:
 *   - Children <df-stat label="..." value="..." unit="..." hint="..."></df-stat>
 *     are upgraded into .df-stat-grid <dl> items on connect.
 *   - An existing <dl> child is preserved and enhanced with .df-stat-grid.
 */

class DfStatCard extends HTMLElement {
    static get observedAttributes() {
        return ['heading', 'subtitle'];
    }

    constructor() {
        super();
        this._built = false;
        this._items = null;
        this._headEl = null;
        this._titleEl = null;
        this._subEl = null;
        this._dlEl = null;
    }

    get heading() { return this.getAttribute('heading') ?? ''; }
    set heading(v) { this._setAttr('heading', v); }

    get subtitle() { return this.getAttribute('subtitle') ?? ''; }
    set subtitle(v) { this._setAttr('subtitle', v); }

    get items() { return this._items; }
    set items(list) {
        this._items = Array.isArray(list) ? list : [];
        if (this._built) this._renderItems();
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
        this.classList.add('df-card', 'df-stat-card');
        this._ensureDom();
        this._syncHeader();
        if (this._items !== null) {
            this._renderItems();
        }
    }

    attributeChangedCallback(_name, oldValue, newValue) {
        if (oldValue === newValue || !this._built) return;
        this._syncHeader();
    }

    _ensureDom() {
        if (this._built) return;
        this._built = true;

        // Read declarative <df-stat> children before creating managed nodes
        const statNodes = [...this.querySelectorAll(':scope > df-stat')];
        if (statNodes.length > 0 && this._items === null) {
            this._items = statNodes.map((node) => ({
                label: node.getAttribute('label') ?? '',
                value: node.getAttribute('value') ?? '',
                unit: node.getAttribute('unit') ?? '',
                hint: node.getAttribute('hint') ?? '',
            }));
            for (const node of statNodes) node.remove();
        }

        const headEl = document.createElement('div');
        headEl.className = 'df-stat-card__head';

        const titleEl = document.createElement('h2');
        titleEl.className = 'df-card__title';

        const subEl = document.createElement('p');
        subEl.className = 'df-card__note';

        headEl.append(titleEl, subEl);
        this.prepend(headEl);

        let dlEl = this.querySelector(':scope > dl');
        if (dlEl) {
            dlEl.classList.add('df-stat-grid');
        } else {
            dlEl = document.createElement('dl');
            dlEl.className = 'df-stat-grid';
            headEl.after(dlEl);
        }

        this._headEl = headEl;
        this._titleEl = titleEl;
        this._subEl = subEl;
        this._dlEl = dlEl;
    }

    _syncHeader() {
        const heading = this.heading;
        const subtitle = this.subtitle;

        this._titleEl.textContent = heading;
        this._titleEl.hidden = !heading;

        this._subEl.textContent = subtitle;
        this._subEl.hidden = !subtitle;

        this._headEl.hidden = !heading && !subtitle;
    }

    _renderItems() {
        const items = this._items ?? [];
        const frag = document.createDocumentFragment();

        for (const item of items) {
            const row = document.createElement('div');

            const dt = document.createElement('dt');
            dt.textContent = item.label ?? '';

            const dd = document.createElement('dd');
            dd.append(document.createTextNode(item.value ?? '—'));
            if (item.unit) {
                const unitEl = document.createElement('small');
                unitEl.textContent = ` ${item.unit}`;
                dd.append(unitEl);
            }

            row.append(dt, dd);

            if (item.hint) {
                const hintEl = document.createElement('small');
                hintEl.className = 'df-stat-card__hint';
                hintEl.textContent = item.hint;
                row.append(hintEl);
            }

            frag.append(row);
        }

        this._dlEl.replaceChildren(frag);
    }
}

if (!customElements.get('df-stat-card')) {
    customElements.define('df-stat-card', DfStatCard);
}

export { DfStatCard };
