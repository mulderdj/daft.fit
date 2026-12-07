/**
 * @jest-environment jsdom
 */
import '../../src/views/ai-access.js';

const tick = () => new Promise(r => setTimeout(r, 0));
const TOKEN = 'dft_' + 'A'.repeat(43);

function fakeBridge() {
    const b = {keys: [], made: []};
    b.list = async () => b.keys.map(k => ({...k}));
    b.create = async o => {
        b.made.push(o);
        b.keys.push({id: 'k1', name: o.name, scopes: o.scopes, createdAt: 1e12, lastUsedAt: null});
        return {token: TOKEN};
    };
    b.revoke = async id => { b.keys = b.keys.filter(k => k.id !== id); return true; };
    return b;
}

async function mount(bridge = fakeBridge()) {
    const el = document.createElement('ai-access');
    el.bridge = bridge;
    document.body.append(el);
    await tick();
    return {el, bridge};
}
const submit = async (el, name, scopes = []) => {
    el.querySelector('[name="name"]').value = name;
    for(const s of scopes) el.querySelector(`[name="${s}"]`).checked = true;
    el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    await tick(); await tick();
};

beforeAll(() => {
    HTMLDialogElement.prototype.showModal ??= function() { this.open = true; };
    HTMLDialogElement.prototype.close ??= function() { this.open = false; this.dispatchEvent(new Event('close')); };
});
afterEach(() => { document.body.innerHTML = ''; localStorage.clear(); });

describe('<ai-access>', () => {
    test('not in a browser: there is no local connection', async () => {
        const {el} = await mount(null);
        expect(el.hidden).toBe(true);
        expect(el.innerHTML).toBe('');
    });

    test('reading is always on, health and plan are off until ticked', async () => {
        const {el, bridge} = await mount();
        expect(el.querySelector('[name="read"]').checked).toBe(true);
        expect(el.querySelector('[name="health"]').checked).toBe(false);
        expect(el.querySelector('[name="plan"]').checked).toBe(false);
        await submit(el, 'Claude Code');
        expect(bridge.made[0]).toEqual({name: 'Claude Code', scopes: ['read'], rider: 'default'});
        await submit(el, 'Planner', ['health', 'plan']);
        expect(bridge.made[1].scopes).toEqual(['read', 'health', 'plan']);
    });

    test('a new key is shown once, and stored nowhere in the page', async () => {
        const {el} = await mount();
        await submit(el, '<b>x</b>');
        expect(el.querySelector('[data-ai-key]').value).toBe(TOKEN);
        expect(el.querySelector('[data-ai-row] b').textContent).toBe('<b>x</b>');
        expect(JSON.stringify({...localStorage})).not.toContain('dft_');
        el.querySelector('[data-ai-act="done"]').click();
        expect(el.innerHTML).not.toContain(TOKEN);
    });

    test('closing the panel takes the key away', async () => {
        const {el} = await mount();
        await submit(el, 'x');
        el.remove();
        expect(el.innerHTML).not.toContain(TOKEN);
        document.body.append(el);
        await tick();
        expect(el.innerHTML).not.toContain(TOKEN);
    });

    test('removing asks first', async () => {
        const {el, bridge} = await mount();
        await submit(el, 'x');
        el.querySelector('[data-ai-act="remove"]').click();
        await tick();
        expect(bridge.keys).toHaveLength(1);
        document.querySelector('[data-confirm="ok"]').click();
        await tick(); await tick(); await tick();
        expect(bridge.keys).toHaveLength(0);
        expect(el.querySelector('[data-ai-row]')).toBe(null);
    });
});
