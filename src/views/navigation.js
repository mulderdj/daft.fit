// @ts-check
//
// In-app overlay dismissal and page history stack (used by Android Back
// navigation and browser history integration).
//

import { xf } from '../functions.js';
import { rideFromHash } from './analysis/open-ride.js';

const MAX_STACK = 32;
/** @type {string[]} */
const pageStack = ['home'];
let currentPage = 'home';
let navigatingBack = false;
let fromHistory = false;
let initialSynced = false;
let started = false;

const PAGE_TO_HASH = {
    home: '#ride',
    training: '#feed',
    plan: '#plan',
    progress: '#progress',
    workouts: '#workouts',
    settings: '#settings',
    you: '#you',
};

const HASH_TO_PAGE = {
    '#ride': 'home',
    '#home': 'home',
    '#feed': 'training',
    '#training': 'training',
    '#plan': 'plan',
    '#progress': 'progress',
    '#workouts': 'workouts',
    '#workouts/editor': 'workouts',
    '#workouts/routes': 'workouts',
    '#settings': 'settings',
    '#you': 'you',
};

// a Settings section: #settings/devices, #settings/account, ...
/** @param {string} hash */
function settingsSectionFromHash(hash) {
    const m = /^#settings\/([a-z]+)$/.exec((hash ?? '').toLowerCase());
    return m ? m[1] : null;
}

// a You section, shown as its own view: #you/profile, #you/athletes, ...
/** @param {string} hash */
function youSectionFromHash(hash) {
    const m = /^#you\/([a-z]+)$/.exec((hash ?? '').toLowerCase());
    return m ? m[1] : null;
}

/** @param {string} hash */
function pageFromHash(hash) {
    if(!hash || hash.startsWith('#ride=')) return null;
    const key = hash.toLowerCase();
    if(settingsSectionFromHash(key)) return 'settings';
    if(youSectionFromHash(key)) return 'you';
    return HASH_TO_PAGE[key] ?? null;
}

/** @param {string} section '' for the list */
function showYouSection(section) {
    window.dispatchEvent(new CustomEvent('you:section', {detail: section}));
}

/** @param {string} page */
function hashForPage(page) {
    return PAGE_TO_HASH[page] ?? null;
}

/**
 * Dismiss the topmost open overlay (dialog, riding menu, fullscreen chart/map,
 * layout editor, or app fullscreen). Returns true if something was closed.
 * @returns {boolean}
 */
function closeTopOverlay() {
    if(typeof document === 'undefined') return false;

    const dialogs = [...document.querySelectorAll('dialog[open]')];
    if(dialogs.length > 0) {
        const top = /** @type {HTMLDialogElement} */ (dialogs[dialogs.length - 1]);
        const ant = top.closest('ant-device-request');
        if(ant) {
            xf.dispatch('ant:search:cancel');
        } else if(typeof top.close === 'function') {
            top.close();
        } else {
            top.removeAttribute('open');
        }
        return true;
    }

    const menuBar = /** @type {any} */ (document.querySelector('app-bar[data-menu-open]'));
    if(menuBar) {
        if(typeof menuBar.closeMenu === 'function') menuBar.closeMenu();
        else menuBar.removeAttribute('data-menu-open');
        return true;
    }

    const fullChart = /** @type {any} */ (document.querySelector('ride-chart.is-full'));
    if(fullChart && typeof fullChart.exitFull === 'function') {
        fullChart.exitFull();
        return true;
    }

    const fullMap = /** @type {any} */ (document.querySelector('route-map.is-full'));
    if(fullMap && typeof fullMap.exitFull === 'function') {
        fullMap.exitFull();
        return true;
    }

    const editingScreens = /** @type {any} */ (document.querySelector('ride-screens.is-editing'));
    if(editingScreens) {
        if(typeof editingScreens.cancel === 'function') editingScreens.cancel();
        else if(typeof editingScreens.done === 'function') editingScreens.done();
        return true;
    }

    const editingTraining = /** @type {any} */ (document.querySelector('.training.is-editing'));
    if(editingTraining) {
        const cancel = /** @type {HTMLElement | null} */ (document.querySelector('[data-tl="cancel"], .tl-edit [data-cancel]'));
        if(cancel) cancel.click();
        else editingTraining.classList.remove('is-editing');
        return true;
    }

    const chartMenu = /** @type {HTMLElement | null} */ (document.querySelector('.rc-chips.rc-menu:not([hidden])'));
    if(chartMenu) {
        chartMenu.hidden = true;
        return true;
    }

    if(document.body?.classList.contains('is-app-full')) {
        const fsBtn = /** @type {HTMLElement | null} */ (document.querySelector('[data-app-fullscreen]'));
        if(fsBtn) fsBtn.click();
        else document.body.classList.remove('is-app-full');
        return true;
    }

    return false;
}

