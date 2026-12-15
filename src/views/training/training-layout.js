//
// The Training page's cards in the rider's order and widths (src/layout/),
// and Edit layout for them: move, size (narrow / wide / full), remove, add
// back, Reset, Cancel, Done. A phone has its own layout (every card full
// width by default).
//
//   new TrainingLayout({button, tools, bar, grid, cards: {form: el, week: el, …}})
//
// button: the Edit layout button (the header's layout icon); without it, one
// is made in tools; bar: where the edit bar goes;
// grid: the cards' container. Cards not in the layout are kept detached.
//

import { xf } from '../../functions.js';
import { layouts } from '../../layout/store.js';
import { TRAINING_CARDS, CARD_BY_ID, GRID_COLS, MAX_ROW_SPAN, defaultLayouts, boundsFor, screenClass, widthFor, heightFor, sizeForWidth, gridColsFor } from '../../layout/tiles.js';
import { currentLayout } from '../layout.js';
import { LayoutEditor, editList } from '../layout-editor.js';
import { confirmAction } from '../confirm.js';
import { esc } from './format.js';
import { t } from '../../i18n/index.js';

const CLASS_KEY = {phone: 'training.classPhone', landscape: 'tl.classLandscape', large: 'training.classLarge'};
const classLabel = cls => (CLASS_KEY[cls] ? t(CLASS_KEY[cls]) : cls);
const LONG_PRESS_MS = 500;
const LONG_PRESS_SLOP = 10;   // px a finger may wander before the press counts as a scroll
const typing = el => !!el?.closest?.('input, textarea, select, [contenteditable=""], [contenteditable="true"]');

