/**
 * @jest-environment jsdom
 */
import './training/fake-idb.js';
import { MAX_AVATAR_LEN, isValidAvatar } from '../src/avatar.js';
import { riders } from '../src/riders.js';
import '../src/views/rider-menu.js';
import '../src/views/athlete-profile.js';
import '../src/views/athletes-panel.js';

const VALID_PNG = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';
const VALID_WEBP = 'data:image/webp;base64,UklGRh4AAABXRUJQVlA4TBEAAAAvAAAAAAfQ//73v/+BiOh/AAA=';
const VALID_JPEG = 'data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/wAALCAABAAEBAREA/8QAFAABAAAAAAAAAAAAAAAAAAAACf/EABQQAQAAAAAAAAAAAAAAAAAAAAD/2gAIAQEAAD8AVN//2Q==';

describe('isValidAvatar', () => {
    test('accepts valid jpeg, png, and webp base64 data URLs within MAX_AVATAR_LEN', () => {
        expect(isValidAvatar(VALID_PNG)).toBe(true);
        expect(isValidAvatar(VALID_WEBP)).toBe(true);
        expect(isValidAvatar(VALID_JPEG)).toBe(true);

        const prefix = 'data:image/webp;base64,';
        const exactMax = prefix + 'A'.repeat(MAX_AVATAR_LEN - prefix.length);
        expect(exactMax.length).toBe(MAX_AVATAR_LEN);
        expect(isValidAvatar(exactMax)).toBe(true);
    });

    test('rejects svg, external URLs, scripts, oversized strings, and non-strings', () => {
        const prefix = 'data:image/webp;base64,';
        const tooLong = prefix + 'A'.repeat(MAX_AVATAR_LEN - prefix.length + 1);
        const bad = [
            null,
            undefined,
            123,
            {},
            '',
            'data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=',
            'data:image/gif;base64,R0lGODlhAQABAIAAAP///wAAACH5BAEAAAAALAAAAAABAAEAAAICRAEAOw==',
            'https://example.com/avatar.png',
            'javascript:alert(1)',
            'data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==',
            'data:image/png;base64,',
            'data:image/png;base64,not valid!@#',
            tooLong,
        ];
        for(const val of bad) {
            expect(isValidAvatar(val)).toBe(false);
        }
    });
});

describe('riders.setAvatar', () => {
    afterEach(() => {
        riders.setAvatar(riders.current().id, null);
    });

    test('persists a valid avatar in auuki:riders, dispatches riders:changed, and clears with null', () => {
        const id = riders.current().id;
        const onChanged = jest.fn();
        window.addEventListener('riders:changed', onChanged);
        try {
            riders.setAvatar(id, VALID_WEBP);
            expect(riders.current().avatar).toBe(VALID_WEBP);
            const saved = JSON.parse(localStorage.getItem('auuki:riders'));
            expect(saved.riders.find(r => r.id === id).avatar).toBe(VALID_WEBP);
            expect(onChanged).toHaveBeenCalledTimes(1);

            riders.setAvatar(id, null);
            expect(riders.current().avatar).toBeUndefined();
            const cleared = JSON.parse(localStorage.getItem('auuki:riders'));
            expect(cleared.riders.find(r => r.id === id).avatar).toBeUndefined();
            expect(onChanged).toHaveBeenCalledTimes(2);
        } finally {
            window.removeEventListener('riders:changed', onChanged);
        }
    });

    test('throws on invalid avatar values', () => {
        const id = riders.current().id;
        expect(() => riders.setAvatar(id, 'data:image/svg+xml;base64,PHN2Zz4=')).toThrow(/Invalid avatar/);
        expect(() => riders.setAvatar(id, 'https://example.com/a.jpg')).toThrow(/Invalid avatar/);
    });
});

describe('athlete photo rendering', () => {
    beforeEach(() => {
        riders.setAvatar(riders.current().id, null);
    });

    afterEach(() => {
        riders.setAvatar(riders.current().id, null);
        jest.restoreAllMocks();
        document.body.innerHTML = '';
    });

    test('pill, profile and athletes list show the initial, then the photo, and Remove photo clears it', () => {
        document.body.innerHTML = '<rider-menu></rider-menu><athlete-profile></athlete-profile><athletes-panel></athletes-panel>';
        const pill = document.querySelector('rider-menu');
        const profile = document.querySelector('athlete-profile');
        const list = document.querySelector('athletes-panel');

        // Initially shows initial letter and no Remove photo button
        expect(pill.querySelector('.rm--pill .rm--avatar img')).toBeNull();
        expect(pill.querySelector('.rm--pill .rm--avatar').textContent.trim()).toBe('A');
        expect(profile.querySelector('.rm--avatar img')).toBeNull();
        expect(profile.querySelector('[data-act="remove-avatar"]')).toBeNull();

        // Set avatar: every view follows riders:changed
        riders.setAvatar(riders.current().id, VALID_PNG);
        window.dispatchEvent(new Event('riders:changed'));

        const pillImg = pill.querySelector('.rm--pill .rm--avatar img.rm--avatar-img');
        expect(pillImg).not.toBeNull();
        expect(pillImg.getAttribute('src')).toBe(VALID_PNG);
        const profileImg = profile.querySelector('.rm--card .rm--avatar img.rm--avatar-img');
        expect(profileImg).not.toBeNull();
        expect(profileImg.getAttribute('src')).toBe(VALID_PNG);
        expect(profile.querySelector('[data-act="remove-avatar"]')).not.toBeNull();
        const rowImg = list.querySelector('.rm--row .rm--avatar img.rm--avatar-img');
        expect(rowImg).not.toBeNull();

        // Clicking Remove photo clears the avatar and reverts to initial
        profile.querySelector('[data-act="remove-avatar"]').click();
        window.dispatchEvent(new Event('riders:changed'));
        expect(riders.current().avatar).toBeUndefined();
        expect(pill.querySelector('.rm--pill .rm--avatar img')).toBeNull();
        expect(profile.querySelector('.rm--card .rm--avatar img')).toBeNull();
        expect(profile.querySelector('[data-act="remove-avatar"]')).toBeNull();
    });
});
