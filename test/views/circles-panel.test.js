/**
 * @jest-environment jsdom
 */
const mockMe = 'ab'.repeat(32);
const ID = 'c'.repeat(32);
const mockState = {locked: false, invites: [], fresh: 0};
const mockCircles = {
    list: () => [{id: ID, name: 'Crew', role: 'owner', status: 'active', members: [{pubkey: mockMe, status: 'member'}]}],
    invites: () => mockState.invites,
    inviteLink: jest.fn(),
    invite: jest.fn(async () => {}),
    sync: jest.fn(async () => mockState.fresh),
};
jest.mock('../../src/daft-backend/index.js', () => ({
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
    Object.assign(mockState, {locked: false, invites: [], fresh: 0});
    jest.clearAllMocks();
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<circles-panel>', () => {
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
