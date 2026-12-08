// @ts-check
//
// DAFT-styled pickers in place of the system's own: every single-choice
// <select> opens a DAFT option sheet and every <input type="date"> opens a
// DAFT calendar (weeks start on Monday, names in the app's language).
//
// The native elements stay in the page and keep their value, so forms, change
// handlers and screen readers work unchanged: the picker only takes over the
// moment the system would open its own popup (tap, click, Enter, Space,
// Alt+Down, showPicker()). A pick sets the value and fires 'input' and
// 'change' like the native picker does.
//
// Opt out per element with data-native-picker.
//
//   startDaftPickers()      // once, at start-up (views.js)
//

import { esc } from './training/format.js';
import { t, dateLocale } from '../i18n/index.js';

const SKIP = '[data-native-picker]';

/** @type {HTMLDialogElement | null} */
let dlg = null;
/** @type {(() => void) | null} */
let closeCurrent = null;

// ---------- which elements ----------

/** @param {EventTarget | null} el */
function pickerTarget(el) {
    const node = /** @type {Element | null} */ (el);
    if(!node || typeof node.closest !== 'function') return null;
    const s = /** @type {HTMLSelectElement | null} */ (node.closest('select'));
    if(s && !s.multiple && !(s.size > 1) && !s.disabled && !s.matches(SKIP)) return s;
    const i = /** @type {HTMLInputElement | null} */ (node.closest('input[type="date"]'));
    if(i && !i.disabled && !i.readOnly && !i.matches(SKIP)) return i;
    return null;
}

/** the visible name of a field: aria-label, its <label>, or title */
function fieldName(el) {
    const aria = el.getAttribute('aria-label');
    if(aria) return aria;
    const by = el.getAttribute('aria-labelledby');
    if(by) {
        const txt = by.split(/\s+/).map(id => document.getElementById(id)?.textContent?.trim() ?? '').join(' ').trim();
        if(txt) return txt;
    }
    const label = el.labels?.[0];
    if(label) {
        // the label's own text, without the text of the control inside it
        const copy = /** @type {HTMLElement} */ (label.cloneNode(true));
        copy.querySelectorAll('select, input, textarea, option').forEach(n => n.remove());
        const txt = copy.textContent?.replace(/\s+/g, ' ').trim();
        if(txt) return txt;
    }
    return el.title || '';
}

function fire(el) {
    el.dispatchEvent(new Event('input', {bubbles: true}));
    el.dispatchEvent(new Event('change', {bubbles: true}));
}

// ---------- the dialog shell ----------

// a fresh dialog for each pick, so no listener outlives its picker
function shell() {
    dlg?.remove();
    dlg = document.createElement('dialog');
    dlg.id = 'dialog--picker';
    dlg.className = 'dialog picker';
    dlg.setAttribute('aria-labelledby', 'picker-title');
    document.body.append(dlg);
    return dlg;
}

/**
 * @param {HTMLElement} field
 * @param {string} html
 * @param {(d: HTMLDialogElement, done: () => void) => void} wire
 */
function openShell(field, html, wire) {
    closeCurrent?.();
    const d = shell();
    d.innerHTML = html;
    let downOnBackdrop = false;
    const onDown = (e) => {
        downOnBackdrop = e.target === d && outside(d, e);
    };
    const onClick = (e) => {
        if(e.target === d && (downOnBackdrop || outside(d, e))) done();
        downOnBackdrop = false;
    };
    const onCancel = (e) => { e.preventDefault(); done(); };
    const done = () => {
        if(closeCurrent !== done) return;
        closeCurrent = null;
        d.removeEventListener('pointerdown', onDown);
        d.removeEventListener('click', onClick);
        d.removeEventListener('cancel', onCancel);
        if(d.open) {
            if(typeof d.close === 'function') d.close();
            else d.open = false;
        }
        d.remove();
        if(dlg === d) dlg = null;
        field.focus?.({preventScroll: true});
    };
    closeCurrent = done;
    d.addEventListener('pointerdown', onDown);
    d.addEventListener('click', onClick);
    d.addEventListener('cancel', onCancel);
    if(typeof d.showModal === 'function') d.showModal();
    else d.open = true;
    wire(d, done);
}

