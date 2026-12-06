// @ts-check
//
// Edit layout: move, size and remove the tiles of one list (a Ride screen,
// the Training cards). The page renders the list as [data-tile] children of
// a container; the editor adds an opaque wireframe bar to each, renders a
// selected-tile inspector for touch/single-pointer control, and reports every
// change as a new list through onChange.
//
//   const editor = new LayoutEditor(container, {
//       list: () => [{id, size, w?, h?}], sizesOf: id => [...], nameOf: id => 'Power',
//       grid: {maxW, maxH, widthOf, heightOf, sizeForWidth, boundsOf},
//       screens: () => [{index, name, current}],        // optional (cross-screen move)
//       onMoveToScreen: (targetIndex, id) => …,         // optional (single-pointer screen move)
//       onChange: list => …, announce: text => …,
//       onDragEdge: (side, id) => …,
//   });
//

import './layout-editor.css';
import { esc } from './training/format.js';
import { t } from '../i18n/index.js';

const HOLD_MS = 220;
const SLOP = 8;          // px a finger may wander before the hold counts as a scroll
const EDGE = 24;         // px from the container's side that counts as its edge

const SIZE_LABEL = {small: 'Small', wide: 'Wide', large: 'Large', narrow: 'Narrow', full: 'Full'};

function boundsForItem(id, grid) {
    const maxCols = grid?.maxW ?? 12;
    const maxRows = grid?.maxH ?? 6;
    const raw = grid?.boundsOf?.(id);
    const minW = Math.min(maxCols, Math.max(1, raw?.minW ?? 1));
    const maxW = Math.max(minW, Math.min(maxCols, raw?.maxW ?? maxCols));
    const minH = Math.min(maxRows, Math.max(1, raw?.minH ?? 1));
    const maxH = Math.max(minH, Math.min(maxRows, raw?.maxH ?? maxRows));
    return {minW, maxW, minH, maxH};
}

function editList(list, op, sizesOf, grid = null) {
    const out = list.map(t => ({...t}));
    if(op.move) {
        const [from, to] = op.move;
        if(from < 0 || from >= out.length) return out;
        const [item] = out.splice(from, 1);
        out.splice(Math.max(0, Math.min(to, out.length)), 0, item);
    } else if(op.size != null) {
        const t = out[op.size];
        const sizes = t ? sizesOf(t.id) ?? [] : [];
        if(sizes.length) t.size = sizes[(sizes.indexOf(t.size) + 1) % sizes.length];
    } else if(op.w) {
        const [i, delta] = op.w;
        const t = out[i];
        if(t) {
            const b = boundsForItem(t.id, grid);
            const curW = grid?.widthOf ? grid.widthOf(t) : (t.w ?? b.maxW);
            const curH = grid?.heightOf ? grid.heightOf(t) : (t.h ?? b.minH);
            t.w = Math.max(b.minW, Math.min(b.maxW, curW + delta));
            if(t.h == null) t.h = Math.max(b.minH, Math.min(b.maxH, curH));
            if(grid?.sizeForWidth) t.size = grid.sizeForWidth(t.w);
        }
    } else if(op.h) {
        const [i, delta] = op.h;
        const t = out[i];
        if(t) {
            const b = boundsForItem(t.id, grid);
            const curW = grid?.widthOf ? grid.widthOf(t) : (t.w ?? b.maxW);
            const curH = grid?.heightOf ? grid.heightOf(t) : (t.h ?? b.minH);
            t.h = Math.max(b.minH, Math.min(b.maxH, curH + delta));
            if(t.w == null) t.w = Math.max(b.minW, Math.min(b.maxW, curW));
        }
    } else if(op.span) {
        const [i, nextW, nextH] = op.span;
        const t = out[i];
        if(t) {
            const b = boundsForItem(t.id, grid);
            t.w = Math.max(b.minW, Math.min(b.maxW, nextW));
            t.h = Math.max(b.minH, Math.min(b.maxH, nextH));
            if(grid?.sizeForWidth) t.size = grid.sizeForWidth(t.w);
        }
    } else if(op.hide != null) {
        out.splice(op.hide, 1);
    } else if(op.add) {
        if(!out.some(t => t.id === op.add.id)) out.push({...op.add});
    }
    return out;
}

