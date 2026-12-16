//
// <ride-screens>: the Ride page's tiles, on the rider's screens.
//
// The tiles themselves are in the page (index.html, `.ride__pool`) with their
// live values; this element builds the screens from the rider's layout
// (src/layout/) and moves those elements into the slots of the screen in
// view. A tile on several screens is live where it is visible; elsewhere its
// slot shows a placeholder with the tile's name.
//
// A ride and a run each have their own screens (layouts.ride, layouts.run);
// the activity picked in the Play menu decides which show.
//
// Several screens side by side: swipe, the dots under them, or ← → on a
// keyboard. The screen in view is remembered on this device. On the live
// chart a sideways finger is the chart's (its read-out); a swipe that starts
// at the screen's edge still switches.
//
// Edit layout (the header's layout button; not while riding): move, size,
// remove and add tiles of the screen in view (dropping a tile on the screen's
// edge moves it to the next screen); add, rename, remove and reorder
// screens (Shift + ←/→ on a dot); Reset, Cancel, Done.
//

import { xf } from '../functions.js';
import { t } from '../i18n/index.js';
import { layouts } from '../layout/store.js';
import { riders } from '../riders.js';
import { RIDE_TILES, RIDE_BY_ID, screenLabel, MAX_SCREENS, GRID_COLS, MAX_ROW_SPAN, defaultLayouts, boundsFor, screenClass, widthFor, heightFor, sizeForWidth, gridColsFor } from '../layout/tiles.js';
import { currentLayout } from './layout.js';
import { LayoutEditor, editList, editLocked } from './layout-editor.js';
import { confirmAction } from './confirm.js';
import { storedKind, isRun } from '../activity-kind.js';
import { esc } from './training/format.js';
import './ride-map.js';
import './ride-indicator.js';
import { RIDE_METRICS } from './ride-metric.js';

const ELEMENT_ID = {chart: 'dash-chart', workout: 'graph-workout'};
const elementId = id => ELEMENT_ID[id] ?? `data-tile--${id}`;
const EDGE = 24;          // px from the screen's side where a swipe on the chart still switches screens
const SWIPE = 40;         // px a finger must travel for that swipe

const typing = el => !!el?.closest?.('input, textarea, select, [contenteditable=""], [contenteditable="true"]');

const CLASS_KEY = {phone: 'training.classPhone', landscape: 'training.classLandscape', large: 'training.classLarge'};
const classLabel = cls => CLASS_KEY[cls] ? t(CLASS_KEY[cls]) : cls;
const HINT_MS = 1200;   // how long the screen indicator shows after a change

