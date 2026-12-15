// @ts-check
//
// The page a background job opens on Android while the app is closed
// (src/background.html, HeadlessRunner.java): no window, no Capacitor. It
// opens what the jobs need the way the app does (the rider's key, database,
// training history, connectors, daft.fit backend and notifications), runs
// src/background/run.js once, and tells the native side it is done.
//
// It never makes a rider: with the welcome not done or the key not opened it
// stops at once.
//
import { installHeadless, nativePlugin } from '../platform/android/plugins.js';

installHeadless();

const native = /** @type {any} */ (window).DaftHeadless;
const reason = new URLSearchParams(location.search).get('reason') || 'headless';

/** @template T @param {Promise<T>} p @param {number} ms */
const within = (p, ms) => Promise.race([p, new Promise((_, reject) => setTimeout(() => reject(new Error('timeout')), ms))]);

async function main() {
    if(localStorage.getItem('daft:welcome-skipped') !== '1') return {ran: false, skipped: 'no-rider'};
    const [{xf}, {initI18n}, {platform}] = await Promise.all([
        import('../functions.js'), import('../i18n/index.js'), import('../platform/index.js'),
    ]);
    initI18n();
    const {useNotifyBackend} = await import('../notify/index.js');
    useNotifyBackend({plugin: nativePlugin('Notify')});

    // the rider's key, opened by the Keystore
    const backend = await import('../daft-backend/index.js');
    await backend.unlockDaftIdentity();
    if(backend.getVaultStatus() !== 'ready') return {ran: false, skipped: 'no-rider'};

    // the rider's database, opened as the app opens it (db.js, on app:start)
    const {db} = await import('../db.js');
    const restored = new Promise(resolve => xf.sub('activity:restore', resolve, {once: true}));
    xf.dispatch('app:start');
    await within(restored, 20_000);

    // the training history and the connectors, connected as training/wiring.js does
    const [{history}, {connectors}, {models}, {zwo}, {thresholds}, {platformSealers}] = await Promise.all([
        import('../training/history.js'), import('../connectors/index.js'), import('../models/models.js'),
        import('../workouts/zwo.js'), import('../training/rider-thresholds.js'), import('../storage/key-vault.js'),
    ]);
    const {thresholdsOn} = await import('../training/rider-thresholds.js');
    history.connect({
        thresholds: () => thresholds.effective(),
        thresholdsOn: (/** @type {string} */ day) => thresholdsOn(day, db.ftp),
        parseWorkout: (/** @type {string} */ text) => models.workout.parse(text),
        toZwo: (/** @type {any} */ workout) => zwo.write(zwo.fromInterval(workout)),
    });
    connectors.connect({
        profile: (/** @type {string | undefined} */ day) => ({ftp: day ? thresholdsOn(day, db.ftp).ftp : db.ftp, weight: db.weight}),
        parseWorkout: (/** @type {string} */ text) => models.workout.parse(text),
        toZwo: (/** @type {any} */ workout) => zwo.write(zwo.fromInterval(workout)),
    });
    connectors.vault.useSealers(await platformSealers(platform));

    backend.startDaftBackend();
    const {startNotifySources} = await import('../notify/sources.js');
    startNotifySources({ftp: () => Number(db.ftp) || 250, refreshEveryMs: 0});

    const {runBackgroundJobs} = await import('./run.js');
    const res = await runBackgroundJobs({reason});
    // the coming days' reminders, for the reminder with no page (BackgroundWorker)
    const [{reminderDigest}, {today}] = await Promise.all([import('./app.js'), import('../training/dates.js')]);
    const entries = await history.planEntries().catch(() => []);
    return {...res, reminders: reminderDigest(entries, today(), 7, Number(db.ftp) || 250)};
}

main()
    .then(res => native?.done(JSON.stringify(res ?? {})))
    .catch(e => {
        console.error(':background :headless', e);
        native?.done(JSON.stringify({ran: false, error: String(e instanceof Error ? e.message : e).slice(0, 200)}));
    });