function outside(d, e) {
    const r = d.getBoundingClientRect?.();
    if(!r || (r.width === 0 && r.height === 0)) return !e.isTrusted; // jsdom
    if(e.clientX === 0 && e.clientY === 0) return false;
    return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
}

const CHECK = '<svg class="picker__check" aria-hidden="true"><use href="#icon-check"></use></svg>';
const CHEVRON_L = '<svg aria-hidden="true"><use href="#icon-chevron_left"></use></svg>';
const CHEVRON_R = '<svg aria-hidden="true"><use href="#icon-chevron_right"></use></svg>';

// ---------- option sheet (for <select>) ----------

/**
 * @param {HTMLSelectElement} sel
 * @param {boolean} [byKey] opened from the keyboard: focus shows on the current option
 */
function openSelect(sel, byKey = false) {
    const name = fieldName(sel);
    let idx = 0;
    /** @type {HTMLOptionElement[]} */
    const opts = [];
    const row = (o) => {
        opts.push(o);
        const on = o.selected;
        return `<li role="option" class="picker__opt${on ? ' is-on' : ''}" id="picker-opt-${idx}" data-i="${idx++}"
            aria-selected="${on}"${o.disabled ? ' aria-disabled="true"' : ''} tabindex="-1"><span>${esc(o.label || o.textContent || '')}</span>${CHECK}</li>`;
    };
    let list = '';
    for(const child of Array.from(sel.children)) {
        if(child instanceof HTMLOptGroupElement) {
            const kids = Array.from(child.children).filter(o => o instanceof HTMLOptionElement && !o.hidden);
            list += `<li role="presentation" class="picker__group">${esc(child.label)}</li>${kids.map(row).join('')}`;
        } else if(child instanceof HTMLOptionElement && !child.hidden) {
            list += row(child);
        }
    }
    const html = `
        <header class="picker__head">
            <h2 id="picker-title" class="picker__title">${esc(name || t('picker.choose'))}</h2>
        </header>
        <ul class="picker__list" role="listbox" aria-labelledby="picker-title" tabindex="-1">${list}</ul>
        <div class="picker__actions">
            <button type="button" class="btn btn--secondary" data-picker="cancel">${esc(t('common.cancel'))}</button>
        </div>`;

    openShell(sel, html, (d, done) => {
        const listEl = /** @type {HTMLElement} */ (d.querySelector('.picker__list'));
        const rows = /** @type {HTMLElement[]} */ (Array.from(d.querySelectorAll('.picker__opt')));
        const choose = (i) => {
            const o = opts[i];
            if(!o || o.disabled) return;
            const changed = !o.selected;
            done();
            if(changed) {
                sel.value = o.value;
                o.selected = true;
                fire(sel);
            }
        };
        const focusRow = (i) => {
            const r = rows[Math.max(0, Math.min(rows.length - 1, i))];
            r?.focus({preventScroll: false});
            r?.scrollIntoView?.({block: 'nearest'});
            if(r) listEl.setAttribute('aria-activedescendant', r.id);
        };
        const current = Math.max(0, opts.findIndex(o => o.selected));
        d.addEventListener('click', e => {
            const target = /** @type {Element} */ (e.target);
            if(target.closest?.('[data-picker="cancel"]')) return done();
            const r = /** @type {HTMLElement | null} */ (target.closest?.('.picker__opt'));
            if(r) choose(Number(r.dataset.i));
        });
        listEl.addEventListener('keydown', e => {
            const at = rows.indexOf(/** @type {HTMLElement} */ (document.activeElement));
            const move = {ArrowDown: 1, ArrowUp: -1, PageDown: 5, PageUp: -5}[e.key];
            if(move) { e.preventDefault(); focusRow((at < 0 ? current : at) + move); }
            else if(e.key === 'Home') { e.preventDefault(); focusRow(0); }
            else if(e.key === 'End') { e.preventDefault(); focusRow(rows.length - 1); }
            else if(e.key === 'Enter' || e.key === ' ') { e.preventDefault(); if(at >= 0) choose(at); }
        });
        if(byKey) focusRow(current);
        else {
            // a tap: no focus ring, but the list holds focus for a screen reader and the arrows
            if(rows[current]) listEl.setAttribute('aria-activedescendant', rows[current].id);
            listEl.focus({preventScroll: true});
            rows[current]?.scrollIntoView?.({block: 'nearest'});
        }
    });
}