class RideScreens extends HTMLElement {
    connectedCallback() {
        if(!this.$track) {
            this.state = {watchStatus: 'stopped', workoutStatus: 'stopped'};
            this.screen = 0;
            this.editing = false;
            this.section = isRun(storedKind()) ? 'run' : 'ride';
            /** @type {Set<string>} */
            this.editedClasses = new Set();
            this.innerHTML = `
                <div class="rs-edit" hidden>
                    <div class="rs-edit__top">
                        <p class="rs-edit__note"><span data-k="note"></span></p>
                        <div class="rs-edit__actions cluster cluster--wrap">
                            <button type="button" class="btn btn--secondary" data-rs="add" data-i18n="ride.addTile">${t('ride.addTile')}</button>
                            <button type="button" class="btn btn--secondary" data-rs="undo" disabled aria-label="${t('training.undoAria')}" title="${t('training.undoTitle')}" data-i18n-aria="training.undoAria" data-i18n-title="training.undoTitle" data-i18n="ride.undo">${t('ride.undo')}</button>
                            <button type="button" class="btn btn--secondary" data-rs="redo" disabled aria-label="${t('training.redoAria')}" title="${t('training.redoTitle')}" data-i18n-aria="training.redoAria" data-i18n-title="training.redoTitle" data-i18n="ride.redo">${t('ride.redo')}</button>
                            <button type="button" class="btn btn--secondary" data-rs="cancel" data-i18n="common.cancel">${t('common.cancel')}</button>
                            <button type="button" class="btn btn--primary" data-rs="done" data-i18n="ride.done">${t('ride.done')}</button>
                        </div>
                    </div>
                    <details class="rs-edit__more">
                        <summary class="rs-edit__more-toggle" data-i18n="ride.screensReset">${t('ride.screensReset')}</summary>
                        <div class="rs-edit__screens cluster cluster--wrap">
                            <label class="rs-edit__name"><span data-i18n="ride.screen">${t('ride.screen')}</span>
                                <input type="text" class="input" maxlength="24" data-rs="name" autocomplete="off">
                            </label>
                            <button type="button" class="btn btn--secondary" data-rs="screen-left" aria-label="${t('ride.screenLeft')}" title="${t('ride.screenLeft')}" data-i18n-aria="ride.screenLeft" data-i18n-title="ride.screenLeft">◀</button>
                            <button type="button" class="btn btn--secondary" data-rs="screen-right" aria-label="${t('ride.screenRight')}" title="${t('ride.screenRight')}" data-i18n-aria="ride.screenRight" data-i18n-title="ride.screenRight">▶</button>
                            <button type="button" class="btn btn--secondary" data-rs="add-screen" data-i18n="ride.addScreen">${t('ride.addScreen')}</button>
                            <button type="button" class="btn btn--secondary" data-rs="remove-screen" data-i18n="ride.removeScreen">${t('ride.removeScreen')}</button>
                            <button type="button" class="btn btn--secondary" data-rs="reset" data-i18n="ride.reset">${t('ride.reset')}</button>
                        </div>
                    </details>
                </div>
                <div class="rs-track"></div>
                <div class="rs-inspector-host" data-rs-inspector></div>
                <div class="rs-dots" role="tablist" aria-label="${t('ride.screens')}" data-i18n-aria="ride.screens"></div>
                <span class="rs-live" aria-live="polite"></span>
                <dialog class="dialog rs-tray" aria-label="${t('ride.addATile')}" data-i18n-aria="ride.addATile">
                    <h2 class="rs-tray__title" data-i18n="ride.addATile">${t('ride.addATile')}</h2>
                    <div class="rs-tray__list"></div>
                    <form method="dialog"><button class="btn btn--secondary" data-i18n="common.close">${t('common.close')}</button></form>
                </dialog>`;
            this.$edit = this.querySelector('.rs-edit');
            this.$more = this.querySelector('.rs-edit__more');
            this.$note = this.querySelector('[data-k="note"]');
            this.$track = this.querySelector('.rs-track');
            this.$inspectorHost = this.querySelector('[data-rs-inspector]');
            this.$dots = this.querySelector('.rs-dots');
            this.$name = this.querySelector('[data-rs="name"]');
            this.$live = this.querySelector('.rs-live');
            this.$tray = this.querySelector('.rs-tray');
            this.$list = this.querySelector('.rs-tray__list');
            this.$pool = document.querySelector('.ride__pool');
            this.$button = document.querySelector('[data-ride-layout]');
        }

        this.abort?.abort();
        this.abort = new AbortController();
        const signal = {signal: this.abort.signal};
        this.$edit.addEventListener('click', e => this.onEditClick(e), signal);
        this.$list.addEventListener('click', e => this.onTrayClick(e), signal);
        this.$name.addEventListener('input', () => this.rename(this.$name.value), signal);
        this.$dots.addEventListener('click', e => {
            const d = e.target.closest('[data-dot]');
            if(this.dotDragged) { this.dotDragged = false; return; }      // the click that ends a dot drag
            if(d) this.show(Number(d.dataset.dot));
        }, signal);
        this.$dots.addEventListener('pointerdown', e => this.onDotDown(e), signal);
        this.$dots.addEventListener('keydown', e => this.onDotKey(e), signal);
        this.$track.addEventListener('scroll', () => this.onScroll(), {passive: true, ...signal});
        this.$track.addEventListener('scrollend', () => this.scrolled(), signal);
        this.$track.addEventListener('pointerdown', e => this.onEdgeDown(e), signal);
        this.$track.addEventListener('pointerup', e => this.onEdgeUp(e), signal);
        window.addEventListener('keydown', e => this.onKey(e), signal);
        this.$button?.addEventListener('click', () => this.editing ? this.done() : this.begin(), signal);

        // Guard Play button while editing so unsaved layout edits aren't lost by accident
        document.addEventListener('click', e => {
            if(!this.editing) return;
            const startBtn = e.target instanceof Element ? e.target.closest('#watch-start') : null;
            if(!startBtn) return;
            e.stopPropagation();
            e.preventDefault();
            confirmAction({
                title: t('ride.saveLayoutTitle'),
                message: t('ride.saveLayoutMsg'),
                confirmLabel: t('ride.saveAndStart'),
            }).then(ok => {
                if(!ok) return;
                if(this.editing) this.done();
                xf.dispatch('ui:watchStart');
                xf.dispatch('ui:workoutStart');
            });
        }, {capture: true, ...signal});

        xf.sub('db:watchStatus', s => this.onState({watchStatus: s}), signal);
        xf.sub('db:workoutStatus', s => this.onState({workoutStatus: s}), signal);
        xf.sub('db:activityKind', k => this.onKind(k), signal);
        xf.sub('layouts:changed', () => { if(!this.editing) this.render(); }, signal);
        window.addEventListener('resize', () => this.onResize(), signal);
        this.placeDots();
        xf.sub('db:page', p => { if((typeof p === 'string' ? p : p?.page) === 'home') this.hint(); }, signal);
        this.resizeObserver ??= typeof ResizeObserver === 'function' ? new ResizeObserver(() => this.syncCols()) : null;
        this.resizeObserver?.observe(this.$track);
        // while editing, the page starts below the fixed edit bar (--rs-edit-h: how far the bar reaches into the page)
        this.editObserver ??= typeof ResizeObserver === 'function' ? new ResizeObserver(() => {
            const page = this.closest('.ride') ?? this;
            const cover = this.$edit.hidden ? 0 : this.$edit.getBoundingClientRect().bottom - page.getBoundingClientRect().top;
            page.style.setProperty('--rs-edit-h', `${Math.max(0, Math.round(cover))}px`);
        }) : null;
        this.editObserver?.observe(this.$edit);

        this.layoutName = currentLayout();
        this.markSport();
        this.syncMoreOpen();
        this.screen = this.restore();
        this.render();
        this.updateButton();
    }

