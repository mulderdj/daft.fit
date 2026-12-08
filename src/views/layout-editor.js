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

const sizeLabel = size => ['small', 'wide', 'large', 'narrow', 'full'].includes(size) ? t(`layout.size.${size}`) : size;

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
        const item = list.find(t => t.id === this.selectedId);
        const otherScreens = (this.opts.screens?.() ?? []).filter(s => !s.current);
        // sizing is by dragging a tile's edges; the inspector is only for moving to another screen
        if(!item || !otherScreens.length || !this.opts.onMoveToScreen) {
            this.$inspector.hidden = true;
            this.$inspector.innerHTML = '';
            return;
        }
        this.$inspector.hidden = false;
        const name = esc(this.name(item.id));
        this.$inspector.innerHTML = `
            <div class="le-insp__head"><strong class="le-insp__title">${name}</strong></div>
            <label class="le-insp__screen-wrap">
                <span class="sr-only">${t('layout.moveToScreenAria', {name})}</span>
                <select class="input le-insp__select" data-insp="move-screen" aria-label="${t('layout.moveToScreenAria', {name})}">
                    <option value="">${t('layout.moveToScreen')}</option>
                    ${otherScreens.map(s => `<option value="${s.index}">${esc(s.name)}</option>`).join('')}
                </select>
            </label>`;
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
            if(!(grid && item)) {
                const sizes = this.opts.sizesOf?.(id) ?? [];
                if(sizes.length > 1) {
                    controls = `<button type="button" class="le-btn le-size" data-le-size aria-label="${t('layout.sizeOf', {name, size: esc(sizeLabel(size))})}">${esc(sizeLabel(size))}</button>`;
                }
            }
            el.insertAdjacentHTML('beforeend', `
                <div class="le-bar">
                    <button type="button" class="le-btn le-handle" data-le-handle aria-label="${t('layout.move', {name})}" title="${t('layout.dragHint')}">
                        <svg aria-hidden="true"><use href="#icon-drag_indicator"></use></svg>
                    </button>
                    <span class="le-name">${name}</span>
                    <button type="button" class="le-btn le-hide" data-le-hide aria-label="${t('layout.remove', {name})}">
                        <svg aria-hidden="true"><use href="#icon-close"></use></svg>
                    </button>
                    ${controls}
                    ${grid && item ? `
                    ${['n', 'e', 's', 'w'].map(side => `<span class="le-edge le-edge--${side}" data-le-edge="${side}" aria-hidden="true"></span>`).join('')}` : ''}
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
        if(e.target.closest('[data-le-size]')) {
            this.focusId = null;
            this.apply({size: i}, next => t('layout.sizeSaid', {name: this.name(id), size: sizeLabel(next[i].size)}));
        } else if(e.target.closest('[data-le-hide]')) {
            this.apply({hide: i}, () => t('layout.removed', {name: this.name(id)}));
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
            said = next => t('layout.widthSaid', {name: this.name(id), w: next[i].w, max: this.opts.grid?.maxW ?? 12});
        } else if(this.opts.grid && e.shiftKey && (e.key === 'ArrowUp' || e.key === 'ArrowDown')) {
            op = {h: [i, e.key === 'ArrowDown' ? 1 : -1]};
            said = next => t('layout.heightSaid', {name: this.name(id), h: next[i].h});
        } else if(e.key === 'ArrowUp' || e.key === 'ArrowLeft') {
            if(i > 0) op = {move: [i, i - 1]}, said = () => t('layout.movedPlace', {name: this.name(id), n: i});
        } else if(e.key === 'ArrowDown' || e.key === 'ArrowRight') {
            if(i < len - 1) op = {move: [i, i + 1]}, said = () => t('layout.movedPlace', {name: this.name(id), n: i + 2});
        } else if(this.opts.grid && (e.key === '[' || e.key === ']')) {
            op = {w: [i, e.key === ']' ? 1 : -1]};
            said = next => t('layout.widthSaid', {name: this.name(id), w: next[i].w, max: this.opts.grid?.maxW ?? 12});
        } else if(this.opts.grid && (e.key === '-' || e.key === '+' || e.key === '=')) {
            op = {h: [i, e.key === '-' ? -1 : 1]};
            said = next => t('layout.heightSaid', {name: this.name(id), h: next[i].h});
        } else if(!this.opts.grid && (e.key === 'Enter' || e.key === ' ')) {
            op = {size: i}; said = next => t('layout.sizeSaid', {name: this.name(id), size: sizeLabel(next[i].size)});
        } else if(e.key === 'Delete' || e.key === 'Backspace') {
            op = {hide: i}; said = () => t('layout.removed', {name: this.name(id)});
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
        if((e.button ?? 0) !== 0) return;
        // .le-edge, not [data-le-edge]: the container itself carries data-le-edge after a drag
        const edgeEl = e.target.closest?.('.le-edge');
        if(edgeEl && this.opts.grid) { this.startResize(e, edgeEl); return; }
        // the handle, or anywhere on the tile's edit face except its buttons
        const handle = e.target.closest('[data-le-handle]') ??
            (e.target.closest('button, select, input') ? null : e.target.closest('.le-bar'));
        if(!handle) return;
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
        // once a held finger is dragging, keep the page from scrolling (and cancelling the pointer)
        this.onTouchMove = ev => { if(this.drag?.live && ev.cancelable) ev.preventDefault(); };
        document.addEventListener('touchmove', this.onTouchMove, {passive: false});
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
        this.apply({move: [from, to]}, () => t('layout.movedPlace', {name: this.name(id), n: to + 1}));
    }

    // --- sizing by dragging any of the four edges (bounded by minW..maxW / minH..maxH) ---
    // Floats the real tile over a static grid placeholder so its content reflows live
    // with the opposite edge anchored, while other tiles stay frozen until release.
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
        const maxW = grid.maxW ?? 12;
        const cs = getComputedStyle(gridEl);
        const px = v => parseFloat(v) || 0;
        const tracks = String(cs.gridTemplateColumns || '').split(' ').filter(Boolean).length || maxW;
        const box = gridEl.getBoundingClientRect();
        const elRect = el.getBoundingClientRect();
        const pad = px(cs.paddingLeft) + px(cs.paddingRight);
        const gridW = Math.max(1, box.width - pad);
        const colGap = px(cs.columnGap);
        const rowGap = px(cs.rowGap);
        const w0 = grid.widthOf ? grid.widthOf(item) : (item.w ?? maxW);
        const h0 = grid.heightOf ? grid.heightOf(item) : (item.h ?? 1);
        const autoRow = px(cs.gridAutoRows);
        const rowH = autoRow > 0
            ? autoRow
            : Math.max(48, (elRect.height - Math.max(0, h0 - 1) * rowGap) / Math.max(1, h0));
        const colW = Math.max(1, (gridW - Math.max(0, tracks - 1) * colGap) / Math.max(1, tracks));
        const spanPxW = cols => {
            const tCols = Math.max(1, Math.min(tracks, Math.round((cols / maxW) * tracks)));
            return tCols * colW + Math.max(0, tCols - 1) * colGap;
        };
        const spanPxH = rows => rows * rowH + Math.max(0, rows - 1) * rowGap;

        // Placeholder holds the tile's grid slot so other tiles never move mid-resize
        const placeholder = document.createElement('div');
        placeholder.className = 'le-placeholder';
        placeholder.setAttribute('aria-hidden', 'true');
        placeholder.style.gridColumn = el.style.gridColumn;
        placeholder.style.gridRow = el.style.gridRow;
        if(elRect.height > 0) placeholder.style.minHeight = `${Math.round(elRect.height)}px`;
        gridEl.insertBefore(placeholder, el);

        const prevStyle = {
            position: el.style.position,
            left: el.style.left,
            top: el.style.top,
            width: el.style.width,
            height: el.style.height,
            margin: el.style.margin,
            zIndex: el.style.zIndex,
        };
        if(elRect.width > 0 && elRect.height > 0) {
            el.style.position = 'fixed';
            el.style.left = `${Math.round(elRect.left)}px`;
            el.style.top = `${Math.round(elRect.top)}px`;
            el.style.width = `${Math.round(elRect.width)}px`;
            el.style.height = `${Math.round(elRect.height)}px`;
            el.style.margin = '0';
            el.style.zIndex = 'var(--z-modal)';
        }

        this.resize = {
            i, el, gridEl, placeholder, prevStyle, side: edgeEl.dataset.leEdge, id: item.id, bounds,
            w0, h0, w: w0, h: h0,
            left: elRect.left, top: elRect.top, right: elRect.right, bottom: elRect.bottom,
            gridW, colGap, rowGap, rowH, tracks,
            minPxW: spanPxW(bounds.minW), maxPxW: spanPxW(bounds.maxW),
            minPxH: spanPxH(bounds.minH), maxPxH: spanPxH(bounds.maxH),
            span0: el.style.gridColumn, rows0: el.style.gridRow,
        };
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
        // Anchor the opposite edge so dragging left never moves the right edge, and dragging top never moves the bottom edge
        if(r.side === 'e' || r.side === 'w') {
            const rawW = r.side === 'e' ? e.clientX - r.left : r.right - e.clientX;
            const liveW = Math.max(r.minPxW, Math.min(r.maxPxW, rawW));
            if(r.el.style.position === 'fixed') {
                r.el.style.width = `${Math.round(liveW)}px`;
                r.el.style.left = `${Math.round(r.side === 'w' ? r.right - liveW : r.left)}px`;
            }
            const frac = (liveW + r.colGap) / Math.max(1, r.gridW + r.colGap);
            r.w = Math.max(minW, Math.min(itemMaxW, Math.round(frac * maxW)));
        } else {
            const rawH = r.side === 's' ? e.clientY - r.top : r.bottom - e.clientY;
            const liveH = Math.max(r.minPxH, Math.min(r.maxPxH, rawH));
            if(r.el.style.position === 'fixed') {
                r.el.style.height = `${Math.round(liveH)}px`;
                r.el.style.top = `${Math.round(r.side === 'n' ? r.bottom - liveH : r.top)}px`;
            }
            r.h = Math.max(minH, Math.min(itemMaxH, Math.round((liveH + r.rowGap) / Math.max(1, r.rowH + r.rowGap))));
        }
        r.el.dataset.h = String(r.h);
        r.el.style.setProperty('--row-span', String(r.h));
        r.el.dataset.resizeHint = `${r.w}/${maxW} · ${r.h}r`;
    }

    resizeEnd(keep) {
        const r = this.resize;
        if(!r) return;
        this.resize = null;
        document.removeEventListener('pointermove', this.onResizeMove);
        document.removeEventListener('pointerup', this.onResizeUp);
        document.removeEventListener('pointercancel', this.onResizeCancel);
        const before = keep && (r.w !== r.w0 || r.h !== r.h0) ? this.capturePositions() : null;
        r.placeholder?.remove();
        if(r.prevStyle) {
            r.el.style.position = r.prevStyle.position;
            r.el.style.left = r.prevStyle.left;
            r.el.style.top = r.prevStyle.top;
            r.el.style.width = r.prevStyle.width;
            r.el.style.height = r.prevStyle.height;
            r.el.style.margin = r.prevStyle.margin;
            r.el.style.zIndex = r.prevStyle.zIndex;
        }
        r.el.classList.remove('le-resizing');
        delete r.el.dataset.resizeHint;
        r.gridEl?.classList.remove('has-resizing');
        if(!keep || (r.w === r.w0 && r.h === r.h0)) {
            r.el.style.gridColumn = r.span0;
            r.el.style.gridRow = r.rows0;
            r.el.dataset.h = String(r.h0);
            r.el.style.setProperty('--row-span', String(r.h0));
            this.refresh();
            return;
        }
        this.pendingFlip = before;
        const next = editList(this.opts.list(), {span: [r.i, r.w, r.h]}, this.opts.sizesOf, this.opts.grid);
        this.opts.onChange(next);
        this.opts.announce?.(t('layout.sizeWH', {name: this.name(r.id), w: r.w, max: this.opts.grid.maxW ?? 12, h: r.h}));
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
        document.removeEventListener('touchmove', this.onTouchMove);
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
        if(d?.live && d.edge) this.container.dataset.leEdge = d.edge;
        else delete this.container.dataset.leEdge;
    }
}

export { editList, editLocked, LayoutEditor, boundsForItem };
