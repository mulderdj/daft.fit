// @ts-check
//
// The Android app in full screen: the ride header moves up into the band the
// status bar left, and keeps clear of the camera hole itself. The native
// Cutout plugin (android/.../CutoutPlugin.java) says where the hole is; the
// icon it would cover moves aside (into the header's free space), and when
// there is no room the header goes just below the hole.
//

import { registerPlugin } from '@capacitor/core';

/** @type {any} */
const Cutout = registerPlugin('Cutout');

const MARGIN = 6;   // px of air around the hole

/** @typedef {{left: number, top: number, right: number, bottom: number}} Box */

/**
 * The camera holes at the top of the screen, from the plugin's answer.
 * @param {{rects?: Box[], height?: number}} c
 * @returns {Box[]}
 */
function topHoles({rects = [], height = 0} = {}) {
    return rects.filter(r => r.top <= 1 && (!(height > 0) || r.bottom < height * 0.2));
}

/**
 * Landscape side camera holes, returning horizontal padding needed on left/right.
 * @param {{rects?: Box[], width?: number}} c
 * @returns {{left: number, right: number}}
 */
function sideHoles({rects = [], width = 0} = {}) {
    let left = 0, right = 0;
    for(const r of rects) {
        if(r.left <= 1 && (!(width > 0) || r.right < width * 0.2)) {
            left = Math.max(left, Math.ceil(r.right));
        }
        if(width > 0 && r.right >= width - 1 && r.left > width * 0.8) {
            right = Math.max(right, Math.ceil(width - r.left));
        }
    }
    return {left, right};
}

/** @param {Box} a @param {Box} b */
function overlaps(a, b) {
    return a.left < b.right + MARGIN && a.right > b.left - MARGIN &&
           a.top < b.bottom + MARGIN && a.bottom > b.top - MARGIN;
}

// the header's icons in its row: not the hidden or floating ones (the screen hint)
/** @param {HTMLElement} header */
function items(header) {
    return /** @type {HTMLElement[]} */ ([...header.children]).filter(el => {
        const cs = getComputedStyle(el);
        return el.getBoundingClientRect().width > 0 && cs.position !== 'absolute' && cs.position !== 'fixed' &&
               cs.visibility !== 'hidden' && cs.display !== 'none';
    });
}

/** @param {HTMLElement} header @param {Box[]} holes */
function fits(header, holes) {
    if(header.scrollWidth > header.clientWidth + 1) return false;
    return !items(header).some(el => holes.some(h => overlaps(el.getBoundingClientRect(), h)));
}

/** @param {HTMLElement} header */
function reset(header) {
    header.style.removeProperty('padding-top');
    for(const el of header.children) {
        /** @type {HTMLElement} */ (el).style.removeProperty('margin-left');
        /** @type {HTMLElement} */ (el).style.removeProperty('margin-right');
    }
}

/**
 * Keep the header's icons clear of the camera holes: the icon a hole covers
 * moves past it, to the right (left of the screen's middle) or to the left
 * (right of it), using the header's free space; if that does not fit, the
 * header goes just below the holes.
 *
 * @param {HTMLElement} header
 * @param {Box[]} holes in viewport pixels
 */
function fitAroundHoles(header, holes) {
    reset(header);
    if(!holes.length || fits(header, holes)) return 'clear';

    const mid = header.getBoundingClientRect().left + header.clientWidth / 2;
    for(const hole of holes) {
        const hit = items(header).find(el => overlaps(el.getBoundingClientRect(), hole));
        if(!hit) continue;
        const r = hit.getBoundingClientRect();
        const cs = getComputedStyle(hit);
        if((hole.left + hole.right) / 2 < mid) {
            hit.style.marginLeft = `${(parseFloat(cs.marginLeft) || 0) + (hole.right + MARGIN - r.left)}px`;
        } else {
            hit.style.marginRight = `${(parseFloat(cs.marginRight) || 0) + (r.right - (hole.left - MARGIN))}px`;
        }
    }
    if(fits(header, holes)) return 'beside';

    reset(header);
    const top = Math.min(...items(header).map(el => el.getBoundingClientRect().top));
    const below = Math.max(...holes.map(h => h.bottom)) + MARGIN - top;
    if(below > 0) header.style.paddingTop = `${Math.ceil(below)}px`;
    return 'below';
}

async function applyCutout() {
    const header = /** @type {HTMLElement | null} */ (document.querySelector('.ride__header'));
    try {
        const info = await Cutout.get();
        const sides = sideHoles(info);
        if(sides.left > 0) document.documentElement.style.setProperty('--cutout-left', `${sides.left}px`);
        else document.documentElement.style.removeProperty('--cutout-left');
        if(sides.right > 0) document.documentElement.style.setProperty('--cutout-right', `${sides.right}px`);
        else document.documentElement.style.removeProperty('--cutout-right');

        if(!header) return;
        if(!document.body.classList.contains('is-app-full')) { reset(header); return; }
        fitAroundHoles(header, topHoles(info));
    } catch(e) {
        console.warn(':native :cutout', e);
    }
}

/**
 * Export a Blob via the Android FileProvider share sheet.
 * @param {Blob} blob
 * @param {string} name
 * @param {string} mimeType
 */
async function shareNativeFile(blob, name, mimeType) {
    const buf = new Uint8Array(await blob.arrayBuffer());
    let bin = '';
    const chunk = 0x8000;
    for(let i = 0; i < buf.length; i += chunk) {
        bin += String.fromCharCode(...buf.subarray(i, i + chunk));
    }
    await Cutout.shareFile({name, mimeType, data: btoa(bin)});
}

function startCutout() {
    document.documentElement.classList.add('is-native-app');
    let queued = false;
    const again = () => {
        if(queued) return;
        queued = true;
        requestAnimationFrame(() => { queued = false; applyCutout(); });
    };
    window.addEventListener('resize', again);            // turning the phone moves the hole
    window.addEventListener('app:fullscreen', again);
    // icons come and go (the sensor tray), so look again when the header changes
    const watch = () => {
        const header = document.querySelector('.ride__header');
        if(!header) return;
        new MutationObserver(again).observe(header, {childList: true, subtree: true, attributes: true, attributeFilter: ['hidden']});
    };
    if(document.readyState === 'loading') document.addEventListener('DOMContentLoaded', watch, {once: true});
    else watch();
}

export { topHoles, sideHoles, fitAroundHoles, applyCutout, startCutout, shareNativeFile };
