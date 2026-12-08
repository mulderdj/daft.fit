/**
 * @jest-environment jsdom
 */
import '../training/browser-stubs.js';
import { xf } from '../../src/functions.js';
import '../../src/views/analysis/ride-notes.js';

const flush = () => new Promise(r => setTimeout(r, 0));
let state, data;

async function mount() {
    document.body.innerHTML = '<ride-notes></ride-notes>';
    const el = document.querySelector('ride-notes');
    el.data = data;
    await flush();
    return el;
}
const type = (el, text) => {
    el.querySelector('textarea').value = text;
    el.querySelector('textarea').dispatchEvent(new Event('input', {bubbles: true}));
};

beforeEach(() => {
    state = {own: 'windy', ai: [{id: 'n1', at: 1e12, text: '<b>Even</b> reps'}]};
    data = {
        rideId: 'r1',
        load: async () => JSON.parse(JSON.stringify(state)),
        save: jest.fn(async (id, text) => { state.own = text; }),
        remove: jest.fn(async (id, note) => { state.ai = state.ai.filter(n => n.id !== note); }),
    };
});

test('own notes to edit, AI notes marked, as text', async () => {
    const el = await mount();
    expect(el.querySelector('textarea').value).toBe('windy');
    expect(el.querySelector('.dd-comment').textContent).toContain('Written by AI');
    expect(el.querySelector('.dd-comment__text').textContent).toBe('<b>Even</b> reps');
});

test('Save only after a change', async () => {
    const el = await mount();
    const btn = el.querySelector('[type="submit"]');
    expect(btn.disabled).toBe(true);
    type(el, 'windy, strong finish');
    expect(btn.disabled).toBe(false);
    el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    await flush();
    expect(data.save).toHaveBeenCalledWith('r1', 'windy, strong finish');
    expect(el.querySelector('textarea').value).toBe('windy, strong finish');
    expect(el.querySelector('[type="submit"]').disabled).toBe(true);
});

test('a note that arrives while typing leaves the text alone; an AI note can be deleted', async () => {
    const el = await mount();
    type(el, 'half a sen');
    state.ai.push({id: 'n2', at: 2e12, text: 'New'});
    xf.dispatch('training:changed', 1);
    await flush();
    expect(el.querySelectorAll('.dd-comment')).toHaveLength(2);
    expect(el.querySelector('textarea').value).toBe('half a sen');
    el.querySelector('[data-rn-delete="n1"]').click();
    await flush();
    expect(data.remove).toHaveBeenCalledWith('r1', 'n1');
    expect(el.querySelectorAll('.dd-comment')).toHaveLength(1);
    expect(el.querySelector('textarea').value).toBe('half a sen');
});
