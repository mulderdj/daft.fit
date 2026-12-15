import { platform, startPlatform } from './platform/index.js';
import { xf } from './functions.js';
import { initI18n, t } from './i18n/index.js';
import { installErrorBoundary, showBootErrorBanner } from './error-boundary.js';
import { registerServiceWorker } from './sw-register.js';
import '@daft/ui/components/metric-tile.js';
import '@daft/ui/components/stat-card.js';
import '@daft/ui/components/zone-bar.js';
import '@daft/ui/components/activity-row.js';
import './views/language-select.js';
import './db.js';
import './views/views.js';

initI18n();
installErrorBoundary({ xf, t });
import './ble/devices.js';
import './ble/obc/controls.js';
import './gps.js';
import './watch.js';
import { startPowerMatch } from './power-match.js';
import { startFuelling } from './fuelling.js';
import { startSpinDown } from './spin-down.js';
import { startVoiceCoach } from './voice-coach/index.js';
import './course.js';
import './partner.js';
import './lock.js';
import { startRiderPill } from './views/rider-pill.js';
import { startDaftBackend, unlockDaftIdentity } from './daft-backend/index.js';
import { startLiveFollow } from './live-share.js';
import { durable } from './storage/durable.js';
import { startBackupSchedule } from './backup/app.js';
import { startBackground } from './background/app.js';

startPowerMatch();
startFuelling();
startSpinDown();
startVoiceCoach();

// The service worker (src/sw.js) keeps the app usable without a connection.
// Production builds only: on the Vite dev server (import.meta.env.DEV) a cached
// app would hide every change, so there any earlier registration is removed.
const devServer = Boolean(import.meta.env?.DEV);

function startServiceWorker() {
    registerServiceWorker({
        sw: 'serviceWorker' in navigator ? navigator.serviceWorker : undefined,
        xf,
        t,
        devServer,
        native: platform.native,
    });
}

function start() {
    console.log('start app.');
    // this device holds the only copy: ask the browser not to evict it
    durable.persist().then(kept => console.log(':storage :persisted', kept));
    startServiceWorker();
    startRiderPill();
    startDaftBackend();
    startLiveFollow();
    startBackupSchedule();
    // notifications from the circles, challenges, syncs and the plan (Settings, Notifications)
    Promise.all([import('./notify/sources.js'), import('./db.js')]).then(([m, {db}]) => {
        m.startNotifySources({ftp: () => Number(db.ftp) || 250});
        if(platform.android) setTimeout(() => import('./notify/index.js').then(n => n.askOnce()).catch(() => {}), 3000);
    })
        .catch(e => console.error(':notify', e));
    // sync, circles, challenges and backups now and then by themselves (Settings, Notifications)
    startBackground();
    if(platform.android) {
        // the computers the rider allowed, once the rider's database is open
        xf.sub('activity:restore', () => {
            import('./daft-backend/phone-service.js').then(m => m.startPhoneService()).catch(e => console.error(':phone-service', e));
        }, {once: true});
    } else if(window.daftDesktop?.pairing) {
        // the desktop app: the rider's phone, if this profile is connected to one
        xf.sub('activity:restore', () => {
            import('./daft-backend/phone-sync.js').then(m => m.startPhoneSync()).catch(e => console.error(':phone-sync', e));
        }, {once: true});
    }
    xf.dispatch('app:start');
}

function stop() {
    xf.dispatch('app:stop');
}

// the platform's patch (Android: native Bluetooth, GPS) first, then the
// rider's key opened from the platform's vault, then the app
startPlatform()
    .then(() => unlockDaftIdentity().catch(e => console.error(':key-vault :unlock', e)))
    .then(start)
    .catch((e) => {
        console.error(':app :boot', e);
        showBootErrorBanner(document, t('error.bootFailed'));
    });

// Development only: ?simulate feeds a simulated rider into the app
// (src/dev/simulator.js). import.meta.env.DEV is statically replaced with false
// in production builds, so Docker and production bundles tree-shake it out.
if(import.meta.env?.DEV &&
   new URLSearchParams(location.search).has('simulate')) {
    import('./dev/simulator.js').then(simulator => simulator.start({xf}));

    // ?simulate&history: a generated training history for the Training page,
    // written once the rider's database is open
    if(new URLSearchParams(location.search).has('history')) {
        let ftp = 250, weight = 75;
        xf.sub('db:ftp', x => { ftp = x; });
        xf.sub('db:weight', x => { weight = x; });
        xf.sub('activity:restore', () => {
            import('./dev/history-seed.js').then(seed => seed.seedHistory({ftp, weight}));
        });
    }
}

export {
    start,
    stop,
};

