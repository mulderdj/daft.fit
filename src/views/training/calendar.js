//
// <training-calendar>: rides and plan entries per day. A week list on a
// phone, a month grid from 600 px. Tapping a day dispatches 'day-open'
// (bubbles) with {day}; the page opens the day dialog.
//
// data = {today, summaries, plan}; attribute `layout` overrides the
// screen-size check (tests).
//
// A Year mode shows one year as a heatmap (a cell per day, shaded by TSS):
// weeks as columns on wider screens, as rows (Mon–Sun across) on a phone.
// The title opens a picker of every year with activities, month by month.
// Swipe or PageUp/PageDown/arrows step prev/next. The mode is kept per device.
//
// On a phone the card fills the screen down to the bottom bar and only its
// list scrolls (the page and the bar stay put). The week list is continuous:
// a window of weeks that grows as the list scrolls (earlier weeks on top,
// later ones at the bottom) and drops far-away weeks; the title follows the
// week at the top. The year scrolls the same way, a row per week.
//

import './calendar.css';
import { xf } from '../../functions.js';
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
// the continuous week list: weeks before/after the anchor at first, weeks
// added per load, the most kept in the page
const WEEKS_BEFORE = 0, WEEKS_AFTER = 8, WEEKS_CHUNK = 4, WEEKS_MAX = 30;
const KEY_DIRS = {PageUp: 'prev', ArrowLeft: 'prev', PageDown: 'next', ArrowRight: 'next'};
// a day's TSS -> intensity step 0..4 (any activity is at least 1)
const DAY_STEPS = [50, 100, 150];
const dayLevel = (n, tss) => !n ? 0 : 1 + DAY_STEPS.filter(x => tss >= x).length;
const legendTitles = ['0', '1–49', '50–99', '100–149', '150+'];

// only well-formed days count (they end up in ids and attributes)
const DAY_RE = /^\d{4}-\d\d-\d\d$/;

const acts = n => t(n === 1 ? 'calendar.activity' : 'calendar.activities', {n});
const num = x => Math.round(x).toLocaleString(dateLocale() ?? 'en-GB');

const weekTitle = monday =>
    `${fmtDay(monday, {day: 'numeric', month: 'short'})} – ${fmtDay(addDays(monday, 6), {day: 'numeric', month: 'short', year: 'numeric'})}`;

/**
 * The week the title shows: the first whose bottom is below the top
 * `offset` (the top of the list's scroller) by more than a few pixels.
 * @param {{week: string, bottom: number}[]} weeks top to bottom
 * @param {number} offset
 * @returns {string | null}
 */
