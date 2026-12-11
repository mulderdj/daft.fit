// @ts-check
//
// The rider's profile photo in their circles: sent (encrypted) to each circle
// they are in, again when it changes, taken away when they remove it or turn
// the switch off (Settings > Sharing). On by default. Per rider.

import { shareCircles } from '../daft-backend/index.js';
import { riders } from '../riders.js';
import { isValidAvatar } from '../avatar.js';
import { LocalStorageItem } from '../storage/local-storage.js';
import { xf } from '../functions.js';

const choice = LocalStorageItem({key: 'circles:avatar', fallback: 'on', isValid: (/** @type {unknown} */ v) => v === 'on' || v === 'off'});

/** Whether the rider's photo goes to their circles. */
function sharesAvatar() {
    try { return choice.get() !== 'off'; } catch { return true; }
}

/** @type {Promise<unknown>} one at a time */
let running = Promise.resolve();

/** Puts the photo (or none) in the circles where it isn't yet. */
function syncCircleAvatar() {
    running = running.then(async () => {
        const photo = sharesAvatar() ? riders.current()?.avatar : null;
        try { await shareCircles.setProfile(isValidAvatar(photo) ? /** @type {string} */ (photo) : null); }
        catch(e) { console.warn(':circles :avatar', e instanceof Error ? e.message : ''); }
    });
    return running;
}

/** @param {boolean} on */
function setSharesAvatar(on) {
    choice.set(on ? 'on' : 'off');
    return syncCircleAvatar();
}

if(typeof window !== 'undefined') {
    window.addEventListener('riders:changed', () => { syncCircleAvatar(); });
    // a circle joined (or a new key): it hears of the photo too
    xf.sub('circles:changed', () => { syncCircleAvatar(); });
}

export { sharesAvatar, setSharesAvatar, syncCircleAvatar };
