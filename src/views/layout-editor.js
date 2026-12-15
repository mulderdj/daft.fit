// @ts-check
//
// Edit layout: move, size and remove the tiles of one list (a Ride screen,
// the Training cards). The page renders the list as [data-tile] children of
// a container; in edit mode a tile is clean (an outline; the selected one
// gets four edge grips for sizing). Tap selects a tile, a long press (touch)
// or a drag (mouse) moves it, and a context box floats next to the selected
// tile with its name, size, "move to screen" and Remove. Every change is
// reported as a new list through onChange.
//
//   const editor = new LayoutEditor(container, {
//       list: () => [{id, size, w?, h?}], sizesOf: id => [...], nameOf: id => 'Power',
//       grid: {maxW, maxH, widthOf, heightOf, sizeForWidth, boundsOf},
//       screens: () => [{index, name, current}],        // optional (cross-screen move)
//       onMoveToScreen: (targetIndex, id) => …,         // optional (single-pointer screen move)
//       onChange: list => …, announce: text => …,
//       onDragEdge: (side, id) => …,
//       topBar: () => element,                          // optional: the context box stays below it
//   });
//

import './layout-editor.css';
import { esc } from './training/format.js';
import { t } from '../i18n/index.js';

const HOLD_MS = 400;     // a finger held this long on a tile lifts it for moving
const SLOP = 8;          // px a finger may wander before the hold counts as a scroll
const EDGE = 24;         // px from the container's side that counts as its edge
const GAP = 8;           // px between the context box and its tile / the viewport's edges