function editLocked(state = {}) {
    return state.watchStatus === 'started' || state.watchStatus === 'paused' || state.workoutStatus === 'started';
}

class LayoutEditor {
    constructor(container, opts) {
        this.container = container;
        this.opts = opts;
        this.active = false;
        this.selectedId = null;
        this.$inspector = null;
        /** @type {Map<string, {left: number, top: number}> | null} */
        this.pendingFlip = null;
        this.onClickCapture = e => {
            // taps on a tile's content select it for the inspector rather than triggering live tile actions
            const tileEl = e.target instanceof Element ? e.target.closest('[data-tile]') : null;
            if(tileEl && !e.target.closest('.le-bar')) {
                e.stopPropagation();
                e.preventDefault();
                this.select(tileEl.getAttribute('data-tile'));
            }
        };
        this.onClick = e => this.click(e);
        this.onKey = e => this.key(e);
        this.onDown = e => this.down(e);
        this.onInspClick = e => this.inspectorClick(e);
        this.onInspChange = e => this.inspectorChange(e);
    }

    start() {
        if(this.active) return;
        this.active = true;
        this.container.classList.add('is-editing');
        this.container.addEventListener('click', this.onClickCapture, true);
        this.container.addEventListener('click', this.onClick);
        this.container.addEventListener('keydown', this.onKey);
        this.container.addEventListener('pointerdown', this.onDown);
        const first = this.opts.list()[0]?.id ?? null;
        if(!this.selectedId || !this.opts.list().some(t => t.id === this.selectedId)) {
            this.selectedId = first;
        }
        this.ensureInspector();
        this.refresh();
    }

    stop() {
        if(!this.active) return;
        this.active = false;
        this.cancelDrag();
        this.resizeEnd(false);
        this.container.classList.remove('is-editing');
        this.container.removeEventListener('click', this.onClickCapture, true);
        this.container.removeEventListener('click', this.onClick);
        this.container.removeEventListener('keydown', this.onKey);
        this.container.removeEventListener('pointerdown', this.onDown);
        this.container.querySelectorAll('.le-bar').forEach(b => b.remove());
        this.tiles().forEach(el => el.classList.remove('is-selected'));
        if(this.$inspector) {
            this.$inspector.removeEventListener('click', this.onInspClick);
            this.$inspector.removeEventListener('change', this.onInspChange);
            this.$inspector.remove();
            this.$inspector = null;
        }
    }

    name(id) { return this.opts.nameOf?.(id) ?? id; }

    select(id) {
        if(!id || !this.opts.list().some(t => t.id === id)) return;
        this.selectedId = id;
        this.tiles().forEach(el => el.classList.toggle('is-selected', el.dataset.tile === id));
        this.renderInspector();
    }

    ensureInspector() {
        const host = this.opts.inspectorHost ?? this.container.parentElement;
        if(!host || !this.opts.grid) return;
        if(!this.$inspector) {
            this.$inspector = document.createElement('div');
            this.$inspector.className = 'le-inspector';
            this.$inspector.addEventListener('click', this.onInspClick);
            this.$inspector.addEventListener('change', this.onInspChange);
            host.append(this.$inspector);
        }
    }

