// @ts-check
//
// A post's or ride's pictures as one small square you can swipe through, dots
// below: its photos first, then the route (on the map, its height profile laid
// over the foot), then any other picture (a challenge's). A tap on a photo
// opens it full screen, with the others a swipe or arrow away.
//
//   mediaHtml(key, {photos, track, art, badge})    the strip's markup (nothing when empty)
//   fillMedia(root, key, {photos, track, urlOf})   loads its photos and route
//   openPhotoViewer(photos, start, urlOf)          full screen

import { t } from '../i18n/index.js';
import { esc } from './training/format.js';

/** @typedef {{sha256: string, key: string, w: number, h: number}} Photo */

/** @typedef {{lat: number, lon: number, altitude?: number | null}} TrackPoint */

/**
 * @param {string} key which strip, for fillMedia
 * @param {{photos?: Photo[], track?: boolean, art?: string, badge?: string}} what track: a route slide after the photos;
 *   art: one more picture (markup, already safe); badge: a small mark in its corner (markup, already safe)
 */
function mediaHtml(key, {photos = [], track = false, art = '', badge = ''}) {
    const n = photos.length + (track ? 1 : 0) + (art ? 1 : 0);
    if(!n) return '';
    const map = track ? `<button type="button" class="ms-slide ms-slide--map" data-ms-map aria-label="${esc(t('media.route'))}"><span class="ms-map" data-ms-mapbox></span></button>` : '';
    const pics = photos.map((p, j) => `<button type="button" class="ms-slide" data-ms-photo="${j}" aria-label="${esc(t('media.photoOf', {n: j + 1, of: photos.length}))}">
        <img data-ms-img="${j}" width="${p.w}" height="${p.h}" alt=""></button>`).join('');
    const extra = art ? `<span class="ms-slide ms-slide--art" data-ms-art>${art}</span>` : '';
    return `<div class="ms" data-media="${esc(key)}">
        <div class="ms-track" data-ms-track>${pics}${map}${extra}</div>
        ${badge ? `<span class="ms-badge" aria-hidden="true">${badge}</span>` : ''}
        ${n > 1 ? `<span class="ms-dots" aria-hidden="true">${Array.from({length: n}, (_, j) => `<i${j ? '' : ' class="is-on"'}></i>`).join('')}</span>` : ''}
    </div>`;
}

/**
 * A route as a line in a square, north up.
 * @param {Array<{lat: number, lon: number}>} points
 */
function trackSvg(points) {
    const pts = points.filter(p => Number.isFinite(p.lat) && Number.isFinite(p.lon) && !(p.lat === 0 && p.lon === 0));
    if(pts.length < 2) return '';
    const step = Math.max(1, Math.floor(pts.length / 400));
    const k = Math.cos((pts[Math.floor(pts.length / 2)].lat * Math.PI) / 180);
    const xy = pts.filter((_, i) => i % step === 0 || i === pts.length - 1).map(p => [p.lon * k, -p.lat]);
    const xs = xy.map(p => p[0]), ys = xy.map(p => p[1]);
    const minX = Math.min(...xs), minY = Math.min(...ys);
    const span = Math.max(Math.max(...xs) - minX, Math.max(...ys) - minY) || 1;
    const S = 100, pad = 8, f = (S - 2 * pad) / span;
    const ox = (S - (Math.max(...xs) - minX) * f) / 2, oy = (S - (Math.max(...ys) - minY) * f) / 2;
    const d = xy.map(([x, y], i) => `${i ? 'L' : 'M'}${(ox + (x - minX) * f).toFixed(1)},${(oy + (y - minY) * f).toFixed(1)}`).join('');
    const [sx, sy] = d.slice(1).split('L')[0].split(',');
    return `<svg class="ms-route" viewBox="0 0 ${S} ${S}" role="img" aria-label="${esc(t('media.route'))}"><path d="${d}" fill="none" vector-effect="non-scaling-stroke"></path><circle cx="${sx}" cy="${sy}" r="3"></circle></svg>`;
}

/**
 * A route's height profile, from its lowest point, as a filled line: laid over
 * the foot of the map. Nothing when the route has no heights.
 * @param {TrackPoint[]} points
 */
function profileSvg(points) {
    const alts = points.map(p => p.altitude).filter(a => typeof a === 'number' && Number.isFinite(a));
    if(alts.length < 2) return '';
    const step = Math.max(1, Math.floor(alts.length / 120));
    const v = alts.filter((_, i) => i % step === 0 || i === alts.length - 1);
    const lo = Math.min(...v), span = Math.max(1, Math.max(...v) - lo);
    if(Math.max(...v) - lo < 1) return '';
    const w = v.length - 1, h = 32;
    const pts = v.map((y, i) => `${i},${(h - ((y - lo) / span) * (h - 2)).toFixed(1)}`).join(' ');
    return `<svg class="ms-profile" viewBox="0 0 ${w} ${h}" preserveAspectRatio="none" aria-hidden="true"><polygon points="0,${h} ${pts} ${w},${h}"></polygon><polyline points="${pts}" vector-effect="non-scaling-stroke"></polyline></svg>`;
}

/** @type {Map<string, Promise<TrackPoint[]>>} */
const tracks = new Map();

/**
 * Loads a strip: its photos, and its route once it scrolls into view.
 * @param {ParentNode} root
 * @param {string} key
 * @param {{photos?: Photo[], track?: {id: string, load: () => Promise<TrackPoint[]>} | null, urlOf: (p: Photo) => Promise<string>}} what
 */
