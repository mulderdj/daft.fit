/**
 * @jest-environment jsdom
 */
// Sharing settings: suggested public servers are offered, never saved until the rider says so.
const mockSet = jest.fn(() => ({problems: []}));
const mockEndpoints = {relays: ['wss://my.relay'], blossom: [], onlyMyHosts: true, peerRelays: true};
jest.mock('../../src/daft-backend/index.js', () => {
    const {defaultShareSettings} = jest.requireActual('../../src/daft-protocol/share-privacy.ts');
    return {
        sharing: {getEndpoints: () => mockEndpoints, setEndpoints: (...a) => mockSet(...a), outbox: {list: () => []}, flush: async () => {}},
        sharePosts: {getSettings: () => defaultShareSettings(), setSettings: x => x},
    };
});

import { setLocale } from '../../src/i18n/index.js';
import { SUGGESTED_ENDPOINTS } from '../../src/daft-protocol/share-endpoints.js';
import '../../src/views/sharing-settings.js';

test('Use suggested servers fills the fields beside the rider\'s own, and only Save stores them', () => {
    setLocale('en');
    const el = document.createElement('sharing-settings');
    document.body.append(el);
    el.querySelector('[data-sharing-act="suggest"]').click();
    const relays = el.querySelector('[name="relays"]').value.split('\n');
    expect(relays).toEqual(['wss://my.relay', ...SUGGESTED_ENDPOINTS.relays]);
    expect(el.querySelector('[name="blossom"]').value.split('\n')).toEqual([...SUGGESTED_ENDPOINTS.blossom]);
    expect(el.querySelector('[data-suggest-note]').textContent).toContain('Nothing is sent until you do');
    expect(mockSet).not.toHaveBeenCalled();
    el.querySelector('[data-sharing-act="suggest"]').click();   // twice adds nothing twice
    expect(el.querySelector('[name="relays"]').value.split('\n')).toHaveLength(relays.length);
    el.querySelector('[data-sharing-form="endpoints"]').dispatchEvent(new Event('submit', {bubbles: true, cancelable: true}));
    expect(mockSet).toHaveBeenCalledWith({relays, blossom: [...SUGGESTED_ENDPOINTS.blossom], onlyMyHosts: true, peerRelays: true});
});

test('the switches table has a Mutual column beside Training circle and Public', () => {
    setLocale('en');
    const el = document.createElement('sharing-settings');
    document.body.append(el);
    expect([...el.querySelectorAll('.rm--table thead th')].map(th => th.textContent)).toEqual(['', 'Training circle', 'Mutual', 'Public']);
    expect(el.querySelector('[data-share-switch="mutual:gps"]').checked).toBe(false);
    el.remove();
});
