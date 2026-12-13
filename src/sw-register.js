// @ts-check
//
// Service Worker registration with ride-safe activation: while a ride is
// running or paused, newly installed updates wait and prompt after the ride
// rather than swapping assets underneath an active session.
//

/**
 * @param {{
 *   sw?: ServiceWorkerContainer | undefined,
 *   xf: {
 *     sub(event: string, fn: (payload: any) => void): () => void,
 *     dispatch(event: string, payload?: any): void,
 *   },
 *   t: (key: string) => string,
 *   reload?: () => void,
 *   devServer?: boolean,
 *   native?: boolean,
 * }} opts
 */
function registerServiceWorker({
    sw = globalThis.navigator?.serviceWorker,
    xf,
    t,
    reload = () => globalThis.location?.reload?.(),
    devServer = false,
    native = false,
}) {
    if(!sw || native) return null;
    if(devServer) {
        sw.getRegistrations?.()
            .then(regs => regs.forEach(r => r.unregister())).catch(() => {});
        return null;
    }

    const abort = new AbortController();
    let watchStatus = 'stopped';
    /** @type {ServiceWorker | null} */
    let pendingWorker = null;
    /** @type {ServiceWorker | null} */
    let notifiedWorker = null;
    let activationRequested = false;
    let reloading = false;

    const isRiding = () => watchStatus === 'started' || watchStatus === 'paused';

    /** @param {ServiceWorker | null | undefined} worker */
    function activate(worker) {
        if(!worker) return;
        if(isRiding()) {
            pendingWorker = worker;
            if(notifiedWorker !== worker) {
                notifiedWorker = worker;
                xf.dispatch('ui:toast', {text: t('sw.updateAfterRide'), tone: 'info', duration: 6000});
            }
            return;
        }
        pendingWorker = null;
        activationRequested = true;
        worker.postMessage({type: 'SKIP_WAITING'});
    }

    const unsubWatch = xf.sub('db:watchStatus', status => {
        watchStatus = status;
        if(!isRiding() && pendingWorker) {
            const worker = pendingWorker;
            pendingWorker = null;
            xf.dispatch('ui:toast', {
                text: t('sw.updateReady'),
                actionLabel: t('sw.reload'),
                onAction: () => activate(worker),
                duration: 10000,
            });
        }
    });

    sw.addEventListener?.('controllerchange', () => {
        if(!activationRequested || reloading) return;
        reloading = true;
        reload();
    }, {signal: abort.signal});

    const ready = sw.register('/sw.js', {type: 'module'})
        .then(reg => {
            console.log(':sw :registered');
            if(reg?.waiting && sw.controller) activate(reg.waiting);
            reg?.addEventListener?.('updatefound', () => {
                const installing = reg.installing;
                installing?.addEventListener?.('statechange', () => {
                    if(installing.state === 'installed' && sw.controller) {
                        activate(installing);
                    }
                }, {signal: abort.signal});
            }, {signal: abort.signal});
            return reg;
        })
        .catch(err => {
            console.warn(':sw :register', err);   // e.g. an untrusted certificate
            return null;
        });

    return {
        ready,
        dispose() {
            abort.abort();
            unsubWatch?.();
        },
    };
}

export { registerServiceWorker };
