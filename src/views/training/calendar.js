//
// <training-calendar>: rides and plan entries per day. A week list on a
// phone, a month grid from 600 px. Tapping a day dispatches 'day-open'
// (bubbles) with {day}; the page opens the day dialog.
//
// data = {today, summaries, plan}; attribute `layout` overrides the
// screen-size check (tests).
//
// A Year mode shows one year as a heatmap (a cell per day, shaded by TSS);
// the title opens a picker of every year with activities, month by month.
// Swipe or PageUp/PageDown/arrows step prev/next. The mode is kept per device.
//

import './calendar.css';
import { addDays, weekStart, monthStart, dayToDate } from '../../training/dates.js';
import { LocalStorageItem } from '../../storage/local-storage.js';
import { planStatus, plannedTss, isGoalEvent } from '../../training/plan.js';
import { goalEventsFromPlan, eventTypeLabel, phaseForWeek } from '../../training/season.js';
import { currentLayout, isPhone } from '../layout.js';
import { esc, fmtDuration, fmtHours, fmtDay, fmtMonth, fmtTss, sportLabelFor, loadTag, loadTitle } from './format.js';
import { familyOf, subSportName } from '../../training/sports.js';
import { t, onLocaleChange, getLocale, dateLocale } from '../../i18n/index.js';

// Monday to Sunday, short, in the rider's language (2024-01-01 was a Monday)
const weekdays = () => Array.from({length: 7}, (_, i) =>
    new Date(Date.UTC(2024, 0, 1 + i)).toLocaleDateString(dateLocale() ?? 'en-GB', {weekday: 'short', timeZone: 'UTC'}));

// 'days': the week list (phone) or month grid; 'year': the heatmap
const MODES = ['days', 'year'];
const modeItem = () => LocalStorageItem({key: 'calendar:mode', fallback: 'days', isValid: v => MODES.includes(v)});
function savedMode() {
    try { const m = modeItem().get(); return MODES.includes(m) ? m : 'days'; } catch(e) { return 'days'; }
}

const SWIPE_PX = 50;
const KEY_DIRS = {PageUp: 'prev', ArrowLeft: 'prev', PageDown: 'next', ArrowRight: 'next'};
// a day's TSS -> intensity step 0..4 (any activity is at least 1)
const DAY_STEPS = [50, 100, 150];
const dayLevel = (n, tss) => !n ? 0 : 1 + DAY_STEPS.filter(x => tss >= x).length;
const legendTitles = ['0', '1–49', '50–99', '100–149', '150+'];

// only well-formed days count (they end up in ids and attributes)
const DAY_RE = /^\d{4}-\d\d-\d\d$/;

const acts = n => t(n === 1 ? 'calendar.activity' : 'calendar.activities', {n});
const num = x => Math.round(x).toLocaleString(dateLocale() ?? 'en-GB');

// once per data set: activities by day, TSS per day/month/year, planned
// days and the years that have anything (newest first, this year included)
function indexOf(data) {
    const byDay = new Map(), dayTss = new Map(), byMonth = new Map(), byYear = new Map();
    const planDays = new Set(), years = new Set([data.today.slice(0, 4)]);
    for(const s of data.summaries ?? []) {
        if(!DAY_RE.test(s?.day)) continue;
        const list = byDay.get(s.day);
        if(list) list.push(s); else byDay.set(s.day, [s]);
        const tss = Number.isFinite(s.tss) ? s.tss : 0;
        dayTss.set(s.day, (dayTss.get(s.day) ?? 0) + tss);
        const m = byMonth.get(s.day.slice(0, 7)) ?? {n: 0, tss: 0};
        m.n++; m.tss += tss;
        byMonth.set(s.day.slice(0, 7), m);
        const y = byYear.get(s.day.slice(0, 4)) ?? {n: 0, tss: 0, duration: 0};
        y.n++; y.tss += tss; y.duration += Number.isFinite(s.duration) ? s.duration : 0;
        byYear.set(s.day.slice(0, 4), y);
        years.add(s.day.slice(0, 4));
    }
    for(const e of data.plan ?? []) {
        if(e.deleted || !DAY_RE.test(e.day)) continue;
        planDays.add(e.day);
        years.add(e.day.slice(0, 4));
    }
    return {byDay, dayTss, byMonth, byYear, planDays, years: [...years].sort().reverse()};
}

