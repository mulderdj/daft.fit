/**
 * @jest-environment jsdom
 */
// A tile's pictures: route then photos in one scrolling thumbnail, and the photos full screen.
import { setLocale } from '../../src/i18n/index.js';
import { mediaHtml, fillMedia, trackSvg, openPhotoViewer } from '../../src/views/media-strip.js';

const pic = n => ({sha256: String(n).repeat(64), key: 'k', w: 800, h: 600});
const tick = () => new Promise(r => setTimeout(r, 0));
beforeEach(() => { document.body.innerHTML = ''; setLocale('en'); });

test('nothing to show: no strip; one photo: no counter', () => {
    expect(mediaHtml('m0', {})).toBe('');
    document.body.innerHTML = mediaHtml('m0', {photos: [pic(1)]});
    expect(document.querySelector('.ms-count')).toBeNull();
    expect(document.querySelector('[data-ms-photo="0"]').getAttribute('aria-label')).toBe('Photo 1 of 1');
});

test('the route is drawn from its track once loaded, and photos get their addresses', async () => {
    document.body.innerHTML = mediaHtml('m3', {photos: [pic(1), pic(2)], track: true});
    const load = jest.fn(async () => [{lat: 45.1, lon: 5.7}, {lat: 45.2, lon: 5.8}, {lat: 45.15, lon: 5.9}]);
    fillMedia(document, 'm3', {photos: [pic(1), pic(2)], track: {id: 'r1', load}, urlOf: async p => `blob:${p.sha256.slice(0, 1)}`});
    await tick(); await tick();
    expect(load).toHaveBeenCalledTimes(1);
    expect(document.querySelector('[data-ms-mapbox] svg.ms-route path').getAttribute('d')).toMatch(/^M[\d.]+,[\d.]+L/);
    expect([...document.querySelectorAll('img[data-ms-img]')].map(i => i.getAttribute('src'))).toEqual(['blob:1', 'blob:2']);
    // the same route on another tile is read once
    document.body.innerHTML += mediaHtml('m4', {track: true});
    fillMedia(document, 'm4', {track: {id: 'r1', load}, urlOf: async () => ''});
    await tick();
    expect(load).toHaveBeenCalledTimes(1);
});

test('a track with fewer than two good points draws nothing; the route fits the square', () => {
    expect(trackSvg([{lat: 0, lon: 0}, {lat: 45, lon: 5}])).toBe('');
    const d = trackSvg([{lat: 45, lon: 5}, {lat: 46, lon: 5}]).match(/d="([^"]+)"/)[1];
    const ys = d.split(/[ML]/).filter(Boolean).map(p => Number(p.split(',')[1]));
    expect(Math.min(...ys)).toBeGreaterThanOrEqual(8);
    expect(Math.max(...ys)).toBeLessThanOrEqual(92);
});

test('the viewer: arrow keys go round, Escape-like close removes it', async () => {
    const d = openPhotoViewer([pic(1), pic(2), pic(3)], 2, async p => `blob:${p.sha256[0]}`);
    await tick();
    expect(d.querySelector('.pv-count').textContent).toBe('3 / 3');
    expect(d.querySelector('.pv-img').getAttribute('src')).toBe('blob:3');
    d.dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowRight'}));
    expect(d.querySelector('.pv-count').textContent).toBe('1 / 3');
    d.dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowLeft'}));
    expect(d.querySelector('.pv-count').textContent).toBe('3 / 3');
    d.querySelector('[data-pv="close"]').click();
    expect(document.querySelector('dialog.pv')).toBeNull();
});