class TrainingLayout {
    constructor({button, tools, bar, grid, cards}) {
        this.$grid = grid;
        this.cards = cards;
        this.editing = false;
        /** @type {Set<string>} */
        this.editedClasses = new Set();
        for(const [id, el] of Object.entries(cards)) el.dataset.tile = id;

        if(!button) {
            tools.insertAdjacentHTML('afterbegin', `<button type="button" class="btn btn--secondary" data-tl-edit data-i18n="layout.editLayout">${esc(t('layout.editLayout'))}</button>`);
            button = tools.querySelector('[data-tl-edit]');
        }
        this.$button = button;
        bar.innerHTML = `
            <div class="tl-edit" hidden>
                <p class="tl-edit__note"></p>
                <div class="tl-edit__actions cluster cluster--wrap">
                    <button type="button" class="btn btn--secondary" data-tl="add" data-i18n="training.addCard">${esc(t('training.addCard'))}</button>
                    <button type="button" class="btn btn--secondary" data-tl="undo" disabled data-i18n="training.undo" data-i18n-aria="training.undoAria" data-i18n-title="training.undoTitle" aria-label="${esc(t('training.undoAria'))}" title="${esc(t('training.undoTitle'))}">${esc(t('training.undo'))}</button>
                    <button type="button" class="btn btn--secondary" data-tl="redo" disabled data-i18n="training.redo" data-i18n-aria="training.redoAria" data-i18n-title="training.redoTitle" aria-label="${esc(t('training.redoAria'))}" title="${esc(t('training.redoTitle'))}">${esc(t('training.redo'))}</button>
                    <button type="button" class="btn btn--secondary" data-tl="reset" data-i18n="training.reset">${esc(t('training.reset'))}</button>
                    <button type="button" class="btn btn--secondary" data-tl="cancel" data-i18n="common.cancel">${esc(t('common.cancel'))}</button>
                    <button type="button" class="btn btn--primary" data-tl="done" data-i18n="training.done">${esc(t('training.done'))}</button>
                </div>
                <span class="tl-live" aria-live="polite"></span>
            </div>
            <div class="tl-inspector-host" data-tl-inspector></div>
            <dialog class="dialog tl-tray" data-i18n-aria="training.addCardTitle" aria-label="${esc(t('training.addCardTitle'))}">
                <h2 class="tl-tray__title" data-i18n="training.addCardTitle">${esc(t('training.addCardTitle'))}</h2>
                <div class="tl-tray__list"></div>
                <form method="dialog"><button class="btn btn--secondary" data-i18n="common.close">${esc(t('common.close'))}</button></form>
            </dialog>`;
        this.$bar = bar.querySelector('.tl-edit');
        this.$note = bar.querySelector('.tl-edit__note');
        this.$live = bar.querySelector('.tl-live');
        this.$inspectorHost = bar.querySelector('[data-tl-inspector]');
        this.$tray = bar.querySelector('.tl-tray');
        this.$list = bar.querySelector('.tl-tray__list');

        this.$button.addEventListener('click', () => this.editing ? this.done() : this.begin());
        this.$bar.addEventListener('click', e => {
            const b = e.target.closest('[data-tl]');
            if(b) ({
                add: () => this.openTray(),
                undo: () => this.undo(),
                redo: () => this.redo(),
                reset: () => this.reset(),
                cancel: () => this.cancel(),
                done: () => this.done(),
            })[b.dataset.tl]?.();
        });
        this.$list.addEventListener('click', e => {
            const b = e.target.closest('[data-tl-add]');
            if(b) this.add(b.dataset.tlAdd);
        });
        this.abort = new AbortController();
        const sig = {signal: this.abort.signal};
        this.longPress(sig);
        xf.sub('layouts:changed', () => { if(!this.editing) this.apply(); }, sig);
        window.addEventListener('keydown', e => {
            if(!this.editing || !(e.ctrlKey || e.metaKey) || typing(e.target)) return;
            if(e.key.toLowerCase() === 'z' && !e.shiftKey) { e.preventDefault(); this.undo(); }
            else if(e.key.toLowerCase() === 'y' || (e.key.toLowerCase() === 'z' && e.shiftKey)) { e.preventDefault(); this.redo(); }
        }, sig);
        window.addEventListener('resize', () => {
            const nextCls = screenClass(currentLayout());
            if(nextCls !== this.cls) {
                if(this.editing && this.draft) {
                    // Preserve unsaved draft across viewport/orientation changes
                    if(!layouts.hasDraft('training', nextCls)) {
                        layouts.startDraft('training', nextCls, this.draft.training[nextCls]);
                    } else {
                        this.draft.training[nextCls] = layouts.getDraft('training', nextCls);
                    }
                    this.apply();
                    this.startEditor();
                    return;
                }
                this.apply();
                return;
            }
            this.syncCols();
        }, sig);
        if(typeof ResizeObserver === 'function') {
            this.ro = new ResizeObserver(() => this.syncCols());
            this.ro.observe(this.$grid);
        }
        this.apply();
    }

    // a long press on a card (finger or mouse) opens Edit layout with that card picked
    longPress(sig) {
        let hold = null;
        const clear = () => { if(hold) clearTimeout(hold.timer); hold = null; };
        let swallowClick = false;
        this.$grid.addEventListener('pointerdown', e => {
            if(this.editing || (e.button ?? 0) !== 0 || !e.isPrimary) return;
            const tile = e.target instanceof Element ? e.target.closest('[data-tile]') : null;
            if(!tile || tile.parentElement !== this.$grid) return;
            clear();
            hold = {x: e.clientX, y: e.clientY, timer: setTimeout(() => {
                const id = tile.dataset.tile;
                hold = null;
                swallowClick = true;
                this.begin();
                this.editor?.select(id);
                navigator.vibrate?.(15);
            }, LONG_PRESS_MS)};
        }, sig);
        this.$grid.addEventListener('pointermove', e => {
            if(hold && Math.hypot(e.clientX - hold.x, e.clientY - hold.y) > LONG_PRESS_SLOP) clear();
        }, sig);
        for(const type of ['pointerup', 'pointercancel', 'pointerleave']) this.$grid.addEventListener(type, clear, sig);
        // the click (and the phone's own long-press menu) that ends the press does nothing
        this.$grid.addEventListener('click', e => {
            if(!swallowClick) return;
            swallowClick = false;
            e.stopPropagation();
            e.preventDefault();
        }, {capture: true, signal: sig.signal});
        this.$grid.addEventListener('contextmenu', e => { if(hold || this.editing) e.preventDefault(); }, sig);
        this.$grid.addEventListener('pointerdown', () => { swallowClick = false; }, {capture: true, signal: sig.signal});
    }

