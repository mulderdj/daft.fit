/**
 * @jest-environment jsdom
 */
// A tile's pictures: route then photos in one scrolling thumbnail, and the photos full screen.
import { setLocale } from '../../src/i18n/index.js';
import { mediaHtml, fillMedia, trackSvg, profileSvg, openPhotoViewer } from '../../src/views/media-strip.js';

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

test('the viewer: one slide a photo, opened at the one tapped, its neighbours loaded', async () => {
    const urlOf = jest.fn(async p => `blob:${p.sha256[0]}`);
    const d = openPhotoViewer([pic(1), pic(2), pic(3), pic(4)], 2, urlOf);
    await tick();
    expect(d.querySelectorAll('.pv-track .pv-slide')).toHaveLength(4);
    expect(d.querySelector('.pv-count').textContent).toBe('3 / 4');
    const src = () => [...d.querySelectorAll('.pv-img')].map(i => i.getAttribute('src'));
    expect(src()).toEqual([null, 'blob:2', 'blob:3', 'blob:4']);
    expect(d.querySelector('[data-pv-img="0"]').getAttribute('alt')).toBe('Photo 1 of 4');
});

test('the viewer: arrow keys and buttons step and stop at the ends; close removes it', async () => {
    const d = openPhotoViewer([pic(1), pic(2), pic(3)], 2, async p => `blob:${p.sha256[0]}`);
    const track = d.querySelector('[data-pv-track]');
    const to = [];
    track.scrollTo = o => to.push(o);
    const count = () => d.querySelector('.pv-count').textContent;
    d.dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowRight'}));
    expect(count()).toBe('3 / 3');
    expect(to).toHaveLength(0);
    d.dispatchEvent(new KeyboardEvent('keydown', {key: 'ArrowLeft'}));
    expect(count()).toBe('2 / 3');
    expect(to.at(-1).behavior).toBe('smooth');
    d.querySelector('[data-pv="prev"]').click();
    expect(count()).toBe('1 / 3');
    d.querySelector('[data-pv="prev"]').click();
    expect(count()).toBe('1 / 3');
    d.querySelector('[data-pv="next"]').click();
    expect(count()).toBe('2 / 3');
    await tick();
    expect(d.querySelector('[data-pv-img="0"]').getAttribute('src')).toBe('blob:1');
    d.querySelector('[data-pv="close"]').click();
    expect(document.querySelector('dialog.pv')).toBeNull();
});

test('the viewer: a swipe moves the counter once the track rests', async () => {
    const d = openPhotoViewer([pic(1), pic(2), pic(3)], 0, async p => `blob:${p.sha256[0]}`);
    const track = d.querySelector('[data-pv-track]');
    Object.defineProperty(track, 'clientWidth', {value: 400});
    Object.defineProperty(track, 'scrollLeft', {value: 790, configurable: true});
    track.dispatchEvent(new Event('scrollend'));
    expect(d.querySelector('.pv-count').textContent).toBe('3 / 3');
    await tick();
    expect(d.querySelector('[data-pv-img="1"]').getAttribute('src')).toBe('blob:2');
    // a tap beside the photo closes it
    d.querySelector('[data-pv-slide="2"]').click();
    expect(document.querySelector('dialog.pv')).toBeNull();
});

test('the viewer: one photo has no counter and no arrows', () => {
    const d = openPhotoViewer([pic(1)], 0, async () => 'blob:x');
    expect(d.querySelector('.pv-count').textContent).toBe('');
    expect(d.querySelector('[data-pv="next"]')).toBeNull();
});

test('photos first, then the route, then another picture; a badge in the corner; dots, not a count', () => {
    document.body.innerHTML = mediaHtml('m5', {photos: [pic(1)], track: true, art: '<svg class="x"></svg>', badge: '<svg class="b"></svg>'});
    const kinds = [...document.querySelectorAll('.ms-slide')].map(s => (s.hasAttribute('data-ms-map') ? 'route' : s.hasAttribute('data-ms-art') ? 'art' : 'photo'));
    expect(kinds).toEqual(['photo', 'route', 'art']);
    expect(document.querySelector('.ms-badge svg.b')).not.toBeNull();
    expect(document.querySelectorAll('.ms-dots i')).toHaveLength(3);
    expect(document.querySelector('.ms-count')).toBeNull();
});

test('the height profile: from the lowest point, nothing without heights or on the flat', () => {
    expect(profileSvg([{lat: 1, lon: 1}, {lat: 2, lon: 2}])).toBe('');
    expect(profileSvg([{lat: 1, lon: 1, altitude: 100}, {lat: 2, lon: 2, altitude: 100}])).toBe('');
    const svg = profileSvg([{lat: 1, lon: 1, altitude: 100}, {lat: 2, lon: 2, altitude: 300}, {lat: 3, lon: 3, altitude: 200}]);
    expect(svg).toContain('class="ms-profile"');
    expect(svg.match(/<polyline points="([^"]+)"/)[1]).toBe('0,32.0 1,2.0 2,17.0');
});
