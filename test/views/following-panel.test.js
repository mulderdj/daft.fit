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
    peerRelays: {learn: (...a) => mockLearn(...a), refresh: jest.fn(async () => false)},
}));

const { riderLink } = require('../../src/daft-protocol/relay-lists.js');
require('../../src/views/following-panel.js');

const mount = () => { const el = document.createElement('following-panel'); document.body.append(el); return el; };
const follow = (el, text) => {
    el.querySelector('[name="rider"]').value = text;
    el.querySelector('form').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
};

beforeEach(() => { document.body.innerHTML = ''; mockFollows.length = 0; mockLearn.mockClear(); });

test('shows your own rider link, with your relays', () => {
    const el = mount();
    const link = el.querySelector('input[readonly]').value;
    expect(link).toMatch(/^daftfit:\/\/rider\?p=abab/);
    expect(link).toContain(encodeURIComponent('wss://relay.mine.example'));
});

test('a pasted link follows the rider and keeps their relays; Unfollow removes them', () => {
    const el = mount();
    follow(el, riderLink({pubkey: ANN, name: 'Ann', relays: ['wss://relay.ann.example']}));
    expect(mockFollows).toEqual([{pubkey: ANN, label: 'Ann'}]);
    expect(mockLearn).toHaveBeenCalledWith(ANN, ['wss://relay.ann.example']);
    expect(el.textContent).toContain('Ann');
    el.querySelector('[data-follow-act="unfollow"]').click();
    expect(mockFollows).toEqual([]);
    expect(el.querySelector('[data-follow-act="unfollow"]')).toBeNull();
});

test('yourself and junk are refused', () => {
    const el = mount();
    follow(el, mockMe);
    expect(el.querySelector('[role="status"]').textContent).toBe('That’s you.');
    follow(el, 'not a rider');
    expect(el.querySelector('[role="status"]').textContent).toMatch(/isn’t a rider link/);
    expect(mockFollows).toEqual([]);
});