    syncMoreOpen() {
        if(!this.$more) return;
        this.$more.open = (window.innerWidth || 1200) >= 600 && (window.innerHeight || 800) >= 600;
    }

    dotsTappable(on) {
        const slot = this.$dots.closest('[data-rs-dots-slot]');
        if(slot) slot.toggleAttribute('data-check-ignore', !on);
    }

    placeDots() {
        const slot = document.querySelector('[data-rs-dots-slot]');
        if(slot) { if(this.$dots.parentNode !== slot) slot.append(this.$dots); this.dotsTappable(!!this.editing); }
        else if(this.$dots.parentNode !== this) this.$track.after(this.$dots);
    }
    disconnectedCallback() {
        if(this.editing) { this.end(); layouts.endEdit(); }
        clearTimeout(this.hintTimer);
        clearTimeout(this.scrollTimer);
        clearTimeout(this.settle);
        this.abort?.abort();
        this.resizeObserver?.disconnect();
        this.editObserver?.disconnect();
    }

    // --- a ride's screens or a run's ---

    /** Another activity picked (the Play menu, a run's workout): its own screens, on the one last in view. */
    onKind(kind) {
        const section = isRun(kind) ? 'run' : 'ride';
        this.markSport(section);
        if(section === this.section) return;
        if(this.editing) this.done();      // the edit so far is kept
        this.section = section;
        this.screen = this.restore();
        this.render();
        xf.dispatch('ride:screen', this.screen);
    }

    // the page's styles and units follow (a run's cadence is in steps a minute)
    markSport(section = this.section) {
        this.closest('.ride')?.setAttribute('data-sport', section);
        for(const el of document.querySelectorAll('.tile__label[data-unit="rpm"], .tile__label[data-unit="spm"]')) {
            /** @type {HTMLElement} */ (el).dataset.unit = section === 'run' ? 'spm' : 'rpm';
        }
    }

    // --- the layout in use ---

    get cls() { return screenClass(this.layoutName); }

    layout() { return this.editing ? this.draft : layouts.get(); }

    screens() { return this.layout()[this.section][this.cls].screens; }

    recordDraft() {
        if(!this.editing || !this.draft) return;
        this.editedClasses.add(this.cls);
        layouts.updateDraft(this.section, this.cls, this.draft[this.section][this.cls]);
        this.updateEditControls();
    }

    live(id, {create = false} = {}) {
        let el = document.getElementById(elementId(id));
        if(!el && create && id === 'map' && this.$pool) {
            el = document.createElement('ride-map');
            el.id = elementId('map');
            el.className = 'tile ride__map';
            this.$pool.append(el);
        } else if(!el && create && id.startsWith('ind-') && this.$pool) {
            el = document.createElement('ride-indicator');
            el.id = elementId(id);
            el.dataset.category = id.slice(4);
            this.$pool.append(el);
        } else if(!el && create && RIDE_METRICS[id] && this.$pool) {
            el = document.createElement('ride-metric');
            el.id = elementId(id);
            el.dataset.metric = id;
            this.$pool.append(el);
        }
        return el;
    }

    // --- building ---

