// @ts-check
import { xf, exists, empty, equals, escapeHtml } from '../functions.js';
import { models } from '../models/models.js';
import { intervalsToGraph, courseToGraph, renderInfo } from './workout-graph.js';
import { bindActivate } from './data-views.js';
import { confirmAction } from './confirm.js';
import { t, onLocaleChange } from '../i18n/index.js';

/** @type {Map<string, {workout: any, ftp: number}>} */
const workoutStore = new Map();

/** @type {WeakMap<Element, any>} */
const observedGraphs = new WeakMap();
const sharedResizeObserver = typeof ResizeObserver === 'function'
    ? new ResizeObserver(entries => {
        for(const entry of entries) {
            const item = observedGraphs.get(entry.target);
            if(item) item.onWindowResize();
        }
    })
    : null;

const radioOff = `
        <svg class="radio radio-off">
            <use href="#icon-radio_button_unchecked">
        </svg>`;

const radioOn = `
        <svg class="radio radio-on">
            <use href="#icon-radio_button_checked">
        </svg>`;

const options = `
        <svg class="workout--options-btn control--btn--icon">
            <use href="#icon-more_vert">
        </svg>`;

/** A route (a course from a .gpx, .tcx or .fit file): points to follow, no intervals. */

// a built-in workout category (stored in English) in the rider's language; others as written
const CATEGORY_KEY = {'Recovery': 'ride.zoneRecovery', 'Endurance': 'ride.zoneEndurance', 'Tempo': 'ride.zoneTempo',
    'Sweet Spot': 'ride.zoneSweetSpot', 'Threshold': 'ride.zoneThreshold', 'Anaerobic': 'ride.zoneAnaerobic',
    'Sprint': 'wcat.sprint', 'Strength': 'wcat.strength', 'Over-Unders': 'wcat.overUnders', 'Custom': 'wcat.custom', 'Imported': 'wcat.imported'};
const categoryLabel = c => (CATEGORY_KEY[c] ? t(CATEGORY_KEY[c]) : c ?? '');

function isRoute(workout) {
    return exists(workout?.points) && !exists(workout?.intervals);
}

function workoutTemplate(workout) {
    let duration = '';
    if(workout.meta.duration) {
        duration = `${Math.round(workout.meta.duration / 60)} min`;
    }
    if(workout.meta.distance) {
        duration = `${(workout.meta.distance / 1000).toFixed(2)} km`;
    }
    const id = escapeHtml(workout.id);
    const isFree = models.workout.isFreeRide(workout);
    const name = escapeHtml(isFree ? t('ride.freeRide') : workout.meta.name);
    const category = escapeHtml(isFree ? t('ride.freeRide') : categoryLabel(workout.meta.category));
    const description = escapeHtml(isFree ? t('wl.freeRideDesc') : workout.meta.description);
    const selected = Boolean(workout.selected);
    const hasGraph = !isFree && (exists(workout.intervals) || exists(workout.points));
    const optionsBtn = isFree
        ? ''
        : `<button type="button" class="workout--options" aria-label="${escapeHtml(t('workouts.optionsFor', {name: workout.meta.name}))}" aria-expanded="false">${options}</button>`;
    const fullInfo = hasGraph || description
        ? `<div class="workout--full-info">
               ${hasGraph ? `<div class="workout-list--graph-cont">${workout.graph ?? ''}</div>` : ''}
               ${description ? `<div class="workout--description">${description}</div>` : ''}
           </div>`
        : '';
    return `<workout-item class='workout cf${isFree ? ' workout--free' : ''}' id="${id}" metric="ftp">
                <div class="workout--info">
                    <div class="workout--short-info">
                        <div class="workout--summary" role="button" tabindex="0" aria-expanded="false">
                            <div class="workout--name">${name}</div>
                            <div class="workout--type">${category}</div>
                            <div class="workout--duration">${duration}</div>
                            <button type="button" class="workout--select" id="btn${id}" aria-label="${escapeHtml(t('workouts.selectWorkout', {name: workout.meta.name}))}" aria-pressed="${selected}">${selected ? radioOn : radioOff}
                            </button>
                            ${optionsBtn}
                        </div>
                    </div>
                    ${fullInfo}
                </div>
                ${isFree ? '' : `<div class="workout--actions">
                    <button type="button" class="workout--remove" aria-label="${escapeHtml(t('workouts.deleteWorkout', {name: workout.meta.name}))}">${escapeHtml(t('common.delete'))}</button>
                </div>`}
            </workout-item>`;
}