let hintIds = 0;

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
        this.$hint = null;
        this.hintId = `le-hint-${++hintIds}`;
        /** @type {Map<string, {left: number, top: number}> | null} */
        this.pendingFlip = null;
        /** @type {Map<Element, Record<string, string | null>>} the tiles' own attributes, given back on stop */
        this.saved = new Map();
        this.placeRaf = 0;
        this.onClickCapture = e => {
            // taps on a tile's content select it for the context box rather than triggering live tile actions
            const tileEl = this.tileOf(e.target);
            if(tileEl) {
                e.stopPropagation();
                e.preventDefault();
                this.select(tileEl.getAttribute('data-tile'));
                /** @type {HTMLElement} */ (tileEl).focus?.({preventScroll: true});
            }
        };
        this.onKey = e => this.key(e);
        this.onDown = e => this.down(e);
        this.onInspChange = e => this.inspectorChange(e);
        this.onInspClick = e => this.inspectorClick(e);
        // a long press on a tile moves it: no context menu or callout
        this.onContextMenu = e => { if(this.tileOf(e.target)) e.preventDefault(); };
        this.onReflow = () => this.schedulePlace();
        // once a held finger is dragging, keep the page from scrolling (and cancelling the pointer); bound for
        // the whole edit session, since a touchmove listener added after touchstart may not be able to block
        this.onTouchMove = ev => { if(this.drag?.live && ev.cancelable) ev.preventDefault(); };
    }

    // the tile (a direct [data-tile] child of the container) an event target is in
    tileOf(target) {
        const el = target instanceof Element ? target.closest('[data-tile]') : null;
        return el && el.parentElement === this.container ? el : null;
    }

    start() {
        if(this.active) return;
        this.active = true;
        this.container.classList.add('is-editing');
        this.container.addEventListener('click', this.onClickCapture, true);
        this.container.addEventListener('keydown', this.onKey);
        this.container.addEventListener('pointerdown', this.onDown);
        this.container.addEventListener('contextmenu', this.onContextMenu);
        this.container.addEventListener('touchmove', this.onTouchMove, {passive: false});
        window.addEventListener('scroll', this.onReflow, {capture: true, passive: true});
        window.addEventListener('resize', this.onReflow);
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
        this.container.removeEventListener('keydown', this.onKey);
        this.container.removeEventListener('pointerdown', this.onDown);
        this.container.removeEventListener('contextmenu', this.onContextMenu);
        this.container.removeEventListener('touchmove', this.onTouchMove);
        window.removeEventListener('scroll', this.onReflow, {capture: true});
        window.removeEventListener('resize', this.onReflow);
        if(this.placeRaf && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(this.placeRaf);
        this.placeRaf = 0;
        this.container.querySelectorAll('.le-bar').forEach(b => b.remove());
        this.tiles().forEach(el => el.classList.remove('is-selected', 'le-lifted'));
        for(const el of [...this.saved.keys()]) this.restoreAttrs(el);
        if(this.$inspector) {
            this.$inspector.removeEventListener('change', this.onInspChange);
            this.$inspector.removeEventListener('click', this.onInspClick);
            this.$inspector.remove();
            this.$inspector = null;
        }
        this.$hint?.remove();
        this.$hint = null;
    }

    restoreAttrs(el) {
        for(const [name, value] of Object.entries(this.saved.get(el) ?? {})) {
            if(value == null) el.removeAttribute(name); else el.setAttribute(name, value);
        }
        this.saved.delete(el);
    }

    name(id) { return this.opts.nameOf?.(id) ?? id; }

    select(id) {
        if(!id || !this.opts.list().some(t => t.id === id)) return;
        this.selectedId = id;
        this.tiles().forEach(el => el.classList.toggle('is-selected', el.dataset.tile === id));
        this.renderInspector();
    }

    ensureInspector() {
        const host = this.opts.inspectorHost ?? this.container.parentElement ?? document.body;
        if(!host) return;
        if(!this.$hint) {
            this.$hint = document.createElement('span');
            this.$hint.id = this.hintId;
            this.$hint.hidden = true;
            this.$hint.textContent = t('layout.dragHint');
            host.append(this.$hint);
        }
        if(!this.$inspector) {
            this.$inspector = document.createElement('div');
            this.$inspector.className = 'le-inspector';
            this.$inspector.setAttribute('role', 'group');
            this.$inspector.addEventListener('change', this.onInspChange);
            this.$inspector.addEventListener('click', this.onInspClick);
            host.append(this.$inspector);
        }
    }

    // the context box next to the selected tile: its name, size, move to another screen, Remove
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
        const name = esc(this.name(item.id));
        const otherScreens = this.opts.onMoveToScreen ? (this.opts.screens?.() ?? []).filter(s => !s.current) : [];
        // a grid tile is sized by dragging its edges; a list tile steps through its sizes here
        const sizes = this.opts.grid ? [] : this.opts.sizesOf?.(item.id) ?? [];
        const size = esc(sizeLabel(item.size));
        this.$inspector.hidden = false;
        this.$inspector.setAttribute('aria-label', this.name(item.id));
        this.$inspector.innerHTML = `
            <strong class="le-insp__title">${name}</strong>
            <div class="le-insp__row">
                ${sizes.length > 1 ? `<button type="button" class="btn btn--secondary le-size" data-le-size aria-label="${t('layout.sizeOf', {name, size})}">${size}</button>` : ''}
                ${otherScreens.length ? `
                <select class="input le-insp__select" data-insp="move-screen" aria-label="${t('layout.moveToScreenAria', {name})}">
                    <option value="">${t('layout.moveToScreen')}</option>
                    ${otherScreens.map(s => `<option value="${s.index}">${esc(s.name)}</option>`).join('')}
                </select>` : ''}
                <button type="button" class="btn btn--secondary le-insp__remove" data-le-hide aria-label="${t('layout.remove', {name})}">
                    <svg aria-hidden="true"><use href="#icon-close"></use></svg><span>${t('common.remove')}</span>
                </button>
            </div>`;
        if(this.boxFocus) {
            /** @type {HTMLElement | null} */ (this.$inspector.querySelector(this.boxFocus))?.focus();
            this.boxFocus = null;
        }
        this.placeInspector();
    }

    inspectorClick(e) {
        const b = e.target instanceof Element ? e.target.closest('[data-le-size], [data-le-hide]') : null;
        const i = this.opts.list().findIndex(t => t.id === this.selectedId);
        if(!b || i < 0) return;
        if(b.hasAttribute('data-le-size')) {
            this.boxFocus = '[data-le-size]';
            this.sizeAt(i);
        } else {
            this.removeAt(i);
        }
    }

    sizeAt(i) {
        const id = this.opts.list()[i].id;
        this.apply({size: i}, next => t('layout.sizeSaid', {name: this.name(id), size: sizeLabel(next[i].size)}));
    }

    // removes the tile, then selects and focuses the one now in its place
    removeAt(i) {
        const list = this.opts.list();
        const id = list[i].id;
        const next = list[i + 1] ?? list[i - 1];
        this.selectedId = next?.id ?? null;
        this.focusId = next?.id ?? null;
        this.apply({hide: i}, () => t('layout.removed', {name: this.name(id)}));
    }

    schedulePlace() {
        if(this.placeRaf || !this.$inspector || this.$inspector.hidden) return;
        if(typeof requestAnimationFrame !== 'function') { this.placeInspector(); return; }
        this.placeRaf = requestAnimationFrame(() => { this.placeRaf = 0; this.placeInspector(); });
    }

    // below the selected tile if it fits, else above; inside the viewport, clear of the top edit bar and the app bar
    placeInspector() {
        const box = this.$inspector;
        if(!box || box.hidden || !this.active) return;
        const el = this.tiles().find(x => x.dataset.tile === this.selectedId);
        const r = el?.getBoundingClientRect?.();
        if(!r || !(r.width > 0)) return;
        const vw = window.innerWidth || document.documentElement.clientWidth;
        const vh = window.innerHeight || document.documentElement.clientHeight;
        const bar = this.opts.topBar?.();
        const barRect = bar && !bar.hidden ? bar.getBoundingClientRect() : null;
        const minTop = barRect && barRect.height > 0 ? Math.max(GAP, barRect.bottom + GAP) : GAP;
        const appBar = parseFloat(getComputedStyle(box).getPropertyValue('--app-bar-h')) || 0;
        const maxBottom = vh - appBar - GAP;
        const b = box.getBoundingClientRect();
        let top, place;
        if(r.bottom + GAP + b.height <= maxBottom) { top = r.bottom + GAP; place = 'below'; }
        else if(r.top - GAP - b.height >= minTop) { top = r.top - GAP - b.height; place = 'above'; }
        else {
            // no room on either side: over the tile, on the side with more space
            place = maxBottom - r.bottom >= r.top - minTop ? 'below' : 'above';
            top = place === 'below' ? maxBottom - b.height : minTop;
        }
        top = Math.max(minTop, Math.min(top, maxBottom - b.height));
        const left = Math.max(GAP, Math.min(r.left + r.width / 2 - b.width / 2, vw - b.width - GAP));
        box.style.top = `${Math.round(top)}px`;
        box.style.left = `${Math.round(left)}px`;
        box.dataset.place = place;
        // the tile scrolled out of view: so does its box
        box.classList.toggle('le-inspector--away', r.bottom < minTop || r.top > maxBottom);
    }

    // the box steps aside while a tile is lifted or resized
    syncInspector() {
        if(!this.$inspector) return;
        const d = this.drag;
        const busy = !!this.resize || !!(d?.live && (d.moved || d.touch));
        this.$inspector.classList.toggle('le-inspector--busy', busy);
        if(!busy) this.schedulePlace();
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

    // (re)marks every tile for editing; call after the page renders again
    refresh() {
        if(!this.active) return;
        const list = this.opts.list();
        const grid = this.opts.grid;
        if(this.selectedId && !list.some(t => t.id === this.selectedId)) {
            this.selectedId = list[0]?.id ?? null;
        } else if(!this.selectedId && list.length) {
            this.selectedId = list[0].id;
        }
        for(const el of [...this.saved.keys()]) {
            if(el.parentElement !== this.container) this.restoreAttrs(el);     // a tile no longer on the page
        }
        for(const el of this.tiles()) {
            el.querySelector(':scope > .le-bar')?.remove();
            const id = el.dataset.tile;
            el.classList.toggle('is-selected', id === this.selectedId);
            // the tile itself is the keyboard handle: focusable, named, with the hint
            const attrs = {tabindex: '0', role: 'group', 'aria-label': t('layout.move', {name: this.name(id)}), 'aria-describedby': this.hintId};
            if(!this.saved.has(el)) {
                this.saved.set(el, Object.fromEntries(Object.keys(attrs).map(a => [a, el.getAttribute(a)])));
            }
            for(const [a, v] of Object.entries(attrs)) el.setAttribute(a, v);
            // the edge grips for sizing (shown on the selected tile)
            if(grid && list.some(t => t.id === id)) {
                el.insertAdjacentHTML('beforeend', `
                <div class="le-bar">${['n', 'e', 's', 'w'].map(side => `<span class="le-edge le-edge--${side}" data-le-edge="${side}" aria-hidden="true"></span>`).join('')}</div>`);
            }
        }
        this.renderInspector();
        if(this.pendingFlip) {
            const before = this.pendingFlip;
            this.pendingFlip = null;
            this.playFlip(before);
        }
        if(this.focusId) {
            this.tiles().find(el => el.dataset.tile === this.focusId)?.focus();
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

    // keys on a focused tile: arrows move it, Shift + arrows size it, Delete removes it
    key(e) {
        if(e.target !== this.tileOf(e.target)) return;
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
            e.preventDefault();
            this.removeAt(i);
            return;
        } else return;
        e.preventDefault();
        if(!op) return;
        this.focusId = id;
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
        // one gesture at a time: a second finger neither starts another drag nor steals this one
        if(this.drag || this.resize) return;
        // .le-edge, not [data-le-edge]: the container itself carries data-le-edge after a drag
        const edgeEl = e.target.closest?.('.le-edge');
        if(edgeEl && this.opts.grid) { this.startResize(e, edgeEl); return; }
        // anywhere on a tile: a mouse drags at once, a finger only after a long press (until then it scrolls)
        const handle = this.tileOf(e.target);
        if(!handle) return;
        const from = this.indexOf(handle);
        if(from < 0) return;
        const id = this.opts.list()[from].id;
        const touch = e.pointerType === 'touch' || e.pointerType === 'pen';
        this.drag = {id, from, to: from, x0: e.clientX, y0: e.clientY, x: e.clientX, y: e.clientY, live: !touch, touch, moved: false, ghost: null, raf: 0, pointerId: e.pointerId};
        if(touch) this.drag.timer = setTimeout(() => this.lift(), HOLD_MS);
        else { this.select(id); e.preventDefault(); }
        this.onMove = ev => this.move(ev);
        this.onUp = ev => this.up(ev);
        this.onCancel = ev => { if(ev?.pointerId === this.drag?.pointerId) this.cancelDrag(); };
        document.addEventListener('pointermove', this.onMove);
        document.addEventListener('pointerup', this.onUp);
        document.addEventListener('pointercancel', this.onCancel);
        handle.setPointerCapture?.(e.pointerId);
    }

    // the long press held: the tile lifts (a scale and a buzz) and now follows the finger
    lift() {
        const d = this.drag;
        if(!d || d.live) return;
        d.live = true;
        this.select(d.id);
        try { navigator.vibrate?.(10); } catch {}
        this.mark();
    }

    move(e) {
        const d = this.drag;
        if(!d || e.pointerId !== d.pointerId) return;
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
        if(!d || e.pointerId !== d.pointerId) return;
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
        this.syncInspector();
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
        this.syncInspector();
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
            el.classList.toggle('le-lifted', !!d?.live && d.touch && !d.moved && i === d.from);
            el.classList.toggle('le-dragging', !!d?.live && d.moved && i === d.from);
            el.classList.toggle('le-drop', !!d?.live && d.moved && !d.edge && i === d.to && i !== d.from);
        });
        if(d?.live && d.edge) this.container.dataset.leEdge = d.edge;
        else delete this.container.dataset.leEdge;
        this.syncInspector();
    }
}

export { editList, editLocked, LayoutEditor, boundsForItem };
