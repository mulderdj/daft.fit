/**
 * @jest-environment jsdom
 */
// Naming members with @: the picker, who the text still names, and the names marked safely.
const ANN = 'a'.repeat(64), BOB = 'b'.repeat(64), ME = 'c'.repeat(64);
jest.mock('../../src/daft-backend/index.js', () => ({shareCircles: {
    memberNames: (circle, {all = false} = {}) => [{pubkey: 'a'.repeat(64), name: 'Ann'}, {pubkey: 'b'.repeat(64), name: 'Bob <b>'}, ...(all ? [{pubkey: 'c'.repeat(64), name: 'Me'}] : [])],
    get: () => null, isMine: () => false,
}}));

import { setLocale } from '../../src/i18n/index.js';
import { xf } from '../../src/functions.js';
import { attachMentions, mentionsIn, mentionHtml } from '../../src/views/mentions.js';

beforeEach(() => { document.body.innerHTML = '<textarea></textarea>'; setLocale('en'); });
const type = (box, text) => { box.value = text; box.setSelectionRange(text.length, text.length); box.dispatchEvent(new Event('input')); };
const key = (box, k) => box.dispatchEvent(new KeyboardEvent('keydown', {key: k, bubbles: true}));

test('@ offers the members; arrows and Enter pick one; the text then names them', () => {
    const box = document.querySelector('textarea');
    attachMentions(box, () => 'c1');
    type(box, 'Coffee with @');
    const list = document.querySelector('.mention-list');
    expect(list.hidden).toBe(false);
    expect([...list.querySelectorAll('[role=option]')].map(o => o.textContent)).toEqual(['Ann', 'Bob <b>']);
    type(box, 'Coffee with @b');
    expect([...list.querySelectorAll('[role=option]')].map(o => o.textContent)).toEqual(['Bob <b>']);
    type(box, 'Coffee with @');
    key(box, 'ArrowDown');
    expect(box.getAttribute('aria-activedescendant')).toMatch(/-1$/);
    key(box, 'Enter');
    expect(box.value).toBe('Coffee with @Bob <b> ');
    expect(list.hidden).toBe(true);
    expect(mentionsIn(box)).toEqual([BOB]);
    // the name taken out of the text: no longer named
    box.value = 'Coffee';
    expect(mentionsIn(box)).toEqual([]);
});

test('a tap picks too; an email address is not a mention', () => {
    const box = document.querySelector('textarea');
    attachMentions(box, () => 'c1');
    type(box, 'mail me at x@y');
    expect(document.querySelector('.mention-list').hidden).toBe(true);
    type(box, 'Hi @A');
    document.querySelector('[data-i="0"]').dispatchEvent(new MouseEvent('mousedown', {bubbles: true}));
    expect(box.value).toBe('Hi @Ann ');
    expect(mentionsIn(box)).toEqual([ANN]);
});

test('an edit: names already in the text stay named', () => {
    const box = document.querySelector('textarea');
    box.value = 'Thanks @Ann';
    attachMentions(box, () => 'c1', [ANN]);
    expect(mentionsIn(box)).toEqual([ANN]);
});

test('names marked in the text, which stays text; only who the post names', () => {
    expect(mentionHtml('Hi @Ann and @Bob <b>', [BOB], 'c1')).toBe('Hi @Ann and <span class="mention">@Bob &lt;b&gt;</span>');
    expect(mentionHtml('<i>@Ann</i>', undefined, 'c1')).toBe('&lt;i&gt;@Ann&lt;/i&gt;');
    expect(mentionHtml('@Me there', [ME], 'c1')).toBe('<span class="mention">@Me</span> there');
});

test('told once when someone names the rider', () => {
    const toast = jest.fn();
    xf.sub('ui:toast', toast);
    xf.dispatch('circles:mentioned', [{post: {type: 'post', text: 'Sunday plan\nmore', circle: 'c1', post: 'p', author: ANN}, by: 'Ann', comment: true}]);
    expect(toast).toHaveBeenLastCalledWith(expect.objectContaining({text: 'Ann mentioned you in a comment on Sunday plan'}));
});