/**
 * Step back: close topmost overlay if one is open, otherwise pop the page
 * stack, or return to 'home' if not at root. Returns true if handled.
 * @returns {boolean}
 */
function navigateBack() {
    if(closeTopOverlay()) return true;
    // an open You section steps back to the You list first
    if(currentPage === 'you' && typeof location !== 'undefined' && youSectionFromHash(location.hash)) {
        try { history.replaceState({page: 'you'}, '', '#you'); } catch(_) {}
        showYouSection('');
        return true;
    }
    // an open Settings section on a phone steps back to the Settings list
    // (from 900 px the list is a sidebar beside it: Back leaves Settings)
    if(currentPage === 'settings' && typeof location !== 'undefined' && settingsSectionFromHash(location.hash)
        && !(typeof matchMedia === 'function' && matchMedia('(min-width: 900px)').matches)) {
        try { history.replaceState({page: 'settings'}, '', '#settings'); } catch(_) {}
        window.dispatchEvent(new CustomEvent('settings:section', {detail: ''}));
        return true;
    }
    if(pageStack.length > 1) {
        pageStack.pop();
        const prev = pageStack[pageStack.length - 1];
        navigatingBack = true;
        xf.dispatch('ui:page-set', prev);
        return true;
    }
    const root = 'home';
    if(currentPage && currentPage !== root) {
        navigatingBack = true;
        pageStack.length = 0;
        pageStack.push(root);
        xf.dispatch('ui:page-set', root);
        return true;
    }
    return false;
}

function syncHistoryForPage(page) {
    if(typeof window === 'undefined' || typeof history === 'undefined') return;
    if(page === 'analysis') return;
    const hash = hashForPage(page);
    if(!hash) return;
    const currentHash = location.hash;
    // Keep #workouts/editor, #workouts/routes, #settings/<section> and #you/<section> when already there
    if((page === 'workouts' && ['#workouts/editor', '#workouts/routes'].includes(currentHash.toLowerCase())) ||
       (page === 'settings' && settingsSectionFromHash(currentHash)) ||
       (page === 'you' && youSectionFromHash(currentHash))) {
        initialSynced = true;
        return;
    }
    if(currentHash !== hash) {
        try {
            if(!initialSynced) history.replaceState({page}, '', hash);
            else history.pushState({page}, '', hash);
        } catch(_) {}
    }
    initialSynced = true;
}

function applyHashRoute() {
    if(typeof window === 'undefined' || rideFromHash()) return;
    const hash = location.hash;
    const target = pageFromHash(hash);
    if(!target) return;
    if(target !== currentPage) {
        fromHistory = true;
        xf.dispatch('ui:page-set', target);
    }
    if(hash.toLowerCase() === '#workouts/editor') {
        xf.dispatch(':nav', 'workouts:editor');
    }
    if(target === 'workouts' && hash.toLowerCase() !== '#workouts/editor') {
        window.dispatchEvent(new CustomEvent('workouts:kind', {detail: hash.toLowerCase() === '#workouts/routes' ? 'routes' : 'workouts'}));
    }
    const section = settingsSectionFromHash(hash);
    // #settings alone: the list of sections (the back arrow goes there)
    if(section || target === 'settings') window.dispatchEvent(new CustomEvent('settings:section', {detail: section ?? ''}));
    if(target === 'you') showYouSection(youSectionFromHash(hash) ?? '');
}

function startNavigation() {
    if(started) return;
    started = true;
    xf.sub('db:page', page => {
        if(!page) return;
        currentPage = page;
        const skipPush = fromHistory;
        fromHistory = false;
        if(navigatingBack) {
            navigatingBack = false;
        } else if(pageStack[pageStack.length - 1] !== page) {
            pageStack.push(page);
            if(pageStack.length > MAX_STACK) pageStack.shift();
        }
        if(!skipPush) syncHistoryForPage(page);
        else initialSynced = true;
    });
    if(typeof window !== 'undefined') {
        window.addEventListener('daft:back', e => {
            if(navigateBack()) e.preventDefault();
        });
        window.addEventListener('popstate', applyHashRoute);
        window.addEventListener('hashchange', applyHashRoute);
        if(!rideFromHash() && pageFromHash(location.hash)) {
            setTimeout(applyHashRoute, 0);
        }
    }
}

export { closeTopOverlay, navigateBack, startNavigation, pageFromHash, hashForPage, settingsSectionFromHash, youSectionFromHash };