class WorkoutList extends HTMLElement {
    constructor() {
        super();
        this.state = [];
        this.ftp = 0;
        this.items = [];
        this.postInit();
        this.workout = {};
        this.query = '';
        this.category = 'all';
        this.durationBand = 'all';
        this.kind = 'workouts';
    }
    postInit() { return; }
    connectedCallback() {
        this.abortController = new AbortController();
        this.signal = { signal: this.abortController.signal };
        this.ensureShell();

        xf.sub(`db:workouts`, this.onWorkouts.bind(this), this.signal);
        xf.sub('db:workout',  this.onWorkout.bind(this), this.signal);
        xf.sub(`db:ftp`,      this.onFTP.bind(this), this.signal);
        // #workouts/routes opens the Library on its routes
        window.addEventListener('workouts:kind', e => this.setKind(/** @type {CustomEvent} */ (e).detail), this.signal);
        // back on workouts once the rider leaves the Library, as its address is
        xf.sub('db:page', p => { if(p !== 'workouts' && this.kind !== 'workouts') this.setKind('workouts'); }, this.signal);
        this._offLocale = onLocaleChange(() => this.applyLocale());
    }
    disconnectedCallback() {
        this.abortController.abort();
        this._offLocale?.();
        this._offLocale = null;
    }
    applyLocale() {
        const kind = this.querySelector('.workouts__kind');
        if(kind) {
            kind.setAttribute('aria-label', t('workouts.kindAria'));
            for(const b of kind.querySelectorAll('[data-kind]')) b.textContent = t(b.getAttribute('data-kind') === 'routes' ? 'workouts.routes' : 'workouts.workouts');
        }
        const search = this.querySelector('.workouts__search');
        if(search) {
            search.setAttribute('placeholder', t('workouts.searchPlaceholder'));
            search.setAttribute('aria-label', t('workouts.searchAria'));
        }
        const cat = /** @type {HTMLSelectElement | null} */ (this.querySelector('.workouts__cat'));
        if(cat) {
            cat.setAttribute('aria-label', t('workouts.filterCategoryAria'));
            const allOpt = cat.querySelector('option[value="all"]');
            if(allOpt) allOpt.textContent = t('workouts.allCategories');
        }
        const dur = /** @type {HTMLSelectElement | null} */ (this.querySelector('.workouts__dur'));
        if(dur) {
            dur.setAttribute('aria-label', t('workouts.filterDurationAria'));
            const map = {all: 'workouts.anyDuration', short: 'workouts.durShort', medium: 'workouts.durMedium', long: 'workouts.durLong'};
            for(const [val, key] of Object.entries(map)) {
                const o = dur.querySelector(`option[value="${val}"]`);
                if(o) o.textContent = t(key);
            }
        }
    }
    ensureShell() {
        if(this.$items) return;
        this.innerHTML = `
            <div class="workouts__filters">
                <div class="segmented workouts__kind" role="group" aria-label="${escapeHtml(t('workouts.kindAria'))}">
                    <button type="button" class="segmented__opt" data-kind="workouts" aria-pressed="true">${escapeHtml(t('workouts.workouts'))}</button>
                    <button type="button" class="segmented__opt" data-kind="routes" aria-pressed="false">${escapeHtml(t('workouts.routes'))}</button>
                </div>
                <input type="search" class="input workouts__search" placeholder="${escapeHtml(t('workouts.searchPlaceholder'))}" aria-label="${escapeHtml(t('workouts.searchAria'))}">
                <select class="input workouts__cat" aria-label="${escapeHtml(t('workouts.filterCategoryAria'))}">
                    <option value="all">${escapeHtml(t('workouts.allCategories'))}</option>
                </select>
                <select class="input workouts__dur" aria-label="${escapeHtml(t('workouts.filterDurationAria'))}">
                    <option value="all">${escapeHtml(t('workouts.anyDuration'))}</option>
                    <option value="short">${escapeHtml(t('workouts.durShort'))}</option>
                    <option value="medium">${escapeHtml(t('workouts.durMedium'))}</option>
                    <option value="long">${escapeHtml(t('workouts.durLong'))}</option>
                </select>
            </div>
            <div class="workouts__items"></div>`;
        this.$search = /** @type {HTMLInputElement} */ (this.querySelector('.workouts__search'));
        this.$cat = /** @type {HTMLSelectElement} */ (this.querySelector('.workouts__cat'));
        this.$dur = /** @type {HTMLSelectElement} */ (this.querySelector('.workouts__dur'));
        this.$items = /** @type {HTMLElement} */ (this.querySelector('.workouts__items'));

        this.$search.addEventListener('input', () => { this.query = this.$search.value.trim().toLowerCase(); this.renderItems(); }, this.signal);
        this.$cat.addEventListener('change', () => { this.category = this.$cat.value; this.renderItems(); }, this.signal);
        this.$dur.addEventListener('change', () => { this.durationBand = this.$dur.value; this.renderItems(); }, this.signal);
        this.querySelector('.workouts__kind')?.addEventListener('click', e => {
            const b = /** @type {Element} */ (e.target).closest('[data-kind]');
            if(!b) return;
            this.setKind(b.getAttribute('data-kind'));
            // the address follows, so Back and a reload keep the choice
            if(typeof location !== 'undefined' && /^#workouts(\/routes)?$/i.test(location.hash)) {
                try { history.replaceState({page: 'workouts'}, '', this.kind === 'routes' ? '#workouts/routes' : '#workouts'); } catch(_) {}
            }
        }, this.signal);
    }