    renderInspector() {
        if(!this.$inspector) return;
        const list = this.opts.list();
        if(!list.length) {
            this.$inspector.hidden = true;
            this.$inspector.innerHTML = '';
            return;
        }
        if(!this.selectedId || !list.some(t => t.id === this.selectedId)) {
            this.selectedId = list[0].id;
        }
        const i = list.findIndex(t => t.id === this.selectedId);
        const item = list[i];
        const grid = this.opts.grid;
        if(!item || !grid) { this.$inspector.hidden = true; return; }
        this.$inspector.hidden = false;
        const b = boundsForItem(item.id, grid);
        const maxW = grid.maxW ?? 12;
        const w = grid.widthOf ? grid.widthOf(item) : (item.w ?? maxW);
        const h = grid.heightOf ? grid.heightOf(item) : (item.h ?? 1);
        const name = esc(this.name(item.id));
        const screens = this.opts.screens?.() ?? [];
        const otherScreens = screens.filter(s => !s.current);
        const moveScreenHtml = otherScreens.length && this.opts.onMoveToScreen
            ? `<label class="le-insp__screen-wrap">
                   <span class="sr-only">Move ${name} to screen</span>
                   <select class="input le-insp__select" data-insp="move-screen" aria-label="Move ${name} to screen">
                       <option value="">Move to screen…</option>
                       ${otherScreens.map(s => `<option value="${s.index}">${esc(s.name)}</option>`).join('')}
                   </select>
               </label>`
            : '';
        this.$inspector.innerHTML = `
            <div class="le-insp__head">
                <strong class="le-insp__title">${name}</strong>
                <span class="le-insp__badge">${w}/${maxW} cols · ${h} ${h === 1 ? 'row' : 'rows'}</span>
                <button type="button" class="btn btn--quiet btn--danger le-insp__remove" data-insp="hide" aria-label="Remove ${name}">${esc(t('dialog.remove'))}</button>
            </div>
            <div class="le-insp__controls cluster cluster--wrap">
                <div class="le-insp__group" role="group" aria-label="${esc(t('layout.width'))}">
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="w-" ${w <= b.minW ? 'disabled' : ''} aria-label="Narrower ${name}">W −</button>
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="w+" ${w >= b.maxW ? 'disabled' : ''} aria-label="Wider ${name}">W +</button>
                </div>
                <div class="le-insp__group" role="group" aria-label="${esc(t('layout.height'))}">
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="h-" ${h <= b.minH ? 'disabled' : ''} aria-label="Shorter ${name}">H −</button>
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="h+" ${h >= b.maxH ? 'disabled' : ''} aria-label="Taller ${name}">H +</button>
                </div>
                <div class="le-insp__group" role="group" aria-label="${esc(t('layout.order'))}">
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="move-prev" ${i <= 0 ? 'disabled' : ''} aria-label="Move ${name} earlier">◀</button>
                    <button type="button" class="btn btn--secondary le-insp__btn" data-insp="move-next" ${i >= list.length - 1 ? 'disabled' : ''} aria-label="Move ${name} later">▶</button>
                </div>
                ${moveScreenHtml}
            </div>`;
    }

    inspectorClick(e) {
        const btn = e.target instanceof Element ? e.target.closest('[data-insp]') : null;
        if(!btn || btn.tagName === 'SELECT') return;
        const list = this.opts.list();
        const i = list.findIndex(t => t.id === this.selectedId);
        if(i < 0) return;
        const id = list[i].id;
        const act = btn.getAttribute('data-insp');
        if(act === 'w-') this.apply({w: [i, -1]}, next => `${this.name(id)}: width ${next[i].w}/${this.opts.grid?.maxW ?? 12}`);
        else if(act === 'w+') this.apply({w: [i, 1]}, next => `${this.name(id)}: width ${next[i].w}/${this.opts.grid?.maxW ?? 12}`);
        else if(act === 'h-') this.apply({h: [i, -1]}, next => `${this.name(id)}: height ${next[i].h} rows`);
        else if(act === 'h+') this.apply({h: [i, 1]}, next => `${this.name(id)}: height ${next[i].h} rows`);
        else if(act === 'move-prev' && i > 0) this.apply({move: [i, i - 1]}, () => `${this.name(id)} moved to place ${i}`);
        else if(act === 'move-next' && i < list.length - 1) this.apply({move: [i, i + 1]}, () => `${this.name(id)} moved to place ${i + 2}`);
        else if(act === 'hide') this.apply({hide: i}, () => `${this.name(id)} removed`);
    }

