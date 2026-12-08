/**
 * @jest-environment jsdom
 */
const mockPlatform = {android: false};
jest.mock('../../src/platform/index.js', () => ({get platform() { return mockPlatform; }}));
jest.mock('../../src/views/phone-connect.js', () => ({}));
jest.mock('../../src/views/computer-connect.js', () => ({}));
jest.mock('../../src/views/connected-computers.js', () => ({}));
jest.mock('../../src/views/your-phone.js', () => ({}));
jest.mock('../../src/views/ai-access.js', () => ({}));
jest.mock('../../src/views/phone-requests.js', () => ({}));
jest.mock('../../src/views/sharing-settings.js', () => ({}));
jest.mock('../../src/views/account-backup.js', () => ({}));

import { xf } from '../../src/functions.js';
import { showSettingsSection } from '../../src/views/settings-sections.js';
import { pageFromHash, settingsSectionFromHash } from '../../src/views/navigation.js';

afterEach(() => { document.body.innerHTML = ''; mockPlatform.android = false; });

function page(active = false) {
    document.body.innerHTML = `<div id="settings-page" class="page${active ? ' active' : ''}" page="settings">
        <section data-settings-section="devices"><page-mount page="settings"><template><b class="live">x</b></template></page-mount></section>
    </div>`;
    return document.querySelector('page-mount');
}

describe('<page-mount>', () => {
    test('stamps its template only while its page is on screen', () => {
        const m = page(false);
        expect(m.querySelector('.live')).toBeNull();
        xf.dispatch('db:page', {page: 'settings'});
        expect(m.querySelectorAll('.live')).toHaveLength(1);
        xf.dispatch('db:page', {page: 'settings'});
        expect(m.querySelectorAll('.live')).toHaveLength(1);
        xf.dispatch('db:page', {page: 'home'});
        expect(m.querySelector('.live')).toBeNull();
        expect(m.querySelector('template')).not.toBeNull();
    });

    test('mounts at once when its page is already shown', () => {
        const m = page(true);
        expect(m.querySelectorAll('.live')).toHaveLength(1);
    });
});

describe('<sync-settings>', () => {
    test('the phone gets its requests and computers, other platforms "Your phone"', () => {
        mockPlatform.android = true;
        document.body.innerHTML = '<sync-settings></sync-settings>';
        expect([...document.querySelector('sync-settings').children].map(c => c.localName))
            .toEqual(['phone-requests', 'connected-computers', 'computer-connect']);
        mockPlatform.android = false;
        document.body.innerHTML = '<sync-settings></sync-settings>';
        expect([...document.querySelector('sync-settings').children].map(c => c.localName))
            .toEqual(['your-phone', 'phone-connect']);
    });
});

describe('Settings sections', () => {
    test('#settings/<section> opens Settings', () => {
        expect(pageFromHash('#settings/devices')).toBe('settings');
        expect(pageFromHash('#Settings/Account')).toBe('settings');
        expect(pageFromHash('#settings')).toBe('settings');
        expect(settingsSectionFromHash('#settings/account')).toBe('account');
        expect(settingsSectionFromHash('#settings')).toBeNull();
        expect(settingsSectionFromHash('#settings/a/b')).toBeNull();
    });

    test('showSettingsSection scrolls to a known section only', async () => {
        page(true);
        const sec = document.querySelector('[data-settings-section="devices"]');
        sec.scrollIntoView = jest.fn();
        expect(showSettingsSection('devices')).toBe(true);
        expect(showSettingsSection('nope')).toBe(false);
        await new Promise(r => requestAnimationFrame(r));
        expect(sec.scrollIntoView).toHaveBeenCalledTimes(1);
    });
});
