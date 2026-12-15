// @ts-check
//
// Naming circle members with @ in posts and comments.
//
//   attachMentions(textarea, circleOf)  typing @ offers the circle's members;
//                                       picking one writes @Name
//   mentionsIn(textarea)                the members still named in its text
//   mentionHtml(text, mentions, circle) the text, safe, with the names marked
//
// The text keeps @Name as written; the post or comment carries who it names
// (their keys), so a rename or a shared name can't name someone else. The
// rider is told when someone names them (circles:mentioned).

import { shareCircles } from '../daft-backend/index.js';
import { xf } from '../functions.js';
import { t } from '../i18n/index.js';
import { esc } from './training/format.js';
import { whoOf, isNote } from './circle-rides.js';

/** The @word being typed just before the caret, or null. @param {HTMLTextAreaElement} box */
function typing(box) {
    const before = box.value.slice(0, box.selectionStart ?? box.value.length);
    const m = /(^|\s)@([^\s@]{0,30})$/u.exec(before);
    return m ? {query: m[2], from: before.length - m[2].length - 1} : null;
}

/** The names picked in this box: name -> key. @param {HTMLTextAreaElement} box @returns {Record<string, string>} */
function picked(box) {
    try { return JSON.parse(box.dataset.mentions ?? '{}'); } catch { return {}; }
}

/**
 * Typing @ in this box offers the members of its circle; arrows and Enter, or
 * a tap, pick one. Names already in the text (an edit) count as picked.
 * @param {HTMLTextAreaElement} box
 * @param {() => string} circleOf the circle the text goes to
 * @param {string[]} [already] keys the text names already
 */
function attachMentions(box, circleOf, already = []) {
    if(box.dataset.mentionsOn) return;
    box.dataset.mentionsOn = '1';
    const known = Object.fromEntries((shareCircles.memberNames?.(circleOf()) ?? []).filter(m => already.includes(m.pubkey)).map(m => [m.name, m.pubkey]));
    box.dataset.mentions = JSON.stringify(known);
    const list = document.createElement('ul');
    list.className = 'mention-list list-reset';
    list.setAttribute('role', 'listbox');
    list.id = `ml-${Math.random().toString(36).slice(2, 9)}`;
    list.hidden = true;
    box.after(list);
    box.setAttribute('aria-autocomplete', 'list');
    box.setAttribute('aria-controls', list.id);
    /** @type {Array<{pubkey: string, name: string}>} */
    let shown = [];
    let at = 0;
    const close = () => { list.hidden = true; shown = []; box.removeAttribute('aria-activedescendant'); };
    const paint = () => {
        list.innerHTML = shown.map((m, i) => `<li role="option" id="${list.id}-${i}" class="mention-list__item" data-i="${i}" aria-selected="${i === at}">${esc(m.name)}</li>`).join('');
        list.hidden = !shown.length;
        if(shown.length) box.setAttribute('aria-activedescendant', `${list.id}-${at}`);
    };
    /** @param {{pubkey: string, name: string}} m */
    const pick = m => {
        const now = typing(box);
        if(!now) return close();
        const end = box.selectionStart ?? box.value.length;
        box.value = `${box.value.slice(0, now.from)}@${m.name} ${box.value.slice(end)}`;
        const caret = now.from + m.name.length + 2;
        box.setSelectionRange(caret, caret);
        box.dataset.mentions = JSON.stringify({...picked(box), [m.name]: m.pubkey});
        close();
        box.focus();
    };
    box.addEventListener('input', () => {
        const now = typing(box);
        if(!now) return close();
        const q = now.query.toLowerCase();
        shown = (shareCircles.memberNames?.(circleOf()) ?? []).filter(m => m.name.toLowerCase().startsWith(q) || m.name.toLowerCase().includes(` ${q}`)).slice(0, 6);
        at = 0;
        paint();
    });
    box.addEventListener('keydown', e => {
        if(list.hidden || !shown.length) return;
        if(e.key === 'ArrowDown' || e.key === 'ArrowUp') { e.preventDefault(); at = (at + (e.key === 'ArrowDown' ? 1 : shown.length - 1)) % shown.length; paint(); }
        else if(e.key === 'Enter' || e.key === 'Tab') { e.preventDefault(); pick(shown[at]); }
        else if(e.key === 'Escape') { e.preventDefault(); close(); }
    });
    // a tap: before the box loses focus
    list.addEventListener('mousedown', e => {
        const i = /** @type {Element} */ (e.target).closest?.('[data-i]')?.getAttribute('data-i');
        if(i === null || i === undefined) return;
        e.preventDefault();
        pick(shown[Number(i)]);
    });
    box.addEventListener('blur', () => setTimeout(close, 150));
}

/**
 * The members the box still names: picked, and their @Name still in its text
 * (or in `text`, the whole text sent: a post's title too).
 * @param {HTMLTextAreaElement | null} box @param {string} [text]
 */
function mentionsIn(box, text) {
    if(!box) return [];
    const all = text ?? box.value;
    return [...new Set(Object.entries(picked(box)).filter(([name]) => all.includes(`@${name}`)).map(([, pk]) => pk))];
}

/**
 * The text, safe, with each named member's @Name marked.
 * @param {string} text @param {string[] | undefined} mentions @param {string} circle
 */
function mentionHtml(text, mentions, circle) {
    let html = esc(text);
    if(!mentions?.length) return html;
    const names = (shareCircles.memberNames?.(circle, {all: true}) ?? []).filter(m => mentions.includes(m.pubkey)).map(m => esc(`@${m.name}`));
    for(const name of [...new Set(names)].sort((a, b) => b.length - a.length)) {
        html = html.split(name).join(`<span class="mention">${name}</span>`);
    }
    return html;
}

// someone named the rider: told once
if(typeof window !== 'undefined') {
    xf.sub('circles:mentioned', (/** @type {Array<{post: any, by: string, comment: boolean}>} */ found) => {
        const m = found[0];
        if(!m) return;
        const what = isNote(m.post) ? (m.post.ride?.title || m.post.text.split('\n')[0].slice(0, 40) || t('cpost.post')) : (m.post.summary?.name || t('feed.activity'));
        const text = found.length > 1 ? t('mention.many', {n: found.length})
            : t(m.comment ? 'mention.inComment' : 'mention.inPost', {who: m.by || whoOf(m.post), what});
        xf.dispatch('ui:toast', {text, duration: 8000});
    });
}

export { attachMentions, mentionsIn, mentionHtml };
