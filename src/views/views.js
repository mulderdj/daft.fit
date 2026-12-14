// @ts-check
import { xf } from '../functions.js';
import './connection-switch.js';
import { startTermTips } from './term-tips.js';
import { startDaftPickers } from './daft-picker.js';
import './device-list.js';
import './language-select.js';
import './sports-select.js';
import './circle-avatar.js';
import './welcome.js';
import './rider-setup.js';
import './data-sources.js';
import './auto-pause-settings.js';
import './data-views.js';
import './effect-views.js';
import './editor.js';
import './tabs.js';
import './app-bar.js';
import './app-fullscreen.js';
import './panel-pager.js';
import './workout-list.js';
import './active-list-item.js';
import './activity-list.js';
import './ride-storage.js';
import './partner-setting.js';
import './connectors-settings.js';
import './settings-sections.js';
import './workout-graph.js';
import './moxy-graph.js';
import './watch.js';
import './activity-kind-select.js';
import './live-beacon-control.js';
import './pace-value.js';
import './toast.js';
import './sensor-dropout.js';
import './keyboard.js';
import './training-dashboard.js';
import './ride-screens.js';
import './sensor-panel.js';
import './sensor-tray.js';
import '../training/wiring.js';
import '../training/rider-model-wiring.js';
import '../coach/wiring.js';
import '../tests/wiring.js';
import './test-result.js';
import './training/hr-thresholds.js';
import { rideFromHash } from './analysis/open-ride.js';
import { ReadinessNote } from './readiness-note.js';
import { readinessSource } from '../training/readiness-source.js';
import '../sensors.js';
import './rider-menu.js';
import { startYouBadge } from './you-page.js';
import './ride-bike.js';
import { startNavigation } from './navigation.js';
import { t } from '../i18n/index.js';

ReadinessNote.source = readinessSource;

// Code-split heavy chart pages (Training and Ride Analysis + uPlot):
// loaded the first time the rider opens them, keeping Ride startup light.
// the Feed, Plan and Progress pages share one module (<training-page view=…>)
const TRAINING_PAGES = new Set(['training', 'plan', 'progress']);
const TRAINING_VIEW_FOR_PAGE = {training: 'feed', plan: 'plan', progress: 'progress'};
let trainingLoaded = null;
let wantedTrainingPage = null;

function renderChunkState(el, {loading = false, label = t('common.loading'), onRetry = null} = {}) {
    if(!el) return;
    if(loading) {
        el.innerHTML = `<div class="card" role="status" aria-live="polite"><p class="card__note">${label}</p></div>`;
        return;
    }
    el.innerHTML = `<div class="card" role="alert">
        <p class="card__note">${label}</p>
        <p><button type="button" class="btn btn--secondary" data-retry-chunk>${t('common.retry')}</button></p>
    </div>`;
    el.querySelector('[data-retry-chunk]')?.addEventListener('click', () => onRetry?.(), {once: true});
}

function loadTraining(page) {
    wantedTrainingPage = page;
    const view = TRAINING_VIEW_FOR_PAGE[page];
    const targetEl = view ? document.querySelector(`training-page[view="${view}"]`) : null;
    if(!trainingLoaded) {
        if(!customElements.get('training-page')) {
            renderChunkState(targetEl, {loading: true, label: t('views.loadingTraining')});
        }
        trainingLoaded = import('./training/training-page.js').then(() => {
            for(const el of /** @type {any[]} */ ([...document.querySelectorAll('training-page')])) {
                if(el.pageName === wantedTrainingPage) { el.current = wantedTrainingPage; el.onShow?.(); }
            }
        }).catch(e => {
            trainingLoaded = null;
            console.warn(':views :training', e);
            const activeView = TRAINING_VIEW_FOR_PAGE[wantedTrainingPage];
            const el = activeView ? document.querySelector(`training-page[view="${activeView}"]`) : targetEl;
            if(!customElements.get('training-page')) {
                renderChunkState(el, {
                    label: t('views.trainingFailed'),
                    onRetry: () => loadTraining(wantedTrainingPage),
                });
            }
        });
    }
    return trainingLoaded;
}

let analysisLoaded = null;
let pendingRide = null;
function loadAnalysis() {
    if(!analysisLoaded) {
        const host = document.querySelector('ride-page');
        if(!customElements.get('ride-page')) {
            renderChunkState(host, {loading: true, label: t('views.loadingAnalysis')});
        }
        analysisLoaded = Promise.all([
            import('./analysis/ride-page.js'),
            import('./analysis/ride-source.js'),
        ]).then(([{RidePage}, {rideSource}]) => {
            RidePage.source = rideSource;
            /** @type {any} */
            const el = document.querySelector('ride-page');
            if(pendingRide) {
                const {id, from} = pendingRide;
                pendingRide = null;
                if(el) { el.from = from; el.open(id); }
            } else {
                el?.fromHash?.();
            }
        }).catch(e => {
            analysisLoaded = null;
            console.warn(':views :analysis', e);
            const el = document.querySelector('ride-page');
            if(!customElements.get('ride-page')) {
                renderChunkState(el, {
                    label: t('views.analysisFailed'),
                    onRetry: () => loadAnalysis(),
                });
            }
        });
    }
    return analysisLoaded;
}

xf.sub('db:page', page => {
    if(TRAINING_PAGES.has(page)) loadTraining(page);
    if(page === 'analysis') loadAnalysis();
});

if(typeof window !== 'undefined') {
    window.addEventListener('ride:open', e => {
        if(!customElements.get('ride-page')) {
            pendingRide = /** @type {CustomEvent} */ (e).detail;
            loadAnalysis();
        }
    });
    window.addEventListener('hashchange', () => { if(rideFromHash()) loadAnalysis(); });
    if(rideFromHash()) loadAnalysis();
}

function start() {
    console.log('start views.');
    startNavigation();
    startYouBadge();
    import('./challenge-actions.js').then(m => m.startAutoChallengeGrading()).catch(() => {});
    // a tap on a figure's label explains it (glossary.js)
    if(typeof document !== 'undefined') startTermTips(document);
    if(typeof document !== 'undefined') startDaftPickers(document);
}

start();