    destroy() {
        this.abort?.abort();
        this.ro?.disconnect();
        this.editor?.stop();
    }

    layout() { return this.editing ? this.draft : layouts.get(); }

    all() { return this.layout().training[this.cls].cards.filter(c => c.id in this.cards); }

    visible() {
        return this.all().filter(c => !c.hidden).map(c => {
            const out = {id: c.id, size: c.size};
            if(c.w != null) out.w = c.w;
            if(c.h != null) out.h = c.h;
            return out;
        });
    }

    columns(layoutName = currentLayout()) {
        const width = this.$grid?.clientWidth || window.innerWidth;
        return gridColsFor(width, layoutName, 'training');
    }

    syncCols() {
        const layoutName = currentLayout();
        const cols = this.columns(layoutName);
        if(this.$grid.style.getPropertyValue('--cols') === String(cols)) return;
        this.$grid.style.setProperty('--cols', String(cols));
        for(const c of this.all()) {
            const el = this.cards[c.id];
            if(!el || c.hidden) continue;
            const w = widthFor(c, layoutName, 'training');
            el.style.gridColumn = `span ${Math.min(w, cols)}`;
        }
    }

    apply() {
        const layoutName = currentLayout();
        this.cls = screenClass(layoutName);
        const cols = this.columns(layoutName);
        this.$grid.style.setProperty('--cols', String(cols));
        const seen = new Set();
        for(const c of this.all()) {
            const el = this.cards[c.id];
            if(!el) continue;
            seen.add(c.id);
            if(c.hidden) { el.remove(); continue; }
            const w = widthFor(c, layoutName, 'training');
            const h = heightFor(c, 'training');
            el.dataset.size = c.w != null ? sizeForWidth(w, 'training') : c.size;
            el.dataset.w = String(w);
            el.dataset.h = String(h);
            el.style.gridColumn = `span ${Math.min(w, cols)}`;
            el.style.gridRow = h > 1 ? `span ${h}` : '';
            el.style.setProperty('--row-span', String(h));
            this.$grid.append(el);
        }
        for(const [id, el] of Object.entries(this.cards)) if(!seen.has(id)) el.remove();
        this.placeholders();
    }

    placeholders() {
        for(const el of Object.values(this.cards)) {
            if(this.editing && el.hidden && el.isConnected) el.dataset.lePlaceholder = 'true';
            else delete el.dataset.lePlaceholder;
        }
    }

    recordDraft() {
        if(!this.editing || !this.draft) return;
        this.editedClasses.add(this.cls);
        layouts.updateDraft('training', this.cls, this.draft.training[this.cls]);
        this.updateEditControls();
    }

    updateEditControls() {
        if(!this.editing) return;
        const undoBtn = /** @type {HTMLButtonElement | null} */ (this.$bar.querySelector('[data-tl="undo"]'));
        const redoBtn = /** @type {HTMLButtonElement | null} */ (this.$bar.querySelector('[data-tl="redo"]'));
        if(undoBtn) undoBtn.disabled = !layouts.canUndo('training', this.cls);
        if(redoBtn) redoBtn.disabled = !layouts.canRedo('training', this.cls);
        this.$note.textContent = t('ride.editingClass', {cls: classLabel(this.cls)});
    }

    setVisible(list) {
        const on = new Set(list.map(c => c.id));
        const hidden = this.all().filter(c => !on.has(c.id)).map(c => ({...c, hidden: true}));
        const other = this.draft.training[this.cls].cards.filter(c => !(c.id in this.cards));
        this.draft.training[this.cls].cards = [...other, ...list.map(c => ({...c, hidden: false})), ...hidden];
        this.recordDraft();
        this.apply();
        this.editor?.refresh();
    }