    /** Show workouts or routes. @param {string} kind */
    setKind(kind) {
        this.kind = kind === 'routes' ? 'routes' : 'workouts';
        for(const b of this.querySelectorAll('.workouts__kind [data-kind]')) b.setAttribute('aria-pressed', String(b.getAttribute('data-kind') === this.kind));
        this.renderItems();
    }
    getWidth() {
        return window.innerWidth;
    }
    onWorkout(value) {
        this.workout = value;
    }
    onFTP(value) {
        if(!equals(value, this.ftp)) {
            this.ftp = value;
            if(!empty(this.state)) {
                this.render();
            }
        }
    }
    onWorkouts(value) {
        this.state = value;
        this.render();
    }
    getViewPort() {
        const $el = document.querySelector('#workouts-page');
        const fontSize = $el ? (parseInt(window.getComputedStyle($el).getPropertyValue('font-size')) || 16) : 16;
        const em = 8;

        const width = this.getWidth();
        const height = fontSize * em;
        const aspectRatio = width / height;

        return {
            height,
            width,
            aspectRatio,
        };
    }
    syncCategories() {
        if(!this.$cat) return;
        const cats = [...new Set((this.state ?? [])
            .filter(w => !models.workout.isFreeRide(w))
            .map(w => String(w?.meta?.category ?? '').trim())
            .filter(Boolean))];
        const prev = this.category;
        this.$cat.innerHTML = `<option value="all">${escapeHtml(t('workouts.allCategories'))}</option>${cats.map(c =>
            `<option value="${escapeHtml(c)}">${escapeHtml(categoryLabel(c))}</option>`).join('')}`;
        this.category = cats.includes(prev) ? prev : 'all';
        this.$cat.value = this.category;
    }
    filteredState() {
        return (this.state ?? []).filter(w => {
            if((this.kind === 'routes') !== isRoute(w)) return false;
            if(models.workout.isFreeRide(w) && !this.query && this.category === 'all' && this.durationBand === 'all') return true;
            if(this.query) {
                const hay = `${w?.meta?.name ?? ''} ${w?.meta?.category ?? ''} ${w?.meta?.description ?? ''}`.toLowerCase();
                if(!hay.includes(this.query)) return false;
            }
            if(this.category !== 'all' && String(w?.meta?.category ?? '').trim() !== this.category) return false;
            if(this.durationBand !== 'all') {
                const mins = (Number(w?.meta?.duration) || 0) / 60;
                if(!mins) return false;
                if(this.durationBand === 'short' && mins > 45) return false;
                if(this.durationBand === 'medium' && (mins <= 45 || mins > 75)) return false;
                if(this.durationBand === 'long' && mins <= 75) return false;
            }
            return true;
        });
    }
    stateToHtml(state, ftp, selectedWorkout) {
        const viewPort = this.getViewPort();

        return state.reduce((acc, workout) => {
            const selected = equals(workout.id, selectedWorkout?.id);
            workoutStore.set(workout.id, {workout, ftp});
            let graph = '';
            if(selected && !models.workout.isFreeRide(workout)) {
                graph = exists(workout.intervals)
                    ? intervalsToGraph(workout, ftp, viewPort)
                    : courseToGraph(workout, viewPort);
            }
            workout = Object.assign(workout, {graph, selected});
            return acc + workoutTemplate(workout);
        }, '');
    }
    renderItems() {
        this.ensureShell();
        const list = this.filteredState();
        this.$items.innerHTML = list.length
            ? this.stateToHtml(list, this.ftp, this.workout)
            : `<p class="card__note workouts__empty">${this.kind === 'routes' && !(this.state ?? []).some(isRoute) ? escapeHtml(t('workouts.noRoutes')) : escapeHtml(t('wl.noMatch'))}</p>`;
    }
    render() {
        this.ensureShell();
        this.syncCategories();
        this.renderItems();
    }
}



