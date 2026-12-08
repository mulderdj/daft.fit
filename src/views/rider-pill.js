// @ts-check
//
// Where the athlete pill (<rider-menu>) sits: in .ride__header on the Ride
// page, and in the active page's [data-rider-slot] everywhere else. You shows
// the photo itself, so there the pill waits in the Feed header, out of sight.
//
//   startRiderPill()    once at start: follows the page on screen
//   placeRiderMenu()    after a page draws a new slot
//

import { xf } from '../functions.js';

const SLOT_PAGES = new Set(['training', 'plan', 'progress', 'workouts', 'settings', 'analysis']);
let page = null;
/** @type {HTMLElement | null} */
let cachedMenu = null;
// the page on screen (the last one announced, else the one shown)
const pageNow = () => page ?? document.querySelector('.page.active')?.getAttribute('page') ?? null;

function placeRiderMenu(explicitPage = null) {
    const menu = document.getElementById('rider-menu') ?? cachedMenu;
    if(!menu) return;
    cachedMenu = menu;
    if(typeof explicitPage === 'string' && explicitPage) page = explicitPage;
    const active = explicitPage ?? pageNow();
    let slot = null;
    if(!active || active === 'home') {
        slot = document.querySelector('#home-page .ride__header');
    } else {
        const target = SLOT_PAGES.has(active) ? active : 'training';
        slot = document.querySelector(`.page[page="${target}"] [data-rider-slot]`)
            ?? document.querySelector(`#${target}-page [data-rider-slot]`);
        if(!slot && !customElements.get('training-page')) {
            customElements.whenDefined('training-page').then(() => requestAnimationFrame(() => placeRiderMenu()));
            return;
        }
        if(!slot) slot = document.querySelector('#home-page .ride__header');
    }
    if(!slot || menu.parentElement === slot) return;
    if(slot.matches('.ride__header')) slot.prepend(menu);
    else slot.append(menu);
}

function startRiderPill() {
    xf.sub('db:page', p => {
        const next = typeof p === 'string' ? p : p?.page;
        if(next) page = next;
        placeRiderMenu();
    });
    window.addEventListener('riders:changed', () => placeRiderMenu());
    placeRiderMenu();
}

export { startRiderPill, placeRiderMenu };