    inspectorChange(e) {
        const sel = e.target instanceof HTMLSelectElement ? e.target : null;
        if(!sel || sel.dataset.insp !== 'move-screen' || sel.value === '') return;
        const targetIdx = Number(sel.value);
        sel.value = '';
        if(this.selectedId && Number.isInteger(targetIdx)) {
            this.opts.onMoveToScreen?.(targetIdx, this.selectedId);
        }
    }

    capturePositions() {
        const m = new Map();
        for(const el of this.tiles()) {
            const r = el.getBoundingClientRect();
            if(r.width > 0 && r.height > 0) m.set(el.dataset.tile, {left: r.left, top: r.top});
        }
        return m.size ? m : null;
    }

    playFlip(before) {
        if(!before) return;
        const reduce = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
        if(reduce) return;
        for(const el of this.tiles()) {
            const prev = before.get(el.dataset.tile);
            if(!prev) continue;
            const now = el.getBoundingClientRect();
            if(!(now.width > 0)) continue;
            const dx = prev.left - now.left;
            const dy = prev.top - now.top;
            if(Math.abs(dx) < 1 && Math.abs(dy) < 1) continue;
            el.style.transition = 'none';
            el.style.transform = `translate3d(${dx}px, ${dy}px, 0)`;
            requestAnimationFrame?.(() => {
                el.style.transition = 'transform 180ms cubic-bezier(0.22, 1, 0.36, 1)';
                el.style.transform = '';
                const clear = () => { el.style.transition = ''; el.removeEventListener('transitionend', clear); };
                el.addEventListener('transitionend', clear);
            });
        }
    }

    // (re)adds the bar to every tile; call after the page renders again
    refresh() {
        if(!this.active) return;
        const list = this.opts.list();
        const grid = this.opts.grid;
        if(this.selectedId && !list.some(t => t.id === this.selectedId)) {
            this.selectedId = list[0]?.id ?? null;
        } else if(!this.selectedId && list.length) {
            this.selectedId = list[0].id;
        }
        for(const el of this.tiles()) {
            el.querySelector(':scope > .le-bar')?.remove();
            const id = el.dataset.tile, size = el.dataset.size, name = esc(this.name(id));
            el.classList.toggle('is-selected', id === this.selectedId);
            const item = list.find(t => t.id === id);
            let controls = '';
            if(grid && item) {
                const b = boundsForItem(id, grid);
                const maxW = grid.maxW ?? 12;
                const w = grid.widthOf ? grid.widthOf(item) : (item.w ?? maxW);
                const h = grid.heightOf ? grid.heightOf(item) : (item.h ?? 1);
                controls = `
                    <div class="le-dims">
                        <span class="le-step" title="Width (twelfths)">
                            <button type="button" class="le-step__btn" data-le-w="-1" ${w <= b.minW ? 'disabled' : ''} aria-label="Narrower ${name}">−</button>
                            <span class="le-step__val" data-le-w-val>${w}/${maxW}</span>
                            <button type="button" class="le-step__btn" data-le-w="1" ${w >= b.maxW ? 'disabled' : ''} aria-label="Wider ${name}">+</button>
                        </span>
                        <span class="le-step" title="Height (rows)">
                            <button type="button" class="le-step__btn" data-le-h="-1" ${h <= b.minH ? 'disabled' : ''} aria-label="Shorter ${name}">−</button>
                            <span class="le-step__val" data-le-h-val>${h}×</span>
                            <button type="button" class="le-step__btn" data-le-h="1" ${h >= b.maxH ? 'disabled' : ''} aria-label="Taller ${name}">+</button>
                        </span>
                    </div>`;
            } else {
                const sizes = this.opts.sizesOf?.(id) ?? [];
                if(sizes.length > 1) {
                    controls = `<button type="button" class="le-btn le-size" data-le-size aria-label="Size of ${name}: ${esc(size)}">${esc(SIZE_LABEL[size] ?? size)}</button>`;
                }
            }
            el.insertAdjacentHTML('beforeend', `
                <div class="le-bar">
                    <button type="button" class="le-btn le-handle" data-le-handle aria-label="Move ${name}" title="Drag, or use the arrow keys">
                        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M9 5h2v2H9zm4 0h2v2h-2zM9 11h2v2H9zm4 0h2v2h-2zm-4 6h2v2H9zm4 0h2v2h-2z"/></svg>
                    </button>
                    <span class="le-name">${name}</span>
                    <button type="button" class="le-btn le-hide" data-le-hide aria-label="Remove ${name}">
                        <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M6.4 5 5 6.4 10.6 12 5 17.6 6.4 19l5.6-5.6 5.6 5.6 1.4-1.4-5.6-5.6L19 6.4 17.6 5 12 10.6z"/></svg>
                    </button>
                    ${controls}
                    ${grid && item ? `
                    <span class="le-edge le-edge--e" data-le-edge="e" aria-hidden="true"></span>
                    <span class="le-edge le-edge--s" data-le-edge="s" aria-hidden="true"></span>
                    <span class="le-edge le-edge--se" data-le-edge="se" aria-hidden="true"></span>` : ''}
                </div>`);
        }
        this.renderInspector();
        if(this.pendingFlip) {
            const before = this.pendingFlip;
            this.pendingFlip = null;
            this.playFlip(before);
        }
        if(this.focusId) {
            this.tiles().find(el => el.dataset.tile === this.focusId)?.querySelector('[data-le-handle]')?.focus();
            this.focusId = null;
        }
    }

