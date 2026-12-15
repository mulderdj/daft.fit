/**
 * @jest-environment jsdom
 */
const ID = 'c'.repeat(32);
const mockState = {circles: [], rides: [], comments: new Map()};
const mockRefresh = jest.fn(async () => {});
const mockPost = jest.fn(async () => {});
const mockRsvp = jest.fn(async () => {});
const mockReact = jest.fn(async () => {});
const mockEdit = jest.fn(async () => ({}));
const mockSeen = jest.fn();
const mockCh = {defs: [], kept: jest.fn()};
const mockPlan = {entries: [], add: jest.fn(async () => {}), remove: jest.fn(async () => {})};
jest.mock('../../src/training/history.js', () => ({history: {
    planEntries: async () => mockPlan.entries, addGoalEvent: (...a) => mockPlan.add(...a), removeGoalEvent: id => mockPlan.remove(id),
}}));
jest.mock('../../src/daft-backend/index.js', () => ({
    get shareCircles() {
        return {
            list: () => mockState.circles,
            get: id => mockState.circles.find(c => c.id === id) ?? null,
            rides: () => mockState.rides,
            notes: () => mockState.notes,
            may: () => mockState.may,
            isMine: x => x.author === 'me',
            post: (...a) => mockPost(...a),
            rsvps: () => mockState.rsvps ?? new Map(),
            rsvp: (...a) => mockRsvp(...a),
            comments: () => mockState.comments,
            reactions: () => mockState.reactions ?? new Map(),
            react: (...a) => mockReact(...a),
            edit: (...a) => mockEdit(...a),
            isUpdated: x => !!mockState.updated?.has(x.post),
            markSeen: x => mockSeen(x),
            isMentioned: () => !!mockState.mentioned,
            memberNames: (c, {all = false} = {}) => [{pubkey: 'ab'.repeat(32), name: 'Ann'}, ...(all ? [{pubkey: 'me', name: 'Me'}] : [])],
            fetchFile: () => new Promise(() => {}),
            avatarOf: a => (mockState.avatars ?? {})[a] ?? null,
        };
    },
    refreshCircles: () => mockRefresh(),
    get challenges() {
        return {definitions: () => mockCh.defs, definition: c => mockCh.defs.find(d => d.coordinate === c) ?? null, keepDefinition: e => mockCh.kept(e)};
    },
}));
jest.mock('../../src/daft-protocol/challenges.ts', () => ({parseChallenge: e => (e?.kind === 30009 ? {coordinate: '30009:x:y', event: e, rules: {title: 'Hill week', tier: 'silver', minClimbM: 800}} : null)}));
jest.mock('../../src/views/challenge-studio.js', () => ({}));
jest.mock('../../src/views/challenges-panel.js', () => ({goalsText: c => `climb ${(c.rules ?? c).minClimbM} m`}));

import { xf } from '../../src/functions.js';
import { setLocale } from '../../src/i18n/index.js';
import '../../src/views/training/circle-feed.js';

const ride = (over = {}, summary = {}) => ({
    circle: ID, post: 'd'.repeat(32), author: 'ab'.repeat(32), by: 'Bob', eventId: 'e', createdAt: 1, ...over,
    summary: {sport: 'cycling', name: 'Tempo', startMs: Date.UTC(2026, 11, 7, 9), durationS: 3900, distanceM: 30500, elevationGainM: 210, ...summary},
});
const mount = () => { const el = document.createElement('circle-feed'); document.body.append(el); return el; };

beforeEach(() => {
    localStorage.clear();
    setLocale('en');
    mockState.circles = [{id: ID, name: 'Crew', status: 'active'}];
    mockState.rides = [];
    mockState.notes = [];
    mockState.may = false;
    mockState.comments = new Map();
    jest.clearAllMocks();
});
afterEach(() => { document.body.innerHTML = ''; });