class WorkoutListItem extends HTMLElement {
    constructor() {
        super();
        this.state = '';
        this.isExpanded = false;
        this.isSelected = false;
        this.optionsActive = false;
    }
    connectedCallback() {
        const self = this;
        this.infoCont = this.querySelector('.workout--info');
        this.summary = this.querySelector('.workout--summary');
        /** @type {HTMLElement} */
        this.description = this.querySelector('.workout--full-info');
        this.selectBtn = this.querySelector('.workout--select');
        this.optionsBtn = this.querySelector('.workout--options');
        this.removeBtn = this.querySelector('.workout--remove');
        this.indicator = this.selectBtn;
        this.id = this.getAttribute('id');

        this.abortController = new AbortController();
        this.signal = { signal: self.abortController.signal };

        this.dom = {};
        this.dom.cont = this.querySelector('.workout-list--graph-cont');
        this.dom.info = this.querySelector('.graph--info--cont');
        this._graphRendered = Boolean(this.dom.cont && this.dom.cont.innerHTML.trim());
        this.viewPort = this.getViewPort();

        xf.sub('db:workout', this.onWorkout.bind(this), this.signal);
        if(this.description) bindActivate(this.summary, this.toggleExpand.bind(this), this.signal);
        if(this.optionsBtn) bindActivate(this.optionsBtn, this.toggleOptions.bind(this), this.signal);
        if(this.selectBtn) bindActivate(this.selectBtn, this.onRadio.bind(this), this.signal);
        if(this.removeBtn) bindActivate(this.removeBtn, this.onRemove.bind(this), this.signal);

        this.addEventListener('mouseover', this.onHover.bind(this), this.signal);
        this.addEventListener('mouseout', this.onMouseOut.bind(this), this.signal);
        this.dom.cont?.addEventListener('click', this.onTap.bind(this), this.signal);
        document.addEventListener('pointerdown', (e) => {
            if(this.dom?.info && e.target instanceof Node && !this.contains(e.target)) {
                this.dom.info.style.display = 'none';
                this._tappedBar = null;
            }
        }, this.signal);
    }
    disconnectedCallback() {
        if(sharedResizeObserver && this.dom?.cont) {
            sharedResizeObserver.unobserve(this.dom.cont);
        }
        this.abortController.abort();
    }
    ensureGraph() {
        if(this._graphRendered || !this.dom?.cont) return;
        const entry = workoutStore.get(this.id);
        if(!entry) return;
        const {workout, ftp} = entry;
        const rect = this.dom.cont.getBoundingClientRect();
        const width = rect.width || window.innerWidth || 320;
        const height = rect.height || 128;
        const viewPort = {width, height, aspectRatio: width / height};
        this.dom.cont.innerHTML = exists(workout.intervals)
            ? intervalsToGraph(workout, ftp, viewPort)
            : courseToGraph(workout, viewPort);
        this.dom.info = this.querySelector('.graph--info--cont');
        this._graphRendered = true;
    }
    toggleExpand(e) {
        if(!this.description) return;
        if(e?.target instanceof Element && e.target.closest('.workout--options, .workout--select')) {
            return;
        }
        if(this.isExpanded) {
            this.collapse();
        } else {
            this.expand();
        }
    }
    expand() {
        if(!this.description) return;
        this.description.style.display = 'block';
        this.isExpanded = true;
        this.summary?.setAttribute('aria-expanded', 'true');
        this.ensureGraph();
        if(sharedResizeObserver && this.dom?.cont) {
            observedGraphs.set(this.dom.cont, this);
            sharedResizeObserver.observe(this.dom.cont);
        }
    }
    collapse() {
        if(this.description) this.description.style.display = 'none';
        this.isExpanded = false;
        this.summary?.setAttribute('aria-expanded', 'false');
        if(sharedResizeObserver && this.dom?.cont) {
            sharedResizeObserver.unobserve(this.dom.cont);
        }
    }
    toggleSelect(id) {
        if(equals(this.id, id)) {
            if(!this.isSelected) {
                this.select();
                this.expand();
            }
        } else {
            this.diselect();
        }
    }
    select() {
        this.indicator.innerHTML = radioOn;
        this.indicator.setAttribute('aria-pressed', 'true');
        this.isSelected = true;
    }
    diselect() {
        this.indicator.innerHTML = radioOff;
        this.indicator.setAttribute('aria-pressed', 'false');
        this.isSelected = false;
    }
    toggleOptions(e) {
        e?.stopPropagation?.();
        if(this.optionsActive) {
            this.hideOptions();
        } else {
            this.showOptions();
        }
    }
    showOptions() {
        this.infoCont.classList.remove('options-hide');
        this.infoCont.classList.add('options-show');
        this.optionsActive = true;
        this.optionsBtn?.setAttribute('aria-expanded', 'true');
    }
    hideOptions() {
        this.infoCont.classList.remove('options-show');
        this.infoCont.classList.add('options-hide');
        this.optionsActive = false;
        this.optionsBtn?.setAttribute('aria-expanded', 'false');
    }
    onWorkout(workout) {
        this.workout = workout;
        this.toggleSelect(workout.id);
    }
    onRadio(e) {
        e.stopPropagation();
        xf.dispatch('ui:workout:select', this.id);
    }
    async onRemove(e) {
        const ok = await confirmAction({
            title: t('wl.deleteTitle'),
            message: t('wl.deleteMessage'),
            confirmLabel: t('common.delete'),
            danger: true,
        });
        if(!ok) return;
        xf.dispatch('ui:workout:remove', this.id);
    }
    onUpdate(value) {
        if(!equals(value, this.state)) {
            this.state = value;
            this.render();
        }
    }
    showBarInfo(target) {
        if(!exists(target) || !this.dom?.info) return;
        const power        = target.getAttribute('power');
        const cadence      = target.getAttribute('cadence');
        const slope        = target.getAttribute('slope');
        const duration     = target.getAttribute('duration');
        const distance     = target.getAttribute('distance');
        const intervalRect = target.getBoundingClientRect();
        this.viewPort      = this.getViewPort();

        this.renderInfo({
            power,
            cadence,
            slope,
            duration,
            distance,
            intervalRect,
            contRect: this.viewPort,
            dom: this.dom,
        });
    }
    onHover(e) {
        const target = this.querySelector('.graph--bar:hover');
        if(exists(target)) this.showBarInfo(target);
    }
    onTap(e) {
        if(!(e.target instanceof Element)) return;
        const target = e.target.closest('.graph--bar');
        if(!target) {
            if(this.dom?.info) this.dom.info.style.display = 'none';
            this._tappedBar = null;
            return;
        }
        if(this._tappedBar === target && this.dom?.info?.style.display === 'block') {
            this.dom.info.style.display = 'none';
            this._tappedBar = null;
            return;
        }
        this._tappedBar = target;
        this.showBarInfo(target);
    }
    onMouseOut(e) {
        if(this._tappedBar) return;
        if(this.dom?.info) this.dom.info.style.display = 'none';
    }
    getViewPort() {
        if(!this.dom?.cont) {
            return {width: 0, height: 0, left: 0, aspectRatio: 1};
        }
        const rect = this.dom.cont.getBoundingClientRect();
        return {
            width: rect.width,
            height: rect.height,
            left: rect.left,
            aspectRatio: rect.height ? rect.width / rect.height : 1,
        };
    }
    onWindowResize(e) {
        this.viewPort = this.getViewPort();
    }
    render() {}
    renderInfo(args = {}) {
        renderInfo(args);
    }
}

customElements.define('workout-list', WorkoutList);
customElements.define('workout-item', WorkoutListItem);

export {
    radioOff,
    radioOn,
    options,
    workoutTemplate,
};