// ---------- calendar (for <input type="date">) ----------

const pad = n => String(n).padStart(2, '0');
const iso = (y, m, d) => `${y}-${pad(m + 1)}-${pad(d)}`;
/** @param {string} s */
const parse = s => /^\d{4}-\d{2}-\d{2}$/.test(s ?? '') ? s : '';
const todayIso = () => { const n = new Date(); return iso(n.getFullYear(), n.getMonth(), n.getDate()); };
// noon UTC, so formatting never slips a day across time zones
const asDate = (y, m, d) => new Date(Date.UTC(y, m, d, 12));
const fmt = (opts) => new Intl.DateTimeFormat(dateLocale(), {timeZone: 'UTC', ...opts});
const daysIn = (y, m) => new Date(Date.UTC(y, m + 1, 0)).getUTCDate();

/** @param {string} s */
function addDaysIso(s, n) {
    const [y, m, d] = s.split('-').map(Number);
    const x = new Date(Date.UTC(y, m - 1, d + n, 12));
    return iso(x.getUTCFullYear(), x.getUTCMonth(), x.getUTCDate());
}

/** @param {HTMLInputElement} input */
function openDate(input) {
    const name = fieldName(input);
    const min = parse(input.min);
    const max = parse(input.max);
    const value = parse(input.value);
    const today = todayIso();
    const clamp = s => (min && s < min) ? min : (max && s > max) ? max : s;
    let focus = clamp(value || today);
    let view = 'days';
    let [vy, vm] = focus.split('-').map(Number); vm -= 1;
    const allowed = s => !(min && s < min) && !(max && s > max);

    const weekdays = Array.from({length: 7}, (_, i) => {
        const day = asDate(2024, 0, 1 + i); // 1 Jan 2024 is a Monday
        return {short: fmt({weekday: 'narrow'}).format(day), long: fmt({weekday: 'long'}).format(day)};
    });
    const headline = s => {
        if(!s) return '—';
        const [y, m, d] = s.split('-').map(Number);
        return fmt({weekday: 'short', day: 'numeric', month: 'short', year: 'numeric'}).format(asDate(y, m - 1, d));
    };

    const html = `
        <header class="picker__head picker__head--date">
            <h2 id="picker-title" class="picker__label">${esc(name || t('picker.chooseDate'))}</h2>
            <p class="picker__big" aria-live="polite">${esc(headline(value))}</p>
        </header>
        <div class="picker__cal"></div>
        <div class="picker__actions">
            ${input.required ? '' : `<button type="button" class="btn btn--secondary picker__clear" data-picker="clear">${esc(t('picker.clear'))}</button>`}
            <span class="picker__spacer"></span>
            <button type="button" class="btn btn--secondary" data-picker="cancel">${esc(t('common.cancel'))}</button>
            <button type="button" class="btn btn--primary" data-picker="today"${allowed(today) ? '' : ' disabled'}>${esc(t('picker.today'))}</button>
        </div>`;

    openShell(input, html, (d, done) => {
        const cal = /** @type {HTMLElement} */ (d.querySelector('.picker__cal'));
        const pick = (s) => {
            if(s && !allowed(s)) return;
            done();
            if(s !== input.value) {
                input.value = s;
                fire(input);
            }
        };

        const renderDays = (focusIt) => {
            const first = (asDate(vy, vm, 1).getUTCDay() + 6) % 7; // Monday = 0
            const total = daysIn(vy, vm);
            const prevOk = !min || iso(vy, vm, 1) > min;
            const nextOk = !max || iso(vy, vm, total) < max;
            let cells = '';
            for(let i = 0; i < first; i++) cells += '<span role="gridcell" class="picker__day picker__day--empty"></span>';
            for(let day = 1; day <= total; day++) {
                const s = iso(vy, vm, day);
                const cls = ['picker__day'];
                if(s === value) cls.push('is-on');
                if(s === today) cls.push('is-today');
                const label = fmt({weekday: 'long', day: 'numeric', month: 'long', year: 'numeric'}).format(asDate(vy, vm, day));
                cells += `<span role="gridcell"><button type="button" class="${cls.join(' ')}" data-day="${s}" tabindex="${s === focus ? 0 : -1}"
                    aria-label="${esc(label)}"${s === value ? ' aria-selected="true"' : ''}${s === today ? ' aria-current="date"' : ''}${allowed(s) ? '' : ' disabled'}>${day}</button></span>`;
            }
            cal.innerHTML = `
                <div class="picker__nav">
                    <button type="button" class="picker__navbtn" data-nav="-1" aria-label="${esc(t('picker.prevMonth'))}"${prevOk ? '' : ' disabled'}>${CHEVRON_L}</button>
                    <button type="button" class="picker__month" data-nav="years" aria-label="${esc(t('picker.chooseYear'))}: ${esc(fmt({month: 'long', year: 'numeric'}).format(asDate(vy, vm, 1)))}">${esc(fmt({month: 'long', year: 'numeric'}).format(asDate(vy, vm, 1)))}</button>
                    <button type="button" class="picker__navbtn" data-nav="1" aria-label="${esc(t('picker.nextMonth'))}"${nextOk ? '' : ' disabled'}>${CHEVRON_R}</button>
                </div>
                <div class="picker__grid" role="grid" aria-labelledby="picker-title">
                    <div role="row" class="picker__week">${weekdays.map(w => `<abbr role="columnheader" title="${esc(w.long)}" class="picker__wd">${esc(w.short)}</abbr>`).join('')}</div>
                    <div role="rowgroup" class="picker__days">${cells}</div>
                </div>`;
            if(focusIt) /** @type {HTMLElement | null} */ (cal.querySelector(`[data-day="${focus}"]`))?.focus();
        };

        const renderYears = () => {
            view = 'years';
            const lo = min ? Number(min.slice(0, 4)) : Math.min(vy, new Date().getFullYear()) - 80;
            const hi = max ? Number(max.slice(0, 4)) : Math.max(vy, new Date().getFullYear()) + 20;
            let cells = '';
            for(let y = hi; y >= lo; y--) {
                cells += `<button type="button" class="picker__year${y === vy ? ' is-on' : ''}" data-year="${y}" tabindex="${y === vy ? 0 : -1}"${y === vy ? ' aria-current="true"' : ''}>${y}</button>`;
            }
            cal.innerHTML = `<div class="picker__years" role="group" aria-label="${esc(t('picker.chooseYear'))}">${cells}</div>`;
            const on = /** @type {HTMLElement | null} */ (cal.querySelector('.picker__year.is-on'));
            on?.scrollIntoView?.({block: 'center'});
            on?.focus();
        };

        const go = (s) => {
            focus = clamp(s);
            const [y, m] = focus.split('-').map(Number);
            vy = y; vm = m - 1;
            renderDays(true);
        };

        d.addEventListener('click', e => {
            const target = /** @type {Element} */ (e.target);
            const btn = /** @type {HTMLElement | null} */ (target.closest?.('button'));
            if(!btn || /** @type {HTMLButtonElement} */ (btn).disabled) return;
            const act = btn.dataset.picker;
            if(act === 'cancel') return done();
            if(act === 'clear') return pick('');
            if(act === 'today') return pick(today);
            if(btn.dataset.day) return pick(btn.dataset.day);
            if(btn.dataset.nav === 'years') return renderYears();
            if(btn.dataset.nav) {
                vm += Number(btn.dataset.nav);
                if(vm < 0) { vm = 11; vy--; } else if(vm > 11) { vm = 0; vy++; }
                focus = clamp(iso(vy, vm, Math.min(Number(focus.slice(8)), daysIn(vy, vm))));
                return renderDays(false);
            }
            if(btn.dataset.year) {
                vy = Number(btn.dataset.year);
                view = 'days';
                go(iso(vy, vm, Math.min(Number(focus.slice(8)), daysIn(vy, vm))));
            }
        });

        cal.addEventListener('keydown', e => {
            if(view === 'years') {
                const years = /** @type {HTMLElement[]} */ (Array.from(cal.querySelectorAll('.picker__year')));
                const at = years.indexOf(/** @type {HTMLElement} */ (document.activeElement));
                const move = {ArrowRight: 1, ArrowLeft: -1, ArrowDown: 4, ArrowUp: -4}[e.key];
                if(move && at >= 0) { e.preventDefault(); years[Math.max(0, Math.min(years.length - 1, at + move))]?.focus(); }
                return;
            }
            const dayBtn = /** @type {HTMLElement | null} */ (/** @type {Element} */ (e.target).closest?.('[data-day]'));
            if(!dayBtn) return;
            const s = /** @type {string} */ (dayBtn.dataset.day);
            const [y, m, dd] = s.split('-').map(Number);
            const monthShift = (n) => {
                const t2 = new Date(Date.UTC(y, m - 1 + n, 1));
                const ny = t2.getUTCFullYear(), nm = t2.getUTCMonth();
                return iso(ny, nm, Math.min(dd, daysIn(ny, nm)));
            };
            const dow = (asDate(y, m - 1, dd).getUTCDay() + 6) % 7;
            const next = {
                ArrowRight: () => addDaysIso(s, 1),
                ArrowLeft: () => addDaysIso(s, -1),
                ArrowDown: () => addDaysIso(s, 7),
                ArrowUp: () => addDaysIso(s, -7),
                Home: () => addDaysIso(s, -dow),
                End: () => addDaysIso(s, 6 - dow),
                PageDown: () => monthShift(e.shiftKey ? 12 : 1),
                PageUp: () => monthShift(e.shiftKey ? -12 : -1),
            }[e.key];
            if(next) { e.preventDefault(); go(next()); }
        });

        renderDays(true);
    });
}