    render() {
        const screens = this.screens();
        this.screen = Math.max(0, Math.min(this.screen, screens.length - 1));
        for(const t of RIDE_TILES) {
            const el = this.live(t.id);
            if(el && this.$pool && el.parentElement !== this.$pool) this.$pool.append(el);
        }
        this.$track.style.setProperty('--cols', String(this.columns()));
        this.$track.innerHTML = screens.map((s, i) => `
            <section class="rs-screen" data-screen="${i}" aria-label="${esc(screenLabel(s, i))}" ${i === this.screen ? '' : 'aria-hidden="true"'}></section>`).join('');
        screens.forEach((s, i) => this.renderScreen(i));
        this.renderDots();
        this.place();
        this.scrollTo(false);
    }

    renderDots() {
        const screens = this.screens();
        const slot = this.$dots.closest('[data-rs-dots-slot]');
        if(slot) slot.toggleAttribute('data-multi-screen', screens.length >= 2);
        this.$dots.hidden = screens.length < 2 && !this.editing;
        this.$dots.innerHTML = screens.map((s, i) => `
            <button type="button" class="rs-dot" role="tab" data-dot="${i}" aria-label="${esc(screenLabel(s, i))}"
                    aria-current="${i === this.screen}" aria-selected="${i === this.screen}"><span></span></button>`).join('');
    }

    // --- switching screens ---

    key() { return riders.key(`${this.section}:screen:${this.cls}`); }

    restore() {
        try { return Math.max(0, Number(localStorage.getItem(this.key())) || 0); } catch(e) { return 0; }
    }

    show(i, {scroll = true} = {}) {
        const n = this.screens().length;
        i = Math.max(0, Math.min(i, n - 1));
        const changed = i !== this.screen;
        this.screen = i;
        try { localStorage.setItem(this.key(), String(i)); } catch(e) {}
        this.$track.querySelectorAll('.rs-screen').forEach(($s, k) => {
            if(k === i) $s.removeAttribute('aria-hidden'); else $s.setAttribute('aria-hidden', 'true');
        });
        this.$dots.querySelectorAll('[data-dot]').forEach((d, k) => {
            d.setAttribute('aria-current', String(k === i));
            d.setAttribute('aria-selected', String(k === i));
        });
        this.place();
        if(scroll) this.scrollTo(true);
        if(this.editing) { this.startEditor(); this.updateEditControls(); }
        if(changed) { xf.dispatch('ride:screen', i); this.hint(); }
    }

    hint({hold = false, index = this.screen} = {}) {
        const slot = this.$dots.closest('[data-rs-dots-slot]');
        const screens = this.screens();
        if(slot) slot.toggleAttribute('data-multi-screen', screens.length >= 2);
        if(!slot || screens.length < 2) return;
        const clamped = Math.max(0, Math.min(index, screens.length - 1));
        const name = slot.querySelector('[data-rs-hint-name]');
        if(name) name.textContent = screens[clamped] ? screenLabel(screens[clamped], clamped) : '';
        this.$dots.querySelectorAll('[data-dot]').forEach((d, k) => {
            d.setAttribute('aria-current', String(k === clamped));
        });
        slot.classList.add('is-showing');
        clearTimeout(this.hintTimer);
        if(!hold) {
            this.hintTimer = setTimeout(() => slot.classList.remove('is-showing'), HINT_MS);
        }
    }

    scrollTo(smooth) {
        const w = this.$track.clientWidth;
        if(!(w > 0)) return;
        const reduce = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
        const useSmooth = smooth && !reduce;
        this.scrolling = true;
        this.$track.scrollTo?.({left: this.screen * w, behavior: useSmooth ? 'smooth' : 'instant'});
        clearTimeout(this.scrollTimer);
        this.scrollTimer = setTimeout(() => this.scrolled(), useSmooth ? 700 : 50);
    }

    scrolled() {
        clearTimeout(this.scrollTimer);
        this.scrolling = false;
        const w = this.$track.clientWidth;
        if(!(w > 0)) return;
        const i = Math.round(this.$track.scrollLeft / w);
        if(i !== this.screen) this.show(i, {scroll: false});
        else this.hint({hold: false, index: this.screen});
    }

    onScroll() {
        if(this.scrolling) return;
        const w = this.$track.clientWidth;
        if(w > 0) {
            const preview = Math.round(this.$track.scrollLeft / w);
            this.hint({hold: true, index: preview});
        }
        clearTimeout(this.settle);
        this.settle = setTimeout(() => this.scrolled(), 120);
    }

