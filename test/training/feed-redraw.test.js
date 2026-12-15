/**
 * @jest-environment jsdom
 */
import './browser-stubs.js';
import '../../src/views/training/feed.js';

// <activity-feed> drawn again on every change: rows with the same markup stay
// (their thumbnails and maps aren't drawn again); the result as drawn anew

const ride = (id, day) => ({id, day, start: Date.parse(`${day}T09:00:00Z`), name: id, duration: 3600, tss: 50, zoneSeconds: [600, 3000]});
const days = n => Array.from({length: n}, (_, i) => ride(`r${i}`, `2026-11-${String(1 + i).padStart(2, '0')}`));
const rows = el => [...el.querySelectorAll('.af-list > li')];
// the thumbnails as shown (their previews read): a row is kept only then
const shown = el => { for(const t of el.querySelectorAll('ride-thumb')) t.hidden = false; };
const fresh = data => { const f = document.createElement('activity-feed'); document.body.append(f); f.data = data; return f; };
const markup = el => rows(el).map(li => {
    const row = li.querySelector('df-activity-row');
    return row.getAttributeNames().sort().map(n => `${n}=${row.getAttribute(n)}`).join('|');
});

test('the same activities again: the same rows, not made anew', () => {
    const el = fresh({summaries: days(5), comments: []});
    shown(el);
    const before = rows(el);
    el.data = {summaries: days(5), comments: []};
    expect(rows(el)).toHaveLength(5);
    rows(el).forEach((li, i) => expect(li).toBe(before[i]));
});

test('one hidden: only its row goes, the next one comes in, "show more" counts one fewer; as drawn anew', () => {
    const all = days(25);
    const el = fresh({summaries: all, comments: []});
    shown(el);
    const before = new Map(rows(el).map(li => [li.querySelector('[data-analyse]').dataset.analyse, li]));
    const less = all.filter(r => r.id !== 'r20');
    el.data = {summaries: less, comments: []};
    const after = rows(el);
    expect(after).toHaveLength(20);
    expect(after.filter(li => before.get(li.querySelector('[data-analyse]').dataset.analyse) === li)).toHaveLength(19);
    const other = fresh({summaries: less, comments: []});
    expect(markup(el)).toEqual(markup(other));
    expect(el.querySelectorAll('[data-more]')).toHaveLength(1);
    expect(el.querySelector('[data-more]').textContent).toBe(other.querySelector('[data-more]').textContent);
    expect(el.querySelector('.af-list').nextElementSibling).toBe(el.querySelector('[data-more]'));
});

test('a changed activity gets a new row; one whose thumbnail found no file is made anew too', () => {
    const el = fresh({summaries: days(3), comments: []});
    shown(el);
    el.querySelector('ride-thumb[data-id="r0"]').hidden = true;
    const before = rows(el);
    const changed = days(3).map(r => (r.id === 'r1' ? {...r, tss: 80} : r));
    el.data = {summaries: changed, comments: []};
    const after = rows(el);
    expect(after[0]).toBe(before[0]);                    // r2, newest first: kept
    expect(after[1]).not.toBe(before[1]);                // r1: its load changed
    expect(after[1].querySelector('df-activity-row').getAttribute('load')).toBe('80 TSS');
    expect(after[2]).not.toBe(before[2]);                // r0: no preview yet
    expect(markup(el)).toEqual(markup(fresh({summaries: changed, comments: []})));
});

test('"show more" gone with the last activity past the page; back when there are more again', () => {
    const el = fresh({summaries: days(21), comments: []});
    expect(el.querySelector('[data-more]')).not.toBeNull();
    el.data = {summaries: days(20), comments: []};
    expect(el.querySelector('[data-more]')).toBeNull();
    expect(rows(el)).toHaveLength(20);
    el.data = {summaries: days(22), comments: []};
    expect(el.querySelectorAll('[data-more]')).toHaveLength(1);
    expect(rows(el)).toHaveLength(20);
});