// ---------- taking over from the system ----------

/** @param {HTMLElement} el */
function open(el, byKey = false) {
    if(el instanceof HTMLSelectElement) openSelect(el, byKey);
    else openDate(/** @type {HTMLInputElement} */ (el));
}

let started = false;

function startDaftPickers(root = globalThis.document) {
    if(started || !root) return;
    started = true;

    // mousedown opens a <select>'s popup (also on Android, where a tap sends one)
    root.addEventListener('mousedown', e => {
        const el = pickerTarget(e.target);
        if(!el || e.button !== 0) return;
        if(el instanceof HTMLSelectElement) e.preventDefault();
    }, true);

    // click opens the date popup; it also opens ours
    root.addEventListener('click', e => {
        const el = pickerTarget(e.target);
        if(!el) return;
        e.preventDefault();
        if(el instanceof HTMLSelectElement) el.focus({preventScroll: true});
        open(el);
    }, true);

    root.addEventListener('keydown', e => {
        const el = pickerTarget(e.target);
        if(!el || e.ctrlKey || e.metaKey) return;
        const isSelect = el instanceof HTMLSelectElement;
        const opens = (e.altKey && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) || e.key === 'F4'
            || (isSelect && (e.key === 'Enter' || e.key === ' '))
            || (!isSelect && e.key === 'Enter' && !e.altKey);
        if(!opens) return;
        e.preventDefault();
        open(el, true);
    }, true);

    // code that asks for the system's picker gets ours
    for(const proto of [globalThis.HTMLSelectElement?.prototype, globalThis.HTMLInputElement?.prototype]) {
        if(!proto || typeof proto.showPicker !== 'function') continue;
        const native = proto.showPicker;
        proto.showPicker = function() {
            const el = pickerTarget(this);
            return el ? open(el) : native.call(this);
        };
    }
}

export { startDaftPickers, pickerTarget, openSelect, openDate };