    onKey(e) {
        const page = this.closest('.page');
        if(page && !page.classList.contains('active')) return;
        if(this.editing && (e.ctrlKey || e.metaKey) && !typing(e.target)) {
            if(e.key.toLowerCase() === 'z' && !e.shiftKey) {
                e.preventDefault();
                this.undo();
                return;
            }
            if(e.key.toLowerCase() === 'y' || (e.key.toLowerCase() === 'z' && e.shiftKey)) {
                e.preventDefault();
                this.redo();
                return;
            }
        }
        if(e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
        if(e.defaultPrevented || e.altKey || e.ctrlKey || e.metaKey || typing(e.target)) return;
        if(e.composedPath?.().includes(this.$dots) || e.target?.closest?.('.is-editing > [data-tile], [data-le-edge], dialog')) return;
        this.show(this.screen + (e.key === 'ArrowRight' ? 1 : -1));
    }

    onEdgeDown(e) {
        this.edge = null;
        if(e.pointerType !== 'touch' || !e.target.closest('.rs-slot[data-tile="chart"]')) return;
        const r = this.$track.getBoundingClientRect();
        if(e.clientX <= r.left + EDGE || e.clientX >= r.right - EDGE) this.edge = {x: e.clientX};
    }

    onEdgeUp(e) {
        if(!this.edge) return;
        const dx = e.clientX - this.edge.x;
        this.edge = null;
        if(Math.abs(dx) >= SWIPE) this.show(this.screen + (dx > 0 ? -1 : 1));
    }

    renderScreen(i) {
        const $screen = this.$track.querySelector(`[data-screen="${i}"]`);
        const s = this.screens()[i];
        if(!$screen || !s) return;
        for(const el of $screen.querySelectorAll('.rs-slot > :not(.rs-placeholder)')) this.$pool?.append(el);
        const cols = this.columns();
        $screen.innerHTML = s.tiles.length ? s.tiles.map(t => {
            const w = widthFor(t, this.layoutName, 'ride');
            const h = heightFor(t, 'ride');
            const span = Math.min(w, cols);
            const sz = sizeForWidth(w, 'ride');
            return `<div class="rs-slot" data-tile="${t.id}" data-size="${sz}" data-w="${w}" data-h="${h}" style="grid-column: span ${span}; grid-row: span ${h}; --row-span: ${h}">
                ${this.placeholder(t.id)}
            </div>`;
        }).join('') :
            `<p class="rs-empty">${esc(t(this.editing ? 'ride.emptyEditing' : 'ride.emptyScreen'))}</p>`;
        const chart = $screen.querySelector('.rs-slot[data-tile="chart"]');
        if(chart) chart.style.touchAction = 'pan-y';
    }

    placeholder(id) {
        const t = RIDE_BY_ID.get(id);
        return `<div class="tile rs-placeholder" aria-hidden="true"><h2 class="tile__label">${esc(t?.name ?? id)}</h2></div>`;
    }

    place() {
        const order = [this.screen, ...this.screens().map((_, i) => i).filter(i => i !== this.screen)];
        const placed = new Set();
        for(const i of order) {
            for(const slot of this.$track.querySelectorAll(`[data-screen="${i}"] .rs-slot`)) {
                const id = slot.dataset.tile;
                if(placed.has(id)) {
                    if(!slot.querySelector('.rs-placeholder')) slot.innerHTML = this.placeholder(id);
                    continue;
                }
                const el = this.live(id, {create: true});
                if(!el) continue;
                placed.add(id);
                if(el.parentElement !== slot) slot.replaceChildren(el);
            }
        }
        requestAnimationFrame?.(() => this.fit());
    }

    fit() {
        for(const slot of this.$track.querySelectorAll('.rs-slot.is-clipped')) {
            slot.classList.remove('is-clipped');
        }
    }

    columns() {
        const width = this.$track?.clientWidth || window.innerWidth;
        return gridColsFor(width, this.layoutName, 'ride');
    }

    syncCols() {
        const cols = this.columns();
        if(this.$track.style.getPropertyValue('--cols') !== String(cols)) {
            this.$track.style.setProperty('--cols', String(cols));
            const screens = this.screens();
            this.$track.querySelectorAll('.rs-screen').forEach(($s, i) => {
                const tiles = screens[i]?.tiles ?? [];
                for(const slot of $s.querySelectorAll('.rs-slot')) {
                    const t = tiles.find(x => x.id === slot.dataset.tile);
                    if(!t) continue;
                    const w = widthFor(t, this.layoutName, 'ride');
                    slot.style.gridColumn = `span ${Math.min(w, cols)}`;
                }
            });
        }
        this.fit();
    }

    onResize() {
        const name = currentLayout();
        const prevCls = this.cls;
        const nextCls = screenClass(name);
        this.layoutName = name;
        this.syncMoreOpen();
        if(nextCls !== prevCls) {
            if(this.editing && this.draft) {
                // Preserve draft across viewport/orientation changes without cancelling edit mode
                if(!layouts.hasDraft(this.section, nextCls)) {
                    layouts.startDraft(this.section, nextCls, this.draft[this.section][nextCls]);
                } else {
                    this.draft[this.section][nextCls] = layouts.getDraft(this.section, nextCls);
                }
                this.render();
                this.startEditor();
                return;
            }
            this.render();
            return;
        }
        const cols = this.columns();
        this.$track.style.setProperty('--cols', String(cols));
        const screens = this.screens();
        this.$track.querySelectorAll('.rs-screen').forEach(($s, i) => {
            const tiles = screens[i]?.tiles ?? [];
            for(const slot of $s.querySelectorAll('.rs-slot')) {
                const t = tiles.find(x => x.id === slot.dataset.tile);
                if(!t) continue;
                const w = widthFor(t, this.layoutName, 'ride');
                const h = heightFor(t, 'ride');
                slot.dataset.w = String(w);
                slot.dataset.h = String(h);
                slot.dataset.size = sizeForWidth(w, 'ride');
                slot.style.gridColumn = `span ${Math.min(w, cols)}`;
                slot.style.gridRow = `span ${h}`;
                slot.style.setProperty('--row-span', String(h));
            }
        });
        this.fit();
    }

    // --- riding locks editing ---

    onState(s) {
        Object.assign(this.state, s);
        if(this.editing && editLocked(this.state)) this.cancel();
        this.updateButton();
    }

    updateButton() {
        if(!this.$button) return;
        const locked = editLocked(this.state);
        this.$button.disabled = locked;
        this.$button.title = t(locked ? 'ride.editLocked' : this.editing ? 'ride.done' : 'layout.editLayout');
        this.$button.setAttribute('aria-pressed', String(this.editing));
    }

    // --- edit mode ---

    begin() {
        if(this.editing || editLocked(this.state)) return;
        layouts.beginEdit();
        this.draft = layouts.get();
        this.editedClasses = new Set([this.cls]);
        layouts.startDraft(this.section, this.cls, this.draft[this.section][this.cls]);
        this.editing = true;
        this.classList.add('is-editing');
        this.dotsTappable(true);
        this.syncMoreOpen();
        this.$edit.hidden = false;
        this.render();
        this.startEditor();
        this.updateButton();
    }

    startEditor() {
        this.editor?.stop();
        const $screen = this.$track.querySelector(`[data-screen="${this.screen}"]`);
        if(!$screen) return;
        this.editor = new LayoutEditor($screen, {
            list: () => this.screens()[this.screen].tiles,
            sizesOf: id => RIDE_BY_ID.get(id)?.sizes ?? [],
            nameOf: id => RIDE_BY_ID.get(id)?.name ?? id,
            inspectorHost: this.$inspectorHost,
            topBar: () => this.$edit,
            screens: () => this.screens().map((s, idx) => ({index: idx, name: screenLabel(s, idx), current: idx === this.screen})),
            onMoveToScreen: (targetIdx, id) => this.moveToScreen(targetIdx, id),
            grid: {
                maxW: GRID_COLS,
                maxH: MAX_ROW_SPAN,
                boundsOf: id => boundsFor(id, 'ride', this.layoutName),
                widthOf: t => widthFor(t, this.layoutName, 'ride'),
                heightOf: t => heightFor(t, 'ride'),
                sizeForWidth: w => sizeForWidth(w, 'ride'),
            },
            onChange: list => this.changeTiles(list),
            onDragEdge: (side, id) => this.moveToNeighbour(side, id),
            announce: text => { this.$live.textContent = text; },
        });
        this.editor.start();
        this.updateEditControls();
    }

    updateEditControls() {
        if(!this.editing) return;
        const screens = this.screens();
        this.querySelector('[data-rs="add-screen"]').disabled = screens.length >= MAX_SCREENS;
        this.querySelector('[data-rs="remove-screen"]').disabled = screens.length <= 1;
        const leftBtn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-rs="screen-left"]'));
        const rightBtn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-rs="screen-right"]'));
        if(leftBtn) leftBtn.disabled = this.screen <= 0;
        if(rightBtn) rightBtn.disabled = this.screen >= screens.length - 1;
        const undoBtn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-rs="undo"]'));
        const redoBtn = /** @type {HTMLButtonElement | null} */ (this.querySelector('[data-rs="redo"]'));
        if(undoBtn) undoBtn.disabled = !layouts.canUndo(this.section, this.cls);
        if(redoBtn) redoBtn.disabled = !layouts.canRedo(this.section, this.cls);
        if(document.activeElement !== this.$name) this.$name.value = screens[this.screen] ? screenLabel(screens[this.screen], this.screen) : '';
        this.$note.textContent = t('ride.editingClass', {cls: classLabel(this.cls)});
    }

    undo() {
        if(!this.editing) return;
        const prev = layouts.undo(this.section, this.cls);
        if(!prev) return;
        this.draft[this.section][this.cls] = prev;
        this.screen = Math.min(this.screen, prev.screens.length - 1);
        this.render();
        this.startEditor();
        this.say(t('ride.undid'));
    }

    redo() {
        if(!this.editing) return;
        const next = layouts.redo(this.section, this.cls);
        if(!next) return;
        this.draft[this.section][this.cls] = next;
        this.screen = Math.min(this.screen, next.screens.length - 1);
        this.render();
        this.startEditor();
        this.say(t('ride.redid'));
    }

    addScreen() {
        const screens = this.screens();
        if(screens.length >= MAX_SCREENS) return;
        screens.push({id: `screen-${Date.now().toString(36)}-${screens.length + 1}`, name: `Screen ${screens.length + 1}`, tiles: []}); // stored in English; screenLabel() shows it in the rider's language
        this.recordDraft();
        this.render();
        this.show(screens.length - 1);
        this.say(t('layout.added', {name: screenLabel(screens[screens.length - 1], screens.length - 1)}));
    }

    async removeScreen() {
        const screens = this.screens();
        const s = screens[this.screen];
        if(screens.length <= 1 || !s) return;
        if(s.tiles.length) {
            const ok = await confirmAction({
                title: t('ride.removeScreenTitle', {name: screenLabel(s, this.screen)}),
                message: t('ride.removeScreenMsg', {name: screenLabel(s, this.screen)}),
                confirmLabel: t('common.remove'),
                danger: true,
            });
            if(!ok || !this.editing) return;
        }
        screens.splice(this.screen, 1);
        this.screen = Math.min(this.screen, screens.length - 1);
        this.recordDraft();
        this.render();
        this.show(this.screen);
        this.say(t('layout.removed', {name: screenLabel(s, this.screen)}));
    }

    rename(name) {
        const s = this.screens()[this.screen];
        if(!s) return;
        s.name = name.slice(0, 24);
        const dot = this.$dots.querySelector(`[data-dot="${this.screen}"]`);
        if(dot) dot.setAttribute('aria-label', screenLabel(s, this.screen));
        this.$track.querySelector(`[data-screen="${this.screen}"]`)?.setAttribute('aria-label', screenLabel(s, this.screen));
        this.recordDraft();
    }

    moveScreen(from, to) {
        const screens = this.screens();
        if(to < 0 || to >= screens.length || from === to) return;
        const [s] = screens.splice(from, 1);
        screens.splice(to, 0, s);
        this.screen = to;
        this.recordDraft();
        this.render();
        this.show(to);
        this.$dots.querySelector(`[data-dot="${to}"]`)?.focus();
        this.say(t('layout.movedPlace', {name: screenLabel(s, to), n: to + 1}));
    }

    onDotKey(e) {
        const d = e.target.closest('[data-dot]');
        if(!d || (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight')) return;
        e.preventDefault();
        const i = Number(d.dataset.dot), step = e.key === 'ArrowRight' ? 1 : -1;
        if(this.editing && e.shiftKey) { this.moveScreen(i, i + step); return; }
        this.show(i + step);
        this.$dots.querySelector(`[data-dot="${this.screen}"]`)?.focus();
    }

    onDotDown(e) {
        const d = e.target.closest('[data-dot]');
        if(!d || !this.editing || (e.button ?? 0) !== 0) return;
        const drag = {from: Number(d.dataset.dot), x0: e.clientX, moved: false};
        const move = ev => { if(Math.abs(ev.clientX - drag.x0) > 6) drag.moved = true; };
        const cleanup = () => {
            document.removeEventListener('pointermove', move);
            document.removeEventListener('pointerup', up);
            document.removeEventListener('pointercancel', cleanup);
        };
        const up = ev => {
            cleanup();
            if(!drag.moved) return;
            const dots = [...this.$dots.querySelectorAll('[data-dot]')];
            let to = drag.from, best = Infinity;
            dots.forEach((dot, i) => {
                const r = dot.getBoundingClientRect();
                const dist = Math.abs(ev.clientX - (r.left + r.right) / 2);
                if(dist < best) { best = dist; to = i; }
            });
            this.dotDragged = true;
            setTimeout(() => { this.dotDragged = false; }, 0);
            this.moveScreen(drag.from, to);
        };
        document.addEventListener('pointermove', move);
        document.addEventListener('pointerup', up);
        document.addEventListener('pointercancel', cleanup);
    }

    moveToScreen(j, id) {
        const screens = this.screens();
        if(!this.editing || j < 0 || j >= screens.length || j === this.screen) return;
        const here = screens[this.screen].tiles;
        const k = here.findIndex(t => t.id === id);
        if(k < 0) return;
        const [tile] = here.splice(k, 1);
        if(!screens[j].tiles.some(t => t.id === id)) screens[j].tiles.push(tile);
        this.recordDraft();
        this.render();
        this.show(j);
        this.say(t('layout.movedTo', {name: RIDE_BY_ID.get(id)?.name ?? id, screen: screenLabel(screens[j], j)}));
    }

    moveToNeighbour(side, id) {
        this.moveToScreen(this.screen + (side === 'right' ? 1 : -1), id);
    }

    say(text) { this.$live.textContent = text; }

    changeTiles(list) {
        const $screen = this.$track.querySelector(`[data-screen="${this.screen}"]`);
        const top = $screen?.scrollTop ?? 0;
        const pageTop = document.scrollingElement?.scrollTop ?? 0;
        this.draft[this.section][this.cls].screens[this.screen].tiles = list;
        this.recordDraft();
        this.renderScreen(this.screen);
        this.place();
        this.editor?.refresh();
        if($screen) $screen.scrollTop = top;
        if(document.scrollingElement) document.scrollingElement.scrollTop = pageTop;
    }

    end() {
        this.editor?.stop();
        this.editor = null;
        this.editing = false;
        this.draft = null;
        this.classList.remove('is-editing');
        this.dotsTappable(false);
        this.$edit.hidden = true;
        if(this.$tray.open) this.$tray.close();
        this.updateButton();
    }

    done() {
        if(!this.editing) return;
        const toSave = [...(this.editedClasses?.size ? this.editedClasses : [this.cls])].map(cls => [cls, this.draft[this.section][cls]]);
        this.end();
        for(const [cls, val] of toSave) layouts.saveSection(this.section, cls, val);
        layouts.endEdit();
        this.render();
    }

    cancel() {
        if(!this.editing) return;
        for(const cls of this.editedClasses ?? [this.cls]) layouts.discardDraft(this.section, cls);
        this.end();
        layouts.endEdit();
        this.render();
    }

    async reset() {
        if(!this.editing) return;
        const ok = await confirmAction({
            title: t('ride.resetTitle'),
            message: t('ride.resetMsg', {cls: classLabel(this.cls)}),
            confirmLabel: t('ride.reset'),
            danger: true,
        });
        if(!ok || !this.editing) return;
        this.draft[this.section][this.cls] = defaultLayouts()[this.section][this.cls];
        this.screen = 0;
        this.recordDraft();
        this.render();
        this.startEditor();
    }

    onEditClick(e) {
        const b = e.target.closest('[data-rs]');
        if(!b) return;
        ({
            add: () => this.openTray(),
            undo: () => this.undo(),
            redo: () => this.redo(),
            reset: () => this.reset(),
            cancel: () => this.cancel(),
            done: () => this.done(),
            'screen-left': () => this.moveScreen(this.screen, this.screen - 1),
            'screen-right': () => this.moveScreen(this.screen, this.screen + 1),
            'add-screen': () => this.addScreen(),
            'remove-screen': () => this.removeScreen(),
        })[b.dataset.rs]?.();
    }

    openTray() {
        const on = new Set(this.screens()[this.screen].tiles.map(t => t.id));
        const rest = RIDE_TILES.filter(t => !on.has(t.id));
        if(!rest.length) {
            this.$list.innerHTML = `<p class="card__note">${esc(t('ride.allTilesOn'))}</p>`;
        } else {
            const groups = new Map();
            for(const tile of rest) {
                const cat = tile.category ?? t('tile.cat.other');
                if(!groups.has(cat)) groups.set(cat, []);
                groups.get(cat).push(tile);
            }
            this.$list.innerHTML = [...groups.entries()].map(([cat, items]) => `
                <h3 class="rs-tray__cat">${esc(cat)}</h3>
                ${items.map(t => `
                    <button type="button" class="rs-tray__item" data-add="${t.id}">
                        <strong>${esc(t.name)}</strong><span>${esc(t.description)}</span>
                    </button>`).join('')}
            `).join('');
        }
        this.$tray.showModal?.();
    }

    onTrayClick(e) {
        const b = e.target.closest('[data-add]');
        if(!b) return;
        const tile = RIDE_BY_ID.get(b.dataset.add);
        this.changeTiles(editList(this.screens()[this.screen].tiles, {add: {id: tile.id, size: tile.size}}, () => []));
        this.$live.textContent = t('layout.added', {name: tile.name});
        if(this.$tray.open) this.$tray.close();
    }
}

customElements.define('ride-screens', RideScreens);

export { RideScreens, elementId };