class TrainingCalendar extends HTMLElement {
    connectedCallback() {
        // connected again when the rider moves the card (Edit layout): keep
        // the month in view, and the click handler is added once
        this.anchor ??= this._data?.today ?? null;
        this.mode ??= savedMode();
        // focusable from code (and by clicking it), so keys work after a re-render
        if(!this.hasAttribute('tabindex')) this.tabIndex = -1;
        if(!this.clicks) {
            this.clicks = true;
            this.addEventListener('click', e => {
                const nav = e.target.closest('[data-nav]');
                if(nav) return this.navigate(nav.dataset.nav);
                const mode = e.target.closest('[data-mode]');
                if(mode) return this.setMode(mode.dataset.mode);
                if(e.target.closest('[data-jump-open]')) return this.openPicker();
                const month = e.target.closest('[data-month]');
                if(month) return this.jump(month.dataset.month);
                const yday = e.target.closest('.cal-yday');
                if(yday) {
                    this.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day: yday.dataset.day}}));
                    return;
                }
                const addGoal = e.target.closest('[data-add-goal]');
                if(addGoal && this._data) {
                    const target = this.anchor && this.anchor >= this._data.today ? this.anchor : this._data.today;
                    this.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day: target, goal: true}}));
                    return;
                }
                const open = e.target.closest('.cal-open');
                if(open) this.dispatchEvent(new CustomEvent('day-open', {bubbles: true, detail: {day: open.closest('.cal-day').dataset.day}}));
            });
            // a horizontal swipe on the body steps; vertical moves scroll the
            // page, and the year heatmap scrolls sideways itself
            this.addEventListener('touchstart', e => {
                const p = e.touches?.[0];
                this.swipe = p && e.touches.length === 1 && !e.target.closest?.('.cal-bar, .cal-year-scroll') ?
                    {x: p.clientX, y: p.clientY} : null;
            }, {passive: true});
            this.addEventListener('touchcancel', () => { this.swipe = null; }, {passive: true});
            this.addEventListener('touchend', e => {
                const s = this.swipe, p = e.changedTouches?.[0];
                this.swipe = null;
                if(!s || !p || !this._data) return;
                const dx = p.clientX - s.x, dy = p.clientY - s.y;
                if(Math.abs(dx) >= SWIPE_PX && Math.abs(dx) > 2 * Math.abs(dy)) this.navigate(dx < 0 ? 'next' : 'prev');
            }, {passive: true});
            this.addEventListener('keydown', e => {
                const dir = KEY_DIRS[e.key];
                if(!dir || !this._data || e.defaultPrevented || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return;
                if(e.target.closest?.('input, textarea, select, [contenteditable]:not([contenteditable="false"])')) return;
                e.preventDefault();
                this.navigate(dir);
            });
        }
        this.onResize = () => { if(this.week() !== this.lastWeek) this.render(); };
        window.addEventListener('resize', this.onResize);
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        window.removeEventListener('resize', this.onResize);
        if(this._unsubLocale) { this._unsubLocale(); this._unsubLocale = null; }
        this.picker?.remove();
        this.picker = null;
    }

    set data(d) {
        this._data = d;
        if(!this.anchor) this.anchor = d.today;
        this.render();
    }

    get data() { return this._data; }

    week() {
        const forced = this.getAttribute('layout');
        return forced ? isPhone(forced) : isPhone(currentLayout());
    }

    idx() {
        if(this._idx?.data !== this._data) this._idx = {data: this._data, ...indexOf(this._data)};
        return this._idx;
    }

    // re-render; focus that was inside goes back to the same control (or the calendar)
    renderKeepingFocus() {
        const active = /** @type {HTMLElement | null} */ (document.activeElement);
        const inside = active && active !== document.body && this.contains(active);
        const sel = !inside ? null :
              active.dataset?.nav ? `[data-nav="${active.dataset.nav}"]` :
              active.dataset?.mode ? `[data-mode="${active.dataset.mode}"]` :
              active.hasAttribute?.('data-jump-open') ? '[data-jump-open]' : null;
        this.render();
        if(inside) (/** @type {HTMLElement | null} */ (sel && this.querySelector(sel)) ?? this).focus();
    }

    setMode(mode) {
        if(!MODES.includes(mode)) return;
        this.mode = mode;
        try { modeItem().set(mode); } catch(e) {}
        this.renderKeepingFocus();
    }

    // show a month ('YYYY-MM'): the month grid, or its first week that is
    // mostly in it (a 1st on Friday to Sunday: the Monday after)
    jump(month) {
        const first = `${month}-01`, dow = dayToDate(first).getDay();
        this.anchor = this.week() && (dow === 0 || dow >= 5) ? addDays(first, dow === 0 ? 1 : 8 - dow) : first;
        if(this.mode !== 'days') this.setMode('days');
        else this.renderKeepingFocus();
    }

    openPicker() {
        if(!this._data) return;
        const {byMonth, years} = this.idx();
        const months = y => Array.from({length: 12}, (_, i) => `${y}-${String(i + 1).padStart(2, '0')}`);
        let max = 1;
        for(const y of years) for(const m of months(y)) max = Math.max(max, byMonth.get(m)?.tss ?? 0);
        const current = this.anchor.slice(0, 7);
        let dlg = this.picker;
        if(!dlg) {
            dlg = this.picker = document.createElement('dialog');
            dlg.className = 'dialog cal-picker';
            dlg.setAttribute('aria-labelledby', 'cal-picker-title');
            const close = () => {
                if(!dlg.open) return;
                if(typeof dlg.close === 'function') dlg.close();
                else dlg.open = false;
            };
            dlg.addEventListener('click', e => {
                const pick = e.target.closest('[data-jump]');
                if(pick) { close(); this.jump(pick.dataset.jump); this.querySelector('[data-jump-open]')?.focus(); return; }
                if(e.target.closest('[data-close]')) return close();
                // the backdrop, not the dialog's own padding
                const r = dlg.getBoundingClientRect?.();
                if(e.target === dlg && (!r || !r.width || e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom)) close();
            });
            dlg.addEventListener('keydown', e => {
                if(e.key === 'Escape') { e.preventDefault(); close(); }
            });
            dlg.addEventListener('cancel', e => { e.preventDefault(); close(); });
            document.body.append(dlg);
        }
        dlg.innerHTML = `
            <div class="cal-picker__head">
                <h2 id="cal-picker-title" class="card__title">${esc(t('calendar.jump'))}</h2>
                <button type="button" class="btn btn--icon" data-close aria-label="${esc(t('common.close'))}">×</button>
            </div>
            ${years.map(y => `
            <section class="cal-picker__year" aria-labelledby="cal-picker-${y}">
                <h3 id="cal-picker-${y}" class="cal-picker__ytitle">${y}</h3>
                <ol class="cal-picker__months list-reset">
                    ${months(y).map(m => {
                        const st = byMonth.get(m) ?? {n: 0, tss: 0};
                        const lvl = st.n ? Math.max(1, Math.ceil(4 * st.tss / max)) : 0;
                        const label = st.n ? t('calendar.stats', {label: fmtMonth(`${m}-01`), acts: acts(st.n), tss: num(st.tss)}) : fmtMonth(`${m}-01`);
                        return `<li><button type="button" class="cal-pm cal-lvl-${lvl}" data-jump="${m}"${m === current ? ' aria-current="date"' : ''} aria-label="${esc(label)}" title="${esc(label)}">
                            <span class="cal-pm__name">${esc(fmtDay(`${m}-01`, {month: 'short'}))}</span>
                            <span class="cal-pm__n">${st.n ? esc(acts(st.n)) : '–'}</span>
                            ${st.n ? `<span class="cal-pm__tss">${esc(num(st.tss))} TSS</span>` : ''}
                        </button></li>`;
                    }).join('')}
                </ol>
            </section>`).join('')}`;
        if(typeof dlg.showModal === 'function' && !dlg.open) dlg.showModal();
        else dlg.open = true;
        /** @type {HTMLElement | null} */ (dlg.querySelector('[aria-current]') ?? dlg.querySelector('[data-jump]'))?.focus?.();
    }

    yearHtml(today) {
        const {byDay, dayTss, byYear, planDays} = this.idx();
        const year = this.anchor.slice(0, 4);
        const first = weekStart(`${year}-01-01`), last = `${year}-12-31`;
        const cells = [];
        // ~370 cells: one formatter, not toLocaleDateString per cell
        const dayFmt = new Intl.DateTimeFormat(dateLocale(), {weekday: 'short', day: 'numeric', month: 'long'});
        for(let i = 0, d = first; d <= last; i++, d = addDays(first, i)) {
            if(d.slice(0, 4) !== year) continue;
            const col = Math.floor(i / 7) + 1, row = i % 7 + 2;
            if(d.slice(8) === '01') {
                cells.push(`<button type="button" class="cal-ymonth" data-month="${d.slice(0, 7)}" style="grid-column: ${col} / span 4; grid-row: 1" aria-label="${esc(fmtMonth(d))}">${esc(fmtDay(d, {month: 'short'}))}</button>`);
            }
            const n = byDay.get(d)?.length ?? 0, tss = dayTss.get(d) ?? 0;
            const plan = planDays.has(d);
            const dayName = dayFmt.format(dayToDate(d));
            const label = [
                n ? t('calendar.stats', {label: dayName, acts: acts(n), tss: num(tss)}) : dayName,
                plan ? t('calendar.hasPlan') : '',
            ].filter(Boolean).join(' · ');
            cells.push(`<button type="button" class="cal-yday cal-lvl-${dayLevel(n, tss)}${plan ? ' has-plan' : ''}${d === today ? ' is-today' : ''}" data-day="${d}" tabindex="-1" style="grid-column: ${col}; grid-row: ${row}" aria-label="${esc(label)}" title="${esc(label)}"></button>`);
        }
        const totals = byYear.get(year);
        return {
            totals: t('calendar.yearTotals', {acts: acts(totals?.n ?? 0), hours: fmtHours((totals?.duration ?? 0) / 3600), tss: num(totals?.tss ?? 0)}),
            html: `
            <div class="cal-year-scroll">
                <div class="cal-year">${cells.join('')}</div>
            </div>
            <div class="cal-legend" aria-hidden="true">
                <span>${esc(t('calendar.less'))}</span>
                ${legendTitles.map((x, i) => `<span class="cal-ykey cal-lvl-${i}" title="${x} TSS"></span>`).join('')}
                <span>${esc(t('calendar.more'))}</span>
                <span class="cal-ykey has-plan"></span>
                <span>${esc(t('calendar.hasPlan'))}</span>
            </div>`,
        };
    }

    // after a render in Year mode: the anchor's month in view
    scrollYear() {
        const scroller = /** @type {HTMLElement | null} */ (this.querySelector('.cal-year-scroll'));
        const label = /** @type {HTMLElement | null} */ (this.querySelector(`.cal-ymonth[data-month="${this.anchor.slice(0, 7)}"]`));
        if(!scroller || !label || scroller.scrollWidth <= scroller.clientWidth) return;
        scroller.scrollLeft = Math.max(0, label.offsetLeft - (scroller.clientWidth - label.offsetWidth) / 2);
    }

    navigate(dir) {
        const {today} = this._data;
        if(dir === 'today') this.anchor = today;
        else if(this.mode === 'year') this.anchor = `${Number(this.anchor.slice(0, 4)) + (dir === 'next' ? 1 : -1)}-${this.anchor.slice(5, 7)}-01`;
        else if(this.week()) this.anchor = addDays(this.anchor, dir === 'next' ? 7 : -7);
        else {
            const m = dayToDate(monthStart(this.anchor));
            m.setMonth(m.getMonth() + (dir === 'next' ? 1 : -1));
            this.anchor = monthStart(`${m.getFullYear()}-${String(m.getMonth() + 1).padStart(2, '0')}-01`);
        }
        this.renderKeepingFocus();
    }

    days() {
        if(this.week()) {
            const start = weekStart(this.anchor);
            return Array.from({length: 7}, (_, i) => addDays(start, i));
        }
        const first = weekStart(monthStart(this.anchor));
        return Array.from({length: 42}, (_, i) => addDays(first, i));
    }

    itemsFor(day, goalsByDay) {
        const {summaries = [], plan = [], today} = this._data;
        const rides = this.idx().byDay.get(day) ?? [];
        const dayGoals = goalsByDay.get(day) ?? [];
        const entries = plan.filter(e => !e.deleted && !isGoalEvent(e) && e.day === day);
        const matched = new Set(entries.map(e => e.rideId).filter(Boolean));
        const goalHtml = dayGoals.map(g => {
            const parts = [
                eventTypeLabel(g.eventType, getLocale()),
                g.targetDurationS ? fmtDuration(g.targetDurationS) : '',
                g.targetTss ? `${g.targetTss} TSS` : '',
            ].filter(Boolean);
            const ai = g.origin === 'ai' ? ` <span class="badge badge-ai" title="${esc(t('calendar.aiGoal'))}">AI</span>` : '';
            return `<li class="cal-item cal-goal" data-priority="${esc(g.priority)}">
                        <span class="cal-item__name"><span class="badge cal-goal__prio" data-priority="${esc(g.priority)}">${esc(g.priority)}</span> ${esc(g.name)}</span>
                        <span class="cal-item__meta">${esc(parts.join(' · ') || t('calendar.goalEvent'))}${ai}</span>
                    </li>`;
        }).join('');
        const planHtml = entries.map(e => {
            const status = planStatus(e, today);
            const planned = Math.round(plannedTss(e.workout, this._data.ftp));
            const ride = e.rideId ? summaries.find(s => s.id === e.rideId) : null;
            const detail = status === 'done' && ride ?
                  t('calendar.plannedActual', {p: planned, a: fmtTss(ride.tss)}) :
                  `${planned} TSS`;
            const icu = e.origin === 'intervals' ? ' <span class="badge badge-icu">intervals.icu</span>' :
                        e.origin === 'ai' ? ` <span class="badge badge-ai" title="${esc(t('calendar.aiPlanned'))}">AI</span>` : '';
            return `<li class="cal-item cal-plan" data-status="${status}">
                        <span class="cal-item__name">${esc(e.workout?.meta?.name ?? e.name ?? t('feed.workout'))}</span>
                        <span class="cal-item__meta"><span class="badge cal-status">${esc(t(`calendar.status.${status}`))}</span> ${e.workout ? detail : esc(t('calendar.notReadable'))}${icu}</span>
                    </li>`;
        }).join('');
        const rideHtml = rides.filter(r => !matched.has(r.id)).map(r => {
            const sport = subSportName(r) || sportLabelFor(r);
            const load = loadTag(r.loadSource);
            return `
                    <li class="cal-item cal-ride" data-family="${familyOf(r)}">
                        <span class="cal-item__name">${esc(r.name)}</span>
                        <span class="cal-item__meta">${sport ? `<span class="badge cal-sport">${esc(sport)}</span> ` : ''}${load ? `<span class="badge cal-load" title="${esc(loadTitle(r.loadSource))}">${load}</span> ` : ''}${fmtDuration(r.duration)} · ${fmtTss(r.tss)} TSS</span>
                    </li>`;
        }).join('');
        return goalHtml + planHtml + rideHtml;
    }

    weekRowHtml(monday, goals) {
        const wp = phaseForWeek(goals, monday);
        if(!wp.phase && !wp.miniTaper) return '';
        const pills = [];
        if(wp.phase) pills.push(`<span class="cal-phase" data-phase="${esc(wp.phase)}">${esc(t(`season.phase.${wp.phase}`))}</span>`);
        if(wp.miniTaper) pills.push(`<span class="cal-phase cal-phase--mini" data-phase="mini-taper">${esc(t('calendar.miniTaper'))}</span>`);
        let meta = '';
        if(wp.targetGoal) {
            meta = wp.weeksToGoal === 0 ? t('calendar.raceWeek', {name: wp.targetGoal.name}) : t('calendar.weeksTo', {n: wp.weeksToGoal, name: wp.targetGoal.name});
        } else if(wp.miniTaper) {
            const bGoal = wp.goals.find(g => g.priority === 'B');
            if(bGoal) meta = t('calendar.tuneUp', {name: bGoal.name});
        }
        return `<li class="cal-week" data-week="${monday}"${wp.phase ? ` data-phase="${esc(wp.phase)}"` : ''}>
                    <span class="cal-week__pills">${pills.join(' ')}</span>
                    ${meta ? `<span class="cal-week__meta">${esc(meta)}</span>` : ''}
                </li>`;
    }

    render() {
        if(!this._data) return;
        const week = this.week();
        this.lastWeek = week;
        this.mode ??= savedMode();
        const yearMode = this.mode === 'year';
        const {today, plan = []} = this._data;
        const goals = goalEventsFromPlan(plan);
        const goalsByDay = new Map();
        // comments per day (sharing)
        const notes = new Map();
        for(const c of this._data?.comments ?? []) notes.set(c.day, (notes.get(c.day) ?? 0) + 1);
        for(const g of goals) {
            const list = goalsByDay.get(g.day) ?? [];
            list.push(g);
            goalsByDay.set(g.day, list);
        }
        const days = this.days();
        const month = monthStart(this.anchor).slice(0, 7);
        const yearView = yearMode ? this.yearHtml(today) : null;
        const title = yearMode ? this.anchor.slice(0, 4) : week ?
              `${fmtDay(days[0], {day: 'numeric', month: 'short'})} – ${fmtDay(days[6], {day: 'numeric', month: 'short', year: 'numeric'})}` :
              fmtMonth(this.anchor);
        const step = yearMode ? 'Year' : week ? 'Week' : 'Month';

        this.innerHTML = `
            <div class="cal-bar">
                <h2 class="card__title cal-title">
                    <button type="button" class="cal-jump" data-jump-open aria-haspopup="dialog">${esc(title)}<span class="sr-only"> · ${esc(t('calendar.jump'))}</span><span class="cal-jump__caret" aria-hidden="true">▾</span></button>
                    ${yearView ? `<span class="cal-year-totals">${esc(yearView.totals)}</span>` : ''}
                </h2>
                <div class="cal-modes" role="group" aria-label="${esc(t('calendar.view'))}">
                    <button type="button" class="cal-mode" data-mode="days" aria-pressed="${!yearMode}">${esc(t(week ? 'calendar.week' : 'calendar.month'))}</button>
                    <button type="button" class="cal-mode" data-mode="year" aria-pressed="${yearMode}">${esc(t('calendar.year'))}</button>
                </div>
                <div class="cal-nav">
                    ${this._data?.readOnly ? '' : `<button type="button" class="btn btn--quiet" data-add-goal>${esc(t('calendar.addGoal'))}</button>`}
                    <span class="cal-step"><button type="button" class="btn btn--icon" data-nav="prev" aria-label="${esc(t(`calendar.prev${step}`))}">‹</button>
                    <button type="button" class="btn btn--quiet" data-nav="today">${esc(t('calendar.today'))}</button>
                    <button type="button" class="btn btn--icon" data-nav="next" aria-label="${esc(t(`calendar.next${step}`))}">›</button></span>
                </div>
            </div>
            ${yearView ? yearView.html : week ? '' : `<div class="cal-head">${weekdays().map(d => `<span>${esc(d)}</span>`).join('')}</div>`}
            ${yearView ? '' : `<ol class="cal-days list-reset ${week ? 'cal-days--week' : 'cal-days--month'}">
                ${days.map((day, idx) => {
                    const weekHead = idx % 7 === 0 ? this.weekRowHtml(day, goals) : '';
                    const dayGoals = goalsByDay.get(day) ?? [];
                    const goalAttr = dayGoals.length ? ` data-goal="${esc(dayGoals[0].priority)}"` : '';
                    return `${weekHead}
                <li class="cal-day${day === today ? ' is-today' : ''}${!week && day.slice(0, 7) !== month ? ' is-other' : ''}${dayGoals.length ? ' has-goal' : ''}" data-day="${day}"${goalAttr}>
                    <button type="button" class="cal-open" aria-label="${esc(fmtDay(day, {weekday: 'long', day: 'numeric', month: 'long'}))}">
                        <span class="cal-date">${week ? esc(fmtDay(day)) : Number(day.slice(8))}</span>
                        ${notes.get(day) ? `<span class="cal-notes" title="${esc(t(notes.get(day) === 1 ? 'calendar.comment' : 'calendar.comments', {n: notes.get(day)}))}" aria-label="${esc(t(notes.get(day) === 1 ? 'calendar.comment' : 'calendar.comments', {n: notes.get(day)}))}"><svg class="notes-icon" aria-hidden="true"><use href="#icon-chat_bubble"></use></svg>${notes.get(day)}</span>` : ''}
                    </button>
                    <ul class="cal-items">${this.itemsFor(day, goalsByDay)}</ul>
                </li>`;
                }).join('')}
            </ol>`}`;
        if(yearView) this.scrollYear();
    }
}

customElements.define('training-calendar', TrainingCalendar);

export { TrainingCalendar };
