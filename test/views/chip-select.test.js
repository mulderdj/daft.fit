/**
 * @jest-environment jsdom
 */
// The cards' compact toggles: a chip whose change reaches the card's click handler.

const { chipSelect, listenChips } = require('../../src/views/training/chip-select.js');

test('a pick is handed on as the chosen option, carrying its data attribute', () => {
    document.body.innerHTML = `<div>${chipSelect('Period', 'range', [['12w', '12 weeks'], ['1y', '1 year']], '12w')}</div>`;
    const card = document.querySelector('div');
    const select = card.querySelector('select');
    expect(select.value).toBe('12w');
    expect(card.querySelector('.sr-only').textContent).toBe('Period');
    const picked = [];
    listenChips(card, e => picked.push(e.target.closest('[data-range]').dataset.range));
    select.value = '1y';
    select.dispatchEvent(new Event('change', {bubbles: true}));
    expect(picked).toEqual(['1y']);
});