describe('<circle-feed>', () => {
    test('nothing without an active circle', () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'joining'}];
        const el = mount();
        expect(el.textContent.trim()).toBe('');
        expect(el.querySelector('[data-post-open]')).toBeNull();
    });

    test('posts: an announcement on top, the rest by time with the rides; text, never markup; a tap opens it', () => {
        const note = (over) => ({circle: ID, post: 'e'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', type: 'post', text: 'Hi', photo: null, ...over});
        mockState.rides = [ride()];   // started 7 Dec 2026, 09:00
        mockState.notes = [
            note({post: '1'.repeat(32), text: 'Newer than the ride <b>!</b>', createdAt: Date.UTC(2026, 11, 8) / 1000}),
            note({post: '2'.repeat(32), text: 'Older', createdAt: Date.UTC(2026, 11, 1) / 1000}),
            note({post: '3'.repeat(32), type: 'announce', text: 'Kit is in', createdAt: Date.UTC(2026, 10, 1) / 1000}),
        ];
        const el = mount();
        const order = [...el.querySelectorAll('.af-list > li')].map(li => li.querySelector('.cf-post__text')?.textContent ?? 'ride');
        expect(order).toEqual(['Kit is in', 'Newer than the ride <b>!</b>', 'ride', 'Older']);
        expect(el.querySelector('.cf-post--pinned .cf-badge').textContent).toBe('Announcement');
        expect(el.querySelector('.cf-post b')).toBeNull();
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail.id), {once: true});
        el.querySelectorAll('[data-note]')[1].click();
        expect(opened).toHaveBeenCalledWith(`circle:${ID}:${'ab'.repeat(32)}:${'1'.repeat(32)}`);
    });

    test('a group ride: on top while to come, who comes, and Going puts it in the calendar', async () => {
        const startAt = Date.now() + 2 * 86400_000;
        const gr = {circle: ID, post: '4'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', createdAt: 1, type: 'ride', text: '', photo: null,
            ride: {title: 'Sunday loop', startAt, place: 'The church', route: {sha256: 'a'.repeat(64), key: 'k', format: 'gpx', name: 'Loop', distanceM: 62400, climbM: 540}}};
        mockState.rides = [ride({}, {startMs: Date.now() - 3600_000})];
        mockState.notes = [gr];
        mockState.rsvps = new Map([[`30078:${'ab'.repeat(32)}:daft.fit:circle:${ID}:${'4'.repeat(32)}`, [{author: 'cd'.repeat(32), by: 'Cas', answer: 'going', createdAt: 2}]]]);
        const el = mount();
        const card = el.querySelector('.af-list > li .cf-post--ride');
        expect(card).not.toBeNull();
        expect(card.querySelector('.cg-title').textContent).toBe('Sunday loop');
        expect(card.querySelector('.cg-place').textContent).toBe('Meet at The church');
        expect(card.querySelector('.cg-route').textContent).toBe('Loop · 62.4 km · ↑ 540 m');
        expect(card.querySelector('.cg-count').textContent).toBe('2 going');
        expect(card.querySelector('[data-rsvp=going]').getAttribute('aria-pressed')).toBe('false');
        const opened = jest.fn();
        window.addEventListener('ride:open', opened, {once: true});
        card.querySelector('[data-rsvp=going]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(opened).not.toHaveBeenCalled();
        expect(mockRsvp).toHaveBeenCalledWith(gr, 'going');
        expect(mockPlan.add).toHaveBeenCalledWith(expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/),
            expect.objectContaining({name: 'Sunday loop', priority: 'C', eventType: 'group-ride'}), `circle:${ID}:${'ab'.repeat(32)}:${'4'.repeat(32)}`);
        mockPlan.entries = [{id: 'p1', groupRide: `circle:${ID}:${'ab'.repeat(32)}:${'4'.repeat(32)}`}];
        el.querySelector('[data-rsvp=no]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(mockRsvp).toHaveBeenLastCalledWith(gr, 'no');
        expect(mockPlan.remove).toHaveBeenCalledWith('p1');
        mockPlan.entries = [];
        mockState.rsvps = undefined;
    });

    test('a group ride is offered only where the rider may invite', () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        expect(mount().querySelector('[data-ride-open]')).toBeNull();
        document.body.innerHTML = '';
        mockState.may = true;
        const el = mount();
        el.querySelector('[data-ride-open]').click();
        const form = el.querySelector('[data-post-form][data-kind=ride]');
        expect(form.querySelector('[name=start]').value).toMatch(/^\d{4}-\d{2}-\d{2}T09:00$/);
        expect(form.querySelector('[name=route]').getAttribute('accept')).toContain('.gpx');
    });

    test('a challenge: its goals, who joined, and Join keeps it and tells the circle', async () => {
        const event = {id: 'ev', kind: 30009};
        const ch = {circle: ID, post: '5'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', createdAt: 5, type: 'challenge', text: 'Who is in?', photo: null, challenge: event};
        mockState.notes = [ch];
        const el = mount();
        const card = el.querySelector('.cf-post--challenge');
        expect(card.querySelector('.cf-badge').textContent).toBe('Challenge');
        expect(card.querySelector('.cc-title').textContent).toBe('Hill week');
        expect(card.querySelector('.cc-goals').textContent).toBe('Silver · climb 800 m');
        expect(card.querySelector('.cc-count').textContent).toBe('1 joined');
        const opened = jest.fn();
        window.addEventListener('ride:open', opened, {once: true});
        card.querySelector('[data-join]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(opened).not.toHaveBeenCalled();
        expect(mockCh.kept).toHaveBeenCalledWith(event);
        expect(mockRsvp).toHaveBeenCalledWith(ch, 'joined');
    });

    test('a challenge is offered where the rider may post one; without any, says where to make one', () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        mockState.may = true;
        const el = mount();
        el.querySelector('[data-challenge-open]').click();
        expect(el.querySelector('[data-kind=challenge]').textContent).toContain('Make one here, or under You → Challenges');
        expect(el.querySelector('[data-challenge-studio]')).not.toBeNull();
        el.querySelector('[data-post-cancel]').click();
        mockCh.defs = [{coordinate: '30009:x:y', rules: {title: 'Hill week', tier: 'silver'}, event: {id: 'ev'}}];
        el.querySelector('[data-challenge-open]').click();
        expect(el.querySelector('[name=challenge] option').textContent).toBe('Hill week · Silver');
        el.querySelector('[data-kind=challenge]').requestSubmit();
        expect(mockPost).toHaveBeenCalledWith({circle: ID, text: '', challenge: {id: 'ev'}});
        mockCh.defs = [];
    });

    test('New challenge opens the Studio here, posting to this circle; closing it closes the box', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        mockState.may = true;
        const el = mount();
        customElements.get('challenge-studio') || customElements.define('challenge-studio', class extends HTMLElement {});
        el.querySelector('[data-challenge-open]').click();
        el.querySelector('[data-challenge-studio]').click();
        await new Promise(r => setTimeout(r, 0));
        const studio = el.querySelector('challenge-studio');
        expect(studio.dataset.circle).toBe(ID);
        studio.dispatchEvent(new CustomEvent('studio:close', {bubbles: true}));
        expect(el.querySelector('challenge-studio')).toBeNull();
    });

    test('a new post: in the chosen circle, an announcement only where the rider may', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const el = mount();
        el.querySelector('[data-post-open]').click();
        const form = el.querySelector('[data-post-form]');
        expect(form.querySelector('[data-announce]').hidden).toBe(true);
        form.requestSubmit();
        expect(form.querySelector('[data-post-status]').textContent).toBe('Write something or add a photo.');
        form.querySelector('textarea').value = 'Who rides Sunday?';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockPost).toHaveBeenCalledWith({circle: ID, text: 'Who rides Sunday?', photos: [], announce: false});
        expect(el.querySelector('[data-post-form]')).toBeNull();

        mockState.may = true;
        el.querySelector('[data-post-open]').click();
        expect(el.querySelector('[data-announce]').hidden).toBe(false);
    });

    test('a new post with a title: the title is its first line; a title alone is the whole text', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const el = mount();
        el.querySelector('[data-post-open]').click();
        let form = el.querySelector('[data-post-form]');
        const title = form.querySelector('input[name=title]');
        expect(title.maxLength).toBe(80);
        expect(title.closest('label').textContent).toContain('Title (optional)');
        title.value = '  Sunday ride ';
        form.querySelector('textarea').value = 'Who rides Sunday?';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockPost).toHaveBeenLastCalledWith({circle: ID, text: 'Sunday ride\nWho rides Sunday?', photos: [], announce: false});

        el.querySelector('[data-post-open]').click();
        form = el.querySelector('[data-post-form]');
        form.querySelector('input[name=title]').value = 'Just a title';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockPost).toHaveBeenLastCalledWith({circle: ID, text: 'Just a title', photos: [], announce: false});
    });

    test('editing a post with a title: the title in its own field, saved back as the first line', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const mine = {circle: ID, post: '7'.repeat(32), author: 'me', by: 'Me', eventId: 'x', type: 'post', text: 'Coffee stop\nAt 9 by the bridge', photo: null, createdAt: 10};
        mockState.notes = [mine];
        const el = mount();
        el.querySelector('[data-menu]').click();
        el.querySelector('[data-edit]').click();
        const form = el.querySelector('[data-post-form][data-kind=edit]');
        expect(form.querySelector('input[name=title]').value).toBe('Coffee stop');
        expect(form.querySelector('textarea').value).toBe('At 9 by the bridge');
        form.querySelector('input[name=title]').value = 'Coffee break';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit).toHaveBeenLastCalledWith(mine, {text: 'Coffee break\nAt 9 by the bridge', mentions: []});
    });

    test('editing a post whose title names a member: the mention stays', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const mine = {circle: ID, post: '8'.repeat(32), author: 'me', by: 'Me', eventId: 'x', type: 'post', text: 'Coffee with @Ann\nAt 9 by the bridge', photo: null, createdAt: 10, mentions: ['ab'.repeat(32)]};
        mockState.notes = [mine];
        const el = mount();
        el.querySelector('[data-menu]').click();
        el.querySelector('[data-edit]').click();
        const form = el.querySelector('[data-post-form][data-kind=edit]');
        expect(form.querySelector('input[name=title]').value).toBe('Coffee with @Ann');
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit).toHaveBeenLastCalledWith(mine, {text: 'Coffee with @Ann\nAt 9 by the bridge', mentions: ['ab'.repeat(32)]});
    });

    test('says so when nobody shared a ride yet, and shows one when it arrives', () => {
        const el = mount();
        expect(el.textContent).toContain('No rides yet');
        mockState.rides = [ride()];
        xf.dispatch('circles:changed', 1);
        expect(el.querySelector('.af-who').textContent).toBe('Bob');
        expect(el.querySelector('.cf-circle').textContent).toBe('Crew');
        expect(el.querySelector('.cf-post--shared .cf-figures').textContent).toBe('30.5 km · 1:05');
    });

    test('opening Feed checks for new rides', () => {
        mount();
        xf.dispatch('db:page', {page: 'settings'});
        expect(mockRefresh).not.toHaveBeenCalled();
        xf.dispatch('db:page', {page: 'training'});
        expect(mockRefresh).toHaveBeenCalledTimes(1);
    });

    test('a tap opens the ride', () => {
        mockState.rides = [ride()];
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail), {once: true});
        mount().querySelector('.cf-post--shared .cf-post__title').click();
        expect(opened).toHaveBeenCalledWith({id: `circle:${ID}:${'ab'.repeat(32)}:${'d'.repeat(32)}`, from: 'training'});
    });

    test('a member who put a photo in the circle: it loads over their letter; without one, the letter', () => {
        mockState.rides = [ride(), ride({post: 'e'.repeat(32), author: 'cd'.repeat(32), by: 'Cas'})];
        mockState.avatars = {['ab'.repeat(32)]: {sha256: 'a'.repeat(64), key: 'k'}};
        const el = mount();
        const [withPhoto, without] = el.querySelectorAll('.af-avatar');
        expect(withPhoto.querySelector(`img[data-avatar="${'ab'.repeat(32)}"]`)).not.toBeNull();
        expect(withPhoto.querySelector('.af-avatar__letter').textContent).toBe('B');
        expect(without.querySelector('img')).toBeNull();
        expect(without.textContent).toBe('C');
        mockState.avatars = undefined;
    });

    test('names from others are text, never markup; without a name, the short ID', () => {
        mockState.rides = [ride({by: '<img src=x>'}, {name: '"><img src=y>'}), ride({by: ''})];
        const el = mount();
        expect(el.querySelector('img')).toBeNull();
        expect(el.querySelectorAll('.af-who')[1].textContent).toBe('abababab…abab');
    });

    test('the number of comments and the latest one', () => {
        mockState.rides = [ride()];
        const c = (by, text) => ({id: text, author: 'a', by, createdAt: 1, text});
        mockState.comments = new Map([[`30078:${'ab'.repeat(32)}:daft.fit:circle:${ID}:${'d'.repeat(32)}`, [c('Ann', 'First'), c('Cas', '<b>Last</b>')]]]);
        const el = mount();
        expect(el.querySelector('.cf-bar [data-open]').textContent.trim()).toBe('2');
        expect(el.querySelector('.cf-bar [data-open]').getAttribute('aria-label')).toBe('Comments: 2');
        expect(el.querySelector('.cf-latest').textContent).toBe('Cas: <b>Last</b>');
    });

    test('the writer\'s own post: a menu to edit it or pin it; edited, it says so; pinned, a pin', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const mine = {circle: ID, post: '7'.repeat(32), author: 'me', by: 'Me', eventId: 'x', type: 'post', text: 'Coffe at 9', photo: null, createdAt: 10};
        const theirs = {circle: ID, post: '8'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'y', type: 'announce', text: 'Kit is in', photo: null, createdAt: 9, postedAt: 3};
        mockState.notes = [mine, theirs];
        const el = mount();
        const [pinned, own] = el.querySelectorAll('.cf-post');
        expect(pinned.querySelector('.cf-pin').getAttribute('aria-label')).toBe('Pinned');
        expect(pinned.querySelector('.cf-edited').textContent).toBe('edited');
        expect(pinned.querySelector('[data-menu]')).toBeNull();       // not theirs to edit
        expect(own.querySelector('.cf-pin')).toBeNull();
        own.querySelector('[data-menu]').click();
        expect(el.querySelector('[data-pin]')).toBeNull();           // the circle does not let this rider pin
        mockState.may = true;
        el.querySelector('[data-menu]').click();
        el.querySelector('[data-menu]').click();
        expect(el.querySelector('[data-pin]').textContent.trim()).toBe('Pin to top');
        el.querySelector('[data-pin]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit).toHaveBeenLastCalledWith(mine, {pinned: true});

        el.querySelectorAll('[data-menu]')[0].click();
        el.querySelector('[data-edit]').click();
        const form = el.querySelector('[data-post-form][data-kind=edit]');
        expect(form.querySelector('textarea').value).toBe('Coffe at 9');
        form.querySelector('textarea').value = 'Coffee at 9';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit).toHaveBeenLastCalledWith(mine, {text: 'Coffee at 9', mentions: []});
        expect(el.querySelector('[data-post-form]')).toBeNull();
    });

    test('a group ride\'s tile: its words beside the route, Going and Not going in the bar; edited, its fields', async () => {
        const n = {circle: ID, post: '9'.repeat(32), author: 'me', by: 'Me', eventId: 'z', type: 'ride', text: 'Bring lights', photo: null, createdAt: 1,
            ride: {title: 'Sunday loop', startAt: Date.now() + 86400_000, place: 'The church', route: {sha256: 'a'.repeat(64), key: 'k', format: 'gpx', name: 'Loop', distanceM: 62400, climbM: 540}}};
        mockState.notes = [n];
        const el = mount();
        const card = el.querySelector('.cf-post--ride');
        expect(card.querySelector('.cf-preview--photo [data-ms-map]')).not.toBeNull();
        expect(card.querySelector('.cf-preview__text .cg-title').textContent).toBe('Sunday loop');
        expect(card.querySelector('.cf-preview__text .cf-post__text').textContent).toBe('Bring lights');
        expect([...card.querySelectorAll('.cf-bar__end [data-rsvp]')].map(b => b.getAttribute('data-rsvp'))).toEqual(['going', 'no']);
        card.querySelector('[data-menu]').click();
        expect(el.querySelector('[data-pin]')).toBeNull();           // a group ride is not pinned
        el.querySelector('[data-edit]').click();
        const form = el.querySelector('[data-kind=edit]');
        expect(form.querySelector('[name=place]').value).toBe('The church');
        form.querySelector('[name=place]').value = 'The bakery';
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit.mock.lastCall[1].ride).toEqual({title: 'Sunday loop', startAt: expect.any(Number), place: 'The bakery'});
    });

    test('editing photos: one taken away, the rest kept; others\' changed posts are marked until opened', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const pic = n => ({sha256: String(n).repeat(64), key: 'k', w: 800, h: 600});
        const mine = {circle: ID, post: '6'.repeat(32), author: 'me', by: 'Me', eventId: 'x', type: 'post', text: 'Two photos', photo: pic(1), photos: [pic(1), pic(2)], createdAt: 10};
        const theirs = {circle: ID, post: '5'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'y', type: 'post', text: 'Moved', photo: null, createdAt: 9, postedAt: 3};
        mockState.notes = [mine, theirs];
        mockState.updated = new Set([theirs.post]);
        const el = mount();
        const [own, other] = el.querySelectorAll('.cf-post');
        expect(other.querySelector('.cf-updated').textContent).toBe('Updated');
        expect(own.querySelector('.cf-updated')).toBeNull();
        own.querySelector('[data-menu]').click();
        el.querySelector('[data-edit]').click();
        const form = el.querySelector('[data-kind=edit]');
        const boxes = [...form.querySelectorAll('[name=keep]')];
        expect(boxes.map(b => b.value)).toEqual([pic(1).sha256, pic(2).sha256]);
        boxes[0].checked = false;
        form.requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockEdit).toHaveBeenLastCalledWith(mine, {text: 'Two photos', mentions: [], photos: {keep: [pic(2).sha256], add: []}});
        el.querySelectorAll('.cf-post')[1].click();
        expect(mockSeen).toHaveBeenCalledWith(theirs);
        mockState.updated = undefined;
    });

    test('@ in a new post names a member; a post naming the rider has an @ and its names marked', async () => {
        mockState.circles = [{id: ID, name: 'Crew', status: 'active', members: [{pubkey: 'me', status: 'member'}]}];
        const el = mount();
        el.querySelector('[data-post-open]').click();
        const box = el.querySelector('[data-post-form] textarea');
        box.value = 'Ride with @A';
        box.setSelectionRange(box.value.length, box.value.length);
        box.dispatchEvent(new Event('input'));
        box.dispatchEvent(new KeyboardEvent('keydown', {key: 'Enter'}));
        expect(box.value).toBe('Ride with @Ann ');
        el.querySelector('[data-post-form]').requestSubmit();
        await new Promise(r => setTimeout(r, 0));
        expect(mockPost).toHaveBeenLastCalledWith({circle: ID, text: 'Ride with @Ann', photos: [], announce: false, mentions: ['ab'.repeat(32)]});

        mockState.notes = [{circle: ID, post: '4'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'q', type: 'post', text: 'Thanks @Me!', photo: null, createdAt: 3, mentions: ['me']}];
        mockState.mentioned = true;
        xf.dispatch('circles:changed', 2);
        const card = el.querySelector('.cf-post');
        expect(card.querySelector('.cf-mention').getAttribute('aria-label')).toBe('Mentions you');
        expect(card.querySelector('.cf-post__text .mention').textContent).toBe('@Me');
        mockState.mentioned = false;
    });

    test('a post previews: its first line as the title, the start of the text, read more, the photo as a thumbnail', () => {
        const long = `Sunday recap\n${'We rode along the river and over the hill. '.repeat(10)}`;
        mockState.notes = [
            {circle: ID, post: '1'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', type: 'post', text: long, photo: {sha256: 'f'.repeat(64), key: 'k', w: 800, h: 600}, createdAt: 2},
            {circle: ID, post: '2'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'y', type: 'post', text: 'One line only', photo: null, createdAt: 1},
        ];
        const el = mount();
        const [first, second] = el.querySelectorAll('.cf-post');
        expect(first.querySelector('.cf-post__title').textContent).toBe('Sunday recap');
        const text = first.querySelector('.cf-post__text').textContent;
        expect(text.length).toBeLessThan(260);
        expect(text).toMatch(/^We rode along .*[\w.]… read more$/);   // cut at a word, never mid-word
        expect(first.querySelector('.cf-preview--photo .ms [data-ms-photo="0"] img')).not.toBeNull();
        expect(second.querySelector('.cf-post__title')).toBeNull();
        expect(second.querySelector('.cf-post__text').textContent).toBe('One line only');
        expect(second.querySelector('.cf-more')).toBeNull();
    });

    test('a post that is only a title shows it as its text; a short title over a short text', () => {
        mockState.notes = [
            {circle: ID, post: '1'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'x', type: 'announce', text: 'Kit order\nDeadline Friday', photo: null, createdAt: 2},
            {circle: ID, post: '2'.repeat(32), author: 'ab'.repeat(32), by: 'Ann', eventId: 'y', type: 'post', text: 'Kit order\n  ', photo: null, createdAt: 1},
        ];
        const [titled, lone] = mount().querySelectorAll('.cf-post');
        expect(titled.querySelector('.cf-post__title').textContent).toBe('Kit order');
        expect(titled.querySelector('.cf-post__text').textContent).toBe('Deadline Friday');
        expect(lone.querySelector('.cf-post__title')).toBeNull();
        expect(lone.querySelector('.cf-post__text').textContent).toBe('Kit order');
    });

    test('pictures: one square that scrolls, photos first, then the route; a photo opens full screen, the route opens the ride', async () => {
        const pic = n => ({sha256: String(n).repeat(64), key: 'k', w: 800, h: 600});
        mockState.rides = [ride({file: {sha256: 'f'.repeat(64), key: 'k'}, photos: [pic(1), pic(2)]}), ride({post: 'e'.repeat(32), file: null})];
        const el = mount();
        const [withAll, bare] = el.querySelectorAll('.af-list > li');
        const slides = [...withAll.querySelectorAll('.ms-slide')];
        expect(slides.map(s => (s.hasAttribute('data-ms-map') ? 'route' : 'photo'))).toEqual(['photo', 'photo', 'route']);
        expect([...withAll.querySelectorAll('.ms-dots i')].map(d => d.className)).toEqual(['is-on', '', '']);
        expect(bare.querySelector('.ms')).toBeNull();               // no file, no photos: nothing
        withAll.querySelector('[data-ms-photo="1"]').click();
        const viewer = document.querySelector('dialog.pv');
        expect(viewer).not.toBeNull();
        expect(viewer.querySelector('.pv-count').textContent).toBe('2 / 2');
        viewer.querySelector('[data-pv="prev"]').click();
        expect(viewer.querySelector('.pv-count').textContent).toBe('1 / 2');
        viewer.querySelector('[data-pv="close"]').click();
        expect(document.querySelector('dialog.pv')).toBeNull();
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail), {once: true});
        withAll.querySelector('[data-ms-map]').click();
        expect(opened).toHaveBeenCalled();
    });

    test('the bar: reactions counted, the picker sends one, the same again takes it back, comments open the ride', async () => {
        mockState.rides = [ride()];
        const on = `30078:${'ab'.repeat(32)}:daft.fit:circle:${ID}:${'d'.repeat(32)}`;
        mockState.reactions = new Map([[on, [{author: 'a', react: 'fire'}, {author: 'me', react: 'like'}]]]);
        const el = mount();
        const open = el.querySelector('[data-react-open]');
        expect([...open.querySelectorAll('.cf-stack__e')].map(e => e.textContent)).toEqual(['👍', '🔥']);
        expect(open.querySelector('.cf-stack__n').textContent).toBe('2');
        expect(open.classList.contains('is-mine')).toBe(true);
        expect(el.querySelector('[data-react]')).toBeNull();
        open.click();
        expect(el.querySelector('[data-react-open]').getAttribute('aria-expanded')).toBe('true');
        expect(el.querySelector('[data-react=like]').getAttribute('aria-pressed')).toBe('true');
        // open: each one with how many gave it
        expect([...el.querySelectorAll('[data-react]')].map(b => b.textContent)).toEqual(['👍1', '❤️', '🔥1', '👏', '💪']);
        el.querySelector('[data-react=clap]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(mockReact).toHaveBeenLastCalledWith(mockState.rides[0], 'clap');
        el.querySelector('[data-react-open]').click();
        el.querySelector('[data-react=like]').click();
        await new Promise(r => setTimeout(r, 0));
        expect(mockReact).toHaveBeenLastCalledWith(mockState.rides[0], 'none');
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail), {once: true});
        el.querySelector('.cf-bar [data-open]').click();
        expect(opened).toHaveBeenCalled();
        mockState.reactions = undefined;
    });

    test('twenty at first, the rest with Show more', () => {
        mockState.rides = Array.from({length: 25}, () => ride());
        const el = mount();
        expect(el.querySelectorAll('.cf-post--shared')).toHaveLength(20);
        el.querySelector('[data-more]').click();
        expect(el.querySelectorAll('.cf-post--shared')).toHaveLength(25);
        expect(el.querySelector('[data-more]')).toBeNull();
    });

    test('a list of circles: all, or one, remembered; a circle that is gone falls back to all', () => {
        const other = 'f'.repeat(32);
        mockState.rides = [ride(), ride({circle: other, by: 'Cas'})];
        const sw = () => { const s = document.createElement('feed-switch'); document.body.append(s); return s; };
        const pick = (x, id) => { const s = x.querySelector('[data-circle-choose]'); s.value = id; s.dispatchEvent(new Event('change', {bubbles: true})); };
        expect([...sw().querySelectorAll('[data-circle-choose] option')].map(o => o.textContent)).toEqual(['All circles', 'Crew']);
        mockState.circles = [...mockState.circles, {id: other, name: '<b>Club</b>', status: 'active'}];
        document.body.innerHTML = '';
        const s = sw(), el = mount(), names = x => [...x.querySelectorAll('.af-who')].map(w => w.textContent);
        expect([...s.querySelectorAll('[data-circle-choose] option')].map(b => b.textContent)).toEqual(['All circles', 'Crew', '<b>Club</b>']);
        expect(names(el)).toEqual(['Bob', 'Cas']);
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('Circle feed');
        pick(s, other);
        expect(names(el)).toEqual(['Cas']);
        // the button names the circle, and picking one opens Circle feed
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('<b>Club</b>');
        expect(s.querySelector('[data-feed-view="circles"]').getAttribute('aria-pressed')).toBe('true');
        expect(names(mount())).toEqual(['Cas']);
        const opened = jest.fn();
        window.addEventListener('ride:open', e => opened(e.detail.id), {once: true});
        el.querySelector('.cf-post--shared').click();
        expect(opened.mock.calls[0][0]).toContain(other);
        mockState.circles = [mockState.circles[0], {id: 'e'.repeat(32), name: 'New', status: 'active'}];
        xf.dispatch('circles:changed', 1);
        expect(s.querySelector('[data-circle-choose]').value).toBe('all');
        expect(s.querySelector('[data-feed-view="circles"]').textContent).toBe('Circle feed');
    });
});

describe('<feed-switch>', () => {
    const page = () => {
        const p = document.createElement('training-page');
        p.innerHTML = '<feed-switch></feed-switch>';
        document.body.append(p);
        return p;
    };

    test('My feed first; the choice is remembered', () => {
        const p = page();
        expect(p.getAttribute('data-feed')).toBe('mine');
        p.querySelector('[data-feed-view="circles"]').click();
        expect(p.getAttribute('data-feed')).toBe('circles');
        expect(mockRefresh).toHaveBeenCalledTimes(1);
        expect(page().getAttribute('data-feed')).toBe('circles');
    });

    test('without a circle: no switch, and the rider\'s own feed whatever was chosen', () => {
        page().querySelector('[data-feed-view="circles"]').click();
        mockState.circles = [];
        const p = page();
        expect(p.querySelector('feed-switch').hidden).toBe(true);
        expect(p.getAttribute('data-feed')).toBe('mine');
    });
});