    startEditor() {
        this.editor?.stop();
        this.editor = new LayoutEditor(this.$grid, {
            list: () => this.visible(),
            sizesOf: id => CARD_BY_ID.get(id)?.sizes ?? [],
            nameOf: id => CARD_BY_ID.get(id)?.name ?? id,
            inspectorHost: this.$inspectorHost,
            topBar: () => this.$bar,
            grid: {
                maxW: GRID_COLS,
                maxH: MAX_ROW_SPAN,
                boundsOf: id => boundsFor(id, 'training'),
                widthOf: c => widthFor(c, currentLayout(), 'training'),
                heightOf: c => heightFor(c, 'training'),
                sizeForWidth: w => sizeForWidth(w, 'training'),
            },
            onChange: list => this.setVisible(list),
            announce: text => { this.$live.textContent = text; },
        });
        this.editor.start();
        this.placeholders();
        this.updateEditControls();
    }

    begin() {
        if(this.editing) return;
        layouts.beginEdit();
        this.draft = layouts.get();
        this.editedClasses = new Set([this.cls]);
        layouts.startDraft('training', this.cls, this.draft.training[this.cls]);
        this.editing = true;
        this.$bar.hidden = false;
        this.$button.setAttribute('aria-pressed', 'true');
        this.apply();
        this.startEditor();
    }

    undo() {
        if(!this.editing) return;
        const prev = layouts.undo('training', this.cls);
        if(!prev) return;
        this.draft.training[this.cls] = prev;
        this.apply();
        this.editor?.refresh();
        this.updateEditControls();
        this.$live.textContent = t('ride.undid');
    }

    redo() {
        if(!this.editing) return;
        const next = layouts.redo('training', this.cls);
        if(!next) return;
        this.draft.training[this.cls] = next;
        this.apply();
        this.editor?.refresh();
        this.updateEditControls();
        this.$live.textContent = t('ride.redid');
    }

    end() {
        this.editor?.stop();
        this.editor = null;
        this.editing = false;
        this.draft = null;
        this.$bar.hidden = true;
        this.$button.setAttribute('aria-pressed', 'false');
        if(this.$tray.open) this.$tray.close();
    }

    done() {
        if(!this.editing) return;
        const toSave = [...(this.editedClasses?.size ? this.editedClasses : [this.cls])].map(cls => [cls, this.draft.training[cls]]);
        this.end();
        for(const [cls, val] of toSave) layouts.saveSection('training', cls, val);
        layouts.endEdit();
        this.apply();
    }

    cancel() {
        if(!this.editing) return;
        for(const cls of this.editedClasses ?? [this.cls]) layouts.discardDraft('training', cls);
        this.end();
        layouts.endEdit();
        this.apply();
    }

    async reset() {
        if(!this.editing) return;
        const ok = await confirmAction({
            title: t('tl.resetTitle'),
            message: t('tl.resetMsg', {cls: classLabel(this.cls)}),
            confirmLabel: t('ride.reset'),
            danger: true,
        });
        if(!ok || !this.editing) return;
        this.draft.training[this.cls] = defaultLayouts().training[this.cls];
        this.recordDraft();
        this.apply();
        this.editor?.refresh();
        this.placeholders();
    }

    openTray() {
        const hidden = this.all().filter(c => c.hidden);
        this.$list.innerHTML = hidden.length ? hidden.map(c => `
            <button type="button" class="rs-tray__item" data-tl-add="${c.id}"><strong>${esc(CARD_BY_ID.get(c.id)?.name ?? c.id)}</strong></button>`).join('') :
            `<p class="card__note">${esc(t('tl.allShown'))}</p>`;
        this.$tray.showModal?.();
    }

    add(id) {
        const def = CARD_BY_ID.get(id);
        if(!def) return;
        const was = this.all().find(c => c.id === id);
        this.setVisible(editList(this.visible(), {add: {id, size: was?.size ?? def.size}}, () => []));
        this.$live.textContent = t('layout.added', {name: def.name});
        if(this.$tray.open) this.$tray.close();
    }
}

export { TrainingLayout, TRAINING_CARDS };
