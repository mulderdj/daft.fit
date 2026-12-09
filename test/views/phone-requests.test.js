/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: true};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));
jest.mock('../../src/daft-backend/index.js', () => ({
    challenges: {definition: c => (c === 'known' ? {rules: {title: 'Col du Test'}} : undefined)},
    shareCircles: {get: id => (id === 'c1' ? {name: 'Tuesday crew'} : undefined)},
}));

import { setLocale } from '../../src/i18n/index.js';
import { lineFor } from '../../src/views/phone-requests.js';

const tick = () => new Promise(r => setTimeout(r, 0));

function fakeService({share = [], sign = []} = {}) {
    const s = {share: [...share], sign: [...sign], shared: [], dropped: [], confirmed: [], declined: [], shareFails: false, claimPasses: true};
    s.api = {
        share: async () => s.share,
        sign: async () => s.sign,
        doShare: async r => { if(s.shareFails) throw new Error('No server to share to.'); s.shared.push(r.id); },
        dropShare: async id => { s.dropped.push(id); s.share = s.share.filter(r => r.id !== id); },
        signer: async () => ({
            confirm: async r => { s.confirmed.push(r.id); s.sign = s.sign.filter(x => x.id !== r.id); return {type: r.type, passed: s.claimPasses}; },
            decline: async ({id}) => { s.declined.push(id); s.sign = s.sign.filter(x => x.id !== id); },
        }),
    };
    return s;
}

async function mount(service) {
    const el = document.createElement('phone-requests');
    el.service = service.api;
    document.body.append(el);
    await tick(); await tick();
    return el;
}
const click = async (el, sel) => { el.querySelector(sel).click(); await tick(); await tick(); await tick(); };

beforeEach(() => { setLocale('en'); mockPlatform.android = true; });
afterEach(() => { document.body.innerHTML = ''; localStorage.clear(); });

describe('<phone-requests>', () => {
    test('off the phone it stays hidden and asks nothing', async () => {
        mockPlatform.android = false;
        const s = fakeService({share: [{id: 's1', audience: 'public'}]});
        let asked = false;
        s.api.share = async () => { asked = true; return []; };
        const el = await mount(s);
        expect(el.hidden).toBe(true);
        expect(el.innerHTML).toBe('');
        expect(asked).toBe(false);
    });

    test('hidden while nothing waits', async () => {
        const el = await mount(fakeService());
        expect(el.hidden).toBe(true);
    });

    test('share and challenge requests show in one list', async () => {
        const el = await mount(fakeService({
            share: [{id: 's1', audience: 'circle', circle: 'c1'}, {id: 's2', audience: 'public'}],
            sign: [{id: 'g1', type: 'claim', coordinate: 'known'}, {id: 'g2', type: 'witness'}],
        }));
        expect(el.hidden).toBe(false);
        expect(el.querySelector('h3').textContent).toBe('Requests from your computer');
        const lines = [...el.querySelectorAll('li')].map(li => li.firstChild.textContent.trim());
        expect(lines).toEqual([
            'Share a ride with Tuesday crew',
            'Share a ride with Public',
            expect.stringContaining('Col du Test'),
            'Verify a circle partner’s ride',
        ]);
        expect(el.querySelectorAll('[data-req="yes"]')).toHaveLength(4);
    });

    test('Share carries out the request, then it leaves the list', async () => {
        const s = fakeService({share: [{id: 's1', audience: 'public'}]});
        const el = await mount(s);
        await click(el, '[data-arg="share:s1"][data-req="yes"]');
        expect(s.shared).toEqual(['s1']);
        expect(s.dropped).toEqual(['s1']);
        expect(el.querySelector('li')).toBeNull();
        expect(el.textContent).toContain('Shared.');
    });

    test('a share that fails is still answered, and says why', async () => {
        const s = fakeService({share: [{id: 's1', audience: 'public'}]});
        s.shareFails = true;
        const el = await mount(s);
        await click(el, '[data-arg="share:s1"][data-req="yes"]');
        expect(s.dropped).toEqual(['s1']);
        expect(el.textContent).toContain('No server to share to.');
    });

    test('Decline on a share drops it without sharing', async () => {
        const s = fakeService({share: [{id: 's1', audience: 'public'}]});
        const el = await mount(s);
        await click(el, '[data-arg="share:s1"][data-req="no"]');
        expect(s.shared).toEqual([]);
        expect(s.dropped).toEqual(['s1']);
    });

    test('Confirm on a claim the ride does not meet says so', async () => {
        const s = fakeService({sign: [{id: 'g1', type: 'claim', coordinate: 'known'}]});
        s.claimPasses = false;
        const el = await mount(s);
        await click(el, '[data-arg="sign:g1"][data-req="yes"]');
        expect(s.confirmed).toEqual(['g1']);
        expect(el.textContent).toContain('does not meet the challenge');
    });

    test('Decline on a sign request goes to the signer', async () => {
        const s = fakeService({sign: [{id: 'g2', type: 'witness'}]});
        const el = await mount(s);
        await click(el, '[data-arg="sign:g2"][data-req="no"]');
        expect(s.declined).toEqual(['g2']);
        expect(s.confirmed).toEqual([]);
    });

    test('a Studio bundle is one line: the quest, its stages and the circle; trophies and claims say what they publish', () => {
        setLocale('en');
        const quest = {id: '1'.repeat(16), title: 'Spring Classics', sport: 'cycling', spec: {v: 2, gv: 2, block: {kind: 'quest', mode: 'all', parts: ['a', 'b', 'c', 'd'], medalRule: 'lowest'}}};
        const r = {type: 'studio-publish', bundle: {bundleId: 'x', definitions: [quest], circles: ['c1'], noteText: '', assets: []}};
        expect(lineFor({kind: 'sign', r})).toBe('Publish “Spring Classics” (4 stages) to Tuesday crew');
        expect(lineFor({kind: 'sign', r: {type: 'trophy-case', awardIds: ['a', 'b']}})).toBe('Update your Trophy Case (2)');
        expect(lineFor({kind: 'sign', r: {type: 'block-claim', coordinate: 'known', rideIds: ['r1']}})).toBe('Publish your medal for “Col du Test”');
        for (const lang of ['fr', 'nl']) {
            setLocale(lang);
            expect(lineFor({kind: 'sign', r})).not.toMatch(/ch\.req/);
        }
    });
});
