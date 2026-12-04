// @ts-check
//
// A compact toggle for the cards' charts: one small chip showing the current
// choice, which opens the system's picker (Android's sheet on a phone).
// Each <option> carries the same data attribute a button would
// (data-range="12w", data-sport="running", …), and a change is handed to the
// card's click handler with that option as the target, so the handlers that
// look for [data-range] etc. work unchanged.
//
//   chipSelect('Period', 'range', [['12w', '12 weeks'], ['1y', '1 year']], '12w')
//   listenChips(card, e => card.onClick(e))
//

import { esc } from './format.js';

/**
 * @param {string} name what is chosen, for screen readers
 * @param {string} attr the data attribute each option carries (without "data-")
 * @param {[string, string][]} options [value, label]
 * @param {string} value the current choice
 */
function chipSelect(name, attr, options, value) {
    return `<label class="chip-select"><span class="sr-only">${esc(name)}</span><select class="chip-select__select" data-chip>${
        options.map(([k, label]) => `<option value="${esc(k)}" data-${attr}="${esc(k)}"${k === value ? ' selected' : ''}>${label}</option>`).join('')
    }</select></label>`;
}

/**
 * @param {HTMLElement} el the card
 * @param {(e: {target: Element}) => void} handler its click handler
 */
function listenChips(el, handler) {
    el.addEventListener('change', e => {
        const s = /** @type {HTMLSelectElement | null} */ (/** @type {Element} */ (e.target).closest?.('select[data-chip]'));
        const picked = s?.selectedOptions[0];
        if(picked) handler({target: picked});
    });
}

export { chipSelect, listenChips };