    tiles() { return [...this.container.querySelectorAll(':scope > [data-tile]')]; }

    indexOf(el) {
        const id = el?.closest('[data-tile]')?.dataset.tile;
        return this.opts.list().findIndex(t => t.id === id);
    }

    apply(op, said) {
        if(op.move) this.pendingFlip = this.capturePositions();
        const next = editList(this.opts.list(), op, this.opts.sizesOf, this.opts.grid);
        this.opts.onChange(next);
        if(said) this.opts.announce?.(said(next));
    }

    click(e) {
        const tileEl = e.target instanceof Element ? e.target.closest('[data-tile]') : null;
        const i = this.indexOf(e.target);
        if(i < 0) return;
        const id = this.opts.list()[i].id;
        this.selectedId = id;
        const wBtn = e.target.closest('[data-le-w]');
        const hBtn = e.target.closest('[data-le-h]');
        if(wBtn) {
            this.focusId = null;
            const delta = Number(wBtn.dataset.leW);
            this.apply({w: [i, delta]}, next => `${this.name(id)}: width ${next[i].w}/${this.opts.grid?.maxW ?? 12}`);
        } else if(hBtn) {
            this.focusId = null;
            const delta = Number(hBtn.dataset.leH);
            this.apply({h: [i, delta]}, next => `${this.name(id)}: height ${next[i].h} rows`);
        } else if(e.target.closest('[data-le-size]')) {
            this.focusId = null;
            this.apply({size: i}, next => `${this.name(id)}: ${SIZE_LABEL[next[i].size] ?? next[i].size}`);
        } else if(e.target.closest('[data-le-hide]')) {
            this.apply({hide: i}, () => `${this.name(id)} removed`);
        } else if(tileEl) {
            this.select(id);
        }
    }

