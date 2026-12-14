/**
 * @jest-environment jsdom
 */
const mockMe = 'ab'.repeat(32);
const ID = 'c'.repeat(32);
const mockState = {locked: false, invites: [], fresh: 0};
const mockCircles = {
    list: () => [{id: ID, name: 'Crew', role: mockState.role ?? 'owner', status: 'active', members: [{pubkey: mockMe, status: 'member'}, {pubkey: 'cd'.repeat(32), status: 'member'}]}],
    adminsOf: () => mockState.admins ?? [mockMe],
    rulesOf: () => ({announce: 'admins', rides: 'all', challenges: 'all'}),
    setAdmin: jest.fn(async () => {}),
    setRules: jest.fn(async () => {}),
    invites: () => mockState.invites,
    inviteLink: jest.fn(),
    invite: jest.fn(async () => {}),
    sync: jest.fn(async () => mockState.fresh),
    categoriesOf: () => mockState.cats,
    setCategories: jest.fn((id, cats) => { mockState.cats = cats ? {...mockState.cats, ...cats} : {power: true, hr: true, load: true, gps: false, file: true, notes: false}; }),
};
jest.mock('../../src/daft-backend/index.js', () => ({
    sharing: {getEndpoints: () => ({relays: ['wss://relay.owner.example']})},
    peerRelays: {learn: jest.fn()},
    get daftBackend() {
        return {identity: {
            publicKey: () => (mockState.locked ? null : mockMe),
            ensureIdentity: () => { if(mockState.locked) throw new Error('locked'); return {pubkey: mockMe}; },
        }};
    },
    get shareCircles() { return mockCircles; },
}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/circles-panel.js';

const mount = () => { const el = document.createElement('circles-panel'); document.body.append(el); return el; };
const settle = () => new Promise(r => setTimeout(r, 0));

beforeEach(() => {
    setLocale('en');
    Object.assign(mockState, {role: 'owner', admins: null, locked: false, invites: [], fresh: 0, cats: {power: true, hr: true, load: true, gps: false, file: true, notes: false}});
    jest.clearAllMocks();
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<circles-panel>', () => {
    test('the owner makes a member admin and sets who may post; a member only reads it', async () => {
        const other = 'cd'.repeat(32);
        let el = mount();
        await settle();
        el.querySelector(`[data-daft-act="circle-admin"][data-arg="${ID}:${other}"]`).click();
        await settle();
        expect(mockCircles.setAdmin).toHaveBeenCalledWith(ID, other, true);
        const rides = el.querySelector(`[data-circle-rule="${ID}:rides"]`);
        rides.value = 'admins';
        rides.dispatchEvent(new Event('change', {bubbles: true}));
        await settle();
        expect(mockCircles.setRules).toHaveBeenCalledWith(ID, {rides: 'admins'});

        document.body.innerHTML = '';
        Object.assign(mockState, {role: 'member', admins: [other, mockMe]});
        el = mount();
        await settle();
        expect(el.querySelector('[data-circle-rule]')).toBeNull();
        expect(el.querySelector('[data-daft-act="circle-admin"]')).toBeNull();
        expect(el.querySelector(`[data-circle-sees="${ID}:rules"]`).textContent).toMatch(/You are an admin here[\s\S]*Announcements\s*Admins/);
    });

    test('what a circle sees: a switch, the presets; it stays open', async () => {
        const el = mount();
        await settle();
        el.querySelector(`[data-circle-sees="${ID}"]`).open = true;
        el.querySelector(`[data-circle-sees="${ID}"]`).dispatchEvent(new Event('toggle'));
        const box = el.querySelector(`[data-circle-cat="${ID}:gps"]`);
        box.checked = true;
        box.dispatchEvent(new Event('change', {bubbles: true}));
        await settle();
        expect(mockCircles.setCategories).toHaveBeenLastCalledWith(ID, {gps: true});
        expect(el.querySelector(`[data-circle-sees="${ID}"]`).open).toBe(true);
        el.querySelector(`[data-arg="${ID}:buddies"]`).click();
        await settle();
        expect(mockCircles.setCategories).toHaveBeenLastCalledWith(ID, expect.objectContaining({power: false, hr: false, load: false, gps: true, file: true, notes: false, gear: true, sensors: false}));
        expect(el.querySelector(`[data-circle-cat="${ID}:power"]`).checked).toBe(false);
        el.querySelector(`[data-arg="${ID}:coach"]`).click();
        await settle();
        expect(Object.values(mockState.cats).every(Boolean)).toBe(true);
        el.querySelector(`[data-arg="${ID}:default"]`)?.click();
    });

    test('a link that can\'t be made says why, in that circle', async () => {
        mockCircles.inviteLink.mockImplementation(() => { throw new Error('Circle has no invite code'); });
        const el = mount();
        el.querySelector('[data-daft-act="circle-link"]').click();
        await settle();
        expect(el.querySelector('.rm--circle [role="status"]').textContent).toBe('Circle has no invite code');
    });

    test('Copy invite link shows the link in that circle', async () => {
        mockCircles.inviteLink.mockImplementation(() => ({circle: ID, owner: mockMe, name: 'Crew', code: 'd'.repeat(32), mutual: true}));
        const el = mount();
        el.querySelector('[data-daft-act="circle-link"]').click();
        await settle();
        expect(el.querySelector('.rm--circle input[readonly]').value).toMatch(/^daftfit:\/\/circle\?/);
    });

    test('opening it checks for invites and shows them', async () => {
        mockState.fresh = 1;
        mockCircles.sync.mockImplementationOnce(async () => { mockState.invites = [{circle: 'e'.repeat(32), name: 'Sunday'}]; return 1; });
        const el = mount();
        await settle();
        expect(mockCircles.sync).toHaveBeenCalledTimes(1);
        expect(el.querySelector('[data-daft-act="invite-accept"]')).not.toBeNull();
    });

    test('opened while the app starts: waits for the key, then shows the ID and checks', async () => {
        mockState.locked = true;
        const el = mount();
        expect(el.querySelector('[data-daft-act="copy-pubkey"]')).toBeNull();
        expect(mockCircles.sync).not.toHaveBeenCalled();
        mockState.locked = false;
        xf.dispatch('daft:identity');
        await settle();
        expect(el.querySelector('[data-daft-act="copy-pubkey"]')).not.toBeNull();
        expect(mockCircles.sync).toHaveBeenCalledTimes(1);
    });
});