function fillMedia(root, key, {photos = [], track = null, urlOf}) {
    const strip = root.querySelector(`[data-media="${key}"]`);
    if(!strip) return;
    for(const img of /** @type {NodeListOf<HTMLImageElement>} */ (strip.querySelectorAll('img[data-ms-img]'))) {
        const p = photos[Number(img.getAttribute('data-ms-img'))];
        if(p) urlOf(p).then(url => { img.src = url; }, () => img.closest('.ms-slide')?.classList.add('is-broken'));
    }
    const box = strip.querySelector('[data-ms-mapbox]');
    if(box && track) {
        const draw = () => {
            let got = tracks.get(track.id);
            if(!got) { got = track.load(); tracks.set(track.id, got); got.catch(() => tracks.delete(track.id)); }
            got.then(pts => {
                // on the map where the app has one (the feed), else the line alone
                const good = pts.filter(p => Number.isFinite(p.lat) && Number.isFinite(p.lon) && !(p.lat === 0 && p.lon === 0));
                const onMap = typeof customElements !== 'undefined' && !!customElements.get('route-map') && good.length > 1;
                const profile = profileSvg(pts);
                box.innerHTML = `${onMap ? '<route-map class="ms-rmap" preview></route-map>' : trackSvg(pts)}${profile}`;
                const map = /** @type {any} */ (box.querySelector('route-map'));
                // the height profile over the foot (feed.css: 36 %): the route fitted above it
                if(map && profile) map.fitBottom = 0.36;
                map?.setTrack({points: good});
                map?.setMetric?.('none');   // one line: the height is below it
            }, () => box.closest('.ms-slide')?.classList.add('is-broken'));
        };
        if(typeof IntersectionObserver === 'function') {
            const io = new IntersectionObserver(entries => { if(entries.some(e => e.isIntersecting)) { io.disconnect(); draw(); } });
            io.observe(box);
        } else draw();
    }
    const scroller = /** @type {HTMLElement | null} */ (strip.querySelector('[data-ms-track]'));
    const dots = strip.querySelector('.ms-dots');
    if(scroller && dots) {
        scroller.addEventListener('scroll', () => {
            const at = Math.round(scroller.scrollLeft / Math.max(1, scroller.clientWidth));
            [...dots.children].forEach((d, j) => d.classList.toggle('is-on', j === at));
        }, {passive: true});
    }
}

/**
 * The photos full screen, from `start`: arrows, keys and Escape.
 * @param {Photo[]} photos @param {number} start @param {(p: Photo) => Promise<string>} urlOf
 * @returns {HTMLDialogElement}
 */
function openPhotoViewer(photos, start, urlOf) {
    document.querySelector('dialog.pv')?.remove();
    const d = document.createElement('dialog');
    d.className = 'pv';
    d.setAttribute('aria-label', t('media.viewer'));
    let at = Math.max(0, Math.min(photos.length - 1, start));
    const many = photos.length > 1;
    d.innerHTML = `<img class="pv-img" alt="">
        <p class="pv-count" aria-live="polite"></p>
        ${many ? `<button type="button" class="btn btn--icon pv-prev" data-pv="prev" aria-label="${esc(t('media.prev'))}"><svg aria-hidden="true"><use href="#icon-chevron_left"></use></svg></button>
        <button type="button" class="btn btn--icon pv-next" data-pv="next" aria-label="${esc(t('media.next'))}"><svg aria-hidden="true"><use href="#icon-chevron_right"></use></svg></button>` : ''}
        <button type="button" class="btn btn--icon pv-close" data-pv="close" aria-label="${esc(t('common.close'))}"><svg aria-hidden="true"><use href="#icon-close"></use></svg></button>`;
    const img = /** @type {HTMLImageElement} */ (d.querySelector('.pv-img'));
    const count = /** @type {HTMLElement} */ (d.querySelector('.pv-count'));
    const show = () => {
        const p = photos[at];
        img.removeAttribute('src');
        img.alt = t('media.photoOf', {n: at + 1, of: photos.length});
        count.textContent = many ? `${at + 1} / ${photos.length}` : '';
        urlOf(p).then(url => { if(photos[at] === p) img.src = url; }, () => {});
    };
    const go = (/** @type {number} */ by) => { at = (at + by + photos.length) % photos.length; show(); };
    const close = () => { if(d.open) d.close?.(); d.remove(); };
    d.addEventListener('click', e => {
        const act = /** @type {Element} */ (e.target).closest?.('[data-pv]')?.getAttribute('data-pv');
        if(act === 'prev') go(-1);
        else if(act === 'next') go(1);
        else if(act === 'close' || e.target === d) close();
    });
    d.addEventListener('keydown', e => {
        if(e.key === 'ArrowLeft' && many) go(-1);
        else if(e.key === 'ArrowRight' && many) go(1);
    });
    d.addEventListener('close', () => d.remove());
    // a swipe left or right on a phone
    let x0 = null;
    d.addEventListener('pointerdown', e => { x0 = e.clientX; });
    d.addEventListener('pointerup', e => { if(x0 !== null && many && Math.abs(e.clientX - x0) > 50) go(e.clientX < x0 ? 1 : -1); x0 = null; });
    document.body.append(d);
    if(typeof d.showModal === 'function') d.showModal(); else d.setAttribute('open', '');
    show();
    return d;
}

export { mediaHtml, fillMedia, openPhotoViewer, trackSvg, profileSvg };