    key(e) {
        if(!e.target.closest('[data-le-handle]')) return;
        const i = this.indexOf(e.target);
        if(i < 0) return;
        const id = this.opts.list()[i].id;
        this.selectedId = id;
        const len = this.opts.list().length;
        let op = null, said = null;

        // Ctrl/Cmd + Shift + Left/Right: move tile across screens (WCAG 2.5.7 keyboard parity)
        if((e.ctrlKey || e.metaKey) && e.shiftKey && (e.key === 'ArrowLeft' || e.key === 'ArrowRight') && this.opts.onDragEdge) {
            e.preventDefault();
            this.opts.onDragEdge(e.key === 'ArrowRight' ? 'right' : 'left', id);
            return;
        }
        // Shift + Arrow: resize width / height directly from keyboard
        if(this.opts.grid && e.shiftKey && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) {
            op = {w: [i, e.key === 'ArrowRight' ? 1 : -1]};
            said = next => `${this.name(id)}: width ${next[i].w}/${this.opts.grid?.maxW ?? 12}`;
        } else if(this.opts.grid && e.shiftKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
            op = {h: [i, e.key === 'ArrowDown' ? 1 : -1]};
            said = next => `${this.name(id)}: height ${next[i].h} rows`;
        } else if(e.key === 'ArrowUp' || e.key === 'ArrowLeft') {
            if(i > 0) op = {move: [i, i - 1]}, said = () => `${this.name(id)} moved to place ${i}`;
        } else if(e.key === 'ArrowDown' || e.key === 'ArrowRight') {
            if(i < len - 1) op = {move: [i, i + 1]}, said = () => `${this.name(id)} moved to place ${i + 2}`;
        } else if(this.opts.grid && (e.key === '[' || e.key === ']')) {
            op = {w: [i, e.key === ']' ? 1 : -1]};
            said = next => `${this.name(id)}: width ${next[i].w}/${this.opts.grid?.maxW ?? 12}`;
        } else if(this.opts.grid && (e.key === '-' || e.key === '+' || e.key === '=')) {
            op = {h: [i, e.key === '-' ? -1 : 1]};
            said = next => `${this.name(id)}: height ${next[i].h} rows`;
        } else if(!this.opts.grid && (e.key === 'Enter' || e.key === ' ')) {
            op = {size: i}; said = next => `${this.name(id)}: ${SIZE_LABEL[next[i].size] ?? next[i].size}`;
        } else if(e.key === 'Delete' || e.key === 'Backspace') {
            op = {hide: i}; said = () => `${this.name(id)} removed`;
        } else return;
        e.preventDefault();
        if(!op) return;
        if(!op.hide) this.focusId = id;
        this.apply(op, said);
    }

    // --- 60fps GPU-composited dragging ---

    ensureGhost(d) {
        if(d.ghost || typeof document === 'undefined') return;
        const src = this.tiles()[d.from];
        const rect = src?.getBoundingClientRect?.() ?? {width: 140, height: 72, left: d.x0 - 70, top: d.y0 - 36};
        d.offsetX = rect.width > 0 ? Math.min(rect.width - 12, Math.max(12, d.x0 - rect.left)) : 60;
        d.offsetY = rect.height > 0 ? Math.min(rect.height - 12, Math.max(12, d.y0 - rect.top)) : 24;
        const g = document.createElement('div');
        g.className = 'le-ghost';
        g.setAttribute('aria-hidden', 'true');
        g.style.width = `${Math.max(110, Math.round(rect.width || 140))}px`;
        g.style.height = `${Math.max(52, Math.round(rect.height || 72))}px`;
        g.innerHTML = `<span class="le-ghost__name">${esc(this.name(d.id))}</span>`;
        g.style.transform = `translate3d(${Math.round(d.x - d.offsetX)}px, ${Math.round(d.y - d.offsetY)}px, 0) scale(1.02)`;
        document.body.append(g);
        d.ghost = g;
    }

    down(e) {
        const edgeEl = e.target.closest?.('[data-le-edge]');
        if(edgeEl && this.opts.grid && (e.button ?? 0) === 0) { this.startResize(e, edgeEl); return; }
        const handle = e.target.closest('[data-le-handle]');
        if(!handle || (e.button ?? 0) !== 0) return;
        const from = this.indexOf(handle);
        if(from < 0) return;
        const id = this.opts.list()[from].id;
        this.select(id);
        const touch = e.pointerType === 'touch' || e.pointerType === 'pen';
        this.drag = {id, from, to: from, x0: e.clientX, y0: e.clientY, x: e.clientX, y: e.clientY, live: !touch, moved: false, ghost: null, raf: 0};
        if(touch) this.drag.timer = setTimeout(() => { if(this.drag) { this.drag.live = true; this.mark(); } }, HOLD_MS);
        else e.preventDefault();
        this.onMove = ev => this.move(ev);
        this.onUp = ev => this.up(ev);
        this.onCancel = () => this.cancelDrag();
        document.addEventListener('pointermove', this.onMove);
        document.addEventListener('pointerup', this.onUp);
        document.addEventListener('pointercancel', this.onCancel);
        handle.setPointerCapture?.(e.pointerId);
    }

