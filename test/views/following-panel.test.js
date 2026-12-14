/**
 * @jest-environment jsdom
 */
// <following-panel>: your own rider link to hand out; paste someone's link or ID
// to follow them (their relays become hints); Unfollow; yourself and junk refused.
const mockMe = 'ab'.repeat(32);
const ANN = 'cd'.repeat(32);
const mockFollows = [];
const mockLearn = jest.fn();
jest.mock('../../src/daft-backend/index.js', () => ({
    daftBackend: {
        identity: {publicKey: () => mockMe},
        getFollows: () => mockFollows,
        addFollow: jest.fn((pubkey, label) => { mockFollows.push({pubkey, label: label || pubkey.slice(0, 12)}); }),
        removeFollow: jest.fn(pubkey => { mockFollows.splice(mockFollows.findIndex(f => f.pubkey === pubkey), 1); }),
    },
    sharing: {getEndpoints: () => ({relays: ['wss://relay.mine.example']})},
    follows: {
        follow: jest.fn(async (pubkey, {label, relays}) => { mockFollows.push({pubkey, label: label || pubkey.slice(0, 12)}); mockLearn(pubkey, relays); }),
        unfollow: jest.fn(async pubkey => { mockFollows.splice(mockFollows.findIndex(f => f.pubkey === pubkey), 1); }),
    },
    sharePosts: {getSettings: () => ({defaultAudience: 'mutual'})},
    shareCircles: {isMutual: () => false, mutualId: () => 'm1', mutuals: () => mockMutuals},
}));
const mockMutuals = ['x'];
const mockShareEarlier = jest.fn(async ({onProgress}) => { onProgress(0, 2); onProgress(2, 2); return {shared: 2, skipped: 1, failed: 0}; });
jest.mock('../../src/views/share-actions.js', () => ({shareEarlier: (o) => mockShareEarlier(o)}));

const { riderLink } = require('../../src/daft-protocol/relay-lists.js');
require('../../src/views/following-panel.js');

const mount = () => { const el = document.createElement('following-panel'); document.body.append(el); return el; };
const flush = () => new Promise(r => setTimeout(r, 0));
const follow = async (el, text) => {
    el.querySelector('[name="rider"]').value = text;
    el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    await flush();
};

beforeEach(() => { document.body.innerHTML = ''; mockFollows.length = 0; mockLearn.mockClear(); });

test('shows your own rider link, with your relays', () => {
    const el = mount();
    const link = el.querySelector('input[readonly]').value;
    expect(link).toMatch(/^daftfit:\/\/rider\?p=abab/);
    expect(link).toContain(encodeURIComponent('wss://relay.mine.example'));
});

test('a pasted link follows the rider and keeps their relays; Unfollow removes them', async () => {
    const el = mount();
    await follow(el, riderLink({pubkey: ANN, name: 'Ann', relays: ['wss://relay.ann.example']}));
    expect(mockFollows).toEqual([{pubkey: ANN, label: 'Ann'}]);
    expect(mockLearn).toHaveBeenCalledWith(ANN, ['wss://relay.ann.example']);
    expect(el.textContent).toContain('Ann');
    el.querySelector('[data-follow-act="unfollow"]').click();
    await flush();
    expect(mockFollows).toEqual([]);
    expect(el.querySelector('[data-follow-act="unfollow"]')).toBeNull();
});

test('yourself and junk are refused', async () => {
    const el = mount();
    await follow(el, mockMe);
    expect(el.querySelector('[role="status"]').textContent).toBe('That’s you.');
    await follow(el, 'not a rider');
    expect(el.querySelector('[role="status"]').textContent).toMatch(/isn’t a rider link/);
    expect(mockFollows).toEqual([]);
});

test('Share earlier rides: mutual followers by default, the period chosen, then what happened', async () => {
    const el = mount();
    expect(el.querySelector('[name="earlier-to"]').value).toBe('mutual');
    el.querySelector('[name="earlier-days"]').value = '90';
    el.querySelector('[data-follow-act="earlier"]').click();
    await flush();
    expect(mockShareEarlier).toHaveBeenCalledWith(expect.objectContaining({audience: 'mutual', days: 90}));
    expect(el.textContent).toContain('Shared 2, already shared 1, failed 0.');
    expect(el.querySelector('[name="earlier-days"]').value).toBe('90');
});

test('no mutual followers yet: the option shows, greyed out, with why', () => {
    mockMutuals.length = 0;
    const el = mount();
    const opt = el.querySelector('[name="earlier-to"] option[value="mutual"]');
    expect(opt.disabled).toBe(true);
    expect(el.querySelector('[name="earlier-to"]').value).toBe('public');
    expect(el.textContent).toContain('who follow you back');
    mockMutuals.push('x');
});