function weekAtTop(weeks, offset) {
    return (weeks.find(w => w.bottom > offset + 8) ?? weeks[weeks.length - 1])?.week ?? null;
}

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
                // (the continuous week list scrolls instead)
                this.swipe = p && e.touches.length === 1 && !this.scrolling() && !e.target.closest?.('.cal-bar, .cal-year-scroll') ?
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
            // a phone: the list scrolls inside the card (scroll does not
            // bubble, so caught on the way down); the title follows it, and
            // its place is kept for when the page shows again
            this.addEventListener('scroll', e => {
                const sc = this.scroller();
                if(!sc || e.target !== sc || !this.laidOut()) return;
                this.lastTop = sc.scrollTop;
                if(this.scrollFrame || !this.scrolling()) return;
                this.scrollFrame = requestAnimationFrame(() => { this.scrollFrame = 0; this.followScroll(); });
            }, {capture: true, passive: true});
        }
        this.onResize = () => {
            if(this.week() !== this.lastWeek) { this.wantScroll = true; this.render(); }
            else this.fit();
        };
        window.addEventListener('resize', this.onResize);
        // the card's top moves when the page head above it does (a status line)
        if(typeof ResizeObserver === 'function') {
            this.ro = new ResizeObserver(() => requestAnimationFrame(() => this.fit()));
            this.ro.observe(this.closest('training-page') ?? this.parentElement ?? this);
        }
        // back on the page: a hidden list lost its place and its size
        this.onShown = () => requestAnimationFrame(() => this.reshow());
        this.shownAbort = new AbortController();
        xf.sub('db:page', this.onShown, {signal: this.shownAbort.signal});
        // the first time only: a later reconnect leaves the year where it is
        this.wantScroll = !this.seen;
        this.seen = true;
        if(!this._unsubLocale) this._unsubLocale = onLocaleChange(() => this.render());
        this.render();
    }

    disconnectedCallback() {
        window.removeEventListener('resize', this.onResize);
        this.ro?.disconnect();
        this.ro = null;
        this.shownAbort?.abort();
        if(this.scrollFrame) cancelAnimationFrame(this.scrollFrame);
        this.scrollFrame = 0;
        this.io?.disconnect();
        this.io = null;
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

    // the continuous week list: a phone, not in Year mode
    scrolling() {
        return this.mode !== 'year' && this.week();
    }

    // on screen (not on a hidden page)
    laidOut() {
        return this.getClientRects().length > 0;
    }

    // a phone: what scrolls inside the card (the week list or the year)
    scroller() {
        return /** @type {HTMLElement | null} */ (this.querySelector('.cal-scroll'));
    }

    // anything to show: the year waits for it to scroll to its month
    hasData() {
        return (this._data?.summaries?.length ?? 0) + (this._data?.plan?.length ?? 0) > 0;
    }

    // a phone: the card fills the screen from where it starts down to the
    // bottom bar (calendar.css), so the page itself does not scroll
    fit() {
        if(!this.classList.contains('cal--fill')) { this.style.removeProperty('--cal-top'); return; }
        if(!this.laidOut()) return;
        const top = `${Math.max(0, Math.round(this.getBoundingClientRect().top + window.scrollY))}px`;
        if(this.style.getPropertyValue('--cal-top') !== top) this.style.setProperty('--cal-top', top);
    }

    // the page shown again: its size, the list where it was, a year that
    // still has to go to its month, and the title
    reshow() {
        if(!this.laidOut()) return;
        this.fit();
        const sc = this.scroller();
        if(sc && this.lastTop != null && sc.scrollTop !== this.lastTop) sc.scrollTop = this.lastTop;
        if(this.mode === 'year') this.scrollYear(null);
        this.followScroll();
    }

    // scroll the card's list (never the page) so el is at its top
    scrollToEl(el, gap = 0) {
        const sc = this.scroller();
        if(!sc || !el) return;
        sc.scrollTop = Math.max(0, sc.scrollTop + el.getBoundingClientRect().top - sc.getBoundingClientRect().top - gap);
        this.lastTop = sc.scrollTop;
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
        this.wantScroll = true;
        this.userMove = true;
        try { modeItem().set(mode); } catch(e) {}
        this.renderKeepingFocus();
    }

    // show a month ('YYYY-MM'): the month grid, or its first week that is
    // mostly in it (a 1st on Friday to Sunday: the Monday after)
    jump(month) {
        this.userMove = true;
        const first = `${month}-01`, dow = dayToDate(first).getDay();
        this.anchor = this.week() && (dow === 0 || dow >= 5) ? addDays(first, dow === 0 ? 1 : 8 - dow) : first;
        if(this.mode !== 'days') this.setMode('days');
        else if(this.scrolling()) this.showWeek(this.anchor);
        else this.renderKeepingFocus();
    }

    // a month from the picker: in Year view that year, at that month (the view
    // stays); otherwise the month in the week list or month grid
    pick(month) {
        if(this.mode !== 'year') return this.jump(month);
        this.userMove = true;
        this.wantScroll = true;
        this.anchor = `${month}-01`;
        this.renderKeepingFocus();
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
                if(pick) { close(); this.pick(pick.dataset.jump); this.querySelector('[data-jump-open]')?.focus(); return; }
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
        // a phone: turned a quarter, Mon–Sun across and a row per week
        const rows = this.week();
        const initial = i => new Date(Date.UTC(2024, 0, 1 + i)).toLocaleDateString(dateLocale() ?? 'en-GB', {weekday: 'narrow', timeZone: 'UTC'});
        const cells = [];
        // ~370 cells: one formatter, not toLocaleDateString per cell
        const dayFmt = new Intl.DateTimeFormat(dateLocale(), {weekday: 'short', day: 'numeric', month: 'long'});
        for(let i = 0, d = first; d <= last; i++, d = addDays(first, i)) {
            if(d.slice(0, 4) !== year) continue;
            const w = Math.floor(i / 7), dow = i % 7;
            const col = rows ? dow + 2 : w + 1, row = rows ? w + 1 : dow + 2;
            if(d.slice(8) === '01') {
                const place = rows ? `grid-column: 1; grid-row: ${row}` : `grid-column: ${col} / span 4; grid-row: 1`;
                cells.push(`<button type="button" class="cal-ymonth" data-month="${d.slice(0, 7)}" style="${place}" aria-label="${esc(fmtMonth(d))}">${esc(fmtDay(d, {month: 'short'}))}</button>`);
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
            // the weekday initials, in the sticky bar on a phone
            head: rows ? `<div class="cal-ywds" aria-hidden="true"><span></span>${Array.from({length: 7}, (_, i) => `<span>${esc(initial(i))}</span>`).join('')}</div>` : '',
            totals: t('calendar.yearTotals', {acts: acts(totals?.n ?? 0), hours: fmtHours((totals?.duration ?? 0) / 3600), tss: num(totals?.tss ?? 0)}),
            html: `
            ${rows ? `<div class="cal-year cal-year--rows">${cells.join('')}</div>` : `<div class="cal-year-scroll">
                <div class="cal-year">${cells.join('')}</div>
            </div>`}
            <div class="cal-legend" aria-hidden="true">
                <span>${esc(t('calendar.less'))}</span>
                ${legendTitles.map((x, i) => `<span class="cal-ykey cal-lvl-${i}" title="${x} TSS"></span>`).join('')}
                <span>${esc(t('calendar.more'))}</span>
                <span class="cal-ykey has-plan"></span>
                <span>${esc(t('calendar.hasPlan'))}</span>
            </div>`,
        };
    }

    // after a render in Year mode: the anchor's month in view. On a phone
    // the year scrolls in the card: to the month on opening and after the
    // rider's moves (yearPending), and that waits until the year is on screen
    // with data (it often comes after the first render); a data refresh
    // after that leaves the year where it was (prevTop)
    scrollYear(prevTop) {
        if(this.week()) {
            const sc = this.scroller();
            if(!sc) return;
            const row = /** @type {HTMLElement | null} */ (this.querySelector(`.cal-yday[data-day="${this.anchor.slice(0, 7)}-01"]`));
            if(this.yearPending && row && this.laidOut()) {
                this.scrollToEl(row, 4);
                if(this.userMove || this.hasData()) this.yearPending = false;
            } else if(prevTop != null) {
                sc.scrollTop = prevTop;
            }
            return;
        }
        const scroller = /** @type {HTMLElement | null} */ (this.querySelector('.cal-year-scroll'));
        const label = /** @type {HTMLElement | null} */ (this.querySelector(`.cal-ymonth[data-month="${this.anchor.slice(0, 7)}"]`));
        if(!scroller || !label || scroller.scrollWidth <= scroller.clientWidth) return;
        scroller.scrollLeft = Math.max(0, label.offsetLeft - (scroller.clientWidth - label.offsetWidth) / 2);
    }

    navigate(dir) {
        const {today} = this._data;
        this.wantScroll = true;
        this.userMove = true;
        if(this.scrolling()) return this.showWeek(dir === 'today' ? today : addDays(weekStart(this.anchor), dir === 'next' ? 7 : -7));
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

    // the month grid's days
    days() {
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

    // ---- the continuous week list (it scrolls inside the card) ----

    // the week at the top of the list's scroller, and where it is
    topWeek() {
        const sc = this.scroller();
        if(!sc) return null;
        const els = /** @type {HTMLElement[]} */ ([...this.querySelectorAll('.cal-wk')]);
        const week = weekAtTop(els.map(el => ({week: el.dataset.wk, bottom: el.getBoundingClientRect().bottom})), sc.getBoundingClientRect().top);
        const el = els.find(e => e.dataset.wk === week);
        return el ? {week, top: el.getBoundingClientRect().top} : null;
    }

    // after weeks were added or dropped: that week back where it was
    restore(ref) {
        const sc = this.scroller();
        const el = ref && sc && this.querySelector(`.cal-wk[data-wk="${ref.week}"]`);
        const diff = el ? el.getBoundingClientRect().top - ref.top : 0;
        if(!diff) return;
        sc.scrollTop += diff;
        this.lastTop = sc.scrollTop;
    }

    setTitle() {
        const el = this.querySelector('.cal-jump__text');
        if(el) el.textContent = weekTitle(weekStart(this.anchor));
    }

    followScroll() {
        // not shown (another page): nothing is where it was
        if(!this.scrolling() || !this.laidOut()) return;
        const top = this.topWeek();
        if(!top || top.week === weekStart(this.anchor)) return;
        this.anchor = top.week;
        this.setTitle();
    }

    // bring the week of a day into view: rendered already, or a new window
    showWeek(day) {
        const monday = weekStart(day), r = this.range;
        this.anchor = day;
        if(!r || monday < addDays(r.first, -7 * WEEKS_CHUNK) || monday > addDays(r.last, 7 * WEEKS_CHUNK)) {
            this.range = null;
            this.renderKeepingFocus();
            return;
        }
        // room above and below, so the week can reach the top
        if(monday < addDays(r.first, 7 * 2)) this.loadEarlier();
        if(monday > addDays(r.last, -7 * 3)) this.loadLater();
        this.scrollToEl(this.querySelector(`.cal-wk[data-wk="${monday}"]`));
        this.setTitle();
    }

    weeksHtml(first, n) {
        return Array.from({length: n}, (_, i) => this.weekHtml(addDays(first, 7 * i))).join('');
    }

    // older weeks on top (the view stays put); far-away ones at the bottom go
    loadEarlier(n = WEEKS_CHUNK) {
        const list = this.querySelector('.cal-days--scroll');
        if(!list || !this.range) return;
        const ref = this.topWeek();
        const first = addDays(this.range.first, -7 * n);
        list.insertAdjacentHTML('afterbegin', this.weeksHtml(first, n));
        const all = list.children;
        while(all.length > WEEKS_MAX) all[all.length - 1].remove();
        this.range = {first, last: /** @type {HTMLElement} */ (all[all.length - 1]).dataset.wk};
        this.restore(ref);
    }

    // newer weeks at the bottom; far-away ones on top go (the view stays put)
    loadLater(n = WEEKS_CHUNK) {
        const list = this.querySelector('.cal-days--scroll');
        if(!list || !this.range) return;
        const ref = this.topWeek();
        list.insertAdjacentHTML('beforeend', this.weeksHtml(addDays(this.range.last, 7), n));
        const all = list.children;
        while(all.length > WEEKS_MAX) all[0].remove();
        this.range = {first: /** @type {HTMLElement} */ (all[0]).dataset.wk, last: addDays(this.range.last, 7 * n)};
        this.restore(ref);
    }

    // earlier weeks load when the top of the list comes near, later ones
    // near the end (the scroller is the root: the page does not scroll);
    // without an IntersectionObserver the list stays as it is
    observeEnds() {
        this.io?.disconnect();
        this.io = null;
        const sc = this.scroller(), early = this.querySelector('.cal-less'), late = this.querySelector('.cal-more');
        if(!sc || !early || !late || typeof IntersectionObserver !== 'function') return;
        const io = this.io = new IntersectionObserver(entries => {
            for(const e of entries) {
                if(!e.isIntersecting || this.io !== io) continue;
                if(e.target === early) this.loadEarlier();
                else this.loadLater();
                // observed again: still near after loading, it loads once more
                io.unobserve(e.target);
                io.observe(e.target);
            }
        }, {root: sc, rootMargin: '600px 0px'});
        io.observe(early);
        io.observe(late);
    }

    // one week of the list: its phase row and its days
    weekHtml(monday) {
        return `<li class="cal-wk" data-wk="${monday}"><ol class="list-reset cal-wk__days">${this.weekRowHtml(monday, this.ctx.goals)}${
            Array.from({length: 7}, (_, i) => this.dayHtml(addDays(monday, i))).join('')}</ol></li>`;
    }

    dayHtml(day) {
        const {today, goalsByDay, notes, week, month} = this.ctx;
        const dayGoals = goalsByDay.get(day) ?? [];
        const goalAttr = dayGoals.length ? ` data-goal="${esc(dayGoals[0].priority)}"` : '';
        const n = notes.get(day);
        const said = n ? esc(t(n === 1 ? 'calendar.comment' : 'calendar.comments', {n})) : '';
        return `
                <li class="cal-day${day === today ? ' is-today' : ''}${!week && day.slice(0, 7) !== month ? ' is-other' : ''}${dayGoals.length ? ' has-goal' : ''}" data-day="${day}"${goalAttr}>
                    <button type="button" class="cal-open" aria-label="${esc(fmtDay(day, {weekday: 'long', day: 'numeric', month: 'long'}))}">
                        <span class="cal-date">${week ? esc(fmtDay(day)) : Number(day.slice(8))}</span>
                        ${n ? `<span class="cal-notes" title="${said}" aria-label="${said}"><svg class="notes-icon" aria-hidden="true"><use href="#icon-chat_bubble"></use></svg>${n}</span>` : ''}
                    </button>
                    <ul class="cal-items">${this.itemsFor(day, goalsByDay)}</ul>
                </li>`;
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
        const month = monthStart(this.anchor).slice(0, 7);
        this.ctx = {today, goals, goalsByDay, notes, week, month};
        const yearView = yearMode ? this.yearHtml(today) : null;
        const title = yearMode ? this.anchor.slice(0, 4) : week ? weekTitle(weekStart(this.anchor)) : fmtMonth(this.anchor);
        const step = yearMode ? 'Year' : week ? 'Week' : 'Month';
        // the continuous week list: the weeks in the page stay (a data or
        // language refresh), the week at the top stays in place; a new
        // window around the anchor scrolls its week to the top
        const scroll = week && !yearMode;
        if(!scroll || week !== this.lastWeek) this.range = null;
        const fresh = scroll && !this.range;
        const shown = this.laidOut();
        const keep = scroll && !fresh && shown ? this.topWeek() : null;
        // the phone year re-rendered (data, language) stays where it was
        const prevTop = yearMode && week && this.lastYear === this.anchor.slice(0, 4) && shown ? this.scroller()?.scrollTop ?? null : null;
        this.lastYear = yearMode && week ? this.anchor.slice(0, 4) : null;
        if(yearMode && this.wantScroll) this.yearPending = true;
        if(fresh) {
            const monday = weekStart(this.anchor);
            this.range = {first: addDays(monday, -7 * WEEKS_BEFORE), last: addDays(monday, 7 * WEEKS_AFTER)};
        }
        this.lastWeek = week;
        const r = this.range;
        const body = yearView ? (week ? `<div class="cal-scroll">${yearView.html}</div>` : yearView.html) : scroll ? `
            <div class="cal-scroll">
                <div class="cal-less" aria-hidden="true"></div>
                <ol class="cal-days list-reset cal-days--week cal-days--scroll">${this.weeksHtml(r.first, Math.round((dayToDate(r.last) - dayToDate(r.first)) / (7 * 864e5)) + 1)}</ol>
                <div class="cal-more" aria-hidden="true"></div>
            </div>` : `
            <div class="cal-head">${weekdays().map(d => `<span>${esc(d)}</span>`).join('')}</div>
            <ol class="cal-days list-reset cal-days--month">
                ${this.days().map((day, idx) => (idx % 7 === 0 ? this.weekRowHtml(day, goals) : '') + this.dayHtml(day)).join('')}
            </ol>`;

        this.innerHTML = `
            <div class="cal-bar">
                <h2 class="card__title cal-title">
                    <button type="button" class="cal-jump" data-jump-open aria-haspopup="dialog"><span class="cal-jump__text">${esc(title)}</span><span class="sr-only"> · ${esc(t('calendar.jump'))}</span><span class="cal-jump__caret" aria-hidden="true">▾</span></button>
                    ${yearView && !week ? `<span class="cal-year-totals">${esc(yearView.totals)}</span>` : ''}
                </h2>
                <div class="cal-modes" role="group" aria-label="${esc(t('calendar.view'))}">
                    <button type="button" class="cal-mode" data-mode="days" aria-pressed="${!yearMode}">${esc(t(week ? 'calendar.week' : 'calendar.month'))}</button>
                    <button type="button" class="cal-mode" data-mode="year" aria-pressed="${yearMode}">${esc(t('calendar.year'))}</button>
                </div>
                ${yearView && week ? `<p class="cal-year-totals">${esc(yearView.totals)}</p>` : ''}
                <div class="cal-nav">
                    ${this._data?.readOnly ? '' : `<button type="button" class="btn btn--quiet" data-add-goal>${esc(t('calendar.addGoal'))}</button>`}
                    <span class="cal-step"><button type="button" class="btn btn--icon" data-nav="prev" aria-label="${esc(t(`calendar.prev${step}`))}">‹</button>
                    <button type="button" class="btn btn--quiet" data-nav="today">${esc(t('calendar.today'))}</button>
                    <button type="button" class="btn btn--icon" data-nav="next" aria-label="${esc(t(`calendar.next${step}`))}">›</button></span>
                </div>
                ${yearView?.head ?? ''}
            </div>
            ${body}`;
        // a phone: the card fills the screen, its list scrolls
        this.classList.toggle('cal--fill', week);
        this.fit();
        if(yearView) this.scrollYear(prevTop);
        this.observeEnds();
        // a new list starts with the anchor's week at its top; a refreshed
        // one keeps the week at the top in place
        if(keep) this.restore(keep);
        if(shown) this.lastTop = this.scroller()?.scrollTop ?? null;
        this.wantScroll = false;
        this.userMove = false;
    }
}

customElements.define('training-calendar', TrainingCalendar);

export { TrainingCalendar, weekAtTop };