    move(e) {
        const d = this.drag;
        if(!d) return;
        d.x = e.clientX;
        d.y = e.clientY;
        const dist = Math.hypot(e.clientX - d.x0, e.clientY - d.y0);
        if(!d.live) {
            if(dist > SLOP) this.cancelDrag();       // a swipe, not a hold: let the page scroll
            return;
        }
        if(dist > 4) d.moved = true;
        e.preventDefault?.();
        d.to = this.slotAt(e.clientX, e.clientY);
        d.edge = this.edgeAt(e.clientX);
        if(d.moved) {
            this.ensureGhost(d);
            if(d.ghost && !d.raf) {
                d.raf = requestAnimationFrame ? requestAnimationFrame(() => {
                    d.raf = 0;
                    if(d.ghost) {
                        d.ghost.style.transform = `translate3d(${Math.round(d.x - d.offsetX)}px, ${Math.round(d.y - d.offsetY)}px, 0) scale(1.02)`;
                    }
                }) : 0;
            }
        }
        this.mark();
    }

    up(e) {
        const d = this.drag;
        if(!d) return;
        const {id, from, live, moved, edge} = d;
        const to = live && moved ? this.slotAt(e.clientX, e.clientY) : from;
        this.cancelDrag();
        if(!live || !moved) return;
        if(edge && this.opts.onDragEdge) { this.opts.onDragEdge(edge, id); return; }
        if(to === from) return;
        this.apply({move: [from, to]}, () => `${this.name(id)} moved to place ${to + 1}`);
    }

    // --- sizing by dragging an edge or corner (bounded by minW..maxW / minH..maxH) ---
    startResize(e, edgeEl) {
        const i = this.indexOf(edgeEl);
        const el = edgeEl.closest('[data-tile]');
        const gridEl = el?.parentElement;
        if(i < 0 || !el || !gridEl) return;
        e.preventDefault();
        e.stopPropagation();
        const grid = this.opts.grid;
        const item = this.opts.list()[i];
        this.select(item.id);
        const bounds = boundsForItem(item.id, grid);
        const cs = getComputedStyle(gridEl);
        const px = v => parseFloat(v) || 0;
        const tracks = String(cs.gridTemplateColumns || '').split(' ').filter(Boolean).length || (grid.maxW ?? 12);
        const box = gridEl.getBoundingClientRect();
        const pad = px(cs.paddingLeft) + px(cs.paddingRight);
        this.resize = {
            i, el, side: edgeEl.dataset.leEdge, id: item.id, bounds,
            w0: grid.widthOf ? grid.widthOf(item) : (item.w ?? grid.maxW ?? 12),
            h0: grid.heightOf ? grid.heightOf(item) : (item.h ?? 1),
            left: el.getBoundingClientRect().left, top: el.getBoundingClientRect().top,
            gridW: box.width - pad, colGap: px(cs.columnGap), rowGap: px(cs.rowGap),
            rowH: px(cs.gridAutoRows) || el.getBoundingClientRect().height, tracks,
            span0: el.style.gridColumn, rows0: el.style.gridRow,
        };
        this.resize.w = this.resize.w0; this.resize.h = this.resize.h0;
        el.classList.add('le-resizing');
        gridEl.classList.add('has-resizing');
        this.onResizeMove = ev => this.resizeMove(ev);
        this.onResizeUp = () => this.resizeEnd(true);
        this.onResizeCancel = () => this.resizeEnd(false);
        document.addEventListener('pointermove', this.onResizeMove);
        document.addEventListener('pointerup', this.onResizeUp);
        document.addEventListener('pointercancel', this.onResizeCancel);
        edgeEl.setPointerCapture?.(e.pointerId);
    }

    resizeMove(e) {
        const r = this.resize;
        if(!r) return;
        e.preventDefault?.();
        const maxW = this.opts.grid.maxW ?? 12;
        const {minW, maxW: itemMaxW, minH, maxH: itemMaxH} = r.bounds;
        if(r.side !== 's') {
            const frac = (e.clientX - r.left + r.colGap) / Math.max(1, r.gridW + r.colGap);
            r.w = Math.max(minW, Math.min(itemMaxW, Math.round(frac * maxW)));
        }
        if(r.side !== 'e') {
            r.h = Math.max(minH, Math.min(itemMaxH, Math.round((e.clientY - r.top + r.rowGap) / Math.max(1, r.rowH + r.rowGap))));
        }
        // live preview clamped to tile bounds
        r.el.style.gridColumn = `span ${Math.max(1, Math.min(r.tracks, Math.round(r.w / maxW * r.tracks)))}`;
        r.el.style.gridRow = `span ${r.h}`;
        r.el.style.setProperty('--row-span', String(r.h));
        r.el.dataset.resizeHint = `${r.w}/${maxW} · ${r.h}r`;
        const wVal = r.el.querySelector('[data-le-w-val]'), hVal = r.el.querySelector('[data-le-h-val]');
        if(wVal) wVal.textContent = `${r.w}/${maxW}`;
        if(hVal) hVal.textContent = `${r.h}×`;
    }

    resizeEnd(keep) {
        const r = this.resize;
        if(!r) return;
        this.resize = null;
        document.removeEventListener('pointermove', this.onResizeMove);
        document.removeEventListener('pointerup', this.onResizeUp);
        document.removeEventListener('pointercancel', this.onResizeCancel);
        r.el.classList.remove('le-resizing');
        delete r.el.dataset.resizeHint;
        r.el.parentElement?.classList.remove('has-resizing');
        if(!keep || (r.w === r.w0 && r.h === r.h0)) {
            r.el.style.gridColumn = r.span0;
            r.el.style.gridRow = r.rows0;
            r.el.style.setProperty('--row-span', String(r.h0));
            this.refresh();
            return;
        }
        const next = editList(this.opts.list(), {span: [r.i, r.w, r.h]}, this.opts.sizesOf, this.opts.grid);
        this.opts.onChange(next);
        this.opts.announce?.(`${this.name(r.id)}: width ${r.w}/${this.opts.grid.maxW ?? 12}, height ${r.h} rows`);
    }

    cancelDrag() {
        if(!this.drag) return;
        clearTimeout(this.drag.timer);
        if(this.drag.raf && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(this.drag.raf);
        this.drag.ghost?.remove();
        this.drag = null;
        document.removeEventListener('pointermove', this.onMove);
        document.removeEventListener('pointerup', this.onUp);
        document.removeEventListener('pointercancel', this.onCancel);
        this.mark();
    }

    // the drop place: the tile under the pointer, else the nearest one in 2D
    slotAt(x, y) {
        const tiles = this.tiles();
        let best = this.drag?.from ?? 0, bestDist = Infinity;
        tiles.forEach((el, i) => {
            const r = el.getBoundingClientRect();
            const inside = x >= r.left && x <= r.right && y >= r.top && y <= r.bottom;
            const dist = inside ? -1 : Math.hypot(x - (r.left + r.right) / 2, y - (r.top + r.bottom) / 2);
            if(dist < bestDist) { bestDist = dist; best = i; }
        });
        return best;
    }

    edgeAt(x) {
        if(!this.opts.onDragEdge) return null;
        const r = this.container.getBoundingClientRect();
        if(!(r.width > 0)) return null;
        if(x <= r.left + EDGE) return 'left';
        if(x >= r.right - EDGE) return 'right';
        return null;
    }

    mark() {
        const d = this.drag;
        this.tiles().forEach((el, i) => {
            el.classList.toggle('le-dragging', !!d?.live && i === d.from);
            el.classList.toggle('le-drop', !!d?.live && d.moved && !d.edge && i === d.to && i !== d.from);
        });
        this.container.dataset.leEdge = d?.live && d.edge ? d.edge : '';
    }
}

export { editList, editLocked, LayoutEditor, boundsForItem };
